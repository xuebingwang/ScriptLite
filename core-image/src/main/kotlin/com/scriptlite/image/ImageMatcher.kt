package com.scriptlite.image

import android.graphics.Bitmap
import android.graphics.Rect

/**
 * 找图可观测统计（T25，风格对齐 T23 [ColorSearchStats]）。
 *
 * 每次调用 [ImageMatcher.findImage] 开始时重置；无论成功、未命中还是参数校验失败都会更新：
 * - [elapsedNanos] / [elapsedMs]：本次调用总耗时（含参数校验、region 裁剪、区域灰度转换与匹配）；
 * - [searchedRegion]：裁剪到图像边界后实际搜索的区域（参数校验失败时为 null）；
 * - [searchedPixels]：实际搜索区域的像素数（= 裁剪后 region 面积，参数校验失败时为 0，对齐 T23
 *   [ColorSearchStats.scannedPixels] 的区域口径）；
 * - [templateWidth] / [templateHeight]：模板尺寸（未 prepare 或准备前失败时为 0）；
 * - [hitCount]：命中数（首命中模式为 0 或 1）；
 * - [bestScore]：命中时返回的 score（未命中为 null）；
 * - [algorithm] / [threshold]：本次调用使用的算法与阈值；
 * - [coarseCandidates] / [pruned] / [refinedPositions]：底层金字塔匹配的候选/剪枝/细化计数（供 T27 调优）；
 * - [parameterError]：参数校验或失败原因（与抛出的异常消息一致；成功或正常未命中时为 null）。
 */
class ImageSearchStats {
    var elapsedNanos: Long = 0L
    var searchedRegion: Rect? = null
    var searchedPixels: Long = 0L
    var templateWidth: Int = 0
    var templateHeight: Int = 0
    var hitCount: Int = 0
    var bestScore: Float? = null
    var algorithm: TemplateAlgorithm? = null
    var threshold: Float = 0f
    var coarseCandidates: Long = 0L
    var pruned: Long = 0L
    var refinedPositions: Long = 0L
    var maxScanPixels: Long = 0L
    var rejected: Boolean = false
    var parameterError: String? = null

    val elapsedMs: Double
        get() = elapsedNanos / 1_000_000.0

    internal fun reset() {
        elapsedNanos = 0L
        searchedRegion = null
        searchedPixels = 0L
        templateWidth = 0
        templateHeight = 0
        hitCount = 0
        bestScore = null
        algorithm = null
        threshold = 0f
        coarseCandidates = 0L
        pruned = 0L
        refinedPositions = 0L
        maxScanPixels = 0L
        rejected = false
        parameterError = null
    }

    override fun toString(): String =
        "ImageSearchStats(elapsedMs=${"%.3f".format(java.util.Locale.US, elapsedMs)}, " +
            "searchedRegion=$searchedRegion, searchedPixels=$searchedPixels, template=${templateWidth}x$templateHeight, " +
            "hitCount=$hitCount, bestScore=$bestScore, algorithm=$algorithm, threshold=$threshold, " +
            "coarseCandidates=$coarseCandidates, pruned=$pruned, refinedPositions=$refinedPositions, " +
            "maxScanPixels=$maxScanPixels, rejected=$rejected, parameterError=$parameterError)"
}

