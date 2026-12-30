package com.scriptlite.image

import android.graphics.Rect

/**
 * 多点找色偏移点（T24）：相对基准点 `(x, y)` 的偏移 `(dx, dy)` 处应匹配的颜色。
 *
 * - 偏移量可为负（左/上方向），最多 8 个偏移点（见 [MultiColorMatcher.MAX_OFFSETS]）；
 * - 偏移点位置按**源图边界**判断：越界的偏移点仅使该候选点失败，不抛异常、不崩溃；
 * - [color] 与 [ColorMatcher] 颜色语义一致（`0xRRGGBB` 或带 alpha 的 `0xAARRGGBB`，比较时忽略 alpha）。
 */
data class ColorOffset(
    val dx: Int,
    val dy: Int,
    val color: Int,
)

/**
 * 多点找色可观测统计（T24，风格对齐 T23 [ColorSearchStats]）。
 *
 * 每次调用 [MultiColorMatcher.findMultiColor] 开始时重置；无论命中、未命中还是参数校验失败都会更新：
 * - [elapsedNanos] / [elapsedMs]：本次调用总耗时（含参数校验、区域裁剪、扫描与偏移点校验）；
 * - [searchedRegion]：裁剪到图像边界后实际扫描的区域（参数校验失败时为 null）；
 * - [scannedPixels]：实际检查的基准候选像素数（提前命中则小于区域面积）；
 * - [baseCandidates]：与基准色匹配、进而校验偏移点的候选点数；
 * - [offsetChecks]：实际检查的偏移点次数（含越界判定；未命中短路后不再检查后续偏移点）；
 * - [offsetCount]：本次传入的偏移点数量（0..8）；
 * - [hitCount]：命中数（首命中模式为 0 或 1）；
 * - [algorithm] / [threshold]：本次使用的颜色阈值算法与阈值（默认每通道容差 10）；
 * - [maxScanPixels] / [rejected] / [parameterError]：区域约束上限、是否触发区域约束拒绝、参数校验失败原因
 *   （与抛出的异常消息一致；成功或正常未命中时为 null）。
 */
class MultiColorSearchStats {
    var elapsedNanos: Long = 0L
    var scannedPixels: Long = 0L
    var baseCandidates: Long = 0L
    var offsetChecks: Long = 0L
    var hitCount: Int = 0
    var offsetCount: Int = 0
    var searchedRegion: Rect? = null
    var algorithm: ColorMatchAlgorithm? = null
    var threshold: Double = 0.0
    var maxScanPixels: Long = 0L
    var rejected: Boolean = false
    var parameterError: String? = null

    val elapsedMs: Double
        get() = elapsedNanos / 1_000_000.0

    internal fun reset() {
        elapsedNanos = 0L
        scannedPixels = 0L
        baseCandidates = 0L
        offsetChecks = 0L
        hitCount = 0
        offsetCount = 0
        searchedRegion = null
        algorithm = null
        threshold = 0.0
        maxScanPixels = 0L
        rejected = false
        parameterError = null
    }

    override fun toString(): String =
        "MultiColorSearchStats(elapsedMs=${"%.3f".format(java.util.Locale.US, elapsedMs)}, " +
            "scannedPixels=$scannedPixels, baseCandidates=$baseCandidates, offsetChecks=$offsetChecks, " +
            "hitCount=$hitCount, offsetCount=$offsetCount, searchedRegion=$searchedRegion, " +
            "algorithm=$algorithm, threshold=$threshold, maxScanPixels=$maxScanPixels, " +
            "rejected=$rejected, parameterError=$parameterError)"
}

