package com.scriptlite.a11y

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/** T12 节点树读取限制（T33 再收紧/扩展选择器限制）。 */
data class NodeReadLimits(
    val maxDepth: Int = DEFAULT_MAX_DEPTH,
    val maxNodes: Int = DEFAULT_MAX_NODES,
) {
    init {
        require(maxDepth >= 0) { "maxDepth 不能为负数: $maxDepth" }
        require(maxNodes >= 1) { "maxNodes 必须大于 0: $maxNodes" }
    }

    companion object {
        const val DEFAULT_MAX_DEPTH = 32
        const val DEFAULT_MAX_NODES = 1000
    }
}

/** 不可变节点快照（不持有系统 AccessibilityNodeInfo，节点回收后仍可安全使用）。 */
data class AccessibilityNodeSnapshot(
    val text: String?,
    val viewId: String?,
    val description: String?,
    val className: String?,
    val packageName: String?,
    val boundsInScreen: Rect?,
    val clickable: Boolean,
    val enabled: Boolean,
    val editable: Boolean = false,
    val visibleToUser: Boolean,
    val children: List<AccessibilityNodeSnapshot> = emptyList(),
)

data class NodeReadStats(
    val nodeCount: Int = 0,
    val maxDepthReached: Int = 0,
    val truncated: Boolean = false,
    val elapsedMs: Double = 0.0,
    val maxDepth: Int = NodeReadLimits.DEFAULT_MAX_DEPTH,
    val maxNodes: Int = NodeReadLimits.DEFAULT_MAX_NODES,
)

sealed class NodeReadResult {
    data class Success(
        val root: AccessibilityNodeSnapshot,
        val stats: NodeReadStats,
    ) : NodeReadResult()

    data class Failure(
        val errorCode: AccessibilityErrorCode,
        val message: String,
        val stats: NodeReadStats = NodeReadStats(),
    ) : NodeReadResult()
}

/**
 * 节点树遍历预算（与 [AccessibilityNodeReader] 的 Traversal 共用）：统一执行最大节点数、
 * 最大深度、截断标记与停止信号检查，便于 JVM 单测直接覆盖边界而不依赖 Android 节点对象。
 */
internal class NodeTraversalBudget(private val limits: NodeReadLimits) {
    var visited: Int = 0
        private set
    var maxDepthReached: Int = 0
        private set
    var truncated: Boolean = false
        private set
    var stopped: Boolean = false
        private set

    /** 返回 true 表示可继续；收到停止信号时置 [stopped] 并返回 false。 */
    fun checkStop(stopRequested: () -> Boolean): Boolean {
        if (stopped) return false
        if (stopRequested()) {
            stopped = true
            return false
        }
        return true
    }

    /** 尝试计入深度为 [depth] 的节点；超过 [NodeReadLimits.maxNodes] 时标记截断并返回 false。 */
    fun enter(depth: Int, stopRequested: () -> Boolean): Boolean {
        if (!checkStop(stopRequested)) return false
        if (visited >= limits.maxNodes) {
            truncated = true
            return false
        }
        visited++
        if (depth > maxDepthReached) maxDepthReached = depth
        return true
    }

    /** 深度 [depth] 的节点存在子节点时是否允许继续向下；到达 [NodeReadLimits.maxDepth] 时标记截断。 */
    fun allowChildren(depth: Int): Boolean {
        if (depth >= limits.maxDepth) {
            truncated = true
            return false
        }
        return true
    }

    fun markTruncated() {
        truncated = true
    }
}

/**
 * T12 节点树读取封装：读取当前活动窗口根节点并转换为不可变 [AccessibilityNodeSnapshot] 树。
 *
 * - 字段：text / viewId / description / className / packageName / boundsInScreen / clickable / enabled /
 *   visibleToUser / children；
 * - 限制：受 [NodeReadLimits]（默认 maxDepth=32、maxNodes=1000）保护，超限时截断并标记 `stats.truncated=true`；
 * - 失败路径：服务未连接 -> NOT_CONNECTED；配置未授予读取窗口内容 -> CONFIG_MISSING/CONFIG_INCOMPLETE；
 *   根节点为 null -> NODE_ROOT_UNAVAILABLE；读取异常 -> NODE_READ_FAILED；均同步记录 lastError 与日志；
 * - 系统节点在遍历结束后回收，返回的快照不持有系统对象。
 */
