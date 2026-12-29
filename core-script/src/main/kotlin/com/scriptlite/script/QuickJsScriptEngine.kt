package com.scriptlite.script

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.evaluate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 脚本引擎默认配置。默认值取自 Spike 1 真机验证：
 * - 实例级超时 1000ms（实测 999.77ms 抛 QuickJsInterruptedException）；
 * - 内存上限 8 MiB（实测触发 QuickJsException OOM）。
 */
data class ScriptEngineConfig(
    val evaluationTimeoutMillis: Long = DEFAULT_EVALUATION_TIMEOUT_MS,
    val memoryLimitBytes: Long = DEFAULT_MEMORY_LIMIT_BYTES,
) {
    init {
        require(evaluationTimeoutMillis >= 0) { "evaluationTimeoutMillis 不能为负数: $evaluationTimeoutMillis" }
        require(memoryLimitBytes == -1L || memoryLimitBytes > 0) {
            "memoryLimitBytes 必须为正数或 -1（不限制）: $memoryLimitBytes"
        }
    }

    companion object {
        const val DEFAULT_EVALUATION_TIMEOUT_MS: Long = 1_000L
        const val DEFAULT_MEMORY_LIMIT_BYTES: Long = 8L * 1024 * 1024
    }
}

/**
 * quickjs-kt 1.1.4 的正式封装（Spike 1 结论落地）。
 *
 * 行为约定：
 * - [evaluateXxx] 只能在后台协程中调用（不要在主线程同步执行）；同一个实例的求值互斥串行；
 * - [stop] 可从任意线程调用，通过 `interruptEvaluation()` 中断正在执行的脚本，并抛出
 *   [ScriptStoppedException]；中断后实例仍可复用；
 * - 超时（协程 `withTimeout` 与 `evaluationTimeoutMillis` 同时生效）抛出 [ScriptTimeoutException]；
 *   JS 语法/运行时错误及 OOM 抛出 [ScriptEvaluationException]；
 * - 所有异常按类型区分，不解析 message（见 [ScriptException]）。
 *
 * 生命周期：用完后必须调用 [close]；`close()` 之后不可再调用 [stop]/[evaluateXxx]。
 */
