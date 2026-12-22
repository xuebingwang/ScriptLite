package com.scriptlite.spike.t20

import android.accessibilityservice.AccessibilityService
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.ScriptAccessibilityService
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

/** 正常服务：使用 core-a11y 正式配置，走真实系统 takeScreenshot。 */
class T20Service : ScriptAccessibilityService()

/** 配置无效服务：使用缺少 canTakeScreenshot 的 XML，验证 CONFIG_INVALID / SCREENSHOT_CONFIG_INVALID。 */
class T20InvalidService : ScriptAccessibilityService()

/**
 * 故障注入服务：配置合法，但吞掉 takeScreenshot 请求且永不回调，
 * 用于在真机上稳定触发 SCREENSHOT_TIMEOUT 与“等待期间服务断开”。
 */
class T20TimeoutService : ScriptAccessibilityService() {
    companion object {
        val invocationCount = AtomicLong(0L)
    }

    override fun takeScreenshot(
        displayId: Int,
        executor: Executor,
        callback: AccessibilityService.TakeScreenshotCallback,
    ) {
        invocationCount.incrementAndGet()
        AccessibilityLog.w("demo fault: timeout service swallowed takeScreenshot(displayId=$displayId)")
    }
}

/**
 * 故障注入服务：配置合法，在系统截图调用边界模拟系统拒绝：
 * - 默认通过 executor 回调 onFailure(ERROR_TAKE_SCREENSHOT_SECURE_WINDOW=6)；
 * - [simulateSecurityException] 为 true 时直接抛出 SecurityException。
 */
class T20FailureService : ScriptAccessibilityService() {
    companion object {
        val invocationCount = AtomicLong(0L)

        @Volatile
        var simulateSecurityException: Boolean = false

        @Volatile
        var simulatedErrorCode: Int = AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
    }

    override fun takeScreenshot(
        displayId: Int,
        executor: Executor,
        callback: AccessibilityService.TakeScreenshotCallback,
    ) {
        invocationCount.incrementAndGet()
        if (simulateSecurityException) {
            AccessibilityLog.w("demo fault: failure service throws SecurityException")
            throw SecurityException("模拟系统拒绝截图：未授予截图能力")
        }
        val code = simulatedErrorCode
        AccessibilityLog.w("demo fault: failure service invokes onFailure(errorCode=$code)")
        executor.execute { callback.onFailure(code) }
    }
}
