package com.scriptlite.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

enum class GestureType {
    CLICK,
    SWIPE,
    LONG_PRESS,
}

sealed class GestureOutcome {
    data class Success(
        val type: GestureType,
        val elapsedMs: Double,
    ) : GestureOutcome()

    data class Failure(
        val type: GestureType,
        val error: AccessibilityError,
        val cancelled: Boolean = false,
        val timedOut: Boolean = false,
    ) : GestureOutcome()
}

/** 手势请求句柄，用于取消。
 *
 * 取消语义（重要）：[cancel] 只保证宿主回调最终收到 [GestureOutcome.Failure] 且错误码为
 * [AccessibilityErrorCode.GESTURE_CANCELLED]（同时更新手势统计），并尽力阻止尚未派发的请求；
 * 对于已经通过 `dispatchGesture` 派发到系统的在途手势，Android 没有直接取消 API，该手势仍可能继续完成。
 * 调用方不应假设取消后系统动作一定未发生。
 */
class GestureRequest internal constructor(
    internal val id: Long,
    internal val type: GestureType,
) {
    private val cancelled = AtomicBoolean(false)

    val isCancelled: Boolean
        get() = cancelled.get()

    /** 请求取消；仅保证宿主回调/统计为 GESTURE_CANCELLED，已派发到系统的在途手势可能完成。 */
    fun cancel() {
        if (cancelled.compareAndSet(false, true)) {
            AccessibilityGestureExecutor.cancelRequest(id)
        }
    }
}

/**
 * T13 手势执行封装：click / swipe / longPress，基于 `AccessibilityService.dispatchGesture`。
 *
 * 线程与回调约定：
 * - 非阻塞，可在任意线程调用；回调 [GestureOutcome] 始终在主线程异步恰好一次（已取消且回调未送达除外）；
 * - 参数非法（坐标 NaN/Infinity、duration<=0、timeout<=0）同步抛 [IllegalArgumentException]；
 * - 服务未连接 -> NOT_CONNECTED；配置缺少手势能力 -> GESTURE_CONFIG_INVALID；系统拒绝 -> GESTURE_FAILED；
 *   onCancelled 或宿主 cancel -> GESTURE_CANCELLED；回调超时 -> GESTURE_TIMEOUT；
 * - 取消语义：`GestureRequest.cancel()` 只保证宿主回调与统计为 GESTURE_CANCELLED，已派发到系统的在途手势
 *   可能继续完成（Android 无直接取消系统手势的 API）；
 * - 结果同步记录到 [AccessibilityServiceSnapshot.gesture] 与 [AccessibilityLog]。
 */
object AccessibilityGestureExecutor {
    const val DEFAULT_TIMEOUT_MS = 2_000L
    const val DEFAULT_SWIPE_DURATION_MS = 300L
    const val DEFAULT_LONG_PRESS_DURATION_MS = 600L
    private const val CLICK_DURATION_MS = 1L

    private class PendingGesture(
        val request: GestureRequest,
        val type: GestureType,
        val startedAtElapsedMs: Long,
        val timeoutMs: Long,
        val callback: (GestureOutcome) -> Unit,
        var timeoutRunnable: Runnable? = null,
        var completed: Boolean = false,
    )

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val nextId = java.util.concurrent.atomic.AtomicLong(1L)
    private val active = LinkedHashMap<Long, PendingGesture>()
    private var disconnectListenerRegistered = false

    fun click(
        x: Float,
        y: Float,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        callback: (GestureOutcome) -> Unit,
    ): GestureRequest {
        requireFinite(x, y)
        require(timeoutMs > 0L) { "timeoutMs 必须大于 0: $timeoutMs" }
        val path = Path().apply {
            moveTo(x, y)
        }
        return submit(GestureType.CLICK, path, CLICK_DURATION_MS, timeoutMs, callback)
    }

