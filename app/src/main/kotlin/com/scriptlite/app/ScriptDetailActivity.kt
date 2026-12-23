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
import java.io.File
import java.util.Collections

/**
 * M2 脚本详情 / 执行入口：展示本地脚本文件信息与内容预览，并可直接执行。
 *
 * 执行复用 `core-script` 的 [QuickJsScriptEngine]（suspend API + 主线程回调），
 * 只提供最小宿主绑定 `log(...)`；选择器/图色/操作等完整 API 桥属于 T52。
 */
class ScriptDetailActivity : Activity() {

    companion object {
        const val EXTRA_PATH = "script_path"
        private const val PREVIEW_LINES = 60
        private const val TIMEOUT_MS = 5_000L
    }

    private lateinit var statusText: TextView
    private lateinit var logText: TextView
    private lateinit var runButton: TextView
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile
    private var running = false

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

        statusText = bodyText("状态：尚未执行", secondary = true)
        page.addView(statusText)

        logText = bodyText("日志：-", secondary = true).apply { typeface = Typeface.MONOSPACE }
        page.addView(logText)

        runButton = horizontalButton("执行脚本", primary = true) { runScript(file) }
        page.addView(runButton)
        page.addView(horizontalButton("返回", primary = false) { finish() })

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
        runButton.isEnabled = false
        runButton.alpha = 0.6f
        statusText.text = "状态：执行中…"
        logText.text = "日志：-"

        val source = LocalLibrary.readText(file)
        val logs = Collections.synchronizedList(mutableListOf<String>())

        // 追加 `void 0` 保证脚本完成值为 undefined，使 evaluate<Unit> 稳定成功
        // （否则脚本最后一个表达式的返回值会触发 long -> Unit 转换失败）。
        val runnableSource = source + "\n;void 0;\n"

        scope.launch {
            val engine = QuickJsScriptEngine(ScriptEngineConfig(evaluationTimeoutMillis = TIMEOUT_MS))
            engine.defineFunction("log") { args ->
                logs += args.joinToString(" ") { it?.toString() ?: "null" }
                args.size
            }
            try {
                engine.evaluateUnit(runnableSource, fileName = file.name, timeoutMs = TIMEOUT_MS)
                statusText.text = "状态：执行完成（超时上限 ${TIMEOUT_MS}ms）"
            } catch (e: ScriptException) {
                statusText.text = "状态：执行失败（${e::class.simpleName}）：${e.message}"
            } catch (t: Throwable) {
                statusText.text = "状态：执行失败（${t::class.simpleName}）：${t.message}"
            } finally {
                runCatching { engine.close() }
                logText.text = if (logs.isEmpty()) {
                    "日志：（脚本没有输出日志）"
                } else {
                    "日志：\n" + logs.joinToString("\n")
                }
                running = false
                runButton.isEnabled = true
                runButton.alpha = 1f
            }
        }
    }
}
