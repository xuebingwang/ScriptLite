package com.scriptlite.app

import android.app.Fragment
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * M2 模板页：扫描本地模板目录并列出图片模板（真实本地数据，非静态占位）。
 *
 * - 空态提示 + 刷新入口；
 * - 点击条目进入 [TemplateDetailActivity]（预览 / 裁剪入口）。
 */
class TemplateListFragment : Fragment() {

    private lateinit var statusText: TextView
    private lateinit var emptyCard: View
    private lateinit var listContainer: LinearLayout
    private var entries: List<TemplateEntry> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val context = activity ?: error("Fragment is not attached")
        val page = context.verticalPage()

        page.addView(context.pageTitle("模板"))
        statusText = context.bodyText("", secondary = true)
        page.addView(statusText)

        page.addView(context.horizontalButton("刷新列表", primary = false) { render() })

        emptyCard = context.emptyCard(
            title = "暂无模板",
            detail = "把 png/jpg/webp 等图片放入上面的模板目录后点击“刷新列表”，即可在这里预览并进入裁剪入口。",
            actionLabel = "刷新列表",
            onAction = { render() },
        )
        page.addView(emptyCard)

        listContainer = context.listContainer()
        page.addView(listContainer)

        render()

        return ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(Palette.background)
            addView(page)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::listContainer.isInitialized) {
            // 从详情页返回时重新扫描，保持列表与磁盘一致。
            render()
        }
    }

    private fun render() {
        val context = activity ?: return
        entries = LocalLibrary.scanTemplates(context)
        val dirs = LocalLibrary.roots(context)
            .joinToString("\n") { "· ${java.io.File(it, LocalLibrary.TEMPLATES_DIR).absolutePath}" }
        statusText.text = "本地模板目录：\n$dirs\n共 ${entries.size} 个模板文件"

        emptyCard.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        listContainer.removeAllViews()

        entries.forEach { entry ->
            val size = if (entry.width > 0 && entry.height > 0) "${entry.width}×${entry.height}" else "尺寸未知"
            val subtitle = "$size · ${LocalLibrary.formatSize(entry.sizeBytes)} · 修改于 ${LocalLibrary.formatTime(entry.modifiedAt)}"
            listContainer.addRow(
                context.mediaRow(entry.name, subtitle, thumbnailOf(entry)) {
                    startActivity(
                        Intent(context, TemplateDetailActivity::class.java)
                            .putExtra(TemplateDetailActivity.EXTRA_PATH, entry.file.absolutePath),
                    )
                },
            )
        }
    }

    /** 生成小尺寸缩略图（列表只展示 48dp，按需降采样，避免整图解码）。 */
    private fun thumbnailOf(entry: TemplateEntry): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            BitmapFactory.decodeFile(entry.file.absolutePath, this)
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, 96, 96)
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeFile(entry.file.absolutePath, options) }.getOrNull()
    }

    private fun sampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= reqWidth && height / (sample * 2) >= reqHeight) {
            sample *= 2
        }
        return sample
    }
}
