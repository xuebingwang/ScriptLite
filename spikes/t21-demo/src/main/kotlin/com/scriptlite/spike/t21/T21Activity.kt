package com.scriptlite.spike.t21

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
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.AccessibilityServiceSnapshot
import com.scriptlite.a11y.ScriptAccessibilityService
import com.scriptlite.a11y.ScreenshotCache
import com.scriptlite.a11y.ScreenshotCacheResult
import com.scriptlite.a11y.ScreenshotCacheSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * T21 真机验收 demo：展示 ScreenshotCache 的命中/未命中/过期/显式失效/合并/容量淘汰/失败回退/
 * 断连失效与 T20 节流/熔断冷却衔接，并把状态写入外部私有目录 `t21-demo-state.json` 供 adb 拉取。
 *
 * intent extra `t21_action` 触发动作（launchMode=singleTask）：
 * refresh / cache_get / cache_force / cache_hit_flow / cache_ttl_flow / cache_burst_flow /
 * cache_force_twice_flow / cache_capacity_flow / cache_capacity_default / cache_invalidate /
 * cache_fallback_flow / cache_circuit_flow / fail_on / fail_off / clear_actions / scroll_top / scroll_bottom。
 */
class T21Activity : Activity() {
    companion object {
        private const val TAG = "T21Demo"
        const val ACTION_EXTRA = "t21_action"

        private const val MAX_ACTIONS = 80
        private const val MAX_OUTCOMES = 60

        private data class OutcomeRecord(
            val tag: String,
            val success: Boolean,
            val source: String?,
            val stale: Boolean,
            val code: String?,
            val message: String?,
            val platformErrorCode: Int?,
            val refreshErrorCode: String?,
            val refreshErrorMessage: String?,
            val refreshPlatformErrorCode: Int?,
            val width: Int?,
            val height: Int?,
            val elapsedMs: Long,
            val callbackOnMain: Boolean,
            val capturedAtElapsedMs: Long?,
            val generation: Long?,
            val ageMs: Long?,
        )

        // 进程级状态：Activity 暂停/重建时动作、结果与日志不丢失。
        private val actions = ArrayDeque<String>()
        private val outcomes = ArrayDeque<OutcomeRecord>()

        @Volatile
        private var current: T21Activity? = null

        private fun timestamp(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

        private fun addAction(message: String) {
            actions.addLast("[${timestamp()}] $message")
            while (actions.size > MAX_ACTIONS) actions.removeFirst()
            AccessibilityLog.i("demo: $message")
            Log.i(TAG, message)
        }

        private fun recordCacheOutcome(tag: String, startedAtElapsedMs: Long, result: ScreenshotCacheResult) {
            val onMain = Looper.myLooper() == Looper.getMainLooper()
            val elapsed = SystemClock.elapsedRealtime() - startedAtElapsedMs
            val record = when (result) {
                is ScreenshotCacheResult.Frame -> {
                    val f = result.frame
                    OutcomeRecord(
                        tag = tag,
                        success = true,
                        source = f.source.name,
                        stale = f.stale,
                        code = null,
                        message = null,
                        platformErrorCode = null,
                        refreshErrorCode = f.refreshError?.code?.name,
                        refreshErrorMessage = f.refreshError?.message,
                        refreshPlatformErrorCode = f.refreshPlatformErrorCode,
                        width = f.width,
                        height = f.height,
                        elapsedMs = elapsed,
                        callbackOnMain = onMain,
                        capturedAtElapsedMs = f.capturedAtElapsedMs,
                        generation = f.generation,
                        ageMs = f.ageMsAtDelivery,
                    )
                }
                is ScreenshotCacheResult.Failure -> {
                    OutcomeRecord(
                        tag = tag,
                        success = false,
                        source = null,
                        stale = false,
                        code = result.error.code.name,
                        message = result.error.message,
                        platformErrorCode = result.platformErrorCode,
                        refreshErrorCode = null,
                        refreshErrorMessage = null,
                        refreshPlatformErrorCode = null,
                        width = null,
                        height = null,
                        elapsedMs = elapsed,
                        callbackOnMain = onMain,
                        capturedAtElapsedMs = null,
                        generation = null,
                        ageMs = null,
                    )
                }
            }
            outcomes.addLast(record)
            while (outcomes.size > MAX_OUTCOMES) outcomes.removeFirst()
            val line = if (record.success) {
                "$tag frame: source=${record.source} stale=${record.stale} generation=${record.generation} " +
                    "size=${record.width}x${record.height} ageMs=${record.ageMs} elapsed=${elapsed}ms " +
                    "callbackOnMain=$onMain capturedAt=${record.capturedAtElapsedMs}" +
                    (record.refreshErrorCode?.let { " refreshError=$it/${record.refreshPlatformErrorCode ?: "-"}" } ?: "")
            } else {
                "$tag failed: code=${record.code} platformErrorCode=${record.platformErrorCode ?: "-"} " +
                    "elapsed=${elapsed}ms callbackOnMain=$onMain message=${record.message}"
            }
            addAction(line)
            current?.renderStatus()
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
            text = "T21 截图缓存与频率验收"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(24, 32, 48))
        })

