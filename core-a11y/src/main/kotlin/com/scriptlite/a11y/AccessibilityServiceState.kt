package com.scriptlite.a11y

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class AccessibilityLogEntry(
    val atElapsedMs: Long,
    val level: String,
    val message: String,
)

/**
 * 统一日志入口：
 * - 写入 logcat（tag: [TAG]），便于 `adb logcat -s ScriptLiteA11y` 观测；
 * - 同时在内存中保留最近 [MAX_RECENT_ENTRIES] 条日志（[recentEntries]），
 *   当设备 logcat 不可读取时（部分厂商 ROM）仍可通过状态快照/验收 demo 导出日志证据。
 *   仅本地有界内存，不持久化、不上传。
 */
object AccessibilityLog {
    const val TAG = "ScriptLiteA11y"
    private const val MAX_RECENT_ENTRIES = 200
    private val recent = ArrayDeque<AccessibilityLogEntry>()

    fun i(message: String) {
        record("I", message)
        runCatching { Log.i(TAG, message) }
    }

    fun w(message: String) {
        record("W", message)
        runCatching { Log.w(TAG, message) }
    }

    fun e(message: String, throwable: Throwable? = null) {
        val detail = if (throwable == null) {
            message
        } else {
            "$message (${throwable::class.java.simpleName}: ${throwable.message})"
        }
        record("E", detail)
        runCatching {
            if (throwable == null) Log.e(TAG, message) else Log.e(TAG, message, throwable)
        }
    }

    fun recentEntries(): List<AccessibilityLogEntry> = synchronized(recent) { recent.toList() }

    private fun record(level: String, message: String) {
        val entry = AccessibilityLogEntry(SystemClock.elapsedRealtime(), level, message)
        synchronized(recent) {
            if (recent.size >= MAX_RECENT_ENTRIES) recent.removeFirst()
            recent.addLast(entry)
        }
    }
}

enum class AccessibilityServiceStatus {
    /** 服务未连接（未开启、被解绑、被销毁或进程尚未绑定）。 */
    DISCONNECTED,

    /** 服务已连接，且 XML 配置校验通过。 */
    CONNECTED,

    /** 服务已连接，但配置缺失/不完整（例如缺少 canTakeScreenshot 能力）。 */
    CONFIG_INVALID,
}

enum class AccessibilityErrorCode {
    NOT_CONNECTED,
    CONFIG_MISSING,
    CONFIG_INCOMPLETE,
    UNBOUND,
    DESTROYED,
    INTERRUPTED,
    EVENT_HANDLER_ERROR,
    SCREENSHOT_CONFIG_INVALID,
    SCREENSHOT_FAILED,
    SCREENSHOT_TIMEOUT,
    NODE_ROOT_UNAVAILABLE,
    NODE_READ_FAILED,
    EMPTY_SELECTOR,
    INVALID_SELECTOR,
    NODE_NOT_FOUND,
    NODE_STALE,
    NODE_ACTION_FAILED,
    NODE_NOT_EDITABLE,
    GESTURE_CONFIG_INVALID,
    GESTURE_FAILED,
    GESTURE_TIMEOUT,
    GESTURE_CANCELLED,
}

/** 服务连接状态变化类型（T11/T14 状态广播复用）。 */
enum class AccessibilityServiceChange {
    CONNECTED,
    CONFIG_INVALID,
    DISCONNECTED,
}

data class AccessibilityGestureSnapshot(
    val successCount: Long = 0L,
    val failureCount: Long = 0L,
    val cancelCount: Long = 0L,
    val timeoutCount: Long = 0L,
    val lastGestureAtElapsedMs: Long? = null,
    val lastGestureSuccess: Boolean? = null,
    val lastGestureError: AccessibilityError? = null,
)

data class AccessibilityError(
    val code: AccessibilityErrorCode,
    val message: String,
    val atElapsedMs: Long,
)

