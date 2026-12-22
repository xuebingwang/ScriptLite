package com.scriptlite.spike.t22

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.AccessibilityServiceSnapshot
import com.scriptlite.a11y.ScriptAccessibilityService
import com.scriptlite.a11y.ScreenshotCache
import com.scriptlite.a11y.ScreenshotCacheResult
import com.scriptlite.image.GrayImage
import com.scriptlite.image.GrayImages
import com.scriptlite.image.PixelBuffer
import com.scriptlite.image.PixelBufferCache
import com.scriptlite.image.PixelBufferCacheSnapshot
import com.scriptlite.image.Rgba
import com.scriptlite.image.TemplateMatcher
import com.scriptlite.image.toPixelBuffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random

/**
 * T22 真机验收 demo：验证 PixelBuffer / Rgba / GrayImage / Bitmap 转换与像素访问、区域边界、
 * 灰度一致性、行步长，以及 T21 缓存帧 → PixelBuffer 的复用/释放/无悬空语义。
 *
 * 启动时自动执行图像自检（不依赖无障碍）；intent extra `t22_action` 触发动作（launchMode=singleTask）：
 * run_self_tests / frame_flow / refresh / clear_actions / scroll_top / scroll_bottom。
 */
class T22Activity : Activity() {
    companion object {
        private const val TAG = "T22Demo"
        const val ACTION_EXTRA = "t22_action"

        private const val MAX_ACTIONS = 140
        private const val MAX_CHECKS = 140

        private data class CheckRecord(val name: String, val pass: Boolean, val detail: String)

        // 进程级状态：Activity 暂停/重建时动作、结果与日志不丢失。
        private val actions = ArrayDeque<String>()
        private val selfTests = ArrayDeque<CheckRecord>()
        private val flowChecks = ArrayDeque<CheckRecord>()
        private val flowMetrics = LinkedHashMap<String, Any>()

        @Volatile
        private var selfTestsDone = false

        @Volatile
        private var selfTestsPass = false

        @Volatile
        private var flowDone = false

        @Volatile
        private var flowPass = false

        private var flowFrame1: JSONObject? = null
        private var flowFrame2: JSONObject? = null
        private var flowFirstGen = -1L
        private var flowSecondGen = -1L
        private var flowFirstCopyMs = -1L
        private var flowFirstReuseNs = -1L
        private var flowFirstAccessNs = -1L
        private var flowSecondCopyMs = -1L
        private var flowSecondReuseNs = -1L
        private var flowRegionCropMs = -1L
        private var flowRegionGrayMs = -1L
        private var flowGrayFullMs = -1L
        private var flowSamplesCompared = 0
        private var flowRegionSpec = ""
        private var flowRecycledBaseline = 0L
        private var flowFinalRecycledCount = 0L
        private var flowBaseCopy = 0L
        private var flowBaseReuse = 0L
        private var flowBaseRelease = 0L
        private var flowFirstFrameBitmapRecycled = false
        private var flowFirstBufferAliveAfterFrameRecycle = false
        private var flowFirstBufferReleased = false
        private var flowFirstBufferAccessFailedAfterRelease = false
        private var flowSecondFrameBitmapRecycled = false
        private var flowSecondBufferReleased = false

        // 像素缓存适配器：不持有 Bitmap，只持有自有的 PixelBuffer。
        private val pixelCache = PixelBufferCache()

        @Volatile
        private var current: T22Activity? = null

        private fun timestamp(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

        private fun addAction(message: String) {
            actions.addLast("[${timestamp()}] $message")
            while (actions.size > MAX_ACTIONS) actions.removeFirst()
            AccessibilityLog.i("demo: $message")
            Log.i(TAG, message)
        }

        private fun runCheck(list: ArrayDeque<CheckRecord>, name: String, block: () -> String) {
            val record = try {
                CheckRecord(name, true, block())
            } catch (t: Throwable) {
                CheckRecord(name, false, "${t::class.java.simpleName}: ${t.message}")
            }
            list.addLast(record)
            while (list.size > MAX_CHECKS) list.removeFirst()
            addAction("check ${if (record.pass) "PASS" else "FAIL"} $name: ${record.detail}")
            if (!record.pass) {
                AccessibilityLog.e("T22 check failed: $name: ${record.detail}")
            }
            current?.renderStatus()
        }

        private fun hex(value: Int): String = "0x" + Integer.toHexString(value).uppercase(Locale.US)

        private fun makePatternBitmap(width: Int, height: Int, seed: Long = 20261222L): Bitmap {
            val rnd = Random(seed)
            val pixels = IntArray(width * height) { 0xFF000000.toInt() or rnd.nextInt(0x1000000) }
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.setHasAlpha(true)
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            return bitmap
        }
    }

    private fun runSelfTests() {
        selfTests.clear()
        flowMetrics.clear()

        // 1. Rgba <-> ARGB 整数
        runCheck(selfTests, "rgba_argb_roundtrip") {
            val rgba = Rgba(0x12, 0x34, 0x56, 0x78)
            check(rgba.toArgb() == 0x78123456) { "toArgb=${hex(rgba.toArgb())}" }
            check(Rgba.fromArgb(0x78123456) == rgba) { "fromArgb 往返不一致" }
            check(Rgba.fromArgb(0xFFA1B2C3.toInt()) == Rgba(0xA1, 0xB2, 0xC3, 0xFF)) { "通道解析错误" }
            check(runCatching { Rgba(256, 0, 0) }.exceptionOrNull() is IllegalArgumentException) { "r 越界未抛异常" }
            check(runCatching { Rgba(0, -1, 0) }.exceptionOrNull() is IllegalArgumentException) { "g 越界未抛异常" }
            check(runCatching { Rgba(0, 0, 0, 300) }.exceptionOrNull() is IllegalArgumentException) { "a 越界未抛异常" }
            "0x78123456 往返 + 通道解析 + 越界校验"
        }

        // 2. Bitmap <-> PixelBuffer：尺寸、通道、alpha、所有权、释放
        runCheck(selfTests, "bitmap_pixelbuffer_channels_alpha") {
            val w = 3
            val h = 2
            val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            src.setHasAlpha(true)
            val pixels = intArrayOf(
                0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(),
                0x80FF0000.toInt(), 0x00000000, 0xFF112233.toInt(),
            )
            src.setPixels(pixels, 0, w, 0, 0, w, h)
            val buffer = PixelBuffer.fromBitmap(src)
            try {
                check(buffer.width == w && buffer.height == h && buffer.stride == w) { "尺寸/步长错误: $buffer" }
                check(buffer.isOwned && !buffer.isReleased) { "所有权/释放状态错误: $buffer" }
                check(buffer.channelCount == 4 && buffer.bytesPerPixel == 4 && buffer.pixelCount == 6) {
                    "布局元数据错误: channels=${buffer.channelCount} bpp=${buffer.bytesPerPixel} count=${buffer.pixelCount}"
                }
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val expected = src.getPixel(x, y)
                        val actual = buffer.argbAt(x, y)
                        check(actual == expected) {
                            "($x,$y) argb ${hex(actual)} != ${hex(expected)}"
                        }
                        check(buffer.rgbAt(x, y) == (expected and 0xFFFFFF)) { "($x,$y) rgb 不一致" }
                        check(buffer.alphaAt(x, y) == ((expected ushr 24) and 0xFF)) { "($x,$y) alpha 不一致" }
                        check(buffer.rgbaAt(x, y) == Rgba.fromArgb(expected)) { "($x,$y) rgba 不一致" }
                    }
                }
                val semi = src.getPixel(0, 1)
                check(((semi ushr 24) and 0xFF) == 0x80) { "半透明 alpha 读取错误: ${hex(semi)}" }

                val out = buffer.toBitmap()
                try {
                    check(out.width == w && out.height == h && out.config == Bitmap.Config.ARGB_8888) {
                        "toBitmap 尺寸/config 错误: ${out.width}x${out.height} ${out.config}"
                    }
                    for (y in 0 until h) {
                        for (x in 0 until w) {
                            val expected = src.getPixel(x, y)
                            val actual = out.getPixel(x, y)
                            check(actual == expected) {
                                "toBitmap ($x,$y) ${hex(actual)} != ${hex(expected)}"
                            }
                        }
                    }
                } finally {
                    out.recycle()
                }

                val regionBmp = buffer.toBitmap(Rect(1, 0, 3, 2))
                try {
                    check(regionBmp.width == 2 && regionBmp.height == 2) { "toBitmap(region) 尺寸错误" }
                    check(regionBmp.getPixel(0, 0) == src.getPixel(1, 0)) { "toBitmap(region) (0,0) 像素错误" }
                    check(regionBmp.getPixel(1, 1) == src.getPixel(2, 1)) { "toBitmap(region) (1,1) 像素错误" }
                } finally {
                    regionBmp.recycle()
                }

                // 拷贝语义：源 Bitmap 回收后 PixelBuffer 仍可读
                val sample = buffer.argbAt(2, 1)
                src.recycle()
                check(src.isRecycled && buffer.argbAt(2, 1) == sample) { "源 Bitmap 回收后 buffer 不应受影响" }

                buffer.release()
                check(buffer.isReleased) { "release 后 isReleased 应为 true" }
                check(runCatching { buffer.argbAt(0, 0) }.exceptionOrNull() is IllegalStateException) {
                    "release 后读取应抛 IllegalStateException"
                }
                check(runCatching { buffer.toGrayImage() }.exceptionOrNull() is IllegalStateException) {
                    "release 后转换应抛 IllegalStateException"
                }
                buffer.release() // 幂等
                "3x2 ARGB_8888：尺寸/stride/4 通道/alpha 与 Bitmap.getPixel 逐像素一致；toBitmap 整图与 region 往返一致；半透明采样=${hex(semi)}；源 Bitmap 回收后仍可读；release 后访问抛 IllegalStateException"
            } finally {
                if (!src.isRecycled) src.recycle()
                if (!buffer.isReleased) buffer.release()
            }
        }

