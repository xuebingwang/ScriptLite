package com.scriptlite.app

import android.app.Fragment
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView

/** T03 模板页：模板列表占位，导入/裁剪/管理由 T28/T29/T65 实现。 */
class TemplateListFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val context = activity ?: error("Fragment is not attached")
        val page = context.verticalPage()

        page.addView(context.pageTitle("模板"))
        page.addView(context.bodyText("找图模板管理", secondary = true))

        page.addView(context.card().apply {
            addView(context.sectionTitle("暂无模板"))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            addView(
                context.bodyText(
                    "模板的导入、裁剪与管理将在后续任务（T28/T29/T65）开放。当前页面仅提供导航框架。",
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
