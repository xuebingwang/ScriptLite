package com.scriptlite.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotCapabilityTest {
    @Test
    fun api30IsMinimumSupportedBoundary() {
        assertEquals(30, ScreenshotCapability.MIN_API)
        assertFalse(ScreenshotCapability.isSupported(29))
        assertTrue(ScreenshotCapability.isSupported(30))
        assertTrue(ScreenshotCapability.isSupported(37))
    }

    @Test
    fun unsupportedMessageIncludesAndroid11RequirementAndApiLevel() {
        val api29 = ScreenshotCapability.unsupportedMessage(29)
        assertTrue(api29.contains("需 Android 11+"))
        assertTrue(api29.contains("当前系统 API 29"))
        assertTrue(api29.contains("本机无法使用截图、找图与找色"))
        assertEquals(api29, ScreenshotCapability.unsupportedMessage(29))
        assertFalse(api29 == ScreenshotCapability.unsupportedMessage(28))
    }
}
