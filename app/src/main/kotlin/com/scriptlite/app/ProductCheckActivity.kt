package com.scriptlite.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.scriptlite.a11y.AccessibilityError
import com.scriptlite.a11y.AccessibilityErrorCode
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.AccessibilityServiceSnapshot
import com.scriptlite.a11y.AccessibilityServiceStatus
import com.scriptlite.a11y.ScriptAccessibilityService
import com.scriptlite.a11y.ScreenshotCapability
import com.scriptlite.a11y.ScreenshotCache
import com.scriptlite.a11y.ScreenshotCacheResult
import com.scriptlite.a11y.ScreenshotCacheSnapshot
import com.scriptlite.image.ColorMatcher
import com.scriptlite.image.ColorSearchStats
import com.scriptlite.image.ImageMatcher
import com.scriptlite.image.ImageSearchStats
import com.scriptlite.image.MatchPoint
import com.scriptlite.image.PixelBuffer
import com.scriptlite.image.PixelBufferCache
import com.scriptlite.image.PreparedTemplate
import com.scriptlite.image.TemplateAlgorithm
import com.scriptlite.image.TemplateMatchConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * 产品内自检页（T25 产品接入）：把 T10 无障碍状态、T20/T21 截图、T22 像素层、T23 找色、T25 找图
 * 串成一条真实产品链路，并把结果导出到应用外部私有目录 `app-check-state.json` 供真机脚本断言。
 *
 * - 页面顶部 1:1 绘制目标 A（120x90，左上角唯一色 #7A1FA2）与目标 B（96x72，左上角唯一色 #1FA27A），
 *   作为真实 takeScreenshot 帧中 findImage 与 findColor 的共同测试目标；
 * - “一键运行完整链路”：
 *   1. 服务未连接：走 ScreenshotCache 验证返回 NOT_CONNECTED（不崩溃），并执行全部参数/失败路径自检；
 *   2. 服务已连接：ScreenshotCache.get → PixelBufferCache.acquire（同帧只一次全量拷贝）→ findImage(A/B/未命中)
 *      → findColor(A/B) → 坐标一致性断言 → 同 generation 重复 acquire 5 次 copyCount 不变 →
 *      未命中/越界/空 region/参数错误/已释放 buffer 失败路径 → 收尾释放并校验无泄漏；
 * - 所有结果（无障碍状态/配置摘要/错误码、截图结果、PixelBuffer 计数、findImage/findColor 结果与 stats、
 *   坐标一致性、失败路径、checks、最近 AccessibilityLog 尾部）写入 `app-check-state.json`。
 *
 * 不新增权限、不引入依赖、不申请 INTERNET；不修改底部四页导航与隐私门禁。
 */