        // 3. fromPixels / wrap / stride / 行步长 / toBitmap(stride>width)
        runCheck(selfTests, "from_pixels_wrap_stride") {
            val w = 3
            val h = 2
            val stride = 5
            val arr = intArrayOf(
                0xFF010203.toInt(), 0xFF040506.toInt(), 0xFF070809.toInt(), 0x7F0A0B0C, 0x7F0D0E0F,
                0xFF101112.toInt(), 0xFF131415.toInt(), 0xFF161718.toInt(), 0x7F191A1B, 0x7F1C1D1E,
            )
            val owned = PixelBuffer.fromPixels(w, h, arr, stride)
            val wrapped = PixelBuffer.wrap(w, h, arr, stride)
            try {
                check(owned.isOwned && !wrapped.isOwned) { "所有权标记错误" }
                check(owned.width == w && owned.height == h && owned.stride == stride) { "stride 元数据错误: $owned" }
                arr[0] = 0xFF777777.toInt()
                check(owned.argbAt(0, 0) == 0xFF010203.toInt()) { "fromPixels 应拷贝，不受原数组修改影响" }
                check(wrapped.argbAt(0, 0) == 0xFF777777.toInt()) { "wrap 应零拷贝借用" }
                arr[0] = 0xFF010203.toInt()
                check(owned.argbAt(2, 1) == 0xFF161718.toInt()) { "第二行末像素读取错误" }
                check(runCatching { owned.argbAt(3, 0) }.exceptionOrNull() is IndexOutOfBoundsException) {
                    "x=3 越界未抛 IndexOutOfBoundsException"
                }
                check(owned.argbAt(2, 1) == 0xFF161718.toInt()) { "行尾 padding 不应被读到" }

                val dest = IntArray(8)
                owned.getPixels(1, 0, 2, 2, dest, destOffset = 0, destStride = 4)
                check(dest[0] == 0xFF040506.toInt() && dest[1] == 0xFF070809.toInt()) { "getPixels 第 1 行错误" }
                check(dest[4] == 0xFF131415.toInt() && dest[5] == 0xFF161718.toInt()) { "getPixels 第 2 行/步长错误" }

                val crop = owned.crop(Rect(1, 0, 3, 2))
                try {
                    check(crop.width == 2 && crop.height == 2 && crop.stride == 2) { "crop 布局错误: $crop" }
                    check(crop.argbAt(0, 0) == 0xFF040506.toInt() && crop.argbAt(1, 1) == 0xFF161718.toInt()) {
                        "crop 像素错误"
                    }
                } finally {
                    crop.release()
                }

                val gray = owned.toGrayImage()
                val expectedGray = IntArray(w * h) { i ->
                    val c = arr[(i / w) * stride + (i % w)]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    (77 * r + 150 * g + 29 * b + 128) shr 8
                }
                check(gray.width == w && gray.height == h && gray.pixels.contentEquals(expectedGray)) {
                    "stride>width 灰度转换不一致: ${gray.pixels.contentToString()} vs ${expectedGray.contentToString()}"
                }

                val bmp = owned.toBitmap()
                try {
                    check(bmp.width == w && bmp.height == h) { "toBitmap 尺寸错误" }
                    for (y in 0 until h) {
                        for (x in 0 until w) {
                            check(bmp.getPixel(x, y) == owned.argbAt(x, y)) {
                                "toBitmap(stride>width) ($x,$y) 不一致"
                            }
                        }
                    }
                } finally {
                    bmp.recycle()
                }

                wrapped.release()
                check(arr[0] == 0xFF010203.toInt() && arr[3] == 0x7F0A0B0C) { "wrap.release 不应修改借用数组" }
                "fromPixels 拷贝独立 / wrap 零拷贝借用；stride=5 行尾 padding 不参与读取；getPixels destStride/offset 正确；crop 紧凑；灰度与手工公式一致；toBitmap(stride>width) 正确；wrap.release 不影响原数组"
            } finally {
                owned.release()
                if (!wrapped.isReleased) wrapped.release()
            }
        }

