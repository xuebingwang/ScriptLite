package com.scriptlite.image

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/** 模板匹配算法。默认 [NCC]（Spike 2 结论）。 */
enum class TemplateAlgorithm {
    /** 灰度零均值归一化互相关（等价于 TM_CCOEFF_NORMED 的灰度形式）。 */
    NCC,

    /** 灰度归一化绝对差：score = 1 - Σ|I-T| / (N*255)。对亮度线性变化敏感。 */
    SAD,
}

/**
 * 模板匹配参数，全部可配置。
 * 默认值来自 Spike 2 真机标定：NCC + threshold 0.90。
 */
data class TemplateMatchConfig(
    val algorithm: TemplateAlgorithm = TemplateMatcher.DEFAULT_ALGORITHM,
    val threshold: Float = TemplateMatcher.DEFAULT_THRESHOLD,
)

/**
 * 模板匹配结果。
 *
 * [x]、[y] 为模板左上角在**源截图坐标系**中的位置（已加上搜索区域偏移）。
 * [score] 范围 [-1,1]（NCC）或 [0,1]（SAD）；只有 `score >= threshold` 才会返回结果。
 */
data class ImageMatch(
    val x: Int,
    val y: Int,
    val score: Float,
    val width: Int,
    val height: Int,
)

/**
 * 自实现模板匹配门面（不依赖 OpenCV）。
 *
 * 使用流程：
 * 1. 同一个模板反复查找时，先调用 [prepare] 缓存模板金字塔；
 * 2. 每次对截图调用 [findImage]，传入必填的 [Rect] 搜索区域。
 *
 * 计时范围（与 Spike 2 一致）：搜索、区域金字塔构建与逐层细化；不包含 PNG 解码与灰度转换，
 * 调用 [findImage] 时会先把截图 region 转成灰度图（Bitmap.getPixels + BT.601）。
 */
object TemplateMatcher {
    const val DEFAULT_THRESHOLD: Float = 0.90f
    val DEFAULT_ALGORITHM: TemplateAlgorithm = TemplateAlgorithm.NCC

    /** 预处理模板（构建金字塔与排序数组），不计入单次查找耗时。 */
    fun prepare(template: Bitmap): PreparedTemplate {
        require(template.width > 0 && template.height > 0) { "模板尺寸非法: ${template.width}x${template.height}" }
        return PreparedTemplate(GrayImages.fromBitmap(template))
    }

    /** 预处理 PixelBuffer 模板（T22 像素层衔接；拷贝为灰度图，不持有源 buffer）。 */
    fun prepare(template: PixelBuffer): PreparedTemplate {
        require(template.width > 0 && template.height > 0) { "模板尺寸非法: ${template.width}x${template.height}" }
        return PreparedTemplate(template.toGrayImage())
    }

    /** 便捷重载：每次调用都重新预处理模板；重复查找请改用 [prepare] + 对应重载。 */
    fun findImage(
        source: Bitmap,
        template: Bitmap,
        region: Rect,
        config: TemplateMatchConfig = TemplateMatchConfig(),
        stats: SearchStats? = null,
        stopRequested: () -> Boolean = { false },
    ): ImageMatch? = findImage(prepare(template), source, region, config, stats, stopRequested)

    /** PixelBuffer 源图 + Bitmap 模板的便捷重载（每次重新预处理模板）。 */
    fun findImage(
        source: PixelBuffer,
        template: Bitmap,
        region: Rect,
        config: TemplateMatchConfig = TemplateMatchConfig(),
        stats: SearchStats? = null,
        stopRequested: () -> Boolean = { false },
    ): ImageMatch? = findImage(prepare(template), source, region, config, stats, stopRequested)

