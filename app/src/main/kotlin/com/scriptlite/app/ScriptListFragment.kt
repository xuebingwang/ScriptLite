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
    private lateinit var emptyCard: View
    private lateinit var listContainer: LinearLayout
    private var entries: List<ScriptEntry> = emptyList()
    private var notice: String? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val context = activity ?: error("Fragment is not attached")
        val page = context.verticalPage()

        page.addView(context.pageTitle("脚本"))
        statusText = context.bodyText("", secondary = true)
        page.addView(statusText)

        page.addView(context.horizontalButton("刷新列表", primary = false) { render() })
        page.addView(
            context.horizontalButton("新建脚本", primary = true) {
                notice = null
                startActivity(Intent(context, ScriptEditorActivity::class.java))
            }.apply {
                id = R.id.script_list_new
                contentDescription = "新建脚本按钮"
            },
        )

        emptyCard = context.emptyCard(
            title = "暂无脚本",
            detail = "点击“新建脚本”打开编辑器创建 .js/.mjs 脚本，或把脚本放入上面的脚本目录后点击“刷新列表”。",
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
            // 从编辑器/详情页返回时重新扫描，保持列表与磁盘一致。
            render()
        }
    }

    private fun render() {
        val context = activity ?: return
        entries = LocalLibrary.scanScripts(context)
        val dirs = LocalLibrary.roots(context)
            .joinToString("\n") { "· ${java.io.File(it, LocalLibrary.SCRIPTS_DIR).absolutePath}" }
        val base = "本地脚本目录：\n$dirs\n共 ${entries.size} 个脚本文件"
        statusText.text = notice?.let { "$base\n$it" } ?: base

        emptyCard.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        listContainer.removeAllViews()

        entries.forEach { entry ->
            listContainer.addRow(buildScriptRow(context, entry))
        }
    }

    private fun buildScriptRow(context: Activity, entry: ScriptEntry): View {
        val subtitle = "${LocalLibrary.formatSize(entry.sizeBytes)} · 修改于 ${LocalLibrary.formatTime(entry.modifiedAt)} · ${entry.file.absolutePath}"
        val card = context.card()

        val info = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                startActivity(
                    Intent(context, ScriptDetailActivity::class.java)
                        .putExtra(ScriptDetailActivity.EXTRA_PATH, entry.file.absolutePath),
                )
            }
        }
        info.addView(TextView(context).apply {
            text = entry.name
            textSize = 15f
            setTextColor(Palette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        info.addView(TextView(context).apply {
            text = subtitle
            textSize = 12f
            setTextColor(Palette.textSecondary)
            setPadding(0, context.dp(4), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        card.addView(info)

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(10), 0, 0)
        }
        val editButton = context.horizontalButton("编辑", primary = false) {
            startActivity(
                Intent(context, ScriptEditorActivity::class.java)
                    .putExtra(ScriptEditorActivity.EXTRA_PATH, entry.file.absolutePath),
            )
        }.apply {
            textSize = 13f
            setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
            contentDescription = "编辑脚本 ${entry.name}"
        }
        val deleteButton = context.horizontalButton("删除", primary = false) {
            confirmDelete(context, entry)
        }.apply {
            textSize = 13f
            setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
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
