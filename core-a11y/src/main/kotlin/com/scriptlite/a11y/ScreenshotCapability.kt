package com.scriptlite.a11y

import android.os.Build

/**
 * 截图能力的系统版本边界：Android 11（API 30 / [Build.VERSION_CODES.R]）起提供
 * `AccessibilityService.takeScreenshot()`。
 *
 * 工程 minSdk 下调到 29（Android 10）后，API 29 设备不能静默失败或只返回模糊错误，
 * 所有截图入口都应通过本对象给出明确的“需 Android 11+”提示。
 */
object ScreenshotCapability {
    /** `AccessibilityService.takeScreenshot()` 的最低 API（Android 11 = API 30）。 */
    const val MIN_API: Int = Build.VERSION_CODES.R

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= MIN_API

    /** 面向用户的统一提示文案（同时用于页面提示与脚本错误信息）。 */
    fun unsupportedMessage(): String =
        "截图功能需 Android 11+（当前系统 API ${Build.VERSION.SDK_INT}），本机无法使用截图、找图与找色"
}
