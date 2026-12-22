package com.scriptlite.spike.e2e

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.scriptlite.a11y.AccessibilityNotConnectedException
import com.scriptlite.a11y.AccessibilityScreenshot
import com.scriptlite.a11y.ScriptAccessibilityService
import com.scriptlite.image.ImageMatch
import com.scriptlite.image.TemplateMatchConfig
import com.scriptlite.image.TemplateMatcher
import com.scriptlite.script.QuickJsScriptEngine
import com.scriptlite.script.ScriptEngineConfig
import com.scriptlite.script.ScriptEvaluationException
import com.scriptlite.script.ScriptException
import com.scriptlite.script.ScriptStoppedException
import com.scriptlite.script.ScriptTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * 最小集成门槛验证：无障碍服务（截图） + core-image 找图 + core-script 脚本执行。
 *
 * 流程：
 * 1. 界面以 1:1 像素绘制一个 120x120 的目标图案；
 * 2. 无障碍服务 takeScreenshot 截屏；
 * 3. JS 脚本通过宿主绑定调用 core-image TemplateMatcher（默认 NCC + 0.90）找到目标；
 * 4. 校验脚本返回值与界面实际位置一致（±3px），并验证 core-script 的异常分类/停止/复用；
 * 5. 结果写入外部私有目录 `e2e-result.json` 并在界面显示。
 */
