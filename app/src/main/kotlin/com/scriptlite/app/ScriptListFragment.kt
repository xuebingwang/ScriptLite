package com.scriptlite.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Fragment
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * M2/T62 脚本页：扫描本地脚本目录并列出脚本文件（真实本地数据，非静态占位）。
 *
 * - 空态提示 + 刷新入口 + 新建脚本入口（进入 [ScriptEditorActivity]）；
 * - 点击条目进入 [ScriptDetailActivity]（详情 / 执行入口）；
 * - 每行提供“编辑”（T61 编辑器）与“删除”（T62 二次确认后经 [ScriptStore] 删除并刷新列表）。
 */
class ScriptListFragment : Fragment() {

    private lateinit var statusText: TextView
    private lateinit var noticeText: TextView
    private lateinit var pathToggle: TextView
    private lateinit var pathsText: TextView
    private lateinit var emptyCard: View
    private lateinit var listContainer: LinearLayout
    private var entries: List<ScriptEntry> = emptyList()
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
                title = "脚本",
                subtitle = "本地脚本 · 无网络权限 · 支持新建、编辑与执行",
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
        val newButton = context.horizontalButton("新建脚本", primary = true) {
            notice = null
            startActivity(Intent(context, ScriptEditorActivity::class.java))
        }.apply {
            id = R.id.script_list_new
            contentDescription = "新建脚本按钮"
        }
        page.addView(context.buttonRow(refreshButton, newButton))

        emptyCard = context.emptyCard(
            title = "暂无脚本",
            detail = "点击“新建脚本”打开编辑器创建 .js/.mjs 脚本，或把脚本放入本地脚本目录后点击“刷新列表”。",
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
            // 从编辑器/详情页返回时重新扫描，保持列表与磁盘一致。
            render()
        }
    }

    private fun render() {
        val context = activity ?: return
        entries = LocalLibrary.scanScripts(context)
        statusText.text = "共 ${entries.size} 个脚本文件"
        renderNotice(context)
        renderPaths()

        emptyCard.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        listContainer.removeAllViews()

        entries.forEach { entry ->
            listContainer.addRow(buildScriptRow(context, entry))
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
            .joinToString("\n") { "· ${java.io.File(it, LocalLibrary.SCRIPTS_DIR).absolutePath}" }
        pathsText.text = "本地脚本目录：\n$dirs"
        pathsText.visibility = if (showPaths) View.VISIBLE else View.GONE
        pathToggle.text = if (showPaths) "收起本地存储位置" else "查看本地存储位置"
    }

    private fun buildScriptRow(context: Activity, entry: ScriptEntry): View {
        val card = context.card().apply {
            setPadding(context.dp(14), context.dp(14), context.dp(14), context.dp(14))
            isClickable = true
            isFocusable = true
            background = context.rippleDrawable(
                context.roundedBackground(Palette.surface, 16, Palette.divider, 1),
                android.graphics.Color.argb(24, 47, 111, 237),
            )
            setOnClickListener { openDetail(context, entry) }
        }

        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        top.addView(context.codeBadge("JS"))
        val info = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(context.dp(12), 0, 0, 0)
        }
        info.addView(TextView(context).apply {
            text = entry.name
            textSize = 15f
            setTextColor(Palette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val subtitle = "${LocalLibrary.formatSize(entry.sizeBytes)} · 修改于 ${LocalLibrary.formatTime(entry.modifiedAt)}"
        info.addView(TextView(context).apply {
            text = subtitle
            textSize = 12f
            setTextColor(Palette.textSecondary)
            setPadding(0, context.dp(4), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        top.addView(info)
        card.addView(top)

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(12), 0, 0)
        }
        val editButton = context.compactButton("编辑", ButtonStyle.SECONDARY) {
            startActivity(
                Intent(context, ScriptEditorActivity::class.java)
                    .putExtra(ScriptEditorActivity.EXTRA_PATH, entry.file.absolutePath),
            )
        }.apply {
            contentDescription = "编辑脚本 ${entry.name}"
        }
        val deleteButton = context.compactButton("删除", ButtonStyle.DANGER) {
            confirmDelete(context, entry)
        }.apply {
            contentDescription = "删除脚本 ${entry.name}"
        }
        actions.addView(
            editButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(5)
            },
        )
        actions.addView(
            deleteButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.dp(5)
            },
        )
        card.addView(actions)
        return card
    }

    private fun openDetail(context: Activity, entry: ScriptEntry) {
        startActivity(
            Intent(context, ScriptDetailActivity::class.java)
                .putExtra(ScriptDetailActivity.EXTRA_PATH, entry.file.absolutePath),
        )
    }

    private fun confirmDelete(context: Activity, entry: ScriptEntry) {
        AlertDialog.Builder(context)
            .setTitle("删除脚本？")
            .setMessage("确定删除 ${entry.name} 吗？删除后无法恢复。")
            .setPositiveButton("确认删除") { _, _ ->
                runCatching { ScriptStore.deleteScript(context, entry.file) }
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
}
