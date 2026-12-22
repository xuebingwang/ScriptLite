package com.scriptlite.a11y

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class AccessibilityNotConnectedException : IllegalStateException("无障碍服务未连接")

/** 服务已连接但配置缺失/未授予截图能力（T10 新增错误路径）。 */
class AccessibilityConfigException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

class ScreenshotTimeoutException(timeoutMs: Long) : IllegalStateException("截图超时（${timeoutMs}ms）")

class ScreenshotFailedException(val errorCode: Int, cause: Throwable? = null) :
    IllegalStateException("截图失败，errorCode=$errorCode", cause)

/**
 * 保留原有最小同步截图 API（E2E 门槛 / T10 验收 / 现有调用方兼容）。
 *
 * T20 起内部委托给 [ScreenshotProvider] 的正式异步封装，共享平台节流、队列、错误码、连续失败熔断、
 * T10 状态快照与日志；本对象只做“后台线程阻塞等待 + 映射回原有异常类型”。
 *
 * 约束：
 * - **只能在后台线程调用**（主线程调用会立即抛出 [IllegalStateException]，避免等待主线程回调造成死锁）；
 * - [timeoutMs] 为从调用起算的总超时（包含等待节流配额与系统回调）；
 * - 返回的 Bitmap 归调用方所有，需自行 recycle；
 * - 错误码统一来自 [AccessibilityErrorCode]，异常映射：
 *   [AccessibilityNotConnectedException]（NOT_CONNECTED）、[AccessibilityConfigException]
 *   （SCREENSHOT_CONFIG_INVALID）、[ScreenshotTimeoutException]（SCREENSHOT_TIMEOUT）、
 *   [ScreenshotFailedException]（SCREENSHOT_FAILED，携带系统原始 errorCode）。
 */
object AccessibilityScreenshot {
    private const val ERROR_INTERNAL = AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR

    fun capture(timeoutMs: Long = ScreenshotProvider.DEFAULT_TIMEOUT_MS): Bitmap {
        require(timeoutMs > 0L) { "timeoutMs 必须大于 0: $timeoutMs" }
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "AccessibilityScreenshot.capture 是阻塞接口，只能在后台线程调用；主线程请使用 ScreenshotProvider.capture"
        }

        val latch = CountDownLatch(1)
        val outcomeRef = AtomicReference<ScreenshotOutcome?>()
        // 极端兜底超时后标记放弃：迟到的成功 Bitmap 必须回收，避免泄漏；迟到的失败不再重复计数。
        val abandoned = AtomicBoolean(false)
        val request = ScreenshotProvider.capture(timeoutMs) { outcome ->
            if (!abandoned.get()) {
                outcomeRef.set(outcome)
                latch.countDown()
            } else if (outcome is ScreenshotOutcome.Success) {
                runCatching { outcome.bitmap.recycle() }
            }
        }

        val awaitMs = if (timeoutMs > Long.MAX_VALUE - 1_000L) Long.MAX_VALUE else timeoutMs + 1_000L
        if (!latch.await(awaitMs, TimeUnit.MILLISECONDS)) {
            // 正常情况下 ScreenshotProvider 会在 timeoutMs 时回调；仅主线程被极端阻塞时作为兜底。
            abandoned.set(true)
            request.cancel()
            val error = AccessibilityError(
                code = AccessibilityErrorCode.SCREENSHOT_TIMEOUT,
                message = "截图超时（${timeoutMs}ms，等待主线程回调超时）",
                atElapsedMs = SystemClock.elapsedRealtime(),
            )
            AccessibilityServiceStateStore.recordScreenshotFailure(
                error = error,
                attemptFailure = false,
                maxConsecutiveFailures = ScreenshotProvider.MAX_CONSECUTIVE_FAILURES,
                cooldownMs = ScreenshotProvider.FAILURE_COOLDOWN_MS,
            )
            AccessibilityLog.w("screenshot failed: code=SCREENSHOT_TIMEOUT timeoutMs=$timeoutMs")
            throw ScreenshotTimeoutException(timeoutMs)
        }

        return when (val outcome = outcomeRef.get()) {
            is ScreenshotOutcome.Success -> outcome.bitmap
            is ScreenshotOutcome.Failure -> throw outcome.toLegacyException(timeoutMs)
            null -> {
                val failure = ScreenshotFailedException(ERROR_INTERNAL)
                AccessibilityServiceStateStore.recordScreenshotFailure(
                    error = AccessibilityError(
                        code = AccessibilityErrorCode.SCREENSHOT_FAILED,
                        message = "截图失败（errorCode=$ERROR_INTERNAL）: 回调未返回结果",
                        atElapsedMs = SystemClock.elapsedRealtime(),
                    ),
                    attemptFailure = false,
                    maxConsecutiveFailures = ScreenshotProvider.MAX_CONSECUTIVE_FAILURES,
                    cooldownMs = ScreenshotProvider.FAILURE_COOLDOWN_MS,
                )
                AccessibilityLog.w("screenshot failed: code=SCREENSHOT_FAILED errorCode=$ERROR_INTERNAL")
                throw failure
            }
        }
    }

    private fun ScreenshotOutcome.Failure.toLegacyException(timeoutMs: Long): Throwable {
        return when (error.code) {
            AccessibilityErrorCode.NOT_CONNECTED -> AccessibilityNotConnectedException()
            AccessibilityErrorCode.CONFIG_MISSING,
            AccessibilityErrorCode.CONFIG_INCOMPLETE,
            AccessibilityErrorCode.SCREENSHOT_CONFIG_INVALID -> AccessibilityConfigException(error.message)
            AccessibilityErrorCode.SCREENSHOT_TIMEOUT -> ScreenshotTimeoutException(timeoutMs)
            else -> ScreenshotFailedException(platformErrorCode ?: ERROR_INTERNAL)
        }
    }
}
