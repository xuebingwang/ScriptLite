继续深入两个最高风险模块：**QuickJS API 桥** 和 **图色引擎**，并附一份可直接执行的 **MVP 测试用例清单**。

---

# 一、QuickJS API 桥详细设计

## 1.1 线程模型与生命周期

```
UI 线程
  └─ 点击运行 → ScriptHost.start()
        └─ 创建脚本线程（专用 Thread）
              └─ QuickJS evaluate(script.js)
                    ├─ JS 调用宿主 API → 同步进入 Java 桥
                    ├─ 图色/等待 API 内部循环检查 stopRequested
                    └─ 返回/异常 → 日志 → onFinish
  └─ 点击停止 → ScriptHost.requestStop()
        ├─ stopRequested = true
        └─ quickJs.interrupt()
```

**约束：**
- QuickJS 只在脚本线程执行，不跨线程调用；
- 所有 API 入口先检查 `stopRequested`，已停止直接抛 `ScriptStoppedException`；
- 日志回调切回主线程更新 UI；
- 同一时间只允许一个脚本运行。

## 1.2 参数与返回约定

| 类型 | JS 传入 | Java 解析 |
|---|---|---|
| 颜色 | `"#FF5722"` 或 `0xFF5722` | 统一转 `Int` RGB |
| 区域 | `[left, top, right, bottom]` | `Rect`，必须合法且非空 |
| 模板 | `"btn_start.png"` | 仅文件名，禁止路径穿越 |
| 超时 | 毫秒数 | `Long`，默认 5000 |
| 阈值 | 数字 | 找色 `Int` 默认 10；模板 `Float` 默认 0.9 |

**返回：**
- 图色命中：`{x, y, score, width, height}`，未命中 `null`；
- 节点对象：JS 对象，带 `.click()`、`.setText()`、`.waitExist()`、`.exists()`；
- 操作成功：`true/false`；
- 错误：抛 JS 异常，日志记录错误码与消息。

## 1.3 API 契约表

| JS API | 参数 | 返回 | 中断检查 | 错误码 |
|---|---|---|---|---|
| `findColor(color, region, threshold=10)` | 颜色、区域、阈值 | `{x,y}` / `null` | 入口 + 扫描中 | `E_REGION`, `E_COLOR` |
| `findMultiColor(first, offsets, region, threshold=10)` | 基准色、偏移点≤8、区域 | `{x,y}` / `null` | 入口 + 扫描中 | `E_OFFSETS`, `E_REGION` |
| `findImage(template, region, threshold=0.9)` | 模板名、区域、相似度 | `{x,y,score,w,h}` / `null` | 入口 + 扫描中 | `E_TEMPLATE`, `E_REGION` |
| `waitColor(color, region, threshold, timeout)` | 同上 + 超时 | 命中对象 / `null` | 每轮轮询 | `E_TIMEOUT` 不抛，返回 null |
| `waitMultiColor(...)` | 同上 | 命中对象 / `null` | 每轮轮询 | 同上 |
| `waitImage(template, region, threshold, timeout)` | 同上 | 命中对象 / `null` | 每轮轮询 | 同上 |
| `text(s)` / `id(s)` / `desc(s)` / `className(s)` | 字符串 | 节点对象 | 查找时 | `E_SELECTOR` |
| `node.waitExist(ms=5000)` | 毫秒 | 节点 / `null` | 每轮轮询 | — |
| `node.exists()` | 无 | `boolean` | 入口 | — |
| `node.click()` | 无 | `boolean` | 入口 | `E_NODE_STALE` |
| `node.setText(s)` | 字符串 | `boolean` | 入口 | `E_NODE_STALE` |
| `click(x,y)` | 坐标 | `boolean` | 入口 | `E_GESTURE` |
| `swipe(x1,y1,x2,y2,duration)` | 坐标+时长 | `boolean` | 入口 | `E_GESTURE` |
| `sleep(ms)` | 毫秒 | `void` | 每 50ms | — |
| `log(msg)` | 任意转字符串 | `void` | 不检查 | — |
| `stop()` | 无 | `void` | 立即 | — |

