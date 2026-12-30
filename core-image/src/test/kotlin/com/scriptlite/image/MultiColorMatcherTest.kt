package com.scriptlite.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class MultiColorMatcherTest {
    private fun rgb(r: Int, g: Int, b: Int): Int = (r shl 16) or (g shl 8) or b

    private val black = rgb(0, 0, 0)

    @Test
    fun defaultsAndOffsetCapStayCompatible() {
        assertEquals(8, MultiColorMatcher.MAX_OFFSETS)
        assertEquals(10, MultiColorMatcher.DEFAULT_THRESHOLD)
        assertEquals(8, ColorOffset(0, 0, 0).copy().let { MultiColorMatcher.MAX_OFFSETS })
    }

    @Test
    fun eightOffsetsMatchAndNineOffsetsAreRejected() {
        val width = 5
        val pixels = IntArray(width * width) { black }
        val base = rgb(200, 0, 0)
        pixels[2 + 2 * width] = base
        val positions = listOf(
            1 to 0, 2 to 0, 0 to 1, 1 to 1, 2 to 1, 0 to 2, 1 to 2, 2 to 2,
        )
        val offsets = positions.mapIndexed { index, (dx, dy) ->
            val color = rgb(10 + index, 20 + index, 30 + index)
            pixels[(2 + dx) + (2 + dy) * width] = color
            ColorOffset(dx, dy, color)
        }
        val buffer = PixelBuffer.fromPixels(width, width, pixels)
        val stats = MultiColorSearchStats()
        val hit = MultiColorMatcher.findMultiColorInRegion(
            buffer, base, offsets, PixelRegion(0, 0, width, width),
            stats = stats,
        )!!
        assertEquals(2, hit.x)
        assertEquals(2, hit.y)
        assertEquals(1f, hit.score, 0f)
        assertEquals(8, stats.offsetCount)
        assertEquals(1L, stats.baseCandidates)
        assertEquals(8L, stats.offsetChecks)
        assertEquals(1, stats.hitCount)
        assertEquals(13L, stats.scannedPixels)

        val statsTooMany = MultiColorSearchStats()
        val error = assertThrows(IllegalArgumentException::class.java) {
            MultiColorMatcher.findMultiColorInRegion(
                buffer, base, offsets + ColorOffset(3, 3, base),
                PixelRegion(0, 0, width, width), stats = statsTooMany,
            )
        }
        assertTrue(error.message!!.contains("偏移点数量不能超过 8"))
        assertNotNull(statsTooMany.parameterError)
        assertNull(statsTooMany.searchedRegion)
        assertEquals(9, statsTooMany.offsetCount)
    }

    @Test
    fun zeroOffsetsOnlyRequiresBaseColor() {
        val base = rgb(12, 34, 56)
        val buffer = PixelBuffer.fromPixels(2, 1, intArrayOf(black, base))
        val stats = MultiColorSearchStats()
        val hit = MultiColorMatcher.findMultiColorInRegion(
            buffer, base, emptyList(), PixelRegion(0, 0, 2, 1), stats = stats,
        )!!
        assertEquals(1, hit.x)
        assertEquals(0, hit.y)
        assertEquals(0, stats.offsetCount)
        assertEquals(0L, stats.offsetChecks)
        assertEquals(1L, stats.baseCandidates)
    }

    @Test
    fun offsetOutsideImageFailsCandidateWhileOffsetOutsideRegionIsAllowed() {
        val width = 4
        val pixels = IntArray(width * width) { black }
        val base = rgb(200, 0, 0)
        val green = rgb(0, 200, 0)
        val blue = rgb(0, 0, 200)
        pixels[0 + 0 * width] = base
        pixels[1 + 1 * width] = base
        pixels[0 + 1 * width] = green
        pixels[1 + 0 * width] = blue
        val offsets = listOf(
            ColorOffset(-1, 0, green),
            ColorOffset(0, -1, blue),
        )
        val buffer = PixelBuffer.fromPixels(width, width, pixels)

        val fullStats = MultiColorSearchStats()
        val fullHit = MultiColorMatcher.findMultiColorInRegion(
            buffer, base, offsets, PixelRegion(0, 0, 4, 4), stats = fullStats,
        )!!
        // (0,0) 的偏移点 (-1,0) 越出源图仅令该候选失败；随后 (1,1) 命中。
        assertEquals(1, fullHit.x)
        assertEquals(1, fullHit.y)
        assertEquals(2L, fullStats.baseCandidates)
        assertEquals(3L, fullStats.offsetChecks)
        assertEquals(1, fullStats.hitCount)

        // region 从 (1,1) 开始，但偏移点允许落在 region 外（仍在源图内）。
        val regionStats = MultiColorSearchStats()
        val regionHit = MultiColorMatcher.findMultiColorInRegion(
            buffer, base, offsets, PixelRegion(1, 1, 4, 4), stats = regionStats,
        )!!
        assertEquals(1, regionHit.x)
        assertEquals(1, regionHit.y)
        assertEquals(1L, regionStats.baseCandidates)
        assertEquals(2L, regionStats.offsetChecks)
        assertEquals(1L, regionStats.scannedPixels)
    }

    @Test
    fun regionClipAbsoluteCoordinatesAndStrideAreHonored() {
        val width = 3
        val height = 3
        val stride = 6
        val pixels = IntArray(stride * height) { black }
        val base = rgb(200, 0, 0)
        val green = rgb(0, 200, 0)
        // 行尾 padding 放干扰图案，必须被 stride 跳过。
        for (y in 0 until height) {
            pixels[y * stride + 3] = base
            pixels[y * stride + 4] = green
            pixels[y * stride + 5] = base
        }
        pixels[2 + 1 * stride] = base
        pixels[2 + 2 * stride] = green
        val buffer = PixelBuffer.wrap(width, height, pixels, stride)
        val offsets = listOf(ColorOffset(0, 1, green))

        val stats = MultiColorSearchStats()
        val hit = MultiColorMatcher.findMultiColorInRegion(
            buffer, base, offsets, PixelRegion(-5, -5, 100, 100), stats = stats,
        )!!
        assertEquals(2, hit.x)
        assertEquals(1, hit.y)
        assertEquals(6L, stats.scannedPixels)
        assertEquals(1L, stats.baseCandidates)
        assertEquals(1L, stats.offsetChecks)

        assertNull(
            MultiColorMatcher.findMultiColorInRegion(
                buffer, base, offsets, PixelRegion(0, 0, 2, 3),
            ),
        )

        val emptyStats = MultiColorSearchStats()
        val empty = assertThrows(IllegalArgumentException::class.java) {
            MultiColorMatcher.findMultiColorInRegion(
                buffer, base, offsets, PixelRegion(1, 1, 1, 3), stats = emptyStats,
            )
        }
        assertTrue(empty.message!!.contains("region 为空"))
        assertNotNull(emptyStats.parameterError)
        assertNull(emptyStats.searchedRegion)

        val outsideStats = MultiColorSearchStats()
        assertThrows(IllegalArgumentException::class.java) {
            MultiColorMatcher.findMultiColorInRegion(
                buffer, base, offsets, PixelRegion(10, 10, 20, 20), stats = outsideStats,
            )
        }
        assertTrue(outsideStats.parameterError!!.contains("完全超出图像范围"))
        assertNull(outsideStats.searchedRegion)
    }

    @Test
    fun thresholdAlgorithmsUseSameBoundarySemanticsAsColorMatcher() {
        val firstColor = rgb(100, 100, 100)
        val basePixel = rgb(110, 110, 110) // channel diff 10, euclidean sqrt(300)
        val offsetPixel = rgb(0, 0, 0)
        val buffer = PixelBuffer.fromPixels(2, 1, intArrayOf(basePixel, offsetPixel))
        val region = PixelRegion(0, 0, 2, 1)
        val offsets = listOf(ColorOffset(1, 0, offsetPixel))

        val channelPass = ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 10.0)
        val channelFail = ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 9.999)
        val stats = MultiColorSearchStats()
        val hit = MultiColorMatcher.findMultiColorInRegion(
            buffer, firstColor, offsets, region, channelPass, stats,
        )!!
        assertEquals(0, hit.x)
        assertEquals(ColorMatcher.similarityScore(basePixel, firstColor, ColorMatchAlgorithm.CHANNEL_TOLERANCE), hit.score, 0f)
        assertEquals(ColorMatchAlgorithm.CHANNEL_TOLERANCE, stats.algorithm)
        assertEquals(10.0, stats.threshold, 0.0)
        assertNull(
            MultiColorMatcher.findMultiColorInRegion(buffer, firstColor, offsets, region, channelFail),
        )

        val distance = sqrt(300.0)
        val euclideanPass = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, distance)
        val euclideanFail = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, distance - 0.001)
        assertEquals(
            0,
            MultiColorMatcher.findMultiColorInRegion(buffer, firstColor, offsets, region, euclideanPass)!!.x,
        )
        assertNull(
            MultiColorMatcher.findMultiColorInRegion(buffer, firstColor, offsets, region, euclideanFail),
        )

        val similarity = (1.0 - distance / ColorMatcher.MAX_EUCLIDEAN_DISTANCE) * 100.0
        val similarityPass = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, similarity)
        val similarityFail = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, similarity + 0.01)
        assertEquals(
            0,
            MultiColorMatcher.findMultiColorInRegion(buffer, firstColor, offsets, region, similarityPass)!!.x,
        )
        assertNull(
            MultiColorMatcher.findMultiColorInRegion(buffer, firstColor, offsets, region, similarityFail),
        )
    }

    @Test
    fun offsetMismatchShortCircuitsAndStopSignalInterrupts() {
        val base = rgb(200, 0, 0)
        val blue = rgb(0, 0, 200)
        val offsets = listOf(ColorOffset(1, 0, rgb(0, 200, 0)), ColorOffset(2, 0, blue))
        val buffer = PixelBuffer.fromPixels(3, 1, intArrayOf(base, blue, black))
        val stats = MultiColorSearchStats()
        assertNull(
            MultiColorMatcher.findMultiColorInRegion(
                buffer, base, offsets, PixelRegion(0, 0, 3, 1), stats = stats,
            ),
        )
        assertEquals(3L, stats.scannedPixels)
        assertEquals(1L, stats.baseCandidates)
        assertEquals(1L, stats.offsetChecks)
        assertEquals(0, stats.hitCount)

        var checks = 0
        val interruptedStats = MultiColorSearchStats()
        assertNull(
            MultiColorMatcher.findMultiColorInRegion(
                buffer = PixelBuffer.fromPixels(
                    2, 2,
                    intArrayOf(black, black, base, rgb(0, 200, 0)),
                ),
                firstColor = base,
                offsets = listOf(ColorOffset(1, 0, rgb(0, 200, 0))),
                region = PixelRegion(0, 0, 2, 2),
                stats = interruptedStats,
                stopRequested = { ++checks >= 2 },
            ),
        )
        assertEquals(2L, interruptedStats.scannedPixels)
        assertEquals(0, interruptedStats.hitCount)

        assertNull(
            MultiColorMatcher.findMultiColorInRegion(
                buffer, base, offsets, PixelRegion(0, 0, 3, 1),
                stopRequested = { true },
            ),
        )
    }

    @Test
    fun regionLimitsRejectAndReleasedBufferRecordsError() {
        val base = rgb(1, 2, 3)
        val buffer = PixelBuffer.fromPixels(4, 4, IntArray(16) { base })
        val stats = MultiColorSearchStats()
        val error = assertThrows(IllegalArgumentException::class.java) {
            MultiColorMatcher.findMultiColorInRegion(
                buffer, base, emptyList(), PixelRegion(0, 0, 4, 4), stats = stats,
                limits = RegionLimitConfig(maxScanPixels = 15),
            )
        }
        assertTrue(error.message!!.contains("超过单次扫描上限"))
        assertTrue(stats.rejected)
        assertNotNull(stats.parameterError)
        assertNull(stats.searchedRegion)

        val badLimitsStats = MultiColorSearchStats()
        assertThrows(IllegalArgumentException::class.java) {
            MultiColorMatcher.findMultiColorInRegion(
                buffer, base, emptyList(), PixelRegion(0, 0, 4, 4), stats = badLimitsStats,
                limits = RegionLimitConfig(maxScanPixels = 0),
            )
        }
        assertTrue(badLimitsStats.parameterError!!.contains("maxScanPixels"))

        val invalidConfigStats = MultiColorSearchStats()
        assertThrows(IllegalArgumentException::class.java) {
            MultiColorMatcher.findMultiColorInRegion(
                buffer, base, emptyList(), PixelRegion(0, 0, 4, 4),
                config = ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 300.0),
                stats = invalidConfigStats,
            )
        }
        assertNotNull(invalidConfigStats.parameterError)

        buffer.release()
        val releasedStats = MultiColorSearchStats()
        assertThrows(IllegalStateException::class.java) {
            MultiColorMatcher.findMultiColorInRegion(
                buffer, base, emptyList(), PixelRegion(0, 0, 4, 4), stats = releasedStats,
            )
        }
        assertNotNull(releasedStats.parameterError)
        assertNull(releasedStats.searchedRegion)
        assertEquals(0, releasedStats.hitCount)
    }
}
