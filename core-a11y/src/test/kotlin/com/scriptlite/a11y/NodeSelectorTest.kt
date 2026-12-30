package com.scriptlite.a11y

import android.graphics.Rect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeSelectorTest {
    private fun snapshot(
        text: String? = null,
        viewId: String? = null,
        description: String? = null,
        className: String? = "android.widget.TextView",
        packageName: String? = "com.example.app",
        clickable: Boolean = false,
        enabled: Boolean = true,
        editable: Boolean = false,
        visibleToUser: Boolean = true,
        children: List<AccessibilityNodeSnapshot> = emptyList(),
    ): AccessibilityNodeSnapshot = AccessibilityNodeSnapshot(
        text = text,
        viewId = viewId,
        description = description,
        className = className,
        packageName = packageName,
        boundsInScreen = null,
        clickable = clickable,
        enabled = enabled,
        editable = editable,
        visibleToUser = visibleToUser,
        children = children,
    )

    private fun locator(
        path: List<Int> = emptyList(),
        packageName: String? = "com.example.app",
        className: String? = "android.widget.TextView",
        viewId: String? = "com.example:id/title",
        description: String? = null,
        bounds: Rect? = null,
    ): NodeLocator = NodeLocator(
        path = path,
        packageName = packageName,
        className = className,
        viewId = viewId,
        description = description,
        bounds = bounds,
    )

    @After
    fun cleanHandles() {
        AccessibilityNodeSelector.clearHandles()
    }

    @Test
    fun parserRejectsNullEmptyAndBlankSelectors() {
        val nullResult = NodeSelectorParser.parse(null)
        assertTrue(nullResult is NodeSelectorParseResult.Error)
        assertEquals(AccessibilityErrorCode.EMPTY_SELECTOR, (nullResult as NodeSelectorParseResult.Error).errorCode)
        assertEquals(NodeSelectorParser.EMPTY_MESSAGE, nullResult.message)

        val empty = NodeSelectorParser.parse(emptyMap<String, Any?>())
        assertTrue(empty is NodeSelectorParseResult.Error)
        assertEquals(AccessibilityErrorCode.EMPTY_SELECTOR, (empty as NodeSelectorParseResult.Error).errorCode)

        // 未知键忽略，但只有未知键仍视为空选择器。
        val unknownOnly = NodeSelectorParser.parse(mapOf("maxResults" to 5, "foo" to "bar"))
        assertTrue(unknownOnly is NodeSelectorParseResult.Error)
        assertEquals(AccessibilityErrorCode.EMPTY_SELECTOR, (unknownOnly as NodeSelectorParseResult.Error).errorCode)

        // 字段显式传 null 等同未提供。
        val nullFields = NodeSelectorParser.parse(mapOf("text" to null, "clickable" to null))
        assertTrue(nullFields is NodeSelectorParseResult.Error)
        assertEquals(AccessibilityErrorCode.EMPTY_SELECTOR, (nullFields as NodeSelectorParseResult.Error).errorCode)

        val blank = NodeSelectorParser.parse(mapOf("text" to "   "))
        assertTrue(blank is NodeSelectorParseResult.Error)
        assertEquals(AccessibilityErrorCode.INVALID_SELECTOR, (blank as NodeSelectorParseResult.Error).errorCode)
        assertEquals("text 不能为空字符串", blank.message)
    }

    @Test
    fun parserValidatesTypesAndReportsFirstErrorInFieldOrder() {
        val wrongTextType = NodeSelectorParser.parse(mapOf("text" to 123))
        assertTrue(wrongTextType is NodeSelectorParseResult.Error)
        assertEquals(AccessibilityErrorCode.INVALID_SELECTOR, (wrongTextType as NodeSelectorParseResult.Error).errorCode)
        assertEquals("text 需要字符串", wrongTextType.message)

        val wrongClickable = NodeSelectorParser.parse(mapOf("text" to "OK", "clickable" to "true"))
        assertTrue(wrongClickable is NodeSelectorParseResult.Error)
        assertEquals("clickable 需要布尔值", (wrongClickable as NodeSelectorParseResult.Error).message)

        // 多个非法字段时保持既定检查顺序：text -> textContains -> viewId -> desc -> className -> clickable。
        val manyErrors = NodeSelectorParser.parse(
            mapOf("text" to 1, "textContains" to 2, "viewId" to 3, "clickable" to "yes"),
        )
        assertTrue(manyErrors is NodeSelectorParseResult.Error)
        assertEquals("text 需要字符串", (manyErrors as NodeSelectorParseResult.Error).message)
    }

    @Test
    fun parserAcceptsAllFieldsIncludingFalseClickableAndDescribeOrder() {
        val parsed = NodeSelectorParser.parse(
            mapOf(
                "text" to "确定",
                "textContains" to "确",
                "viewId" to "com.example:id/ok",
                "desc" to "确认按钮",
                "className" to "android.widget.Button",
                "clickable" to false,
            ),
        )
        assertTrue(parsed is NodeSelectorParseResult.Ok)
        val selector = (parsed as NodeSelectorParseResult.Ok).selector
        assertEquals(
            "text=确定, textContains=确, viewId=com.example:id/ok, " +
                "desc=确认按钮, className=android.widget.Button, clickable=false",
            selector.describe(),
        )
        assertFalse(selector.isEmpty)
        assertFalse(NodeSelector(clickable = false).isEmpty)
        assertTrue(NodeSelector().isEmpty)
    }

    @Test
    fun selectorMatchesUseAndSemanticsAndExactText() {
        val node = snapshot(
            text = "Hello World",
            viewId = "com.example:id/title",
            description = "标题",
            className = "android.widget.TextView",
            clickable = true,
        )
        assertTrue(NodeSelector(textContains = "World", viewId = "com.example:id/title").matches(node))
        assertFalse(NodeSelector(text = "Hello").matches(node))
        assertTrue(NodeSelector(text = "Hello World").matches(node))
        assertTrue(NodeSelector(clickable = true).matches(node))
        assertFalse(NodeSelector(clickable = false).matches(node))
        assertFalse(NodeSelector(description = "副标题").matches(node))
        assertFalse(NodeSelector(className = "android.widget.Button").matches(node))
        assertFalse(NodeSelector(textContains = "hello").matches(node))

        // text=null 时 textContains 不匹配。
        val noText = snapshot(text = null)
        assertFalse(NodeSelector(textContains = "a").matches(noText))
        assertFalse(NodeSelector(text = "a").matches(noText))
        assertTrue(NodeSelector(clickable = false).matches(noText))
    }

    @Test
    fun collectMatchesIsPreOrderWithChildIndexPaths() {
        val root = snapshot(
            text = "root",
            children = listOf(
                snapshot(text = "A", children = listOf(snapshot(text = "A1"))),
                snapshot(text = "B"),
                snapshot(text = "A", viewId = "second"),
            ),
        )
        // text 精确匹配仅命中两个 "A"；textContains 按前序额外覆盖 "A1"。
        val exact = AccessibilityNodeSelector.collectMatchesInTree(root, NodeSelector(text = "A"))!!
        assertEquals(listOf(listOf(0), listOf(2)), exact.map { it.first })
        assertEquals(listOf("A", "A"), exact.map { it.second.text })

        val contains = AccessibilityNodeSelector.collectMatchesInTree(root, NodeSelector(textContains = "A"))!!
        assertEquals(listOf(listOf(0), listOf(0, 0), listOf(2)), contains.map { it.first })
        assertEquals(listOf("A", "A1", "A"), contains.map { it.second.text })

        // 单字段选择器区分两个 text=A 的节点（viewId 精确匹配）。
        val byId = AccessibilityNodeSelector.collectMatchesInTree(
            root,
            NodeSelector(text = "A", viewId = "second"),
        )!!
        assertEquals(1, byId.size)
        assertEquals(listOf(2), byId[0].first)

        val rootMatch = AccessibilityNodeSelector.collectMatchesInTree(root, NodeSelector(text = "root"))!!
        assertEquals(listOf(emptyList<Int>()), rootMatch.map { it.first })
    }

    @Test
    fun collectMatchesHonorsStopSignal() {
        val root = snapshot(
            text = "root",
            children = listOf(snapshot(text = "child")),
        )
        assertEquals(
            null,
            AccessibilityNodeSelector.collectMatchesInTree(root, NodeSelector(text = "child"), stopRequested = { true }),
        )

        var checks = 0
        // 第 1 次检查（根节点）为 false，第 2 次（子节点前）为 true -> 整体返回 null。
        assertEquals(
            null,
            AccessibilityNodeSelector.collectMatchesInTree(
                root,
                NodeSelector(text = "child"),
                stopRequested = { ++checks >= 2 },
            ),
        )
        assertTrue(checks >= 2)
    }

    @Test
    fun resolveHandleInTreeReturnsAliveAndRefreshesSnapshot() {
        val title = snapshot(
            text = "旧标题",
            viewId = "com.example:id/title",
            description = "标题",
            className = "android.widget.TextView",
        )
        val root = snapshot(
            className = "android.widget.FrameLayout",
            viewId = null,
            description = null,
            children = listOf(
                snapshot(
                    className = "android.widget.LinearLayout",
                    viewId = null,
                    description = null,
                    children = listOf(title),
                ),
            ),
        )
        val loc = locator(
            path = listOf(0, 0),
            viewId = "com.example:id/title",
            description = "标题",
            className = "android.widget.TextView",
        )
        val result = AccessibilityNodeSelector.resolveHandleInTree(42L, root, loc)
        assertTrue(result is NodeHandleResolution.Alive)
        val alive = result as NodeHandleResolution.Alive
        assertEquals(42L, alive.handleId)
        assertEquals("旧标题", alive.snapshot.text)
        assertTrue(alive.snapshot.children.isEmpty())
        assertEquals(listOf(0, 0), alive.locator.path)
        assertEquals("com.example:id/title", alive.locator.viewId)

        // T32 setText 改变文本不应导致句柄失效（身份指纹不含 text）。
        val changed = root.copy(
            children = root.children.map { child ->
                child.copy(children = child.children.map { it.copy(text = "新标题") })
            },
        )
        val afterText = AccessibilityNodeSelector.resolveHandleInTree(42L, changed, loc)
        assertTrue(afterText is NodeHandleResolution.Alive)
        assertEquals("新标题", (afterText as NodeHandleResolution.Alive).snapshot.text)
    }

    @Test
    fun resolveHandleInTreeDetectsPackagePathAndIdentityStaleness() {
        val root = snapshot(
            className = "android.widget.FrameLayout",
            viewId = null,
            description = null,
            children = listOf(
                snapshot(
                    viewId = "com.example:id/title",
                    description = "标题",
                    className = "android.widget.TextView",
                    children = listOf(snapshot(className = "android.widget.ImageView", viewId = null)),
                ),
            ),
        )
        val baseLoc = locator(
            path = listOf(0),
            viewId = "com.example:id/title",
            description = "标题",
            className = "android.widget.TextView",
        )

        val packageChanged = AccessibilityNodeSelector.resolveHandleInTree(7L, root.copy(packageName = "other.app"), baseLoc)
        assertTrue(packageChanged is NodeHandleResolution.Stale)
        assertTrue((packageChanged as NodeHandleResolution.Stale).message.contains("活动窗口已变化"))

        val pathChanged = AccessibilityNodeSelector.resolveHandleInTree(
            7L, root, baseLoc.copy(path = listOf(0, 1)),
        )
        assertTrue(pathChanged is NodeHandleResolution.Stale)
        assertTrue((pathChanged as NodeHandleResolution.Stale).message.contains("节点路径已不存在（深度 1"))

        val emptyChildrenRoot = root.copy(children = emptyList())
        val cutPath = AccessibilityNodeSelector.resolveHandleInTree(7L, emptyChildrenRoot, baseLoc)
        assertTrue(cutPath is NodeHandleResolution.Stale)
        assertTrue((cutPath as NodeHandleResolution.Stale).message.contains("当前子节点数 0"))

        val classChanged = AccessibilityNodeSelector.resolveHandleInTree(
            7L, root, baseLoc.copy(className = "android.widget.Button"),
        )
        assertTrue(classChanged is NodeHandleResolution.Stale)
        assertTrue((classChanged as NodeHandleResolution.Stale).message.contains("节点身份指纹已变化"))

        val idChanged = AccessibilityNodeSelector.resolveHandleInTree(
            7L, root, baseLoc.copy(viewId = "com.example:id/other"),
        )
        assertTrue(idChanged is NodeHandleResolution.Stale)

        val descChanged = AccessibilityNodeSelector.resolveHandleInTree(
            7L, root, baseLoc.copy(description = "其他描述"),
        )
        assertTrue(descChanged is NodeHandleResolution.Stale)

        // bounds 都为 null 时身份仍视为一致；一方为 null 则视为身份变化（避免误判同一节点）。
        val boundsChanged = AccessibilityNodeSelector.resolveHandleInTree(
            7L, root, baseLoc.copy(bounds = null),
        )
        assertTrue(boundsChanged is NodeHandleResolution.Alive)
    }

    @Test
    fun resolveHandleInTreeHonorsStopDuringPathWalk() {
        val root = snapshot(
            className = "android.widget.FrameLayout",
            viewId = null,
            description = null,
            children = listOf(snapshot(viewId = "com.example:id/title", description = "标题")),
        )
        val loc = locator(path = listOf(0), viewId = "com.example:id/title", description = "标题")
        val stopped = AccessibilityNodeSelector.resolveHandleInTree(
            9L, root, loc, stopRequested = { true },
        )
        assertTrue(stopped is NodeHandleResolution.Failure)
        assertEquals(AccessibilityErrorCode.INTERRUPTED, (stopped as NodeHandleResolution.Failure).errorCode)
    }

    @Test
    fun clearedOrMissingHandlesReportStaleAndRecordLastError() {
        val node = snapshot(viewId = "com.example:id/title")
        val loc = locator(path = listOf(0), viewId = "com.example:id/title", className = node.className, description = node.description)
        val handle = NodeHandleStore.register(node, loc)
        assertEquals(1, AccessibilityNodeSelector.handleCount())

        // 停止信号优先于读取节点树。
        val interrupted = AccessibilityNodeSelector.resolveHandle(handle.handleId, stopRequested = { true })
        assertTrue(interrupted is NodeHandleResolution.Failure)
        assertEquals(AccessibilityErrorCode.INTERRUPTED, (interrupted as NodeHandleResolution.Failure).errorCode)

        AccessibilityNodeSelector.clearHandles()
        assertEquals(0, AccessibilityNodeSelector.handleCount())
        val cleared = AccessibilityNodeSelector.resolveHandle(handle.handleId)
        assertTrue(cleared is NodeHandleResolution.Stale)
        assertEquals(handle.handleId, (cleared as NodeHandleResolution.Stale).handleId)
        assertTrue(cleared.message.contains("不存在或已随脚本清理"))
        assertEquals(AccessibilityErrorCode.NODE_STALE, AccessibilityServiceStateStore.lastError?.code)

        val missing = AccessibilityNodeSelector.resolveHandle(-12345L)
        assertTrue(missing is NodeHandleResolution.Stale)
    }

    @Test
    fun findAndExistsValidateSelectorsBeforeReadingTree() {
        val emptyFind = AccessibilityNodeSelector.find(emptyMap<String, Any?>())
        assertTrue(emptyFind is NodeFindResult.Failure)
        assertEquals(AccessibilityErrorCode.EMPTY_SELECTOR, (emptyFind as NodeFindResult.Failure).errorCode)

        val selectorEmpty = AccessibilityNodeSelector.find(NodeSelector())
        assertTrue(selectorEmpty is NodeFindResult.Failure)
        assertEquals(AccessibilityErrorCode.EMPTY_SELECTOR, (selectorEmpty as NodeFindResult.Failure).errorCode)

        val badMax = assertThrows(IllegalArgumentException::class.java) {
            AccessibilityNodeSelector.find(NodeSelector(text = "x"), maxResults = 0)
        }
        assertTrue(badMax.message!!.contains("maxResults 必须大于 0"))

        val interruptedFind = AccessibilityNodeSelector.find(
            mapOf("text" to "x"),
            stopRequested = { true },
        )
        assertTrue(interruptedFind is NodeFindResult.Failure)
        assertEquals(AccessibilityErrorCode.INTERRUPTED, (interruptedFind as NodeFindResult.Failure).errorCode)

        val emptyExists = AccessibilityNodeSelector.exists(emptyMap<String, Any?>())
        assertTrue(emptyExists is NodeExistsResult.Failure)
        assertEquals(AccessibilityErrorCode.EMPTY_SELECTOR, (emptyExists as NodeExistsResult.Failure).errorCode)

        val interruptedExists = AccessibilityNodeSelector.exists(
            mapOf("text" to "x"),
            stopRequested = { true },
        )
        assertTrue(interruptedExists is NodeExistsResult.Failure)
        assertEquals(AccessibilityErrorCode.INTERRUPTED, (interruptedExists as NodeExistsResult.Failure).errorCode)
    }

    @Test
    fun findWithoutConnectedServiceReportsNotConnectedWithoutCrash() {
        AccessibilityNodeSelector.clearHandles()
        val result = AccessibilityNodeSelector.find(mapOf("text" to "确定"))
        assertTrue(result is NodeFindResult.Failure)
        val failure = result as NodeFindResult.Failure
        assertEquals(AccessibilityErrorCode.NOT_CONNECTED, failure.errorCode)
        assertTrue(failure.message.contains("无障碍服务未连接"))
        assertNotNull(failure.stats)
        assertNotNull(AccessibilityServiceStateStore.lastError)
    }
}
