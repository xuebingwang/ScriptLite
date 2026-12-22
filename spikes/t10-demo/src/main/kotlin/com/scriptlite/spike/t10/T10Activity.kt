package com.scriptlite.spike.t10

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.scriptlite.a11y.AccessibilityConfigValidation
import com.scriptlite.a11y.AccessibilityEventPolicy
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.AccessibilityScreenshot
import com.scriptlite.a11y.AccessibilityServiceConfigValidator
import com.scriptlite.a11y.AccessibilityServiceSnapshot
import com.scriptlite.a11y.ScriptAccessibilityService
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * T10 真机验收 demo：展示服务状态、配置校验、事件统计、截图异常路径；
 * 每次刷新额外把状态写入外部私有目录 `t10-demo-state.json` 供 adb 拉取取证。
 *
 * 既支持屏幕按钮操作，也支持通过 intent extra `t10_action` 触发（`launchMode=singleTask`）：
 * refresh / screenshot / trigger_event / filter_own / filter_all / validate_null /
 * validate_empty / clear_actions / scroll_top / scroll_bottom。
 * 自动化验收脚本使用 intent 入口，避免依赖容易受滚动影响的屏幕坐标。
 */
class T10Activity : Activity() {
    companion object {
        private const val TAG = "T10Demo"
        const val ACTION_EXTRA = "t10_action"

        // 进程级状态：即使 Activity 被系统重建，动作记录与事件计数也不丢失。
        private val actions = mutableListOf<String>()
        private var eventCounter = 0
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var scrollView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var actionView: TextView
    private lateinit var eventCounterView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 251))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "T10 AccessibilityService 验收"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(24, 32, 48))
        })

        root.addView(button("刷新状态") { renderStatus() })
        root.addView(button("导出状态 JSON") { renderStatus() })
        root.addView(button("测试截图") { testScreenshot() })
        root.addView(button("触发界面事件") { triggerEvent() })
        root.addView(button("包名过滤：仅本应用") {
            setPolicy(AccessibilityEventPolicy(packageAllowlist = setOf(packageName)))
        })
        root.addView(button("包名过滤：全部应用") {
            setPolicy(AccessibilityEventPolicy())
        })
        root.addView(button("校验配置：缺失(serviceInfo=null)") { validateNullConfig() })
        root.addView(button("校验配置：空配置") { validateEmptyConfig() })
        root.addView(button("清理动作记录") {
            actions.clear()
            renderStatus()
        })

        eventCounterView = TextView(this).apply {
            text = "界面事件计数：$eventCounter"
            textSize = 14f
            setTextColor(Color.rgb(47, 111, 237))
        }
        root.addView(eventCounterView)

        actionView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(60, 70, 90))
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(actionView)

        statusView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(24, 32, 48))
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(statusView)

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scrollView)

        handleAction(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!handleAction(intent)) renderStatus()
    }

    override fun onResume() {
        super.onResume()
        renderStatus()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** 处理 adb 验收脚本传入的 `t10_action`；返回 true 表示已识别并执行。 */
    private fun handleAction(intent: Intent?): Boolean {
        val action = intent?.getStringExtra(ACTION_EXTRA) ?: return false
        when (action) {
            "refresh" -> renderStatus()
            "screenshot" -> testScreenshot()
            "trigger_event" -> triggerEvent()
            "filter_own" -> setPolicy(AccessibilityEventPolicy(packageAllowlist = setOf(packageName)))
            "filter_all" -> setPolicy(AccessibilityEventPolicy())
            "validate_null" -> validateNullConfig()
            "validate_empty" -> validateEmptyConfig()
            "clear_actions" -> {
                actions.clear()
                renderStatus()
            }
            "scroll_top" -> {
                scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
                renderStatus()
            }
            "scroll_bottom" -> {
                scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
                renderStatus()
            }
            else -> {
                addAction("unknown action ignored: $action")
                renderStatus()
            }
        }
        return true
    }

    private fun triggerEvent() {
        eventCounter++
        eventCounterView.text = "界面事件计数：$eventCounter"
        renderStatus()
    }

    private fun validateNullConfig() {
        val validation = AccessibilityServiceConfigValidator.validate(null)
        addAction("synthetic config=null -> valid=${validation.valid} warnings=${validation.warnings}")
        renderStatus()
    }

    private fun validateEmptyConfig() {
        val validation: AccessibilityConfigValidation =
            AccessibilityServiceConfigValidator.validate(AccessibilityServiceInfo())
        addAction("synthetic config=empty -> valid=${validation.valid} warnings=${validation.warnings}")
        renderStatus()
    }

    private fun setPolicy(policy: AccessibilityEventPolicy) {
        runCatching { ScriptAccessibilityService.updateEventPolicy(policy) }
            .onFailure { addAction("updateEventPolicy failed: ${it::class.java.simpleName}: ${it.message}") }
            .onSuccess {
                addAction("policy updated: allowlist=${policy.packageAllowlist ?: "ALL"} logThrottleMs=${policy.logThrottleMs}")
            }
        renderStatus()
    }

    private fun testScreenshot() {
        addAction("screenshot start")
        renderStatus()
        Thread {
            val result = runCatching { AccessibilityScreenshot.capture(timeoutMs = 2_000L) }
            val message = result.fold(
                onSuccess = { bmp ->
                    val text = "screenshot success: ${bmp.width}x${bmp.height}"
                    bmp.recycle()
                    text
                },
                onFailure = { t ->
                    "screenshot failed: ${t::class.java.simpleName}: ${t.message}"
                },
            )
            mainHandler.post {
                addAction(message)
                renderStatus()
            }
        }.start()
    }

    private fun addAction(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        actions += "[$time] $message"
        if (actions.size > 40) actions.removeAt(0)
        AccessibilityLog.i("demo: $message")
        Log.i(TAG, message)
    }

    private fun renderStatus() {
        if (!::statusView.isInitialized) return
        val snap = ScriptAccessibilityService.snapshot()
        statusView.text = formatStatus(snap)
        actionView.text = if (actions.isEmpty()) "动作记录：（无）" else actions.joinToString("\n")
        runCatching { writeSnapshot(snap) }
            .onFailure { Log.e(TAG, "write snapshot failed", it) }
    }

    private fun formatStatus(s: AccessibilityServiceSnapshot): String {
        val cfg = s.config
        val ev = s.eventStats
        val lines = mutableListOf<String>()
        lines += "connected=${s.connected} status=${s.status} connectionCount=${s.connectionCount}"
        lines += "connectedAt=${s.connectedAtElapsedMs} disconnectedAt=${s.disconnectedAtElapsedMs}"
        lines += if (cfg == null) {
            "config=null warnings=${s.configWarnings}"
        } else {
            "config: eventTypes=0x${cfg.eventTypes.toString(16)} caps=0x${cfg.capabilities.toString(16)} " +
                "canRetrieve=${cfg.canRetrieveWindowContent} canGestures=${cfg.canPerformGestures} " +
                "canScreenshot=${cfg.canTakeScreenshot} timeoutMs=${cfg.notificationTimeoutMs} " +
                "warnings=${s.configWarnings}"
        }
        lines += "policy: allowlist=${s.policyPackageAllowlist ?: "ALL"} logThrottleMs=${s.eventLogThrottleMs}"
        lines += "events: total=${ev.totalEvents} accepted=${ev.acceptedEvents} filtered=${ev.filteredEvents} " +
            "lastType=${ev.lastEventType?.let { "0x" + it.toString(16) }} lastPkg=${ev.lastEventPackage} " +
            "lastCls=${ev.lastEventClassName} lastAt=${ev.lastEventAtElapsedMs} suppressedLogs=${ev.suppressedEventLogs}"
        lines += "lastDisconnect: ${s.lastDisconnect?.let { "${it.code} @${it.atElapsedMs} ${it.message}" } ?: "none"}"
        lines += "lastError: ${s.lastError?.let { "${it.code} @${it.atElapsedMs} ${it.message}" } ?: "none"}"
        lines += "screenshot: lastSuccessAt=${s.lastScreenshotAtElapsedMs} " +
            "lastError=${s.lastScreenshotError?.let { "${it.code}: ${it.message}" } ?: "none"}"
        return lines.joinToString("\n")
    }

    private fun writeSnapshot(s: AccessibilityServiceSnapshot) {
        val cfg = s.config
        val ev = s.eventStats
        fun errorJson(e: com.scriptlite.a11y.AccessibilityError?): Any =
            e?.let {
                JSONObject()
                    .put("code", it.code.name)
                    .put("message", it.message)
                    .put("atElapsedMs", it.atElapsedMs)
            } ?: JSONObject.NULL

        val nullValidation = AccessibilityServiceConfigValidator.validate(null)
        val emptyValidation = AccessibilityServiceConfigValidator.validate(AccessibilityServiceInfo())

        val json = JSONObject()
            .put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
            .put("status", s.status.name)
            .put("connected", s.connected)
            .put("connectionCount", s.connectionCount)
            .put("connectedAtElapsedMs", s.connectedAtElapsedMs ?: JSONObject.NULL)
            .put("disconnectedAtElapsedMs", s.disconnectedAtElapsedMs ?: JSONObject.NULL)
            .put("config", cfg?.let {
                JSONObject()
                    .put("eventTypes", "0x${it.eventTypes.toString(16)}")
                    .put("capabilities", "0x${it.capabilities.toString(16)}")
                    .put("canRetrieveWindowContent", it.canRetrieveWindowContent)
                    .put("canPerformGestures", it.canPerformGestures)
                    .put("canTakeScreenshot", it.canTakeScreenshot)
                    .put("notificationTimeoutMs", it.notificationTimeoutMs)
            } ?: JSONObject.NULL)
            .put("configWarnings", JSONArray(s.configWarnings))
            .put("policy", JSONObject()
                .put("packageAllowlist", s.policyPackageAllowlist?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
                .put("logThrottleMs", s.eventLogThrottleMs))
            .put("events", JSONObject()
                .put("total", ev.totalEvents)
                .put("accepted", ev.acceptedEvents)
                .put("filtered", ev.filteredEvents)
                .put("lastEventType", ev.lastEventType?.let { "0x${it.toString(16)}" } ?: JSONObject.NULL)
                .put("lastEventPackage", ev.lastEventPackage ?: JSONObject.NULL)
                .put("lastEventClassName", ev.lastEventClassName ?: JSONObject.NULL)
                .put("lastEventAtElapsedMs", ev.lastEventAtElapsedMs ?: JSONObject.NULL)
                .put("suppressedEventLogs", ev.suppressedEventLogs))
            .put("lastDisconnect", errorJson(s.lastDisconnect))
            .put("lastError", errorJson(s.lastError))
            .put("screenshot", JSONObject()
                .put("lastSuccessAtElapsedMs", s.lastScreenshotAtElapsedMs ?: JSONObject.NULL)
                .put("lastError", errorJson(s.lastScreenshotError)))
            .put("actions", JSONArray(actions.toList()))
            .put("recentLogs", JSONArray(AccessibilityLog.recentEntries().map {
                JSONObject()
                    .put("atElapsedMs", it.atElapsedMs)
                    .put("level", it.level)
                    .put("message", it.message)
            }))
            .put("syntheticConfigValidation", JSONObject()
                .put("nullInfoValid", nullValidation.valid)
                .put("nullInfoWarnings", JSONArray(nullValidation.warnings))
                .put("emptyInfoValid", emptyValidation.valid)
                .put("emptyInfoWarnings", JSONArray(emptyValidation.warnings)))

        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "t10-demo-state.json")
        file.writeText(json.toString(2) + "\n")
        Log.i(TAG, "state snapshot written: ${file.absolutePath}")
    }

    private fun button(label: String, onClick: () -> Unit): View {
        return TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(12), dp(8), dp(12))
            setBackgroundColor(Color.rgb(47, 111, 237))
            isClickable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6); bottomMargin = dp(6) }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
