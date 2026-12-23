package com.scriptlite.spike.t12

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.scriptlite.a11y.AccessibilityErrorCode
import com.scriptlite.a11y.AccessibilityGestureExecutor
import com.scriptlite.a11y.AccessibilityLog
import com.scriptlite.a11y.AccessibilityNodeReader
import com.scriptlite.a11y.AccessibilityNodeSnapshot
import com.scriptlite.a11y.AccessibilityServiceSnapshot
import com.scriptlite.a11y.GestureOutcome
import com.scriptlite.a11y.GestureRequest
import com.scriptlite.a11y.NodeReadLimits
import com.scriptlite.a11y.NodeReadResult
import com.scriptlite.a11y.ScriptAccessibilityService
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Spike B（T12 节点树读取 + T13 手势执行）最小真机验收 demo。
 *
 * - 界面提供带资源 id / text / desc 的节点（含 3 层嵌套）以及点击/滑动/长按目标；
 * - 通过 [AccessibilityNodeReader.readActiveWindow] 读取自身节点树，验证字段、深度/数量限制、非法参数与未连接路径；
 * - 通过 [AccessibilityGestureExecutor] 执行真实 click / swipe / longPress，验证系统手势回调、目标控件真实收到事件；
 * - 验证取消、超时、非法参数与未连接路径，导出 `t12-demo-state.json` 供 adb 断言。
 */
