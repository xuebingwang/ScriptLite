package com.scriptlite.spike.t22

import com.scriptlite.a11y.ScriptAccessibilityService

/** T22 验收服务：走真实系统 takeScreenshot，用于验证缓存帧交给 PixelBuffer 的借用/回收语义。 */
class T22Service : ScriptAccessibilityService()