/**
 * 多点找色门面（T24，`findMultiColor()`；自实现、不依赖 OpenCV、不新增依赖）。
 *
 * ## 语义（与 T23 [ColorMatcher] 一致）
 * - 输入为 T22 [PixelBuffer]（ARGB_8888，行步长 [PixelBuffer.stride] 以像素为单位）；
 *   直接读取 `rawPixels()` 内部数组按下标 `y * stride + x` 扫描，**不复制整图、不逐像素分配对象**，
 *   与 [PixelBufferCache] 配合时同一缓存帧只做一次全量拷贝；
 * - 颜色比较复用 [ColorMatcher.matchesRgb] 与 [ColorMatcher.validateConfig]，支持三种阈值算法：
 *   - [ColorMatchConfig] 默认 [ColorMatchAlgorithm.CHANNEL_TOLERANCE] + threshold 10（与 T23 默认一致）；
 *   - [ColorMatchAlgorithm.EUCLIDEAN_DISTANCE]、[ColorMatchAlgorithm.SIMILARITY_PERCENT] 语义/边界/容差
 *     与 [ColorMatcher] 完全一致（同一实现，算法边界包含 `<=`/`>=`）；
 * - 在 `region` 内按行优先顺序（从上到下、每行从左到右）寻找基准点：基准像素与 `firstColor` 匹配后，
 *   依次校验每个偏移点 `(x + dx, y + dy)` 的像素与对应颜色匹配；全部偏移点通过即命中；
 * - 未找到返回 `null`；命中返回 [MatchPoint]：`x`/`y` 为基准点在**源 PixelBuffer** 中的绝对坐标
 *   （不是相对 region 的偏移，与 T23 [ColorMatcher] / T25 [ImageMatcher] 坐标语义一致），
 *   `score` 为基准像素相对 `firstColor` 的相似度（0..1，公式同 [ColorMatcher.similarityScore]）。
 *
 * ## 偏移点与区域约束
 * - 偏移点数量 `0..8`（[MAX_OFFSETS]）；超过 8 个抛 `IllegalArgumentException`；
 * - 偏移点允许落在 `region` 之外，但必须位于源图范围 `[0, width) × [0, height)` 内；
 *   越界仅令该基准候选失败（不抛异常、不崩溃）；
 * - [region] 必填，按 [PixelBuffer.clipRegion] 自动裁剪到图像边界；空或完全越界抛
 *   `IllegalArgumentException`（与 [ColorMatcher]/[ImageMatcher] 约定一致）；
 * - 复用 T27 [RegionConstraints] / [RegionLimitConfig]：裁剪后区域须满足最小区域与单次扫描像素上限，
 *   超限抛 `IllegalArgumentException`，`stats.rejected = true` 且 `stats.parameterError` 记录原因；
 * - 非法 threshold/algorithm 配置抛 `IllegalArgumentException`；已释放的 [PixelBuffer] 抛
 *   `IllegalStateException`；传入 [MultiColorSearchStats] 时失败原因同步写入 `stats.parameterError`。
 */
object MultiColorMatcher {
    /** 最大偏移点数量（需求文档 FR-12：偏移点数量 ≤ 8，超限报错）。 */
    const val MAX_OFFSETS: Int = 8

    /** 默认阈值：每通道容差 10（与 [ColorMatcher.DEFAULT_THRESHOLD] 一致）。 */
    const val DEFAULT_THRESHOLD: Int = ColorMatcher.DEFAULT_THRESHOLD

