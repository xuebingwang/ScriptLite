package com.scriptlite.image

import kotlin.math.min

/**
 * T26 等待类 API 轮询统计（`waitColor` / `waitMultiColor` / `waitImage`）。
 *
 * 每次 [WaitEngine.waitFor] 开始时重置；无论命中、超时、stop 还是异常都会更新：
 * - [timeoutMs] / [pollMs]：本次等待使用的超时与轮询间隔（毫秒）；
 * - [pollCount]：实际执行的探测次数（含命中轮与失败轮，不含 stop 后未执行的轮次）；
 * - [elapsedNanos] / [elapsedMs]：从开始到命中/超时/stop/异常的总耗时；
 * - [lastError]：等待期间最后一次轮询失败（`CODE: message`），没有失败时为 `null`；
 * - [hit] / [timedOut] / [stopped]：结束原因（命中/超时/被 stop 打断；异常时均为 false）。
 */
class WaitStats {
    var timeoutMs: Long = 0L
    var pollMs: Long = 0L
    var pollCount: Int = 0
    var elapsedNanos: Long = 0L
    var lastError: String? = null
    var hit: Boolean = false
    var timedOut: Boolean = false
    var stopped: Boolean = false

    val elapsedMs: Double
        get() = elapsedNanos / 1_000_000.0

    internal fun reset(timeoutMs: Long, pollMs: Long) {
        this.timeoutMs = timeoutMs
        this.pollMs = pollMs
        pollCount = 0
        elapsedNanos = 0L
        lastError = null
        hit = false
        timedOut = false
        stopped = false
    }

    override fun toString(): String =
        "WaitStats(timeoutMs=$timeoutMs, pollMs=$pollMs, pollCount=$pollCount, " +
            "elapsedMs=${"%.3f".format(java.util.Locale.US, elapsedMs)}, lastError=$lastError, " +
            "hit=$hit, timedOut=$timedOut, stopped=$stopped)"
}

/**
 * 单次轮询结果（T26）：
 * - [Hit]：命中，立即返回 [Hit.value]；
 * - [Miss]：本轮未命中，等待下一轮；
 * - [Failed]：本轮失败（例如截图回调失败），把 `CODE: message` 记入 [WaitStats.lastError] 后继续等待，
 *   不另起错误码体系；错误码由调用方沿用既有模块（NOT_CONNECTED / SCREENSHOT_TIMEOUT 等）。
 */
sealed class WaitPoll<out T> {
    data class Hit<T>(val value: T) : WaitPoll<T>()
    data class Failed(val code: String, val message: String) : WaitPoll<Nothing>()
    data object Miss : WaitPoll<Nothing>()
}

/**
 * T26 等待类 API 的 core-image 正式轮询引擎（不依赖 OpenCV、不新增依赖）。
 *
 * 语义：
 * - 进入后先探测一次（`timeoutMs == 0` 时只探测一次），之后按 [pollMs] 间隔轮询；
 * - 每次探测前与等待间隙（每 [STOP_CHECK_SLICE_MS] 一段）检查 [stopRequested]；停止信号到达后快速返回
 *   `null`（[WaitStats.stopped] = true），不会卡满 [timeoutMs]；这为 T54 阻塞 API 中断提供检查点；
 * - [timeoutMs] 到期返回 `null`（[WaitStats.timedOut] = true）；命中返回探测结果（[WaitStats.hit] = true）；
 * - 参数校验：`timeoutMs >= 0`、`pollMs > 0`，非法抛 [IllegalArgumentException]（由 ScriptHost 转成
 *   既有 `INVALID_ARGUMENT` 错误信封，可观测）；
 * - 探测回调可以抛出异常（例如匹配器参数非法/像素缓冲不可用）：异常直接向上抛出，耗时仍写入 stats；
 * - [poll] 返回的命中对象由调用方按 T23/T24/T25 既有结果格式构造，等待引擎不重新定义匹配结果/坐标语义。
 */
object WaitEngine {
    /** 默认等待超时（与需求/技术方案一致，5 秒）。 */
    const val DEFAULT_TIMEOUT_MS: Long = 5_000L

    /** 默认轮询间隔（与需求/技术方案一致，200ms）。 */
    const val DEFAULT_POLL_MS: Long = 200L