class ProductCheckActivity : Activity() {
    companion object {
        private const val TAG = "ProductCheck"
        private const val STATE_FILE_NAME = "app-check-state.json"
        private const val MAX_ACTIONS = 200
        private const val MAX_CHECKS = 120
        private const val MAX_RECENT_LOGS = 60
        private const val REPEAT_ACQUIRE_COUNT = 5

        const val TARGET_A_WIDTH = 120
        const val TARGET_A_HEIGHT = 90
        const val UNIQUE_A_RGB: Int = 0x7A1FA2
        val UNIQUE_A_ARGB: Int = 0xFF7A1FA2.toInt()

        const val TARGET_B_WIDTH = 96
        const val TARGET_B_HEIGHT = 72
        const val UNIQUE_B_RGB: Int = 0x1FA27A
        val UNIQUE_B_ARGB: Int = 0xFF1FA27A.toInt()

        private const val TARGET_C_WIDTH = 40
        private const val TARGET_C_HEIGHT = 30
        private const val REGION_PAD_PX = 24
        private const val COLOR_TOLERANCE = 2

        private val DEFAULT_AVOID_RGB = intArrayOf(UNIQUE_A_RGB, UNIQUE_B_RGB)

        private data class CheckRecord(val name: String, val pass: Boolean, val detail: String)

        // 进程级状态：Activity 重建/从系统设置页返回时结果不丢失。
        private val actions = ArrayDeque<String>()
        private val checks = ArrayDeque<CheckRecord>()

        @Volatile
        private var fullDone = false

        @Volatile
        private var fullPass = false

        @Volatile
        private var fullPhase = "none"

        private var screenshotJson: JSONObject? = null
        private var pixelBufferJson: JSONObject? = null
        private var targetsJson: JSONObject? = null
        private var findImageJson: JSONObject? = null
        private var findColorJson: JSONObject? = null
        private var coordsJson: JSONObject? = null
        private var failurePathsJson: JSONObject = JSONObject()
        private var lastDisconnectedJson: JSONObject? = null

        private var preparedA: PreparedTemplate? = null
        private var preparedB: PreparedTemplate? = null
        private var preparedC: PreparedTemplate? = null

        private var baseCopy = 0L
        private var baseReuse = 0L
        private var baseRelease = 0L
        private var recycledBaseline = 0L
        private var prepareMs = 0.0

        private val pixelCache = PixelBufferCache()

        @Volatile
        private var current: ProductCheckActivity? = null

        private val targetBitmapA: Bitmap by lazy {
            makePatternBitmap(TARGET_A_WIDTH, TARGET_A_HEIGHT, 20261225L, UNIQUE_A_RGB)
        }
        private val targetBitmapB: Bitmap by lazy {
            makePatternBitmap(TARGET_B_WIDTH, TARGET_B_HEIGHT, 20261226L, UNIQUE_B_RGB)
        }
        private val targetBitmapC: Bitmap by lazy {
            makePatternBitmap(TARGET_C_WIDTH, TARGET_C_HEIGHT, 20261227L, 0)
        }

        private fun timestamp(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

        private fun addAction(message: String) {
            actions.addLast("[${timestamp()}] $message")
            while (actions.size > MAX_ACTIONS) actions.removeFirst()
            AccessibilityLog.i("app check: $message")
            Log.i(TAG, message)
        }

        private fun runCheck(name: String, block: () -> String) {
            val record = try {
                CheckRecord(name, true, block())
            } catch (t: Throwable) {
                CheckRecord(name, false, "${t::class.java.simpleName}: ${t.message}")
            }
            checks.addLast(record)
            while (checks.size > MAX_CHECKS) checks.removeFirst()
            addAction("check ${if (record.pass) "PASS" else "FAIL"} $name: ${record.detail}")
            if (!record.pass) {
                AccessibilityLog.e("app check failed: $name: ${record.detail}")
            }
            current?.renderStatus()
        }

        private fun rectStr(r: Rect): String = "(${r.left},${r.top},${r.right},${r.bottom})"

        private fun rectArea(r: Rect): Long = r.width().toLong() * r.height()

        private fun JSONObject.putN(key: String, value: Any?): JSONObject = put(key, value ?: JSONObject.NULL)

        private fun isNearAnyRgb(rgb: Int, avoidRgb: IntArray, radius: Int = 4): Boolean {
            val r = (rgb shr 16) and 0xFF
            val g = (rgb shr 8) and 0xFF
            val b = rgb and 0xFF
            return avoidRgb.any { u ->
                abs(r - ((u shr 16) and 0xFF)) <= radius &&
                    abs(g - ((u shr 8) and 0xFF)) <= radius &&
                    abs(b - (u and 0xFF)) <= radius
            }
        }

        /**
         * 确定性、类 UI 的平滑纹理（低频随机色块双线性插值），避免唯一色 ±4 邻域，保证 findColor 唯一性，
         * 同时让金字塔粗层在 region 相位偏移时稳定召回。
         */
        private fun makePatternPixels(
            width: Int,
            height: Int,
            seed: Long,
            minChannel: Int = 10,
            maxChannel: Int = 220,
            avoidRgb: IntArray = DEFAULT_AVOID_RGB,
        ): IntArray {
            val rnd = Random(seed)
            val span = maxChannel - minChannel + 1
            val cell = max(4, min(width, height) / 8)
            val gridW = width / cell + 2
            val gridH = height / cell + 2
            val grid = Array(gridH) {
                Array(gridW) {
                    intArrayOf(
                        minChannel + rnd.nextInt(span),
                        minChannel + rnd.nextInt(span),
                        minChannel + rnd.nextInt(span),
                    )
                }
            }
            val out = IntArray(width * height)
            for (y in 0 until height) {
                val gy = y.toDouble() / cell
                val y0 = gy.toInt()
                val fy = gy - y0
                for (x in 0 until width) {
                    val gx = x.toDouble() / cell
                    val x0 = gx.toInt()
                    val fx = gx - x0
                    val c00 = grid[y0][x0]
                    val c01 = grid[y0][x0 + 1]
                    val c10 = grid[y0 + 1][x0]
                    val c11 = grid[y0 + 1][x0 + 1]
                    val ch = IntArray(3) { k ->
                        val top = c00[k] + (c01[k] - c00[k]) * fx
                        val bot = c10[k] + (c11[k] - c10[k]) * fx
                        (top + (bot - top) * fy + 0.5).toInt().coerceIn(minChannel, maxChannel)
                    }
                    var rgb = (ch[0] shl 16) or (ch[1] shl 8) or ch[2]
                    var guard = 0
                    while (isNearAnyRgb(rgb, avoidRgb) && guard < 8) {
                        val ng = minChannel + ((ch[1] - minChannel + 32) % span)
                        ch[1] = ng
                        rgb = (ch[0] shl 16) or (ch[1] shl 8) or ch[2]
                        guard++
                    }
                    out[y * width + x] = (0xFF shl 24) or rgb
                }
            }
            return out
        }

        private fun makePatternBitmap(width: Int, height: Int, seed: Long, uniqueRgb: Int): Bitmap {
            val pixels = makePatternPixels(width, height, seed)
            if (uniqueRgb != 0) pixels[0] = (0xFF shl 24) or uniqueRgb
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.setHasAlpha(false)
            bmp.setPixels(pixels, 0, width, 0, 0, width, height)
            return bmp
        }

        private fun embedPixels(
            source: IntArray,
            sourceWidth: Int,
            sourceStride: Int,
            template: IntArray,
            tw: Int,
            th: Int,
            left: Int,
            top: Int,
        ) {
            for (y in 0 until th) {
                for (x in 0 until tw) {
                    source[(top + y) * sourceStride + left + x] = template[y * tw + x]
                }
            }
        }

        private fun errorJson(error: AccessibilityError?): Any {
            if (error == null) return JSONObject.NULL
            return JSONObject()
                .put("code", error.code.name)
                .put("message", error.message)
                .put("atElapsedMs", error.atElapsedMs)
        }

        private fun screenshotCacheJson(c: ScreenshotCacheSnapshot): JSONObject = JSONObject()
            .put("ttlMs", c.ttlMs)
            .put("capacity", c.capacity)
            .put("frameCount", c.frameCount)
            .put("hasFrame", c.hasFrame)
            .put("hasFreshFrame", c.hasFreshFrame)
            .put("generation", c.generation)
            .put("hitCount", c.hitCount)
            .put("missCount", c.missCount)
            .put("expiredCount", c.expiredCount)
            .put("invalidateCount", c.invalidateCount)
            .put("refreshSuccessCount", c.refreshSuccessCount)
            .put("refreshFailureCount", c.refreshFailureCount)
            .put("coalescedCount", c.coalescedCount)
            .put("staleFallbackCount", c.staleFallbackCount)
            .put("evictedCount", c.evictedCount)
            .put("recycledCount", c.recycledCount)
            .putN("lastInvalidateReason", c.lastInvalidateReason)
            .putN("lastRefreshError", c.lastRefreshError?.let { errorJson(it) })

        private fun serviceJson(s: AccessibilityServiceSnapshot): JSONObject {
            val cfg = s.config
            return JSONObject()
                .put("status", s.status.name)
                .put("connected", s.connected)
                .put("connectionCount", s.connectionCount)
                .putN(
                    "config",
                    cfg?.let {
                        JSONObject()
                            .put("eventTypes", it.eventTypes)
                            .put("notificationTimeoutMs", it.notificationTimeoutMs)
                            .put("capabilities", it.capabilities)
                            .put("canRetrieveWindowContent", it.canRetrieveWindowContent)
                            .put("canPerformGestures", it.canPerformGestures)
                            .put("canTakeScreenshot", it.canTakeScreenshot)
                    },
                )
                .put("configWarnings", JSONArray(s.configWarnings))
                .putN("lastError", s.lastError?.let { errorJson(it) })
                .putN("lastDisconnect", s.lastDisconnect?.let { errorJson(it) })
                .put(
                    "eventStats",
                    JSONObject()
                        .put("totalEvents", s.eventStats.totalEvents)
                        .put("acceptedEvents", s.eventStats.acceptedEvents)
                        .put("filteredEvents", s.eventStats.filteredEvents)
                        .putN("lastEventPackage", s.eventStats.lastEventPackage)
                        .put("suppressedEventLogs", s.eventStats.suppressedEventLogs),
                )
                .put("screenshotSuccessCount", s.screenshotSuccessCount)
                .put("screenshotFailureCount", s.screenshotFailureCount)
                .put("screenshotConsecutiveFailures", s.screenshotConsecutiveFailures)
                .putN("lastScreenshotError", s.lastScreenshotError?.let { errorJson(it) })
                .put("screenshotCache", screenshotCacheJson(s.screenshotCache))
        }

        private fun imageStatsJson(stats: ImageSearchStats): JSONObject = JSONObject()
            .put("elapsedNanos", stats.elapsedNanos)
            .put("elapsedMs", stats.elapsedMs)
            .putN("searchedRegion", stats.searchedRegion?.let { rectStr(it) })
            .put("searchedPixels", stats.searchedPixels)
            .put("templateWidth", stats.templateWidth)
            .put("templateHeight", stats.templateHeight)
            .put("hitCount", stats.hitCount)
            .putN("bestScore", stats.bestScore)
            .putN("algorithm", stats.algorithm?.name)
            .put("threshold", stats.threshold.toDouble())
            .put("coarseCandidates", stats.coarseCandidates)
            .put("pruned", stats.pruned)
            .put("refinedPositions", stats.refinedPositions)
            .putN("parameterError", stats.parameterError)

        private fun imageResultJson(
            target: String,
            hit: com.scriptlite.image.ImageMatch?,
            stats: ImageSearchStats,
            region: Rect,
        ): JSONObject = JSONObject()
            .put("target", target)
            .put("hit", hit != null)
            .putN("x", hit?.x)
            .putN("y", hit?.y)
            .putN("width", hit?.width)
            .putN("height", hit?.height)
            .putN("score", hit?.score)
            .put("region", rectStr(region))
            .put("elapsedMs", stats.elapsedMs)
            .put("stats", imageStatsJson(stats))

        private fun colorResultJson(
            target: String,
            point: MatchPoint?,
            stats: ColorSearchStats,
            color: Int,
            region: Rect,
            buffer: PixelBuffer?,
        ): JSONObject = JSONObject()
            .put("target", target)
            .put("hit", point != null)
            .putN("x", point?.x)
            .putN("y", point?.y)
            .putN("score", point?.score)
            .put("color", "0x" + Integer.toHexString(color).uppercase(Locale.US))
            .put("algorithm", ColorMatcher.DEFAULT_ALGORITHM.name)
            .put("threshold", COLOR_TOLERANCE)
            .put("region", rectStr(region))
            .put("elapsedMs", stats.elapsedMs)
            .put("scannedPixels", stats.scannedPixels)
            .put("hitCount", stats.hitCount)
            .putN("searchedRegion", stats.searchedRegion?.let { rectStr(it) })
            .putN("parameterError", stats.parameterError)
            .putN(
                "pixelAtHit",
                if (point != null && buffer != null) {
                    "0x" + Integer.toHexString(buffer.argbAt(point.x, point.y)).uppercase(Locale.US)
                } else {
                    null
                },
            )
            .put(
                "stats",
                JSONObject()
                    .put("elapsedNanos", stats.elapsedNanos)
                    .put("elapsedMs", stats.elapsedMs)
                    .put("scannedPixels", stats.scannedPixels)
                    .put("hitCount", stats.hitCount)
                    .putN("searchedRegion", stats.searchedRegion?.let { rectStr(it) })
                    .putN("parameterError", stats.parameterError),
            )

        private fun resetRunState(phase: String) {
            checks.clear()
            fullDone = false
            fullPass = false
            fullPhase = phase
            screenshotJson = null
            targetsJson = null
            findImageJson = null
            findColorJson = null
            coordsJson = null
            val seeded = JSONObject()
            if (phase == "connected" && lastDisconnectedJson != null) {
                seeded.put("disconnectedScreenshot", lastDisconnectedJson)
            }
            failurePathsJson = seeded
            val pc = pixelCache.snapshot()
            pixelBufferJson = JSONObject()
                .put("acquired", false)
                .put("generation", JSONObject.NULL)
                .put("width", 0)
                .put("height", 0)
                .put("stride", 0)
                .put("copyCount", pc.copyCount)
                .put("reuseCount", pc.reuseCount)
                .put("releaseCount", pc.releaseCount)
                .put("hasBufferDuring", false)
                .put("hasBufferFinal", pc.hasBuffer)
                .put("releasedFinal", false)
        }

        private fun finishRun(phase: String) {
            fullPhase = phase
            fullDone = true
            fullPass = checks.isNotEmpty() && checks.all { it.pass }
            val failed = checks.count { !it.pass }
            addAction("full chain finished: phase=$phase pass=$fullPass checks=${checks.size} failed=$failed")
            current?.renderStatus()
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var scrollView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var actionView: TextView
    private lateinit var targetAView: ImageView
    private lateinit var targetBView: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.background)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "产品能力自检（T25 产品接入）"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Palette.textPrimary)
        })
        root.addView(TextView(this).apply {
            text = "目标 A 120x90（左上角唯一色 #7A1FA2）/ 目标 B 96x72（左上角唯一色 #1FA27A）：1:1 显示，作为真实截图帧 findImage 与 findColor 的共同测试目标"
            textSize = 11f
            setTextColor(Palette.textSecondary)
            setPadding(0, dp(4), 0, dp(6))
        })

        if (!ScreenshotCapability.isSupported()) {
            root.addView(TextView(this).apply {
                id = R.id.screenshot_availability_notice
                contentDescription = "截图能力提示"
                text = "提示：" + ScreenshotCapability.unsupportedMessage()
                textSize = 12f
                setTextColor(Palette.warning)
                setPadding(0, dp(4), 0, dp(4))
            })
        }

        val targetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        targetAView = ImageView(this).apply {
            setImageBitmap(targetBitmapA)
            scaleType = ImageView.ScaleType.FIT_XY
            adjustViewBounds = false
            contentDescription = "targetA"
            layoutParams = LinearLayout.LayoutParams(TARGET_A_WIDTH, TARGET_A_HEIGHT).apply {
                leftMargin = dp(8)
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
        targetRow.addView(targetAView)
        targetBView = ImageView(this).apply {
            setImageBitmap(targetBitmapB)
            scaleType = ImageView.ScaleType.FIT_XY
            adjustViewBounds = false
            contentDescription = "targetB"
            layoutParams = LinearLayout.LayoutParams(TARGET_B_WIDTH, TARGET_B_HEIGHT).apply {
                leftMargin = 160
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
        targetRow.addView(targetBView)
        root.addView(targetRow)

        root.addView(button("一键运行完整链路") { runFullChain() })
        root.addView(button("刷新状态") { renderStatus() })
        root.addView(button("去开启无障碍") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(button("清理结果") { clearResults() })

        actionView = TextView(this).apply {
            textSize = 12f
            setTextColor(Palette.textSecondary)
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(actionView)

        statusView = TextView(this).apply {
            textSize = 12f
            setTextColor(Palette.textPrimary)
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(statusView)

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Palette.background)
            addView(root)
        }
        setContentView(scrollView)
        renderStatus()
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

    private fun clearResults() {
        checks.clear()
        fullDone = false
        fullPass = false
        fullPhase = "none"
        screenshotJson = null
        pixelBufferJson = null
        targetsJson = null
        findImageJson = null
        findColorJson = null
        coordsJson = null
        failurePathsJson = JSONObject()
        addAction("results cleared")
        renderStatus()
    }

    private fun runFullChain() {
        // Android 10（API 29）及以下没有 AccessibilityService.takeScreenshot()：
        // 截图入口必须给出明确“需 Android 11+”提示，不进入会静默失败的截图链路。
        if (!ScreenshotCapability.isSupported()) {
            val message = ScreenshotCapability.unsupportedMessage()
            addAction("完整链路未执行：$message")
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            renderStatus()
            return
        }
        val snap = ScriptAccessibilityService.snapshot()
        val connected = snap.connected && snap.status == AccessibilityServiceStatus.CONNECTED
        if (!connected) {
            runDisconnectedChain(snap)
        } else {
            startConnectedChain()
        }
    }

    // ---------------------------------------------------------------------
    // 未连接链路：截图必须返回 NOT_CONNECTED，且不崩溃；失败路径自检照常执行
    // ---------------------------------------------------------------------
    private fun runDisconnectedChain(snap: AccessibilityServiceSnapshot) {
        if (::scrollView.isInitialized) {
            scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
        }
        resetRunState("disconnected")
        addAction("full chain start: phase=disconnected status=${snap.status} connected=${snap.connected}")
        ScreenshotCache.invalidate("app_check_disconnected_start")
        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = true, timeoutMs = 1500L) { result ->
            onDisconnectedResult(result, started)
        }
        current?.renderStatus()
    }

    private fun onDisconnectedResult(result: ScreenshotCacheResult, startedAt: Long) {
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        val callbackOnMain = Looper.myLooper() == Looper.getMainLooper()
        when (result) {
            is ScreenshotCacheResult.Failure -> {
                val err = result.error
                screenshotJson = JSONObject()
                    .put("attempted", true)
                    .put("success", false)
                    .putN("source", null)
                    .putN("generation", null)
                    .put("width", 0)
                    .put("height", 0)
                    .put("elapsedMs", elapsed)
                    .put("stale", false)
                    .put("callbackOnMain", callbackOnMain)
                    .putN("capturedAtElapsedMs", null)
                    .put("errorCode", err.code.name)
                    .put("errorMessage", err.message)
                    .putN("platformErrorCode", result.platformErrorCode)
                val rec = JSONObject()
                    .put("pass", true)
                    .put("attempted", true)
                    .put("errorCode", err.code.name)
                    .put("errorMessage", err.message)
                    .put("elapsedMs", elapsed)
                    .put("callbackOnMain", callbackOnMain)
                    .put("crashed", false)
                failurePathsJson.put("disconnectedScreenshot", rec)
                lastDisconnectedJson = rec
                runCheck("disconnected_screenshot_not_connected") {
                    check(callbackOnMain) { "ScreenshotCache 回调不在主线程" }
                    check(err.code == AccessibilityErrorCode.NOT_CONNECTED) {
                        "服务未连接时截图应返回 NOT_CONNECTED，实际 ${err.code}: ${err.message}"
                    }
                    "服务未连接时 ScreenshotCache.get 返回 Failure(${err.code})：${err.message}；elapsed=${elapsed}ms，主线程回调，未崩溃"
                }
            }

            is ScreenshotCacheResult.Frame -> {
                val frame = result.frame
                screenshotJson = JSONObject()
                    .put("attempted", true)
                    .put("success", true)
                    .put("source", frame.source.name)
                    .put("generation", frame.generation)
                    .put("width", frame.width)
                    .put("height", frame.height)
                    .put("elapsedMs", elapsed)
                    .put("stale", frame.stale)
                    .put("callbackOnMain", callbackOnMain)
                    .put("capturedAtElapsedMs", frame.capturedAtElapsedMs)
                    .putN("errorCode", null)
                    .putN("errorMessage", null)
                    .putN("platformErrorCode", null)
                val rec = JSONObject()
                    .put("pass", false)
                    .put("attempted", true)
                    .put("errorCode", "NONE")
                    .put("errorMessage", "服务未连接时不应截图成功")
                    .put("elapsedMs", elapsed)
                    .put("callbackOnMain", callbackOnMain)
                    .put("crashed", false)
                failurePathsJson.put("disconnectedScreenshot", rec)
                lastDisconnectedJson = rec
                runCheck("disconnected_screenshot_not_connected") {
                    throw AssertionError("服务未连接时不应截图成功: generation=${frame.generation}")
                }
                ScreenshotCache.invalidate("app_check_disconnected_unexpected_frame")
            }
        }
        runSyntheticFailurePaths()
        finishRun("disconnected")
    }

    // ---------------------------------------------------------------------
    // 已连接链路：真实缓存帧 → PixelBufferCache → findImage/findColor → 坐标一致性 → 失败路径 → 清理
    // ---------------------------------------------------------------------
    private fun startConnectedChain() {
        if (::scrollView.isInitialized && scrollView.canScrollVertically(-1)) {
            scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
            mainHandler.postDelayed({ startConnectedChain() }, 120L)
            return
        }
        if (!::targetAView.isInitialized || targetAView.width == 0 || targetAView.height == 0 ||
            !::targetBView.isInitialized || targetBView.width == 0 || targetBView.height == 0
        ) {
            mainHandler.postDelayed({ startConnectedChain() }, 100L)
            return
        }

        resetRunState("connected")
        addAction("full chain start: phase=connected")

        val locA = IntArray(2)
        val locB = IntArray(2)
        targetAView.getLocationOnScreen(locA)
        targetBView.getLocationOnScreen(locB)
        val targets = JSONObject()
            .put(
                "a",
                JSONObject()
                    .put("left", locA[0])
                    .put("top", locA[1])
                    .put("width", TARGET_A_WIDTH)
                    .put("height", TARGET_A_HEIGHT)
                    .put("right", locA[0] + TARGET_A_WIDTH)
                    .put("bottom", locA[1] + TARGET_A_HEIGHT)
                    .put("uniqueColor", "0x" + Integer.toHexString(UNIQUE_A_RGB).uppercase(Locale.US)),
            )
            .put(
                "b",
                JSONObject()
                    .put("left", locB[0])
                    .put("top", locB[1])
                    .put("width", TARGET_B_WIDTH)
                    .put("height", TARGET_B_HEIGHT)
                    .put("right", locB[0] + TARGET_B_WIDTH)
                    .put("bottom", locB[1] + TARGET_B_HEIGHT)
                    .put("uniqueColor", "0x" + Integer.toHexString(UNIQUE_B_RGB).uppercase(Locale.US)),
            )

        val tPrepare0 = System.nanoTime()
        preparedA = ImageMatcher.prepare(targetBitmapA)
        preparedB = ImageMatcher.prepare(targetBitmapB)
        preparedC = ImageMatcher.prepare(targetBitmapC)
        prepareMs = (System.nanoTime() - tPrepare0) / 1_000_000.0
        targets.put("prepareMs", prepareMs)
        targets.put("templateA", "${TARGET_A_WIDTH}x${TARGET_A_HEIGHT}")
        targets.put("templateB", "${TARGET_B_WIDTH}x${TARGET_B_HEIGHT}")
        targets.put("templateC", "${TARGET_C_WIDTH}x${TARGET_C_HEIGHT}")
        targetsJson = targets

        pixelCache.invalidate()
        ScreenshotCache.invalidate("app_check_start")
        val pcBase = pixelCache.snapshot()
        baseCopy = pcBase.copyCount
        baseReuse = pcBase.reuseCount
        baseRelease = pcBase.releaseCount
        recycledBaseline = ScreenshotCache.snapshot().recycledCount

        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = true, timeoutMs = 3000L) { result ->
            onConnectedResult(result, started)
        }
        current?.renderStatus()
    }

    private fun onConnectedResult(result: ScreenshotCacheResult, startedAt: Long) {
        when (result) {
            is ScreenshotCacheResult.Failure -> {
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                screenshotJson = JSONObject()
                    .put("attempted", true)
                    .put("success", false)
                    .putN("source", null)
                    .putN("generation", null)
                    .put("width", 0)
                    .put("height", 0)
                    .put("elapsedMs", elapsed)
                    .put("stale", false)
                    .put("callbackOnMain", Looper.myLooper() == Looper.getMainLooper())
                    .putN("capturedAtElapsedMs", null)
                    .put("errorCode", result.error.code.name)
                    .put("errorMessage", result.error.message)
                    .putN("platformErrorCode", result.platformErrorCode)
                runCheck("frame_cache_success") {
                    throw AssertionError("ScreenshotCache.get 失败: ${result.error.code} ${result.error.message}")
                }
                runSyntheticFailurePaths()
                finishRun("connected")
            }

            is ScreenshotCacheResult.Frame -> onConnectedFrame(result, startedAt)
        }
    }

    private fun onConnectedFrame(result: ScreenshotCacheResult.Frame, startedAt: Long) {
        val frame = result.frame
        val bitmap = frame.bitmap
        val gen = frame.generation
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        val callbackOnMain = Looper.myLooper() == Looper.getMainLooper()

        screenshotJson = JSONObject()
            .put("attempted", true)
            .put("success", true)
            .put("source", frame.source.name)
            .put("generation", gen)
            .put("width", frame.width)
            .put("height", frame.height)
            .put("elapsedMs", elapsed)
            .put("stale", frame.stale)
            .put("callbackOnMain", callbackOnMain)
            .put("capturedAtElapsedMs", frame.capturedAtElapsedMs)
            .putN("errorCode", null)
            .putN("errorMessage", null)
            .putN("platformErrorCode", null)

        runCheck("frame_cache_success") {
            check(frame.width > 0 && frame.height > 0) { "截图尺寸非法: ${frame.width}x${frame.height}" }
            check(callbackOnMain) { "ScreenshotCache 回调不在主线程" }
            check(!frame.bitmap.isRecycled) { "截图 Bitmap 已回收" }
            "source=${frame.source} gen=$gen size=${frame.width}x${frame.height} elapsed=${elapsed}ms mainThread=true"
        }

        val targets = targetsJson!!
        val a = targets.getJSONObject("a")
        val b = targets.getJSONObject("b")
        val aLeft = a.getInt("left")
        val aTop = a.getInt("top")
        val aRight = a.getInt("right")
        val aBottom = a.getInt("bottom")
        val bLeft = b.getInt("left")
        val bTop = b.getInt("top")
        val bRight = b.getInt("right")
        val bBottom = b.getInt("bottom")

        runCheck("targets_visible") {
            check(aLeft >= 0 && aTop >= 0 && aRight <= frame.width && aBottom <= frame.height) {
                "目标 A 不在截图内: $a frame=${frame.width}x${frame.height}"
            }
            check(bLeft >= 0 && bTop >= 0 && bRight <= frame.width && bBottom <= frame.height) {
                "目标 B 不在截图内: $b frame=${frame.width}x${frame.height}"
            }
            check(aRight - aLeft == TARGET_A_WIDTH && aBottom - aTop == TARGET_A_HEIGHT) { "目标 A 尺寸错误: $a" }
            check(bRight - bLeft == TARGET_B_WIDTH && bBottom - bTop == TARGET_B_HEIGHT) { "目标 B 尺寸错误: $b" }
            check(bLeft >= aRight) { "目标 A/B 重叠，无法做交叉未命中验证: A.right=$aRight B.left=$bLeft" }
            "目标 A 屏幕坐标 ($aLeft,$aTop)-($aRight,$aBottom) ${TARGET_A_WIDTH}x${TARGET_A_HEIGHT}；目标 B ($bLeft,$bTop)-($bRight,$bBottom) ${TARGET_B_WIDTH}x${TARGET_B_HEIGHT}；均位于 ${frame.width}x${frame.height} 截图内且不重叠"
        }

        val t0 = System.nanoTime()
        val buffer = pixelCache.acquire(gen, bitmap)
        val copyMs = (System.nanoTime() - t0) / 1_000_000L
        val snapAfterAcquire = pixelCache.snapshot()
        pixelBufferJson = JSONObject()
            .put("acquired", true)
            .put("generation", gen)
            .put("width", buffer.width)
            .put("height", buffer.height)
            .put("stride", buffer.stride)
            .put("copyMs", copyMs)
            .put("baseCopy", baseCopy)
            .put("baseReuse", baseReuse)
            .put("baseRelease", baseRelease)
            .put("firstAcquireCopyCount", snapAfterAcquire.copyCount)
            .put("copyCount", snapAfterAcquire.copyCount)
            .put("reuseCount", snapAfterAcquire.reuseCount)
            .put("releaseCount", snapAfterAcquire.releaseCount)
            .put("repeatAcquireCount", 0)
            .put("repeatCopyDelta", 0)
            .put("repeatReuseDelta", 0)
            .put("hasBufferDuring", true)
            .put("hasBufferFinal", true)
            .put("releasedFinal", false)
        runCheck("pixelbuffer_acquire_single_copy") {
            check(buffer.width == frame.width && buffer.height == frame.height && buffer.stride == frame.width) {
                "buffer 尺寸/步长错误: $buffer"
            }
            check(buffer.isOwned && !buffer.isReleased) { "buffer 所有权错误: $buffer" }
            check(snapAfterAcquire.copyCount == baseCopy + 1) {
                "首次 acquire 应只新增一次全量拷贝: base=$baseCopy now=${snapAfterAcquire.copyCount}"
            }
            check(snapAfterAcquire.reuseCount == baseReuse && snapAfterAcquire.releaseCount == baseRelease) {
                "首次 acquire 复用/释放计数错误: $snapAfterAcquire"
            }
            "gen=$gen ${buffer.width}x${buffer.height} stride=${buffer.stride} 全量拷贝一次耗时=${copyMs}ms（copyCount=${snapAfterAcquire.copyCount}）"
        }

        val regionA = Rect(
            max(0, aLeft - REGION_PAD_PX),
            max(0, aTop - REGION_PAD_PX),
            min(frame.width, aRight + REGION_PAD_PX),
            min(frame.height, aBottom + REGION_PAD_PX),
        )
        val regionB = Rect(
            max(0, bLeft - REGION_PAD_PX),
            max(0, bTop - REGION_PAD_PX),
            min(frame.width, bRight + REGION_PAD_PX),
            min(frame.height, bBottom + REGION_PAD_PX),
        )

        val prepA = preparedA!!
        val prepB = preparedB!!
        val prepC = preparedC!!

        val statsA = ImageSearchStats()
        val hitA = ImageMatcher.findImage(prepA, buffer, regionA, TemplateMatchConfig(), statsA)
        runCheck("find_image_a_default_ncc090") {
            check(hitA != null) { "目标 A 未命中: stats=$statsA" }
            check(hitA!!.x == aLeft && hitA.y == aTop) { "目标 A 命中坐标应为 ($aLeft,$aTop)，实际 $hitA" }
            check(hitA.width == TARGET_A_WIDTH && hitA.height == TARGET_A_HEIGHT) { "目标 A 模板尺寸错误: $hitA" }
            check(hitA.score >= ImageMatcher.DEFAULT_THRESHOLD) { "目标 A score 低于默认阈值 0.90: ${hitA.score}" }
            check(statsA.searchedRegion == regionA && statsA.searchedPixels == rectArea(regionA)) { "目标 A 搜索区域统计错误: $statsA" }
            check(statsA.templateWidth == TARGET_A_WIDTH && statsA.templateHeight == TARGET_A_HEIGHT) { "目标 A stats 模板尺寸错误: $statsA" }
            check(statsA.hitCount == 1 && statsA.bestScore == hitA.score) { "目标 A 命中统计错误: $statsA" }
            check(statsA.algorithm == TemplateAlgorithm.NCC && statsA.threshold == 0.90f) { "目标 A 算法/阈值错误: $statsA" }
            check(statsA.parameterError == null && statsA.elapsedNanos > 0L) { "目标 A stats 错误: $statsA" }
            "默认 NCC+0.90 在 region=${rectStr(regionA)} 命中目标 A 左上角 (${hitA.x},${hitA.y}) score=${"%.4f".format(Locale.US, hitA.score)} width=${hitA.width} height=${hitA.height}；searchedPixels=${statsA.searchedPixels} hitCount=${statsA.hitCount} elapsed=${"%.3f".format(Locale.US, statsA.elapsedMs)}ms"
        }

        val statsB = ImageSearchStats()
        val hitB = ImageMatcher.findImage(prepB, buffer, regionB, TemplateMatchConfig(), statsB)
        runCheck("find_image_b_default_ncc090") {
            check(hitB != null) { "目标 B 未命中: stats=$statsB" }
            check(hitB!!.x == bLeft && hitB.y == bTop) { "目标 B 命中坐标应为 ($bLeft,$bTop)，实际 $hitB" }
            check(hitB.width == TARGET_B_WIDTH && hitB.height == TARGET_B_HEIGHT) { "目标 B 模板尺寸错误: $hitB" }
            check(hitB.score >= ImageMatcher.DEFAULT_THRESHOLD) { "目标 B score 低于默认阈值 0.90: ${hitB.score}" }
            check(statsB.searchedRegion == regionB && statsB.searchedPixels == rectArea(regionB)) { "目标 B 搜索区域统计错误: $statsB" }
            check(statsB.templateWidth == TARGET_B_WIDTH && statsB.templateHeight == TARGET_B_HEIGHT) { "目标 B stats 模板尺寸错误: $statsB" }
            check(statsB.hitCount == 1 && statsB.bestScore == hitB.score) { "目标 B 命中统计错误: $statsB" }
            check(statsB.algorithm == TemplateAlgorithm.NCC && statsB.threshold == 0.90f) { "目标 B 算法/阈值错误: $statsB" }
            check(statsB.parameterError == null && statsB.elapsedNanos > 0L) { "目标 B stats 错误: $statsB" }
            "默认 NCC+0.90 在 region=${rectStr(regionB)} 命中目标 B 左上角 (${hitB.x},${hitB.y}) score=${"%.4f".format(Locale.US, hitB.score)} width=${hitB.width} height=${hitB.height}；searchedPixels=${statsB.searchedPixels} hitCount=${statsB.hitCount} elapsed=${"%.3f".format(Locale.US, statsB.elapsedMs)}ms"
        }

        // 真实帧未命中：不存在的模板 C 在目标 A 区域查找
        val statsC = ImageSearchStats()
        val hitC = ImageMatcher.findImage(prepC, buffer, regionA, TemplateMatchConfig(), statsC)
        val realNotFoundJson = imageResultJson("notFound", hitC, statsC, regionA)
            .put("pass", hitC == null && statsC.hitCount == 0 && statsC.bestScore == null && statsC.parameterError == null)
        runCheck("find_image_not_found_returns_null") {
            check(hitC == null) { "不存在的模板 C 不应命中: $hitC" }
            check(statsC.hitCount == 0 && statsC.bestScore == null && statsC.parameterError == null) { "模板 C 未命中 stats 错误: $statsC" }
            check(statsC.searchedRegion == regionA && statsC.searchedPixels == rectArea(regionA)) { "模板 C 搜索区域 stats 错误: $statsC" }
            check(statsC.templateWidth == TARGET_C_WIDTH && statsC.templateHeight == TARGET_C_HEIGHT) { "模板 C 尺寸 stats 错误: $statsC" }
            "不存在的模板 C ${TARGET_C_WIDTH}x${TARGET_C_HEIGHT} 在 region=${rectStr(regionA)} 返回 null（hitCount=0, bestScore=null, parameterError=null, searchedPixels=${statsC.searchedPixels}）"
        }

        // 找色（每通道容差 2，容忍系统截图 ±1 通道取整）
        val aPixel = buffer.argbAt(aLeft, aTop)
        val bPixel = buffer.argbAt(bLeft, bTop)
        fun channelDelta(x: Int, y: Int): Int = max(
            abs(((x shr 16) and 0xFF) - ((y shr 16) and 0xFF)),
            max(abs(((x shr 8) and 0xFF) - ((y shr 8) and 0xFF)), abs((x and 0xFF) - (y and 0xFF))),
        )

        val csA = ColorSearchStats()
        val colorA = ColorMatcher.findColor(buffer, UNIQUE_A_RGB, regionA, COLOR_TOLERANCE, csA)
        runCheck("find_color_a_tolerance") {
            check(channelDelta(aPixel and 0xFFFFFF, UNIQUE_A_RGB) <= COLOR_TOLERANCE) {
                "目标 A 左上角像素偏离设计唯一色过大: 0x${Integer.toHexString(aPixel).uppercase(Locale.US)}"
            }
            check(colorA != null && colorA.x == aLeft && colorA.y == aTop) {
                "findColor 目标 A 唯一色命中错误: $colorA；实际像素(0x${Integer.toHexString(aPixel).uppercase(Locale.US)}) stats=$csA"
            }
            check(colorA!!.score >= 0.99f && csA.hitCount == 1 && csA.parameterError == null) { "findColor A stats 错误: $csA" }
            "findColor(#7A1FA2, tol=$COLOR_TOLERANCE, region=${rectStr(regionA)}) 命中 (${colorA.x},${colorA.y}) score=${"%.4f".format(Locale.US, colorA.score)} scanned=${csA.scannedPixels} elapsed=${"%.3f".format(Locale.US, csA.elapsedMs)}ms；帧像素=0x${Integer.toHexString(aPixel).uppercase(Locale.US)}"
        }

        val csB = ColorSearchStats()
        val colorB = ColorMatcher.findColor(buffer, UNIQUE_B_RGB, regionB, COLOR_TOLERANCE, csB)
        runCheck("find_color_b_tolerance") {
            check(channelDelta(bPixel and 0xFFFFFF, UNIQUE_B_RGB) <= COLOR_TOLERANCE) {
                "目标 B 左上角像素偏离设计唯一色过大: 0x${Integer.toHexString(bPixel).uppercase(Locale.US)}"
            }
            check(colorB != null && colorB.x == bLeft && colorB.y == bTop) {
                "findColor 目标 B 唯一色命中错误: $colorB；实际像素(0x${Integer.toHexString(bPixel).uppercase(Locale.US)}) stats=$csB"
            }
            check(colorB!!.score >= 0.99f && csB.hitCount == 1 && csB.parameterError == null) { "findColor B stats 错误: $csB" }
            "findColor(#1FA27A, tol=$COLOR_TOLERANCE, region=${rectStr(regionB)}) 命中 (${colorB.x},${colorB.y}) score=${"%.4f".format(Locale.US, colorB.score)} scanned=${csB.scannedPixels} elapsed=${"%.3f".format(Locale.US, csB.elapsedMs)}ms；帧像素=0x${Integer.toHexString(bPixel).uppercase(Locale.US)}"
        }

        val aCoordMatch = hitA != null && colorA != null && hitA.x == colorA.x && hitA.y == colorA.y
        val bCoordMatch = hitB != null && colorB != null && hitB.x == colorB.x && hitB.y == colorB.y
        coordsJson = JSONObject()
            .put("pass", aCoordMatch && bCoordMatch)
            .put(
                "a",
                JSONObject()
                    .put("imageX", hitA?.x ?: JSONObject.NULL)
                    .put("imageY", hitA?.y ?: JSONObject.NULL)
                    .put("colorX", colorA?.x ?: JSONObject.NULL)
                    .put("colorY", colorA?.y ?: JSONObject.NULL)
                    .put("match", aCoordMatch),
            )
            .put(
                "b",
                JSONObject()
                    .put("imageX", hitB?.x ?: JSONObject.NULL)
                    .put("imageY", hitB?.y ?: JSONObject.NULL)
                    .put("colorX", colorB?.x ?: JSONObject.NULL)
                    .put("colorY", colorB?.y ?: JSONObject.NULL)
                    .put("match", bCoordMatch),
            )
        runCheck("coords_consistent_find_image_and_find_color") {
            check(aCoordMatch) { "findImage A (${hitA?.x},${hitA?.y}) 与 findColor A (${colorA?.x},${colorA?.y}) 坐标不一致" }
            check(bCoordMatch) { "findImage B (${hitB?.x},${hitB?.y}) 与 findColor B (${colorB?.x},${colorB?.y}) 坐标不一致" }
            "坐标一致：A findImage=(${hitA!!.x},${hitA.y})、findColor=(${colorA!!.x},${colorA.y})；B findImage=(${hitB!!.x},${hitB.y})、findColor=(${colorB!!.x},${colorB.y})；均为源图绝对坐标"
        }

        // 同 generation 连续 acquire 5 次 + findImage，copyCount 必须不变
        val beforeRepeat = pixelCache.snapshot()
        var acquireNsTotal = 0L
        var findNsTotal = 0L
        runCheck("repeated_acquire_same_generation_copy_count_unchanged") {
            repeat(REPEAT_ACQUIRE_COUNT) { index ->
                val tAcquire = System.nanoTime()
                val again = pixelCache.acquire(gen, bitmap)
                acquireNsTotal += System.nanoTime() - tAcquire
                check(again === buffer) { "第 ${index + 1} 次同 generation acquire 未复用同一 buffer" }
                val s = ImageSearchStats()
                val tFind = System.nanoTime()
                val hitAgain = ImageMatcher.findImage(prepA, again, regionA, TemplateMatchConfig(), s)
                findNsTotal += System.nanoTime() - tFind
                check(hitAgain != null && hitAgain.x == aLeft && hitAgain.y == aTop) {
                    "第 ${index + 1} 次重复 findImage 结果错误: $hitAgain"
                }
                check(s.hitCount == 1 && s.parameterError == null) { "第 ${index + 1} 次重复 findImage stats 错误: $s" }
            }
            val after = pixelCache.snapshot()
            check(after.copyCount == beforeRepeat.copyCount) { "同 generation 重复 acquire 不应新增全量拷贝: $beforeRepeat -> $after" }
            check(after.copyCount == baseCopy + 1) { "copyCount 应始终为首次 acquire 的 1 次: base=$baseCopy now=${after.copyCount}" }
            check(after.reuseCount == beforeRepeat.reuseCount + REPEAT_ACQUIRE_COUNT) {
                "reuseCount 应 +$REPEAT_ACQUIRE_COUNT: $beforeRepeat -> $after"
            }
            check(after.releaseCount == beforeRepeat.releaseCount) { "releaseCount 不应变化: $beforeRepeat -> $after" }
            "同 generation 连续 acquire+findImage ${REPEAT_ACQUIRE_COUNT} 次：每次返回同一 PixelBuffer 并命中 ($aLeft,$aTop)；copyCount 保持 ${after.copyCount}（delta=0）；reuseCount +${REPEAT_ACQUIRE_COUNT}（${after.reuseCount}）；平均 acquire ${"%.1f".format(Locale.US, acquireNsTotal / REPEAT_ACQUIRE_COUNT.toDouble())}ns、findImage ${"%.3f".format(Locale.US, findNsTotal / REPEAT_ACQUIRE_COUNT.toDouble() / 1_000_000.0)}ms"
        }
        val afterRepeat = pixelCache.snapshot()
        pixelBufferJson
            ?.put("repeatAcquireCount", REPEAT_ACQUIRE_COUNT)
            ?.put("repeatCopyDelta", afterRepeat.copyCount - snapAfterAcquire.copyCount)
            ?.put("repeatReuseDelta", afterRepeat.reuseCount - snapAfterAcquire.reuseCount)
            ?.put("copyCount", afterRepeat.copyCount)
            ?.put("reuseCount", afterRepeat.reuseCount)
            ?.put("releaseCount", afterRepeat.releaseCount)
            ?.put("repeatAcquireAvgNs", acquireNsTotal / REPEAT_ACQUIRE_COUNT.toDouble())
            ?.put("repeatFindAvgMs", findNsTotal / REPEAT_ACQUIRE_COUNT.toDouble() / 1_000_000.0)

        findImageJson = JSONObject()
            .put("regionA", rectStr(regionA))
            .put("regionB", rectStr(regionB))
            .put("a", imageResultJson("targetA", hitA, statsA, regionA))
            .put("b", imageResultJson("targetB", hitB, statsB, regionB))
            .put("notFound", realNotFoundJson)

        // 真实帧找色未命中：目标 B 区域内不存在目标 A 的唯一色
        val csNotFound = ColorSearchStats()
        val colorNotFound = ColorMatcher.findColor(buffer, UNIQUE_A_RGB, regionB, COLOR_TOLERANCE, csNotFound)
        val colorNotFoundJson = JSONObject()
            .put("pass", colorNotFound == null && csNotFound.hitCount == 0 && csNotFound.parameterError == null)
            .put("hit", colorNotFound != null)
            .put("hitCount", csNotFound.hitCount)
            .put("scannedPixels", csNotFound.scannedPixels)
            .put("elapsedMs", csNotFound.elapsedMs)
            .put("searchedRegion", csNotFound.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
            .put("parameterError", csNotFound.parameterError ?: JSONObject.NULL)
        failurePathsJson.put("colorNotFound", colorNotFoundJson)
        runCheck("find_color_not_found_returns_null") {
            check(colorNotFound == null) { "目标 B 区域不应出现目标 A 唯一色: $colorNotFound" }
            check(csNotFound.hitCount == 0 && csNotFound.parameterError == null) { "找色未命中 stats 错误: $csNotFound" }
            "findColor(#7A1FA2, tol=$COLOR_TOLERANCE) 在 region=${rectStr(regionB)} 返回 null（hitCount=0, scanned=${csNotFound.scannedPixels}, elapsed=${"%.3f".format(Locale.US, csNotFound.elapsedMs)}ms）"
        }

        findColorJson = JSONObject()
            .put("a", colorResultJson("targetA", colorA, csA, UNIQUE_A_RGB, regionA, buffer))
            .put("b", colorResultJson("targetB", colorB, csB, UNIQUE_B_RGB, regionB, buffer))
            .put("notFound", colorNotFoundJson)

        runSyntheticFailurePaths()

        mainHandler.postDelayed({ cleanupConnectedRun(buffer, bitmap) }, 80L)
        current?.renderStatus()
    }

    private fun cleanupConnectedRun(buffer: PixelBuffer, frameBitmap: Bitmap) {
        val pixelBefore = pixelCache.snapshot()
        ScreenshotCache.invalidate("app_check_end")
        pixelCache.invalidate()
        val cacheSnap = ScreenshotCache.snapshot()
        val pixelSnap = pixelCache.snapshot()

        val sReleased = ImageSearchStats()
        val releasedError = runCatching {
            ImageMatcher.findImage(
                preparedA!!,
                buffer,
                Rect(0, 0, max(1, buffer.width), max(1, buffer.height)),
                TemplateMatchConfig(),
                sReleased,
            )
        }.exceptionOrNull()
        val releasedMsg = releasedError?.message ?: "null"

        pixelBufferJson
            ?.put("copyCount", pixelSnap.copyCount)
            ?.put("reuseCount", pixelSnap.reuseCount)
            ?.put("releaseCount", pixelSnap.releaseCount)
            ?.put("hasBufferDuring", true)
            ?.put("hasBufferFinal", pixelSnap.hasBuffer)
            ?.put("releasedFinal", buffer.isReleased)
            ?.put("frameBitmapRecycled", frameBitmap.isRecycled)
            ?.put("recycledBaseline", recycledBaseline)
            ?.put("finalRecycledCount", cacheSnap.recycledCount)
            ?.put("releasedBufferFindImageError", releasedMsg)

        failurePathsJson.put(
            "releasedBufferAfterCleanup",
            JSONObject()
                .put("pass", releasedError is IllegalStateException && releasedMsg.contains("已释放"))
                .put("exception", releasedError?.let { it::class.java.simpleName } ?: JSONObject.NULL)
                .put("message", releasedMsg)
                .put("parameterError", sReleased.parameterError ?: JSONObject.NULL)
                .put("searchedRegion", sReleased.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                .put("searchedPixels", sReleased.searchedPixels)
                .put("hitCount", sReleased.hitCount),
        )

        runCheck("cleanup_releases_buffer_and_frame") {
            check(frameBitmap.isRecycled) { "T21 缓存失效后旧帧 Bitmap 未回收" }
            check(!cacheSnap.hasFrame && cacheSnap.frameCount == 0) { "T21 缓存未清空: $cacheSnap" }
            check(cacheSnap.recycledCount >= recycledBaseline + 1) {
                "recycledCount 增量不足: baseline=$recycledBaseline now=${cacheSnap.recycledCount}"
            }
            check(buffer.isReleased) { "PixelBufferCache.invalidate 后 buffer 未释放" }
            check(!pixelSnap.hasBuffer && pixelSnap.generation == null) { "PixelBufferCache 未清空: $pixelSnap" }
            check(pixelSnap.copyCount == baseCopy + 1) { "copyCount 应仅 +1: base=$baseCopy now=${pixelSnap.copyCount}" }
            check(pixelSnap.reuseCount == baseReuse + REPEAT_ACQUIRE_COUNT) { "reuseCount 应 +$REPEAT_ACQUIRE_COUNT: now=${pixelSnap.reuseCount}" }
            check(pixelSnap.releaseCount == pixelBefore.releaseCount + 1) { "releaseCount 应 +1: $pixelBefore -> $pixelSnap" }
            check(releasedError is IllegalStateException && releasedMsg.contains("已释放")) {
                "已释放 buffer 调用 findImage 应抛 IllegalStateException: $releasedError"
            }
            check(sReleased.parameterError == releasedMsg && sReleased.searchedRegion == null && sReleased.searchedPixels == 0L && sReleased.hitCount == 0) {
                "已释放 buffer findImage stats 错误: $sReleased"
            }
            "收尾 invalidate：旧帧 Bitmap 已回收（recycledCount $recycledBaseline→${cacheSnap.recycledCount}），T21 缓存清空；PixelBuffer 释放（releaseCount=${pixelSnap.releaseCount}），findImage 抛 IllegalStateException（$releasedMsg）且 stats.parameterError 记录；pixelCache copy=${pixelSnap.copyCount}（每帧仅 1 次）/ reuse=${pixelSnap.reuseCount} / release=${pixelSnap.releaseCount}，无泄漏"
        }
        finishRun("connected")
    }

    // ---------------------------------------------------------------------
    // 合成源图失败路径：未命中 / 越界 / 空 region / 非法 threshold / 未 prepare / 已释放 buffer
    // ---------------------------------------------------------------------
    private fun runSyntheticFailurePaths() {
        val w = 96
        val h = 72
        val tw = 20
        val th = 16
        val tpl = makePatternPixels(tw, th, 101L)
        val bg = makePatternPixels(w, h, 102L)
        embedPixels(bg, w, w, tpl, tw, th, 34, 22)
        val buf = PixelBuffer.wrap(w, h, bg)
        val tplBuf = PixelBuffer.wrap(tw, th, tpl)
        val prepared = ImageMatcher.prepare(tplBuf)
        tplBuf.release()
        try {
            // 1. 未命中
            val notFoundRegion = Rect(0, 0, 30, 72)
            val sNotFound = ImageSearchStats()
            val notFound = ImageMatcher.findImage(prepared, buf, notFoundRegion, TemplateMatchConfig(), sNotFound)
            failurePathsJson.put(
                "notFound",
                JSONObject()
                    .put("pass", notFound == null && sNotFound.hitCount == 0 && sNotFound.bestScore == null && sNotFound.parameterError == null)
                    .put("hit", notFound != null)
                    .put("hitCount", sNotFound.hitCount)
                    .put("bestScore", sNotFound.bestScore ?: JSONObject.NULL)
                    .put("parameterError", sNotFound.parameterError ?: JSONObject.NULL)
                    .put("region", rectStr(notFoundRegion))
                    .put("searchedRegion", sNotFound.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                    .put("searchedPixels", sNotFound.searchedPixels)
                    .put("elapsedMs", sNotFound.elapsedMs),
            )
            runCheck("failure_not_found_returns_null") {
                check(notFound == null) { "区域外不应命中: $notFound" }
                check(sNotFound.hitCount == 0 && sNotFound.bestScore == null && sNotFound.parameterError == null) { "未命中 stats 错误: $sNotFound" }
                check(sNotFound.searchedRegion == notFoundRegion && sNotFound.searchedPixels == rectArea(notFoundRegion)) { "未命中区域 stats 错误: $sNotFound" }
                "合成 96x72 源图（目标在 (34,22)）搜索 region=${rectStr(notFoundRegion)} 返回 null；hitCount=0, bestScore=null, parameterError=null, searchedPixels=${sNotFound.searchedPixels}"
            }

            // 2. region 完全越界
            val oobRegion = Rect(200, 200, 300, 300)
            val sOob = ImageSearchStats()
            val eOob = runCatching {
                ImageMatcher.findImage(prepared, buf, oobRegion, TemplateMatchConfig(), sOob)
            }.exceptionOrNull()
            val oobPass = eOob is IllegalArgumentException && eOob.message?.contains("完全超出") == true &&
                sOob.parameterError == eOob.message && sOob.searchedRegion == null && sOob.searchedPixels == 0L && sOob.hitCount == 0
            failurePathsJson.put(
                "regionOutOfBounds",
                JSONObject()
                    .put("pass", oobPass)
                    .put("region", rectStr(oobRegion))
                    .put("exception", eOob?.let { it::class.java.simpleName } ?: JSONObject.NULL)
                    .put("message", eOob?.message ?: JSONObject.NULL)
                    .put("parameterError", sOob.parameterError ?: JSONObject.NULL)
                    .put("searchedRegion", sOob.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                    .put("searchedPixels", sOob.searchedPixels)
                    .put("hitCount", sOob.hitCount),
            )
            runCheck("failure_region_out_of_bounds") {
                check(eOob is IllegalArgumentException) { "越界 region 应抛 IllegalArgumentException: $eOob" }
                check(eOob.message?.contains("完全超出") == true) { "越界异常消息错误: ${eOob.message}" }
                check(sOob.parameterError == eOob.message) { "stats.parameterError 应等于异常消息: ${sOob.parameterError}" }
                check(sOob.searchedRegion == null && sOob.searchedPixels == 0L && sOob.hitCount == 0) { "越界失败 stats 错误: $sOob" }
                "region=${rectStr(oobRegion)} 完全越界：抛 IllegalArgumentException（${eOob.message}），stats.parameterError 同步记录，searchedRegion=null、searchedPixels=0、hitCount=0"
            }

            // 3. 空 region
            val emptyRegion = Rect(30, 30, 30, 40)
            val sEmpty = ImageSearchStats()
            val eEmpty = runCatching {
                ImageMatcher.findImage(prepared, buf, emptyRegion, TemplateMatchConfig(), sEmpty)
            }.exceptionOrNull()
            val emptyPass = eEmpty is IllegalArgumentException && eEmpty.message?.contains("为空") == true &&
                sEmpty.parameterError == eEmpty.message && sEmpty.searchedRegion == null && sEmpty.searchedPixels == 0L && sEmpty.hitCount == 0
            failurePathsJson.put(
                "emptyRegion",
                JSONObject()
                    .put("pass", emptyPass)
                    .put("region", rectStr(emptyRegion))
                    .put("exception", eEmpty?.let { it::class.java.simpleName } ?: JSONObject.NULL)
                    .put("message", eEmpty?.message ?: JSONObject.NULL)
                    .put("parameterError", sEmpty.parameterError ?: JSONObject.NULL)
                    .put("searchedRegion", sEmpty.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                    .put("searchedPixels", sEmpty.searchedPixels)
                    .put("hitCount", sEmpty.hitCount),
            )
            runCheck("failure_empty_region") {
                check(eEmpty is IllegalArgumentException) { "空 region 应抛 IllegalArgumentException: $eEmpty" }
                check(eEmpty.message?.contains("为空") == true) { "空 region 异常消息错误: ${eEmpty.message}" }
                check(sEmpty.parameterError == eEmpty.message) { "stats.parameterError 应等于异常消息: ${sEmpty.parameterError}" }
                check(sEmpty.searchedRegion == null && sEmpty.searchedPixels == 0L && sEmpty.hitCount == 0) { "空 region 失败 stats 错误: $sEmpty" }
                "region=${rectStr(emptyRegion)} 为空：抛 IllegalArgumentException（${eEmpty.message}），stats.parameterError 同步记录，searchedRegion=null、searchedPixels=0、hitCount=0"
            }

            // 4. 非法 threshold
            val badConfig = TemplateMatchConfig(TemplateAlgorithm.NCC, 1.5f)
            val sBadCfg = ImageSearchStats()
            val eBadCfg = runCatching {
                ImageMatcher.findImage(prepared, buf, Rect(0, 0, w, h), badConfig, sBadCfg)
            }.exceptionOrNull()
            val badCfgPass = eBadCfg is IllegalArgumentException && eBadCfg.message?.contains("threshold") == true &&
                sBadCfg.parameterError == eBadCfg.message && sBadCfg.searchedRegion == null && sBadCfg.searchedPixels == 0L
            failurePathsJson.put(
                "invalidThreshold",
                JSONObject()
                    .put("pass", badCfgPass)
                    .put("threshold", badConfig.threshold.toDouble())
                    .put("exception", eBadCfg?.let { it::class.java.simpleName } ?: JSONObject.NULL)
                    .put("message", eBadCfg?.message ?: JSONObject.NULL)
                    .put("parameterError", sBadCfg.parameterError ?: JSONObject.NULL)
                    .put("searchedRegion", sBadCfg.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                    .put("searchedPixels", sBadCfg.searchedPixels)
                    .put("hitCount", sBadCfg.hitCount),
            )
            runCheck("failure_invalid_threshold") {
                check(eBadCfg is IllegalArgumentException) { "非法 threshold 应抛 IllegalArgumentException: $eBadCfg" }
                check(eBadCfg.message?.contains("threshold") == true) { "非法 threshold 异常消息错误: ${eBadCfg.message}" }
                check(sBadCfg.parameterError == eBadCfg.message) { "stats.parameterError 应等于异常消息: ${sBadCfg.parameterError}" }
                check(sBadCfg.searchedRegion == null && sBadCfg.searchedPixels == 0L && sBadCfg.hitCount == 0) { "非法 threshold 失败 stats 错误: $sBadCfg" }
                "threshold=1.5 越界：抛 IllegalArgumentException（${eBadCfg.message}），stats.parameterError 同步记录"
            }

            // 5. 模板未 prepare
            val notPrepared: PreparedTemplate? = null
            val sNoPrep = ImageSearchStats()
            val eNoPrep = runCatching {
                ImageMatcher.findImage(notPrepared, buf, Rect(0, 0, w, h), TemplateMatchConfig(), sNoPrep)
            }.exceptionOrNull()
            val noPrepPass = eNoPrep is IllegalArgumentException && eNoPrep.message?.contains("未 prepare") == true &&
                sNoPrep.parameterError == eNoPrep.message && sNoPrep.searchedRegion == null && sNoPrep.searchedPixels == 0L
            failurePathsJson.put(
                "notPrepared",
                JSONObject()
                    .put("pass", noPrepPass)
                    .put("exception", eNoPrep?.let { it::class.java.simpleName } ?: JSONObject.NULL)
                    .put("message", eNoPrep?.message ?: JSONObject.NULL)
                    .put("parameterError", sNoPrep.parameterError ?: JSONObject.NULL)
                    .put("searchedRegion", sNoPrep.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                    .put("searchedPixels", sNoPrep.searchedPixels)
                    .put("hitCount", sNoPrep.hitCount),
            )
            runCheck("failure_not_prepared") {
                check(eNoPrep is IllegalArgumentException) { "未 prepare 应抛 IllegalArgumentException: $eNoPrep" }
                check(eNoPrep.message?.contains("未 prepare") == true) { "未 prepare 异常消息错误: ${eNoPrep.message}" }
                check(sNoPrep.parameterError == eNoPrep.message) { "stats.parameterError 应等于异常消息: ${sNoPrep.parameterError}" }
                "prepared=null：抛 IllegalArgumentException（${eNoPrep.message}），stats.parameterError 同步记录"
            }

            // 6. 已释放源 buffer
            val releasedSrc = PixelBuffer.fromPixels(w, h, bg)
            releasedSrc.release()
            val sRel = ImageSearchStats()
            val eRel = runCatching {
                ImageMatcher.findImage(prepared, releasedSrc, Rect(0, 0, w, h), TemplateMatchConfig(), sRel)
            }.exceptionOrNull()
            val relPass = eRel is IllegalStateException && eRel.message?.contains("已释放") == true &&
                sRel.parameterError == eRel.message && sRel.searchedRegion == null && sRel.searchedPixels == 0L
            failurePathsJson.put(
                "releasedBuffer",
                JSONObject()
                    .put("pass", relPass)
                    .put("exception", eRel?.let { it::class.java.simpleName } ?: JSONObject.NULL)
                    .put("message", eRel?.message ?: JSONObject.NULL)
                    .put("parameterError", sRel.parameterError ?: JSONObject.NULL)
                    .put("searchedRegion", sRel.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                    .put("searchedPixels", sRel.searchedPixels)
                    .put("hitCount", sRel.hitCount),
            )
            runCheck("failure_released_buffer") {
                check(eRel is IllegalStateException) { "已释放 buffer 应抛 IllegalStateException: $eRel" }
                check(eRel.message?.contains("已释放") == true) { "已释放异常消息错误: ${eRel.message}" }
                check(sRel.parameterError == eRel.message) { "stats.parameterError 应等于异常消息: ${sRel.parameterError}" }
                "已释放源 buffer：抛 IllegalStateException（${eRel.message}），stats.parameterError 同步记录"
            }

            // 7. 找色空/越界 region 失败路径
            val csOob = ColorSearchStats()
            val eColorOob = runCatching {
                ColorMatcher.findColor(buf, UNIQUE_A_RGB, Rect(200, 200, 300, 300), COLOR_TOLERANCE, csOob)
            }.exceptionOrNull()
            val colorOobPass = eColorOob is IllegalArgumentException && eColorOob.message?.contains("完全超出") == true &&
                csOob.parameterError == eColorOob.message && csOob.searchedRegion == null && csOob.scannedPixels == 0L
            failurePathsJson.put(
                "colorRegionOutOfBounds",
                JSONObject()
                    .put("pass", colorOobPass)
                    .put("exception", eColorOob?.let { it::class.java.simpleName } ?: JSONObject.NULL)
                    .put("message", eColorOob?.message ?: JSONObject.NULL)
                    .put("parameterError", csOob.parameterError ?: JSONObject.NULL)
                    .put("searchedRegion", csOob.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                    .put("scannedPixels", csOob.scannedPixels)
                    .put("hitCount", csOob.hitCount),
            )
            runCheck("failure_color_region_out_of_bounds") {
                check(eColorOob is IllegalArgumentException) { "找色越界 region 应抛 IllegalArgumentException: $eColorOob" }
                check(eColorOob.message?.contains("完全超出") == true) { "找色越界异常消息错误: ${eColorOob.message}" }
                check(csOob.parameterError == eColorOob.message) { "ColorSearchStats.parameterError 应等于异常消息: ${csOob.parameterError}" }
                "findColor region=(200,200,300,300) 完全越界：抛 IllegalArgumentException（${eColorOob.message}），ColorSearchStats.parameterError 同步记录"
            }

            val csEmpty = ColorSearchStats()
            val eColorEmpty = runCatching {
                ColorMatcher.findColor(buf, UNIQUE_A_RGB, Rect(30, 30, 30, 40), COLOR_TOLERANCE, csEmpty)
            }.exceptionOrNull()
            val colorEmptyPass = eColorEmpty is IllegalArgumentException && eColorEmpty.message?.contains("为空") == true &&
                csEmpty.parameterError == eColorEmpty.message && csEmpty.searchedRegion == null && csEmpty.scannedPixels == 0L
            failurePathsJson.put(
                "colorEmptyRegion",
                JSONObject()
                    .put("pass", colorEmptyPass)
                    .put("exception", eColorEmpty?.let { it::class.java.simpleName } ?: JSONObject.NULL)
                    .put("message", eColorEmpty?.message ?: JSONObject.NULL)
                    .put("parameterError", csEmpty.parameterError ?: JSONObject.NULL)
                    .put("searchedRegion", csEmpty.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                    .put("scannedPixels", csEmpty.scannedPixels)
                    .put("hitCount", csEmpty.hitCount),
            )
            runCheck("failure_color_empty_region") {
                check(eColorEmpty is IllegalArgumentException) { "找色空 region 应抛 IllegalArgumentException: $eColorEmpty" }
                check(eColorEmpty.message?.contains("为空") == true) { "找色空 region 异常消息错误: ${eColorEmpty.message}" }
                check(csEmpty.parameterError == eColorEmpty.message) { "ColorSearchStats.parameterError 应等于异常消息: ${csEmpty.parameterError}" }
                "findColor region=(30,30,30,40) 为空：抛 IllegalArgumentException（${eColorEmpty.message}），ColorSearchStats.parameterError 同步记录"
            }
        } finally {
            buf.release()
        }
    }

    // ---------------------------------------------------------------------
    // UI 与状态导出
    // ---------------------------------------------------------------------
    private fun renderStatus() {
        if (!::statusView.isInitialized) return
        val snap = ScriptAccessibilityService.snapshot()
        statusView.text = formatStatus(snap)
        actionView.text = if (actions.isEmpty()) "动作记录：（无）" else actions.joinToString("\n")
        runCatching { writeSnapshot(snap) }
            .onFailure { Log.e(TAG, "write snapshot failed", it) }
    }

    private fun formatStatus(s: AccessibilityServiceSnapshot): String {
        val pc = pixelCache.snapshot()
        val c = s.screenshotCache
        val lines = mutableListOf<String>()
        lines += "connected=${s.connected} status=${s.status} connectionCount=${s.connectionCount}"
        lines += "configWarnings=${s.configWarnings}"
        lines += "lastError=${s.lastError?.code ?: "none"}"
        lines += "fullChain: phase=$fullPhase done=$fullDone pass=$fullPass checks=${checks.size}"
        lines += "pixelCache: generation=${pc.generation ?: "none"} hasBuffer=${pc.hasBuffer} " +
            "size=${pc.width}x${pc.height} copy=${pc.copyCount} reuse=${pc.reuseCount} release=${pc.releaseCount}"
        lines += "screenshotCache: generation=${c.generation} hasFrame=${c.hasFrame} frames=${c.frameCount} " +
            "recycled=${c.recycledCount} invalidate=${c.invalidateCount}"
        return lines.joinToString("\n")
    }

    private fun writeSnapshot(s: AccessibilityServiceSnapshot) {
        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "unknown"

        fun checksJson(list: Collection<CheckRecord>): JSONArray = JSONArray(list.map {
            JSONObject()
                .put("name", it.name)
                .put("pass", it.pass)
                .put("detail", it.detail)
        })

        val allLogs = AccessibilityLog.recentEntries()
        val tailLogs = if (allLogs.size > MAX_RECENT_LOGS) allLogs.takeLast(MAX_RECENT_LOGS) else allLogs

        val json = JSONObject()
            .put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
            .put("package", packageName)
            .put("versionName", versionName)
            .put(
                "fullChain",
                JSONObject()
                    .put("done", fullDone)
                    .put("pass", fullPass)
                    .put("phase", fullPhase)
                    .put("count", checks.size)
                    .put("passed", checks.count { it.pass })
                    .put("failed", checks.count { !it.pass }),
            )
            .put("service", serviceJson(s))
            .put("screenshot", screenshotJson ?: JSONObject.NULL)
            .put("pixelBuffer", pixelBufferJson ?: JSONObject.NULL)
            .put("targets", targetsJson ?: JSONObject.NULL)
            .put("findImage", findImageJson ?: JSONObject.NULL)
            .put("findColor", findColorJson ?: JSONObject.NULL)
            .put("coordsConsistent", coordsJson ?: JSONObject.NULL)
            .put("failurePaths", failurePathsJson)
            .put("checks", checksJson(checks.toList()))
            .put("recentLogsTotal", allLogs.size)
            .put(
                "recentLogs",
                JSONArray(
                    tailLogs.map {
                        JSONObject()
                            .put("atElapsedMs", it.atElapsedMs)
                            .put("level", it.level)
                            .put("message", it.message)
                    },
                ),
            )
            .put("actions", JSONArray(actions.toList()))

        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, STATE_FILE_NAME)
        val tmp = File(dir, "$STATE_FILE_NAME.tmp")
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
            setBackgroundColor(Palette.accent)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
