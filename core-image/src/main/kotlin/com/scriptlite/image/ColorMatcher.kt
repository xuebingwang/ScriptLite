package com.scriptlite.image

import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 找色匹配算法（T23）。阈值语义随算法不同，见各枚举说明与 [ColorMatcher]。
 */
enum class ColorMatchAlgorithm {
    /**
     * 每通道容差（默认）：`|ΔR| <= threshold && |ΔG| <= threshold && |ΔB| <= threshold`。
     * threshold 范围 `[0, 255]`，边界包含（`<=`）；整数通道差值下小数阈值等价于向下取整。
     */
    CHANNEL_TOLERANCE,

    /**
     * RGB 欧氏距离：`sqrt(ΔR² + ΔG² + ΔB²) <= threshold`。
     * threshold 范围 `[0, 255*sqrt(3)]`（约 441.673），边界包含（`<=`）。
     */
    EUCLIDEAN_DISTANCE,

    /**
     * 相似度百分比：`(1 - sqrt(ΔR² + ΔG² + ΔB²) / (255*sqrt(3))) * 100 >= threshold`。
     * threshold 范围 `[0, 100]`，表示百分比（如 90.0 = 90%），边界包含（`>=`）；100 仅精确匹配。
     */
    SIMILARITY_PERCENT,
}

/**
 * 找色参数。默认与需求文档/技术方案一致：每通道容差 + threshold = 10。
 *
 * 注意：[threshold] 的含义由 [algorithm] 决定：
 * - [ColorMatchAlgorithm.CHANNEL_TOLERANCE]：每通道最大允许差值，`0..255`；
 * - [ColorMatchAlgorithm.EUCLIDEAN_DISTANCE]：RGB 欧氏距离上限，`0..441.6729559300637`；
 * - [ColorMatchAlgorithm.SIMILARITY_PERCENT]：相似度百分比下限，`0..100`。
 *
 * 切换算法时请显式传入对应量纲的 threshold（默认值 10.0 仅对应每通道容差）。
 */
data class ColorMatchConfig(
    val algorithm: ColorMatchAlgorithm = ColorMatcher.DEFAULT_ALGORITHM,
    val threshold: Double = ColorMatcher.DEFAULT_THRESHOLD.toDouble(),
)

/**
 * 找色命中结果。
 *
 * [x]、[y] 为命中像素在**源 PixelBuffer** 中的绝对坐标（不是相对 region 的偏移）；
 * [score] 为 0..1 的相似度分数：1 表示与目标色完全相同。
 * - [ColorMatchAlgorithm.CHANNEL_TOLERANCE]：`1 - max(|ΔR|,|ΔG|,|ΔB|)/255`；
 * - [ColorMatchAlgorithm.EUCLIDEAN_DISTANCE] / [ColorMatchAlgorithm.SIMILARITY_PERCENT]：
 *   `1 - euclideanDistance / (255*sqrt(3))`。
 */
data class MatchPoint(
    val x: Int,
    val y: Int,
    val score: Float = 1f,
)

/**
 * 找色可观测统计（可选传入 [ColorMatcher.findColor] / [ColorMatcher.findAllColors]）。
 *
 * 每次调用开始时重置；无论成功还是参数校验失败都会更新：
 * - [elapsedNanos]：本次调用总耗时（含参数校验、区域裁剪与扫描）；
 * - [scannedPixels]：实际检查的像素数（首命中/达到上限后提前结束则小于区域面积）；
 * - [hitCount]：本次调用实际找到并返回的命中数（首命中模式为 0 或 1，多结果模式为结果数）；
 * - [searchedRegion]：裁剪到图像边界后实际扫描的区域（参数校验失败时为 null）；
 * - [parameterError]：参数校验失败原因（与抛出的异常消息一致；成功时为 null）。
 */
