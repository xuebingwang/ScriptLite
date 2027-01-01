package com.scriptlite.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.scriptlite.editor.EditorAssets
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * T61 WebView 脚本编辑器：
 *
 * - WebView 加载 `feature-editor` 内置的本地 `editor.html`，编辑区为 `<textarea>`，
 *   带 JS 语法高亮叠层（关键字/字符串/注释/数字/内置 API）；
 * - 原生工具栏提供“新建脚本 / 打开脚本 / 保存脚本 / 重命名 / 保存并运行 / 返回”，
 *   脚本名称由原生输入框 [script_editor_name] 提供，便于精确输入与错误提示；
 * - `ScriptBridge` 通过 `addJavascriptInterface` 暴露 `save(name, content)`、`run(name)`、
 *   `stop()`、`getScripts()`，保存统一走 [ScriptStore]（原子写入 + 路径穿越拒绝）；
 * - 保存/打开内容与磁盘 UTF-8 正文逐字符一致；“保存并运行”复用 [ScriptDetailActivity]
 *   的统一执行入口与既有日志面板（不新增第二套执行/日志实现）。
 */
class ScriptEditorActivity : Activity() {

    companion object {
        const val EXTRA_PATH = "script_editor_path"
        private val EDITOR_READY_EXPRESSION =
            "(function(){return !!(window.ScriptLiteEditor && window.ScriptLiteEditor.isReady);})()"
        private val EDITOR_GET_VALUE_EXPRESSION =
            "(function(){return (window.ScriptLiteEditor && window.ScriptLiteEditor.isReady) ? window.ScriptLiteEditor.getValue() : '';})()"
    }

    private lateinit var nameInput: EditText
    private lateinit var statusText: TextView
    private lateinit var webView: WebView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentFile: File? = null
    private var editorReady = false
    private var dirty = false
    private var pendingLoadContent: String? = null
    private var pendingLoadStatus: String? = null
    private var pendingIdleStatus: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialPath = intent.getStringExtra(EXTRA_PATH)
        buildUi()
        setupWebView()