class E2EActivity : Activity() {
    private lateinit var scope: CoroutineScope
    private lateinit var targetView: TargetView
    private lateinit var statusView: TextView
    private var started = false
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        val template = createTargetTemplate()
        targetView = TargetView(this, template)
        statusView = TextView(this).apply {
            text = "E2E 集成门槛运行中…"
            textSize = 15f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(200, 0, 0, 0))
            setPadding(24, 24, 24, 24)
            gravity = Gravity.CENTER
        }
        val root = FrameLayout(this).apply {
            addView(targetView, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ))
            addView(statusView, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ))
        }
        setContentView(root)

        targetView.post {
            if (started) return@post
            started = true
            mainHandler.postDelayed({ runGate() }, 800)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        scope.cancel()
        super.onDestroy()
    }

    private fun runGate() {
        val loc = IntArray(2)
        targetView.getLocationOnScreen(loc)
        val expected = Rect(
            loc[0] + TargetView.TARGET_LEFT,
            loc[1] + TargetView.TARGET_TOP,
            loc[0] + TargetView.TARGET_LEFT + TargetView.TARGET_SIZE,
            loc[1] + TargetView.TARGET_TOP + TargetView.TARGET_SIZE,
        )
        val template = targetView.template
        scope.launch {
            val report = runCatching { executeGate(expected, template) }
                .getOrElse { t -> buildFatalReport(t) }
            val passed = report.optBoolean("passed", false)
            statusView.text = if (passed) {
                "E2E PASS\n无障碍截图 + 找图 + 脚本执行全部通过\n结果已写入外部私有目录 e2e-result.json"
            } else {
                "E2E FAIL\n${report.optString("failureReason", "未知原因")}\n结果已写入外部私有目录 e2e-result.json"
            }
        }
    }

    private suspend fun executeGate(expected: Rect, template: Bitmap): JSONObject = kotlinx.coroutines.withContext(Dispatchers.Default) {
        val report = JSONObject()
        report.put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
        report.put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        report.put("androidSdk", Build.VERSION.SDK_INT)
        report.put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
        val checks = JSONObject()
        val errors = JSONArray()

        // 1. 无障碍服务连接
        var connected = ScriptAccessibilityService.isConnected
        var waited = 0
        while (!connected && waited < 3_000) {
            delay(100)
            waited += 100
            connected = ScriptAccessibilityService.isConnected
        }
        checks.put("serviceConnected", connected)
        if (!connected) {
            errors.put("无障碍服务未连接")
            return@withContext finishReport(report, checks, errors, expected, null)
        }

        // 2. 无障碍截图
        val bitmap: Bitmap = try {
            val t0 = SystemClock.elapsedRealtime()
            val bmp = AccessibilityScreenshot.capture(timeoutMs = 4_000)
            val ms = (SystemClock.elapsedRealtime() - t0).toDouble()
            val shot = JSONObject()
                .put("width", bmp.width)
                .put("height", bmp.height)
                .put("captureMs", round2(ms))
            report.put("screenshot", shot)
            checks.put("screenshotCaptured", true)
            checks.put("screenshotMs", round2(ms))
            bmp
        } catch (t: Throwable) {
            checks.put("screenshotCaptured", false)
            errors.put("截图失败: ${t::class.java.simpleName}: ${t.message}")
            return@withContext finishReport(report, checks, errors, expected, null)
        }

        try {
            val screenW = bitmap.width
            val screenH = bitmap.height
            val margin = 220
            val region = Rect(
                (expected.left - margin).coerceAtLeast(0),
                (expected.top - margin).coerceAtLeast(0),
                (expected.right + margin).coerceAtMost(screenW),
                (expected.bottom + margin).coerceAtMost(screenH),
            )
            report.put("region", JSONArray(listOf(region.left, region.top, region.right, region.bottom)))
            report.put(
                "expected",
                JSONObject()
                    .put("x", expected.left)
                    .put("y", expected.top)
                    .put("width", expected.width())
                    .put("height", expected.height()),
            )
            report.put("templatePx", "${template.width}x${template.height}")

            // 3. core-image 直接找图（默认 NCC + 0.90）
            val prepared = TemplateMatcher.prepare(template)
            val matchT0 = SystemClock.elapsedRealtime()
            val direct = TemplateMatcher.findImage(prepared, bitmap, region, TemplateMatchConfig())
            val matchMs = (SystemClock.elapsedRealtime() - matchT0).toDouble()
            val directOk = direct != null &&
                abs(direct.x - expected.left) <= 3 &&
                abs(direct.y - expected.top) <= 3 &&
                direct.score >= TemplateMatcher.DEFAULT_THRESHOLD
            checks.put("templateDefaultNcc090", directOk)
            checks.put("defaultAlgorithm", TemplateMatcher.DEFAULT_ALGORITHM.name)
            checks.put("defaultThreshold", round4(TemplateMatcher.DEFAULT_THRESHOLD.toDouble()))
            checks.put("templateMatchMs", round2(matchMs))
            report.put(
                "directMatch",
                direct?.let {
                    JSONObject()
                        .put("x", it.x)
                        .put("y", it.y)
                        .put("score", round4(it.score.toDouble()))
                        .put("width", it.width)
                        .put("height", it.height)
                } ?: JSONObject.NULL,
            )
            if (!directOk) errors.put("默认 NCC+0.90 找图未命中或坐标偏差超过 3px: $direct")

            // 4. core-script + 脚本调用宿主 findImage 完成链路
            val engine = QuickJsScriptEngine(ScriptEngineConfig())
            val logs = CopyOnWriteArrayList<String>()
            val scriptBridgeMatch = arrayOfNulls<ImageMatch>(1)
            try {
                checks.put("quickJsVersion", engine.quickJsVersion)
                checks.put("engineDefaultTimeoutMs", engine.config.evaluationTimeoutMillis)
                checks.put("engineDefaultMemoryLimitBytes", engine.config.memoryLimitBytes)

                val basic = engine.evaluateInt("1 + 2")
                checks.put("scriptEvaluateIntOk", basic == 3)
                if (basic != 3) errors.put("脚本 evaluate 1+2 返回 $basic")

                engine.defineFunction("log") { args ->
                    logs += args.joinToString(" ")
                    args.size
                }
                engine.defineFunction("findImage") { args ->
                    val threshold = (args.getOrNull(0) as? Number)?.toFloat() ?: TemplateMatcher.DEFAULT_THRESHOLD
                    val l = (args.getOrNull(1) as? Number)?.toInt() ?: error("findImage 缺少 region.left")
                    val t = (args.getOrNull(2) as? Number)?.toInt() ?: error("findImage 缺少 region.top")
                    val r = (args.getOrNull(3) as? Number)?.toInt() ?: error("findImage 缺少 region.right")
                    val b = (args.getOrNull(4) as? Number)?.toInt() ?: error("findImage 缺少 region.bottom")
                    val config = TemplateMatchConfig(threshold = threshold)
                    val found = TemplateMatcher.findImage(prepared, bitmap, Rect(l, t, r, b), config)
                    scriptBridgeMatch[0] = found
                    if (found == null) {
                        null
                    } else {
                        // 以 JSON 字符串跨 JS 边界，脚本侧 JSON.parse 得到普通对象；
                        // 避免直接依赖 quickjs-kt 对 Kotlin Map 的转换细节。
                        JSONObject()
                            .put("x", found.x)
                            .put("y", found.y)
                            .put("score", found.score.toDouble())
                            .put("width", found.width)
                            .put("height", found.height)
                            .toString()
                    }
                }

                val script = """
                    var raw = findImage(0.9, ${region.left}, ${region.top}, ${region.right}, ${region.bottom});
                    if (raw === null) { throw new Error("target not found"); }
                    var r = JSON.parse(raw);
                    log("match", r.x, r.y, r.score);
                    JSON.stringify({x: r.x, y: r.y, score: r.score, width: r.width, height: r.height});
                """.trimIndent()
                val scriptT0 = SystemClock.elapsedRealtime()
                val resultJson = engine.evaluateString(script, fileName = "e2e.js", timeoutMs = 5_000)
                val scriptMs = (SystemClock.elapsedRealtime() - scriptT0).toDouble()
                report.put("scriptRaw", resultJson)
                report.put("scriptLogs", JSONArray(logs.toList()))
                val result = JSONObject(resultJson)
                val sx = result.getInt("x")
                val sy = result.getInt("y")
                val score = result.getDouble("score")
                val bridgeMatch = scriptBridgeMatch[0]
                val scriptOk = abs(sx - expected.left) <= 3 &&
                    abs(sy - expected.top) <= 3 &&
                    score >= TemplateMatcher.DEFAULT_THRESHOLD &&
                    bridgeMatch != null &&
                    bridgeMatch.x == sx && bridgeMatch.y == sy
                val logOk = logs.any { it.startsWith("match ") }
                checks.put("scriptFindImageOk", scriptOk)
                checks.put("scriptLogOk", logOk)
                checks.put("scriptCostMs", round2(scriptMs))
                report.put(
                    "script",
                    JSONObject()
                        .put("returned", result)
                        .put("logs", JSONArray(logs.toList()))
                        .put("costMs", round2(scriptMs)),
                )
                if (!scriptOk) errors.put("脚本 findImage 命中异常: returned=$result expected=$expected bridge=$bridgeMatch")
                if (!logOk) errors.put("脚本 log 未收到日志: $logs")

                // 5. core-script 异常按类型区分 / stop / 复用
                val timeoutCheck = JSONObject()
                val timeoutT0 = System.nanoTime()
                try {
                    engine.evaluateUnit("while(true){}", timeoutMs = 400)
                    timeoutCheck.put("exceptionType", "none")
                    timeoutCheck.put("ok", false)
                    errors.put("超时脚本未抛异常")
                } catch (t: Throwable) {
                    val elapsed = (System.nanoTime() - timeoutT0) / 1_000_000.0
                    val ok = t is ScriptTimeoutException && elapsed in 250.0..2_000.0
                    timeoutCheck.put("exceptionType", t::class.java.simpleName)
                    timeoutCheck.put("elapsedMs", round2(elapsed))
                    timeoutCheck.put("ok", ok)
                    if (!ok) errors.put("超时异常分类或耗时异常: ${t::class.java.simpleName} ${elapsed}ms")
                }
                checks.put("scriptTimeoutTyped", timeoutCheck)

                val startedSignal = CompletableDeferred<Unit>()
                engine.defineFunction("e2eStarted") {
                    startedSignal.complete(Unit)
                    Unit
                }
                val stopAtNanos = AtomicLong(0L)
                val job = async(Dispatchers.Default) {
                    try {
                        engine.evaluateUnit("e2eStarted(); while(true){}", timeoutMs = 5_000)
                        "none"
                    } catch (t: Throwable) {
                        t
                    }
                }
                withTimeout(2_000) { startedSignal.await() }
                delay(100)
                stopAtNanos.set(System.nanoTime())
                engine.stop()
                val stopResult = withTimeout(2_000) { job.await() }
                val stopElapsed = (System.nanoTime() - stopAtNanos.get()) / 1_000_000.0
                val stopCheck = JSONObject()
                    .put("exceptionType", (stopResult as? Throwable)?.let { it::class.java.simpleName } ?: "none")
                    .put("elapsedMs", round2(stopElapsed))
                    .put("ok", stopResult is ScriptStoppedException && stopElapsed < 500.0)
                checks.put("scriptStopTyped", stopCheck)
                if (!(stopResult is ScriptStoppedException) || stopElapsed >= 500.0) {
                    errors.put("stop 异常分类或耗时异常: $stopResult ${stopElapsed}ms")
                }

                val reuseValue = engine.evaluateInt("6 * 7")
                checks.put("scriptReuseAfterStop", reuseValue == 42)
                if (reuseValue != 42) errors.put("stop 后复用 evaluate(6*7)=$reuseValue")

                val errorCheck = JSONObject()
                try {
                    engine.evaluateUnit("throw new Error('boom')")
                    errorCheck.put("exceptionType", "none")
                    errorCheck.put("ok", false)
                    errors.put("JS 异常未抛出")
                } catch (t: Throwable) {
                    val evaluation = t as? ScriptEvaluationException
                    val ok = evaluation != null
                    errorCheck.put("exceptionType", t::class.java.simpleName)
                    errorCheck.put("lineNumber", evaluation?.lineNumber ?: JSONObject.NULL)
                    errorCheck.put("fileName", evaluation?.fileName ?: JSONObject.NULL)
                    errorCheck.put("ok", ok)
                    if (!ok) errors.put("JS 错误分类或结构化字段异常: ${t::class.java.simpleName}")
                }
                checks.put("scriptJsErrorTyped", errorCheck)

                // 内存上限：默认 8 MiB，触发 OOM 应归类为 ScriptEvaluationException，且引擎仍可复用
                val memoryCheck = JSONObject()
                val memoryBefore = engine.memoryUsedSize
                val memoryStart = System.nanoTime()
                try {
                    engine.evaluateUnit(
                        "let junk = []; while (true) { junk.push('x'.repeat(1024 * 1024)); }",
                        timeoutMs = 3_000,
                    )
                    memoryCheck.put("exceptionType", "none")
                    memoryCheck.put("ok", false)
                    errors.put("内存上限脚本未抛异常")
                } catch (t: Throwable) {
                    val elapsed = (System.nanoTime() - memoryStart) / 1_000_000.0
                    val ok = t is ScriptEvaluationException && elapsed < 2_500.0
                    memoryCheck.put("exceptionType", t::class.java.simpleName)
                    memoryCheck.put("elapsedMs", round2(elapsed))
                    memoryCheck.put("memoryUsedBefore", memoryBefore)
                    memoryCheck.put("memoryUsedAfter", runCatching { engine.memoryUsedSize }.getOrNull() ?: -1L)
                    memoryCheck.put("ok", ok)
                    if (!ok) errors.put("内存 OOM 分类或耗时异常: ${t::class.java.simpleName} ${elapsed}ms")
                }
                checks.put("scriptMemoryLimitTyped", memoryCheck)
                val afterOom = engine.evaluateInt("1 + 1")
                checks.put("scriptReuseAfterOom", afterOom == 2)
                if (afterOom != 2) errors.put("OOM 后复用 evaluate(1+1)=$afterOom")
            } finally {
                engine.close()
            }
            checks.put("engineClosed", engine.isClosed)

            finishReport(report, checks, errors, expected, direct)
        } finally {
            bitmap.recycle()
        }
    }

    private fun finishReport(
        report: JSONObject,
        checks: JSONObject,
        errors: JSONArray,
        expected: Rect,
        direct: ImageMatch?,
    ): JSONObject {
        val keys = checks.keys()
        var allOk = errors.length() == 0
        while (keys.hasNext()) {
            val key = keys.next()
            val value = checks.get(key)
            if (value is Boolean && !value) allOk = false
            if (value is JSONObject && value.has("ok") && !value.optBoolean("ok", false)) allOk = false
        }
        report.put("checks", checks)
        report.put("errors", errors)
        report.put("passed", allOk)
        if (!allOk) {
            report.put("failureReason", if (errors.length() > 0) errors.getString(0) else "存在未通过的检查项")
        }
        report.put("expected", JSONObject().put("x", expected.left).put("y", expected.top))
        if (direct != null) {
            report.put("directMatchSummary", "(${direct.x},${direct.y}) score=${direct.score}")
        }
        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "e2e-result.json")
        file.writeText(report.toString(2) + "\n")
        report.put("reportPath", file.absolutePath)
        return report
    }

    private fun buildFatalReport(t: Throwable): JSONObject {
        val report = JSONObject()
        report.put("passed", false)
        report.put("failureReason", "${t::class.java.simpleName}: ${t.message}")
        report.put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
        report.put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        runCatching {
            val dir = getExternalFilesDir(null) ?: filesDir
            File(dir, "e2e-result.json").writeText(report.toString(2) + "\n")
        }
        return report
    }

    private fun createTargetTemplate(): Bitmap {
        val size = TargetView.TARGET_SIZE
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(20, 32, 64))
        val p = Paint().apply { isAntiAlias = false }
        p.color = Color.rgb(244, 196, 48)
        c.drawRect(8f, 8f, size - 8f, size - 8f, p)
        p.color = Color.rgb(20, 32, 64)
        c.drawRect(18f, 18f, size - 18f, size - 18f, p)
        p.color = Color.rgb(232, 72, 72)
        c.drawCircle(size / 2f, size / 2f, 34f, p)
        p.color = Color.WHITE
        c.drawRect(size / 2f - 8f, 22f, size / 2f + 8f, size - 22f, p)
        c.drawRect(22f, size / 2f - 8f, size - 22f, size / 2f + 8f, p)
        p.color = Color.rgb(46, 196, 182)
        c.drawRect(28f, 28f, 52f, 52f, p)
        c.drawRect(size - 52f, size - 52f, size - 28f, size - 28f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 6f
        p.color = Color.rgb(255, 140, 0)
        c.drawCircle(size / 2f, size / 2f, 50f, p)
        return bmp
    }

    private fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0
    private fun round4(v: Double): Double = Math.round(v * 10_000.0) / 10_000.0

    private class TargetView(
        context: Activity,
        val template: Bitmap,
    ) : View(context) {
        companion object {
            const val TARGET_SIZE = 120
            const val TARGET_LEFT = 160
            const val TARGET_TOP = 420
        }

        init {
            // 软件绘制，保证目标 Bitmap 以 1:1 像素写入界面，避免硬件缩放/滤镜误差。
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.rgb(18, 24, 38))
            canvas.drawBitmap(template, TARGET_LEFT.toFloat(), TARGET_TOP.toFloat(), null)
        }
    }
}
