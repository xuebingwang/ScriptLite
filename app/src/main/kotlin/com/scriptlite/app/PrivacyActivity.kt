package com.scriptlite.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * T02 隐私说明与权限清单页。
 *
 * - 首次启动：MainActivity 检查本地标记后进入本页（[EXTRA_FIRST_LAUNCH] = true）；
 *   用户点“同意并进入”才写入本地确认标记并进入主页，点“退出”则退出应用。
 * - 关于页可再次打开本页查看（不要求重新同意）。
 */
class PrivacyActivity : Activity() {

    companion object {
        const val EXTRA_FIRST_LAUNCH = "first_launch"
    }

    private var firstLaunch = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        firstLaunch = intent.getBooleanExtra(EXTRA_FIRST_LAUNCH, false)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.background)
            setPadding(dp(20), dp(18), dp(20), dp(24))
        }

        content.addView(
            pageHeader(
                title = getString(if (firstLaunch) R.string.privacy_title_first_launch else R.string.privacy_title),
                subtitle = "请在开始使用前阅读以下说明。ScriptLite 是本地自动化工具，不申请网络权限。",
            ),
        )
        content.addView(spacer(14))

        content.addView(privacyCard("权限用途", PrivacyText.PERMISSION_USAGE))
        content.addView(spacer(12))
        content.addView(permissionListCard())
        content.addView(spacer(12))
        content.addView(privacyCard("数据存储与共享", PrivacyText.DATA_STORAGE))
        content.addView(spacer(12))
        content.addView(privacyCard("你的控制权", PrivacyText.USER_CONTROL))
        content.addView(spacer(12))
        content.addView(
            bodyText(
                "以上说明会随功能与权限变化同步更新；如有调整，将在应用内再次明确提示。",
                secondary = true,
            ).apply { textSize = 12f },
        )

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Palette.background)
            addView(content)
        }

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.surface)
            setPadding(dp(20), dp(12), dp(20), dp(18))
        }

        if (firstLaunch) {
            val reject = horizontalButton("不同意并退出", primary = false) {
                finishAffinity()
            }
            val accept = horizontalButton("同意并进入", primary = true) {
                PrivacyPrefs.setAccepted(this@PrivacyActivity)
                startActivity(
                    Intent(this@PrivacyActivity, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    },
                )
                finish()
            }
            footer.addView(buttonRow(reject, accept), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
        } else {
            footer.addView(
                horizontalButton("返回", primary = true) { finish() },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.background)
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(View(this@PrivacyActivity).apply {
                setBackgroundColor(Palette.divider)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            })
            addView(footer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        setContentView(root)
    }

    private fun spacer(dp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, this@PrivacyActivity.dp(dp))
    }

    private fun privacyCard(title: String, paragraphs: List<String>): View = card().apply {
        addView(sectionTitle(title))
        paragraphs.forEach { paragraph ->
            addView(spacer(8))
            addView(bodyText(paragraph, secondary = true))
        }
    }

    private fun permissionListCard(): View = card().apply {
        addView(cardHeader("权限清单", R.drawable.ic_shield, Tone.INFO))
        addView(spacer(4))
        addView(permissionRow("悬浮窗", "SYSTEM_ALERT_WINDOW", "已声明：仅用于运行脚本时显示悬浮控制条"))
        addView(permissionRow("无障碍服务", "BIND_ACCESSIBILITY_SERVICE（系统绑定，不占用 uses-permission）", "已声明：读取界面、执行手势与截图"))
        addView(permissionRow("网络", "INTERNET", "未声明：应用不具备联网能力"))
    }
}

internal object PrivacyText {
    val PERMISSION_USAGE = listOf(
        "无障碍服务：用于读取当前界面内容，并执行点击、滑动、文本输入等操作；在你主动运行脚本或找图时，通过系统截图接口截取屏幕画面用于本机图色识别。界面内容与截图不会离开设备。",
        "悬浮窗权限：用于在运行脚本时显示悬浮控制条（运行状态与停止按钮），不用于广告或其他用途。",
        "网络：本应用不声明 INTERNET 权限，不具备联网能力，不会上传或下载任何数据。",
    )

    val DATA_STORAGE = listOf(
        "你创建的脚本、导入或裁剪的模板图片、运行日志均保存在应用私有目录，仅存储在本机。",
        "应用不会将上述数据上传到服务器，也不会与任何第三方共享。",
        "卸载应用或在系统设置中清除应用数据后，上述本地内容会被一并删除。",
    )

    val USER_CONTROL = listOf(
        "你可以随时在系统设置中关闭无障碍服务或悬浮窗权限；关闭后相关自动化与悬浮控制不可用，但不影响查看本地页面。",
        "你可以在应用内管理并删除自己保存的脚本与模板，也可以清空运行日志或卸载应用。",
        "首次启动需阅读并同意本说明；之后可在“关于”页随时重新查看。",
    )
}
