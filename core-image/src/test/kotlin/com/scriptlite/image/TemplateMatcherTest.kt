package com.scriptlite.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateMatcherTest {
    private fun gray(v: Int): Int =
        (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    private fun place(
        pixels: IntArray,
        destinationWidth: Int,
        destinationStride: Int,
        originX: Int,
        originY: Int,
        patternWidth: Int,
        patternHeight: Int,
        pattern: IntArray,
    ) {
        for (y in 0 until patternHeight) {
            for (x in 0 until patternWidth) {
                pixels[(originY + y) * destinationStride + originX + x] =
                    gray(pattern[y * patternWidth + x])
            }
        }
    }

    private val templateValues = intArrayOf(
        0, 50, 100, 150,
        200, 250, 10, 60,
        110, 160, 210, 20,
        70, 120, 170, 220,
    )

    private fun templateBuffer(): PixelBuffer =
        PixelBuffer.fromPixels(4, 4, IntArray(16) { gray(templateValues[it]) })

    private fun sourceWithTemplate(
        width: Int = 12,
        height: Int = 10,
        stride: Int = width,
        originX: Int = 5,
        originY: Int = 3,
        paddingValue: Int = 128,
    ): PixelBuffer {
        val pixels = IntArray(stride * height) { gray(paddingValue) }
        place(pixels, width, stride, originX, originY, 4, 4, templateValues)
        return PixelBuffer.wrap(width, height, pixels, stride)
    }

    @Test
    fun defaultsStayCompatible() {
        assertEquals(TemplateAlgorithm.NCC, TemplateMatcher.DEFAULT_ALGORITHM)
        assertEquals(0.90f, TemplateMatcher.DEFAULT_THRESHOLD, 0f)
        assertEquals(TemplateAlgorithm.NCC, ImageMatcher.DEFAULT_ALGORITHM)
        assertEquals(0.90f, ImageMatcher.DEFAULT_THRESHOLD, 0f)
        assertEquals(TemplateAlgorithm.NCC, TemplateMatchConfig().algorithm)
        assertEquals(0.90f, TemplateMatchConfig().threshold, 0f)
    }

    @Test
    fun nccFindsExactMatchWithStrideAndReturnsAbsoluteCoordinates() {
        val source = sourceWithTemplate(stride = 15, paddingValue = 0)
        val template = templateBuffer()
        val prepared = ImageMatcher.prepare(template)
        val stats = ImageSearchStats()
        val hit = ImageMatcher.findImageInRegion(
            prepared,
            source,
            PixelRegion(0, 0, 12, 10),
            TemplateMatchConfig(),
            stats,
        )!!
        assertEquals(5, hit.x)
        assertEquals(3, hit.y)
        assertEquals(4, hit.width)
        assertEquals(4, hit.height)
        assertEquals(1f, hit.score, 1e-5f)
        assertEquals(1, stats.hitCount)
        assertEquals(hit.score, stats.bestScore!!, 0f)
        assertEquals(120L, stats.searchedPixels)
        assertEquals(4, stats.templateWidth)
        assertEquals(4, stats.templateHeight)
        assertNotNull(stats.searchedRegion)
        assertNull(stats.parameterError)

        // region 部分越界时先裁剪到图像边界，返回坐标仍为源图绝对坐标。
        val hitClipped = ImageMatcher.findImageInRegion(
            prepared,
            source,
            PixelRegion(4, 2, 100, 100),
            TemplateMatchConfig(),
        )!!
        assertEquals(5, hitClipped.x)
        assertEquals(3, hitClipped.y)

        // region 合法且完整包含模板时仍可命中。
        val hitExactRegion = ImageMatcher.findImageInRegion(
            prepared,
            source,
            PixelRegion(5, 3, 12, 10),
            TemplateMatchConfig(),
        )!!
        assertEquals(5, hitExactRegion.x)
        assertEquals(3, hitExactRegion.y)
    }

    @Test
    fun nccThresholdBoundaryAndFlatTemplateBehavior() {
        val source = sourceWithTemplate()
        val prepared = ImageMatcher.prepare(templateBuffer())

        val exactAtOne = ImageMatcher.findImageInRegion(
            prepared,
            source,
            PixelRegion(0, 0, 12, 10),
            TemplateMatchConfig(TemplateAlgorithm.NCC, 1.0f),
        )
        assertNotNull(exactAtOne)
        assertEquals(5, exactAtOne!!.x)

        // 纯色源图不含模板结构，NCC 最佳窗口方差为 0 或分数低于 0.90，返回 null。
        val flatSource = PixelBuffer.fromPixels(8, 8, IntArray(64) { gray(128) })
        assertNull(
            ImageMatcher.findImageInRegion(
                prepared, flatSource, PixelRegion(0, 0, 8, 8), TemplateMatchConfig(),
            ),
        )

        val flatTemplate = PixelBuffer.fromPixels(4, 4, IntArray(16) { gray(77) })
        val flatPrepared = ImageMatcher.prepare(flatTemplate)
        assertNull(
            ImageMatcher.findImageInRegion(
                flatPrepared, source, PixelRegion(0, 0, 12, 10), TemplateMatchConfig(),
            ),
        )
    }

    @Test
    fun sadScoreIsExactAndThresholdIsInclusive() {
        // SAD: score = 1 - Σ|I-T| / (N*255)。模板全 0、源图两像素 255 -> score 恰好 0.5。
        val template = PixelBuffer.fromPixels(2, 2, IntArray(4) { gray(0) })
        val source = PixelBuffer.fromPixels(
            2, 2, intArrayOf(gray(255), gray(255), gray(0), gray(0)),
        )
        val prepared = ImageMatcher.prepare(template)
        val region = PixelRegion(0, 0, 2, 2)

        val passStats = ImageSearchStats()
        val pass = ImageMatcher.findImageInRegion(
            prepared,
            source,
            region,
            TemplateMatchConfig(TemplateAlgorithm.SAD, 0.5f),
            passStats,
        )!!
        assertEquals(0, pass.x)
        assertEquals(0, pass.y)
        assertEquals(0.5f, pass.score, 0f)
        assertEquals(TemplateAlgorithm.SAD, passStats.algorithm)
        assertEquals(0.5f, passStats.threshold, 0f)
        assertEquals(1, passStats.hitCount)
        assertEquals(0.5f, passStats.bestScore!!, 0f)

        val fail = ImageMatcher.findImageInRegion(
            prepared,
            source,
            region,
            TemplateMatchConfig(TemplateAlgorithm.SAD, 0.5001f),
        )
        assertNull(fail)

        val exactTemplate = PixelBuffer.fromPixels(2, 2, intArrayOf(gray(10), gray(40), gray(80), gray(120)))
        val exactSource = PixelBuffer.fromPixels(2, 2, intArrayOf(gray(10), gray(40), gray(80), gray(120)))
        val exactPrepared = ImageMatcher.prepare(exactTemplate)
        val exact = ImageMatcher.findImageInRegion(
            exactPrepared, exactSource, region, TemplateMatchConfig(TemplateAlgorithm.SAD, 1.0f),
        )!!
        assertEquals(1f, exact.score, 0f)
    }

    @Test
    fun templateLargerThanRegionReturnsNullAndInvalidRegionThrows() {
        val source = sourceWithTemplate(width = 6, height = 6, originX = 1, originY = 1)
        val prepared = ImageMatcher.prepare(templateBuffer())
        assertNull(
            ImageMatcher.findImageInRegion(
                prepared, source, PixelRegion(0, 0, 3, 3), TemplateMatchConfig(),
            ),
        )

        val emptyStats = ImageSearchStats()
        assertThrows(IllegalArgumentException::class.java) {
            ImageMatcher.findImageInRegion(
                prepared, source, PixelRegion(1, 1, 1, 3), TemplateMatchConfig(), emptyStats,
            )
        }
        assertNotNull(emptyStats.parameterError)
        assertNull(emptyStats.searchedRegion)
        assertEquals(0L, emptyStats.searchedPixels)

        val outsideStats = ImageSearchStats()
        assertThrows(IllegalArgumentException::class.java) {
            ImageMatcher.findImageInRegion(
                prepared, source, PixelRegion(10, 10, 20, 20), TemplateMatchConfig(), outsideStats,
            )
        }
        assertTrue(outsideStats.parameterError!!.contains("完全超出图像范围"))
        assertNull(outsideStats.searchedRegion)
    }

    @Test
    fun nullPreparedAndInvalidThresholdRecordStatsError() {
        val source = sourceWithTemplate()
        val stats = ImageSearchStats()
        val notPrepared = assertThrows(IllegalArgumentException::class.java) {
            ImageMatcher.findImageInRegion(
                null, source, PixelRegion(0, 0, 12, 10), TemplateMatchConfig(), stats,
            )
        }
        assertTrue(notPrepared.message!!.contains("未 prepare"))
        assertNotNull(stats.parameterError)
        assertNull(stats.searchedRegion)
        assertEquals(0L, stats.searchedPixels)
        assertEquals(0, stats.templateWidth)

        val prepared = ImageMatcher.prepare(templateBuffer())
        val invalidConfigs = listOf(
            TemplateMatchConfig(TemplateAlgorithm.NCC, -0.01f),
            TemplateMatchConfig(TemplateAlgorithm.NCC, 1.01f),
            TemplateMatchConfig(TemplateAlgorithm.NCC, Float.NaN),
            TemplateMatchConfig(TemplateAlgorithm.SAD, Float.POSITIVE_INFINITY),
        )
        invalidConfigs.forEach { config ->
            val s = ImageSearchStats()
            assertThrows(IllegalArgumentException::class.java) {
                ImageMatcher.findImageInRegion(
                    prepared, source, PixelRegion(0, 0, 12, 10), config, s,
                )
            }
            assertNotNull(s.parameterError)
            assertNull(s.searchedRegion)
        }
    }

    @Test
    fun regionLimitsAndReleasedBufferAreObservable() {
        val source = sourceWithTemplate()
        val prepared = ImageMatcher.prepare(templateBuffer())
        val region = PixelRegion(0, 0, 12, 10)

        val stats = ImageSearchStats()
        val tooLarge = assertThrows(IllegalArgumentException::class.java) {
            ImageMatcher.findImageInRegion(
                prepared, source, region, TemplateMatchConfig(), stats,
                limits = RegionLimitConfig(maxScanPixels = 119),
            )
        }
        assertTrue(tooLarge.message!!.contains("超过单次扫描上限"))
        assertTrue(stats.rejected)
        assertNotNull(stats.parameterError)
        assertNull(stats.searchedRegion)
        assertEquals(0L, stats.searchedPixels)

        val badLimitsStats = ImageSearchStats()
        assertThrows(IllegalArgumentException::class.java) {
            ImageMatcher.findImageInRegion(
                prepared, source, region, TemplateMatchConfig(), badLimitsStats,
                limits = RegionLimitConfig(minWidth = 0),
            )
        }
        assertTrue(badLimitsStats.parameterError!!.contains("最小区域宽度"))

        val released = sourceWithTemplate()
        released.release()
        val releasedStats = ImageSearchStats()
        assertThrows(IllegalStateException::class.java) {
            ImageMatcher.findImageInRegion(
                prepared, released, region, TemplateMatchConfig(), releasedStats,
            )
        }
        assertNotNull(releasedStats.parameterError)
        assertNull(releasedStats.searchedRegion)
        assertEquals(0, releasedStats.hitCount)
    }

    @Test
    fun stopSignalReturnsNull() {
        val source = sourceWithTemplate()
        val prepared = ImageMatcher.prepare(templateBuffer())
        val stats = ImageSearchStats()
        assertNull(
            ImageMatcher.findImageInRegion(
                prepared = prepared,
                source = source,
                region = PixelRegion(0, 0, 12, 10),
                config = TemplateMatchConfig(),
                stats = stats,
                stopRequested = { true },
            ),
        )
        assertEquals(0, stats.hitCount)
        assertNull(stats.bestScore)

        assertNull(
            TemplateMatcher.findImageInRegion(
                prepared = prepared,
                source = source,
                region = PixelRegion(0, 0, 12, 10),
                stopRequested = { true },
            ),
        )
    }
}
