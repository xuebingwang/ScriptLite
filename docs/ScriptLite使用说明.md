# ScriptLite 使用说明（MVP 0.4.0）

> 适用版本：**0.4.0**（`versionCode = 2`，Android 10 / API 29+，截图能力需 Android 11 / API 30+）。
> 本文覆盖：已支持能力、使用流程、限制与边界、脚本 API 速查、模板制作说明、构建与验收复跑方式。

## 1. 支持的能力

- **本地脚本**：脚本页支持新建、编辑（本地 WebView 编辑器 + JS 语法高亮）、保存、重命名、删除；脚本内容保存在应用私有 `scripts/` 目录，路径穿越与非法文件名会被拒绝。
- **脚本执行**：详情页“执行脚本 / 停止脚本”、运行状态与实时日志面板、清空日志；编辑器“保存并运行”复用同一执行与日志链路。
- **QuickJS 沙箱**：`quickjs-kt 1.1.4`，脚本可调用 25 项公开 API（见第 5 节）；不暴露 Java/文件/网络能力，非白名单全局与内部桥访问统一报 `SANDBOX_BLOCKED`。
- **图色引擎**：
  - `findColor` / `waitColor`：单色区域查找，支持每通道容差、欧氏距离、相似度百分比三种阈值算法；
  - `findMultiColor` / `waitMultiColor`：基准色 + 最多 8 个偏移点；
  - `findImage` / `waitImage`：模板匹配，默认 NCC@0.90，返回标准 JS 对象，命中对象可直接 `.click()`；
  - `capture` 获取当前截图帧；同一帧像素缓冲只拷贝一次，连续查找不重复触发系统截图限频。
- **无障碍节点**：`text` / `id` / `desc` / `className` 选择器及链式组合，`findNodes`、`exists`、`waitExist`；节点支持 `.refresh()` / `.isStale()` / `.exists()` / `.waitExist(ms,pollMs)` / `.click()` / `.setText(text)`；`findNodes` 支持 `maxResults`（默认 50，上限 500）、`maxDepth`（默认 32）、`maxNodes`（默认 1000）限制。
- **全局操作**：`click(x,y)`、`swipe(x1,y1,x2,y2,durationMs?)`、`longPress(x,y,durationMs?)`、`sleep(ms)`、`stop()`。
- **悬浮控制条**：授权悬浮窗后，运行中显示悬浮状态条，可拖动、查看“运行中 / 已完成 / 已停止”、点击“停止 / 关闭”；权限被撤销时安全移除并提示，详情页仍可停止脚本。
- **模板管理**：模板页支持外部 PNG 导入（系统文件选择器 SAF）、应用内单矩形拖动裁剪并保存 PNG、删除；模板详情页展示图片尺寸、当前设备屏幕尺寸与“分辨率提示”。
- **内置样例**：首次进入主界面会自动写入 4 个示例脚本（日志/屏幕信息、区域找色、模板匹配、节点选择器）与 3 个示例模板图片；不覆盖已有同名文件，删除后不会自动恢复（清空应用数据可重新生成）。
- **无网络运行**：Manifest 仅声明 `SYSTEM_ALERT_WINDOW`，无 `INTERNET` 权限；脚本无法访问网络，离线可完成核心流程。

## 2. 首次使用与基本流程

1. 安装 `:app` debug APK，首次启动阅读并“同意并进入”隐私说明（未同意前不进入主界面）。
2. 首页开启无障碍服务：点击引导进入系统无障碍设置页，开启 **ScriptLite** 服务。开启后才能截图、找图/找色、读取节点与执行手势。
3. （可选）授权悬浮窗权限：首页/详情页可跳转系统悬浮窗权限设置；未授权时脚本仍可运行，只是不显示悬浮控制条。
4. 脚本页可直接运行或编辑内置示例脚本，也可新建脚本；保存后进入详情页点击“执行脚本”；运行中可“停止脚本”、清空日志或使用悬浮控制条停止。
5. 模板页可直接查看内置示例模板，也可点击“导入模板”从系统文件选择器选择 PNG；点击模板进入详情页查看预览并可“裁剪模板”，拖动选择单个矩形后保存，裁剪产物自动出现在模板列表。
6. 脚本中用模板文件名（**必须含扩展名**，例如 `game_crop.png`）调用 `findImage` / `waitImage`；示例模板 `sample_blue_button.png` 仅用于演示，实际找图请使用从当前屏幕裁剪的同分辨率模板。