        root.addView(button("刷新状态") { renderStatus() })
        root.addView(button("获取截图（TTL 命中优先）") { startGet("get") })
        root.addView(button("强制刷新") { startGet("force", forceRefresh = true) })
        root.addView(button("命中流程（刷新后立即再取）") { startHitFlow() })
        root.addView(button("TTL 过期流程（等待 520ms 再取）") { startTtlFlow() })
        root.addView(button("并发强制刷新 x3（合并）") { startBurstFlow() })
        root.addView(button("连续两次强制刷新（节流排队）") { startForceTwiceFlow() })
        root.addView(button("容量=2 三次强制刷新（淘汰）") { startCapacityFlow() })
        root.addView(button("恢复容量=1") { restoreDefaultCapacity() })
        root.addView(button("显式失效（manual）") { invalidateManual() })
        root.addView(button("失败回退流程（有旧帧 + onFailure(6)）") { startFallbackFlow() })
        root.addView(button("熔断拒绝流程（无旧帧，3 次失败 + 冷却拒绝）") { startCircuitFlow() })
        root.addView(button("失败模式：onFailure(6)") { setFailMode(true) })
        root.addView(button("失败模式：关闭") { setFailMode(false) })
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

    /** 处理 adb 验收脚本传入的 `t21_action`；返回 true 表示已识别。 */
    private fun handleAction(intent: Intent?): Boolean {
        val action = intent?.getStringExtra(ACTION_EXTRA) ?: return false
        when (action) {
            "refresh" -> renderStatus()
            "cache_get" -> startGet("get")
            "cache_force" -> startGet("force", forceRefresh = true)
            "cache_hit_flow" -> startHitFlow()
            "cache_ttl_flow" -> startTtlFlow()
            "cache_burst_flow" -> startBurstFlow()
            "cache_force_twice_flow" -> startForceTwiceFlow()
            "cache_capacity_flow" -> startCapacityFlow()
            "cache_capacity_default" -> restoreDefaultCapacity()
            "cache_invalidate" -> invalidateManual()
            "cache_fallback_flow" -> startFallbackFlow()
            "cache_circuit_flow" -> startCircuitFlow()
            "fail_on" -> setFailMode(true)
            "fail_off" -> setFailMode(false)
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

    private fun startGet(tag: String, forceRefresh: Boolean = false) {
        addAction("$tag requested: api=cache forceRefresh=$forceRefresh timeoutMs=${ScreenshotCache.DEFAULT_TIMEOUT_MS}")
        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = forceRefresh, timeoutMs = ScreenshotCache.DEFAULT_TIMEOUT_MS) { result ->
            recordCacheOutcome(tag, started, result)
        }
        renderStatus()
    }

    private fun startHitFlow() {
        addAction("cache_hit_flow requested: invalidate → get → immediate get")
        ScreenshotCache.invalidate("hit_flow_start")
        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = false, timeoutMs = 3000L) { first ->
            recordCacheOutcome("flow_refresh", started, first)
            val started2 = SystemClock.elapsedRealtime()
            ScreenshotCache.get(forceRefresh = false, timeoutMs = 3000L) { second ->
                recordCacheOutcome("flow_hit", started2, second)
            }
        }
        renderStatus()
    }

