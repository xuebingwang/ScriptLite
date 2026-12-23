# T52 接口设计：`findImage` 返回标准 JS 对象（设计稿，待确认）

> 状态：**设计先行，未改实现**。本文档只给出接口设计与兼容策略；
> `core-script` 的 JS 边界、`core-image` 的返回类型均保持现状，等确认后再落地。
> 关联任务：T52（API 桥：选择器/图色/操作/日志/stop）、T51（脚本生命周期）。

## 1. 背景与现状

`core-script` 目前对外只暴露一个通用绑定入口：

```kotlin
// core-script/.../QuickJsScriptEngine.kt
fun defineFunction(name: String, binding: (Array<Any?>) -> Any?)
```

`spikes/e2e-demo` 的 `findImage` 宿主绑定当前**以 JSON 字符串跨 JS 边界**：

```kotlin
engine.defineFunction("findImage") { args ->
    val found = TemplateMatcher.findImage(prepared, bitmap, region, config)
    if (found == null) null
    else JSONObject()
        .put("x", found.x).put("y", found.y).put("score", found.score.toDouble())
        .put("width", found.width).put("height", found.height)
        .toString()          // ← 返回字符串
}
```

脚本侧必须 `JSON.parse`：

```js
var raw = findImage(0.9, l, t, r, b);
var r = JSON.parse(raw);        // ← 额外一步、额外一次分配
log("match", r.x, r.y, r.score);
```

这是阶段 B 记录的 **T52 已知限制**，原因是当时没有确认 quickjs-kt 对 Kotlin 集合/对象的转换行为。

## 2. quickjs-kt 1.1.4 能力确认（决定设计可行性的依据）

反编译 `quickjs-kt 1.1.4`（`com.dokar.quickjs`）确认：

| 能力 | 结论 |
|---|---|
| `com.dokar.quickjs.binding.JsObject` | 实现 `Map<String, Any?>`，即“JS 对象”的 Kotlin 表示 |
| `Map<String, Any?>.toJsObject()` | `JsObjectKt.toJsObject(...)` 扩展，可把普通 Map 转成 `JsObject` |
| `QuickJs.function` 返回值 | 经 `TypeConverters` + `BuiltinTypesKt.canConvertReturnInternally(...)` 内部转换 |
| 内建可转换类型 | `BuiltinTypesKt` 暴露 `JS_OBJECT_TYPE` / `MAP_TYPE` / `LIST_TYPE` / 各基本类型与 `STRING_TYPE`，即 `JsObject`、`Map`、`List`、基本类型都能直接作为返回值 |

**结论**：宿主绑定直接返回 `JsObject`（或 `Map<String, Any?>`）即可得到真正的 JS 对象，
**不需要 JSON 字符串中转**，也不需要改 `QuickJsScriptEngine` 的签名。

## 3. JS 侧字段（返回对象 schema）

`findImage` 命中返回对象，未命中返回 `null`：

```js
const m = findImage("btn_start", { x: 60, y: 503, width: 168, height: 138 }, { threshold: 0.9 });
if (m === null) { /* 未命中 */ }
log(m.x, m.y, m.score);
```

命中对象字段（与 `core-image` 的 `ImageMatch` + `ImageSearchStats` 对齐，不发明新语义）：

| 字段 | 类型 | 含义 | 来源 |
|---|---|---|---|
| `x` | number | 命中点左上角 **源图绝对坐标** X | `ImageMatch.x` |
| `y` | number | 命中点左上角 **源图绝对坐标** Y | `ImageMatch.y` |
| `width` | number | 模板宽度（px） | `ImageMatch.width` |
| `height` | number | 模板高度（px） | `ImageMatch.height` |
| `score` | number | 相似度分数（0..1） | `ImageMatch.score` |
| `region` | object | 实际搜索区域 `{x, y, width, height}`（已按图像边界裁剪） | `ImageSearchStats.searchedRegion` |
| `algorithm` | string | `"NCC"`（默认，保持 NCC@0.90） | `ImageSearchStats.algorithm` |
| `threshold` | number | 本次使用的阈值（默认 0.90） | `ImageSearchStats.threshold` |
| `elapsedMs` | number | 本次匹配耗时（ms） | `ImageSearchStats.elapsedMs` |
| `searchedPixels` | number | 实际扫描像素数 | `ImageSearchStats.searchedPixels` |

约定：

- 坐标语义与错误码**不变**（源图绝对坐标、默认 NCC@0.90）；
- 未命中 / 模板大于 region / 平坦模板 → 返回 `null`（与 Kotlin 侧 `ImageMatch?` 一致）；
- 参数非法（region 空/完全越界、非法 threshold、未注册模板）→ 仍然**同步抛错**，脚本侧表现为 JS 异常，
  由现有 `ScriptEvaluationException` 分类捕获；不把参数错误混进返回对象；
- 字段只增不改：后续如需 `bestScore`/`coarseCandidates` 等，作为新增字段追加。

## 4. 宿主绑定签名（Kotlin）

### 4.1 模板入参形态（推荐）