## 1.4 节点句柄管理

不能把 `AccessibilityNodeInfo` 直接暴露给 JS，使用句柄表：

```kotlin
object NodeHandleStore {
    private val map = ConcurrentHashMap<Long, AccessibilityNodeInfo>()
    private val seq = AtomicLong(0)

    fun put(node: AccessibilityNodeInfo): Long {
        val id = seq.incrementAndGet()
        map[id] = node
        return id
    }

    fun get(id: Long): AccessibilityNodeInfo? = map[id]?.takeIf { it.refresh() }
    fun remove(id: Long) { map.remove(id) }
    fun clear() { map.clear() }
}
```

JS 节点对象内部持有 `handleId`，每次操作前 `refresh()`，失效返回 `E_NODE_STALE`，不崩溃。脚本结束时 `clear()`。

## 1.5 API 注册伪代码

```kotlin
fun registerApi(quickJs: QuickJs, host: ScriptHost) {
    val g = quickJs.globalObject()

    g.setProperty("findColor", jsFunction { args ->
        host.checkStop()
        val color = parseColor(args.getOrNull(0))
        val region = parseRegion(args.getOrNull(1)) // 必填
        val threshold = (args.getOrNull(2) as? Number)?.toInt() ?: 10
        val bmp = host.captureSync(forceRefresh = false)
        ColorMatcher.findColor(PixelBuffer(bmp), color, region, threshold)
            ?.toJsObject(quickJs) ?: JsNull
    })

    g.setProperty("findImage", jsFunction { args ->
        host.checkStop()
        val name = parseTemplateName(args.getOrNull(0))
        val region = parseRegion(args.getOrNull(1))
        val threshold = (args.getOrNull(2) as? Number)?.toFloat() ?: 0.9f
        val tpl = host.loadTemplate(name) ?: throw ScriptException("E_TEMPLATE")
        val bmp = host.captureSync(forceRefresh = false)
        TemplateMatcher.findImage(PixelBuffer(bmp), tpl, region, threshold)
            ?.toJsObject(quickJs) ?: JsNull
    })

    g.setProperty("sleep", jsFunction { args ->
        val ms = (args.getOrNull(0) as? Number)?.toLong() ?: 0L
        host.sleepInterruptible(ms)
        JsUndefined
    })

    g.setProperty("stop", jsFunction {
        host.requestStop()
        JsUndefined
    })
}
```

**实现注意：**
- `captureSync` 内部用 `CountDownLatch` 等待截图回调，超时 2s；等待期间每 50ms 检查停止信号；
- `loadTemplate` 只允许 `templates/` 下文件名，拒绝 `..`、`/`、绝对路径；
- `toJsObject` 返回普通对象，不暴露 Java 类；
- 所有异常转为 JS 异常，由脚本层 `try/catch` 捕获，未捕获则写日志。

## 1.6 错误码与日志格式

```
E_REGION       region 非法/为空/越界
E_COLOR        颜色格式非法
E_OFFSETS      多点偏移超过 8
E_TEMPLATE     模板不存在/无法解码
E_NODE_STALE   节点已失效
E_GESTURE      手势派发失败
E_STOPPED      脚本被停止
```

日志格式：`[时间][级别] message`；图色命中/失败输出 `api, region, threshold, score, costMs`，便于调优。

---

# 二、图色引擎详细设计

## 2.1 组件与数据流

```
ScreenshotCache → PixelBuffer → ColorMatcher / MultiColorMatcher / TemplateMatcher
                                   ↓
                              MatchPoint / ImageMatch
                                   ↓
                              JS 返回对象
```

## 2.2 核心数据结构

