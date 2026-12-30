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
import com.scriptlite.a11y.AccessibilityGestureExecutor
import com.scriptlite.a11y.AccessibilityGuideState
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.AccessibilityNodeReader
import com.scriptlite.a11y.AccessibilityNodeSnapshot
import com.scriptlite.a11y.AccessibilityRecoveryState
import com.scriptlite.a11y.AccessibilityServiceSnapshot
import com.scriptlite.a11y.AccessibilityServiceStatus
import com.scriptlite.a11y.AccessibilityStatusEvent
import com.scriptlite.a11y.AccessibilityStatusMonitor
import com.scriptlite.a11y.GestureOutcome
import com.scriptlite.a11y.NodeReadLimits
import com.scriptlite.a11y.NodeReadResult
import com.scriptlite.a11y.NodeReadStats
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
import com.scriptlite.image.TemplateAlgorithm
import com.scriptlite.image.TemplateMatchConfig
import com.scriptlite.script.QuickJsScriptEngine
import com.scriptlite.script.ScriptCancelledException
import com.scriptlite.script.ScriptEngineClosedException
import com.scriptlite.script.ScriptEngineConfig
import com.scriptlite.script.ScriptEvaluationException
import com.scriptlite.script.ScriptStoppedException
import com.scriptlite.script.ScriptTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * 阶段 B 一键完整自检页（`:app` 内部页面，exported=false）。
 *
 * 把 T11/T14 状态引导与断连恢复、T20/T21 截图、T22 PixelBuffer、T23 找色、T25/T27 找图与坐标语义、
 * T12 节点读取（含 maxDepth/maxNodes 截断）、T13 手势执行（成功/取消/超时/非法参数/未连接）与
 * core-script 脚本执行（宿主绑定、stop、timeout、JS 错误、OOM、协程取消、复用、close 后异常）
 * 串成一条可一键运行的完整链路，并导出 `app-stageB-state.json`。
 *
 * - 未连接阶段：截图/节点读取/手势均返回 NOT_CONNECTED（不崩溃），脚本执行仍可完整验证；
 * - 已连接阶段：真实帧 → PixelBufferCache（同帧 copyCount=1）→ findImage（默认 NCC@0.90）/findColor
 *   （容差 2）→ 节点读取（默认 32/1000 + maxDepth=1/maxNodes=3 截断）→ 真实 click/swipe/longPress +
 *   取消（GESTURE_CANCELLED）/超时（GESTURE_TIMEOUT）→ core-script 全套异常分类；
 * - T13 取消语义：`GestureRequest.cancel()` 只保证宿主回调/统计为 GESTURE_CANCELLED，
 *   已派发到系统的在途手势仍可能完成（Android 无直接取消系统手势 API）；
 * - 页面顶部 1:1 绘制目标 A（120x90，唯一色 #7A1FA2）与目标 B（96x72，唯一色 #1FA27A），
 *   并提供可被节点读取与手势点击/长按的 `stageb_gesture_target` 控件；
 * - 不新增权限、不引入 INTERNET/OpenCV、不修改底部四页导航与隐私门禁。
 */
