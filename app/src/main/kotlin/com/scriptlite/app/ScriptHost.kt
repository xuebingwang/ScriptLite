package com.scriptlite.app

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.scriptlite.a11y.AccessibilityErrorCode
import com.scriptlite.a11y.AccessibilityGestureExecutor
import com.scriptlite.a11y.AccessibilityNodeSelector
import com.scriptlite.a11y.AccessibilityNodeSnapshot
import com.scriptlite.a11y.GestureOutcome
import com.scriptlite.a11y.GestureRequest
import com.scriptlite.a11y.NodeActionResult
import com.scriptlite.a11y.NodeExistsResult
import com.scriptlite.a11y.NodeFindResult
import com.scriptlite.a11y.NodeHandleResolution
import com.scriptlite.a11y.NodeReadLimits
import com.scriptlite.a11y.NodeSelector
import com.scriptlite.a11y.NodeSelectorParseResult
import com.scriptlite.a11y.NodeSelectorParser
import com.scriptlite.a11y.ScreenshotCache
import com.scriptlite.a11y.ScreenshotCacheRequest
import com.scriptlite.a11y.ScreenshotCacheResult
import com.scriptlite.a11y.ScriptAccessibilityService
import com.scriptlite.a11y.ScreenshotCapability
import com.scriptlite.image.ColorMatchAlgorithm
import com.scriptlite.image.ColorMatchConfig
import com.scriptlite.image.ColorMatcher
import com.scriptlite.image.ColorOffset
import com.scriptlite.image.ColorSearchStats
import com.scriptlite.image.ImageMatch
import com.scriptlite.image.ImageMatcher
import com.scriptlite.image.ImageSearchStats
import com.scriptlite.image.MultiColorMatcher
import com.scriptlite.image.MultiColorSearchStats
import com.scriptlite.image.PixelBuffer
import com.scriptlite.image.PixelBufferCache
import com.scriptlite.image.PreparedTemplate
import com.scriptlite.image.RegionLimitConfig
import com.scriptlite.image.TemplateMatchConfig
import com.scriptlite.image.WaitEngine
import com.scriptlite.image.WaitPoll
import com.scriptlite.image.WaitStats
import com.scriptlite.script.QuickJsScriptEngine
import com.scriptlite.script.ScriptApiWhitelist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * M3 脚本宿主绑定层：把 `core-script`（脚本执行）、`core-image`（模板匹配）、`core-a11y`（截图/节点/手势）
 * 串成脚本可直接调用的全局 API。
 *
 * 设计约束（见 `docs/T52-findImage-JS对象返回-接口设计.md`）：
 * - 绑定实现放在 `:app`，**不下沉到 `core-script`**；`QuickJsScriptEngine.defineFunction` 签名不变；
 * - `findImage` 返回**标准 JS 对象**（稳定字段 `x/y/width/height/score` + 扩展字段 stats，
 *   命中对象提供 `.click()`）；`findImageJson` 保留为兼容别名（返回 JSON 字符串），
 *   在 0.4.x 兼容窗口内保留，下一主版本移除；
 * - 模板标识**统一为 `templates/` 下含扩展名的文件名**（脚本侧唯一写法，不搞两种写法），只在本地
 *   `templates/` 根目录解析；
 * - `findMultiColor(firstColor, offsets, region, options)`（T24）返回基准点对象或 `null`，
 *   颜色阈值/相似度语义对齐 T23 [ColorMatcher]；
 * - 坐标语义、错误码、默认 NCC@0.90 与既有 `core-image`/`core-a11y` 完全一致。
 *
 * **跨边界编码**：quickjs-kt 的 Kotlin→JS 转换对 `Map`/`List` 不会带出键值（实测返回空对象），
 * 因此结构化结果统一以 **JSON 字符串**从宿主绑定返回，再由 [PRELUDE] 里的 JS `JSON.parse`
 * 还原成真正的 JS 对象/数组——脚本侧拿到的仍是标准 JS 对象，且脚本自己**不需要** `JSON.parse`。
 * 标量（`Int`/`Boolean`/`String`）直接返回。
 *
 * 错误传递：宿主返回 `{"__err": "CODE: message"}` 信封，[PRELUDE] 统一 `throw new Error(...)`,
 * 从而由 `core-script` 现有分类落到 `ScriptEvaluationException`（避免 Kotlin 异常跨 JNI 丢失类型与消息）。
 *
 * 线程模型：脚本在 `QuickJsScriptEngine` 的后台 dispatcher 上同步执行，宿主绑定内的截图/手势等待
 * 用 `CountDownLatch` 阻塞**脚本线程**，回调固定投递到主线程，主线程不被阻塞。
 *
 * T54 阻塞 API 停止语义（所有公开阻塞 API 统一遵守，详见 [WaitEngine.awaitInterruptible]）：
 * - 所有阻塞/等待/图色/节点/截图/手势路径在轮询、遍历、扫描或等待分片（50ms）中检查
 *   `stopSignal`（绑定到 [QuickJsScriptEngine.isStopRequested]），不依赖 `interrupt()` 穿透 Java 阻塞；
 * - 收到 stop 后宿主绑定返回 `null`（`sleep` 返回 `undefined`），不抛宿主错误信封；
 *   `waitColor`/`waitMultiColor`/`waitImage`/`waitExist` 同时记录 `outcome=stopped`，其余阻塞 API 记录
 *   `<apiName> outcome=stopped elapsedMs=...`；
 * - 脚本最终由 [QuickJsScriptEngine.stop] 的 `ScriptStoppedException` 收尾，重复 stop 幂等且保持首次
 *   响应计时，每次新执行由引擎重置 stop 状态；非法参数仍按既有错误码抛错，不受 stop 语义改变。
 *
 * T55 日志语义：所有脚本 `log(...)` 与宿主事件均经 [onLog] 以 [ScriptLogEntry]（顺序号 + 时间戳 +
 * 级别 + 正文）按产生顺序投递，异常时追加 `ERROR` 摘要，UI 侧用有界 [ScriptLogBuffer] 保证不丢日志且
 * 限制行数/字符数。
 */
