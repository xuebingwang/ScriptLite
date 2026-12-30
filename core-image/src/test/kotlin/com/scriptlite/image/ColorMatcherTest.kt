package com.scriptlite.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorMatcherTest {
    private fun rgb(r: Int, g: Int, b: Int): Int = (r shl 16) or (g shl 8) or b
    private fun argb(r: Int, g: Int, b: Int, a: Int): Int = (a shl 24) or rgb(r, g, b)
    private fun all(size: Int, color: Int): IntArray = IntArray(size) { color }

    @Test
    fun defaultsStayCompatible() {
        assertEquals(10, ColorMatcher.DEFAULT_THRESHOLD)
        assertEquals(ColorMatchAlgorithm.CHANNEL_TOLERANCE, ColorMatcher.DEFAULT_ALGORITHM)
        assertEquals(1000, ColorMatcher.DEFAULT_MAX_RESULTS)
        assertEquals(10.0, ColorMatchConfig().threshold, 0.0)
        assertEquals(ColorMatchAlgorithm.CHANNEL_TOLERANCE, ColorMatchConfig().algorithm)
    }

    @Test
    fun channelToleranceBoundaryIsInclusiveAndFractionalThresholdFloors() {
        val target = rgb(100, 100, 100)
        val over = rgb(111, 100, 100) // max diff 11
        val edge = rgb(110, 90, 110) // channel diffs 10, -10, 10
        val exact = rgb(100, 100, 100)
        val buffer = PixelBuffer.fromPixels(3, 1, intArrayOf(over, edge, exact))
        val region = PixelRegion(0, 0, 3, 1)

        val cfg10 = ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 10.0)
        val hit = ColorMatcher.findColorInRegion(buffer, target, region, cfg10)!!
        assertEquals(1, hit.x)
        assertEquals(0, hit.y)
        assertEquals(1f - 10f / 255f, hit.score, 1e-6f)
        assertTrue(ColorMatcher.matches(edge, target, cfg10))
        assertFalse(ColorMatcher.matches(over, target, cfg10))

        // 搜索实现按 floor(threshold) 比较整数通道差，小数阈值不改变既有语义。
        val fractional = ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 10.9)
        assertEquals(1, ColorMatcher.findColorInRegion(buffer, target, region, fractional)!!.x)
        val below = ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 9.999)
        assertEquals(2, ColorMatcher.findColorInRegion(buffer, target, region, below)!!.x)
        assertFalse(ColorMatcher.matches(edge, target, below))

        // 反向差值同样按绝对值判断边界（-10 通过，-11 不通过）。
        assertTrue(ColorMatcher.matches(rgb(90, 90, 90), target, cfg10))
        assertFalse(ColorMatcher.matches(rgb(89, 100, 100), target, cfg10))
    }

    @Test
    fun euclideanBoundaryIsInclusiveAndOverFails() {
        val target = rgb(0, 0, 0)
        val distance5 = rgb(3, 4, 0)
        val distanceOver = rgb(3, 4, 1)
        val buffer = PixelBuffer.fromPixels(2, 1, intArrayOf(distance5, distanceOver))
        val region = PixelRegion(0, 0, 2, 1)
        val at5 = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, 5.0)
        val below5 = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, 4.999)

        val hit = ColorMatcher.findColorInRegion(buffer, target, region, at5)!!
        assertEquals(0, hit.x)
        assertEquals((1.0 - 5.0 / ColorMatcher.MAX_EUCLIDEAN_DISTANCE).toFloat(), hit.score, 1e-6f)
        assertTrue(ColorMatcher.matches(distance5, target, at5))
        assertFalse(ColorMatcher.matches(distanceOver, target, at5))
        assertNull(ColorMatcher.findColorInRegion(buffer, target, region, below5))
        // 0 阈值只接受完全相同的 RGB。
        assertTrue(ColorMatcher.matches(target, target, ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, 0.0)))
        assertFalse(ColorMatcher.matches(rgb(1, 0, 0), target, ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, 0.0)))
    }

    @Test
    fun similarityPercentBoundaryAndExactMatch() {
        val target = rgb(0, 0, 0)
        val exact = rgb(0, 0, 0)
        val diff1 = rgb(1, 0, 0)
        val distance5 = rgb(3, 4, 0)
        val over5 = rgb(4, 4, 0) // 距离 sqrt(32) ≈ 5.657
        val buffer = PixelBuffer.fromPixels(2, 1, intArrayOf(over5, distance5))
        val region = PixelRegion(0, 0, 2, 1)

        val similarityOf5 = (1.0 - 5.0 / ColorMatcher.MAX_EUCLIDEAN_DISTANCE) * 100.0
        val pass = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, similarityOf5)
        val fail = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, similarityOf5 + 0.01)
        assertEquals(1, ColorMatcher.findColorInRegion(buffer, target, region, pass)!!.x)
        assertNull(ColorMatcher.findColorInRegion(buffer, target, region, fail))

        val exactOnly = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, 100.0)
        assertTrue(ColorMatcher.matches(exact, target, exactOnly))
        assertFalse(ColorMatcher.matches(diff1, target, exactOnly))
        assertTrue(ColorMatcher.matches(rgb(255, 255, 255), target, ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, 0.0)))
    }

    @Test
    fun alphaChannelIsIgnored() {
        val fullyTransparent = argb(10, 20, 30, 0)
        val opaque = argb(10, 20, 30, 255)
        val buffer = PixelBuffer.fromPixels(1, 1, intArrayOf(fullyTransparent))
        val cfg = ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 0.0)
        assertTrue(ColorMatcher.matches(fullyTransparent, opaque, cfg))
        val hit = ColorMatcher.findColorInRegion(buffer, opaque, PixelRegion(0, 0, 1, 1), cfg)!!
        assertEquals(1f, hit.score, 0f)
    }

    @Test
    fun regionIsClippedAndCoordinatesRemainAbsolute() {
        val target = rgb(200, 50, 20)
        val background = rgb(0, 0, 0)
        val pixels = all(4 * 4, background)
        pixels[0] = target
        pixels[2 + 2 * 4] = target
        val buffer = PixelBuffer.fromPixels(4, 4, pixels)

        val clippedLeftTop = ColorMatcher.findColorInRegion(
            buffer, target, PixelRegion(-5, -5, 3, 3),
        )!!
        assertEquals(0, clippedLeftTop.x)
        assertEquals(0, clippedLeftTop.y)

        val clippedRight = ColorMatcher.findColorInRegion(
            buffer, target, PixelRegion(2, 1, 100, 100),
        )!!
        assertEquals(2, clippedRight.x)
        assertEquals(2, clippedRight.y)

        val excluded = ColorMatcher.findColorInRegion(
            buffer, target, PixelRegion(0, 0, 2, 2),
        )
        assertEquals(0, excluded!!.x)

        val stats = ColorSearchStats()
        val empty = assertThrows(IllegalArgumentException::class.java) {
            ColorMatcher.findColorInRegion(buffer, target, PixelRegion(2, 2, 2, 4), stats = stats)
        }
        assertTrue(empty.message!!.contains("region 为空"))
        assertNotNull(stats.parameterError)
        assertNull(stats.searchedRegion)
        assertEquals(0L, stats.scannedPixels)

        val statsOutside = ColorSearchStats()
        val outside = assertThrows(IllegalArgumentException::class.java) {
            ColorMatcher.findColorInRegion(buffer, target, PixelRegion(10, 10, 20, 20), stats = statsOutside)
        }
        assertTrue(outside.message!!.contains("完全超出图像范围"))
        assertNotNull(statsOutside.parameterError)
        assertNull(statsOutside.searchedRegion)
    }

    @Test
    fun stridePaddingIsNotScanned() {
        val target = rgb(200, 10, 10)
        val stride = 5
        val pixels = IntArray(stride * 2) { rgb(1, 1, 1) }
        // 行尾 padding 全部涂成目标色，若错误按紧凑布局扫描会误命中。
        for (x in 2 until stride) {
            pixels[x] = target
            pixels[stride + x] = target
        }
        val buffer = PixelBuffer.wrap(2, 2, pixels, stride)
        val region = PixelRegion(0, 0, 2, 2)
        val stats = ColorSearchStats()
        assertNull(ColorMatcher.findColorInRegion(buffer, target, region, stats = stats))
        assertEquals(4L, stats.scannedPixels)
        assertEquals(0, stats.hitCount)

        pixels[1 + stride] = target
        val hit = ColorMatcher.findColorInRegion(buffer, target, region)!!
        assertEquals(1, hit.x)
        assertEquals(1, hit.y)
    }

    @Test
    fun findAllColorsIsRowMajorAndHonorsMaxResults() {
        val target = rgb(5, 6, 7)
        val buffer = PixelBuffer.fromPixels(2, 2, all(4, target))
        val region = PixelRegion(0, 0, 2, 2)

        val stats = ColorSearchStats()
        val limited = ColorMatcher.findAllColorsInRegion(buffer, target, region, maxResults = 3, stats = stats)
        assertEquals(listOf(0 to 0, 1 to 0, 0 to 1), limited.map { it.x to it.y })
        assertEquals(3, stats.hitCount)
        assertEquals(3L, stats.scannedPixels)
        assertTrue(stats.resultLimitReached)

        val statsAll = ColorSearchStats()
        val unlimited = ColorMatcher.findAllColorsInRegion(buffer, target, region, maxResults = 0, stats = statsAll)
        assertEquals(4, unlimited.size)
        assertEquals(4, statsAll.hitCount)
        assertFalse(statsAll.resultLimitReached)

        val statsNegative = ColorSearchStats()
        val error = assertThrows(IllegalArgumentException::class.java) {
            ColorMatcher.findAllColorsInRegion(buffer, target, region, maxResults = -1, stats = statsNegative)
        }
        assertTrue(error.message!!.contains("maxResults 不能为负"))
        assertNotNull(statsNegative.parameterError)
        assertNull(statsNegative.searchedRegion)
    }

    @Test
    fun stopSignalInterruptsBeforeAndDuringScan() {
        val target = rgb(200, 100, 50)
        val background = rgb(0, 0, 0)
        val pixels = intArrayOf(background, background, target, target)
        val buffer = PixelBuffer.fromPixels(2, 2, pixels)
        val region = PixelRegion(0, 0, 2, 2)

        val immediate = ColorMatcher.findColorInRegion(
            buffer, target, region, stopRequested = { true },
        )
        assertNull(immediate)

        var checks = 0
        val stats = ColorSearchStats()
        val stoppedAtSecondRow = ColorMatcher.findAllColorsInRegion(
            buffer = buffer,
            color = target,
            region = region,
            stats = stats,
            stopRequested = { ++checks >= 2 },
        )
        assertTrue(stoppedAtSecondRow.isEmpty())
        assertEquals(2L, stats.scannedPixels)
        assertEquals(0, stats.hitCount)
    }

    @Test
    fun regionLimitsAndInvalidConfigRejectBeforeScanning() {
        val target = rgb(1, 2, 3)
        val buffer = PixelBuffer.fromPixels(4, 4, all(16, target))
        val region = PixelRegion(0, 0, 4, 4)

        val stats = ColorSearchStats()
        val tooLarge = assertThrows(IllegalArgumentException::class.java) {
            ColorMatcher.findColorInRegion(
                buffer, target, region, stats = stats,
                limits = RegionLimitConfig(maxScanPixels = 15),
            )
        }
        assertTrue(tooLarge.message!!.contains("超过单次扫描上限"))
        assertTrue(stats.rejected)
        assertNotNull(stats.parameterError)
        assertNull(stats.searchedRegion)
        assertEquals(0L, stats.scannedPixels)

        val statsMin = ColorSearchStats()
        val tooSmall = assertThrows(IllegalArgumentException::class.java) {
            ColorMatcher.findColorInRegion(
                buffer, target, PixelRegion(0, 0, 1, 4), stats = statsMin,
                limits = RegionLimitConfig(minWidth = 2),
            )
        }
        assertTrue(tooSmall.message!!.contains("小于最小区域"))
        assertTrue(statsMin.rejected)

        val statsBadLimits = ColorSearchStats()
        assertThrows(IllegalArgumentException::class.java) {
            ColorMatcher.findColorInRegion(
                buffer, target, region, stats = statsBadLimits,
                limits = RegionLimitConfig(maxScanPixels = 0),
            )
        }
        assertTrue(statsBadLimits.parameterError!!.contains("maxScanPixels"))
        assertFalse(statsBadLimits.rejected)

        val invalidConfigs = listOf(
            ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, -0.1),
            ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 255.1),
            ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, Double.NaN),
            ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, -1.0),
            ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, ColorMatcher.MAX_EUCLIDEAN_DISTANCE + 0.001),
            ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, Double.POSITIVE_INFINITY),
            ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, -0.1),
            ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, 100.1),
        )
        invalidConfigs.forEach { cfg ->
            val s = ColorSearchStats()
            assertThrows(IllegalArgumentException::class.java) {
                ColorMatcher.findColorInRegion(buffer, target, region, cfg, s)
            }
            assertNotNull(s.parameterError)
            assertNull(s.searchedRegion)
            assertThrows(IllegalArgumentException::class.java) {
                ColorMatcher.matches(target, target, cfg)
            }
        }
    }

    @Test
    fun releasedBufferRaisesIllegalStateAndRecordsStatsError() {
        val target = rgb(1, 2, 3)
        val buffer = PixelBuffer.fromPixels(2, 2, all(4, target))
        buffer.release()
        val stats = ColorSearchStats()
        assertThrows(IllegalStateException::class.java) {
            ColorMatcher.findColorInRegion(buffer, target, PixelRegion(0, 0, 2, 2), stats = stats)
        }
        assertNotNull(stats.parameterError)
        assertNull(stats.searchedRegion)
        assertEquals(0, stats.hitCount)
    }

    @Test
    fun similarityScoreMatchesDocumentedFormula() {
        assertEquals(1f, ColorMatcher.similarityScore(rgb(50, 60, 70), rgb(50, 60, 70)), 0f)
        assertEquals(0f, ColorMatcher.similarityScore(rgb(255, 0, 0), rgb(0, 255, 0), ColorMatchAlgorithm.CHANNEL_TOLERANCE), 0f)
        assertEquals(
            (1.0 - 255.0 / ColorMatcher.MAX_EUCLIDEAN_DISTANCE).toFloat(),
            ColorMatcher.similarityScore(rgb(255, 0, 0), rgb(0, 0, 0), ColorMatchAlgorithm.EUCLIDEAN_DISTANCE),
            1e-6f,
        )
    }
}