    fun swipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = DEFAULT_SWIPE_DURATION_MS,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        callback: (GestureOutcome) -> Unit,
    ): GestureRequest {
        requireFinite(x1, y1, x2, y2)
        require(durationMs > 0L) { "durationMs 必须大于 0: $durationMs" }
        require(timeoutMs > 0L) { "timeoutMs 必须大于 0: $timeoutMs" }
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        return submit(GestureType.SWIPE, path, durationMs, timeoutMs, callback)
    }

    fun longPress(
        x: Float,
        y: Float,
        durationMs: Long = DEFAULT_LONG_PRESS_DURATION_MS,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        callback: (GestureOutcome) -> Unit,
    ): GestureRequest {
        requireFinite(x, y)
        require(durationMs > 0L) { "durationMs 必须大于 0: $durationMs" }
        require(timeoutMs > 0L) { "timeoutMs 必须大于 0: $timeoutMs" }
        val path = Path().apply {
            moveTo(x, y)
        }
        return submit(GestureType.LONG_PRESS, path, durationMs, timeoutMs, callback)
    }

    internal fun cancelRequest(id: Long) {
        val action = Runnable {
            val pending = active[id] ?: return@Runnable
            completeFailure(
                pending,
                AccessibilityError(
                    AccessibilityErrorCode.GESTURE_CANCELLED,
                    "手势已被调用方取消",
                    SystemClock.elapsedRealtime(),
                ),
                cancelled = true,
            )
        }
        postMain { action.run() }
    }

    private fun submit(
        type: GestureType,
        path: Path,
        durationMs: Long,
        timeoutMs: Long,
        callback: (GestureOutcome) -> Unit,
    ): GestureRequest {
        val request = GestureRequest(nextId.getAndIncrement(), type)
        val gesture = try {
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            GestureDescription.Builder().addStroke(stroke).build()
        } catch (t: Throwable) {
            // 参数构造异常同步抛出（调用方参数错误）。
            throw IllegalArgumentException("构造手势失败: ${t::class.java.simpleName}: ${t.message}", t)
        }
        val requestedAt = SystemClock.elapsedRealtime()
        postMain { dispatchOnMain(request, type, gesture, requestedAt, timeoutMs, callback) }
        return request
    }

    private fun dispatchOnMain(
        request: GestureRequest,
        type: GestureType,
        gesture: GestureDescription,
        requestedAtElapsedMs: Long,
        timeoutMs: Long,
        callback: (GestureOutcome) -> Unit,
    ) {
        if (request.isCancelled) {
            deliverFailure(
                request,
                type,
                AccessibilityError(
                    AccessibilityErrorCode.GESTURE_CANCELLED,
                    "手势在提交前已被调用方取消",
                    SystemClock.elapsedRealtime(),
                ),
                requestedAtElapsedMs,
                callback,
                cancelled = true,
            )
            return
        }
        ensureDisconnectListener()
        val service = ScriptAccessibilityService.instance
        if (service == null) {
            deliverFailure(
                request,
                type,
                AccessibilityError(
                    AccessibilityErrorCode.NOT_CONNECTED,
                    "无障碍服务未连接，无法执行手势",
                    SystemClock.elapsedRealtime(),
                ),
                requestedAtElapsedMs,
                callback,
            )
            return
        }
        val snap = ScriptAccessibilityService.snapshot()
        val config = snap.config
        if (!snap.connected || snap.status != AccessibilityServiceStatus.CONNECTED ||
            config == null || !config.canPerformGestures
        ) {
            val message = when {
                !snap.connected -> "无障碍服务已断开，无法执行手势"
                config == null -> "无障碍服务配置缺失，无法执行手势: ${snap.configWarnings}"
                !config.canPerformGestures -> "无障碍服务配置未授予手势能力（canPerformGestures=false）: ${snap.configWarnings}"
                else -> "无障碍服务配置无效（status=${snap.status}）: ${snap.configWarnings}"
            }
            deliverFailure(
                request,
                type,
                AccessibilityError(
                    AccessibilityErrorCode.GESTURE_CONFIG_INVALID,
                    message,
                    SystemClock.elapsedRealtime(),
                ),
                requestedAtElapsedMs,
                callback,
            )
            return
        }

        val pending = PendingGesture(request, type, requestedAtElapsedMs, timeoutMs, callback)
        active[request.id] = pending
        val timeoutRunnable = Runnable { handleTimeout(request.id) }
        pending.timeoutRunnable = timeoutRunnable
        mainHandler.postDelayed(timeoutRunnable, timeoutMs)

        val systemCallback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                val current = active[request.id] ?: return
                completeSuccess(current)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                val current = active[request.id] ?: return
                completeFailure(
                    current,
                    AccessibilityError(
                        AccessibilityErrorCode.GESTURE_CANCELLED,
                        "系统取消了手势（onCancelled）",
                        SystemClock.elapsedRealtime(),
                    ),
                    cancelled = true,
                )
            }
        }
        val dispatched = try {
            service.dispatchGesture(gesture, systemCallback, mainHandler)
        } catch (t: Throwable) {
            if (t is SecurityException) {
                completeFailure(
                    pending,
                    AccessibilityError(
                        AccessibilityErrorCode.GESTURE_CONFIG_INVALID,
                        "系统拒绝手势（SecurityException）：${t.message}",
                        SystemClock.elapsedRealtime(),
                    ),
                )
            } else {
                completeFailure(
                    pending,
                    AccessibilityError(
                        AccessibilityErrorCode.GESTURE_FAILED,
                        "调用 dispatchGesture 失败: ${t::class.java.simpleName}: ${t.message}",
                        SystemClock.elapsedRealtime(),
                    ),
                )
            }
            return
        }
        if (!dispatched) {
            completeFailure(
                pending,
                AccessibilityError(
                    AccessibilityErrorCode.GESTURE_FAILED,
                    "系统拒绝执行手势（dispatchGesture 返回 false）",
                    SystemClock.elapsedRealtime(),
                ),
            )
        }
    }

    private fun handleTimeout(id: Long) {
        val pending = active[id] ?: return
        if (pending.completed) return
        completeFailure(
            pending,
            AccessibilityError(
                AccessibilityErrorCode.GESTURE_TIMEOUT,
                "手势执行超时（${pending.timeoutMs}ms 未收到系统回调）",
                SystemClock.elapsedRealtime(),
            ),
            timedOut = true,
        )
    }

    private fun handleServiceDisconnected(error: AccessibilityError) {
        val targets = active.values.toList()
        if (targets.isEmpty()) return
        for (pending in targets) {
            if (pending.completed) continue
            completeFailure(
                pending,
                AccessibilityError(
                    AccessibilityErrorCode.NOT_CONNECTED,
                    "手势等待期间无障碍服务断开（${error.code}）",
                    SystemClock.elapsedRealtime(),
                ),
            )
        }
    }

    private fun completeSuccess(pending: PendingGesture) {
        if (pending.completed) return
        pending.completed = true
        active.remove(pending.request.id)
        cancelTimeout(pending)
        val elapsed = (SystemClock.elapsedRealtime() - pending.startedAtElapsedMs).toDouble()
        AccessibilityServiceStateStore.recordGestureSuccess()
        AccessibilityLog.i("gesture success: type=${pending.type} elapsedMs=$elapsed")
        postMain { pending.callback(GestureOutcome.Success(pending.type, elapsed)) }
    }

    private fun completeFailure(
        pending: PendingGesture,
        error: AccessibilityError,
        cancelled: Boolean = false,
        timedOut: Boolean = false,
    ) {
        if (pending.completed) return
        pending.completed = true
        active.remove(pending.request.id)
        cancelTimeout(pending)
        AccessibilityServiceStateStore.recordGestureFailure(error, cancelled, timedOut)
        AccessibilityLog.w("gesture failed: type=${pending.type} code=${error.code} ${error.message}")
        postMain { pending.callback(GestureOutcome.Failure(pending.type, error, cancelled, timedOut)) }
    }

    private fun deliverFailure(
        request: GestureRequest,
        type: GestureType,
        error: AccessibilityError,
        startedAtElapsedMs: Long,
        callback: (GestureOutcome) -> Unit,
        cancelled: Boolean = false,
        timedOut: Boolean = false,
    ) {
        AccessibilityServiceStateStore.recordGestureFailure(error, cancelled, timedOut)
        AccessibilityLog.w("gesture rejected: type=$type code=${error.code} ${error.message}")
        postMain { callback(GestureOutcome.Failure(type, error, cancelled, timedOut)) }
    }

    private fun cancelTimeout(pending: PendingGesture) {
        pending.timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        pending.timeoutRunnable = null
    }

    private fun ensureDisconnectListener() {
        if (disconnectListenerRegistered) return
        disconnectListenerRegistered = true
        AccessibilityServiceStateStore.addDisconnectListener { error ->
            postMain { handleServiceDisconnected(error) }
        }
    }

    private fun postMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            mainHandler.post(action)
        } else {
            mainHandler.post(action)
        }
    }

    private fun requireFinite(vararg values: Float) {
        values.forEach { value ->
            require(value.isFinite()) { "手势坐标必须为有限数值: $value" }
        }
    }
}