模板以**本地模板名**传入（对应 `templates/` 目录文件名，不含扩展名或含扩展名由宿主归一化），
区域与选项用 JS 对象，宿主从 `Array<Any?>` 解析：

```kotlin
// 推荐签名（对象入参）
// findImage(templateName: String, region: {x,y,width,height}, options?: {threshold?: number}) -> object | null
engine.defineFunction("findImage") { args ->
    val templateName = args.getOrNull(0) as? String
        ?: throw IllegalArgumentException("findImage 缺少 templateName")
    val regionObj = args.getOrNull(1) as? JsObject
        ?: throw IllegalArgumentException("findImage 缺少 region")
    val left   = (regionObj["x"] as? Number)?.toInt()
    val top    = (regionObj["y"] as? Number)?.toInt()
    val width  = (regionObj["width"] as? Number)?.toInt()
    val height = (regionObj["height"] as? Number)?.toInt()
    val options = args.getOrNull(2) as? JsObject
    val threshold = (options?.get("threshold") as? Number)?.toFloat()
        ?: ImageMatcher.DEFAULT_THRESHOLD

    val prepared = templateRegistry.prepare(templateName)   // M3 接 T65 模板管理
    val source = pixelBuffer                                // M3 由截图帧提供
    val stats = ImageSearchStats()
    val match = ImageMatcher.findImage(prepared, source, Rect(left, top, left + width, top + height),
        TemplateMatchConfig(threshold = threshold), stats)
        ?: return@defineFunction null

    mapOf(
        "x" to match.x, "y" to match.y,
        "width" to match.width, "height" to match.height,
        "score" to match.score.toDouble(),
        "region" to mapOf("x" to stats.searchedRegion.left, "y" to stats.searchedRegion.top,
                          "width" to stats.searchedRegion.width(), "height" to stats.searchedRegion.height()),
        "algorithm" to stats.algorithm.name,
        "threshold" to stats.threshold.toDouble(),
        "elapsedMs" to stats.elapsedMs,
        "searchedPixels" to stats.searchedPixels,
    ).toJsObject()      // ← 返回标准 JS 对象
}
```

### 4.2 备选签名（数组入参，最贴近现状）

若希望与现有 gate 完全一致、避免 JS 对象参数解析：

```js
// findImage(templateName, left, top, right, bottom, threshold?) -> object | null
var m = findImage("btn_start", 60, 503, 228, 641, 0.9);
```

宿主签名不变（`Array<Any?> -> Any?`），只是参数按位置读取。

### 4.3 不改的部分

- `QuickJsScriptEngine.defineFunction(name, binding: (Array<Any?>) -> Any?)` **签名不变**；
- `core-image` 的 `ImageMatch` / `ImageSearchStats` 字段、坐标语义、默认 NCC@0.90 **不变**；
- 错误码（`NOT_CONNECTED` 等）与异常分类 **不变**。

## 5. 兼容策略（分三阶段，避免一次性破坏）

| 阶段 | `findImage` 行为 | 脚本写法 | 说明 |
|---|---|---|---|
| 现状（已交付） | 返回 **JSON 字符串** | `JSON.parse(findImage(...))` | gate 与阶段 B 已按此验收；**保持不动** |
| 阶段二（本次设计目标） | 返回 **标准 JS 对象** | `findImage(...).x` | 同时保留 `findImageJson(...)` 返回 JSON 字符串的别名，供旧脚本过渡 |
| 阶段三（T52 收口） | 仅返回对象 | `findImage(...).x` | 移除 `findImageJson`，`docs/下一里程碑任务清单.md` 的“T52 已知限制”条目同步删除 |

迁移要点：

1. 旧脚本把 `JSON.parse(findImage(...))` 改为直接 `findImage(...)`；
2. 需要字符串时用 `JSON.stringify(findImage(...))`（标准 JS 对象可直接序列化）；
3. 未命中的 `null` 语义不变，脚本无需改判空逻辑；
4. 若脚本依赖 `findImageJson`，在阶段二仍然可用，阶段三前给出一个版本的告警日志。

## 6. 待确认问题（需要你拍板后再动实现）

1. **region 入参形态**：对象 `{x,y,width,height}`（推荐，语义清晰）还是四个数字参数（贴近现状）？
2. **模板入参**：本地模板名（推荐，配合 T65 模板管理）还是文件绝对路径？是否需要同时支持已注册模板 id？
3. **返回字段范围**：只返回坐标 + 分数（最小），还是包含 `region/algorithm/threshold/elapsedMs/searchedPixels`（推荐，可观测）？
4. **兼容别名**：是否保留 `findImageJson`？保留多久（建议一个版本）？
5. **落地位置**：绑定实现放在 `:app` 侧（当前 StageB/e2e 的做法）还是沉到 `core-script` 提供通用 `defineImageBindings(...)`？

> 确认后我会按本文档修改 `core-script` 边界与 `:app` 绑定实现，并补真机验收；
> 在你确认前，`core-script` 与 JS 边界保持现状不变。