class ColorSearchStats {
    var elapsedNanos: Long = 0L
    var scannedPixels: Long = 0L
    var hitCount: Int = 0
    var searchedRegion: Rect? = null
    var maxScanPixels: Long = 0L
    var maxResults: Int = 0
    var resultLimitReached: Boolean = false
    var rejected: Boolean = false
    var parameterError: String? = null

    val elapsedMs: Double
        get() = elapsedNanos / 1_000_000.0

    internal fun reset() {
        elapsedNanos = 0L
        scannedPixels = 0L
        hitCount = 0
        searchedRegion = null
        maxScanPixels = 0L
        maxResults = 0
        resultLimitReached = false
        rejected = false
        parameterError = null
    }

    override fun toString(): String =
        "ColorSearchStats(elapsedMs=${"%.3f".format(java.util.Locale.US, elapsedMs)}, " +
            "scannedPixels=$scannedPixels, hitCount=$hitCount, " +
            "searchedRegion=$searchedRegion, maxScanPixels=$maxScanPixels, maxResults=$maxResults, " +
            "resultLimitReached=$resultLimitReached, rejected=$rejected, parameterError=$parameterError)"
}

/**
 * 自实现找色门面（T23，不依赖 OpenCV、不新增依赖）。
 *
 * ## 输入与颜色语义
 * - 输入为 T22 [PixelBuffer]（ARGB_8888，行步长 [PixelBuffer.stride] 以像素为单位）；
 * - 颜色统一按 RGB 通道比较：`r = (color shr 16) and 0xFF`、`g = (color shr 8) and 0xFF`、
 *   `b = color and 0xFF`；目标颜色与源像素的 alpha 均**忽略**（半透明/全透明像素只比较 RGB，
 *   目标颜色带 alpha 位也不影响结果）；
 * - 直接读取 [PixelBuffer] 内部原始数组并按下标 `y * stride + x` 扫描，不复制整图、不逐像素调用
 *   `argbAt`；与 T21/T22 的 `PixelBufferCache` 配合时同一缓存帧只做一次全量拷贝。
 *
 * ## 区域与坐标语义
 * - [region] 必填，按 [PixelBuffer.clipRegion] 自动裁剪到图像边界；region 为空或完全越界抛
 *   `IllegalArgumentException`（与 [TemplateMatcher] / [PixelBuffer] 现有约定一致）；
 * - 命中坐标 [MatchPoint.x]/[MatchPoint.y] 为源图**绝对坐标**（已含 region 偏移）；
 * - 扫描顺序为从上到下、每行从左到右（行优先）；[findColor] 返回首个命中，未找到返回 `null`；
 *   [findAllColors] 返回按扫描顺序排列的命中列表，未找到返回空列表。
 *
 * ## 参数校验（异常风格与 core-image 现有约定一致）
 * - 非法 region / 非法 threshold / 负数 maxResults 抛 `IllegalArgumentException`，消息说明原因；
 * - 已释放的 [PixelBuffer] 由 PixelBuffer 抛 `IllegalStateException`；
 * - 传入 [ColorSearchStats] 时，校验失败原因同步写入 [ColorSearchStats.parameterError]。
 *
 * ## 性能
 * - 扫描循环按算法特化、只做整数/原始类型运算；欧氏距离与相似度用平方距离比较，命中时才开方计算
 *   score；不分配逐像素对象；
 * - 首命中/达到 maxResults 立即停止扫描，[ColorSearchStats.scannedPixels] 反映实际扫描量。
 */
object ColorMatcher {
    /** 默认每通道容差（与需求文档/技术方案一致）。 */
    const val DEFAULT_THRESHOLD: Int = 10

    val DEFAULT_ALGORITHM: ColorMatchAlgorithm = ColorMatchAlgorithm.CHANNEL_TOLERANCE

    /** [findAllColors] 默认最多返回的结果数（避免大区域纯色误用时内存失控）。 */
    const val DEFAULT_MAX_RESULTS: Int = 1000