```kotlin
data class MatchPoint(val x: Int, val y: Int)
data class ImageMatch(val x: Int, val y: Int, val score: Float, val w: Int, val h: Int)
data class ColorOffset(val dx: Int, val dy: Int, val color: Int)

class PixelBuffer(val bitmap: Bitmap) {
    val width = bitmap.width
    val height = bitmap.height
    private val pixels = IntArray(width * height)
    init { bitmap.getPixels(pixels, 0, width, 0, 0, width, height) }
    fun rgbAt(x: Int, y: Int): Int = pixels[y * width + x] and 0xFFFFFF
}
```

## 2.3 参数校验

```kotlin
fun parseRegion(v: Any?): Rect {
    val arr = v as? List<*> ?: throw ScriptException("E_REGION")
    require(arr.size == 4) { "E_REGION" }
    val l = (arr[0] as Number).toInt(); val t = (arr[1] as Number).toInt()
    val r = (arr[2] as Number).toInt(); val b = (arr[3] as Number).toInt()
    require(l < r && t < b) { "E_REGION" }
    return Rect(l, t, r, b)
}
```

`region` 必须裁剪到图像边界；未传直接抛错，不提供全屏默认。

## 2.4 `findColor` 伪代码

```kotlin
fun findColor(buf: PixelBuffer, color: Int, region: Rect, th: Int): MatchPoint? {
    val r = clamp(region, buf.width, buf.height)
    val tr = (color shr 16) and 0xFF
    val tg = (color shr 8) and 0xFF
    val tb = color and 0xFF
    for (y in r.top until r.bottom) {
        for (x in r.left until r.right) {
            checkStop()
            val p = buf.rgbAt(x, y)
            if (abs(((p shr 16) and 0xFF) - tr) <= th &&
                abs(((p shr 8) and 0xFF) - tg) <= th &&
                abs((p and 0xFF) - tb) <= th) return MatchPoint(x, y)
        }
    }
    return null
}
```

## 2.5 `findMultiColor` 伪代码

```kotlin
fun findMultiColor(buf: PixelBuffer, first: Int,
                   offsets: List<ColorOffset>, region: Rect, th: Int): MatchPoint? {
    require(offsets.size <= 8) { "E_OFFSETS" }
    val r = clamp(region, buf.width, buf.height)
    for (y in r.top until r.bottom) {
        for (x in r.left until r.right) {
            if (match(buf.rgbAt(x, y), first, th)) {
                var ok = true
                for (o in offsets) {
                    val nx = x + o.dx; val ny = y + o.dy
                    if (nx !in 0 until buf.width || ny !in 0 until buf.height ||
                        !match(buf.rgbAt(nx, ny), o.color, th)) { ok = false; break }
                }
                if (ok) return MatchPoint(x, y)
            }
        }
    }
    return null
}
```

**优化**：先找基准色候选点，再校验偏移点；偏移点越界直接失败；每 256 个像素检查停止信号。

## 2.6 `findImage` 伪代码

```kotlin
fun findImage(buf: PixelBuffer, tpl: Bitmap, region: Rect, threshold: Float): ImageMatch? {
    val r = clamp(region, buf.width, buf.height)
    require(tpl.width <= r.width && tpl.height <= r.height) { "E_REGION" }
    val t = PixelBuffer(tpl)
    var best: ImageMatch? = null
    for (y in r.top..r.bottom - t.height) {
        for (x in r.left..r.right - t.width) {
            checkStop()
            val score = similarity(buf, x, y, t) // 归一化互相关或 SAD
            if (score >= threshold) return ImageMatch(x, y, score, t.width, t.height)
            if (best == null || score > best!!.score) best = ImageMatch(x, y, score, t.width, t.height)
        }
    }
    return null
}
```

**MVP 简化**：使用采样点或 SAD 归一化，先保证可用；模板尺寸限制 ≤ 200×200，region 面积限制 ≤ 屏宽×屏高；P1 再引入金字塔/OpenCV。每次查找记录 `score` 和耗时。

## 2.7 截图同步化