class QuickJsScriptEngine(
    val config: ScriptEngineConfig = ScriptEngineConfig(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    /**
     * T53 脚本 API 白名单。为非 `null` 时：`defineFunction` 只允许白名单内的函数名；
     * 宿主需在完成绑定与 prelude 包装后调用 [sealSandbox] 封存全局。
     * 为 `null` 保留给 `:spikes:*` 与内部引擎测试套件；正式产品宿主 `ScriptHost` 强制要求非空。
     */
    val apiWhitelist: ScriptApiWhitelist? = null,
) : Closeable {

    private val quickJs: QuickJs = try {
        QuickJs.create(dispatcher)
    } catch (t: Throwable) {
        throw ScriptInternalException("QuickJS 初始化失败", t)
    }

    private val closed = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    @Volatile
    private var stopRequestedAtNanosValue: Long = -1L
    private val evaluationMutex = Mutex()
    private val definedBindings = LinkedHashSet<String>()
    private val sealed = AtomicBoolean(false)

    init {
        applyLimits(config.evaluationTimeoutMillis, config.memoryLimitBytes)
    }

    val quickJsVersion: String
        get() = quickJs.version

    val isClosed: Boolean
        get() = closed.get() || quickJs.isClosed

    /**
     * 当前执行是否收到过 [stop] 信号（T26/T54：宿主阻塞/等待类 API 在轮询间隙检查后快速退出）。
     * 每次新的求值开始时重置为 false。
     */
    val isStopRequested: Boolean
        get() = stopRequested.get()

    /**
     * T54：本轮首次 [stop] 调用时的 `System.nanoTime()`（未收到停止信号时为 -1）。
     * 供宿主在阻塞 API 退出时统计 stop 响应时间；重复 [stop] 不重置首次时间戳，
     * 每次新的求值开始时重置。
     */
    val stopRequestedAtNanos: Long
        get() = stopRequestedAtNanosValue

    val memoryUsedSize: Long
        get() = if (isClosed) 0L else quickJs.memoryUsage.memoryUsedSize

    /**
     * 注册全局 JS 函数（例如 `log`、`findImage`）。宿主函数在脚本线程同步执行；
     * 暴露给 JS 的 API 应保持白名单，不要把文件/网络对象挂到全局。
     */
    fun defineFunction(name: String, binding: (Array<Any?>) -> Any?) {
        checkOpen()
        check(!sealed.get()) { "脚本沙箱已封存，不能再注入宿主函数: $name" }
        require(name.isNotBlank()) { "函数名不能为空" }
        apiWhitelist?.let { whitelist ->
            require(whitelist.allowsBinding(name)) {
                "脚本 API 不在白名单内: $name"
            }
        }
        synchronized(definedBindings) { definedBindings += name }
        quickJs.function(name) { args -> binding(args) }
    }

    /**
     * T53 封存沙箱（必须在宿主绑定与 prelude 包装完成后、执行用户脚本前调用）：
     * - 移除全部不属于 `publicApis` 的宿主绑定（如 `__sl_*` 内部桥）；
     * - 为 [ScriptApiWhitelist.blockedGlobals] 安装不可配置的访问拦截器（访问/写入即抛
     *   `SANDBOX_BLOCKED`）；
     * - 校验公共 API 均为函数且危险全局均被拦截，否则抛 [ScriptInternalException]。
     */
    suspend fun sealSandbox(): ScriptSandboxReport {
        checkOpen()
        val whitelist = apiWhitelist
            ?: throw IllegalStateException("未配置脚本 API 白名单，无法封存沙箱")
        check(sealed.compareAndSet(false, true)) { "脚本沙箱已封存" }
        val hidden = synchronized(definedBindings) {
            (definedBindings + whitelist.internalBindings)
                .filter { !whitelist.isPublic(it) }
                .distinct()
        }
        val blocked = whitelist.blockedGlobals.toList()
        val public = whitelist.publicApis.toList()

        evaluateUnit(
            sandboxInstallScript(hidden, blocked),
            fileName = "sandbox-seal.js",
        )
        val verified = evaluateString(
            sandboxVerifyScript(hidden, blocked, public),
            fileName = "sandbox-verify.js",
        )
        if (verified != "ok") {
            throw ScriptInternalException("脚本沙箱校验失败: $verified")
        }
        return ScriptSandboxReport(
            publicApis = public.size,
            hiddenBindings = hidden.size,
            blockedGlobals = blocked.size,
        )
    }

    /** 执行 JS 并取 Int 结果。 */
    suspend fun evaluateInt(
        source: String,
        fileName: String = "script.js",
        timeoutMs: Long? = null,
    ): Int = runEvaluation(source, fileName, timeoutMs) { qjs -> qjs.evaluate<Int>(source, fileName) }

    /** 执行 JS 并取 Long 结果。 */
    suspend fun evaluateLong(
        source: String,
        fileName: String = "script.js",
        timeoutMs: Long? = null,
    ): Long = runEvaluation(source, fileName, timeoutMs) { qjs -> qjs.evaluate<Long>(source, fileName) }

    /** 执行 JS 并取 Double 结果。 */
    suspend fun evaluateDouble(
        source: String,
        fileName: String = "script.js",
        timeoutMs: Long? = null,
    ): Double = runEvaluation(source, fileName, timeoutMs) { qjs -> qjs.evaluate<Double>(source, fileName) }

    /** 执行 JS 并取 Boolean 结果。 */
    suspend fun evaluateBoolean(
        source: String,
        fileName: String = "script.js",
        timeoutMs: Long? = null,
    ): Boolean = runEvaluation(source, fileName, timeoutMs) { qjs -> qjs.evaluate<Boolean>(source, fileName) }

    /** 执行 JS 并取 String 结果。 */
    suspend fun evaluateString(
        source: String,
        fileName: String = "script.js",
        timeoutMs: Long? = null,
    ): String = runEvaluation(source, fileName, timeoutMs) { qjs -> qjs.evaluate<String>(source, fileName) }

    /** 执行 JS 且不关心返回值（如循环/副作用脚本）。 */
    suspend fun evaluateUnit(
        source: String,
        fileName: String = "script.js",
        timeoutMs: Long? = null,
    ): Unit = runEvaluation(source, fileName, timeoutMs) { qjs -> qjs.evaluate<Unit>(source, fileName) }

    /**
     * 停止当前执行中的脚本（任意线程可调用，可重复调用：首次记录 [stopRequestedAtNanos]，
     * 后续只幂等重发中断，不改变首次时间戳、不抛异常）。
     * 内部只调用 `interruptEvaluation()`；是否识别为“被停止”由宿主标志决定。
     */
    fun stop() {
        if (stopRequested.compareAndSet(false, true)) {
            stopRequestedAtNanosValue = System.nanoTime()
        }
        if (!isClosed) {
            runCatching { quickJs.interruptEvaluation() }
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { quickJs.close() }
        }
    }

    private suspend fun <T> runEvaluation(
        source: String,
        fileName: String,
        timeoutMs: Long?,
        block: suspend (QuickJs) -> T,
    ): T {
        checkOpen()
        require(timeoutMs == null || timeoutMs >= 0) { "timeoutMs 不能为负数: $timeoutMs" }
        return evaluationMutex.withLock {
            checkOpen()
            // 新一次执行视为新的生命周期；stop/timestamp 只作用于当前正在执行的脚本。
            stopRequested.set(false)
            stopRequestedAtNanosValue = -1L
            val effectiveTimeoutMs = timeoutMs ?: config.evaluationTimeoutMillis
            val timeoutEnabled = effectiveTimeoutMs > 0
            quickJs.evaluationTimeoutMillis = if (timeoutEnabled) effectiveTimeoutMs else 0
            var timedOut = false
            try {
                if (timeoutEnabled) {
                    try {
                        withTimeout(effectiveTimeoutMs) { block(quickJs) }
                    } catch (e: TimeoutCancellationException) {
                        timedOut = true
                        throw e
                    }
                } else {
                    block(quickJs)
                }
            } catch (t: Throwable) {
                throw t.toScriptException(
                    stopRequested = stopRequested.get(),
                    timeoutMs = effectiveTimeoutMs,
                    timedOut = timedOut,
                )
            }
        }
    }

    private fun sandboxInstallScript(hidden: List<String>, blocked: List<String>): String {
        val all = (hidden + blocked).distinct()
        val namesJs = all.joinToString(",") { jsStringLiteral(it) }
        return """
            (function () {
                var names = [$namesJs];
                for (var i = 0; i < names.length; i++) {
                    var n = names[i];
                    try { delete globalThis[n]; } catch (e) {}
                    try {
                        Object.defineProperty(globalThis, n, (function (name) {
                            return {
                                get: function () {
                                    throw new Error("SANDBOX_BLOCKED: 禁止访问 " + name + "（不在脚本 API 白名单内）");
                                },
                                set: function () {
                                    throw new Error("SANDBOX_BLOCKED: 禁止写入 " + name + "（不在脚本 API 白名单内）");
                                },
                                enumerable: false,
                                configurable: false
                            };
                        })(n));
                    } catch (e2) {}
                }
            })();
        """.trimIndent()
    }

    private fun sandboxVerifyScript(
        hidden: List<String>,
        blocked: List<String>,
        public: List<String>,
    ): String {
        val hiddenJs = hidden.joinToString(",") { jsStringLiteral(it) }
        val blockedJs = blocked.joinToString(",") { jsStringLiteral(it) }
        val publicJs = public.joinToString(",") { jsStringLiteral(it) }
        return """
            (function () {
                var denied = [$hiddenJs, $blockedJs];
                for (var i = 0; i < denied.length; i++) {
                    var name = denied[i];
                    var ok = false;
                    try {
                        var value = globalThis[name];
                    } catch (e) {
                        ok = String(e && e.message ? e.message : e).indexOf("SANDBOX_BLOCKED:") === 0;
                    }
                    if (!ok) {
                        throw new Error("SANDBOX_VERIFY_FAILED: 非白名单名字未被拦截 " + name);
                    }
                }
                var pub = [$publicJs];
                for (var k = 0; k < pub.length; k++) {
                    if (typeof globalThis[pub[k]] !== "function") {
                        throw new Error("SANDBOX_VERIFY_FAILED: 公共 API 缺失 " + pub[k]);
                    }
                }
                return "ok";
            })();
        """.trimIndent()
    }

    private fun jsStringLiteral(value: String): String = buildString {
        append('"')
        for (c in value) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append(String.format("\\u%04x", c.code)) else append(c)
            }
        }
        append('"')
    }

    private fun applyLimits(timeoutMs: Long, memoryLimitBytes: Long) {
        quickJs.evaluationTimeoutMillis = timeoutMs
        quickJs.memoryLimit = memoryLimitBytes
    }

    private fun checkOpen() {
        if (isClosed) throw ScriptEngineClosedException()
    }
}
