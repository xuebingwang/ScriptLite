package com.scriptlite.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * T71 悬浮控制条：显示脚本运行状态、提供停止按钮并支持拖动。
 *
 * - 窗口类型 `TYPE_APPLICATION_OVERLAY`、`FLAG_NOT_FOCUSABLE`、透明背景，默认位于左上 `(100, 200)`；
 * - 状态文案由 [updateStatus] 驱动，与 [ScriptDetailActivity] 的执行状态使用同一状态流转；
 * - 停止按钮回调到宿主统一的 `requestStop()`（与详情页“停止脚本”按钮共用同一入口与停止计数）；
 * - 运行期间周期校验 `Settings.canDrawOverlays`：权限被系统撤销时立即安全移除悬浮窗并通知宿主，
 *   不崩溃、不阻塞脚本；窗口添加/拖动更新出现权限异常时同样按撤销处理；
 * - 脚本结束后按钮切换为“关闭”，方便手动收起；宿主离开页面时调用 [hide] 清理窗口与监听。
 */
class FloatingController(
    private val context: Context,
    private val onStop: () -> Unit,
    private val onPermissionRevoked: () -> Unit = {},
) {
    companion object {
        const val INITIAL_X = 100
        const val INITIAL_Y = 200
        private const val PERMISSION_CHECK_MS = 500L
    }

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: LinearLayout? = null
    private var statusView: TextView? = null
    private var stopButton: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var scriptName: String = ""
    private var stateLabel: String = "运行中"
    private var running: Boolean = true
    private var visible: Boolean = false
    private var revokedNotified: Boolean = false
    private var lastTitle: String = ""

    private val permissionWatcher = object : Runnable {
        override fun run() {
            if (!visible) return
            if (!OverlayPermission.canDrawOverlays(context)) {
                handlePermissionRevoked()
                return
            }
            mainHandler.postDelayed(this, PERMISSION_CHECK_MS)
        }
    }

    val isShowing: Boolean
        get() = visible

    /** 显示悬浮控制条；未授权/系统拒绝时返回 false（不抛异常）。 */
    fun show(scriptName: String, initialStatus: String = "运行中"): Boolean {
        this.scriptName = scriptName
        this.stateLabel = initialStatus
        this.running = true
        if (!OverlayPermission.canDrawOverlays(context)) return false
        if (visible && rootView != null) {
            updateStatusLabel()
            updateStopButton()
            startPermissionWatcher()
            return true
        }

        val view = buildView()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = INITIAL_X
            y = INITIAL_Y
        }
        attachDrag(view, params)
        rootView = view
        layoutParams = params
        applyWindowTitle(params, force = true)
        updateStatusLabel(updateTitle = false)
        updateStopButton()
        val added = runCatching { windowManager.addView(view, params) }.isSuccess
        if (!added) {
            rootView = null
            layoutParams = null
            statusView = null
            stopButton = null
            visible = false
            if (!OverlayPermission.canDrawOverlays(context)) {
                notifyPermissionRevoked()
            }
            return false
        }
        visible = true
        revokedNotified = false
        startPermissionWatcher()
        return true
    }

    /** 更新悬浮窗状态文案（如 运行中 / 正在停止… / 已停止 / 已完成 / 执行失败）。 */
    fun updateStatus(label: String) {
        stateLabel = label
        updateStatusLabel()
    }

    /** 脚本执行结束：按钮切换为“关闭”，点击仅收起悬浮窗。 */
    fun setRunning(value: Boolean) {
        running = value
        updateStopButton()
    }

    /** 安全移除悬浮窗并停止权限监听；重复调用幂等。 */
    fun hide() {
        mainHandler.removeCallbacks(permissionWatcher)
        val view = rootView
        rootView = null
        statusView = null
        stopButton = null
        layoutParams = null
        visible = false
        if (view != null) {
            runCatching { windowManager.removeView(view) }
                .onFailure { runCatching { windowManager.removeViewImmediate(view) } }
        }
    }

    private fun startPermissionWatcher() {
        mainHandler.removeCallbacks(permissionWatcher)
        mainHandler.postDelayed(permissionWatcher, PERMISSION_CHECK_MS)
    }

    private fun handlePermissionRevoked() {
        hide()
        notifyPermissionRevoked()
    }

    private fun notifyPermissionRevoked() {
        if (revokedNotified) return
        revokedNotified = true
        runCatching { onPermissionRevoked() }
    }

    private fun updateStatusLabel(updateTitle: Boolean = true) {
        val name = scriptName
        statusView?.text = if (name.isBlank()) stateLabel else "$stateLabel · $name"
        if (updateTitle) {
            val params = layoutParams ?: return
            applyWindowTitle(params)
        }
    }

    /**
     * 把窗口标题同步为当前状态：便于 `dumpsys window` 观察悬浮窗身份/状态，也便于排查问题；
     * 标题不参与界面展示，用户可见文案仍是状态 TextView 与“停止/关闭”按钮。
     */
    private fun applyWindowTitle(params: WindowManager.LayoutParams, force: Boolean = false) {
        val title = if (scriptName.isBlank()) {
            "ScriptLiteFloating|$stateLabel"
        } else {
            "ScriptLiteFloating|$stateLabel|$scriptName"
        }
        if (!force && title == lastTitle) return
        lastTitle = title
        params.setTitle(title)
        val view = rootView ?: return
        if (visible) {
            runCatching { windowManager.updateViewLayout(view, params) }
        }
    }

    private fun updateStopButton() {
        stopButton?.text = if (running) "停止" else "关闭"
        stopButton?.contentDescription = if (running) "悬浮窗停止按钮" else "悬浮窗关闭按钮"
    }

    private fun buildView(): LinearLayout {
        val root = LinearLayout(context).apply {
            id = R.id.floating_root
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(8), dp(8))
            contentDescription = "悬浮控制条"
            background = GradientDrawable().apply {
                setColor(Color.argb(238, 24, 32, 48))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Palette.accent)
            }
        }
        val status = TextView(context).apply {
            id = R.id.floating_status
            contentDescription = "悬浮窗状态"
            textSize = 13f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            setPadding(0, 0, dp(10), 0)
        }
        val stop = TextView(context).apply {
            id = R.id.floating_stop
            contentDescription = "悬浮窗停止按钮"
            text = "停止"
            textSize = 13f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                setColor(Palette.warning)
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener {
                if (running) onStop() else hide()
            }
        }
        root.addView(status)
        root.addView(stop)
        statusView = status
        stopButton = stop
        return root
    }

    private fun attachDrag(view: View, params: WindowManager.LayoutParams) {
        val listener = object : View.OnTouchListener {
            private var downRawX = 0f
            private var downRawY = 0f
            private var startX = 0
            private var startY = 0

            override fun onTouch(touched: View, event: MotionEvent): Boolean {
                if (!visible) return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startX = params.x
                        startY = params.y
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val metrics = context.resources.displayMetrics
                        val maxX = (metrics.widthPixels - view.width).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - view.height).coerceAtLeast(0)
                        params.x = (startX + (event.rawX - downRawX).toInt()).coerceIn(0, maxX)
                        params.y = (startY + (event.rawY - downRawY).toInt()).coerceIn(0, maxY)
                        val updated = runCatching { windowManager.updateViewLayout(view, params) }.isSuccess
                        if (!updated && !OverlayPermission.canDrawOverlays(context)) {
                            handlePermissionRevoked()
                            return true
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
                }
                return false
            }
        }
        view.setOnTouchListener(listener)
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