data class AccessibilityEventStats(
    val totalEvents: Long = 0L,
    val acceptedEvents: Long = 0L,
    val filteredEvents: Long = 0L,
    val lastEventType: Int? = null,
    val lastEventPackage: String? = null,
    val lastEventClassName: String? = null,
    val lastEventAtElapsedMs: Long? = null,
    val suppressedEventLogs: Long = 0L,
)

data class AccessibilityConfigSummary(
    val eventTypes: Int,
    val notificationTimeoutMs: Long,
    val capabilities: Int,
    val canRetrieveWindowContent: Boolean,
    val canPerformGestures: Boolean,
    val canTakeScreenshot: Boolean,
)

data class AccessibilityConfigValidation(
    val summary: AccessibilityConfigSummary?,
    val warnings: List<String>,
) {
    val valid: Boolean get() = summary != null && warnings.isEmpty()
}

/**
 * 服务状态快照：供 T10 验收观测，后续 T11（状态展示/引导）、T14（断连恢复）复用。
 * 所有字段均为本地内存状态，不持久化、不上传。
 */
data class AccessibilityServiceSnapshot(
    val status: AccessibilityServiceStatus,
    val connected: Boolean,
    val connectionCount: Int,
    val connectedAtElapsedMs: Long?,
    val disconnectedAtElapsedMs: Long?,
    val lastDisconnect: AccessibilityError?,
    val lastError: AccessibilityError?,
    val configWarnings: List<String>,
    val config: AccessibilityConfigSummary?,
    val policyPackageAllowlist: Set<String>?,
    val eventLogThrottleMs: Long,
    val eventStats: AccessibilityEventStats,
    val lastScreenshotAtElapsedMs: Long?,
    val lastScreenshotError: AccessibilityError?,
    val screenshotSuccessCount: Long,
    val screenshotFailureCount: Long,
    val screenshotConsecutiveFailures: Int,
    /** 当前连续失败熔断的解除时间；未处于熔断冷却中（或已到期）时为 null。 */
    val screenshotCircuitOpenUntilElapsedMs: Long?,
    /** T21 截图缓存/频率衔接层的可观测快照。 */
    val screenshotCache: ScreenshotCacheSnapshot = ScreenshotCacheSnapshot(),
    /** T13 手势执行的可观测快照。 */
    val gesture: AccessibilityGestureSnapshot = AccessibilityGestureSnapshot(),
)

/**
 * 事件过滤与日志节流策略。
 *
 * - [packageAllowlist] 为 `null` 时**不按包名过滤**（默认，自动化需要观察任意前台应用）；
 *   设为非空集合时仅接受集合内包名的事件，其余计入 `filteredEvents`；
 * - [logThrottleMs] 只控制 logcat/状态日志的输出频率，**不丢弃事件**，事件计数仍全部累加；
 *   系统层事件节流由 XML 的 `android:notificationTimeout="100"` 生效。
 */
data class AccessibilityEventPolicy(
    val packageAllowlist: Set<String>? = null,
    val logThrottleMs: Long = 1_000L,
) {
    init {
        require(logThrottleMs >= 0L) { "logThrottleMs 不能为负数: $logThrottleMs" }
        require(packageAllowlist == null || packageAllowlist.none { it.isBlank() }) {
            "packageAllowlist 不能包含空包名"
        }
    }

    fun accepts(packageName: String?): Boolean {
        val allowlist = packageAllowlist ?: return true
        return packageName != null && packageName in allowlist
    }
}

/** 校验 `AccessibilityServiceInfo` 是否包含正式服务配置要求的全部能力。 */
object AccessibilityServiceConfigValidator {
    private const val EXPECTED_EVENT_MASK =
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED

    fun validate(info: AccessibilityServiceInfo?): AccessibilityConfigValidation {
        if (info == null) {
            return AccessibilityConfigValidation(
                summary = null,
                warnings = listOf(
                    "serviceInfo 为空：meta-data @xml/accessibility_service_config 可能缺失或配置读取失败",
                ),
            )
        }
        val capabilities = info.capabilities
        val canRetrieve =
            capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT != 0
        val canGestures = capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0
        val canScreenshot = capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT != 0
        val warnings = mutableListOf<String>()
        if (!canRetrieve) warnings += "缺少 android:canRetrieveWindowContent=true"
        if (!canGestures) warnings += "缺少 android:canPerformGestures=true"
        if (!canScreenshot) warnings += "缺少 android:canTakeScreenshot=true"
        if (info.eventTypes and EXPECTED_EVENT_MASK != EXPECTED_EVENT_MASK) {
            warnings += "事件类型未同时包含 typeWindowStateChanged|typeWindowContentChanged（当前=0x${info.eventTypes.toString(16)}）"
        }
        if (info.notificationTimeout <= 0L) {
            warnings += "系统事件节流未启用（android:notificationTimeout=${info.notificationTimeout}）"
        }
        val summary = AccessibilityConfigSummary(
            eventTypes = info.eventTypes,
            notificationTimeoutMs = info.notificationTimeout,
            capabilities = capabilities,
            canRetrieveWindowContent = canRetrieve,
            canPerformGestures = canGestures,
            canTakeScreenshot = canScreenshot,
        )
        return AccessibilityConfigValidation(summary = summary, warnings = warnings.toList())
    }
}

/** 进程内状态存储；由 [ScriptAccessibilityService] 与 [AccessibilityScreenshot] 共同更新。 */
internal object AccessibilityServiceStateStore {
    @Volatile
    var status: AccessibilityServiceStatus = AccessibilityServiceStatus.DISCONNECTED
        private set

    @Volatile
    var connectedAtElapsedMs: Long? = null
        private set

    @Volatile
    var disconnectedAtElapsedMs: Long? = null
        private set

    @Volatile
    var lastDisconnect: AccessibilityError? = null
        private set

    @Volatile
    var lastError: AccessibilityError? = null
        private set

    @Volatile
    var configWarnings: List<String> = emptyList()
        private set

    @Volatile
    var config: AccessibilityConfigSummary? = null
        private set

    @Volatile
    var lastScreenshotAtElapsedMs: Long? = null
        private set

    @Volatile
    var lastScreenshotError: AccessibilityError? = null
        private set

    @Volatile
    var screenshotConsecutiveFailures: Int = 0
        private set

    @Volatile
    var screenshotCircuitOpenUntilElapsedMs: Long? = null
        private set

    @Volatile
    var lastEventType: Int? = null
        private set

    @Volatile
    var lastEventPackage: String? = null
        private set

    @Volatile
    var lastEventClassName: String? = null
        private set

    @Volatile
    var lastEventAtElapsedMs: Long? = null
        private set

    @Volatile
    var lastGestureAtElapsedMs: Long? = null
        private set

    @Volatile
    var lastGestureSuccess: Boolean? = null
        private set

    @Volatile
    var lastGestureError: AccessibilityError? = null
        private set

    private val connectionCount = AtomicInteger(0)
    private val totalEvents = AtomicLong(0L)
    private val acceptedEvents = AtomicLong(0L)
    private val filteredEvents = AtomicLong(0L)
    private val suppressedEventLogs = AtomicLong(0L)
    private val screenshotSuccessCount = AtomicLong(0L)
    private val screenshotFailureCount = AtomicLong(0L)
    private val gestureSuccessCount = AtomicLong(0L)
    private val gestureFailureCount = AtomicLong(0L)
    private val gestureCancelCount = AtomicLong(0L)
    private val gestureTimeoutCount = AtomicLong(0L)
    private val disconnectListeners = CopyOnWriteArraySet<(AccessibilityError) -> Unit>()
    private val stateListeners = CopyOnWriteArraySet<(AccessibilityServiceChange) -> Unit>()

    fun addDisconnectListener(listener: (AccessibilityError) -> Unit) {
        disconnectListeners.add(listener)
    }

    fun removeDisconnectListener(listener: (AccessibilityError) -> Unit) {
        disconnectListeners.remove(listener)
    }

    /** 连接/配置/断开状态广播（T11/T14 复用）；监听器回调线程为状态变化发生线程。 */
    fun addStateListener(listener: (AccessibilityServiceChange) -> Unit) {
        stateListeners.add(listener)
    }