## 3. 限制与边界（MVP 必须知晓）

- **截图能力需 Android 11+（API 30+）**：应用 `minSdk = 29` 以兼容 Android 10，但系统截图接口以 API 30 为统一能力边界；API < 30 时首页/详情页/关于页/自检入口显示“需 Android 11+（当前系统 API N）”并拦截截图相关链路，不崩溃、不静默失败。当前验收设备为 Android 17 / API 37，API < 30 由 JVM 边界单测、源码核对与历史 API 29 截图证据共同验证。
- **模板必须与当前设备分辨率一致**：MVP 不做自动缩放/多分辨率匹配。应用内裁剪天然同分辨率；外部导入 PNG 必须与当前设备（本机验收设备 1264×2800）同分辨率截图一致。模板详情页会显示“分辨率提示”与模板/屏幕尺寸；模板大于当前屏幕时提示“模板尺寸超过当前设备屏幕，无法匹配”；跨分辨率模板不保证命中，请在本机重新截图/裁剪或导入同分辨率 PNG。
- **`findImageJson` 为兼容别名**：0.4.x 保留 `findImageJson(...)`（返回 JSON 字符串），下一主版本移除。新脚本应使用返回标准 JS 对象的 `findImage(...)`。
- **`region` 必填且受限**：所有 `findColor`/`findMultiColor`/`findImage`/等待类 API 均必须传入 `{x, y, width, height}`；区域会裁剪到图像边界，完全越界/为空/宽度为 0 报错；单次扫描像素上限默认 1,000,000（全屏 1264×2800 会被拒绝，必须缩小区域）；多点偏移点最多 8 个。
- **节点查找限制**：`findNodes` 默认 `maxResults=50`（上限 500）、`maxDepth=32`、`maxNodes=1000`，超限返回截断统计（`truncated`/`resultsTruncated`）而不卡死；旧节点在切换窗口或脚本结束后失效，操作报 `NODE_STALE`。
- **未连接无障碍服务**：`capture`/图色/节点/等待类 API 明确报 `NOT_CONNECTED`；`click` 等手势返回 `ok=false` 与错误信息；脚本可正常收尾。
- **停止语义**：详情页“停止脚本”、悬浮条“停止”或脚本内 `stop()` 会中断正在运行的脚本；`sleep` 与所有 `wait*` 在约 50ms 分片内响应停止，图色/节点/手势/截图路径也带停止检查点。脚本内调用 `stop()` 后，后续代码不再执行，日志记录 `stop outcome=requested`。
- **日志上限**：日志面板有界保留最新 2000 行（同时受 512KiB 总量与单条 4096 字符限制），超出显示省略/截断提示。
- **手势取消语义**：手势取消只保证宿主回调/统计为 `GESTURE_CANCELLED`，已派发到系统的在途手势仍可能完成。
- **MVP 不包含**：自动多分辨率模板缩放/模板集、脚本导入导出、OCR、脚本打包/热更新、MediaProjection 截图兜底、多矩形模板编辑、日志落盘、网络/云控能力。

## 4. 错误码

脚本中宿主错误以 `Error` 抛出（消息形如 `CODE: message`），未捕获时脚本状态显示 `ScriptEvaluationException` 并附文件/行/列/堆栈；可在脚本内 `try/catch` 捕获。

