package com.scriptlite.spike.quickjs

import android.content.Context
import android.os.Build
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsInterruptedException
import com.dokar.quickjs.binding.define
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.evaluate
import com.dokar.quickjs.quickJs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException

/**
 * Spike 1 真机验证入口，仅在 :spikes:quickjs-demo 中存在，不属于产品业务代码。
 */
object SpikeEngine {
    const val LIBRARY_VERSION: String = "1.1.4"
    const val AVAILABLE: Boolean = true

    private const val REQUIRED_TIMEOUT_MS = 1_000L
    private const val MAX_INTERRUPT_LATENCY_MS = 500.0

    suspend fun run(context: Context): SpikeReport = withContext(Dispatchers.Default) {
        val cases = mutableListOf<SpikeCase>()
        var qjsVersion = "unknown"

        cases += runGuarded("evaluate") { testEvaluate() }
        cases += runGuarded("abi") { testNativeLoadAndVersion() }

        val evaluateCase = cases.first { it.id == "evaluate" }
        if (evaluateCase.passed) {
            qjsVersion = evaluateCase.note.substringAfter("QuickJS ", "unknown").substringBefore(";")
        }

        cases += runGuarded("cancel") { testCoroutineCancel() }
        cases += runGuarded("interrupt") { testManualInterrupt() }
        cases += runGuarded("timeout") { testInstanceTimeout() }
        cases += runGuarded("binding") { testApiBinding() }
        cases += runGuarded("memory") { testMemoryLimit() }

        val required = setOf("evaluate", "abi", "cancel", "interrupt", "timeout", "binding")
        val passed = cases.filter { it.id in required }.all { it.passed }

        SpikeReport(
            available = true,
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidSdk = Build.VERSION.SDK_INT,
            abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
            libraryVersion = LIBRARY_VERSION,
            quickJsVersion = qjsVersion,
            passed = passed,
            cases = cases,
        )
    }

    private suspend fun runGuarded(id: String, block: suspend () -> SpikeCase): SpikeCase {
        return try {
            block()
        } catch (t: Throwable) {
            SpikeCase(
                id = id,
                name = id,
                passed = false,
                result = "异常终止",
                exceptionType = t::class.java.simpleName,
                note = t.message.orEmpty().take(300),
            )
        }
    }

    private suspend fun testEvaluate(): SpikeCase {
        var qjsVersion = "unknown"
        val started = System.nanoTime()
        val value = quickJs(Dispatchers.Default) {
            qjsVersion = this.version
            evaluate<Int>("1 + 2")
        }
        val elapsed = (System.nanoTime() - started) / 1_000_000.0
        return SpikeCase(
            id = "evaluate",
            name = "evaluate 1+2",
            passed = value == 3,
            result = if (value == 3) "通过" else "失败",
            elapsedMs = elapsed,
            returnValue = value.toString(),
            note = "QuickJS $qjsVersion; 返回值 $value",
        )
    }

    private suspend fun testNativeLoadAndVersion(): SpikeCase {
        val qjsVersion = quickJs(Dispatchers.Default) {
            val v = this.version
            check(v.isNotBlank() && evaluate<Int>("1 + 1") == 2) { "libquickjs.so 加载后 evaluate 失败" }
            v
        }
        return SpikeCase(
            id = "abi",
            name = "native 库加载 / ABI",
            passed = qjsVersion.isNotBlank(),
            result = if (qjsVersion.isNotBlank()) "通过" else "失败",
            returnValue = qjsVersion,
            note = "SUPPORTED_ABIS=${Build.SUPPORTED_ABIS.joinToString(",")}; libquickjs.so 已加载",
        )
    }