class ScriptHost(
    private val context: Context,
    private val onLog: (ScriptLogEntry) -> Unit,
) {

    companion object {
        private const val FRAME_TIMEOUT_MS = 4_000L
        private const val FRAME_WAIT_GRACE_MS = 1_000L
        private const val GESTURE_TIMEOUT_MS = 2_000L
        private const val GESTURE_WAIT_GRACE_MS = 800L
        private const val NODE_MAX_RESULTS = 50
        private const val NODE_MAX_RESULTS_CAP = 500

        /** 宿主错误信封的键名（由 [PRELUDE] 转成 `Error`）。 */
        private const val ERR_KEY = "__err"

        /**
         * 注入到引擎的 JS 前导：把 `__sl_*` 宿主绑定包装成脚本可见的全局 API。
         * 结构化结果在此 `JSON.parse` 成标准 JS 对象/数组；错误信封统一 `throw new Error(...)`。
         */
        val PRELUDE: String = """
            (function () {
                var __sl = {};
                __sl.log = __sl_log;
                __sl.isConnected = __sl_isConnected;
                __sl.screenSize = __sl_screenSize;
                __sl.capture = __sl_capture;
                __sl.findImage = __sl_findImage;
                __sl.findImageJson = __sl_findImageJson;
                __sl.findColor = __sl_findColor;
                __sl.findMultiColor = __sl_findMultiColor;
                __sl.waitColor = __sl_waitColor;
                __sl.waitMultiColor = __sl_waitMultiColor;
                __sl.waitImage = __sl_waitImage;
                __sl.findNodes = __sl_findNodes;
                __sl.resolveNode = __sl_resolveNode;
                __sl.isNodeStale = __sl_isNodeStale;
                __sl.exists = __sl_exists;
                __sl.waitExist = __sl_waitExist;
                __sl.nodeClick = __sl_nodeClick;
                __sl.nodeSetText = __sl_nodeSetText;
                __sl.click = __sl_click;
                __sl.swipe = __sl_swipe;
                __sl.longPress = __sl_longPress;
                __sl.sleep = __sl_sleep;
                __sl.stop = __sl_stop;

                function __slDecode(raw) {
                    if (raw === null || raw === undefined) { return null; }
                    var obj = JSON.parse(raw);
                    if (obj && obj.__err) { throw new Error(obj.__err); }
                    return obj;
                }
                function __slWrapMatch(result) {
                    if (result === null || result === undefined || typeof result !== "object") { return result; }
                    if (typeof result.x === "number" && typeof result.y === "number") {
                        result.click = function() {
                            var cx = result.x;
                            var cy = result.y;
                            if (typeof result.width === "number" && typeof result.height === "number") {
                                cx = result.x + result.width / 2;
                                cy = result.y + result.height / 2;
                            }
                            return globalThis.click(cx, cy);
                        };
                    }
                    return result;
                }
                function __slWrapNode(node) {
                    if (node === null || node === undefined || typeof node !== "object") { return node; }
                    if (node.handleId !== undefined && node.handleId !== null) {
                        node.refresh = function() {
                            return __slWrapNode(__slDecode(__sl.resolveNode(node.handleId)));
                        };
                        node.isStale = function() { return __sl.isNodeStale(node.handleId); };
                        node.exists = function() {
                            var stale = __sl.isNodeStale(node.handleId);
                            return stale === false;
                        };
                        node.waitExist = function(timeoutMs, pollMs) {
                            var timeout = (timeoutMs === undefined || timeoutMs === null) ? 5000 : timeoutMs;
                            var poll = (pollMs === undefined || pollMs === null) ? 200 : pollMs;
                            if (typeof timeout !== "number" || !isFinite(timeout) || timeout < 0 ||
                                Math.floor(timeout) !== timeout) {
                                throw new Error("INVALID_ARGUMENT: timeoutMs 需要有限整数");
                            }
                            if (typeof poll !== "number" || !isFinite(poll) || poll <= 0 ||
                                Math.floor(poll) !== poll) {
                                throw new Error("INVALID_ARGUMENT: pollMs 需要正整数");
                            }
                            var start = Date.now();
                            while (true) {
                                var stale = __sl.isNodeStale(node.handleId);
                                if (stale === null || stale === undefined) { return null; }
                                if (stale === false) {
                                    var raw = __sl.resolveNode(node.handleId);
                                    if (raw === null || raw === undefined) { return null; }
                                    try {
                                        return __slWrapNode(__slDecode(raw));
                                    } catch (e) {
                                        if (String(e && e.message ? e.message : e).indexOf("NODE_STALE:") !== 0) {
                                            throw e;
                                        }
                                    }
                                }
                                var elapsed = Date.now() - start;
                                if (elapsed >= timeout) { return null; }
                                var slice = Math.min(poll, timeout - elapsed);
                                if (slice <= 0) { return null; }
                                var sleepRaw = __sl.sleep(slice);
                                if (sleepRaw !== null && sleepRaw !== undefined) {
                                    var sleepResult = JSON.parse(sleepRaw);
                                    if (sleepResult && sleepResult.outcome === "stopped") { return null; }
                                }
                            }
                        };
                        node.click = function() {
                            return __slDecode(__sl.nodeClick(node.handleId));
                        };
                        node.setText = function(text) {
                            return __slDecode(__sl.nodeSetText(node.handleId, text));
                        };
                    }
                    return node;
                }
                function __slDecodeNodes(raw) {
                    var result = __slDecode(raw);
                    if (result && result.nodes) {
                        for (var i = 0; i < result.nodes.length; i++) {
                            result.nodes[i] = __slWrapNode(result.nodes[i]);
                        }
                    }
                    return result;
                }
                function __slHandleId(handle) {
                    return (handle && typeof handle === "object") ? handle.handleId : handle;
                }
                function __slSelectorFields(selector) {
                    if (selector && typeof selector === "object" && selector.__slSelectorFields) {
                        return selector.__slSelectorFields;
                    }
                    return selector;
                }
                function __slCopyFields(fields) {
                    var out = {};
                    for (var k in fields) {
                        if (Object.prototype.hasOwnProperty.call(fields, k)) { out[k] = fields[k]; }
                    }
                    return out;
                }
                function __slSelector(fields) {
                    var sel = {};
                    sel.__slSelectorFields = fields;
                    sel.text = function(value) {
                        var next = __slCopyFields(fields); next.text = value; return __slSelector(next);
                    };
                    sel.id = function(value) {
                        var next = __slCopyFields(fields); next.viewId = value; return __slSelector(next);
                    };
                    sel.desc = function(value) {
                        var next = __slCopyFields(fields); next.desc = value; return __slSelector(next);
                    };
                    sel.className = function(value) {
                        var next = __slCopyFields(fields); next.className = value; return __slSelector(next);
                    };
                    sel.exists = function() { return globalThis.exists(fields); };
                    sel.waitExist = function(timeoutMs, pollMs) {
                        if (arguments.length === 0) { return globalThis.waitExist(fields); }
                        if (arguments.length === 1) { return globalThis.waitExist(fields, timeoutMs); }
                        return globalThis.waitExist(fields, timeoutMs, pollMs);
                    };
                    sel.click = function() {
                        var found = __slDecodeNodes(__sl.findNodes(fields));
                        if (!found || !found.nodes || found.nodes.length === 0) {
                            throw new Error("NODE_NOT_FOUND: 未找到匹配节点");
                        }
                        return found.nodes[0].click();
                    };
                    sel.setText = function(text) {
                        var found = __slDecodeNodes(__sl.findNodes(fields));
                        if (!found || !found.nodes || found.nodes.length === 0) {
                            throw new Error("NODE_NOT_FOUND: 未找到匹配节点");
                        }
                        return found.nodes[0].setText(text);
                    };
                    return sel;
                }

                globalThis.log = function() { return __sl.log.apply(null, arguments); };
                globalThis.isConnected = function() { return __sl.isConnected(); };
                globalThis.screenSize = function() { return __slDecode(__sl.screenSize()); };
                globalThis.capture = function() { return __slDecode(__sl.capture()); };
                globalThis.findImage = function(templateName, region, options) { return __slWrapMatch(__slDecode(__sl.findImage(templateName, region, options))); };
                globalThis.findColor = function(color, region, options) { return __slWrapMatch(__slDecode(__sl.findColor(color, region, options))); };
                globalThis.findMultiColor = function(firstColor, offsets, region, options) { return __slWrapMatch(__slDecode(__sl.findMultiColor(firstColor, offsets, region, options))); };
                globalThis.waitColor = function(color, region, options) { return __slWrapMatch(__slDecode(__sl.waitColor(color, region, options))); };
                globalThis.waitMultiColor = function(firstColor, offsets, region, options) { return __slWrapMatch(__slDecode(__sl.waitMultiColor(firstColor, offsets, region, options))); };
                globalThis.waitImage = function(templateName, region, options) { return __slWrapMatch(__slDecode(__sl.waitImage(templateName, region, options))); };
                globalThis.findNodes = function(selector) { return __slDecodeNodes(__sl.findNodes(__slSelectorFields(selector))); };
                globalThis.refreshNode = function(handle) { return __slWrapNode(__slDecode(__sl.resolveNode(__slHandleId(handle)))); };
                globalThis.isNodeStale = function(handle) { return __sl.isNodeStale(__slHandleId(handle)); };
                globalThis.text = function(value) { return __slSelector({ text: value }); };
                globalThis.id = function(value) { return __slSelector({ viewId: value }); };
                globalThis.desc = function(value) { return __slSelector({ desc: value }); };
                globalThis.className = function(value) { return __slSelector({ className: value }); };
                globalThis.exists = function(selector) {
                    var result = __slDecode(__sl.exists(__slSelectorFields(selector)));
                    if (result === null || result === undefined) { return null; }
                    return !!result.exists;
                };
                globalThis.waitExist = function(selector, timeoutMs, pollMs) {
                    var raw = __sl.waitExist(__slSelectorFields(selector), timeoutMs, pollMs);
                    if (raw === null || raw === undefined) { return null; }
                    return __slWrapNode(__slDecode(raw));
                };
                globalThis.findImageJson = function(templateName, region, options) {
                    var raw = __sl.findImageJson(templateName, region, options);
                    if (raw === null || raw === undefined) { return null; }
                    var obj = JSON.parse(raw);
                    if (obj && obj.__err) { throw new Error(obj.__err); }
                    return raw;
                };
                globalThis.click = function(x, y) { return __slDecode(__sl.click(x, y)); };
                globalThis.swipe = function(x1, y1, x2, y2, durationMs) { return __slDecode(__sl.swipe(x1, y1, x2, y2, durationMs)); };
                globalThis.longPress = function(x, y, durationMs) { return __slDecode(__sl.longPress(x, y, durationMs)); };
                globalThis.sleep = function(ms) { __slDecode(__sl.sleep(ms)); };
                globalThis.stop = function() { __sl.stop(); };
            })();
        """.trimIndent()

        /** T53 脚本可见 API 白名单（公开 API）+ 仅宿主 prelude 使用的内部绑定。 */
        val API_WHITELIST: ScriptApiWhitelist = ScriptApiWhitelist(
            publicApis = linkedSetOf(
                "log", "isConnected", "screenSize", "capture",
                "findImage", "findImageJson", "findColor", "findMultiColor",
                "waitColor", "waitMultiColor", "waitImage",
                "findNodes", "refreshNode", "isNodeStale",
                "text", "id", "desc", "className",
                "exists", "waitExist",
                "click", "swipe", "longPress", "sleep", "stop",
            ),
            internalBindings = linkedSetOf(
                "__sl_log", "__sl_isConnected", "__sl_screenSize", "__sl_capture",
                "__sl_findImage", "__sl_findImageJson", "__sl_findColor", "__sl_findMultiColor",
                "__sl_waitColor", "__sl_waitMultiColor", "__sl_waitImage",
                "__sl_findNodes", "__sl_resolveNode", "__sl_isNodeStale",
                "__sl_exists", "__sl_waitExist", "__sl_nodeClick", "__sl_nodeSetText",
                "__sl_click", "__sl_swipe", "__sl_longPress", "__sl_sleep", "__sl_stop",
            ),
        )
    }

    private val pixelCache = PixelBufferCache()
    private val templates = HashMap<String, PreparedTemplate>()

    /** 当前引擎的停止信号（T26/T42/T54：等待与 sleep 类 API 在每次轮询前与 50ms 分片内检查）。 */
    @Volatile
    private var stopSignal: () -> Boolean = { false }

    /** T55：日志顺序号（每次脚本宿主实例从 0 递增，保证回调顺序可观测）。 */
    private val logSequence = AtomicLong(0L)

    @Volatile
    private var buffer: PixelBuffer? = null

    /** T55 统一日志出口：为每条日志附加级别、时间戳与顺序号后投递给 UI。 */
    private fun emitLog(level: ScriptLogLevel, message: String) {
        onLog(ScriptLogEntry(logSequence.getAndIncrement(), System.currentTimeMillis(), level, message))
    }

    private fun logInfo(message: String) = emitLog(ScriptLogLevel.INFO, message)

    private fun logWarn(message: String) = emitLog(ScriptLogLevel.WARN, message)

    /** T54：阻塞 API 被 stop 打断时的统一可观测日志（脚本侧不抛宿主错误，由 engine.stop() 收尾）。 */
    private fun logBlockingStopped(apiName: String, startNanos: Long) {
        val elapsed = String.format(
            java.util.Locale.US,
            "%.1f",
            (System.nanoTime() - startNanos) / 1_000_000.0,
        )
        emitLog(ScriptLogLevel.INFO, "$apiName outcome=stopped elapsedMs=$elapsed")
    }

    /** T55：宿主层异常摘要日志（消息 + 文件/行/列 + 压缩堆栈），与脚本日志共用同一顺序回调。 */
    fun logError(message: String) = emitLog(ScriptLogLevel.ERROR, message)

    /** 脚本执行前清理上一轮节点句柄，取一帧截图并复制为 [PixelBuffer]；返回 `null` 表示成功，否则为错误文本。 */
    suspend fun begin(): String? = withContext(Dispatchers.Default) {
        runCatching { AccessibilityNodeSelector.clearHandles() }
        captureBlocking()?.get(ERR_KEY) as? String
    }

    /** 脚本执行后释放像素缓存、模板缓存、截图缓存与全部节点句柄，并清除本轮 stop 信号绑定。 */
    fun end() {
        stopSignal = { false }
        buffer = null
        templates.clear()
        runCatching { pixelCache.invalidate() }
        runCatching { ScreenshotCache.invalidate("script_finished") }
        runCatching { AccessibilityNodeSelector.clearHandles() }
    }

    /** 注册宿主绑定（必须在 evaluate 之前调用；引擎必须配置与 [API_WHITELIST] 一致的沙箱白名单）。 */
    fun bind(engine: QuickJsScriptEngine) {
        val whitelist = engine.apiWhitelist
            ?: throw IllegalStateException("ScriptHost 需要使用配置了 API 白名单的 QuickJsScriptEngine")
        require(whitelist == API_WHITELIST) { "ScriptHost 与引擎的脚本 API 白名单不一致" }
        stopSignal = { engine.isStopRequested }
        engine.defineFunction("__sl_log") { args ->
            val message = args.joinToString(" ") { it?.toString() ?: "null" }
            emitLog(ScriptLogLevel.INFO, message)
            args.size
        }

        engine.defineFunction("__sl_isConnected") { ScriptAccessibilityService.isConnected }

        engine.defineFunction("__sl_screenSize") { buffer?.let { encode(sizeOf(it)) } }

        engine.defineFunction("__sl_capture") {
            val startNanos = System.nanoTime()
            val result = captureBlocking()
            if (stopSignal()) {
                logBlockingStopped("capture", startNanos)
                null
            } else {
                encode(result)
            }
        }

        engine.defineFunction("__sl_findImage") { args -> encode(findImage(args, "findImage")) }

        // T52 兼容别名：与 findImage 同一实现，但保留 JSON 字符串形态（0.4.x 兼容窗口内保留，下一主版本移除）。
        engine.defineFunction("__sl_findImageJson") { args -> encode(findImage(args, "findImageJson")) }

        engine.defineFunction("__sl_findColor") { args ->
            val color = parseColor(args.getOrNull(0))
                ?: return@defineFunction encode(err("INVALID_ARGUMENT", "color 需要 #RRGGBB / 0xRRGGBB 字符串或整数"))
            val region = asMap(args.getOrNull(1))
            val options = asMap(args.getOrNull(2))
            encode(findColor(color, region, options))
        }

        engine.defineFunction("__sl_findMultiColor") { args -> encode(findMultiColor(args)) }

        engine.defineFunction("__sl_waitColor") { args ->
            val color = parseColor(args.getOrNull(0))
                ?: return@defineFunction encode(err("INVALID_ARGUMENT", "color 需要 #RRGGBB / 0xRRGGBB 字符串或整数"))
            encode(waitColor(color, asMap(args.getOrNull(1)), asMap(args.getOrNull(2))))
        }

        engine.defineFunction("__sl_waitMultiColor") { args -> encode(waitMultiColor(args)) }

        engine.defineFunction("__sl_waitImage") { args -> encode(waitImage(args)) }

        engine.defineFunction("__sl_click") { args ->
            val x = args.getOrNull(0)?.let { asDouble(it) }
            val y = args.getOrNull(1)?.let { asDouble(it) }
            encode(
                if (x == null || y == null) {
                    err("INVALID_ARGUMENT", "click(x, y) 需要两个有限数字")
                } else {
                    runGesture("click") { cb ->
                        AccessibilityGestureExecutor.click(x.toFloat(), y.toFloat(), GESTURE_TIMEOUT_MS, cb)
                    }
                },
            )
        }

        engine.defineFunction("__sl_swipe") { args ->
            val x1 = args.getOrNull(0)?.let { asDouble(it) }
            val y1 = args.getOrNull(1)?.let { asDouble(it) }
            val x2 = args.getOrNull(2)?.let { asDouble(it) }
            val y2 = args.getOrNull(3)?.let { asDouble(it) }
            val duration = args.getOrNull(4)?.let { asLong(it) }
            encode(
                when {
                    x1 == null || y1 == null || x2 == null || y2 == null ->
                        err("INVALID_ARGUMENT", "swipe(x1, y1, x2, y2, durationMs?) 需要四个有限数字")
                    duration != null && duration <= 0L ->
                        err("INVALID_ARGUMENT", "swipe durationMs 必须大于 0")
                    else -> {
                        val d = duration ?: AccessibilityGestureExecutor.DEFAULT_SWIPE_DURATION_MS
                        runGesture("swipe") { cb ->
                            AccessibilityGestureExecutor.swipe(
                                x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(),
                                durationMs = d, timeoutMs = GESTURE_TIMEOUT_MS, callback = cb,
                            )
                        }
                    }
                },
            )
        }

        engine.defineFunction("__sl_longPress") { args ->
            val x = args.getOrNull(0)?.let { asDouble(it) }
            val y = args.getOrNull(1)?.let { asDouble(it) }
            val duration = args.getOrNull(2)?.let { asLong(it) }
            encode(
                when {
                    x == null || y == null ->
                        err("INVALID_ARGUMENT", "longPress(x, y, durationMs?) 需要两个有限数字")
                    duration != null && duration < 0L ->
                        err("INVALID_ARGUMENT", "longPress durationMs 不能为负")
                    else -> {
                        val d = duration ?: AccessibilityGestureExecutor.DEFAULT_LONG_PRESS_DURATION_MS
                        runGesture("longPress") { cb ->
                            AccessibilityGestureExecutor.longPress(
                                x.toFloat(), y.toFloat(),
                                durationMs = d, timeoutMs = GESTURE_TIMEOUT_MS, callback = cb,
                            )
                        }
                    }
                },
            )
        }

        engine.defineFunction("__sl_findNodes") { args -> encode(findNodes(asMap(args.getOrNull(0)))) }

        engine.defineFunction("__sl_resolveNode") { args -> encode(resolveNode(args.getOrNull(0))) }

        engine.defineFunction("__sl_isNodeStale") { args -> isNodeStale(args.getOrNull(0)) }

        engine.defineFunction("__sl_exists") { args -> encode(exists(asMap(args.getOrNull(0)))) }

        engine.defineFunction("__sl_waitExist") { args -> encode(waitExist(args)) }

        engine.defineFunction("__sl_nodeClick") { args -> encode(nodeClick(args.getOrNull(0))) }

        engine.defineFunction("__sl_nodeSetText") { args -> encode(nodeSetText(args.getOrNull(0), args.getOrNull(1))) }

        engine.defineFunction("__sl_sleep") { args -> encode(sleep(args.getOrNull(0))) }

        // T52 全局 stop()：脚本主动停止当前执行，复用引擎停止链路（stop 标志 + interruptEvaluation）。
        engine.defineFunction("__sl_stop") {
            emitLog(ScriptLogLevel.INFO, "stop outcome=requested")
            runCatching { engine.stop() }
            null
        }
    }

    // ------------------------------------------------------------------
    // findImage（T52：脚本侧拿到标准 JS 对象）
    // ------------------------------------------------------------------

    private fun findImage(args: Array<Any?>, apiName: String = "findImage"): Map<String, Any?>? {
        val startNanos = System.nanoTime()
        if (stopSignal()) {
            logBlockingStopped(apiName, startNanos)
            return null
        }
        val region = asMap(args.getOrNull(1))
        val options = asMap(args.getOrNull(2))
        val rect = rectOf(region)
            ?: return err("INVALID_REGION", "region 需要 {x, y, width, height} 四个有限整数")
        val threshold = options?.get("threshold")?.let { asDouble(it) }?.toFloat()
            ?: ImageMatcher.DEFAULT_THRESHOLD

        if (!ScriptAccessibilityService.isConnected) {
            return err("NOT_CONNECTED", "无障碍服务未连接，无法截图与找图")
        }
        val source = buffer ?: return err("FRAME_UNAVAILABLE", "没有可用截图帧，请先调用 capture()")
        val prepared = when (val t = loadTemplate(args.getOrNull(0))) {
            is PreparedTemplate -> t
            is TemplateLoadError -> return err(t.code, t.message)
            else -> return err("TEMPLATE_NOT_FOUND", "模板未找到")
        }

        return try {
            val result = matchImageValue(prepared, source, rect, threshold, stopRequested = { stopSignal() })
            if (stopSignal()) {
                logBlockingStopped(apiName, startNanos)
                null
            } else {
                result
            }
        } catch (e: IllegalArgumentException) {
            err("INVALID_ARGUMENT", e.message ?: "找图参数非法")
        } catch (e: IllegalStateException) {
            err("FRAME_UNAVAILABLE", e.message ?: "像素缓冲不可用")
        }
    }

    /** T25 找图核心匹配（findImage 与 waitImage 共用；返回 null 表示未命中/stop，非法参数抛既有异常）。 */
    private fun matchImageValue(
        prepared: PreparedTemplate,
        source: PixelBuffer,
        rect: Rect,
        threshold: Float,
        stopRequested: () -> Boolean = { false },
    ): Map<String, Any?>? {
        val stats = ImageSearchStats()
        val match = ImageMatcher.findImage(
            prepared, source, rect, TemplateMatchConfig(threshold = threshold), stats, RegionLimitConfig(),
            stopRequested,
        ) ?: return null
        return matchObject(match, stats)
    }

    private fun matchObject(match: ImageMatch, stats: ImageSearchStats): Map<String, Any?> {
        val region = stats.searchedRegion
        return linkedMapOf(
            // 稳定字段
            "x" to match.x,
            "y" to match.y,
            "width" to match.width,
            "height" to match.height,
            "score" to match.score.toDouble(),
            // 扩展字段（stats）
            "region" to linkedMapOf<String, Any?>(
                "x" to (region?.left ?: 0),
                "y" to (region?.top ?: 0),
                "width" to (region?.width() ?: 0),
                "height" to (region?.height() ?: 0),
            ),
            "algorithm" to (stats.algorithm?.name ?: "NCC"),
            "threshold" to stats.threshold.toDouble(),
            "elapsedMs" to stats.elapsedMs,
            "searchedPixels" to stats.searchedPixels,
        )
    }

    /**
     * 按含扩展名的模板名在本地 `templates/` 根目录解析并缓存预处理结果。
     * 未命中返回 [TemplateLoadError]（由调用方转成错误信封）。
     */
    private fun loadTemplate(name: Any?): Any? {
        if (name !is String) {
            return TemplateLoadError("INVALID_ARGUMENT", "templateName 必须是字符串（含扩展名，如 preview.png）")
        }
        if (name.isBlank()) return TemplateLoadError("INVALID_ARGUMENT", "templateName 不能为空")
        if (name.contains('/') || name.contains('\\') || name.contains("..")) {
            return TemplateLoadError("INVALID_ARGUMENT", "templateName 不能包含路径分隔符：$name")
        }
        templates[name]?.let { return it }
        // 与列表扫描同源：在所有本地根目录的 templates/ 下解析（外部私有目录优先，其次内部目录）。
        val file = LocalLibrary.roots(context)
            .map { root -> File(File(root, LocalLibrary.TEMPLATES_DIR), name) }
            .firstOrNull { it.isFile && LocalLibrary.isUnderRoots(context, it) }
            ?: return TemplateLoadError("TEMPLATE_NOT_FOUND", name)
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            ?: return TemplateLoadError("TEMPLATE_DECODE_FAILED", name)
        val prepared = try {
            ImageMatcher.prepare(bitmap)
        } catch (t: Throwable) {
            return TemplateLoadError("TEMPLATE_PREPARE_FAILED", "$name: ${t.message ?: t::class.java.simpleName}")
        } finally {
            bitmap.recycle()
        }
        templates[name] = prepared
        return prepared
    }

    // ------------------------------------------------------------------
    // findColor
    // ------------------------------------------------------------------

    private fun findColor(color: Int, region: Map<*, *>?, options: Map<*, *>?): Map<String, Any?>? {
        val startNanos = System.nanoTime()
        if (stopSignal()) {
            logBlockingStopped("findColor", startNanos)
            return null
        }
        val rect = rectOf(region)
            ?: return err("INVALID_REGION", "region 需要 {x, y, width, height} 四个有限整数")
        val threshold = options?.get("threshold")?.let { asLong(it) }?.toInt()
            ?: ColorMatcher.DEFAULT_THRESHOLD

        if (!ScriptAccessibilityService.isConnected) {
            return err("NOT_CONNECTED", "无障碍服务未连接，无法截图与找色")
        }
        val source = buffer ?: return err("FRAME_UNAVAILABLE", "没有可用截图帧，请先调用 capture()")

        return try {
            val result = matchColorValue(color, source, rect, threshold, stopRequested = { stopSignal() })
            if (stopSignal()) {
                logBlockingStopped("findColor", startNanos)
                null
            } else {
                result
            }
        } catch (e: IllegalArgumentException) {
            err("INVALID_ARGUMENT", e.message ?: "找色参数非法")
        } catch (e: IllegalStateException) {
            err("FRAME_UNAVAILABLE", e.message ?: "像素缓冲不可用")
        }
    }

    /** T23 找色核心匹配（findColor 与 waitColor 共用；返回 null 表示未命中/stop）。 */
    private fun matchColorValue(
        color: Int,
        source: PixelBuffer,
        rect: Rect,
        threshold: Int,
        stopRequested: () -> Boolean = { false },
    ): Map<String, Any?>? {
        val stats = ColorSearchStats()
        val hit = ColorMatcher.findColor(
            source, color, rect, threshold, stats, RegionLimitConfig(), stopRequested,
        ) ?: return null
        val searched = stats.searchedRegion
        return linkedMapOf(
            // 稳定字段
            "x" to hit.x,
            "y" to hit.y,
            "score" to hit.score.toDouble(),
            // 扩展字段（stats）
            "color" to String.format(java.util.Locale.ROOT, "#%06X", color),
            "threshold" to threshold,
            "region" to linkedMapOf<String, Any?>(
                "x" to (searched?.left ?: 0),
                "y" to (searched?.top ?: 0),
                "width" to (searched?.width() ?: 0),
                "height" to (searched?.height() ?: 0),
            ),
            "elapsedMs" to stats.elapsedMs,
            "scannedPixels" to stats.scannedPixels,
        )
    }

    // ------------------------------------------------------------------
    // findMultiColor（T24：基准色 + 偏移点 ≤8，语义对齐 T23 ColorMatcher）
    // ------------------------------------------------------------------

    private fun findMultiColor(args: Array<Any?>): Map<String, Any?>? {
        val startNanos = System.nanoTime()
        if (stopSignal()) {
            logBlockingStopped("findMultiColor", startNanos)
            return null
        }
        val query = when (val parsed = parseMultiColorQuery(
            args.getOrNull(0), args.getOrNull(1), args.getOrNull(2), asMap(args.getOrNull(3)),
        )) {
            is MultiColorParse.Ok -> parsed.query
            is MultiColorParse.Error -> return err(parsed.code, parsed.message)
        }

        if (!ScriptAccessibilityService.isConnected) {
            return err("NOT_CONNECTED", "无障碍服务未连接，无法截图与多点找色")
        }
        val source = buffer ?: return err("FRAME_UNAVAILABLE", "没有可用截图帧，请先调用 capture()")

        return try {
            val result = matchMultiColorValue(query, source, stopRequested = { stopSignal() })
            if (stopSignal()) {
                logBlockingStopped("findMultiColor", startNanos)
                null
            } else {
                result
            }
        } catch (e: IllegalArgumentException) {
            err("INVALID_ARGUMENT", e.message ?: "多点找色参数非法")
        } catch (e: IllegalStateException) {
            err("FRAME_UNAVAILABLE", e.message ?: "像素缓冲不可用")
        }
    }

    /** 解析 findMultiColor / waitMultiColor 的匹配参数（保持 T24 的校验顺序与错误码）。 */
    private fun parseMultiColorQuery(
        firstColorRaw: Any?,
        offsetsRaw: Any?,
        regionRaw: Any?,
        options: Map<*, *>?,
    ): MultiColorParse {
        val firstColor = parseColor(firstColorRaw)
            ?: return MultiColorParse.Error(
                "INVALID_ARGUMENT",
                "firstColor 需要 #RRGGBB / 0xRRGGBB 字符串或整数",
            )
        val offsets = when (val parsed = parseOffsets(offsetsRaw)) {
            is OffsetParseResult.Ok -> parsed.offsets
            is OffsetParseResult.Error -> return MultiColorParse.Error("INVALID_ARGUMENT", parsed.message)
        }
        val rect = rectOf(asMap(regionRaw))
            ?: return MultiColorParse.Error("INVALID_REGION", "region 需要 {x, y, width, height} 四个有限整数")
        val threshold = if (options != null && options.containsKey("threshold")) {
            asDouble(options["threshold"])
                ?: return MultiColorParse.Error("INVALID_ARGUMENT", "threshold 需要有限数值")
        } else {
            MultiColorMatcher.DEFAULT_THRESHOLD.toDouble()
        }
        val algorithm = when (val raw = options?.get("algorithm")) {
            null -> ColorMatcher.DEFAULT_ALGORITHM
            is String -> ColorMatchAlgorithm.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
                ?: return MultiColorParse.Error(
                    "INVALID_ARGUMENT",
                    "algorithm 需要 CHANNEL_TOLERANCE / EUCLIDEAN_DISTANCE / SIMILARITY_PERCENT",
                )
            else -> return MultiColorParse.Error(
                "INVALID_ARGUMENT",
                "algorithm 需要 CHANNEL_TOLERANCE / EUCLIDEAN_DISTANCE / SIMILARITY_PERCENT",
            )
        }
        return MultiColorParse.Ok(MultiColorQuery(firstColor, offsets, rect, threshold, algorithm))
    }

    /** T24 多点找色核心匹配（findMultiColor 与 waitMultiColor 共用；返回 null 表示未命中/stop）。 */
    private fun matchMultiColorValue(
        query: MultiColorQuery,
        source: PixelBuffer,
        stopRequested: () -> Boolean = { false },
    ): Map<String, Any?>? {
        val stats = MultiColorSearchStats()
        val hit = MultiColorMatcher.findMultiColor(
            buffer = source,
            firstColor = query.firstColor,
            offsets = query.offsets,
            region = query.rect,
            config = ColorMatchConfig(query.algorithm, query.threshold),
            stats = stats,
            limits = RegionLimitConfig(),
            stopRequested = stopRequested,
        ) ?: return null
        val searched = stats.searchedRegion
        return linkedMapOf(
            // 稳定字段
            "x" to hit.x,
            "y" to hit.y,
            "score" to hit.score.toDouble(),
            // 扩展字段（stats）
            "firstColor" to String.format(java.util.Locale.ROOT, "#%06X", query.firstColor and 0xFFFFFF),
            "offsetCount" to query.offsets.size,
            "algorithm" to (stats.algorithm?.name ?: query.algorithm.name),
            "threshold" to stats.threshold,
            "region" to linkedMapOf<String, Any?>(
                "x" to (searched?.left ?: 0),
                "y" to (searched?.top ?: 0),
                "width" to (searched?.width() ?: 0),
                "height" to (searched?.height() ?: 0),
            ),
            "elapsedMs" to stats.elapsedMs,
            "scannedPixels" to stats.scannedPixels,
            "baseCandidates" to stats.baseCandidates,
            "offsetChecks" to stats.offsetChecks,
        )
    }

    // ------------------------------------------------------------------
    // T26 waitColor / waitMultiColor / waitImage
    // ------------------------------------------------------------------

    private fun waitColor(
        color: Int,
        region: Map<*, *>?,
        options: Map<*, *>?,
    ): Map<String, Any?>? {
        val rect = rectOf(region)
            ?: return err("INVALID_REGION", "region 需要 {x, y, width, height} 四个有限整数")
        val threshold = if (options != null && options.containsKey("threshold")) {
            val value = asLongStrict(options["threshold"])
            if (value == null || value < Int.MIN_VALUE || value > Int.MAX_VALUE) {
                return err("INVALID_ARGUMENT", "threshold 需要有限整数")
            }
            value.toInt()
        } else {
            ColorMatcher.DEFAULT_THRESHOLD
        }
        val waitOptions = try {
            parseWaitOptions(options)
        } catch (e: WaitAbort) {
            return err(e.code, e.message ?: "等待参数非法")
        }
        if (!ScriptAccessibilityService.isConnected) {
            return err("NOT_CONNECTED", "无障碍服务未连接，无法等待找色")
        }
        val stats = WaitStats()
        return executeWait("waitColor", waitOptions, stats) {
            val capture = captureBlocking()
            if (stopSignal()) {
                WaitPoll.Miss
            } else {
                val failure = errorInfo(capture)
                if (failure != null) {
                    WaitPoll.Failed(failure.first, failure.second)
                } else {
                    val source = buffer
                    if (source == null) {
                        WaitPoll.Failed("FRAME_UNAVAILABLE", "没有可用截图帧，请先调用 capture()")
                    } else {
                        try {
                            val hit = matchColorValue(
                                color, source, rect, threshold, stopRequested = { stopSignal() },
                            )
                            if (stopSignal()) WaitPoll.Miss
                            else if (hit == null) WaitPoll.Miss else WaitPoll.Hit(hit)
                        } catch (e: IllegalArgumentException) {
                            throw WaitAbort("INVALID_ARGUMENT", e.message ?: "找色参数非法")
                        } catch (e: IllegalStateException) {
                            throw WaitAbort("FRAME_UNAVAILABLE", e.message ?: "像素缓冲不可用")
                        }
                    }
                }
            }
        }
    }

    private fun waitMultiColor(args: Array<Any?>): Map<String, Any?>? {
        val options = asMap(args.getOrNull(3))
        val query = when (val parsed = parseMultiColorQuery(
            args.getOrNull(0), args.getOrNull(1), args.getOrNull(2), options,
        )) {
            is MultiColorParse.Ok -> parsed.query
            is MultiColorParse.Error -> return err(parsed.code, parsed.message)
        }
        val waitOptions = try {
            parseWaitOptions(options)
        } catch (e: WaitAbort) {
            return err(e.code, e.message ?: "等待参数非法")
        }
        if (!ScriptAccessibilityService.isConnected) {
            return err("NOT_CONNECTED", "无障碍服务未连接，无法等待多点找色")
        }
        val stats = WaitStats()
        return executeWait("waitMultiColor", waitOptions, stats) {
            val capture = captureBlocking()
            if (stopSignal()) {
                WaitPoll.Miss
            } else {
                val failure = errorInfo(capture)
                if (failure != null) {
                    WaitPoll.Failed(failure.first, failure.second)
                } else {
                    val source = buffer
                    if (source == null) {
                        WaitPoll.Failed("FRAME_UNAVAILABLE", "没有可用截图帧，请先调用 capture()")
                    } else {
                        try {
                            val hit = matchMultiColorValue(query, source, stopRequested = { stopSignal() })
                            if (stopSignal()) WaitPoll.Miss
                            else if (hit == null) WaitPoll.Miss else WaitPoll.Hit(hit)
                        } catch (e: IllegalArgumentException) {
                            throw WaitAbort("INVALID_ARGUMENT", e.message ?: "多点找色参数非法")
                        } catch (e: IllegalStateException) {
                            throw WaitAbort("FRAME_UNAVAILABLE", e.message ?: "像素缓冲不可用")
                        }
                    }
                }
            }
        }
    }

    private fun waitImage(args: Array<Any?>): Map<String, Any?>? {
        val region = asMap(args.getOrNull(1))
        val options = asMap(args.getOrNull(2))
        val rect = rectOf(region)
            ?: return err("INVALID_REGION", "region 需要 {x, y, width, height} 四个有限整数")
        val threshold = if (options != null && options.containsKey("threshold")) {
            asDouble(options["threshold"])?.toFloat()
                ?: return err("INVALID_ARGUMENT", "threshold 需要有限数值")
        } else {
            ImageMatcher.DEFAULT_THRESHOLD
        }
        val waitOptions = try {
            parseWaitOptions(options)
        } catch (e: WaitAbort) {
            return err(e.code, e.message ?: "等待参数非法")
        }
        if (!ScriptAccessibilityService.isConnected) {
            return err("NOT_CONNECTED", "无障碍服务未连接，无法等待找图")
        }
        val prepared = when (val t = loadTemplate(args.getOrNull(0))) {
            is PreparedTemplate -> t
            is TemplateLoadError -> return err(t.code, t.message)
            else -> return err("TEMPLATE_NOT_FOUND", "模板未找到")
        }
        val stats = WaitStats()
        return executeWait("waitImage", waitOptions, stats) {
            val capture = captureBlocking()
            if (stopSignal()) {
                WaitPoll.Miss
            } else {
                val failure = errorInfo(capture)
                if (failure != null) {
                    WaitPoll.Failed(failure.first, failure.second)
                } else {
                    val source = buffer
                    if (source == null) {
                        WaitPoll.Failed("FRAME_UNAVAILABLE", "没有可用截图帧，请先调用 capture()")
                    } else {
                        try {
                            val hit = matchImageValue(
                                prepared, source, rect, threshold, stopRequested = { stopSignal() },
                            )
                            if (stopSignal()) WaitPoll.Miss
                            else if (hit == null) WaitPoll.Miss else WaitPoll.Hit(hit)
                        } catch (e: IllegalArgumentException) {
                            throw WaitAbort("INVALID_ARGUMENT", e.message ?: "找图参数非法")
                        } catch (e: IllegalStateException) {
                            throw WaitAbort("FRAME_UNAVAILABLE", e.message ?: "像素缓冲不可用")
                        }
                    }
                }
            }
        }
    }

    private fun parseWaitOptions(options: Map<*, *>?): WaitOptions {
        val timeoutMs = parseWaitLongOption(options, "timeoutMs") ?: WaitEngine.DEFAULT_TIMEOUT_MS
        val pollMs = parseWaitLongOption(options, "pollMs") ?: WaitEngine.DEFAULT_POLL_MS
        try {
            WaitEngine.validateParameters(timeoutMs, pollMs)
        } catch (e: IllegalArgumentException) {
            throw WaitAbort("INVALID_ARGUMENT", e.message ?: "等待参数非法")
        }
        return WaitOptions(timeoutMs, pollMs)
    }

    private fun parseWaitLongOption(options: Map<*, *>?, key: String): Long? {
        if (options == null || !options.containsKey(key)) return null
        val raw = options[key]
        val value = (raw as? Number)?.toDouble()
            ?: throw WaitAbort("INVALID_ARGUMENT", "$key 需要有限整数")
        if (!value.isFinite() || value != Math.rint(value) ||
            value < Long.MIN_VALUE.toDouble() || value > Long.MAX_VALUE.toDouble()
        ) {
            throw WaitAbort("INVALID_ARGUMENT", "$key 需要有限整数")
        }
        return value.toLong()
    }

    /**
     * 执行一次等待（T26）：委托 `core-image` [WaitEngine] 轮询/超时/停止检查，
     * 每轮通过 [captureBlocking] 取新帧后复用 find 类匹配核心逻辑与结果/错误码。
     */
    private fun executeWait(
        name: String,
        options: WaitOptions,
        stats: WaitStats,
        poll: () -> WaitPoll<Map<String, Any?>>,
    ): Map<String, Any?>? {
        val result = try {
            WaitEngine.waitFor<Map<String, Any?>>(
                timeoutMs = options.timeoutMs,
                pollMs = options.pollMs,
                stopRequested = { stopSignal() },
                stats = stats,
                poll = poll,
            )
        } catch (e: WaitAbort) {
            stats.lastError = "${e.code}: ${e.message ?: "等待参数非法"}"
            logWait(name, stats, null)
            return err(e.code, e.message ?: "等待参数非法")
        } catch (e: IllegalArgumentException) {
            val message = e.message ?: "等待参数非法"
            stats.lastError = "INVALID_ARGUMENT: $message"
            logWait(name, stats, null)
            return err("INVALID_ARGUMENT", message)
        }
        logWait(name, stats, result)
        return result?.let { withWaitStats(it, stats) }
    }

    private fun withWaitStats(hit: Map<String, Any?>, stats: WaitStats): Map<String, Any?> =
        LinkedHashMap(hit).apply {
            put(
                "wait",
                linkedMapOf<String, Any?>(
                    "outcome" to "hit",
                    "hit" to stats.hit,
                    "timedOut" to stats.timedOut,
                    "stopped" to stats.stopped,
                    "pollCount" to stats.pollCount,
                    "elapsedMs" to stats.elapsedMs,
                    "timeoutMs" to stats.timeoutMs,
                    "pollMs" to stats.pollMs,
                    "lastError" to (stats.lastError ?: JSONObject.NULL),
                ),
            )
        }

    private fun logWait(name: String, stats: WaitStats, hit: Map<String, Any?>?) {
        val outcome = when {
            stats.hit -> "hit"
            stats.stopped -> "stopped"
            stats.timedOut -> "timeout"
            else -> "error"
        }
        val resultInfo = hit?.let {
            " x=${it["x"]} y=${it["y"]} score=${it["score"]}"
        } ?: ""
        val elapsed = String.format(java.util.Locale.US, "%.1f", stats.elapsedMs)
        logInfo(
            "$name outcome=$outcome pollCount=${stats.pollCount} elapsedMs=$elapsed " +
                "timeoutMs=${stats.timeoutMs} pollMs=${stats.pollMs} " +
                "lastError=${stats.lastError ?: "none"}$resultInfo",
        )
    }

    private fun errorInfo(result: Map<String, Any?>?): Pair<String, String>? {
        val raw = result?.get(ERR_KEY) as? String ?: return null
        val index = raw.indexOf(": ")
        return if (index > 0) raw.substring(0, index) to raw.substring(index + 2) else "UNKNOWN" to raw
    }

    private fun parseOffsets(value: Any?): OffsetParseResult {
        val items: List<*> = when (value) {
            is List<*> -> value
            is Array<*> -> value.toList()
            else -> return OffsetParseResult.Error("offsets 需要数组 [[dx, dy, color], ...]（最多 8 个偏移点）")
        }
        if (items.size > MultiColorMatcher.MAX_OFFSETS) {
            return OffsetParseResult.Error("偏移点数量不能超过 ${MultiColorMatcher.MAX_OFFSETS}: ${items.size}")
        }
        val out = ArrayList<ColorOffset>(items.size)
        for ((index, item) in items.withIndex()) {
            val parts: List<*> = when (item) {
                is List<*> -> item
                is Array<*> -> item.toList()
                else -> return OffsetParseResult.Error("offsets[$index] 需要 [dx, dy, color] 三元组")
            }
            if (parts.size != 3) {
                return OffsetParseResult.Error("offsets[$index] 需要 [dx, dy, color] 三元组")
            }
            val dx = asLongStrict(parts[0])
                ?: return OffsetParseResult.Error("offsets[$index] 的 dx 需要有限整数")
            val dy = asLongStrict(parts[1])
                ?: return OffsetParseResult.Error("offsets[$index] 的 dy 需要有限整数")
            if (dx < Int.MIN_VALUE || dx > Int.MAX_VALUE || dy < Int.MIN_VALUE || dy > Int.MAX_VALUE) {
                return OffsetParseResult.Error("offsets[$index] 的偏移量超出整数范围")
            }
            val color = parseColor(parts[2])
                ?: return OffsetParseResult.Error("offsets[$index] 的 color 需要 #RRGGBB / 0xRRGGBB 字符串或整数")
            out.add(ColorOffset(dx.toInt(), dy.toInt(), color))
        }
        return OffsetParseResult.Ok(out)
    }

    /** 偏移量/坐标必须是整数（拒绝 1.5 这类非整数值）。 */
    private fun asLongStrict(value: Any?): Long? = when (value) {
        is Number -> {
            val d = value.toDouble()
            if (!d.isFinite() || d != Math.rint(d)) null else d.toLong()
        }
        is String -> value.trim().toLongOrNull()
        else -> null
    }

    // ------------------------------------------------------------------
    // 手势（T13）与节点读取（T12）
    // ------------------------------------------------------------------

    private fun runGesture(
        apiName: String,
        start: ((GestureOutcome) -> Unit) -> GestureRequest,
    ): Map<String, Any?>? {
        val startNanos = System.nanoTime()
        val latch = CountDownLatch(1)
        val outcome = AtomicReference<GestureOutcome>()
        val request = try {
            start {
                outcome.set(it)
                latch.countDown()
            }
        } catch (e: IllegalArgumentException) {
            return err("INVALID_ARGUMENT", e.message ?: "手势参数非法")
        }
        val delivered = WaitEngine.awaitInterruptible(
            timeoutMs = GESTURE_TIMEOUT_MS + GESTURE_WAIT_GRACE_MS,
            stopRequested = { stopSignal() },
            onCancelled = { runCatching { request.cancel() } },
            awaitSlice = { sliceMs -> latch.await(sliceMs, TimeUnit.MILLISECONDS) },
        )
        if (!delivered) {
            runCatching { request.cancel() }
            if (stopSignal()) {
                logBlockingStopped(apiName, startNanos)
                return null
            }
            return err("GESTURE_TIMEOUT", "手势等待超时（${GESTURE_TIMEOUT_MS}ms）")
        }
        return when (val o = outcome.get()) {
            is GestureOutcome.Success -> linkedMapOf(
                "ok" to true,
                "type" to o.type.name,
                "elapsedMs" to o.elapsedMs,
            )
            is GestureOutcome.Failure -> linkedMapOf(
                "ok" to false,
                "error" to "${o.error.code}: ${o.error.message}",
                "cancelled" to o.cancelled,
                "timedOut" to o.timedOut,
            )
            null -> err("GESTURE_TIMEOUT", "手势未回调")
        }
    }

    /**
     * T30 正式节点选择器入口：解析/校验选择器并委托 `core-a11y` [AccessibilityNodeSelector] 查找，
     * 返回带稳定 `handleId` 与定位路径的节点对象列表。
     *
     * 失败路径（均通过错误信封抛出并在 core-a11y 记录 lastError/日志）：
     * - 未连接 -> `NOT_CONNECTED`（先于选择器校验，保持既有失败语义）；
     * - 选择器为空 -> `EMPTY_SELECTOR`；
     * - 字段非法 -> `INVALID_SELECTOR`；
     * - 未匹配 -> `NODE_NOT_FOUND`。
     */
    private fun findNodes(selector: Map<*, *>?): Map<String, Any?>? {
        val startNanos = System.nanoTime()
        if (!ScriptAccessibilityService.isConnected) {
            return err("NOT_CONNECTED", "无障碍服务未连接，无法读取节点")
        }
        return try {
            val limits = nodeLimits(selector)
            val maxResults = (nodeOptionInt(selector, "maxResults") ?: NODE_MAX_RESULTS)
                .coerceIn(1, NODE_MAX_RESULTS_CAP)
            when (val result = AccessibilityNodeSelector.find(
                selector, limits, maxResults, stopRequested = { stopSignal() },
            )) {
                is NodeFindResult.Success -> linkedMapOf(
                    "ok" to true,
                    "nodes" to result.handles.map { handle ->
                        nodeObject(handle.snapshot, handle.handleId, handle.locator.path)
                    },
                    "nodeCount" to result.stats.nodeCount,
                    "truncated" to result.stats.truncated,
                    "matchedCount" to result.matchedCount,
                    "resultsTruncated" to result.resultsTruncated,
                    "maxDepthReached" to result.stats.maxDepthReached,
                    "maxDepth" to result.stats.maxDepth,
                    "maxNodes" to result.stats.maxNodes,
                    "elapsedMs" to result.stats.elapsedMs,
                )
                is NodeFindResult.Failure -> {
                    if (result.errorCode == AccessibilityErrorCode.INTERRUPTED) {
                        logBlockingStopped("findNodes", startNanos)
                        null
                    } else {
                        err(result.errorCode.name, result.message)
                    }
                }
            }
        } catch (e: IllegalArgumentException) {
            err("INVALID_ARGUMENT", e.message ?: "节点读取参数非法")
        } catch (t: Throwable) {
            err("NODE_READ_FAILED", t.message ?: "节点读取失败")
        }
    }

    private fun nodeLimits(selector: Map<*, *>?): NodeReadLimits = NodeReadLimits(
        maxDepth = nodeOptionInt(selector, "maxDepth") ?: NodeReadLimits.DEFAULT_MAX_DEPTH,
        maxNodes = nodeOptionInt(selector, "maxNodes") ?: NodeReadLimits.DEFAULT_MAX_NODES,
    )

    private fun nodeOptionInt(selector: Map<*, *>?, key: String): Int? {
        if (selector == null || !selector.containsKey(key)) return null
        val raw = selector[key] ?: return null
        val value = asLongStrict(raw) ?: throw IllegalArgumentException("$key 需要整数")
        if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) {
            throw IllegalArgumentException("$key 超出整数范围")
        }
        return value.toInt()
    }

    /** 解析节点句柄并返回最新节点快照；失效/失败按 `NODE_STALE` 等错误码抛出。 */
    private fun resolveNode(rawHandleId: Any?): Map<String, Any?>? {
        val startNanos = System.nanoTime()
        val handleId = asLongStrict(rawHandleId)
            ?: return err("INVALID_ARGUMENT", "节点句柄 handleId 需要整数")
        return when (val result = AccessibilityNodeSelector.resolveHandle(
            handleId, stopRequested = { stopSignal() },
        )) {
            is NodeHandleResolution.Alive ->
                nodeObject(result.snapshot, result.handleId, result.locator.path)
            is NodeHandleResolution.Stale -> err("NODE_STALE", result.message)
            is NodeHandleResolution.Failure -> {
                if (result.errorCode == AccessibilityErrorCode.INTERRUPTED) {
                    logBlockingStopped("refreshNode", startNanos)
                    null
                } else {
                    err(result.errorCode.name, result.message)
                }
            }
        }
    }

    private fun isNodeStale(rawHandleId: Any?): Boolean? {
        val handleId = asLongStrict(rawHandleId) ?: return true
        if (stopSignal()) return null
        return when (AccessibilityNodeSelector.resolveHandle(
            handleId, stopRequested = { stopSignal() },
        )) {
            is NodeHandleResolution.Failure -> if (stopSignal()) null else true
            is NodeHandleResolution.Alive -> false
            is NodeHandleResolution.Stale -> true
        }
    }

    /**
     * T31 节点存在判断：复用 T30 [AccessibilityNodeSelector.exists] 与选择器解析。
     * 未匹配返回 `exists=false`（不写 lastError）；未连接/空选择器/非法字段/选项非法抛既有错误码。
     */
    private fun exists(selector: Map<*, *>?): Map<String, Any?>? {
        val startNanos = System.nanoTime()
        if (!ScriptAccessibilityService.isConnected) {
            return err("NOT_CONNECTED", "无障碍服务未连接，无法判断节点是否存在")
        }
        return try {
            val limits = nodeLimits(selector)
            when (val result = AccessibilityNodeSelector.exists(
                selector, limits, stopRequested = { stopSignal() },
            )) {
                is NodeExistsResult.Success -> linkedMapOf(
                    "ok" to true,
                    "exists" to result.exists,
                    "nodeCount" to result.stats.nodeCount,
                    "truncated" to result.stats.truncated,
                    "maxDepthReached" to result.stats.maxDepthReached,
                    "maxDepth" to result.stats.maxDepth,
                    "maxNodes" to result.stats.maxNodes,
                    "elapsedMs" to result.stats.elapsedMs,
                )
                is NodeExistsResult.Failure -> {
                    if (result.errorCode == AccessibilityErrorCode.INTERRUPTED) {
                        logBlockingStopped("exists", startNanos)
                        null
                    } else {
                        err(result.errorCode.name, result.message)
                    }
                }
            }
        } catch (e: IllegalArgumentException) {
            err("INVALID_ARGUMENT", e.message ?: "节点存在查询参数非法")
        } catch (t: Throwable) {
            err("NODE_READ_FAILED", t.message ?: "节点存在查询失败")
        }
    }

    /**
     * T31 等待节点存在：复用 T30 选择器与 T26 [WaitEngine] 轮询/停止检查（不另写轮询循环）。
     * `waitExist(selector, timeoutMs?, pollMs?)`（`timeoutMs` 也可传 `{timeoutMs, pollMs}` 选项对象）。
     * 命中返回带句柄的节点对象（附 `wait` 统计）与 `waitExist outcome=hit` 日志；超时/stop 返回 `null`；
     * 未连接/空选择器/非法字段/非法等待参数按既有错误信封抛出。
     */
    private fun waitExist(args: Array<Any?>): Map<String, Any?>? {
        if (!ScriptAccessibilityService.isConnected) {
            return err("NOT_CONNECTED", "无障碍服务未连接，无法等待节点存在")
        }
        val rawSelector = asMap(args.getOrNull(0))
        val selector = when (val parsed = NodeSelectorParser.parse(rawSelector)) {
            is NodeSelectorParseResult.Error -> return err(parsed.errorCode.name, parsed.message)
            is NodeSelectorParseResult.Ok -> parsed.selector
        }
        val limits = try {
            nodeLimits(rawSelector)
        } catch (e: IllegalArgumentException) {
            return err("INVALID_ARGUMENT", e.message ?: "节点读取参数非法")
        }
        val waitOptions = try {
            parseWaitExistOptions(args.getOrNull(1), args.getOrNull(2))
        } catch (e: WaitAbort) {
            return err(e.code, e.message ?: "等待参数非法")
        }
        val stats = WaitStats()
        val hit = executeWaitNode(selector, limits, waitOptions, stats) ?: return null
        return withWaitStats(hit, stats)
    }

    private fun parseWaitExistOptions(arg1: Any?, arg2: Any?): WaitOptions {
        val timeoutMs: Long
        val pollMs: Long
        if (arg1 is Map<*, *>) {
            timeoutMs = parseWaitLongOption(arg1, "timeoutMs") ?: WaitEngine.DEFAULT_TIMEOUT_MS
            pollMs = parseWaitLongOption(arg1, "pollMs") ?: WaitEngine.DEFAULT_POLL_MS
        } else {
            timeoutMs = if (arg1 == null) WaitEngine.DEFAULT_TIMEOUT_MS else parseWaitPositional(arg1, "timeoutMs")
            pollMs = if (arg2 == null) WaitEngine.DEFAULT_POLL_MS else parseWaitPositional(arg2, "pollMs")
        }
        try {
            WaitEngine.validateParameters(timeoutMs, pollMs)
        } catch (e: IllegalArgumentException) {
            throw WaitAbort("INVALID_ARGUMENT", e.message ?: "等待参数非法")
        }
        return WaitOptions(timeoutMs, pollMs)
    }

    private fun parseWaitPositional(raw: Any?, key: String): Long {
        val value = (raw as? Number)?.toDouble()
            ?: throw WaitAbort("INVALID_ARGUMENT", "$key 需要有限整数")
        if (!value.isFinite() || value != Math.rint(value) ||
            value < Long.MIN_VALUE.toDouble() || value > Long.MAX_VALUE.toDouble()
        ) {
            throw WaitAbort("INVALID_ARGUMENT", "$key 需要有限整数")
        }
        return value.toLong()
    }

    private fun executeWaitNode(
        selector: NodeSelector,
        limits: NodeReadLimits,
        options: WaitOptions,
        stats: WaitStats,
    ): Map<String, Any?>? {
        val result = try {
            WaitEngine.waitFor<Map<String, Any?>>(
                timeoutMs = options.timeoutMs,
                pollMs = options.pollMs,
                stopRequested = { stopSignal() },
                stats = stats,
                poll = {
                    when (val check = AccessibilityNodeSelector.exists(
                        selector, limits, stopRequested = { stopSignal() },
                    )) {
                        is NodeExistsResult.Failure ->
                            if (check.errorCode == AccessibilityErrorCode.INTERRUPTED || stopSignal()) {
                                WaitPoll.Miss
                            } else {
                                WaitPoll.Failed(check.errorCode.name, check.message)
                            }
                        is NodeExistsResult.Success -> {
                            if (!check.exists || stopSignal()) {
                                WaitPoll.Miss
                            } else {
                                when (val found = AccessibilityNodeSelector.find(
                                    selector, limits, 1, stopRequested = { stopSignal() },
                                )) {
                                    is NodeFindResult.Success -> {
                                        val handle = found.handles.firstOrNull()
                                        if (handle == null || stopSignal()) {
                                            WaitPoll.Miss
                                        } else {
                                            WaitPoll.Hit(nodeObject(handle.snapshot, handle.handleId, handle.locator.path))
                                        }
                                    }
                                    is NodeFindResult.Failure -> {
                                        if (found.errorCode == AccessibilityErrorCode.NODE_NOT_FOUND ||
                                            found.errorCode == AccessibilityErrorCode.INTERRUPTED ||
                                            stopSignal()
                                        ) {
                                            WaitPoll.Miss
                                        } else {
                                            WaitPoll.Failed(found.errorCode.name, found.message)
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
            )
        } catch (e: WaitAbort) {
            stats.lastError = "${e.code}: ${e.message ?: "等待参数非法"}"
            logWaitExist(stats, null)
            return err(e.code, e.message ?: "等待参数非法")
        } catch (e: IllegalArgumentException) {
            val message = e.message ?: "等待参数非法"
            stats.lastError = "INVALID_ARGUMENT: $message"
            logWaitExist(stats, null)
            return err("INVALID_ARGUMENT", message)
        }
        logWaitExist(stats, result)
        return result
    }

    private fun logWaitExist(stats: WaitStats, hit: Map<String, Any?>?) {
        val outcome = when {
            stats.hit -> "hit"
            stats.stopped -> "stopped"
            stats.timedOut -> "timeout"
            else -> "error"
        }
        val resultInfo = hit?.let {
            " handleId=${it["handleId"]} text=${it["text"]}"
        } ?: ""
        val elapsed = String.format(java.util.Locale.US, "%.1f", stats.elapsedMs)
        logInfo(
            "waitExist outcome=$outcome pollCount=${stats.pollCount} elapsedMs=$elapsed " +
                "timeoutMs=${stats.timeoutMs} pollMs=${stats.pollMs} " +
                "lastError=${stats.lastError ?: "none"}$resultInfo",
        )
    }

    /**
     * T42 可中断延时：参数校验后委托 `core-image` [WaitEngine.sleepInterruptible]（复用 T26/T54 的 50ms
     * stop 检查切片，不另写睡眠/轮询逻辑）。正常到点返回（`outcome=done`）；stop 打断提前返回
     * （`outcome=stopped`，宿主不抛异常，与等待类 API 一致）；非法参数（缺失/负数/非整数/字符串/null/
     * 超大值）经既有 `INVALID_ARGUMENT` 错误信封抛出。
     */
    private fun sleep(rawMs: Any?): Map<String, Any?> {
        val ms = try {
            val value = parseWaitPositional(rawMs, "ms")
            WaitEngine.validateSleepMs(value)
            value
        } catch (e: WaitAbort) {
            val message = e.message ?: "sleep 参数非法"
            logWarn("sleep outcome=invalid error=${e.code}: $message")
            return err(e.code, message)
        } catch (e: IllegalArgumentException) {
            val message = e.message ?: "sleep 参数非法"
            logWarn("sleep outcome=invalid error=INVALID_ARGUMENT: $message")
            return err("INVALID_ARGUMENT", message)
        }
        val startNanos = System.nanoTime()
        val completed = WaitEngine.sleepInterruptible(ms) { stopSignal() }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
        val outcome = if (completed) "done" else "stopped"
        val elapsed = String.format(java.util.Locale.US, "%.1f", elapsedMs)
        logInfo("sleep outcome=$outcome requestedMs=$ms elapsedMs=$elapsed")
        return linkedMapOf(
            "ok" to true,
            "requestedMs" to ms,
            "elapsedMs" to elapsedMs,
            "outcome" to outcome,
        )
    }

    /** T32：点击节点（委托 core-a11y `performAction(ACTION_CLICK)`，失败按 bounds 坐标点击回退）。 */
    private fun nodeClick(rawHandleId: Any?): Map<String, Any?>? {
        val handleId = asLongStrict(rawHandleId)
            ?: return err("INVALID_ARGUMENT", "节点句柄 handleId 需要整数")
        return nodeActionResult(
            "nodeClick",
            AccessibilityNodeSelector.click(handleId, stopRequested = { stopSignal() }),
        )
    }

    /** T32：向可编辑节点写文本（参数校验 + 委托 core-a11y `ACTION_SET_TEXT`）。 */
    private fun nodeSetText(rawHandleId: Any?, rawText: Any?): Map<String, Any?>? {
        val handleId = asLongStrict(rawHandleId)
            ?: return err("INVALID_ARGUMENT", "节点句柄 handleId 需要整数")
        if (rawText !is String) {
            return err("INVALID_ARGUMENT", "setText(text) 需要字符串参数")
        }
        return nodeActionResult(
            "nodeSetText",
            AccessibilityNodeSelector.setText(handleId, rawText, stopRequested = { stopSignal() }),
        )
    }

    private fun nodeActionResult(apiName: String, result: NodeActionResult): Map<String, Any?>? {
        return when (result) {
            is NodeActionResult.Success -> {
                val reason = result.fallbackReason ?: "none"
                val elapsed = String.format(java.util.Locale.US, "%.1f", result.elapsedMs)
                logInfo(
                    "node ${result.action} outcome=success handleId=${result.handleId} " +
                        "method=${result.method} fallback=${result.fallback} fallbackReason=$reason " +
                        "elapsedMs=$elapsed",
                )
                linkedMapOf<String, Any?>(
                    "ok" to true,
                    "handleId" to result.handleId,
                    "action" to result.action,
                    "method" to result.method,
                    "fallback" to result.fallback,
                    "fallbackReason" to (result.fallbackReason ?: JSONObject.NULL),
                    "elapsedMs" to result.elapsedMs,
                    "x" to (result.x ?: JSONObject.NULL),
                    "y" to (result.y ?: JSONObject.NULL),
                    "text" to (result.text ?: JSONObject.NULL),
                )
            }
            is NodeActionResult.Failure -> {
                val reason = result.fallbackReason ?: "none"
                val elapsed = String.format(java.util.Locale.US, "%.1f", result.elapsedMs)
                if (result.errorCode == AccessibilityErrorCode.INTERRUPTED) {
                    logInfo(
                        "node action outcome=stopped api=$apiName handleId=${result.handleId} " +
                            "fallback=${result.fallback} fallbackReason=$reason elapsedMs=$elapsed",
                    )
                    null
                } else {
                    logWarn(
                        "node action outcome=failure handleId=${result.handleId} " +
                            "code=${result.errorCode.name} fallback=${result.fallback} fallbackReason=$reason " +
                            "elapsedMs=$elapsed ${result.message}",
                    )
                    val detail = if (result.fallback || result.fallbackReason != null) {
                        "${result.message}（fallback=${result.fallback}, fallbackReason=$reason）"
                    } else {
                        result.message
                    }
                    err(result.errorCode.name, detail)
                }
            }
        }
    }

    private fun nodeObject(
        node: AccessibilityNodeSnapshot,
        handleId: Long,
        path: List<Int>,
    ): Map<String, Any?> {
        val b = node.boundsInScreen
        return linkedMapOf(
            "handleId" to handleId,
            "path" to path,
            "text" to (node.text ?: ""),
            "viewId" to (node.viewId ?: ""),
            "desc" to (node.description ?: ""),
            "className" to (node.className ?: ""),
            "packageName" to (node.packageName ?: ""),
            "bounds" to linkedMapOf<String, Any?>(
                "x" to (b?.left ?: 0),
                "y" to (b?.top ?: 0),
                "width" to (b?.width() ?: 0),
                "height" to (b?.height() ?: 0),
            ),
            "clickable" to node.clickable,
            "enabled" to node.enabled,
            "editable" to node.editable,
            "visibleToUser" to node.visibleToUser,
        )
    }

    // ------------------------------------------------------------------
    // 截图帧获取（阻塞脚本线程，回调固定在主线程）
    // ------------------------------------------------------------------

    private fun captureBlocking(): Map<String, Any?>? {
        if (stopSignal()) return null
        if (!ScreenshotCapability.isSupported()) {
            return err("SCREENSHOT_CONFIG_INVALID", ScreenshotCapability.unsupportedMessage())
        }
        if (!ScriptAccessibilityService.isConnected) {
            return err("NOT_CONNECTED", "无障碍服务未连接，无法截图")
        }
        val latch = CountDownLatch(1)
        val ref = AtomicReference<Map<String, Any?>>()
        var request: ScreenshotCacheRequest? = null
        request = ScreenshotCache.get(forceRefresh = true, timeoutMs = FRAME_TIMEOUT_MS) { result ->
            ref.set(
                when (result) {
                    is ScreenshotCacheResult.Frame -> {
                        val acquired = runCatching {
                            pixelCache.acquire(result.frame.generation, result.frame.bitmap)
                        }.getOrNull()
                        if (acquired == null) {
                            err("FRAME_ACQUIRE_FAILED", "截图帧复制为像素缓冲失败")
                        } else {
                            buffer = acquired
                            sizeOf(acquired)
                        }
                    }
                    is ScreenshotCacheResult.Failure ->
                        err(result.error.code.name, result.error.message ?: "截图失败")
                },
            )
            latch.countDown()
        }
        val delivered = WaitEngine.awaitInterruptible(
            timeoutMs = FRAME_TIMEOUT_MS + FRAME_WAIT_GRACE_MS,
            stopRequested = { stopSignal() },
            onCancelled = { runCatching { request?.cancel() } },
            awaitSlice = { sliceMs -> latch.await(sliceMs, TimeUnit.MILLISECONDS) },
        )
        if (!delivered) {
            if (stopSignal()) return null
            return err("SCREENSHOT_TIMEOUT", "截图等待超时（${FRAME_TIMEOUT_MS}ms）")
        }
        if (stopSignal()) return null
        return ref.get() ?: err("SCREENSHOT_TIMEOUT", "截图未回调")
    }

    // ------------------------------------------------------------------
    // 参数、编码与转换小工具
    // ------------------------------------------------------------------

    private fun err(code: String, message: String): Map<String, Any?> =
        linkedMapOf(ERR_KEY to "$code: $message")

    /** 结构化结果统一编码成 JSON 字符串（quickjs-kt 对 Kotlin Map 的键值不会带出，故走 JSON 通路）。 */
    private fun encode(value: Map<String, Any?>?): String? = value?.let { toJson(it).toString() }

    private fun sizeOf(pixelBuffer: PixelBuffer): Map<String, Any?> =
        linkedMapOf("width" to pixelBuffer.width, "height" to pixelBuffer.height)

    private fun asMap(value: Any?): Map<*, *>? = value as? Map<*, *>

    private fun asDouble(value: Any?): Double? = when (value) {
        is Number -> value.toDouble()
        is String -> value.toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }

    private fun asLong(value: Any?): Long? = asDouble(value)?.toLong()

    private fun rectOf(region: Map<*, *>?): Rect? {
        if (region == null) return null
        val x = asDouble(region["x"]) ?: return null
        val y = asDouble(region["y"]) ?: return null
        val w = asDouble(region["width"]) ?: return null
        val h = asDouble(region["height"]) ?: return null
        if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite()) return null
        val left = x.toInt()
        val top = y.toInt()
        val width = w.toInt()
        val height = h.toInt()
        if (width <= 0 || height <= 0) return null
        return Rect(left, top, left + width, top + height)
    }

    private fun parseColor(value: Any?): Int? = when (value) {
        is Number -> value.toInt()
        is String -> {
            val t = value.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
            if (t.length == 6 && t.matches(Regex("[0-9a-fA-F]{6}"))) t.toInt(16) else null
        }
        else -> null
    }

    /** 把嵌套 Map/List 转成 JSONObject/JSONArray。 */
    private fun toJson(value: Any?): Any? = when (value) {
        is Map<*, *> -> JSONObject().also { out ->
            value.forEach { (k, v) -> out.put(k.toString(), toJson(v)) }
        }
        is List<*> -> JSONArray().also { out -> value.forEach { out.put(toJson(it)) } }
        else -> value
    }
}

/** T26 等待选项（已校验）。 */
private data class WaitOptions(val timeoutMs: Long, val pollMs: Long)

/** T26 等待过程中需要立即中止并映射既有错误码的错误（如匹配器参数/缓冲异常）。 */
private class WaitAbort(val code: String, override val message: String) : RuntimeException(message)

/** T24/T26 多点找色查询参数。 */
private data class MultiColorQuery(
    val firstColor: Int,
    val offsets: List<ColorOffset>,
    val rect: Rect,
    val threshold: Double,
    val algorithm: ColorMatchAlgorithm,
)

private sealed class MultiColorParse {
    class Ok(val query: MultiColorQuery) : MultiColorParse()
    class Error(val code: String, val message: String) : MultiColorParse()
}

/** 模板解析失败的内部载体（错误码 + 消息）。 */
private class TemplateLoadError(val code: String, val message: String)

/** T24 偏移点数组解析结果。 */
private sealed class OffsetParseResult {
    class Ok(val offsets: List<ColorOffset>) : OffsetParseResult()
    class Error(val message: String) : OffsetParseResult()
}
