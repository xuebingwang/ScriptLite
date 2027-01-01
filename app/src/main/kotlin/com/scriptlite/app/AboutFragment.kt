package com.scriptlite.app

import android.app.Fragment
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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

        page.addView(
            context.pageHeader(
                title = "关于",
                subtitle = "ScriptLite · 本地自动化脚本工具",
            ),
        )
        page.addView(context.vSpace(14))

        val versionName = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "未知"

        page.addView(context.card().apply {
            addView(context.cardHeader("版本信息", R.drawable.ic_nav_about, Tone.INFO))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            addView(context.bodyText("应用版本：$versionName").apply { typeface = Typeface.DEFAULT_BOLD })
            addView(context.bodyText("包名：${context.packageName}", secondary = true).apply {
                setPadding(0, context.dp(4), 0, 0)
            })
            addView(context.bodyText("最低系统：Android 10（API 29） · 目标 API 34（截图需 Android 11+）", secondary = true).apply {
                setPadding(0, context.dp(4), 0, 0)
            })
            addView(context.bodyText("技术组件：quickjs-kt 1.1.4、自实现 NCC/SAD 模板匹配（未使用 OpenCV）", secondary = true).apply {
                setPadding(0, context.dp(4), 0, 0)
                textSize = 12f
            })
        })
        page.addView(context.vSpace(12))

        val overlayGranted = Settings.canDrawOverlays(context)
        page.addView(context.card().apply {
            addView(context.cardHeader("权限清单", R.drawable.ic_shield, Tone.INFO))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            addView(
                permissionItem(
                    context = context,
                    name = "悬浮窗",
                    detail = "SYSTEM_ALERT_WINDOW：运行脚本时显示悬浮控制条",
                    status = if (overlayGranted) {
                        "已声明 · 当前已授权"
                    } else {
                        "已声明 · 当前未授权（可在首页或脚本详情页前往授权）"
                    },
                    pill = if (overlayGranted) "已授权" else "未授权",
                    tone = if (overlayGranted) Tone.SUCCESS else Tone.WARNING,
                ),
            )
            addView(context.divider())
            val a11yStatus = ScriptAccessibilityService.snapshot().status
            addView(
                permissionItem(
                    context = context,
                    name = "无障碍服务",
                    detail = "BIND_ACCESSIBILITY_SERVICE（系统绑定）：读取界面、执行手势与截图",
                    status = accessibilityStatusText(),
                    pill = when (a11yStatus) {
                        AccessibilityServiceStatus.CONNECTED -> "已开启"
                        AccessibilityServiceStatus.CONFIG_INVALID -> "配置不完整"
                        AccessibilityServiceStatus.DISCONNECTED -> "未开启"
                    },
                    tone = when (a11yStatus) {
                        AccessibilityServiceStatus.CONNECTED -> Tone.SUCCESS
                        AccessibilityServiceStatus.CONFIG_INVALID -> Tone.WARNING
                        AccessibilityServiceStatus.DISCONNECTED -> Tone.WARNING
                    },
                ),
            )
            addView(context.divider())
            addView(
                permissionItem(
                    context = context,
                    name = "网络",
                    detail = "INTERNET",
                    status = "未声明：应用不具备联网能力",
                    pill = "未声明",
                    tone = Tone.NEUTRAL,
                ),
            )
        })
        page.addView(context.vSpace(12))

        page.addView(context.card().apply {
            addView(context.cardHeader("隐私说明", R.drawable.ic_shield, Tone.SUCCESS))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            addView(
                context.bodyText(
                    "无障碍服务仅用于读取界面与执行操作，悬浮窗仅用于运行状态控制条；脚本、模板与日志全部保存在应用私有目录，不上传、不共享，应用不申请网络权限。",
                    secondary = true,
                ),
            )
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(12)) })
            addView(context.horizontalButton("查看完整隐私说明", primary = false) {
                startActivity(Intent(context, PrivacyActivity::class.java))
            })
        })
        page.addView(context.vSpace(12))

        page.addView(context.card().apply {
            background = context.roundedBackground(Palette.surfaceAlt, 16, Palette.divider, 1)
            addView(context.cardHeader("自检与诊断", R.drawable.ic_diagnostics, Tone.NEUTRAL))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            addView(
                context.bodyText(
                    "开发与验收用的自检及性能页面，普通使用无需进入。",
                    secondary = true,
                ).apply { textSize = 13f },
            )
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(10)) })
            addView(
                context.compactButton("打开阶段 B 完整自检页", ButtonStyle.SECONDARY) {
                    startActivity(Intent(context, StageBActivity::class.java))
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            addView(
                context.compactButton("打开产品自检页", ButtonStyle.SECONDARY) {
                    startActivity(Intent(context, ProductCheckActivity::class.java))
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, context.dp(8)) })
            addView(
                context.compactButton("打开性能与区域约束页", ButtonStyle.SECONDARY) {
                    startActivity(Intent(context, T27Activity::class.java))
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
        })

        return ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(Palette.background)
            addView(page)
        }
    }

    private fun permissionItem(
        context: android.app.Activity,
        name: String,
        detail: String,
        status: String,
        pill: String,
        tone: Tone,
    ): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, context.dp(8), 0, context.dp(8))
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        top.addView(
            context.bodyText(name).apply {
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        top.addView(context.statusPill(pill, tone))
        addView(top)
        addView(context.bodyText(detail, secondary = true).apply {
            setPadding(0, context.dp(4), 0, 0)
        })
        addView(context.bodyText(status).apply {
            textSize = 13f
            setPadding(0, context.dp(5), 0, 0)
            setTextColor(if (status.startsWith("已声明")) Palette.accent else Palette.textSecondary)
        })
    }

    private fun android.content.Context.divider(): View = View(this).apply {
        setBackgroundColor(Palette.divider)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
    }

    private fun accessibilityStatusText(): String {
        val context = activity ?: return "已声明 · 当前状态未知"
        val snap = ScriptAccessibilityService.snapshot()
        val guide = AccessibilityStatusMonitor.guide(context)
        val recovery = AccessibilityStatusMonitor.recoveryState()
        val base = when (snap.status) {
            AccessibilityServiceStatus.CONNECTED -> "已声明 · 当前已开启（CONNECTED）"
            AccessibilityServiceStatus.CONFIG_INVALID -> "已声明 · 当前配置不完整（CONFIG_INVALID）"
            AccessibilityServiceStatus.DISCONNECTED -> "已声明 · 当前未开启（DISCONNECTED）（可在首页前往开启）"
        }
        val extra = when {
            recovery.showDisconnectPrompt && recovery.prompt != null -> "断连提示：${recovery.prompt}"
            recovery.recovered -> "连接已恢复（reconnectCount=${recovery.reconnectCount}）"
            else -> "${guide.title}：${guide.message}"
        }
        return "$base · $extra"
    }
}
