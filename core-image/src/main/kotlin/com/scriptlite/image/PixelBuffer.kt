package com.scriptlite.image

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * RGBA 通道值，每通道 0..255，alpha 默认不透明。
 *
 * 与 Android 的 ARGB 整数布局互转：[toArgb] 为 `0xAARRGGBB`（与 `Bitmap.getPixel`/`Color` 一致）。
 * 该类型用于需要结构化通道访问的场景；逐像素高频扫描请使用 [PixelBuffer.argbAt] /
 * [PixelBuffer.rgbAt] / 内部原始数组，避免每像素分配对象。
 */
data class Rgba(
    val r: Int,
    val g: Int,
    val b: Int,
    val a: Int = 255,
) {
    init {
        require(r in 0..255) { "r 必须在 0..255: $r" }
        require(g in 0..255) { "g 必须在 0..255: $g" }
        require(b in 0..255) { "b 必须在 0..255: $b" }
        require(a in 0..255) { "a 必须在 0..255: $a" }
    }

    /** 转为 Android `0xAARRGGBB` 整数。 */
    fun toArgb(): Int = (a shl 24) or (r shl 16) or (g shl 8) or b

    companion object {
        /** 从 Android `0xAARRGGBB` 整数解析通道。 */
        fun fromArgb(argb: Int): Rgba = Rgba(
            r = (argb shr 16) and 0xFF,
            g = (argb shr 8) and 0xFF,
            b = argb and 0xFF,
            a = (argb ushr 24) and 0xFF,
        )
    }
}

/**
 * 只读 ARGB_8888 像素缓冲区（T22 图像转换与像素访问层）。
 *
 * ## 通道布局与行步长
 * - 每个像素是一个 32 位 Android 颜色整数 `0xAARRGGBB`（通道顺序 A、R、G、B；每通道 8 位，
 *   共 4 通道 / 4 字节）；[argbAt] 返回完整值，[rgbAt] 屏蔽 alpha 返回 `0xRRGGBB`；
 * - 行步长 [stride] 以**像素**为单位（不是字节）：第 `y` 行第 `x` 列元素下标为
 *   `y * stride + x`，`stride >= width`，允许行尾 padding；底层数组至少需要 `stride * height` 个元素；
 * - 灰度图 [GrayImage] 为单通道 8-bit（0..255）、紧凑行布局（步长 = width）。
 *
 * ## 内存所有权与生命周期
 * - [fromBitmap] / [fromPixels] / [crop] / [fromGray] / [copy] 为**拷贝语义**：创建自有 `IntArray`，
 *   不持有源 Bitmap（Bitmap 之后被 recycle 也不影响 PixelBuffer），`isOwned = true`；
 * - [wrap] 为**借用语义**：不复制，直接引用调用方传入的 `IntArray`，`isOwned = false`；调用方保留
 *   数组所有权并保证 PixelBuffer 使用期间数组不被修改/替换；[release] 只解除引用，不会修改原数组；
 * - 任何 PixelBuffer 都不持有 [Bitmap]，也不负责 recycle Bitmap；[toBitmap] 会创建新的 Bitmap，
 *   所有权归调用方，需由调用方 `recycle()`；
 * - 自有 PixelBuffer 的释放责任在持有者：不再使用时调用 [release]（幂等）解除对内部数组的引用，
 *   便于大图及时被 GC 回收；[PixelBufferCache] 会在换代/失效时自动释放旧 buffer；
 * - [release] 之后任何读取/转换都会抛 [IllegalStateException]。
 *
 * ## 与 T21 截图缓存衔接
 * T21 的 `ScreenshotFrame.bitmap` 是只读借用、仅在回调/下次刷新/失效前有效。把缓存帧交给像素层时：
 * 1. 在 `ScreenshotCache.get` 回调内用 `PixelBufferCache.acquire(frame.generation, frame.bitmap)`
 *    按帧 `generation` 复用同一个 PixelBuffer：同一缓存帧只做**一次** `getPixels` 全量拷贝，
 *    同一帧内的多次 `findColor`/`findImage`/区域读取不再拷贝；
 * 2. 缓存帧刷新（generation 变化）或失效后，旧 PixelBuffer 被释放、新帧重新拷贝一次；
 * 3. PixelBuffer 拥有独立数组，缓存层回收 `frame.bitmap` 后 PixelBuffer 仍可安全读取，不会悬空；
 *    若只需跨帧长期持有，用 [copy] 取得独立副本并自行管理生命周期。
 *
 * ## 边界约定
 * - 单像素读取 [argbAt] 等坐标越界抛 [IndexOutOfBoundsException]；
 * - [clipRegion] / [crop] / [toGrayImage] / [toBitmap] 的 `region` 按图像边界裁剪，裁剪后为空或
 *   输入本身为空抛 [IllegalArgumentException]（与 [TemplateMatcher] 现有 region 语义一致）；
 * - [getPixels] 与 Android `Bitmap.getPixels` 一致，要求矩形完全位于图像内，越界抛
 *   [IllegalArgumentException]。
 */
