package com.scriptlite.a11y

import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * T30 正式节点选择器：对不可变节点快照做 AND 语义的条件匹配。
 *
 * 支持字段：`text` / `textContains` / `viewId` / `description`（JS 侧字段名为 `desc`）/
 * `className` / `clickable`。至少需要一个条件；空选择器由 [NodeSelectorParser] 拒绝（`EMPTY_SELECTOR`）。
 */
data class NodeSelector(
    val text: String? = null,
    val textContains: String? = null,
    val viewId: String? = null,
    val description: String? = null,
    val className: String? = null,
    val clickable: Boolean? = null,
) {
    val isEmpty: Boolean
        get() = text == null && textContains == null && viewId == null &&
            description == null && className == null && clickable == null

    fun matches(node: AccessibilityNodeSnapshot): Boolean {
        if (text != null && node.text != text) return false
        if (textContains != null) {
            val value = node.text ?: return false
            if (!value.contains(textContains)) return false
        }
        if (viewId != null && node.viewId != viewId) return false
        if (description != null && node.description != description) return false
        if (className != null && node.className != className) return false
        if (clickable != null && node.clickable != clickable) return false
        return true
    }

    fun describe(): String = buildList {
        text?.let { add("text=$it") }
        textContains?.let { add("textContains=$it") }
        viewId?.let { add("viewId=$it") }
        description?.let { add("desc=$it") }
        className?.let { add("className=$it") }
        clickable?.let { add("clickable=$it") }
    }.joinToString(", ")
}

/** 选择器解析结果（把 JS/宿主传入的 Map 转成正式 [NodeSelector]）。 */
sealed class NodeSelectorParseResult {
    data class Ok(val selector: NodeSelector) : NodeSelectorParseResult()
    data class Error(val errorCode: AccessibilityErrorCode, val message: String) : NodeSelectorParseResult()
}

/**
 * T30 选择器解析：校验空选择器、字段类型与空字符串。
 *
 * - 没有任何条件（`null`/`{}`/只有 `maxResults` 等选项）-> `EMPTY_SELECTOR`；
 * - 字段类型不符或为空/空白字符串 -> `INVALID_SELECTOR`；
 * - 未知键忽略（选项校验由调用方负责，为后续扩展保留兼容）。
 */
object NodeSelectorParser {
    const val EMPTY_MESSAGE =
        "节点选择器不能为空：至少提供一个条件（text/textContains/viewId/desc/className/clickable）"

    fun parse(raw: Map<*, *>?): NodeSelectorParseResult {
        if (raw == null) {
            return NodeSelectorParseResult.Error(AccessibilityErrorCode.EMPTY_SELECTOR, EMPTY_MESSAGE)
        }
        var firstError: NodeSelectorParseResult.Error? = null

        fun stringField(key: String): String? {
            if (!raw.containsKey(key)) return null
            val value = raw[key] ?: return null
            if (value !is String) {
                if (firstError == null) {
                    firstError = NodeSelectorParseResult.Error(
                        AccessibilityErrorCode.INVALID_SELECTOR,
                        "$key 需要字符串",
                    )
                }
                return null
            }
            if (value.isBlank()) {
                if (firstError == null) {
                    firstError = NodeSelectorParseResult.Error(
                        AccessibilityErrorCode.INVALID_SELECTOR,
                        "$key 不能为空字符串",
                    )
                }
                return null
            }
            return value
        }

        val text = stringField("text")
        val textContains = stringField("textContains")
        val viewId = stringField("viewId")
        val description = stringField("desc")
        val className = stringField("className")
        var clickable: Boolean? = null
        if (raw.containsKey("clickable")) {
            when (val value = raw["clickable"]) {
                null -> Unit
                is Boolean -> clickable = value
                else -> if (firstError == null) {
                    firstError = NodeSelectorParseResult.Error(
                        AccessibilityErrorCode.INVALID_SELECTOR,
                        "clickable 需要布尔值",
                    )
                }
            }
        }
        firstError?.let { return it }

        val selector = NodeSelector(
            text = text,
            textContains = textContains,
            viewId = viewId,
            description = description,
            className = className,
            clickable = clickable,
        )
        if (selector.isEmpty) {
            return NodeSelectorParseResult.Error(AccessibilityErrorCode.EMPTY_SELECTOR, EMPTY_MESSAGE)
        }
        return NodeSelectorParseResult.Ok(selector)
    }
}

/**
 * T30 节点定位信息（不持有系统 `AccessibilityNodeInfo`，可在节点回收后安全保存）。
 *
 * [path] 是从活动窗口根节点到目标节点的子节点下标序列；其余字段为身份指纹（不含 `text`，
 * 因为 T32 `setText` 会改变文本但节点本身未失效）。
 */
data class NodeLocator(
    val path: List<Int>,
    val packageName: String?,
    val className: String?,
    val viewId: String?,
    val description: String?,
    val bounds: Rect?,
)

