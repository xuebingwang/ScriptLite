package com.scriptlite.app

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.scriptlite.script.QuickJsScriptEngine
import com.scriptlite.script.ScriptEngineConfig
import com.scriptlite.script.ScriptEvaluationException
import com.scriptlite.script.ScriptException
import com.scriptlite.script.ScriptStoppedException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * M2/M3 脚本详情 / 执行入口：展示本地脚本文件信息与内容预览，并可直接执行。
 *
 * 执行复用 `core-script` 的 [QuickJsScriptEngine]（suspend API + 后台求值），
 * 宿主能力由 [ScriptHost] 注入（`log` / `isConnected` / `capture` / `findImage` /
 * `findImageJson` / `findColor` / `findMultiColor` / `waitColor` / `waitMultiColor` /
 * `waitImage` / `findNodes` / `exists` / `waitExist` / `click` / `swipe` / `longPress` /
 * `sleep`），节点句柄提供 `.refresh()`/`.isStale()`/`.click()`/`.setText()`，
 * 从而把脚本执行、模板匹配、多点找色、等待/延时与无障碍能力串成可用调用链（M3/T24/T26/T31/T32/T42）。
 */
class ScriptDetailActivity : Activity() {

    companion object {
        const val EXTRA_PATH = "script_path"
        const val EXTRA_AUTO_RUN = "auto_run"
        private const val PREVIEW_LINES = 60
        private const val TIMEOUT_MS = 20_000L
    }