/**
 * 模板匹配产品接入门面（T25，`findImage()`；自实现、不依赖 OpenCV、不新增依赖）。
 *
 * ## 输入与默认配置
 * - 源图为 T22 [PixelBuffer]（ARGB_8888，行步长 [PixelBuffer.stride] 以像素为单位）；与 T21/T22
 *   的 [PixelBufferCache] 配合时同一缓存帧只做一次全量拷贝，不会重复拷贝整图；
 * - 模板先通过 [prepare] 预处理（拷贝为灰度金字塔，不持有源 Bitmap / PixelBuffer），同一模板反复
 *   查找时只需准备一次；
 * - 默认配置保持 Spike 2 标定结果：[TemplateMatcher.DEFAULT_ALGORITHM]（[TemplateAlgorithm.NCC]）+
 *   [TemplateMatcher.DEFAULT_THRESHOLD]（0.90）；可通过 [TemplateMatchConfig] 配置算法（NCC/SAD）与
 *   阈值（`[0,1]`），为 T27 性能/阈值调优预留开关。
 *
 * ## 返回与坐标语义
 * - 返回 [ImageMatch]：`x`/`y` 为模板左上角在**源 PixelBuffer** 中的绝对坐标（已含 region 偏移，
 *   与 T23 [ColorMatcher] 的 [MatchPoint] 坐标语义一致）；`score` 为相似度分数；`width`/`height`
 *   为模板尺寸；
 * - 命中条件 `score >= threshold`；返回满足条件的最佳匹配；未命中（含模板大于搜索区域、NCC 平坦
 *   模板方差为 0）返回 `null`。
 *
 * ## 区域与失败路径
 * - [region] 必填，按 [PixelBuffer.clipRegion] 自动裁剪到图像边界；空或完全越界抛
 *   `IllegalArgumentException`（与 T23 [ColorMatcher]、[TemplateMatcher] 约定一致）；
 * - 模板未 prepare（传入 `null`）抛 `IllegalArgumentException`（消息含“未 prepare”）；
 * - 已释放的 [PixelBuffer] 抛 `IllegalStateException`；
 * - 非法 threshold（越界/NaN/Infinity）抛 `IllegalArgumentException`；
 * - 传入 [ImageSearchStats] 时，上述失败原因同步写入 [ImageSearchStats.parameterError]，
 *   与 T23 `ColorSearchStats` 风格一致。
 *
 * ## 与 T23 的关系
 * - [ColorMatcher] 与 [ImageMatcher] 都接收源图 [PixelBuffer] 的必填 [Rect] region、返回源图绝对坐标
 *   与 0..1 分数（1 为完全相同）、未命中返回 `null`，可共用同一 [PixelBufferCache] 缓存帧。
 */
object ImageMatcher {
    /** 默认算法：NCC（来自 Spike 2 标定）。 */
    val DEFAULT_ALGORITHM: TemplateAlgorithm = TemplateMatcher.DEFAULT_ALGORITHM

    /** 默认阈值：0.90（来自 Spike 2 标定）。 */
    const val DEFAULT_THRESHOLD: Float = 0.90f

    /** 预处理 [PixelBuffer] 模板（委托 [TemplateMatcher.prepare]，不持有源 buffer）。 */
    fun prepare(template: PixelBuffer): PreparedTemplate = TemplateMatcher.prepare(template)

    /** 预处理 [Bitmap] 模板（委托 [TemplateMatcher.prepare]）。 */
    fun prepare(template: Bitmap): PreparedTemplate = TemplateMatcher.prepare(template)

    /**
     * 便捷重载：每次调用都重新 [prepare] 模板（与 [TemplateMatcher] 的 Bitmap 重载一致）。
     * 同一模板反复查找请先 [prepare] 再调用 `findImage(prepared, source, region, ...)`，避免重复预处理。
     * 计时从匹配阶段开始（不含本次模板预处理）。
     */
    fun findImage(
        source: PixelBuffer,
        template: Bitmap,
        region: Rect,
        config: TemplateMatchConfig = TemplateMatchConfig(),
        stats: ImageSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): ImageMatch? {
        val prepared = try {
            prepare(template)
        } catch (e: IllegalArgumentException) {
            recordPrepareFailure(stats, config, limits, e)
            throw e
        } catch (e: IllegalStateException) {
            recordPrepareFailure(stats, config, limits, e)
            throw e
        }
        return findImage(prepared, source, region, config, stats, limits, stopRequested)
    }

    private fun recordPrepareFailure(
        stats: ImageSearchStats?,
        config: TemplateMatchConfig,
        limits: RegionLimitConfig,
        e: RuntimeException,
    ) {
        stats?.reset()
        stats?.algorithm = config.algorithm
        stats?.threshold = config.threshold
        stats?.maxScanPixels = limits.maxScanPixels
        stats?.parameterError = e.message ?: e.toString()
    }