/** 节点句柄解析结果。 */
sealed class NodeHandleResolution {
    /** 句柄仍对应活动窗口中的同一节点；[snapshot] 为最新只读快照。 */
    data class Alive(
        val handleId: Long,
        val snapshot: AccessibilityNodeSnapshot,
        val locator: NodeLocator,
    ) : NodeHandleResolution()

    /** 节点已失效：活动窗口变化、路径消失或身份指纹不符（错误码 `NODE_STALE`）。 */
    data class Stale(
        val handleId: Long,
        val message: String,
    ) : NodeHandleResolution()

    /** 读取节点树失败（`NOT_CONNECTED`/`NODE_ROOT_UNAVAILABLE` 等）。 */
    data class Failure(
        val errorCode: AccessibilityErrorCode,
        val message: String,
    ) : NodeHandleResolution()
}

/** 节点查找结果。 */
sealed class NodeFindResult {
    data class Success(
        val handles: List<NodeHandle>,
        val stats: NodeReadStats,
        val matchedCount: Int,
        val resultsTruncated: Boolean,
    ) : NodeFindResult()

    data class Failure(
        val errorCode: AccessibilityErrorCode,
        val message: String,
        val stats: NodeReadStats? = null,
    ) : NodeFindResult()
}

/** T31 节点存在性查询结果：不存在是正常结果，参数/连接/读取失败才是 [Failure]。 */
sealed class NodeExistsResult {
    data class Success(
        val exists: Boolean,
        val stats: NodeReadStats,
    ) : NodeExistsResult()

    data class Failure(
        val errorCode: AccessibilityErrorCode,
        val message: String,
        val stats: NodeReadStats? = null,
    ) : NodeExistsResult()
}

/** T32 节点操作结果（`click` / `setText`）。 */
sealed class NodeActionResult {
    data class Success(
        val handleId: Long,
        val action: String,
        val method: String,
        val fallback: Boolean,
        val fallbackReason: String?,
        val elapsedMs: Double,
        val x: Int? = null,
        val y: Int? = null,
        val text: String? = null,
    ) : NodeActionResult()

    data class Failure(
        val handleId: Long?,
        val errorCode: AccessibilityErrorCode,
        val message: String,
        val fallback: Boolean = false,
        val fallbackReason: String? = null,
        val elapsedMs: Double = 0.0,
    ) : NodeActionResult()
}

/**
 * T30 正式节点句柄：脚本通过 `findNodes` 拿到节点对象后，可持有 [handleId] 与只读快照。
 *
 * 句柄不持有系统 `AccessibilityNodeInfo`（T12 遍历结束即回收），而是保存 [locator]；
 * 每次解析重新读取活动窗口节点树并按路径 + 身份指纹校验：
 * - T31 在 [resolve]/[isStale] 之上实现 `exists()` / `waitExist(ms)`；
 * - T32 按 [NodeLocator.path] 定位当前系统节点，执行 `ACTION_CLICK` / `ACTION_SET_TEXT`
 *   （`click` 失败时可按 bounds 走 T13 坐标点击兜底）；失效统一返回 `NODE_STALE`。
 */
class NodeHandle internal constructor(
    val handleId: Long,
    val snapshot: AccessibilityNodeSnapshot,
    val locator: NodeLocator,
    val createdAtElapsedMs: Long,
) {
    fun resolve(limits: NodeReadLimits = NodeReadLimits()): NodeHandleResolution =
        AccessibilityNodeSelector.resolveHandle(handleId, limits)

    fun isStale(limits: NodeReadLimits = NodeReadLimits()): Boolean =
        resolve(limits) !is NodeHandleResolution.Alive

    /** T32：点击节点（优先 `ACTION_CLICK`，失败按 bounds 坐标点击回退）。 */
    fun click(limits: NodeReadLimits = NodeReadLimits()): NodeActionResult =
        AccessibilityNodeSelector.click(handleId, limits)

    /** T32：向可编辑节点写入文本（`ACTION_SET_TEXT`）。 */
    fun setText(text: String, limits: NodeReadLimits = NodeReadLimits()): NodeActionResult =
        AccessibilityNodeSelector.setText(handleId, text, limits)
}

/** 进程级节点句柄表；脚本开始/结束时由宿主清理，避免跨脚本持有旧句柄。 */
internal object NodeHandleStore {
    private val nextId = AtomicLong(0L)
    private val handles = LinkedHashMap<Long, NodeHandle>()

    @Synchronized
    fun register(
        snapshot: AccessibilityNodeSnapshot,
        locator: NodeLocator,
    ): NodeHandle {
        val id = nextId.incrementAndGet()
        val handle = NodeHandle(
            handleId = id,
            snapshot = snapshot,
            locator = locator,
            createdAtElapsedMs = SystemClock.elapsedRealtime(),
        )
        handles[id] = handle
        return handle
    }

    @Synchronized
    fun get(id: Long): NodeHandle? = handles[id]

    @Synchronized
    fun clear() {
        handles.clear()
    }

    @Synchronized
    fun size(): Int = handles.size
}

