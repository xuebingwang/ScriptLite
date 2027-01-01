package com.scriptlite.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Fragment
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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
    private lateinit var noticeText: TextView
    private lateinit var pathToggle: TextView
    private lateinit var pathsText: TextView
    private lateinit var emptyCard: View
    private lateinit var listContainer: LinearLayout
    private var entries: List<TemplateEntry> = emptyList()
    private var notice: String? = null
    private var showPaths = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val context = activity ?: error("Fragment is not attached")
        val page = context.verticalPage()

        page.addView(
            context.pageHeader(
                title = "模板",
                subtitle = "本地模板 · 支持 PNG 导入、预览与裁剪",
            ),
        )
        page.addView(context.vSpace(12))

        val infoBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        statusText = context.bodyText("", secondary = true).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Palette.accent)
            setPadding(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
            background = context.roundedBackground(Palette.accentSoft, 12)
        }
        infoBox.addView(statusText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        noticeText = context.noticeBanner("", Tone.INFO).apply {
            visibility = View.GONE
        }
        infoBox.addView(
            noticeText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(8)
            },
        )

        pathToggle = context.bodyText("查看本地存储位置", secondary = true).apply {
            textSize = 13f
            setTextColor(Palette.accent)
            typeface = Typeface.DEFAULT_BOLD
            isClickable = true
            isFocusable = true
            setPadding(0, context.dp(8), 0, 0)
            setOnClickListener {
                showPaths = !showPaths
                renderPaths()
            }
        }
        infoBox.addView(pathToggle)

        pathsText = context.bodyText("", secondary = true).apply {
            textSize = 12f
            visibility = View.GONE
            setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
            background = context.roundedBackground(Palette.surfaceAlt, 10, Palette.divider, 1)
        }
        infoBox.addView(
            pathsText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(8)
            },
        )
        page.addView(infoBox)
        page.addView(context.vSpace(8))

        val refreshButton = context.horizontalButton("刷新列表", primary = false) { render() }
        val importButton = context.horizontalButton("导入模板", primary = true) { pickPng() }
        page.addView(context.buttonRow(refreshButton, importButton))

        emptyCard = context.emptyCard(
            title = "暂无模板",
            detail = "点击“导入模板”从系统文件选择器导入 PNG，或把图片放入本地模板目录后点击“刷新列表”。",
            actionLabel = "刷新列表",
            onAction = { render() },
        )
        page.addView(
            emptyCard,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = context.dp(12) },
        )

        listContainer = context.listContainer()
        page.addView(
            listContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = context.dp(12) },
        )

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
        statusText.text = "共 ${entries.size} 个模板文件"
        renderNotice(context)
        renderPaths()

        emptyCard.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        listContainer.removeAllViews()

        entries.forEach { entry ->
            listContainer.addRow(buildTemplateRow(context, entry))
        }
    }

    private fun renderNotice(context: Activity) {
        val current = notice
        if (current.isNullOrBlank()) {
            noticeText.visibility = View.GONE
            return
        }
        val tone = when {
            current.contains("失败") -> Tone.DANGER
            current.startsWith("已") -> Tone.SUCCESS
            else -> Tone.INFO
        }
        context.applyNoticeStyle(noticeText, current, tone)
        noticeText.visibility = View.VISIBLE
    }

    private fun renderPaths() {
        val context = activity ?: return
        val dirs = LocalLibrary.roots(context)
            .joinToString("\n") { "· ${java.io.File(it, LocalLibrary.TEMPLATES_DIR).absolutePath}" }
        pathsText.text = "本地模板目录：\n$dirs"
        pathsText.visibility = if (showPaths) View.VISIBLE else View.GONE
        pathToggle.text = if (showPaths) "收起本地存储位置" else "查看本地存储位置"
    }

    private fun buildTemplateRow(context: Activity, entry: TemplateEntry): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            background = context.rippleDrawable(
                context.roundedBackground(Palette.surface, 16, Palette.divider, 1),
                android.graphics.Color.argb(24, 47, 111, 237),
            )
            elevation = context.dp(1).toFloat()
            isClickable = true
            isFocusable = true
            setOnClickListener {
                startActivity(
                    Intent(context, TemplateDetailActivity::class.java)
                        .putExtra(TemplateDetailActivity.EXTRA_PATH, entry.file.absolutePath),
                )
            }
        }

        val thumb = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(56), context.dp(56))
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = CheckerboardDrawable(resources.displayMetrics.density)
            context.clipRounded(this, 10)
            val bitmap = thumbnailOf(entry)
            if (bitmap != null) {
                setImageBitmap(bitmap)
            } else {
                setPadding(context.dp(16), context.dp(16), context.dp(16), context.dp(16))
                setImageResource(R.drawable.ic_image)
                setColorFilter(Palette.accent)
            }
        }
        row.addView(thumb)

        val info = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(context.dp(12), 0, context.dp(8), 0)
        }
        info.addView(TextView(context).apply {
            text = entry.name
            textSize = 15f
            setTextColor(Palette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val size = if (entry.width > 0 && entry.height > 0) "${entry.width}×${entry.height}" else "尺寸未知"
        val subtitle = "$size · ${LocalLibrary.formatSize(entry.sizeBytes)} · 修改于 ${LocalLibrary.formatTime(entry.modifiedAt)}"
        info.addView(TextView(context).apply {
            text = subtitle
            textSize = 12f
            setTextColor(Palette.textSecondary)
            setPadding(0, context.dp(4), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(info)

        val deleteButton = context.compactButton("删除", ButtonStyle.DANGER) {
            confirmDelete(context, entry)
        }.apply {
            contentDescription = "删除模板 ${entry.name}"
        }
        row.addView(deleteButton)
        return row
    }

    /** T65：模板删除二次确认，经 [LocalLibrary.deleteTemplate] 删除本地模板图片并刷新列表。 */
    private fun confirmDelete(context: Activity, entry: TemplateEntry) {
        AlertDialog.Builder(context)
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

    /** 生成小尺寸缩略图（列表只展示 56dp，按需降采样，避免整图解码）。 */
    private fun thumbnailOf(entry: TemplateEntry): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            BitmapFactory.decodeFile(entry.file.absolutePath, this)
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, 112, 112)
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
