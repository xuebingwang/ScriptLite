package com.scriptlite.spike.t11

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.AccessibilityRecoveryState
import com.scriptlite.a11y.AccessibilityServiceSnapshot
import com.scriptlite.a11y.AccessibilityStatusEvent
import com.scriptlite.a11y.AccessibilityStatusMonitor
import com.scriptlite.a11y.ScreenshotOutcome
import com.scriptlite.a11y.ScreenshotProvider
import com.scriptlite.a11y.ScriptAccessibilityService
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Spike A（T11 状态检测与开启引导 + T14 断连/重连恢复）最小真机验收 demo。
 *
 * - 展示 [AccessibilityStatusMonitor.guide] 状态/文案/按钮与 [AccessibilityStatusMonitor.recoveryState] 断连提示；
 * - 订阅状态广播（连接/配置无效/断开/重连），记录事件；
 * - 跳转系统无障碍设置页（T11 引导）；
 * - 用 T20 [ScreenshotProvider] 验证断连后失败（NOT_CONNECTED）与重连后恢复截图；
 * - 导出 `t11-demo-state.json` 供 adb 拉取断言。
 */
class T11Activity : Activity() {
    companion object {
        private const val TAG = "T11Demo"
        const val ACTION_EXTRA = "t11_action"
        private const val MAX_ACTIONS = 120
        private const val MAX_EVENTS = 80

        private val actions = ArrayDeque<String>()
        private val events = ArrayDeque<JSONObject>()
        private var screenshotSeq = 0L
        private var lastScreenshot: JSONObject? = null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainThreadId = Looper.getMainLooper().thread.id
    private val screenshotStart = AtomicLong(0L)

    private lateinit var scrollView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var guideView: TextView
    private lateinit var recoveryView: TextView
    private lateinit var eventsView: TextView
    private lateinit var actionView: TextView

    private val listener: (AccessibilityStatusEvent) -> Unit = { event ->
        recordEvent(event)
        mainHandler.post { render() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        AccessibilityStatusMonitor.addListener(listener)
        handleAction(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!handleAction(intent)) render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onDestroy() {
        AccessibilityStatusMonitor.removeListener(listener)
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 251))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "T11/T14 状态检测、开启引导与断连恢复（Spike A）"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(24, 32, 48))
        })
        root.addView(button("刷新状态") { render() })
        root.addView(button("打开系统无障碍设置（引导跳转）") { openSettings() })
        root.addView(button("测试截图（验证恢复后可用）") { testScreenshot() })

        guideView = sectionView()
        recoveryView = sectionView()
        statusView = sectionView()
        actionView = sectionView()
        eventsView = sectionView()
        root.addView(guideView)
        root.addView(recoveryView)
        root.addView(statusView)
        root.addView(actionView)
        root.addView(eventsView)

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scrollView)
    }

    private fun sectionView(): TextView = TextView(this).apply {
        textSize = 12f
        setTextColor(Color.rgb(24, 32, 48))
        typeface = Typeface.MONOSPACE
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun handleAction(intent: Intent?): Boolean {
        val action = intent?.getStringExtra(ACTION_EXTRA) ?: return false
        when (action) {
            "refresh" -> render()
            "open_settings" -> openSettings()
            "screenshot" -> testScreenshot()
            "scroll_top" -> {
                scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
                render()
            }
            "scroll_bottom" -> {
                scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
                render()
            }
            else -> {
                addAction("unknown action ignored: $action")
                render()
            }
        }
        return true
    }

    private fun openSettings() {
        val ok = AccessibilityStatusMonitor.openAccessibilitySettings(this)
        addAction("open_accessibility_settings -> $ok")
        render()
    }

    private fun testScreenshot() {
        val seq = ++screenshotSeq
        val started = SystemClock.elapsedRealtime()
        screenshotStart.set(started)
        addAction("screenshot#$seq start")
        render()
        ScreenshotProvider.capture(timeoutMs = 3_000L) { outcome ->
            val onMain = Looper.myLooper()?.thread?.id == mainThreadId
            val elapsed = (SystemClock.elapsedRealtime() - started).toDouble()
            val json = JSONObject()
                .put("seq", seq)
                .put("callbackOnMain", onMain)
                .put("elapsedMs", round2(elapsed))
            when (outcome) {
                is ScreenshotOutcome.Success -> {
                    val w = outcome.bitmap.width
                    val h = outcome.bitmap.height
                    runCatching { outcome.bitmap.recycle() }
                    json.put("success", true)
                        .put("width", w)
                        .put("height", h)
                    addAction("screenshot#$seq success ${w}x${h} ${round2(elapsed)}ms")
                }
                is ScreenshotOutcome.Failure -> {
                    json.put("success", false)
                        .put("errorCode", outcome.error.code.name)
                        .put("errorMessage", outcome.error.message)
                        .put("platformErrorCode", outcome.platformErrorCode ?: JSONObject.NULL)
                    addAction("screenshot#$seq failed ${outcome.error.code} ${outcome.error.message}")
                }
            }
            lastScreenshot = json
            render()
        }
    }

    private fun recordEvent(event: AccessibilityStatusEvent) {
        val recovery = event.recovery
        val json = JSONObject()
            .put("change", event.change.name)
            .put("atElapsedMs", event.atElapsedMs)
            .put("status", event.snapshot.status.name)
            .put("connected", event.snapshot.connected)
            .put("connectionCount", event.snapshot.connectionCount)
            .put("lastDisconnectCode", event.snapshot.lastDisconnect?.code?.name ?: JSONObject.NULL)
            .put("disconnectCount", recovery.disconnectCount)
            .put("reconnectCount", recovery.reconnectCount)
            .put("recovered", recovery.recovered)
            .put("showDisconnectPrompt", recovery.showDisconnectPrompt)
            .put("prompt", recovery.prompt ?: JSONObject.NULL)
        synchronized(events) {
            events.addLast(json)
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
        addAction("state_event ${event.change} status=${event.snapshot.status} conn=${event.snapshot.connectionCount}")
    }

    private fun addAction(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(actions) {
            actions.addLast("[${time}] $message")
            while (actions.size > MAX_ACTIONS) actions.removeFirst()
        }
        AccessibilityLog.i("demo: $message")
        Log.i(TAG, message)
    }

    private fun render() {
        if (!::statusView.isInitialized) return
        val snap = ScriptAccessibilityService.snapshot()
        val guide = AccessibilityStatusMonitor.guide(this)
        val recovery = AccessibilityStatusMonitor.recoveryState()
        val enabledInSettings = AccessibilityStatusMonitor.isEnabledInSettings(this)

        guideView.text = "引导状态：${guide.state}\n${guide.title}\n${guide.message}\n按钮：${guide.actionLabel}（needsSettings=${guide.needsSettings}）\n系统设置已启用：$enabledInSettings"
        recoveryView.text = formatRecovery(recovery)
        statusView.text = formatStatus(snap)
        actionView.text = "动作记录：\n" + synchronized(actions) { actions.joinToString("\n").ifEmpty { "（无）" } }
        eventsView.text = "状态广播事件（${synchronized(events) { events.size }}）：\n" + synchronized(events) {
            events.joinToString("\n") { e ->
                "${e.optString("change")} status=${e.optString("status")} conn=${e.optInt("connectionCount")} " +
                    "disconnect=${e.opt("lastDisconnectCode")} recovered=${e.optBoolean("recovered")} " +
                    "prompt=${e.optBoolean("showDisconnectPrompt")}"
            }.ifEmpty { "（无）" }
        }
        runCatching { writeState(snap, guide.state.name, guide.title, guide.message, guide.actionLabel, guide.needsSettings, enabledInSettings, recovery) }
            .onFailure { Log.e(TAG, "write state failed", it) }
    }

    private fun formatRecovery(r: AccessibilityRecoveryState): String {
        val dis = r.lastDisconnect?.let { "${it.code} @${it.atElapsedMs} ${it.message}" } ?: "none"
        return "恢复状态：disconnectCount=${r.disconnectCount} reconnectCount=${r.reconnectCount} " +
            "recovered=${r.recovered} showPrompt=${r.showDisconnectPrompt}\n" +
            "lastDisconnect=$dis\nprompt=${r.prompt ?: "none"}"
    }

    private fun formatStatus(s: AccessibilityServiceSnapshot): String {
        val g = s.gesture
        return "服务状态：${s.status} connected=${s.connected} connectionCount=${s.connectionCount}\n" +
            "lastDisconnect=${s.lastDisconnect?.let { "${it.code} @${it.atElapsedMs}" } ?: "none"} " +
            "lastError=${s.lastError?.let { "${it.code}: ${it.message}" } ?: "none"}\n" +
            "screenshotSuccess=${s.screenshotSuccessCount} screenshotFailure=${s.screenshotFailureCount} " +
            "lastScreenshotError=${s.lastScreenshotError?.code ?: "none"}\n" +
            "gestureSuccess=${g.successCount} gestureFailure=${g.failureCount}"
    }

    private fun writeState(
        snap: AccessibilityServiceSnapshot,
        guideState: String,
        guideTitle: String,
        guideMessage: String,
        guideActionLabel: String,
        guideNeedsSettings: Boolean,
        enabledInSettings: Boolean,
        recovery: AccessibilityRecoveryState,
    ) {
        fun errorJson(e: com.scriptlite.a11y.AccessibilityError?): Any = e?.let {
            JSONObject()
                .put("code", it.code.name)
                .put("message", it.message)
                .put("atElapsedMs", it.atElapsedMs)
        } ?: JSONObject.NULL

        val settingsIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        val settingsResolvable = settingsIntent.resolveActivity(packageManager) != null

        val json = JSONObject()
            .put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
            .put("status", snap.status.name)
            .put("connected", snap.connected)
            .put("connectionCount", snap.connectionCount)
            .put("connectedAtElapsedMs", snap.connectedAtElapsedMs ?: JSONObject.NULL)
            .put("disconnectedAtElapsedMs", snap.disconnectedAtElapsedMs ?: JSONObject.NULL)
            .put("configWarnings", JSONArray(snap.configWarnings))
            .put("config", snap.config?.let {
                JSONObject()
                    .put("eventTypes", "0x${it.eventTypes.toString(16)}")
                    .put("capabilities", "0x${it.capabilities.toString(16)}")
                    .put("canRetrieveWindowContent", it.canRetrieveWindowContent)
                    .put("canPerformGestures", it.canPerformGestures)
                    .put("canTakeScreenshot", it.canTakeScreenshot)
                    .put("notificationTimeoutMs", it.notificationTimeoutMs)
            } ?: JSONObject.NULL)
            .put("lastDisconnect", errorJson(snap.lastDisconnect))
            .put("lastError", errorJson(snap.lastError))
            .put("guide", JSONObject()
                .put("state", guideState)
                .put("title", guideTitle)
                .put("message", guideMessage)
                .put("actionLabel", guideActionLabel)
                .put("needsSettings", guideNeedsSettings)
                .put("enabledInSettings", enabledInSettings)
                .put("settingsIntentResolvable", settingsResolvable))
            .put("recovery", JSONObject()
                .put("disconnectCount", recovery.disconnectCount)
                .put("reconnectCount", recovery.reconnectCount)
                .put("lastDisconnect", errorJson(recovery.lastDisconnect))
                .put("recovered", recovery.recovered)
                .put("showDisconnectPrompt", recovery.showDisconnectPrompt)
                .put("prompt", recovery.prompt ?: JSONObject.NULL))
            .put("events", JSONArray(synchronized(events) { events.toList() }))
            .put("actions", JSONArray(synchronized(actions) { actions.toList() }))
            .put("lastScreenshot", lastScreenshot ?: JSONObject.NULL)
            .put("gesture", JSONObject()
                .put("successCount", snap.gesture.successCount)
                .put("failureCount", snap.gesture.failureCount)
                .put("cancelCount", snap.gesture.cancelCount)
                .put("timeoutCount", snap.gesture.timeoutCount)
                .put("lastGestureSuccess", snap.gesture.lastGestureSuccess ?: JSONObject.NULL)
                .put("lastGestureError", errorJson(snap.gesture.lastGestureError)))
            .put("recentLogs", JSONArray(AccessibilityLog.recentEntries().map {
                JSONObject()
                    .put("atElapsedMs", it.atElapsedMs)
                    .put("level", it.level)
                    .put("message", it.message)
            }))

        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "t11-demo-state.json")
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

    private fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0
}
