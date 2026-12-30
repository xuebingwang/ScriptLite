package com.scriptlite.a11y

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 正式截图请求的结果。
 *
 * - [Success.bitmap] 为 ARGB_8888 软件 Bitmap，所有权归回调接收方；用完后必须调用 [Bitmap.recycle]。
 * - [Failure.error] 复用 T10 的 [AccessibilityErrorCode]（不另建错误码体系）：
 *   - [AccessibilityErrorCode.NOT_CONNECTED]：未连接/服务断开（含等待期间断开）；
 *   - [AccessibilityErrorCode.SCREENSHOT_CONFIG_INVALID]：配置缺失/不完整、未授予截图能力或系统 SecurityException 拒绝；
 *   - [AccessibilityErrorCode.SCREENSHOT_TIMEOUT]：总等待超时（含排队与系统回调）；
 *   - [AccessibilityErrorCode.SCREENSHOT_FAILED]：系统回调 onFailure（[Failure.platformErrorCode] 为平台错误码）、
 *     Bitmap 转换失败或连续失败进入冷却期。
 * - [Failure.platformErrorCode] 保留 Android `AccessibilityService.ERROR_TAKE_SCREENSHOT_*` 原始值，仅系统
 *   onFailure / 调用异常时存在，便于诊断；它不是另一套错误码。
 */
sealed class ScreenshotOutcome {
    data class Success(
        val bitmap: Bitmap,
        val capturedAtElapsedMs: Long,
    ) : ScreenshotOutcome()

    data class Failure(
        val error: AccessibilityError,
        val platformErrorCode: Int? = null,
    ) : ScreenshotOutcome()
}

/**
 * 异步截图请求句柄，用于生命周期取消。取消后不再回调；已提交系统的请求仍会占用平台节流间隔。
 */
class ScreenshotRequest internal constructor(internal val id: Long) {
    private val cancelled = AtomicBoolean(false)

    val isCancelled: Boolean
        get() = cancelled.get()

    /**
     * 取消请求。可在任意线程调用；回调若尚未送达则被静默丢弃（不回调、不记为截图失败），
     * 已送达的回调不受影响。取消是尽力而为：若系统回调已进入主线程队列，仍可能先于取消执行。
     */
    fun cancel() {
        if (cancelled.compareAndSet(false, true)) {
            ScreenshotProvider.cancelRequest(id)
        }
    }
}

/**
 * T20 正式截图封装（`AccessibilityService.takeScreenshot`）。
 *
 * 线程约束：
 * - [capture] 非阻塞，可在任意线程（含主线程）调用；回调 [ScreenshotOutcome] **始终在主线程**恰好一次
 *   （取消除外），不会同步回调；
 * - 系统回调（含 HardwareBuffer → Bitmap 转换）在专用后台线程执行，不阻塞主线程；平台限制每约 333ms
 *   只能截一次，本封装串行化请求并强制至少 [MIN_INTERVAL_MS] 间隔，排队不阻塞调用线程；
 * - [timeoutMs] 是**从调用 [capture] 起算的总超时**（包含等待节流配额、排队、系统回调与 Bitmap 转换）。
 *
 * 生命周期约束：
 * - 这是进程级单例，不持有 Activity 引用，也不感知页面生命周期；Activity/Fragment 销毁时请调用
 *   [ScreenshotRequest.cancel] 取消未完成请求（或在回调中自行校验生命周期），避免回调更新已销毁视图；
 * - 进程被杀时未完成请求不会回调；服务解绑/销毁（用户关闭无障碍、系统回收）会使所有等待中的请求立即以
 *   [AccessibilityErrorCode.NOT_CONNECTED] 失败；
 * - 每次成功回调返回的 Bitmap 由调用方负责 [Bitmap.recycle]；过期/取消/迟到回调产生的 Bitmap 由封装内部回收。
 *
 * 失败处理与连续失败保护：
 * - 未连接/配置无效在提交系统前直接拒绝；系统 `onFailure`、Bitmap 转换失败、已提交后的超时计入连续失败；
 * - 连续 [MAX_CONSECUTIVE_FAILURES] 次提交失败后进入 [FAILURE_COOLDOWN_MS] 冷却期，期间请求直接返回
 *   [AccessibilityErrorCode.SCREENSHOT_FAILED]（消息含“冷却期”，不调用系统），冷却到期允许探测请求；
 * - 成功截图、服务重新连接或断开都会重置连续失败与冷却；所有结果同步更新 T10 的
 *   [AccessibilityServiceSnapshot]（lastScreenshotError / 计数 / 连续失败 / 冷却截止）与 [AccessibilityLog]。
 *
 * 供 T21 缓存/限频和 T22 像素层使用的稳定边界：输入只有超时时间，输出为不可变 [ScreenshotOutcome] +
 * 所有权明确的 ARGB_8888 Bitmap；缓存、TTL、forceRefresh 等策略不在本层实现。
 */
