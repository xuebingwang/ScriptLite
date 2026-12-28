package com.scriptlite.app

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.scriptlite.script.QuickJsScriptEngine
import com.scriptlite.script.ScriptEngineConfig
import com.scriptlite.script.ScriptException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections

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
        private const val PREVIEW_LINES = 60
        private const val TIMEOUT_MS = 20_000L
    }

    private lateinit var statusText: TextView
    private lateinit var logText: TextView
    private lateinit var runButton: TextView
    private lateinit var stopButton: TextView
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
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
        buildUi(file)
    }

    override fun onDestroy() {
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
                addView(bodyText("路径：${file.absolutePath}", secondary = true))
                addView(bodyText("大小：${LocalLibrary.formatSize(file.length())}", secondary = true))
                addView(bodyText("修改时间：${LocalLibrary.formatTime(file.lastModified())}", secondary = true))
            },
        )

        val source = LocalLibrary.readText(file)
        val preview = source.lineSequence().take(PREVIEW_LINES).joinToString("\n")
        val truncated = source.lineSequence().count() > PREVIEW_LINES
        page.addView(
            card().apply {
                addView(sectionTitle("内容预览"))
                addView(View(this@ScriptDetailActivity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) })
                addView(
                    bodyText(
                        if (preview.isBlank()) "（空文件）" else preview + if (truncated) "\n…（仅预览前 $PREVIEW_LINES 行）" else "",
                        secondary = true,
                    ).apply { typeface = Typeface.MONOSPACE },
                )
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
        }
        page.addView(logText)

        runButton = horizontalButton("执行脚本", primary = true) { runScript(file) }.apply {
            id = R.id.script_detail_run
            contentDescription = "执行脚本按钮"
        }
        page.addView(runButton)
        stopButton = horizontalButton("停止脚本", primary = false) { requestStop() }.apply {
            id = R.id.script_detail_stop
            contentDescription = "停止脚本按钮"
            isEnabled = false
            alpha = 0.5f
        }
        page.addView(stopButton)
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

    private fun runScript(file: File) {
        if (running) return
        running = true
        engineRef = null
        runButton.isEnabled = false
        runButton.alpha = 0.6f
        stopButton.isEnabled = true
        stopButton.alpha = 1f
        statusText.text = "状态：准备截图帧…"
        logText.text = "日志：-"

        val source = LocalLibrary.readText(file)
        val logs = Collections.synchronizedList(mutableListOf<String>())

        // 追加 `void 0` 保证脚本完成值为 undefined，使 evaluate<Unit> 稳定成功
        // （否则脚本最后一个表达式的返回值会触发 long -> Unit 转换失败）。
        val runnableSource = source + "\n;void 0;\n"

        scope.launch {
            val host = ScriptHost(this@ScriptDetailActivity) { message -> logs += message }
            var statusLine = "状态：执行失败（未知错误）"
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
                        "状态：执行失败（${e::class.simpleName}）：${e.message}"
                    } catch (t: Throwable) {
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
            statusText.text = statusLine
            logText.text = if (logs.isEmpty()) {
                "日志：（脚本没有输出日志）"
            } else {
                "日志：\n" + logs.joinToString("\n")
            }
            running = false
            runButton.isEnabled = true
            runButton.alpha = 1f
            stopButton.isEnabled = false
            stopButton.alpha = 0.5f
        }
    }

    /** T26/T42/T54：用户点击“停止脚本”，向当前引擎发出 stop 信号（等待/延时类 API 在 50ms 分片内快速退出）。 */
    private fun requestStop() {
        if (!running) return
        statusText.text = "状态：正在停止…"
        stopButton.isEnabled = false
        stopButton.alpha = 0.5f
        engineRef?.stop()
    }
}