    /**
     * 在 [source] 的 [region] 内查找 [prepared] 模板。
     *
     * @param prepared 由 [prepare] 返回的预处理模板；`null` 表示未 prepare，抛 `IllegalArgumentException`
     * @param source 源图 PixelBuffer（与 T21/T22 缓存帧复用同一实例，不复制整图）
     * @param region 必填搜索区域（自动裁剪到图像边界；空/完全越界抛 `IllegalArgumentException`）
     * @param config 默认 NCC + threshold 0.90；可配置算法/阈值
     * @param stats 可选可观测统计（耗时、扫描区域、模板尺寸、命中数、参数失败原因等）
     * @param stopRequested T54 停止信号（约每 50ms / 每个候选检查一次）；收到停止尽早返回 `null`，
     *   不抛宿主错误，由调用方 `engine.stop()` 以 `ScriptStoppedException` 收尾
     * @return 命中返回 [ImageMatch]（源图绝对坐标、score、模板尺寸）；未命中或 stop 返回 `null`
     * @throws IllegalArgumentException 模板未 prepare、region 为空/完全越界、threshold 非法
     * @throws IllegalStateException source 已释放
     */
    fun findImage(
        prepared: PreparedTemplate?,
        source: PixelBuffer,
        region: Rect,
        config: TemplateMatchConfig = TemplateMatchConfig(),
        stats: ImageSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): ImageMatch? = findImageInRegion(
        prepared = prepared,
        source = source,
        region = PixelRegion.fromRect(region),
        config = config,
        stats = stats,
        limits = limits,
        stopRequested = stopRequested,
    )

    internal fun findImageInRegion(
        prepared: PreparedTemplate?,
        source: PixelBuffer,
        region: PixelRegion,
        config: TemplateMatchConfig = TemplateMatchConfig(),
        stats: ImageSearchStats? = null,
        limits: RegionLimitConfig = RegionLimitConfig(),
        stopRequested: () -> Boolean = { false },
    ): ImageMatch? {
        stats?.reset()
        stats?.algorithm = config.algorithm
        stats?.threshold = config.threshold
        stats?.maxScanPixels = limits.maxScanPixels
        val startNanos = System.nanoTime()
        try {
            if (prepared == null) {
                fail(stats, "模板未 prepare：请先调用 ImageMatcher.prepare(template) 或 TemplateMatcher.prepare(template)")
            }
            stats?.templateWidth = prepared.width
            stats?.templateHeight = prepared.height
            validateConfig(config)?.let { fail(stats, it) }
            RegionConstraints.validateLimits(limits)?.let { fail(stats, it) }

            val clipped = try {
                source.clipRegion(region)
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
            stats?.searchedPixels = clipped.width.toLong() * clipped.height

            if (stopRequested()) return null
            val inner = SearchStats()
            val result = try {
                TemplateMatcher.findImageInRegion(prepared, source, clipped, config, inner, stopRequested)
            } catch (e: IllegalArgumentException) {
                stats?.parameterError = e.message ?: e.toString()
                throw e
            } catch (e: IllegalStateException) {
                stats?.parameterError = e.message ?: e.toString()
                throw e
            }
            stats?.coarseCandidates = inner.coarseCandidates
            stats?.pruned = inner.pruned
            stats?.refinedPositions = inner.refinedPositions
            if (result != null) {
                stats?.hitCount = 1
                stats?.bestScore = result.score
            }
            return result
        } finally {
            stats?.elapsedNanos = System.nanoTime() - startNanos
        }
    }

    private fun validateConfig(config: TemplateMatchConfig): String? {
        val t = config.threshold
        if (t.isNaN() || t.isInfinite()) return "threshold 必须为有限数值: $t"
        if (t < 0f || t > 1f) return "threshold 必须在 [0,1] 内: $t"
        return null
    }

    private fun fail(stats: ImageSearchStats?, message: String): Nothing {
        stats?.parameterError = message
        throw IllegalArgumentException(message)
    }
}
