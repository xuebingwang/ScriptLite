package com.scriptlite.app

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** T55 日志级别：脚本 `log()` 与宿主正常事件为 INFO，参数/失败/停止提示为 WARN，异常摘要为 ERROR。 */
enum class ScriptLogLevel(val label: String) {
    INFO("INFO"),
    WARN("WARN"),
    ERROR("ERROR"),
}

/**
 * T55 结构化日志记录：通过 [ScriptHost] 的 `onLog` 回调按产生顺序逐个投递。
 *
 * [sequence] 在同一脚本执行内单调递增（由宿主在投递时分配），[timestampMs] 为日志产生时的
 * `System.currentTimeMillis()`，[message] 保持既有日志正文（不改变 `sleep`/`wait*` 等断言文本）。
 */
data class ScriptLogEntry(
    val sequence: Long,
    val timestampMs: Long,
    val level: ScriptLogLevel,
    val message: String,
) {
    /** UI 可读格式：`[HH:mm:ss.SSS][LEVEL] message`（时间戳与级别均来自结构化回调）。 */
    fun formatLine(): String {
        val time = TIME_FORMATTER.format(Instant.ofEpochMilli(timestampMs))
        return "[$time][${level.label}] $message"
    }

    companion object {
        private val TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US).withZone(ZoneId.systemDefault())
    }
}

/**
 * T55 有界日志缓冲：限制总行数与总字符数，超出时淘汰最旧日志并记录省略条数，避免大日志导致 UI/内存失控。
 * 单条超长消息也会截断，防止单个巨大 `log()` 撑爆缓冲。线程安全（脚本线程追加、主线程读取/清空）。
 */
class ScriptLogBuffer(
    private val maxLines: Int = MAX_LOG_LINES,
    private val maxChars: Int = MAX_LOG_CHARS,
) {
    data class Snapshot(
        val entries: List<ScriptLogEntry>,
        val droppedCount: Int,
        val truncatedEntries: Int,
    )

    private val entries = ArrayDeque<ScriptLogEntry>()
    private var totalChars = 0
    private var droppedCount = 0
    private var truncatedEntries = 0

    @Synchronized
    fun append(entry: ScriptLogEntry) {
        val message = if (entry.message.length > MAX_ENTRY_CHARS) {
            truncatedEntries++
            entry.message.take(MAX_ENTRY_CHARS) + "…（单条日志已截断）"
        } else {
            entry.message
        }
        val stored = if (message === entry.message) entry else entry.copy(message = message)
        entries.addLast(stored)
        totalChars += stored.message.length
        while (entries.size > maxLines || (totalChars > maxChars && entries.size > 1)) {
            val removed = entries.removeFirst()
            totalChars -= removed.message.length
            droppedCount++
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        totalChars = 0
        droppedCount = 0
        truncatedEntries = 0
    }

    @Synchronized
    fun snapshot(): Snapshot = Snapshot(entries.toList(), droppedCount, truncatedEntries)

    companion object {
        /** 与 T64 设计一致的默认行数上限。 */
        const val MAX_LOG_LINES: Int = 2000

        /** 默认总字符上限（512 KiB），避免超长日志文本占用过多内存。 */
        const val MAX_LOG_CHARS: Int = 512 * 1024

        /** 单条日志保留的最大字符数。 */
        const val MAX_ENTRY_CHARS: Int = 4096
    }
}