/**
 * T30 正式节点选择器/句柄入口（`core-a11y`）：
 * - [find]（`Map` 重载）：解析并校验选择器，再读取活动窗口节点树过滤，返回 [NodeHandle] 列表；
 * - [find]（[NodeSelector] 重载）：同上，供 Kotlin 调用方直接使用正式选择器对象；
 * - [resolveHandle]：解析句柄当前状态（Alive/Stale/Failure），失效记录 `NODE_STALE` 并写日志；
 * - [clearHandles]：脚本生命周期结束时清理所有句柄。
 *
 * 失败路径均记录到 `AccessibilityServiceStateStore.lastError` 与 [AccessibilityLog]：
 * - 选择器为空 -> `EMPTY_SELECTOR`；
 * - 字段非法 -> `INVALID_SELECTOR`；
 * - 未匹配 -> `NODE_NOT_FOUND`；
 * - 句柄失效 -> `NODE_STALE`；
 * - T54 停止信号（`stopRequested()`）在节点读取/匹配/手势等待分片中检查到 true 时，
 *   返回 `INTERRUPTED` 失败结果（不抛宿主错误，`ScriptHost` 将其映射为脚本侧 `null` 并由
 *   `QuickJsScriptEngine.stop()` 以 `ScriptStoppedException` 收尾）。
 */
object AccessibilityNodeSelector {
    const val DEFAULT_MAX_RESULTS = 50
    const val MAX_RESULTS_CAP = 500

    fun find(
        raw: Map<*, *>?,
        limits: NodeReadLimits = NodeReadLimits(),
        maxResults: Int = DEFAULT_MAX_RESULTS,
        stopRequested: () -> Boolean = { false },
    ): NodeFindResult {
        return when (val parsed = NodeSelectorParser.parse(raw)) {
            is NodeSelectorParseResult.Error ->
                failure(null, parsed.errorCode, parsed.message)
            is NodeSelectorParseResult.Ok ->
                find(parsed.selector, limits, maxResults, stopRequested)
        }
    }

    fun find(
        selector: NodeSelector,
        limits: NodeReadLimits = NodeReadLimits(),
        maxResults: Int = DEFAULT_MAX_RESULTS,
        stopRequested: () -> Boolean = { false },
    ): NodeFindResult {
        require(maxResults >= 1) { "maxResults 必须大于 0: $maxResults" }
        if (selector.isEmpty) {
            return failure(null, AccessibilityErrorCode.EMPTY_SELECTOR, NodeSelectorParser.EMPTY_MESSAGE)
        }
        if (stopRequested()) {
            return NodeFindResult.Failure(AccessibilityErrorCode.INTERRUPTED, "节点查找被停止信号中断")
        }
        val read = AccessibilityNodeReader.readActiveWindow(limits, stopRequested)
        val success = when (read) {
            is NodeReadResult.Failure -> return NodeFindResult.Failure(read.errorCode, read.message, read.stats)
            is NodeReadResult.Success -> read
        }

        val matched = collectMatchesInTree(success.root, selector, stopRequested)
        if (matched == null) {
            return NodeFindResult.Failure(
                AccessibilityErrorCode.INTERRUPTED,
                "节点查找被停止信号中断",
                success.stats,
            )
        }

        if (matched.isEmpty()) {
            return failure(
                success.stats,
                AccessibilityErrorCode.NODE_NOT_FOUND,
                "节点选择器未匹配到节点: ${selector.describe()}",
            )
        }
        val resultsTruncated = matched.size > maxResults
        val handles = matched.take(maxResults).map { (path, node) ->
            NodeHandleStore.register(shallow(node), locatorFor(path, node))
        }
        return NodeFindResult.Success(
            handles = handles,
            stats = success.stats,
            matchedCount = matched.size,
            resultsTruncated = resultsTruncated,
        )
    }

    /**
     * T31 节点存在性查询：复用 T30 选择器解析与节点树读取。
     * 未匹配返回 [NodeExistsResult.Success]（`exists=false`），不写 lastError；
     * 空选择器/字段非法/未连接/读取失败返回 [NodeExistsResult.Failure] 并记录 lastError/日志。
     */
    fun exists(
        raw: Map<*, *>?,
        limits: NodeReadLimits = NodeReadLimits(),
        stopRequested: () -> Boolean = { false },
    ): NodeExistsResult {
        return when (val parsed = NodeSelectorParser.parse(raw)) {
            is NodeSelectorParseResult.Error ->
                existsFailure(null, parsed.errorCode, parsed.message)
            is NodeSelectorParseResult.Ok -> exists(parsed.selector, limits, stopRequested)
        }
    }