object AccessibilityNodeReader {
    /**
     * T54：读取当前活动窗口节点树；[stopRequested] 每访问一个节点前检查一次，停止信号到达时
     * 提前结束并返回 [AccessibilityErrorCode.INTERRUPTED]（宿主将其映射为脚本阻塞 API 的 stop 返回，
     * 不向脚本抛宿主错误）。默认 `{ false }` 保持既有行为。
     */
    fun readActiveWindow(
        limits: NodeReadLimits = NodeReadLimits(),
        stopRequested: () -> Boolean = { false },
    ): NodeReadResult {
        val startNanos = System.nanoTime()
        val service = ScriptAccessibilityService.instance
        if (service == null) {
            return fail(
                AccessibilityErrorCode.NOT_CONNECTED,
                "无障碍服务未连接，无法读取节点树",
                startNanos,
                limits,
            )
        }
        val snap = ScriptAccessibilityService.snapshot()
        if (!snap.connected) {
            return fail(
                AccessibilityErrorCode.NOT_CONNECTED,
                "无障碍服务已断开，无法读取节点树",
                startNanos,
                limits,
            )
        }
        val config = snap.config
        if (snap.status != AccessibilityServiceStatus.CONNECTED || config == null || !config.canRetrieveWindowContent) {
            val code = if (config == null) {
                AccessibilityErrorCode.CONFIG_MISSING
            } else {
                AccessibilityErrorCode.CONFIG_INCOMPLETE
            }
            val detail = if (config == null) {
                "无障碍服务配置缺失，无法读取节点树: ${snap.configWarnings}"
            } else {
                "无障碍服务配置未授予读取窗口内容能力（canRetrieveWindowContent=false）: ${snap.configWarnings}"
            }
            return fail(code, detail, startNanos, limits)
        }
        val root = try {
            service.rootInActiveWindow
        } catch (t: Throwable) {
            return fail(
                AccessibilityErrorCode.NODE_READ_FAILED,
                "读取活动窗口根节点失败: ${t::class.java.simpleName}: ${t.message}",
                startNanos,
                limits,
            )
        }
        if (root == null) {
            return fail(
                AccessibilityErrorCode.NODE_ROOT_UNAVAILABLE,
                "当前没有可用的活动窗口根节点（rootInActiveWindow=null）",
                startNanos,
                limits,
            )
        }

        val traversal = Traversal(limits, stopRequested)
        try {
            val snapshotRoot = traversal.visit(root, 0)
            if (traversal.stopped) {
                return fail(
                    AccessibilityErrorCode.INTERRUPTED,
                    "节点树读取被停止信号中断",
                    startNanos,
                    limits,
                    nodeCount = traversal.visited,
                    maxDepthReached = traversal.maxDepthReached,
                    truncated = traversal.truncated,
                )
            }
            if (snapshotRoot == null) {
                return fail(
                    AccessibilityErrorCode.NODE_ROOT_UNAVAILABLE,
                    "节点树根节点为空",
                    startNanos,
                    limits,
                    nodeCount = traversal.visited,
                    maxDepthReached = traversal.maxDepthReached,
                    truncated = traversal.truncated,
                )
            }
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
            return NodeReadResult.Success(
                root = snapshotRoot,
                stats = NodeReadStats(
                    nodeCount = traversal.visited,
                    maxDepthReached = traversal.maxDepthReached,
                    truncated = traversal.truncated,
                    elapsedMs = elapsedMs,
                    maxDepth = limits.maxDepth,
                    maxNodes = limits.maxNodes,
                ),
            )
        } catch (t: Throwable) {
            return fail(
                AccessibilityErrorCode.NODE_READ_FAILED,
                "读取节点树失败: ${t::class.java.simpleName}: ${t.message}",
                startNanos,
                limits,
                nodeCount = traversal.visited,
                maxDepthReached = traversal.maxDepthReached,
                truncated = traversal.truncated,
            )
        } finally {
            runCatching { root.recycle() }
        }
    }

    /** 将节点快照树按前序遍历展开（便于后续选择器/日志复用）。 */
    fun flatten(root: AccessibilityNodeSnapshot): List<AccessibilityNodeSnapshot> {
        val out = mutableListOf<AccessibilityNodeSnapshot>()
        fun visit(node: AccessibilityNodeSnapshot) {
            out += node
            node.children.forEach(::visit)
        }
        visit(root)
        return out
    }

    private class Traversal(
        limits: NodeReadLimits,
        private val stopRequested: () -> Boolean,
    ) {
        private val budget = NodeTraversalBudget(limits)
        val visited: Int get() = budget.visited
        val maxDepthReached: Int get() = budget.maxDepthReached
        val truncated: Boolean get() = budget.truncated
        val stopped: Boolean get() = budget.stopped

        fun visit(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeSnapshot? {
            if (!budget.enter(depth, stopRequested)) return null

            val bounds = Rect()
            runCatching { node.getBoundsInScreen(bounds) }
            val childCount = runCatching { node.childCount }.getOrDefault(0)
            val children = mutableListOf<AccessibilityNodeSnapshot>()
            if (childCount > 0) {
                if (budget.allowChildren(depth)) {
                    for (i in 0 until childCount) {
                        if (budget.stopped) break
                        if (!budget.checkStop(stopRequested)) break
                        val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                        try {
                            val childSnapshot = visit(child, depth + 1)
                            if (childSnapshot == null) {
                                if (!budget.stopped) budget.markTruncated()
                                break
                            }
                            children += childSnapshot
                        } finally {
                            runCatching { child.recycle() }
                        }
                    }
                }
            }
            return AccessibilityNodeSnapshot(
                text = node.text?.toString(),
                viewId = node.viewIdResourceName,
                description = node.contentDescription?.toString(),
                className = node.className?.toString(),
                packageName = node.packageName?.toString(),
                boundsInScreen = bounds,
                clickable = node.isClickable,
                enabled = node.isEnabled,
                editable = node.isEditable,
                visibleToUser = node.isVisibleToUser,
                children = children,
            )
        }
    }

    private fun fail(
        code: AccessibilityErrorCode,
        message: String,
        startNanos: Long,
        limits: NodeReadLimits,
        nodeCount: Int = 0,
        maxDepthReached: Int = 0,
        truncated: Boolean = false,
    ): NodeReadResult.Failure {
        val error = AccessibilityError(code, message, SystemClock.elapsedRealtime())
        AccessibilityServiceStateStore.recordError(error)
        AccessibilityLog.e("node read failed: code=$code $message")
        return NodeReadResult.Failure(
            errorCode = code,
            message = message,
            stats = NodeReadStats(
                nodeCount = nodeCount,
                maxDepthReached = maxDepthReached,
                truncated = truncated,
                elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0,
                maxDepth = limits.maxDepth,
                maxNodes = limits.maxNodes,
            ),
        )
    }
}
