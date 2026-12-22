package com.scriptlite.script

import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.QuickJsInterruptedException
import kotlinx.coroutines.TimeoutCancellationException
import java.util.concurrent.CancellationException

/**
 * 脚本引擎所有可预期失败的基类。
 *
 * 分类只依赖异常类型与宿主标志位（stop/timeout），**不解析异常 message**
 * （Spike 1 实测：中断与实例超时的 message 都可能是 `InternalError: stack overflow`）。
 */
sealed class ScriptException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 宿主调用 [QuickJsScriptEngine.stop] 主动停止脚本。 */
class ScriptStoppedException(cause: Throwable? = null) :
    ScriptException("脚本已停止", cause)

/** 脚本执行超时（协程超时或 QuickJS 实例级 evaluationTimeoutMillis）。 */
class ScriptTimeoutException(
    val timeoutMs: Long,
    cause: Throwable? = null,
) : ScriptException("脚本执行超时（${timeoutMs}ms）", cause)

/** 调用方协程被取消（非 stop/超时）。 */
class ScriptCancelledException(cause: Throwable? = null) :
    ScriptException("脚本执行已取消", cause)

/** 未经过 stop 标志、也没有超时配置时的宿主中断。 */
class ScriptInterruptedException(cause: Throwable? = null) :
    ScriptException("脚本被宿主中断", cause)

/**
 * JS 语法/运行时错误、OOM 等 QuickJS 评估失败。
 * [stack]、[fileName]、[lineNumber]、[columnNumber] 取自 QuickJsException 的结构化字段。
 */
class ScriptEvaluationException(
    message: String,
    val stack: String?,
    val fileName: String?,
    val lineNumber: Int?,
    val columnNumber: Int?,
    cause: Throwable? = null,
) : ScriptException(message, cause)

/** 引擎已关闭后继续调用。 */
class ScriptEngineClosedException : IllegalStateException("QuickJS 引擎已关闭")

/** 非预期的引擎内部错误。 */
class ScriptInternalException(message: String, cause: Throwable? = null) :
    ScriptException(message, cause)

/**
 * 将 quickjs-kt / 协程异常映射为 ScriptLite 的类型化异常。
 * 仅依据类型和宿主标志判断，不读取 message 文本。
 */
internal fun Throwable.toScriptException(
    stopRequested: Boolean,
    timeoutMs: Long,
    timedOut: Boolean,
): ScriptException {
    if (this is ScriptException) return this
    return when {
        timedOut || this is TimeoutCancellationException -> ScriptTimeoutException(timeoutMs, this)
        this is QuickJsInterruptedException -> when {
            stopRequested -> ScriptStoppedException(this)
            timeoutMs > 0 -> ScriptTimeoutException(timeoutMs, this)
            else -> ScriptInterruptedException(this)
        }
        this is CancellationException -> if (stopRequested) ScriptStoppedException(this) else ScriptCancelledException(this)
        this is QuickJsException -> ScriptEvaluationException(
            message = message ?: "JavaScript 执行失败",
            stack = stack,
            fileName = fileName,
            lineNumber = lineNumber,
            columnNumber = columnNumber,
            cause = this,
        )
        else -> ScriptInternalException("脚本引擎内部错误：${this::class.java.simpleName}", this)
    }
}