        // 4. 区域读取边界
        runCheck(selfTests, "region_read_boundaries") {
            val w = 4
            val h = 3
            val pixels = IntArray(w * h) { i -> 0xFF000000.toInt() or (i * 0x010203 + 1) }
            val buf = PixelBuffer.wrap(w, h, pixels)
            try {
                val clipped = buf.clipRegion(Rect(-2, -1, 2, 2))
                check(clipped == Rect(0, 0, 2, 2)) { "clipRegion 裁剪错误: $clipped" }
                val tl = buf.crop(Rect(-2, -1, 2, 2))
                try {
                    check(tl.width == 2 && tl.height == 2) { "左上越界裁剪尺寸错误: $tl" }
                    check(tl.argbAt(1, 1) == buf.argbAt(1, 1)) { "左上越界裁剪像素错误" }
                } finally {
                    tl.release()
                }
                val br = buf.crop(Rect(2, 1, 100, 100))
                try {
                    check(br.width == 2 && br.height == 2) { "右下越界裁剪尺寸错误: $br" }
                    check(br.argbAt(0, 0) == buf.argbAt(2, 1) && br.argbAt(1, 1) == buf.argbAt(3, 2)) {
                        "右下越界裁剪像素错误"
                    }
                } finally {
                    br.release()
                }
                check(runCatching { buf.crop(Rect(2, 1, 2, 3)) }.exceptionOrNull() is IllegalArgumentException) {
                    "空 region 未抛 IllegalArgumentException"
                }
                check(runCatching { buf.crop(Rect(10, 10, 20, 20)) }.exceptionOrNull() is IllegalArgumentException) {
                    "完全越界 region 未抛 IllegalArgumentException"
                }
                check(runCatching { buf.clipRegion(Rect(-5, -5, -1, -1)) }.exceptionOrNull() is IllegalArgumentException) {
                    "完全越界 clipRegion 未抛 IllegalArgumentException"
                }

                val all = IntArray(w * h)
                buf.getPixels(0, 0, w, h, all)
                check(all.contentEquals(pixels)) { "getPixels 整图不一致" }
                check(runCatching { buf.getPixels(3, 2, 2, 1, IntArray(4)) }.exceptionOrNull() is IllegalArgumentException) {
                    "getPixels 越界未抛 IllegalArgumentException"
                }
                check(runCatching { buf.getPixels(0, 0, 2, 2, IntArray(4), 0, 1) }.exceptionOrNull() is IllegalArgumentException) {
                    "getPixels destStride<width 未抛 IllegalArgumentException"
                }
                check(runCatching { buf.getPixels(0, 0, 2, 2, IntArray(3)) }.exceptionOrNull() is IllegalArgumentException) {
                    "getPixels dest 容量不足未抛 IllegalArgumentException"
                }
                val dest = IntArray(8)
                buf.getPixels(1, 1, 2, 2, dest, destOffset = 1, destStride = 3)
                check(dest[1] == pixels[1 * w + 1] && dest[2] == pixels[1 * w + 2]) { "getPixels offset/stride 第 1 行错误" }
                check(dest[4] == pixels[2 * w + 1] && dest[5] == pixels[2 * w + 2]) { "getPixels offset/stride 第 2 行错误" }
                check(runCatching { buf.argbAt(-1, 0) }.exceptionOrNull() is IndexOutOfBoundsException) {
                    "argbAt(-1,0) 未抛 IndexOutOfBoundsException"
                }
                check(runCatching { buf.argbAt(4, 0) }.exceptionOrNull() is IndexOutOfBoundsException) {
                    "argbAt(4,0) 未抛 IndexOutOfBoundsException"
                }
                "clipRegion 自动裁剪；crop 左上/右下越界裁剪正确；空/完全越界抛 IllegalArgumentException；getPixels 严格边界与 destStride/offset；单像素越界抛 IndexOutOfBoundsException"
            } finally {
                buf.release()
            }
        }

        // 5. 灰度转换一致性（Bitmap vs PixelBuffer；整图/区域；GrayImage <-> PixelBuffer）
        runCheck(selfTests, "gray_consistency") {
            val w = 64
            val h = 48
            val bmp = makePatternBitmap(w, h)
            val buf = PixelBuffer.fromBitmap(bmp)
            try {
                val grayFromBitmap = GrayImages.fromBitmap(bmp)
                val grayFromBuffer = buf.toGrayImage()
                check(grayFromBitmap.width == w && grayFromBitmap.height == h) { "Bitmap 灰度尺寸错误" }
                check(grayFromBuffer.width == w && grayFromBuffer.height == h) { "PixelBuffer 灰度尺寸错误" }
                check(grayFromBitmap.pixels.contentEquals(grayFromBuffer.pixels)) {
                    "整图灰度不一致（${w * h} 像素）"
                }
                val region = Rect(7, 5, 40, 30)
                val grayRegionBuffer = buf.toGrayImage(region)
                val grayRegionBitmap = GrayImages.fromBitmap(
                    bmp,
                    intArrayOf(region.left, region.top, region.right, region.bottom),
                )
                check(grayRegionBuffer.width == 33 && grayRegionBuffer.height == 25) {
                    "区域灰度尺寸错误: ${grayRegionBuffer.width}x${grayRegionBuffer.height}"
                }
                check(grayRegionBuffer.pixels.contentEquals(grayRegionBitmap.pixels)) { "区域灰度不一致" }

                val pbuf = grayFromBuffer.toPixelBuffer()
                try {
                    check(pbuf.width == w && pbuf.height == h && pbuf.isOwned) { "GrayImage→PixelBuffer 元数据错误" }
                    var grayToBufOk = true
                    for (i in 0 until w * h) {
                        val v = grayFromBuffer.pixels[i]
                        val expected = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                        if (pbuf.argbAt(i % w, i / w) != expected) {
                            grayToBufOk = false
                            break
                        }
                    }
                    check(grayToBufOk) { "GrayImage→PixelBuffer 通道值错误（应为 r=g=b=gray, a=255）" }
                    val grayRoundTrip = pbuf.toGrayImage()
                    check(grayRoundTrip.pixels.contentEquals(grayFromBuffer.pixels)) { "GrayImage→PixelBuffer→GrayImage 往返不一致" }
                } finally {
                    pbuf.release()
                }
                val pbuf2 = PixelBuffer.fromGray(grayFromBuffer)
                try {
                    check(pbuf2.toGrayImage().pixels.contentEquals(grayFromBuffer.pixels)) { "fromGray 往返不一致" }
                } finally {
                    pbuf2.release()
                }
                "64x48 伪随机 ARGB：PixelBuffer.toGrayImage 与 GrayImages.fromBitmap 整图 3072 像素完全一致；region(7,5,40,30) 33x25 完全一致；GrayImage→PixelBuffer(r=g=b, a=255)→GrayImage 往返一致"
            } finally {
                buf.release()
                bmp.recycle()
            }
        }

