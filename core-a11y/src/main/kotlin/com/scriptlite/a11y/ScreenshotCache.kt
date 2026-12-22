package com.scriptlite.a11y

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** 缓存帧的来源。 */
enum class ScreenshotCacheSource {
    /** TTL 内命中已有缓存帧，未请求系统截图。 */
    HIT,

    /** 本轮由该调用发起系统截图并写入新缓存帧。 */
    REFRESH,

    /** 合并到进行中的刷新，共享同一新缓存帧（未额外请求系统截图）。 */
    COALESCED,

    /** 刷新失败，回退到缓存中上一帧（可能已过 TTL）。 */
    STALE_FALLBACK,
}

/**
 * 缓存帧的只读借用视图。
 *
 * 所有权与生命周期：
 * - [bitmap] 由 [ScreenshotCache] 持有，调用方**只读**，不得 recycle，也不得在回调返回后继续持有；
 * - 刷新替换、容量淘汰、显式 [ScreenshotCache.invalidate]、服务断开/重连都会回收旧 Bitmap，
 *   回调返回后继续访问旧引用可能抛异常；
 * - 需要跨回调/跨线程持有，请调用 [copyBitmap] 取得所有权明确的新 Bitmap（调用方负责 recycle），
 *   或在回调内立即交给 T22 `PixelBuffer`（构造时复制像素到 IntArray，不持有 Bitmap）。
 */
data class ScreenshotFrame(
    val bitmap: Bitmap,
    val capturedAtElapsedMs: Long,
    val generation: Long,
    val source: ScreenshotCacheSource,
    val ageMsAtDelivery: Long,
    val stale: Boolean,
    val refreshError: AccessibilityError? = null,
    val refreshPlatformErrorCode: Int? = null,
) {
    val width: Int get() = bitmap.width
    val height: Int get() = bitmap.height

    /** 复制一份所有权归调用方的 ARGB_8888 Bitmap；调用方负责 recycle。 */
    fun copyBitmap(): Bitmap {
        return bitmap.copy(Bitmap.Config.ARGB_8888, false)
            ?: throw IllegalStateException("复制缓存截图失败（Bitmap.copy 返回 null）")
    }
}

/** [ScreenshotCache.get] 的结果：成功一定有可用帧，失败时没有可用帧（断连/配置无效等不可回退错误）。 */
sealed class ScreenshotCacheResult {
    data class Frame(val frame: ScreenshotFrame) : ScreenshotCacheResult()

    data class Failure(
        val error: AccessibilityError,
        val platformErrorCode: Int? = null,
    ) : ScreenshotCacheResult()
}

/** 缓存请求句柄：只取消本调用方回调，不取消其他等待同一刷新的调用方。 */
class ScreenshotCacheRequest internal constructor(internal val id: Long) {
    private val cancelled = AtomicBoolean(false)

    val isCancelled: Boolean
        get() = cancelled.get()

    fun cancel() {
        if (cancelled.compareAndSet(false, true)) {
            ScreenshotCache.cancelWaiter(id)
        }
    }
}

/** 截图缓存可观测快照，嵌入 [AccessibilityServiceSnapshot.screenshotCache]。 */
data class ScreenshotCacheSnapshot(
    val ttlMs: Long = 400L,
    val capacity: Int = 1,
    val frameCount: Int = 0,
    val hasFrame: Boolean = false,
    val hasFreshFrame: Boolean = false,
    val cachedAtElapsedMs: Long? = null,
    val ageMs: Long? = null,
    val generation: Long = 0L,
    val hitCount: Long = 0L,
    val missCount: Long = 0L,
    val expiredCount: Long = 0L,
    val invalidateCount: Long = 0L,
    val refreshSuccessCount: Long = 0L,
    val refreshFailureCount: Long = 0L,
    val coalescedCount: Long = 0L,
    val staleFallbackCount: Long = 0L,
    val cancelledCount: Long = 0L,
    val refreshCancelledCount: Long = 0L,
    val evictedCount: Long = 0L,
    val recycledCount: Long = 0L,
    val inFlight: Boolean = false,
    val pendingWaiters: Int = 0,
    val lastInvalidateReason: String? = null,
    val lastRefreshError: AccessibilityError? = null,
    val lastRefreshPlatformErrorCode: Int? = null,
)

