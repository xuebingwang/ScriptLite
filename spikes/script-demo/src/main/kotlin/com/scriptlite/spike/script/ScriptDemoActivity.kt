package com.scriptlite.spike.script

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.scriptlite.script.QuickJsScriptEngine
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Spike C（core-script 最小脚本执行接入）：在 app 调用链中用 [QuickJsScriptEngine] 跑最小闭环：
 * 宿主函数绑定（log/hostAdd/hostPackage）+ 基础求值 + stop + timeout + JS 错误/OOM 分类 + 协程取消 + 复用 +
 * close 后 ScriptEngineClosedException；结果导出 `script-demo-state.json`。
 */
class ScriptDemoActivity : Activity() {
    companion object {
        private const val TAG = "ScriptDemo"
        const val ACTION_EXTRA = "script_action"
        private val results = JSONObject()
        private val logs = CopyOnWriteArrayList<String>()

        @Volatile
        private var done = false

        @Volatile
        private var passed = false

        @Volatile
        private var running = false

        private var lastError: String? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var scrollView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var resultsView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        handleAction(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!handleAction(intent)) render()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 251))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "core-script 最小脚本执行闭环（Spike C）"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(24, 32, 48))
        })
        root.addView(button("运行全部脚本用例") { runAll() })
        root.addView(button("刷新状态") { render() })
        statusView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(24, 32, 48))
            setPadding(0, dp(8), 0, dp(4))
        }
        resultsView = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(24, 32, 48))
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(statusView)
        root.addView(resultsView)
        scrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scrollView)
    }

    private fun handleAction(intent: Intent?): Boolean {
        val action = intent?.getStringExtra(ACTION_EXTRA) ?: "run_all"
        when (action) {
            "run_all" -> {
                if (!running) runAll() else render()
            }
            "refresh" -> render()
            "scroll_top" -> {
                scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
                render()
            }
            "scroll_bottom" -> {
                scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
                render()
            }
            else -> render()
        }
        return true
    }

    private fun runAll() {
        if (running) return
        running = true
        done = false
        passed = false
        lastError = null
        val oldKeys = mutableListOf<String>()
        synchronized(results) { results.keys().forEach { oldKeys += it } }
        synchronized(results) { oldKeys.forEach { results.remove(it) } }
        logs.clear()
        render()
        scope.launch {
            try {
                val report = withContext(Dispatchers.Default) { executeAll() }
                synchronized(results) {
                    val old = mutableListOf<String>()
                    results.keys().forEach { old += it }
                    old.forEach { results.remove(it) }
                    report.keys().forEach { key -> results.put(key, report.get(key)) }
                }
                passed = report.optBoolean("allChecksPass", false)
            } catch (t: Throwable) {
                lastError = "${t::class.java.simpleName}: ${t.message}"
                Log.e(TAG, "runAll fatal", t)
            } finally {
                running = false
                done = true
                render()
            }
        }
    }

    private suspend fun executeAll(): JSONObject = coroutineScope {
        val out = JSONObject()
        val engine = QuickJsScriptEngine(ScriptEngineConfig())
        try {
            out.put("quickJsVersion", engine.quickJsVersion)
            out.put("defaultTimeoutMs", engine.config.evaluationTimeoutMillis)
            out.put("defaultMemoryLimitBytes", engine.config.memoryLimitBytes)
            out.put("engineMemoryBefore", engine.memoryUsedSize)

            // 1. 宿主函数绑定 + 基础求值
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
                    .put("isScriptCancelledException", cancelThrowable is com.scriptlite.script.ScriptCancelledException),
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
        val checks = JSONObject()
            .put("basicInt", basic.optInt("int") == 3)
            .put("basicDouble", kotlin.math.abs(basic.optDouble("double") - 3.75) < 1e-9)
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
        val keys = checks.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (checks.optBoolean(key, false) != true) allOk = false
        }
        out.put("checks", checks)
        out.put("allChecksPass", allOk)
        out
    }

    private fun render() {
        if (!::statusView.isInitialized) return
        statusView.text = "运行中=$running 完成=$done 通过=$passed 错误=${lastError ?: "none"}"
        resultsView.text = synchronized(results) { results.toString(2) }
        runCatching { writeState() }.onFailure { Log.e(TAG, "write state failed", it) }
    }

    private fun writeState() {
        val json = JSONObject()
            .put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
            .put("running", running)
            .put("done", done)
            .put("passed", passed)
            .put("lastError", lastError ?: JSONObject.NULL)
            .put("results", synchronized(results) { JSONObject(results.toString()) })
            .put("logs", JSONArray(logs.toList()))
        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "script-demo-state.json")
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