        val initialFile = initialPath?.let { File(it) }
        if (initialFile != null) {
            runCatching {
                if (!ScriptStore.isEditableScript(this, initialFile)) {
                    throw IllegalArgumentException("脚本文件无效或不在本地 scripts/ 目录内")
                }
                val content = ScriptStore.readScript(this, initialFile)
                currentFile = initialFile.canonicalFile
                nameInput.setText(initialFile.name)
                dirty = false
                pendingLoadContent = content
                pendingLoadStatus = "状态：已打开 ${initialFile.name}（${content.length} 字符）"
                setStatus("状态：正在加载 ${initialFile.name}…")
            }.onFailure { error ->
                setStatus("错误：${error.message ?: error.javaClass.simpleName}")
            }
        } else {
            nameInput.setText(ScriptStore.DEFAULT_NEW_NAME)
            pendingIdleStatus = "状态：新建脚本（尚未保存）"
            setStatus("状态：正在加载编辑器…")
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        runCatching {
            webView.stopLoading()
            webView.removeJavascriptInterface("ScriptBridge")
            webView.destroy()
        }
        super.onDestroy()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(12))
            setBackgroundColor(Palette.background)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            backButton(
                onClick = { handleBack() },
                id = R.id.script_editor_back,
                contentDescription = "返回按钮",
            ),
        )
        header.addView(
            pageTitle("脚本编辑器").apply {
                textSize = 22f
                setPadding(dp(10), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        root.addView(header)
        root.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) })

        root.addView(bodyText("脚本名称", secondary = true).apply { textSize = 12f })
        root.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(4)) })
        nameInput = EditText(this).apply {
            id = R.id.script_editor_name
            contentDescription = "脚本名称输入框"
            hint = "脚本名（如 demo.js）"
            textSize = 14f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Palette.textPrimary)
            setHintTextColor(Palette.textSecondary)
            background = inputBackground()
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(
            nameInput,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        statusText = bodyText("", secondary = true).apply {
            id = R.id.script_editor_status
            contentDescription = "编辑器状态"
            textSize = 12f
            setTextColor(Palette.textPrimary)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = roundedBackground(Palette.surfaceAlt, 10, Palette.divider, 1)
        }
        root.addView(
            statusText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        row1.addView(
            actionButton("新建脚本", R.id.script_editor_new, "新建脚本按钮", primary = false) {
                confirmDiscardIfDirty { performNewScript() }
            },
            weightedButtonParams(0),
        )
        row1.addView(
            actionButton("打开脚本", R.id.script_editor_open, "打开脚本按钮", primary = false) {
                showOpenDialog()
            },
            weightedButtonParams(6),
        )
        row1.addView(
            actionButton("保存脚本", R.id.script_editor_save, "保存脚本按钮", primary = true) {
                saveWithFeedback {}
            },
            weightedButtonParams(6),
        )
        root.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        row2.addView(
            actionButton("重命名", R.id.script_editor_rename, "重命名脚本按钮", primary = false) {
                renameWithFeedback()
            },
            weightedButtonParams(0),
        )
        row2.addView(
            actionButton("保存并运行", R.id.script_editor_run, "保存并运行按钮", primary = true) {
                saveWithFeedback { file -> openDetailAndRun(file) }
            },
            weightedButtonParams(6),
        )
        root.addView(row2)
        root.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(10)) })

        webView = WebView(this).apply {
            id = R.id.script_editor_webview
            contentDescription = "WebView 脚本编辑器"
            setBackgroundColor(Color.WHITE)
        }
        val editorContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            background = roundedBackground(Palette.surface, 12, Palette.divider, 1)
            setPadding(dp(1), dp(1), dp(1), dp(1))
            clipRounded(this, 12)
            addView(
                webView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        root.addView(
            editorContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
        setContentView(root)
    }

    private fun actionButton(
        label: String,
        id: Int,
        description: String,
        primary: Boolean,
        onClick: () -> Unit,
    ): TextView = styledButton(label, if (primary) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY, onClick).apply {
        this.id = id
        contentDescription = description
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(4), dp(8), dp(4), dp(8))
    }

    private fun weightedButtonParams(startMarginDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (startMarginDp > 0) marginStart = dp(startMarginDp)
        }

    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportZoom(false)
            builtInZoomControls = false
            textZoom = 100
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean = true
        }
        webView.addJavascriptInterface(ScriptBridge(), "ScriptBridge")

        val html = runCatching { EditorAssets.load(this) }.getOrElse { error ->
            setStatus("错误：无法加载编辑器资源：${error.message ?: error.javaClass.simpleName}")
            ""
        }
        if (html.isNotEmpty()) {
            webView.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "UTF-8", null)
        }
    }

    private inner class ScriptBridge {
        @JavascriptInterface
        fun onEditorReady() {
            mainHandler.post { handleEditorReady() }
        }

        @JavascriptInterface
        fun onEditorInput(length: Int) {
            mainHandler.post {
                dirty = true
                setStatus("状态：未保存修改（$length 字符）")
            }
        }

        @JavascriptInterface
        fun save(name: String, content: String): String = callOnMain {
            runCatching {
                val current = currentFile
                val file = if (current != null && name.trim() == current.name) {
                    ScriptStore.saveScript(this@ScriptEditorActivity, current, content)
                } else {
                    ScriptStore.saveNamedScript(this@ScriptEditorActivity, name, content)
                }
                currentFile = file
                nameInput.setText(file.name)
                dirty = false
                setStatus("状态：已保存 ${file.name}（${content.length} 字符）")
                "OK:${file.name}"
            }.getOrElse { "ERROR:${it.message ?: it.javaClass.simpleName}" }
        }

        @JavascriptInterface
        fun run(name: String): String = callOnMain {
            val file = currentFile
            when {
                file == null -> "ERROR:尚未保存脚本"
                dirty -> "ERROR:存在未保存修改"
                else -> {
                    openDetailAndRun(file)
                    "OK:${file.absolutePath}"
                }
            }
        }

        @JavascriptInterface
        fun stop(): String = callOnMain {
            // 停止复用 ScriptDetailActivity 的统一执行入口与日志面板，编辑器不维护第二套运行状态。
            "OK: 请在脚本详情页使用停止按钮"
        }

        @JavascriptInterface
        fun getScripts(): String = callOnMain {
            val names = JSONArray()
            LocalLibrary.scanScripts(this@ScriptEditorActivity).forEach { names.put(it.name) }
            names.toString()
        }
    }

    private fun callOnMain(block: () -> String): String {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val result = AtomicReference("ERROR:timeout")
        val latch = CountDownLatch(1)
        runOnUiThread {
            result.set(runCatching(block).getOrElse { "ERROR:${it.message ?: it.javaClass.simpleName}" })
            latch.countDown()
        }
        return if (latch.await(5, TimeUnit.SECONDS)) result.get() else "ERROR:timeout"
    }

    private fun handleEditorReady() {
        if (editorReady) return
        editorReady = true
        val pending = pendingLoadContent
        val pendingStatus = pendingLoadStatus
        pendingLoadContent = null
        pendingLoadStatus = null
        if (pending != null) {
            setStatus("状态：正在加载脚本内容…")
            evaluateSetValue(pending) {
                dirty = false
                setStatus(pendingStatus ?: "状态：已打开")
            }
            return
        }
        val idleStatus = pendingIdleStatus
        pendingIdleStatus = null
        setStatus(idleStatus ?: "状态：编辑器就绪")
    }

    private fun evaluateSetValue(content: String, onDone: () -> Unit) {
        val quoted = JSONObject.quote(content)
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        val script = "(function(){ if (window.ScriptLiteEditor && window.ScriptLiteEditor.isReady) { " +
            "return window.ScriptLiteEditor.setValue($quoted); } return -1; })()"
        webView.evaluateJavascript(script) {
            mainHandler.post { onDone() }
        }
    }

    private fun withEditorContent(onContent: (String) -> Unit) {
        if (!editorReady || !::webView.isInitialized) {
            setStatus("错误：编辑器尚未就绪，请稍后重试")
            return
        }
        webView.evaluateJavascript(EDITOR_GET_VALUE_EXPRESSION) { raw ->
            mainHandler.post { onContent(decodeJavascriptString(raw)) }
        }
    }

    private fun decodeJavascriptString(raw: String?): String {
        if (raw == null || raw == "null") return ""
        return runCatching { JSONTokener(raw).nextValue() as? String ?: "" }.getOrDefault("")
    }

    private fun performNewScript() {
        if (!editorReady) {
            setStatus("错误：编辑器尚未就绪，请稍后重试")
            return
        }
        runCatching {
            val rawName = nameInput.text.toString()
            val requestedName = ScriptStore.validateName(rawName)
            val file = ScriptStore.createScript(this, rawName, "")
            currentFile = file
            nameInput.setText(file.name)
            dirty = false
            evaluateSetValue("") { dirty = false }
            val suffix = if (file.name != requestedName) "（重名已自动追加后缀）" else "（空文件）"
            setStatus("状态：已新建 ${file.name}$suffix")
        }.onFailure { error ->
            setStatus("错误：${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun showOpenDialog() {
        val scripts = LocalLibrary.scanScripts(this)
        if (scripts.isEmpty()) {
            setStatus("错误：没有可打开的脚本")
            return
        }
        val labels = scripts.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("打开脚本")
            .setItems(labels) { _, which ->
                val file = scripts[which].file
                confirmDiscardIfDirty { openFile(file) }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openFile(file: File) {
        if (!editorReady) {
            setStatus("错误：编辑器尚未就绪，请稍后重试")
            return
        }
        runCatching {
            if (!ScriptStore.isEditableScript(this, file)) {
                throw IllegalArgumentException("脚本文件无效或不在本地 scripts/ 目录内")
            }
            val content = ScriptStore.readScript(this, file)
            currentFile = file.canonicalFile
            nameInput.setText(file.name)
            dirty = false
            setStatus("状态：正在加载 ${file.name}…")
            evaluateSetValue(content) {
                dirty = false
                setStatus("状态：已打开 ${file.name}（${content.length} 字符）")
            }
        }.onFailure { error ->
            setStatus("错误：${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun saveWithFeedback(onSaved: (File) -> Unit) {
        if (!editorReady) {
            setStatus("错误：编辑器尚未就绪，请稍后重试")
            return
        }
        withEditorContent { content ->
            runCatching {
                val rawName = nameInput.text.toString()
                val desiredName = ScriptStore.validateName(rawName)
                val existing = currentFile
                if (existing == null) {
                    val file = ScriptStore.createScript(this, rawName, content)
                    currentFile = file
                    nameInput.setText(file.name)
                    dirty = false
                    val duplicate = file.name != desiredName
                    setStatus(
                        if (duplicate) {
                            "状态：已保存 ${file.name}（重名已自动追加后缀；${content.length} 字符）"
                        } else {
                            "状态：已保存 ${file.name}（${content.length} 字符）"
                        },
                    )
                    onSaved(file)
                } else {
                    val renamed = desiredName != existing.name
                    val target = if (renamed) ScriptStore.renameScript(this, existing, rawName) else existing
                    val saved = ScriptStore.saveScript(this, target, content)
                    currentFile = saved
                    nameInput.setText(saved.name)
                    dirty = false
                    setStatus(
                        if (renamed) {
                            "状态：已保存并重命名为 ${saved.name}（${content.length} 字符）"
                        } else {
                            "状态：已保存 ${saved.name}（${content.length} 字符）"
                        },
                    )
                    onSaved(saved)
                }
            }.onFailure { error ->
                setStatus("错误：${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun renameWithFeedback() {
        val existing = currentFile
        if (existing == null) {
            setStatus("错误：尚未打开或新建脚本，无法重命名")
            return
        }
        runCatching {
            val newFile = ScriptStore.renameScript(this, existing, nameInput.text.toString())
            currentFile = newFile
            nameInput.setText(newFile.name)
            if (newFile.name == existing.name) {
                setStatus("状态：脚本名未变化 ${existing.name}")
            } else {
                setStatus("状态：已重命名 ${existing.name} → ${newFile.name}")
            }
        }.onFailure { error ->
            setStatus("错误：${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun openDetailAndRun(file: File) {
        startActivity(
            Intent(this, ScriptDetailActivity::class.java)
                .putExtra(ScriptDetailActivity.EXTRA_PATH, file.absolutePath)
                .putExtra(ScriptDetailActivity.EXTRA_AUTO_RUN, true),
        )
    }

    private fun confirmDiscardIfDirty(action: () -> Unit) {
        if (!dirty) {
            action()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("未保存的修改")
            .setMessage("当前脚本有未保存的修改，继续将放弃这些修改。")
            .setPositiveButton("放弃修改") { _, _ ->
                dirty = false
                action()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun handleBack() {
        if (dirty) {
            AlertDialog.Builder(this)
                .setTitle("未保存的修改")
                .setMessage("当前脚本有未保存的修改，确定返回并放弃吗？")
                .setPositiveButton("放弃修改") { _, _ ->
                    dirty = false
                    finish()
                }
                .setNegativeButton("取消", null)
                .show()
        } else {
            finish()
        }
    }

    @Deprecated("Activity 返回键兼容写法")
    override fun onBackPressed() {
        handleBack()
    }

    private fun setStatus(message: String) {
        if (::statusText.isInitialized) {
            statusText.text = message
        }
    }
}