    private lateinit var statusText: TextView
    private lateinit var logText: TextView
    private lateinit var runButton: TextView
    private lateinit var stopButton: TextView
    private lateinit var clearLogButton: TextView
    private var activeFile: File? = null
    private var pathText: TextView? = null
    private var sizeText: TextView? = null
    private var timeText: TextView? = null
    private var previewText: TextView? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val renderScheduled = AtomicBoolean(false)
    private var activeLogBuffer = ScriptLogBuffer()
    @Volatile
    private var currentRunId = 0
    @Volatile
    private var stopRequestCount = 0
    @Volatile
    private var firstStopRequestedAtMs = -1L
    private var logCleared = false
    private var scriptFinished = false
    @Volatile
    private var running = false
    @Volatile
    private var engineRef: QuickJsScriptEngine? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val file = intent.getStringExtra(EXTRA_PATH)?.let { File(it) }
        if (file == null || !file.isFile || !LocalLibrary.isUnderRoots(this, file)) {
            buildMessage("脚本文件无效或不在本地脚本目录内")
            return
        }
        activeFile = file
        buildUi(file)
        if (intent.getBooleanExtra(EXTRA_AUTO_RUN, false)) {
            runScript(file)
        }
    }

    override fun onResume() {
        super.onResume()
        val file = activeFile ?: return
        if (previewText != null && file.isFile) {
            refreshFileInfo(file)
            refreshPreview(file)
        }
    }

    override fun onDestroy() {
        currentRunId++
        mainHandler.removeCallbacksAndMessages(null)
        scope.cancel()
        super.onDestroy()
    }

    private fun buildMessage(message: String) {
        setContentView(
            ScrollView(this).apply {
                isFillViewport = true
                setBackgroundColor(Palette.background)
                addView(
                    verticalPage().apply {
                        addView(pageTitle("脚本详情"))
                        addView(emptyCard(title = "无法打开脚本", detail = message))
                    },
                )
            },
        )
    }

    private fun buildUi(file: File) {
        val page = verticalPage()

        page.addView(pageTitle(file.name))

        page.addView(
            card().apply {
                addView(sectionTitle("文件信息"))
                addView(View(this@ScriptDetailActivity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) })
                pathText = bodyText("", secondary = true).also { addView(it) }
                sizeText = bodyText("", secondary = true).also { addView(it) }
                timeText = bodyText("", secondary = true).also { addView(it) }
                refreshFileInfo(file)
            },
        )

        page.addView(
            card().apply {
                addView(sectionTitle("内容预览"))
                addView(View(this@ScriptDetailActivity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) })
                previewText = bodyText("", secondary = true).apply { typeface = Typeface.MONOSPACE }.also { addView(it) }
                refreshPreview(file)
            },
        )

        statusText = bodyText("状态：尚未执行", secondary = true).apply {
            id = R.id.script_detail_status
            contentDescription = "脚本执行状态"
        }
        page.addView(statusText)

        logText = bodyText("日志：-", secondary = true).apply {
            id = R.id.script_detail_log
            contentDescription = "脚本执行日志"
            typeface = Typeface.MONOSPACE
            // T54/T55：固定高度可滚动日志面板，实时追加不会挤压下方执行/停止按钮；
            // 大日志文本仍完整保留在节点中，由 ScriptLogBuffer 做上限保护。
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(240),
            )
            movementMethod = ScrollingMovementMethod()
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(Palette.background)
        }
        page.addView(logText)

        clearLogButton = horizontalButton("清空日志", primary = false) { clearLogs() }.apply {
            id = R.id.script_detail_log_clear
            contentDescription = "清空日志按钮"
        }
        page.addView(clearLogButton)

        runButton = horizontalButton("执行脚本", primary = true) { runScript(file) }.apply {
            id = R.id.script_detail_run
            contentDescription = "执行脚本按钮"
        }
        page.addView(runButton)
        stopButton = horizontalButton("停止脚本", primary = false) { requestStop() }.apply {
            id = R.id.script_detail_stop
            contentDescription = "停止脚本按钮"
            // T54：始终可点击，便于重复 stop 与脚本结束后的 stop 请求可观测（未执行时忽略）。
            alpha = 0.5f
        }
        page.addView(stopButton)
        page.addView(
            horizontalButton("编辑脚本", primary = false) {
                startActivity(
                    Intent(this@ScriptDetailActivity, ScriptEditorActivity::class.java)
                        .putExtra(ScriptEditorActivity.EXTRA_PATH, file.absolutePath),
                )
            }.apply {
                id = R.id.script_detail_edit
                contentDescription = "编辑脚本按钮"
            },
        )
        page.addView(
            horizontalButton("返回", primary = false) { finish() }.apply {
                id = R.id.script_detail_back
                contentDescription = "返回按钮"
            },
        )

        setContentView(
            ScrollView(this).apply {
                isFillViewport = true
                setBackgroundColor(Palette.background)
                addView(page)
            },
        )
    }

    /** T61：从编辑器返回后刷新文件信息与内容预览，保持详情与磁盘一致。 */
    private fun refreshFileInfo(file: File) {
        pathText?.text = "路径：${file.absolutePath}"
        sizeText?.text = "大小：${LocalLibrary.formatSize(file.length())}"
        timeText?.text = "修改时间：${LocalLibrary.formatTime(file.lastModified())}"
    }

    private fun refreshPreview(file: File) {
        val source = LocalLibrary.readText(file)
        val preview = source.lineSequence().take(PREVIEW_LINES).joinToString("\n")
        val truncated = source.lineSequence().count() > PREVIEW_LINES
        previewText?.text =
            if (preview.isBlank()) "（空文件）" else preview + if (truncated) "\n…（仅预览前 $PREVIEW_LINES 行）" else ""
    }

    private fun runScript(file: File) {
        if (running) return
        running = true
        engineRef = null
        stopRequestCount = 0
        firstStopRequestedAtMs = -1L
        val runId = ++currentRunId
        val buffer = ScriptLogBuffer()
        activeLogBuffer = buffer
        logCleared = false
        scriptFinished = false
        runButton.isEnabled = false
        runButton.alpha = 0.6f
        stopButton.alpha = 1f
        statusText.text = "状态：准备截图帧…"
        logText.text = "日志：-"

        val source = LocalLibrary.readText(file)

        // 追加 `void 0` 保证脚本完成值为 undefined，使 evaluate<Unit> 稳定成功
        // （否则脚本最后一个表达式的返回值会触发 long -> Unit 转换失败）。
        val runnableSource = source + "\n;void 0;\n"

        scope.launch {
            val host = ScriptHost(applicationContext) { entry ->
                // T55：日志按回调顺序先进入线程安全有界缓冲，再在主线程增量刷新 UI。
                buffer.append(entry)
                scheduleLogRender(runId, buffer)
            }
            var statusLine = "状态：执行失败（未知错误）"
            var stoppedByUser = false
            try {
                // 脚本求值必须在后台线程：quickjs-kt 的 evaluate 在调用者协程上下文执行，
                // 而宿主绑定会等待投递到主线程的截图/手势回调，若在主线程求值会互相等待导致超时。
                statusLine = withContext(Dispatchers.Default) {
                    val engine = QuickJsScriptEngine(
                        ScriptEngineConfig(evaluationTimeoutMillis = TIMEOUT_MS),
                        apiWhitelist = ScriptHost.API_WHITELIST,
                    )
                    engineRef = engine
                    var beginError: String? = null
                    try {
                        // 1) 取一帧截图并复制为 PixelBuffer（服务未连接时立即返回错误，不阻塞）
                        beginError = host.begin()
                        // 2) 注入宿主绑定 + JS 前导（把 __sl_* 包装成脚本可见 API，并隐藏内部绑定）
                        host.bind(engine)
                        engine.evaluateUnit(ScriptHost.PRELUDE, fileName = "prelude.js", timeoutMs = TIMEOUT_MS)
                        // 3) 引擎层封存沙箱：移除内部绑定、拦截危险全局、校验公共 API 白名单
                        engine.sealSandbox()
                        // 4) 执行用户脚本
                        engine.evaluateUnit(runnableSource, fileName = file.name, timeoutMs = TIMEOUT_MS)
                        if (beginError == null) {
                            "状态：执行完成（超时上限 ${TIMEOUT_MS}ms）"
                        } else {
                            "状态：执行完成（超时上限 ${TIMEOUT_MS}ms）\n提示：截图帧不可用（$beginError）"
                        }
                    } catch (e: ScriptException) {
                        stoppedByUser = e is ScriptStoppedException
                        host.logError(exceptionLogSummary(e))
                        formatExceptionStatus(e)
                    } catch (t: Throwable) {
                        host.logError(exceptionLogSummary(t))
                        "状态：执行失败（${t::class.simpleName}）：${t.message}"
                    } finally {
                        engineRef = null
                        runCatching { host.end() }
                        runCatching { engine.close() }
                    }
                }
            } catch (t: Throwable) {
                statusLine = "状态：执行失败（${t::class.simpleName}）：${t.message}"
            }
            if (stoppedByUser && stopRequestCount > 0) {
                val responseMs = if (firstStopRequestedAtMs > 0L) {
                    (System.currentTimeMillis() - firstStopRequestedAtMs).coerceAtLeast(0L)
                } else {
                    -1L
                }
                statusLine += "（stop 请求 ${stopRequestCount} 次，响应耗时 ${responseMs}ms）"
            }
            statusText.text = statusLine
            scriptFinished = true
            // 结束时兜底刷新一次，确保异常/停止路径下日志不丢。
            renderLogs(runId, buffer)
            running = false
            runButton.isEnabled = true
            runButton.alpha = 1f
            stopButton.alpha = 0.5f
        }
    }

    private fun scheduleLogRender(runId: Int, buffer: ScriptLogBuffer) {
        if (runId != currentRunId) return
        if (!renderScheduled.compareAndSet(false, true)) return
        mainHandler.post {
            renderScheduled.set(false)
            if (runId != currentRunId) return@post
            renderLogs(runId, buffer)
        }
    }

    private fun renderLogs(runId: Int = currentRunId, buffer: ScriptLogBuffer = activeLogBuffer) {
        if (runId != currentRunId) return
        val snapshot = buffer.snapshot()
        if (snapshot.entries.isEmpty()) {
            logText.text = when {
                logCleared -> "日志：（已清空）"
                scriptFinished -> "日志：（脚本没有输出日志）"
                else -> "日志：-"
            }
            return
        }
        val text = buildString {
            append("日志：\n")
            snapshot.entries.forEachIndexed { index, entry ->
                if (index > 0) append('\n')
                append(entry.formatLine())
            }
            if (snapshot.droppedCount > 0) {
                append("\n…（日志超过上限，已省略最旧 ${snapshot.droppedCount} 条）")
            }
            if (snapshot.truncatedEntries > 0) {
                append("\n…（${snapshot.truncatedEntries} 条超长日志已截断）")
            }
        }
        logText.text = text
    }

    /** T55：清空当前日志缓冲与展示；不影响正在执行的脚本，后续日志继续实时追加。 */
    private fun clearLogs() {
        activeLogBuffer.clear()
        logCleared = true
        renderLogs()
    }

    private fun formatExceptionStatus(e: ScriptException): String {
        if (e is ScriptEvaluationException) {
            val file = e.fileName ?: "未知"
            val line = e.lineNumber?.toString() ?: "未知"
            val column = e.columnNumber?.toString() ?: "未知"
            val stack = e.stack?.trim()?.takeIf { it.isNotEmpty() } ?: "（无堆栈）"
            return "状态：执行失败（ScriptEvaluationException）：${e.message}\n" +
                "文件：$file  行：$line  列：$column\n" +
                "堆栈：\n$stack"
        }
        return "状态：执行失败（${e::class.simpleName}）：${e.message}"
    }

    private fun exceptionLogSummary(t: Throwable): String {
        val eval = t as? ScriptEvaluationException
        val loc = if (eval != null) {
            " file=${eval.fileName ?: "unknown"} line=${eval.lineNumber ?: -1} column=${eval.columnNumber ?: -1}"
        } else {
            ""
        }
        val stackSummary = (eval?.stack ?: t.stackTraceToString())
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(6)
            .joinToString(" | ")
        return "脚本异常 ${t::class.simpleName}: ${t.message}$loc stack=$stackSummary"
    }

    /**
     * T26/T42/T54：用户点击“停止脚本”，向当前引擎发出 stop 信号（等待/延时类 API 在 50ms 分片内快速退出）。
     * 重复点击会再次调用幂等的 `engine.stop()` 并在状态中显示累计请求次数；脚本结束后点击只提示忽略，不崩溃。
     */
    private fun requestStop() {
        if (!running) {
            statusText.text = "状态：未在执行（忽略停止请求）"
            return
        }
        if (stopRequestCount == 0) {
            firstStopRequestedAtMs = System.currentTimeMillis()
        }
        stopRequestCount++
        statusText.text = "状态：正在停止…（stop 请求 $stopRequestCount 次）"
        engineRef?.stop()
    }
}