object ScreenshotProvider {
    /** 平台截图最小间隔约 333ms，预留余量后的封装层最小间隔。 */
    const val MIN_INTERVAL_MS = 350L

    /** 回调等待默认总超时。 */
    const val DEFAULT_TIMEOUT_MS = 3_000L

    /** 连续提交失败达到该次数后进入冷却期。 */
    const val MAX_CONSECUTIVE_FAILURES = 3

    /** 连续失败后的冷却时长；冷却结束后允许新的探测请求。 */
    const val FAILURE_COOLDOWN_MS = 4_000L

    private enum class FailureKind {
        NOT_CONNECTED,
        CONFIG_INVALID,
        CIRCUIT_OPEN,
        TIMEOUT,
        WAIT_DISCONNECT,
        SYSTEM_FAILURE,
    }

    private class PendingRequest(
        val id: Long,
        val handle: ScreenshotRequest,
        val requestedAtElapsedMs: Long,
        val timeoutMs: Long,
        val callback: (ScreenshotOutcome) -> Unit,
    ) {
        var completed = false
        var timeoutRunnable: Runnable? = null
    }

    private val nextRequestId = AtomicLong(1L)

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    private val callbackExecutor: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ScriptLite-Screenshot").apply { isDaemon = true }
        }
    }

    // 以下状态只在主线程读写。
    private val activeRequests = LinkedHashMap<Long, PendingRequest>()
    private val pendingQueue = ArrayDeque<PendingRequest>()
    private var inFlight: PendingRequest? = null
    private var lastDispatchAtElapsedMs = 0L
    private var dispatchScheduled = false
    private var disconnectListenerRegistered = false

    private val dispatchRunnable = Runnable {
        dispatchScheduled = false
        dispatchNext()
    }

    /**
     * 发起一次异步截图请求。
     *
     * @param timeoutMs 从调用时刻起算的总超时，必须 > 0；超时以 [ScreenshotOutcome.Failure] +
     *   [AccessibilityErrorCode.SCREENSHOT_TIMEOUT] 回调。
     * @param callback 主线程回调，成功/失败恰好一次（取消且回调未送达时除外）。
     * @return 可用于生命周期取消的请求句柄。
     */
    fun capture(
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        callback: (ScreenshotOutcome) -> Unit,
    ): ScreenshotRequest {
        require(timeoutMs > 0L) { "timeoutMs 必须大于 0: $timeoutMs" }
        val request = ScreenshotRequest(nextRequestId.getAndIncrement())
        val requestedAt = SystemClock.elapsedRealtime()
        mainHandler.post { enqueue(request, requestedAt, timeoutMs, callback) }
        return request
    }

    internal fun cancelRequest(id: Long) {
        val action = Runnable { cancelOnMain(id) }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run()
        } else {
            mainHandler.post(action)
        }
    }

    private fun ensureDisconnectListener() {
        if (disconnectListenerRegistered) return
        disconnectListenerRegistered = true
        AccessibilityServiceStateStore.addDisconnectListener { error ->
            mainHandler.post { handleServiceDisconnected(error) }
        }
    }

    private fun enqueue(
        request: ScreenshotRequest,
        requestedAtElapsedMs: Long,
        timeoutMs: Long,
        callback: (ScreenshotOutcome) -> Unit,
    ) {
        ensureDisconnectListener()
        if (request.isCancelled) return
        val req = PendingRequest(request.id, request, requestedAtElapsedMs, timeoutMs, callback)
        activeRequests[req.id] = req

        val now = SystemClock.elapsedRealtime()
        val deadline = req.requestedAtElapsedMs + req.timeoutMs
        if (now >= deadline) {
            completeFailure(
                req,
                AccessibilityError(
                    AccessibilityErrorCode.SCREENSHOT_TIMEOUT,
                    "截图超时（${req.timeoutMs}ms，请求进入主线程队列前已超过时限）",
                    now,
                ),
                platformErrorCode = null,
                attemptFailure = false,
                kind = FailureKind.TIMEOUT,
            )
            return
        }

        val rejection = preconditionRejection(now)
        if (rejection != null) {
            val kind = when (rejection.code) {
                AccessibilityErrorCode.NOT_CONNECTED -> FailureKind.NOT_CONNECTED
                AccessibilityErrorCode.SCREENSHOT_CONFIG_INVALID -> FailureKind.CONFIG_INVALID
                else -> FailureKind.CIRCUIT_OPEN
            }
            completeFailure(
                req,
                rejection,
                platformErrorCode = null,
                attemptFailure = false,
                kind = kind,
            )
            return
        }

        val timeoutRunnable = Runnable { handleTimeout(req.id) }
        req.timeoutRunnable = timeoutRunnable
        mainHandler.postDelayed(timeoutRunnable, deadline - now)
        pendingQueue.addLast(req)
        scheduleDispatch()
    }

    /**
     * 提交系统前的前置检查。返回 null 表示允许提交；否则返回复用 T10 错误码的拒绝原因。
     */
    private fun preconditionRejection(now: Long): AccessibilityError? {
        // API < 30（Android 10 及以下）没有 takeScreenshot()：优先给出明确的“需 Android 11+”提示，
        // 不能被“未连接”或平台异常掩盖成模糊失败。
        if (!ScreenshotCapability.isSupported()) {
            return AccessibilityError(
                AccessibilityErrorCode.SCREENSHOT_CONFIG_INVALID,
                ScreenshotCapability.unsupportedMessage(),
                now,
            )
        }
        val service = ScriptAccessibilityService.instance
        if (service == null) {
            return AccessibilityError(
                AccessibilityErrorCode.NOT_CONNECTED,
                "无障碍服务未连接（未开启、已被系统解绑或服务已销毁）",
                now,
            )
        }
        val snapshot = ScriptAccessibilityService.snapshot()
        if (!snapshot.connected) {
            return AccessibilityError(
                AccessibilityErrorCode.NOT_CONNECTED,
                "无障碍服务已断开，无法截图",
                now,
            )
        }
        val config = snapshot.config
        if (snapshot.status != AccessibilityServiceStatus.CONNECTED || config == null || !config.canTakeScreenshot) {
            val detail = when {
                config == null ->
                    "无障碍服务配置缺失，无法确认截图能力: ${snapshot.configWarnings}"
                !config.canTakeScreenshot ->
                    "无障碍服务配置未授予截图能力（canTakeScreenshot=false）: ${snapshot.configWarnings}"
                else ->
                    "无障碍服务配置无效（status=${snapshot.status}）: ${snapshot.configWarnings}"
            }
            return AccessibilityError(AccessibilityErrorCode.SCREENSHOT_CONFIG_INVALID, detail, now)
        }
        val circuitUntil = AccessibilityServiceStateStore.activeScreenshotCircuitOpenUntil(now)
        if (circuitUntil != null) {
            val streak = AccessibilityServiceStateStore.screenshotConsecutiveFailures
            return AccessibilityError(
                AccessibilityErrorCode.SCREENSHOT_FAILED,
                "连续截图失败 ${streak} 次，处于冷却期（剩余 ${circuitUntil - now}ms），暂不请求系统截图",
                now,
            )
        }
        return null
    }

    private fun scheduleDispatch() {
        if (inFlight != null || pendingQueue.isEmpty() || dispatchScheduled) return
        val now = SystemClock.elapsedRealtime()
        val throttleReadyAt = if (lastDispatchAtElapsedMs == 0L) {
            0L
        } else {
            lastDispatchAtElapsedMs + MIN_INTERVAL_MS
        }
        val waitMs = (throttleReadyAt - now).coerceAtLeast(0L)
        if (waitMs == 0L) {
            dispatchNext()
        } else {
            dispatchScheduled = true
            mainHandler.postDelayed(dispatchRunnable, waitMs)
        }
    }

    private fun dispatchNext() {
        if (inFlight != null) return
        while (pendingQueue.isNotEmpty()) {
            val req = pendingQueue.first()
            if (req.completed || req.handle.isCancelled) {
                pendingQueue.removeFirst()
                activeRequests.remove(req.id)
                cancelTimeout(req)
                continue
            }
            val now = SystemClock.elapsedRealtime()
            if (now >= req.requestedAtElapsedMs + req.timeoutMs) {
                pendingQueue.removeFirst()
                completeFailure(
                    req,
                    AccessibilityError(
                        AccessibilityErrorCode.SCREENSHOT_TIMEOUT,
                        "截图超时（${req.timeoutMs}ms，等待系统截图配额期间已超时）",
                        now,
                    ),
                    platformErrorCode = null,
                    attemptFailure = false,
                    kind = FailureKind.TIMEOUT,
                )
                continue
            }
            val throttleReadyAt = if (lastDispatchAtElapsedMs == 0L) {
                0L
            } else {
                lastDispatchAtElapsedMs + MIN_INTERVAL_MS
            }
            if (now < throttleReadyAt) {
                if (!dispatchScheduled) {
                    dispatchScheduled = true
                    mainHandler.postDelayed(dispatchRunnable, throttleReadyAt - now)
                }
                return
            }
            val rejection = preconditionRejection(now)
            if (rejection != null) {
                pendingQueue.removeFirst()
                val kind = when (rejection.code) {
                    AccessibilityErrorCode.NOT_CONNECTED -> FailureKind.NOT_CONNECTED
                    AccessibilityErrorCode.SCREENSHOT_CONFIG_INVALID -> FailureKind.CONFIG_INVALID
                    else -> FailureKind.CIRCUIT_OPEN
                }
                completeFailure(
                    req,
                    rejection,
                    platformErrorCode = null,
                    attemptFailure = false,
                    kind = kind,
                )
                continue
            }
            val service = ScriptAccessibilityService.instance
            if (service == null) {
                pendingQueue.removeFirst()
                completeFailure(
                    req,
                    AccessibilityError(
                        AccessibilityErrorCode.NOT_CONNECTED,
                        "无障碍服务未连接（未开启、已被系统解绑或服务已销毁）",
                        now,
                    ),
                    platformErrorCode = null,
                    attemptFailure = false,
                    kind = FailureKind.NOT_CONNECTED,
                )
                continue
            }
            pendingQueue.removeFirst()
            inFlight = req
            lastDispatchAtElapsedMs = now
            AccessibilityLog.i("screenshot request dispatched: id=${req.id} timeoutMs=${req.timeoutMs}")
            dispatchToSystem(service, req)
            return
        }
    }

    private fun dispatchToSystem(service: ScriptAccessibilityService, req: PendingRequest) {
        val callback = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                var bitmap: Bitmap? = null
                var conversionFailure: Throwable? = null
                try {
                    val buffer = result.hardwareBuffer
                    try {
                        val wrapped = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        bitmap = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                        if (bitmap == null) {
                            conversionFailure = IllegalStateException("wrapHardwareBuffer 返回 null")
                        }
                    } finally {
                        runCatching { buffer.close() }
                    }
                } catch (t: Throwable) {
                    conversionFailure = t
                }
                mainHandler.post {
                    val converted = bitmap
                    if (converted != null && conversionFailure == null) {
                        handleSystemSuccess(req.id, converted)
                    } else {
                        val reason = conversionFailure?.let { "${it::class.java.simpleName}: ${it.message}" }
                            ?: "未知原因"
                        handleSystemFailure(
                            req.id,
                            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR,
                            "截图转换为 Bitmap 失败（$reason）",
                        )
                    }
                }
            }

            override fun onFailure(errorCode: Int) {
                mainHandler.post { handleSystemFailure(req.id, errorCode, null) }
            }
        }
        try {
            service.takeScreenshot(Display.DEFAULT_DISPLAY, callbackExecutor, callback)
        } catch (t: Throwable) {
            if (t is SecurityException) {
                completeFailure(
                    req,
                    AccessibilityError(
                        AccessibilityErrorCode.SCREENSHOT_CONFIG_INVALID,
                        "系统拒绝截图（SecurityException）：缺少 canTakeScreenshot 权限或服务配置失效 (${t.message})",
                        SystemClock.elapsedRealtime(),
                    ),
                    platformErrorCode = null,
                    attemptFailure = false,
                    kind = FailureKind.CONFIG_INVALID,
                    throwable = t,
                )
            } else {
                completeFailure(
                    req,
                    AccessibilityError(
                        AccessibilityErrorCode.SCREENSHOT_FAILED,
                        "调用系统截图接口失败: ${t::class.java.simpleName}: ${t.message}",
                        SystemClock.elapsedRealtime(),
                    ),
                    platformErrorCode = AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR,
                    attemptFailure = true,
                    kind = FailureKind.SYSTEM_FAILURE,
                    throwable = t,
                )
            }
            mainHandler.post { scheduleDispatch() }
        }
    }

    private fun handleSystemSuccess(id: Long, bitmap: Bitmap) {
        val req = activeRequests.remove(id)
        if (req == null || req.completed) {
            val size = "${bitmap.width}x${bitmap.height}"
            runCatching { bitmap.recycle() }
            AccessibilityLog.w("screenshot late success ignored: id=$id size=$size")
            return
        }
        req.completed = true
        cancelTimeout(req)
        if (inFlight === req) inFlight = null
        AccessibilityServiceStateStore.recordScreenshotSuccess()
        AccessibilityLog.i("screenshot success: ${bitmap.width}x${bitmap.height}")
        invokeCallback(req, ScreenshotOutcome.Success(bitmap, SystemClock.elapsedRealtime()))
        scheduleDispatch()
    }

    private fun handleSystemFailure(id: Long, errorCode: Int, detail: String?) {
        val req = activeRequests.remove(id)
        if (req == null) {
            AccessibilityLog.w("screenshot late failure ignored: id=$id errorCode=$errorCode")
            return
        }
        if (req.completed) return
        cancelTimeout(req)
        if (inFlight === req) inFlight = null
        val message = buildString {
            append("系统截图失败（errorCode=$errorCode ")
            append(systemErrorDescription(errorCode))
            append("）")
            if (!detail.isNullOrBlank()) append(": ").append(detail)
        }
        val error = AccessibilityError(
            AccessibilityErrorCode.SCREENSHOT_FAILED,
            message,
            SystemClock.elapsedRealtime(),
        )
        completeFailure(
            req,
            error,
            platformErrorCode = errorCode,
            attemptFailure = true,
            kind = FailureKind.SYSTEM_FAILURE,
        )
        scheduleDispatch()
    }

    private fun handleTimeout(id: Long) {
        val req = activeRequests[id] ?: return
        if (req.completed) return
        val wasInFlight = inFlight === req
        val message = if (wasInFlight) {
            "截图超时（${req.timeoutMs}ms，系统未在时限内回调）"
        } else {
            "截图超时（${req.timeoutMs}ms，等待系统截图配额期间已超时）"
        }
        completeFailure(
            req,
            AccessibilityError(
                AccessibilityErrorCode.SCREENSHOT_TIMEOUT,
                message,
                SystemClock.elapsedRealtime(),
            ),
            platformErrorCode = null,
            attemptFailure = wasInFlight,
            kind = FailureKind.TIMEOUT,
        )
        scheduleDispatch()
    }

    private fun handleServiceDisconnected(disconnect: AccessibilityError) {
        val targets = activeRequests.values.toList()
        if (targets.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        for (req in targets) {
            if (req.completed) continue
            val error = AccessibilityError(
                AccessibilityErrorCode.NOT_CONNECTED,
                "截图等待期间无障碍服务已断开（${disconnect.code}）：${disconnect.message}",
                now,
            )
            completeFailure(
                req,
                error,
                platformErrorCode = null,
                attemptFailure = false,
                kind = FailureKind.WAIT_DISCONNECT,
            )
        }
    }

    private fun cancelOnMain(id: Long) {
        val req = activeRequests.remove(id) ?: return
        if (req.completed) return
        req.completed = true
        cancelTimeout(req)
        pendingQueue.remove(req)
        val wasInFlight = inFlight === req
        if (wasInFlight) inFlight = null
        AccessibilityLog.i("screenshot request cancelled: id=$id inFlight=$wasInFlight")
        scheduleDispatch()
    }

    private fun completeFailure(
        req: PendingRequest,
        error: AccessibilityError,
        platformErrorCode: Int?,
        attemptFailure: Boolean,
        kind: FailureKind,
        throwable: Throwable? = null,
    ) {
        if (req.completed) return
        req.completed = true
        activeRequests.remove(req.id)
        pendingQueue.remove(req)
        cancelTimeout(req)
        if (inFlight === req) inFlight = null

        val (streak, circuitUntil) = AccessibilityServiceStateStore.recordScreenshotFailure(
            error = error,
            attemptFailure = attemptFailure,
            maxConsecutiveFailures = MAX_CONSECUTIVE_FAILURES,
            cooldownMs = FAILURE_COOLDOWN_MS,
        )
        logFailure(req, error, platformErrorCode, kind, throwable)
        if (attemptFailure && streak >= MAX_CONSECUTIVE_FAILURES &&
            circuitUntil != null && circuitUntil > error.atElapsedMs
        ) {
            AccessibilityLog.w(
                "screenshot circuit opened: consecutiveFailures=$streak " +
                    "cooldownMs=$FAILURE_COOLDOWN_MS untilElapsedMs=$circuitUntil",
            )
        }
        invokeCallback(req, ScreenshotOutcome.Failure(error, platformErrorCode))
    }

    private fun logFailure(
        req: PendingRequest,
        error: AccessibilityError,
        platformErrorCode: Int?,
        kind: FailureKind,
        throwable: Throwable?,
    ) {
        when (kind) {
            FailureKind.NOT_CONNECTED ->
                AccessibilityLog.w("screenshot rejected: code=NOT_CONNECTED ${error.message}")
            FailureKind.CONFIG_INVALID ->
                AccessibilityLog.e("screenshot rejected: code=SCREENSHOT_CONFIG_INVALID ${error.message}", throwable)
            FailureKind.CIRCUIT_OPEN ->
                AccessibilityLog.w("screenshot rejected: code=SCREENSHOT_FAILED circuitOpen ${error.message}")
            FailureKind.TIMEOUT ->
                AccessibilityLog.w(
                    "screenshot failed: code=SCREENSHOT_TIMEOUT timeoutMs=${req.timeoutMs} id=${req.id} ${error.message}",
                )
            FailureKind.WAIT_DISCONNECT ->
                AccessibilityLog.w(
                    "screenshot failed: code=NOT_CONNECTED reason=service_disconnected_waiting " +
                        "id=${req.id} ${error.message}",
                )
            FailureKind.SYSTEM_FAILURE -> {
                val line = "screenshot failed: code=SCREENSHOT_FAILED " +
                    "errorCode=${platformErrorCode ?: "none"} id=${req.id} ${error.message}"
                if (throwable != null) {
                    AccessibilityLog.e(line, throwable)
                } else {
                    AccessibilityLog.w(line)
                }
            }
        }
    }

    private fun cancelTimeout(req: PendingRequest) {
        req.timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        req.timeoutRunnable = null
    }

    private fun invokeCallback(req: PendingRequest, outcome: ScreenshotOutcome) {
        try {
            req.callback(outcome)
        } catch (t: Throwable) {
            AccessibilityLog.e("screenshot callback failed: id=${req.id}", t)
        }
    }

    private fun systemErrorDescription(code: Int): String = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "内部错误"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "无截图权限或无障碍访问被拒绝"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "截图间隔过短（平台限频）"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "无效显示"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> "无效窗口"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "安全窗口禁止截图"
        else -> "未知系统错误"
    }
}
