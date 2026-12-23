package com.scriptlite.spike.t25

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
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.AccessibilityServiceSnapshot
import com.scriptlite.a11y.ScriptAccessibilityService
import com.scriptlite.a11y.ScreenshotCache
import com.scriptlite.a11y.ScreenshotCacheResult
import com.scriptlite.image.ColorMatcher
import com.scriptlite.image.ColorSearchStats
import com.scriptlite.image.ImageMatcher
import com.scriptlite.image.ImageSearchStats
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
 * T25 真机验收 demo：验证 ImageMatcher.findImage 产品接入（PixelBuffer + 缓存帧 + region 必填 +
 * 默认 NCC@0.90）、统一 ImageMatch 返回（源图绝对坐标/score/模板尺寸）、失败路径、ImageSearchStats
 * 可观测、多模板、stride/padding、与 T23 ColorMatcher 坐标语义一致、性能，以及真实截图帧 →
 * PixelBufferCache → findImage 不重复全量拷贝的链路。
 *
 * 启动时自动执行图像自检（不依赖无障碍）；intent extra `t25_action` 触发动作（launchMode=singleTask）：
 * run_self_tests / frame_flow / refresh / clear_actions / scroll_top / scroll_bottom。
 */
class T25Activity : Activity() {
    companion object {
        private const val TAG = "T25Demo"
        const val ACTION_EXTRA = "t25_action"

        private const val MAX_ACTIONS = 200
        private const val MAX_CHECKS = 180

        /** 真实帧目标 A：120x90 图案，左上角 (0,0) 为唯一色 #7A1FA2（用于与 findColor 坐标语义比对）。 */
        const val TARGET_A_WIDTH = 120
        const val TARGET_A_HEIGHT = 90
        const val UNIQUE_A_RGB: Int = 0x7A1FA2
        val UNIQUE_A_ARGB: Int = 0xFF7A1FA2.toInt()

        /** 真实帧目标 B：96x72 图案，左上角 (0,0) 为唯一色 #1FA27A。 */
        const val TARGET_B_WIDTH = 96
        const val TARGET_B_HEIGHT = 72
        const val UNIQUE_B_RGB: Int = 0x1FA27A
        val UNIQUE_B_ARGB: Int = 0xFF1FA27A.toInt()

        private const val TARGET_C_WIDTH = 40
        private const val TARGET_C_HEIGHT = 30

        /** 真实帧搜索 region 在目标四周的像素外扩（小于 A/B 间距，交叉查找不会包含另一目标）。 */
        private const val REGION_PAD_PX = 24

        private val DEFAULT_AVOID_RGB = intArrayOf(UNIQUE_A_RGB, UNIQUE_B_RGB)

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
        private var flowTargets: JSONObject? = null
        private var flowFirstGen = -1L
        private var flowBaseCopy = 0L
        private var flowBaseReuse = 0L
        private var flowBaseRelease = 0L
        private var flowBaseRecycled = 0L
        private var flowFinalRecycled = 0L

        // 像素缓存适配器：不持有 Bitmap，只持有自有的 PixelBuffer。
        private val pixelCache = PixelBufferCache()

        @Volatile
        private var current: T25Activity? = null

        // 目标模板（进程级复用，1:1 显示在 ImageView 中；确定性 seed，重建后像素一致）。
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
                AccessibilityLog.e("T25 check failed: $name: ${record.detail}")
            }
            current?.renderStatus()
        }

        /** 与唯一色任一通道差值不超过 4 即视为接近（避免 findColor 唯一性被平滑纹理中的近似色破坏）。 */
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
         * 生成确定性、类 UI 的平滑纹理：低频随机色块（cell≈min(w,h)/8，最小 4px）双线性插值。
         * - 非纯色（NCC 方差非 0，阈值 0.90 可命中）；
         * - 保留低频结构，使金字塔粗层在 region 任意相位偏移下仍可稳定召回（避免纯高频噪声在粗层失配）；
         * - 通道范围 [minChannel,maxChannel]，避开唯一色附近 ±4 的像素（保证 findColor 唯一性）。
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

        private fun addBrightness(argb: Int, delta: Int): Int {
            val a = (argb ushr 24) and 0xFF
            val r = ((argb shr 16) and 0xFF) + delta
            val g = ((argb shr 8) and 0xFF) + delta
            val b = (argb and 0xFF) + delta
            return (a shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
        }

        private fun rectArea(r: Rect): Long = r.width().toLong() * r.height()
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var scrollView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var actionView: TextView
    private lateinit var targetAView: ImageView
    private lateinit var targetBView: ImageView

    private var preparedA: PreparedTemplate? = null
    private var preparedB: PreparedTemplate? = null
    private var preparedC: PreparedTemplate? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 251))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "T25 findImage() 模板匹配产品接入验收"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(24, 32, 48))
        })
        root.addView(TextView(this).apply {
            text = "目标 A 120x90（左上角唯一色 #7A1FA2） / 目标 B 96x72（左上角唯一色 #1FA27A）：1:1 显示，作为真实截图帧 findImage 模板"
            textSize = 11f
            setTextColor(Color.rgb(80, 90, 110))
            setPadding(0, dp(4), 0, dp(6))
        })

        // 真实截图目标 A/B：按像素 1:1 显示，供真实帧 findImage 命中与 T23 findColor 坐标语义比对。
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

        root.addView(button("刷新状态") { renderStatus() })
        root.addView(button("重跑图像自检（不依赖无障碍）") { runSelfTests() })
        root.addView(button("缓存帧找图流程（需要无障碍服务）") { startFrameFlow() })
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
            flowFrame = null
            flowTargets = null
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

    /** 处理 adb 验收脚本传入的 `t25_action`；返回 true 表示已识别。 */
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
                flowFrame = null
                flowTargets = null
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

        // 1. 默认 NCC@0.90 命中 + 源图绝对坐标 + ImageMatch/ImageSearchStats 字段
        runCheck(selfTests, "default_hit_and_absolute_coords") {
            val w = 96
            val h = 72
            val tw = 20
            val th = 16
            val tplPixels = makePatternPixels(tw, th, 101L)
            val bg = makePatternPixels(w, h, 102L)
            embedPixels(bg, w, w, tplPixels, tw, th, 34, 22)
            val buf = PixelBuffer.wrap(w, h, bg)
            val tplBuf = PixelBuffer.wrap(tw, th, tplPixels)
            val tplBitmap = tplBuf.toBitmap()
            val prepared = ImageMatcher.prepare(tplBuf)
            // prepared 拷贝为灰度金字塔，不持有模板 PixelBuffer：释放模板 buffer 后仍可匹配。
            tplBuf.release()
            try {
                check(ImageMatcher.DEFAULT_ALGORITHM == TemplateAlgorithm.NCC) { "默认算法应为 NCC: ${ImageMatcher.DEFAULT_ALGORITHM}" }
                check(ImageMatcher.DEFAULT_THRESHOLD == 0.90f) { "默认阈值应为 0.90: ${ImageMatcher.DEFAULT_THRESHOLD}" }
                val defaultConfig = TemplateMatchConfig()
                check(defaultConfig.algorithm == TemplateAlgorithm.NCC && defaultConfig.threshold == 0.90f) {
                    "默认 config 错误: $defaultConfig"
                }

                val stats = ImageSearchStats()
                val hit = ImageMatcher.findImage(prepared, buf, Rect(0, 0, w, h), defaultConfig, stats)
                check(hit != null) { "默认 NCC@0.90 应命中，实际 null；stats=$stats" }
                check(hit!!.x == 34 && hit.y == 22) { "命中坐标应为源图绝对坐标 (34,22): $hit" }
                check(hit.width == tw && hit.height == th) { "模板尺寸错误: $hit" }
                check(hit.score >= 0.99f) { "完全相同纹理 score 应接近 1.0: ${hit.score}" }
                check(stats.searchedRegion == Rect(0, 0, w, h) && stats.searchedPixels == rectArea(Rect(0, 0, w, h))) {
                    "搜索区域统计错误: $stats"
                }
                check(stats.templateWidth == tw && stats.templateHeight == th) { "stats 模板尺寸错误: $stats" }
                check(stats.hitCount == 1 && stats.bestScore == hit.score) { "命中统计错误: $stats" }
                check(stats.algorithm == TemplateAlgorithm.NCC && stats.threshold == 0.90f) { "算法/阈值统计错误: $stats" }
                check(stats.parameterError == null && stats.elapsedNanos > 0L) { "stats 错误: $stats" }

                // region 偏移：返回源图绝对坐标，searchedRegion/searchedPixels 为裁剪后区域
                val region = Rect(20, 10, 80, 60)
                val stats2 = ImageSearchStats()
                val hit2 = ImageMatcher.findImage(prepared, buf, region, TemplateMatchConfig(), stats2)
                check(hit2 != null && hit2.x == 34 && hit2.y == 22 && hit2.width == tw && hit2.height == th) {
                    "region 偏移后绝对坐标错误: $hit2"
                }
                check(stats2.searchedRegion == region && stats2.searchedPixels == rectArea(region)) { "region stats 错误: $stats2" }
                check(stats2.hitCount == 1 && stats2.bestScore == hit2!!.score && stats2.parameterError == null) { "region stats 错误: $stats2" }

                // 便捷 Bitmap 重载（每次重新 prepare，用于一次性调用）
                val stats3 = ImageSearchStats()
                val hit3 = ImageMatcher.findImage(buf, tplBitmap, Rect(0, 0, w, h), TemplateMatchConfig(), stats3)
                check(hit3 != null && hit3.x == 34 && hit3.y == 22 && hit3.width == tw && hit3.height == th) {
                    "Bitmap 便捷重载错误: $hit3"
                }
                check(stats3.hitCount == 1 && stats3.parameterError == null) { "Bitmap 便捷重载 stats 错误: $stats3" }

                selfMetrics["defaultHitX"] = hit.x
                selfMetrics["defaultHitY"] = hit.y
                selfMetrics["defaultHitScore"] = hit.score
                selfMetrics["defaultElapsedMs"] = stats.elapsedMs
                "96x72 源图嵌入 20x16 模板于 (34,22)：默认 NCC+0.90 命中 (${hit.x},${hit.y}) score=${"%.4f".format(Locale.US, hit.score)} width=${hit.width} height=${hit.height}；stats searchedRegion=${stats.searchedRegion} searchedPixels=${stats.searchedPixels} hitCount=${stats.hitCount} elapsed=${"%.3f".format(Locale.US, stats.elapsedMs)}ms；region(20,10,80,60) 返回源图绝对坐标 (${hit2!!.x},${hit2.y})；prepare 后释放模板 PixelBuffer 仍可匹配；Bitmap 便捷重载命中 (${hit3!!.x},${hit3.y})"
            } finally {
                buf.release()
                tplBitmap.recycle()
            }
        }

        // 2. 未命中返回 null、模板大于 region 返回 null、平坦模板返回 null
        runCheck(selfTests, "not_found_and_template_larger") {
            val w = 96
            val h = 72
            val tw = 20
            val th = 16
            val tpl = makePatternPixels(tw, th, 201L)
            val bg = makePatternPixels(w, h, 202L)
            embedPixels(bg, w, w, tpl, tw, th, 34, 22)
            val buf = PixelBuffer.wrap(w, h, bg)
            val tplBuf = PixelBuffer.wrap(tw, th, tpl)
            val prepared = ImageMatcher.prepare(tplBuf)
            try {
                // 目标在 (34,22)，搜索 region(0,0,30,72) 不包含目标
                val regionNone = Rect(0, 0, 30, 72)
                val sNone = ImageSearchStats()
                val none = ImageMatcher.findImage(prepared, buf, regionNone, TemplateMatchConfig(), sNone)
                check(none == null) { "区域外不应命中: $none" }
                check(sNone.hitCount == 0 && sNone.bestScore == null && sNone.parameterError == null) { "未命中 stats 错误: $sNone" }
                check(sNone.searchedRegion == regionNone && sNone.searchedPixels == rectArea(regionNone)) { "未命中区域 stats 错误: $sNone" }

                // 模板大于 region：返回 null，stats 记录实际搜索区域
                val tiny = Rect(0, 0, 10, 10)
                val sTiny = ImageSearchStats()
                val noneTiny = ImageMatcher.findImage(prepared, buf, tiny, TemplateMatchConfig(), sTiny)
                check(noneTiny == null) { "模板大于 region 应返回 null: $noneTiny" }
                check(sTiny.hitCount == 0 && sTiny.bestScore == null && sTiny.parameterError == null) { "模板过大 stats 错误: $sTiny" }
                check(sTiny.searchedRegion == tiny && sTiny.searchedPixels == 100L) { "模板过大区域 stats 错误: $sTiny" }

                // 平坦模板（纯色）NCC 方差为 0：返回 null
                val flatPixels = IntArray(16 * 16) { 0xFF808080.toInt() }
                val flatBuf = PixelBuffer.wrap(16, 16, flatPixels)
                val flatPrepared = ImageMatcher.prepare(flatBuf)
                var flatSearched = 0L
                try {
                    val sFlat = ImageSearchStats()
                    val noneFlat = ImageMatcher.findImage(flatPrepared, buf, Rect(0, 0, w, h), TemplateMatchConfig(), sFlat)
                    check(noneFlat == null) { "平坦模板应返回 null: $noneFlat" }
                    check(sFlat.hitCount == 0 && sFlat.parameterError == null && sFlat.searchedPixels == rectArea(Rect(0, 0, w, h))) {
                        "平坦模板 stats 错误: $sFlat"
                    }
                    flatSearched = sFlat.searchedPixels
                } finally {
                    flatBuf.release()
                }
                "目标在 (34,22)：region(0,0,30,72) 返回 null（hitCount=0, searchedRegion=$regionNone, searchedPixels=${sNone.searchedPixels}）；region(0,0,10,10) 小于模板 20x16 返回 null（searchedPixels=100）；纯色 16x16 平坦模板 NCC 返回 null（searchedPixels=$flatSearched）"
            } finally {
                buf.release()
                tplBuf.release()
            }
        }

        // 3. 默认 NCC 亮度不变性 + 可配置 SAD 阈值边界
        runCheck(selfTests, "threshold_config_and_sad") {
            val w = 96
            val h = 72
            val tw = 20
            val th = 16
            val tpl = makePatternPixels(tw, th, 301L)
            // 纯色背景（220）避免平滑背景与模板产生 SAD 偶然高分；+20 后背景 240、模板最大 240，无 clamp。
            val bg = IntArray(w * h) { 0xFFDCDCDC.toInt() }
            embedPixels(bg, w, w, tpl, tw, th, 34, 22)
            // 整体 +20 亮度（模板通道 10..220 → 30..240，背景 220→240，不 clamp）：灰度精确 +20
            val shifted = IntArray(w * h) { addBrightness(bg[it], 20) }
            val buf = PixelBuffer.wrap(w, h, bg)
            val bufShift = PixelBuffer.wrap(w, h, shifted)
            val tplBuf = PixelBuffer.wrap(tw, th, tpl)
            val prepared = ImageMatcher.prepare(tplBuf)
            try {
                val sNcc = ImageSearchStats()
                val ncc = ImageMatcher.findImage(prepared, bufShift, Rect(0, 0, w, h), TemplateMatchConfig(), sNcc)
                check(ncc != null && ncc.x == 34 && ncc.y == 22) { "NCC 对亮度平移不变，应命中 (34,22): $ncc" }
                check(ncc!!.score >= 0.99f) { "NCC 亮度平移 score 应接近 1.0: ${ncc.score}" }
                check(sNcc.algorithm == TemplateAlgorithm.NCC && sNcc.threshold == 0.90f && sNcc.hitCount == 1) { "NCC stats 错误: $sNcc" }

                val sadHighCfg = TemplateMatchConfig(TemplateAlgorithm.SAD, 0.95f)
                val sSadHigh = ImageSearchStats()
                val sadHigh = ImageMatcher.findImage(prepared, bufShift, Rect(0, 0, w, h), sadHighCfg, sSadHigh)
                check(sadHigh == null) { "SAD 亮度 +20（score≈0.9216）在 0.95 阈值不应命中: $sadHigh" }
                check(sSadHigh.algorithm == TemplateAlgorithm.SAD && sSadHigh.threshold == 0.95f && sSadHigh.hitCount == 0 && sSadHigh.parameterError == null) {
                    "SAD high stats 错误: $sSadHigh"
                }

                val sadLowCfg = TemplateMatchConfig(TemplateAlgorithm.SAD, 0.90f)
                val sSadLow = ImageSearchStats()
                val sadLow = ImageMatcher.findImage(prepared, bufShift, Rect(0, 0, w, h), sadLowCfg, sSadLow)
                check(sadLow != null && sadLow.x == 34 && sadLow.y == 22) { "SAD 亮度 +20 在 0.90 阈值应命中 (34,22): $sadLow" }
                val expectedSad = 1f - 20f / 255f
                check(abs(sadLow!!.score - expectedSad) < 1e-3f) { "SAD score 错误: ${sadLow.score} vs $expectedSad" }
                check(sSadLow.algorithm == TemplateAlgorithm.SAD && sSadLow.threshold == 0.90f && sSadLow.hitCount == 1) { "SAD low stats 错误: $sSadLow" }

                // 完全相同源图：NCC 严格阈值 0.999 仍命中
                val sStrict = ImageSearchStats()
                val strict = ImageMatcher.findImage(prepared, buf, Rect(0, 0, w, h), TemplateMatchConfig(TemplateAlgorithm.NCC, 0.999f), sStrict)
                check(strict != null && strict.x == 34 && strict.y == 22 && strict.score >= 0.999f) { "NCC 严格阈值 0.999 应命中: $strict" }
                check(sStrict.threshold == 0.999f && sStrict.hitCount == 1) { "严格阈值 stats 错误: $sStrict" }

                selfMetrics["nccShiftScore"] = ncc.score
                selfMetrics["sadLowScore"] = sadLow.score
                selfMetrics["sadExpectedScore"] = expectedSad
                "亮度整体 +20 源图：默认 NCC+0.90 仍命中 (34,22) score=${"%.4f".format(Locale.US, ncc.score)}（对亮度平移不变）；可配置 SAD：threshold=0.95 返回 null，threshold=0.90 命中 (34,22) score=${"%.4f".format(Locale.US, sadLow.score)}（期望 ${"%.4f".format(Locale.US, expectedSad)} = 1-20/255）；完全匹配源图 NCC threshold=0.999 命中 score=${"%.4f".format(Locale.US, strict!!.score)}"
            } finally {
                buf.release()
                bufShift.release()
                tplBuf.release()
            }
        }

        // 4. 多模板：同一源图/同一 PixelBuffer 分别命中 A、B，交叉 region 不命中，不存在模板 C 不命中
        runCheck(selfTests, "multi_templates") {
            val w = 140
            val h = 96
            val tplA = makePatternPixels(18, 14, 401L)
            val tplB = makePatternPixels(16, 12, 402L)
            val tplC = makePatternPixels(18, 14, 403L)
            val bg = makePatternPixels(w, h, 404L)
            embedPixels(bg, w, w, tplA, 18, 14, 18, 16)
            embedPixels(bg, w, w, tplB, 16, 12, 92, 58)
            val buf = PixelBuffer.wrap(w, h, bg)
            val bufA = PixelBuffer.wrap(18, 14, tplA)
            val bufB = PixelBuffer.wrap(16, 12, tplB)
            val bufC = PixelBuffer.wrap(18, 14, tplC)
            val prepA = ImageMatcher.prepare(bufA)
            val prepB = ImageMatcher.prepare(bufB)
            val prepC = ImageMatcher.prepare(bufC)
            bufA.release()
            bufB.release()
            bufC.release()
            try {
                val sA = ImageSearchStats()
                val hitA = ImageMatcher.findImage(prepA, buf, Rect(0, 0, w, h), TemplateMatchConfig(), sA)
                check(hitA != null && hitA.x == 18 && hitA.y == 16 && hitA.width == 18 && hitA.height == 14) { "模板 A 命中错误: $hitA" }
                check(hitA!!.score >= 0.99f && sA.hitCount == 1 && sA.templateWidth == 18 && sA.templateHeight == 14) { "模板 A stats 错误: $hitA $sA" }

                val sB = ImageSearchStats()
                val hitB = ImageMatcher.findImage(prepB, buf, Rect(0, 0, w, h), TemplateMatchConfig(), sB)
                check(hitB != null && hitB.x == 92 && hitB.y == 58 && hitB.width == 16 && hitB.height == 12) { "模板 B 命中错误: $hitB" }
                check(hitB!!.score >= 0.99f && sB.hitCount == 1 && sB.templateWidth == 16 && sB.templateHeight == 12) { "模板 B stats 错误: $hitB $sB" }

                // 交换查找顺序：同一源图、已 prepare 模板可重复使用，结果不变
                val hitB2 = ImageMatcher.findImage(prepB, buf, Rect(0, 0, w, h))
                val hitA2 = ImageMatcher.findImage(prepA, buf, Rect(0, 0, w, h))
                check(hitB2 != null && hitB2.x == 92 && hitB2.y == 58) { "交换顺序 B 命中错误: $hitB2" }
                check(hitA2 != null && hitA2.x == 18 && hitA2.y == 16) { "交换顺序 A 命中错误: $hitA2" }

                // 交叉查找：A 只在 B 所在 region 查不到；B 只在 A 所在 region 查不到
                val regionOnlyB = Rect(70, 40, 130, 90)
                val sCrossA = ImageSearchStats()
                val crossA = ImageMatcher.findImage(prepA, buf, regionOnlyB, TemplateMatchConfig(), sCrossA)
                check(crossA == null && sCrossA.hitCount == 0 && sCrossA.searchedRegion == regionOnlyB) { "模板 A 在 B 区域不应命中: $crossA $sCrossA" }
                val regionOnlyA = Rect(0, 0, 50, 40)
                val sCrossB = ImageSearchStats()
                val crossB = ImageMatcher.findImage(prepB, buf, regionOnlyA, TemplateMatchConfig(), sCrossB)
                check(crossB == null && sCrossB.hitCount == 0 && sCrossB.searchedRegion == regionOnlyA) { "模板 B 在 A 区域不应命中: $crossB $sCrossB" }

                // 不存在的模板 C：整图未命中
                val sC = ImageSearchStats()
                val noneC = ImageMatcher.findImage(prepC, buf, Rect(0, 0, w, h), TemplateMatchConfig(), sC)
                check(noneC == null && sC.hitCount == 0 && sC.bestScore == null && sC.parameterError == null) { "模板 C 不应命中: $noneC $sC" }
                check(sC.searchedPixels == rectArea(Rect(0, 0, w, h))) { "模板 C stats 错误: $sC" }

                selfMetrics["multiTemplateAX"] = hitA.x
                selfMetrics["multiTemplateAY"] = hitA.y
                selfMetrics["multiTemplateBX"] = hitB.x
                selfMetrics["multiTemplateBY"] = hitB.y
                "140x96 源图嵌入模板 A(18x14)@(18,16) 与 B(16x12)@(92,58)：A 命中 (${hitA.x},${hitA.y}) score=${"%.4f".format(Locale.US, hitA.score)}，B 命中 (${hitB.x},${hitB.y}) score=${"%.4f".format(Locale.US, hitB.score)}；交换顺序结果一致；A 在 B 区域返回 null、B 在 A 区域返回 null；不存在模板 C 整图返回 null（searchedPixels=${sC.searchedPixels}）"
            } finally {
                buf.release()
            }
        }

        // 5. region 裁剪 + 空/完全越界异常 + 模板大于 region
        runCheck(selfTests, "region_clip_and_errors") {
            val w = 96
            val h = 72
            val tw = 20
            val th = 16
            val tpl = makePatternPixels(tw, th, 501L)
            val bg = makePatternPixels(w, h, 502L)
            embedPixels(bg, w, w, tpl, tw, th, 34, 22)
            val buf = PixelBuffer.wrap(w, h, bg)
            val tplBuf = PixelBuffer.wrap(tw, th, tpl)
            val prepared = ImageMatcher.prepare(tplBuf)
            try {
                // 左上越界裁剪
                val s1 = ImageSearchStats()
                val hit1 = ImageMatcher.findImage(prepared, buf, Rect(-10, -8, 200, 200), TemplateMatchConfig(), s1)
                check(hit1 != null && hit1.x == 34 && hit1.y == 22) { "左上越界裁剪命中错误: $hit1" }
                check(s1.searchedRegion == Rect(0, 0, w, h) && s1.searchedPixels == rectArea(Rect(0, 0, w, h))) { "左上裁剪 stats 错误: $s1" }
                check(s1.hitCount == 1 && s1.parameterError == null) { "左上裁剪 stats 错误: $s1" }

                // 右下越界裁剪
                val s2 = ImageSearchStats()
                val hit2 = ImageMatcher.findImage(prepared, buf, Rect(20, 10, 500, 500), TemplateMatchConfig(), s2)
                check(hit2 != null && hit2.x == 34 && hit2.y == 22) { "右下越界裁剪命中错误: $hit2" }
                val expected2 = Rect(20, 10, w, h)
                check(s2.searchedRegion == expected2 && s2.searchedPixels == rectArea(expected2)) { "右下裁剪 stats 错误: $s2" }

                // 恰好等于模板大小
                val exact = Rect(34, 22, 34 + tw, 22 + th)
                val s3 = ImageSearchStats()
                val hit3 = ImageMatcher.findImage(prepared, buf, exact, TemplateMatchConfig(), s3)
                check(hit3 != null && hit3.x == 34 && hit3.y == 22) { "精确模板大小 region 命中错误: $hit3" }
                check(s3.searchedRegion == exact && s3.searchedPixels == tw.toLong() * th) { "精确 region stats 错误: $s3" }

                // 模板大于 region：返回 null
                val narrow = Rect(34, 22, 34 + tw - 1, 22 + th)
                val s4 = ImageSearchStats()
                val none4 = ImageMatcher.findImage(prepared, buf, narrow, TemplateMatchConfig(), s4)
                check(none4 == null) { "模板宽大于 region 应返回 null: $none4" }
                check(s4.searchedRegion == narrow && s4.searchedPixels == (tw - 1).toLong() * th && s4.hitCount == 0 && s4.parameterError == null) {
                    "模板过大 stats 错误: $s4"
                }

                // 相位偏移：目标在奇数坐标 (35,23)，region(0,0,96,72) 下粗层网格不对齐，仍应命中（平滑类 UI 纹理）
                val bgOdd = makePatternPixels(w, h, 503L)
                embedPixels(bgOdd, w, w, tpl, tw, th, 35, 23)
                val bufOdd = PixelBuffer.wrap(w, h, bgOdd)
                try {
                    val sOdd = ImageSearchStats()
                    val hitOdd = ImageMatcher.findImage(prepared, bufOdd, Rect(0, 0, w, h), TemplateMatchConfig(), sOdd)
                    check(hitOdd != null && hitOdd.x == 35 && hitOdd.y == 23 && hitOdd.width == tw && hitOdd.height == th) {
                        "奇数坐标目标 (35,23) 未命中: $hitOdd stats=$sOdd"
                    }
                    check(hitOdd!!.score >= 0.99f && sOdd.hitCount == 1 && sOdd.parameterError == null) { "奇数坐标命中 stats 错误: $hitOdd $sOdd" }
                } finally {
                    bufOdd.release()
                }

                // 空 region：IllegalArgumentException，stats 记录原因
                val sEmpty = ImageSearchStats()
                val eEmpty = runCatching {
                    ImageMatcher.findImage(prepared, buf, Rect(30, 30, 30, 40), TemplateMatchConfig(), sEmpty)
                }.exceptionOrNull()
                check(eEmpty is IllegalArgumentException && eEmpty.message?.contains("为空") == true) { "空 region 异常错误: $eEmpty" }
                check(sEmpty.parameterError == eEmpty.message && sEmpty.searchedRegion == null && sEmpty.searchedPixels == 0L && sEmpty.hitCount == 0) {
                    "空 region stats 错误: $sEmpty"
                }
                check(sEmpty.templateWidth == tw && sEmpty.templateHeight == th) { "空 region stats 模板尺寸错误: $sEmpty" }

                // 完全越界 region：IllegalArgumentException，stats 记录原因
                val sOut = ImageSearchStats()
                val eOut = runCatching {
                    ImageMatcher.findImage(prepared, buf, Rect(200, 200, 300, 300), TemplateMatchConfig(), sOut)
                }.exceptionOrNull()
                check(eOut is IllegalArgumentException && eOut.message?.contains("完全超出") == true) { "完全越界 region 异常错误: $eOut" }
                check(sOut.parameterError == eOut.message && sOut.searchedRegion == null && sOut.searchedPixels == 0L && sOut.hitCount == 0) {
                    "完全越界 stats 错误: $sOut"
                }
                "目标 (34,22) 模板 20x16：region(-10,-8,200,200) 裁剪为 (0,0,96,72) 命中 (34,22)（searchedPixels=${s1.searchedPixels}）；region(20,10,500,500) 裁剪为 $expected2 命中 (34,22)；恰好模板大小 region=$exact 命中；宽 19<20 返回 null（searchedPixels=${s4.searchedPixels}）；奇数坐标目标 (35,23) 在未对齐 region(0,0,96,72) 下仍命中 (35,23)；空 region 抛 IllegalArgumentException（${eEmpty.message}）；完全越界抛 IllegalArgumentException（${eOut.message}）；失败时 stats.parameterError 与异常消息一致、searchedRegion=null、searchedPixels=0"
            } finally {
                buf.release()
                tplBuf.release()
            }
        }

        // 6. stride/padding 正确性 + 与 T23 ColorMatcher 坐标语义一致
        runCheck(selfTests, "stride_padding_and_coords_with_color") {
            val w = 96
            val h = 72
            val stride = 112
            val tw = 20
            val th = 16
            val tplPixels = makePatternPixels(tw, th, 601L)
            tplPixels[0] = UNIQUE_A_ARGB
            val bg = makePatternPixels(w, h, 602L)
            val arr = IntArray(stride * h)
            for (y in 0 until h) {
                System.arraycopy(bg, y * w, arr, y * stride, w)
                // 行尾 padding 列 x=96..111 填满模板图案：若实现误读 padding 会错误命中
                for (x in w until stride) {
                    arr[y * stride + x] = tplPixels[(y % th) * tw + (x % tw)]
                }
            }
            val buf = PixelBuffer.wrap(w, h, arr, stride)
            val tplBuf = PixelBuffer.wrap(tw, th, tplPixels)
            val prepared = ImageMatcher.prepare(tplBuf)
            try {
                // padding 填模板但可见区域不含模板 → 不应命中
                val s0 = ImageSearchStats()
                val n0 = ImageMatcher.findImage(prepared, buf, Rect(0, 0, w, h), TemplateMatchConfig(), s0)
                check(n0 == null) { "行尾 padding 不应被读取: $n0" }
                check(s0.searchedRegion == Rect(0, 0, w, h) && s0.searchedPixels == rectArea(Rect(0, 0, w, h)) && s0.hitCount == 0) {
                    "padding 未命中 stats 错误: $s0"
                }

                // 把模板嵌入可见区域 (34,22)（借用数组，修改后 buffer 立即可见）
                embedPixels(arr, w, stride, tplPixels, tw, th, 34, 22)
                val s1 = ImageSearchStats()
                val hit = ImageMatcher.findImage(prepared, buf, Rect(0, 0, w, h), TemplateMatchConfig(), s1)
                check(hit != null && hit.x == 34 && hit.y == 22 && hit.width == tw && hit.height == th) { "stride 源图命中错误: $hit" }
                check(hit!!.score >= 0.99f) { "stride 源图 score 错误: ${hit.score}" }
                check(s1.searchedPixels == rectArea(Rect(0, 0, w, h)) && s1.hitCount == 1) { "stride 源图 stats 错误: $s1" }

                // 与 T23 ColorMatcher 坐标语义一致：模板左上角 (0,0) 为唯一色 #7A1FA2，
                // findColor 命中该像素 (34,22)，findImage 命中模板左上角 (34,22)，两者绝对坐标相同。
                val colorRegion = Rect(20, 10, 80, 60)
                val cs = ColorSearchStats()
                val colorHit = ColorMatcher.findColor(buf, UNIQUE_A_RGB, colorRegion, 0, cs)
                check(colorHit != null && colorHit.x == 34 && colorHit.y == 22 && colorHit.score == 1f) { "findColor 坐标错误: $colorHit" }
                check(colorHit!!.x == hit.x && colorHit.y == hit.y) { "findImage 与 findColor 坐标语义不一致: image=(${hit.x},${hit.y}) color=(${colorHit.x},${colorHit.y})" }
                check(cs.searchedRegion == colorRegion && cs.hitCount == 1 && cs.parameterError == null) { "findColor stats 错误: $cs" }

                // 同一 region 下两者返回一致绝对坐标（region 偏移不改变返回值语义）
                val offsetRegion = Rect(30, 18, 70, 50)
                val hitOffset = ImageMatcher.findImage(prepared, buf, offsetRegion, TemplateMatchConfig())
                val colorOffset = ColorMatcher.findColor(buf, UNIQUE_A_RGB, offsetRegion, 0)
                check(hitOffset != null && hitOffset.x == 34 && hitOffset.y == 22) { "findImage region 偏移坐标错误: $hitOffset" }
                check(colorOffset != null && colorOffset.x == 34 && colorOffset.y == 22) { "findColor region 偏移坐标错误: $colorOffset" }

                selfMetrics["strideBuffer"] = "width=$w height=$h stride=$stride"
                "stride=112 width=96：padding 列 x=96..111 填满模板图案时全图返回 null（不读 padding，searchedPixels=${s0.searchedPixels}）；可见区嵌入模板后命中 (${hit.x},${hit.y}) score=${"%.4f".format(Locale.US, hit.score)}；同一源图 findColor(#7A1FA2, region=$colorRegion) 命中 (${colorHit.x},${colorHit.y})，与 findImage 返回的模板左上角绝对坐标完全一致（region 偏移后两者仍返回源图绝对坐标 (34,22)）"
            } finally {
                buf.release()
                tplBuf.release()
            }
        }

        // 7. PixelBufferCache 复用：同帧重复 acquire + findImage 不新增全量拷贝；释放后抛异常
        runCheck(selfTests, "pixel_buffer_cache_reuse") {
            val w = 96
            val h = 72
            val tw = 20
            val th = 16
            val tpl = makePatternPixels(tw, th, 701L)
            val bg = makePatternPixels(w, h, 702L)
            embedPixels(bg, w, w, tpl, tw, th, 34, 22)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.setHasAlpha(false)
            bmp.setPixels(bg, 0, w, 0, 0, w, h)
            val tplBuf = PixelBuffer.wrap(tw, th, tpl)
            val prepared = ImageMatcher.prepare(tplBuf)
            tplBuf.release()
            val cache = PixelBufferCache()
            try {
                val buffer = cache.acquire(1L, bmp)
                val first = cache.snapshot()
                check(first.copyCount == 1L && first.reuseCount == 0L && first.releaseCount == 0L) { "首次 acquire 错误: $first" }
                repeat(4) { i ->
                    val again = cache.acquire(1L, bmp)
                    check(again === buffer) { "第 $i 次 acquire 未复用同一 buffer" }
                    val hit = ImageMatcher.findImage(prepared, again, Rect(0, 0, w, h), TemplateMatchConfig())
                    check(hit != null && hit.x == 34 && hit.y == 22) { "第 $i 次 findImage 错误: $hit" }
                }
                val after = cache.snapshot()
                check(after.copyCount == 1L && after.reuseCount == 4L && after.releaseCount == 0L) { "复用计数错误: $after" }
                cache.invalidate()
                val released = cache.snapshot()
                check(buffer.isReleased && !released.hasBuffer && released.releaseCount == 1L) { "释放状态错误: $released" }
                val sRel = ImageSearchStats()
                val e = runCatching {
                    ImageMatcher.findImage(prepared, buffer, Rect(0, 0, w, h), TemplateMatchConfig(), sRel)
                }.exceptionOrNull()
                check(e is IllegalStateException && e.message?.contains("已释放") == true) { "已释放 buffer 应抛 IllegalStateException: $e" }
                check(sRel.parameterError == e!!.message && sRel.searchedRegion == null && sRel.searchedPixels == 0L && sRel.hitCount == 0) {
                    "已释放 buffer stats 错误: $sRel"
                }
                "96x72 Bitmap：PixelBufferCache.acquire 一次全量拷贝（copyCount=1）；同 generation 重复 acquire+findImage 4 次均复用同一实例（reuseCount=4, copyCount 仍为 1），每次命中 (34,22)；invalidate 后 buffer 释放（releaseCount=1），已释放 buffer 调用 findImage 抛 IllegalStateException（${e.message}）且 stats.parameterError 记录、searchedRegion=null、searchedPixels=0"
            } finally {
                cache.invalidate()
                bmp.recycle()
            }
        }

        // 8. 参数校验/失败路径可观测：未 prepare、非法 threshold、已释放 buffer、已释放模板、回收 Bitmap
        runCheck(selfTests, "validation_errors_observable") {
            val w = 96
            val h = 72
            val tw = 20
            val th = 16
            val tpl = makePatternPixels(tw, th, 801L)
            val bg = makePatternPixels(w, h, 802L)
            embedPixels(bg, w, w, tpl, tw, th, 34, 22)
            val buf = PixelBuffer.wrap(w, h, bg)
            val tplBuf = PixelBuffer.wrap(tw, th, tpl)
            val prepared = ImageMatcher.prepare(tplBuf)
            try {
                // 模板未 prepare
                val notPrepared: PreparedTemplate? = null
                val s0 = ImageSearchStats()
                val e0 = runCatching {
                    ImageMatcher.findImage(notPrepared, buf, Rect(0, 0, w, h), TemplateMatchConfig(), s0)
                }.exceptionOrNull()
                check(e0 is IllegalArgumentException && e0.message?.contains("未 prepare") == true) { "未 prepare 异常错误: $e0" }
                check(s0.parameterError == e0!!.message && s0.searchedRegion == null && s0.searchedPixels == 0L && s0.hitCount == 0 && s0.bestScore == null) {
                    "未 prepare stats 错误: $s0"
                }
                check(s0.templateWidth == 0 && s0.templateHeight == 0 && s0.algorithm == TemplateAlgorithm.NCC && s0.threshold == 0.90f) {
                    "未 prepare stats 模板/配置错误: $s0"
                }

                // 非法 threshold：越界 / NaN / Infinity
                val cases = listOf(
                    "neg" to TemplateMatchConfig(TemplateAlgorithm.NCC, -0.01f),
                    "high" to TemplateMatchConfig(TemplateAlgorithm.SAD, 1.01f),
                    "nan" to TemplateMatchConfig(TemplateAlgorithm.NCC, Float.NaN),
                    "pos_inf" to TemplateMatchConfig(TemplateAlgorithm.SAD, Float.POSITIVE_INFINITY),
                    "neg_inf" to TemplateMatchConfig(TemplateAlgorithm.NCC, Float.NEGATIVE_INFINITY),
                )
                for ((name, cfg) in cases) {
                    val s = ImageSearchStats()
                    val e = runCatching {
                        ImageMatcher.findImage(prepared, buf, Rect(0, 0, w, h), cfg, s)
                    }.exceptionOrNull()
                    check(e is IllegalArgumentException && e.message?.contains("threshold") == true) { "$name 应抛 IllegalArgumentException: $e" }
                    check(s.parameterError == e!!.message) { "$name stats.parameterError 不一致: $s" }
                    check(s.searchedRegion == null && s.searchedPixels == 0L && s.hitCount == 0 && s.bestScore == null) { "$name stats 错误: $s" }
                    check(s.templateWidth == tw && s.templateHeight == th) { "$name stats 模板尺寸错误: $s" }
                    check(s.algorithm == cfg.algorithm && s.threshold.toRawBits() == cfg.threshold.toRawBits()) { "$name stats 配置错误: $s" }
                    check(s.elapsedNanos >= 0L) { "$name elapsed 错误: $s" }
                }

                // 已释放源 buffer
                val releasedSrc = PixelBuffer.fromPixels(w, h, bg)
                releasedSrc.release()
                val sRel = ImageSearchStats()
                val eRel = runCatching {
                    ImageMatcher.findImage(prepared, releasedSrc, Rect(0, 0, w, h), TemplateMatchConfig(), sRel)
                }.exceptionOrNull()
                check(eRel is IllegalStateException && eRel.message?.contains("已释放") == true) { "已释放源 buffer 异常错误: $eRel" }
                check(sRel.parameterError == eRel!!.message && sRel.searchedRegion == null && sRel.searchedPixels == 0L && sRel.hitCount == 0) {
                    "已释放源 buffer stats 错误: $sRel"
                }

                // 已释放模板 buffer 的 prepare
                val releasedTpl = PixelBuffer.fromPixels(tw, th, tpl)
                releasedTpl.release()
                val eTpl = runCatching { ImageMatcher.prepare(releasedTpl) }.exceptionOrNull()
                check(eTpl is IllegalStateException && eTpl.message?.contains("已释放") == true) { "已释放模板 buffer 异常错误: $eTpl" }

                // 便捷 Bitmap 重载：recycled Bitmap 失败也写入 stats.parameterError
                val recycled = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                recycled.recycle()
                val sBmp = ImageSearchStats()
                val eBmp = runCatching {
                    ImageMatcher.findImage(buf, recycled, Rect(0, 0, w, h), TemplateMatchConfig(), sBmp)
                }.exceptionOrNull()
                check(eBmp != null && sBmp.parameterError == eBmp.message) { "recycled Bitmap stats 错误: $eBmp $sBmp" }
                check(sBmp.searchedRegion == null && sBmp.searchedPixels == 0L && sBmp.hitCount == 0) { "recycled Bitmap stats 错误: $sBmp" }

                "模板未 prepare 抛 IllegalArgumentException（${e0.message}）；5 组非法 threshold（-0.01 / 1.01 / NaN / +Infinity / -Infinity）抛 IllegalArgumentException 且消息含 threshold、stats.parameterError 与异常一致、searchedRegion=null、searchedPixels=0、hitCount=0；已释放源 PixelBuffer 抛 IllegalStateException（${eRel.message}）且 stats 记录；已释放模板 PixelBuffer 的 prepare 抛 IllegalStateException（${eTpl!!.message}）；recycled Bitmap 便捷重载失败也写入 stats.parameterError（${eBmp.message}）"
            } finally {
                buf.release()
                tplBuf.release()
            }
        }

        // 9. 性能：500x500 默认 NCC@0.90 无命中全扫描 + 命中场景（目标 < 100ms）
        runCheck(selfTests, "performance_500x500") {
            val w = 500
            val h = 500
            val tw = 100
            val th = 100
            val tpl = makePatternPixels(tw, th, 901L)
            val bgNoHit = makePatternPixels(w, h, 902L)
            val bufNoHit = PixelBuffer.wrap(w, h, bgNoHit)
            val tplBuf = PixelBuffer.wrap(tw, th, tpl)
            val prepared = ImageMatcher.prepare(tplBuf)
            val region = Rect(0, 0, w, h)
            try {
                // 预热 2 次
                repeat(2) {
                    val warm = ImageSearchStats()
                    val none = ImageMatcher.findImage(prepared, bufNoHit, region, TemplateMatchConfig(), warm)
                    check(none == null && warm.searchedPixels == 250000L && warm.hitCount == 0) { "预热扫描错误: $none $warm" }
                }
                var total = 0L
                var best = Long.MAX_VALUE
                var lastCandidates = 0L
                var lastPruned = 0L
                var lastRefined = 0L
                repeat(5) {
                    val s = ImageSearchStats()
                    val none = ImageMatcher.findImage(prepared, bufNoHit, region, TemplateMatchConfig(), s)
                    check(none == null) { "500x500 无命中区域不应命中: $none" }
                    check(s.searchedRegion == region && s.searchedPixels == 250000L && s.hitCount == 0 && s.parameterError == null) {
                        "500x500 性能 stats 错误: $s"
                    }
                    check(s.algorithm == TemplateAlgorithm.NCC && s.threshold == 0.90f) { "500x500 算法/阈值错误: $s" }
                    total += s.elapsedNanos
                    best = min(best, s.elapsedNanos)
                    lastCandidates = s.coarseCandidates
                    lastPruned = s.pruned
                    lastRefined = s.refinedPositions
                }
                val avgNoHitMs = total / 5.0 / 1_000_000.0
                val bestNoHitMs = best / 1_000_000.0
                check(avgNoHitMs < 100.0) { "500x500 无命中平均 ${avgNoHitMs}ms 超过 100ms 目标" }

                // 命中场景：500x500 源图嵌入 100x100 模板于 (173,241)
                val bgHit = makePatternPixels(w, h, 903L)
                embedPixels(bgHit, w, w, tpl, tw, th, 173, 241)
                val bufHit = PixelBuffer.wrap(w, h, bgHit)
                try {
                    val warmHit = ImageMatcher.findImage(prepared, bufHit, region, TemplateMatchConfig())
                    check(warmHit != null && warmHit.x == 173 && warmHit.y == 241) { "命中场景预热错误: $warmHit" }
                    var hitTotal = 0L
                    var hitBest = Long.MAX_VALUE
                    repeat(3) {
                        val s = ImageSearchStats()
                        val hit = ImageMatcher.findImage(prepared, bufHit, region, TemplateMatchConfig(), s)
                        check(hit != null && hit.x == 173 && hit.y == 241 && hit.width == tw && hit.height == th) { "命中场景坐标错误: $hit" }
                        check(hit!!.score >= 0.99f && s.hitCount == 1 && s.searchedPixels == 250000L && s.parameterError == null) {
                            "命中场景 stats 错误: $hit $s"
                        }
                        hitTotal += s.elapsedNanos
                        hitBest = min(hitBest, s.elapsedNanos)
                    }
                    val avgHitMs = hitTotal / 3.0 / 1_000_000.0
                    val bestHitMs = hitBest / 1_000_000.0
                    check(avgHitMs < 100.0) { "500x500 命中平均 ${avgHitMs}ms 超过 100ms 目标" }

                    selfMetrics["perfNoHitAvgMs"] = avgNoHitMs
                    selfMetrics["perfNoHitBestMs"] = bestNoHitMs
                    selfMetrics["perfNoHitCandidates"] = lastCandidates
                    selfMetrics["perfNoHitPruned"] = lastPruned
                    selfMetrics["perfNoHitRefined"] = lastRefined
                    selfMetrics["perfHitAvgMs"] = avgHitMs
                    selfMetrics["perfHitBestMs"] = bestHitMs
                    selfMetrics["perfHitX"] = 173
                    selfMetrics["perfHitY"] = 241
                    "500x500 默认 NCC+0.90（100x100 模板）：无命中全扫描 5 次平均 ${"%.2f".format(Locale.US, avgNoHitMs)}ms（最佳 ${"%.2f".format(Locale.US, bestNoHitMs)}ms，searchedPixels=250000，hitCount=0，coarseCandidates=$lastCandidates，pruned=$lastPruned，refined=$lastRefined）；命中场景 3 次平均 ${"%.2f".format(Locale.US, avgHitMs)}ms（最佳 ${"%.2f".format(Locale.US, bestHitMs)}ms，命中 (173,241)）；均 < 100ms 目标"
                } finally {
                    bufHit.release()
                }
            } finally {
                bufNoHit.release()
                tplBuf.release()
            }
        }

        selfTestsDone = true
        selfTestsPass = selfTests.isNotEmpty() && selfTests.all { it.pass }
        addAction("self tests finished: pass=$selfTestsPass count=${selfTests.size}")
        current?.renderStatus()
    }

    private fun startFrameFlow() {
        // 确保 A/B 在可见区域且完成布局（脚本先 scroll_top，这里兜底）。
        if (::scrollView.isInitialized && scrollView.canScrollVertically(-1)) {
            scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
            mainHandler.postDelayed({ startFrameFlow() }, 120L)
            return
        }
        if (!::targetAView.isInitialized || targetAView.width == 0 || targetAView.height == 0) {
            mainHandler.postDelayed({ startFrameFlow() }, 100L)
            return
        }

        flowChecks.clear()
        flowMetrics.clear()
        flowDone = false
        flowPass = false
        flowFrame = null
        flowTargets = null
        flowFirstGen = -1L
        flowFinalRecycled = 0L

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
        flowTargets = targets
        flowMetrics["targets"] = targets

        // 模板只准备一次（产品调用链约定：同一模板反复查找先 prepare）。
        val tPrepare0 = System.nanoTime()
        preparedA = ImageMatcher.prepare(targetBitmapA)
        preparedB = ImageMatcher.prepare(targetBitmapB)
        preparedC = ImageMatcher.prepare(targetBitmapC)
        val prepareMs = (System.nanoTime() - tPrepare0) / 1_000_000.0
        flowMetrics["prepareMs"] = prepareMs
        flowMetrics["templateA"] = "${TARGET_A_WIDTH}x${TARGET_A_HEIGHT}"
        flowMetrics["templateB"] = "${TARGET_B_WIDTH}x${TARGET_B_HEIGHT}"
        flowMetrics["templateC"] = "${TARGET_C_WIDTH}x${TARGET_C_HEIGHT}"

        addAction("frame_flow requested: cache invalidate → frame → PixelBufferCache.acquire → ImageMatcher.findImage (A/B/C) → cleanup")
        pixelCache.invalidate()
        ScreenshotCache.invalidate("t25_flow_start")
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

                val targets = flowTargets!!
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

                runCheck(flowChecks, "targets_visible") {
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
                flowMetrics["regionA"] = "(${regionA.left},${regionA.top},${regionA.right},${regionA.bottom})"
                flowMetrics["regionB"] = "(${regionB.left},${regionB.top},${regionB.right},${regionB.bottom})"
                flowMetrics["regionAPixels"] = rectArea(regionA)
                flowMetrics["regionBPixels"] = rectArea(regionB)

                val prepA = preparedA!!
                val prepB = preparedB!!
                val prepC = preparedC!!

                val statsA = ImageSearchStats()
                val tFindA0 = System.nanoTime()
                val hitA = ImageMatcher.findImage(prepA, buffer, regionA, TemplateMatchConfig(), statsA)
                val findAWallMs = (System.nanoTime() - tFindA0) / 1_000_000L
                runCheck(flowChecks, "find_image_a_default_ncc090") {
                    check(hitA != null) { "目标 A 未命中: stats=$statsA" }
                    check(hitA!!.x == aLeft && hitA.y == aTop) { "目标 A 命中坐标应为 ($aLeft,$aTop)，实际 $hitA" }
                    check(hitA.width == TARGET_A_WIDTH && hitA.height == TARGET_A_HEIGHT) { "目标 A 模板尺寸错误: $hitA" }
                    check(hitA.score >= ImageMatcher.DEFAULT_THRESHOLD) { "目标 A score 低于默认阈值 0.90: ${hitA.score}" }
                    check(statsA.searchedRegion == regionA && statsA.searchedPixels == rectArea(regionA)) { "目标 A 搜索区域统计错误: $statsA" }
                    check(statsA.templateWidth == TARGET_A_WIDTH && statsA.templateHeight == TARGET_A_HEIGHT) { "目标 A stats 模板尺寸错误: $statsA" }
                    check(statsA.hitCount == 1 && statsA.bestScore == hitA.score) { "目标 A 命中统计错误: $statsA" }
                    check(statsA.algorithm == TemplateAlgorithm.NCC && statsA.threshold == 0.90f) { "目标 A 算法/阈值错误: $statsA" }
                    check(statsA.parameterError == null && statsA.elapsedNanos > 0L) { "目标 A stats 错误: $statsA" }
                    flowMetrics["hitAX"] = hitA.x
                    flowMetrics["hitAY"] = hitA.y
                    flowMetrics["hitAScore"] = hitA.score
                    flowMetrics["hitAElapsedMs"] = statsA.elapsedMs
                    flowMetrics["hitAWallMs"] = findAWallMs
                    flowMetrics["hitACandidates"] = statsA.coarseCandidates
                    flowMetrics["hitAPruned"] = statsA.pruned
                    flowMetrics["hitARefined"] = statsA.refinedPositions
                    "默认 NCC+0.90 在 region=$regionA 命中目标 A 左上角 (${hitA.x},${hitA.y}) score=${"%.4f".format(Locale.US, hitA.score)} width=${hitA.width} height=${hitA.height}；searchedRegion=$regionA searchedPixels=${statsA.searchedPixels} hitCount=${statsA.hitCount} elapsed=${"%.3f".format(Locale.US, statsA.elapsedMs)}ms"
                }

                val statsB = ImageSearchStats()
                val tFindB0 = System.nanoTime()
                val hitB = ImageMatcher.findImage(prepB, buffer, regionB, TemplateMatchConfig(), statsB)
                val findBWallMs = (System.nanoTime() - tFindB0) / 1_000_000L
                runCheck(flowChecks, "find_image_b_default_ncc090") {
                    check(hitB != null) { "目标 B 未命中: stats=$statsB" }
                    check(hitB!!.x == bLeft && hitB.y == bTop) { "目标 B 命中坐标应为 ($bLeft,$bTop)，实际 $hitB" }
                    check(hitB.width == TARGET_B_WIDTH && hitB.height == TARGET_B_HEIGHT) { "目标 B 模板尺寸错误: $hitB" }
                    check(hitB.score >= ImageMatcher.DEFAULT_THRESHOLD) { "目标 B score 低于默认阈值 0.90: ${hitB.score}" }
                    check(statsB.searchedRegion == regionB && statsB.searchedPixels == rectArea(regionB)) { "目标 B 搜索区域统计错误: $statsB" }
                    check(statsB.templateWidth == TARGET_B_WIDTH && statsB.templateHeight == TARGET_B_HEIGHT) { "目标 B stats 模板尺寸错误: $statsB" }
                    check(statsB.hitCount == 1 && statsB.bestScore == hitB.score) { "目标 B 命中统计错误: $statsB" }
                    check(statsB.algorithm == TemplateAlgorithm.NCC && statsB.threshold == 0.90f) { "目标 B 算法/阈值错误: $statsB" }
                    check(statsB.parameterError == null && statsB.elapsedNanos > 0L) { "目标 B stats 错误: $statsB" }
                    flowMetrics["hitBX"] = hitB.x
                    flowMetrics["hitBY"] = hitB.y
                    flowMetrics["hitBScore"] = hitB.score
                    flowMetrics["hitBElapsedMs"] = statsB.elapsedMs
                    flowMetrics["hitBWallMs"] = findBWallMs
                    flowMetrics["hitBCandidates"] = statsB.coarseCandidates
                    flowMetrics["hitBPruned"] = statsB.pruned
                    flowMetrics["hitBRefined"] = statsB.refinedPositions
                    "默认 NCC+0.90 在 region=$regionB 命中目标 B 左上角 (${hitB.x},${hitB.y}) score=${"%.4f".format(Locale.US, hitB.score)} width=${hitB.width} height=${hitB.height}；searchedRegion=$regionB searchedPixels=${statsB.searchedPixels} hitCount=${statsB.hitCount} elapsed=${"%.3f".format(Locale.US, statsB.elapsedMs)}ms"
                }

                runCheck(flowChecks, "multi_template_cross_not_found") {
                    // 模板 B 在目标 A 的 region 中查找 → null（regionA 不包含目标 B）
                    val sBInA = ImageSearchStats()
                    val bInA = ImageMatcher.findImage(prepB, buffer, regionA, TemplateMatchConfig(), sBInA)
                    check(bInA == null) { "模板 B 不应在目标 A 区域命中: $bInA" }
                    check(sBInA.hitCount == 0 && sBInA.bestScore == null && sBInA.parameterError == null) { "交叉 B-in-A stats 错误: $sBInA" }
                    check(sBInA.searchedRegion == regionA && sBInA.searchedPixels == rectArea(regionA)) { "交叉 B-in-A 区域 stats 错误: $sBInA" }

                    // 模板 A 在目标 B 的 region 中查找 → null（regionB 不包含目标 A）
                    val sAInB = ImageSearchStats()
                    val aInB = ImageMatcher.findImage(prepA, buffer, regionB, TemplateMatchConfig(), sAInB)
                    check(aInB == null) { "模板 A 不应在目标 B 区域命中: $aInB" }
                    check(sAInB.hitCount == 0 && sAInB.bestScore == null && sAInB.parameterError == null) { "交叉 A-in-B stats 错误: $sAInB" }
                    check(sAInB.searchedRegion == regionB && sAInB.searchedPixels == rectArea(regionB)) { "交叉 A-in-B 区域 stats 错误: $sAInB" }

                    // 不存在的模板 C 在目标 A region → null
                    val sCInA = ImageSearchStats()
                    val cInA = ImageMatcher.findImage(prepC, buffer, regionA, TemplateMatchConfig(), sCInA)
                    check(cInA == null) { "不存在的模板 C 不应命中: $cInA" }
                    check(sCInA.hitCount == 0 && sCInA.bestScore == null && sCInA.parameterError == null) { "模板 C stats 错误: $sCInA" }
                    check(sCInA.templateWidth == TARGET_C_WIDTH && sCInA.templateHeight == TARGET_C_HEIGHT) { "模板 C 尺寸 stats 错误: $sCInA" }
                    flowMetrics["crossBInAHit"] = false
                    flowMetrics["crossAInBHit"] = false
                    flowMetrics["templateCInAHit"] = false
                    "多模板交叉：模板 B 在 regionA=$regionA 返回 null（hitCount=0, searchedPixels=${sBInA.searchedPixels}）；模板 A 在 regionB=$regionB 返回 null（searchedPixels=${sAInB.searchedPixels}）；不存在模板 C ${TARGET_C_WIDTH}x${TARGET_C_HEIGHT} 在 regionA 返回 null（searchedPixels=${sCInA.searchedPixels}）"
                }

                runCheck(flowChecks, "region_clipped_and_stride_correct") {
                    // 左侧/上侧越界裁剪（小区域）
                    val clipInput1 = Rect(-20, max(0, aTop - 20), aRight + 40, min(frame.height, aBottom + 40))
                    val expected1 = Rect(
                        0,
                        max(0, aTop - 20),
                        min(frame.width, aRight + 40),
                        min(frame.height, aBottom + 40),
                    )
                    val s1 = ImageSearchStats()
                    val hit1 = ImageMatcher.findImage(prepA, buffer, clipInput1, TemplateMatchConfig(), s1)
                    check(hit1 != null && hit1.x == aLeft && hit1.y == aTop) { "左/上越界裁剪后命中错误: $hit1；stats=$s1" }
                    check(s1.searchedRegion == expected1) { "左/上裁剪 searchedRegion 错误: ${s1.searchedRegion} vs $expected1" }
                    check(s1.searchedPixels == rectArea(expected1) && s1.hitCount == 1 && s1.parameterError == null) { "左/上裁剪 stats 错误: $s1" }

                    // 右侧越界裁剪（横向宽区域，含目标 A）
                    val clipInput2 = Rect(max(0, aLeft - 20), max(0, aTop - 20), frame.width + 500, min(frame.height, aBottom + 60))
                    val expected2 = Rect(
                        max(0, aLeft - 20),
                        max(0, aTop - 20),
                        frame.width,
                        min(frame.height, aBottom + 60),
                    )
                    val s2 = ImageSearchStats()
                    val hit2 = ImageMatcher.findImage(prepA, buffer, clipInput2, TemplateMatchConfig(), s2)
                    check(hit2 != null && hit2.x == aLeft && hit2.y == aTop) { "右侧越界裁剪后命中错误: $hit2" }
                    check(s2.searchedRegion == expected2) { "右侧裁剪 searchedRegion 错误: ${s2.searchedRegion} vs $expected2" }
                    check(s2.searchedPixels == rectArea(expected2) && s2.hitCount == 1 && s2.parameterError == null) { "右侧裁剪 stats 错误: $s2" }
                    check(s2.searchedPixels == expected2.width().toLong() * expected2.height()) { "右侧裁剪像素数错误: $s2" }

                    flowMetrics["clipInput1"] = "(${clipInput1.left},${clipInput1.top},${clipInput1.right},${clipInput1.bottom})"
                    flowMetrics["clipSearched1"] = "(${expected1.left},${expected1.top},${expected1.right},${expected1.bottom})"
                    flowMetrics["clipSearched1Pixels"] = s1.searchedPixels
                    flowMetrics["clipInput2"] = "(${clipInput2.left},${clipInput2.top},${clipInput2.right},${clipInput2.bottom})"
                    flowMetrics["clipSearched2"] = "(${expected2.left},${expected2.top},${expected2.right},${expected2.bottom})"
                    flowMetrics["clipSearched2Pixels"] = s2.searchedPixels
                    flowMetrics["clip2ElapsedMs"] = s2.elapsedMs
                    "越界 region 裁剪：输入 $clipInput1 裁剪为 $expected1 命中 ($aLeft,$aTop)（searchedPixels=${s1.searchedPixels}）；输入 $clipInput2 裁剪为 $expected2 命中 ($aLeft,$aTop)（searchedPixels=${s2.searchedPixels}，按 stride=${buffer.stride} 读取，未读 padding/越界，elapsed=${"%.3f".format(Locale.US, s2.elapsedMs)}ms）"
                }

                runCheck(flowChecks, "coords_consistent_with_find_color") {
                    // 真实截图帧可能因系统合成/取整出现 ±1 通道偏差（如 #1FA27A -> #20A27A），
                    // 使用每通道容差 2 的 findColor；纹理生成已避开唯一色 ±4，区域内无其他近似色。
                    val aPixel = buffer.argbAt(aLeft, aTop)
                    val aRgb = aPixel and 0xFFFFFF
                    val bPixel = buffer.argbAt(bLeft, bTop)
                    val bRgb = bPixel and 0xFFFFFF
                    flowMetrics["aTopLeftPixel"] = "0x" + Integer.toHexString(aPixel).uppercase(Locale.US)
                    flowMetrics["bTopLeftPixel"] = "0x" + Integer.toHexString(bPixel).uppercase(Locale.US)
                    fun channelDelta(x: Int, y: Int): Int = max(
                        abs(((x shr 16) and 0xFF) - ((y shr 16) and 0xFF)),
                        max(abs(((x shr 8) and 0xFF) - ((y shr 8) and 0xFF)), abs((x and 0xFF) - (y and 0xFF))),
                    )
                    check(channelDelta(aRgb, UNIQUE_A_RGB) <= 2) { "目标 A 左上角像素偏离设计唯一色过大: 0x${Integer.toHexString(aRgb).uppercase(Locale.US)}" }
                    check(channelDelta(bRgb, UNIQUE_B_RGB) <= 2) { "目标 B 左上角像素偏离设计唯一色过大: 0x${Integer.toHexString(bRgb).uppercase(Locale.US)}" }

                    val csA = ColorSearchStats()
                    val colorA = ColorMatcher.findColor(buffer, UNIQUE_A_RGB, regionA, 2, csA)
                    check(colorA != null && colorA.x == aLeft && colorA.y == aTop) { "findColor 目标 A 唯一色命中错误: $colorA" }
                    check(colorA!!.score >= 0.99f && csA.hitCount == 1 && csA.parameterError == null) { "findColor A stats 错误: $csA" }
                    check(hitA != null && colorA.x == hitA.x && colorA.y == hitA.y) {
                        "findImage A (${hitA?.x},${hitA?.y}) 与 findColor A (${colorA.x},${colorA.y}) 坐标不一致"
                    }

                    val csB = ColorSearchStats()
                    val colorB = ColorMatcher.findColor(buffer, UNIQUE_B_RGB, regionB, 2, csB)
                    check(colorB != null && colorB.x == bLeft && colorB.y == bTop) {
                        "findColor 目标 B 唯一色命中错误: $colorB；实际像素(0x${Integer.toHexString(bPixel).uppercase(Locale.US)}) stats=$csB"
                    }
                    check(colorB!!.score >= 0.99f && csB.hitCount == 1 && csB.parameterError == null) { "findColor B stats 错误: $csB" }
                    check(hitB != null && colorB.x == hitB.x && colorB.y == hitB.y) {
                        "findImage B (${hitB?.x},${hitB?.y}) 与 findColor B (${colorB.x},${colorB.y}) 坐标不一致"
                    }

                    flowMetrics["colorAX"] = colorA.x
                    flowMetrics["colorAY"] = colorA.y
                    flowMetrics["colorBX"] = colorB.x
                    flowMetrics["colorBY"] = colorB.y
                    "坐标语义一致：目标 A findImage=(${hitA!!.x},${hitA.y})、findColor(#7A1FA2, tol=2)=(${colorA.x},${colorA.y})，帧像素=0x${Integer.toHexString(aRgb).uppercase(Locale.US)}；目标 B findImage=(${hitB!!.x},${hitB.y})、findColor(#1FA27A, tol=2)=(${colorB.x},${colorB.y})，帧像素=0x${Integer.toHexString(bRgb).uppercase(Locale.US)}（截图通道取整偏差≤1）；两者均返回源图绝对坐标（含 region 偏移后仍为屏幕/源图坐标）"
                }

                runCheck(flowChecks, "repeated_find_image_no_recopy") {
                    val before = pixelCache.snapshot()
                    var acquireNsTotal = 0L
                    var findNsTotal = 0L
                    repeat(5) {
                        val tAcquire = System.nanoTime()
                        val b = pixelCache.acquire(gen, bitmap)
                        acquireNsTotal += System.nanoTime() - tAcquire
                        check(b === buffer) { "同 generation acquire 应返回同一 buffer" }
                        val s = ImageSearchStats()
                        val tFind = System.nanoTime()
                        val hit2 = ImageMatcher.findImage(prepA, b, regionA, TemplateMatchConfig(), s)
                        findNsTotal += System.nanoTime() - tFind
                        check(hit2 != null && hit2.x == aLeft && hit2.y == aTop) { "重复 findImage 结果错误: $hit2" }
                        check(s.hitCount == 1 && s.parameterError == null) { "重复 findImage stats 错误: $s" }
                    }
                    val after = pixelCache.snapshot()
                    check(after.copyCount == before.copyCount) { "重复 findImage 不应新增全量拷贝: $before -> $after" }
                    check(after.reuseCount == before.reuseCount + 5) { "reuseCount 错误: $before -> $after" }
                    check(after.releaseCount == before.releaseCount) { "releaseCount 错误: $before -> $after" }
                    flowMetrics["repeatAcquireCount"] = 5
                    flowMetrics["repeatCopyDelta"] = after.copyCount - before.copyCount
                    flowMetrics["repeatReuseDelta"] = after.reuseCount - before.reuseCount
                    flowMetrics["repeatAcquireAvgNs"] = acquireNsTotal / 5.0
                    flowMetrics["repeatFindAvgMs"] = findNsTotal / 5.0 / 1_000_000.0
                    "同一缓存帧再次 acquire+findImage 5 次：每次返回同一 PixelBuffer 并命中 ($aLeft,$aTop)，copyCount 不变（${after.copyCount}），reuseCount +5（${after.reuseCount}），平均 acquire 复用 ${"%.1f".format(Locale.US, acquireNsTotal / 5.0)}ns、findImage 平均 ${"%.3f".format(Locale.US, findNsTotal / 5.0 / 1_000_000.0)}ms，未重复全量拷贝"
                }

                runCheck(flowChecks, "performance_real_frame_region") {
                    val perfRegion = Rect(max(0, frame.width - 500), max(0, frame.height - 500), frame.width, frame.height)
                    repeat(2) {
                        val warm = ImageSearchStats()
                        val none = ImageMatcher.findImage(prepA, buffer, perfRegion, TemplateMatchConfig(), warm)
                        check(none == null && warm.searchedPixels == 250000L && warm.hitCount == 0) {
                            "真实帧 500x500 无命中区域预热错误: $none $warm"
                        }
                    }
                    var total = 0L
                    var best = Long.MAX_VALUE
                    var lastCandidates = 0L
                    var lastPruned = 0L
                    var lastRefined = 0L
                    repeat(5) {
                        val s = ImageSearchStats()
                        val none = ImageMatcher.findImage(prepA, buffer, perfRegion, TemplateMatchConfig(), s)
                        check(none == null) { "真实帧 500x500 区域不应命中: $none" }
                        check(s.searchedRegion == perfRegion && s.searchedPixels == 250000L && s.hitCount == 0 && s.parameterError == null) {
                            "真实帧 500x500 性能 stats 错误: $s"
                        }
                        total += s.elapsedNanos
                        best = min(best, s.elapsedNanos)
                        lastCandidates = s.coarseCandidates
                        lastPruned = s.pruned
                        lastRefined = s.refinedPositions
                    }
                    val avgMs = total / 5.0 / 1_000_000.0
                    val bestMs = best / 1_000_000.0
                    check(avgMs < 100.0) { "真实帧 500x500 找图平均 ${avgMs}ms 超过 100ms 目标" }
                    flowMetrics["realPerfRegion"] = "(${perfRegion.left},${perfRegion.top},${perfRegion.right},${perfRegion.bottom})"
                    flowMetrics["realPerfAvgMs"] = avgMs
                    flowMetrics["realPerfBestMs"] = bestMs
                    flowMetrics["realPerfSearchedPixels"] = 250000L
                    flowMetrics["realPerfCandidates"] = lastCandidates
                    flowMetrics["realPerfPruned"] = lastPruned
                    flowMetrics["realPerfRefined"] = lastRefined
                    "真实 1264x2800 截图右下角 region=$perfRegion（500x500=250,000 像素，不含目标 A/B）用目标 A 120x90 模板默认 NCC+0.90 无命中 5 次扫描平均 ${"%.2f".format(Locale.US, avgMs)}ms（最佳 ${"%.2f".format(Locale.US, bestMs)}ms）< 100ms，searchedPixels=250000，hitCount=0，coarseCandidates=$lastCandidates，pruned=$lastPruned，refined=$lastRefined"
                }

                mainHandler.postDelayed({ cleanupAfterCallback(buffer, bitmap, gen) }, 80L)
                current?.renderStatus()
            }
        }
    }

    private fun cleanupAfterCallback(buffer: PixelBuffer, frameBitmap: Bitmap, gen: Long) {
        val pixelBefore = pixelCache.snapshot()
        ScreenshotCache.invalidate("t25_flow_end")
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
            val s = ImageSearchStats()
            val e = runCatching {
                ImageMatcher.findImage(preparedA!!, buffer, Rect(0, 0, buffer.width.coerceAtLeast(1), buffer.height.coerceAtLeast(1)), TemplateMatchConfig(), s)
            }.exceptionOrNull()
            val errMsg = e?.message ?: "null"
            check(e is IllegalStateException && errMsg.contains("已释放")) { "已释放 buffer 调用 findImage 应抛 IllegalStateException: $e" }
            check(s.parameterError == errMsg && s.searchedRegion == null && s.searchedPixels == 0L && s.hitCount == 0) {
                "已释放 buffer findImage stats 错误: $s"
            }
            flowFinalRecycled = cacheSnap.recycledCount
            flowMetrics["finalRecycledCount"] = flowFinalRecycled
            flowMetrics["finalPixelCacheCopy"] = pixelSnap.copyCount
            flowMetrics["finalPixelCacheReuse"] = pixelSnap.reuseCount
            flowMetrics["finalPixelCacheRelease"] = pixelSnap.releaseCount
            flowMetrics["frameBitmapRecycled"] = true
            flowMetrics["bufferReleased"] = true
            flowMetrics["releasedBufferFindImageError"] = errMsg
            "收尾 invalidate：旧帧 Bitmap 已回收（recycledCount $flowBaseRecycled→${cacheSnap.recycledCount}），T21 缓存清空；PixelBuffer 释放（releaseCount=${pixelSnap.releaseCount}），findImage 抛 IllegalStateException（$errMsg）且 stats.parameterError 记录、searchedRegion=null、searchedPixels=0；pixelCache copy=${pixelSnap.copyCount}（每帧仅 1 次）/ reuse=${pixelSnap.reuseCount} / release=${pixelSnap.releaseCount}，无泄漏"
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
        val t = flowTargets
        if (t != null) {
            val a = t.getJSONObject("a")
            val b = t.getJSONObject("b")
            lines += "targets: A=(${a.getInt("left")},${a.getInt("top")}) ${a.getInt("width")}x${a.getInt("height")} " +
                "B=(${b.getInt("left")},${b.getInt("top")}) ${b.getInt("width")}x${b.getInt("height")}"
        }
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
            .put("flowTargets", flowTargets ?: JSONObject.NULL)
            .put(
                "pixelCache",
                JSONObject()
                    .put("generation", pc.generation ?: JSONObject.NULL)
                    .put("hasBuffer", pc.hasBuffer)
                    .put("width", pc.width)
                    .put("height", pc.height)
                    .put("copyCount", pc.copyCount)
                    .put("reuseCount", pc.reuseCount)
                    .put("releaseCount", pc.releaseCount),
            )
            .put(
                "screenshotCache",
                JSONObject()
                    .put("generation", c.generation)
                    .put("hasFrame", c.hasFrame)
                    .put("frameCount", c.frameCount)
                    .put("recycledCount", c.recycledCount)
                    .put("invalidateCount", c.invalidateCount)
                    .put("hitCount", c.hitCount)
                    .put("missCount", c.missCount),
            )
            .put(
                "service",
                JSONObject()
                    .put("connected", s.connected)
                    .put("status", s.status.name)
                    .put("connectionCount", s.connectionCount),
            )
            .put("actions", JSONArray(actions.toList()))
            .put(
                "recentLogs",
                JSONArray(
                    AccessibilityLog.recentEntries().map {
                        JSONObject()
                            .put("atElapsedMs", it.atElapsedMs)
                            .put("level", it.level)
                            .put("message", it.message)
                    },
                ),
            )
        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "t25-demo-state.json")
        val tmp = File(dir, "t25-demo-state.json.tmp")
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