class StageBActivity : Activity() {
    companion object {
        private const val TAG = "StageB"
        private const val STATE_FILE_NAME = "app-stageB-state.json"
        private const val MAX_ACTIONS = 240
        private const val MAX_CHECKS = 180
        private const val MAX_RECENT_LOGS = 80
        private const val MAX_FLAT_NODES = 300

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

        private val actions = ArrayDeque<String>()
        private val checks = ArrayDeque<CheckRecord>()
        private val events = ArrayDeque<JSONObject>()

        @Volatile
        private var fullDone = false

        @Volatile
        private var fullPass = false

        @Volatile
        private var fullPhase = "none"

        @Volatile
        private var clickCount = 0

        @Volatile
        private var longPressCount = 0

        private var screenshotJson: JSONObject? = null
        private var pixelBufferJson: JSONObject? = null
        private var targetsJson: JSONObject? = null
        private var findImageJson: JSONObject? = null
        private var findColorJson: JSONObject? = null
        private var coordsJson: JSONObject? = null
        private var nodeReadJson: JSONObject = JSONObject()
        private var gesturesJson: JSONObject = JSONObject()
        private var scriptJson: JSONObject? = null
        private var timingsJson: JSONObject = JSONObject()
        private var runContextJson: JSONObject? = null

        private var preparedA: PreparedTemplate? = null
        private var preparedB: PreparedTemplate? = null
        private var preparedC: PreparedTemplate? = null
        private var activeBuffer: PixelBuffer? = null
        private var activeFrameBitmap: Bitmap? = null

        private var baseCopy = 0L
        private var baseReuse = 0L
        private var baseRelease = 0L
        private var recycledBaseline = 0L
        private var prepareMs = 0.0
        private var chainStartRealtime = 0L

        private val pixelCache = PixelBufferCache()

        @Volatile
        private var current: StageBActivity? = null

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

        private fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0

        private fun addAction(message: String) {
            actions.addLast("[${timestamp()}] $message")
            while (actions.size > MAX_ACTIONS) actions.removeFirst()
            AccessibilityLog.i("app stageB: $message")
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
            if (!record.pass) AccessibilityLog.e("app stageB check failed: $name: ${record.detail}")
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

        private fun errorJson(error: AccessibilityError?): Any {
            if (error == null) return JSONObject.NULL
            return JSONObject()
                .put("code", error.code.name)
                .put("message", error.message)
                .put("atElapsedMs", error.atElapsedMs)
        }

        private fun guideJson(guide: com.scriptlite.a11y.AccessibilityGuide): JSONObject = JSONObject()
            .put("state", guide.state.name)
            .put("title", guide.title)
            .put("message", guide.message)
            .put("actionLabel", guide.actionLabel)
            .put("needsSettings", guide.needsSettings)

        private fun recoveryJson(recovery: AccessibilityRecoveryState): JSONObject = JSONObject()
            .put("disconnectCount", recovery.disconnectCount)
            .put("reconnectCount", recovery.reconnectCount)
            .putN("lastDisconnect", errorJson(recovery.lastDisconnect))
            .put("recovered", recovery.recovered)
            .put("showDisconnectPrompt", recovery.showDisconnectPrompt)
            .putN("prompt", recovery.prompt)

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

        private fun gestureStatsJson(g: com.scriptlite.a11y.AccessibilityGestureSnapshot): JSONObject = JSONObject()
            .put("successCount", g.successCount)
            .put("failureCount", g.failureCount)
            .put("cancelCount", g.cancelCount)
            .put("timeoutCount", g.timeoutCount)
            .putN("lastGestureAtElapsedMs", g.lastGestureAtElapsedMs)
            .putN("lastGestureSuccess", g.lastGestureSuccess)
            .putN("lastGestureError", errorJson(g.lastGestureError))

        private fun serviceJson(s: AccessibilityServiceSnapshot): JSONObject {
            val cfg = s.config
            return JSONObject()
                .put("status", s.status.name)
                .put("connected", s.connected)
                .put("connectionCount", s.connectionCount)
                .putN("connectedAtElapsedMs", s.connectedAtElapsedMs)
                .putN("disconnectedAtElapsedMs", s.disconnectedAtElapsedMs)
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
                .putN("lastError", errorJson(s.lastError))
                .putN("lastDisconnect", errorJson(s.lastDisconnect))
                .put("screenshotSuccessCount", s.screenshotSuccessCount)
                .put("screenshotFailureCount", s.screenshotFailureCount)
                .put("screenshotCache", screenshotCacheJson(s.screenshotCache))
                .put("gesture", gestureStatsJson(s.gesture))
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

        private fun statsJson(stats: NodeReadStats): JSONObject = JSONObject()
            .put("nodeCount", stats.nodeCount)
            .put("maxDepthReached", stats.maxDepthReached)
            .put("truncated", stats.truncated)
            .put("elapsedMs", round2(stats.elapsedMs))
            .put("maxDepth", stats.maxDepth)
            .put("maxNodes", stats.maxNodes)

        private fun nodeResultJson(result: NodeReadResult): JSONObject {
            return when (result) {
                is NodeReadResult.Success -> {
                    val flat = JSONArray()
                    var truncatedFlat = false
                    val snapshot = result.root
                    fun visit(node: AccessibilityNodeSnapshot, depth: Int) {
                        if (flat.length() >= MAX_FLAT_NODES) {
                            truncatedFlat = true
                            return
                        }
                        val b = node.boundsInScreen
                        flat.put(
                            JSONObject()
                                .put("text", node.text ?: JSONObject.NULL)
                                .put("id", node.viewId ?: JSONObject.NULL)
                                .put("desc", node.description ?: JSONObject.NULL)
                                .put("className", node.className ?: JSONObject.NULL)
                                .put("packageName", node.packageName ?: JSONObject.NULL)
                                .put(
                                    "bounds",
                                    if (b == null) {
                                        JSONObject.NULL
                                    } else {
                                        JSONObject()
                                            .put("left", b.left)
                                            .put("top", b.top)
                                            .put("right", b.right)
                                            .put("bottom", b.bottom)
                                    },
                                )
                                .put("clickable", node.clickable)
                                .put("enabled", node.enabled)
                                .put("visibleToUser", node.visibleToUser)
                                .put("depth", depth)
                                .put("childCount", node.children.size),
                        )
                        node.children.forEach { visit(it, depth + 1) }
                    }
                    visit(snapshot, 0)
                    JSONObject()
                        .put("ok", true)
                        .putN("errorCode", null)
                        .putN("message", null)
                        .put("rootText", snapshot.text ?: JSONObject.NULL)
                        .put("rootClass", snapshot.className ?: JSONObject.NULL)
                        .put("rootPackage", snapshot.packageName ?: JSONObject.NULL)
                        .put("stats", statsJson(result.stats))
                        .put("flattenCount", AccessibilityNodeReader.flatten(snapshot).size)
                        .put("flatTruncated", truncatedFlat)
                        .put("flat", flat)
                }
                is NodeReadResult.Failure -> JSONObject()
                    .put("ok", false)
                    .put("errorCode", result.errorCode.name)
                    .put("message", result.message)
                    .put("stats", statsJson(result.stats))
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var scrollView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var actionView: TextView
    private lateinit var targetAView: ImageView
    private lateinit var targetBView: ImageView
    private lateinit var gestureTargetView: TextView

    private val statusListener: (AccessibilityStatusEvent) -> Unit = { event ->
        recordStatusEvent(event)
        mainHandler.post { renderStatus() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        buildUi()
        AccessibilityStatusMonitor.addListener(statusListener)
        renderStatus()
    }

    override fun onResume() {
        super.onResume()
        current = this
        renderStatus()
    }

    override fun onDestroy() {
        AccessibilityStatusMonitor.removeListener(statusListener)
        mainHandler.removeCallbacksAndMessages(null)
        scope.cancel()
        if (current === this) current = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // UI
    // ---------------------------------------------------------------------
    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.background)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "阶段 B 完整自检（T11/T12/T13/T14 + core-script）"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Palette.textPrimary)
        })
        root.addView(TextView(this).apply {
            text = "状态引导/断连恢复 → 截图 → PixelBuffer → findImage/findColor → 节点读取 → 手势 → 脚本执行"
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
            id = R.id.stageb_target_a
            setImageBitmap(targetBitmapA)
            scaleType = ImageView.ScaleType.FIT_XY
            adjustViewBounds = false
            contentDescription = "stagebTargetA"
            layoutParams = LinearLayout.LayoutParams(TARGET_A_WIDTH, TARGET_A_HEIGHT).apply {
                leftMargin = dp(8)
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
        targetRow.addView(targetAView)
        targetBView = ImageView(this).apply {
            id = R.id.stageb_target_b
            setImageBitmap(targetBitmapB)
            scaleType = ImageView.ScaleType.FIT_XY
            adjustViewBounds = false
            contentDescription = "stagebTargetB"
            layoutParams = LinearLayout.LayoutParams(TARGET_B_WIDTH, TARGET_B_HEIGHT).apply {
                leftMargin = 160
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
        targetRow.addView(targetBView)
        root.addView(targetRow)

        gestureTargetView = TextView(this).apply {
            id = R.id.stageb_gesture_target
            contentDescription = "stagebGestureTarget"
            text = gestureTargetText()
            textSize = 15f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setBackgroundColor(Palette.accent)
            isClickable = true
            isFocusable = true
            isLongClickable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(110),
            ).apply {
                topMargin = dp(10)
                bottomMargin = dp(4)
            }
            setOnClickListener {
                clickCount++
                updateGestureTargetText()
                addAction("gesture target clicked count=$clickCount")
                renderStatus()
            }
            setOnLongClickListener {
                longPressCount++
                updateGestureTargetText()
                addAction("gesture target long-pressed count=$longPressCount")
                renderStatus()
                true
            }
        }
        root.addView(gestureTargetView)

        root.addView(button("运行阶段 B 完整链路") { runFullChain() })
        root.addView(button("刷新状态") { renderStatus() })
        root.addView(button("去开启无障碍") {
            AccessibilityStatusMonitor.openAccessibilitySettings(this)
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
    }

    private fun gestureTargetText(): String =
        "手势目标：点击 $clickCount 次 / 长按 $longPressCount 次"

    private fun updateGestureTargetText() {
        if (::gestureTargetView.isInitialized) {
            gestureTargetView.text = gestureTargetText()
        }
    }

    private fun resetGestureCounters() {
        clickCount = 0
        longPressCount = 0
        updateGestureTargetText()
    }

    private fun recordStatusEvent(event: AccessibilityStatusEvent) {
        val json = JSONObject()
            .put("change", event.change.name)
            .put("status", event.snapshot.status.name)
            .put("connected", event.snapshot.connected)
            .put("connectionCount", event.snapshot.connectionCount)
            .put("recovery", recoveryJson(event.recovery))
            .put("atElapsedMs", event.atElapsedMs)
        synchronized(events) {
            events.addLast(json)
            while (events.size > 80) events.removeFirst()
        }
        addAction("status event: change=${event.change} status=${event.snapshot.status} connected=${event.snapshot.connected}")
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
        nodeReadJson = JSONObject()
        gesturesJson = JSONObject()
        scriptJson = null
        timingsJson = JSONObject()
        runContextJson = null
        activeBuffer = null
        activeFrameBitmap = null
        resetGestureCounters()
        addAction("results cleared")
        renderStatus()
    }

    // ---------------------------------------------------------------------
    // 一键链路入口
    // ---------------------------------------------------------------------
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

    private fun resetRunState(phase: String) {
        checks.clear()
        fullDone = false
        fullPass = false
        fullPhase = phase
        screenshotJson = null
        pixelBufferJson = null
        targetsJson = null
        findImageJson = null
        findColorJson = null
        coordsJson = null
        nodeReadJson = JSONObject()
        gesturesJson = JSONObject()
        scriptJson = null
        activeBuffer = null
        activeFrameBitmap = null
        resetGestureCounters()
        timingsJson = JSONObject()
            .put("screenshotMs", 0.0)
            .put("pixelBufferMs", 0.0)
            .put("templatePrepareMs", 0.0)
            .put("findImageMs", 0.0)
            .put("findColorMs", 0.0)
            .put("nodeReadMs", 0.0)
            .put("gestureMs", 0.0)
            .put("scriptMs", 0.0)
            .put("totalChainMs", 0.0)
        chainStartRealtime = SystemClock.elapsedRealtime()
        val snap = ScriptAccessibilityService.snapshot()
        runContextJson = JSONObject()
            .put("phase", phase)
            .put("atElapsedMs", SystemClock.elapsedRealtime())
            .put("guide", guideJson(AccessibilityStatusMonitor.guide(this)))
            .put("recovery", recoveryJson(AccessibilityStatusMonitor.recoveryState()))
            .put("service", serviceJson(snap))
    }

    private fun finishRun(phase: String) {
        fullPhase = phase
        fullDone = true
        fullPass = checks.isNotEmpty() && checks.all { it.pass }
        if (timingsJson.optDouble("totalChainMs", 0.0) <= 0.0) {
            timingsJson.put("totalChainMs", (SystemClock.elapsedRealtime() - chainStartRealtime).toDouble())
        }
        val failed = checks.count { !it.pass }
        addAction("full chain finished: phase=$phase pass=$fullPass checks=${checks.size} failed=$failed")
        renderStatus()
    }

    // ---------------------------------------------------------------------
    // 未连接链路：截图/节点/手势返回 NOT_CONNECTED，脚本完整执行
    // ---------------------------------------------------------------------
    private fun runDisconnectedChain(snap: AccessibilityServiceSnapshot) {
        if (::scrollView.isInitialized) {
            scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
        }
        resetRunState("disconnected")
        addAction("full chain start: phase=disconnected status=${snap.status} connected=${snap.connected}")
        runCheck("guide_disconnected") {
            val guide = AccessibilityStatusMonitor.guide(this)
            check(guide.state != AccessibilityGuideState.CONNECTED) {
                "服务未连接时引导态不应为 CONNECTED: $guide"
            }
            check(guide.needsSettings) { "未连接时引导应提示前往系统设置: $guide" }
            check(guide.title.isNotBlank() && guide.message.isNotBlank() && guide.actionLabel.isNotBlank()) {
                "引导文案不完整: $guide"
            }
            "未连接引导：state=${guide.state} title=${guide.title} action=${guide.actionLabel} needsSettings=true"
        }
        ScreenshotCache.invalidate("app_stageb_disconnected_start")
        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = true, timeoutMs = 1500L) { result ->
            onDisconnectedScreenshot(result, started)
        }
        current?.renderStatus()
    }

    private fun onDisconnectedScreenshot(result: ScreenshotCacheResult, startedAt: Long) {
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        val callbackOnMain = Looper.myLooper() == Looper.getMainLooper()
        timingsJson.put("screenshotMs", elapsed.toDouble())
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
                runCheck("disconnected_screenshot_not_connected") {
                    throw AssertionError("服务未连接时不应截图成功: generation=${frame.generation}")
                }
                ScreenshotCache.invalidate("app_stageb_disconnected_unexpected_frame")
            }
        }
        runDisconnectedNodeReads()
        runDisconnectedGesture()
        current?.renderStatus()
    }

    private fun runDisconnectedNodeReads() {
        val t0 = System.nanoTime()
        val out = JSONObject()
        val def = AccessibilityNodeReader.readActiveWindow()
        val depth = AccessibilityNodeReader.readActiveWindow(NodeReadLimits(maxDepth = 1))
        val nodes = AccessibilityNodeReader.readActiveWindow(NodeReadLimits(maxNodes = 3))
        out.put("default", nodeResultJson(def))
        out.put("limitDepth", nodeResultJson(depth))
        out.put("limitNodes", nodeResultJson(nodes))
        out.put("defaultLimits", JSONObject()
            .put("maxDepth", NodeReadLimits.DEFAULT_MAX_DEPTH)
            .put("maxNodes", NodeReadLimits.DEFAULT_MAX_NODES))
        val invalid = checkInvalidNodeLimits()
        out.put("invalidLimits", invalid)
        nodeReadJson = out
        timingsJson.put("nodeReadMs", (System.nanoTime() - t0) / 1_000_000.0)
        runCheck("disconnected_node_read_not_connected") {
            fun code(r: NodeReadResult): String = when (r) {
                is NodeReadResult.Failure -> r.errorCode.name
                is NodeReadResult.Success -> "NONE"
            }
            check(def is NodeReadResult.Failure && code(def) == AccessibilityErrorCode.NOT_CONNECTED.name) {
                "默认节点读取应返回 NOT_CONNECTED，实际 ${code(def)}"
            }
            check(depth is NodeReadResult.Failure && code(depth) == AccessibilityErrorCode.NOT_CONNECTED.name) {
                "maxDepth=1 节点读取应返回 NOT_CONNECTED，实际 ${code(depth)}"
            }
            check(nodes is NodeReadResult.Failure && code(nodes) == AccessibilityErrorCode.NOT_CONNECTED.name) {
                "maxNodes=3 节点读取应返回 NOT_CONNECTED，实际 ${code(nodes)}"
            }
            "服务未连接时 AccessibilityNodeReader.readActiveWindow（默认/maxDepth=1/maxNodes=3）均返回 Failure(NOT_CONNECTED)，未崩溃"
        }
        runCheck("node_invalid_limits_rejected") {
            check(invalid.optJSONObject("maxDepthNegative")?.optBoolean("threw") == true) {
                "maxDepth=-1 应抛 IllegalArgumentException"
            }
            check(invalid.optJSONObject("maxNodesZero")?.optBoolean("threw") == true) {
                "maxNodes=0 应抛 IllegalArgumentException"
            }
            "NodeReadLimits 非法参数：maxDepth=-1 / maxNodes=0 均抛 IllegalArgumentException"
        }
    }

    private fun checkInvalidNodeLimits(): JSONObject {
        val invalid = JSONObject()
        fun expect(name: String, block: () -> Unit) {
            try {
                block()
                invalid.put(name, JSONObject().put("threw", false).put("exceptionType", "none"))
            } catch (t: Throwable) {
                invalid.put(
                    name,
                    JSONObject()
                        .put("threw", true)
                        .put("exceptionType", t::class.java.simpleName)
                        .put("message", t.message),
                )
            }
        }
        expect("maxDepthNegative") { NodeReadLimits(maxDepth = -1) }
        expect("maxNodesZero") { NodeReadLimits(maxNodes = 0) }
        return invalid
    }

    private fun runDisconnectedGesture() {
        val center = centerOnScreen(gestureTargetView)
        val started = SystemClock.elapsedRealtime()
        val snapBefore = ScriptAccessibilityService.snapshot().gesture
        gesturesJson.put("statsBefore", gestureStatsJson(snapBefore))
        gesturesJson.put(
            "cancelSemantics",
            "GestureRequest.cancel() 只保证宿主回调/统计为 GESTURE_CANCELLED，已派发到系统的在途手势仍可能完成",
        )
        AccessibilityGestureExecutor.click(center.first, center.second, timeoutMs = 1500L) { outcome ->
            val rec = gestureRecord("not_connected", started, outcome)
            gesturesJson.put("notConnected", rec)
            gesturesJson.put("statsAfter", gestureStatsJson(ScriptAccessibilityService.snapshot().gesture))
            gesturesJson.put(
                "counters",
                JSONObject().put("click", clickCount).put("longPress", longPressCount),
            )
            timingsJson.put("gestureMs", (SystemClock.elapsedRealtime() - started).toDouble())
            runCheck("disconnected_gesture_not_connected") {
                check(outcome is GestureOutcome.Failure) { "服务未连接时手势不应成功: $outcome" }
                val failure = outcome as GestureOutcome.Failure
                check(failure.error.code == AccessibilityErrorCode.NOT_CONNECTED) {
                    "服务未连接时手势应返回 NOT_CONNECTED，实际 ${failure.error.code}: ${failure.error.message}"
                }
                check(!failure.cancelled && !failure.timedOut) { "未连接失败不应标记 cancelled/timedOut: $failure" }
                check(Looper.myLooper() == Looper.getMainLooper()) { "手势回调不在主线程" }
                "服务未连接时 AccessibilityGestureExecutor.click 回调 Failure(NOT_CONNECTED)，主线程异步回调，未崩溃"
            }
            mainHandler.postDelayed({ runScriptAndFinish("disconnected") }, 60L)
        }
    }

    // ---------------------------------------------------------------------
    // 节点读取（已连接）：默认 32/1000 + maxDepth=1 / maxNodes=3 截断
    // ---------------------------------------------------------------------
    private fun runConnectedNodeReads() {
        val t0 = System.nanoTime()
        val out = JSONObject()
        val def = AccessibilityNodeReader.readActiveWindow()
        val depth = AccessibilityNodeReader.readActiveWindow(NodeReadLimits(maxDepth = 1))
        val nodes = AccessibilityNodeReader.readActiveWindow(NodeReadLimits(maxNodes = 3))
        val defJson = nodeResultJson(def)
        out.put("default", defJson)
        out.put("limitDepth", nodeResultJson(depth))
        out.put("limitNodes", nodeResultJson(nodes))
        out.put("defaultLimits", JSONObject()
            .put("maxDepth", NodeReadLimits.DEFAULT_MAX_DEPTH)
            .put("maxNodes", NodeReadLimits.DEFAULT_MAX_NODES))
        val invalid = checkInvalidNodeLimits()
        out.put("invalidLimits", invalid)
        nodeReadJson = out
        timingsJson.put("nodeReadMs", (System.nanoTime() - t0) / 1_000_000.0)

        runCheck("node_read_default_success") {
            check(def is NodeReadResult.Success) {
                "默认节点读取失败: ${(def as? NodeReadResult.Failure)?.errorCode} ${(def as? NodeReadResult.Failure)?.message}"
            }
            val success = def as NodeReadResult.Success
            val stats = success.stats
            check(stats.maxDepth == NodeReadLimits.DEFAULT_MAX_DEPTH && stats.maxNodes == NodeReadLimits.DEFAULT_MAX_NODES) {
                "默认限制应为 32/1000，实际 ${stats.maxDepth}/${stats.maxNodes}"
            }
            check(!stats.truncated) { "页面节点树不应触发默认截断: $stats" }
            check(stats.nodeCount > 0 && stats.maxDepthReached >= 1) { "节点统计异常: $stats" }
            check(success.root.packageName == packageName) { "根节点包名错误: ${success.root.packageName}" }
            check(defJson.getInt("flattenCount") == stats.nodeCount) {
                "flattenCount=${defJson.getInt("flattenCount")} 与 nodeCount=${stats.nodeCount} 不一致"
            }
            val flat = defJson.getJSONArray("flat")
            var gestureNode: JSONObject? = null
            for (i in 0 until flat.length()) {
                val n = flat.getJSONObject(i)
                if (n.optString("desc") == "stagebGestureTarget") {
                    gestureNode = n
                    break
                }
            }
            check(gestureNode != null) { "节点树中未找到 contentDescription=stagebGestureTarget 的节点" }
            check(gestureNode!!.optString("id").endsWith("stageb_gesture_target")) {
                "手势目标 viewId 错误: ${gestureNode.optString("id")}"
            }
            check(gestureNode.optBoolean("clickable")) { "手势目标 clickable 应为 true" }
            check(gestureNode.optString("text").contains("手势目标")) {
                "手势目标文本错误: ${gestureNode.optString("text")}"
            }
            "默认节点读取成功：nodeCount=${stats.nodeCount} maxDepthReached=${stats.maxDepthReached} maxDepth=${stats.maxDepth} maxNodes=${stats.maxNodes} truncated=false；rootPackage=${success.root.packageName}；找到 stageb_gesture_target（clickable=true，desc=stagebGestureTarget）"
        }

        runCheck("node_read_limit_depth_truncated") {
            check(depth is NodeReadResult.Success) {
                "maxDepth=1 节点读取失败: ${(depth as? NodeReadResult.Failure)?.errorCode}"
            }
            val stats = (depth as NodeReadResult.Success).stats
            check(stats.maxDepth == 1) { "stats.maxDepth 应为 1: $stats" }
            check(stats.truncated) { "maxDepth=1 应标记 stats.truncated=true: $stats" }
            check(stats.maxDepthReached <= 1) { "maxDepth=1 时 maxDepthReached 不应超过 1: $stats" }
            "maxDepth=1 截断：nodeCount=${stats.nodeCount} maxDepthReached=${stats.maxDepthReached} truncated=true"
        }

        runCheck("node_read_limit_nodes_truncated") {
            check(nodes is NodeReadResult.Success) {
                "maxNodes=3 节点读取失败: ${(nodes as? NodeReadResult.Failure)?.errorCode}"
            }
            val stats = (nodes as NodeReadResult.Success).stats
            check(stats.maxNodes == 3) { "stats.maxNodes 应为 3: $stats" }
            check(stats.nodeCount <= 3) { "maxNodes=3 时 nodeCount 不应超过 3: $stats" }
            check(stats.truncated) { "maxNodes=3 应标记 stats.truncated=true: $stats" }
            "maxNodes=3 截断：nodeCount=${stats.nodeCount} maxDepthReached=${stats.maxDepthReached} truncated=true"
        }

        runCheck("node_invalid_limits_rejected") {
            check(invalid.optJSONObject("maxDepthNegative")?.optBoolean("threw") == true) {
                "maxDepth=-1 应抛 IllegalArgumentException"
            }
            check(invalid.optJSONObject("maxNodesZero")?.optBoolean("threw") == true) {
                "maxNodes=0 应抛 IllegalArgumentException"
            }
            "NodeReadLimits 非法参数：maxDepth=-1 / maxNodes=0 均抛 IllegalArgumentException"
        }
    }

    // ---------------------------------------------------------------------
    // 手势执行（已连接）：click/swipe/longPress + cancel/timeout + 非法参数
    // ---------------------------------------------------------------------
    private fun gestureRecord(
        name: String,
        startedAtElapsedMs: Long,
        outcome: GestureOutcome,
        extra: JSONObject? = null,
    ): JSONObject {
        val onMain = Looper.myLooper() == Looper.getMainLooper()
        val elapsed = (SystemClock.elapsedRealtime() - startedAtElapsedMs).toDouble()
        val json = JSONObject()
            .put("name", name)
            .put("callbackOnMain", onMain)
            .put("elapsedMs", round2(elapsed))
        when (outcome) {
            is GestureOutcome.Success -> json
                .put("success", true)
                .put("type", outcome.type.name)
                .put("outcomeElapsedMs", round2(outcome.elapsedMs))
            is GestureOutcome.Failure -> json
                .put("success", false)
                .put("type", outcome.type.name)
                .put("errorCode", outcome.error.code.name)
                .put("errorMessage", outcome.error.message)
                .put("cancelled", outcome.cancelled)
                .put("timedOut", outcome.timedOut)
        }
        if (extra != null) {
            val keys = extra.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                json.put(key, extra.get(key))
            }
        }
        return json
    }

    private fun runConnectedGestures(onDone: () -> Unit) {
        val gestureStart = SystemClock.elapsedRealtime()
        val center = centerOnScreen(gestureTargetView)
        val loc = IntArray(2)
        gestureTargetView.getLocationOnScreen(loc)
        val swipeX1 = loc[0] + gestureTargetView.width * 0.2f
        val swipeX2 = loc[0] + gestureTargetView.width * 0.8f
        val swipeY = loc[1] + gestureTargetView.height * 0.5f
        val statsBefore = ScriptAccessibilityService.snapshot().gesture
        gesturesJson.put("statsBefore", gestureStatsJson(statsBefore))
        gesturesJson.put(
            "cancelSemantics",
            "GestureRequest.cancel() 只保证宿主回调/统计为 GESTURE_CANCELLED，已派发到系统的在途手势仍可能完成",
        )
        gesturesJson.put(
            "target",
            JSONObject()
                .put("left", loc[0])
                .put("top", loc[1])
                .put("width", gestureTargetView.width)
                .put("height", gestureTargetView.height)
                .put("centerX", center.first.toDouble())
                .put("centerY", center.second.toDouble()),
        )
        gesturesJson.put("swipePath", JSONObject()
            .put("x1", swipeX1.toDouble())
            .put("y1", swipeY.toDouble())
            .put("x2", swipeX2.toDouble())
            .put("y2", swipeY.toDouble()))

        fun finishGestures() {
            val statsAfter = ScriptAccessibilityService.snapshot().gesture
            gesturesJson.put("statsAfter", gestureStatsJson(statsAfter))
            gesturesJson.put(
                "counters",
                JSONObject().put("click", clickCount).put("longPress", longPressCount),
            )
            timingsJson.put("gestureMs", (SystemClock.elapsedRealtime() - gestureStart).toDouble())
            runCheck("gesture_stats_recorded") {
                val successDelta = statsAfter.successCount - statsBefore.successCount
                val failureDelta = statsAfter.failureCount - statsBefore.failureCount
                val cancelDelta = statsAfter.cancelCount - statsBefore.cancelCount
                val timeoutDelta = statsAfter.timeoutCount - statsBefore.timeoutCount
                check(successDelta >= 3) { "成功手势统计增量应 ≥3，实际 $successDelta" }
                check(failureDelta >= 2) { "失败手势统计增量应 ≥2，实际 $failureDelta" }
                check(cancelDelta >= 1) { "取消统计增量应 ≥1，实际 $cancelDelta" }
                check(timeoutDelta >= 1) { "超时统计增量应 ≥1，实际 $timeoutDelta" }
                "手势统计：success +$successDelta / failure +$failureDelta / cancel +$cancelDelta / timeout +$timeoutDelta"
            }
            onDone()
        }

        fun startInvalid() {
            val invalid = JSONObject()
            fun expect(name: String, block: () -> Unit) {
                try {
                    block()
                    invalid.put(name, JSONObject().put("threw", false).put("exceptionType", "none"))
                } catch (t: Throwable) {
                    invalid.put(
                        name,
                        JSONObject()
                            .put("threw", true)
                            .put("exceptionType", t::class.java.simpleName)
                            .put("message", t.message),
                    )
                }
            }
            expect("clickNaN") { AccessibilityGestureExecutor.click(Float.NaN, 10f) {} }
            expect("swipeDurationZero") { AccessibilityGestureExecutor.swipe(1f, 1f, 10f, 10f, durationMs = 0L) {} }
            expect("clickTimeoutZero") { AccessibilityGestureExecutor.click(10f, 10f, timeoutMs = 0L) {} }
            expect("longPressDurationNegative") {
                AccessibilityGestureExecutor.longPress(10f, 10f, durationMs = -5L) {}
            }
            gesturesJson.put("invalid", invalid)
            runCheck("gesture_invalid_params_rejected") {
                for (key in listOf("clickNaN", "swipeDurationZero", "clickTimeoutZero", "longPressDurationNegative")) {
                    val rec = invalid.optJSONObject(key)
                    check(rec != null && rec.optBoolean("threw") && rec.optString("exceptionType") == "IllegalArgumentException") {
                        "$key 应抛 IllegalArgumentException: $rec"
                    }
                }
                "非法参数：NaN 坐标 / swipe duration=0 / timeout=0 / longPress duration<0 均抛 IllegalArgumentException"
            }
            finishGestures()
        }

        fun startTimeout() {
            val timeoutBefore = ScriptAccessibilityService.snapshot().gesture
            val started = SystemClock.elapsedRealtime()
            AccessibilityGestureExecutor.click(center.first, center.second, timeoutMs = 1L) { outcome ->
                val rec = gestureRecord("timeout", started, outcome, JSONObject().put("timeoutMs", 1L))
                gesturesJson.put("timeout", rec)
                mainHandler.postDelayed({
                    val after = ScriptAccessibilityService.snapshot().gesture
                    runCheck("gesture_timeout_classified") {
                        check(outcome is GestureOutcome.Failure) { "timeoutMs=1ms 应触发超时失败: $outcome" }
                        val failure = outcome as GestureOutcome.Failure
                        check(failure.error.code == AccessibilityErrorCode.GESTURE_TIMEOUT) {
                            "超时错误码应为 GESTURE_TIMEOUT，实际 ${failure.error.code}: ${failure.error.message}"
                        }
                        check(failure.timedOut && !failure.cancelled) { "超时标记错误: $failure" }
                        check(Looper.myLooper() == Looper.getMainLooper()) { "超时回调不在主线程" }
                        check(after.timeoutCount > timeoutBefore.timeoutCount) {
                            "timeoutCount 未增加: $timeoutBefore -> $after"
                        }
                        "timeoutMs=1ms 回调 Failure(GESTURE_TIMEOUT, timedOut=true, cancelled=false)，主线程回调，timeoutCount ${timeoutBefore.timeoutCount}→${after.timeoutCount}"
                    }
                    mainHandler.postDelayed({ startInvalid() }, 120L)
                }, 200L)
            }
        }

        fun startCancel() {
            val cancelBefore = ScriptAccessibilityService.snapshot().gesture
            val started = SystemClock.elapsedRealtime()
            val request = AccessibilityGestureExecutor.longPress(
                center.first,
                center.second,
                durationMs = 900L,
                timeoutMs = 3_000L,
            ) { outcome ->
                val rec = gestureRecord(
                    "cancel",
                    started,
                    outcome,
                    JSONObject()
                        .put("cancelDelayMs", 60L)
                        .put("inFlightMayComplete", true),
                )
                gesturesJson.put("cancel", rec)
                mainHandler.postDelayed({
                    val after = ScriptAccessibilityService.snapshot().gesture
                    rec.put("longPressCountAtCheck", longPressCount)
                    runCheck("gesture_cancel_semantics") {
                        check(outcome is GestureOutcome.Failure) { "cancel() 后应回调失败: $outcome" }
                        val failure = outcome as GestureOutcome.Failure
                        check(failure.error.code == AccessibilityErrorCode.GESTURE_CANCELLED) {
                            "取消错误码应为 GESTURE_CANCELLED，实际 ${failure.error.code}: ${failure.error.message}"
                        }
                        check(failure.cancelled && !failure.timedOut) { "取消标记错误: $failure" }
                        check(Looper.myLooper() == Looper.getMainLooper()) { "取消回调不在主线程" }
                        check(after.cancelCount > cancelBefore.cancelCount) {
                            "cancelCount 未增加: $cancelBefore -> $after"
                        }
                        "GestureRequest.cancel() 回调 Failure(GESTURE_CANCELLED, cancelled=true)，主线程回调，cancelCount ${cancelBefore.cancelCount}→${after.cancelCount}；取消语义：已派发到系统的在途手势仍可能完成（Android 无直接取消系统手势 API）"
                    }
                    // 等待在途长按手势结束，避免与后续超时用例互相干扰。
                    mainHandler.postDelayed({ startTimeout() }, 950L)
                }, 180L)
            }
            mainHandler.postDelayed({ request.cancel() }, 60L)
        }

        fun startLongPress() {
            val before = longPressCount
            val started = SystemClock.elapsedRealtime()
            AccessibilityGestureExecutor.longPress(
                center.first,
                center.second,
                durationMs = 700L,
                timeoutMs = 2_500L,
            ) { outcome ->
                val rec = gestureRecord("long_press", started, outcome, JSONObject().put("longPressCountBefore", before))
                gesturesJson.put("longPress", rec)
                mainHandler.postDelayed({
                    rec.put("longPressCountAfter", longPressCount)
                    runCheck("gesture_long_press_success") {
                        check(outcome is GestureOutcome.Success) { "longPress 应成功: $outcome" }
                        val success = outcome as GestureOutcome.Success
                        check(Looper.myLooper() == Looper.getMainLooper()) { "longPress 回调不在主线程" }
                        check(success.type.name == "LONG_PRESS") { "longPress 类型错误: ${success.type}" }
                        check(longPressCount > before) { "长按目标未收到事件: before=$before after=$longPressCount" }
                        "真实 longPress 成功：回调 Success(LONG_PRESS) 主线程，长按计数 $before→$longPressCount"
                    }
                    mainHandler.postDelayed({ startCancel() }, 120L)
                }, 350L)
            }
        }

        fun startSwipe() {
            val started = SystemClock.elapsedRealtime()
            AccessibilityGestureExecutor.swipe(
                swipeX1,
                swipeY,
                swipeX2,
                swipeY,
                durationMs = 250L,
                timeoutMs = 2_000L,
            ) { outcome ->
                val rec = gestureRecord("swipe", started, outcome)
                gesturesJson.put("swipe", rec)
                runCheck("gesture_swipe_success") {
                    check(outcome is GestureOutcome.Success) { "swipe 应成功: $outcome" }
                    val success = outcome as GestureOutcome.Success
                    check(Looper.myLooper() == Looper.getMainLooper()) { "swipe 回调不在主线程" }
                    check(success.type.name == "SWIPE") { "swipe 类型错误: ${success.type}" }
                    "真实 swipe 成功：回调 Success(SWIPE) 主线程，路径 (${"%.1f".format(Locale.US, swipeX1)},${"%.1f".format(Locale.US, swipeY)})→(${"%.1f".format(Locale.US, swipeX2)},${"%.1f".format(Locale.US, swipeY)}) duration=250ms"
                }
                mainHandler.postDelayed({ startLongPress() }, 120L)
            }
        }

        val clickBefore = clickCount
        val clickStarted = SystemClock.elapsedRealtime()
        AccessibilityGestureExecutor.click(center.first, center.second, timeoutMs = 2_000L) { outcome ->
            val rec = gestureRecord("click", clickStarted, outcome, JSONObject().put("clickCountBefore", clickBefore))
            gesturesJson.put("click", rec)
            mainHandler.postDelayed({
                rec.put("clickCountAfter", clickCount)
                runCheck("gesture_click_success") {
                    check(outcome is GestureOutcome.Success) { "click 应成功: $outcome" }
                    val success = outcome as GestureOutcome.Success
                    check(Looper.myLooper() == Looper.getMainLooper()) { "click 回调不在主线程" }
                    check(success.type.name == "CLICK") { "click 类型错误: ${success.type}" }
                    check(clickCount > clickBefore) { "点击目标未收到事件: before=$clickBefore after=$clickCount" }
                    "真实 click 成功：回调 Success(CLICK) 主线程，目标 (${"%.1f".format(Locale.US, center.first)},${"%.1f".format(Locale.US, center.second)})，点击计数 $clickBefore→$clickCount"
                }
                mainHandler.postDelayed({ startSwipe() }, 120L)
            }, 350L)
        }
    }

    // ---------------------------------------------------------------------
    // 已连接链路：真实帧 → PixelBuffer → findImage/findColor → 节点 → 手势 → 脚本
    // ---------------------------------------------------------------------
    private fun startConnectedChain() {
        if (::scrollView.isInitialized && scrollView.canScrollVertically(-1)) {
            scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
            mainHandler.postDelayed({ startConnectedChain() }, 120L)
            return
        }
        if (!::targetAView.isInitialized || targetAView.width == 0 || targetAView.height == 0 ||
            !::targetBView.isInitialized || targetBView.width == 0 || targetBView.height == 0 ||
            !::gestureTargetView.isInitialized || gestureTargetView.width == 0 || gestureTargetView.height == 0
        ) {
            mainHandler.postDelayed({ startConnectedChain() }, 100L)
            return
        }

        resetRunState("connected")
        addAction("full chain start: phase=connected")
        runCheck("guide_connected") {
            val guide = AccessibilityStatusMonitor.guide(this)
            check(guide.state == AccessibilityGuideState.CONNECTED) {
                "服务已连接时引导态应为 CONNECTED: $guide"
            }
            check(!guide.needsSettings) { "已连接时引导不应要求跳转设置: $guide" }
            check(guide.title.isNotBlank() && guide.message.isNotBlank()) { "引导文案不完整: $guide" }
            "已连接引导：state=${guide.state} title=${guide.title} action=${guide.actionLabel} needsSettings=false"
        }

        val locA = IntArray(2)
        val locB = IntArray(2)
        val locG = IntArray(2)
        targetAView.getLocationOnScreen(locA)
        targetBView.getLocationOnScreen(locB)
        gestureTargetView.getLocationOnScreen(locG)

        val tPrepare0 = System.nanoTime()
        preparedA = ImageMatcher.prepare(targetBitmapA)
        preparedB = ImageMatcher.prepare(targetBitmapB)
        preparedC = ImageMatcher.prepare(targetBitmapC)
        prepareMs = (System.nanoTime() - tPrepare0) / 1_000_000.0
        timingsJson.put("templatePrepareMs", prepareMs)

        targetsJson = JSONObject()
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
            .put(
                "gesture",
                JSONObject()
                    .put("left", locG[0])
                    .put("top", locG[1])
                    .put("width", gestureTargetView.width)
                    .put("height", gestureTargetView.height)
                    .put("right", locG[0] + gestureTargetView.width)
                    .put("bottom", locG[1] + gestureTargetView.height)
                    .put("centerX", (locG[0] + gestureTargetView.width / 2f).toDouble())
                    .put("centerY", (locG[1] + gestureTargetView.height / 2f).toDouble()),
            )
            .put("prepareMs", prepareMs)
            .put("templateA", "${TARGET_A_WIDTH}x${TARGET_A_HEIGHT}")
            .put("templateB", "${TARGET_B_WIDTH}x${TARGET_B_HEIGHT}")
            .put("templateC", "${TARGET_C_WIDTH}x${TARGET_C_HEIGHT}")

        pixelCache.invalidate()
        ScreenshotCache.invalidate("app_stageb_start")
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
                timingsJson.put("screenshotMs", elapsed.toDouble())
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
                    .put("callbackOnMain", Looper.myLooper() == Looper.getMainLooper())
                    .putN("capturedAtElapsedMs", null)
                    .put("errorCode", err.code.name)
                    .put("errorMessage", err.message)
                    .putN("platformErrorCode", result.platformErrorCode)
                runCheck("screenshot_frame_success") {
                    throw AssertionError("ScreenshotCache.get 失败: ${err.code} ${err.message}")
                }
                runScriptAndFinish("connected")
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
        timingsJson.put("screenshotMs", elapsed.toDouble())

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

        runCheck("screenshot_frame_success") {
            check(frame.width > 0 && frame.height > 0) { "截图尺寸非法: ${frame.width}x${frame.height}" }
            check(callbackOnMain) { "ScreenshotCache 回调不在主线程" }
            check(!frame.bitmap.isRecycled) { "截图 Bitmap 已回收" }
            "ScreenshotCache.get 成功：source=${frame.source} gen=$gen size=${frame.width}x${frame.height} elapsed=${elapsed}ms 主线程回调"
        }

        val targets = targetsJson!!
        val a = targets.getJSONObject("a")
        val b = targets.getJSONObject("b")
        val g = targets.getJSONObject("gesture")
        val aLeft = a.getInt("left")
        val aTop = a.getInt("top")
        val aRight = a.getInt("right")
        val aBottom = a.getInt("bottom")
        val bLeft = b.getInt("left")
        val bTop = b.getInt("top")
        val bRight = b.getInt("right")
        val bBottom = b.getInt("bottom")
        val gLeft = g.getInt("left")
        val gTop = g.getInt("top")
        val gRight = g.getInt("right")
        val gBottom = g.getInt("bottom")

        runCheck("targets_visible") {
            check(aLeft >= 0 && aTop >= 0 && aRight <= frame.width && aBottom <= frame.height) {
                "目标 A 不在截图内: $a frame=${frame.width}x${frame.height}"
            }
            check(bLeft >= 0 && bTop >= 0 && bRight <= frame.width && bBottom <= frame.height) {
                "目标 B 不在截图内: $b frame=${frame.width}x${frame.height}"
            }
            check(aRight - aLeft == TARGET_A_WIDTH && aBottom - aTop == TARGET_A_HEIGHT) { "目标 A 尺寸错误: $a" }
            check(bRight - bLeft == TARGET_B_WIDTH && bBottom - bTop == TARGET_B_HEIGHT) { "目标 B 尺寸错误: $b" }
            check(bLeft >= aRight) { "目标 A/B 重叠: A.right=$aRight B.left=$bLeft" }
            check(gLeft >= 0 && gTop >= 0 && gRight <= frame.width && gBottom <= frame.height) {
                "手势目标不在截图内: $g frame=${frame.width}x${frame.height}"
            }
            check(g.getDouble("centerX") in 0.0..frame.width.toDouble() &&
                g.getDouble("centerY") in 0.0..frame.height.toDouble()) {
                "手势目标中心不在截图内: $g"
            }
            "目标 A ($aLeft,$aTop)-($aRight,$aBottom) ${TARGET_A_WIDTH}x${TARGET_A_HEIGHT}；目标 B ($bLeft,$bTop)-($bRight,$bBottom) ${TARGET_B_WIDTH}x${TARGET_B_HEIGHT}；手势目标 ($gLeft,$gTop)-($gRight,$gBottom)；均位于 ${frame.width}x${frame.height} 截图内"
        }

        val tAcquire = System.nanoTime()
        val buffer = pixelCache.acquire(gen, bitmap)
        val copyMs = (System.nanoTime() - tAcquire) / 1_000_000.0
        val snapAfterAcquire = pixelCache.snapshot()
        activeBuffer = buffer
        activeFrameBitmap = bitmap
        timingsJson.put("pixelBufferMs", copyMs)
        pixelBufferJson = JSONObject()
            .put("acquired", true)
            .put("generation", gen)
            .put("width", buffer.width)
            .put("height", buffer.height)
            .put("stride", buffer.stride)
            .put("copyMs", round2(copyMs))
            .put("baseCopy", baseCopy)
            .put("baseReuse", baseReuse)
            .put("baseRelease", baseRelease)
            .put("copyCount", snapAfterAcquire.copyCount)
            .put("reuseCount", snapAfterAcquire.reuseCount)
            .put("releaseCount", snapAfterAcquire.releaseCount)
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
            "PixelBufferCache.acquire：gen=$gen ${buffer.width}x${buffer.height} stride=${buffer.stride} 全量拷贝一次耗时=${round2(copyMs)}ms（copyCount=${snapAfterAcquire.copyCount}）"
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
            "findImage A 默认 NCC@0.90 在 region=${rectStr(regionA)} 命中 (${hitA.x},${hitA.y}) score=${"%.4f".format(Locale.US, hitA.score)}；searchedPixels=${statsA.searchedPixels} elapsed=${"%.3f".format(Locale.US, statsA.elapsedMs)}ms"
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
            "findImage B 默认 NCC@0.90 在 region=${rectStr(regionB)} 命中 (${hitB.x},${hitB.y}) score=${"%.4f".format(Locale.US, hitB.score)}；searchedPixels=${statsB.searchedPixels} elapsed=${"%.3f".format(Locale.US, statsB.elapsedMs)}ms"
        }

        val statsC = ImageSearchStats()
        val hitC = ImageMatcher.findImage(prepC, buffer, regionA, TemplateMatchConfig(), statsC)
        val notFoundImage = imageResultJson("notFound", hitC, statsC, regionA)
            .put("pass", hitC == null && statsC.hitCount == 0 && statsC.bestScore == null && statsC.parameterError == null)
        runCheck("find_image_not_found_returns_null") {
            check(hitC == null) { "不存在的模板 C 不应命中: $hitC" }
            check(statsC.hitCount == 0 && statsC.bestScore == null && statsC.parameterError == null) { "模板 C 未命中 stats 错误: $statsC" }
            check(statsC.searchedRegion == regionA && statsC.searchedPixels == rectArea(regionA)) { "模板 C 搜索区域 stats 错误: $statsC" }
            "不存在的模板 C ${TARGET_C_WIDTH}x${TARGET_C_HEIGHT} 在 region=${rectStr(regionA)} 返回 null（hitCount=0, bestScore=null）"
        }

        fun channelDelta(x: Int, y: Int): Int = max(
            abs(((x shr 16) and 0xFF) - ((y shr 16) and 0xFF)),
            max(abs(((x shr 8) and 0xFF) - ((y shr 8) and 0xFF)), abs((x and 0xFF) - (y and 0xFF))),
        )

        val csA = ColorSearchStats()
        val colorA = ColorMatcher.findColor(buffer, UNIQUE_A_RGB, regionA, COLOR_TOLERANCE, csA)
        runCheck("find_color_a_tolerance") {
            val pixel = buffer.argbAt(aLeft, aTop)
            check(channelDelta(pixel and 0xFFFFFF, UNIQUE_A_RGB) <= COLOR_TOLERANCE) {
                "目标 A 左上角像素偏离设计唯一色过大: 0x${Integer.toHexString(pixel).uppercase(Locale.US)}"
            }
            check(colorA != null && colorA.x == aLeft && colorA.y == aTop) {
                "findColor 目标 A 唯一色命中错误: $colorA；stats=$csA"
            }
            check(colorA!!.score >= 0.99f && csA.hitCount == 1 && csA.parameterError == null) { "findColor A stats 错误: $csA" }
            check(csA.maxScanPixels == RegionConstraints.DEFAULT_MAX_SCAN_PIXELS && !csA.rejected) { "findColor A 约束 stats 错误: $csA" }
            val expectedScanned = (aTop - regionA.top).toLong() * regionA.width() + (aLeft - regionA.left) + 1L
            check(csA.scannedPixels == expectedScanned && csA.scannedPixels < rectArea(regionA)) {
                "findColor A 首命中提前结束 scanned 错误: scanned=${csA.scannedPixels} expected=$expectedScanned area=${rectArea(regionA)}"
            }
            "findColor(#7A1FA2, tol=$COLOR_TOLERANCE, region=${rectStr(regionA)}) 命中 (${colorA.x},${colorA.y}) score=${"%.4f".format(Locale.US, colorA.score)} scanned=${csA.scannedPixels}/${rectArea(regionA)} elapsed=${"%.3f".format(Locale.US, csA.elapsedMs)}ms"
        }

        val csB = ColorSearchStats()
        val colorB = ColorMatcher.findColor(buffer, UNIQUE_B_RGB, regionB, COLOR_TOLERANCE, csB)
        runCheck("find_color_b_tolerance") {
            val pixel = buffer.argbAt(bLeft, bTop)
            check(channelDelta(pixel and 0xFFFFFF, UNIQUE_B_RGB) <= COLOR_TOLERANCE) {
                "目标 B 左上角像素偏离设计唯一色过大: 0x${Integer.toHexString(pixel).uppercase(Locale.US)}"
            }
            check(colorB != null && colorB.x == bLeft && colorB.y == bTop) {
                "findColor 目标 B 唯一色命中错误: $colorB；stats=$csB"
            }
            check(colorB!!.score >= 0.99f && csB.hitCount == 1 && csB.parameterError == null) { "findColor B stats 错误: $csB" }
            check(csB.maxScanPixels == RegionConstraints.DEFAULT_MAX_SCAN_PIXELS && !csB.rejected) { "findColor B 约束 stats 错误: $csB" }
            val expectedScanned = (bTop - regionB.top).toLong() * regionB.width() + (bLeft - regionB.left) + 1L
            check(csB.scannedPixels == expectedScanned && csB.scannedPixels < rectArea(regionB)) {
                "findColor B 首命中提前结束 scanned 错误: scanned=${csB.scannedPixels} expected=$expectedScanned area=${rectArea(regionB)}"
            }
            "findColor(#1FA27A, tol=$COLOR_TOLERANCE, region=${rectStr(regionB)}) 命中 (${colorB.x},${colorB.y}) score=${"%.4f".format(Locale.US, colorB.score)} scanned=${csB.scannedPixels}/${rectArea(regionB)} elapsed=${"%.3f".format(Locale.US, csB.elapsedMs)}ms"
        }

        val csNotFound = ColorSearchStats()
        val colorNotFound = ColorMatcher.findColor(buffer, UNIQUE_A_RGB, regionB, COLOR_TOLERANCE, csNotFound)
        val notFoundColor = JSONObject()
            .put("pass", colorNotFound == null && csNotFound.hitCount == 0 && csNotFound.parameterError == null)
            .put("hit", colorNotFound != null)
            .put("hitCount", csNotFound.hitCount)
            .put("scannedPixels", csNotFound.scannedPixels)
            .put("elapsedMs", csNotFound.elapsedMs)
            .putN("searchedRegion", csNotFound.searchedRegion?.let { rectStr(it) })
            .putN("parameterError", csNotFound.parameterError)
            .put("stats", colorStatsJson(csNotFound))
        runCheck("find_color_not_found_returns_null") {
            check(colorNotFound == null) { "目标 B 区域不应出现目标 A 唯一色: $colorNotFound" }
            check(csNotFound.hitCount == 0 && csNotFound.parameterError == null) { "找色未命中 stats 错误: $csNotFound" }
            check(csNotFound.scannedPixels == rectArea(regionB)) { "找色未命中应全扫描: $csNotFound" }
            "findColor(#7A1FA2, tol=$COLOR_TOLERANCE) 在 region=${rectStr(regionB)} 返回 null（hitCount=0, scanned=${csNotFound.scannedPixels}）"
        }

        findImageJson = JSONObject()
            .put("regionA", rectStr(regionA))
            .put("regionB", rectStr(regionB))
            .put("a", imageResultJson("targetA", hitA, statsA, regionA))
            .put("b", imageResultJson("targetB", hitB, statsB, regionB))
            .put("notFound", notFoundImage)
        findColorJson = JSONObject()
            .put("a", colorResultJson("targetA", colorA, csA, UNIQUE_A_RGB, regionA, buffer))
            .put("b", colorResultJson("targetB", colorB, csB, UNIQUE_B_RGB, regionB, buffer))
            .put("notFound", notFoundColor)
        timingsJson.put(
            "findImageMs",
            statsA.elapsedMs + statsB.elapsedMs + statsC.elapsedMs,
        )
        timingsJson.put(
            "findColorMs",
            csA.elapsedMs + csB.elapsedMs + csNotFound.elapsedMs,
        )

        val aCoordMatch = hitA != null && colorA != null && hitA.x == colorA.x && hitA.y == colorA.y
        val bCoordMatch = hitB != null && colorB != null && hitB.x == colorB.x && hitB.y == colorB.y
        coordsJson = JSONObject()
            .put("pass", aCoordMatch && bCoordMatch)
            .put(
                "a",
                JSONObject()
                    .putN("imageX", hitA?.x)
                    .putN("imageY", hitA?.y)
                    .putN("colorX", colorA?.x)
                    .putN("colorY", colorA?.y)
                    .put("match", aCoordMatch),
            )
            .put(
                "b",
                JSONObject()
                    .putN("imageX", hitB?.x)
                    .putN("imageY", hitB?.y)
                    .putN("colorX", colorB?.x)
                    .putN("colorY", colorB?.y)
                    .put("match", bCoordMatch),
            )
        runCheck("coords_consistent_find_image_and_find_color") {
            check(aCoordMatch) { "findImage A (${hitA?.x},${hitA?.y}) 与 findColor A (${colorA?.x},${colorA?.y}) 坐标不一致" }
            check(bCoordMatch) { "findImage B (${hitB?.x},${hitB?.y}) 与 findColor B (${colorB?.x},${colorB?.y}) 坐标不一致" }
            "坐标一致：A findImage=(${hitA!!.x},${hitA.y})、findColor=(${colorA!!.x},${colorA.y})；B findImage=(${hitB!!.x},${hitB.y})、findColor=(${colorB!!.x},${colorB.y})"
        }

        runConnectedNodeReads()
        runConnectedGestures { runScriptAndFinish("connected") }
        current?.renderStatus()
    }

    private fun cleanupConnectedRun() {
        val buffer = activeBuffer
        val frameBitmap = activeFrameBitmap
        val pixelBefore = pixelCache.snapshot()
        ScreenshotCache.invalidate("app_stageb_end")
        pixelCache.invalidate()
        val cacheSnap = ScreenshotCache.snapshot()
        val pixelSnap = pixelCache.snapshot()
        pixelBufferJson
            ?.put("copyCount", pixelSnap.copyCount)
            ?.put("reuseCount", pixelSnap.reuseCount)
            ?.put("releaseCount", pixelSnap.releaseCount)
            ?.put("hasBufferFinal", pixelSnap.hasBuffer)
            ?.put("releasedFinal", buffer?.isReleased == true)
            ?.put("frameBitmapRecycled", frameBitmap?.isRecycled == true)
            ?.put("recycledBaseline", recycledBaseline)
            ?.put("finalRecycledCount", cacheSnap.recycledCount)
        timingsJson.put("totalChainMs", (SystemClock.elapsedRealtime() - chainStartRealtime).toDouble())
        runCheck("cleanup_releases_buffer_and_frame") {
            val buf = buffer
            val bmp = frameBitmap
            check(buf != null && buf.isReleased) { "PixelBufferCache.invalidate 后 buffer 未释放" }
            check(bmp != null && bmp.isRecycled) { "T21 缓存失效后旧帧 Bitmap 未回收" }
            check(!cacheSnap.hasFrame && cacheSnap.frameCount == 0) { "T21 缓存未清空: $cacheSnap" }
            check(cacheSnap.recycledCount >= recycledBaseline + 1) {
                "recycledCount 增量不足: baseline=$recycledBaseline now=${cacheSnap.recycledCount}"
            }
            check(!pixelSnap.hasBuffer && pixelSnap.generation == null) { "PixelBufferCache 未清空: $pixelSnap" }
            check(pixelSnap.copyCount == baseCopy + 1) { "copyCount 应仅 +1: base=$baseCopy now=${pixelSnap.copyCount}" }
            check(pixelSnap.releaseCount == pixelBefore.releaseCount + 1) {
                "releaseCount 应 +1: $pixelBefore -> $pixelSnap"
            }
            "收尾 invalidate：T21 缓存清空并回收旧帧（recycledCount $recycledBaseline→${cacheSnap.recycledCount}）；PixelBuffer 释放（releaseCount=${pixelSnap.releaseCount}，copyCount=${pixelSnap.copyCount}），无泄漏"
        }
        activeBuffer = null
        activeFrameBitmap = null
        finishRun("connected")
    }

    // ---------------------------------------------------------------------
    // core-script 脚本执行（宿主绑定 + 异常分类），结果并入 state JSON
    // ---------------------------------------------------------------------
    private fun runScriptAndFinish(phase: String) {
        val started = SystemClock.elapsedRealtime()
        scope.launch {
            val report = try {
                withContext(Dispatchers.Default) { runScriptSuite() }
            } catch (t: Throwable) {
                Log.e(TAG, "script suite fatal", t)
                JSONObject()
                    .put("fatal", "${t::class.java.simpleName}: ${t.message}")
                    .put("allChecksPass", false)
                    .put("checks", JSONObject())
            }
            report.put("elapsedMs", round2((SystemClock.elapsedRealtime() - started).toDouble()))
            scriptJson = report
            val scriptChecks = report.optJSONObject("checks") ?: JSONObject()
            val keys = scriptChecks.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val pass = scriptChecks.optBoolean(key, false)
                runCheck("script_$key") {
                    if (!pass) throw AssertionError("脚本用例失败: $key")
                    "脚本用例 $key 通过"
                }
            }
            runCheck("script_suite_all_pass") {
                check(report.optBoolean("allChecksPass", false)) {
                    "脚本全套用例未全部通过: ${report.optString("fatal")}"
                }
                check(scriptChecks.length() >= 18) { "脚本用例数量不足: ${scriptChecks.length()}" }
                "core-script 脚本执行：${scriptChecks.length()} 项全部通过（宿主绑定/stop/timeout/JS 错误/OOM/协程取消/复用/close 后异常）"
            }
            timingsJson.put("scriptMs", (SystemClock.elapsedRealtime() - started).toDouble())
            if (phase == "connected") cleanupConnectedRun() else finishRun(phase)
        }
    }

    private suspend fun runScriptSuite(): JSONObject = coroutineScope {
        val out = JSONObject()
        val logs = CopyOnWriteArrayList<String>()
        val engine = QuickJsScriptEngine(ScriptEngineConfig())
        try {
            out.put("quickJsVersion", engine.quickJsVersion)
            out.put("defaultTimeoutMs", engine.config.evaluationTimeoutMillis)
            out.put("defaultMemoryLimitBytes", engine.config.memoryLimitBytes)
            out.put("engineMemoryBefore", engine.memoryUsedSize)

            engine.defineFunction("log") { args ->
                logs += args.joinToString(" ")
                args.size
            }
            engine.defineFunction("hostAdd") { args ->
                val a = (args.getOrNull(0) as? Number)?.toInt() ?: error("hostAdd 缺少 a")
                val b = (args.getOrNull(1) as? Number)?.toInt() ?: error("hostAdd 缺少 b")
                a + b
            }
            engine.defineFunction("hostPackage") { _ -> packageName }

            // 1. 宿主函数绑定 + 基础求值（JSON 字符串跨 JS 边界，保持 T52 现状）
            val basic = JSONObject()
            basic.put("int", engine.evaluateInt("1 + 2"))
            basic.put("double", engine.evaluateDouble("1.5 + 2.25"))
            basic.put("boolean", engine.evaluateBoolean("1 < 2"))
            basic.put("string", engine.evaluateString("'script' + '-ok'"))
            val bridge = engine.evaluateString(
                """
                log("hello", 1, 2);
                var sum = hostAdd(20, 22);
                var pkg = hostPackage();
                JSON.stringify({sum: sum, pkg: pkg, onePlusTwo: 1 + 2});
                """.trimIndent(),
                fileName = "bridge.js",
                timeoutMs = 2_000,
            )
            basic.put("bridgeRaw", bridge)
            basic.put("bridge", JSONObject(bridge))
            basic.put("logs", JSONArray(logs.toList()))
            out.put("basic", basic)

            // 2. stop：宿主函数触发信号后调用 stop()
            val startedSignal = CompletableDeferred<Unit>()
            engine.defineFunction("scriptStarted") {
                startedSignal.complete(Unit)
                Unit
            }
            val stopAtNanos = AtomicLong(0L)
            val stopJob = async(Dispatchers.Default) {
                try {
                    engine.evaluateUnit("scriptStarted(); while(true){}", timeoutMs = 5_000)
                    null
                } catch (t: Throwable) {
                    t
                }
            }
            withTimeout(2_000) { startedSignal.await() }
            delay(100)
            stopAtNanos.set(System.nanoTime())
            engine.stop()
            val stopThrowable = withTimeout(2_000) { stopJob.await() }
            val stopElapsed = (System.nanoTime() - stopAtNanos.get()) / 1_000_000.0
            out.put(
                "stop",
                JSONObject()
                    .put("exceptionType", stopThrowable?.let { it::class.java.simpleName } ?: "none")
                    .put("isScriptStoppedException", stopThrowable is ScriptStoppedException)
                    .put("elapsedMs", round2(stopElapsed))
                    .put("reuseAfterStop", engine.evaluateInt("6 * 7")),
            )

            // 3. timeout：无限循环超时
            val timeoutStart = System.nanoTime()
            val timeoutResult = try {
                engine.evaluateUnit("while(true){}", timeoutMs = 400)
                JSONObject().put("exceptionType", "none")
            } catch (t: Throwable) {
                JSONObject()
                    .put("exceptionType", t::class.java.simpleName)
                    .put("isScriptTimeoutException", t is ScriptTimeoutException)
                    .put("timeoutMs", (t as? ScriptTimeoutException)?.timeoutMs ?: -1)
                    .put("elapsedMs", round2((System.nanoTime() - timeoutStart) / 1_000_000.0))
            }
            timeoutResult.put("reuseAfterTimeout", engine.evaluateInt("1 + 1"))
            out.put("timeout", timeoutResult)

            // 4. JS 运行时错误分类
            val jsError = try {
                engine.evaluateUnit("throw new Error('boom')", fileName = "boom.js")
                JSONObject().put("exceptionType", "none")
            } catch (t: Throwable) {
                val evaluation = t as? ScriptEvaluationException
                JSONObject()
                    .put("exceptionType", t::class.java.simpleName)
                    .put("isScriptEvaluationException", evaluation != null)
                    .put("fileName", evaluation?.fileName ?: JSONObject.NULL)
                    .put("lineNumber", evaluation?.lineNumber ?: JSONObject.NULL)
                    .put("columnNumber", evaluation?.columnNumber ?: JSONObject.NULL)
                    .put("hasStack", !evaluation?.stack.isNullOrBlank())
            }
            out.put("jsError", jsError)

            // 5. 内存上限 OOM 分类
            val memStart = System.nanoTime()
            val memory = try {
                engine.evaluateUnit(
                    "let junk = []; while (true) { junk.push('x'.repeat(1024 * 1024)); }",
                    timeoutMs = 3_000,
                )
                JSONObject().put("exceptionType", "none")
            } catch (t: Throwable) {
                JSONObject()
                    .put("exceptionType", t::class.java.simpleName)
                    .put("isScriptEvaluationException", t is ScriptEvaluationException)
                    .put("elapsedMs", round2((System.nanoTime() - memStart) / 1_000_000.0))
                    .put("memoryUsedAfter", runCatching { engine.memoryUsedSize }.getOrNull() ?: -1L)
            }
            memory.put("reuseAfterOom", engine.evaluateInt("2 + 2"))
            out.put("memoryLimit", memory)

            // 6. 协程取消分类
            var cancelThrowable: Throwable? = null
            val cancelJob = launch(Dispatchers.Default) {
                try {
                    engine.evaluateUnit("while(true){}", timeoutMs = 5_000)
                } catch (t: Throwable) {
                    cancelThrowable = t
                }
            }
            delay(120)
            cancelJob.cancel()
            withTimeout(2_000) { cancelJob.join() }
            out.put(
                "cancelled",
                JSONObject()
                    .put("exceptionType", cancelThrowable?.let { it::class.java.simpleName } ?: "none")
                    .put("isScriptCancelledException", cancelThrowable is ScriptCancelledException),
            )
            out.put("reuseAfterCancel", engine.evaluateInt("3 * 3"))
        } finally {
            engine.close()
        }
        out.put("engineClosed", engine.isClosed)
        val closedCall = try {
            engine.evaluateInt("1 + 1")
            JSONObject().put("exceptionType", "none")
        } catch (t: Throwable) {
            JSONObject()
                .put("exceptionType", t::class.java.simpleName)
                .put("isScriptEngineClosedException", t is ScriptEngineClosedException)
        }
        out.put("afterClose", closedCall)

        val basic = out.getJSONObject("basic")
        val bridge = basic.getJSONObject("bridge")
        val stop = out.getJSONObject("stop")
        val timeout = out.getJSONObject("timeout")
        val jsError = out.getJSONObject("jsError")
        val memory = out.getJSONObject("memoryLimit")
        val cancelled = out.getJSONObject("cancelled")
        val scriptChecks = JSONObject()
            .put("basicInt", basic.optInt("int") == 3)
            .put("basicDouble", abs(basic.optDouble("double") - 3.75) < 1e-9)
            .put("basicBoolean", basic.optBoolean("boolean"))
            .put("basicString", basic.optString("string") == "script-ok")
            .put("hostBridgeSum", bridge.optInt("sum") == 42)
            .put("hostBridgePackage", bridge.optString("pkg") == packageName)
            .put("hostLogReceived", logs.any { it.startsWith("hello 1 2") })
            .put("stopTyped", stop.optBoolean("isScriptStoppedException") && stop.optDouble("elapsedMs") < 500.0)
            .put("stopReuse", stop.optInt("reuseAfterStop") == 42)
            .put("timeoutTyped", timeout.optBoolean("isScriptTimeoutException") && timeout.optInt("timeoutMs") == 400)
            .put("timeoutReuse", timeout.optInt("reuseAfterTimeout") == 2)
            .put("jsErrorTyped", jsError.optBoolean("isScriptEvaluationException") && jsError.optString("fileName") == "boom.js")
            .put("memoryTyped", memory.optBoolean("isScriptEvaluationException"))
            .put("memoryReuse", memory.optInt("reuseAfterOom") == 4)
            .put("cancelTyped", cancelled.optBoolean("isScriptCancelledException"))
            .put("reuseAfterCancel", out.optInt("reuseAfterCancel") == 9)
            .put("engineClosed", out.optBoolean("engineClosed"))
            .put("closedCallTyped", closedCall.optBoolean("isScriptEngineClosedException"))
        var allOk = true
        val keys = scriptChecks.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (scriptChecks.optBoolean(key, false) != true) allOk = false
        }
        out.put("checks", scriptChecks)
        out.put("allChecksPass", allOk)
        out.put("logs", JSONArray(logs.toList()))
        out
    }

    // ---------------------------------------------------------------------
    // UI 状态与 state JSON 导出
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
        val guide = AccessibilityStatusMonitor.guide(this)
        val recovery = AccessibilityStatusMonitor.recoveryState()
        val pc = pixelCache.snapshot()
        val c = s.screenshotCache
        val node = nodeReadJson.optJSONObject("default")
        val script = scriptJson
        val lines = mutableListOf<String>()
        lines += "connected=${s.connected} status=${s.status} connectionCount=${s.connectionCount}"
        lines += "guide: state=${guide.state} title=${guide.title} needsSettings=${guide.needsSettings}"
        lines += "recovery: disconnect=${recovery.disconnectCount} reconnect=${recovery.reconnectCount} " +
            "recovered=${recovery.recovered} prompt=${recovery.showDisconnectPrompt}"
        lines += "fullChain: phase=$fullPhase done=$fullDone pass=$fullPass checks=${checks.size}"
        lines += "screenshot: success=${screenshotJson?.optBoolean("success")} " +
            "size=${screenshotJson?.optInt("width")}x${screenshotJson?.optInt("height")} " +
            "error=${screenshotJson?.opt("errorCode")}"
        lines += "pixelCache: generation=${pc.generation ?: "none"} hasBuffer=${pc.hasBuffer} " +
            "copy=${pc.copyCount} reuse=${pc.reuseCount} release=${pc.releaseCount}"
        lines += "nodeRead: ok=${node?.optBoolean("ok")} error=${node?.opt("errorCode")} " +
            "truncated=${node?.optJSONObject("stats")?.optBoolean("truncated")}"
        lines += "gesture: success=${s.gesture.successCount} failure=${s.gesture.failureCount} " +
            "cancel=${s.gesture.cancelCount} timeout=${s.gesture.timeoutCount}"
        lines += "script: allChecksPass=${script?.optBoolean("allChecksPass")} " +
            "checks=${script?.optJSONObject("checks")?.length()}"
        lines += "timings: total=${round2(timingsJson.optDouble("totalChainMs", 0.0))} " +
            "screenshot=${round2(timingsJson.optDouble("screenshotMs", 0.0))} " +
            "findImage=${round2(timingsJson.optDouble("findImageMs", 0.0))} " +
            "findColor=${round2(timingsJson.optDouble("findColorMs", 0.0))} " +
            "nodeRead=${round2(timingsJson.optDouble("nodeReadMs", 0.0))} " +
            "gesture=${round2(timingsJson.optDouble("gestureMs", 0.0))} " +
            "script=${round2(timingsJson.optDouble("scriptMs", 0.0))}"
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
                "appContext",
                JSONObject()
                    .put("privacyAccepted", PrivacyPrefs.isAccepted(this))
                    .put("bottomTabs", JSONArray(MainActivity.TAB_LABELS)),
            )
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
            .put("guide", guideJson(AccessibilityStatusMonitor.guide(this)))
            .put("recovery", recoveryJson(AccessibilityStatusMonitor.recoveryState()))
            .put("statusEvents", JSONArray(synchronized(events) { events.toList() }))
            .put("runContext", runContextJson ?: JSONObject.NULL)
            .put("service", serviceJson(s))
            .put("targets", targetsJson ?: JSONObject.NULL)
            .put("screenshot", screenshotJson ?: JSONObject.NULL)
            .put("pixelBuffer", pixelBufferJson ?: JSONObject.NULL)
            .put("findImage", findImageJson ?: JSONObject.NULL)
            .put("findColor", findColorJson ?: JSONObject.NULL)
            .put("coordsConsistent", coordsJson ?: JSONObject.NULL)
            .put("nodeRead", nodeReadJson)
            .put("gestures", gesturesJson)
            .put("script", scriptJson ?: JSONObject.NULL)
            .put("timings", timingsJson)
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

    private fun centerOnScreen(view: View): Pair<Float, Float> {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return Pair(loc[0] + view.width / 2f, loc[1] + view.height / 2f)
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
