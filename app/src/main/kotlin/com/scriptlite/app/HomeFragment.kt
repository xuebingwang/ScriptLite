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
import android.widget.TextView
import com.scriptlite.a11y.AccessibilityGuideState
import com.scriptlite.a11y.AccessibilityServiceStatus
import com.scriptlite.a11y.AccessibilityStatusEvent
import com.scriptlite.a11y.AccessibilityStatusMonitor
import com.scriptlite.a11y.ScriptAccessibilityService

/** T03 首页：产品简介、T11/T14 无障碍状态与引导、产品自检/阶段 B 入口与四个页面的快捷入口。 */
class HomeFragment : Fragment() {

    private var accessibilityStatusView: TextView? = null
    private var accessibilityActionButton: TextView? = null

    private val statusListener: (AccessibilityStatusEvent) -> Unit = {
        view?.post { refreshAccessibilityStatus() }
    }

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
            addView(context.bodyText("基础页面框架与完整自检链路已就绪（T10 无障碍状态、T11/T14 状态引导与断连恢复、T12 节点读取、T13 手势、T20/T21 截图、T22 像素层、T23 找色、T25 找图、core-script 脚本执行）。"))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            addView(
                context.bodyText(
                    "脚本执行已接入最小闭环；当前不采集、不上传任何数据。",
                    secondary = true,
                ),
            )
        })

        page.addView(context.card().apply {
            addView(context.sectionTitle("无障碍与产品自检"))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(6)) })
            accessibilityStatusView = context.bodyText("", secondary = true).also { addView(it) }
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            addView(context.horizontalButton("打开阶段 B 完整自检页", primary = true) {
                startActivity(Intent(context, StageBActivity::class.java))
            })
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            addView(context.horizontalButton("打开产品自检页", primary = false) {
                startActivity(Intent(context, ProductCheckActivity::class.java))
            })
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            addView(context.horizontalButton("打开性能与区域约束页", primary = false) {
                startActivity(Intent(context, T27Activity::class.java))
            })
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            accessibilityActionButton = context.horizontalButton("去开启无障碍设置", primary = false) {
                AccessibilityStatusMonitor.openAccessibilitySettings(context)
            }.also { addView(it) }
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

    override fun onResume() {
        super.onResume()
        AccessibilityStatusMonitor.addListener(statusListener)
        refreshAccessibilityStatus()
    }

    override fun onPause() {
        AccessibilityStatusMonitor.removeListener(statusListener)
        super.onPause()
    }

    private fun refreshAccessibilityStatus() {
        val view = accessibilityStatusView ?: return
        val context = activity ?: return
        val snap = ScriptAccessibilityService.snapshot()
        val guide = AccessibilityStatusMonitor.guide(context)
        val recovery = AccessibilityStatusMonitor.recoveryState()
        val statusLabel = when (snap.status) {
            AccessibilityServiceStatus.CONNECTED -> "已开启（CONNECTED）"
            AccessibilityServiceStatus.CONFIG_INVALID -> "配置不完整（CONFIG_INVALID）"
            AccessibilityServiceStatus.DISCONNECTED -> "未开启（DISCONNECTED）"
        }
        val lines = mutableListOf<String>()
        lines += "无障碍服务：$statusLabel · ${guide.title}：${guide.message}"
        if (recovery.showDisconnectPrompt && recovery.prompt != null) {
            lines += "断连提示：${recovery.prompt}"
        } else if (recovery.recovered) {
            lines += "连接已恢复（reconnectCount=${recovery.reconnectCount}）"
        }
        view.text = lines.joinToString("\n")
        accessibilityActionButton?.text = guide.actionLabel
    }
}