| 错误码 | 含义 |
|---|---|
| `NOT_CONNECTED` | 无障碍服务未连接（需求文本中的 `NODE_NOT_CONNECTED` 映射此码） |
| `INVALID_ARGUMENT` | 参数类型/取值非法（坐标、颜色、阈值、sleep、路径穿越模板名等） |
| `INVALID_REGION` | `region` 缺失或不是 `{x,y,width,height}` 四个有限整数 |
| `EMPTY_SELECTOR` / `INVALID_SELECTOR` | 节点选择器为空或字段/类型非法 |
| `NODE_NOT_FOUND` | `findNodes` 未找到匹配节点；选择器 `.click()`/`.setText()` 未命中 |
| `NODE_STALE` | 节点句柄已失效（切窗、脚本结束等） |
| `NODE_NOT_EDITABLE` | 对不可编辑节点调用 `.setText()` |
| `NODE_ACTION_FAILED` | 节点点击/输入动作失败 |
| `NODE_READ_FAILED` | 节点树读取异常 |
| `TEMPLATE_NOT_FOUND` / `TEMPLATE_DECODE_FAILED` / `TEMPLATE_PREPARE_FAILED` | 模板不存在 / 无法解码 / 预处理失败 |
| `FRAME_UNAVAILABLE` / `FRAME_ACQUIRE_FAILED` | 没有可用截图帧或像素缓冲获取失败 |
| `SCREENSHOT_CONFIG_INVALID` / `SCREENSHOT_TIMEOUT` | 截图能力不可用（如 API < 30）或截图超时 |
| `GESTURE_TIMEOUT` / `GESTURE_CANCELLED` / `GESTURE_FAILED` / `GESTURE_CONFIG_INVALID` | 手势等待超时 / 被取消 / 派发失败 / 服务配置缺少手势能力（`click`/`swipe`/`longPress` 失败通常返回 `{ok:false, error:"CODE: ..."}` 对象） |
| `SANDBOX_BLOCKED` | 访问非白名单全局、文件/网络能力或内部桥（严格比对 `SANDBOX_BLOCKED:` 前缀） |
| `CONFIG_MISSING` / `NODE_ROOT_UNAVAILABLE` | 无障碍服务配置不完整 / 无法获取当前窗口根节点 |

> **与设计文档旧错误码的对应**：`docs/QuickJS API桥_ 图色引擎详细设计_测试用例清单.md` §1.6 使用 `E_*` 代号，正式实现统一为以上稳定错误码：`E_REGION` → 缺失/非法 region 抛 `INVALID_REGION`（越界 region 会裁剪到图像边界，完全越界才报错；模板大于 region 时按 T25 约定返回 `null` 不命中）；`E_COLOR`/`E_OFFSETS` → `INVALID_ARGUMENT`；`E_TEMPLATE` → `TEMPLATE_NOT_FOUND`/`TEMPLATE_DECODE_FAILED`/`TEMPLATE_PREPARE_FAILED`（模板名含路径穿越为 `INVALID_ARGUMENT`）；`E_NODE_STALE` → `NODE_STALE`；`E_GESTURE` → `GESTURE_*` 或手势结果对象中的 `GESTURE_FAILED`；`E_STOPPED` → 等待/找图类 API 返回 `null` 并由引擎以 `ScriptStoppedException` 结束脚本，日志记录 `outcome=stopped`。

## 5. 脚本 API 速查（25 项公开 API）

> 所有截图/图色/节点/等待 API 在调用前需无障碍服务已连接；图色查找前需先 `capture()`（`wait*` 每轮会自动取新帧）。颜色可写 `"#RRGGBB"`、`"0xRRGGBB"` 或整数；`region` 为 `{x,y,width,height}`。

### 5.1 基础与控制

