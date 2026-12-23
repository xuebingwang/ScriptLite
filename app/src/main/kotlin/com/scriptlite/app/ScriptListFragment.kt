package com.scriptlite.app

import android.app.Fragment
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * M2 脚本页：扫描本地脚本目录并列出脚本文件（真实本地数据，非静态占位）。
 *
 * - 空态提示 + 刷新入口；
 * - 点击条目进入 [ScriptDetailActivity]（详情 / 执行入口）。
 */
class ScriptListFragment : Fragment() {

    private lateinit var statusText: TextView
    private lateinit var emptyCard: View
    private lateinit var listContainer: LinearLayout
    private var entries: List<ScriptEntry> = emptyList()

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

        emptyCard = context.emptyCard(
            title = "暂无脚本",
            detail = "把 .js 或 .mjs 文件放入上面的脚本目录后点击“刷新列表”，即可在这里看到并进入详情/执行。",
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
        entries = LocalLibrary.scanScripts(context)
        val dirs = LocalLibrary.roots(context)
            .joinToString("\n") { "· ${java.io.File(it, LocalLibrary.SCRIPTS_DIR).absolutePath}" }
        statusText.text = "本地脚本目录：\n$dirs\n共 ${entries.size} 个脚本文件"

        emptyCard.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        listContainer.removeAllViews()

        entries.forEach { entry ->
            val subtitle = "${LocalLibrary.formatSize(entry.sizeBytes)} · 修改于 ${LocalLibrary.formatTime(entry.modifiedAt)} · ${entry.file.absolutePath}"
            listContainer.addRow(
                context.listRow(entry.name, subtitle) {
                    startActivity(
                        Intent(context, ScriptDetailActivity::class.java)
                            .putExtra(ScriptDetailActivity.EXTRA_PATH, entry.file.absolutePath),
                    )
                },
            )
        }
    }
}