    /** 每通道容差上限。 */
    const val MAX_CHANNEL_TOLERANCE: Double = 255.0

    /** RGB 欧氏距离上限：`sqrt(3) * 255`。 */
    val MAX_EUCLIDEAN_DISTANCE: Double = sqrt(3.0) * 255.0

    /** 相似度百分比上限。 */
    const val MAX_SIMILARITY_PERCENT: Double = 100.0

    private const val EPS: Double = 1e-9

    /**
     * 在 [buffer] 的 [region] 内查找与 [color] 匹配的首个像素（行优先）。
     *
     * 简洁重载：`threshold` 为 [ColorMatchAlgorithm.CHANNEL_TOLERANCE] 每通道容差（0..255，默认 10）。
     * 需要欧氏距离/相似度百分比时请使用 [ColorMatchConfig] 重载。
     *
     * @param stopRequested T54 停止信号（行/列扫描检查）；收到停止立即返回 `null`，不抛宿主错误
     * @return 命中点（源图绝对坐标与 score）；未找到或 stop 返回 `null`
     * @throws IllegalArgumentException region 为空/完全越界、threshold 越界或 maxResults 非法
     * @throws IllegalStateException buffer 已释放
     */
    fun findColor(
        buffer: PixelBuffer,
        color: Int,
        region: Rect,
        threshold: Int = DEFAULT_THRESHOLD,
        stats: ColorSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): MatchPoint? = findColor(
        buffer = buffer,
        color = color,
        region = region,
        config = ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, threshold.toDouble()),
        stats = stats,
        limits = limits,
        stopRequested = stopRequested,
    )

    /**
     * 在 [buffer] 的 [region] 内查找与 [color] 匹配的首个像素（行优先，支持三种阈值算法）。
     *
     * @param stopRequested T54 停止信号（行/列扫描检查）；收到停止立即返回 `null`，不抛宿主错误
     * @return 命中点（源图绝对坐标与 score）；未找到或 stop 返回 `null`
     * @throws IllegalArgumentException region 为空/完全越界或 config 参数越界
     * @throws IllegalStateException buffer 已释放
     */
    fun findColor(
        buffer: PixelBuffer,
        color: Int,
        region: Rect,
        config: ColorMatchConfig,
        stats: ColorSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): MatchPoint? = findColorInRegion(
        buffer = buffer,
        color = color,
        region = PixelRegion.fromRect(region),
        config = config,
        stats = stats,
        limits = limits,
        stopRequested = stopRequested,
    )

    internal fun findColorInRegion(
        buffer: PixelBuffer,
        color: Int,
        region: PixelRegion,
        config: ColorMatchConfig = ColorMatchConfig(),
        stats: ColorSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): MatchPoint? = scan(
        buffer, color, region, config, maxResults = 1, stats = stats, limits = limits,
        stopRequested = stopRequested,
    ).firstOrNull()

    /**
     * 在 [buffer] 的 [region] 内查找**所有**与 [color] 匹配的像素（行优先顺序，支持多结果扩展）。
     *
     * 简洁重载：`threshold` 为每通道容差；[maxResults] 为最多返回数量（默认 1000，`0` 表示不限制，
     * 大区域纯色时请谨慎使用 0 以免结果列表过大）。
     *
     * @param stopRequested T54 停止信号（行/列扫描检查）；收到停止立即返回已收集结果并结束扫描
     * @return 命中点列表（源图绝对坐标与 score）；未找到或 stop 后可能为空列表
     * @throws IllegalArgumentException region 为空/完全越界、threshold 越界或 maxResults 为负
     * @throws IllegalStateException buffer 已释放
     */
    fun findAllColors(
        buffer: PixelBuffer,
        color: Int,
        region: Rect,
        threshold: Int = DEFAULT_THRESHOLD,
        maxResults: Int = DEFAULT_MAX_RESULTS,
        stats: ColorSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): List<MatchPoint> = findAllColors(
        buffer = buffer,
        color = color,
        region = region,
        config = ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, threshold.toDouble()),
        maxResults = maxResults,
        stats = stats,
        limits = limits,
        stopRequested = stopRequested,
    )

    /**
     * 在 [buffer] 的 [region] 内查找所有匹配像素（行优先顺序，支持三种阈值算法）。
     *
     * @param maxResults 最多返回数量；`0` 表示不限制（大区域纯色时注意内存）
     * @param stopRequested T54 停止信号（行/列扫描检查）；收到停止立即返回已收集结果并结束扫描
     * @return 命中点列表；未找到或 stop 后可能为空列表
     */
    fun findAllColors(
        buffer: PixelBuffer,
        color: Int,
        region: Rect,
        config: ColorMatchConfig,
        maxResults: Int = DEFAULT_MAX_RESULTS,
        stats: ColorSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): List<MatchPoint> = findAllColorsInRegion(
        buffer = buffer,
        color = color,
        region = PixelRegion.fromRect(region),
        config = config,
        maxResults = maxResults,
        stats = stats,
        limits = limits,
        stopRequested = stopRequested,
    )

    internal fun findAllColorsInRegion(
        buffer: PixelBuffer,
        color: Int,
        region: PixelRegion,
        config: ColorMatchConfig = ColorMatchConfig(),
        maxResults: Int = DEFAULT_MAX_RESULTS,
        stats: ColorSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): List<MatchPoint> = scan(buffer, color, region, config, maxResults, stats, limits, stopRequested)

    /**
     * 单像素匹配判断（供 T24 偏移点校验等复用）；alpha 忽略，config 语义与 [findColor] 一致。
     *
     * @throws IllegalArgumentException config 参数越界
     */
    fun matches(
        pixelArgb: Int,
        color: Int,
        config: ColorMatchConfig = ColorMatchConfig(),
    ): Boolean {
        validateConfig(config)?.let { throw IllegalArgumentException(it) }
        return matchesRgb(
            pr = (pixelArgb shr 16) and 0xFF,
            pg = (pixelArgb shr 8) and 0xFF,
            pb = pixelArgb and 0xFF,
            tr = (color shr 16) and 0xFF,
            tg = (color shr 8) and 0xFF,
            tb = color and 0xFF,
            algorithm = config.algorithm,
            threshold = config.threshold,
        )
    }

    /**
     * 单像素在指定算法下的相似度分数（0..1，1 为完全相同，alpha 忽略）；供 T24/T27 日志复用。
     */
    fun similarityScore(
        pixelArgb: Int,
        color: Int,
        algorithm: ColorMatchAlgorithm = DEFAULT_ALGORITHM,
    ): Float {
        val dr = ((pixelArgb shr 16) and 0xFF) - ((color shr 16) and 0xFF)
        val dg = ((pixelArgb shr 8) and 0xFF) - ((color shr 8) and 0xFF)
        val db = (pixelArgb and 0xFF) - (color and 0xFF)
        return when (algorithm) {
            ColorMatchAlgorithm.CHANNEL_TOLERANCE -> {
                val maxDiff = max(abs(dr), max(abs(dg), abs(db)))
                (1.0 - maxDiff / 255.0).toFloat().coerceIn(0f, 1f)
            }
            ColorMatchAlgorithm.EUCLIDEAN_DISTANCE,
            ColorMatchAlgorithm.SIMILARITY_PERCENT,
            -> {
                val distance = sqrt((dr * dr + dg * dg + db * db).toDouble())
                (1.0 - distance / MAX_EUCLIDEAN_DISTANCE).toFloat().coerceIn(0f, 1f)
            }
        }
    }

    /** 单像素匹配内部实现（调用方保证 config 已校验；供 T24 同模块复用）。 */
    internal fun matchesRgb(
        pr: Int,
        pg: Int,
        pb: Int,
        tr: Int,
        tg: Int,
        tb: Int,
        algorithm: ColorMatchAlgorithm,
        threshold: Double,
    ): Boolean {
        val dr = pr - tr
        val dg = pg - tg
        val db = pb - tb
        return when (algorithm) {
            ColorMatchAlgorithm.CHANNEL_TOLERANCE -> abs(dr) <= threshold && abs(dg) <= threshold && abs(db) <= threshold
            ColorMatchAlgorithm.EUCLIDEAN_DISTANCE -> {
                val d2 = dr * dr + dg * dg + db * db
                d2 <= threshold * threshold + EPS
            }
            ColorMatchAlgorithm.SIMILARITY_PERCENT -> {
                val allowed = (1.0 - threshold / 100.0) * MAX_EUCLIDEAN_DISTANCE
                val d2 = dr * dr + dg * dg + db * db
                d2 <= allowed * allowed + EPS
            }
        }
    }

    /** 返回 null 表示参数合法，否则返回失败原因（同时写入 stats.parameterError 并抛出）。 */
    internal fun validateConfig(config: ColorMatchConfig): String? {
        val t = config.threshold
        if (t.isNaN() || t.isInfinite()) return "threshold 必须为有限数值: $t"
        return when (config.algorithm) {
            ColorMatchAlgorithm.CHANNEL_TOLERANCE ->
                if (t < 0.0 || t > MAX_CHANNEL_TOLERANCE) {
                    "threshold 必须在 [0,255] 内（CHANNEL_TOLERANCE 每通道容差）: $t"
                } else {
                    null
                }
            ColorMatchAlgorithm.EUCLIDEAN_DISTANCE ->
                if (t < 0.0 || t > MAX_EUCLIDEAN_DISTANCE) {
                    "threshold 必须在 [0,$MAX_EUCLIDEAN_DISTANCE] 内（EUCLIDEAN_DISTANCE RGB 欧氏距离）: $t"
                } else {
                    null
                }
            ColorMatchAlgorithm.SIMILARITY_PERCENT ->
                if (t < 0.0 || t > MAX_SIMILARITY_PERCENT) {
                    "threshold 必须在 [0,100] 内（SIMILARITY_PERCENT 相似度百分比）: $t"
                } else {
                    null
                }
        }
    }

    private fun fail(stats: ColorSearchStats?, message: String): Nothing {
        stats?.parameterError = message
        throw IllegalArgumentException(message)
    }

    private fun scan(
        buffer: PixelBuffer,
        color: Int,
        region: PixelRegion,
        config: ColorMatchConfig,
        maxResults: Int,
        stats: ColorSearchStats?,
        limits: RegionLimitConfig,
        stopRequested: () -> Boolean = { false },
    ): List<MatchPoint> {
        stats?.reset()
        stats?.maxScanPixels = limits.maxScanPixels
        stats?.maxResults = maxResults
        val startNanos = System.nanoTime()
        try {
            validateConfig(config)?.let { fail(stats, it) }
            if (maxResults < 0) fail(stats, "maxResults 不能为负: $maxResults")
            RegionConstraints.validateLimits(limits)?.let { fail(stats, it) }

            val clipped = try {
                buffer.clipRegion(region)
            } catch (e: IllegalArgumentException) {
                stats?.parameterError = e.message ?: e.toString()
                throw e
            } catch (e: IllegalStateException) {
                stats?.parameterError = e.message ?: e.toString()
                throw e
            }
            RegionConstraints.validateClipped(clipped, limits)?.let { message ->
                stats?.rejected = true
                fail(stats, message)
            }
            stats?.searchedRegion = clipped.toRect()

            val pixels = try {
                buffer.rawPixels()
            } catch (e: IllegalStateException) {
                stats?.parameterError = e.message ?: e.toString()
                throw e
            }
            val stride = buffer.stride
            val left = clipped.left
            val top = clipped.top
            val right = clipped.right
            val bottom = clipped.bottom

            val tr = (color shr 16) and 0xFF
            val tg = (color shr 8) and 0xFF
            val tb = color and 0xFF

            val initialCapacity = if (maxResults == 0) 16 else min(maxResults, 16)
            val out = ArrayList<MatchPoint>(initialCapacity)
            var scanned = 0L

            when (config.algorithm) {
                ColorMatchAlgorithm.CHANNEL_TOLERANCE -> {
                    // 通道差为整数，diff <= threshold 等价于 diff <= floor(threshold)
                    val limit = floor(config.threshold).toInt().coerceIn(0, 255)
                    rows@ for (y in top until bottom) {
                        if (stopRequested()) break@rows
                        val rowBase = y * stride
                        for (x in left until right) {
                            val c = pixels[rowBase + x]
                            scanned++
                            val dr = ((c shr 16) and 0xFF) - tr
                            if (dr < -limit || dr > limit) continue
                            val dg = ((c shr 8) and 0xFF) - tg
                            if (dg < -limit || dg > limit) continue
                            val db = (c and 0xFF) - tb
                            if (db < -limit || db > limit) continue
                            val maxDiff = max(abs(dr), max(abs(dg), abs(db)))
                            val score = (1.0 - maxDiff / 255.0).toFloat().coerceIn(0f, 1f)
                            out.add(MatchPoint(x, y, score))
                            if (maxResults > 0 && out.size >= maxResults) break@rows
                        }
                    }
                }

                ColorMatchAlgorithm.EUCLIDEAN_DISTANCE -> {
                    val limitSq = config.threshold * config.threshold + EPS
                    rows@ for (y in top until bottom) {
                        if (stopRequested()) break@rows
                        val rowBase = y * stride
                        for (x in left until right) {
                            val c = pixels[rowBase + x]
                            scanned++
                            val dr = ((c shr 16) and 0xFF) - tr
                            val dg = ((c shr 8) and 0xFF) - tg
                            val db = (c and 0xFF) - tb
                            val d2 = dr * dr + dg * dg + db * db
                            if (d2 <= limitSq) {
                                val score = (1.0 - sqrt(d2.toDouble()) / MAX_EUCLIDEAN_DISTANCE)
                                    .toFloat().coerceIn(0f, 1f)
                                out.add(MatchPoint(x, y, score))
                                if (maxResults > 0 && out.size >= maxResults) break@rows
                            }
                        }
                    }
                }

                ColorMatchAlgorithm.SIMILARITY_PERCENT -> {
                    val allowedDistance = (1.0 - config.threshold / 100.0) * MAX_EUCLIDEAN_DISTANCE
                    val limitSq = allowedDistance * allowedDistance + EPS
                    rows@ for (y in top until bottom) {
                        if (stopRequested()) break@rows
                        val rowBase = y * stride
                        for (x in left until right) {
                            val c = pixels[rowBase + x]
                            scanned++
                            val dr = ((c shr 16) and 0xFF) - tr
                            val dg = ((c shr 8) and 0xFF) - tg
                            val db = (c and 0xFF) - tb
                            val d2 = dr * dr + dg * dg + db * db
                            if (d2 <= limitSq) {
                                val score = (1.0 - sqrt(d2.toDouble()) / MAX_EUCLIDEAN_DISTANCE)
                                    .toFloat().coerceIn(0f, 1f)
                                out.add(MatchPoint(x, y, score))
                                if (maxResults > 0 && out.size >= maxResults) break@rows
                            }
                        }
                    }
                }
            }

            stats?.scannedPixels = scanned
            stats?.hitCount = out.size
            stats?.resultLimitReached = maxResults > 0 && out.size >= maxResults
            return out
        } finally {
            stats?.elapsedNanos = System.nanoTime() - startNanos
        }
    }
}