/**
 * T21 截图缓存与频率衔接层（进程级单例，不持有 Activity/Context）。
 *
 * 策略：
 * - TTL 默认 [DEFAULT_TTL_MS]=400ms（与平台约 333ms 限频、T20 350ms 节流对齐）；
 *   命中不调用 [ScreenshotProvider]；`forceRefresh=true` 跳过命中直接刷新；
 * - 容量默认 1，可配 1..[MAX_CAPACITY]；只保留最近 N 帧，最新帧用于命中/回退，超出淘汰最旧并回收；
 * - 并发未命中/强制刷新合并到同一个 in-flight 请求（coalescing），共享一次系统截图；
 * - 不另起限频：所有系统截图一律经 [ScreenshotProvider]，由 T20 统一做 350ms 串行节流、连续失败熔断与
 *   冷却拒绝；缓存层只做 TTL 短路与请求合并；
 * - 失效条件：显式 [invalidate]、服务断开（同步清空）、服务重连（清空）、服务不可截图（未连接/配置无效时
 *   先清空再交给 T20 拒绝）、刷新失败且不可回退、容量淘汰；
 * - 刷新失败时若缓存中有旧帧且错误不是 NOT_CONNECTED/CONFIG_INVALID，回退旧帧（stale=true，
 *   携带 refreshError），否则返回 [ScreenshotCacheResult.Failure]；
 * - 线程：`get`/`invalidate`/`configure`/`snapshot` 均线程安全，可在任意线程调用；`get` 回调始终在主线程
 *   异步恰好一次（取消且回调未送达除外），不会同步回调。
 */
object ScreenshotCache {
    const val DEFAULT_TTL_MS = 400L
    const val DEFAULT_CAPACITY = 1
    const val MAX_CAPACITY = 8
    const val DEFAULT_TIMEOUT_MS = ScreenshotProvider.DEFAULT_TIMEOUT_MS

    /** 发起者等待超时比 T20 总超时多出的宽限，确保 T20 先产生统一错误码/熔断记录。 */
    private const val INITIATOR_TIMEOUT_GRACE_MS = 250L

    private val NON_FALLBACK_ERROR_CODES = setOf(
        AccessibilityErrorCode.NOT_CONNECTED,
        AccessibilityErrorCode.CONFIG_MISSING,
        AccessibilityErrorCode.CONFIG_INCOMPLETE,
        AccessibilityErrorCode.SCREENSHOT_CONFIG_INVALID,
    )

    private class FrameEntry(
        val bitmap: Bitmap,
        val capturedAtElapsedMs: Long,
        val generation: Long,
    ) {
        var refCount: Int = 0
        var removed: Boolean = false
    }

    private class Waiter(
        val id: Long,
        val request: ScreenshotCacheRequest,
        val callback: (ScreenshotCacheResult) -> Unit,
        val timeoutMs: Long,
        val initiator: Boolean,
    ) {
        var done: Boolean = false
        var timeoutRunnable: Runnable? = null
    }

    private class InFlight(val id: Long) {
        var providerRequest: ScreenshotRequest? = null
        val waiters = mutableListOf<Waiter>()
        var finished: Boolean = false
    }

    private data class ClearedFrames(val count: Int, val recycle: List<Bitmap>)

    private data class Delivery(
        val waiter: Waiter,
        val result: ScreenshotCacheResult,
        val entry: FrameEntry? = null,
    )

    private val lock = Any()
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val nextInFlightId = AtomicLong(1L)
    private val nextWaiterId = AtomicLong(1L)

    private val frames = ArrayDeque<FrameEntry>()
    private var configuredTtlMs = DEFAULT_TTL_MS
    private var configuredCapacity = DEFAULT_CAPACITY
    private var generation = 0L
    private var inFlight: InFlight? = null
    private val waitersById = HashMap<Long, Waiter>()
    private var lastInvalidateReason: String? = null
    private var lastRefreshError: AccessibilityError? = null
    private var lastRefreshPlatformErrorCode: Int? = null

    private var hitCount = 0L
    private var missCount = 0L
    private var expiredCount = 0L
    private var invalidateCount = 0L
    private var refreshSuccessCount = 0L
    private var refreshFailureCount = 0L
    private var coalescedCount = 0L
    private var staleFallbackCount = 0L
    private var cancelledCount = 0L
    private var refreshCancelledCount = 0L
    private var evictedCount = 0L
    private var recycledCount = 0L

