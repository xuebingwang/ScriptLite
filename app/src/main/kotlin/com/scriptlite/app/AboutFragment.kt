package com.scriptlite.app

import android.app.Fragment
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.scriptlite.a11y.AccessibilityServiceStatus
import com.scriptlite.a11y.AccessibilityStatusMonitor
import com.scriptlite.a11y.ScriptAccessibilityService

/** T03 关于页：版本、权限清单、隐私说明与自检/诊断入口。 */
class AboutFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val context = activity ?: error("Fragment is not attached")
        val page = context.verticalPage()

        page.addView(context.pageTitle("关于"))
        page.addView(context.bodyText("ScriptLite · 本地自动化脚本工具", secondary = true))

        val versionName = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "未知"

        page.addView(context.card().apply {
            addView(context.sectionTitle("版本信息"))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(6)) })
            addView(context.bodyText("应用版本：$versionName"))
            addView(context.bodyText("包名：${context.packageName}"))
            addView(context.bodyText("最低系统：Android 10（API 29） · 目标 API 34（截图需 Android 11+）", secondary = true))
            addView(context.bodyText("技术组件：quickjs-kt 1.1.4、自实现 NCC/SAD 模板匹配（未使用 OpenCV）", secondary = true))
        })

        val overlayGranted = Settings.canDrawOverlays(context)
        page.addView(context.card().apply {
            addView(context.sectionTitle("权限清单"))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(4)) })
            addView(
                context.permissionRow(
                    "悬浮窗",
                    "SYSTEM_ALERT_WINDOW：运行脚本时显示悬浮控制条",
                    if (overlayGranted) "已声明 · 当前已授权" else "已声明 · 当前未授权（可在首页或脚本详情页前往授权）",
                ),
            )
            addView(
                context.permissionRow(
                    "无障碍服务",
                    "BIND_ACCESSIBILITY_SERVICE（系统绑定）：读取界面、执行手势与截图",
                    accessibilityStatusText(),
                ),
            )
            addView(
                context.permissionRow(
                    "网络",
                    "INTERNET",
                    "未声明：应用不具备联网能力",
                ),
            )
        })

        page.addView(context.card().apply {
            addView(context.sectionTitle("隐私说明"))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(6)) })
            addView(
                context.bodyText(
                    "无障碍服务仅用于读取界面与执行操作，悬浮窗仅用于运行状态控制条；脚本、模板与日志全部保存在应用私有目录，不上传、不共享，应用不申请网络权限。",
                    secondary = true,
                ),
            )
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            addView(context.horizontalButton("查看完整隐私说明", primary = true) {
                startActivity(Intent(context, PrivacyActivity::class.java))
            })
        })

        page.addView(context.card().apply {
            addView(context.sectionTitle("自检与诊断"))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(6)) })
            addView(
                context.bodyText(
                    "开发与验收用的自检及性能页面，普通使用无需进入。",
                    secondary = true,
                ),
            )
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            addView(context.horizontalButton("打开阶段 B 完整自检页", primary = false) {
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
        })

        return ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(Palette.background)
            addView(page)
        }
    }

    private fun accessibilityStatusText(): String {
        val context = activity ?: return "已声明 · 当前状态未知"
        val snap = ScriptAccessibilityService.snapshot()
        val guide = AccessibilityStatusMonitor.guide(context)
        val recovery = AccessibilityStatusMonitor.recoveryState()
        val base = when (snap.status) {
            AccessibilityServiceStatus.CONNECTED -> "已声明 · 当前已开启（CONNECTED）"
            AccessibilityServiceStatus.CONFIG_INVALID -> "已声明 · 当前配置不完整（CONFIG_INVALID）"
            AccessibilityServiceStatus.DISCONNECTED -> "已声明 · 当前未开启（可在首页前往开启）"
        }
        val extra = when {
            recovery.showDisconnectPrompt && recovery.prompt != null -> "断连提示：${recovery.prompt}"
            recovery.recovered -> "连接已恢复（reconnectCount=${recovery.reconnectCount}）"
            else -> "${guide.title}：${guide.message}"
        }
        return "$base · $extra"
    }
}