    /** 等待/检测停止信号的最大时间片（50ms，对齐 T54 的 50~200ms 检查要求）。 */
    const val STOP_CHECK_SLICE_MS: Long = 50L

    /** T42 `sleep(ms)` 允许的最大时长（1 小时，拒绝超大/溢出值）。 */
    const val MAX_SLEEP_MS: Long = 3_600_000L

    /** 校验等待参数：超时不能为负，轮询间隔必须为正。 */
    fun validateParameters(timeoutMs: Long, pollMs: Long) {
        require(timeoutMs >= 0L) { "timeoutMs 不能为负数: $timeoutMs" }
        require(pollMs > 0L) { "pollMs 必须大于 0: $pollMs" }
    }

    /** 校验 T42 sleep 时长：不能为负，且不超过 [MAX_SLEEP_MS]。 */
    fun validateSleepMs(ms: Long) {
        require(ms >= 0L) { "sleep ms 不能为负数: $ms" }
        require(ms <= MAX_SLEEP_MS) { "sleep ms 不能超过 ${MAX_SLEEP_MS}ms: $ms" }
    }

    /**
     * T42 可中断延时：复用 [waitFor] 内部同一套 50ms 分片与 [Thread.sleep] 实现，
     * 不另写轮询/睡眠循环；每片前检查 [stopRequested]，stop 或线程中断时提前返回。
     *
     * @param ms 延时毫秒（`0` 表示只检查一次停止信号立即返回，最大 [MAX_SLEEP_MS]）；
     *   非法抛 [IllegalArgumentException]（由 ScriptHost 转成既有 `INVALID_ARGUMENT` 错误信封）
     * @param stopRequested 停止信号检查（每 50ms 一片）
     * @return `true` 到点完成；`false` 被 stop 或线程中断打断
     */
    fun sleepInterruptible(ms: Long, stopRequested: () -> Boolean = { false }): Boolean {
        validateSleepMs(ms)
        return sleepInterruptibly(millisToNanos(ms), stopRequested)
    }

    /**
     * T54 统一阻塞等待机制：把任意可阻塞调用（CountDownLatch、sleep、轮询间隙）按
     * [STOP_CHECK_SLICE_MS] 分片执行，每片前后检查 [stopRequested]。stop 或线程中断时调用
     * [onCancelled]（用于取消截图/手势请求）并返回 `false`；[awaitSlice] 返回 `true` 表示等待完成
     * （也在完成时检查一次 stop，stop 优先）；超时返回 `false`。
     *
     * 各阻塞 API 的脚本侧语义由 `ScriptHost` 统一保证：stop 时返回 `null`（`sleep` 为
     * `undefined`）且不抛宿主错误，随后由 `QuickJsScriptEngine.stop()` 以 `ScriptStoppedException`
     * 收尾；本方法不另起错误码体系。
     */
    fun awaitInterruptible(
        timeoutMs: Long,
        stopRequested: () -> Boolean = { false },
        onCancelled: (() -> Unit)? = null,
        awaitSlice: (Long) -> Boolean,
    ): Boolean {
        require(timeoutMs >= 0L) { "timeoutMs 不能为负数: $timeoutMs" }
        return awaitInterruptibly(
            durationNanos = millisToNanos(timeoutMs),
            stopRequested = stopRequested,
            onCancelled = onCancelled,
            awaitSlice = awaitSlice,
        ) == AwaitStatus.COMPLETED
    }

