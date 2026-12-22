package com.scriptlite.spike.t23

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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.AccessibilityServiceSnapshot
import com.scriptlite.a11y.ScriptAccessibilityService
import com.scriptlite.a11y.ScreenshotCache
import com.scriptlite.a11y.ScreenshotCacheResult
import com.scriptlite.image.ColorMatchAlgorithm
import com.scriptlite.image.ColorMatchConfig
import com.scriptlite.image.ColorMatcher
import com.scriptlite.image.ColorSearchStats
import com.scriptlite.image.PixelBuffer
import com.scriptlite.image.PixelBufferCache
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
import kotlin.math.sqrt

/**
 * T23 真机验收 demo：验证 ColorMatcher.findColor / findAllColors 的精确命中、三种阈值算法边界、
 * 区域裁剪与越界、半透明/亮度变化、stride/padding、多结果顺序与上限、参数校验可观测、
 * 性能，以及真实截图帧 → PixelBufferCache → findColor 不重复全量拷贝的链路。
 *
 * 启动时自动执行图像自检（不依赖无障碍）；intent extra `t23_action` 触发动作（launchMode=singleTask）：
 * run_self_tests / frame_flow / refresh / clear_actions / scroll_top / scroll_bottom。
 */
class T23Activity : Activity() {
    companion object {
        private const val TAG = "T23Demo"
        const val ACTION_EXTRA = "t23_action"

        private const val MAX_ACTIONS = 180
        private const val MAX_CHECKS = 180

        /** 色块颜色（RGB #7A1FA2），界面其他位置不使用该精确颜色，阈值 0 精确匹配。 */
        const val TARGET_COLOR_RGB: Int = 0x7A1FA2
        val TARGET_COLOR_ARGB: Int = 0xFF7A1FA2.toInt()
        private const val BLOCK_WIDTH_PX = 240
        private const val BLOCK_HEIGHT_PX = 140

        private data class CheckRecord(val name: String, val pass: Boolean, val detail: String)

        // 进程级状态：Activity 暂停/重建时动作、结果与日志不丢失。
        private val actions = ArrayDeque<String>()
        private val selfTests = ArrayDeque<CheckRecord>()
        private val flowChecks = ArrayDeque<CheckRecord>()
        private val selfMetrics = LinkedHashMap<String, Any>()
        private val flowMetrics = LinkedHashMap<String, Any>()

        @Volatile
        private var selfTestsDone = false

        @Volatile
        private var selfTestsPass = false

        @Volatile
        private var flowDone = false

        @Volatile
        private var flowPass = false

        private var flowFrame: JSONObject? = null
        private var flowBlock: JSONObject? = null
        private var flowFirstGen = -1L
        private var flowBaseCopy = 0L
        private var flowBaseReuse = 0L
        private var flowBaseRelease = 0L
        private var flowBaseRecycled = 0L
        private var flowFinalRecycled = 0L

        // 像素缓存适配器：不持有 Bitmap，只持有自有的 PixelBuffer。
        private val pixelCache = PixelBufferCache()

        @Volatile
        private var current: T23Activity? = null

        private fun timestamp(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

        private fun addAction(message: String) {
            actions.addLast("[${timestamp()}] $message")
            while (actions.size > MAX_ACTIONS) actions.removeFirst()
            AccessibilityLog.i("demo: $message")
            Log.i(TAG, message)
        }

        private fun runCheck(list: ArrayDeque<CheckRecord>, name: String, block: () -> String) {
            val record = try {
                CheckRecord(name, true, block())
            } catch (t: Throwable) {
                CheckRecord(name, false, "${t::class.java.simpleName}: ${t.message}")
            }
            list.addLast(record)
            while (list.size > MAX_CHECKS) list.removeFirst()
            addAction("check ${if (record.pass) "PASS" else "FAIL"} $name: ${record.detail}")
            if (!record.pass) {
                AccessibilityLog.e("T23 check failed: $name: ${record.detail}")
            }
            current?.renderStatus()
        }

        private fun hex(value: Int): String = "0x" + Integer.toHexString(value).uppercase(Locale.US)

        private fun expectedScanned(region: Rect, hitX: Int, hitY: Int): Long =
            (hitY - region.top).toLong() * region.width() + (hitX - region.left) + 1L

        private fun makePatternBitmap(width: Int, height: Int, fill: Int, targetX: Int, targetY: Int, target: Int): Bitmap {
            val pixels = IntArray(width * height) { fill }
            pixels[targetY * width + targetX] = target
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.setHasAlpha(true)
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            return bitmap
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var scrollView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var actionView: TextView
    private lateinit var colorBlockView: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 251))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "T23 findColor() 区域+阈值验收"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(24, 32, 48))
        })

        // 真实截图找色目标：固定 240x140 px 纯色块，屏幕坐标由 getLocationOnScreen 记录。
        colorBlockView = View(this).apply {
            setBackgroundColor(TARGET_COLOR_ARGB)
            layoutParams = LinearLayout.LayoutParams(BLOCK_WIDTH_PX, BLOCK_HEIGHT_PX).apply {
                leftMargin = dp(24)
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        }
        root.addView(colorBlockView)

        root.addView(button("刷新状态") { renderStatus() })
        root.addView(button("重跑图像自检（不依赖无障碍）") { runSelfTests() })
        root.addView(button("缓存帧找色流程（需要无障碍服务）") { startFrameFlow() })
        root.addView(button("清理动作记录") {
            actions.clear()
            selfTests.clear()
            flowChecks.clear()
            selfMetrics.clear()
            flowMetrics.clear()
            selfTestsDone = false
            selfTestsPass = false
            flowDone = false
            flowPass = false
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
        if (!selfTestsDone) runSelfTests()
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

    /** 处理 adb 验收脚本传入的 `t23_action`；返回 true 表示已识别。 */
    private fun handleAction(intent: Intent?): Boolean {
        val action = intent?.getStringExtra(ACTION_EXTRA) ?: return false
        when (action) {
            "refresh" -> renderStatus()
            "run_self_tests" -> runSelfTests()
            "frame_flow" -> startFrameFlow()
            "clear_actions" -> {
                actions.clear()
                selfTests.clear()
                flowChecks.clear()
                selfMetrics.clear()
                flowMetrics.clear()
                selfTestsDone = false
                selfTestsPass = false
                flowDone = false
                flowPass = false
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

    private fun runSelfTests() {
        selfTests.clear()
        selfMetrics.clear()

        // 1. 精确命中 + 源图绝对坐标 + 首命中提前结束
        runCheck(selfTests, "exact_hit_and_absolute_coords") {
            val w = 8
            val h = 6
            val arr = IntArray(w * h) { 0xFF010203.toInt() }
            arr[2 * w + 3] = 0xFF112233.toInt()
            val buf = PixelBuffer.wrap(w, h, arr)
            try {
                val stats = ColorSearchStats()
                val hit = ColorMatcher.findColor(buf, 0x112233, Rect(0, 0, w, h), 0, stats)
                check(hit != null && hit.x == 3 && hit.y == 2 && hit.score == 1f) { "首命中错误: $hit" }
                check(stats.scannedPixels == 2L * w + 4) { "scannedPixels 错误: ${stats.scannedPixels}" }
                check(stats.hitCount == 1 && stats.searchedRegion == Rect(0, 0, w, h)) { "stats 错误: $stats" }
                check(stats.parameterError == null && stats.elapsedNanos > 0L) { "stats 错误: $stats" }

                val stats2 = ColorSearchStats()
                val hit2 = ColorMatcher.findColor(buf, 0x112233, Rect(2, 1, 6, 5), 0, stats2)
                check(hit2 != null && hit2.x == 3 && hit2.y == 2) { "region 偏移后绝对坐标错误: $hit2" }
                check(stats2.searchedRegion == Rect(2, 1, 6, 5)) { "searchedRegion 错误: ${stats2.searchedRegion}" }
                check(stats2.scannedPixels == 4L + 2L) { "scannedPixels 错误: ${stats2.scannedPixels}" }
                "8x6 目标(3,2)：全图命中 (3,2) score=1.0，scanned=${stats.scannedPixels}（首命中提前结束）；region(2,1,6,5) 返回源图绝对坐标 (3,2)，scanned=${stats2.scannedPixels}，searchedRegion=${stats2.searchedRegion}"
            } finally {
                buf.release()
            }
        }

        // 2. 找不到返回 null；区域外不命中；空/完全越界 region 抛 IllegalArgumentException 且 stats 记录原因
        runCheck(selfTests, "not_found_and_region_errors") {
            val w = 6
            val h = 5
            val arr = IntArray(w * h) { 0xFF101010.toInt() }
            arr[1 * w + 1] = 0xFFAA5500.toInt()
            val buf = PixelBuffer.wrap(w, h, arr)
            try {
                val statsNone = ColorSearchStats()
                val none = ColorMatcher.findColor(buf, 0xAA5500, Rect(2, 0, 6, 5), 0, statsNone)
                check(none == null) { "区域外目标不应命中: $none" }
                check(statsNone.scannedPixels == 4L * 5 && statsNone.hitCount == 0) { "stats 错误: $statsNone" }
                check(statsNone.searchedRegion == Rect(2, 0, 6, 5) && statsNone.parameterError == null) { "stats 错误: $statsNone" }

                val statsOther = ColorSearchStats()
                val none2 = ColorMatcher.findColor(buf, 0xAA5500, Rect(0, 2, 6, 5), 0, statsOther)
                check(none2 == null && statsOther.scannedPixels == 6L * 3) { "区域外应不命中: $none2 $statsOther" }

                val statsEmpty = ColorSearchStats()
                val e1 = runCatching { ColorMatcher.findColor(buf, 0xAA5500, Rect(2, 2, 2, 4), 0, statsEmpty) }.exceptionOrNull()
                check(e1 is IllegalArgumentException && e1.message?.contains("为空") == true) { "空 region 异常错误: $e1" }
                check(statsEmpty.parameterError == e1.message && statsEmpty.scannedPixels == 0L && statsEmpty.searchedRegion == null) {
                    "空 region stats 错误: $statsEmpty"
                }

                val statsOutside = ColorSearchStats()
                val e2 = runCatching { ColorMatcher.findColor(buf, 0xAA5500, Rect(10, 10, 20, 20), 0, statsOutside) }.exceptionOrNull()
                check(e2 is IllegalArgumentException && e2.message?.contains("完全超出") == true) { "越界 region 异常错误: $e2" }
                check(statsOutside.parameterError == e2.message && statsOutside.scannedPixels == 0L) { "越界 stats 错误: $statsOutside" }
                "目标在 (1,1)，搜索 region(2,0,6,5) 返回 null 且 scanned=20/hitCount=0；region(0,2,6,5) 返回 null；空 region 与完全越界 region 抛 IllegalArgumentException，stats.parameterError 记录原因（${e1.message} / ${e2.message}）"
            } finally {
                buf.release()
            }
        }

        // 3. 每通道容差边界（含 <= 边界、±方向、score）
        runCheck(selfTests, "channel_tolerance_boundary") {
            val pixels = intArrayOf(
                0xFF6EA0BE.toInt(), // (110,160,190) diff (+10,+10,-10) 边界命中
                0xFF6F96C8.toInt(), // (111,150,200) diff (+11,0,0) 超界
                0xFF5A8CD2.toInt(), // (90,140,210) diff (-10,-10,+10) 边界命中
                0xFF5996C8.toInt(), // (89,150,200) diff (-11,0,0) 超界
                0xFF6496C8.toInt(), // (100,150,200) 精确
            )
            val buf = PixelBuffer.wrap(5, 1, pixels)
            try {
                val s0 = ColorSearchStats()
                val h0 = ColorMatcher.findColor(buf, 0x6496C8, Rect(0, 0, 5, 1), 10, s0)
                check(h0 != null && h0.x == 0 && h0.y == 0) { "边界命中错误: $h0" }
                val expectedScore = 1f - 10f / 255f
                check(abs(h0!!.score - expectedScore) < 1e-5f) { "score 错误: ${h0.score} vs $expectedScore" }

                val s1 = ColorSearchStats()
                val h1 = ColorMatcher.findColor(buf, 0x6496C8, Rect(1, 0, 4, 1), 10, s1)
                check(h1 != null && h1.x == 2) { "跳过 x=1 超界后命中错误: $h1" }
                check(s1.scannedPixels == 2L) { "scannedPixels 错误: ${s1.scannedPixels}" }

                val s2 = ColorSearchStats()
                val n2 = ColorMatcher.findColor(buf, 0x6496C8, Rect(0, 0, 2, 1), 9, s2)
                check(n2 == null && s2.scannedPixels == 2L && s2.hitCount == 0) { "threshold=9 不应命中: $n2 $s2" }

                val s3 = ColorSearchStats()
                val h3 = ColorMatcher.findColor(buf, 0x6496C8, Rect(4, 0, 5, 1), 0, s3)
                check(h3 != null && h3.x == 4 && h3.score == 1f) { "threshold=0 精确命中错误: $h3" }

                val s4 = ColorSearchStats()
                val n4 = ColorMatcher.findColor(buf, 0x6496C8, Rect(3, 0, 4, 1), 10, s4)
                check(n4 == null) { "diff=-11 不应命中: $n4" }
                "目标(100,150,200)：diff(+10,+10,-10) 与 (-10,-10,+10) 在 threshold=10 命中（边界包含 <=），score=${h0.score}；diff +11/-11 不命中；threshold=9 对 diff=10 返回 null；threshold=0 仅精确命中"
            } finally {
                buf.release()
            }
        }

        // 4. 欧氏距离算法
        runCheck(selfTests, "euclidean_algorithm") {
            val pixels = intArrayOf(
                0xFF060800.toInt(), // (6,8,0) dist=10
                0xFF060801.toInt(), // (6,8,1) dist=sqrt(101)
                0xFF000000.toInt(), // 精确
                0xFFFFFFFF.toInt(), // (255,255,255) 最大距离
            )
            val buf = PixelBuffer.wrap(4, 1, pixels)
            val maxDist = ColorMatcher.MAX_EUCLIDEAN_DISTANCE
            try {
                val cfg10 = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, 10.0)
                val s0 = ColorSearchStats()
                val h0 = ColorMatcher.findColor(buf, 0x000000, Rect(0, 0, 1, 1), cfg10, s0)
                check(h0 != null && h0.x == 0) { "欧氏边界命中错误: $h0" }
                check(abs(h0!!.score - (1f - 10f / maxDist.toFloat())) < 1e-5f) { "欧氏 score 错误: ${h0.score}" }

                val s1 = ColorSearchStats()
                val n1 = ColorMatcher.findColor(buf, 0x000000, Rect(1, 0, 2, 1), cfg10, s1)
                check(n1 == null) { "dist=sqrt(101)>10 不应命中: $n1" }

                val cfgExact101 = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, sqrt(101.0))
                val h2 = ColorMatcher.findColor(buf, 0x000000, Rect(1, 0, 2, 1), cfgExact101)
                check(h2 != null && h2.x == 1) { "threshold=sqrt(101) 应命中: $h2" }

                val cfgBelow = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, 10.049)
                val n3 = ColorMatcher.findColor(buf, 0x000000, Rect(1, 0, 2, 1), cfgBelow)
                check(n3 == null) { "threshold=10.049 不应命中 sqrt(101): $n3" }

                val cfg0 = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, 0.0)
                val h4 = ColorMatcher.findColor(buf, 0x000000, Rect(2, 0, 3, 1), cfg0)
                check(h4 != null && h4.x == 2 && h4.score == 1f) { "欧氏精确命中错误: $h4" }

                val cfgMax = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, maxDist)
                val h5 = ColorMatcher.findColor(buf, 0x000000, Rect(3, 0, 4, 1), cfgMax)
                check(h5 != null && h5.x == 3 && h5.score <= 1e-4f) { "最大距离命中错误: $h5" }

                val cfgBelowMax = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, maxDist - 0.01)
                val n6 = ColorMatcher.findColor(buf, 0x000000, Rect(3, 0, 4, 1), cfgBelowMax)
                check(n6 == null) { "threshold=max-0.01 不应命中最大距离: $n6" }
                "目标(0,0,0)：dist=10 在 threshold=10.0 命中 score=${h0.score}；dist=sqrt(101) 在 10.0 不命中、在 sqrt(101) 命中、在 10.049 不命中；精确匹配 score=1.0；dist=MAX($maxDist) 在 MAX 命中 score=${h5.score}，在 MAX-0.01 不命中"
            } finally {
                buf.release()
            }
        }

        // 5. 相似度百分比算法
        runCheck(selfTests, "similarity_percent_algorithm") {
            val pixels = intArrayOf(
                0xFF060800.toInt(), // dist=10 -> sim
                0xFF000000.toInt(), // 精确 -> 100%
                0xFFFFFFFF.toInt(), // 最大距离 -> 0%
                0xFF640000.toInt(), // (100,0,0) dist=100
            )
            val buf = PixelBuffer.wrap(4, 1, pixels)
            val maxDist = ColorMatcher.MAX_EUCLIDEAN_DISTANCE
            val sim10 = (1.0 - 10.0 / maxDist) * 100.0
            val sim100 = (1.0 - 100.0 / maxDist) * 100.0
            try {
                val cfgBelow = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, sim10 - 0.01)
                val s0 = ColorSearchStats()
                val h0 = ColorMatcher.findColor(buf, 0x000000, Rect(0, 0, 1, 1), cfgBelow, s0)
                check(h0 != null && h0.x == 0) { "相似度命中错误: $h0" }
                check(abs(h0!!.score - (1f - 10f / maxDist.toFloat())) < 1e-5f) { "相似度 score 错误: ${h0.score}" }

                val cfgAbove = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, sim10 + 0.01)
                val n1 = ColorMatcher.findColor(buf, 0x000000, Rect(0, 0, 1, 1), cfgAbove)
                check(n1 == null) { "相似度低于阈值不应命中: $n1" }

                val cfg100 = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, 100.0)
                val h2 = ColorMatcher.findColor(buf, 0x000000, Rect(1, 0, 2, 1), cfg100)
                check(h2 != null && h2.x == 1 && h2.score == 1f) { "100% 精确命中错误: $h2" }
                val n3 = ColorMatcher.findColor(buf, 0x000000, Rect(0, 0, 1, 1), cfg100)
                check(n3 == null) { "100% 阈值对非精确像素不应命中: $n3" }

                val cfg0 = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, 0.0)
                val h4 = ColorMatcher.findColor(buf, 0x000000, Rect(2, 0, 3, 1), cfg0)
                check(h4 != null && h4.x == 2 && h4.score <= 1e-4f) { "0% 阈值命中错误: $h4" }

                val cfgSim100Low = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, sim100 - 0.01)
                val cfgSim100High = ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, sim100 + 0.01)
                val h5 = ColorMatcher.findColor(buf, 0x000000, Rect(3, 0, 4, 1), cfgSim100Low)
                val n6 = ColorMatcher.findColor(buf, 0x000000, Rect(3, 0, 4, 1), cfgSim100High)
                check(h5 != null && h5.x == 3) { "sim=%.4f 应在 %.4f 命中: $h5".format(Locale.US, sim100, sim100 - 0.01) }
                check(n6 == null) { "sim=%.4f 不应在 %.4f 命中: $n6".format(Locale.US, sim100, sim100 + 0.01) }
                "目标(0,0,0)：dist=10 相似度 ${"%.4f".format(Locale.US, sim10)}%，在 ${"%.4f".format(Locale.US, sim10 - 0.01)} 命中、在 ${"%.4f".format(Locale.US, sim10 + 0.01)} 不命中，score=${h0.score}；100% 仅精确匹配；0% 命中最大距离像素 score=${h4.score}；dist=100 相似度 ${"%.4f".format(Locale.US, sim100)}% 边界正确"
            } finally {
                buf.release()
            }
        }

        // 6. 半透明/全透明（alpha 忽略）与亮度变化行为
        runCheck(selfTests, "alpha_and_brightness") {
            val pixels = intArrayOf(
                0x00010203, // alpha=0 非目标
                0x8012AB34.toInt(), // 半透明目标 RGB
                0x0012AB34, // 全透明目标 RGB
                0xFF12AB34.toInt(), // 不透明目标 RGB
                0xFF6E6E6E.toInt(), // (110,110,110) 相对 (100,100,100) diff=+10
                0xFF6F6F6F.toInt(), // (111,111,111) diff=+11
                0xFF5A5A5A.toInt(), // (90,90,90) diff=-10
                0xFF595959.toInt(), // (89,89,89) diff=-11
            )
            val buf = PixelBuffer.wrap(8, 1, pixels)
            try {
                val h0 = ColorMatcher.findColor(buf, 0xFF12AB34.toInt(), Rect(0, 0, 4, 1), 0)
                check(h0 != null && h0.x == 1 && h0.y == 0 && h0.score == 1f) { "半透明像素应忽略 alpha 命中: $h0" }
                val h1 = ColorMatcher.findColor(buf, 0x0012AB34, Rect(0, 0, 4, 1), 0)
                check(h1 != null && h1.x == 1) { "目标色 alpha=0 应忽略并命中: $h1" }
                val h2 = ColorMatcher.findColor(buf, 0x7F12AB34, Rect(2, 0, 4, 1), 0)
                check(h2 != null && h2.x == 2) { "全透明源像素应匹配: $h2" }
                check(ColorMatcher.matches(0x8012AB34.toInt(), 0xFF12AB34.toInt(), ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 0.0))) {
                    "matches 应忽略 alpha"
                }

                val h3 = ColorMatcher.findColor(buf, 0x646464, Rect(4, 0, 8, 1), 10)
                check(h3 != null && h3.x == 4) { "亮度 +10 边界应命中: $h3" }
                val h4 = ColorMatcher.findColor(buf, 0x646464, Rect(5, 0, 8, 1), 10)
                check(h4 != null && h4.x == 6) { "亮度 +11 跳过、-10 命中错误: $h4" }
                val n5 = ColorMatcher.findColor(buf, 0x646464, Rect(7, 0, 8, 1), 10)
                check(n5 == null) { "亮度 -11 不应命中: $n5" }
                val h6 = ColorMatcher.findColor(buf, 0x646464, Rect(5, 0, 6, 1), 11)
                check(h6 != null && h6.x == 5) { "threshold=11 应命中 +11: $h6" }
                val n7 = ColorMatcher.findColor(buf, 0x646464, Rect(4, 0, 5, 1), 0)
                check(n7 == null) { "亮度变化后 threshold=0 不应命中: $n7" }
                "alpha 忽略：0x8012AB34/0x0012AB34/0xFF12AB34 与目标 0xFF12AB34（及 0x0012AB34/0x7F12AB34）threshold=0 均命中 (1,0) score=1.0；亮度目标(100,100,100)：+10/-10 在 threshold=10 命中，+11/-11 不命中，+11 在 threshold=11 命中，亮度变化后 threshold=0 不命中"
            } finally {
                buf.release()
            }
        }

        // 7. stride/padding 正确性 + 区域裁剪
        runCheck(selfTests, "stride_padding_and_region_clip") {
            val w = 4
            val h = 3
            val stride = 7
            val paddingColor = 0xFFCC3344.toInt()
            val arr = IntArray(stride * h) { paddingColor } // padding 列 x=4..6 全部填目标色
            for (y in 0 until h) {
                for (x in 0 until w) arr[y * stride + x] = 0xFF010203.toInt()
            }
            val buf = PixelBuffer.wrap(w, h, arr, stride)
            try {
                val s0 = ColorSearchStats()
                val n0 = ColorMatcher.findColor(buf, 0xCC3344, Rect(0, 0, w, h), 0, s0)
                check(n0 == null) { "行尾 padding 不应被扫描: $n0" }
                check(s0.scannedPixels == 12L) { "scannedPixels 应为 4*3=12: ${s0.scannedPixels}" }

                arr[1 * stride + 2] = paddingColor
                val s1 = ColorSearchStats()
                val h1 = ColorMatcher.findColor(buf, 0xCC3344, Rect(0, 0, w, h), 0, s1)
                check(h1 != null && h1.x == 2 && h1.y == 1) { "真实像素命中错误: $h1" }
                check(s1.scannedPixels == 4L + 3L) { "scannedPixels 错误: ${s1.scannedPixels}" }

                val s2 = ColorSearchStats()
                val h2 = ColorMatcher.findColor(buf, 0xCC3344, Rect(-2, -1, 3, 2), 0, s2)
                check(h2 != null && h2.x == 2 && h2.y == 1) { "负坐标裁剪后命中错误: $h2" }
                check(s2.searchedRegion == Rect(0, 0, 3, 2)) { "searchedRegion 错误: ${s2.searchedRegion}" }
                check(s2.scannedPixels == 6L) { "scannedPixels 错误: ${s2.scannedPixels}" }

                val s3 = ColorSearchStats()
                val h3 = ColorMatcher.findColor(buf, 0xCC3344, Rect(1, 1, 100, 100), 0, s3)
                check(h3 != null && h3.x == 2 && h3.y == 1) { "右下越界裁剪后命中错误: $h3" }
                check(s3.searchedRegion == Rect(1, 1, 4, 3)) { "searchedRegion 错误: ${s3.searchedRegion}" }
                check(s3.scannedPixels == 2L) { "scannedPixels 错误: ${s3.scannedPixels}" }

                val s4 = ColorSearchStats()
                val n4 = ColorMatcher.findColor(buf, 0xCC3344, Rect(3, 0, 100, 3), 0, s4)
                check(n4 == null && s4.searchedRegion == Rect(3, 0, 4, 3) && s4.scannedPixels == 3L) {
                    "padding 列不应被扫描: $n4 $s4"
                }
                "stride=7 width=4：padding 列 x=4..6 填目标色时全图返回 null（scanned=12）；真实像素 (2,1) 命中 (2,1)；region(-2,-1,3,2) 裁剪为 (0,0,3,2) 仍返回绝对坐标 (2,1)（scanned=6）；region(1,1,100,100) 裁剪为 (1,1,4,3) 命中 (2,1)；region(3,0,100,3) 裁剪为 (3,0,4,3) 返回 null（padding 不读取）"
            } finally {
                buf.release()
            }
        }

        // 8. 多结果：行优先顺序、maxResults 限制、默认上限、无命中、非法 maxResults
        runCheck(selfTests, "multi_results_order_limit") {
            val w = 5
            val h = 4
            val arr = IntArray(w * h) { 0xFF010101.toInt() }
            val targets = listOf(0 to 0, 2 to 0, 4 to 1, 1 to 3)
            for ((x, y) in targets) arr[y * w + x] = 0xFFABCDEF.toInt()
            val buf = PixelBuffer.wrap(w, h, arr)
            try {
                val sAll = ColorSearchStats()
                val all = ColorMatcher.findAllColors(buf, 0xABCDEF, Rect(0, 0, w, h), 0, maxResults = 0, stats = sAll)
                check(all.size == 4) { "结果数错误: ${all.size}" }
                for (i in targets.indices) {
                    check(all[i].x == targets[i].first && all[i].y == targets[i].second && all[i].score == 1f) {
                        "第 $i 个结果错误: ${all[i]}"
                    }
                }
                check(sAll.hitCount == 4 && sAll.scannedPixels == 20L) { "stats 错误: $sAll" }

                val sLimit = ColorSearchStats()
                val limited = ColorMatcher.findAllColors(buf, 0xABCDEF, Rect(0, 0, w, h), 0, maxResults = 2, stats = sLimit)
                check(limited.size == 2 && limited[0].x == 0 && limited[0].y == 0 && limited[1].x == 2 && limited[1].y == 0) {
                    "限制结果错误: $limited"
                }
                check(sLimit.hitCount == 2 && sLimit.scannedPixels == 3L) { "提前结束 stats 错误: $sLimit" }

                val defaultLimited = ColorMatcher.findAllColors(buf, 0xABCDEF, Rect(0, 0, w, h), 0)
                check(defaultLimited.size == 4) { "默认上限下结果数错误: ${defaultLimited.size}" }

                val sNone = ColorSearchStats()
                val empty = ColorMatcher.findAllColors(buf, 0x123456, Rect(0, 0, w, h), 0, stats = sNone)
                check(empty.isEmpty() && sNone.hitCount == 0 && sNone.scannedPixels == 20L) { "无命中错误: $empty $sNone" }

                val euclid = ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, 0.0)
                val one = ColorMatcher.findAllColors(buf, 0xABCDEF, Rect(0, 0, w, h), euclid, maxResults = 1)
                check(one.size == 1 && one[0].x == 0 && one[0].y == 0) { "config 重载多结果错误: $one" }

                val sNeg = ColorSearchStats()
                val eNeg = runCatching {
                    ColorMatcher.findAllColors(buf, 0xABCDEF, Rect(0, 0, w, h), 0, maxResults = -1, stats = sNeg)
                }.exceptionOrNull()
                check(eNeg is IllegalArgumentException && eNeg.message?.contains("maxResults 不能为负") == true) {
                    "负数 maxResults 异常错误: $eNeg"
                }
                check(sNeg.parameterError == eNeg.message && sNeg.scannedPixels == 0L && sNeg.searchedRegion == null) {
                    "负数 maxResults stats 错误: $sNeg"
                }
                "5x4 图 4 个命中点：maxResults=0 返回行优先 [(0,0),(2,0),(4,1),(1,3)]（hitCount=4, scanned=20）；maxResults=2 返回前 2 个且 scanned=3（提前停止）；默认上限 1000 返回 4 个；无命中返回空列表（hitCount=0, scanned=20）；config 重载 maxResults=1 返回 (0,0)；maxResults=-1 抛 IllegalArgumentException 且 stats.parameterError 记录"
            } finally {
                buf.release()
            }
        }

        // 9. PixelBufferCache 复用：同帧重复 acquire + findColor 不新增全量拷贝
        runCheck(selfTests, "pixel_buffer_cache_reuse") {
            val bmp = makePatternBitmap(32, 32, 0xFF102030.toInt(), 10, 10, 0xFFAA00BB.toInt())
            val cache = PixelBufferCache()
            try {
                val buffer = cache.acquire(1L, bmp)
                var first = cache.snapshot()
                check(first.copyCount == 1L && first.reuseCount == 0L && first.releaseCount == 0L) { "首次 acquire 错误: $first" }
                repeat(4) { i ->
                    val again = cache.acquire(1L, bmp)
                    check(again === buffer) { "第 $i 次 acquire 未复用同一 buffer" }
                    val hit = ColorMatcher.findColor(again, 0xAA00BB, Rect(0, 0, 32, 32), 0)
                    check(hit != null && hit.x == 10 && hit.y == 10) { "第 $i 次找色错误: $hit" }
                }
                val after = cache.snapshot()
                check(after.copyCount == 1L && after.reuseCount == 4L && after.releaseCount == 0L) {
                    "复用计数错误: $after"
                }
                cache.invalidate()
                val released = cache.snapshot()
                check(buffer.isReleased && !released.hasBuffer && released.releaseCount == 1L) { "释放状态错误: $released" }
                val e = runCatching { ColorMatcher.findColor(buffer, 0xAA00BB, Rect(0, 0, 32, 32), 0) }.exceptionOrNull()
                check(e is IllegalStateException) { "已释放 buffer 应抛 IllegalStateException: $e" }
                "32x32 Bitmap：PixelBufferCache.acquire 一次全量拷贝（copyCount=1）；同 generation 重复 acquire+findColor 4 次均复用同一实例（reuseCount=4, copyCount 仍为 1），每次命中 (10,10)；invalidate 后 buffer 释放（releaseCount=1），已释放 buffer 找色抛 IllegalStateException"
            } finally {
                cache.invalidate()
                bmp.recycle()
            }
        }

        // 10. 参数校验失败可观测（threshold 范围/NaN/Infinity、已释放 buffer、matches 校验）
        runCheck(selfTests, "validation_errors_observable") {
            val buf = PixelBuffer.wrap(2, 2, IntArray(4) { 0xFF010203.toInt() })
            try {
                val cases = listOf(
                    "channel_neg" to ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, -1.0),
                    "channel_high" to ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 256.0),
                    "euclid_neg" to ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, -0.1),
                    "euclid_high" to ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, ColorMatcher.MAX_EUCLIDEAN_DISTANCE + 0.1),
                    "sim_neg" to ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, -1.0),
                    "sim_high" to ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, 100.1),
                    "nan" to ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, Double.NaN),
                    "inf" to ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, Double.POSITIVE_INFINITY),
                )
                for ((name, cfg) in cases) {
                    val stats = ColorSearchStats()
                    val e = runCatching { ColorMatcher.findColor(buf, 0x010203, Rect(0, 0, 2, 2), cfg, stats) }.exceptionOrNull()
                    check(e is IllegalArgumentException) { "$name 应抛 IllegalArgumentException: $e" }
                    check(e!!.message?.contains("threshold") == true) { "$name 消息缺少 threshold: ${e.message}" }
                    check(stats.parameterError == e.message) { "$name stats.parameterError 不一致: $stats" }
                    check(stats.scannedPixels == 0L && stats.hitCount == 0 && stats.searchedRegion == null && stats.elapsedNanos >= 0L) {
                        "$name stats 错误: $stats"
                    }
                }
                val statsInt = ColorSearchStats()
                val eInt = runCatching { ColorMatcher.findColor(buf, 0x010203, Rect(0, 0, 2, 2), 256, statsInt) }.exceptionOrNull()
                check(eInt is IllegalArgumentException && statsInt.parameterError == eInt.message) { "Int threshold=256 错误: $eInt $statsInt" }

                val eMatches = runCatching {
                    ColorMatcher.matches(0xFF010203.toInt(), 0x010203, ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, 101.0))
                }.exceptionOrNull()
                check(eMatches is IllegalArgumentException && eMatches.message?.contains("threshold") == true) { "matches 校验错误: $eMatches" }

                val released = PixelBuffer.fromPixels(2, 2, IntArray(4) { 0xFF010203.toInt() })
                released.release()
                val statsRel = ColorSearchStats()
                val eRel = runCatching { ColorMatcher.findColor(released, 0x010203, Rect(0, 0, 2, 2), 0, statsRel) }.exceptionOrNull()
                check(eRel is IllegalStateException && eRel.message?.contains("已释放") == true) { "已释放 buffer 异常错误: $eRel" }
                check(statsRel.parameterError == eRel.message && statsRel.scannedPixels == 0L && statsRel.searchedRegion == null) {
                    "已释放 buffer stats 错误: $statsRel"
                }
                "8 组非法 threshold（每通道 -1/256、欧氏 -0.1/MAX+0.1、相似度 -1/100.1、NaN、Infinity）+ Int threshold=256 + matches 非法 config 均抛 IllegalArgumentException，消息含 threshold，stats.parameterError 与异常消息一致且 scanned=0/searchedRegion=null；已释放 PixelBuffer 抛 IllegalStateException 且 stats.parameterError 记录原因"
            } finally {
                buf.release()
            }
        }

        // 11. 性能：500x500 无命中全扫描（TC-PERF-01 目标 < 100ms）
        runCheck(selfTests, "performance_500x500") {
            val w = 500
            val h = 500
            val buf = PixelBuffer.wrap(w, h, IntArray(w * h) { 0xFF010203.toInt() })
            try {
                val target = 0xFEFDFC
                val region = Rect(0, 0, w, h)
                // 预热
                repeat(2) {
                    val warm = ColorSearchStats()
                    ColorMatcher.findColor(buf, target, region, 0, warm)
                    check(warm.scannedPixels == 250000L)
                }
                fun measure(label: String, config: ColorMatchConfig, runs: Int): Double {
                    var total = 0L
                    var best = Long.MAX_VALUE
                    repeat(runs) {
                        val s = ColorSearchStats()
                        val hit = ColorMatcher.findColor(buf, target, region, config, s)
                        check(hit == null) { "$label 不应命中" }
                        check(s.scannedPixels == 250000L && s.hitCount == 0) { "$label stats 错误: $s" }
                        total += s.elapsedNanos
                        best = min(best, s.elapsedNanos)
                    }
                    val avgMs = total / runs.toDouble() / 1_000_000.0
                    selfMetrics["${label}AvgMs"] = avgMs
                    selfMetrics["${label}BestMs"] = best / 1_000_000.0
                    selfMetrics["${label}Scanned"] = 250000L
                    check(avgMs < 100.0) { "$label 500x500 平均 ${avgMs}ms 超过 100ms 目标" }
                    return avgMs
                }
                val avgChannel = measure("perf500Channel", ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 10.0), 5)
                val avgEuclid = measure("perf500Euclidean", ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, 30.0), 3)
                val avgSim = measure("perf500Similarity", ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, 90.0), 3)
                "500x500（250,000 像素）无命中全扫描：每通道容差 5 次平均 ${"%.2f".format(Locale.US, avgChannel)}ms（最佳 ${"%.2f".format(Locale.US, selfMetrics["perf500ChannelBestMs"] as Double)}ms）；欧氏距离 3 次平均 ${"%.2f".format(Locale.US, avgEuclid)}ms；相似度 3 次平均 ${"%.2f".format(Locale.US, avgSim)}ms；均 < 100ms 目标，scannedPixels=250000"
            } finally {
                buf.release()
            }
        }

        selfTestsDone = true
        selfTestsPass = selfTests.isNotEmpty() && selfTests.all { it.pass }
        addAction("self tests finished: pass=$selfTestsPass count=${selfTests.size}")
        current?.renderStatus()
    }

    private fun startFrameFlow() {
        flowChecks.clear()
        flowMetrics.clear()
        flowDone = false
        flowPass = false
        flowFrame = null
        flowBlock = null
        flowFirstGen = -1L
        flowFinalRecycled = 0L

        val activity = current
        val loc = IntArray(2)
        activity?.colorBlockView?.getLocationOnScreen(loc)
        val block = JSONObject()
            .put("left", loc[0])
            .put("top", loc[1])
            .put("width", BLOCK_WIDTH_PX)
            .put("height", BLOCK_HEIGHT_PX)
            .put("right", loc[0] + BLOCK_WIDTH_PX)
            .put("bottom", loc[1] + BLOCK_HEIGHT_PX)
            .put("colorRgb", "0x" + Integer.toHexString(TARGET_COLOR_RGB).uppercase(Locale.US))
        flowBlock = block
        flowMetrics["block"] = block

        addAction("frame_flow requested: cache invalidate → frame → PixelBufferCache.acquire → findColor/findAllColors → cleanup")
        pixelCache.invalidate()
        ScreenshotCache.invalidate("t23_flow_start")
        val cacheSnap = ScreenshotCache.snapshot()
        flowBaseRecycled = cacheSnap.recycledCount
        val pcSnap = pixelCache.snapshot()
        flowBaseCopy = pcSnap.copyCount
        flowBaseReuse = pcSnap.reuseCount
        flowBaseRelease = pcSnap.releaseCount
        flowMetrics["recycledBaseline"] = flowBaseRecycled
        flowMetrics["pixelCacheBaseCopy"] = flowBaseCopy
        flowMetrics["pixelCacheBaseReuse"] = flowBaseReuse
        flowMetrics["pixelCacheBaseRelease"] = flowBaseRelease

        val started = SystemClock.elapsedRealtime()
        ScreenshotCache.get(forceRefresh = true, timeoutMs = 3000L) { result ->
            onFrame(result, started)
        }
        current?.renderStatus()
    }

    private fun onFrame(result: ScreenshotCacheResult, startedAt: Long) {
        when (result) {
            is ScreenshotCacheResult.Failure -> {
                runCheck(flowChecks, "frame_cache_success") {
                    throw AssertionError("cache get 失败: ${result.error.code} ${result.error.message}")
                }
                finishFlow()
            }

            is ScreenshotCacheResult.Frame -> {
                val frame = result.frame
                val bitmap = frame.bitmap
                val gen = frame.generation
                flowFirstGen = gen
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                flowFrame = JSONObject()
                    .put("source", frame.source.name)
                    .put("generation", gen)
                    .put("width", frame.width)
                    .put("height", frame.height)
                    .put("stale", frame.stale)
                    .put("callbackOnMain", Looper.myLooper() == Looper.getMainLooper())
                    .put("elapsedMs", elapsed)
                    .put("capturedAtElapsedMs", frame.capturedAtElapsedMs)
                runCheck(flowChecks, "frame_cache_success") {
                    check(frame.width > 0 && frame.height > 0) { "尺寸非法" }
                    check(Looper.myLooper() == Looper.getMainLooper()) { "回调不在主线程" }
                    "source=${frame.source} gen=$gen size=${frame.width}x${frame.height} elapsed=${elapsed}ms mainThread=true"
                }

                val block = flowBlock!!
                val blockLeft = block.getInt("left")
                val blockTop = block.getInt("top")
                val blockRight = block.getInt("right")
                val blockBottom = block.getInt("bottom")
                val blockW = block.getInt("width")
                val blockH = block.getInt("height")

                runCheck(flowChecks, "target_block_visible") {
                    check(blockLeft >= 0 && blockTop >= 0 && blockRight <= frame.width && blockBottom <= frame.height) {
                        "色块不在截图范围内: block=$block frame=${frame.width}x${frame.height}"
                    }
                    check(blockW == BLOCK_WIDTH_PX && blockH == BLOCK_HEIGHT_PX) { "色块尺寸错误: ${blockW}x$blockH" }
                    "色块屏幕坐标 ($blockLeft,$blockTop)-($blockRight,$blockBottom) ${blockW}x$blockH，位于 ${frame.width}x${frame.height} 截图内"
                }

                val t0 = System.nanoTime()
                val buffer = pixelCache.acquire(gen, bitmap)
                val copyMs = (System.nanoTime() - t0) / 1_000_000L
                val snapAfterAcquire = pixelCache.snapshot()
                runCheck(flowChecks, "pixelbuffer_acquire_single_copy") {
                    check(buffer.width == frame.width && buffer.height == frame.height && buffer.stride == frame.width) {
                        "buffer 尺寸/步长错误: $buffer"
                    }
                    check(buffer.isOwned && !buffer.isReleased) { "buffer 所有权错误: $buffer" }
                    check(
                        snapAfterAcquire.copyCount == flowBaseCopy + 1 &&
                            snapAfterAcquire.reuseCount == flowBaseReuse &&
                            snapAfterAcquire.releaseCount == flowBaseRelease,
                    ) { "首次 acquire 计数错误: $snapAfterAcquire" }
                    flowMetrics["copyMs"] = copyMs
                    "gen=$gen ${buffer.width}x${buffer.height} stride=${buffer.stride} 全量拷贝一次耗时=${copyMs}ms（copyCount=${snapAfterAcquire.copyCount}）"
                }

                runCheck(flowChecks, "block_pixel_matches_target") {
                    val cx = blockLeft + blockW / 2
                    val cy = blockTop + blockH / 2
                    val argb = buffer.argbAt(cx, cy)
                    check(argb == TARGET_COLOR_ARGB) {
                        "色块中心 ($cx,$cy) ${hex(argb)} != ${hex(TARGET_COLOR_ARGB)}"
                    }
                    "色块中心 ($cx,$cy) argb=${hex(argb)} 与目标色 ${hex(TARGET_COLOR_ARGB)} 完全一致"
                }

                val pad = 80
                val region = Rect(
                    max(0, blockLeft - pad),
                    max(0, blockTop - pad),
                    min(frame.width, blockRight + pad),
                    min(frame.height, blockBottom + pad),
                )
                val stats = ColorSearchStats()
                val tFind0 = System.nanoTime()
                val hit = ColorMatcher.findColor(buffer, TARGET_COLOR_RGB, region, 0, stats)
                val find0Ms = (System.nanoTime() - tFind0) / 1_000_000L
                runCheck(flowChecks, "find_color_first_hit_exact") {
                    check(hit != null && hit.x == blockLeft && hit.y == blockTop) {
                        "首命中应为色块左上角 ($blockLeft,$blockTop)，实际 $hit"
                    }
                    check(hit!!.score == 1f) { "精确命中 score 应为 1.0: ${hit.score}" }
                    val expectedScanned = expectedScanned(region, blockLeft, blockTop)
                    check(stats.searchedRegion == region) { "searchedRegion 错误: ${stats.searchedRegion}" }
                    check(stats.scannedPixels == expectedScanned) {
                        "scannedPixels 错误: ${stats.scannedPixels} vs $expectedScanned"
                    }
                    check(stats.hitCount == 1 && stats.parameterError == null && stats.elapsedNanos > 0L) { "stats 错误: $stats" }
                    flowMetrics["findRegion"] = "(${region.left},${region.top},${region.right},${region.bottom})"
                    flowMetrics["firstHitX"] = hit.x
                    flowMetrics["firstHitY"] = hit.y
                    flowMetrics["firstHitScore"] = hit.score
                    flowMetrics["firstScanned"] = stats.scannedPixels
                    flowMetrics["firstElapsedMs"] = stats.elapsedMs
                    flowMetrics["firstWallMs"] = find0Ms
                    "region=$region（绝对坐标）命中色块左上角 (${hit.x},${hit.y}) score=${hit.score}；searchedRegion=$region，scannedPixels=${stats.scannedPixels}（首命中提前结束），elapsed=${"%.3f".format(Locale.US, stats.elapsedMs)}ms"
                }

                runCheck(flowChecks, "region_outside_block_not_found") {
                    val outside = Rect(0, 0, frame.width, max(1, blockTop - 20))
                    val s = ColorSearchStats()
                    val none = ColorMatcher.findColor(buffer, TARGET_COLOR_RGB, outside, 0, s)
                    check(none == null) { "色块外 region 不应命中: $none" }
                    check(s.searchedRegion == outside) { "searchedRegion 错误: ${s.searchedRegion}" }
                    check(s.scannedPixels == outside.width().toLong() * outside.height()) {
                        "scannedPixels 错误: ${s.scannedPixels}"
                    }
                    check(s.hitCount == 0 && s.parameterError == null) { "stats 错误: $s" }
                    flowMetrics["outsideRegion"] = "(${outside.left},${outside.top},${outside.right},${outside.bottom})"
                    flowMetrics["outsideScanned"] = s.scannedPixels
                    flowMetrics["outsideElapsedMs"] = s.elapsedMs
                    "目标色存在于截图下方色块，但 region=$outside 位于色块上方：返回 null，scannedPixels=${s.scannedPixels}（=区域面积），hitCount=0"
                }

                val blockRect = Rect(blockLeft, blockTop, blockRight, blockBottom)
                val sAll = ColorSearchStats()
                val tAll0 = System.nanoTime()
                val all = ColorMatcher.findAllColors(buffer, TARGET_COLOR_RGB, blockRect, 0, maxResults = 0, stats = sAll)
                val allMs = (System.nanoTime() - tAll0) / 1_000_000L
                runCheck(flowChecks, "find_all_colors_in_block") {
                    check(all.size == blockW * blockH) { "全色块命中数错误: ${all.size} vs ${blockW * blockH}" }
                    check(all.first().x == blockLeft && all.first().y == blockTop) { "首结果错误: ${all.first()}" }
                    check(all.last().x == blockRight - 1 && all.last().y == blockBottom - 1) { "末结果错误: ${all.last()}" }
                    check(sAll.hitCount == all.size && sAll.scannedPixels == (blockW * blockH).toLong()) { "stats 错误: $sAll" }
                    var inside = true
                    var sampledOk = true
                    for ((i, p) in all.withIndex()) {
                        if (p.x < blockLeft || p.x >= blockRight || p.y < blockTop || p.y >= blockBottom || p.score != 1f) {
                            inside = false
                            break
                        }
                        if (i % 97 == 0 && buffer.rgbAt(p.x, p.y) != TARGET_COLOR_RGB) {
                            sampledOk = false
                            break
                        }
                    }
                    check(inside) { "存在色块外或分数异常的结果" }
                    check(sampledOk) { "抽样结果像素与目标色不一致" }
                    flowMetrics["blockAllCount"] = all.size
                    flowMetrics["blockAllScanned"] = sAll.scannedPixels
                    flowMetrics["blockAllElapsedMs"] = sAll.elapsedMs
                    flowMetrics["blockAllWallMs"] = allMs
                    "色块矩形 $blockRect 内 findAllColors(maxResults=0) 返回全部 ${all.size} 个像素（= ${blockW}x$blockH），行优先首 (${blockLeft},$blockTop)、末 (${blockRight - 1},${blockBottom - 1})，全部在色块内且 score=1.0，抽样像素与目标色一致，elapsed=${"%.3f".format(Locale.US, sAll.elapsedMs)}ms"
                }

                runCheck(flowChecks, "find_all_colors_limit") {
                    val s = ColorSearchStats()
                    val limited = ColorMatcher.findAllColors(buffer, TARGET_COLOR_RGB, blockRect, 0, maxResults = 10, stats = s)
                    check(limited.size == 10) { "限制结果数错误: ${limited.size}" }
                    check(limited.first().x == blockLeft && limited.first().y == blockTop) { "首结果错误: ${limited.first()}" }
                    check(limited.last().x == blockLeft + 9 && limited.last().y == blockTop) { "末结果错误: ${limited.last()}" }
                    check(s.hitCount == 10 && s.scannedPixels == 10L) { "提前停止 stats 错误: $s" }
                    flowMetrics["limitCount"] = limited.size
                    flowMetrics["limitScanned"] = s.scannedPixels
                    "findAllColors(maxResults=10) 返回色块首行前 10 个像素 (${blockLeft},$blockTop)…(${blockLeft + 9},$blockTop)，hitCount=10，scannedPixels=${s.scannedPixels}（达到上限提前停止）"
                }

                runCheck(flowChecks, "region_clipped_stride_correct") {
                    val input = Rect(blockLeft - 10, blockTop - 10, frame.width + 500, frame.height + 500)
                    val expected = Rect(blockLeft - 10, blockTop - 10, frame.width, frame.height)
                    val s = ColorSearchStats()
                    val clippedHit = ColorMatcher.findColor(buffer, TARGET_COLOR_RGB, input, 0, s)
                    check(clippedHit != null && clippedHit.x == blockLeft && clippedHit.y == blockTop) {
                        "裁剪后命中错误: $clippedHit"
                    }
                    check(s.searchedRegion == expected) { "searchedRegion 错误: ${s.searchedRegion} vs $expected" }
                    val expectedScanned = expectedScanned(expected, blockLeft, blockTop)
                    check(s.scannedPixels == expectedScanned) { "scannedPixels 错误: ${s.scannedPixels} vs $expectedScanned" }
                    check(s.hitCount == 1) { "hitCount 错误: ${s.hitCount}" }
                    flowMetrics["clipInputRegion"] = "(${input.left},${input.top},${input.right},${input.bottom})"
                    flowMetrics["clipSearchedRegion"] = "(${expected.left},${expected.top},${expected.right},${expected.bottom})"
                    flowMetrics["clipScanned"] = s.scannedPixels
                    "越界 region $input 裁剪为 $expected 后命中 ($blockLeft,$blockTop)，scannedPixels=${s.scannedPixels}（按 stride=${buffer.stride} 行优先，未读取 padding/越界）"
                }

                runCheck(flowChecks, "repeated_find_color_no_recopy") {
                    val before = pixelCache.snapshot()
                    var reuseNsTotal = 0L
                    repeat(5) {
                        val t = System.nanoTime()
                        val b = pixelCache.acquire(gen, bitmap)
                        reuseNsTotal += System.nanoTime() - t
                        check(b === buffer) { "同 generation acquire 应返回同一 buffer" }
                        val hit2 = ColorMatcher.findColor(b, TARGET_COLOR_RGB, blockRect, 0)
                        check(hit2 != null && hit2.x == blockLeft && hit2.y == blockTop) { "重复找色结果错误: $hit2" }
                    }
                    val after = pixelCache.snapshot()
                    check(after.copyCount == before.copyCount) { "重复找色不应新增全量拷贝: $before -> $after" }
                    check(after.reuseCount == before.reuseCount + 5) { "reuseCount 错误: $before -> $after" }
                    check(after.releaseCount == before.releaseCount) { "releaseCount 错误: $before -> $after" }
                    flowMetrics["repeatAcquireCount"] = 5
                    flowMetrics["repeatCopyDelta"] = after.copyCount - before.copyCount
                    flowMetrics["repeatReuseDelta"] = after.reuseCount - before.reuseCount
                    flowMetrics["repeatReuseAvgNs"] = reuseNsTotal / 5.0
                    "同一缓存帧再次 acquire+findColor 5 次：每次返回同一 PixelBuffer 并命中 ($blockLeft,$blockTop)，copyCount 不变（${after.copyCount}），reuseCount +5（${after.reuseCount}），平均复用耗时 ${"%.1f".format(Locale.US, reuseNsTotal / 5.0)}ns，未重复全量拷贝"
                }

                runCheck(flowChecks, "performance_real_frame_region") {
                    val perfRegion = Rect(max(0, frame.width - 500), max(0, frame.height - 500), frame.width, frame.height)
                    repeat(2) {
                        val warm = ColorSearchStats()
                        val none = ColorMatcher.findColor(buffer, TARGET_COLOR_RGB, perfRegion, 0, warm)
                        check(none == null && warm.scannedPixels == 250000L) { "真实帧 500x500 区域不应命中: $none $warm" }
                    }
                    var total = 0L
                    var best = Long.MAX_VALUE
                    repeat(5) {
                        val s = ColorSearchStats()
                        val none = ColorMatcher.findColor(buffer, TARGET_COLOR_RGB, perfRegion, 0, s)
                        check(none == null && s.scannedPixels == 250000L && s.hitCount == 0) { "性能扫描 stats 错误: $s" }
                        total += s.elapsedNanos
                        best = min(best, s.elapsedNanos)
                    }
                    val avgMs = total / 5.0 / 1_000_000.0
                    val bestMs = best / 1_000_000.0
                    check(avgMs < 100.0) { "真实帧 500x500 找色平均 ${avgMs}ms 超过 100ms 目标" }
                    flowMetrics["realPerfRegion"] = "(${perfRegion.left},${perfRegion.top},${perfRegion.right},${perfRegion.bottom})"
                    flowMetrics["realPerfAvgMs"] = avgMs
                    flowMetrics["realPerfBestMs"] = bestMs
                    flowMetrics["realPerfScanned"] = 250000L
                    "真实 1264x2800 截图右下角 region=$perfRegion（500x500=250,000 像素，不含色块）5 次扫描平均 ${"%.2f".format(Locale.US, avgMs)}ms（最佳 ${"%.2f".format(Locale.US, bestMs)}ms）< 100ms，scannedPixels=250000"
                }

                mainHandler.postDelayed({ cleanupAfterCallback(buffer, bitmap, gen) }, 80L)
                current?.renderStatus()
            }
        }
    }

    private fun cleanupAfterCallback(buffer: PixelBuffer, frameBitmap: Bitmap, gen: Long) {
        val pixelBefore = pixelCache.snapshot()
        ScreenshotCache.invalidate("t23_flow_end")
        pixelCache.invalidate()
        val cacheSnap = ScreenshotCache.snapshot()
        val pixelSnap = pixelCache.snapshot()
        runCheck(flowChecks, "cleanup_releases_buffer_and_frame") {
            check(frameBitmap.isRecycled) { "T21 缓存失效后旧帧 Bitmap 未回收" }
            check(!cacheSnap.hasFrame && cacheSnap.frameCount == 0) { "T21 缓存未清空: $cacheSnap" }
            check(cacheSnap.recycledCount >= flowBaseRecycled + 1) {
                "recycledCount 增量不足: baseline=$flowBaseRecycled now=${cacheSnap.recycledCount}"
            }
            check(buffer.isReleased) { "PixelBufferCache.invalidate 后 buffer 未释放" }
            check(!pixelSnap.hasBuffer && pixelSnap.generation == null) { "PixelBufferCache 未清空: $pixelSnap" }
            check(pixelSnap.copyCount == flowBaseCopy + 1) { "copyCount 应仅 +1: $pixelSnap" }
            check(pixelSnap.reuseCount == flowBaseReuse + 5) { "reuseCount 应 +5: $pixelSnap" }
            check(pixelSnap.releaseCount == flowBaseRelease + 1) { "releaseCount 应 +1: $pixelSnap" }
            check(pixelSnap.releaseCount == pixelBefore.releaseCount + 1) { "releaseCount 错误: $pixelBefore -> $pixelSnap" }
            val e = runCatching { buffer.argbAt(0, 0) }.exceptionOrNull()
            check(e is IllegalStateException) { "已释放 buffer 访问应抛 IllegalStateException: $e" }
            flowFinalRecycled = cacheSnap.recycledCount
            flowMetrics["finalRecycledCount"] = flowFinalRecycled
            flowMetrics["finalPixelCacheCopy"] = pixelSnap.copyCount
            flowMetrics["finalPixelCacheReuse"] = pixelSnap.reuseCount
            flowMetrics["finalPixelCacheRelease"] = pixelSnap.releaseCount
            flowMetrics["frameBitmapRecycled"] = true
            flowMetrics["bufferReleased"] = true
            "收尾 invalidate：旧帧 Bitmap 已回收（recycledCount $flowBaseRecycled→${cacheSnap.recycledCount}），T21 缓存清空；PixelBuffer 释放（releaseCount=${pixelSnap.releaseCount}），访问抛 IllegalStateException；pixelCache copy=${pixelSnap.copyCount}（每帧仅 1 次）/ reuse=${pixelSnap.reuseCount} / release=${pixelSnap.releaseCount}，无泄漏"
        }
        finishFlow()
    }

    private fun finishFlow() {
        flowMetrics["firstGeneration"] = flowFirstGen
        flowDone = true
        flowPass = flowChecks.isNotEmpty() && flowChecks.all { it.pass }
        addAction("frame_flow finished: pass=$flowPass checks=${flowChecks.size} gen=$flowFirstGen")
        current?.renderStatus()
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
        val pc = pixelCache.snapshot()
        val lines = mutableListOf<String>()
        lines += "connected=${s.connected} status=${s.status} connectionCount=${s.connectionCount}"
        lines += "selfTests: done=$selfTestsDone pass=$selfTestsPass count=${selfTests.size}"
        lines += "flow: done=$flowDone pass=$flowPass checks=${flowChecks.size}"
        lines += "pixelCache: generation=${pc.generation ?: "none"} hasBuffer=${pc.hasBuffer} " +
            "size=${pc.width}x${pc.height} copy=${pc.copyCount} reuse=${pc.reuseCount} release=${pc.releaseCount}"
        val c = s.screenshotCache
        lines += "screenshotCache: generation=${c.generation} hasFrame=${c.hasFrame} frames=${c.frameCount} " +
            "recycled=${c.recycledCount} invalidate=${c.invalidateCount}"
        return lines.joinToString("\n")
    }

    private fun writeSnapshot(s: AccessibilityServiceSnapshot) {
        fun checksJson(list: Collection<CheckRecord>): JSONArray = JSONArray(list.map {
            JSONObject()
                .put("name", it.name)
                .put("pass", it.pass)
                .put("detail", it.detail)
        })
        val pc = pixelCache.snapshot()
        val c = s.screenshotCache
        val json = JSONObject()
            .put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
            .put("selfTestsDone", selfTestsDone)
            .put("selfTestsPass", selfTestsPass)
            .put("selfTests", checksJson(selfTests.toList()))
            .put("selfMetrics", JSONObject(selfMetrics))
            .put("flowDone", flowDone)
            .put("flowPass", flowPass)
            .put("flowChecks", checksJson(flowChecks.toList()))
            .put("flowMetrics", JSONObject(flowMetrics))
            .put("flowFrame", flowFrame ?: JSONObject.NULL)
            .put("flowBlock", flowBlock ?: JSONObject.NULL)
            .put("pixelCache", JSONObject()
                .put("generation", pc.generation ?: JSONObject.NULL)
                .put("hasBuffer", pc.hasBuffer)
                .put("width", pc.width)
                .put("height", pc.height)
                .put("copyCount", pc.copyCount)
                .put("reuseCount", pc.reuseCount)
                .put("releaseCount", pc.releaseCount))
            .put("screenshotCache", JSONObject()
                .put("generation", c.generation)
                .put("hasFrame", c.hasFrame)
                .put("frameCount", c.frameCount)
                .put("recycledCount", c.recycledCount)
                .put("invalidateCount", c.invalidateCount)
                .put("hitCount", c.hitCount)
                .put("missCount", c.missCount))
            .put("service", JSONObject()
                .put("connected", s.connected)
                .put("status", s.status.name)
                .put("connectionCount", s.connectionCount))
            .put("actions", JSONArray(actions.toList()))
            .put("recentLogs", JSONArray(AccessibilityLog.recentEntries().map {
                JSONObject()
                    .put("atElapsedMs", it.atElapsedMs)
                    .put("level", it.level)
                    .put("message", it.message)
            }))
        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "t23-demo-state.json")
        val tmp = File(dir, "t23-demo-state.json.tmp")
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
