package com.scriptlite.app

import android.app.Fragment
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView

/** T03 首页：产品简介与四个页面的快捷入口。 */
class HomeFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val context = activity ?: error("Fragment is not attached")
        val page = context.verticalPage()

        page.addView(context.pageTitle("ScriptLite"))
        page.addView(
            context.bodyText(
                "本地自动化脚本工具 · 无网络权限 · 数据仅保存在本机",
                secondary = true,
            ),
        )

        page.addView(context.card().apply {
            addView(context.sectionTitle("当前状态"))
            addView(context.bodyText("基础页面框架已就绪。"))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            addView(
                context.bodyText(
                    "无障碍服务、截图、图色引擎与脚本运行能力将按里程碑逐步接入；当前不采集、不上传任何数据。",
                    secondary = true,
                ),
            )
        })

        val main = activity as? MainActivity
        page.addView(context.card().apply {
            addView(context.sectionTitle("脚本"))
            addView(context.bodyText("管理并运行自动化脚本（脚本管理与编辑器将在后续任务开放）。", secondary = true))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            addView(context.horizontalButton("打开脚本页", primary = true) {
                main?.switchTab(MainActivity.TAB_SCRIPTS)
            })
        })

        page.addView(context.card().apply {
            addView(context.sectionTitle("模板"))
            addView(context.bodyText("管理找图/找色模板图片（模板导入、裁剪与管理将在后续任务开放）。", secondary = true))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            addView(context.horizontalButton("打开模板页", primary = false) {
                main?.switchTab(MainActivity.TAB_TEMPLATES)
            })
        })

        page.addView(context.card().apply {
            addView(context.sectionTitle("隐私与权限"))
            addView(context.bodyText("了解无障碍、悬浮窗权限用途，以及为何本应用不申请网络权限。", secondary = true))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            addView(context.horizontalButton("查看隐私说明", primary = false) {
                startActivity(Intent(context, PrivacyActivity::class.java))
            })
        })

        return ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(Palette.background)
            addView(page)
        }
    }
}
