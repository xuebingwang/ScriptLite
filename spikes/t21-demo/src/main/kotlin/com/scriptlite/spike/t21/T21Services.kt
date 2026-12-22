package com.scriptlite.spike.t21

import android.accessibilityservice.AccessibilityService
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.ScriptAccessibilityService
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

/**
 * T21 验收服务：默认走真实系统 takeScreenshot；[failMode] 为 true 时在系统截图边界模拟
 * onFailure(ERROR_TAKE_SCREENSHOT_SECURE_WINDOW=6)，用于在保持连接/缓存不失效的情况下验证
 * 失败回退与连续失败熔断/冷却拒绝。
 */
class T21Service : ScriptAccessibilityService() {
    companion object {
        val invocationCount = AtomicLong(0L)

        @Volatile
        var failMode: Boolean = false

        @Volatile
        var simulatedErrorCode: Int = AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
    }

    override fun takeScreenshot(
        displayId: Int,
        executor: Executor,
        callback: AccessibilityService.TakeScreenshotCallback,
    ) {
        invocationCount.incrementAndGet()
        if (failMode) {
            val code = simulatedErrorCode
            AccessibilityLog.w("demo fault: T21 service simulates onFailure(errorCode=$code)")
            executor.execute { callback.onFailure(code) }
        } else {
            super.takeScreenshot(displayId, executor, callback)
        }
    }
}
