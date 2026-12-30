package com.scriptlite.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelBufferTest {
    private fun argb(r: Int, g: Int, b: Int, a: Int = 255): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun rgbaRoundTripAndChannelValidation() {
        val rgba = Rgba(0x12, 0x34, 0x56, 0x78)
        assertEquals(0x78123456, rgba.toArgb())
        assertEquals(rgba, Rgba.fromArgb(0x78123456))
        assertEquals(0xFF000000.toInt() or 0x010203, Rgba(1, 2, 3).toArgb())

        assertThrows(IllegalArgumentException::class.java) { Rgba(-1, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { Rgba(0, 256, 0) }
        assertThrows(IllegalArgumentException::class.java) { Rgba(0, 0, 255, 256) }
    }

    @Test
    fun fromPixelsCopiesWhileWrapBorrows() {
        val source = intArrayOf(argb(1, 2, 3), argb(4, 5, 6))
        val copied = PixelBuffer.fromPixels(2, 1, source)
        val wrapped = PixelBuffer.wrap(2, 1, source)

        source[0] = argb(9, 9, 9)
        assertEquals(argb(1, 2, 3), copied.argbAt(0, 0))
        assertEquals(argb(9, 9, 9), wrapped.argbAt(0, 0))
        assertTrue(copied.isOwned)
        assertFalse(wrapped.isOwned)

        val borrowedBacking = intArrayOf(argb(7, 7, 7))
        val borrowed = PixelBuffer.wrap(1, 1, borrowedBacking)
        borrowed.release()
        assertEquals(argb(7, 7, 7), borrowedBacking[0])
    }

    @Test
    fun strideMustCoverWidthAndPixelsAreReadPerRow() {
        val stride = 5
        val pixels = IntArray(stride * 2) { -1 }
        pixels[0] = argb(10, 20, 30)
        pixels[2] = argb(40, 50, 60)
        pixels[stride] = argb(70, 80, 90)
        pixels[stride + 2] = argb(100, 110, 120)
        val buffer = PixelBuffer.fromPixels(3, 2, pixels, stride)
        assertEquals(stride, buffer.stride)
        assertEquals(6, buffer.pixelCount)
        assertEquals(argb(10, 20, 30), buffer.argbAt(0, 0))
        assertEquals(argb(40, 50, 60), buffer.argbAt(2, 0))
        assertEquals(argb(70, 80, 90), buffer.argbAt(0, 1))
        assertEquals(argb(100, 110, 120), buffer.argbAt(2, 1))
        assertEquals(0x0A141E, buffer.rgbAt(0, 0))
        assertEquals(255, buffer.alphaAt(0, 0))
        assertEquals(10, buffer.redAt(0, 0))
        assertEquals(20, buffer.greenAt(0, 0))
        assertEquals(30, buffer.blueAt(0, 0))
        assertThrows(IndexOutOfBoundsException::class.java) { buffer.argbAt(3, 0) }
        assertThrows(IndexOutOfBoundsException::class.java) { buffer.argbAt(-1, 0) }
        assertThrows(IndexOutOfBoundsException::class.java) { buffer.argbAt(0, 2) }

        val copy = buffer.copy()
        assertEquals(3, copy.stride)
        assertEquals(argb(100, 110, 120), copy.argbAt(2, 1))
        assertTrue(copy.isOwned)
    }

    @Test
    fun invalidLayoutsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            PixelBuffer.fromPixels(3, 2, IntArray(6), stride = 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PixelBuffer.wrap(3, 2, IntArray(5), stride = 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PixelBuffer.fromPixels(0, 2, IntArray(0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PixelBuffer.fromPixels(2, 0, IntArray(0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PixelBuffer.wrap(2, 2, IntArray(3), stride = 2)
        }
    }

    @Test
    fun clipRegionClipsToBoundsAndRejectsEmptyOrOutside() {
        val buffer = PixelBuffer.fromPixels(10, 8, IntArray(80))
        assertEquals(PixelRegion(0, 0, 10, 8), buffer.clipRegion(PixelRegion(-5, -4, 50, 50)))
        assertEquals(PixelRegion(3, 2, 9, 7), buffer.clipRegion(PixelRegion(3, 2, 9, 7)))
        assertEquals(PixelRegion(8, 6, 10, 8), buffer.clipRegion(PixelRegion(8, 6, 100, 100)))

        val empty = assertThrows(IllegalArgumentException::class.java) {
            buffer.clipRegion(PixelRegion(3, 2, 3, 5))
        }
        assertTrue(empty.message!!.contains("region 为空"))
        val outside = assertThrows(IllegalArgumentException::class.java) {
            buffer.clipRegion(PixelRegion(20, 20, 30, 30))
        }
        assertTrue(outside.message!!.contains("完全超出图像范围"))
    }

    @Test
    fun cropClipsAndUsesCompactRowLayout() {
        val stride = 4
        val pixels = IntArray(stride * 3) { -1 }
        for (y in 0 until 3) {
            for (x in 0 until 3) {
                pixels[y * stride + x] = argb(x + 1, y + 1, 9)
            }
        }
        val buffer = PixelBuffer.wrap(3, 3, pixels, stride)
        val cropped = buffer.crop(PixelRegion(1, 1, 100, 100))
        assertEquals(2, cropped.width)
        assertEquals(2, cropped.height)
        assertEquals(2, cropped.stride)
        assertTrue(cropped.isOwned)
        assertEquals(argb(2, 2, 9), cropped.argbAt(0, 0))
        assertEquals(argb(3, 2, 9), cropped.argbAt(1, 0))
        assertEquals(argb(2, 3, 9), cropped.argbAt(0, 1))
        assertEquals(argb(3, 3, 9), cropped.argbAt(1, 1))

        assertThrows(IllegalArgumentException::class.java) {
            buffer.crop(PixelRegion(0, 0, 0, 1))
        }
    }

    @Test
    fun getPixelsHonorsDestinationStrideOffsetAndValidatesBounds() {
        val pixels = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9)
        val buffer = PixelBuffer.fromPixels(3, 3, pixels)
        val dest = IntArray(10) { -1 }
        buffer.getPixels(x = 1, y = 1, width = 2, height = 2, dest = dest, destOffset = 2, destStride = 4)
        assertEquals(-1, dest[0])
        assertEquals(-1, dest[1])
        assertEquals(5, dest[2])
        assertEquals(6, dest[3])
        assertEquals(-1, dest[4])
        assertEquals(-1, dest[5])
        assertEquals(8, dest[6])
        assertEquals(9, dest[7])
        assertEquals(-1, dest[8])

        assertThrows(IllegalArgumentException::class.java) {
            buffer.getPixels(1, 1, 3, 2, IntArray(6))
        }
        assertThrows(IllegalArgumentException::class.java) {
            buffer.getPixels(0, 0, 2, 2, IntArray(8), destStride = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            buffer.getPixels(0, 0, 2, 2, IntArray(3), destStride = 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            buffer.getPixels(0, 0, 2, 2, IntArray(4), destOffset = -1)
        }
    }

    @Test
    fun toGrayImageRespectsStrideRegionAndBt601Formula() {
        val stride = 4
        val pixels = IntArray(stride * 2) { argb(255, 0, 255) }
        pixels[0] = argb(255, 0, 0)
        pixels[1] = argb(0, 255, 0)
        pixels[stride] = argb(0, 0, 255)
        pixels[stride + 1] = argb(100, 150, 200)
        val buffer = PixelBuffer.wrap(2, 2, pixels, stride)
        val full = buffer.toGrayImage()
        assertEquals(2, full.width)
        assertEquals(2, full.height)
        assertEquals((77 * 255 + 128) shr 8, full.pixels[0])
        assertEquals((150 * 255 + 128) shr 8, full.pixels[1])
        assertEquals((29 * 255 + 128) shr 8, full.pixels[2])
        assertEquals((77 * 100 + 150 * 150 + 29 * 200 + 128) shr 8, full.pixels[3])

        val sub = buffer.toGrayImage(PixelRegion(1, 0, 100, 100))
        assertEquals(1, sub.width)
        assertEquals(2, sub.height)
        assertEquals((150 * 255 + 128) shr 8, sub.pixels[0])
        assertEquals((77 * 100 + 150 * 150 + 29 * 200 + 128) shr 8, sub.pixels[1])
    }

    @Test
    fun releaseIsIdempotentAndBlocksAllReads() {
        val buffer = PixelBuffer.fromPixels(1, 1, intArrayOf(argb(1, 2, 3)))
        assertFalse(buffer.isReleased)
        buffer.release()
        assertTrue(buffer.isReleased)
        buffer.release()
        assertTrue(buffer.isReleased)
        assertThrows(IllegalStateException::class.java) { buffer.argbAt(0, 0) }
        assertThrows(IllegalStateException::class.java) { buffer.clipRegion(PixelRegion(0, 0, 1, 1)) }
        assertThrows(IllegalStateException::class.java) { buffer.crop(PixelRegion(0, 0, 1, 1)) }
        assertThrows(IllegalStateException::class.java) { buffer.toGrayImage() }
        assertThrows(IllegalStateException::class.java) { buffer.copy() }
        assertThrows(IllegalStateException::class.java) { buffer.getPixels(0, 0, 1, 1, IntArray(1)) }
    }

    @Test
    fun fromGrayConvertsBackToOpaqueArgb() {
        val gray = GrayImage(2, 1, intArrayOf(0, 255))
        val buffer = PixelBuffer.fromGray(gray)
        assertEquals(0xFF000000.toInt(), buffer.argbAt(0, 0))
        assertEquals(0xFFFFFFFF.toInt(), buffer.argbAt(1, 0))
        assertNotEquals(0xFFFFFFFF.toInt(), buffer.argbAt(0, 0))
    }
}