    private fun startTtlFlow() {
        addAction("cache_ttl_flow requested: invalidate → get → wait ttl+120ms → get")
        ScreenshotCache.invalidate("ttl_flow_start")
        val ttl = ScreenshotCache.ttlMs
        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = false, timeoutMs = 3000L) { first ->
            recordCacheOutcome("ttl_1", started, first)
            mainHandler.postDelayed({
                val started2 = SystemClock.elapsedRealtime()
                ScreenshotCache.get(forceRefresh = false, timeoutMs = 3000L) { second ->
                    recordCacheOutcome("ttl_2", started2, second)
                }
            }, ttl + 120L)
        }
        renderStatus()
    }

    private fun startBurstFlow() {
        addAction("cache_burst_flow requested: invalidate → 3 concurrent forceRefresh")
        ScreenshotCache.invalidate("burst_flow_start")
        val started = SystemClock.elapsedRealtime()
        for (i in 1..3) {
            val tag = "burst_$i"
            ScreenshotCache.get(forceRefresh = true, timeoutMs = 3000L) { result ->
                recordCacheOutcome(tag, started, result)
            }
        }
        renderStatus()
    }

    private fun startForceTwiceFlow() {
        addAction("cache_force_twice_flow requested: invalidate → forceRefresh → immediate forceRefresh")
        ScreenshotCache.invalidate("seq_flow_start")
        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = true, timeoutMs = 3000L) { first ->
            recordCacheOutcome("seq_1", started, first)
            val started2 = SystemClock.elapsedRealtime()
            ScreenshotCache.get(forceRefresh = true, timeoutMs = 3000L) { second ->
                recordCacheOutcome("seq_2", started2, second)
            }
        }
        renderStatus()
    }

    private fun startCapacityFlow() {
        addAction("cache_capacity_flow requested: configure(capacity=2) → invalidate → 3 sequential forceRefresh")
        ScreenshotCache.configure(ttlMs = ScreenshotCache.DEFAULT_TTL_MS, capacity = 2)
        ScreenshotCache.invalidate("capacity_flow_start")
        runSequentialForce(1, 3, "cap")
        renderStatus()
    }

    private fun runSequentialForce(index: Int, total: Int, tagPrefix: String) {
        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = true, timeoutMs = 3000L) { result ->
            recordCacheOutcome("${tagPrefix}_$index", started, result)
            if (index < total) runSequentialForce(index + 1, total, tagPrefix)
        }
    }

    private fun restoreDefaultCapacity() {
        addAction("cache_capacity_default requested: configure(capacity=1)")
        ScreenshotCache.configure(ttlMs = ScreenshotCache.DEFAULT_TTL_MS, capacity = ScreenshotCache.DEFAULT_CAPACITY)
        renderStatus()
    }

    private fun invalidateManual() {
        addAction("cache_invalidate requested: reason=manual")
        ScreenshotCache.invalidate("manual")
        renderStatus()
    }

    private fun setFailMode(enabled: Boolean) {
        T21Service.failMode = enabled
        addAction(
            if (enabled) {
                "failure mode: onFailure(errorCode=${T21Service.simulatedErrorCode})"
            } else {
                "failure mode: off"
            },
        )
        renderStatus()
    }

    private fun startFallbackFlow() {
        addAction("cache_fallback_flow requested: invalidate → get(base) → fail_on → force(fail) → fail_off → force(recover)")
        ScreenshotCache.invalidate("fallback_flow_start")
        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = false, timeoutMs = 3000L) { base ->
            recordCacheOutcome("fb_base", started, base)
            T21Service.failMode = true
            addAction("failure mode: onFailure(errorCode=${T21Service.simulatedErrorCode})")
            val started2 = SystemClock.elapsedRealtime()
            ScreenshotCache.get(forceRefresh = true, timeoutMs = 1500L) { failed ->
                recordCacheOutcome("fb_fail", started2, failed)
                T21Service.failMode = false
                addAction("failure mode: off")
                val started3 = SystemClock.elapsedRealtime()
                ScreenshotCache.get(forceRefresh = true, timeoutMs = 3000L) { recovered ->
                    recordCacheOutcome("fb_recover", started3, recovered)
                }
            }
        }
        renderStatus()
    }

    private fun startCircuitFlow() {
        addAction("cache_circuit_flow requested: invalidate → fail_on → 4 forceRefresh spaced 450ms")
        ScreenshotCache.invalidate("circuit_flow_start")
        T21Service.failMode = true
        addAction("failure mode: onFailure(errorCode=${T21Service.simulatedErrorCode})")
        runCircuitStep(1)
        renderStatus()
    }

    private fun runCircuitStep(index: Int) {
        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = true, timeoutMs = 1500L) { result ->
            recordCacheOutcome("circuit_$index", started, result)
            if (index < 4) {
                mainHandler.postDelayed({ runCircuitStep(index + 1) }, 450L)
            }
        }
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
        val c = s.screenshotCache
        val lines = mutableListOf<String>()
        lines += "connected=${s.connected} status=${s.status} connectionCount=${s.connectionCount}"
        lines += if (cfg == null) {
            "config=null warnings=${s.configWarnings}"
        } else {
            "config: eventTypes=0x${cfg.eventTypes.toString(16)} caps=0x${cfg.capabilities.toString(16)} " +
                "canScreenshot=${cfg.canTakeScreenshot} timeoutMs=${cfg.notificationTimeoutMs} warnings=${s.configWarnings}"
        }
        lines += "lastDisconnect: ${s.lastDisconnect?.let { "${it.code} @${it.atElapsedMs} ${it.message}" } ?: "none"}"
        lines += "lastError: ${s.lastError?.let { "${it.code} @${it.atElapsedMs} ${it.message}" } ?: "none"}"
        lines += "screenshotStats: success=${s.screenshotSuccessCount} failure=${s.screenshotFailureCount} " +
            "consecutiveFailures=${s.screenshotConsecutiveFailures} circuitOpenUntil=${s.screenshotCircuitOpenUntilElapsedMs ?: "none"} " +
            "lastError=${s.lastScreenshotError?.let { "${it.code}: ${it.message}" } ?: "none"}"
        lines += "cache: ttlMs=${c.ttlMs} capacity=${c.capacity} frames=${c.frameCount} hasFrame=${c.hasFrame} " +
            "fresh=${c.hasFreshFrame} generation=${c.generation} ageMs=${c.ageMs ?: "none"} " +
            "cachedAt=${c.cachedAtElapsedMs ?: "none"}"
        lines += "cacheStats: hit=${c.hitCount} miss=${c.missCount} expired=${c.expiredCount} " +
            "invalidate=${c.invalidateCount} refreshOk=${c.refreshSuccessCount} refreshFail=${c.refreshFailureCount} " +
            "coalesced=${c.coalescedCount} staleFallback=${c.staleFallbackCount} cancelled=${c.cancelledCount} " +
            "refreshCancelled=${c.refreshCancelledCount} evicted=${c.evictedCount} recycled=${c.recycledCount} " +
            "inFlight=${c.inFlight} pendingWaiters=${c.pendingWaiters}"
        lines += "cacheLast: invalidateReason=${c.lastInvalidateReason ?: "none"} " +
            "lastRefreshError=${c.lastRefreshError?.let { "${it.code}: ${it.message}" } ?: "none"} " +
            "lastRefreshPlatformErrorCode=${c.lastRefreshPlatformErrorCode ?: "none"}"
        lines += "faultInjection: serviceCalls=${T21Service.invocationCount.get()} " +
            "failMode=${T21Service.failMode} simulatedErrorCode=${T21Service.simulatedErrorCode}"
        return lines.joinToString("\n")
    }

    private fun writeSnapshot(s: AccessibilityServiceSnapshot) {
        val cfg = s.config
        val c = s.screenshotCache
        fun errorJson(e: com.scriptlite.a11y.AccessibilityError?): Any =
            e?.let {
                JSONObject()
                    .put("code", it.code.name)
                    .put("message", it.message)
                    .put("atElapsedMs", it.atElapsedMs)
            } ?: JSONObject.NULL

        fun outcomeJson(o: OutcomeRecord): JSONObject = JSONObject()
            .put("tag", o.tag)
            .put("success", o.success)
            .put("source", o.source ?: JSONObject.NULL)
            .put("stale", o.stale)
            .put("code", o.code ?: JSONObject.NULL)
            .put("message", o.message ?: JSONObject.NULL)
            .put("platformErrorCode", o.platformErrorCode ?: JSONObject.NULL)
            .put("refreshErrorCode", o.refreshErrorCode ?: JSONObject.NULL)
            .put("refreshErrorMessage", o.refreshErrorMessage ?: JSONObject.NULL)
            .put("refreshPlatformErrorCode", o.refreshPlatformErrorCode ?: JSONObject.NULL)
            .put("width", o.width ?: JSONObject.NULL)
            .put("height", o.height ?: JSONObject.NULL)
            .put("elapsedMs", o.elapsedMs)
            .put("callbackOnMain", o.callbackOnMain)
            .put("capturedAtElapsedMs", o.capturedAtElapsedMs ?: JSONObject.NULL)
            .put("generation", o.generation ?: JSONObject.NULL)
            .put("ageMs", o.ageMs ?: JSONObject.NULL)

        val json = JSONObject()
            .put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
            .put("status", s.status.name)
            .put("connected", s.connected)
            .put("connectionCount", s.connectionCount)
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
            .put("cache", JSONObject()
                .put("ttlMs", c.ttlMs)
                .put("capacity", c.capacity)
                .put("frameCount", c.frameCount)
                .put("hasFrame", c.hasFrame)
                .put("hasFreshFrame", c.hasFreshFrame)
                .put("cachedAtElapsedMs", c.cachedAtElapsedMs ?: JSONObject.NULL)
                .put("ageMs", c.ageMs ?: JSONObject.NULL)
                .put("generation", c.generation)
                .put("hitCount", c.hitCount)
                .put("missCount", c.missCount)
                .put("expiredCount", c.expiredCount)
                .put("invalidateCount", c.invalidateCount)
                .put("refreshSuccessCount", c.refreshSuccessCount)
                .put("refreshFailureCount", c.refreshFailureCount)
                .put("coalescedCount", c.coalescedCount)
                .put("staleFallbackCount", c.staleFallbackCount)
                .put("cancelledCount", c.cancelledCount)
                .put("refreshCancelledCount", c.refreshCancelledCount)
                .put("evictedCount", c.evictedCount)
                .put("recycledCount", c.recycledCount)
                .put("inFlight", c.inFlight)
                .put("pendingWaiters", c.pendingWaiters)
                .put("lastInvalidateReason", c.lastInvalidateReason ?: JSONObject.NULL)
                .put("lastRefreshError", errorJson(c.lastRefreshError))
                .put("lastRefreshPlatformErrorCode", c.lastRefreshPlatformErrorCode ?: JSONObject.NULL))
            .put("faultInjection", JSONObject()
                .put("serviceCalls", T21Service.invocationCount.get())
                .put("failMode", T21Service.failMode)
                .put("simulatedErrorCode", T21Service.simulatedErrorCode))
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
        val file = File(dir, "t21-demo-state.json")
        val tmp = File(dir, "t21-demo-state.json.tmp")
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