    fun removeStateListener(listener: (AccessibilityServiceChange) -> Unit) {
        stateListeners.remove(listener)
    }

    private fun notifyStateListeners(change: AccessibilityServiceChange) {
        stateListeners.forEach { listener ->
            runCatching { listener(change) }.onFailure {
                AccessibilityLog.e("state listener failed", it)
            }
        }
    }

    /** 当前处于冷却中的熔断截止时间；已到期返回 null。 */
    fun activeScreenshotCircuitOpenUntil(now: Long = now()): Long? =
        screenshotCircuitOpenUntilElapsedMs?.takeIf { it > now }

    fun now(): Long = SystemClock.elapsedRealtime()

    fun onConnected(validation: AccessibilityConfigValidation, newConnection: Boolean) {
        val now = now()
        config = validation.summary
        configWarnings = validation.warnings
        if (newConnection) {
            connectedAtElapsedMs = now
            disconnectedAtElapsedMs = null
            connectionCount.incrementAndGet()
            resetScreenshotCircuit()
        }
        if (validation.valid) {
            status = AccessibilityServiceStatus.CONNECTED
            lastError = null
            notifyStateListeners(AccessibilityServiceChange.CONNECTED)
        } else {
            status = AccessibilityServiceStatus.CONFIG_INVALID
            lastError = AccessibilityError(
                code = if (validation.summary == null) {
                    AccessibilityErrorCode.CONFIG_MISSING
                } else {
                    AccessibilityErrorCode.CONFIG_INCOMPLETE
                },
                message = validation.warnings.joinToString("; "),
                atElapsedMs = now,
            )
            notifyStateListeners(AccessibilityServiceChange.CONFIG_INVALID)
        }
    }

    fun onDisconnected(error: AccessibilityError) {
        status = AccessibilityServiceStatus.DISCONNECTED
        disconnectedAtElapsedMs = error.atElapsedMs
        lastDisconnect = error
        resetScreenshotCircuit()
        disconnectListeners.forEach { listener ->
            runCatching { listener(error) }.onFailure {
                AccessibilityLog.e("disconnect listener failed", it)
            }
        }
        notifyStateListeners(AccessibilityServiceChange.DISCONNECTED)
    }

    fun recordError(error: AccessibilityError) {
        lastError = error
    }

    fun recordScreenshotSuccess() {
        val now = now()
        lastScreenshotAtElapsedMs = now
        lastScreenshotError = null
        if (lastError?.let { it.code in SCREENSHOT_ERROR_CODES } == true) {
            lastError = null
        }
        screenshotSuccessCount.incrementAndGet()
        resetScreenshotCircuit()
    }

    fun recordGestureSuccess() {
        val now = now()
        lastGestureAtElapsedMs = now
        lastGestureSuccess = true
        lastGestureError = null
        gestureSuccessCount.incrementAndGet()
        if (lastError?.let { it.code in GESTURE_ERROR_CODES } == true) {
            lastError = null
        }
    }

    fun recordGestureFailure(error: AccessibilityError, cancelled: Boolean = false, timedOut: Boolean = false) {
        lastGestureAtElapsedMs = error.atElapsedMs
        lastGestureSuccess = false
        lastGestureError = error
        lastError = error
        gestureFailureCount.incrementAndGet()
        if (cancelled) gestureCancelCount.incrementAndGet()
        if (timedOut) gestureTimeoutCount.incrementAndGet()
    }

    private val GESTURE_ERROR_CODES = setOf(
        AccessibilityErrorCode.GESTURE_CONFIG_INVALID,
        AccessibilityErrorCode.GESTURE_FAILED,
        AccessibilityErrorCode.GESTURE_TIMEOUT,
        AccessibilityErrorCode.GESTURE_CANCELLED,
    )

    private val SCREENSHOT_ERROR_CODES = setOf(
        AccessibilityErrorCode.NOT_CONNECTED,
        AccessibilityErrorCode.CONFIG_MISSING,
        AccessibilityErrorCode.CONFIG_INCOMPLETE,
        AccessibilityErrorCode.SCREENSHOT_CONFIG_INVALID,
        AccessibilityErrorCode.SCREENSHOT_FAILED,
        AccessibilityErrorCode.SCREENSHOT_TIMEOUT,
    )

