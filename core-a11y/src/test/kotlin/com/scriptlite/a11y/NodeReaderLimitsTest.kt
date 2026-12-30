package com.scriptlite.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeReaderLimitsTest {
    @Test
    fun readLimitsDefaultsAndValidation() {
        val defaults = NodeReadLimits()
        assertEquals(32, defaults.maxDepth)
        assertEquals(1000, defaults.maxNodes)
        assertEquals(32, NodeReadLimits.DEFAULT_MAX_DEPTH)
        assertEquals(1000, NodeReadLimits.DEFAULT_MAX_NODES)

        // 边界：maxDepth=0 合法（只读根节点），maxNodes=1 合法（至少一个节点）。
        assertEquals(0, NodeReadLimits(maxDepth = 0, maxNodes = 1).maxDepth)
        assertEquals(1, NodeReadLimits(maxDepth = 0, maxNodes = 1).maxNodes)

        val depthError = assertThrows(IllegalArgumentException::class.java) {
            NodeReadLimits(maxDepth = -1)
        }
        assertTrue(depthError.message!!.contains("maxDepth 不能为负数"))
        val nodeError = assertThrows(IllegalArgumentException::class.java) {
            NodeReadLimits(maxNodes = 0)
        }
        assertTrue(nodeError.message!!.contains("maxNodes 必须大于 0"))
    }

    @Test
    fun budgetStopsAtMaxNodesAndMarksTruncated() {
        val budget = NodeTraversalBudget(NodeReadLimits(maxDepth = 32, maxNodes = 3))
        assertTrue(budget.enter(0) { false })
        assertTrue(budget.enter(1) { false })
        assertTrue(budget.enter(3) { false })
        assertEquals(3, budget.visited)
        assertEquals(3, budget.maxDepthReached)
        assertFalse(budget.truncated)

        // 第 4 个节点超出 maxNodes：返回 false 且标记 truncated，visited 不再增加。
        assertFalse(budget.enter(4) { false })
        assertEquals(3, budget.visited)
        assertEquals(3, budget.maxDepthReached)
        assertTrue(budget.truncated)
    }

    @Test
    fun budgetDepthBoundaryOnlyAllowsChildrenBelowMaxDepth() {
        val budget = NodeTraversalBudget(NodeReadLimits(maxDepth = 2, maxNodes = 10))
        assertTrue(budget.allowChildren(0))
        assertTrue(budget.allowChildren(1))
        assertFalse(budget.truncated)
        // depth == maxDepth 处存在子节点 -> 标记截断并禁止继续下探。
        assertFalse(budget.allowChildren(2))
        assertTrue(budget.truncated)

        // maxDepth=0 时根节点也不允许读取子节点。
        val rootOnly = NodeTraversalBudget(NodeReadLimits(maxDepth = 0, maxNodes = 1))
        assertTrue(rootOnly.enter(0) { false })
        assertFalse(rootOnly.allowChildren(0))
        assertTrue(rootOnly.truncated)
        assertEquals(1, rootOnly.visited)
    }

    @Test
    fun budgetStopSignalWinsAndIsSticky() {
        var checks = 0
        val budget = NodeTraversalBudget(NodeReadLimits(maxDepth = 32, maxNodes = 10))
        assertTrue(budget.enter(0) { ++checks >= 2 })
        assertEquals(1, budget.visited)
        assertFalse(budget.stopped)

        // 第二次检查收到停止信号：不增加 visited，且 stopped 粘滞。
        assertFalse(budget.enter(1) { ++checks >= 2 })
        assertTrue(budget.stopped)
        assertEquals(1, budget.visited)
        assertFalse(budget.truncated)
        assertEquals(2, checks)

        // stopped 后不再调用 stopRequested。
        assertFalse(budget.checkStop { checks++; true })
        assertFalse(budget.enter(2) { checks++; true })
        assertEquals(2, checks)
        assertEquals(1, budget.visited)
    }

    @Test
    fun budgetCanForciblyMarkTruncatedWhenParentLoopAborts() {
        val budget = NodeTraversalBudget(NodeReadLimits(maxDepth = 32, maxNodes = 10))
        assertTrue(budget.enter(0) { false })
        assertFalse(budget.truncated)
        budget.markTruncated()
        assertTrue(budget.truncated)
        assertFalse(budget.stopped)
    }
}
