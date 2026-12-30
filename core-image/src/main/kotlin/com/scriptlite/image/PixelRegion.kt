package com.scriptlite.image

import android.graphics.Rect

/**
 * 内部整数矩形，隔离核心算法与 `android.graphics.Rect` 的 Android 运行时依赖，
 * 便于在 JVM 单测中直接覆盖裁剪、stride 与阈值边界；公开 API 仍沿用 `Rect`。
 *
 * [toString] 与 Android `Rect.toString()` 保持一致，避免既有错误消息文案变化。
 */
internal data class PixelRegion(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int
        get() = right - left

    val height: Int
        get() = bottom - top

    fun toRect(): Rect = Rect(left, top, right, bottom)

    override fun toString(): String = "Rect($left, $top - $right, $bottom)"

    companion object {
        fun fromRect(rect: Rect): PixelRegion =
            PixelRegion(rect.left, rect.top, rect.right, rect.bottom)
    }
}