| API | 说明 |
|---|---|
| `log(...args)` | 输出 INFO 日志，参数以空格连接 |
| `isConnected()` | 无障碍服务是否已连接，返回布尔值 |
| `screenSize()` | 返回当前截图帧尺寸 `{width, height}`；无帧时 `null` |
| `capture()` | 获取一帧截图并转换为像素缓冲，返回 `{width, height}` |
| `sleep(ms)` | 可中断延时，`ms` 为 0..3600000 的有限整数；返回 `undefined`；被停止时日志 `outcome=stopped` |
| `stop()` | 立即请求停止当前脚本（记录 `stop outcome=requested`，随后脚本以 `ScriptStoppedException` 收尾） |

### 5.2 图色 API

| API | 说明 |
|---|---|
| `findImage(templateName, region, options?)` | 模板匹配；`options.threshold` 默认 `0.90`（NCC）；命中返回 `{x,y,width,height,score,region,algorithm,threshold,elapsedMs,searchedPixels}` 或 `null`；命中对象有 `.click()`（点击模板中心） |
| `findImageJson(templateName, region, options?)` | 兼容别名，数据同 `findImage`，但返回 JSON 字符串；0.4.x 保留，下一主版本移除 |
| `findColor(color, region, options?)` | 单色查找；`options.threshold` 默认 `10`；命中返回 `{x,y,score,color,threshold,region,elapsedMs,scannedPixels}` 或 `null`；命中对象有 `.click()` |
| `findMultiColor(firstColor, offsets, region, options?)` | 基准色 + 偏移点 `[[dx,dy,color],...]`（最多 8 个）；`options.threshold` 默认 `10`，`options.algorithm` 默认 `CHANNEL_TOLERANCE`（可选 `EUCLIDEAN_DISTANCE` / `SIMILARITY_PERCENT`）；命中返回 `{x,y,score,firstColor,offsetCount,algorithm,threshold,region,elapsedMs,scannedPixels,baseCandidates,offsetChecks}` 或 `null`；有 `.click()` |
| `waitImage(templateName, region, options?)` | 轮询找图；`options.timeoutMs` 默认 `5000`，`options.pollMs` 默认 `200`，`options.threshold` 默认 `0.90`；命中返回同 `findImage` + `wait` 统计（`outcome/hit/timedOut/stopped/pollCount/elapsedMs/timeoutMs/pollMs/lastError`）；超时/停止返回 `null`；有 `.click()` |
| `waitColor(color, region, options?)` | 轮询找色，选项同上（`threshold` 默认 `10`）；返回同 `findColor` + `wait` 统计，超时/停止 `null`；有 `.click()` |
| `waitMultiColor(firstColor, offsets, region, options?)` | 轮询多点找色，选项同上；返回同 `findMultiColor` + `wait` 统计，超时/停止 `null`；有 `.click()` |

示例：

```javascript
log("connected=" + isConnected());
capture();
var m = findImage("game_crop.png", {x: 0, y: 400, width: 1264, height: 1200});
if (m) {
  log("hit " + m.x + "," + m.y + " score=" + m.score);
  m.click();
}
var c = findColor("#F5F7FB", {x: 0, y: 0, width: 1264, height: 400});
if (c) click(c.x, c.y);
var mc = findMultiColor("#7A1FA2", [[10, 0, "#1FA27A"], [0, 12, "#FFFFFF"]],
  {x: 0, y: 0, width: 1264, height: 800});
if (mc) mc.click();
var wm = waitImage("game_crop.png", {x: 0, y: 400, width: 1264, height: 1200},
  {timeoutMs: 3000, pollMs: 100});
if (wm === null) log("timeout");
```

### 5.3 节点选择器与节点操作

选择器由全局函数创建，可链式组合（AND 语义），也可直接传给 `findNodes` / `exists` / `waitExist`：

```javascript
text("登录").click();
id("com.example:id/login").waitExist(3000, 100).click();
desc("向上导航").waitExist().click();
className("android.widget.EditText").setText("hello");
var n = text("搜索").className("android.widget.Button").waitExist(2000, 100);
if (n) {
  log("bounds=" + n.bounds.x + "," + n.bounds.y);
  n.click();
}
```