    /**
     * 在 [PixelBuffer] 源图的 [region] 内查找 [prepared] 模板（T22 像素层接口，供 T25 接入）。
     *
     * 与 Bitmap 重载语义一致：region 必填并自动裁剪到图像边界；裁剪后为空抛
     * [IllegalArgumentException]，模板大于区域返回 `null`。只把 region 区域转灰度（不拷贝整图 RGB）。
     */
    fun findImage(
        prepared: PreparedTemplate,
        source: PixelBuffer,
        region: Rect,
        config: TemplateMatchConfig = TemplateMatchConfig(),
        stats: SearchStats? = null,
        stopRequested: () -> Boolean = { false },
    ): ImageMatch? = findImageInRegion(
        prepared = prepared,
        source = source,
        region = PixelRegion.fromRect(region),
        config = config,
        stats = stats,
        stopRequested = stopRequested,
    )

    internal fun findImageInRegion(
        prepared: PreparedTemplate,
        source: PixelBuffer,
        region: PixelRegion,
        config: TemplateMatchConfig = TemplateMatchConfig(),
        stats: SearchStats? = null,
        stopRequested: () -> Boolean = { false },
    ): ImageMatch? {
        require(config.threshold in 0f..1f) { "threshold 必须在 [0,1] 内: ${config.threshold}" }
        if (stopRequested()) return null
        val clipped = source.clipRegion(region)
        val left = clipped.left
        val top = clipped.top
        val right = clipped.right
        val bottom = clipped.bottom
        if (prepared.width > right - left || prepared.height > bottom - top) return null
        if (stopRequested()) return null

        val gray = source.toGrayImage(clipped)
        val result = when (config.algorithm) {
            TemplateAlgorithm.NCC -> NccMatcher().find(gray, prepared, config.threshold.toDouble(), stats, stopRequested)
            TemplateAlgorithm.SAD -> SadMatcher().find(gray, prepared, config.threshold.toDouble(), stats, stopRequested)
        } ?: return null
        if (stopRequested()) return null
        return ImageMatch(
            x = left + result.x,
            y = top + result.y,
            score = result.score.toFloat(),
            width = prepared.width,
            height = prepared.height,
        )
    }

    /**
     * 在 [source] 的 [region] 内查找 [prepared] 模板。
     *
     * - [region] 必填；超出截图的部分会被裁剪到截图边界，裁剪后为空或模板大于区域时：
     *   region 为空抛 [IllegalArgumentException]，模板大于区域返回 `null`（与 Spike 基准一致）。
     * - 命中条件：`score >= config.threshold`；返回满足条件的最佳匹配。
     * - 模板为纯色/平坦图（NCC 方差为 0）时返回 `null`。
     * - T54：行/列匹配循环检查 [stopRequested]，收到停止立即返回 `null`（不抛宿主错误）。
     */
    fun findImage(
        prepared: PreparedTemplate,
        source: Bitmap,
        region: Rect,
        config: TemplateMatchConfig = TemplateMatchConfig(),
        stats: SearchStats? = null,
        stopRequested: () -> Boolean = { false },
    ): ImageMatch? {
        require(config.threshold in 0f..1f) { "threshold 必须在 [0,1] 内: ${config.threshold}" }
        require(source.width > 0 && source.height > 0) { "源图尺寸非法: ${source.width}x${source.height}" }
        if (stopRequested()) return null

        val left = max(0, region.left)
        val top = max(0, region.top)
        val right = min(source.width, region.right)
        val bottom = min(source.height, region.bottom)
        require(left < right && top < bottom) {
            "region 为空或完全超出截图范围: $region (source ${source.width}x${source.height})"
        }
        if (prepared.width > right - left || prepared.height > bottom - top) return null
        if (stopRequested()) return null

        val gray = GrayImages.fromBitmap(source, intArrayOf(left, top, right, bottom))
        val result = when (config.algorithm) {
            TemplateAlgorithm.NCC -> NccMatcher().find(gray, prepared, config.threshold.toDouble(), stats, stopRequested)
            TemplateAlgorithm.SAD -> SadMatcher().find(gray, prepared, config.threshold.toDouble(), stats, stopRequested)
        } ?: return null
        if (stopRequested()) return null
        return ImageMatch(
            x = left + result.x,
            y = top + result.y,
            score = result.score.toFloat(),
            width = prepared.width,
            height = prepared.height,
        )
    }
}
