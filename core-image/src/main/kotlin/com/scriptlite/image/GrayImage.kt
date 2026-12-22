package com.scriptlite.image

import android.graphics.Bitmap

/**
 * 8-bit BT.601 亮度图（0..255）。
 * 只负责像素访问，不依赖 Bitmap；由 [GrayImages.fromBitmap] 或 [PixelBuffer.toGrayImage] 转换而来。
 *
 * 布局：单通道 8-bit、紧凑行存储（行步长 = [width]，每行 [width] 个元素，无行尾 padding）；
 * [pixels] 长度为 `width * height`，下标 `y * width + x`。
 */
class GrayImage(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
) {
    init {
        require(width > 0 && height > 0) { "非法尺寸 ${width}x$height" }
        require(pixels.size == width * height) { "像素数量不匹配" }
    }

    fun crop(x0: Int, y0: Int, w: Int, h: Int): GrayImage {
        require(x0 >= 0 && y0 >= 0 && x0 + w <= width && y0 + h <= height) {
            "裁剪区域越界: ($x0,$y0,${w}x$h) in ${width}x$height"
        }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            System.arraycopy(pixels, (y0 + y) * width + x0, out, y * w, w)
        }
        return GrayImage(w, h, out)
    }
}

/** BT.601 亮度定点近似 (77,150,29)/256，四舍五入；[GrayImages.fromBitmap] 与 [PixelBuffer.toGrayImage] 共用。 */
internal fun rgbToLuma(r: Int, g: Int, b: Int): Int = (77 * r + 150 * g + 29 * b + 128) shr 8

object GrayImages {
    /** 将 Bitmap 的 region=[x0,y0,x1,y1] 转为灰度图；region 为空时转换整图。 */
    fun fromBitmap(bitmap: Bitmap, region: IntArray? = null): GrayImage {
        val x0 = region?.get(0) ?: 0
        val y0 = region?.get(1) ?: 0
        val x1 = region?.get(2) ?: bitmap.width
        val y1 = region?.get(3) ?: bitmap.height
        val w = x1 - x0
        val h = y1 - y0
        require(w > 0 && h > 0 && x0 >= 0 && y0 >= 0 && x1 <= bitmap.width && y1 <= bitmap.height) {
            "region 越界: ${region?.contentToString()} bitmap=${bitmap.width}x${bitmap.height}"
        }
        val out = IntArray(w * h)
        val row = IntArray(w)
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, x0, y0 + y, w, 1)
            val base = y * w
            for (x in 0 until w) {
                val c = row[x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                // BT.601: 0.299R + 0.587G + 0.114B，定点近似 (77,150,29)/256
                out[base + x] = rgbToLuma(r, g, b)
            }
        }
        return GrayImage(w, h, out)
    }
}