| API / 方法 | 说明 |
|---|---|
| `text(value)` / `id(value)` / `desc(value)` / `className(value)` | 创建选择器；可链式调用 `.text/.id/.desc/.className` 追加条件 |
| 选择器 `.exists()` | 一次查找，返回 `true/false`；未连接/选择器非法抛错 |
| 选择器 `.waitExist(timeoutMs?, pollMs?)` | 等待节点出现；默认 `5000/200`；命中返回节点对象，超时/停止返回 `null` |
| 选择器 `.click()` / `.setText(text)` | 查找首个匹配节点并执行操作；未命中抛 `NODE_NOT_FOUND` |
| `findNodes(selector)` | 返回 `{ok, nodes, nodeCount, truncated, matchedCount, resultsTruncated, maxDepthReached, maxDepth, maxNodes, elapsedMs}`；`selector` 可含 `maxResults`/`maxDepth`/`maxNodes`；严格模式未命中抛 `NODE_NOT_FOUND` |
| `exists(selector)` | 返回布尔值；未命中返回 `false` 不抛错 |
| `waitExist(selector, timeoutMs?, pollMs?)` | 等待节点存在；也可传 `{timeoutMs, pollMs}` 作为第二参数；命中返回节点，超时/停止返回 `null` |
| 节点 `.exists()` | 句柄仍存活且可解析时返回 `true`，失效返回 `false` |
| 节点 `.waitExist(timeoutMs?, pollMs?)` | 轮询等待该句柄重新可用；超时/停止/失效返回 `null` |
| 节点 `.click()` / `.setText(text)` | 节点点击（`performAction` 优先，失败回退坐标点击）/ 输入文本（需可编辑，否则 `NODE_NOT_EDITABLE`） |
| 节点 `.refresh()` | 重新解析句柄并返回最新节点对象；失效抛 `NODE_STALE` |
| 节点 `.isStale()` | 句柄是否已失效，返回布尔值或 `null`（停止中） |
| `refreshNode(handleOrId)` | 按节点对象或 `handleId` 解析最新快照；失效抛 `NODE_STALE` |
| `isNodeStale(handleOrId)` | 判断句柄/`handleId` 是否已失效，返回布尔值 |

节点对象字段：`handleId`、`path`、`text`、`viewId`、`desc`、`className`、`packageName`、`bounds{x,y,width,height}`、`clickable`、`enabled`、`editable`、`visibleToUser`。

### 5.4 全局手势

| API | 说明 |
|---|---|
| `click(x, y)` | 坐标点击；返回 `{ok:true, type:"CLICK", elapsedMs}` 或失败对象（含 `error`），未连接/非法参数抛错 |
| `swipe(x1, y1, x2, y2, durationMs?)` | 滑动，`durationMs` 默认 `300` 且必须 >0；返回手势结果对象 |
| `longPress(x, y, durationMs?)` | 长按，`durationMs` 默认 `600` 且不能为负；返回手势结果对象 |

### 5.5 命中对象快捷点击

`findImage` / `waitImage` / `findColor` / `waitColor` / `findMultiColor` / `waitMultiColor` 的非空结果均带 `.click()`：

- 图色查找命中 `{x,y}`：点击命中坐标；
- 模板匹配命中 `{x,y,width,height}`：点击模板中心 `x + width/2, y + height/2`；
- 返回全局 `click` 的手势结果对象。

## 6. 模板制作说明

### 6.1 推荐流程（本机同分辨率）

