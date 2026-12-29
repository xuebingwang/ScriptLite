package com.scriptlite.app

import android.app.Activity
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
 * Phase-L 模板页：扫描本地模板目录并列出图片模板（真实本地数据，非静态占位）。
 *
 * - 空态提示 + 刷新入口；
 * - T28：SAF 文件选择器导入外部 PNG 到本地 `templates/`；
 * - 点击条目进入 [TemplateDetailActivity]（预览 / T29 单矩形裁剪入口）。
 */
class TemplateListFragment : Fragment() {

    companion object {
        private const val REQUEST_IMPORT_PNG = 4101
    }

    private lateinit var statusText: TextView
    private lateinit var emptyCard: View
    private lateinit var listContainer: LinearLayout
    private var entries: List<TemplateEntry> = emptyList()
    private var notice: String? = null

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
        page.addView(context.horizontalButton("导入模板", primary = true) { pickPng() })

        emptyCard = context.emptyCard(
            title = "暂无模板",
            detail = "点击“导入模板”从系统文件选择器导入 PNG，或把图片放入上面的模板目录后点击“刷新列表”。",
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

    /** T28：打开系统文件选择器（SAF）选择 PNG，由 [LocalLibrary.importPngFromUri] 复制到本地模板目录。 */
    private fun pickPng() {
        val context = activity ?: return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/png"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivityForResult(intent, REQUEST_IMPORT_PNG) }
            .onFailure { error ->
                notice = "导入失败：${error.message ?: "无法打开文件选择器"}"
                render()
            }
    }

    @Deprecated("Activity Result 兼容写法，项目未引入 AndroidX Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_IMPORT_PNG) {
            val context = activity
            if (context == null) {
                super.onActivityResult(requestCode, resultCode, data)
                return
            }
            if (resultCode == Activity.RESULT_OK) {
                val uri = data?.data
                if (uri == null) {
                    notice = "导入失败：未选择文件"
                } else {
                    runCatching { LocalLibrary.importPngFromUri(context, uri) }
                        .onSuccess { file -> notice = "已导入：${file.name}" }
                        .onFailure { error -> notice = "导入失败：${error.message ?: error.javaClass.simpleName}" }
                }
                render()
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun render() {
        val context = activity ?: return
        entries = LocalLibrary.scanTemplates(context)
        val dirs = LocalLibrary.roots(context)
            .joinToString("\n") { "· ${java.io.File(it, LocalLibrary.TEMPLATES_DIR).absolutePath}" }
        val base = "本地模板目录：\n$dirs\n共 ${entries.size} 个模板文件"
        statusText.text = notice?.let { "$base\n$it" } ?: base

        emptyCard.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        listContainer.removeAllViews()

        entries.forEach { entry ->
            val size = if (entry.width > 0 && entry.height > 0) "${entry.width}×${entry.height}" else "尺寸未知"
            val subtitle = "$size · ${LocalLibrary.formatSize(entry.sizeBytes)} · 修改于 ${LocalLibrary.formatTime(entry.modifiedAt)}"
            listContainer.addRow(
                context.mediaRow(
                    title = entry.name,
                    subtitle = subtitle,
                    thumbnail = thumbnailOf(entry),
                    onClick = {
                        startActivity(
                            Intent(context, TemplateDetailActivity::class.java)
                                .putExtra(TemplateDetailActivity.EXTRA_PATH, entry.file.absolutePath),
                        )
                    },
                    actionLabel = "删除",
                    onAction = { confirmDelete(context, entry) },
                ),
            )
        }
    }

    /** T65：模板删除二次确认，经 [LocalLibrary.deleteTemplate] 删除本地模板图片并刷新列表。 */
    private fun confirmDelete(context: android.app.Activity, entry: TemplateEntry) {
        android.app.AlertDialog.Builder(context)
            .setTitle("删除模板？")
            .setMessage("确定删除 ${entry.name} 吗？删除后无法恢复。")
            .setPositiveButton("确认删除") { _, _ ->
                runCatching { LocalLibrary.deleteTemplate(context, entry.file) }
                    .onSuccess { deleted ->
                        notice = if (deleted) {
                            "已删除：${entry.name}"
                        } else {
                            "删除失败：文件不存在（${entry.name}）"
                        }
                    }
                    .onFailure { error ->
                        notice = "删除失败：${error.message ?: error.javaClass.simpleName}"
                    }
                render()
            }
            .setNegativeButton("取消", null)
            .show()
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