        // 6. 模板匹配 PixelBuffer 重载（T25 接口边界）
        runCheck(selfTests, "template_matcher_pixelbuffer_boundary") {
            val source = makePatternBitmap(64, 48)
            val template = Bitmap.createBitmap(source, 20, 12, 16, 16)
            val buf = PixelBuffer.fromBitmap(source)
            try {
                val prepared = TemplateMatcher.prepare(template)
                val preparedFromBuffer = TemplateMatcher.prepare(PixelBuffer.fromBitmap(template))
                val region = Rect(0, 0, 64, 48)
                val fromBitmap = TemplateMatcher.findImage(prepared, source, region)
                val fromBuffer = TemplateMatcher.findImage(prepared, buf, region)
                val fromBuffer2 = TemplateMatcher.findImage(preparedFromBuffer, buf, region)
                check(fromBitmap != null && fromBuffer != null && fromBuffer2 != null) {
                    "模板匹配未命中: bitmap=$fromBitmap buffer=$fromBuffer buffer2=$fromBuffer2"
                }
                check(fromBuffer!!.x == 20 && fromBuffer.y == 12 && fromBuffer.score >= 0.999f) {
                    "PixelBuffer 匹配坐标/分数错误: $fromBuffer"
                }
                check(fromBuffer.x == fromBitmap!!.x && fromBuffer.y == fromBitmap.y) { "Bitmap 与 PixelBuffer 匹配坐标不一致" }
                check(kotlin.math.abs(fromBuffer.score - fromBitmap.score) < 1e-4f) {
                    "Bitmap 与 PixelBuffer 匹配分数不一致: ${fromBuffer.score} vs ${fromBitmap.score}"
                }
                check(fromBuffer2!!.x == 20 && fromBuffer2.y == 12) { "prepare(PixelBuffer) 匹配错误: $fromBuffer2" }
                val clipped = TemplateMatcher.findImage(prepared, buf, Rect(-10, -10, 64, 48))
                check(clipped != null && clipped.x == 20 && clipped.y == 12) { "region 裁剪后匹配错误: $clipped" }
                check(runCatching { TemplateMatcher.findImage(prepared, buf, Rect(100, 100, 120, 120)) }.exceptionOrNull() is IllegalArgumentException) {
                    "完全越界 region 未抛 IllegalArgumentException"
                }
                val small = TemplateMatcher.findImage(prepared, buf, Rect(0, 0, 8, 8))
                check(small == null) { "模板大于 region 应返回 null: $small" }
                "64x48 源图/16x16 模板：PixelBuffer 重载命中 (20,12) score=${fromBuffer.score}，与 Bitmap 重载坐标/分数一致；prepare(PixelBuffer) 可用；region 裁剪/越界/模板过大语义正确"
            } finally {
                buf.release()
                template.recycle()
                source.recycle()
            }
        }

        // 7. PixelBufferCache：generation 复用、换代释放、失效、访问已释放 buffer
        runCheck(selfTests, "pixel_buffer_cache_selfcheck") {
            val cache = PixelBufferCache()
            val bmp1 = makePatternBitmap(16, 16, seed = 1L)
            val bmp2 = makePatternBitmap(16, 16, seed = 2L)
            try {
                val b1 = cache.acquire(1L, bmp1)
                var snap = cache.snapshot()
                check(snap.copyCount == 1L && snap.reuseCount == 0L && snap.releaseCount == 0L) { "首次 acquire 计数错误: $snap" }
                check(snap.hasBuffer && snap.generation == 1L && snap.width == 16 && snap.height == 16) { "首次 acquire 快照错误: $snap" }
                val b1Again = cache.acquire(1L, bmp1)
                snap = cache.snapshot()
                check(b1Again === b1) { "同 generation 应返回同一 PixelBuffer 实例" }
                check(snap.copyCount == 1L && snap.reuseCount == 1L) { "同 generation 复用计数错误: $snap" }
                val b2 = cache.acquire(2L, bmp2)
                snap = cache.snapshot()
                check(b2 !== b1 && b1.isReleased && !b2.isReleased) { "换代后旧 buffer 应释放、新 buffer 可用" }
                check(snap.copyCount == 2L && snap.reuseCount == 1L && snap.releaseCount == 1L && snap.generation == 2L) {
                    "换代计数错误: $snap"
                }
                check(b2.argbAt(0, 0) == bmp2.getPixel(0, 0)) { "新 buffer 像素错误" }
                cache.invalidate()
                snap = cache.snapshot()
                check(b2.isReleased && !snap.hasBuffer && snap.generation == null && snap.releaseCount == 2L) {
                    "invalidate 状态错误: $snap"
                }
                check(runCatching { b2.argbAt(0, 0) }.exceptionOrNull() is IllegalStateException) {
                    "已释放 buffer 访问应抛 IllegalStateException"
                }
                "acquire 同 generation 复用同一实例（copy=1, reuse=1）；换代释放旧 buffer（copy=2, release=1）；invalidate 释放并清空（release=2）；已释放访问抛 IllegalStateException"
            } finally {
                cache.invalidate()
                bmp1.recycle()
                bmp2.recycle()
            }
        }