    /** 用例：withTimeout(1000) 中断；另测取消信号到 evaluate 返回的纯中断延迟。 */
    private suspend fun testCoroutineCancel(): SpikeCase {
        var timeoutException: Throwable? = null
        val timeoutStart = System.nanoTime()
        try {
            withTimeout(REQUIRED_TIMEOUT_MS) {
                quickJs(Dispatchers.Default) {
                    evaluate<Unit>("while(true){}")
                }
            }
        } catch (t: Throwable) {
            timeoutException = t
        }
        val timeoutElapsed = (System.nanoTime() - timeoutStart) / 1_000_000.0
        val timeoutRecognized =
            timeoutException is TimeoutCancellationException || timeoutException is QuickJsInterruptedException

        // 纯取消延迟：让脚本先跑起来，再取消，测“取消信号 -> 返回”的耗时。
        val qjs = QuickJs.create(Dispatchers.Default)
        var cancelException: Throwable? = null
        var cancelLatencyMs = -1.0
        var reuseValue: Int? = null
        try {
            val started = CompletableDeferred<Unit>()
            qjs.function("spikeStarted") {
                started.complete(Unit)
                Unit
            }
            val finishedAt = CompletableDeferred<Long>()
            val exceptionRef = AtomicReference<Throwable?>()
            val evalScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val evalJob = evalScope.launch {
                try {
                    qjs.evaluate<Unit>("spikeStarted(); while(true){}")
                } catch (t: Throwable) {
                    exceptionRef.set(t)
                } finally {
                    finishedAt.complete(System.nanoTime())
                }
            }
            try {
                withTimeout(2_000) { started.await() }
                delay(150)
                val cancelAt = System.nanoTime()
                evalJob.cancel()
                val finished = withTimeout(2_000) { finishedAt.await() }
                cancelLatencyMs = (finished - cancelAt) / 1_000_000.0
                evalJob.join()
                cancelException = exceptionRef.get()
            } finally {
                evalScope.cancel()
            }
            reuseValue = runCatching { qjs.evaluate<Int>("6 * 7") }.getOrNull()
        } finally {
            runCatching { qjs.close() }
        }

        val cancelRecognized =
            cancelException is CancellationException || cancelException is QuickJsInterruptedException
        val passed = timeoutRecognized &&
            timeoutElapsed in 900.0..1_400.0 &&
            cancelRecognized &&
            cancelLatencyMs in 0.0..MAX_INTERRUPT_LATENCY_MS &&
            reuseValue == 42

        return SpikeCase(
            id = "cancel",
            name = "while(true) + 协程取消",
            passed = passed,
            result = if (passed) "通过" else "失败",
            exceptionType = timeoutException?.let { it::class.java.simpleName } ?: "无",
            elapsedMs = cancelLatencyMs.takeIf { it >= 0 },
            returnValue = "复用=${reuseValue ?: "失败"}",
            note = "withTimeout(1000) 实测 ${fmt(timeoutElapsed)} ms; " +
                "手动 cancel 异常=${cancelException?.let { it::class.java.simpleName } ?: "无"}; " +
                "取消响应=${fmt(cancelLatencyMs)} ms; 中断后复用 evaluate(6*7)=$reuseValue",
        )
    }

    /** 用例：脚本线程执行 while(true)，另一线程调用 interruptEvaluation()。 */
    private suspend fun testManualInterrupt(): SpikeCase {
        val qjs = QuickJs.create(Dispatchers.Default)
        var exception: Throwable? = null
        var latencyMs = -1.0
        var reuseValue: Int? = null
        try {
            val started = CompletableDeferred<Unit>()
            qjs.function("spikeStarted") {
                started.complete(Unit)
                Unit
            }
            val finishedAt = CompletableDeferred<Long>()
            val exceptionRef = AtomicReference<Throwable?>()
            val evalScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val evalJob = evalScope.launch {
                try {
                    qjs.evaluate<Unit>("spikeStarted(); while(true){}")
                } catch (t: Throwable) {
                    exceptionRef.set(t)
                } finally {
                    finishedAt.complete(System.nanoTime())
                }
            }
            try {
                withTimeout(2_000) { started.await() }
                delay(150)
                val interruptAt = AtomicReference(0L)
                val interrupter = evalScope.launch(Dispatchers.IO) {
                    interruptAt.set(System.nanoTime())
                    qjs.interruptEvaluation()
                }
                val finished = withTimeout(2_000) { finishedAt.await() }
                interrupter.join()
                latencyMs = (finished - interruptAt.get()) / 1_000_000.0
                evalJob.join()
                exception = exceptionRef.get()
            } finally {
                evalScope.cancel()
            }
            reuseValue = runCatching { qjs.evaluate<Int>("1 + 2") }.getOrNull()
        } finally {
            runCatching { qjs.close() }
        }

        val passed = exception is QuickJsInterruptedException &&
            latencyMs in 0.0..MAX_INTERRUPT_LATENCY_MS &&
            reuseValue == 3

        return SpikeCase(
            id = "interrupt",
            name = "while(true) + interruptEvaluation()",
            passed = passed,
            result = if (passed) "通过" else "失败",
            exceptionType = exception?.let { it::class.java.simpleName } ?: "无",
            elapsedMs = latencyMs.takeIf { it >= 0 },
            returnValue = "复用=$reuseValue",
            note = "中断响应=${fmt(latencyMs)} ms; 异常继承 QuickJsException=${exception is QuickJsInterruptedException}; " +
                "中断后复用 evaluate(1+2)=$reuseValue; message=${exception?.message.orEmpty().take(120)}",
        )
    }

