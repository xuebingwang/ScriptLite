package com.scriptlite.app

import android.app.Fragment
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.scriptlite.a11y.AccessibilityServiceStatus
import com.scriptlite.a11y.AccessibilityStatusEvent
import com.scriptlite.a11y.AccessibilityStatusMonitor
import com.scriptlite.a11y.ScriptAccessibilityService
import com.scriptlite.a11y.ScreenshotCapability

/** T03 首页：产品简介、悬浮窗/无障碍状态与权限引导。 */
class HomeFragment : Fragment() {

    private var accessibilityStatusView: TextView? = null
    private var accessibilityActionButton: TextView? = null
    private var accessibilityStatusPill: TextView? = null
    private var overlayStatusView: TextView? = null
    private var overlayPermissionButton: TextView? = null
    private var overlayStatusPill: TextView? = null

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

        page.addView(
            context.pageHeader(
                title = "ScriptLite",
                subtitle = "本地自动化脚本工具 · 无网络权限 · 数据仅保存在本机",
            ),
        )
        page.addView(context.vSpace(14))

        if (!ScreenshotCapability.isSupported()) {
            page.addView(
                context.noticeBanner("提示：${ScreenshotCapability.unsupportedMessage()}", Tone.WARNING).apply {
                    id = R.id.screenshot_availability_notice
                    contentDescription = "截图能力提示"
                    setTextColor(Palette.warning)
                },
            )
            page.addView(context.vSpace(12))
        }

        // T70：悬浮窗权限引导（未授权明确提示，点击跳转系统授权页；返回后 onResume 刷新状态）
        page.addView(context.card().apply {
            overlayStatusPill = context.statusPill("未授权", Tone.WARNING)
            addView(
                context.cardHeader(
                    title = "悬浮窗与运行控制",
                    iconRes = R.drawable.ic_overlay,
                    tone = Tone.INFO,
                    trailing = overlayStatusPill,
                ),
            )
            addView(View(context).apply { layoutParams = android.widget.LinearLayout.LayoutParams(1, context.dp(10)) })
            overlayStatusView = context.bodyText("", secondary = true).apply {
                id = R.id.home_overlay_status
                contentDescription = "悬浮窗权限状态"
            }.also { addView(it) }
            addView(View(context).apply { layoutParams = android.widget.LinearLayout.LayoutParams(1, context.dp(12)) })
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
        page.addView(context.vSpace(12))

        page.addView(context.card().apply {
            accessibilityStatusPill = context.statusPill("未开启", Tone.WARNING)
            addView(
                context.cardHeader(
                    title = "无障碍服务",
                    iconRes = R.drawable.ic_accessibility,
                    tone = Tone.INFO,
                    trailing = accessibilityStatusPill,
                ),
            )
            addView(View(context).apply { layoutParams = android.widget.LinearLayout.LayoutParams(1, context.dp(10)) })
            accessibilityStatusView = context.bodyText("", secondary = true).also { addView(it) }
            addView(View(context).apply { layoutParams = android.widget.LinearLayout.LayoutParams(1, context.dp(12)) })
            accessibilityActionButton = context.horizontalButton("去开启无障碍设置", primary = true) {
                AccessibilityStatusMonitor.openAccessibilitySettings(context)
            }.also { addView(it) }
        })

        return android.widget.ScrollView(context).apply {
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
        overlayPermissionButton?.let {
            context.applyButtonStyle(it, if (granted) ButtonStyle.SECONDARY else ButtonStyle.PRIMARY)
        }
        overlayStatusPill?.let {
            context.applyPillStyle(
                it,
                if (granted) "已授权" else "未授权",
                if (granted) Tone.SUCCESS else Tone.WARNING,
            )
        }
        view.text = OverlayPermission.statusText(context) + if (extraNotice != null) "\n$extraNotice" else ""
        view.setTextColor(if (extraNotice != null) Palette.warning else Palette.textSecondary)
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
        view.setTextColor(
            if (snap.status == AccessibilityServiceStatus.CONNECTED) Palette.textSecondary else Palette.warning,
        )
        accessibilityStatusPill?.let {
            when (snap.status) {
                AccessibilityServiceStatus.CONNECTED ->
                    context.applyPillStyle(it, "已开启", Tone.SUCCESS)
                AccessibilityServiceStatus.CONFIG_INVALID ->
                    context.applyPillStyle(it, "配置不完整", Tone.WARNING)
                AccessibilityServiceStatus.DISCONNECTED ->
                    context.applyPillStyle(it, "未开启", Tone.WARNING)
            }
        }
        accessibilityActionButton?.text = guide.actionLabel
        accessibilityActionButton?.let {
            context.applyButtonStyle(
                it,
                if (snap.status == AccessibilityServiceStatus.CONNECTED) ButtonStyle.SECONDARY else ButtonStyle.PRIMARY,
            )
        }
    }
}