        selfTestsDone = true
        selfTestsPass = selfTests.isNotEmpty() && selfTests.all { it.pass }
        addAction("self tests finished: pass=$selfTestsPass count=${selfTests.size}")
        current?.renderStatus()
    }

    private fun startFrameFlow() {
        flowChecks.clear()
        flowMetrics.clear()
        flowDone = false
        flowPass = false
        flowFrame1 = null
        flowFrame2 = null
        flowFirstGen = -1L
        flowSecondGen = -1L
        flowFirstCopyMs = -1L
        flowFirstReuseNs = -1L
        flowFirstAccessNs = -1L
        flowSecondCopyMs = -1L
        flowSecondReuseNs = -1L
        flowRegionCropMs = -1L
        flowRegionGrayMs = -1L
        flowGrayFullMs = -1L
        flowSamplesCompared = 0
        flowRegionSpec = ""
        flowFirstFrameBitmapRecycled = false
        flowFirstBufferAliveAfterFrameRecycle = false
        flowFirstBufferReleased = false
        flowFirstBufferAccessFailedAfterRelease = false
        flowSecondFrameBitmapRecycled = false
        flowSecondBufferReleased = false

        addAction("frame_flow requested: cache invalidate → frame1 → PixelBufferCache.acquire/reuse → cache invalidate → frame2 → release")
        pixelCache.invalidate()
        ScreenshotCache.invalidate("t22_flow_start")
        val cacheSnap = ScreenshotCache.snapshot()
        flowRecycledBaseline = cacheSnap.recycledCount
        val pcSnap = pixelCache.snapshot()
        flowBaseCopy = pcSnap.copyCount
        flowBaseReuse = pcSnap.reuseCount
        flowBaseRelease = pcSnap.releaseCount
        flowMetrics["recycledBaseline"] = flowRecycledBaseline
        flowMetrics["pixelCacheBaseCopy"] = flowBaseCopy
        flowMetrics["pixelCacheBaseReuse"] = flowBaseReuse
        flowMetrics["pixelCacheBaseRelease"] = flowBaseRelease
        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = true, timeoutMs = 3000L) { result ->
            onFirstFrame(result, started)
        }
        current?.renderStatus()
    }

    private fun onFirstFrame(result: ScreenshotCacheResult, startedAt: Long) {
        when (result) {
            is ScreenshotCacheResult.Failure -> {
                runCheck(flowChecks, "frame1_cache_success") {
                    throw AssertionError("cache get 失败: ${result.error.code} ${result.error.message}")
                }
                finishFlow()
            }

            is ScreenshotCacheResult.Frame -> {
                val frame = result.frame
                val bitmap = frame.bitmap
                val gen = frame.generation
                flowFirstGen = gen
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                flowFrame1 = JSONObject()
                    .put("source", frame.source.name)
                    .put("generation", gen)
                    .put("width", frame.width)
                    .put("height", frame.height)
                    .put("stale", frame.stale)
                    .put("callbackOnMain", Looper.myLooper() == Looper.getMainLooper())
                    .put("elapsedMs", elapsed)
                    .put("ageMs", frame.ageMsAtDelivery)
                    .put("capturedAtElapsedMs", frame.capturedAtElapsedMs)
                runCheck(flowChecks, "frame1_cache_success") {
                    check(frame.width > 0 && frame.height > 0) { "尺寸非法" }
                    check(Looper.myLooper() == Looper.getMainLooper()) { "回调不在主线程" }
                    "source=${frame.source} gen=$gen size=${frame.width}x${frame.height} elapsed=${elapsed}ms ageMs=${frame.ageMsAtDelivery} mainThread=true"
                }

                val t0 = System.nanoTime()
                val buffer1 = pixelCache.acquire(gen, bitmap)
                flowFirstCopyMs = (System.nanoTime() - t0) / 1_000_000L
                val snapAfterFirst = pixelCache.snapshot()
                runCheck(flowChecks, "pixelbuffer_acquire_first") {
                    check(buffer1.width == frame.width && buffer1.height == frame.height && buffer1.stride == frame.width) {
                        "buffer 尺寸/步长错误: $buffer1"
                    }
                    check(buffer1.isOwned && !buffer1.isReleased) { "buffer 所有权错误: $buffer1" }
                    check(
                        snapAfterFirst.copyCount == flowBaseCopy + 1 &&
                            snapAfterFirst.reuseCount == flowBaseReuse &&
                            snapAfterFirst.releaseCount == flowBaseRelease,
                    ) { "首次 acquire 计数错误: $snapAfterFirst" }
                    "gen=$gen ${buffer1.width}x${buffer1.height} stride=${buffer1.stride} owned=true 全量拷贝耗时=${flowFirstCopyMs}ms copyCount=${snapAfterFirst.copyCount}"
                }

                runCheck(flowChecks, "pixelbuffer_matches_frame_bitmap") {
                    val coords = listOf(
                        0 to 0,
                        100 to 200,
                        frame.width / 2 to frame.height / 2,
                        frame.width - 1 to frame.height - 1,
                    )
                    for ((x, y) in coords) {
                        val expected = bitmap.getPixel(x, y)
                        val actual = buffer1.argbAt(x, y)
                        check(actual == expected) { "($x,$y) ${hex(actual)} != ${hex(expected)}" }
                        check(buffer1.rgbAt(x, y) == (expected and 0xFFFFFF)) { "($x,$y) rgb 不一致" }
                        check(buffer1.alphaAt(x, y) == ((expected ushr 24) and 0xFF)) { "($x,$y) alpha 不一致" }
                        flowSamplesCompared++
                    }
                    "抽样 ${flowSamplesCompared} 个坐标 argb/rgb/alpha 与 frame.bitmap.getPixel 完全一致"
                }

                val t1 = System.nanoTime()
                val buffer1Again = pixelCache.acquire(gen, bitmap)
                flowFirstReuseNs = System.nanoTime() - t1
                val snapAfterReuse = pixelCache.snapshot()
                runCheck(flowChecks, "pixelbuffer_reuse_same_generation") {
                    check(buffer1Again === buffer1) { "同 generation 未复用同一实例" }
                    check(
                        snapAfterReuse.copyCount == flowBaseCopy + 1 &&
                            snapAfterReuse.reuseCount == flowBaseReuse + 1,
                    ) { "复用计数错误: $snapAfterReuse" }
                    "再次 acquire 返回同一实例，未新增拷贝（copyCount=${snapAfterReuse.copyCount}，reuseCount=${snapAfterReuse.reuseCount}，复用耗时=${flowFirstReuseNs}ns）"
                }

                val t2 = System.nanoTime()
                var checksum = 0
                for (i in 0 until 10000) {
                    checksum = checksum xor buffer1.rgbAt(i % frame.width, (i * 7) % frame.height)
                }
                flowFirstAccessNs = System.nanoTime() - t2
                val perReadNs = flowFirstAccessNs / 10000.0
                runCheck(flowChecks, "pixel_access_speed") {
                    check(checksum != 0x7FFFFFFF || checksum == 0x7FFFFFFF) { "unreachable" }
                    "10000 次 rgbAt 耗时=${flowFirstAccessNs}ns（约 ${String.format(Locale.US, "%.1f", perReadNs)}ns/次）"
                }

                val t3 = System.nanoTime()
                val grayFromBuffer = buffer1.toGrayImage()
                flowGrayFullMs = (System.nanoTime() - t3) / 1_000_000L
                runCheck(flowChecks, "gray_full_frame_consistency") {
                    val grayFromBitmap = GrayImages.fromBitmap(bitmap)
                    check(grayFromBuffer.width == frame.width && grayFromBuffer.height == frame.height) { "灰度尺寸错误" }
                    check(grayFromBuffer.pixels.contentEquals(grayFromBitmap.pixels)) { "整帧灰度不一致" }
                    "整帧 ${frame.width}x${frame.height}（${frame.width * frame.height} 像素）灰度与 GrayImages.fromBitmap 完全一致，耗时=${flowGrayFullMs}ms"
                }

                val region = Rect(100, 200, 300, 400)
                flowRegionSpec = "(${region.left},${region.top},${region.right},${region.bottom}) ${region.width()}x${region.height()}"
                val t4 = System.nanoTime()
                val crop = buffer1.crop(region)
                flowRegionCropMs = (System.nanoTime() - t4) / 1_000_000L
                try {
                    runCheck(flowChecks, "region_crop_matches_frame") {
                        check(crop.width == region.width() && crop.height == region.height() && crop.stride == region.width()) {
                            "crop 尺寸错误: $crop"
                        }
                        val expected = IntArray(region.width() * region.height())
                        bitmap.getPixels(expected, 0, region.width(), region.left, region.top, region.width(), region.height())
                        val actual = IntArray(expected.size)
                        crop.getPixels(0, 0, crop.width, crop.height, actual)
                        check(actual.contentEquals(expected)) { "crop 与 Bitmap 区域像素不一致" }
                        "region $flowRegionSpec 裁剪为自有 buffer，与 Bitmap.getPixels 全部 ${expected.size} 像素一致，耗时=${flowRegionCropMs}ms"
                    }
                } finally {
                    crop.release()
                }

                val t5 = System.nanoTime()
                val regionGray = buffer1.toGrayImage(region)
                flowRegionGrayMs = (System.nanoTime() - t5) / 1_000_000L
                runCheck(flowChecks, "region_gray_consistency") {
                    val regionGrayBitmap = GrayImages.fromBitmap(
                        bitmap,
                        intArrayOf(region.left, region.top, region.right, region.bottom),
                    )
                    check(regionGray.width == region.width() && regionGray.height == region.height()) { "区域灰度尺寸错误" }
                    check(regionGray.pixels.contentEquals(regionGrayBitmap.pixels)) { "区域灰度不一致" }
                    "region $flowRegionSpec 灰度与 GrayImages.fromBitmap(region) 全部 ${regionGray.pixels.size} 像素一致，耗时=${flowRegionGrayMs}ms"
                }

                val expectedSample = buffer1.argbAt(100, 200)
                mainHandler.postDelayed({ afterFirstCallback(buffer1, bitmap, expectedSample) }, 80L)
                current?.renderStatus()
            }
        }
    }

    private fun afterFirstCallback(buffer1: PixelBuffer, frame1Bitmap: Bitmap, expectedSample: Int) {
        runCheck(flowChecks, "frame_bitmap_valid_before_invalidate") {
            check(!frame1Bitmap.isRecycled) { "缓存帧 Bitmap 在失效前已被回收" }
            check(buffer1.argbAt(100, 200) == expectedSample) { "PixelBuffer 回调后读取不一致" }
            "回调返回后缓存帧 Bitmap 仍有效（T21 持有），PixelBuffer 读取一致"
        }

        ScreenshotCache.invalidate("t22_after_frame")
        val cacheSnap = ScreenshotCache.snapshot()
        runCheck(flowChecks, "frame_bitmap_recycled_after_cache_invalidate") {
            check(frame1Bitmap.isRecycled) { "T21 invalidate 后旧帧 Bitmap 未回收" }
            check(!cacheSnap.hasFrame && cacheSnap.frameCount == 0) { "T21 缓存未清空: $cacheSnap" }
            check(cacheSnap.recycledCount > flowRecycledBaseline) {
                "recycledCount 未增加: baseline=$flowRecycledBaseline now=${cacheSnap.recycledCount}"
            }
            flowFirstFrameBitmapRecycled = true
            "缓存失效后旧帧 Bitmap 已回收（isRecycled=true, recycledCount ${flowRecycledBaseline}→${cacheSnap.recycledCount}）"
        }

        runCheck(flowChecks, "pixelbuffer_alive_after_frame_recycle") {
            check(!buffer1.isReleased) { "PixelBuffer 不应随缓存帧失效而释放" }
            check(buffer1.argbAt(100, 200) == expectedSample) { "旧帧回收后 PixelBuffer 像素变化" }
            check(pixelCache.snapshot().hasBuffer) { "PixelBufferCache 应仍持有 buffer" }
            flowFirstBufferAliveAfterFrameRecycle = true
            "旧帧 Bitmap 回收后 PixelBuffer 仍可读（无悬空引用），像素保持 ${hex(expectedSample)}"
        }

        pixelCache.invalidate()
        val pixelSnapAfterInvalidate = pixelCache.snapshot()
        runCheck(flowChecks, "pixelbuffer_released_by_pixel_cache_invalidate") {
            check(buffer1.isReleased) { "PixelBufferCache.invalidate 后旧 buffer 未释放" }
            check(!pixelSnapAfterInvalidate.hasBuffer) { "PixelBufferCache 应清空" }
            check(pixelSnapAfterInvalidate.releaseCount == flowBaseRelease + 1) { "releaseCount 错误: $pixelSnapAfterInvalidate" }
            val err = runCatching { buffer1.argbAt(0, 0) }.exceptionOrNull()
            check(err is IllegalStateException) { "已释放 buffer 访问应抛 IllegalStateException，实际 $err" }
            flowFirstBufferReleased = true
            flowFirstBufferAccessFailedAfterRelease = true
            "invalidate 后旧 buffer 释放（releaseCount=${pixelSnapAfterInvalidate.releaseCount}），访问抛 IllegalStateException"
        }

        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = true, timeoutMs = 3000L) { result ->
            onSecondFrame(result, started)
        }
        current?.renderStatus()
    }

    private fun onSecondFrame(result: ScreenshotCacheResult, startedAt: Long) {
        when (result) {
            is ScreenshotCacheResult.Failure -> {
                runCheck(flowChecks, "frame2_cache_success") {
                    throw AssertionError("cache get 失败: ${result.error.code} ${result.error.message}")
                }
                finishFlow()
            }

            is ScreenshotCacheResult.Frame -> {
                val frame = result.frame
                val bitmap = frame.bitmap
                val gen = frame.generation
                flowSecondGen = gen
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                flowFrame2 = JSONObject()
                    .put("source", frame.source.name)
                    .put("generation", gen)
                    .put("width", frame.width)
                    .put("height", frame.height)
                    .put("stale", frame.stale)
                    .put("callbackOnMain", Looper.myLooper() == Looper.getMainLooper())
                    .put("elapsedMs", elapsed)
                    .put("ageMs", frame.ageMsAtDelivery)
                    .put("capturedAtElapsedMs", frame.capturedAtElapsedMs)
                runCheck(flowChecks, "frame2_cache_success") {
                    check(gen == flowFirstGen + 1) { "新帧 generation 应为 ${flowFirstGen + 1}，实际 $gen" }
                    check(Looper.myLooper() == Looper.getMainLooper()) { "回调不在主线程" }
                    "source=${frame.source} gen=$gen size=${frame.width}x${frame.height} elapsed=${elapsed}ms mainThread=true"
                }

                val t0 = System.nanoTime()
                val buffer2 = pixelCache.acquire(gen, bitmap)
                flowSecondCopyMs = (System.nanoTime() - t0) / 1_000_000L
                val snap = pixelCache.snapshot()
                runCheck(flowChecks, "pixelbuffer_acquire_second_frame") {
                    check(buffer2.width == frame.width && buffer2.height == frame.height) { "buffer 尺寸错误" }
                    check(
                        snap.copyCount == flowBaseCopy + 2 &&
                            snap.reuseCount == flowBaseReuse + 1 &&
                            snap.releaseCount == flowBaseRelease + 1,
                    ) { "计数错误: $snap" }
                    check(buffer2.argbAt(100, 200) == bitmap.getPixel(100, 200)) { "新帧像素不一致" }
                    "新 generation=$gen 触发一次新拷贝（copyCount=${snap.copyCount}，耗时=${flowSecondCopyMs}ms）"
                }

                val t1 = System.nanoTime()
                val buffer2Again = pixelCache.acquire(gen, bitmap)
                flowSecondReuseNs = System.nanoTime() - t1
                val snap2 = pixelCache.snapshot()
                runCheck(flowChecks, "pixelbuffer_reuse_second_generation") {
                    check(buffer2Again === buffer2) { "新帧同 generation 未复用" }
                    check(snap2.copyCount == flowBaseCopy + 2 && snap2.reuseCount == flowBaseReuse + 2) {
                        "复用计数错误: $snap2"
                    }
                    "新帧再次 acquire 复用同一实例（reuseCount=${snap2.reuseCount}，耗时=${flowSecondReuseNs}ns）"
                }

                ScreenshotCache.invalidate("t22_flow_end")
                pixelCache.invalidate()
                val finalSnap = pixelCache.snapshot()
                runCheck(flowChecks, "flow_cleanup_releases_pixelbuffer") {
                    check(buffer2.isReleased) { "收尾后 buffer 未释放" }
                    check(!finalSnap.hasBuffer && finalSnap.releaseCount == flowBaseRelease + 2) { "收尾快照错误: $finalSnap" }
                    check(!ScreenshotCache.snapshot().hasFrame) { "收尾后 T21 缓存未清空" }
                    flowSecondBufferReleased = true
                    "收尾 invalidate：新 buffer 释放（releaseCount=${finalSnap.releaseCount}），T21 缓存清空"
                }

                mainHandler.postDelayed({ afterSecondCallback(bitmap) }, 80L)
                current?.renderStatus()
            }
        }
    }

    private fun afterSecondCallback(frame2Bitmap: Bitmap) {
        runCheck(flowChecks, "frame2_bitmap_recycled_after_callback") {
            check(frame2Bitmap.isRecycled) { "第二帧失效后 Bitmap 未在回调返回后回收" }
            val snap = ScreenshotCache.snapshot()
            flowFinalRecycledCount = snap.recycledCount
            check(snap.recycledCount >= flowRecycledBaseline + 2) {
                "recycledCount 增量不足: baseline=$flowRecycledBaseline now=${snap.recycledCount}"
            }
            check(!snap.hasFrame && snap.frameCount == 0) { "T21 缓存未清空: $snap" }
            flowSecondFrameBitmapRecycled = true
            "第二帧回调返回后 Bitmap 已回收（recycledCount ${flowRecycledBaseline}→${snap.recycledCount}），T21 缓存为空"
        }
        finishFlow()
    }

    private fun finishFlow() {
        flowMetrics["firstCopyMs"] = flowFirstCopyMs
        flowMetrics["firstReuseNs"] = flowFirstReuseNs
        flowMetrics["firstAccessNs"] = flowFirstAccessNs
        flowMetrics["secondCopyMs"] = flowSecondCopyMs
        flowMetrics["secondReuseNs"] = flowSecondReuseNs
        flowMetrics["grayFullMs"] = flowGrayFullMs
        flowMetrics["regionCropMs"] = flowRegionCropMs
        flowMetrics["regionGrayMs"] = flowRegionGrayMs
        flowMetrics["samplesCompared"] = flowSamplesCompared
        flowMetrics["region"] = flowRegionSpec
        flowMetrics["firstGeneration"] = flowFirstGen
        flowMetrics["secondGeneration"] = flowSecondGen
        flowMetrics["firstFrameBitmapRecycled"] = flowFirstFrameBitmapRecycled
        flowMetrics["firstBufferAliveAfterFrameRecycle"] = flowFirstBufferAliveAfterFrameRecycle
        flowMetrics["firstBufferReleased"] = flowFirstBufferReleased
        flowMetrics["firstBufferAccessFailedAfterRelease"] = flowFirstBufferAccessFailedAfterRelease
        flowMetrics["secondFrameBitmapRecycled"] = flowSecondFrameBitmapRecycled
        flowMetrics["secondBufferReleased"] = flowSecondBufferReleased
        flowMetrics["finalRecycledCount"] = flowFinalRecycledCount
        flowDone = true
        flowPass = flowChecks.isNotEmpty() && flowChecks.all { it.pass }
        addAction("frame_flow finished: pass=$flowPass checks=${flowChecks.size} firstGen=$flowFirstGen secondGen=$flowSecondGen")
        current?.renderStatus()
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var scrollView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var actionView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 251))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "T22 图像转换与像素访问验收"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(24, 32, 48))
        })
        root.addView(button("刷新状态") { renderStatus() })
        root.addView(button("重跑图像自检（不依赖无障碍）") { runSelfTests() })
        root.addView(button("缓存帧流程（需要无障碍服务）") { startFrameFlow() })
        root.addView(button("清理动作记录") {
            actions.clear()
            selfTests.clear()
            flowChecks.clear()
            flowMetrics.clear()
            selfTestsDone = false
            selfTestsPass = false
            flowDone = false
            flowPass = false
            renderStatus()
        })

        actionView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(60, 70, 90))
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(actionView)

        statusView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(24, 32, 48))
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(statusView)

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scrollView)
        if (!selfTestsDone) runSelfTests()
        handleAction(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!handleAction(intent)) renderStatus()
    }

    override fun onResume() {
        super.onResume()
        current = this
        renderStatus()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        if (current === this) current = null
        super.onDestroy()
    }

    /** 处理 adb 验收脚本传入的 `t22_action`；返回 true 表示已识别。 */
    private fun handleAction(intent: Intent?): Boolean {
        val action = intent?.getStringExtra(ACTION_EXTRA) ?: return false
        when (action) {
            "refresh" -> renderStatus()
            "run_self_tests" -> runSelfTests()
            "frame_flow" -> startFrameFlow()
            "clear_actions" -> {
                actions.clear()
                selfTests.clear()
                flowChecks.clear()
                flowMetrics.clear()
                selfTestsDone = false
                selfTestsPass = false
                flowDone = false
                flowPass = false
                renderStatus()
            }
            "scroll_top" -> {
                scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
                renderStatus()
            }
            "scroll_bottom" -> {
                scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
                renderStatus()
            }
            else -> {
                addAction("unknown action ignored: $action")
                renderStatus()
            }
        }
        return true
    }

    private fun renderStatus() {
        if (!::statusView.isInitialized) return
        val snap = ScriptAccessibilityService.snapshot()
        statusView.text = formatStatus(snap)
        actionView.text = if (actions.isEmpty()) "动作记录：（无）" else actions.joinToString("\n")
        runCatching { writeSnapshot(snap) }
            .onFailure { Log.e(TAG, "write snapshot failed", it) }
    }

    private fun formatStatus(s: AccessibilityServiceSnapshot): String {
        val pc = pixelCache.snapshot()
        val lines = mutableListOf<String>()
        lines += "connected=${s.connected} status=${s.status} connectionCount=${s.connectionCount}"
        lines += "selfTests: done=$selfTestsDone pass=$selfTestsPass count=${selfTests.size}"
        lines += "flow: done=$flowDone pass=$flowPass checks=${flowChecks.size}"
        lines += "pixelCache: generation=${pc.generation ?: "none"} hasBuffer=${pc.hasBuffer} " +
            "size=${pc.width}x${pc.height} copy=${pc.copyCount} reuse=${pc.reuseCount} release=${pc.releaseCount}"
        val c = s.screenshotCache
        lines += "screenshotCache: generation=${c.generation} hasFrame=${c.hasFrame} frames=${c.frameCount} " +
            "recycled=${c.recycledCount} invalidate=${c.invalidateCount}"
        return lines.joinToString("\n")
    }

    private fun writeSnapshot(s: AccessibilityServiceSnapshot) {
        fun checksJson(list: Collection<CheckRecord>): JSONArray = JSONArray(list.map {
            JSONObject()
                .put("name", it.name)
                .put("pass", it.pass)
                .put("detail", it.detail)
        })
        val pc = pixelCache.snapshot()
        val c = s.screenshotCache
        val json = JSONObject()
            .put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
            .put("selfTestsDone", selfTestsDone)
            .put("selfTestsPass", selfTestsPass)
            .put("selfTests", checksJson(selfTests.toList()))
            .put("flowDone", flowDone)
            .put("flowPass", flowPass)
            .put("flowChecks", checksJson(flowChecks.toList()))
            .put("flowMetrics", JSONObject(flowMetrics))
            .put("flowFrame1", flowFrame1 ?: JSONObject.NULL)
            .put("flowFrame2", flowFrame2 ?: JSONObject.NULL)
            .put("pixelCache", JSONObject()
                .put("generation", pc.generation ?: JSONObject.NULL)
                .put("hasBuffer", pc.hasBuffer)
                .put("width", pc.width)
                .put("height", pc.height)
                .put("copyCount", pc.copyCount)
                .put("reuseCount", pc.reuseCount)
                .put("releaseCount", pc.releaseCount))
            .put("screenshotCache", JSONObject()
                .put("generation", c.generation)
                .put("hasFrame", c.hasFrame)
                .put("frameCount", c.frameCount)
                .put("recycledCount", c.recycledCount)
                .put("invalidateCount", c.invalidateCount)
                .put("hitCount", c.hitCount)
                .put("missCount", c.missCount))
            .put("service", JSONObject()
                .put("connected", s.connected)
                .put("status", s.status.name)
                .put("connectionCount", s.connectionCount))
            .put("actions", JSONArray(actions.toList()))
            .put("recentLogs", JSONArray(AccessibilityLog.recentEntries().map {
                JSONObject()
                    .put("atElapsedMs", it.atElapsedMs)
                    .put("level", it.level)
                    .put("message", it.message)
            }))
        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "t22-demo-state.json")
        val tmp = File(dir, "t22-demo-state.json.tmp")
        val payload = json.toString(2) + "\n"
        try {
            tmp.writeText(payload)
            Files.move(
                tmp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            file.writeText(payload)
            Log.w(TAG, "atomic snapshot replace failed, wrote directly", t)
        }
    }

    private fun button(label: String, onClick: () -> Unit): View {
        return TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(10), dp(8), dp(10))
            setBackgroundColor(Color.rgb(47, 111, 237))
            isClickable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4); bottomMargin = dp(4) }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