    private var disconnectListenerRegistered = false

    init {
        ensureDisconnectListener()
    }

    val ttlMs: Long
        get() = synchronized(lock) { configuredTtlMs }

    val capacity: Int
        get() = synchronized(lock) { configuredCapacity }

    private fun ensureDisconnectListener() {
        synchronized(lock) {
            if (disconnectListenerRegistered) return
            disconnectListenerRegistered = true
        }
        AccessibilityServiceStateStore.addDisconnectListener { error -> onServiceDisconnected(error) }
    }

    /** 配置缓存策略；缩容时立即淘汰最旧帧并回收。 */
    fun configure(ttlMs: Long = DEFAULT_TTL_MS, capacity: Int = DEFAULT_CAPACITY) {
        require(ttlMs > 0L) { "ttlMs 必须大于 0: $ttlMs" }
        require(capacity in 1..MAX_CAPACITY) { "capacity 必须在 1..$MAX_CAPACITY: $capacity" }
        val recycle = mutableListOf<Bitmap>()
        var evicted = 0
        synchronized(lock) {
            configuredTtlMs = ttlMs
            configuredCapacity = capacity
            val removed = mutableListOf<FrameEntry>()
            while (frames.size > capacity) {
                removed += frames.removeFirst()
                evictedCount++
                evicted++
            }
            recycle += retireLocked(removed)
        }
        recycle.forEach { runCatching { it.recycle() } }
        AccessibilityLog.i("screenshot cache configured: ttlMs=$ttlMs capacity=$capacity evicted=$evicted")
    }

    /**
     * 获取截图：TTL 内命中直接返回缓存帧；否则经 T20 刷新（并发请求合并）。
     * 回调在主线程异步恰好一次（取消且回调未送达除外）。
     */
    fun get(
        forceRefresh: Boolean = false,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        callback: (ScreenshotCacheResult) -> Unit,
    ): ScreenshotCacheRequest {
        require(timeoutMs > 0L) { "timeoutMs 必须大于 0: $timeoutMs" }
        val waiterId = nextWaiterId.getAndIncrement()
        val request = ScreenshotCacheRequest(waiterId)
        val now = SystemClock.elapsedRealtime()
        val serviceUsable = isServiceUsable()

        val recycle = mutableListOf<Bitmap>()
        val logs = mutableListOf<String>()
        var immediate: Delivery? = null
        var newWaiter: Waiter? = null
        var startCapture: Pair<InFlight, Long>? = null

        synchronized(lock) {
            if (!serviceUsable && frames.isNotEmpty()) {
                val cleared = clearFramesLocked()
                recycle += cleared.recycle
                invalidateCount++
                lastInvalidateReason = "service_unusable"
                logs += "screenshot cache invalidated: reason=service_unusable frames=${cleared.count} recycled=${cleared.recycle.size}"
            }
            val latest = frames.lastOrNull()
            val age = latest?.let { (now - it.capturedAtElapsedMs).coerceAtLeast(0L) }
            if (!forceRefresh && latest != null && age!! < configuredTtlMs) {
                hitCount++
                latest.refCount++
                val frame = ScreenshotFrame(
                    bitmap = latest.bitmap,
                    capturedAtElapsedMs = latest.capturedAtElapsedMs,
                    generation = latest.generation,
                    source = ScreenshotCacheSource.HIT,
                    ageMsAtDelivery = age,
                    stale = false,
                )
                immediate = Delivery(Waiter(waiterId, request, callback, timeoutMs, initiator = false), ScreenshotCacheResult.Frame(frame), latest)
                logs += "screenshot cache hit: generation=${latest.generation} ageMs=$age ttlMs=$configuredTtlMs size=${latest.bitmap.width}x${latest.bitmap.height}"
            } else {
                missCount++
                val expired = latest != null && age!! >= configuredTtlMs
                if (!forceRefresh && expired) expiredCount++
                val active = inFlight
                if (active != null && !active.finished) {
                    coalescedCount++
                    val waiter = Waiter(waiterId, request, callback, timeoutMs, initiator = false)
                    active.waiters.add(waiter)
                    waitersById[waiterId] = waiter
                    scheduleWaiterTimeoutLocked(waiter, timeoutMs)
                    newWaiter = waiter
                    logs += "screenshot cache miss: forceRefresh=$forceRefresh expired=$expired coalesced=true inFlight=${active.id} ageMs=${age ?: "none"}"
                } else {
                    val inflight = InFlight(nextInFlightId.getAndIncrement())
                    val waiter = Waiter(waiterId, request, callback, timeoutMs, initiator = true)
                    inflight.waiters.add(waiter)
                    waitersById[waiterId] = waiter
                    scheduleWaiterTimeoutLocked(waiter, timeoutMs + INITIATOR_TIMEOUT_GRACE_MS)
                    inFlight = inflight
                    startCapture = inflight to timeoutMs
                    newWaiter = waiter
                    logs += "screenshot cache miss: forceRefresh=$forceRefresh expired=$expired coalesced=false ageMs=${age ?: "none"}"
                }
            }
        }

        recycle.forEach { runCatching { it.recycle() } }
        logs.forEach { AccessibilityLog.i(it) }

        val hit = immediate
        if (hit != null) {
            mainHandler.post { deliver(hit) }
            return request
        }

        val start = startCapture
        if (start != null) {
            val (inflight, captureTimeoutMs) = start
            val providerRequest = try {
                ScreenshotProvider.capture(captureTimeoutMs) { outcome ->
                    onProviderOutcome(inflight.id, outcome)
                }
            } catch (t: Throwable) {
                failCaptureStart(inflight, t)
                return request
            }
            var cancelNow = false
            synchronized(lock) {
                if (inFlight === inflight && !inflight.finished) {
                    inflight.providerRequest = providerRequest
                } else {
                    cancelNow = true
                }
            }
            if (cancelNow) providerRequest.cancel()
        }
        // newWaiter 已在锁内注册并设置超时定时器。
        check(newWaiter != null)
        return request
    }