```kotlin
fun captureSync(forceRefresh: Boolean, timeoutMs: Long = 2000): Bitmap {
    val latch = CountDownLatch(1)
    var result: Bitmap? = null
    ScreenshotCache.get(forceRefresh) { bmp ->
        result = bmp; latch.countDown()
    }
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (SystemClock.elapsedRealtime() < deadline) {
        if (latch.await(50, TimeUnit.MILLISECONDS)) break
        checkStop()
    }
    return result ?: throw ScriptException("E_SCREENSHOT")
}
```

**关键**：截图回调是异步的，JS API 是同步的，必须用 latch 桥接；等待期间可被停止中断。

---

# 三、MVP 测试用例清单

## 3.1 图色引擎单元测试

| 用例 | 输入 | 预期 |
|---|---|---|
| TC-IMG-01 | 纯色图，`findColor` 命中 | 返回正确坐标 |
| TC-IMG-02 | 纯色图，阈值内颜色 | 命中 |
| TC-IMG-03 | 阈值外颜色 | 返回 null |
| TC-IMG-04 | region 越界 | 裁剪到边界后查找 |
| TC-IMG-05 | region 非法/缺省 | 抛 `E_REGION` |
| TC-IMG-06 | 多点找色 2 个偏移点命中 | 返回基准坐标 |
| TC-IMG-07 | 偏移点超 8 | 抛 `E_OFFSETS` |
| TC-IMG-08 | 偏移点越界 | 不命中，不崩溃 |
| TC-IMG-09 | 模板与截图同图 | 返回 score≥0.9 |
| TC-IMG-10 | 模板不存在 | 抛 `E_TEMPLATE` |
| TC-IMG-11 | 模板大于 region | 抛 `E_REGION` |
| TC-IMG-12 | 查找中停止 | 快速返回/抛 `E_STOPPED` |

## 3.2 API 桥与脚本测试

| 用例 | 脚本 | 预期 |
|---|---|---|
| TC-API-01 | `findColor` 命中后 `click` | 点击坐标正确 |
| TC-API-02 | `waitImage` 超时 | 返回 null，日志记录 |
| TC-API-03 | `while(true){}` 后 `stop()` | 脚本被中断 |
| TC-API-04 | `sleep(10000)` 后停止 | 50ms 内退出 |
| TC-API-05 | 访问 `java`/`File` | 不可用 |
| TC-API-06 | 模板名 `../x.png` | 抛 `E_TEMPLATE` |
| TC-API-07 | 脚本语法错误 | 日志可读，宿主不崩溃 |
| TC-API-08 | 节点失效后 `click` | 返回 false/`E_NODE_STALE` |

## 3.3 集成与验收

| 用例 | 场景 | 预期 |
|---|---|---|
| TC-E2E-01 | 2D 游戏裁剪模板 → 找图点击 | 成功 |
| TC-E2E-02 | 外部导入同分辨率 PNG → 找图 | 成功 |
| TC-E2E-03 | 多点找色命中并点击 | 成功 |
| TC-E2E-04 | 普通 App `text("登录").click()` | 成功 |
| TC-E2E-05 | 无障碍未开启运行 | 明确提示，不崩溃 |
| TC-E2E-06 | 无网络权限运行全流程 | 成功 |
| TC-E2E-07 | 悬浮窗停止 | 状态变已停止，脚本退出 |
| TC-E2E-08 | 模板分辨率不一致 | 有提示，不保证命中 |

## 3.4 性能与稳定性

| 用例 | 指标 |
|---|---|
| TC-PERF-01 | `findColor` 区域 500×500 耗时 < 100ms |
| TC-PERF-02 | `findImage` 模板 100×100、region 1080×1920 耗时可控，无 ANR |
| TC-PERF-03 | 连续 `findImage` 不触发截图限频错误 |
| TC-PERF-04 | 长时间等待脚本可随时停止 |
| TC-PERF-05 | 日志上限 2000 行，内存不持续增长 |

---

以上为 **QuickJS API 桥 + 图色引擎详细设计 + 测试用例清单**。