    /**
     * 轮询执行 [poll] 直到命中、超时或被 [stopRequested] 打断。
     *
     * @param timeoutMs 总等待时长（毫秒，`0` 表示只探测一次）；非法抛 [IllegalArgumentException]
     * @param pollMs 轮询间隔（毫秒，必须大于 0）；非法抛 [IllegalArgumentException]
     * @param stopRequested 停止信号检查（每轮前与等待期间每 50ms 调用）
     * @param stats 轮询统计，每次调用开始时重置
     * @param poll 单次探测；返回 [WaitPoll.Hit]/[WaitPoll.Miss]/[WaitPoll.Failed]
     * @return 命中值；超时、stop 或未命中均返回 `null`
     */
    fun <T : Any> waitFor(
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        pollMs: Long = DEFAULT_POLL_MS,
        stopRequested: () -> Boolean = { false },
        stats: WaitStats = WaitStats(),
        poll: () -> WaitPoll<T>,
    ): T? {
        validateParameters(timeoutMs, pollMs)
        stats.reset(timeoutMs, pollMs)
        val startNanos = System.nanoTime()
        val timeoutNanos = millisToNanos(timeoutMs)
        val pollNanos = millisToNanos(pollMs)
        try {
            var first = true
            while (true) {
                if (stopRequested()) {
                    stats.stopped = true
                    return null
                }
                val elapsedBeforePoll = System.nanoTime() - startNanos
                if (!first && elapsedBeforePoll >= timeoutNanos) {
                    stats.timedOut = true
                    return null
                }
                first = false
                stats.pollCount++
                when (val outcome = poll()) {
                    is WaitPoll.Hit -> {
                        stats.hit = true
                        return outcome.value
                    }
                    is WaitPoll.Failed -> {
                        stats.lastError = "${outcome.code}: ${outcome.message}"
                    }
                    WaitPoll.Miss -> Unit
                }
                if (stopRequested()) {
                    stats.stopped = true
                    return null
                }
                val elapsedAfterPoll = System.nanoTime() - startNanos
                if (elapsedAfterPoll >= timeoutNanos) {
                    stats.timedOut = true
                    return null
                }
                val sleepNanos = min(pollNanos, timeoutNanos - elapsedAfterPoll)
                if (!sleepInterruptibly(sleepNanos, stopRequested)) {
                    stats.stopped = true
                    return null
                }
            }
        } finally {
            stats.elapsedNanos = (System.nanoTime() - startNanos).coerceAtLeast(0L)
        }
    }

    /** 分段等待，每段最多 [STOP_CHECK_SLICE_MS]；stop 或线程中断时返回 false，到点返回 true。 */
    private fun sleepInterruptibly(durationNanos: Long, stopRequested: () -> Boolean): Boolean {
        return awaitInterruptibly(
            durationNanos = durationNanos,
            stopRequested = stopRequested,
            onCancelled = null,
            awaitSlice = { sliceMs ->
                Thread.sleep(sliceMs)
                false
            },
        ) == AwaitStatus.TIMED_OUT
    }

    /**
     * T54 共享阻塞分片实现（不依赖具体阻塞原语）：
     * - [awaitSlice] 收到本片最多等待毫秒数，返回 true 表示完成；
     * - 每片前、片后检查 [stopRequested]，stop/线程中断时触发 [onCancelled] 并返回 [AwaitStatus.STOPPED]；
     * - 到达总时长返回 [AwaitStatus.TIMED_OUT]（sleep 视为正常到点）。
     */
    private fun awaitInterruptibly(
        durationNanos: Long,
        stopRequested: () -> Boolean,
        onCancelled: (() -> Unit)?,
        awaitSlice: (Long) -> Boolean,
    ): AwaitStatus {
        if (stopRequested()) {
            onCancelled?.invoke()
            return AwaitStatus.STOPPED
        }
        if (durationNanos <= 0L) return AwaitStatus.TIMED_OUT
        val startNanos = System.nanoTime()
        while (true) {
            if (stopRequested()) {
                onCancelled?.invoke()
                return AwaitStatus.STOPPED
            }
            val remainingNanos = durationNanos - (System.nanoTime() - startNanos)
            if (remainingNanos <= 0L) return AwaitStatus.TIMED_OUT
            val sliceNanos = min(remainingNanos, STOP_CHECK_SLICE_MS * 1_000_000L)
            val sliceMs = ((sliceNanos + 999_999L) / 1_000_000L).coerceAtLeast(1L)
            val completed = try {
                awaitSlice(sliceMs)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                onCancelled?.invoke()
                return AwaitStatus.STOPPED
            }
            if (completed) {
                if (stopRequested()) {
                    onCancelled?.invoke()
                    return AwaitStatus.STOPPED
                }
                return AwaitStatus.COMPLETED
            }
            if (stopRequested()) {
                onCancelled?.invoke()
                return AwaitStatus.STOPPED
            }
        }
    }

    private enum class AwaitStatus { COMPLETED, TIMED_OUT, STOPPED }

    private fun millisToNanos(millis: Long): Long =
        if (millis <= 0L) 0L
        else if (millis > Long.MAX_VALUE / 1_000_000L) Long.MAX_VALUE
        else millis * 1_000_000L
}