    private fun scheduleWaiterTimeoutLocked(waiter: Waiter, delayMs: Long) {
        val runnable = Runnable { handleWaiterTimeout(waiter.id) }
        waiter.timeoutRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    }

    /** 显式失效：清空所有缓存帧并回收；取消进行中的刷新并以 SCREENSHOT_FAILED 通知其等待者。 */
    fun invalidate(reason: String = "manual") {
        val recycle = mutableListOf<Bitmap>()
        val logs = mutableListOf<String>()
        var cancelledRefresh: ScreenshotRequest? = null
        val cancelledDeliveries = mutableListOf<Delivery>()
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            val cleared = clearFramesLocked()
            recycle += cleared.recycle
            invalidateCount++
            lastInvalidateReason = reason
            val active = inFlight
            if (active != null && !active.finished) {
                active.finished = true
                inFlight = null
                cancelledRefresh = active.providerRequest
                refreshFailureCount++
                refreshCancelledCount++
                val error = AccessibilityError(
                    AccessibilityErrorCode.SCREENSHOT_FAILED,
                    "截图缓存已失效（reason=$reason），进行中的刷新已取消",
                    now,
                )
                lastRefreshError = error
                lastRefreshPlatformErrorCode = null
                for (w in active.waiters) {
                    if (!w.done) {
                        w.done = true
                        cancelWaiterTimeoutLocked(w)
                        cancelledDeliveries += Delivery(w, ScreenshotCacheResult.Failure(error, null))
                    }
                    waitersById.remove(w.id)
                }
                active.waiters.clear()
                logs += "screenshot cache refresh cancelled: reason=$reason code=${AccessibilityErrorCode.SCREENSHOT_FAILED} waiters=${cancelledDeliveries.size}"
            }
            logs += "screenshot cache invalidated: reason=$reason frames=${cleared.count} recycled=${cleared.recycle.size} waitersCancelled=${cancelledDeliveries.size}"
        }
        recycle.forEach { runCatching { it.recycle() } }
        logs.forEach { AccessibilityLog.i(it) }
        cancelledRefresh?.cancel()
        cancelledDeliveries.forEach { delivery -> mainHandler.post { deliver(delivery) } }
    }

    /** 当前缓存可观测快照（不修改状态、不触发截图）。 */
    fun snapshot(): ScreenshotCacheSnapshot = synchronized(lock) {
        val now = SystemClock.elapsedRealtime()
        val latest = frames.lastOrNull()
        val age = latest?.let { (now - it.capturedAtElapsedMs).coerceAtLeast(0L) }
        val pending = inFlight?.waiters?.count { !it.done && !it.request.isCancelled } ?: 0
        ScreenshotCacheSnapshot(
            ttlMs = configuredTtlMs,
            capacity = configuredCapacity,
            frameCount = frames.size,
            hasFrame = latest != null,
            hasFreshFrame = latest != null && age!! < configuredTtlMs,
            cachedAtElapsedMs = latest?.capturedAtElapsedMs,
            ageMs = age,
            generation = generation,
            hitCount = hitCount,
            missCount = missCount,
            expiredCount = expiredCount,
            invalidateCount = invalidateCount,
            refreshSuccessCount = refreshSuccessCount,
            refreshFailureCount = refreshFailureCount,
            coalescedCount = coalescedCount,
            staleFallbackCount = staleFallbackCount,
            cancelledCount = cancelledCount,
            refreshCancelledCount = refreshCancelledCount,
            evictedCount = evictedCount,
            recycledCount = recycledCount,
            inFlight = inFlight != null,
            pendingWaiters = pending,
            lastInvalidateReason = lastInvalidateReason,
            lastRefreshError = lastRefreshError,
            lastRefreshPlatformErrorCode = lastRefreshPlatformErrorCode,
        )
    }

    internal fun cancelWaiter(waiterId: Long) {
        var cancelProvider: ScreenshotRequest? = null
        var cancelled = false
        synchronized(lock) {
            val waiter = waitersById.remove(waiterId) ?: return
            if (waiter.done) return
            waiter.done = true
            cancelWaiterTimeoutLocked(waiter)
            val active = inFlight
            if (active != null && active.waiters.remove(waiter)) {
                cancelledCount++
                cancelled = true
                if (active.waiters.isEmpty()) {
                    active.finished = true
                    if (inFlight === active) inFlight = null
                    cancelProvider = active.providerRequest
                }
            }
        }
        cancelProvider?.cancel()
        if (cancelled) AccessibilityLog.i("screenshot cache waiter cancelled: id=$waiterId")
    }

    /** 服务断开：同步清空缓存（不取消 in-flight，由 T20 以 NOT_CONNECTED 失败并通知等待者）。 */
    internal fun onServiceDisconnected(error: AccessibilityError) {
        clearOnLifecycleEvent("service_disconnected:${error.code}")
    }

    /** 服务重连：清空旧连接留下的缓存。 */
    internal fun onServiceReconnected() {
        clearOnLifecycleEvent("service_reconnected")
    }

    private fun clearOnLifecycleEvent(reason: String) {
        val recycle = mutableListOf<Bitmap>()
        var clearedCount = 0
        synchronized(lock) {
            if (frames.isNotEmpty()) {
                val cleared = clearFramesLocked()
                recycle += cleared.recycle
                clearedCount = cleared.count
                invalidateCount++
                lastInvalidateReason = reason
            }
        }
        recycle.forEach { runCatching { it.recycle() } }
        if (clearedCount > 0) {
            AccessibilityLog.i("screenshot cache invalidated: reason=$reason frames=$clearedCount recycled=${recycle.size}")
        }
    }

    private fun isServiceUsable(): Boolean {
        val snap = ScriptAccessibilityService.snapshot()
        return snap.connected &&
            snap.status == AccessibilityServiceStatus.CONNECTED &&
            snap.config?.canTakeScreenshot == true
    }

    private fun onProviderOutcome(inFlightId: Long, outcome: ScreenshotOutcome) {
        val now = SystemClock.elapsedRealtime()
        val recycle = mutableListOf<Bitmap>()
        val logs = mutableListOf<String>()
        val deliveries = mutableListOf<Delivery>()

        synchronized(lock) {
            val active = inFlight
            if (active == null || active.id != inFlightId) {
                if (outcome is ScreenshotOutcome.Success) recycle += outcome.bitmap
                logs += "screenshot cache late outcome ignored: inFlight=$inFlightId success=${outcome is ScreenshotOutcome.Success}"
            } else {
                active.finished = true
                inFlight = null
                val waiters = active.waiters.filter { !it.done && !it.request.isCancelled }
                for (w in active.waiters) {
                    if (!w.done) {
                        w.done = true
                        cancelWaiterTimeoutLocked(w)
                    }
                    waitersById.remove(w.id)
                }
                active.waiters.clear()

                when (outcome) {
                    is ScreenshotOutcome.Success -> {
                        val entry = FrameEntry(outcome.bitmap, outcome.capturedAtElapsedMs, ++generation)
                        frames.addLast(entry)
                        refreshSuccessCount++
                        lastRefreshError = null
                        lastRefreshPlatformErrorCode = null
                        val evicted = mutableListOf<FrameEntry>()
                        while (frames.size > configuredCapacity) {
                            evicted += frames.removeFirst()
                            evictedCount++
                        }
                        recycle += retireLocked(evicted)
                        logs += "screenshot cache refresh success: generation=${entry.generation} size=${entry.bitmap.width}x${entry.bitmap.height} waiters=${waiters.size} evicted=${evicted.size}"
                        for (w in waiters) {
                            entry.refCount++
                            val source = if (w.initiator) ScreenshotCacheSource.REFRESH else ScreenshotCacheSource.COALESCED
                            val frame = ScreenshotFrame(
                                bitmap = entry.bitmap,
                                capturedAtElapsedMs = entry.capturedAtElapsedMs,
                                generation = entry.generation,
                                source = source,
                                ageMsAtDelivery = (now - entry.capturedAtElapsedMs).coerceAtLeast(0L),
                                stale = false,
                            )
                            deliveries += Delivery(w, ScreenshotCacheResult.Frame(frame), entry)
                        }
                    }

                    is ScreenshotOutcome.Failure -> {
                        refreshFailureCount++
                        lastRefreshError = outcome.error
                        lastRefreshPlatformErrorCode = outcome.platformErrorCode
                        val latest = frames.lastOrNull()
                        val fallbackAllowed = outcome.error.code !in NON_FALLBACK_ERROR_CODES
                        if (latest != null && fallbackAllowed) {
                            staleFallbackCount++
                            val age = (now - latest.capturedAtElapsedMs).coerceAtLeast(0L)
                            logs += "screenshot cache refresh failed: code=${outcome.error.code} platformErrorCode=${outcome.platformErrorCode ?: "none"} staleFallback=true ageMs=$age waiters=${waiters.size}"
                            for (w in waiters) {
                                latest.refCount++
                                val frame = ScreenshotFrame(
                                    bitmap = latest.bitmap,
                                    capturedAtElapsedMs = latest.capturedAtElapsedMs,
                                    generation = latest.generation,
                                    source = ScreenshotCacheSource.STALE_FALLBACK,
                                    ageMsAtDelivery = age,
                                    stale = true,
                                    refreshError = outcome.error,
                                    refreshPlatformErrorCode = outcome.platformErrorCode,
                                )
                                deliveries += Delivery(w, ScreenshotCacheResult.Frame(frame), latest)
                            }
                        } else {
                            if (latest != null) {
                                val cleared = clearFramesLocked()
                                recycle += cleared.recycle
                                invalidateCount++
                                lastInvalidateReason = "refresh_failed:${outcome.error.code}"
                                logs += "screenshot cache invalidated: reason=refresh_failed:${outcome.error.code} frames=${cleared.count} recycled=${cleared.recycle.size}"
                            }
                            logs += "screenshot cache refresh failed: code=${outcome.error.code} platformErrorCode=${outcome.platformErrorCode ?: "none"} staleFallback=false waiters=${waiters.size}"
                            for (w in waiters) {
                                deliveries += Delivery(w, ScreenshotCacheResult.Failure(outcome.error, outcome.platformErrorCode))
                            }
                        }
                    }
                }
            }
        }

        recycle.forEach { runCatching { it.recycle() } }
        logs.forEach { AccessibilityLog.i(it) }
        deliveries.forEach { deliver(it) }
    }

    private fun failCaptureStart(inflight: InFlight, throwable: Throwable) {
        val now = SystemClock.elapsedRealtime()
        val error = AccessibilityError(
            AccessibilityErrorCode.SCREENSHOT_FAILED,
            "启动截图缓存刷新失败: ${throwable::class.java.simpleName}: ${throwable.message}",
            now,
        )
        val deliveries = mutableListOf<Delivery>()
        synchronized(lock) {
            if (inFlight === inflight) inFlight = null
            inflight.finished = true
            refreshFailureCount++
            lastRefreshError = error
            lastRefreshPlatformErrorCode = null
            val latest = frames.lastOrNull()
            for (w in inflight.waiters) {
                if (!w.done) {
                    w.done = true
                    cancelWaiterTimeoutLocked(w)
                }
                waitersById.remove(w.id)
                if (!w.request.isCancelled) {
                    if (latest != null) {
                        latest.refCount++
                        val frame = ScreenshotFrame(
                            bitmap = latest.bitmap,
                            capturedAtElapsedMs = latest.capturedAtElapsedMs,
                            generation = latest.generation,
                            source = ScreenshotCacheSource.STALE_FALLBACK,
                            ageMsAtDelivery = (now - latest.capturedAtElapsedMs).coerceAtLeast(0L),
                            stale = true,
                            refreshError = error,
                            refreshPlatformErrorCode = null,
                        )
                        deliveries += Delivery(w, ScreenshotCacheResult.Frame(frame), latest)
                    } else {
                        deliveries += Delivery(w, ScreenshotCacheResult.Failure(error, null))
                    }
                }
            }
            inflight.waiters.clear()
            if (latest != null && deliveries.any { it.entry != null }) staleFallbackCount++
        }
        AccessibilityLog.e("screenshot cache refresh failed: code=SCREENSHOT_FAILED startError", throwable)
        deliveries.forEach { deliver(it) }
    }

    private fun handleWaiterTimeout(waiterId: Long) {
        val waiter: Waiter
        val cancelProvider: ScreenshotRequest?
        var cancelledInFlight = false
        synchronized(lock) {
            waiter = waitersById.remove(waiterId) ?: return
            if (waiter.done) return
            waiter.done = true
            cancelWaiterTimeoutLocked(waiter)
            val active = inFlight
            cancelProvider = if (active != null && active.waiters.remove(waiter) && active.waiters.isEmpty()) {
                active.finished = true
                if (inFlight === active) inFlight = null
                cancelledInFlight = true
                val error = AccessibilityError(
                    AccessibilityErrorCode.SCREENSHOT_TIMEOUT,
                    "截图缓存刷新超时（${waiter.timeoutMs}ms）",
                    SystemClock.elapsedRealtime(),
                )
                lastRefreshError = error
                lastRefreshPlatformErrorCode = null
                refreshFailureCount++
                active.providerRequest
            } else {
                null
            }
        }
        cancelProvider?.cancel()
        AccessibilityLog.w("screenshot cache waiter timeout: id=$waiterId timeoutMs=${waiter.timeoutMs} cancelledInFlight=$cancelledInFlight")
        val error = AccessibilityError(
            AccessibilityErrorCode.SCREENSHOT_TIMEOUT,
            "等待截图缓存刷新超时（${waiter.timeoutMs}ms）",
            SystemClock.elapsedRealtime(),
        )
        deliver(Delivery(waiter, ScreenshotCacheResult.Failure(error, null)))
    }

    private fun deliver(delivery: Delivery) {
        try {
            if (!delivery.waiter.request.isCancelled) {
                runCatching { delivery.waiter.callback(delivery.result) }.onFailure {
                    AccessibilityLog.e("screenshot cache callback failed: id=${delivery.waiter.id}", it)
                }
            }
        } finally {
            delivery.entry?.let { releaseEntry(it) }
        }
    }

    private fun releaseEntry(entry: FrameEntry) {
        var bitmap: Bitmap? = null
        synchronized(lock) {
            entry.refCount = (entry.refCount - 1).coerceAtLeast(0)
            if (entry.removed && entry.refCount == 0) {
                bitmap = entry.bitmap
                recycledCount++
            }
        }
        bitmap?.let { runCatching { it.recycle() } }
    }

    private fun retireLocked(entries: Collection<FrameEntry>): List<Bitmap> {
        val recycle = ArrayList<Bitmap>()
        for (entry in entries) {
            if (entry.removed) continue
            entry.removed = true
            if (entry.refCount == 0) {
                recycle += entry.bitmap
                recycledCount++
            }
        }
        return recycle
    }

    private fun clearFramesLocked(): ClearedFrames {
        if (frames.isEmpty()) return ClearedFrames(0, emptyList())
        val entries = frames.toList()
        frames.clear()
        val recycle = retireLocked(entries)
        return ClearedFrames(entries.size, recycle)
    }

    private fun cancelWaiterTimeoutLocked(waiter: Waiter) {
        waiter.timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        waiter.timeoutRunnable = null
    }
}