1. **获取当前设备原始截图**：在目标画面使用本机截图功能得到与屏幕同分辨率的 PNG（本机验收设备为 1264×2800；不要用其他设备/模拟器缩放后的图片）。
2. **导入到应用**：打开 ScriptLite → 模板页 → “导入模板” → 在系统文件选择器选择 PNG（仅接受可解码的 PNG 文件；重名会自动追加 `_2`/`_3`）。
3. **应用内裁剪出稳定区域**：点击导入的模板进入详情页 → “裁剪模板” → 拖动单矩形框选目标（建议只框选固定不变、辨识度高的局部，例如按钮/图标/数字/static UI，避开动画、倒计时与频繁变化的背景）→ 保存。默认输出 `<源名>_crop.png`（重名追加序号），自动落盘到 `templates/`。
4. **核对分辨率提示**：模板详情页“分辨率提示”会显示“模板尺寸”与“当前设备屏幕”，并说明同分辨率约束；若模板尺寸超过屏幕会显示“模板尺寸超过当前设备屏幕，无法匹配”，需重新裁剪/导入。
5. **在脚本中引用**：使用含扩展名的文件名（如 `game_source_crop.png`），并在 `region` 中限定一个足以包含模板的较小区域（例如 `{x:0,y:400,width:1264,height:1200}`）；扫描区域越大耗时越高，全屏默认超过单次 1,000,000 像素上限会被拒绝。
6. **验证与调优**：先用 `findImage` 或 `waitImage` 输出匹配结果 `x/y/score/elapsedMs`；真实帧默认 NCC@0.90 通常有充足余量，动态画面可适当调低 `threshold` 或改用 `waitImage` 等待出现，必要时缩小 `region` 并确保模板与截图同分辨率。

### 6.2 裁剪与模板注意事项

- 模板必须与当前设备截图**逐像素同分辨率**；改变系统显示大小/分辨率后必须重新截图裁剪。
- 模板文件名不能包含路径分隔符或 `..`，只从本地 `templates/` 根目录解析。
- 应用内裁剪是单矩形选区，拖动时实时显示选区坐标/尺寸；保存后源图与裁剪产物都会保留在模板列表。
- 模板详情页删除会二次确认；删除后脚本再引用会抛 `TEMPLATE_NOT_FOUND`。
- 模板大于 `region` 时不会命中（`findImage` 按 T25 约定返回 `null`，不抛错）；请保证 `region` 宽高 ≥ 模板宽高。
- 若模板过大（接近全屏）请重新裁剪更小的稳定区域，既便于匹配也满足区域扫描上限与性能预算。

## 7. 构建、测试与验收复跑

```bash
# JVM 单元测试（core-image + core-a11y，共 57 项）
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew test --console=plain

# 构建 :app debug APK
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug --console=plain

# 查看产物
ls -l app/build/outputs/apk/debug/app-debug.apk
sha256sum app/build/outputs/apk/debug/app-debug.apk

# 真机 T84 最终验收（先确认 adb 设备在线；多设备时显式指定 ANDROID_SERIAL）
ANDROID_SERIAL='<serial>' bash scripts/run_verify.sh scripts/verify_app_T84.py docs/evidence/app-T84-真机验收.txt
```

T84 验收脚本只安装 `:app` debug APK，自动校验 Manifest/版本/公开 API 白名单、隐私门禁、无障碍未开启路径、T52 选择器链/节点/命中 `.click()`、跨应用系统设置节点场景、全局 `stop()` 与重跑、模板详情分辨率提示、清理与恢复初始状态、崩溃日志；证据输出到 `docs/evidence/app-T84-*`（含 `app-T84-manifest-check.txt`、截图与真机验收记录）。回归逐项对照见 [`docs/evidence/app-T84-回归清单.md`](evidence/app-T84-回归清单.md)。

## 8. 当前版本与证据索引

- 版本：**0.4.0**（`versionCode = 2`）
- 构建/Manifest 证据：`docs/evidence/app-T84-manifest-check.txt`
- 最终真机验收记录：`docs/evidence/app-T84-真机验收.txt`（设备 HONOR PPG-AN00 / Android 17 API 37，`RESULT: ALL PASS`）
- T84 回归清单（T00 §8、TC-IMG/API/E2E/PERF、M1-M4、T33/T40/T41/T50/T51/T52 收口）：`docs/evidence/app-T84-回归清单.md`
- 历史任务证据：`docs/evidence/app-*`（T80 单测、T81 节点、T82 图色、T83 异常/中断/权限/无网络等）
