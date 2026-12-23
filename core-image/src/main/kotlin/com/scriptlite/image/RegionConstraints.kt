package com.scriptlite.image

import android.graphics.Rect

/**
 * T27 图色区域与扫描约束策略（[ImageMatcher] 与 [ColorMatcher] 共享）。
 *
 * 统一约束：
 * - `region` 必填（API 参数非空），并按 [PixelBuffer.clipRegion] 自动裁剪到图像边界；
 * - 裁剪后必须非空且不小于最小区域（默认 `1x1`，可通过 [RegionLimitConfig] 调大）；
 * - 单次调用扫描像素数（裁剪后 region 面积）不得超过 [DEFAULT_MAX_SCAN_PIXELS]，
 *   大区域默认直接拒绝并抛出 `IllegalArgumentException`，失败原因写入 `stats.parameterError`
 *   且 `stats.rejected = true`，不会进入扫描/匹配阶段；
 * - 多结果调用 [ColorMatcher.findAllColors] 另有结果上限：默认
 *   [ColorMatcher.DEFAULT_MAX_RESULTS]（1000），`maxResults = 0` 表示不限制（仍受单次扫描
 *   像素上限保护），达到上限立即提前结束扫描。
 *
 * 默认值保持与 T23/T25 已通过行为兼容：T23/T25 的真机 region（目标区域约 2 万像素、
 * 500x500 基准区域 25 万像素）均远低于 1,000,000 上限；全屏 1264x2800（3,542,000 像素）
 * 在 T27 起默认被拒绝，需要用户显式缩小 region 或提高 [RegionLimitConfig.maxScanPixels]。
 */
object RegionConstraints {
    /** 默认最小区域宽度（像素，裁剪后）。 */
    const val MIN_REGION_WIDTH: Int = 1

    /** 默认最小区域高度（像素，裁剪后）。 */
    const val MIN_REGION_HEIGHT: Int = 1

    /** 默认单次扫描像素上限（裁剪后 region 面积，像素）。 */
    const val DEFAULT_MAX_SCAN_PIXELS: Long = 1_000_000L

    /** 默认多结果上限（与 [ColorMatcher.DEFAULT_MAX_RESULTS] 一致）。 */
    const val DEFAULT_MAX_RESULTS: Int = 1000

    internal fun validateLimits(limits: RegionLimitConfig): String? {
        if (limits.minWidth < 1) return "最小区域宽度必须 >= 1: ${limits.minWidth}"
        if (limits.minHeight < 1) return "最小区域高度必须 >= 1: ${limits.minHeight}"
        if (limits.maxScanPixels <= 0L) return "maxScanPixels 必须 > 0: ${limits.maxScanPixels}"
        return null
    }

    internal fun validateClipped(clipped: Rect, limits: RegionLimitConfig): String? {
        val width = clipped.width()
        val height = clipped.height()
        if (width < limits.minWidth || height < limits.minHeight) {
            return "region 小于最小区域 ${limits.minWidth}x${limits.minHeight}: $clipped (${width}x${height})"
        }
        val pixels = width.toLong() * height
        if (pixels > limits.maxScanPixels) {
            return "region 扫描像素 $pixels 超过单次扫描上限 ${limits.maxScanPixels}: $clipped (${width}x${height})"
        }
        return null
    }
}

/**
 * 单次图色调用的区域约束配置（T27）。
 *
 * 默认值即产品默认策略；仅在确有需要时显式传入自定义配置。参数非法（最小区域 < 1 或
 * `maxScanPixels <= 0`）会在调用时抛 `IllegalArgumentException` 并写入 `stats.parameterError`。
 */
data class RegionLimitConfig(
    val minWidth: Int = RegionConstraints.MIN_REGION_WIDTH,
    val minHeight: Int = RegionConstraints.MIN_REGION_HEIGHT,
    val maxScanPixels: Long = RegionConstraints.DEFAULT_MAX_SCAN_PIXELS,
)
