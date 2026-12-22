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
) : Closeable {

    private val quickJs: QuickJs = try {
        QuickJs.create(dispatcher)
    } catch (t: Throwable) {
        throw ScriptInternalException("QuickJS 初始化失败", t)
    }

    private val closed = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private val evaluationMutex = Mutex()

    init {
        applyLimits(config.evaluationTimeoutMillis, config.memoryLimitBytes)
    }

    val quickJsVersion: String
        get() = quickJs.version

    val isClosed: Boolean
        get() = closed.get() || quickJs.isClosed

    val memoryUsedSize: Long
        get() = if (isClosed) 0L else quickJs.memoryUsage.memoryUsedSize

    /**
     * 注册全局 JS 函数（例如 `log`、`findImage`）。宿主函数在脚本线程同步执行；
     * 暴露给 JS 的 API 应保持白名单，不要把文件/网络对象挂到全局。
     */
    fun defineFunction(name: String, binding: (Array<Any?>) -> Any?) {
        checkOpen()
        quickJs.function(name) { args -> binding(args) }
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
     * 停止当前执行中的脚本（任意线程可调用）。
     * 内部只调用 `interruptEvaluation()`；是否识别为“被停止”由宿主标志决定。
     */
    fun stop() {
        stopRequested.set(true)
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
            // 新一次执行视为新的生命周期；stop 只作用于当前正在执行的脚本。
            stopRequested.set(false)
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

    private fun applyLimits(timeoutMs: Long, memoryLimitBytes: Long) {
        quickJs.evaluationTimeoutMillis = timeoutMs
        quickJs.memoryLimit = memoryLimitBytes
    }

    private fun checkOpen() {
        if (isClosed) throw ScriptEngineClosedException()
    }
}