class T12Activity : Activity() {
    companion object {
        private const val TAG = "T12Demo"
        const val ACTION_EXTRA = "t12_action"
        private const val MAX_ACTIONS = 160
        private const val MAX_GESTURES = 80

        private val actions = ArrayDeque<String>()
        private val gestures = ArrayDeque<JSONObject>()

        @Volatile
        private var clickCount = 0

        @Volatile
        private var swipeCount = 0

        @Volatile
        private var lastSwipeDeltaX = 0f

        @Volatile
        private var lastSwipeDeltaY = 0f

        @Volatile
        private var longPressCount = 0

        private var lastNodeRead: JSONObject? = null
        private var limitDepthRead: JSONObject? = null
        private var limitNodesRead: JSONObject? = null
        private var invalidLimitChecks: JSONObject? = null
        private var gestureSeq = 0L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainThreadId = Looper.getMainLooper().thread.id

    private lateinit var statusView: TextView
    private lateinit var actionsView: TextView
    private lateinit var clickTarget: TextView
    private lateinit var swipeTarget: SwipeTargetView
    private lateinit var longPressTarget: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        handleAction(intent)
        render()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!handleAction(intent)) render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            id = R.id.node_root
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 251))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(TextView(this).apply {
            id = R.id.node_title
            text = "T12/T13 节点与手势验收（Spike B）"
            contentDescription = "node_title_desc"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(24, 32, 48))
        })
        val nested1 = LinearLayout(this).apply {
            id = R.id.node_nested_1
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "nested_1_desc"
        }
        val nested2 = LinearLayout(this).apply {
            id = R.id.node_nested_2
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "nested_2_desc"
        }
        nested2.addView(TextView(this).apply {
            id = R.id.node_nested_leaf
            text = "nested_leaf_text"
            contentDescription = "nested_leaf_desc"
            textSize = 12f
            setTextColor(Color.rgb(80, 90, 110))
        })
        nested1.addView(nested2)
        root.addView(nested1)

        statusView = TextView(this).apply {
            id = R.id.node_status
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(24, 32, 48))
            setPadding(0, dp(6), 0, dp(6))
        }
        root.addView(statusView)

        clickTarget = TextView(this).apply {
            id = R.id.target_click
            text = "点击目标 click_target"
            contentDescription = "click_target_desc"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(47, 111, 237))
            isClickable = true
            setOnClickListener {
                clickCount++
                addAction("click_target clicked count=$clickCount")
                render()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(150),
            ).apply { topMargin = dp(4); bottomMargin = dp(4) }
        }
        root.addView(clickTarget)

        swipeTarget = SwipeTargetView(this).apply {
            id = R.id.target_swipe
            contentDescription = "swipe_target_desc"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(190),
            ).apply { topMargin = dp(4); bottomMargin = dp(4) }
            onSwipe = { dx, dy ->
                swipeCount++
                lastSwipeDeltaX = dx
                lastSwipeDeltaY = dy
                addAction("swipe_target received dx=$dx dy=$dy count=$swipeCount")
                render()
            }
        }
        root.addView(swipeTarget)

        longPressTarget = TextView(this).apply {
            id = R.id.target_long_press
            text = "长按目标 long_press_target"
            contentDescription = "long_press_target_desc"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(31, 162, 122))
            isClickable = true
            isLongClickable = true
            setOnLongClickListener {
                longPressCount++
                addAction("long_press_target triggered count=$longPressCount")
                render()
                true
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(150),
            ).apply { topMargin = dp(4); bottomMargin = dp(4) }
        }
        root.addView(longPressTarget)

        actionsView = TextView(this).apply {
            id = R.id.node_actions
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(60, 70, 90))
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(actionsView)

        setContentView(root)
    }

    private fun handleAction(intent: Intent?): Boolean {
        val action = intent?.getStringExtra(ACTION_EXTRA) ?: return false
        when (action) {
            "refresh" -> render()
            "read_tree" -> readTree()
            "read_limits" -> readLimits()
            "invalid_limits" -> invalidLimits()
            "gesture_click" -> gestureClick()
            "gesture_swipe" -> gestureSwipe()
            "gesture_long_press" -> gestureLongPress()
            "gesture_cancel" -> gestureCancel()
            "gesture_timeout" -> gestureTimeout()
            "gesture_invalid" -> gestureInvalid()
            "gesture_not_connected" -> gestureNotConnected()
            "clear_actions" -> {
                synchronized(actions) { actions.clear() }
                render()
            }
            else -> {
                addAction("unknown action ignored: $action")
                render()
            }
        }
        return true
    }

    private fun readTree() {
        val result = AccessibilityNodeReader.readActiveWindow()
        val json = nodeResultJson(result)
        lastNodeRead = json
        addAction("read_tree ok=${json.optBoolean("ok")} error=${json.opt("errorCode")} stats=${json.optJSONObject("stats")}")
        render()
    }

    private fun readLimits() {
        val depthResult = AccessibilityNodeReader.readActiveWindow(NodeReadLimits(maxDepth = 1))
        limitDepthRead = nodeResultJson(depthResult)
        val nodesResult = AccessibilityNodeReader.readActiveWindow(NodeReadLimits(maxNodes = 3))
        limitNodesRead = nodeResultJson(nodesResult)
        addAction(
            "read_limits depth=${limitDepthRead?.optJSONObject("stats")} nodes=${limitNodesRead?.optJSONObject("stats")}",
        )
        render()
    }

    private fun invalidLimits() {
        val checks = JSONObject()
        fun expect(name: String, block: () -> Unit) {
            try {
                block()
                checks.put(name, JSONObject().put("threw", false).put("exceptionType", "none"))
            } catch (t: Throwable) {
                checks.put(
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
        invalidLimitChecks = checks
        addAction("invalid_limits $checks")
        render()
    }

    private fun gestureClick() {
        val center = centerOnScreen(clickTarget)
        val before = clickCount
        runGesture("click", before) { seq, callback ->
            AccessibilityGestureExecutor.click(center.first, center.second, callback = callback)
        }
    }

    private fun gestureSwipe() {
        val loc = IntArray(2)
        swipeTarget.getLocationOnScreen(loc)
        val x1 = (loc[0] + swipeTarget.width * 0.2f)
        val y1 = (loc[1] + swipeTarget.height * 0.5f)
        val x2 = (loc[0] + swipeTarget.width * 0.8f)
        val y2 = y1
        val before = swipeCount
        runGesture("swipe", before) { seq, callback ->
            AccessibilityGestureExecutor.swipe(x1, y1, x2, y2, durationMs = 250L, callback = callback)
        }
    }

    private fun gestureLongPress() {
        val center = centerOnScreen(longPressTarget)
        val before = longPressCount
        runGesture("long_press", before) { seq, callback ->
            AccessibilityGestureExecutor.longPress(center.first, center.second, durationMs = 700L, callback = callback)
        }
    }

    private fun gestureCancel() {
        val center = centerOnScreen(longPressTarget)
        val before = longPressCount
        runGesture("cancel", before) { seq, callback ->
            val request: GestureRequest = AccessibilityGestureExecutor.longPress(
                center.first,
                center.second,
                durationMs = 900L,
                timeoutMs = 3_000L,
                callback = callback,
            )
            mainHandler.postDelayed({ request.cancel() }, 60L)
            request
        }
    }

    private fun gestureTimeout() {
        val center = centerOnScreen(clickTarget)
        runGesture("timeout", clickCount) { seq, callback ->
            AccessibilityGestureExecutor.click(
                center.first,
                center.second,
                timeoutMs = 1L,
                callback = callback,
            )
        }
    }

    private fun gestureInvalid() {
        val checks = JSONObject()
        fun expect(name: String, block: () -> Unit) {
            try {
                block()
                checks.put(name, JSONObject().put("threw", false).put("exceptionType", "none"))
            } catch (t: Throwable) {
                checks.put(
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
        addGestureRecord("invalid", checks)
        addAction("gesture_invalid $checks")
        render()
    }

    private fun gestureNotConnected() {
        val center = centerOnScreen(clickTarget)
        runGesture("not_connected", clickCount) { seq, callback ->
            AccessibilityGestureExecutor.click(center.first, center.second, callback = callback)
        }
    }

    private fun runGesture(
        name: String,
        counterBefore: Int,
        start: (Long, (GestureOutcome) -> Unit) -> GestureRequest,
    ) {
        val seq = ++gestureSeq
        val started = SystemClock.elapsedRealtime()
        addAction("gesture#$seq $name start")
        render()
        start(seq) { outcome ->
            val onMain = Looper.myLooper()?.thread?.id == mainThreadId
            val elapsed = (SystemClock.elapsedRealtime() - started).toDouble()
            val json = JSONObject()
                .put("seq", seq)
                .put("name", name)
                .put("callbackOnMain", onMain)
                .put("elapsedMs", round2(elapsed))
                .put("counterBefore", counterBefore)
            when (outcome) {
                is GestureOutcome.Success -> {
                    json.put("success", true)
                        .put("type", outcome.type.name)
                        .put("outcomeElapsedMs", round2(outcome.elapsedMs))
                }
                is GestureOutcome.Failure -> {
                    json.put("success", false)
                        .put("type", outcome.type.name)
                        .put("errorCode", outcome.error.code.name)
                        .put("errorMessage", outcome.error.message)
                        .put("cancelled", outcome.cancelled)
                        .put("timedOut", outcome.timedOut)
                }
            }
            addGestureRecord(name, json)
            addAction("gesture#$seq $name outcome=${json.optBoolean("success")} err=${json.opt("errorCode")} elapsed=${round2(elapsed)}ms")
            // 等触摸事件/长按回调落地后再记录计数。
            mainHandler.postDelayed({
                json.put("clickCountAfter", clickCount)
                json.put("swipeCountAfter", swipeCount)
                json.put("longPressCountAfter", longPressCount)
                render()
            }, 350L)
            render()
        }
    }

    private fun addGestureRecord(name: String, json: JSONObject) {
        json.put("name", name)
        synchronized(gestures) {
            gestures.addLast(json)
            while (gestures.size > MAX_GESTURES) gestures.removeFirst()
        }
    }

    private fun nodeResultJson(result: NodeReadResult): JSONObject {
        return when (result) {
            is NodeReadResult.Success -> {
                val flat = JSONArray()
                val snapshot = result.root
                fun visit(node: AccessibilityNodeSnapshot, depth: Int) {
                    val b = node.boundsInScreen
                    flat.put(
                        JSONObject()
                            .put("text", node.text ?: JSONObject.NULL)
                            .put("id", node.viewId ?: JSONObject.NULL)
                            .put("desc", node.description ?: JSONObject.NULL)
                            .put("className", node.className ?: JSONObject.NULL)
                            .put("packageName", node.packageName ?: JSONObject.NULL)
                            .put("bounds", if (b == null) JSONObject.NULL else JSONObject()
                                .put("left", b.left).put("top", b.top).put("right", b.right).put("bottom", b.bottom))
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
                    .put("rootText", snapshot.text ?: JSONObject.NULL)
                    .put("rootClass", snapshot.className ?: JSONObject.NULL)
                    .put("rootPackage", snapshot.packageName ?: JSONObject.NULL)
                    .put("stats", statsJson(result.stats))
                    .put("flat", flat)
                    .put("flattenCount", AccessibilityNodeReader.flatten(snapshot).size)
            }
            is NodeReadResult.Failure -> JSONObject()
                .put("ok", false)
                .put("errorCode", result.errorCode.name)
                .put("message", result.message)
                .put("stats", statsJson(result.stats))
        }
    }

    private fun statsJson(stats: com.scriptlite.a11y.NodeReadStats): JSONObject = JSONObject()
        .put("nodeCount", stats.nodeCount)
        .put("maxDepthReached", stats.maxDepthReached)
        .put("truncated", stats.truncated)
        .put("elapsedMs", round2(stats.elapsedMs))
        .put("maxDepth", stats.maxDepth)
        .put("maxNodes", stats.maxNodes)

    private fun addAction(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(actions) {
            actions.addLast("[${time}] $message")
            while (actions.size > MAX_ACTIONS) actions.removeFirst()
        }
        AccessibilityLog.i("demo: $message")
        Log.i(TAG, message)
    }

    private fun centerOnScreen(view: View): Pair<Float, Float> {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return Pair(loc[0] + view.width / 2f, loc[1] + view.height / 2f)
    }

    private fun render() {
        if (!::statusView.isInitialized) return
        val snap = ScriptAccessibilityService.snapshot()
        val nodeText = lastNodeRead?.let {
            "nodeRead ok=${it.optBoolean("ok")} err=${it.opt("errorCode")} stats=${it.optJSONObject("stats")}"
        } ?: "nodeRead none"
        statusView.text = "服务：${snap.status} connected=${snap.connected} connectionCount=${snap.connectionCount}\n" +
            "$nodeText\n" +
            "手势统计：success=${snap.gesture.successCount} failure=${snap.gesture.failureCount} " +
            "cancel=${snap.gesture.cancelCount} timeout=${snap.gesture.timeoutCount} " +
            "lastSuccess=${snap.gesture.lastGestureSuccess} lastError=${snap.gesture.lastGestureError?.code}\n" +
            "目标计数：click=$clickCount swipe=$swipeCount (dx=$lastSwipeDeltaX dy=$lastSwipeDeltaY) longPress=$longPressCount"
        actionsView.text = "动作记录：\n" + synchronized(actions) { actions.joinToString("\n").ifEmpty { "（无）" } }
        runCatching { writeState(snap) }.onFailure { Log.e(TAG, "write state failed", it) }
    }

    private fun writeState(snap: AccessibilityServiceSnapshot) {
        val gestureSnapshot = snap.gesture
        fun errorJson(e: com.scriptlite.a11y.AccessibilityError?): Any = e?.let {
            JSONObject()
                .put("code", it.code.name)
                .put("message", it.message)
                .put("atElapsedMs", it.atElapsedMs)
        } ?: JSONObject.NULL

        val json = JSONObject()
            .put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
            .put("status", snap.status.name)
            .put("connected", snap.connected)
            .put("connectionCount", snap.connectionCount)
            .put("lastError", errorJson(snap.lastError))
            .put("lastDisconnect", errorJson(snap.lastDisconnect))
            .put("nodeRead", lastNodeRead ?: JSONObject.NULL)
            .put("limitDepthRead", limitDepthRead ?: JSONObject.NULL)
            .put("limitNodesRead", limitNodesRead ?: JSONObject.NULL)
            .put("invalidLimitChecks", invalidLimitChecks ?: JSONObject.NULL)
            .put("gestures", JSONArray(synchronized(gestures) { gestures.toList() }))
            .put("counters", JSONObject()
                .put("click", clickCount)
                .put("swipe", swipeCount)
                .put("lastSwipeDeltaX", lastSwipeDeltaX.toDouble())
                .put("lastSwipeDeltaY", lastSwipeDeltaY.toDouble())
                .put("longPress", longPressCount))
            .put("gesture", JSONObject()
                .put("successCount", gestureSnapshot.successCount)
                .put("failureCount", gestureSnapshot.failureCount)
                .put("cancelCount", gestureSnapshot.cancelCount)
                .put("timeoutCount", gestureSnapshot.timeoutCount)
                .put("lastGestureSuccess", gestureSnapshot.lastGestureSuccess ?: JSONObject.NULL)
                .put("lastGestureError", errorJson(gestureSnapshot.lastGestureError)))
            .put("actions", JSONArray(synchronized(actions) { actions.toList() }))
            .put("recentLogs", JSONArray(AccessibilityLog.recentEntries().map {
                JSONObject()
                    .put("atElapsedMs", it.atElapsedMs)
                    .put("level", it.level)
                    .put("message", it.message)
            }))

        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "t12-demo-state.json")
        file.writeText(json.toString(2) + "\n")
        Log.i(TAG, "state snapshot written: ${file.absolutePath}")
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0

    private class SwipeTargetView(context: Context) : View(context) {
        var onSwipe: ((Float, Float) -> Unit)? = null

        private var downX = 0f
        private var downY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var downAt = 0L
        private var moveCount = 0

        private val paint = Paint().apply {
            color = Color.rgb(46, 196, 182)
            style = Paint.Style.FILL
        }

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.rgb(46, 196, 182))
            paint.color = Color.WHITE
            paint.textSize = 42f
            canvas.drawText("滑动目标 swipe_target", 40f, height / 2f, paint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    lastX = downX
                    lastY = downY
                    downAt = SystemClock.elapsedRealtime()
                    moveCount = 0
                }
                MotionEvent.ACTION_MOVE -> {
                    lastX = event.rawX
                    lastY = event.rawY
                    moveCount++
                }
                MotionEvent.ACTION_UP -> {
                    lastX = event.rawX
                    lastY = event.rawY
                    val dx = lastX - downX
                    val dy = lastY - downY
                    if (kotlin.math.abs(dx) > 40f || kotlin.math.abs(dy) > 40f) {
                        onSwipe?.invoke(dx, dy)
                    }
                    performClick()
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }
}
