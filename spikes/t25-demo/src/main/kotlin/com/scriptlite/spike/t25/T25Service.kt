package com.scriptlite.spike.t25

import com.scriptlite.a11y.ScriptAccessibilityService

/** T25 验收服务：走真实系统 takeScreenshot，用于验证 T21 缓存帧 → PixelBufferCache → findImage 产品链路。 */
class T25Service : ScriptAccessibilityService()
