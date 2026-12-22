package com.scriptlite.spike.t20

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.scriptlite.a11y.AccessibilityConfigException
import com.scriptlite.a11y.AccessibilityErrorCode
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.AccessibilityNotConnectedException
import com.scriptlite.a11y.AccessibilityScreenshot
import com.scriptlite.a11y.AccessibilityServiceSnapshot
import com.scriptlite.a11y.ScriptAccessibilityService
import com.scriptlite.a11y.ScreenshotFailedException
import com.scriptlite.a11y.ScreenshotOutcome
import com.scriptlite.a11y.ScreenshotProvider
import com.scriptlite.a11y.ScreenshotTimeoutException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * T20 真机验收 demo：展示正式异步截图接口 ScreenshotProvider 的成功/失败结果、回调线程、
 * 状态快照与日志，并把状态写入外部私有目录 `t20-demo-state.json` 供 adb 拉取取证。
 *
 * 通过 intent extra `t20_action`（launchMode=singleTask）触发动作，避免依赖屏幕坐标：
 * refresh / capture / sync_capture / capture_burst / capture_timeout / capture_long / capture_fail /
 * security_on / security_off / clear_actions / scroll_top / scroll_bottom。
 *
 * 四个无障碍服务（Normal / Invalid / Timeout / Failure）用于在真机上分别验证真实截图、
 * 配置无效、系统回调超时、系统拒绝与连续失败；同一时间只应开启一个。
 */
