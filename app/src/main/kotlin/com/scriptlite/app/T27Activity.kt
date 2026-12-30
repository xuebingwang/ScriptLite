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
import com.scriptlite.image.RegionConstraints
import com.scriptlite.image.RegionLimitConfig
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
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * T27 图色性能与区域约束验收页（`:app` 内部页面，exported=false）。
 *
 * 复用正式链路：`ScreenshotCache` → `PixelBufferCache` → `ImageMatcher` / `ColorMatcher`。
 * - 真实帧分段耗时：截图、PixelBuffer 首次 acquire、同帧复用 acquire、模板 prepare、findImage、findColor；
 *   每个性能项记录样本列表、平均/最小/最大/P50/P95 与预算断言；
 * - 同帧复用：同 generation 连续 acquire 5 次 `copyCount` 不变；
 * - 区域约束：region 必填/越界裁剪、最小区域拒绝、单次扫描像素上限（默认 1,000,000）拒绝、
 *   自定义上限边界、多结果 maxResults 上限与提前结束；
 * - 失败路径：未命中/越界/空 region/非法 threshold/未 prepare/已释放 buffer 等不崩溃且 stats 可观测；
 * - NCC@0.90 真实帧复核：默认参数与阈值扫描（0.80/0.90/0.95/0.99）+ 不存在模板 C 未命中；
 * - 结果导出 `getExternalFilesDir(null)/app-t27-state.json`，供 `scripts/verify_app_t27.py` 断言并生成性能报告。
 *
 * 不新增权限、不引入依赖、不申请 INTERNET；不修改底部四页导航与隐私门禁。
 */
class T27Activity : Activity() {
    companion object {
        private const val TAG = "T27Perf"
        private const val STATE_FILE_NAME = "app-t27-state.json"
        private const val MAX_ACTIONS = 240
        private const val MAX_CHECKS = 180
        private const val MAX_RECENT_LOGS = 80
        private const val REPEAT_ACQUIRE_COUNT = 5
        private const val PERF_IMAGE_SAMPLES = 20
        private const val PERF_COLOR_SAMPLES = 20
        private const val PERF_LARGE_SAMPLES = 5
        private const val IMAGE_P95_BUDGET_MS = 150.0
        private const val IMAGE_MAX_BUDGET_MS = 500.0
        private const val COLOR_P95_BUDGET_MS = 100.0
        private const val COLOR_MAX_BUDGET_MS = 500.0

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
        private const val LARGE_REGION_SIZE = 500
        private const val SOLID_W = 64
        private const val SOLID_H = 48
        private const val SOLID_RGB = 0x336699

        private val DEFAULT_AVOID_RGB = intArrayOf(UNIQUE_A_RGB, UNIQUE_B_RGB)

        private data class CheckRecord(val name: String, val pass: Boolean, val detail: String)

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
        private var perfJson: JSONObject? = null
        private var constraintsJson: JSONObject = JSONObject()
        private var findImageJson: JSONObject? = null
        private var findColorJson: JSONObject? = null
        private var coordsJson: JSONObject? = null
        private var nccReviewJson: JSONObject? = null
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
        private var chainStartRealtime = 0L

        private val pixelCache = PixelBufferCache()

        @Volatile
        private var current: T27Activity? = null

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
            AccessibilityLog.i("app t27: $message")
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
            if (!record.pass) AccessibilityLog.e("app t27 check failed: $name: ${record.detail}")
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
                .put("screenshotSuccessCount", s.screenshotSuccessCount)
                .put("screenshotFailureCount", s.screenshotFailureCount)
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
            .put("maxScanPixels", stats.maxScanPixels)
            .put("rejected", stats.rejected)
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

        private fun colorStatsJson(stats: ColorSearchStats): JSONObject = JSONObject()
            .put("elapsedNanos", stats.elapsedNanos)
            .put("elapsedMs", stats.elapsedMs)
            .put("scannedPixels", stats.scannedPixels)
            .put("hitCount", stats.hitCount)
            .putN("searchedRegion", stats.searchedRegion?.let { rectStr(it) })
            .put("maxScanPixels", stats.maxScanPixels)
            .put("maxResults", stats.maxResults)
            .put("resultLimitReached", stats.resultLimitReached)
            .put("rejected", stats.rejected)
            .putN("parameterError", stats.parameterError)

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
            .put("stats", colorStatsJson(stats))

        private fun percentile(sorted: List<Double>, p: Int): Double {
            if (sorted.isEmpty()) return 0.0
            val rank = ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size) - 1
            return sorted[rank]
        }