    fun exists(
        selector: NodeSelector,
        limits: NodeReadLimits = NodeReadLimits(),
        stopRequested: () -> Boolean = { false },
    ): NodeExistsResult {
        if (selector.isEmpty) {
            return existsFailure(null, AccessibilityErrorCode.EMPTY_SELECTOR, NodeSelectorParser.EMPTY_MESSAGE)
        }
        if (stopRequested()) {
            return NodeExistsResult.Failure(AccessibilityErrorCode.INTERRUPTED, "节点存在查询被停止信号中断")
        }
        val read = AccessibilityNodeReader.readActiveWindow(limits, stopRequested)
        val success = when (read) {
            is NodeReadResult.Failure -> return NodeExistsResult.Failure(read.errorCode, read.message, read.stats)
            is NodeReadResult.Success -> read
        }
        val found = containsSelectorMatch(success.root, selector, stopRequested)
        if (stopRequested()) {
            return NodeExistsResult.Failure(
                AccessibilityErrorCode.INTERRUPTED,
                "节点存在查询被停止信号中断",
                success.stats,
            )
        }
        return NodeExistsResult.Success(exists = found, stats = success.stats)
    }

    /**
     * T32 点击节点：先按句柄定位当前系统节点并尝试 `ACTION_CLICK`；
     * 若 `performAction` 返回 false/抛异常，则按节点 bounds 中心调用 T13
     * [AccessibilityGestureExecutor.click] 坐标回退，并记录 `fallbackReason`。
     * 未连接 -> `NOT_CONNECTED`；句柄失效 -> `NODE_STALE`；回退失败 -> 手势错误码或 `NODE_ACTION_FAILED`。
     */
    fun click(
        handleId: Long,
        limits: NodeReadLimits = NodeReadLimits(),
        gestureTimeoutMs: Long = AccessibilityGestureExecutor.DEFAULT_TIMEOUT_MS,
        stopRequested: () -> Boolean = { false },
    ): NodeActionResult {
        val startNanos = System.nanoTime()
        if (stopRequested()) {
            return NodeActionResult.Failure(
                handleId, AccessibilityErrorCode.INTERRUPTED, "节点点击被停止信号中断", elapsedMs = elapsedMs(startNanos),
            )
        }
        if (!ScriptAccessibilityService.isConnected) {
            return actionFailure(
                handleId, AccessibilityErrorCode.NOT_CONNECTED, "无障碍服务未连接，无法点击节点", startNanos = startNanos,
            )
        }
        return when (val lookup = lookupRawNode(handleId, limits, stopRequested)) {
            is RawLookup.Stale -> actionFailure(
                handleId, AccessibilityErrorCode.NODE_STALE, lookup.message, startNanos = startNanos, alreadyLogged = true,
            )
            is RawLookup.Failure -> actionFailure(
                handleId, lookup.errorCode, lookup.message, startNanos = startNanos, alreadyLogged = true,
            )
            is RawLookup.Ok -> {
                try {
                    val node = lookup.node
                    if (stopRequested()) {
                        return NodeActionResult.Failure(
                            handleId, AccessibilityErrorCode.INTERRUPTED, "节点点击被停止信号中断",
                            elapsedMs = elapsedMs(startNanos),
                        )
                    }
                    var performFailure: String? = null
                    val performed = try {
                        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    } catch (t: Throwable) {
                        performFailure = "performAction(ACTION_CLICK) 异常: ${t::class.java.simpleName}: ${t.message}"
                        false
                    }
                    if (performed) {
                        if (stopRequested()) {
                            return NodeActionResult.Failure(
                                handleId, AccessibilityErrorCode.INTERRUPTED, "节点点击被停止信号中断",
                                elapsedMs = elapsedMs(startNanos),
                            )
                        }
                        val elapsed = elapsedMs(startNanos)
                        AccessibilityLog.i(
                            "node click success: handleId=$handleId method=performAction fallback=false elapsedMs=$elapsed",
                        )
                        return NodeActionResult.Success(
                            handleId = handleId,
                            action = "click",
                            method = "performAction",
                            fallback = false,
                            fallbackReason = null,
                            elapsedMs = elapsed,
                        )
                    }
                    val reason = performFailure ?: "performAction(ACTION_CLICK) 返回 false"
                    val bounds = Rect()
                    runCatching { node.getBoundsInScreen(bounds) }
                    if (bounds.width() <= 0 || bounds.height() <= 0) {
                        return actionFailure(
                            handleId,
                            AccessibilityErrorCode.NODE_ACTION_FAILED,
                            "节点点击失败：$reason；节点 bounds 无效无法坐标回退点击: $bounds",
                            fallback = false,
                            fallbackReason = reason,
                            startNanos = startNanos,
                        )
                    }
                    val centerX = bounds.centerX()
                    val centerY = bounds.centerY()
                    gestureClick(handleId, centerX, centerY, reason, gestureTimeoutMs, startNanos, stopRequested)
                } finally {
                    lookup.recycle()
                }
            }
        }
    }

