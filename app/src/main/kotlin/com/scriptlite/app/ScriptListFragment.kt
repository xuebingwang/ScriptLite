package com.scriptlite.app

import android.app.Fragment
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView

/** T03 脚本页：脚本列表占位，CRUD/编辑器由 T60/T61 实现。 */
class ScriptListFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val context = activity ?: error("Fragment is not attached")
        val page = context.verticalPage()

        page.addView(context.pageTitle("脚本"))
        page.addView(context.bodyText("脚本列表与编辑器", secondary = true))

        page.addView(context.card().apply {
            addView(context.sectionTitle("暂无脚本"))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            addView(
                context.bodyText(
                    "脚本的新建、编辑、保存与运行将在后续任务（T60/T61/T63）开放。当前页面仅提供导航框架。",
                    secondary = true,
                ),
            )
        })

        return ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(Palette.background)
            addView(page)
        }
    }
}
