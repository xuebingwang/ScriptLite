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
import com.scriptlite.a11y.ScreenshotCapability

/** T03 首页：产品简介、T11/T14 无障碍状态与引导、产品自检/阶段 B 入口与四个页面的快捷入口。 */
class HomeFragment : Fragment() {

    private var accessibilityStatusView: TextView? = null
    private var accessibilityActionButton: TextView? = null
    private var overlayStatusView: TextView? = null
    private var overlayPermissionButton: TextView? = null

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
            if (!ScreenshotCapability.isSupported()) {
                addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(6)) })
                addView(
                    context.bodyText("提示：${ScreenshotCapability.unsupportedMessage()}", secondary = true).apply {
                        id = R.id.screenshot_availability_notice
                        contentDescription = "截图能力提示"
                        setTextColor(Palette.warning)
                    },
                )
            }
        })

        // T70：悬浮窗权限引导（未授权明确提示，点击跳转系统授权页；返回后 onResume 刷新状态）
        page.addView(context.card().apply {
            addView(context.sectionTitle("悬浮窗与运行控制"))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(6)) })
            overlayStatusView = context.bodyText("", secondary = true).apply {
                id = R.id.home_overlay_status
                contentDescription = "悬浮窗权限状态"
            }.also { addView(it) }
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            overlayPermissionButton = context.horizontalButton("去开启悬浮窗权限", primary = false) {
                if (!OverlayPermission.openSettings(context)) {
                    refreshOverlayStatus("无法打开悬浮窗权限设置，请手动在系统设置中授权")
                    return@horizontalButton
                }
                refreshOverlayStatus()
            }.apply {
                id = R.id.home_overlay_permission
                contentDescription = "悬浮窗权限按钮"
            }.also { addView(it) }
            refreshOverlayStatus()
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
            addView(context.bodyText("管理、编辑并运行自动化脚本（支持新建、打开、保存、重命名与删除）。", secondary = true))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            addView(context.horizontalButton("打开脚本页", primary = true) {
                main?.switchTab(MainActivity.TAB_SCRIPTS)
            })
        })

        page.addView(context.card().apply {
            addView(context.sectionTitle("模板"))
            addView(context.bodyText("管理找图/找色模板图片（支持导入、裁剪、预览与删除）。", secondary = true))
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
        refreshOverlayStatus()
    }

    private fun refreshOverlayStatus(extraNotice: String? = null) {
        val view = overlayStatusView ?: return
        val context = activity ?: return
        val granted = OverlayPermission.canDrawOverlays(context)
        overlayPermissionButton?.text = if (granted) "打开悬浮窗权限设置" else "去开启悬浮窗权限"
        view.text = OverlayPermission.statusText(context) + if (extraNotice != null) "\n$extraNotice" else ""
        view.setTextColor(if (granted) Palette.accent else Palette.warning)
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