    /**
     * 简洁重载：`threshold` 为 [ColorMatchAlgorithm.CHANNEL_TOLERANCE] 每通道容差（0..255，默认 10）。
     * 需要欧氏距离/相似度百分比时请使用 [ColorMatchConfig] 重载。
     *
     * @param stopRequested T54 停止信号（行/列候选扫描检查）；收到停止立即返回 `null`，不抛宿主错误
     * @return 命中基准点（源图绝对坐标与 score）；未找到或 stop 返回 `null`
     * @throws IllegalArgumentException 偏移点超过 8 个、region 为空/完全越界、threshold 越界或区域约束拒绝
     * @throws IllegalStateException buffer 已释放
     */
    fun findMultiColor(
        buffer: PixelBuffer,
        firstColor: Int,
        offsets: List<ColorOffset>,
        region: Rect,
        threshold: Int = DEFAULT_THRESHOLD,
        stats: MultiColorSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): MatchPoint? = findMultiColor(
        buffer = buffer,
        firstColor = firstColor,
        offsets = offsets,
        region = region,
        config = ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, threshold.toDouble()),
        stats = stats,
        limits = limits,
        stopRequested = stopRequested,
    )

    /**
     * 在 [buffer] 的 [region] 内查找满足“基准色 + 全部偏移点颜色”的首个基准点（行优先）。
     *
     * @param stopRequested T54 停止信号（行/列候选扫描检查）；收到停止立即返回 `null`，不抛宿主错误
     * @return 命中基准点（源图绝对坐标与 score）；未找到或 stop 返回 `null`
     * @throws IllegalArgumentException 偏移点超过 8 个、region 为空/完全越界、config 参数越界或区域约束拒绝
     * @throws IllegalStateException buffer 已释放
     */
    fun findMultiColor(
        buffer: PixelBuffer,
        firstColor: Int,
        offsets: List<ColorOffset>,
        region: Rect,
        config: ColorMatchConfig,
        stats: MultiColorSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): MatchPoint? = findMultiColorInRegion(
        buffer = buffer,
        firstColor = firstColor,
        offsets = offsets,
        region = PixelRegion.fromRect(region),
        config = config,
        stats = stats,
        limits = limits,
        stopRequested = stopRequested,
    )

    internal fun findMultiColorInRegion(
        buffer: PixelBuffer,
        firstColor: Int,
        offsets: List<ColorOffset>,
        region: PixelRegion,
        config: ColorMatchConfig = ColorMatchConfig(),
        stats: MultiColorSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): MatchPoint? {
        stats?.reset()
        stats?.offsetCount = offsets.size
        stats?.algorithm = config.algorithm
        stats?.threshold = config.threshold
        stats?.maxScanPixels = limits.maxScanPixels
        val startNanos = System.nanoTime()
        try {
            ColorMatcher.validateConfig(config)?.let { fail(stats, it) }
            if (offsets.size > MAX_OFFSETS) {
                fail(stats, "偏移点数量不能超过 $MAX_OFFSETS: ${offsets.size}")
            }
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
            val bufferWidth = buffer.width
            val bufferHeight = buffer.height
            val stride = buffer.stride
            val left = clipped.left
            val top = clipped.top
            val right = clipped.right
            val bottom = clipped.bottom

            val algorithm = config.algorithm
            val threshold = config.threshold
            val ftR = (firstColor shr 16) and 0xFF
            val ftG = (firstColor shr 8) and 0xFF
            val ftB = firstColor and 0xFF

            // 预先提取偏移点分量，避免在每个候选基准点上重复拆包颜色。
            val offsetCount = offsets.size
            val odx = IntArray(offsetCount)
            val ody = IntArray(offsetCount)
            val otr = IntArray(offsetCount)
            val otg = IntArray(offsetCount)
            val otb = IntArray(offsetCount)
            for (i in 0 until offsetCount) {
                val offset = offsets[i]
                odx[i] = offset.dx
                ody[i] = offset.dy
                otr[i] = (offset.color shr 16) and 0xFF
                otg[i] = (offset.color shr 8) and 0xFF
                otb[i] = offset.color and 0xFF
            }

            var scanned = 0L
            var baseCandidates = 0L
            var offsetChecks = 0L
            for (y in top until bottom) {
                if (stopRequested()) break
                val rowBase = y * stride
                for (x in left until right) {
                    val c = pixels[rowBase + x]
                    scanned++
                    if (!ColorMatcher.matchesRgb(
                            pr = (c shr 16) and 0xFF,
                            pg = (c shr 8) and 0xFF,
                            pb = c and 0xFF,
                            tr = ftR, tg = ftG, tb = ftB,
                            algorithm = algorithm,
                            threshold = threshold,
                        )
                    ) {
                        continue
                    }
                    baseCandidates++
                    var matched = true
                    for (i in 0 until offsetCount) {
                        offsetChecks++
                        val nx = x.toLong() + odx[i]
                        val ny = y.toLong() + ody[i]
                        if (nx < 0L || nx >= bufferWidth || ny < 0L || ny >= bufferHeight) {
                            matched = false
                            break
                        }
                        val p = pixels[ny.toInt() * stride + nx.toInt()]
                        if (!ColorMatcher.matchesRgb(
                                pr = (p shr 16) and 0xFF,
                                pg = (p shr 8) and 0xFF,
                                pb = p and 0xFF,
                                tr = otr[i], tg = otg[i], tb = otb[i],
                                algorithm = algorithm,
                                threshold = threshold,
                            )
                        ) {
                            matched = false
                            break
                        }
                    }
                    if (matched) {
                        stats?.scannedPixels = scanned
                        stats?.baseCandidates = baseCandidates
                        stats?.offsetChecks = offsetChecks
                        stats?.hitCount = 1
                        val score = ColorMatcher.similarityScore(c, firstColor, algorithm)
                        return MatchPoint(x, y, score)
                    }
                }
            }

            stats?.scannedPixels = scanned
            stats?.baseCandidates = baseCandidates
            stats?.offsetChecks = offsetChecks
            stats?.hitCount = 0
            return null
        } finally {
            stats?.elapsedNanos = System.nanoTime() - startNanos
        }
    }

    private fun fail(stats: MultiColorSearchStats?, message: String): Nothing {
        stats?.parameterError = message
        throw IllegalArgumentException(message)
    }
}
