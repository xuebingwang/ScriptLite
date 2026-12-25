package com.scriptlite.a11y

import android.graphics.Rect
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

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

/**
 * T30 正式节点句柄：脚本通过 `findNodes` 拿到节点对象后，可持有 [handleId] 与只读快照。
 *
 * 句柄不持有系统 `AccessibilityNodeInfo`（T12 遍历结束即回收），而是保存 [locator]；
 * 每次解析重新读取活动窗口节点树并按路径 + 身份指纹校验：
 * - T31 可在 [resolve]/[isStale] 之上实现 `exists()` / `waitExist(ms)`；
 * - T32 可在解析为 [NodeHandleResolution.Alive] 后按 [NodeLocator.path] 定位当前节点，
 *   执行 `ACTION_CLICK` / `ACTION_SET_TEXT`（或按快照 bounds 走手势兜底）；失效统一返回 `NODE_STALE`。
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
 * - 句柄失效 -> `NODE_STALE`。
 */
object AccessibilityNodeSelector {
    const val DEFAULT_MAX_RESULTS = 50
    const val MAX_RESULTS_CAP = 500

    fun find(
        raw: Map<*, *>?,
        limits: NodeReadLimits = NodeReadLimits(),
        maxResults: Int = DEFAULT_MAX_RESULTS,
    ): NodeFindResult {
        return when (val parsed = NodeSelectorParser.parse(raw)) {
            is NodeSelectorParseResult.Error ->
                failure(null, parsed.errorCode, parsed.message)
            is NodeSelectorParseResult.Ok ->
                find(parsed.selector, limits, maxResults)
        }
    }

    fun find(
        selector: NodeSelector,
        limits: NodeReadLimits = NodeReadLimits(),
        maxResults: Int = DEFAULT_MAX_RESULTS,
    ): NodeFindResult {
        require(maxResults >= 1) { "maxResults 必须大于 0: $maxResults" }
        if (selector.isEmpty) {
            return failure(null, AccessibilityErrorCode.EMPTY_SELECTOR, NodeSelectorParser.EMPTY_MESSAGE)
        }
        val read = AccessibilityNodeReader.readActiveWindow(limits)
        val success = when (read) {
            is NodeReadResult.Failure -> return NodeFindResult.Failure(read.errorCode, read.message, read.stats)
            is NodeReadResult.Success -> read
        }

        val matched = ArrayList<Pair<List<Int>, AccessibilityNodeSnapshot>>()
        fun visit(node: AccessibilityNodeSnapshot, path: List<Int>) {
            if (selector.matches(node)) matched += path to node
            node.children.forEachIndexed { index, child -> visit(child, path + index) }
        }
        visit(success.root, emptyList())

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

    fun resolveHandle(
        handleId: Long,
        limits: NodeReadLimits = NodeReadLimits(),
    ): NodeHandleResolution {
        val handle = NodeHandleStore.get(handleId)
            ?: return stale(handleId, "节点句柄已失效（不存在或已随脚本清理）: handleId=$handleId")
        val read = AccessibilityNodeReader.readActiveWindow(limits)
        if (read is NodeReadResult.Failure) {
            return NodeHandleResolution.Failure(read.errorCode, read.message)
        }
        val root = (read as NodeReadResult.Success).root
        val locator = handle.locator
        if (root.packageName != locator.packageName) {
            return stale(
                handleId,
                "活动窗口已变化（包名 ${locator.packageName} -> ${root.packageName}），节点已失效",
            )
        }
        var current = root
        for ((depth, index) in locator.path.withIndex()) {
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