class PixelBuffer private constructor(
    val width: Int,
    val height: Int,
    val stride: Int,
    private var data: IntArray,
    val isOwned: Boolean,
) : AutoCloseable {
    @Volatile
    private var released: Boolean = false

    val isReleased: Boolean
        get() = released

    /** 有效像素数（width * height，不含行尾 padding）。 */
    val pixelCount: Int
        get() = width * height

    /** 通道数（ARGB_8888 为 4）。 */
    val channelCount: Int
        get() = CHANNELS

    /** 每像素字节数（ARGB_8888 为 4）。 */
    val bytesPerPixel: Int
        get() = BYTES_PER_PIXEL

    /**
     * 读取单像素完整 ARGB（`0xAARRGGBB`）。
     * @throws IndexOutOfBoundsException 坐标越界
     * @throws IllegalStateException 已 [release]
     */
    fun argbAt(x: Int, y: Int): Int {
        val p = requireUsable()
        if (x < 0 || x >= width || y < 0 || y >= height) {
            throw IndexOutOfBoundsException("像素坐标越界: ($x,$y) in ${width}x${height}")
        }
        return p[y * stride + x]
    }

    /** 读取单像素 RGB（`0xRRGGBB`，屏蔽 alpha）。 */
    fun rgbAt(x: Int, y: Int): Int = argbAt(x, y) and 0xFFFFFF

    /** 读取单像素 alpha（0..255）。 */
    fun alphaAt(x: Int, y: Int): Int = (argbAt(x, y) ushr 24) and 0xFF

    fun redAt(x: Int, y: Int): Int = (argbAt(x, y) shr 16) and 0xFF

    fun greenAt(x: Int, y: Int): Int = (argbAt(x, y) shr 8) and 0xFF

    fun blueAt(x: Int, y: Int): Int = argbAt(x, y) and 0xFF

    /** 读取单像素为 [Rgba]（每次分配对象，高频路径请用 primitive 方法）。 */
    fun rgbaAt(x: Int, y: Int): Rgba = Rgba.fromArgb(argbAt(x, y))

    /**
     * 将 [region] 裁剪到图像边界并返回裁剪后的矩形（不修改入参）。
     * @throws IllegalArgumentException region 为空（left>=right 或 top>=bottom）或裁剪后为空
     */
    fun clipRegion(region: Rect): Rect =
        clipRegion(PixelRegion.fromRect(region)).toRect()

    internal fun clipRegion(region: PixelRegion): PixelRegion {
        requireUsable()
        return clipRect(region, width, height)
    }

    /**
     * 拷贝读取 [region] 区域像素到调用方提供的数组（与 Android `Bitmap.getPixels` 语义一致）。
     *
     * 矩形必须完全位于图像内（不做自动裁剪；需要自动裁剪请先调用 [clipRegion] 或 [crop]）。
     * 输出布局为紧凑 ARGB 行，`dest[destOffset + row * destStride + col]`。
     *
     * @throws IllegalArgumentException 矩形越界/为空、destStride < width、dest 容量不足或 offset 非法
     */
    fun getPixels(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        dest: IntArray,
        destOffset: Int = 0,
        destStride: Int = width,
    ) {
        val p = requireUsable()
        require(width > 0 && height > 0) { "读取尺寸必须大于 0: ${width}x$height" }
        require(x >= 0 && y >= 0 && x + width <= this.width && y + height <= this.height) {
            "读取区域越界: ($x,$y,${width}x$height) in ${this.width}x${this.height}"
        }
        require(destStride >= width) { "destStride 必须 >= width($width): $destStride" }
        require(destOffset >= 0) { "destOffset 不能为负: $destOffset" }
        val needed = destOffset.toLong() + destStride.toLong() * (height - 1) + width
        require(needed <= dest.size.toLong()) {
            "dest 容量不足: 需要 $needed，实际 ${dest.size}"
        }
        for (row in 0 until height) {
            System.arraycopy(p, (y + row) * stride + x, dest, destOffset + row * destStride, width)
        }
    }

    /**
     * 拷贝 [region]（自动裁剪到图像边界）为新的自有 PixelBuffer，紧凑行布局（stride = 裁剪后宽度）。
     * @throws IllegalArgumentException region 为空或裁剪后为空
     */
    fun crop(region: Rect): PixelBuffer = crop(PixelRegion.fromRect(region))

    internal fun crop(region: PixelRegion): PixelBuffer {
        val p = requireUsable()
        val r = clipRect(region, width, height)
        val w = r.width
        val h = r.height
        val out = IntArray(w * h)
        for (row in 0 until h) {
            System.arraycopy(p, (r.top + row) * stride + r.left, out, row * w, w)
        }
        return PixelBuffer(w, h, w, out, isOwned = true)
    }

    /**
     * 转为灰度图（BT.601 亮度，与 [GrayImages.fromBitmap] 使用同一公式）。
     *
     * @param region null 转换整图；非 null 时自动裁剪到图像边界，仅转换该区域（不拷贝整图 RGB）。
     * @throws IllegalArgumentException region 为空或裁剪后为空
     */
    fun toGrayImage(region: Rect? = null): GrayImage =
        toGrayImage(region?.let(PixelRegion::fromRect))

    internal fun toGrayImage(region: PixelRegion?): GrayImage {
        val p = requireUsable()
        val r = if (region == null) PixelRegion(0, 0, width, height) else clipRect(region, width, height)
        val w = r.width
        val h = r.height
        val out = IntArray(w * h)
        for (row in 0 until h) {
            val srcBase = (r.top + row) * stride + r.left
            val dstBase = row * w
            for (col in 0 until w) {
                val c = p[srcBase + col]
                out[dstBase + col] = rgbToLuma((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
            }
        }
        return GrayImage(w, h, out)
    }

    /**
     * 转为新的可变 ARGB_8888 软件 Bitmap；所有权归调用方，调用方负责 `recycle()`。
     *
     * @param region null 转换整图；非 null 时自动裁剪到图像边界
     * @throws IllegalArgumentException region 为空或裁剪后为空
     */
    fun toBitmap(region: Rect? = null): Bitmap {
        val p = requireUsable()
        val r = if (region == null) {
            PixelRegion(0, 0, width, height)
        } else {
            clipRect(PixelRegion.fromRect(region), width, height)
        }
        val w = r.width
        val h = r.height
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.setHasAlpha(true)
        if (r.left == 0 && r.top == 0 && w == width && h == height) {
            bitmap.setPixels(p, 0, stride, 0, 0, width, height)
        } else {
            val out = IntArray(w * h)
            for (row in 0 until h) {
                System.arraycopy(p, (r.top + row) * stride + r.left, out, row * w, w)
            }
            bitmap.setPixels(out, 0, w, 0, 0, w, h)
        }
        return bitmap
    }

    /** 深拷贝为紧凑的自有 PixelBuffer（stride = width）；跨帧/跨回调长期持有请用此方法。 */
    fun copy(): PixelBuffer {
        val p = requireUsable()
        val out = IntArray(width * height)
        if (stride == width) {
            System.arraycopy(p, 0, out, 0, out.size)
        } else {
            for (row in 0 until height) {
                System.arraycopy(p, row * stride, out, row * width, width)
            }
        }
        return PixelBuffer(width, height, width, out, isOwned = true)
    }

    /**
     * 释放 PixelBuffer：标记已释放并解除对内部数组的引用（幂等）。
     * 自有数组交由 GC 回收；借用数组不受影响；不涉及任何 Bitmap。
     */
    fun release() {
        if (!released) {
            released = true
            data = EMPTY
        }
    }

    override fun close() = release()

    internal fun rawPixels(): IntArray = requireUsable()

    private fun requireUsable(): IntArray {
        if (released) throw IllegalStateException("PixelBuffer 已释放")
        return data
    }

    override fun toString(): String =
        "PixelBuffer(${width}x$height, stride=$stride, owned=$isOwned, released=$isReleased)"

    companion object {
        const val CHANNELS: Int = 4
        const val BYTES_PER_PIXEL: Int = 4

        private val EMPTY = IntArray(0)

        private fun clipRect(region: PixelRegion, width: Int, height: Int): PixelRegion {
            require(region.left < region.right && region.top < region.bottom) {
                "region 为空: $region"
            }
            val left = max(0, region.left)
            val top = max(0, region.top)
            val right = min(width, region.right)
            val bottom = min(height, region.bottom)
            require(left < right && top < bottom) {
                "region 完全超出图像范围: $region (${width}x${height})"
            }
            return PixelRegion(left, top, right, bottom)
        }

        internal fun checkBitmapReadable(bitmap: Bitmap) {
            require(!bitmap.isRecycled) { "Bitmap 已回收" }
            require(bitmap.config != Bitmap.Config.HARDWARE) {
                "不支持 HARDWARE Bitmap，请先 copy(ARGB_8888, false) 转为软件 Bitmap"
            }
            require(bitmap.width > 0 && bitmap.height > 0) {
                "Bitmap 尺寸非法: ${bitmap.width}x${bitmap.height}"
            }
        }

        /**
         * 从 Bitmap 拷贝整图或 [region] 区域（自动裁剪到 Bitmap 边界）为自有 PixelBuffer。
         *
         * 一次 `getPixels` 拷贝，不逐像素 `getPixel`；不持有 Bitmap，Bitmap 之后被 recycle 不影响结果。
         * 支持软件 Bitmap（推荐 ARGB_8888）；HARDWARE Bitmap 不可读，会抛 [IllegalArgumentException]。
         *
         * @throws IllegalArgumentException Bitmap 已回收/尺寸非法/HARDWARE/region 为空或完全越界
         */
        fun fromBitmap(bitmap: Bitmap): PixelBuffer = fromBitmap(bitmap, null)

        fun fromBitmap(bitmap: Bitmap, region: Rect?): PixelBuffer {
            checkBitmapReadable(bitmap)
            val r = if (region == null) {
                PixelRegion(0, 0, bitmap.width, bitmap.height)
            } else {
                clipRect(PixelRegion.fromRect(region), bitmap.width, bitmap.height)
            }
            val w = r.width
            val h = r.height
            val out = IntArray(w * h)
            bitmap.getPixels(out, 0, w, r.left, r.top, w, h)
            return PixelBuffer(w, h, w, out, isOwned = true)
        }

        /**
         * 从 IntArray **拷贝**创建自有 PixelBuffer（ARGB_8888，`stride` 默认 width）。
         * 输入数组修改不影响 PixelBuffer。
         */
        fun fromPixels(
            width: Int,
            height: Int,
            pixels: IntArray,
            stride: Int = width,
        ): PixelBuffer {
            validateLayout(width, height, pixels.size, stride)
            val copy = pixels.copyOf(stride * height)
            return PixelBuffer(width, height, stride, copy, isOwned = true)
        }

        /**
         * **零拷贝借用**外部 IntArray 创建只读 PixelBuffer（ARGB_8888，`stride` 默认 width）。
         *
         * 所有权约定：调用方保留数组所有权，并保证 PixelBuffer 使用期间数组内容不被修改/替换；
         * [release] 只解除引用，不修改数组。适合单测、已有像素数据或调用方自行管理内存的场景。
         */
        fun wrap(
            width: Int,
            height: Int,
            pixels: IntArray,
            stride: Int = width,
        ): PixelBuffer {
            validateLayout(width, height, pixels.size, stride)
            return PixelBuffer(width, height, stride, pixels, isOwned = false)
        }

        /** 灰度图 → 自有 ARGB_8888 PixelBuffer（r=g=b=灰度值，alpha=255）。 */
        fun fromGray(gray: GrayImage): PixelBuffer {
            val src = gray.pixels
            val out = IntArray(gray.width * gray.height)
            for (i in src.indices) {
                val v = src[i] and 0xFF
                out[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
            return PixelBuffer(gray.width, gray.height, gray.width, out, isOwned = true)
        }

        private fun validateLayout(width: Int, height: Int, pixelArraySize: Int, stride: Int) {
            require(width > 0 && height > 0) { "非法尺寸 ${width}x$height" }
            require(stride >= width) { "stride 必须 >= width($width): $stride" }
            val needed = stride.toLong() * height
            require(needed <= Int.MAX_VALUE) { "stride*height 溢出: $stride*$height" }
            require(pixelArraySize >= needed) {
                "像素数组长度不足: 需要 $needed，实际 $pixelArraySize"
            }
        }
    }
}

/** 灰度图 → 自有 ARGB_8888 PixelBuffer（便捷扩展，等价于 [PixelBuffer.fromGray]）。 */
fun GrayImage.toPixelBuffer(): PixelBuffer = PixelBuffer.fromGray(this)

/** [PixelBufferCache] 可观测快照。 */
data class PixelBufferCacheSnapshot(
    val generation: Long? = null,
    val hasBuffer: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val copyCount: Long = 0L,
    val reuseCount: Long = 0L,
    val releaseCount: Long = 0L,
)

/**
 * 按帧 `generation` 复用 [PixelBuffer] 的适配器（把 T21 缓存帧交给像素层，避免重复全量拷贝）。
 *
 * 典型用法（在 `ScreenshotCache.get` 回调内）：
 * ```
 * val pixels = pixelCache.acquire(frame.generation, frame.bitmap)
 * // 同一 generation 的后续 acquire 直接返回同一 PixelBuffer，不再 getPixels
 * val color = pixels.rgbAt(x, y)
 * ```
 *
 * 约定：
 * - `generation` 必须随帧内容单调变化（T21 `ScreenshotFrame.generation` 满足：每次刷新成功递增，
 *   失效/断连后重新截图也会递增）；
 * - [acquire] 返回的 PixelBuffer 生命周期由本缓存管理：下一次 generation 变化或 [invalidate] 后
 *   旧 buffer 会被 [PixelBuffer.release]；调用方不要跨帧持有它，需要跨帧请 [PixelBuffer.copy]；
 * - PixelBuffer 不持有 Bitmap：T21 回收旧帧 Bitmap 后，已拷贝的 PixelBuffer 仍可读，不会悬空；
 * - 线程安全（方法同步）；一次全量拷贝约 14MB/1264x2800，每帧只发生一次。
 */
class PixelBufferCache {
    private var generation: Long? = null
    private var current: PixelBuffer? = null
    private var copyCount = 0L
    private var reuseCount = 0L
    private var releaseCount = 0L

    /**
     * 获取 [generation] 对应的 PixelBuffer：同一 generation 复用当前 buffer（[reuseCount]++）；
     * 新 generation 时从 [bitmap] 拷贝一次（[copyCount]++），并释放旧 buffer（[releaseCount]++）。
     */
    @Synchronized
    fun acquire(generation: Long, bitmap: Bitmap): PixelBuffer {
        val existing = current
        if (existing != null && this.generation == generation && !existing.isReleased) {
            reuseCount++
            return existing
        }
        // 先校验源 Bitmap 可读，再释放旧 buffer 以降低大图换代时的峰值内存（避免同时持有两份整图）。
        PixelBuffer.checkBitmapReadable(bitmap)
        val old = current
        if (old != null) {
            old.release()
            releaseCount++
            current = null
            this.generation = null
        }
        val fresh = PixelBuffer.fromBitmap(bitmap)
        current = fresh
        this.generation = generation
        copyCount++
        return fresh
    }

    /** 释放当前 PixelBuffer 并清空 generation（不触碰任何 Bitmap）。 */
    @Synchronized
    fun invalidate() {
        val old = current
        if (old != null) {
            old.release()
            releaseCount++
        }
        current = null
        generation = null
    }

    @Synchronized
    fun snapshot(): PixelBufferCacheSnapshot = PixelBufferCacheSnapshot(
        generation = generation,
        hasBuffer = current != null && !current!!.isReleased,
        width = current?.width ?: 0,
        height = current?.height ?: 0,
        copyCount = copyCount,
        reuseCount = reuseCount,
        releaseCount = releaseCount,
    )
}