        private fun addPerfSection(
            name: String,
            samples: List<Double>,
            p95BudgetMs: Double,
            maxBudgetMs: Double,
            extra: JSONObject? = null,
        ): JSONObject {
            val sorted = samples.sorted()
            val count = sorted.size
            val avg = if (count == 0) 0.0 else sorted.sum() / count
            val min = sorted.firstOrNull() ?: 0.0
            val max = sorted.lastOrNull() ?: 0.0
            val p50 = percentile(sorted, 50)
            val p95 = percentile(sorted, 95)
            val pass = count > 0 && p95 <= p95BudgetMs && max <= maxBudgetMs
            val obj = JSONObject()
                .put("op", name)
                .put("count", count)
                .put("samplesMs", JSONArray(sorted))
                .put("avgMs", avg)
                .put("minMs", min)
                .put("maxMs", max)
                .put("p50Ms", p50)
                .put("p95Ms", p95)
                .put("p95BudgetMs", p95BudgetMs)
                .put("maxBudgetMs", maxBudgetMs)
                .put("pass", pass)
            extra?.let { ex -> for (k in ex.keys()) obj.put(k, ex.get(k)) }
            perfJson?.getJSONObject("sections")?.put(name, obj)
            runCheck("perf_$name") {
                check(count > 0) { "性能样本为空" }
                check(pass) {
                    "P95=${"%.3f".format(Locale.US, p95)}ms（预算 ≤${p95BudgetMs}ms）" +
                        " 最大=${"%.3f".format(Locale.US, max)}ms（预算 ≤${maxBudgetMs}ms）"
                }
                "$name ${count} 次样本：avg=${"%.3f".format(Locale.US, avg)}ms " +
                    "p50=${"%.3f".format(Locale.US, p50)}ms p95=${"%.3f".format(Locale.US, p95)}ms " +
                    "max=${"%.3f".format(Locale.US, max)}ms（P95 预算 ≤${p95BudgetMs}ms，最大预算 ≤${maxBudgetMs}ms）"
            }
            return obj
        }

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
            nccReviewJson = null
            constraintsJson = JSONObject()
            perfJson = JSONObject()
                .put("screenshotMs", 0.0)
                .put("pixelBufferFirstAcquireMs", 0.0)
                .put("pixelBufferReuseAvgNs", 0.0)
                .put("templatePrepareMs", 0.0)
                .put("totalChainMs", 0.0)
                .put("sections", JSONObject())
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
            text = "图色性能与区域约束（T27）"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Palette.textPrimary)
        })
        root.addView(TextView(this).apply {
            text = "真实帧分段耗时（截图/PixelBuffer/findImage/findColor）、P95/最大单次、同帧 copyCount=1、区域约束拒绝可观测与 NCC@0.90 复核"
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

        root.addView(button("运行性能与区域约束验收") { runFullChain() })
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
        perfJson = null
        constraintsJson = JSONObject()
        findImageJson = null
        findColorJson = null
        coordsJson = null
        nccReviewJson = null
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

    private fun runDisconnectedChain(snap: AccessibilityServiceSnapshot) {
        if (::scrollView.isInitialized) {
            scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
        }
        resetRunState("disconnected")
        addAction("full chain start: phase=disconnected status=${snap.status} connected=${snap.connected}")
        ScreenshotCache.invalidate("app_t27_disconnected_start")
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
                ScreenshotCache.invalidate("app_t27_disconnected_unexpected_frame")
            }
        }
        runSyntheticFailurePaths()
        runSyntheticConstraintChecks()
        finishRun("disconnected")
    }

    // ---------------------------------------------------------------------
    // 已连接链路：真实帧 → PixelBufferCache → 性能采样 → 区域约束 → NCC 复核 → 失败路径 → 清理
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
        ScreenshotCache.invalidate("app_t27_start")
        val pcBase = pixelCache.snapshot()
        baseCopy = pcBase.copyCount
        baseReuse = pcBase.reuseCount
        baseRelease = pcBase.releaseCount
        recycledBaseline = ScreenshotCache.snapshot().recycledCount

        chainStartRealtime = SystemClock.elapsedRealtime()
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
                runSyntheticConstraintChecks()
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

        perfJson
            ?.put("screenshotMs", elapsed.toDouble())
            ?.put("templatePrepareMs", prepareMs)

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
        perfJson?.put("pixelBufferFirstAcquireMs", copyMs.toDouble())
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
            check(statsA.maxScanPixels == RegionConstraints.DEFAULT_MAX_SCAN_PIXELS && !statsA.rejected) { "目标 A 约束 stats 错误: $statsA" }
            check(statsA.parameterError == null && statsA.elapsedNanos > 0L) { "目标 A stats 错误: $statsA" }
            "默认 NCC+0.90 在 region=${rectStr(regionA)} 命中目标 A 左上角 (${hitA.x},${hitA.y}) score=${"%.4f".format(Locale.US, hitA.score)} width=${hitA.width} height=${hitA.height}；searchedPixels=${statsA.searchedPixels} hitCount=${statsA.hitCount} maxScanPixels=${statsA.maxScanPixels} elapsed=${"%.3f".format(Locale.US, statsA.elapsedMs)}ms"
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
            check(statsB.maxScanPixels == RegionConstraints.DEFAULT_MAX_SCAN_PIXELS && !statsB.rejected) { "目标 B 约束 stats 错误: $statsB" }
            check(statsB.parameterError == null && statsB.elapsedNanos > 0L) { "目标 B stats 错误: $statsB" }
            "默认 NCC+0.90 在 region=${rectStr(regionB)} 命中目标 B 左上角 (${hitB.x},${hitB.y}) score=${"%.4f".format(Locale.US, hitB.score)} width=${hitB.width} height=${hitB.height}；searchedPixels=${statsB.searchedPixels} hitCount=${statsB.hitCount} maxScanPixels=${statsB.maxScanPixels} elapsed=${"%.3f".format(Locale.US, statsB.elapsedMs)}ms"
        }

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
            check(csA.maxScanPixels == RegionConstraints.DEFAULT_MAX_SCAN_PIXELS && !csA.rejected) { "findColor A 约束 stats 错误: $csA" }
            val expectedScanned = (aTop - regionA.top).toLong() * regionA.width() + (aLeft - regionA.left) + 1L
            check(csA.scannedPixels == expectedScanned && csA.scannedPixels < rectArea(regionA)) {
                "findColor A 首命中提前结束 scanned 错误: scanned=${csA.scannedPixels} expected=$expectedScanned area=${rectArea(regionA)}"
            }
            "findColor(#7A1FA2, tol=$COLOR_TOLERANCE, region=${rectStr(regionA)}) 命中 (${colorA.x},${colorA.y}) score=${"%.4f".format(Locale.US, colorA.score)} scanned=${csA.scannedPixels}/${rectArea(regionA)}（首命中提前结束）elapsed=${"%.3f".format(Locale.US, csA.elapsedMs)}ms；帧像素=0x${Integer.toHexString(aPixel).uppercase(Locale.US)}"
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
            val expectedScanned = (bTop - regionB.top).toLong() * regionB.width() + (bLeft - regionB.left) + 1L
            check(csB.scannedPixels == expectedScanned && csB.scannedPixels < rectArea(regionB)) {
                "findColor B 首命中提前结束 scanned 错误: scanned=${csB.scannedPixels} expected=$expectedScanned area=${rectArea(regionB)}"
            }
            "findColor(#1FA27A, tol=$COLOR_TOLERANCE, region=${rectStr(regionB)}) 命中 (${colorB.x},${colorB.y}) score=${"%.4f".format(Locale.US, colorB.score)} scanned=${csB.scannedPixels}/${rectArea(regionB)}（首命中提前结束）elapsed=${"%.3f".format(Locale.US, csB.elapsedMs)}ms；帧像素=0x${Integer.toHexString(bPixel).uppercase(Locale.US)}"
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
        val reuseAvgNs = acquireNsTotal / REPEAT_ACQUIRE_COUNT.toDouble()
        perfJson?.put("pixelBufferReuseAvgNs", reuseAvgNs)
        pixelBufferJson
            ?.put("repeatAcquireCount", REPEAT_ACQUIRE_COUNT)
            ?.put("repeatCopyDelta", afterRepeat.copyCount - snapAfterAcquire.copyCount)
            ?.put("repeatReuseDelta", afterRepeat.reuseCount - snapAfterAcquire.reuseCount)
            ?.put("copyCount", afterRepeat.copyCount)
            ?.put("reuseCount", afterRepeat.reuseCount)
            ?.put("releaseCount", afterRepeat.releaseCount)
            ?.put("repeatAcquireAvgNs", reuseAvgNs)
            ?.put("repeatFindAvgMs", findNsTotal / REPEAT_ACQUIRE_COUNT.toDouble() / 1_000_000.0)

        findImageJson = JSONObject()
            .put("regionA", rectStr(regionA))
            .put("regionB", rectStr(regionB))
            .put("a", imageResultJson("targetA", hitA, statsA, regionA))
            .put("b", imageResultJson("targetB", hitB, statsB, regionB))
            .put("notFound", realNotFoundJson)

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
            .put("stats", colorStatsJson(csNotFound))
        failurePathsJson.put("colorNotFound", colorNotFoundJson)
        runCheck("find_color_not_found_returns_null") {
            check(colorNotFound == null) { "目标 B 区域不应出现目标 A 唯一色: $colorNotFound" }
            check(csNotFound.hitCount == 0 && csNotFound.parameterError == null) { "找色未命中 stats 错误: $csNotFound" }
            check(csNotFound.scannedPixels == rectArea(regionB)) { "找色未命中应全扫描: $csNotFound" }
            "findColor(#7A1FA2, tol=$COLOR_TOLERANCE) 在 region=${rectStr(regionB)} 返回 null（hitCount=0, scanned=${csNotFound.scannedPixels}, elapsed=${"%.3f".format(Locale.US, csNotFound.elapsedMs)}ms）"
        }

        findColorJson = JSONObject()
            .put("a", colorResultJson("targetA", colorA, csA, UNIQUE_A_RGB, regionA, buffer))
            .put("b", colorResultJson("targetB", colorB, csB, UNIQUE_B_RGB, regionB, buffer))
            .put("notFound", colorNotFoundJson)

        runRealFrameConstraints(frame, buffer, regionA, regionB, prepA, prepB, aLeft, aTop, bLeft, bTop)
        runPerformanceSamples(buffer, regionA, regionB, prepA, prepB, aLeft, aTop, bLeft, bTop)
        runNccReview(buffer, regionA, regionB, prepA, prepB, prepC, statsA, statsB, hitC, aLeft, aTop, bLeft, bTop)
        runSyntheticFailurePaths()
        runSyntheticConstraintChecks()

        mainHandler.postDelayed({ cleanupConnectedRun(buffer, bitmap, regionA) }, 80L)
        current?.renderStatus()
    }

    // ---------------------------------------------------------------------
    // 真实帧区域约束：越界裁剪 / 最小区域 / 单次扫描上限 / 精确边界
    // ---------------------------------------------------------------------
    private fun runRealFrameConstraints(
        frame: com.scriptlite.a11y.ScreenshotFrame,
        buffer: PixelBuffer,
        regionA: Rect,
        regionB: Rect,
        prepA: PreparedTemplate,
        prepB: PreparedTemplate,
        aLeft: Int,
        aTop: Int,
        bLeft: Int,
        bTop: Int,
    ) {
        val aRight = aLeft + TARGET_A_WIDTH
        val aBottom = aTop + TARGET_A_HEIGHT
        val frameWidth = frame.width
        val frameHeight = frame.height
        val defaultLimits = RegionLimitConfig()

        // 1. 找图越界裁剪（左/上越界）
        val imageClipInput = Rect(-10, regionA.top, aRight + REGION_PAD_PX, aBottom + REGION_PAD_PX)
        val imageClipExpected = Rect(0, regionA.top, aRight + REGION_PAD_PX, aBottom + REGION_PAD_PX)
        val sClipImg = ImageSearchStats()
        val hClipImg = ImageMatcher.findImage(prepA, buffer, imageClipInput, TemplateMatchConfig(), sClipImg, defaultLimits)
        val imageClipPass = hClipImg != null && hClipImg.x == aLeft && hClipImg.y == aTop &&
            sClipImg.searchedRegion == imageClipExpected && sClipImg.searchedPixels == rectArea(imageClipExpected) &&
            !sClipImg.rejected && sClipImg.parameterError == null
        constraintsJson.put(
            "regionClipImage",
            JSONObject()
                .put("pass", imageClipPass)
                .put("inputRegion", rectStr(imageClipInput))
                .put("clippedRegion", sClipImg.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                .put("expectedClipped", rectStr(imageClipExpected))
                .put("searchedPixels", sClipImg.searchedPixels)
                .put("hit", hClipImg != null)
                .putN("x", hClipImg?.x)
                .putN("y", hClipImg?.y)
                .put("rejected", sClipImg.rejected)
                .putN("parameterError", sClipImg.parameterError)
                .put("stats", imageStatsJson(sClipImg)),
        )
        runCheck("constraint_region_clip_image") {
            check(imageClipPass) { "找图越界裁剪失败: input=$imageClipInput stats=$sClipImg hit=$hClipImg" }
            "findImage region=${rectStr(imageClipInput)} 自动裁剪为 ${rectStr(imageClipExpected)}（searchedPixels=${sClipImg.searchedPixels}），仍命中源图绝对坐标 ($aLeft,$aTop)，rejected=false"
        }

        // 2. 找色越界裁剪（右/下越界）
        val colorClipInput = Rect(regionA.left, regionA.top, frameWidth + 100, regionA.bottom)
        val colorClipExpected = Rect(regionA.left, regionA.top, frameWidth, regionA.bottom)
        val csClipColor = ColorSearchStats()
        val pClipColor = ColorMatcher.findColor(buffer, UNIQUE_A_RGB, colorClipInput, COLOR_TOLERANCE, csClipColor, defaultLimits)
        val colorClipPass = pClipColor != null && pClipColor.x == aLeft && pClipColor.y == aTop &&
            csClipColor.searchedRegion == colorClipExpected && !csClipColor.rejected && csClipColor.parameterError == null
        constraintsJson.put(
            "regionClipColor",
            JSONObject()
                .put("pass", colorClipPass)
                .put("inputRegion", rectStr(colorClipInput))
                .put("clippedRegion", csClipColor.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                .put("expectedClipped", rectStr(colorClipExpected))
                .put("scannedPixels", csClipColor.scannedPixels)
                .put("hit", pClipColor != null)
                .putN("x", pClipColor?.x)
                .putN("y", pClipColor?.y)
                .put("rejected", csClipColor.rejected)
                .putN("parameterError", csClipColor.parameterError)
                .put("stats", colorStatsJson(csClipColor)),
        )
        runCheck("constraint_region_clip_color") {
            check(colorClipPass) { "找色越界裁剪失败: input=$colorClipInput stats=$csClipColor hit=$pClipColor" }
            "findColor region=${rectStr(colorClipInput)} 自动裁剪为 ${rectStr(colorClipExpected)}，命中 ($aLeft,$aTop)，scanned=${csClipColor.scannedPixels}，rejected=false"
        }

        // 3. 最小区域拒绝（默认 1x1；显式调大后裁剪结果小于最小区域即拒绝）
        val minLimits = RegionLimitConfig(
            minWidth = regionA.width() + 1,
            minHeight = regionA.height() + 1,
            maxScanPixels = RegionConstraints.DEFAULT_MAX_SCAN_PIXELS,
        )
        val sMinImg = ImageSearchStats()
        val eMinImg = runCatching {
            ImageMatcher.findImage(prepA, buffer, regionA, TemplateMatchConfig(), sMinImg, minLimits)
        }.exceptionOrNull()
        val minImgPass = eMinImg is IllegalArgumentException && eMinImg.message?.contains("小于最小区域") == true &&
            sMinImg.rejected && sMinImg.parameterError == eMinImg.message &&
            sMinImg.searchedRegion == null && sMinImg.searchedPixels == 0L && sMinImg.hitCount == 0
        constraintsJson.put(
            "minRegionImage",
            JSONObject()
                .put("pass", minImgPass)
                .put("region", rectStr(regionA))
                .put("minWidth", minLimits.minWidth)
                .put("minHeight", minLimits.minHeight)
                .putN("exception", eMinImg?.let { it::class.java.simpleName })
                .putN("message", eMinImg?.message)
                .putN("parameterError", sMinImg.parameterError)
                .put("rejected", sMinImg.rejected)
                .put("searchedPixels", sMinImg.searchedPixels)
                .put("hitCount", sMinImg.hitCount),
        )
        runCheck("constraint_min_region_image_rejected") {
            check(minImgPass) { "找图最小区域拒绝失败: e=$eMinImg stats=$sMinImg" }
            "findImage 显式最小区域 ${minLimits.minWidth}x${minLimits.minHeight} 拒绝 region=${rectStr(regionA)}（${regionA.width()}x${regionA.height()}）：抛 IllegalArgumentException（${eMinImg?.message}），stats.rejected=true、searchedPixels=0"
        }

        val csMinColor = ColorSearchStats()
        val eMinColor = runCatching {
            ColorMatcher.findColor(buffer, UNIQUE_A_RGB, regionA, COLOR_TOLERANCE, csMinColor, minLimits)
        }.exceptionOrNull()
        val minColorPass = eMinColor is IllegalArgumentException && eMinColor.message?.contains("小于最小区域") == true &&
            csMinColor.rejected && csMinColor.parameterError == eMinColor.message &&
            csMinColor.searchedRegion == null && csMinColor.scannedPixels == 0L && csMinColor.hitCount == 0
        constraintsJson.put(
            "minRegionColor",
            JSONObject()
                .put("pass", minColorPass)
                .put("region", rectStr(regionA))
                .put("minWidth", minLimits.minWidth)
                .put("minHeight", minLimits.minHeight)
                .putN("exception", eMinColor?.let { it::class.java.simpleName })
                .putN("message", eMinColor?.message)
                .putN("parameterError", csMinColor.parameterError)
                .put("rejected", csMinColor.rejected)
                .put("scannedPixels", csMinColor.scannedPixels)
                .put("hitCount", csMinColor.hitCount),
        )
        runCheck("constraint_min_region_color_rejected") {
            check(minColorPass) { "找色最小区域拒绝失败: e=$eMinColor stats=$csMinColor" }
            "findColor 显式最小区域 ${minLimits.minWidth}x${minLimits.minHeight} 拒绝 region=${rectStr(regionA)}：抛 IllegalArgumentException（${eMinColor?.message}），stats.rejected=true、scannedPixels=0"
        }

        // 4. 单次扫描像素上限：默认全屏 1264x2800=3,542,000 > 1,000,000，直接拒绝不进入扫描/匹配
        val fullRegion = Rect(0, 0, frameWidth, frameHeight)
        val fullPixels = rectArea(fullRegion)
        val sMaxImg = ImageSearchStats()
        val eMaxImg = runCatching {
            ImageMatcher.findImage(prepA, buffer, fullRegion, TemplateMatchConfig(), sMaxImg)
        }.exceptionOrNull()
        val maxImgPass = eMaxImg is IllegalArgumentException && eMaxImg.message?.contains("超过单次扫描上限") == true &&
            sMaxImg.rejected && sMaxImg.parameterError == eMaxImg.message &&
            sMaxImg.searchedRegion == null && sMaxImg.searchedPixels == 0L && sMaxImg.hitCount == 0 &&
            sMaxImg.maxScanPixels == RegionConstraints.DEFAULT_MAX_SCAN_PIXELS
        constraintsJson.put(
            "maxScanImageDefault",
            JSONObject()
                .put("pass", maxImgPass)
                .put("region", rectStr(fullRegion))
                .put("pixels", fullPixels)
                .put("maxScanPixels", RegionConstraints.DEFAULT_MAX_SCAN_PIXELS)
                .putN("exception", eMaxImg?.let { it::class.java.simpleName })
                .putN("message", eMaxImg?.message)
                .putN("parameterError", sMaxImg.parameterError)
                .put("rejected", sMaxImg.rejected)
                .put("searchedPixels", sMaxImg.searchedPixels)
                .put("hitCount", sMaxImg.hitCount),
        )
        runCheck("constraint_max_scan_image_default_rejected") {
            check(maxImgPass) { "找图单次扫描上限拒绝失败: e=$eMaxImg stats=$sMaxImg" }
            "findImage 默认单次扫描上限 ${RegionConstraints.DEFAULT_MAX_SCAN_PIXELS} 拒绝全屏 region=${rectStr(fullRegion)}（$fullPixels 像素）：抛 IllegalArgumentException（${eMaxImg?.message}），stats.rejected=true、searchedPixels=0、未进入匹配"
        }

        val csMaxColor = ColorSearchStats()
        val eMaxColor = runCatching {
            ColorMatcher.findColor(buffer, UNIQUE_A_RGB, fullRegion, COLOR_TOLERANCE, csMaxColor)
        }.exceptionOrNull()
        val maxColorPass = eMaxColor is IllegalArgumentException && eMaxColor.message?.contains("超过单次扫描上限") == true &&
            csMaxColor.rejected && csMaxColor.parameterError == eMaxColor.message &&
            csMaxColor.searchedRegion == null && csMaxColor.scannedPixels == 0L && csMaxColor.hitCount == 0 &&
            csMaxColor.maxScanPixels == RegionConstraints.DEFAULT_MAX_SCAN_PIXELS
        constraintsJson.put(
            "maxScanColorDefault",
            JSONObject()
                .put("pass", maxColorPass)
                .put("region", rectStr(fullRegion))
                .put("pixels", fullPixels)
                .put("maxScanPixels", RegionConstraints.DEFAULT_MAX_SCAN_PIXELS)
                .putN("exception", eMaxColor?.let { it::class.java.simpleName })
                .putN("message", eMaxColor?.message)
                .putN("parameterError", csMaxColor.parameterError)
                .put("rejected", csMaxColor.rejected)
                .put("scannedPixels", csMaxColor.scannedPixels)
                .put("hitCount", csMaxColor.hitCount),
        )
        runCheck("constraint_max_scan_color_default_rejected") {
            check(maxColorPass) { "找色单次扫描上限拒绝失败: e=$eMaxColor stats=$csMaxColor" }
            "findColor 默认单次扫描上限 ${RegionConstraints.DEFAULT_MAX_SCAN_PIXELS} 拒绝全屏 region=${rectStr(fullRegion)}（$fullPixels 像素）：抛 IllegalArgumentException（${eMaxColor?.message}），stats.rejected=true、scannedPixels=0、未进入扫描"
        }

        // 5. 找图自定义扫描上限边界：恰好等于区域面积允许，少 1 像素拒绝
        val areaA = rectArea(regionA)
        val sOkLimit = ImageSearchStats()
        val hOkLimit = ImageMatcher.findImage(
            prepA,
            buffer,
            regionA,
            TemplateMatchConfig(),
            sOkLimit,
            RegionLimitConfig(maxScanPixels = areaA),
        )
        val sRejLimit = ImageSearchStats()
        val eRejLimit = runCatching {
            ImageMatcher.findImage(
                prepA,
                buffer,
                regionA,
                TemplateMatchConfig(),
                sRejLimit,
                RegionLimitConfig(maxScanPixels = areaA - 1),
            )
        }.exceptionOrNull()
        val boundaryPass = hOkLimit != null && hOkLimit.x == aLeft && hOkLimit.y == aTop &&
            !sOkLimit.rejected && sOkLimit.searchedPixels == areaA &&
            eRejLimit is IllegalArgumentException && eRejLimit.message?.contains("超过单次扫描上限") == true &&
            sRejLimit.rejected && sRejLimit.searchedPixels == 0L
        constraintsJson.put(
            "imageCustomLimitBoundary",
            JSONObject()
                .put("pass", boundaryPass)
                .put("region", rectStr(regionA))
                .put("areaPixels", areaA)
                .put("acceptedHit", hOkLimit != null)
                .put("acceptedRejected", sOkLimit.rejected)
                .put("acceptedSearchedPixels", sOkLimit.searchedPixels)
                .putN("rejectedException", eRejLimit?.let { it::class.java.simpleName })
                .putN("rejectedMessage", eRejLimit?.message)
                .put("rejectedRejected", sRejLimit.rejected)
                .put("rejectedSearchedPixels", sRejLimit.searchedPixels),
        )
        runCheck("constraint_image_custom_limit_boundary") {
            check(boundaryPass) { "找图自定义上限边界失败: ok=$hOkLimit/${sOkLimit.searchedPixels} rej=$eRejLimit/${sRejLimit.searchedPixels}" }
            "findImage 自定义 maxScanPixels=$areaA 恰好允许 region=${rectStr(regionA)} 并命中 ($aLeft,$aTop)；maxScanPixels=${areaA - 1} 拒绝（${eRejLimit?.message}），searchedPixels=0"
        }

        // 6. 找色默认上限精确边界：1,000,000 像素允许全扫描，1,001,000 像素拒绝
        val exactRegion = Rect(0, max(0, frameHeight - 1000), 1000, frameHeight)
        val exactPixels = rectArea(exactRegion)
        val csExact = ColorSearchStats()
        val pExact = ColorMatcher.findColor(buffer, UNIQUE_A_RGB, exactRegion, COLOR_TOLERANCE, csExact)
        val overRegion = Rect(0, max(0, frameHeight - 1000), 1001, frameHeight)
        val overPixels = rectArea(overRegion)
        val csOver = ColorSearchStats()
        val eOver = runCatching {
            ColorMatcher.findColor(buffer, UNIQUE_A_RGB, overRegion, COLOR_TOLERANCE, csOver)
        }.exceptionOrNull()
        val exactPass = exactPixels == RegionConstraints.DEFAULT_MAX_SCAN_PIXELS &&
            csExact.searchedRegion == exactRegion && !csExact.rejected && csExact.parameterError == null &&
            csExact.scannedPixels == exactPixels && pExact == null &&
            overPixels == RegionConstraints.DEFAULT_MAX_SCAN_PIXELS + 1000L &&
            eOver is IllegalArgumentException && eOver.message?.contains("超过单次扫描上限") == true &&
            csOver.rejected && csOver.scannedPixels == 0L && csOver.searchedRegion == null
        constraintsJson.put(
            "colorMaxScanExactLimit",
            JSONObject()
                .put("pass", exactPass)
                .put("exactRegion", rectStr(exactRegion))
                .put("exactPixels", exactPixels)
                .put("exactScannedPixels", csExact.scannedPixels)
                .put("exactRejected", csExact.rejected)
                .put("exactHit", pExact != null)
                .put("overRegion", rectStr(overRegion))
                .put("overPixels", overPixels)
                .putN("overException", eOver?.let { it::class.java.simpleName })
                .putN("overMessage", eOver?.message)
                .put("overRejected", csOver.rejected)
                .put("overScannedPixels", csOver.scannedPixels),
        )
        runCheck("constraint_color_max_scan_exact_limit") {
            check(exactPass) {
                "找色扫描上限精确边界失败: exact=${csExact.searchedRegion}/${csExact.scannedPixels}/rej=${csExact.rejected} over=$eOver/${csOver.scannedPixels}"
            }
            "findColor region=${rectStr(exactRegion)}（$exactPixels 像素）允许并全扫描 scanned=$exactPixels；region=${rectStr(overRegion)}（$overPixels 像素）拒绝（${eOver?.message}），rejected=true、scannedPixels=0"
        }
    }

    // ---------------------------------------------------------------------
    // 真实帧性能采样：findImage / findColor 多轮样本，P95 与最大单次
    // ---------------------------------------------------------------------
    private fun runPerformanceSamples(
        buffer: PixelBuffer,
        regionA: Rect,
        regionB: Rect,
        prepA: PreparedTemplate,
        prepB: PreparedTemplate,
        aLeft: Int,
        aTop: Int,
        bLeft: Int,
        bTop: Int,
    ) {
        val largeRegion = Rect(
            max(0, buffer.width - LARGE_REGION_SIZE),
            max(0, buffer.height - LARGE_REGION_SIZE),
            buffer.width,
            buffer.height,
        )
        val largePixels = rectArea(largeRegion)

        val imageASamples = ArrayList<Double>(PERF_IMAGE_SAMPLES)
        var imageABad = 0
        repeat(PERF_IMAGE_SAMPLES) {
            val s = ImageSearchStats()
            val h = ImageMatcher.findImage(prepA, buffer, regionA, TemplateMatchConfig(), s)
            if (h == null || h.x != aLeft || h.y != aTop || s.parameterError != null) imageABad++
            imageASamples.add(s.elapsedMs)
        }
        addPerfSection(
            "find_image_a_default_ncc090",
            imageASamples,
            IMAGE_P95_BUDGET_MS,
            IMAGE_MAX_BUDGET_MS,
            JSONObject().put("region", rectStr(regionA)).put("searchedPixels", rectArea(regionA)).put("mismatches", imageABad),
        )
        runCheck("perf_find_image_a_samples_valid") {
            check(imageABad == 0) { "findImage A 性能采样中有 $imageABad 次未命中/坐标错误" }
            "findImage A 性能采样 ${PERF_IMAGE_SAMPLES} 次全部命中 ($aLeft,$aTop)，无参数错误"
        }

        val imageBSamples = ArrayList<Double>(PERF_IMAGE_SAMPLES)
        var imageBBad = 0
        repeat(PERF_IMAGE_SAMPLES) {
            val s = ImageSearchStats()
            val h = ImageMatcher.findImage(prepB, buffer, regionB, TemplateMatchConfig(), s)
            if (h == null || h.x != bLeft || h.y != bTop || s.parameterError != null) imageBBad++
            imageBSamples.add(s.elapsedMs)
        }
        addPerfSection(
            "find_image_b_default_ncc090",
            imageBSamples,
            IMAGE_P95_BUDGET_MS,
            IMAGE_MAX_BUDGET_MS,
            JSONObject().put("region", rectStr(regionB)).put("searchedPixels", rectArea(regionB)).put("mismatches", imageBBad),
        )
        runCheck("perf_find_image_b_samples_valid") {
            check(imageBBad == 0) { "findImage B 性能采样中有 $imageBBad 次未命中/坐标错误" }
            "findImage B 性能采样 ${PERF_IMAGE_SAMPLES} 次全部命中 ($bLeft,$bTop)，无参数错误"
        }

        val imageLargeSamples = ArrayList<Double>(PERF_LARGE_SAMPLES)
        var imageLargeBad = 0
        repeat(PERF_LARGE_SAMPLES) {
            val s = ImageSearchStats()
            val h = ImageMatcher.findImage(prepA, buffer, largeRegion, TemplateMatchConfig(), s)
            if (h != null || s.searchedPixels != largePixels || s.parameterError != null) imageLargeBad++
            imageLargeSamples.add(s.elapsedMs)
        }
        addPerfSection(
            "find_image_large_500x500_no_hit",
            imageLargeSamples,
            IMAGE_P95_BUDGET_MS,
            IMAGE_MAX_BUDGET_MS,
            JSONObject().put("region", rectStr(largeRegion)).put("searchedPixels", largePixels).put("mismatches", imageLargeBad),
        )
        runCheck("perf_find_image_large_samples_valid") {
            check(imageLargeBad == 0) { "findImage 500x500 性能采样异常 $imageLargeBad 次" }
            "findImage 500x500 无命中性能采样 ${PERF_LARGE_SAMPLES} 次全部返回 null，searchedPixels=$largePixels"
        }

        val colorASamples = ArrayList<Double>(PERF_COLOR_SAMPLES)
        var colorABad = 0
        repeat(PERF_COLOR_SAMPLES) {
            val cs = ColorSearchStats()
            val p = ColorMatcher.findColor(buffer, UNIQUE_A_RGB, regionA, COLOR_TOLERANCE, cs)
            if (p == null || p.x != aLeft || p.y != aTop || cs.parameterError != null) colorABad++
            colorASamples.add(cs.elapsedMs)
        }
        addPerfSection(
            "find_color_a_tolerance2",
            colorASamples,
            COLOR_P95_BUDGET_MS,
            COLOR_MAX_BUDGET_MS,
            JSONObject().put("region", rectStr(regionA)).put("searchedPixels", rectArea(regionA)).put("mismatches", colorABad),
        )
        runCheck("perf_find_color_a_samples_valid") {
            check(colorABad == 0) { "findColor A 性能采样中有 $colorABad 次未命中/坐标错误" }
            "findColor A 性能采样 ${PERF_COLOR_SAMPLES} 次全部命中 ($aLeft,$aTop)，首命中提前结束"
        }

        val colorBSamples = ArrayList<Double>(PERF_COLOR_SAMPLES)
        var colorBBad = 0
        repeat(PERF_COLOR_SAMPLES) {
            val cs = ColorSearchStats()
            val p = ColorMatcher.findColor(buffer, UNIQUE_B_RGB, regionB, COLOR_TOLERANCE, cs)
            if (p == null || p.x != bLeft || p.y != bTop || cs.parameterError != null) colorBBad++
            colorBSamples.add(cs.elapsedMs)
        }
        addPerfSection(
            "find_color_b_tolerance2",
            colorBSamples,
            COLOR_P95_BUDGET_MS,
            COLOR_MAX_BUDGET_MS,
            JSONObject().put("region", rectStr(regionB)).put("searchedPixels", rectArea(regionB)).put("mismatches", colorBBad),
        )
        runCheck("perf_find_color_b_samples_valid") {
            check(colorBBad == 0) { "findColor B 性能采样中有 $colorBBad 次未命中/坐标错误" }
            "findColor B 性能采样 ${PERF_COLOR_SAMPLES} 次全部命中 ($bLeft,$bTop)，首命中提前结束"
        }

        val colorLargeSamples = ArrayList<Double>(PERF_LARGE_SAMPLES)
        var colorLargeBad = 0
        repeat(PERF_LARGE_SAMPLES) {
            val cs = ColorSearchStats()
            val p = ColorMatcher.findColor(buffer, UNIQUE_A_RGB, largeRegion, COLOR_TOLERANCE, cs)
            if (p != null || cs.scannedPixels != largePixels || cs.parameterError != null) colorLargeBad++
            colorLargeSamples.add(cs.elapsedMs)
        }
        addPerfSection(
            "find_color_large_500x500_no_hit",
            colorLargeSamples,
            COLOR_P95_BUDGET_MS,
            COLOR_MAX_BUDGET_MS,
            JSONObject().put("region", rectStr(largeRegion)).put("searchedPixels", largePixels).put("mismatches", colorLargeBad),
        )
        runCheck("perf_find_color_large_samples_valid") {
            check(colorLargeBad == 0) { "findColor 500x500 性能采样异常 $colorLargeBad 次" }
            "findColor 500x500 无命中性能采样 ${PERF_LARGE_SAMPLES} 次全部返回 null，scannedPixels=$largePixels"
        }
    }

    // ---------------------------------------------------------------------
    // NCC@0.90 默认参数真实帧复核：默认命中 + 阈值扫描 + 不存在模板未命中
    // ---------------------------------------------------------------------
    private fun runNccReview(
        buffer: PixelBuffer,
        regionA: Rect,
        regionB: Rect,
        prepA: PreparedTemplate,
        prepB: PreparedTemplate,
        prepC: PreparedTemplate,
        statsA: ImageSearchStats,
        statsB: ImageSearchStats,
        hitC: com.scriptlite.image.ImageMatch?,
        aLeft: Int,
        aTop: Int,
        bLeft: Int,
        bTop: Int,
    ) {
        val thresholds = listOf(0.80f, 0.90f, 0.95f, 0.99f)
        val sweep = JSONArray()
        var allHit = true
        for (t in thresholds) {
            val sa = ImageSearchStats()
            val ha = ImageMatcher.findImage(prepA, buffer, regionA, TemplateMatchConfig(TemplateAlgorithm.NCC, t), sa)
            val sb = ImageSearchStats()
            val hb = ImageMatcher.findImage(prepB, buffer, regionB, TemplateMatchConfig(TemplateAlgorithm.NCC, t), sb)
            val aOk = ha != null && ha.x == aLeft && ha.y == aTop && sa.parameterError == null
            val bOk = hb != null && hb.x == bLeft && hb.y == bTop && sb.parameterError == null
            if (!aOk || !bOk) allHit = false
            sweep.put(
                JSONObject()
                    .put("threshold", t.toDouble())
                    .put("aHit", aOk)
                    .putN("aScore", ha?.score)
                    .put("aElapsedMs", sa.elapsedMs)
                    .put("bHit", bOk)
                    .putN("bScore", hb?.score)
                    .put("bElapsedMs", sb.elapsedMs),
            )
        }
        val defaultThreshold = ImageMatcher.DEFAULT_THRESHOLD
        val aScore = statsA.bestScore
        val bScore = statsB.bestScore
        val minScore = min(aScore ?: 0f, bScore ?: 0f)
        val margin = minScore - defaultThreshold
        val defaultOk = defaultThreshold == 0.90f && ImageMatcher.DEFAULT_ALGORITHM == TemplateAlgorithm.NCC &&
            aScore != null && bScore != null && aScore >= defaultThreshold && bScore >= defaultThreshold
        val review = JSONObject()
            .put("defaultAlgorithm", ImageMatcher.DEFAULT_ALGORITHM.name)
            .put("defaultThreshold", defaultThreshold.toDouble())
            .put("aScore", aScore ?: JSONObject.NULL)
            .put("bScore", bScore ?: JSONObject.NULL)
            .put("minScore", minScore.toDouble())
            .put("marginOverDefault", margin.toDouble())
            .put("notFoundTemplateCAtDefault", hitC == null)
            .put("sweep", sweep)
            .put("defaultPass", defaultOk && allHit && hitC == null && margin > 0.05f)
            .put("recommendation", "维持默认 NCC@0.90（真实帧命中 score 余量充足，未发现需要调整默认值的证据）")
        nccReviewJson = review
        runCheck("ncc_review_real_frame") {
            check(defaultThreshold == 0.90f) { "默认阈值应为 0.90，实际 $defaultThreshold" }
            check(ImageMatcher.DEFAULT_ALGORITHM == TemplateAlgorithm.NCC) { "默认算法应为 NCC" }
            check(defaultOk) { "默认 NCC@0.90 真实帧 A/B 应命中且 score >= 0.90: A=$aScore B=$bScore" }
            check(allHit) { "阈值扫描 0.80/0.90/0.95/0.99 应全部命中 A/B: $sweep" }
            check(hitC == null) { "不存在模板 C 在默认 0.90 下不应命中: $hitC" }
            check(margin > 0.05f) { "默认阈值余量不足（minScore=$minScore threshold=$defaultThreshold margin=$margin）" }
            "NCC@0.90 真实帧复核：默认 A score=${"%.4f".format(Locale.US, aScore ?: 0f)}、B score=${"%.4f".format(Locale.US, bScore ?: 0f)}，minScore=${"%.4f".format(Locale.US, minScore)}，相对 0.90 余量=${"%.4f".format(Locale.US, margin)}；阈值 0.80/0.90/0.95/0.99 扫描全部命中 A/B；模板 C 默认 0.90 返回 null；建议维持默认 NCC@0.90"
        }
    }

    // ---------------------------------------------------------------------
    // 收尾：invalidate 释放 buffer/回收帧并校验失败路径
    // ---------------------------------------------------------------------
    private fun cleanupConnectedRun(buffer: PixelBuffer, frameBitmap: Bitmap, regionA: Rect) {
        val pixelBefore = pixelCache.snapshot()
        ScreenshotCache.invalidate("app_t27_end")
        pixelCache.invalidate()
        val cacheSnap = ScreenshotCache.snapshot()
        val pixelSnap = pixelCache.snapshot()

        val sReleased = ImageSearchStats()
        val releasedError = runCatching {
            ImageMatcher.findImage(preparedA!!, buffer, regionA, TemplateMatchConfig(), sReleased)
        }.exceptionOrNull()
        val releasedMsg = releasedError?.message ?: "null"

        val csReleased = ColorSearchStats()
        val releasedColorError = runCatching {
            ColorMatcher.findColor(buffer, UNIQUE_A_RGB, regionA, COLOR_TOLERANCE, csReleased)
        }.exceptionOrNull()
        val releasedColorMsg = releasedColorError?.message ?: "null"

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
            ?.put("releasedBufferFindColorError", releasedColorMsg)

        perfJson?.put("totalChainMs", (SystemClock.elapsedRealtime() - chainStartRealtime).toDouble())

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
        failurePathsJson.put(
            "releasedColorBufferAfterCleanup",
            JSONObject()
                .put("pass", releasedColorError is IllegalStateException && releasedColorMsg.contains("已释放"))
                .put("exception", releasedColorError?.let { it::class.java.simpleName } ?: JSONObject.NULL)
                .put("message", releasedColorMsg)
                .put("parameterError", csReleased.parameterError ?: JSONObject.NULL)
                .put("searchedRegion", csReleased.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL)
                .put("scannedPixels", csReleased.scannedPixels)
                .put("hitCount", csReleased.hitCount),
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
            check(releasedColorError is IllegalStateException && releasedColorMsg.contains("已释放")) {
                "已释放 buffer 调用 findColor 应抛 IllegalStateException: $releasedColorError"
            }
            check(csReleased.parameterError == releasedColorMsg && csReleased.searchedRegion == null && csReleased.scannedPixels == 0L) {
                "已释放 buffer findColor stats 错误: $csReleased"
            }
            "收尾 invalidate：旧帧 Bitmap 已回收（recycledCount $recycledBaseline→${cacheSnap.recycledCount}），T21 缓存清空；PixelBuffer 释放（releaseCount=${pixelSnap.releaseCount}），findImage/findColor 抛 IllegalStateException 且 stats.parameterError 记录；pixelCache copy=${pixelSnap.copyCount}（每帧仅 1 次）/ reuse=${pixelSnap.reuseCount} / release=${pixelSnap.releaseCount}，无泄漏"
        }
        finishRun("connected")
    }

    // ---------------------------------------------------------------------
    // 合成约束自检：多结果上限/提前结束/非法上限配置（未连接/已连接均执行）
    // ---------------------------------------------------------------------
    private fun runSyntheticConstraintChecks() {
        val solid = IntArray(SOLID_W * SOLID_H) { (0xFF shl 24) or SOLID_RGB }
        val buf = PixelBuffer.fromPixels(SOLID_W, SOLID_H, solid)
        try {
            val region = Rect(0, 0, SOLID_W, SOLID_H)

            val cs10 = ColorSearchStats()
            val list10 = ColorMatcher.findAllColors(buf, SOLID_RGB, region, 0, maxResults = 10, stats = cs10)
            val pass10 = list10.size == 10 && cs10.hitCount == 10 && cs10.scannedPixels == 10L &&
                cs10.resultLimitReached && cs10.maxResults == 10 && cs10.parameterError == null &&
                list10.first().x == 0 && list10.first().y == 0 && list10.last().x == 9 && list10.last().y == 0
            constraintsJson.put(
                "multiResultLimit10",
                JSONObject()
                    .put("pass", pass10)
                    .put("maxResults", 10)
                    .put("size", list10.size)
                    .put("hitCount", cs10.hitCount)
                    .put("scannedPixels", cs10.scannedPixels)
                    .put("resultLimitReached", cs10.resultLimitReached)
                    .put("firstX", list10.firstOrNull()?.x)
                    .put("firstY", list10.firstOrNull()?.y)
                    .put("lastX", list10.lastOrNull()?.x)
                    .put("lastY", list10.lastOrNull()?.y)
                    .put("stats", colorStatsJson(cs10)),
            )
            runCheck("constraint_multi_result_max_results_early_stop") {
                check(pass10) { "findAllColors maxResults=10 提前结束失败: size=${list10.size} stats=$cs10" }
                "findAllColors 纯色 ${SOLID_W}x${SOLID_H} maxResults=10：返回 10 个（首 (0,0) 末 (9,0)），scannedPixels=10（立即提前结束），resultLimitReached=true"
            }

            val csDef = ColorSearchStats()
            val listDef = ColorMatcher.findAllColors(
                buf,
                SOLID_RGB,
                region,
                0,
                maxResults = ColorMatcher.DEFAULT_MAX_RESULTS,
                stats = csDef,
            )
            val passDef = listDef.size == ColorMatcher.DEFAULT_MAX_RESULTS &&
                csDef.hitCount == ColorMatcher.DEFAULT_MAX_RESULTS &&
                csDef.scannedPixels == ColorMatcher.DEFAULT_MAX_RESULTS.toLong() &&
                csDef.resultLimitReached && csDef.maxResults == RegionConstraints.DEFAULT_MAX_RESULTS &&
                csDef.parameterError == null
            constraintsJson.put(
                "multiResultDefaultLimit",
                JSONObject()
                    .put("pass", passDef)
                    .put("defaultMaxResults", ColorMatcher.DEFAULT_MAX_RESULTS)
                    .put("size", listDef.size)
                    .put("hitCount", csDef.hitCount)
                    .put("scannedPixels", csDef.scannedPixels)
                    .put("resultLimitReached", csDef.resultLimitReached)
                    .put("stats", colorStatsJson(csDef)),
            )
            runCheck("constraint_multi_result_default_limit") {
                check(passDef) { "findAllColors 默认上限失败: size=${listDef.size} stats=$csDef" }
                "findAllColors 默认 maxResults=${ColorMatcher.DEFAULT_MAX_RESULTS}：纯色区域共 ${SOLID_W * SOLID_H} 像素，返回 ${listDef.size} 个即提前结束，scannedPixels=${csDef.scannedPixels}，resultLimitReached=true"
            }

            val csAll = ColorSearchStats()
            val listAll = ColorMatcher.findAllColors(buf, SOLID_RGB, region, 0, maxResults = 0, stats = csAll)
            val passAll = listAll.size == SOLID_W * SOLID_H && csAll.hitCount == SOLID_W * SOLID_H &&
                csAll.scannedPixels == (SOLID_W * SOLID_H).toLong() && !csAll.resultLimitReached &&
                csAll.maxResults == 0 && csAll.parameterError == null
            constraintsJson.put(
                "multiResultUnlimited",
                JSONObject()
                    .put("pass", passAll)
                    .put("maxResults", 0)
                    .put("size", listAll.size)
                    .put("hitCount", csAll.hitCount)
                    .put("scannedPixels", csAll.scannedPixels)
                    .put("resultLimitReached", csAll.resultLimitReached)
                    .put("stats", colorStatsJson(csAll)),
            )
            runCheck("constraint_multi_result_unlimited") {
                check(passAll) { "findAllColors maxResults=0 全量失败: size=${listAll.size} stats=$csAll" }
                "findAllColors maxResults=0（不限制结果数，仍受单次扫描上限保护）：返回全部 ${listAll.size} 个像素，scannedPixels=${csAll.scannedPixels}，resultLimitReached=false"
            }

            val csNeg = ColorSearchStats()
            val eNeg = runCatching {
                ColorMatcher.findAllColors(buf, SOLID_RGB, region, 0, maxResults = -1, stats = csNeg)
            }.exceptionOrNull()
            val passNeg = eNeg is IllegalArgumentException && eNeg.message?.contains("maxResults") == true &&
                csNeg.parameterError == eNeg.message && csNeg.scannedPixels == 0L && csNeg.hitCount == 0 &&
                csNeg.searchedRegion == null
            constraintsJson.put(
                "multiResultNegativeRejected",
                JSONObject()
                    .put("pass", passNeg)
                    .put("maxResults", -1)
                    .putN("exception", eNeg?.let { it::class.java.simpleName })
                    .putN("message", eNeg?.message)
                    .putN("parameterError", csNeg.parameterError)
                    .put("scannedPixels", csNeg.scannedPixels)
                    .put("searchedRegion", csNeg.searchedRegion?.let { rectStr(it) } ?: JSONObject.NULL),
            )
            runCheck("constraint_multi_result_negative_rejected") {
                check(passNeg) { "findAllColors maxResults=-1 应拒绝: e=$eNeg stats=$csNeg" }
                "findAllColors maxResults=-1：抛 IllegalArgumentException（${eNeg?.message}），ColorSearchStats.parameterError 同步记录，scannedPixels=0、searchedRegion=null"
            }

            val prep = ImageMatcher.prepare(targetBitmapC)
            val badLimits = RegionLimitConfig(minWidth = 0, minHeight = 1, maxScanPixels = 0)
            val sBadLimits = ImageSearchStats()
            val eBadLimitsImg = runCatching {
                ImageMatcher.findImage(prep, buf, region, TemplateMatchConfig(), sBadLimits, badLimits)
            }.exceptionOrNull()
            val csBadLimits = ColorSearchStats()
            val eBadLimitsColor = runCatching {
                ColorMatcher.findColor(buf, SOLID_RGB, region, 0, csBadLimits, badLimits)
            }.exceptionOrNull()
            val badLimitsPass = eBadLimitsImg is IllegalArgumentException &&
                eBadLimitsImg.message?.contains("最小区域宽度") == true &&
                sBadLimits.parameterError == eBadLimitsImg.message && sBadLimits.searchedPixels == 0L &&
                eBadLimitsColor is IllegalArgumentException &&
                eBadLimitsColor.message?.contains("最小区域宽度") == true &&
                csBadLimits.parameterError == eBadLimitsColor.message && csBadLimits.scannedPixels == 0L
            constraintsJson.put(
                "invalidLimitConfigRejected",
                JSONObject()
                    .put("pass", badLimitsPass)
                    .put("minWidth", 0)
                    .put("maxScanPixels", 0)
                    .putN("imageException", eBadLimitsImg?.let { it::class.java.simpleName })
                    .putN("imageMessage", eBadLimitsImg?.message)
                    .putN("imageParameterError", sBadLimits.parameterError)
                    .putN("colorException", eBadLimitsColor?.let { it::class.java.simpleName })
                    .putN("colorMessage", eBadLimitsColor?.message)
                    .putN("colorParameterError", csBadLimits.parameterError),
            )
            runCheck("constraint_invalid_limit_config_rejected") {
                check(badLimitsPass) {
                    "非法 RegionLimitConfig 应拒绝: img=$eBadLimitsImg/${sBadLimits.parameterError} color=$eBadLimitsColor/${csBadLimits.parameterError}"
                }
                "非法 RegionLimitConfig(minWidth=0, maxScanPixels=0)：findImage 与 findColor 均抛 IllegalArgumentException（${eBadLimitsImg?.message}），stats.parameterError 同步记录，未扫描"
            }
        } finally {
            buf.release()
        }
    }

    // ---------------------------------------------------------------------
    // 合成源图失败路径：未命中/越界/空 region/非法 threshold/未 prepare/已释放 buffer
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
        val sections = perfJson?.optJSONObject("sections")?.length() ?: 0
        val lines = mutableListOf<String>()
        lines += "connected=${s.connected} status=${s.status} connectionCount=${s.connectionCount}"
        lines += "configWarnings=${s.configWarnings}"
        lines += "lastError=${s.lastError?.code ?: "none"}"
        lines += "fullChain: phase=$fullPhase done=$fullDone pass=$fullPass checks=${checks.size}"
        lines += "pixelCache: generation=${pc.generation ?: "none"} hasBuffer=${pc.hasBuffer} " +
            "size=${pc.width}x${pc.height} copy=${pc.copyCount} reuse=${pc.reuseCount} release=${pc.releaseCount}"
        lines += "perf: sections=$sections totalChainMs=${perfJson?.optDouble("totalChainMs", 0.0) ?: 0.0}"
        lines += "constraints: entries=${constraintsJson.length()}"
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
            .put("perf", perfJson ?: JSONObject.NULL)
            .put("constraints", constraintsJson)
            .put("findImage", findImageJson ?: JSONObject.NULL)
            .put("findColor", findColorJson ?: JSONObject.NULL)
            .put("coordsConsistent", coordsJson ?: JSONObject.NULL)
            .put("nccReview", nccReviewJson ?: JSONObject.NULL)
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