    /**
     * T32 设置节点文本：按句柄定位当前系统节点并校验 `editable`，执行 `ACTION_SET_TEXT`。
     * 未连接 -> `NOT_CONNECTED`；句柄失效 -> `NODE_STALE`；不可编辑 -> `NODE_NOT_EDITABLE`；
     * `performAction` 失败 -> `NODE_ACTION_FAILED`（消息包含 editable/enabled/className 原因）。
     */
    fun setText(
        handleId: Long,
        text: String,
        limits: NodeReadLimits = NodeReadLimits(),
        stopRequested: () -> Boolean = { false },
    ): NodeActionResult {
        val startNanos = System.nanoTime()
        if (stopRequested()) {
            return NodeActionResult.Failure(
                handleId, AccessibilityErrorCode.INTERRUPTED, "节点 setText 被停止信号中断",
                elapsedMs = elapsedMs(startNanos),
            )
        }
        if (!ScriptAccessibilityService.isConnected) {
            return actionFailure(
                handleId, AccessibilityErrorCode.NOT_CONNECTED, "无障碍服务未连接，无法设置节点文本",
                startNanos = startNanos,
            )
        }
        return when (val lookup = lookupRawNode(handleId, limits, stopRequested)) {
            is RawLookup.Stale -> actionFailure(
                handleId, AccessibilityErrorCode.NODE_STALE, lookup.message, startNanos = startNanos, alreadyLogged = true,
            )
            is RawLookup.Failure -> actionFailure(
                handleId, lookup.errorCode, lookup.message, startNanos = startNanos, alreadyLogged = true,
            )
            is RawLookup.Ok -> {
                try {
                    val node = lookup.node
                    val editable = node.isEditable
                    val enabled = node.isEnabled
                    val className = node.className?.toString()
                    if (!editable) {
                        return actionFailure(
                            handleId,
                            AccessibilityErrorCode.NODE_NOT_EDITABLE,
                            "节点不可编辑（editable=false, enabled=$enabled, className=$className），无法 setText",
                            startNanos = startNanos,
                        )
                    }
                    val arguments = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                    }
                    if (stopRequested()) {
                        return NodeActionResult.Failure(
                            handleId, AccessibilityErrorCode.INTERRUPTED, "节点 setText 被停止信号中断",
                            elapsedMs = elapsedMs(startNanos),
                        )
                    }
                    val performed = try {
                        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
                    } catch (t: Throwable) {
                        return actionFailure(
                            handleId,
                            AccessibilityErrorCode.NODE_ACTION_FAILED,
                            "performAction(ACTION_SET_TEXT) 异常: ${t::class.java.simpleName}: ${t.message}" +
                                "（editable=$editable, enabled=$enabled, className=$className）",
                            startNanos = startNanos,
                        )
                    }
                    if (!performed) {
                        return actionFailure(
                            handleId,
                            AccessibilityErrorCode.NODE_ACTION_FAILED,
                            "performAction(ACTION_SET_TEXT) 返回 false（editable=$editable, enabled=$enabled, className=$className）",
                            startNanos = startNanos,
                        )
                    }
                    val elapsed = elapsedMs(startNanos)
                    AccessibilityLog.i(
                        "node setText success: handleId=$handleId method=performAction textLength=${text.length} elapsedMs=$elapsed",
                    )
                    NodeActionResult.Success(
                        handleId = handleId,
                        action = "setText",
                        method = "performAction",
                        fallback = false,
                        fallbackReason = null,
                        elapsedMs = elapsed,
                        text = text,
                    )
                } finally {
                    lookup.recycle()
                }
            }
        }
    }

    fun resolveHandle(
        handleId: Long,
        limits: NodeReadLimits = NodeReadLimits(),
        stopRequested: () -> Boolean = { false },
    ): NodeHandleResolution {
        val handle = NodeHandleStore.get(handleId)
            ?: return stale(handleId, "节点句柄已失效（不存在或已随脚本清理）: handleId=$handleId")
        if (stopRequested()) {
            return NodeHandleResolution.Failure(
                AccessibilityErrorCode.INTERRUPTED,
                "节点句柄解析被停止信号中断",
            )
        }
        val read = AccessibilityNodeReader.readActiveWindow(limits, stopRequested)
        if (read is NodeReadResult.Failure) {
            return NodeHandleResolution.Failure(read.errorCode, read.message)
        }
        val root = (read as NodeReadResult.Success).root
        return resolveHandleInTree(handleId, root, handle.locator, stopRequested)
    }

    /** 对给定节点树快照执行句柄解析（与 [resolveHandle] 同一失效判定，供单测直接覆盖边界）。 */
    internal fun resolveHandleInTree(
        handleId: Long,
        root: AccessibilityNodeSnapshot,
        locator: NodeLocator,
        stopRequested: () -> Boolean = { false },
    ): NodeHandleResolution {
        if (root.packageName != locator.packageName) {
            return stale(
                handleId,
                "活动窗口已变化（包名 ${locator.packageName} -> ${root.packageName}），节点已失效",
            )
        }
        var current = root
        for ((depth, index) in locator.path.withIndex()) {
            if (stopRequested()) {
                return NodeHandleResolution.Failure(
                    AccessibilityErrorCode.INTERRUPTED,
                    "节点句柄解析被停止信号中断",
                )
            }
            if (index !in current.children.indices) {
                return stale(
                    handleId,
                    "节点路径已不存在（深度 $depth，期望子节点下标 $index，当前子节点数 ${current.children.size}），节点已失效",
                )
            }
            current = current.children[index]
        }
        if (!sameIdentity(locator, current)) {
            return stale(
                handleId,
                "节点身份指纹已变化（期望 class=${locator.className} id=${locator.viewId} " +
                    "bounds=${locator.bounds}，当前 class=${current.className} id=${current.viewId} " +
                    "bounds=${current.boundsInScreen}），节点已失效",
            )
        }
        return NodeHandleResolution.Alive(
            handleId = handleId,
            snapshot = shallow(current),
            locator = locatorFor(locator.path, current),
        )
    }

    /** 清理全部句柄（脚本开始/结束时调用）；旧 handleId 之后解析会返回 `NODE_STALE`。 */
    fun clearHandles() {
        NodeHandleStore.clear()
    }

    fun handleCount(): Int = NodeHandleStore.size()

    /**
     * 在节点树快照中按前序遍历收集匹配节点与子节点下标路径；收到停止信号返回 `null`。
     * 与 [find] 使用同一匹配/路径/截断语义，供单测直接覆盖选择器遍历边界。
     */
    internal fun collectMatchesInTree(
        root: AccessibilityNodeSnapshot,
        selector: NodeSelector,
        stopRequested: () -> Boolean = { false },
    ): List<Pair<List<Int>, AccessibilityNodeSnapshot>>? {
        val matched = ArrayList<Pair<List<Int>, AccessibilityNodeSnapshot>>()
        var stopped = false
        fun visit(node: AccessibilityNodeSnapshot, path: List<Int>) {
            if (stopped) return
            if (stopRequested()) {
                stopped = true
                return
            }
            if (selector.matches(node)) matched += path to node
            node.children.forEachIndexed { index, child ->
                if (stopped) return
                visit(child, path + index)
            }
        }
        visit(root, emptyList())
        return if (stopped || stopRequested()) null else matched
    }

    private fun containsSelectorMatch(
        root: AccessibilityNodeSnapshot,
        selector: NodeSelector,
        stopRequested: () -> Boolean = { false },
    ): Boolean {
        val stack = ArrayDeque<AccessibilityNodeSnapshot>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            if (stopRequested()) return false
            val node = stack.removeLast()
            if (selector.matches(node)) return true
            node.children.forEach { stack.addLast(it) }
        }
        return false
    }

    private fun existsFailure(
        stats: NodeReadStats?,
        code: AccessibilityErrorCode,
        message: String,
    ): NodeExistsResult.Failure {
        recordError(code, message)
        AccessibilityLog.e("node exists failed: code=$code $message")
        return NodeExistsResult.Failure(code, message, stats)
    }

    private fun gestureClick(
        handleId: Long,
        x: Int,
        y: Int,
        fallbackReason: String,
        timeoutMs: Long,
        startNanos: Long,
        stopRequested: () -> Boolean = { false },
    ): NodeActionResult {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return actionFailure(
                handleId,
                AccessibilityErrorCode.NODE_ACTION_FAILED,
                "节点点击失败：$fallbackReason；主线程不能同步等待坐标回退点击",
                fallback = true,
                fallbackReason = fallbackReason,
                startNanos = startNanos,
            )
        }
        val latch = CountDownLatch(1)
        val outcome = AtomicReference<GestureOutcome?>()
        val request = try {
            AccessibilityGestureExecutor.click(
                x.toFloat(),
                y.toFloat(),
                timeoutMs = timeoutMs,
                callback = { o ->
                    outcome.set(o)
                    latch.countDown()
                },
            )
        } catch (t: Throwable) {
            return actionFailure(
                handleId,
                AccessibilityErrorCode.GESTURE_FAILED,
                "节点点击失败：$fallbackReason；坐标回退点击提交失败: ${t::class.java.simpleName}: ${t.message}",
                fallback = true,
                fallbackReason = fallbackReason,
                startNanos = startNanos,
            )
        }
        // T54：与 WaitEngine 一致的 50ms 分片 stop 检查（core-a11y 不依赖 core-image，故在本模块实现同一契约）。
        val waitStartNanos = System.nanoTime()
        val totalWaitNanos = (timeoutMs + 800L) * 1_000_000L
        var delivered = false
        var stopped = false
        while (true) {
            if (stopRequested()) {
                stopped = true
                break
            }
            val remainingMs = ((totalWaitNanos - (System.nanoTime() - waitStartNanos)) + 999_999L) / 1_000_000L
            if (remainingMs <= 0L) break
            val sliceMs = minOf(remainingMs, 50L)
            val sliceDone = try {
                latch.await(sliceMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                stopped = true
                true
            }
            if (stopped) break
            if (sliceDone) {
                if (stopRequested()) {
                    stopped = true
                    break
                }
                delivered = true
                break
            }
        }
        if (!delivered) {
            runCatching { request.cancel() }
            if (stopped) {
                return NodeActionResult.Failure(
                    handleId,
                    AccessibilityErrorCode.INTERRUPTED,
                    "节点点击失败：$fallbackReason；坐标回退点击被停止信号中断",
                    fallback = true,
                    fallbackReason = fallbackReason,
                    elapsedMs = elapsedMs(startNanos),
                )
            }
            return actionFailure(
                handleId,
                AccessibilityErrorCode.GESTURE_TIMEOUT,
                "节点点击失败：$fallbackReason；坐标回退点击等待回调超时（${timeoutMs}ms）",
                fallback = true,
                fallbackReason = fallbackReason,
                startNanos = startNanos,
            )
        }
        return when (val o = outcome.get()) {
            is GestureOutcome.Success -> {
                val elapsed = elapsedMs(startNanos)
                AccessibilityLog.i(
                    "node click success: handleId=$handleId method=gesture_click fallback=true " +
                        "fallbackReason=$fallbackReason x=$x y=$y elapsedMs=$elapsed",
                )
                NodeActionResult.Success(
                    handleId = handleId,
                    action = "click",
                    method = "gesture_click",
                    fallback = true,
                    fallbackReason = fallbackReason,
                    elapsedMs = elapsed,
                    x = x,
                    y = y,
                )
            }
            is GestureOutcome.Failure -> actionFailure(
                handleId,
                o.error.code,
                "节点点击失败：$fallbackReason；坐标回退点击失败：${o.error.code}: ${o.error.message}",
                fallback = true,
                fallbackReason = fallbackReason,
                startNanos = startNanos,
                alreadyLogged = true,
            )
            null -> actionFailure(
                handleId,
                AccessibilityErrorCode.GESTURE_TIMEOUT,
                "节点点击失败：$fallbackReason；坐标回退点击未收到回调",
                fallback = true,
                fallbackReason = fallbackReason,
                startNanos = startNanos,
            )
        }
    }

    private fun actionFailure(
        handleId: Long?,
        code: AccessibilityErrorCode,
        message: String,
        fallback: Boolean = false,
        fallbackReason: String? = null,
        startNanos: Long,
        alreadyLogged: Boolean = false,
    ): NodeActionResult.Failure {
        if (!alreadyLogged) {
            recordError(code, message)
            AccessibilityLog.e(
                "node action failed: handleId=$handleId code=$code fallback=$fallback " +
                    "fallbackReason=${fallbackReason ?: "none"} $message",
            )
        }
        return NodeActionResult.Failure(
            handleId = handleId,
            errorCode = code,
            message = message,
            fallback = fallback,
            fallbackReason = fallbackReason,
            elapsedMs = elapsedMs(startNanos),
        )
    }

    private fun elapsedMs(startNanos: Long): Double = (System.nanoTime() - startNanos) / 1_000_000.0

    private sealed class RawLookup {
        class Ok(
            val handle: NodeHandle,
            val node: AccessibilityNodeInfo,
            private val chain: List<AccessibilityNodeInfo>,
        ) : RawLookup() {
            fun recycle() {
                for (item in chain.asReversed()) {
                    runCatching { item.recycle() }
                }
            }
        }

        class Stale(val handleId: Long, val message: String) : RawLookup()
        class Failure(val errorCode: AccessibilityErrorCode, val message: String) : RawLookup()
    }

    private fun lookupRawNode(
        handleId: Long,
        limits: NodeReadLimits,
        stopRequested: () -> Boolean = { false },
    ): RawLookup {
        if (stopRequested()) {
            return RawLookup.Failure(AccessibilityErrorCode.INTERRUPTED, "节点定位被停止信号中断")
        }
        val handle = NodeHandleStore.get(handleId)
            ?: return RawLookup.Stale(handleId, "节点句柄已失效（不存在或已随脚本清理）: handleId=$handleId")
        val service = ScriptAccessibilityService.instance
            ?: return RawLookup.Failure(
                AccessibilityErrorCode.NOT_CONNECTED,
                "无障碍服务未连接，无法定位节点",
            )
        val snap = ScriptAccessibilityService.snapshot()
        val config = snap.config
        if (!snap.connected || snap.status != AccessibilityServiceStatus.CONNECTED ||
            config == null || !config.canRetrieveWindowContent
        ) {
            val code = when {
                !snap.connected -> AccessibilityErrorCode.NOT_CONNECTED
                config == null -> AccessibilityErrorCode.CONFIG_MISSING
                !config.canRetrieveWindowContent -> AccessibilityErrorCode.CONFIG_INCOMPLETE
                else -> AccessibilityErrorCode.NOT_CONNECTED
            }
            val message = when (code) {
                AccessibilityErrorCode.CONFIG_MISSING ->
                    "无障碍服务配置缺失，无法定位节点: ${snap.configWarnings}"
                AccessibilityErrorCode.CONFIG_INCOMPLETE ->
                    "无障碍服务配置未授予读取窗口内容能力（canRetrieveWindowContent=false）: ${snap.configWarnings}"
                else -> "无障碍服务未连接或已断开，无法定位节点"
            }
            return RawLookup.Failure(code, message)
        }
        val root = try {
            service.rootInActiveWindow
        } catch (t: Throwable) {
            return RawLookup.Failure(
                AccessibilityErrorCode.NODE_READ_FAILED,
                "读取活动窗口根节点失败: ${t::class.java.simpleName}: ${t.message}",
            )
        }
        if (root == null) {
            return RawLookup.Failure(
                AccessibilityErrorCode.NODE_ROOT_UNAVAILABLE,
                "当前没有可用的活动窗口根节点（rootInActiveWindow=null）",
            )
        }
        val chain = ArrayList<AccessibilityNodeInfo>()
        chain += root
        fun recycleChain() {
            for (item in chain.asReversed()) runCatching { item.recycle() }
        }
        val locator = handle.locator
        if (root.packageName?.toString() != locator.packageName) {
            val currentPackage = root.packageName?.toString()
            recycleChain()
            return RawLookup.Stale(
                handleId,
                "活动窗口已变化（包名 ${locator.packageName} -> $currentPackage），节点已失效",
            )
        }
        var current = root
        for ((depth, index) in locator.path.withIndex()) {
            if (stopRequested()) {
                recycleChain()
                return RawLookup.Failure(AccessibilityErrorCode.INTERRUPTED, "节点定位被停止信号中断")
            }
            val childCount = runCatching { current.childCount }.getOrDefault(0)
            if (index !in 0 until childCount) {
                recycleChain()
                return RawLookup.Stale(
                    handleId,
                    "节点路径已不存在（深度 $depth，期望子节点下标 $index，当前子节点数 $childCount），节点已失效",
                )
            }
            val child = runCatching { current.getChild(index) }.getOrNull()
            if (child == null) {
                recycleChain()
                return RawLookup.Stale(
                    handleId,
                    "节点路径已不存在（深度 $depth，子节点下标 $index 读取失败），节点已失效",
                )
            }
            chain += child
            current = child
        }
        if (stopRequested()) {
            recycleChain()
            return RawLookup.Failure(AccessibilityErrorCode.INTERRUPTED, "节点定位被停止信号中断")
        }
        if (!sameRawIdentity(locator, current)) {
            val bounds = Rect()
            runCatching { current.getBoundsInScreen(bounds) }
            val currentClass = current.className?.toString()
            val currentId = current.viewIdResourceName
            recycleChain()
            return RawLookup.Stale(
                handleId,
                "节点身份指纹已变化（期望 class=${locator.className} id=${locator.viewId} " +
                    "bounds=${locator.bounds}，当前 class=$currentClass id=$currentId bounds=$bounds），节点已失效",
            )
        }
        return RawLookup.Ok(handle, current, chain)
    }

    private fun sameRawIdentity(locator: NodeLocator, node: AccessibilityNodeInfo): Boolean {
        if (locator.packageName != node.packageName?.toString()) return false
        if (locator.className != node.className?.toString()) return false
        if (locator.viewId != node.viewIdResourceName) return false
        if (locator.description != node.contentDescription?.toString()) return false
        val actual = Rect()
        runCatching { node.getBoundsInScreen(actual) }
        val expected = locator.bounds
        if (expected == null) return false
        return expected.left == actual.left && expected.top == actual.top &&
            expected.right == actual.right && expected.bottom == actual.bottom
    }

    private fun failure(
        stats: NodeReadStats?,
        code: AccessibilityErrorCode,
        message: String,
    ): NodeFindResult.Failure {
        recordError(code, message)
        AccessibilityLog.e("node selector failed: code=$code $message")
        return NodeFindResult.Failure(code, message, stats)
    }

    private fun stale(handleId: Long, message: String): NodeHandleResolution.Stale {
        recordError(AccessibilityErrorCode.NODE_STALE, message)
        AccessibilityLog.e("node handle stale: id=$handleId $message")
        return NodeHandleResolution.Stale(handleId, message)
    }

    private fun recordError(code: AccessibilityErrorCode, message: String) {
        AccessibilityServiceStateStore.recordError(
            AccessibilityError(code, message, SystemClock.elapsedRealtime()),
        )
    }

    private fun shallow(node: AccessibilityNodeSnapshot): AccessibilityNodeSnapshot =
        node.copy(children = emptyList())

    private fun locatorFor(path: List<Int>, node: AccessibilityNodeSnapshot): NodeLocator {
        val bounds = node.boundsInScreen?.let { Rect(it) }
        return NodeLocator(
            path = path.toList(),
            packageName = node.packageName,
            className = node.className,
            viewId = node.viewId,
            description = node.description,
            bounds = bounds,
        )
    }

    private fun sameIdentity(locator: NodeLocator, node: AccessibilityNodeSnapshot): Boolean {
        if (locator.packageName != node.packageName) return false
        if (locator.className != node.className) return false
        if (locator.viewId != node.viewId) return false
        if (locator.description != node.description) return false
        val expected = locator.bounds
        val actual = node.boundsInScreen
        if (expected == null || actual == null) return expected == null && actual == null
        return expected.left == actual.left && expected.top == actual.top &&
            expected.right == actual.right && expected.bottom == actual.bottom
    }
}