    /** 用例：实例级 evaluationTimeoutMillis = 1000。 */
    private suspend fun testInstanceTimeout(): SpikeCase {
        val qjs = QuickJs.create(Dispatchers.Default)
        var exception: Throwable? = null
        var elapsedMs = -1.0
        var reuseValue: Int? = null
        try {
            qjs.evaluationTimeoutMillis = REQUIRED_TIMEOUT_MS
            val startedAt = System.nanoTime()
            try {
                qjs.evaluate<Unit>("while(true){}")
            } catch (t: Throwable) {
                exception = t
            }
            elapsedMs = (System.nanoTime() - startedAt) / 1_000_000.0
            qjs.evaluationTimeoutMillis = 0
            reuseValue = runCatching { qjs.evaluate<Int>("21 + 21") }.getOrNull()
        } finally {
            runCatching { qjs.close() }
        }

        val passed = exception is QuickJsInterruptedException &&
            elapsedMs in 900.0..1_400.0 &&
            reuseValue == 42

        return SpikeCase(
            id = "timeout",
            name = "实例超时 1000ms",
            passed = passed,
            result = if (passed) "通过" else "失败",
            exceptionType = exception?.let { it::class.java.simpleName } ?: "无",
            elapsedMs = elapsedMs.takeIf { it >= 0 },
            returnValue = "复用=$reuseValue",
            note = "evaluationTimeoutMillis=1000; 超时后复用 evaluate(21+21)=$reuseValue; " +
                "message=${exception?.message.orEmpty().take(120)}",
        )
    }

    /** 用例：注册全局对象 host.add 与全局函数 log，JS 调用并取回 Kotlin 结果。 */
    private suspend fun testApiBinding(): SpikeCase {
        val logs = mutableListOf<String>()
        var sum = -1
        var logCount = -1
        var elapsed = 0.0
        quickJs(Dispatchers.Default) {
            function("log") { args ->
                logs += args.joinToString(" ")
                args.size
            }
            define("host") {
                function("add") { args ->
                    val a = (args.getOrNull(0) as? Number)?.toLong()
                        ?: error("add 参数 0 不是数字")
                    val b = (args.getOrNull(1) as? Number)?.toLong()
                        ?: error("add 参数 1 不是数字")
                    a + b
                }
            }
            val startedAt = System.nanoTime()
            sum = evaluate<Int>("host.add(2, 3)")
            logCount = evaluate<Int>("log('hello', 'quickjs')")
            elapsed = (System.nanoTime() - startedAt) / 1_000_000.0
        }
        val passed = sum == 5 && logCount == 2 && logs == listOf("hello quickjs")
        return SpikeCase(
            id = "binding",
            name = "API 绑定 add(2,3) + 全局对象",
            passed = passed,
            result = if (passed) "通过" else "失败",
            elapsedMs = elapsed,
            returnValue = sum.toString(),
            note = "host.add(2,3)=$sum; log 返回参数个数=$logCount, Kotlin 收到日志=$logs",
        )
    }

    /** 用例：内存上限 API 是否存在，以及限制是否真正触发 OOM。 */
    private suspend fun testMemoryLimit(): SpikeCase {
        val qjs = QuickJs.create(Dispatchers.Default)
        val limitBytes = 8L * 1024 * 1024
        var initialUsed = -1L
        var exception: Throwable? = null
        var afterUsed: Long? = null
        var reuseValue: Int? = null
        var elapsed = 0.0
        try {
            qjs.memoryLimit = limitBytes
            qjs.evaluationTimeoutMillis = 3_000
            initialUsed = qjs.memoryUsage.memoryUsedSize
            val startedAt = System.nanoTime()
            try {
                qjs.evaluate<Any?>(
                    "let junk = []; while (true) { junk.push('x'.repeat(1024 * 1024)); }"
                )
            } catch (t: Throwable) {
                exception = t
            }
            elapsed = (System.nanoTime() - startedAt) / 1_000_000.0
            afterUsed = runCatching { qjs.memoryUsage.memoryUsedSize }.getOrNull()
            qjs.evaluationTimeoutMillis = 0
            qjs.memoryLimit = -1
            reuseValue = runCatching { qjs.evaluate<Int>("1 + 1") }.getOrNull()
        } finally {
            runCatching { qjs.close() }
        }

        val enforced = exception != null && exception !is QuickJsInterruptedException
        val msg = exception?.message.orEmpty().replace("\n", " ").take(160)
        return SpikeCase(
            id = "memory",
            name = "内存上限 API / 实测限制",
            passed = enforced,
            result = when {
                exception == null -> "API 有；未触发限制"
                enforced -> "API 有；限制生效"
                else -> "API 有；限制未生效（先触发超时）"
            },
            exceptionType = exception?.let { it::class.java.simpleName } ?: "无",
            elapsedMs = elapsed.takeIf { it >= 0 },
            returnValue = "复用=$reuseValue",
            note = "memoryLimit(字段)=$limitBytes; 初始 memoryUsedSize=$initialUsed; " +
                "触发后 memoryUsedSize=$afterUsed; message=$msg",
        )
    }

    private fun fmt(value: Double): String = String.format(Locale.US, "%.2f", value)
}