    /**
     * 记录一次截图失败；[attemptFailure] 表示是否属于已经提交给系统后仍失败/超时的尝试
     * （用于连续失败计数与熔断）。未连接、配置无效、排队超时、熔断拒绝、等待中断连不计入连续尝试失败。
     * 返回更新后的（连续失败次数，熔断截止时间）。
     */
    @Synchronized
    fun recordScreenshotFailure(
        error: AccessibilityError,
        attemptFailure: Boolean,
        maxConsecutiveFailures: Int,
        cooldownMs: Long,
    ): Pair<Int, Long?> {
        lastScreenshotError = error
        lastError = error
        screenshotFailureCount.incrementAndGet()
        if (attemptFailure) {
            val streak = screenshotConsecutiveFailures + 1
            screenshotConsecutiveFailures = streak
            if (streak >= maxConsecutiveFailures) {
                screenshotCircuitOpenUntilElapsedMs = error.atElapsedMs + cooldownMs
            }
        }
        return screenshotConsecutiveFailures to screenshotCircuitOpenUntilElapsedMs
    }

    @Synchronized
    private fun resetScreenshotCircuit() {
        screenshotConsecutiveFailures = 0
        screenshotCircuitOpenUntilElapsedMs = null
    }

    fun onEventAccepted(eventType: Int, packageName: String?, className: String?) {
        totalEvents.incrementAndGet()
        acceptedEvents.incrementAndGet()
        lastEventType = eventType
        lastEventPackage = packageName
        lastEventClassName = className
        lastEventAtElapsedMs = now()
    }

    fun onEventFiltered() {
        totalEvents.incrementAndGet()
        filteredEvents.incrementAndGet()
    }

    fun addSuppressedEventLogs(count: Long) {
        if (count > 0L) suppressedEventLogs.addAndGet(count)
    }

    fun snapshot(
        connected: Boolean,
        policy: AccessibilityEventPolicy,
    ): AccessibilityServiceSnapshot {
        return AccessibilityServiceSnapshot(
            status = status,
            connected = connected,
            connectionCount = connectionCount.get(),
            connectedAtElapsedMs = connectedAtElapsedMs,
            disconnectedAtElapsedMs = disconnectedAtElapsedMs,
            lastDisconnect = lastDisconnect,
            lastError = lastError,
            configWarnings = configWarnings,
            config = config,
            policyPackageAllowlist = policy.packageAllowlist,
            eventLogThrottleMs = policy.logThrottleMs,
            eventStats = AccessibilityEventStats(
                totalEvents = totalEvents.get(),
                acceptedEvents = acceptedEvents.get(),
                filteredEvents = filteredEvents.get(),
                lastEventType = lastEventType,
                lastEventPackage = lastEventPackage,
                lastEventClassName = lastEventClassName,
                lastEventAtElapsedMs = lastEventAtElapsedMs,
                suppressedEventLogs = suppressedEventLogs.get(),
            ),
            lastScreenshotAtElapsedMs = lastScreenshotAtElapsedMs,
            lastScreenshotError = lastScreenshotError,
            screenshotSuccessCount = screenshotSuccessCount.get(),
            screenshotFailureCount = screenshotFailureCount.get(),
            screenshotConsecutiveFailures = screenshotConsecutiveFailures,
            screenshotCircuitOpenUntilElapsedMs = activeScreenshotCircuitOpenUntil(),
            screenshotCache = ScreenshotCache.snapshot(),
            gesture = AccessibilityGestureSnapshot(
                successCount = gestureSuccessCount.get(),
                failureCount = gestureFailureCount.get(),
                cancelCount = gestureCancelCount.get(),
                timeoutCount = gestureTimeoutCount.get(),
                lastGestureAtElapsedMs = lastGestureAtElapsedMs,
                lastGestureSuccess = lastGestureSuccess,
                lastGestureError = lastGestureError,
            ),
        )
    }
}