class T20Activity : Activity() {
    companion object {
        private const val TAG = "T20Demo"
        const val ACTION_EXTRA = "t20_action"

        private const val MAX_ACTIONS = 60
        private const val MAX_OUTCOMES = 30

        private data class OutcomeRecord(
            val tag: String,
            val api: String,
            val success: Boolean,
            val code: String?,
            val message: String?,
            val platformErrorCode: Int?,
            val width: Int?,
            val height: Int?,
            val elapsedMs: Long,
            val callbackOnMain: Boolean,
            val capturedAtElapsedMs: Long?,
        )

        // 进程级状态：Activity 暂停/重建时动作、结果与日志不丢失。
        private val actions = ArrayDeque<String>()
        private val outcomes = ArrayDeque<OutcomeRecord>()

        @Volatile
        private var current: T20Activity? = null

        private fun timestamp(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

        private fun addAction(message: String) {
            actions.addLast("[${timestamp()}] $message")
            while (actions.size > MAX_ACTIONS) actions.removeFirst()
            AccessibilityLog.i("demo: $message")
            Log.i(TAG, message)
        }

        private fun recordSuccess(
            tag: String,
            api: String,
            startedAtElapsedMs: Long,
            width: Int,
            height: Int,
            capturedAtElapsedMs: Long,
            callbackOnMain: Boolean,
        ) {
            val elapsed = SystemClock.elapsedRealtime() - startedAtElapsedMs
            outcomes.addLast(
                OutcomeRecord(
                    tag = tag,
                    api = api,
                    success = true,
                    code = null,
                    message = null,
                    platformErrorCode = null,
                    width = width,
                    height = height,
                    elapsedMs = elapsed,
                    callbackOnMain = callbackOnMain,
                    capturedAtElapsedMs = capturedAtElapsedMs,
                ),
            )
            while (outcomes.size > MAX_OUTCOMES) outcomes.removeFirst()
            addAction(
                "$tag success: ${width}x${height} elapsed=${elapsed}ms " +
                    "callbackOnMain=$callbackOnMain capturedAt=$capturedAtElapsedMs",
            )
            current?.renderStatus()
        }

        private fun recordFailure(
            tag: String,
            api: String,
            startedAtElapsedMs: Long,
            code: String,
            message: String?,
            platformErrorCode: Int?,
            callbackOnMain: Boolean,
        ) {
            val elapsed = SystemClock.elapsedRealtime() - startedAtElapsedMs
            outcomes.addLast(
                OutcomeRecord(
                    tag = tag,
                    api = api,
                    success = false,
                    code = code,
                    message = message,
                    platformErrorCode = platformErrorCode,
                    width = null,
                    height = null,
                    elapsedMs = elapsed,
                    callbackOnMain = callbackOnMain,
                    capturedAtElapsedMs = null,
                ),
            )
            while (outcomes.size > MAX_OUTCOMES) outcomes.removeFirst()
            addAction(
                "$tag failed: code=$code platformErrorCode=${platformErrorCode ?: "-"} " +
                    "elapsed=${elapsed}ms callbackOnMain=$callbackOnMain message=$message",
            )
            current?.renderStatus()
        }

        private fun recordOutcome(tag: String, startedAtElapsedMs: Long, outcome: ScreenshotOutcome) {
            val onMain = Looper.myLooper() == Looper.getMainLooper()
            when (outcome) {
                is ScreenshotOutcome.Success -> {
                    val bitmap = outcome.bitmap
                    val width = bitmap.width
                    val height = bitmap.height
                    bitmap.recycle()
                    recordSuccess(
                        tag = tag,
                        api = "async",
                        startedAtElapsedMs = startedAtElapsedMs,
                        width = width,
                        height = height,
                        capturedAtElapsedMs = outcome.capturedAtElapsedMs,
                        callbackOnMain = onMain,
                    )
                }
                is ScreenshotOutcome.Failure -> {
                    recordFailure(
                        tag = tag,
                        api = "async",
                        startedAtElapsedMs = startedAtElapsedMs,
                        code = outcome.error.code.name,
                        message = outcome.error.message,
                        platformErrorCode = outcome.platformErrorCode,
                        callbackOnMain = onMain,
                    )
                }
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var scrollView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var actionView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 251))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "T20 截图封装验收"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(24, 32, 48))
        })

        root.addView(button("刷新状态") { renderStatus() })
        root.addView(button("异步截图（正式接口）") { startCapture("capture", ScreenshotProvider.DEFAULT_TIMEOUT_MS) })
        root.addView(button("同步截图（后台线程兼容）") { startSyncCapture() })
        root.addView(button("连续两次异步截图（节流队列）") { startBurst() })
        root.addView(button("超时截图（700ms）") { startCapture("capture_timeout", 700L) })
        root.addView(button("长等待截图（60s，用于断连中）") { startCapture("capture_long", 60_000L) })
        root.addView(button("系统失败模式：onFailure(6)") {
            T20FailureService.simulateSecurityException = false
            addAction("failure mode: onFailure(errorCode=${T20FailureService.simulatedErrorCode})")
            renderStatus()
        })
        root.addView(button("系统失败模式：SecurityException") {
            T20FailureService.simulateSecurityException = true
            addAction("failure mode: SecurityException")
            renderStatus()
        })
        root.addView(button("清理动作记录") {
            actions.clear()
            outcomes.clear()
            renderStatus()
        })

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
        current = this
        renderStatus()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        if (current === this) current = null
        super.onDestroy()
    }

    /** 处理 adb 验收脚本传入的 `t20_action`；返回 true 表示已识别并执行。 */
    private fun handleAction(intent: Intent?): Boolean {
        val action = intent?.getStringExtra(ACTION_EXTRA) ?: return false
        when (action) {
            "refresh" -> renderStatus()
            "capture" -> startCapture("capture", ScreenshotProvider.DEFAULT_TIMEOUT_MS)
            "capture_timeout" -> startCapture("capture_timeout", 700L)
            "capture_long" -> startCapture("capture_long", 60_000L)
            "capture_fail" -> startCapture("capture_fail", 1_500L)
            "capture_burst" -> startBurst()
            "sync_capture" -> startSyncCapture()
            "security_on" -> {
                T20FailureService.simulateSecurityException = true
                addAction("failure mode: SecurityException")
                renderStatus()
            }
            "security_off" -> {
                T20FailureService.simulateSecurityException = false
                addAction("failure mode: onFailure(errorCode=${T20FailureService.simulatedErrorCode})")
                renderStatus()
            }
            "clear_actions" -> {
                actions.clear()
                outcomes.clear()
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

    private fun startCapture(tag: String, timeoutMs: Long) {
        addAction("$tag requested: api=async timeoutMs=$timeoutMs")
        val startedAt = SystemClock.elapsedRealtime()
        ScreenshotProvider.capture(timeoutMs) { outcome ->
            recordOutcome(tag, startedAt, outcome)
        }
        renderStatus()
    }

    private fun startBurst() {
        addAction("capture_burst requested: two async captures immediately (timeoutMs=3000)")
        val startedAt = SystemClock.elapsedRealtime()
        ScreenshotProvider.capture(3_000L) { outcome ->
            recordOutcome("burst_1", startedAt, outcome)
        }
        ScreenshotProvider.capture(3_000L) { outcome ->
            recordOutcome("burst_2", startedAt, outcome)
        }
        renderStatus()
    }

    private fun startSyncCapture() {
        addAction("sync_capture requested: api=sync worker thread timeoutMs=2000")
        renderStatus()
        Thread {
            val startedAt = SystemClock.elapsedRealtime()
            val outcome = runCatching { AccessibilityScreenshot.capture(timeoutMs = 2_000L) }
            mainHandler.post {
                outcome.fold(
                    onSuccess = { bitmap ->
                        val width = bitmap.width
                        val height = bitmap.height
                        bitmap.recycle()
                        recordSuccess(
                            tag = "sync_capture",
                            api = "sync",
                            startedAtElapsedMs = startedAt,
                            width = width,
                            height = height,
                            capturedAtElapsedMs = SystemClock.elapsedRealtime(),
                            callbackOnMain = Looper.myLooper() == Looper.getMainLooper(),
                        )
                    },
                    onFailure = { t ->
                        val code: AccessibilityErrorCode
                        val platformErrorCode: Int?
                        when (t) {
                            is AccessibilityNotConnectedException -> {
                                code = AccessibilityErrorCode.NOT_CONNECTED
                                platformErrorCode = null
                            }
                            is AccessibilityConfigException -> {
                                code = AccessibilityErrorCode.SCREENSHOT_CONFIG_INVALID
                                platformErrorCode = null
                            }
                            is ScreenshotTimeoutException -> {
                                code = AccessibilityErrorCode.SCREENSHOT_TIMEOUT
                                platformErrorCode = null
                            }
                            is ScreenshotFailedException -> {
                                code = AccessibilityErrorCode.SCREENSHOT_FAILED
                                platformErrorCode = t.errorCode
                            }
                            else -> {
                                code = AccessibilityErrorCode.SCREENSHOT_FAILED
                                platformErrorCode = null
                            }
                        }
                        recordFailure(
                            tag = "sync_capture",
                            api = "sync",
                            startedAtElapsedMs = startedAt,
                            code = code.name,
                            message = "${t::class.java.simpleName}: ${t.message}",
                            platformErrorCode = platformErrorCode,
                            callbackOnMain = Looper.myLooper() == Looper.getMainLooper(),
                        )
                    },
                )
            }
        }.start()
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
        val lines = mutableListOf<String>()
        lines += "connected=${s.connected} status=${s.status} connectionCount=${s.connectionCount}"
        lines += if (cfg == null) {
            "config=null warnings=${s.configWarnings}"
        } else {
            "config: eventTypes=0x${cfg.eventTypes.toString(16)} caps=0x${cfg.capabilities.toString(16)} " +
                "canScreenshot=${cfg.canTakeScreenshot} timeoutMs=${cfg.notificationTimeoutMs} " +
                "warnings=${s.configWarnings}"
        }
        lines += "lastDisconnect: ${s.lastDisconnect?.let { "${it.code} @${it.atElapsedMs} ${it.message}" } ?: "none"}"
        lines += "lastError: ${s.lastError?.let { "${it.code} @${it.atElapsedMs} ${it.message}" } ?: "none"}"
        lines += "screenshot: lastSuccessAt=${s.lastScreenshotAtElapsedMs} " +
            "lastError=${s.lastScreenshotError?.let { "${it.code}: ${it.message}" } ?: "none"}"
        lines += "screenshotStats: success=${s.screenshotSuccessCount} failure=${s.screenshotFailureCount} " +
            "consecutiveFailures=${s.screenshotConsecutiveFailures} " +
            "circuitOpenUntil=${s.screenshotCircuitOpenUntilElapsedMs ?: "none"}"
        lines += "faultInjection: timeoutServiceCalls=${T20TimeoutService.invocationCount.get()} " +
            "failureServiceCalls=${T20FailureService.invocationCount.get()} " +
            "securityMode=${T20FailureService.simulateSecurityException} " +
            "simulatedErrorCode=${T20FailureService.simulatedErrorCode}"
        return lines.joinToString("\n")
    }

    private fun writeSnapshot(s: AccessibilityServiceSnapshot) {
        val cfg = s.config
        fun errorJson(e: com.scriptlite.a11y.AccessibilityError?): Any =
            e?.let {
                JSONObject()
                    .put("code", it.code.name)
                    .put("message", it.message)
                    .put("atElapsedMs", it.atElapsedMs)
            } ?: JSONObject.NULL

        fun outcomeJson(o: OutcomeRecord): JSONObject = JSONObject()
            .put("tag", o.tag)
            .put("api", o.api)
            .put("success", o.success)
            .put("code", o.code ?: JSONObject.NULL)
            .put("message", o.message ?: JSONObject.NULL)
            .put("platformErrorCode", o.platformErrorCode ?: JSONObject.NULL)
            .put("width", o.width ?: JSONObject.NULL)
            .put("height", o.height ?: JSONObject.NULL)
            .put("elapsedMs", o.elapsedMs)
            .put("callbackOnMain", o.callbackOnMain)
            .put("capturedAtElapsedMs", o.capturedAtElapsedMs ?: JSONObject.NULL)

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
            .put("lastDisconnect", errorJson(s.lastDisconnect))
            .put("lastError", errorJson(s.lastError))
            .put("screenshot", JSONObject()
                .put("lastSuccessAtElapsedMs", s.lastScreenshotAtElapsedMs ?: JSONObject.NULL)
                .put("lastError", errorJson(s.lastScreenshotError))
                .put("successCount", s.screenshotSuccessCount)
                .put("failureCount", s.screenshotFailureCount)
                .put("consecutiveFailures", s.screenshotConsecutiveFailures)
                .put("circuitOpenUntilElapsedMs", s.screenshotCircuitOpenUntilElapsedMs ?: JSONObject.NULL))
            .put("faultInjection", JSONObject()
                .put("timeoutServiceCalls", T20TimeoutService.invocationCount.get())
                .put("failureServiceCalls", T20FailureService.invocationCount.get())
                .put("simulateSecurityException", T20FailureService.simulateSecurityException)
                .put("simulatedErrorCode", T20FailureService.simulatedErrorCode))
            .put("lastOutcome", outcomes.lastOrNull()?.let { outcomeJson(it) } ?: JSONObject.NULL)
            .put("outcomes", JSONArray(outcomes.map { outcomeJson(it) }))
            .put("actions", JSONArray(actions.toList()))
            .put("recentLogs", JSONArray(AccessibilityLog.recentEntries().map {
                JSONObject()
                    .put("atElapsedMs", it.atElapsedMs)
                    .put("level", it.level)
                    .put("message", it.message)
            }))

        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "t20-demo-state.json")
        val tmp = File(dir, "t20-demo-state.json.tmp")
        val payload = json.toString(2) + "\n"
        try {
            tmp.writeText(payload)
            Files.move(
                tmp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            file.writeText(payload)
            Log.w(TAG, "atomic snapshot replace failed, wrote directly", t)
        }
    }

    private fun button(label: String, onClick: () -> Unit): View {
        return TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(10), dp(8), dp(10))
            setBackgroundColor(Color.rgb(47, 111, 237))
            isClickable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4); bottomMargin = dp(4) }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
