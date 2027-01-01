# ScriptLite

ScriptLite Android MVP 的工程骨架（v0.4 T01）、两项前置 Spike 结论落地、“无障碍 + 找图 + 脚本执行”最小集成门槛验证，以及 M1 任务 T02（权限与隐私说明骨架）/ T03（基础页面框架）/ T10（正式 AccessibilityService 注册、配置与异常路径）/ T20（`takeScreenshot()` 正式封装与失败处理）/ T21（截图缓存与频率限制）/ T22（图像转换与像素访问层）/ T23（`findColor()` 区域+阈值）/ T25（`findImage()` 模板匹配产品接入），均已真机验收 ALL PASS。**T25 产品接入（`:app` 一键完整链路）已于 2026-12-23 完成并真机验收 `RESULT: ALL PASS`**（隐私页 → 主界面 → 无障碍状态/引导 → 截图 → 找图/找色，`app-check-state.json` 自动断言）。**T27 图色性能与区域约束已于 2026-12-23 完成并真机验收 `RESULT: ALL PASS`**（`:app` 真实帧分段耗时/P95/最大单次、同帧 copyCount=1、区域约束与多结果上限、NCC@0.90 复核、可复现性能报告）。**阶段 B（T11/T12/T13/T14 + core-script 正式接入 `:app`）已于 2026-12-23 完成并真机验收 `RESULT: ALL PASS`**（独立 `StageBActivity` 一键链路：隐私页 → 主界面 → 无障碍状态/引导 → 截图 → PixelBuffer → findImage/findColor → 节点读取 → 手势执行 → 脚本执行，导出 `app-stageB-state.json`；未连接 24/24、已连接 42/42）。**Phase-L（脚本页/模板页真实列表骨架 + 版本 0.2.0-alpha，过程阶段名，非 WBS 里程碑）已于 2026-12-23 完成并真机验收 `RESULT: ALL PASS`**（本地目录扫描列表、空态、详情/执行与预览/裁剪入口）。**Phase-C（脚本执行 + 模板匹配 + 无障碍能力调用链，含 T52 `findImage` 返回标准 JS 对象；过程阶段名，非 WBS 里程碑）已于 2026-12-23 完成并真机验收 `RESULT: ALL PASS`**（`:app` 新增 `ScriptHost` 脚本宿主绑定层，`core-script` 边界未改动；证据 `docs/evidence/app-M3-*`）。**T28/T29（Wave 1，M2 图色闭环）已于 2026-12-24 完成并分别真机验收 `RESULT: ALL PASS`**（模板页 SAF 导入外部 PNG 到 `templates/`；应用内单矩形拖拽裁剪并保存 PNG，裁剪产物可被脚本 `findImage` 加载；证据 `docs/evidence/app-T28-*`、`docs/evidence/app-T29-*`）。**T24（Wave 1，M2 图色闭环）已于 2026-12-24 完成并真机验收 `RESULT: ALL PASS`**（`core-image` 新增 `MultiColorMatcher`：基准色 + 偏移点 ≤8、阈值/相似度语义与 T23 `ColorMatcher` 一致、返回源图绝对坐标、失败路径与 `stats` 可观测；`:app` `ScriptHost` 新增 `findMultiColor` 标准 JS 对象返回，`core-script` 边界未改动；证据 `docs/evidence/app-T24-*`）。**T30 节点选择器与节点句柄（M3 脚本闭环）已于 2026-12-25 完成并真机验收 `RESULT: ALL PASS`**（`core-a11y` 新增正式 `NodeSelector`/`NodeSelectorParser`/`NodeLocator`/`NodeHandle`/`NodeHandleResolution`/`NodeFindResult`/`AccessibilityNodeSelector`/`NodeHandleStore`，`AccessibilityErrorCode` 新增 `EMPTY_SELECTOR`/`INVALID_SELECTOR`/`NODE_NOT_FOUND`/`NODE_STALE`；`:app` `ScriptHost.findNodes` 切换正式接口并支持 `text`/`textContains`/`viewId`/`desc`/`className`/`clickable`、`maxResults`/`maxDepth`/`maxNodes`、节点 `.refresh()`/`.isStale()` 与 `refreshNode`/`isNodeStale`，脚本起止清理句柄使旧句柄可观测为 `NODE_STALE`；`core-script` 边界未改动；证据 `docs/evidence/app-T30-*`）。**T53 沙箱与白名单（M3 脚本闭环）已于 2026-12-25 完成并真机验收 `RESULT: ALL PASS`**（`core-script` 新增 `ScriptApiWhitelist` 与 `QuickJsScriptEngine.sealSandbox()` 引擎层白名单/封箱机制，`:app` `ScriptHost` 声明 14 项公开 API 与 `__sl_*` 内部绑定，脚本详情页执行前封存；访问/写入非白名单全局（`java`/`android`/`File`/`fetch`/`XMLHttpRequest`/`WebSocket`/`HttpURLConnection`/`Socket`/`require`/`readFile` 等）与内部桥统一抛 `SANDBOX_BLOCKED` 可观测，未绑定 API 抛 `ReferenceError`，模板路径穿越被拒；证据 `docs/evidence/app-T53-*`）。**T26 等待类 API waitColor / waitMultiColor / waitImage（M2 图色闭环）已于 2026-12-25 完成并真机验收 `RESULT: ALL PASS`**（`core-image` 新增正式 `WaitEngine`/`WaitStats`/`WaitPoll` 轮询、超时、50ms 分片 stop 检查与参数校验；`:app` `ScriptHost` 新增 `waitColor`/`waitMultiColor`/`waitImage` 标准 JS 对象返回与 `wait` 统计，公开 API 白名单扩为 17 项；`QuickJsScriptEngine` 暴露 `isStopRequested`，`ScriptDetailActivity` 新增“停止脚本”按钮联动 `engine.stop()`，stop 后等待快速返回不卡满超时；复用 T23/T24/T25 匹配结果/错误码与默认 NCC@0.90；证据 `docs/evidence/app-T26-*`）。**T31 `exists()` / `waitExist()` 节点存在与等待（M3 脚本闭环）已于 2026-12-25 完成并真机验收 `RESULT: ALL PASS`**（`core-a11y` 新增正式 `NodeExistsResult`/`AccessibilityNodeSelector.exists`；`:app` `ScriptHost` 新增公开 `exists(selector)` 与 `waitExist(selector, timeoutMs?, pollMs?)`，复用 T26 `WaitEngine` 与 `engine.isStopRequested` 停止信号，命中返回带句柄节点与 `wait` 统计、超时/停止返回 `null`，节点不存在/等待超时/等待停止可区分，公开 API 白名单扩为 19 项；证据 `docs/evidence/app-T31-*`）。**T32 节点 `.click()` / `.setText()`（M3 脚本闭环）已于 2026-12-25 完成并真机验收 `RESULT: ALL PASS`**（`core-a11y` 新增 `NodeActionResult` 与节点句柄 `click()`/`setText()`：`click` 优先 `performAction(ACTION_CLICK)`，失败回退 T13 bounds 坐标点击并记录 `fallbackReason`；`setText` 校验 `editable` 与参数后 `ACTION_SET_TEXT`，不可编辑抛 `NODE_NOT_EDITABLE`、失败 `NODE_ACTION_FAILED`；节点快照新增 `editable`；`:app` `ScriptHost` 挂载 `.click()`/`.setText(text)` 并同步内部绑定/白名单，跨应用真实节点点击/输入与 `NODE_STALE`/`NOT_CONNECTED`/`INVALID_ARGUMENT` 失败路径均经真机验证；证据 `docs/evidence/app-T32-*`）。**T42 可中断 `sleep(ms)`（M2/M3 停止链路）已于 2026-12-28 完成并真机验收 `RESULT: ALL PASS`**（`core-image` 新增正式 `WaitEngine.sleepInterruptible`/`validateSleepMs`，复用 T26/T54 同一 50ms stop 检查切片与 `Thread.sleep`，不另写睡眠/轮询循环；`:app` `ScriptHost` 新增 `sleep(ms)` 绑定与 `__sl_sleep`，参数缺失/null/字符串/小数/布尔/NaN/Infinity/对象/负数/超上限 3600000ms 均抛可观测 `INVALID_ARGUMENT`，正常返回 `undefined`，stop 打断记为 `outcome=stopped` 并快速退出，未连接无障碍服务也可正常到点返回，`ScriptHost.end()` 清除 stop 信号，公开 API 白名单扩为 20 项；证据 `docs/evidence/app-T42-*`）。**T54 统一阻塞 API 中断机制（M3）已于 2026-12-28 完成并真机验收 `RESULT: ALL PASS`**（`core-image` `WaitEngine` 新增统一 `awaitInterruptible` 50ms 分片停止机制并被 `sleep`/`wait*` 复用，图色匹配/节点遍历/手势回退/截图/节点操作全部接入 `stopSignal` 检查点，收到 stop 返回 `null`/无宿主错误并由 `engine.stop()` 收尾；`:app` `ScriptHost`/`ScriptDetailActivity` 支持重复 stop 计数、结束后 stop 提示与 stop 后重跑状态重置；证据 `docs/evidence/app-T54-*`）。**T55 日志回传与错误堆栈（M3）已于 2026-12-28 完成并真机验收 `RESULT: ALL PASS`**（新增 `ScriptLog.kt` 结构化日志级别/毫秒时间戳/有界缓冲 2000 行/512KiB/单条 4096 字符上限与省略计数；`ScriptHost` 统一 `onLog` 回调并输出异常 ERROR 摘要；脚本详情页实时增量渲染日志、运行中清空生效、`ScriptEvaluationException` 文件/行/列/完整堆栈可读；证据 `docs/evidence/app-T55-*`）。**T60-T65（脚本 CRUD、WebView 编辑器、脚本/模板管理页收口，M3）已于 2026-12-29 完成并真机验收 `RESULT: ALL PASS`**（`ScriptStore` 新建/保存/重命名/删除/原子写入/重名处理/路径穿越拒绝；`ScriptEditorActivity` 本地 WebView 编辑器 + 语法高亮 + 错误提示 + 列表联动；脚本列表新建/编辑/删除/空态；编辑器“保存并运行”接入详情页统一运行/停止/状态与既有日志面板；模板列表删除与空态；证据 `docs/evidence/app-T60-*`、`docs/evidence/app-T61-*`）。**T70/T71 悬浮窗权限引导与悬浮控制条（M3）已于 2026-12-30 完成并真机验收 `RESULT: ALL PASS`**（`OverlayPermission` 统一权限检测/跳转与首页/详情页/关于页状态刷新；`FloatingController` `TYPE_APPLICATION_OVERLAY` + `FLAG_NOT_FOCUSABLE` + 初始 `(100,200)` 拖动/状态/停止/关闭/权限撤销监听；`ScreenshotCapability` 统一 Android 11+（API 30）截图边界与“需 Android 11+”提示，并在 provider/host/五个入口提示与拦截；当前 APK 在 HONOR PPG-AN00 / Android 17 API 37 真机验收，证据 `docs/evidence/app-T70-*`、`docs/evidence/app-T71-*`）。**WBS 里程碑口径：M1「基础可用」与 M2「图色闭环」均已达标（T24-T29 全部完成并真机验收 PASS）；M3「脚本闭环」、M4「验收」尚未达标，当前按 WBS 顺序推进。** T80 已于 2026-12-30 完成 JVM 单测 55/55 PASS（证据 `docs/evidence/app-T80-单元测试.txt`）；**T81 普通 App 节点场景真机验收已于 2026-12-30 完成并 `RESULT: ALL PASS`**（HONOR PPG-AN00 / Android 17 API 37：系统设置 `com.android.settings` 的 `text`/`viewId` 定位、`click`、`setText`、`waitExist`、`NODE_STALE`/`NODE_NOT_FOUND`/超时路径，以及 Honor 计算器 `com.hihonor.calculator` 的 `text`/`viewId` 点击与 `waitExist` 结果 `15`；无障碍配置启用 `flagReportViewIds|flagIncludeNotImportantViews`；证据 `docs/evidence/app-T81-*`）；**T82 2D 游戏图色场景真机验收已于 2026-12-31 完成并 `RESULT: ALL PASS`**（HONOR PPG-AN00 / Android 17 API 37：真实 Canvas 2D 宝石点击游戏 + mark.via + 本地离线夹具，经 T28 SAF 导入真实游戏截图并由 T29 拖动裁剪出 356×364 模板，`waitImage`/`findImage` NCC@0.90 命中并中心 click 使得分 0→10→20；模板缺失/无匹配/超时/stop/未连接失败路径与 T81 节点树补充确认通过；证据 `docs/evidence/app-T82-*`）；**T83 异常/中断/权限/无网络真机验收已于 2026-12-31 完成并 `RESULT: ALL PASS`**（HONOR PPG-AN00 / Android 17 API 37：无障碍未开启/运行中断开、悬浮窗未授权/运行中撤销、无网络与引擎沙箱、模板缺失/非法参数/`NODE_STALE`/JS 运行时错误/8MiB OOM、`sleep`/`wait*`/纯 JS 循环停止/重复 stop/结束后 stop/stop 后重跑，清理恢复且无本应用 FATAL；API<30 由 `ScreenshotCapability` JVM 边界单测 + 源码 + 历史 API 29 截图验证，当前 JVM 单测 57/57；证据 `docs/evidence/app-T83-*`）；**T84 验收回归与使用文档已于 2027-01-01 完成（MVP 0.4.0 收口）**：版本 **`0.4.0`**（`versionCode = 2`），WBS **45/45 ✅**，M1/M2/M3/M4 全部达标（M3 脚本闭环与 M4 验收均满足完成标准）；最终 `:app` debug APK 9,271,106 字节，sha256 `d343a156a6220cc9545722dd2f6b54544063c8db9a8b62458a8747e82aa49848`；JVM 全量 `./gradlew test` 57/57 PASS；HONOR PPG-AN00 / Android 17 API 37 真机最终验收 `RESULT: ALL PASS`；T83 起六项既有 🟡 项（T33/T40/T41/T50/T51/T52）已全部逐项收口，T00 §8 第 10 条补充模板详情“分辨率提示”并在 T84 真机断言。完整使用说明（能力/限制/25 项 API 速查/模板制作/复跑命令）见 [`docs/ScriptLite使用说明.md`](docs/ScriptLite使用说明.md)，逐项回归证据见 [`docs/evidence/app-T84-回归清单.md`](docs/evidence/app-T84-回归清单.md)，最终真机证据见 [`docs/evidence/app-T84-真机验收.txt`](docs/evidence/app-T84-真机验收.txt)。

> **后续 `:app` 验收规则**：每两个里程碑收尾或重要节点至少做一次 `:app` 真机验收（只安装 `:app` debug APK，跑产品内链路并基于导出 JSON 断言 `RESULT: ALL PASS`，不靠人眼截图判断）；`spikes/` 仅作单点验证补充，证据与 `:app` 证据分开写（`:app` 证据固定为 `docs/evidence/app-<任务>-*`）。

1. **Spike 1**：`quickjs-kt 1.1.4` 真机集成验证 → [`SPIKE-quickjs-result.md`](SPIKE-quickjs-result.md)
2. **Spike 2**：自实现 NCC / SAD 真机基准与阈值标定 → [`SPIKE-template-matching-result.md`](SPIKE-template-matching-result.md)
3. **Spike 结论固化**：`core-script`（quickjs-kt 封装、异常按类型区分）与 `core-image`（默认 NCC + threshold 0.90，参数可配置）
4. **最小集成门槛**：`:spikes:e2e-demo` 在真机串通无障碍截图 → core-image 找图 → core-script 执行脚本并校验结果
5. **T02 / T03（M1 首批）**：首次启动隐私说明与权限清单、首页/脚本/模板/关于四页导航框架（验收证据见 [`docs/evidence/T02-T03-真机验收.txt`](docs/evidence/T02-T03-真机验收.txt)）
6. **T10（M1）**：正式 `AccessibilityService` 配置（description、窗口事件、100ms 系统节流、读取内容/手势/截图能力）、连接时配置校验、事件策略（默认全应用/可选包名白名单/日志节流不丢事件）、状态/错误码/日志可观测与断连/重连/关闭路径（验收证据见 [`docs/evidence/T10-真机验收.txt`](docs/evidence/T10-真机验收.txt) 与 [`docs/evidence/T10-manifest-check.txt`](docs/evidence/T10-manifest-check.txt)）
7. **T20（M1）**：正式异步截图接口 `ScreenshotProvider`（主线程回调、总超时、350ms 串行节流、连续失败 3 次冷却 4s、等待中断连立即失败、统一复用 T10 错误码/状态/日志）、同步兼容包装 `AccessibilityScreenshot.capture()`、验收 demo `:spikes:t20-demo` 与 `verify_t20.py`（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/T20-真机验收.txt`](docs/evidence/T20-真机验收.txt)、[`docs/evidence/T20-manifest-check.txt`](docs/evidence/T20-manifest-check.txt)、`docs/evidence/T20-states/` 与 `docs/evidence/T20-*.png`，验收说明见 [`spikes/t20-demo/README.md`](spikes/t20-demo/README.md)）
8. **T21（M1）**：截图缓存与频率限制 `ScreenshotCache`（TTL 默认 400ms、容量 1..8、`forceRefresh`、并发请求合并、显式 `invalidate(reason)`、断连/重连清空、失败回退 stale fallback、Bitmap 借用与延迟回收、可观测快照与日志；统一经 T20 节流与熔断，不另设限频）、验收 demo `:spikes:t21-demo` 与 `verify_t21.py`（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/T21-真机验收.txt`](docs/evidence/T21-真机验收.txt)、[`docs/evidence/T21-manifest-check.txt`](docs/evidence/T21-manifest-check.txt)、`docs/evidence/T21-states/` 与 `docs/evidence/T21-*.png`，验收说明见 [`spikes/t21-demo/README.md`](spikes/t21-demo/README.md)）
9. **T22（M1）**：图像转换与像素访问层 `PixelBuffer` / `Rgba` / `PixelBufferCache`（ARGB_8888 4 通道布局、stride 行步长、单像素/区域读取与边界校验、Bitmap↔PixelBuffer↔GrayImage 转换、拷贝/借用/释放所有权语义、按 T21 `frame.generation` 复用避免重复全量拷贝、`TemplateMatcher` PixelBuffer 重载）、验收 demo `:spikes:t22-demo` 与 `verify_t22.py`（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/T22-真机验收.txt`](docs/evidence/T22-真机验收.txt)、[`docs/evidence/T22-manifest-check.txt`](docs/evidence/T22-manifest-check.txt)、`docs/evidence/T22-states/` 与 `docs/evidence/T22-*.png`，验收说明见 [`spikes/t22-demo/README.md`](spikes/t22-demo/README.md)）
10. **T23（M1）**：找色 `ColorMatcher`（`findColor` 区域+阈值：每通道容差/欧氏距离/相似度百分比三种阈值语义、region 必填自动裁剪、源图绝对坐标、找不到返回 `null`、`findAllColors` 多结果与上限、`ColorSearchStats` 耗时/扫描像素数/命中数/失败原因、直接扫描 `PixelBuffer` 不复制整图并跳过行尾 padding、复用 `PixelBufferCache`）、验收 demo `:spikes:t23-demo` 与 `verify_t23.py`（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/T23-真机验收.txt`](docs/evidence/T23-真机验收.txt)、[`docs/evidence/T23-manifest-check.txt`](docs/evidence/T23-manifest-check.txt)、`docs/evidence/T23-states/` 与 `docs/evidence/T23-*.png`，验收说明见 [`spikes/t23-demo/README.md`](spikes/t23-demo/README.md)）
11. **T25（M1）**：找图 `ImageMatcher` 产品接入（`findImage` 必填 region 自动裁剪 + 默认 NCC@0.90 可配置、`prepare` 模板预处理、统一 `ImageMatch` 返回源图绝对坐标/score/模板尺寸、未 prepare/region 空或越界/非法 threshold/已释放 buffer 等失败路径与 `ImageSearchStats.parameterError` 可观测、复用 `PixelBufferCache` 同帧只一次全量拷贝）、验收 demo `:spikes:t25-demo` 与 `verify_t25.py`（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/T25-真机验收.txt`](docs/evidence/T25-真机验收.txt)、[`docs/evidence/T25-manifest-check.txt`](docs/evidence/T25-manifest-check.txt)、`docs/evidence/T25-states/` 与 `docs/evidence/T25-*.png`，验收说明见 [`spikes/t25-demo/README.md`](spikes/t25-demo/README.md)）
12. **T25 产品接入（`:app`）**：`ProductCheckActivity`（`exported=false`）一键跑通隐私页 → 主界面 → 无障碍状态/引导 → 截图 → `PixelBufferCache` → `findImage`/`findColor` 完整链路并导出 `app-check-state.json`；首页/关于页动态展示 `ScriptAccessibilityService.snapshot()` 状态并提供系统无障碍设置页跳转；验收脚本 `scripts/verify_app_t25.py` 与 `app/check_manifest.sh`（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/app-T25-真机验收.txt`](docs/evidence/app-T25-真机验收.txt)、[`docs/evidence/app-T25-manifest-check.txt`](docs/evidence/app-T25-manifest-check.txt)、`docs/evidence/app-T25-states/` 与 `docs/evidence/app-T25-*.png`）
13. **T27 图色性能与区域约束**：`core-image` 新增 `RegionConstraints`/`RegionLimitConfig`（region 必填+越界裁剪、最小区域默认 1x1、单次扫描像素上限默认 1,000,000、多结果默认上限 1000/0 不限、超限拒绝并记录 `stats.rejected`/`parameterError`/`resultLimitReached`）；`ImageMatcher`/`ColorMatcher` 全重载支持可选 `limits`；`:app` 新增 `T27Activity`（`exported=false`）与首页入口，真实帧分段耗时/P95/最大单次、同帧 copyCount=1、区域约束、多结果上限、NCC@0.90 复核、失败路径与清理释放并导出 `app-t27-state.json`；验收脚本 `scripts/verify_app_t27.py` 与 `app/check_manifest_t27.sh` 自动生成可复现性能报告（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/app-T27-真机验收.txt`](docs/evidence/app-T27-真机验收.txt)、[`docs/evidence/app-T27-性能报告.md`](docs/evidence/app-T27-性能报告.md)、[`docs/evidence/app-T27-manifest-check.txt`](docs/evidence/app-T27-manifest-check.txt)、`docs/evidence/app-T27-states/` 与 `docs/evidence/app-T27-*.png`）
14. **阶段 B（T11/T12/T13/T14 + core-script 接入 `:app`）**：`StageBActivity`（`exported=false`）一键完整链路（隐私页 → 主界面 → 无障碍状态/引导 → 截图 → `PixelBuffer` → `findImage`/`findColor` → T12 节点读取 → T13 手势 → core-script 脚本执行）、首页/关于页 T11/T14 状态监听与断连/重连恢复提示、导出 `app-stageB-state.json`；修复桌面应用名（`MainActivity` 补 `android:label`）；验收脚本 `scripts/verify_app_stageB.py`（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/app-stageB-真机验收.txt`](docs/evidence/app-stageB-真机验收.txt)、[`docs/evidence/app-stageB-manifest-check.txt`](docs/evidence/app-stageB-manifest-check.txt)、`docs/evidence/app-stageB-states/` 与 `docs/evidence/app-stageB-*.png`）
15. **Phase-L 脚本页/模板页真实列表骨架（过程阶段名，非 WBS M2）**：`LocalLibrary` 扫描本地 `scripts/`、`templates/` 目录（按扩展名过滤、按修改时间排序、模板读取尺寸），脚本页/模板页展示真实列表与空态 + 刷新；`ScriptDetailActivity`（文件信息/内容预览/执行，复用 `core-script`）与 `TemplateDetailActivity`（文件信息/图片预览/裁剪入口）；版本调整为 `0.2.0-alpha`（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/app-M2-真机验收.txt`](docs/evidence/app-M2-真机验收.txt)、[`docs/evidence/app-M2-manifest-check.txt`](docs/evidence/app-M2-manifest-check.txt) 与 `docs/evidence/app-M2-*.png`）
16. **T52 `findImage` 返回标准 JS 对象（设计已确认并在 `:app` 落地）**：[`docs/T52-findImage-JS对象返回-接口设计.md`](docs/T52-findImage-JS对象返回-接口设计.md)（region 用对象 `{x,y,width,height}`、模板名**含扩展名**、稳定字段 `x/y/width/height/score` + 扩展字段 stats、`findImageJson` 兼容别名保留一个版本周期；绑定实现在 `:app` 的 `ScriptHost`，`core-script` 边界未改动）
17. **Phase-C 脚本执行 + 模板匹配 + 无障碍能力调用链（过程阶段名，非 WBS M3）**：`:app` 新增 `ScriptHost` 脚本宿主绑定层，把 `core-script`/`core-image`/`core-a11y` 串成脚本可直接调用的 `log`/`isConnected`/`capture`/`findImage`/`findImageJson`/`findColor`/`click`/`swipe`/`longPress`/`findNodes`；`ScriptDetailActivity` 整段求值移到后台 dispatcher；验收统一走证据原子写保护 `scripts/run_verify.sh`（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/app-M3-真机验收.txt`](docs/evidence/app-M3-真机验收.txt)、[`docs/evidence/app-M3-manifest-check.txt`](docs/evidence/app-M3-manifest-check.txt) 与 `docs/evidence/app-M3-*.png`）
18. **T28 外部导入 PNG 到 `templates/`（Wave 1）**：模板页新增“导入模板”按钮，通过 SAF `Intent.ACTION_OPEN_DOCUMENT`（`CATEGORY_OPENABLE` + `image/png`）选择文件；`LocalLibrary.importPngFromUri()` 经 `ContentResolver`/`OpenableColumns.DISPLAY_NAME` 取名并清洗、校验 PNG 8 字节头与可解码、临时文件+原子改名写入本地 `templates/`，重名追加 `_2`/`_3`；导入成功刷新列表并显示“已导入：文件名”，取消/失败给出提示（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/app-T28-真机验收.txt`](docs/evidence/app-T28-真机验收.txt)、[`docs/evidence/app-T28-manifest-check.txt`](docs/evidence/app-T28-manifest-check.txt) 与 `docs/evidence/app-T28-*.png`）
19. **T29 应用内单矩形裁剪并保存 PNG（Wave 1）**：新增 `TemplateCropActivity`（`exported=false`，仅模板详情页“裁剪模板”进入），自定义 `CropView` 按 FIT_CENTER 显示并映射源图像素坐标、拖动选择单矩形并夹紧到图片范围、实时显示选区坐标/尺寸；`LocalLibrary.saveCroppedPng()` 从原图裁剪并编码 PNG 写入 `templates/`（默认 `<源名>_crop.png`，重名追加序号，临时文件+原子改名）；保存后模板列表可扫描到裁剪产物，脚本 `findImage("..._crop.png", ...)` 可加载不报 `TEMPLATE_NOT_FOUND`（真机验收 `RESULT: ALL PASS`；证据见 [`docs/evidence/app-T29-真机验收.txt`](docs/evidence/app-T29-真机验收.txt)、[`docs/evidence/app-T29-manifest-check.txt`](docs/evidence/app-T29-manifest-check.txt) 与 `docs/evidence/app-T29-*.png`）
20. **T24 `findMultiColor()` 基准 + 偏移点 ≤8（Wave 1）**：`core-image` 新增 `MultiColorMatcher`（`ColorOffset` 基准色+偏移点 ≤8、阈值/相似度语义复用 T23 `ColorMatcher`、源图绝对坐标、`MultiColorSearchStats` 可观测），`:app` `ScriptHost` 新增 `findMultiColor(firstColor, offsets, region, options)` 标准 JS 对象返回（稳定字段 `x/y/score` + 扩展字段 `firstColor/offsetCount/algorithm/threshold/region/elapsedMs/scannedPixels/baseCandidates/offsetChecks`），未命中 `null`、错误码与既有接口兼容；真机验收 `RESULT: ALL PASS`（证据见 [`docs/evidence/app-T24-真机验收.txt`](docs/evidence/app-T24-真机验收.txt)、[`docs/evidence/app-T24-manifest-check.txt`](docs/evidence/app-T24-manifest-check.txt) 与 `docs/evidence/app-T24-*.png`）
21. **T30 节点选择器与节点句柄（M3）**：`core-a11y` 新增正式 `NodeSelector`/`NodeSelectorParser`/`NodeLocator`/`NodeHandle`/`NodeHandleResolution`/`NodeFindResult`/`AccessibilityNodeSelector`/`NodeHandleStore`，`AccessibilityErrorCode` 新增 `EMPTY_SELECTOR`/`INVALID_SELECTOR`/`NODE_NOT_FOUND`/`NODE_STALE`；支持 `text`/`textContains`/`viewId`/`desc`/`className`/`clickable`（AND 语义），`maxResults` 默认 50/上限 500，`maxDepth`/`maxNodes` 复用 `NodeReadLimits`，失败路径写入 `lastError`/`AccessibilityLog`；`:app` `ScriptHost.findNodes` 切换正式接口（未连接仍先抛 `NOT_CONNECTED`），返回 `ok/nodes/nodeCount/truncated/matchedCount/resultsTruncated/maxDepthReached/maxDepth/maxNodes/elapsedMs`，节点对象新增 `handleId/path` 与 `.refresh()`/`.isStale()`，脚本另提供 `refreshNode(handleOrId)`/`isNodeStale(handleOrId)`，脚本起止清理句柄使旧 handleId 解析返回 `NODE_STALE`；既有详情页补充语义 id/contentDescription 供真机验收（未改 UI 结构/行为、未新增自检页）；`core-script` 边界未改动；真机验收 `RESULT: ALL PASS`（证据见 [`docs/evidence/app-T30-真机验收.txt`](docs/evidence/app-T30-真机验收.txt)、[`docs/evidence/app-T30-manifest-check.txt`](docs/evidence/app-T30-manifest-check.txt) 与 `docs/evidence/app-T30-*.png`）
22. **T53 沙箱与白名单（M3）**：`core-script` 新增引擎层 `ScriptApiWhitelist`（公开 API/内部绑定/危险全局拦截清单）与 `QuickJsScriptEngine.sealSandbox()`（白名单校验 `defineFunction`、封存后禁止注入、拦截非白名单全局与内部桥并校验公开 API 完整性）；`:app` `ScriptHost` 声明 14 项公开 API 白名单与 `__sl_*` 内部绑定，`ScriptDetailActivity` 在执行用户脚本前封存沙箱；违规访问/写入抛 `SANDBOX_BLOCKED`、未绑定 API 抛 `ReferenceError`，文件/网络尝试失败可观测不崩溃，模板名路径穿越被拒；真机验收 `RESULT: ALL PASS`（证据见 [`docs/evidence/app-T53-真机验收.txt`](docs/evidence/app-T53-真机验收.txt)、[`docs/evidence/app-T53-manifest-check.txt`](docs/evidence/app-T53-manifest-check.txt) 与 `docs/evidence/app-T53-*.png`）
23. **T26 等待类 API `waitColor`/`waitMultiColor`/`waitImage`（M2）**：`core-image` 新增 `WaitEngine`/`WaitStats`/`WaitPoll`（默认 `timeoutMs=5000`/`pollMs=200`、每 50ms 分片检查 stop、超时/stop 返回 `null`、单轮失败记 `lastError` 后继续、参数校验失败抛 `IllegalArgumentException`）；`:app` `ScriptHost` 新增三个 wait API（命中复用 T23/T24/T25 结果字段并附加 `wait` 统计与等待日志，错误复用既有信封/错误码），公开 API 白名单扩为 17 项；`QuickJsScriptEngine` 暴露 `isStopRequested`，`ScriptDetailActivity` 新增“停止脚本”按钮联动 `engine.stop()`；真机验收 `RESULT: ALL PASS`（证据见 [`docs/evidence/app-T26-真机验收.txt`](docs/evidence/app-T26-真机验收.txt)、[`docs/evidence/app-T26-manifest-check.txt`](docs/evidence/app-T26-manifest-check.txt) 与 `docs/evidence/app-T26-*.png`）
24. **T31 `exists()` / `waitExist()` 节点存在与等待（M3）**：`core-a11y` 新增正式 `NodeExistsResult` 与 `AccessibilityNodeSelector.exists`（复用 T30 选择器，未匹配返回 `false` 不写 `NODE_NOT_FOUND`）；`:app` `ScriptHost` 新增 `exists(selector)` 与 `waitExist(selector, timeoutMs?, pollMs?)`（支持位置参数与 `{timeoutMs, pollMs}` 选项，复用 T26 `WaitEngine.waitFor` 与 `engine.isStopRequested` 停止签名，命中返回带句柄节点与 `wait` 统计、超时/停止返回 `null`），公开 API 白名单扩为 19 项、内部绑定同步；真机验收 `RESULT: ALL PASS`（证据见 [`docs/evidence/app-T31-真机验收.txt`](docs/evidence/app-T31-真机验收.txt)、[`docs/evidence/app-T31-manifest-check.txt`](docs/evidence/app-T31-manifest-check.txt) 与 `docs/evidence/app-T31-*.png`）
25. **T32 节点 `.click()` / `.setText()`（M3）**：`core-a11y` 新增 `NodeActionResult`/`NodeHandle.click()`/`setText()`/`AccessibilityNodeSelector.click()`/`setText()`，`click` 优先 `performAction(ACTION_CLICK)`、失败按 T13 bounds 坐标点击回退并记录 `fallbackReason`，`setText` 校验参数与 `editable` 后 `ACTION_SET_TEXT`，不可编辑抛 `NODE_NOT_EDITABLE`、失败 `NODE_ACTION_FAILED`，节点快照新增 `editable`；`:app` `ScriptHost` 为节点句柄挂载 `.click()`/`.setText(text)` 并同步 `__sl_nodeClick`/`__sl_nodeSetText` 内部绑定，非法 handleId/text 参数可观测；真机验收 `RESULT: ALL PASS`（证据见 [`docs/evidence/app-T32-真机验收.txt`](docs/evidence/app-T32-真机验收.txt)、[`docs/evidence/app-T32-manifest-check.txt`](docs/evidence/app-T32-manifest-check.txt) 与 `docs/evidence/app-T32-*.png`）
26. **T42 可中断 `sleep(ms)`（M2/M3）**：`core-image` `WaitEngine` 新增正式 `sleepInterruptible(ms, stopRequested)`/`validateSleepMs`/`MAX_SLEEP_MS=3600000`，复用 `waitFor` 内部同一 50ms 分片 `sleepInterruptibly` 与 `Thread.sleep`（不另写睡眠/轮询循环），每片前检查 stop，到点返回 `true`、stop/线程中断返回 `false`；`:app` `ScriptHost` 新增公开 `sleep(ms)` 与内部绑定 `__sl_sleep` 并同步 `PRELUDE`/公开及内部白名单（20 项公开 API），参数缺失/null/字符串/小数/布尔/NaN/Infinity/对象/负数/超上限 3600000ms 均以既有 `INVALID_ARGUMENT` 错误信封可观测拒绝且不中断脚本，正常到点返回 `undefined`，stop 打断记 `outcome=stopped` 并快速退出（随后由 QuickJS stop 机制结束），未连接无障碍服务时 `sleep` 仍可正常到点返回，`ScriptHost.end()` 清除 stop 信号绑定；真机验收 `RESULT: ALL PASS`（证据见 [`docs/evidence/app-T42-真机验收.txt`](docs/evidence/app-T42-真机验收.txt)、[`docs/evidence/app-T42-manifest-check.txt`](docs/evidence/app-T42-manifest-check.txt) 与 `docs/evidence/app-T42-*.png`）
27. **T54 统一阻塞 API 中断机制（M3）**：`core-image` `WaitEngine` 新增公开 `awaitInterruptible(timeoutMs, stopRequested, onCancelled, awaitSlice)` 与私有 `awaitInterruptibly`（统一 50ms 分片 stop 检查），`sleepInterruptible`/`waitFor` 复用；`ImageMatcher`/`TemplateMatcher`/`Matchers.kt`/`ColorMatcher`/`MultiColorMatcher` 行/列/候选扫描增加可选 `stopRequested` 检查点（默认 `{ false }`，不改变既有参数错误/坐标/默认 NCC@0.90）；`core-a11y` `AccessibilityNodeReader`/`AccessibilityNodeSelector` 节点遍历/匹配/操作/手势回退增加停止钩子并新增 `AccessibilityErrorCode.INTERRUPTED`（手势回退 50ms 分片）；`QuickJsScriptEngine` 首次 `stop()` 记录时间戳、重复 `stop()` 幂等不重置时间、每次求值重置；`:app` `ScriptHost` 全部阻塞 API（`capture`/`findImage`/`findColor`/`findMultiColor`/`wait*`/`findNodes`/`refreshNode`/`isNodeStale`/`exists`/`waitExist`/`node.click`/`node.setText`/`click`/`swipe`/`longPress`/`sleep`）接入 `stopSignal`，停止返回 `null`/无宿主错误并记 `outcome=stopped`，`ScriptDetailActivity` 停止状态显示 `stop 请求 N 次，响应耗时 Mms` 且支持重复 stop/结束后 stop 忽略/重跑重置；真机验收 `RESULT: ALL PASS`（证据见 [`docs/evidence/app-T54-真机验收.txt`](docs/evidence/app-T54-真机验收.txt)、[`docs/evidence/app-T54-manifest-check.txt`](docs/evidence/app-T54-manifest-check.txt) 与 `docs/evidence/app-T54-*.png`）
28. **T55 日志回传与错误堆栈（M3）**：新增 `ScriptLog.kt`（`ScriptLogLevel` INFO/WARN/ERROR、`ScriptLogEntry` 顺序号/毫秒时间戳/`[HH:mm:ss.SSS][LEVEL] message`、线程安全 `ScriptLogBuffer` 2000 行/512KiB/单条 4096 字符上限及省略/截断计数、`clear()`/`snapshot()`）；`ScriptHost` 统一 `onLog` 回调并在异常时追加 ERROR 摘要（含 file/line/column/stack），异常前日志不丢失；`ScriptDetailActivity` 有界缓冲 + 主线程合并增量渲染实时显示日志、新增“清空日志”按钮（`script_detail_log_clear`，运行中清空不影响脚本）、展示 `ScriptEvaluationException` 文件/行/列/完整堆栈，固定日志面板高度避免布局漂移；真机验收 `RESULT: ALL PASS`（证据见 [`docs/evidence/app-T55-真机验收.txt`](docs/evidence/app-T55-真机验收.txt)、[`docs/evidence/app-T55-manifest-check.txt`](docs/evidence/app-T55-manifest-check.txt) 与 `docs/evidence/app-T55-*.png`）
29. **T60-T65 脚本 CRUD / WebView 编辑器 / 脚本与模板管理页（M3，2026-12-29）**：`ScriptStore` 封装 `scripts/` 新建/保存/重命名/删除、重名自动追加 `_2/_3`、同目录临时文件 + `fsync` + 原子替换、重命名目标已存在时拒绝覆盖、文件名校验与路径穿越拒绝；`ScriptEditorActivity`（`exported=false`）经 WebView 加载本地 `feature-editor/src/main/assets/editor.html`（`<textarea>` + JS 语法高亮叠层 + `ScriptBridge`，禁用文件/内容/网络加载与 DOM storage），提供新建/打开/保存/重命名/保存并运行/未保存确认/错误提示；脚本列表新增“新建脚本”与行内“编辑”“删除”（二次确认/提示/刷新/空态）；详情页新增 `EXTRA_AUTO_RUN` 自动执行与“编辑脚本”入口，运行/停止/状态/日志复用既有 `ScriptDetailActivity` 与 `ScriptLogBuffer`（T63/T64 收口，不新增第二套日志实现）；模板列表新增“删除”二次确认与 `LocalLibrary.deleteTemplate`（校验 `templates/` 越界/图片扩展名，T65 收口）；经用户授权工程 `minSdk` 由 30 下调为 29 以兼容 Android 10 真机验收设备（截图能力仍需 Android 11+）；真机验收 `RESULT: ALL PASS`（证据见 [`docs/evidence/app-T60-真机验收.txt`](docs/evidence/app-T60-真机验收.txt)、[`docs/evidence/app-T60-manifest-check.txt`](docs/evidence/app-T60-manifest-check.txt)、[`docs/evidence/app-T61-真机验收.txt`](docs/evidence/app-T61-真机验收.txt)、[`docs/evidence/app-T61-manifest-check.txt`](docs/evidence/app-T61-manifest-check.txt) 与 `docs/evidence/app-T60-*.png`、`docs/evidence/app-T61-*.png`）
30. **T70/T71 悬浮窗权限引导与悬浮控制条（M3，2026-12-30）**：`OverlayPermission` 统一 `Settings.canDrawOverlays` 与 `ACTION_MANAGE_OVERLAY_PERMISSION(package:)` 跳转；首页/详情页/关于页展示状态并在 `onResume` 刷新，未授权运行提示且不阻断脚本；`FloatingController`（`TYPE_APPLICATION_OVERLAY`/`FLAG_NOT_FOCUSABLE`/`TRANSLUCENT`/`TOP|START`/初始 `(100,200)`）支持状态同步、停止/关闭按钮、拖动与边界钳制、权限撤销 500ms 监听安全移除；`ScriptDetailActivity` 单一 `requestStop()` 承接详情页与悬浮窗停止，权限撤销后提示刷新为“脚本已结束”；`core-a11y` `ScreenshotCapability` 以 API 30（Android 11+）为边界，`ScreenshotProvider`/`ScriptHost` 优先返回 `SCREENSHOT_CONFIG_INVALID`“需 Android 11+”，首页/产品自检/阶段 B/T27/详情页持久提示并拦截 API<30 一键链路；真机验收 `RESULT: ALL PASS`（HONOR PPG-AN00 / Android 17 API 37；证据见 [`docs/evidence/app-T70-真机验收.txt`](docs/evidence/app-T70-真机验收.txt)、[`docs/evidence/app-T70-manifest-check.txt`](docs/evidence/app-T70-manifest-check.txt)、[`docs/evidence/app-T71-真机验收.txt`](docs/evidence/app-T71-真机验收.txt)、[`docs/evidence/app-T71-manifest-check.txt`](docs/evidence/app-T71-manifest-check.txt) 与 `docs/evidence/app-T70-*.png`、`docs/evidence/app-T71-*.png`）
30. **后续任务清单**：[`docs/下一里程碑任务清单.md`](docs/下一里程碑任务清单.md)（每项任务状态与验收证据在该文件维护）

需求、技术方案与验证步骤原文在 `docs/`。

## 结论速览

| 项 | 结论 |
|---|---|
| Spike 1 QuickJS | `quickjs-kt 1.1.4` **通过**（全部 7 个用例通过；evaluate/中断/超时/绑定/ABI 均正常；`memoryLimit` 可用且 8 MiB 限制生效；release APK 体积增量 +3,925,933 字节，约 +3.74 MiB）；按规则不验证 Zipline |
| Spike 2 模板匹配 | 默认算法 **NCC**，默认 `threshold = 0.90`；基准集 P95 **30.78 ms**（全量 P95 32.76 ms，最大单次 46.21 ms），**满足 ≤150 ms**；亮度/渐变/半透明边界 NCC 明显优于 SAD |
| 正式模块固化 | `core-script` 提供 `QuickJsScriptEngine`（类型化异常、stop/timeout/内存上限/绑定）；`core-image` 提供 `TemplateMatcher`（默认 NCC + 0.90，可选 SAD，区域必填） |
| E2E 集成门槛 | 真机 **PASS**：无障碍截图 1264×2800（37 ms），默认 NCC+0.90 找图命中 `(160,555)` score 1.0（7 ms），JS 脚本经宿主绑定调用找图返回一致坐标并在 6 ms 内完成；`ScriptTimeoutException` / `ScriptStoppedException`（响应 0.28 ms）/ `ScriptEvaluationException`（JS 错误与 8 MiB OOM）分类全部通过 |
| T10 无障碍服务 | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37）：配置校验 `eventTypes=0x820` / `capabilities=0xa1`（含 canTakeScreenshot）/ `notificationTimeout=100ms`；默认事件策略/包名白名单/1s 日志节流不丢事件；未连接、配置缺失/不完整、系统解绑自动重连、用户关闭保持断开、重新开启恢复、截图不回退（1264×2800）全部通过；状态/错误码/日志见 `AccessibilityServiceSnapshot` 与 `docs/evidence/T10-states/` |
| T20 截图封装 | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，`RESULT: ALL PASS`）：异步成功截图 `1264x2800`（68ms）、连续两次请求节流（51ms / 415ms，无平台限频 `errorCode=3`）、未连接（异步 + 同步兼容）、配置无效（缺 `canTakeScreenshot`）、700ms 超时（实际 701ms）、等待回调期间服务断开（60s 请求 12459ms 内立即 `NOT_CONNECTED`）、断连后截图、`SecurityException` 系统拒绝、`onFailure(6)` 连续 3 次失败后冷却 4s 拒绝且到期可探测、恢复后截图成功 `1264x2800`（56ms）全部通过；证据见 `docs/evidence/T20-真机验收.txt`、`docs/evidence/T20-states/`、`docs/evidence/T20-*.png` |
| T21 截图缓存 | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，`RESULT: ALL PASS`）：缓存命中不触发系统截图（`HIT`，age=3ms，elapsed=4ms，`serviceCalls` 仅 +1）、TTL 400ms 过期后重新截图（gen 2→3，`expiredCount+1`，旧帧回收）、显式 `invalidate("manual")` 立即清空回收、并发 3 次 `forceRefresh` 合并为 1 次系统截图、连续两次强制刷新经 350ms 节流排队（44ms / 360ms，无 `errorCode=3`）、容量 2 淘汰与缩容回收、`onFailure(6)` 失败回退旧帧（`STALE_FALLBACK`）、连续 3 次失败后冷却期拒绝（不调用系统）及冷却恢复、断连后缓存清空且 `NOT_CONNECTED` 不回退旧帧全部通过；证据见 `docs/evidence/T21-真机验收.txt`、`docs/evidence/T21-states/`、`docs/evidence/T21-*.png` |
| T22 像素访问层 | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，`RESULT: ALL PASS`）：图像自检 7/7（Rgba↔ARGB、Bitmap↔PixelBuffer 尺寸/4 通道/alpha/半透明、拷贝 vs 借用/stride 行步长、区域边界、灰度整图与区域同 `GrayImages.fromBitmap` 一致、`TemplateMatcher` PixelBuffer 重载、`PixelBufferCache` 复用/换代/失效）；真实 1264x2800 缓存帧流程 17/17（同 generation 复用不重复拷贝，copy=2/reuse=2/release=2，首帧全量拷贝 108ms、复用 2187ns、单像素约 1008.7ns/次，整帧灰度 63ms；T21 回收旧帧 Bitmap 后 PixelBuffer 仍可读无悬空；`pixelCache.invalidate()` 释放后访问抛 `IllegalStateException`）；证据见 `docs/evidence/T22-真机验收.txt`、`docs/evidence/T22-states/`、`docs/evidence/T22-*.png` |
| T23 找色 | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，`RESULT: ALL PASS`）：图像自检 11/11（精确命中/绝对坐标/首命中提前结束、找不到 `null` 与区域外不命中/空与越界 region 异常、每通道容差 ±10 边界、欧氏距离与相似度百分比边界、alpha 忽略与亮度 ±10/±11、stride=7 padding 不扫描与 region 裁剪、多结果行优先与 `maxResults`、`PixelBufferCache` 复用/释放、参数校验失败原因可观测、500x500 全扫描每通道 29.29ms/欧氏 18.34ms/相似度 0.91ms 均 < 100ms）；真实 1264x2800 缓存帧流程 12/12（一次全量拷贝 109ms、同 generation 复用 5 次 copyCount 仍 1、复用 874.8ns；色块 240x140 首命中 (140,312) score=1.0、scanned=32081、elapsed=0.143ms；色块外 region 返回 null；色块内 `findAllColors` 33,600 像素 13.718ms；越界 region 裁剪与 stride 正确；真实帧 500x500 扫描 0.85ms；收尾 Bitmap 回收、buffer 释放无泄漏）；证据见 `docs/evidence/T23-真机验收.txt`、`docs/evidence/T23-states/`、`docs/evidence/T23-*.png` |
| T25 找图 | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，`RESULT: ALL PASS`）：图像自检 9/9（默认 NCC@0.90 命中与源图绝对坐标、未命中/模板过大/平坦模板 `null`、亮度 +20 下 NCC 命中与 SAD 阈值 0.95/0.90、多模板交叉、region 裁剪/空/越界异常与未对齐坐标、stride=112 padding 不读且与 `findColor` 坐标一致、`PixelBufferCache` copy=1/reuse=4、失败路径与 `parameterError`、500x500 无命中 14.02ms / 命中 16.36ms 均 < 100ms）；真实 1264x2800 缓存帧流程 11/11（一次全量拷贝 104ms、模板 prepare 57.54ms、目标 A (84,527) score=0.9999 elapsed=1.711ms、目标 B (364,536) score=0.9999 elapsed=1.123ms、多模板交叉未命中、越界 region 裁剪与 stride 正确、与 T23 `findColor` 坐标一致、同 generation 复用 5 次 copyCount 仍 1/复用 958.4ns、真实帧 500x500 无命中 5.96ms、收尾 Bitmap 回收与 buffer 释放无泄漏）；证据见 `docs/evidence/T25-真机验收.txt`、`docs/evidence/T25-states/`、`docs/evidence/T25-*.png` |
| T25 产品接入（`:app`） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；首次隐私门禁 → 主界面（底部四页导航保留）；首页/关于页无障碍状态动态展示与系统设置页引导；自检页目标 A 120x90/B 96x72 1:1 显示；未连接链路 9/9 PASS（`NOT_CONNECTED`、未崩溃、失败路径与 `parameterError` 可观测）；开启 `ScriptLite` 后真实 1264x2800 帧链路 20/20 PASS（`PixelBufferCache` 同帧 copyCount=1、同 generation 重复 acquire 5 次 copyCount 不变、`findImage` A `(84,485)`/B `(364,494)` 默认 NCC@0.90 score=0.9999、`findColor` 容差 2 命中 A `(84,485)`/B `(364,494)`（B 帧像素 `0xFF20A27A`）、坐标完全一致、真实帧未命中 `null`、越界/空 region/非法 threshold/未 prepare/已释放 buffer 失败路径与 `parameterError` 可观测、收尾 Bitmap 回收与 buffer 释放无泄漏）；关闭服务后再次未连接 9/9 PASS 并恢复设备初始状态（`enabled_accessibility_services` 空、`accessibility_enabled=0`）；证据见 `docs/evidence/app-T25-真机验收.txt`、`docs/evidence/app-T25-manifest-check.txt`、`docs/evidence/app-T25-states/`、`docs/evidence/app-T25-*.png` |
| T27 图色性能与区域约束 | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；未连接链路 14/14 PASS（`NOT_CONNECTED`、合成多结果上限/提前结束/非法配置与失败路径）；已连接真实帧链路 46/46 PASS（截图 1264x2800 gen=1 54ms 主线程回调；PixelBuffer 首次全量拷贝 1 次 67ms、同 generation 重复 acquire 5 次 copyCount 仍 1、平均 acquire 479.0ns；模板 prepare 136.678ms；findImage 默认 NCC@0.90 A `(84,485)`/B `(364,494)` score=0.9999、模板 C 未命中；findColor 容差 2 A/B 命中且与 findImage 坐标一致、首命中提前结束；性能采样 P95/max：findImage A 0.666/0.666ms、B 0.463/0.465ms、500x500 2.251/2.251ms，findColor A 0.009/0.013ms、B 0.008/0.011ms、500x500 0.456/0.456ms 全部满足预算；区域约束：越界裁剪 PASS、最小区域拒绝 PASS、默认 1,000,000 拒绝全屏 3,539,200 px PASS、自定义边界 23,184 允许/23,183 拒绝 PASS、findColor 1,000,000 允许全扫描/1,001,000 拒绝 PASS、多结果 maxResults=10 返回 10 个/scanned=10 PASS；NCC@0.90 复核 minScore=0.9999 余量=0.0999，阈值 0.80/0.90/0.95/0.99 全命中、模板 C 未命中，维持默认 NCC@0.90；失败路径与收尾 Bitmap 回收/buffer 释放无泄漏）；关闭服务恢复初始状态并再次未连接 14/14 PASS；证据见 `docs/evidence/app-T27-真机验收.txt`、`docs/evidence/app-T27-性能报告.md`、`docs/evidence/app-T27-manifest-check.txt`、`docs/evidence/app-T27-states/`、`docs/evidence/app-T27-*.png` |
| 阶段 B（T11/T12/T13/T14 + core-script 接入 `:app`） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；隐私门禁 → 主界面（底部四页导航保留、首页 T11 状态/引导与阶段 B 入口）；阶段 B 页未连接一键链路 24/24 PASS（引导 `DISABLED`、截图/节点/手势均 `NOT_CONNECTED` 不崩溃、非法限制参数拒绝、core-script 18/18）；经系统无障碍设置页开启 `ScriptLite` 后已连接完整链路 42/42 PASS（截图 1264x2800 gen=1 55ms 主线程回调；`PixelBufferCache` 同帧 copyCount=1；`findImage` 默认 NCC@0.90 A `(84,527)`/B `(364,536)` score=0.9999、模板 C 未命中；`findColor` 容差 2 A/B 命中且与 findImage 坐标一致；T12 节点默认 nodeCount=13/truncated=false、maxDepth=1 与 maxNodes=3 均 truncated=true；T13 真实 click/swipe/longPress 成功、cancel=`GESTURE_CANCELLED`（在途手势仍可能完成）、timeout=`GESTURE_TIMEOUT`、非法参数拒绝与统计；core-script 18/18；收尾释放 buffer 并回收旧帧无泄漏）；T14 断连后首页断连提示、阶段 B 页 prompt/recovery 可观测且失败路径再次 24/24 PASS；重连后首页“连接已恢复”、`recovered=true`/prompt 清除且完整链路再次 42/42 PASS；关闭服务恢复设备初始状态、无崩溃；证据见 `docs/evidence/app-stageB-真机验收.txt`、`docs/evidence/app-stageB-manifest-check.txt`、`docs/evidence/app-stageB-states/`、`docs/evidence/app-stageB-*.png` |
| Phase-L 脚本页/模板页真实列表骨架 | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、详情页 `exported=false`；隐私门禁 → 主界面（底部四页导航保留）；脚本页空态（共 0）→ 注入 `hello.js`/`broken.js`/`notes.dat` 后列表 2 个（`notes.dat` 被过滤）→ `hello.js` 执行完成且 `log` 输出 `hello 2`、`broken.js` 分类为 `ScriptEvaluationException`；模板页空态（共 0）→ 注入 `demo.png`/`readme.md` 后列表 1 个（`1264×2800`，`readme.md` 被过滤）→ 模板详情预览解码成功展示 `1264 × 2800` 并提供裁剪入口；清理注入文件后恢复空态；无崩溃；证据见 `docs/evidence/app-M2-真机验收.txt`、`docs/evidence/app-M2-manifest-check.txt`、`docs/evidence/app-M2-*.png` |
| Phase-C 脚本执行 + 模板匹配 + 无障碍能力调用链 | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`core-script` 边界未改动；未开启服务：`isConnected=false`、`screenSize=null`、`findImage`/`findColor`/`findNodes` 抛 `NOT_CONNECTED`、`click` 返回 `ok=false`；开启服务：`findImage` 返回**标准 JS 对象**（`x=60 y=1425 score=0.9999 1144x175`，稳定字段 + 扩展字段齐全、默认 NCC@0.90）、`findImageJson` 与对象一致、未命中返回 `null`、未知模板抛 `TEMPLATE_NOT_FOUND`、`findColor(#F5F7FB)` 命中 `(0,400)`、`findNodes` 读到节点、`click`/`swipe` 真实成功；清理后恢复空态、无崩溃；证据见 `docs/evidence/app-M3-真机验收.txt`、`docs/evidence/app-M3-manifest-check.txt`、`docs/evidence/app-M3-*.png` |
| T24 `findMultiColor()` 基准 + 偏移点 ≤8（Wave 1） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、相关 Activity `exported=false`、`core-script` 边界未改动、无 OpenCV/新依赖；`core-image` 真机探针（`app_process` 直接加载，54 项 ALL PASS）：基准+偏移点命中源图绝对坐标与 score、未命中 `null`、stats 可观测、region 偏移仍返回源图绝对坐标、偏移点越界不崩溃、8 个偏移点允许、9 个抛 `IllegalArgumentException` 且 `stats.parameterError` 记录、region 完全越界/空/超扫描上限/小于最小区域/非法 limits/已释放 buffer 抛错并记录 `parameterError`、三种阈值算法与 T23 `ColorMatcher` 逐项一致、alpha 忽略、负偏移、stride padding 不扫描、stats 复用重置；`:app` 脚本桥：未开启服务 `findMultiColor` 抛 `NOT_CONNECTED`、非法 region 抛 `INVALID_REGION`、偏移点 >8 抛 `INVALID_ARGUMENT`；开启服务后按真实详情页纯色块命中返回标准 JS 对象（`x=18 y=202 score=1.0`、默认 `CHANNEL_TOLERANCE@10`、扩展字段与 stats 齐全）、未命中 `null`、8 个偏移点、整数颜色+空偏移、`SIMILARITY_PERCENT@99.9`/`EUCLIDEAN_DISTANCE@0` 生效、偏移点 >8/region 越界/非法 region/threshold 越界/algorithm 非法/非整数偏移/非法颜色/非法 threshold 字符串均同步抛错；关闭服务并清理后恢复空态；无崩溃；证据见 `docs/evidence/app-T24-真机验收.txt`、`docs/evidence/app-T24-manifest-check.txt`、`docs/evidence/app-T24-*.png` |
| T28 外部导入 PNG 到 `templates/`（Wave 1） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`TemplateCropActivity`/`TemplateDetailActivity` 等 `exported=false`；隐私门禁 → 主界面（底部四页导航保留）；模板页空态（共 0）展示“导入模板”入口 → 点击打开系统 SAF 文件选择器（`com.android.documentsui/.picker.PickActivity`）→ 在 Downloads 选择 `scriptlite-t28-import.png`（64×48）→ 页面显示“已导入：scriptlite-t28-import.png”、列表展示 `64×48`、共 1 个模板 → 应用本地 `templates/` 落盘文件字节与源 PNG 完全一致（sha256 `3c7713…e20`）→ 清理后恢复空态；无崩溃；证据见 `docs/evidence/app-T28-真机验收.txt`、`docs/evidence/app-T28-manifest-check.txt`、`docs/evidence/app-T28-*.png` |
| T29 应用内单矩形裁剪并保存 PNG（Wave 1） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`TemplateCropActivity` `exported=false`；隐私门禁 → 主界面；模板页扫描 `t29-src.png`（400×300）→ 模板详情“裁剪模板”进入应用内裁剪页 → 拖动选择单矩形，页面显示源图选区 `(79,74) 181×136` → 保存裁剪输出 `templates/t29-src_crop.png`，有效 PNG 尺寸 `181×136` 与选区一致（sha256 `aeefc7…61d1`）→ 返回模板列表扫描到源模板与裁剪产物共 2 个 → 开启无障碍服务后脚本 `findImage("t29-src_crop.png", ...)` 成功加载裁剪模板（`load=null`，未抛 `TEMPLATE_NOT_FOUND`）→ 关闭服务并清理后恢复空态；无崩溃；证据见 `docs/evidence/app-T29-真机验收.txt`、`docs/evidence/app-T29-manifest-check.txt`、`docs/evidence/app-T29-*.png` |
| T30 节点选择器与节点句柄（M3） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、`core-script` 边界未改动、无 OpenCV/新依赖；`core-a11y` 正式选择器/句柄接口已落地（`AccessibilityNodeSelector.kt` + 四个新错误码）；未开启服务：`findNodes` 任意选择器（含空选择器/非法字段）均先抛 `NOT_CONNECTED`；开启服务后在真实详情页验证六类条件 `text`/`textContains`/`viewId(com.scriptlite.app:id/script_detail_log)`/`desc`/`className`/`clickable` 与 AND 组合全部命中；返回字段 `ok/nodes/nodeCount/truncated` + `matchedCount/resultsTruncated/maxDepthReached/maxDepth/maxNodes/elapsedMs` 齐全（默认 `maxDepth=32`/`maxNodes=1000`、`nodeCount=13`）；`maxResults=2` 截断（`matchedCount=11`、`resultsTruncated=true`）、`maxDepth=0`/`maxNodes=1` 限深限数生效、自定义 `maxDepth=20`/`maxNodes=500` 生效；节点 `handleId=5`、`path=[0, 8]`、`bounds={x:70,y:2354,width:1124,height:66}`，`refresh()` 成功且保持同 `handleId`、`isStale()=false`；跨脚本清理后旧 `handleId=5` 的 `refreshNode()` 抛 `NODE_STALE`、`isNodeStale()=true`，非法 handle 抛 `INVALID_ARGUMENT`；失败路径空选择器 `EMPTY_SELECTOR`、非法字段/类型 `INVALID_SELECTOR`、无匹配/限深限数 `NODE_NOT_FOUND`、非法选项 `INVALID_ARGUMENT`；关闭服务并清理后恢复空态；无崩溃；证据见 `docs/evidence/app-T30-真机验收.txt`、`docs/evidence/app-T30-manifest-check.txt`、`docs/evidence/app-T30-*.png` |
| T53 沙箱与白名单（M3） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、无 OpenCV/新依赖；`core-script` 引擎层白名单（`ScriptApiWhitelist`/`defineFunction` 校验/`sealSandbox` 封存）与 `:app` `ScriptHost` 14 项公开 API 白名单落地；未开启服务时 14 个公开 API 可见，非白名单全局/文件/网络/内部桥访问与写入均抛 `SANDBOX_BLOCKED` 可观测，未绑定 API 报 `ReferenceError`，`eval`/`Function` 绕行仍被拦截，既有 API 错误语义保持；开启服务后白名单 API 正常可用（`isConnected=true`、`screenSize=1264x2800`、`capture`、`findColor`、`findNodes` 行为保持），文件/网络拦截持续，模板名 `../`/绝对路径/反斜杠均抛 `INVALID_ARGUMENT` 无法读取 `templates/` 之外路径；关闭服务并清理后恢复空态；无崩溃；证据见 `docs/evidence/app-T53-真机验收.txt`、`docs/evidence/app-T53-manifest-check.txt`、`docs/evidence/app-T53-*.png` |
| T26 `waitColor`/`waitMultiColor`/`waitImage`（M2） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、无 OpenCV/新依赖；`core-image` 真机探针（`app_process` 直接加载 `WaitEngine`，46 项 ALL PASS）：默认 `5000/200`、命中返回与 stats、超时 `null`、`pollMs` 间隔生效、失败 `lastError` 后继续、持续失败保留 `lastError`、开始前/等待中 stop 返回 `null` 且快速退出（<900ms 远小于 3000ms）、`timeoutMs<0`/`pollMs<=0` 抛 `IllegalArgumentException`、poll 异常传播且 stats 更新、`timeoutMs=0` 单次探测、stats 复用重置；`:app` 脚本桥未开启服务时 17 个公开 API 可见、三个 wait API 合法参数抛 `NOT_CONNECTED`，非法 `timeoutMs`/`pollMs`/`region`/`color`/`threshold`/偏移/`algorithm` 均复用既有错误码可观测；开启服务后真实详情页纯色块 `waitColor`/`waitMultiColor` 命中 `(18,202)` score=1.0，真实“返回”按钮模板 `waitImage` 命中 `(60,2565)` score=0.9986（默认 NCC@0.90），稳定/扩展字段与 `wait` 统计（`outcome/hit/timedOut/stopped/pollCount/elapsedMs/timeoutMs/pollMs/lastError`）齐全；超时返回 `null` 且日志记录轮询次数/耗时/超时/间隔/lastError；`timeoutMs=0` 单次探测；同为 900ms 超时 `pollMs=50` 轮询 3 次、`pollMs=800` 仅 1 次，轮询间隔生效；模板路径穿越/缺失、`threshold` 越界、偏移 >8、负 `timeoutMs` 等失败路径可观测；点击“停止脚本”后 `timeoutMs=8000` 的等待在 1.76s 内以 `ScriptStoppedException` 结束、日志 `outcome=stopped`/`elapsedMs≈1798` 远小于超时；关闭服务并清理后恢复空态；无崩溃；证据见 `docs/evidence/app-T26-真机验收.txt`、`docs/evidence/app-T26-manifest-check.txt`、`docs/evidence/app-T26-*.png` |
| T31 `exists()` / `waitExist()` 节点存在与等待（M3） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、`core-script` 边界未改动、无 OpenCV/新依赖；`core-a11y` 正式 `NodeExistsResult`/`AccessibilityNodeSelector.exists` 接口落地，`ScriptHost` 复用 `WaitEngine.waitFor` 与 stop 信号、公开/内部白名单同步；未开启服务 `exists`/`waitExist` 任意选择器均先抛 `NOT_CONNECTED`；开启服务后 `exists` 命中 `true`/未命中 `false`（不抛 `NODE_NOT_FOUND`），空选择器 `EMPTY_SELECTOR`、非法字段 `INVALID_SELECTOR`、非法选项 `INVALID_ARGUMENT`，`findNodes` 未命中仍 `NODE_NOT_FOUND` 可区分；`waitExist` 命中返回节点（`handleId=1`、含 `.refresh/.click/.isStale=false`）与 `wait` 统计 `outcome=hit pollCount=1`，options 对象形式命中；`timeoutMs=400` 超时返回 `null`（约 402ms）、`pollMs=100`/`300` 轮询次数 4/2、日志 `outcome=timeout lastError=none`；非法 `timeoutMs`/`pollMs` 均 `INVALID_ARGUMENT`；点击“停止脚本”后 `timeoutMs=8000` 的等待在 1.76s 内结束（`outcome=stopped pollCount=18 elapsedMs=1825.5`）；关闭服务并清理后恢复空态；无崩溃；证据见 `docs/evidence/app-T31-真机验收.txt`、`docs/evidence/app-T31-manifest-check.txt`、`docs/evidence/app-T31-*.png` |
| T32 节点 `.click()` / `.setText()`（M3） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、`core-script` 边界未改动、无 OpenCV/新依赖；`core-a11y` 正式 `NodeActionResult`/`click`/`setText` 与 `NODE_ACTION_FAILED`/`NODE_NOT_EDITABLE` 错误码、节点快照 `editable` 字段落地，`ScriptHost` prelude/绑定/白名单同步；未开启服务 `findNodes` 仍 `NOT_CONNECTED`；开启服务后跨应用真实节点：旧 ScriptLite handle 因活动窗口变化 `click()`/`setText()` 均 `NODE_STALE`、`isStale()=true`；设置页蓝牙 `dashboard_tile` 节点 `.click()` 走 `performAction` 成功并真实跳转蓝牙页，“向上导航”节点 `click()` 返回设置根页；可编辑 `AutoCompleteTextView` 节点 `editable=true`，`setText('ScriptLiteT32')` 走 `performAction` 打开搜索结果页且文本更新、`refresh()` 一致/节点存活，再次 `setText('T32-OK')` 更新成功；不可点击 `SearchView` 节点 `.click()` 失败后按 bounds 中心坐标回退成功（`method=gesture_click fallback=true fallbackReason=performAction(ACTION_CLICK) 返回 false`）；不可编辑节点 `.setText()` 抛 `NODE_NOT_EDITABLE`（原因含 `editable=false/enabled/className`）；缺参/数字/null/非法 handleId 的 `click`/`setText` 均 `INVALID_ARGUMENT`；运行中清空无障碍服务真实断开后 `waitExist` 超时返回 `null`、已持有 handle 的 `click()`/`setText()` 均抛 `NOT_CONNECTED` 并记录 node action failure；关闭服务并清理后恢复空态；无崩溃；证据见 `docs/evidence/app-T32-真机验收.txt`、`docs/evidence/app-T32-manifest-check.txt`、`docs/evidence/app-T32-*.png` |
| T42 `sleep(ms)` 可中断（M2/M3） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、`core-script` 边界未改动、无 OpenCV/新依赖；`core-image` 正式 `WaitEngine.sleepInterruptible`/`validateSleepMs`/`MAX_SLEEP_MS=3600000` 复用 `waitFor` 同一 50ms 分片 `sleepInterruptibly`（不另写睡眠/轮询循环），`ScriptHost` 新增 `sleep(ms)` 绑定与 `__sl_sleep`、同步公开白名单为 20 项、`end()` 清除 stop 信号且未直接使用 `Thread.sleep`；未开启无障碍服务时 `sleep` 仍正常到点返回（`sleep(220)` 脚本观测 222ms、宿主 `outcome=done elapsedMs=220.5`、返回 `undefined`，不报 `NOT_CONNECTED`）；开启服务后 `sleep(0)` 立即返回（宿主 `elapsedMs=0.0`）、`sleep(600)` 到点返回（脚本观测 603ms、宿主 `elapsedMs=601.5`）、返回值均为 `undefined`；缺失/null/字符串/小数/布尔/NaN/Infinity/对象 11 类非法参数全部 `INVALID_ARGUMENT`（`ms 需要有限整数`），`-1` 与 `3600001`/`1e15` 明确拒绝（负数/上限 3600000ms），错误不中断脚本；点击“停止脚本”快速打断 `sleep(8000)`，宿主日志 `outcome=stopped elapsedMs=1854.8`（UI 点击后 1.78s 内完成读取，远小于 8000ms），停止后无延迟日志/后台输出；再次执行新脚本时 stop 状态重置，`sleep(250)` 正常到点返回（脚本观测 252ms、宿主 `elapsedMs=250.8`），未被旧 stop 打断；关闭服务并清理后脚本页/模板页恢复空态；已安装版本 `0.2.0-alpha`；`logcat -b crash` 无本应用 FATAL；证据见 `docs/evidence/app-T42-真机验收.txt`、`docs/evidence/app-T42-manifest-check.txt`、`docs/evidence/app-T42-*.png` |
| T54 统一阻塞 API 中断机制（M3） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、无自检页/OpenCV/新依赖、跨模块依赖未变化、20 项公开 API 不变；18 个阻塞 API 逐项停止响应均 < 2000ms 且为 `ScriptStoppedException`（sleep=27ms, waitColor=2ms, waitMultiColor=2ms, waitImage=14ms, waitExist=38ms, capture=58ms, findImage=8ms, findColor=4ms, findMultiColor=3ms, findNodes=4ms, exists=7ms, refreshNode=3ms, isNodeStale=6ms, node.click=26ms, node.setText=2ms, click=7ms, swipe=46ms, longPress=52ms）；重复 stop 显示 `stop 请求 2 次，响应耗时 21ms` 且 `sleep outcome=stopped` 仅 1 条；结束后 stop 提示 `未在执行（忽略停止请求）` 并保留日志；stop 后重跑 `sleep(250)` 正常 `outcome=done`（`rerunDone=251 ret=undefined`）；关闭服务清理后恢复空态、`logcat -b crash` 无本应用 FATAL；证据见 `docs/evidence/app-T54-真机验收.txt`、`docs/evidence/app-T54-manifest-check.txt`、`docs/evidence/app-T54-*.png` |
| T55 日志回传与错误堆栈（M3） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、20 项公开 API 不变、无自检页/OpenCV/新依赖；`ScriptLog.kt` 提供 INFO/WARN/ERROR、`[HH:mm:ss.SSS][LEVEL]` 时间戳与有界缓冲（2000 行/512KiB/单条 4096 字符、省略/截断计数、`clear`/`snapshot`）；实时日志在脚本结束前即读到 `rt-1`/`rt-2`，完成顺序 `rt-1,rt-2,rt-end`、级别 INFO、时间戳 14:21:22.313→14:21:34.319 单调不减；运行中清空立即显示“（已清空）”且旧日志不复活；异常状态展示 `ScriptEvaluationException` 文件 `t55-error.js` 行 5 列 4 与完整堆栈，日志保留 `err-before` 并含 WARN `sleep outcome=invalid` 与 ERROR 摘要（file/line/column/stack）；2300 条日志保留最新 2000 条（`big-300..big-2299`）并显示省略最旧 300 条；6000+ 字符单条截断为 4106 字符并显示“1 条超长日志已截断”，后续 `long=done` 保留；关闭服务清理后恢复空态、`logcat -b crash` 无本应用 FATAL；证据见 `docs/evidence/app-T55-真机验收.txt`、`docs/evidence/app-T55-manifest-check.txt`、`docs/evidence/app-T55-*.png` |
| T60/T62/T65 脚本 CRUD / 脚本列表删除 / 模板删除（M3） | 真机 **PASS**（ONEPLUS A5010 / Android 10 API 29，1080x2160，`RESULT: ALL PASS`）：只安装 `:app` debug APK；`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptEditorActivity`/`ScriptDetailActivity` 等 `exported=false`、20 项公开 API 不变、无自检页/OpenCV/新依赖；脚本空态 → 新建 `new_script.js` 落盘并刷新 → 重名新建自动追加 `new_script_2.js` → `../evil.js`/`sub/dir.js` 路径穿越拒绝且两套存储根目录无越界文件 → 重命名 `renamed.js` 旧文件消失/新文件存在 → 保存后磁盘内容逐字符 `var a = 1` → 取消删除保留文件、确认删除后磁盘消失并显示“已删除：renamed.js”、删完恢复空态 → 注入 `t60-del.png` 模板删除取消/确认后磁盘消失并恢复模板空态；清理/崩溃日志无 FATAL；证据见 `docs/evidence/app-T60-真机验收.txt`、`docs/evidence/app-T60-manifest-check.txt`、`docs/evidence/app-T60-*.png` |
| T61/T63/T64 WebView 编辑器 + 运行/停止/日志联动（M3） | 真机 **PASS**（ONEPLUS A5010 / Android 10 API 29，1080x2160，`RESULT: ALL PASS`）：只安装 `:app` debug APK；Manifest/权限/安全设置核对通过；新建 `t61-edit.js` 经 WebView `<textarea>` 输入保存后磁盘内容逐字符一致；列表“编辑”重开显示“已打开（9 字符）”、追加保存为 `var a = 12`；打开 `t61-open.js` 追加保存为 `var open = 23`；语法高亮截图；重名重命名/路径穿越保存错误提示且不覆盖；`t61-run.js`“保存并运行”自动进入 `ScriptDetailActivity` 执行完成并从既有日志面板读到 `[INFO] 123`（不新增第二套日志）；详情页“编辑脚本”返回编辑器加载；清理恢复空态、崩溃日志无 FATAL；证据见 `docs/evidence/app-T61-真机验收.txt`、`docs/evidence/app-T61-manifest-check.txt`、`docs/evidence/app-T61-*.png` |
| T84 验收回归与使用文档（MVP 0.4.0 收口） | 真机 **PASS**（HONOR PPG-AN00 / Android 17 API 37，1264x2800，`RESULT: ALL PASS`）：只安装 `:app` debug APK；版本 `0.4.0`/`versionCode=2`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、内部 Activity `exported=false`；25 项公开 API（新增 `text`/`id`/`desc`/`className`/`stop`）与 `__sl_stop` 白名单同步；无障碍未开启全部新 API 明确 `NOT_CONNECTED` 并正常收尾；选择器链 `.text/.id/.desc/.className` + `.exists()/.waitExist()/.click()/.setText()`、节点 `.exists()/.waitExist()/.click()/.setText()`、未命中 `NODE_NOT_FOUND`、不可编辑 `NODE_NOT_EDITABLE`；六类图色/等待命中对象 `.click()` 真实点击“清空日志”按钮生效（findImage/waitImage/findColor/waitColor/findMultiColor/waitMultiColor）；跨应用系统设置 `id/desc/text` 选择器点击/输入与旧句柄 `NODE_STALE`；全局 `stop()` 立即以 `ScriptStoppedException` 收尾且重跑重置；模板详情“分辨率提示”展示模板尺寸 `1092×123` 与当前设备屏幕 `1264×2800`（`app-T84-resolution-hint.png`）；清理恢复初始状态、`logcat -b crash` 无本应用 FATAL；T00 §8 10/10、TC-IMG-01..12、TC-API-01..08、TC-E2E-01..08、TC-PERF-01..05 逐项 PASS（`docs/evidence/app-T84-回归清单.md`）；JVM 全量 `./gradlew test` 57/57 PASS；WBS 45/45 ✅、M3/M4 达标；APK 9,271,106 字节 sha256 `d343a156a6220cc9545722dd2f6b54544063c8db9a8b62458a8747e82aa49848`；证据见 `docs/evidence/app-T84-真机验收.txt`、`app-T84-manifest-check.txt`、`app-T84-回归清单.md`、`app-T84-*.png` |

原始真机数据已归档：

- `spikes/quickjs-demo/results/spike-quickjs-result.json`
- `spikes/template-demo/results/spike-template-result.json`
- `spikes/template-demo/results/spike-template-details.csv`
- `spikes/template-demo/results/spike-template-summary.md`
- `spikes/e2e-demo/results/e2e-result.json`

## 目录结构

```
ScriptLite/
├── app/                          # 产品入口：com.scriptlite.app（T01 骨架 + T02 隐私说明 + T03 四页导航 + T25 产品自检链路 + T27 性能与区域约束 + 阶段 B 完整自检链路 + Phase-L 脚本/模板列表与详情 + T28 模板 SAF 导入 + T29 应用内裁剪 + T24 findMultiColor 脚本绑定 + T30 节点选择器/句柄脚本接入 + T53 脚本沙箱/白名单 + T26 waitColor/waitMultiColor/waitImage 等待绑定与停止脚本入口 + T31 exists/waitExist + T32 节点 click/setText + T42 可中断 sleep(ms) + T54 统一阻塞中断/重复 stop/结束后 stop 可观测 + T55 结构化日志/实时日志面板/清空/错误堆栈/大日志上限 + T60 脚本 CRUD/ScriptStore + T61 WebView 编辑器/ScriptEditorActivity + T62 脚本列表新建/编辑/删除/空态 + T63/T64 编辑器保存并运行接入详情页统一运行停止与既有日志面板 + T65 模板删除 + T70 OverlayPermission 权限引导/首页详情关于页状态刷新 + T71 FloatingController 悬浮控制条状态/停止/关闭/拖动/权限撤销监听 + T70/T71 截图能力 Android 11+ 边界提示）
│   ├── check_manifest.sh         # :app APK/merged manifest/权限核对（输出 docs/evidence/app-T25-manifest-check.txt）
│   └── check_manifest_t27.sh     # :app T27 Manifest/权限核对（输出 docs/evidence/app-T27-manifest-check.txt）
├── core-a11y/                    # T10 正式无障碍服务配置/状态/事件策略/异常路径 + T20 正式截图封装 + T21 截图缓存 + T11/T12/T13/T14 正式 API + T30 正式节点选择器/句柄 + T31 exists/waitExist + T32 节点 click/setText + T54 节点遍历/操作/手势回退 stop 检查（INTERRUPTED）
├── core-image/                   # 正式图像模块：PixelBuffer/Rgba 像素访问层 + ColorMatcher 找色 + MultiColorMatcher 多点找色 + ImageMatcher 找图 + WaitEngine 等待轮询（T26）+ T42 sleepInterruptible/validateSleepMs + T54 awaitInterruptible 统一 50ms 停止检查（匹配循环 stopRequested）+ GrayImage + 自实现 NCC/SAD（默认 NCC + 0.90）
├── core-script/                  # 正式脚本模块：quickjs-kt 1.1.4 封装 + 类型化异常 + T53 引擎层 API 白名单/沙箱封存 + T54 首次 stop 时间戳/重复 stop 幂等/每次求值重置
├── feature-editor/               # T61 编辑器本地页面资源：assets/editor.html（WebView `<textarea>` + JS 语法高亮叠层 + ScriptBridge）+ EditorAssets 加载入口
├── spikes/
│   ├── quickjs-demo/             # Spike 1 可运行 demo（withQjs / baseline 两个 flavor）
│   ├── template-demo/            # Spike 2 可运行 demo + 基准代码 + 素材 + 生成工具
│   ├── e2e-demo/                 # 最小集成门槛 demo（无障碍 + 找图 + 脚本）
│   ├── t10-demo/                 # T10 真机验收 demo + verify_t10.py（仅验证用，不依赖 app）
│   ├── t20-demo/                 # T20 截图封装真机验收 demo + verify_t20.py + check_manifest.sh（仅验证用，不依赖 app）
│   ├── t21-demo/                 # T21 截图缓存真机验收 demo + verify_t21.py + check_manifest.sh（仅验证用，不依赖 app）
│   ├── t22-demo/                 # T22 图像转换与像素访问层真机验收 demo + verify_t22.py + check_manifest.sh（仅验证用，不依赖 app）
│   ├── t23-demo/                 # T23 findColor() 区域+阈值真机验收 demo + verify_t23.py + check_manifest.sh（仅验证用，不依赖 app）
│   ├── t25-demo/                 # T25 findImage() 模板匹配产品接入真机验收 demo + verify_t25.py + check_manifest.sh（仅验证用，不依赖 app）
├── scripts/
│   ├── verify_app_t25.py         # :app T25 产品接入真机验收脚本（安装 :app debug APK，JSON 断言 RESULT: ALL PASS）
│   ├── verify_app_t27.py         # :app T27 性能与区域约束真机验收脚本（JSON 断言 + 自动生成可复现性能报告）
│   ├── verify_app_stageB.py      # :app 阶段 B 完整自检真机验收脚本（T11/T12/T13/T14 + core-script，JSON 断言 RESULT: ALL PASS）
│   ├── verify_app_M2.py          # :app Phase-L 真机验收脚本（脚本页/模板页真实列表骨架 + 版本核对，输出 RESULT: ALL PASS）
│   ├── verify_app_M3.py          # :app Phase-C 真机验收脚本（脚本执行 + 模板匹配 + 无障碍能力调用链）
│   ├── verify_app_T28.py         # :app T28 真机验收脚本（SAF 外部导入 PNG 到 templates/）
│   ├── verify_app_T29.py         # :app T29 真机验收脚本（应用内单矩形裁剪保存 PNG + findImage 可加载）
│   ├── verify_app_T24.py         # :app T24 真机验收脚本（core-image 真机探针 + findMultiColor 脚本链路）
│   ├── verify_app_T30.py         # :app T30 真机验收脚本（正式节点选择器 + 节点句柄/失效路径）
│   ├── verify_app_T53.py         # :app T53 真机验收脚本（沙箱白名单/文件网络拦截/违规可观测）
│   ├── verify_app_T26.py         # :app T26 真机验收脚本（WaitEngine 探针 + waitColor/waitMultiColor/waitImage 轮询/超时/stop）
│   ├── verify_app_T31.py         # :app T31 真机验收脚本（exists/waitExist 节点存在与等待）
│   ├── verify_app_T32.py         # :app T32 真机验收脚本（节点 click/setText、坐标回退、跨应用真节点）
│   ├── verify_app_T42.py         # :app T42 真机验收脚本（可中断 sleep(ms)、参数校验、未连接/stop/脚本结束行为）
│   ├── verify_app_T54.py         # :app T54 真机验收脚本（18 个阻塞 API 停止响应、重复 stop、结束后 stop、stop 后重跑）
│   ├── verify_app_T55.py         # :app T55 真机验收脚本（日志级别/时间戳/顺序、实时面板、清空、异常堆栈、大日志上限）
│   ├── verify_app_T60.py         # :app T60/T62/T65 真机验收脚本（脚本 CRUD/原子写/路径穿越/删除刷新空态、模板删除）
│   ├── verify_app_T61.py         # :app T61 真机验收脚本（WebView 编辑器新建/打开/保存、语法高亮、错误提示、保存并运行日志联动）
│   ├── verify_app_T70.py         # :app T70 真机验收脚本（悬浮窗权限引导/系统设置跳转/未授权运行提示、截图能力 Android 11+ 边界）
│   ├── verify_app_T71.py         # :app T71 真机验收脚本（悬浮控制条运行/拖动/完成/关闭/停止/权限撤销与详情页状态一致）
│   ├── verify_app_T81.py         # :app T81 真机验收脚本（普通 App 节点场景：系统设置 + Honor 计算器）
│   ├── verify_app_T82.py         # :app T82 真机验收脚本（2D 游戏 Canvas 场景裁剪模板 → 找图 → 点击得分变化）
│   ├── verify_app_T83.py         # :app T83 真机验收脚本（异常/中断/权限/无网络/沙箱/API<30 证据）
│   ├── verify_app_T84.py         # :app T84 最终验收脚本（0.4.0 Manifest/25 API/选择器/命中 .click()/stop/分辨率提示/清理）
│   ├── t24_core_probe/           # T24 core-image 真机 Java 探针（app_process 直接加载 core-image 类，不新增自检页/APK）
│   ├── t26_core_probe/           # T26 core-image WaitEngine 真机 Java 探针（app_process 直接加载 core-image 类，不新增自检页/APK）
│   └── run_verify.sh             # 验收运行包装器：只有 RESULT: ALL PASS 才原子替换证据文件
├── docs/                         # 需求、技术方案、WBS、验证文档、下一里程碑任务清单、使用说明（ScriptLite使用说明.md）、evidence/ 真机验收证据（含 app-T84-回归清单.md）
├── SPIKE-quickjs-result.md
├── SPIKE-template-matching-result.md
├── gradle/libs.versions.toml     # 版本目录（AGP/Kotlin/依赖版本单一来源）
├── settings.gradle.kts
├── build.gradle.kts
└── gradle/wrapper/
```

### 模块依赖

- `app → core-a11y、core-image、core-script、feature-editor`（另使用版本目录既有 `kotlinx-coroutines-android` 提供 `QuickJsScriptEngine` suspend API 的 Main dispatcher）
- `feature-editor → core-image、core-script`
- `core-script → core-image`；`core-script` 内部依赖 `quickjs-kt 1.1.4`（不向调用方暴露 quickjs 类型）
- `:spikes:e2e-demo → core-a11y、core-image、core-script`（仅验证用，不被 `app` 依赖）
- `:spikes:t10-demo → core-a11y`（仅 T10 真机验收用，不被 `app` 依赖；不申请任何 uses-permission）
- `:spikes:t20-demo → core-a11y`（仅 T20 真机验收用，不被 `app` 依赖；不申请任何 uses-permission）
- `:spikes:t21-demo → core-a11y`（仅 T21 真机验收用，不被 `app` 依赖；不申请任何 uses-permission）
- `:spikes:t22-demo → core-image、core-a11y`（仅 T22 真机验收用，不被 `app` 依赖；不申请任何 uses-permission）
- `:spikes:t23-demo → core-image、core-a11y`（仅 T23 真机验收用，不被 `app` 依赖；不申请任何 uses-permission）
- `:spikes:t25-demo → core-image、core-a11y`（仅 T25 真机验收用，不被 `app` 依赖；不申请任何 uses-permission）
- `:spikes:quickjs-demo`、`:spikes:template-demo` **不被 `app` 依赖**，Spike 代码未进入产品模块
- 产品代码包名 `com.scriptlite.app`；`minSdk 29`（2026-12-29 经用户授权由 30 下调，用于兼容 Android 10 / API 29 真机验收设备 ONEPLUS A5010；截图能力仍要求 Android 11+）、`targetSdk 34`、`compileSdk 35`

### Manifest 约束

- `app/src/main/AndroidManifest.xml` 只声明：
  - `android.permission.SYSTEM_ALERT_WINDOW`
  - 无障碍服务 `com.scriptlite.a11y.ScriptAccessibilityService`（`BIND_ACCESSIBILITY_SERVICE` 权限保护，`exported=false`）
  - 内部页面 `PrivacyActivity` / `ProductCheckActivity` / `T27Activity` / `StageBActivity` / `ScriptDetailActivity` / `ScriptEditorActivity` / `TemplateCropActivity` 等均 `exported=false`（仅应用内部启动）
- **不声明 `INTERNET`**；两个 Spike demo、e2e-demo、t10-demo、t20-demo、t21-demo、t22-demo、t23-demo 与 t25-demo 的 Manifest 同样不声明 `INTERNET`（e2e-demo、t10-demo、t20-demo、t21-demo、t22-demo、t23-demo 与 t25-demo 不申请任何 `uses-permission`）
- 可用如下命令核对 merged manifest / APK 权限：

```bash
BT=~/Android/Sdk/build-tools/34.0.0
$BT/aapt2 dump badging app/build/outputs/apk/debug/app-debug.apk | grep uses-permission
rg -n "uses-permission|INTERNET" app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
# 或一次生成 :app 核对证据：
bash app/check_manifest.sh   # → docs/evidence/app-T25-manifest-check.txt
bash app/check_manifest_t27.sh   # → docs/evidence/app-T27-manifest-check.txt
```

## 工具链

| 项 | 版本 / 说明 |
|---|---|
| JDK | 构建使用 JDK 21（本机 `/home/laoban/Downloads/jdk21`；系统默认 `java` 可能为其他版本，命令中显式指定 `JAVA_HOME`）；`jvmTarget=17` |
| Gradle Wrapper | `8.11.1`（`gradle/wrapper/gradle-wrapper.properties` 使用 Tencent 镜像；如网络可直连官方可改回 `services.gradle.org`） |
| Android Gradle Plugin | `8.10.1`（`gradle/libs.versions.toml`） |
| Kotlin | `2.4.21`（`gradle/libs.versions.toml`） |
| Android SDK | `/home/laoban/Android/Sdk`（`local.properties` 中 `sdk.dir`，该文件不入库） |
| quickjs-kt | `io.github.dokar3:quickjs-kt:1.1.4`（`gradle/libs.versions.toml`；`core-script` 与 quickjs-demo `withQjs` 使用） |
| kotlinx-coroutines | `1.11.0`（`gradle/libs.versions.toml`） |
| Python（仅素材再生成） | Pillow + numpy，见 `spikes/template-demo/tools/requirements.txt` |

> 版本统一说明：AGP、Kotlin、quickjs-kt、coroutines 统一由 `gradle/libs.versions.toml` 管理，所有模块（含 spikes）通过 `alias(libs.plugins.*)` / `libs.*` 引用，无模块级版本覆盖；Gradle 版本只由 wrapper properties 维护。
>
> **兼容性注意（已记录，2026-12-21 确认维持当前组合）**：Kotlin 2.4.21 对 Gradle 8.11.1 构建时会打印 `Deprecated Gradle Version` 告警（`The used Gradle version (Gradle 8.11.1) is deprecated and will not be supported in future Kotlin Gradle Plugin releases.`）；当前可正常构建和真机运行，外部团队 CI 基线暂不作为本里程碑阻塞项。
>
> **后续升级路径**：不要只升级单个组件，需同步升级 **Gradle wrapper（`gradle/wrapper/gradle-wrapper.properties`）+ AGP（`gradle/libs.versions.toml`）**，然后全量回归：① 全部模块构建（`:app`、`:spikes:*`）与 version catalog 解析；② Manifest/权限检查（仍仅 `SYSTEM_ALERT_WINDOW` + 无障碍服务，无 `INTERNET`）；③ Spike 1/2 关键结果、E2E gate 与 T02/T03/T10 真机验收复跑。原计划 Gradle 8.14.3 / AGP 8.13.2 因网络无法稳定下载而未采用；后续网络条件允许时按上述路径升级，并同步更新本说明与 `docs/下一里程碑任务清单.md`。

## 构建

```bash
# 产品骨架 + 正式模块 + 验证 demo
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew \
  :app:assembleDebug \
  :spikes:e2e-demo:assembleDebug \
  :spikes:t10-demo:assembleDebug \
  :spikes:t20-demo:assembleDebug \
  :spikes:quickjs-demo:assembleWithQjsDebug \
  :spikes:quickjs-demo:assembleWithQjsRelease \
  :spikes:quickjs-demo:assembleBaselineRelease \
  :spikes:template-demo:assembleRelease
```

生成的 APK：

- `app/build/outputs/apk/debug/app-debug.apk`
- `spikes/e2e-demo/build/outputs/apk/debug/e2e-demo-debug.apk`
- `spikes/t10-demo/build/outputs/apk/debug/t10-demo-debug.apk`
- `spikes/t20-demo/build/outputs/apk/debug/t20-demo-debug.apk`
- `spikes/quickjs-demo/build/outputs/apk/withQjs/release/quickjs-demo-withQjs-release.apk`
- `spikes/quickjs-demo/build/outputs/apk/baseline/release/quickjs-demo-baseline-release.apk`
- `spikes/template-demo/build/outputs/apk/release/template-demo-release.apk`

两个 Spike 的 release 构建使用 debug keystore 签名以便 `adb install`，但 `isDebuggable=false`，用于真机性能/体积测量。

## 正式模块用法

### core-image：默认 NCC + threshold 0.90

```kotlin
// 同一模板反复查找时缓存 PreparedTemplate
val prepared = TemplateMatcher.prepare(templateBitmap)
val match = TemplateMatcher.findImage(
    prepared = prepared,
    source = screenshotBitmap,
    region = Rect(0, 0, 1080, 1200), // region 必填；超出截图部分自动裁剪
    config = TemplateMatchConfig(),  // 默认 TemplateAlgorithm.NCC, threshold = 0.90f
)
// match != null 时：match.x / match.y 为源截图绝对坐标（已含 region 偏移），match.score 为 Float
// 可配置示例：TemplateMatchConfig(algorithm = TemplateAlgorithm.SAD, threshold = 0.95f)
```

- 算法实现来自 Spike 2 验证过的「由粗到精金字塔 + 最细层全像素精确校验」，未引入 OpenCV。
- 纯色/平坦模板（NCC 方差为 0）返回 `null`；模板大于搜索区域返回 `null`；非法 threshold 或空 region 抛 `IllegalArgumentException`。
- 预计算模板金字塔由 `prepare()` 完成，不计入单次查找。

### core-image：PixelBuffer / RGBA 像素访问层（T22）

```kotlin
// 拷贝语义：一次 getPixels 复制到自有 IntArray，不持有 Bitmap（源 Bitmap 之后 recycle 不影响）
val pixels: PixelBuffer = PixelBuffer.fromBitmap(screenshotBitmap, Rect(0, 0, 1080, 1200))
val argb: Int = pixels.argbAt(x, y)   // 0xAARRGGBB，越界抛 IndexOutOfBoundsException
val rgb: Int = pixels.rgbAt(x, y)     // 0xRRGGBB
val rgba: Rgba = pixels.rgbaAt(x, y)  // r/g/b/a 各 0..255
val gray: GrayImage = pixels.toGrayImage(Rect(100, 200, 300, 400)) // 只转换区域，与 GrayImages.fromBitmap 一致
val crop: PixelBuffer = pixels.crop(Rect(100, 200, 300, 400))      // 自有副本
pixels.release()                      // 幂等；之后访问/转换抛 IllegalStateException

// 零拷贝借用：引用调用方 IntArray（调用方保证使用期间不被修改），release() 不改原数组
val wrapped = PixelBuffer.wrap(width, height, existingIntArray, stride = width)

// T21 缓存帧 → 像素层：按 frame.generation 复用，同一帧只全量拷贝一次
ScreenshotCache.get(forceRefresh = false) { result ->
    if (result is ScreenshotCacheResult.Frame) {
        val frame = result.frame
        val pixels = pixelCache.acquire(frame.generation, frame.bitmap) // 同 generation 直接复用
        // 同帧内多次读取/找色/找图不再拷贝；跨帧长期持有请用 pixels.copy()
    }
}
```

- 布局：`PixelBuffer` 为 ARGB_8888（`0xAARRGGBB`，A/R/G/B 各 8 位，4 通道/4 字节），`stride` 以**像素**为单位（`stride >= width`，支持行尾 padding，下标 `y * stride + x`）；`GrayImage` 为单通道 8-bit 紧凑布局（步长 = width）。
- 边界：单像素越界抛 `IndexOutOfBoundsException`；`getPixels` 严格边界（越界/容量不足/`destStride < width` 抛 `IllegalArgumentException`）；`clipRegion`/`crop`/`toGrayImage`/`toBitmap` 的 region 自动裁剪到图像边界，空或完全越界抛 `IllegalArgumentException`。
- 所有权：`fromBitmap/fromPixels/crop/fromGray/copy` 为拷贝语义（`isOwned=true`）；`wrap` 为借用语义（`isOwned=false`）；任何 `PixelBuffer` 不持有也不 recycle Bitmap；`toBitmap()` 返回的新 Bitmap 由调用方 `recycle()`；`release()` 后拒绝访问；`PixelBufferCache` 在换代/失效时自动释放旧 buffer。
- 模板匹配：`TemplateMatcher.prepare(PixelBuffer)` 与 `TemplateMatcher.findImage(prepared, source: PixelBuffer, region, ...)` 重载只把 region 转灰度，坐标/分数语义与 Bitmap 重载一致（T25 接入用）。

### core-image：找色 `ColorMatcher`（T23）

```kotlin
// 默认：每通道容差 threshold=10；region 必填并自动裁剪到图像边界；返回源图绝对坐标
val stats = ColorSearchStats()
val hit: MatchPoint? = ColorMatcher.findColor(
    buffer = pixels,              // T22 PixelBuffer（直接读内部数组，不复制整图、跳过行尾 padding）
    color = 0x7A1FA2,             // 仅比较 RGB，alpha 忽略
    region = Rect(60, 232, 460, 532),
    threshold = 10,               // 每通道 |ΔR|,|ΔG|,|ΔB| <= threshold（0..255，边界包含）
    stats = stats,                // elapsedMs / scannedPixels / hitCount / searchedRegion / parameterError
)
// 未找到返回 null；命中 hit.x/hit.y 为源 PixelBuffer 绝对坐标，hit.score ∈ [0,1]（1 为完全相同）

// 其他阈值语义（切换算法时显式传对应量纲的 threshold）
val euclid = ColorMatcher.findColor(
    pixels, 0x7A1FA2, region,
    ColorMatchConfig(ColorMatchAlgorithm.EUCLIDEAN_DISTANCE, 30.0), // RGB 欧氏距离 <= 30（0..441.673）
)
val similar = ColorMatcher.findColor(
    pixels, 0x7A1FA2, region,
    ColorMatchConfig(ColorMatchAlgorithm.SIMILARITY_PERCENT, 90.0), // 相似度 >= 90%（0..100，100 仅精确）
)

// 多结果扩展：行优先返回全部命中；maxResults 默认 1000，0 表示不限制（仍受单次扫描上限保护）
val all: List<MatchPoint> = ColorMatcher.findAllColors(pixels, 0x7A1FA2, region, threshold = 0, maxResults = 100)
```

- 阈值语义：`CHANNEL_TOLERANCE`（默认）每通道容差 `<= threshold`；`EUCLIDEAN_DISTANCE` RGB 欧氏距离 `<= threshold`；`SIMILARITY_PERCENT` 相似度百分比 `>= threshold`；均边界包含，`threshold` 越界/NaN/Infinity 抛 `IllegalArgumentException`。
- 坐标/返回：扫描顺序行优先（从上到下、每行从左到右）；`findColor` 返回首个命中，未找到返回 `null`；`findAllColors` 未找到返回空列表；`x/y` 为源图绝对坐标。
- 区域/边界：`region` 为空或完全越界抛 `IllegalArgumentException`；已释放 `PixelBuffer` 抛 `IllegalStateException`；`stats.parameterError` 与异常消息一致，便于日志记录。
- 复用/性能：与 T21/T22 配合时同一缓存帧经 `PixelBufferCache` 只做一次全量拷贝；`matches` / `similarityScore` 供 T24 偏移点校验与 T27 日志复用。
- T27 区域约束：`findColor`/`findAllColors` 新增可选 `limits: RegionLimitConfig = RegionLimitConfig()`（默认最小区域 1x1、单次扫描上限 1,000,000 像素）；裁剪后超限直接拒绝，抛 `IllegalArgumentException` 并写入 `ColorSearchStats.parameterError`、`rejected=true`、`scannedPixels=0`；`findAllColors` 达到 `maxResults` 提前结束并记录 `resultLimitReached=true`（`maxResults=0` 不限，`<0` 抛异常）；`ColorSearchStats` 新增 `maxScanPixels`/`maxResults`/`resultLimitReached`/`rejected`。

### core-image：找图 `ImageMatcher`（T25）

```kotlin
// 模板预处理一次即可复用（不持有源 Bitmap/PixelBuffer）
val prepared = ImageMatcher.prepare(templateBitmap) // 或 ImageMatcher.prepare(templatePixelBuffer)

val stats = ImageSearchStats()
val match: ImageMatch? = ImageMatcher.findImage(
    prepared = prepared,
    source = pixels,              // T22 PixelBuffer（配合 PixelBufferCache 同帧只全量拷贝一次）
    region = Rect(60, 503, 228, 641), // region 必填；越界自动裁剪
    config = TemplateMatchConfig(),   // 默认 NCC + threshold 0.90f；可配 SAD / 阈值
    stats = stats,                // elapsedMs / searchedRegion / searchedPixels / templateWidth/Height /
                                  // hitCount / bestScore / algorithm / threshold / 金字塔计数 / parameterError
)
// 命中：match.x / match.y 为模板左上角在源 PixelBuffer 中的绝对坐标（已含 region 偏移），
//       match.score ∈ [0,1]，match.width / match.height 为模板尺寸
// 未命中（含模板大于 region、NCC 平坦模板）返回 null

// 一次性便捷重载（每次重新 prepare，计时不含模板预处理）
val quick = ImageMatcher.findImage(pixels, templateBitmap, region)
```

- 默认算法/阈值保持 Spike 2 标定：`NCC` + `0.90f`；`TemplateMatchConfig` 可配置算法与阈值。
- 失败路径：region 为空/完全越界、模板未 prepare（传 `null`）、非法 threshold（越界/NaN/Infinity）抛 `IllegalArgumentException`；已释放 `PixelBuffer` 抛 `IllegalStateException`；失败原因同步写入 `stats.parameterError`，失败时 `searchedRegion=null`、`searchedPixels=0`、`hitCount=0`。
- 坐标语义与 T23 `ColorMatcher.findColor` 一致（源图绝对坐标、0..1 分数、未命中 `null`）；只将裁剪后的 region 转灰度，不复制整图 RGB。
- T27 区域约束：`findImage` 所有重载新增可选 `limits: RegionLimitConfig = RegionLimitConfig()`（默认最小区域 1x1、单次扫描上限 1,000,000 像素）；裁剪后小于最小区域或超过扫描上限直接拒绝，抛 `IllegalArgumentException` 并写入 `ImageSearchStats.parameterError`、`rejected=true`、`searchedPixels=0`、`hitCount=0`，不进入匹配；`ImageSearchStats` 新增 `maxScanPixels`/`rejected`。

### core-script：quickjs-kt 封装

```kotlin
val engine = QuickJsScriptEngine() // 默认 timeout=1000ms，memoryLimit=8MiB
try {
    engine.defineFunction("log") { args -> logs += args.joinToString(" "); args.size }
    val value = engine.evaluateInt("1 + 2") // 3
    try {
        engine.evaluateUnit("while(true){}", timeoutMs = 400)
    } catch (e: ScriptTimeoutException) { /* 超时按类型识别 */ }
} finally {
    engine.close()
}
```

- 可用：`evaluateInt / evaluateLong / evaluateDouble / evaluateBoolean / evaluateString / evaluateUnit`、`defineFunction`、`stop()`、`close()`。
- 类型化异常（均继承 `ScriptException`，仅 `ScriptEngineClosedException` 为 `IllegalStateException`）：
  - `ScriptStoppedException`：调用 `stop()` 主动停止
  - `ScriptTimeoutException(timeoutMs)`：协程超时或实例级 `evaluationTimeoutMillis`
  - `ScriptCancelledException`：调用方协程取消（非 stop/超时）
  - `ScriptInterruptedException`：未配置超时且无 stop 标志的宿主中断
  - `ScriptEvaluationException`：JS 语法/运行时错误、OOM（含 `stack/fileName/lineNumber/columnNumber` 字段，取自结构化属性而非解析 message）
  - `ScriptInternalException`：非预期内部错误
- 分类**不读取 message**（Spike 1 实测中断与超时 message 可能同为 `InternalError: stack overflow`）。
- `stop()`、超时、OOM 后同一实例可继续复用；`close()` 后不可再调用。

## T02 / T03：权限隐私骨架与基础页面框架

- **T02**：`AndroidManifest.xml` 仅声明 `SYSTEM_ALERT_WINDOW` 与无障碍服务（无 `INTERNET`）；首次启动进入 `PrivacyActivity` 展示隐私说明与权限清单，必须点“同意并进入”才写入本地确认标记（`PrivacyPrefs`），拒绝则退出且不记录同意；关于页可随时再次查看隐私说明。
- **T03**：`MainActivity` + 底部四页导航（首页 / 脚本 / 模板 / 关于），使用 Android Framework `Fragment` 实现，未引入新依赖；首页提供快捷入口，脚本页/模板页为占位（T60/T65 实现），关于页展示版本信息、权限清单与隐私入口；非首页按返回键回到首页。
- 真机验收记录：`docs/evidence/T02-T03-真机验收.txt`，截图 `docs/evidence/T02-privacy-first-launch.png`、`T03-home.png`、`T03-scripts.png`、`T03-templates.png`、`T03-about.png`。

## T20：截图正式封装与失败处理（真机验收 PASS）

```kotlin
// 正式异步接口：任意线程调用，回调始终在主线程恰好一次（取消且回调未送达除外）
val request: ScreenshotRequest = ScreenshotProvider.capture(timeoutMs = 3_000L) { outcome ->
    when (outcome) {
        is ScreenshotOutcome.Success -> {
            val bitmap = outcome.bitmap // ARGB_8888 软件 Bitmap，调用方负责 recycle()
            bitmap.recycle()
        }
        is ScreenshotOutcome.Failure -> {
            // outcome.error.code 复用 T10 AccessibilityErrorCode：
            // NOT_CONNECTED / SCREENSHOT_CONFIG_INVALID / SCREENSHOT_TIMEOUT / SCREENSHOT_FAILED
            // outcome.platformErrorCode 为 Android ERROR_TAKE_SCREENSHOT_* 原始值（仅诊断用）
        }
    }
}
// Activity/Fragment 销毁时可按需取消：request.cancel()

// 兼容原同步接口：只能在后台线程调用（主线程调用抛 IllegalStateException）
Thread { AccessibilityScreenshot.capture(timeoutMs = 2_000L) }.start()
```

- 接口边界：`ScreenshotProvider` 只负责“超时内拿到一张所有权明确的截图或统一错误”；缓存、TTL、`forceRefresh` 属于 T21，像素访问层属于 T22。
- 线程/生命周期：进程级单例不持有 Activity；总超时从调用起算（含 350ms 节流排队）；系统回调与 Bitmap 转换在专用后台线程执行。
- 失败保护：提交系统前拒绝未连接/配置无效/冷却期；系统 `onFailure`、转换失败、已提交后的超时计入连续失败；连续 3 次失败冷却 4s，期间直接返回 `SCREENSHOT_FAILED`；等待中断连立即以 `NOT_CONNECTED` 失败；成功/重连/断开重置。
- 可观测：`ScriptAccessibilityService.snapshot()` 新增 `screenshotSuccessCount`、`screenshotFailureCount`、`screenshotConsecutiveFailures`、`screenshotCircuitOpenUntilElapsedMs`；`lastError`/`lastScreenshotError`/`AccessibilityLog` 同步记录。
- 验收 demo：`:spikes:t20-demo`（Normal / Invalid / Timeout / Failure 四个服务，0 权限、无 `INTERNET`）；操作与预期见 [`spikes/t20-demo/README.md`](spikes/t20-demo/README.md)；Manifest 证据见 [`docs/evidence/T20-manifest-check.txt`](docs/evidence/T20-manifest-check.txt)。真机验收已于 2026-12-22 在 HONOR PPG-AN00 / Android 17 API 37 上完成（`RESULT: ALL PASS`），证据见 [`docs/evidence/T20-真机验收.txt`](docs/evidence/T20-真机验收.txt)、`docs/evidence/T20-states/*.json` 与 `docs/evidence/T20-*.png`：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:t20-demo:assembleDebug
adb install -r spikes/t20-demo/build/outputs/apk/debug/t20-demo-debug.apk
python3 spikes/t20-demo/verify_t20.py | tee docs/evidence/T20-真机验收.txt
```

- 真机关键结果：异步成功截图 `1264x2800`（68ms，主线程回调）；连续两次请求 `51ms / 415ms`（第二次等待 350ms 节流队列，未触发 `errorCode=3`）；配置无效缺 `canTakeScreenshot` → `SCREENSHOT_CONFIG_INVALID`；700ms 超时实际 701ms；等待回调期间服务断开 60s 请求 12459ms 内立即 `NOT_CONNECTED`（含设置页操作耗时）；`SecurityException` → `SCREENSHOT_CONFIG_INVALID`；`onFailure(6)` → `SCREENSHOT_FAILED`/`platformErrorCode=6`，连续 3 次后冷却期直接拒绝且不调用系统，4s 后允许探测；恢复后截图成功 `1264x2800`（56ms）；脚本结束已关闭全部 T20 测试服务（设备无残留启用服务）。

## T21：截图缓存与频率限制（真机验收 PASS）

```kotlin
// 进程级单例，不持有 Activity/Context；任意线程调用，回调在主线程异步恰好一次
val request: ScreenshotCacheRequest = ScreenshotCache.get(
    forceRefresh = false,          // true 跳过 TTL 命中，直接刷新
    timeoutMs = 3_000L,
) { result ->
    when (result) {
        is ScreenshotCacheResult.Frame -> {
            val frame = result.frame   // frame.bitmap 为只读借用，不得 recycle、仅在回调内有效
            // frame.source: HIT / REFRESH / COALESCED / STALE_FALLBACK
            // frame.stale / frame.refreshError / frame.refreshPlatformErrorCode
            val owned = frame.copyBitmap() // 需跨回调/跨线程持有时复制，调用方负责 recycle
            owned.recycle()
        }
        is ScreenshotCacheResult.Failure -> {
            // result.error.code 复用 T10 AccessibilityErrorCode（NOT_CONNECTED / SCREENSHOT_CONFIG_INVALID / ...）
            // result.platformErrorCode 为 Android 原始错误码（仅诊断用）
        }
    }
}
// 调用方取消：只取消本次回调；invalidate() 会清空并取消进行中刷新
// request.cancel()
// ScreenshotCache.invalidate("manual")
// ScreenshotCache.configure(ttlMs = 400L, capacity = 1)
// val snap = ScriptAccessibilityService.snapshot().screenshotCache
```

- 缓存策略：TTL 默认 `400ms`（与 T20 350ms 节流、平台约 333ms 限频对齐），容量默认 `1`、可配 `1..8`，`configure()` 动态调整（缩容立即淘汰回收）；并发未命中/强制刷新合并到同一 in-flight 刷新，只发起一次系统截图。
- 频率衔接：缓存层**不另设限频**；所有系统截图一律经 T20 `ScreenshotProvider`，由 T20 统一做 350ms 串行节流、总超时、连续 3 次失败 4s 熔断冷却、统一错误码；缓存层只做 TTL 短路与请求合并。
- 失效条件：显式 `invalidate(reason)`、服务断开（同步清空）、服务重连（清空）、服务不可截图（未连接/配置无效先清空再交给 T20 拒绝）、刷新失败且不可回退、容量淘汰。
- 失败回退：刷新失败但缓存有旧帧且错误可回退（如 `onFailure` → `SCREENSHOT_FAILED`、超时）时返回旧帧（`STALE_FALLBACK`、`stale=true`，携带 `refreshError`/`refreshPlatformErrorCode`）；`NOT_CONNECTED`/配置无效不回退，直接 `Failure` 并清空。
- Bitmap 内存管理：缓存帧的 `bitmap` 为只读借用；被替换/淘汰/失效/断连时由缓存回收，回调期间用引用计数延迟回收避免 use-after-recycle；跨回调持有用 `copyBitmap()`（调用方负责 recycle）；进程级单例不持有 Activity。
- 可观测：`AccessibilityServiceSnapshot.screenshotCache`（`ScreenshotCacheSnapshot`）提供 TTL/容量/帧数/新鲜度/generation、命中/未命中/过期/失效/刷新成功失败/合并/回退/取消/淘汰/回收计数、`inFlight/pendingWaiters`、`lastInvalidateReason/lastRefreshError` 等；所有命中/失效/刷新/回退/淘汰/回收写 `AccessibilityLog`。
- T22 边界：`ScreenshotCache` 只返回生命周期明确的截图帧或统一错误，不解析像素；T22 `PixelBuffer` 应在构造时从 `frame.bitmap` 一次性 `getPixels()` 复制到 `IntArray`、不持有 Bitmap。
- 验收 demo：`:spikes:t21-demo`（`T21Service` + `T21Activity`，0 权限、无 `INTERNET`）；操作与预期见 [`spikes/t21-demo/README.md`](spikes/t21-demo/README.md)；Manifest 证据见 [`docs/evidence/T21-manifest-check.txt`](docs/evidence/T21-manifest-check.txt)。真机验收已于 2026-12-22 在 HONOR PPG-AN00 / Android 17 API 37 上完成（`RESULT: ALL PASS`），证据见 [`docs/evidence/T21-真机验收.txt`](docs/evidence/T21-真机验收.txt)、`docs/evidence/T21-states/*.json` 与 `docs/evidence/T21-*.png`：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:t21-demo:assembleDebug
adb install -r spikes/t21-demo/build/outputs/apk/debug/t21-demo-debug.apk
python3 spikes/t21-demo/verify_t21.py 2>&1 | tee docs/evidence/T21-真机验收.txt
```

- 真机关键结果：缓存命中不触发系统截图（`HIT`，gen=1，age=3ms，elapsed=4ms，`serviceCalls` 仅 +1）；TTL 过期后重新截图（gen 2→3，`expiredCount+1`，旧帧回收）；显式 `invalidate("manual")` 立即清空回收且不调用系统；并发 3 次 `forceRefresh` 合并为 1 次系统截图（`burst_2/3=COALESCED`，`coalescedCount+2`）；连续两次强制刷新经 T20 节流排队（44ms / 360ms，无 `errorCode=3`）；`capacity=2` 保留 2 帧并淘汰最旧帧，缩容 2→1 立即淘汰回收；`onFailure(6)` 失败回退旧帧（`STALE_FALLBACK`、`stale=true`、`refreshPlatformErrorCode=6`），关闭失败后恢复成功；无旧帧时连续 3 次失败进入 4s 冷却，第 4 次被 T20 直接拒绝（`SCREENSHOT_FAILED`，`platformErrorCode=None`，不调用系统），冷却到期后恢复成功；断连后缓存立即清空（`reason=service_disconnected:UNBOUND`，`recycledCount+1`），断连后获取返回 `NOT_CONNECTED` 且不回退旧帧；脚本结束已关闭全部 T21 测试服务（设备无残留启用服务）。

## T22：图像转换与像素访问层（真机验收 PASS）

- 实现：`core-image` 新增 `PixelBuffer`（`fromBitmap/fromPixels/wrap/copy/fromGray/crop/toBitmap/toGrayImage/getPixels/argbAt/rgbAt/alphaAt/.../release`）、`Rgba`、`PixelBufferCache`；`GrayImages.fromBitmap` 与 `PixelBuffer.toGrayImage` 共用 BT.601 `rgbToLuma`，灰度逐像素一致；`TemplateMatcher` 新增 PixelBuffer 重载（供 T23/T25）。
- 接口边界：`ScreenshotCache` 返回的 `frame.bitmap` 仍是 T21 管理的只读借用；`PixelBufferCache.acquire(frame.generation, frame.bitmap)` 在同一 generation 内复用同一 `PixelBuffer`（同一帧只做一次全量 `getPixels` 拷贝），T21 回收旧帧 Bitmap 后 PixelBuffer 仍可读（无悬空）；`pixelCache.invalidate()` 释放旧 buffer，释放后访问抛 `IllegalStateException`。
- 验收 demo：`:spikes:t22-demo`（`T22Service` + `T22Activity`，依赖 `core-image`/`core-a11y`，0 权限、无 `INTERNET`）；操作与预期见 [`spikes/t22-demo/README.md`](spikes/t22-demo/README.md)；Manifest 证据见 [`docs/evidence/T22-manifest-check.txt`](docs/evidence/T22-manifest-check.txt)。真机验收已于 2026-12-22 在 HONOR PPG-AN00 / Android 17 API 37 上完成（`RESULT: ALL PASS`），证据见 [`docs/evidence/T22-真机验收.txt`](docs/evidence/T22-真机验收.txt)、`docs/evidence/T22-states/*.json` 与 `docs/evidence/T22-*.png`：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew assembleDebug
adb install -r spikes/t22-demo/build/outputs/apk/debug/t22-demo-debug.apk
python3 spikes/t22-demo/verify_t22.py 2>&1 | tee docs/evidence/T22-真机验收.txt
```

- 真机关键结果：图像自检 7/7 PASS（Rgba↔ARGB 往返与越界；3x2 含半透明/全透明 Bitmap↔PixelBuffer 尺寸/4 通道/alpha 逐像素一致、源 Bitmap 回收后仍可读、`release()` 后抛 `IllegalStateException`；`fromPixels` 拷贝 vs `wrap` 借用、stride=5 行尾 padding、`getPixels` offset/stride、`crop`、stride>width 灰度、`toBitmap`；`clipRegion`/`crop` 左上/右下越界与空/完全越界异常、单像素越界异常；64x48 整图 3072 像素与 region 33x25 灰度同 `GrayImages.fromBitmap` 一致、`GrayImage↔PixelBuffer` 往返一致；模板匹配 PixelBuffer 重载命中 `(20,12)` score=1.0 与 Bitmap 一致；`PixelBufferCache` 复用/换代/失效）；真实 1264x2800 缓存帧流程 17/17 PASS（两帧 gen=1→2；每帧仅一次全量拷贝，copy=2/reuse=2/release=2；首帧拷贝 108ms、第二帧 131ms、同 generation 复用 2187ns/2031ns、10000 次 `rgbAt` 约 1008.7ns/次；抽样 4 坐标与 `frame.bitmap.getPixel` 一致；整帧灰度 63ms 与 `GrayImages.fromBitmap` 一致；region 200x200 crop/灰度与 Bitmap 一致；`ScreenshotCache.invalidate` 回收旧帧 Bitmap 后 PixelBuffer 仍可读无悬空；`pixelCache.invalidate` 后旧 buffer 释放且访问抛异常；收尾 T21 缓存为空、recycledCount=2、pixelCache copy=2/reuse=2/release=2 无泄漏）；脚本结束已关闭全部 T22 测试服务（设备无残留启用服务）。

## T23：`findColor()` 区域+阈值（真机验收 PASS）

- 实现：`core-image` 新增 `ColorMatcher`（`findColor` 首命中 / `findAllColors` 多结果）、`ColorMatchConfig`、`ColorMatchAlgorithm`（每通道容差 / 欧氏距离 / 相似度百分比）、`MatchPoint`（源图绝对坐标 + score）、`ColorSearchStats`（耗时/扫描像素数/命中数/裁剪区域/参数失败原因）；`matches` / `similarityScore` 供 T24/T27 复用；未新增依赖、未引入 OpenCV。
- 语义：`CHANNEL_TOLERANCE` 默认 `threshold=10`，每通道 `|Δ|<=threshold`；`EUCLIDEAN_DISTANCE` 比较 RGB 欧氏距离；`SIMILARITY_PERCENT` 比较相似度百分比；alpha 忽略；region 必填并按 `PixelBuffer.clipRegion` 自动裁剪，空/完全越界抛 `IllegalArgumentException`；未找到返回 `null`（多结果返回空列表）；直接读 `PixelBuffer` 内部数组按 `y*stride+x` 扫描，跳过行尾 padding，不复制整图；同一缓存帧经 `PixelBufferCache` 只全量拷贝一次。
- 验收 demo：`:spikes:t23-demo`（`T23Service` + `T23Activity`，依赖 `core-image`/`core-a11y`，0 权限、无 `INTERNET`）；操作与预期见 [`spikes/t23-demo/README.md`](spikes/t23-demo/README.md)；Manifest 证据见 [`docs/evidence/T23-manifest-check.txt`](docs/evidence/T23-manifest-check.txt)。真机验收已于 2026-12-22 在 HONOR PPG-AN00 / Android 17 API 37 上完成（`RESULT: ALL PASS`），证据见 [`docs/evidence/T23-真机验收.txt`](docs/evidence/T23-真机验收.txt)、`docs/evidence/T23-states/*.json` 与 `docs/evidence/T23-*.png`：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew assembleDebug
adb install -r spikes/t23-demo/build/outputs/apk/debug/t23-demo-debug.apk
python3 spikes/t23-demo/verify_t23.py 2>&1 | tee docs/evidence/T23-真机验收.txt
```

- 真机关键结果：图像自检 11/11 PASS（精确命中/源图绝对坐标/首命中提前结束；找不到 `null` 与区域外不命中、空/越界 region 异常及 `parameterError`；每通道容差 ±10 边界、欧氏距离、相似度百分比三种阈值语义；半透明/全透明 alpha 忽略与亮度 ±10/±11 边界；stride=7 padding 不扫描与 region 裁剪；多结果行优先与 `maxResults` 上限；`PixelBufferCache` 复用 copyCount=1/reuse=4 与释放；参数校验失败原因可观测；500x500 全扫描每通道 29.29ms / 欧氏 18.34ms / 相似度 0.91ms 均 < 100ms）；真实 1264x2800 缓存帧流程 12/12 PASS（一次全量拷贝 109ms、同 generation 再次 acquire+findColor 5 次 copyCount 仍 1/reuse=5/平均 874.8ns；色块 240x140 首命中 (140,312) score=1.0、`scannedPixels=32081`、elapsed=0.143ms；色块上方 region 返回 `null`；色块内 `findAllColors(maxResults=0)` 返回全部 33,600 像素（13.718ms）、`maxResults=10` 返回首行前 10 个；越界 region 裁剪与 stride 正确；真实帧 500x500 无命中全扫描 0.85ms；收尾旧帧 Bitmap 回收、PixelBuffer 释放、pixelCache copy=1/reuse=5/release=1 无泄漏）；脚本结束已关闭全部 T23 测试服务（设备无残留启用服务）。

## T25：`findImage()` 模板匹配产品接入（真机验收 PASS）

- 实现：`core-image` 新增 `ImageMatcher` 与 `ImageSearchStats`（`prepare` 模板预处理、`findImage(prepared, source: PixelBuffer, region, config, stats)` 主入口与 Bitmap 便捷重载、默认 NCC + threshold 0.90 可配置算法/阈值、统一 `ImageMatch(x, y, score, width, height)` 返回源图绝对坐标与模板尺寸、region 必填自动裁剪、失败路径与 `parameterError` 可观测、金字塔候选计数供 T27 调优）；复用 T22 `PixelBuffer`/`PixelBufferCache` 与 T20/T21 生命周期约定，未新增依赖、未引入 OpenCV。
- 失败语义：未命中/模板大于 region/NCC 平坦模板返回 `null`；模板未 prepare（`null`）、region 空/完全越界、非法 threshold（越界/NaN/Infinity）抛 `IllegalArgumentException`；已释放源 buffer 抛 `IllegalStateException`；失败时 `stats.parameterError` 与异常消息一致，`searchedRegion=null`、`searchedPixels=0`、`hitCount=0`。
- 验收 demo：`:spikes:t25-demo`（`T25Service` + `T25Activity`，依赖 `core-image`/`core-a11y`，0 权限、无 `INTERNET`）；操作与预期见 [`spikes/t25-demo/README.md`](spikes/t25-demo/README.md)；Manifest 证据见 [`docs/evidence/T25-manifest-check.txt`](docs/evidence/T25-manifest-check.txt)。真机验收已于 2026-12-22 在 HONOR PPG-AN00 / Android 17 API 37 上完成（`RESULT: ALL PASS`），证据见 [`docs/evidence/T25-真机验收.txt`](docs/evidence/T25-真机验收.txt)、`docs/evidence/T25-states/*.json` 与 `docs/evidence/T25-*.png`：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew assembleDebug
adb install -r spikes/t25-demo/build/outputs/apk/debug/t25-demo-debug.apk
python3 spikes/t25-demo/verify_t25.py 2>&1 | tee docs/evidence/T25-真机验收.txt
```

- 真机关键结果：图像自检 9/9 PASS（默认 NCC+0.90 命中 (34,22) score=1.0000 与源图绝对坐标、region 偏移仍返回绝对坐标、prepare 后释放模板 buffer 可匹配、Bitmap 便捷重载；区域外/模板大于 region/平坦模板返回 `null`；亮度 +20 下 NCC 命中 score=1.0000、SAD 0.95 不命中 / 0.90 命中 score=0.9216；多模板 A/B 命中与交叉未命中；region 越界裁剪、恰好模板大小、奇数坐标未对齐 region 命中、空/完全越界异常及 `parameterError`；stride=112 padding 不读取且与 `findColor` 坐标一致；`PixelBufferCache` copyCount=1/reuse=4 与释放；未 prepare/5 组非法 threshold/已释放 buffer/recycled Bitmap 失败路径可观测；500x500 无命中 5 次平均 14.02ms（最佳 13.43ms）、命中 3 次平均 16.36ms（最佳 16.25ms）均 < 100ms）；真实 1264x2800 缓存帧流程 11/11 PASS（gen=1 主线程回调 58ms；`PixelBufferCache` 一次全量拷贝 104ms，模板 prepare 57.54ms；目标 A 在 region=(60,503,228,641) 命中 (84,527) score=0.9999 elapsed=1.711ms，目标 B 在 region=(340,512,484,632) 命中 (364,536) score=0.9999 elapsed=1.123ms；多模板交叉未命中；越界 region 裁剪与 stride=1264 正确；与 T23 `findColor` 坐标一致（A=(84,527)、B=(364,536)，B 帧像素 0x20A27A 存在 ≤1 通道取整偏差，容差 2 检查）；同 generation 再次 acquire+findImage 5 次 copyCount 仍 1/reuse=5/复用 958.4ns/findImage 平均 1.697ms；真实帧 500x500 无命中 5 次平均 5.96ms（最佳 5.75ms）< 100ms；收尾旧帧 Bitmap 回收、PixelBuffer 释放、pixelCache copy=1/reuse=5/release=1 无泄漏）；脚本结束已关闭全部 T25 测试服务（设备无残留启用服务）。

## T25 产品接入（`:app` 一键链路，真机验收 PASS）

- 产品入口与页面：
  - `ProductCheckActivity`（`app/src/main/kotlin/com/scriptlite/app/ProductCheckActivity.kt`，`exported=false`，仅应用内部启动）：1:1 显示目标 A（120x90，左上角唯一色 `#7A1FA2`）与目标 B（96x72，左上角唯一色 `#1FA27A`），提供“一键运行完整链路 / 刷新状态 / 去开启无障碍 / 清理结果”按钮；
  - 首页“无障碍与产品自检”卡片动态展示 `ScriptAccessibilityService.snapshot()` 状态并提供“打开产品自检页 / 去开启无障碍设置”入口；关于页无障碍状态行动态展示（已开启/配置不完整/未开启）；**未修改底部四页导航与首次启动隐私门禁**；
  - `app/src/main/AndroidManifest.xml` 仅新增 `.ProductCheckActivity`（`exported=false`），不新增权限、不引入 `INTERNET`、不新增依赖。
- 一键完整链路与 `app-check-state.json`：
  - 服务未连接：`ScreenshotCache.get` 断言返回 `Failure(NOT_CONNECTED)`（主线程回调、不崩溃、无帧），并执行未命中/region 越界/空 region/非法 threshold/未 prepare/已释放 buffer/找色越界与空 region 失败路径自检；
  - 服务已连接：真实 `takeScreenshot` 帧 → `PixelBufferCache.acquire`（同帧只一次全量拷贝）→ `ImageMatcher.findImage` A/B/不存在模板 C → `ColorMatcher.findColor` A/B（每通道容差 2，容忍系统截图 ±1 通道取整）→ 坐标一致性断言 → 同 generation 重复 acquire 5 次 copyCount 不变 → 失败路径 → 收尾 invalidate 清理并校验 Bitmap 回收与 buffer 释放；
  - 导出 `getExternalFilesDir(null)/app-check-state.json`：无障碍状态/配置摘要/错误码、截图结果（尺寸/generation/耗时/错误码/主线程回调）、PixelBuffer acquire 计数、`findImage` 结果（坐标/score/耗时/stats）、`findColor` 结果（坐标/耗时/stats）、坐标一致性断言、失败路径结果（未连接/未命中/region 越界/空 region/非法 threshold/未 prepare/已释放 buffer/找色失败路径）、检查项列表、最近 `AccessibilityLog` 尾部与动作记录。
- 真机验收（2026-12-23，HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，`RESULT: ALL PASS`）：
  - 证据：[`docs/evidence/app-T25-真机验收.txt`](docs/evidence/app-T25-真机验收.txt)、[`docs/evidence/app-T25-manifest-check.txt`](docs/evidence/app-T25-manifest-check.txt)、`docs/evidence/app-T25-states/*.json`、`docs/evidence/app-T25-*.png`；
  - 构建：`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug` 与全量 `assembleDebug` 均 `BUILD SUCCESSFUL`；`:app` debug APK 8,543,603 字节；
  - 隐私门禁 → 主界面：清空数据首次启动进入隐私页（未同意前不进入主界面），同意后进入主界面，底部四页导航保留；首页/关于页无障碍状态为未开启（DISCONNECTED）；
  - 未连接链路 9/9 PASS：`failurePaths.disconnectedScreenshot.errorCode=NOT_CONNECTED`、主线程回调、未崩溃；失败路径异常与 `stats.parameterError` 可观测；
  - 系统无障碍设置页开启 `ScriptLite` 后首页/关于页状态刷新为 CONNECTED；自检页真实 1264x2800 帧链路 20/20 PASS：
    - `pixelBuffer.copyCount=1`（同帧只一次全量拷贝），同 generation 重复 acquire 5 次 `repeatCopyDelta=0`、`repeatReuseDelta=5`；
    - `findImage` 默认 NCC@0.90：A `(84,485)` score=0.9999、B `(364,494)` score=0.9999、真实帧不存在模板 C 返回 `null`；
    - `findColor` 容差 2：A `#7A1FA2` `(84,485)` score=1.0000、B `#1FA27A` `(364,494)` score=0.9961（帧像素 `0xFF20A27A`）、B 区域找 `#7A1FA2` 返回 `null`；
    - `coordsConsistent.pass=true`：A/B 的 `findImage` 与 `findColor` 源图绝对坐标完全一致；
    - 失败路径：未命中 `null`、region 越界/空 region/非法 threshold/未 prepare 抛 `IllegalArgumentException`、已释放 buffer 抛 `IllegalStateException`，`ImageSearchStats`/`ColorSearchStats.parameterError` 同步记录；收尾旧帧 Bitmap 回收、PixelBuffer 释放（`releaseCount=1`）、无泄漏；
  - 清理：关闭 `ScriptLite` 服务后 `enabled_accessibility_services` 为空、`accessibility_enabled=0`；再次未连接链路 9/9 PASS；`logcat -b crash` 无本应用 FATAL。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash app/check_manifest.sh
bash scripts/run_verify.sh scripts/verify_app_t25.py docs/evidence/app-T25-真机验收.txt
```

- **验收规则**：每两个里程碑收尾或重要节点至少一次 `:app` 真机验收（只安装 `:app` debug APK，基于导出 JSON 断言 `RESULT: ALL PASS`，不靠人眼截图判断）；`spikes/` 仅作单点验证补充，证据与 `:app` 证据分开写（`:app` 固定 `docs/evidence/app-<任务>-*`）。

## T27：图色性能与区域约束（真机验收 PASS）

- 区域约束策略（`core-image/src/main/kotlin/com/scriptlite/image/RegionConstraints.kt`）：
  - `region` 必填（API 非空参数），先按 `PixelBuffer.clipRegion` 自动裁剪到图像边界；空/完全越界仍抛 `IllegalArgumentException` 并记录 `stats.parameterError`；
  - `RegionLimitConfig(minWidth = 1, minHeight = 1, maxScanPixels = 1_000_000L)`：裁剪后校验最小区域与单次扫描像素上限；超限直接拒绝，不进入扫描/匹配，抛 `IllegalArgumentException` 并写入 `stats.rejected=true`、`searchedPixels/scannedPixels=0`；
  - 多结果上限：`ColorMatcher.findAllColors` 默认 `maxResults = 1000`（`0` 表示不限制，仍受扫描上限保护），达到上限立即提前结束并记录 `resultLimitReached=true`；`maxResults < 0` 抛 `IllegalArgumentException`；
  - 默认值保持兼容：T25 真实 region 约 2 万像素、500x500=250,000 像素均允许；全屏 1264x2800=3,539,200 像素默认拒绝；
  - `ImageMatcher` / `ColorMatcher` 所有重载新增可选 `limits: RegionLimitConfig = RegionLimitConfig()`；`ImageSearchStats` 新增 `maxScanPixels`/`rejected`，`ColorSearchStats` 新增 `maxScanPixels`/`maxResults`/`resultLimitReached`/`rejected`；既有错误码、坐标语义与默认 NCC@0.90 不变。
- 产品验收页与入口：
  - `T27Activity`（`app/src/main/kotlin/com/scriptlite/app/T27Activity.kt`，`exported=false`，独立于 T25 `ProductCheckActivity`）：1:1 显示目标 A（120x90，左上角 `#7A1FA2`）与目标 B（96x72，左上角 `#1FA27A`），按钮“运行性能与区域约束验收 / 刷新状态 / 去开启无障碍 / 清理结果”；
  - 已连接链路：真实帧截图分段耗时 → `PixelBufferCache.acquire` 首次全量拷贝与同 generation 重复 acquire 5 次 → 模板 prepare → `findImage` A/B/不存在模板 C 默认 NCC@0.90 → `findColor` A/B 容差 2 与首命中提前结束 → 坐标一致 → 性能采样（findImage A/B 各 20 次、findColor A/B 各 20 次、500x500 无命中各 5 次，统计 min/avg/P50/P95/max）→ 真实帧区域约束边界（越界裁剪、最小区域拒绝、默认全屏超限拒绝、自定义上限边界、findColor 1,000,000/1,001,000 精确边界）→ 合成多结果上限（64x48 纯色 `maxResults=10/默认 1000/0 不限/-1 拒绝`）→ 合成失败路径 → NCC 阈值扫描复核 → 收尾 invalidate 清理（Bitmap 回收/buffer 释放/已释放 buffer 调用异常与 `parameterError`）→ 导出 `app-t27-state.json`；
  - 首页新增“打开性能与区域约束页”入口；`AndroidManifest.xml` 仅新增 `.T27Activity`（`exported=false`），不新增权限、不引入 `INTERNET`、不新增依赖、不引入 OpenCV。
- 真机验收（2026-12-23，HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，`RESULT: ALL PASS`）：
  - 证据：[`docs/evidence/app-T27-真机验收.txt`](docs/evidence/app-T27-真机验收.txt)、[`docs/evidence/app-T27-性能报告.md`](docs/evidence/app-T27-性能报告.md)、[`docs/evidence/app-T27-manifest-check.txt`](docs/evidence/app-T27-manifest-check.txt)、`docs/evidence/app-T27-states/*.json`、`docs/evidence/app-T27-*.png`；
  - 构建：`:app:assembleDebug` 与全量 `assembleDebug` 均 `BUILD SUCCESSFUL`；`:app` debug APK 8,694,007 字节，sha256 `6927dd6ea7d6415e1becce154832489557e5fc44c4d515a1e213746a73a47591`；Manifest 核对仅 1 条 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`T27Activity exported=false`；
  - 未连接链路 14/14 PASS：`ScreenshotCache.get` 返回 `NOT_CONNECTED`（主线程回调、未崩溃）；合成多结果上限/提前结束/非法配置与失败路径全部 PASS；
  - 已连接真实帧链路 46/46 PASS：
    - 截图 1264x2800 gen=1 54ms 主线程回调；`PixelBufferCache` 首次全量拷贝 1 次 67ms（`copyCount=1`、`stride=1264`），同 generation 重复 acquire 5 次 `repeatCopyDelta=0`、`repeatReuseDelta=5`、平均 acquire 479.0ns；模板 prepare 136.678ms；
    - `findImage` 默认 NCC@0.90：A `(84,485)` score=0.9999、B `(364,494)` score=0.9999、模板 C 返回 `null`；`findColor` 容差 2：A `(84,485)`/B `(364,494)`，与 `findImage` 坐标完全一致；首命中提前结束（A scanned=4057/23184、B scanned=3481/17280）；
    - 性能采样（P95 / 最大，均满足预算）：findImage A 20 次 0.666/0.666ms、B 20 次 0.463/0.465ms、500x500 无命中 5 次 2.251/2.251ms；findColor A 20 次 0.009/0.013ms、B 20 次 0.008/0.011ms、500x500 无命中 5 次 0.456/0.456ms；预算 findImage P95≤150ms/最大≤500ms、findColor P95≤100ms/最大≤500ms；
    - 区域约束全部 PASS：findImage/findColor 越界裁剪命中源图绝对坐标；显式最小区域 169x139 拒绝 168x138（`rejected=true`、扫描量 0）；默认上限 1,000,000 拒绝全屏 3,539,200 px（未进入扫描/匹配）；findImage 自定义上限 23,184 允许/23,183 拒绝；findColor 1,000,000 允许全扫描/1,001,000 拒绝；多结果 `maxResults=10` 返回 10 个/scanned=10、默认 1000 返回 1000 个、`0` 不限返回 3072 个、`-1` 拒绝；
    - NCC@0.90 复核：A/B score=0.9999，minScore=0.9999，相对默认 0.90 余量=0.0999；阈值 0.80/0.90/0.95/0.99 扫描 A/B 全部命中（约 0.60~0.93ms）；模板 C 在 0.90 返回 `null`；**结论：维持默认 NCC@0.90，不改默认参数**；
    - 失败路径与清理：未命中/越界/空 region/非法 threshold/未 prepare/已释放 buffer 异常与 `parameterError` 可观测；收尾 invalidate 后旧帧 Bitmap 回收（recycledCount 0→1）、PixelBuffer 释放（`releaseCount=1`），无泄漏；
  - 清理：关闭 `ScriptLite` 服务后 `enabled_accessibility_services` 为空、`accessibility_enabled=0`；清理后未连接链路再次 14/14 PASS；`logcat -b crash` 无本应用 FATAL。
- 复跑方式（自动生成可复现性能报告）：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash app/check_manifest_t27.sh
bash scripts/run_verify.sh scripts/verify_app_t27.py docs/evidence/app-T27-真机验收.txt
# → docs/evidence/app-T27-性能报告.md（由导出 JSON 自动生成）
```

## 阶段 B：T11/T12/T13/T14 + core-script 正式接入 `:app`（真机验收 PASS）

- 产品入口与页面：
  - `StageBActivity`（`app/src/main/kotlin/com/scriptlite/app/StageBActivity.kt`，`exported=false`，仅应用内部启动）：1:1 显示目标 A（120x90，左上角 `#7A1FA2`）、目标 B（96x72，左上角 `#1FA27A`）与可点击/长按手势目标（`stageb_gesture_target`，desc=`stagebGestureTarget`），提供“运行阶段 B 完整链路 / 刷新状态 / 去开启无障碍 / 清理结果”按钮；
  - `HomeFragment` / `AboutFragment` 接入 `AccessibilityStatusMonitor` 状态监听：展示四态引导（`CONNECTED`/`CONFIG_INVALID`/`DISABLED`/`ENABLED_NOT_CONNECTED`）与 T14 断连/恢复提示；首页新增“打开阶段 B 完整自检页”主入口，保留产品自检页与 T27 性能页入口；**底部四页导航与首次启动隐私门禁未改动**；
  - `MainActivity` 补 `android:label="@string/app_name"` 修复桌面仅图标无应用名称问题；`AndroidManifest.xml` 仅新增 `.StageBActivity`（`exported=false`），权限仍仅 `SYSTEM_ALERT_WINDOW`，无 `INTERNET`；
  - `app/build.gradle.kts` 增加版本目录既有 `libs.coroutines.android`（`kotlinx-coroutines-android`，用于 `QuickJsScriptEngine` suspend API 的主线程 dispatcher）；未引入 OpenCV 或其他 UI/图像库。
- 复用既有正式接口（不另起平行体系，坐标语义/错误码/默认 NCC@0.90 不变）：
  - T11 `AccessibilityStatusMonitor`（状态检测/四态引导/`openAccessibilitySettings`/状态监听/T14 `recoveryState()`）；
  - T12 `AccessibilityNodeReader`（不可变节点树快照、默认 `maxDepth=32`/`maxNodes=1000`、超限 `stats.truncated=true` 可观测、失败错误码）；
  - T13 `AccessibilityGestureExecutor`（`click`/`swipe`/`longPress`、主线程异步回调、超时/取消/非法参数/未连接分类与统计）；
  - T14 状态广播与断连/重连恢复状态（`recovery.recovered`/`showDisconnectPrompt`/`prompt`/`disconnectCount`/`reconnectCount`）；
  - core-script 复用 `QuickJsScriptEngine`（宿主绑定 + 类型化异常：stop/timeout/JS 错误/OOM/协程取消/复用/close 后异常）；**T52 已知限制保留：当前 JS 边界仍按 JSON 字符串传递，未顺手改为 JS 对象返回**。
  - **T13 取消语义**：`GestureRequest.cancel()` 只保证宿主回调/统计为 `GESTURE_CANCELLED`（并尽力阻止尚未派发的请求），**已派发到系统的在途手势仍可能完成**（Android 无直接取消系统手势的 API）；调用方不应假设取消后系统动作一定未发生。该语义已在 `AccessibilityGestureExecutor.kt` 接口注释、本 README 与任务清单三处写明。
- 一键完整链路与 `app-stageB-state.json`：
  - 未连接链路 24/24：引导 `DISABLED`；`ScreenshotCache.get` / 节点读取（默认、`maxDepth=1`、`maxNodes=3`）/ 手势 `click` 均返回 `NOT_CONNECTED`（主线程回调、不崩溃）；`NodeReadLimits` 非法参数（`maxDepth=-1`/`maxNodes=0`）抛 `IllegalArgumentException`；core-script 18 项 + 套件汇总；
  - 已连接链路 42/42：真实 `takeScreenshot` 帧 → `PixelBufferCache.acquire`（同帧仅一次全量拷贝）→ `findImage` A/B 默认 NCC@0.90 与不存在模板 C 返回 `null` → `findColor` A/B 容差 2 与未命中 `null` → findImage/findColor 坐标一致 → T12 节点读取默认（`nodeCount=13`、`truncated=false`）与 `maxDepth=1`/`maxNodes=3` 截断（`truncated=true`）→ T13 真实 click/swipe/longPress 成功、取消 `GESTURE_CANCELLED`、超时 `GESTURE_TIMEOUT`、非法参数拒绝、手势统计 → core-script 18 项 → 收尾 invalidate 释放 buffer 并回收旧帧无泄漏；
  - 导出 `getExternalFilesDir(null)/app-stageB-state.json`：服务/配置/引导/恢复状态、截图/像素层/找图/找色/节点读取/手势结果与耗时/错误码/统计、脚本 18 项结果、`fullChain` 汇总（`done/pass/phase/count/passed/failed`）与 `timings`（各段耗时含 `totalChainMs`）、动作记录与最近 `AccessibilityLog`。
- 真机验收（2026-12-23，HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，`RESULT: ALL PASS`）：
  - 证据：[`docs/evidence/app-stageB-真机验收.txt`](docs/evidence/app-stageB-真机验收.txt)、[`docs/evidence/app-stageB-manifest-check.txt`](docs/evidence/app-stageB-manifest-check.txt)、`docs/evidence/app-stageB-states/01-disconnected.json` … `07-connected-after-reconnect.json`、`docs/evidence/app-stageB-*.png`；
  - 构建：`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug` → `BUILD SUCCESSFUL`；`:app` debug APK 9,078,301 字节，sha256 `267ef938d71183b0067349f8b37766c22176fbc8cb64eef630cd451d9f023668`；
  - Manifest：`application-label:'ScriptLite'`、`launchable-activity label='ScriptLite'`、权限仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`StageBActivity exported=false`；
  - 隐私门禁 → 主界面：首次启动隐私页未同意不进入主界面；同意后主界面保留底部四页导航，首页展示 T11 `DISABLED` 引导与阶段 B 入口；
  - 阶段 B 页目标：A `(84,527)-(204,617)` 120x90、B `(364,536)-(460,608)` 96x72 均 1:1 不重叠，手势目标 `(56,666)-(1208,1051)`；
  - 未连接链路 24/24 PASS；点击“去开启无障碍”跳转系统无障碍设置页；经系统设置页开启 `ScriptLite` 后首页 `CONNECTED` 并展示 T11 已开启引导；阶段 B 页 `guide=CONNECTED`、`configWarnings=[]`、`capabilities=161`、`lastError=null`；
  - 已连接链路 42/42 PASS：截图 1264x2800 gen=1（55ms、主线程回调）；PixelBuffer `copyCount=1`；`findImage` A `(84,527)`/B `(364,536)` score=0.9999（默认 NCC@0.90），模板 C `null`；`findColor` 容差 2 A/B 命中且与 findImage 坐标一致，未命中 `null`；节点默认 `nodeCount=13`/`maxDepthReached=2`/`truncated=false`，`maxDepth=1` → `nodeCount=2`/`truncated=true`，`maxNodes=3` → `nodeCount=3`/`truncated=true`；手势 click/swipe/longPress 成功（计数 1/1）、cancel=`GESTURE_CANCELLED`、timeout=`GESTURE_TIMEOUT`、非法参数拒绝、统计 success+3/failure+2/cancel+1/timeout+1；core-script 18/18 PASS；耗时 screenshot=55ms、findImage=44.09ms、findColor=5.31ms、nodeRead=5.52ms、gesture=3667ms、script=752ms、total=4724ms；收尾释放 buffer 并回收旧帧无泄漏；
  - T14 断连：经系统设置页关闭 `ScriptLite` 后首页恢复 `DISCONNECTED` 并展示断连提示（含“重新开启”）；阶段 B 页 `showDisconnectPrompt=true`、`prompt` 文案含“重新开启 ScriptLite”、状态广播记录 `DISCONNECTED`；断连后失败路径再次 24/24 PASS；
  - T14 重连：重新开启后首页 `CONNECTED` 并展示“连接已恢复”；阶段 B 页 `recovery.recovered=true`、`showDisconnectPrompt=false`/`prompt=null`、`reconnectCount` 增加、`guide=CONNECTED`；重连后完整链路再次 42/42 PASS；
  - 清理与恢复：验收结束关闭产品无障碍服务，`enabled_accessibility_services` 为空、`accessibility_enabled=0`（与初始一致），首页恢复 `DISCONNECTED`；`logcat -b crash` 无本应用 FATAL，应用进程存活；
  - 说明：HONOR 上 `uiautomator dump` 会短暂触发产品无障碍服务解绑/重绑，因此首页已连接/重连文案以截图 + StageB 状态 JSON 联合核对，脚本对 dump 使用清理旧文件 + 成功标记重试、以 `dumpsys activity` + `CLEAR_TOP` 保证主界面任务栈稳定。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_stageB.py docs/evidence/app-stageB-真机验收.txt
```

## Phase-L：脚本页 / 模板页真实列表骨架（过程阶段名，非 WBS M2；真机验收 PASS）

- 数据来源（真实本地扫描，非静态占位）：
  - `LocalLibrary`（`app/src/main/kotlin/com/scriptlite/app/LocalLibrary.kt`）扫描应用本地存储根目录（优先 `getExternalFilesDir(null)`，其次 `filesDir`）下的 `scripts/` 与 `templates/`；
  - 脚本过滤扩展名 `js`/`mjs`，模板过滤 `png`/`jpg`/`jpeg`/`webp`/`bmp`；按修改时间倒序、同时间按名称升序；模板同步读取图片尺寸；
  - 扫描前自动创建目录（避免空态误判）；不申请任何运行时权限、不引入 `INTERNET`。
- 脚本页 `ScriptListFragment`：
  - 展示全部扫描目录与数量、脚本条目（文件名 / 大小 / 修改时间 / 路径）；
  - 空态卡片“暂无脚本”+ 刷新入口；“刷新列表”按钮与从详情返回时自动重扫（`onResume`）；
  - 点击条目进入 `ScriptDetailActivity`（`exported=false`）：文件信息、前 60 行内容预览、**执行脚本**入口。
- 脚本执行（复用 `core-script`，不是自检页）：
  - `QuickJsScriptEngine` + `log(...)` 宿主绑定，超时 5000ms；执行源末尾追加 `void 0` 保证完成值为 `undefined`，避免 `evaluate<Unit>` 因脚本最后表达式返回数值而转换失败；
  - 成功显示“执行完成”与日志；失败按类型化异常显示（如 `ScriptEvaluationException`）。
- 模板页 `TemplateListFragment`：
  - 展示扫描目录与数量、模板条目（缩略图 / 尺寸 / 大小 / 修改时间），缩略图按需降采样（不整图解码）；
  - 空态卡片“暂无模板”+ 刷新入口；
  - 点击条目进入 `TemplateDetailActivity`（`exported=false`）：文件信息、图片预览（降采样至 ≤1080，展示 `1264 × 2800`）、**裁剪入口**（裁剪实现属于 T29）。
- 版本：`versionName` 由 `0.1.0-spike` 调整为 `0.2.0-alpha`（`app/build.gradle.kts`，关于页动态读取）。
- 真机验收（2026-12-23，HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，`RESULT: ALL PASS`）：
  - 证据：[`docs/evidence/app-M2-真机验收.txt`](docs/evidence/app-M2-真机验收.txt)、[`docs/evidence/app-M2-manifest-check.txt`](docs/evidence/app-M2-manifest-check.txt)、`docs/evidence/app-M2-*.png`；
  - 构建：`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug` → `BUILD SUCCESSFUL`；`:app` debug APK 9,431,371 字节，sha256 `d343d3d622beca4e509fa7a8bc2659e1579232759f7e57752e621373787b3349`；
  - Manifest/版本：`versionName=0.2.0-alpha`、`application-label:'ScriptLite'`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity`/`TemplateDetailActivity`/`StageBActivity` 均 `exported=false`；
  - 隐私门禁 → 主界面：底部四页导航保留（首页/脚本/模板/关于）；
  - 脚本页：空态（共 0）→ 注入 `hello.js`/`broken.js`/`notes.dat` 后列表 2 个（`notes.dat` 被过滤）→ `hello.js` 执行完成且 `log` 输出 `hello 2` → `broken.js` 执行失败并分类为 `ScriptEvaluationException`；
  - 模板页：空态（共 0）→ 注入 `demo.png`/`readme.md` 后列表 1 个（`1264×2800`，`readme.md` 被过滤）→ 模板详情预览解码成功展示 `1264 × 2800`、提供裁剪入口；
  - 清理注入文件后两页恢复空态；`logcat -b crash` 无本应用 FATAL。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_M2.py docs/evidence/app-M2-真机验收.txt
```

- T52 接口设计（先行，未改实现）：[`docs/T52-findImage-JS对象返回-接口设计.md`](docs/T52-findImage-JS对象返回-接口设计.md)，给出 `findImage` 返回标准 JS 对象的 JS 字段、宿主绑定签名与三阶段兼容策略，待确认后再改 `core-script` 边界。

## Phase-C：脚本执行 + 模板匹配 + 无障碍能力调用链（过程阶段名，非 WBS M3；真机验收 PASS）

- 架构：`:app` 新增 `ScriptHost`（脚本宿主绑定层），把 `core-script`（脚本执行）、`core-image`（模板匹配）、`core-a11y`（截图/节点/手势）串成脚本可直接调用的全局 API。
  **绑定实现在 `:app`，未下沉到 `core-script`**，`QuickJsScriptEngine.defineFunction(name, binding: (Array<Any?>) -> Any?)` 签名与既有异常分类均未改动。
- 脚本可见 API（由 `ScriptHost.PRELUDE` 注入）：`log` / `isConnected` / `screenSize` / `capture` / `findImage` / `findImageJson` / `findColor` / `click` / `swipe` / `longPress` / `findNodes`。
- **T52 `findImage` 返回标准 JS 对象**（按 [`docs/T52-findImage-JS对象返回-接口设计.md`](docs/T52-findImage-JS对象返回-接口设计.md) 已确认设计落地）：
  - 稳定字段 `x/y/width/height/score`；扩展字段 `region`/`algorithm`/`threshold`/`elapsedMs`/`searchedPixels`（文档标明稳定/扩展）；
  - region 为对象 `{x, y, width, height}`，非法抛 `INVALID_REGION`；
  - **模板标识口径（2026-12-24 再次确认，写死）**：脚本侧模板标识**统一为 `templates/` 下含扩展名的文件名**（如 `preview.png`、`t29-src_crop.png`），**脚本侧不搞两种写法**（不提供省略扩展名或其它别名形式，T29 验收即使用 `findImage("t29-src_crop.png", ...)`）；只在本地 `templates/` 根目录解析，找不到抛 `TEMPLATE_NOT_FOUND`；
  - 未命中返回 `null`；`findImageJson` 兼容别名保留（返回 JSON 字符串），**T52 收口后移除**。
- 跨边界编码：实测 quickjs-kt 对 Kotlin `Map` 的键值不会带出（返回空对象），因此结构化结果由宿主以 **JSON 字符串**返回，再由 `ScriptHost.PRELUDE` 的 JS `JSON.parse` 还原成真正的 JS 对象/数组——**脚本侧拿到的是标准 JS 对象，且脚本自己不需要 `JSON.parse`**；`core-script` 不依赖该实现细节。
- 错误传递：宿主返回 `{"__err": "CODE: message"}` 信封，prelude 统一 `throw new Error(...)`，由 `core-script` 现有分类落到 `ScriptEvaluationException`，错误码（`NOT_CONNECTED`/`TEMPLATE_NOT_FOUND`/`INVALID_REGION`/`INVALID_ARGUMENT` 等）在脚本侧可读。
- 线程模型：`ScriptDetailActivity` 把整段求值放在 `Dispatchers.Default`（quickjs-kt 的 `evaluate` 在**调用者协程上下文**执行，放主线程会与主线程回调互相等待）；宿主内的截图/手势等待用 `CountDownLatch` 阻塞脚本线程，回调固定投递主线程，主线程不被阻塞。
- 真机验收（2026-12-23，HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，`RESULT: ALL PASS`）：
  - 证据：[`docs/evidence/app-M3-真机验收.txt`](docs/evidence/app-M3-真机验收.txt)、[`docs/evidence/app-M3-manifest-check.txt`](docs/evidence/app-M3-manifest-check.txt)、`docs/evidence/app-M3-*.png`；
  - Manifest/版本：`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、详情页 `exported=false`、`core-script` 的 `defineFunction` 边界未改动；
  - 隐私门禁 → 主界面（底部四页导航保留）；
  - 未开启服务：`isConnected=false`、`screenSize=null`、`findImage`/`findColor`/`findNodes` 抛 `NOT_CONNECTED`、`click` 返回 `{"ok":false,"error":"NOT_CONNECTED: ..."}`；
  - 开启服务后完整链路：`findImage` 返回对象 `x=60 y=1425 score=0.9999 1144x175`（稳定 + 扩展字段齐全、默认 NCC@0.90）、`findImageJson` 与对象逐字段一致、不存在模板返回 `null`、未知模板抛 `TEMPLATE_NOT_FOUND`、`findColor(#F5F7FB, tol=2)` 命中 `(0,400)`、`findNodes({text:"执行脚本"})` 命中 1 个节点、`click`/`swipe` 真实执行成功；
  - 清理与恢复：关闭服务并清空注入文件后脚本页/模板页恢复空态，版本 `0.2.0-alpha`，`logcat -b crash` 无本应用 FATAL。
- 证据原子写保护：`scripts/run_verify.sh <验收脚本> <证据文件>` 先写同目录临时文件，**只有退出码为 0 且输出含 `RESULT: ALL PASS` 才 `mv` 原子替换**；中断/失败不覆盖已有 PASS 证据，另存 `<证据>.failed-<时间戳>.txt`。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_M3.py docs/evidence/app-M3-真机验收.txt
# 同一轮顺带恢复阶段 B 证据：
bash scripts/run_verify.sh scripts/verify_app_stageB.py docs/evidence/app-stageB-真机验收.txt
```

## Wave 1：T28 / T29 模板导入与裁剪（M2 图色闭环；2026-12-24，真机验收 PASS）

- 范围与约束：把模板管理从“只扫描本地目录”补齐到可经系统文件选择器导入 PNG（T28）并在应用内单矩形裁剪保存 PNG（T29），落地真实模板页/详情页/新增裁剪页；不新增自检页、不引入 `INTERNET`/OpenCV/新依赖、不改坐标语义/错误码/默认 NCC@0.90、`core-*` 边界未改动。权限保持仅 `SYSTEM_ALERT_WINDOW`。
- 模板标识口径（2026-12-24 确认）：脚本侧模板标识统一为 `templates/` 下含扩展名的文件名（T29 验收使用 `findImage("t29-src_crop.png", ...)`），脚本侧不搞两种写法；`findImage` 及后续 `waitImage` 等沿用同一口径，详见 [`docs/T52-findImage-JS对象返回-接口设计.md`](docs/T52-findImage-JS对象返回-接口设计.md) §3.1。
- T28 外部导入 PNG 到 `templates/`：
  - `LocalLibrary.importPngFromUri()`：经 SAF URI 读取流，`ContentResolver`/`OpenableColumns.DISPLAY_NAME` 取显示名并清洗（非 PNG 扩展名统一 `.png`、过滤非法字符、重名追加 `_2`/`_3`）；先写同目录 `.import-*.tmp`，校验 8 字节 PNG 签名与 `BitmapFactory` 可解码后再 `renameTo` 原子落盘，失败清理临时文件并抛可读原因；
  - `TemplateListFragment`：新增“导入模板”按钮（`ACTION_OPEN_DOCUMENT` + `CATEGORY_OPENABLE` + `type="image/png"`，`FLAG_GRANT_READ_URI_PERMISSION`，原生 `startActivityForResult`）；成功显示“已导入：文件名”并刷新列表，取消不提示，失败显示“导入失败：原因”。
- T29 应用内单矩形裁剪并保存 PNG：
  - 新增 `TemplateCropActivity`（`exported=false`，`AndroidManifest.xml` 注册）与自定义 `CropView`：图片 FIT_CENTER 显示、触摸拖动映射源图像素坐标并夹紧到图片显示区域、选区实时显示 `(x, y) w × h`、图片外区域暗化 + 边框/角点；
  - `LocalLibrary.saveCroppedPng()`：校验选区范围后从原图 `Bitmap.createBitmap` 裁剪并以 `PNG`（quality 100）写临时文件、原子改名为 `<源名>_crop.png`（重名追加序号）保存到本地 `templates/`；
  - `TemplateDetailActivity`：“裁剪模板”由占位 Toast 改为启动 `TemplateCropActivity` 并传出文件路径；保存后返回模板列表 `onResume` 重扫可见裁剪产物，脚本 `ScriptHost` 按模板名解析本地 `templates/`（含根目录）可直接 `findImage("..._crop.png", ...)` 加载。
- 验收脚本：
  - `scripts/verify_app_T28.py`：Manifest/版本核对（含 `TemplateCropActivity exported=false`、无 `INTERNET`）→ 安装/清空 → 隐私门禁 → 模板页空态 → SAF 在 Downloads 选择测试 PNG → 页面提示/列表尺寸/落盘字节 sha256 一致断言 → 清理恢复空态 → `logcat -b crash` 检查 → `RESULT: ALL PASS`；
  - `scripts/verify_app_T29.py`：Manifest/版本核对 → 注入 400×300 源模板与加载脚本 → 模板页/详情 → 裁剪页拖动选区 → 保存后校验外部 `templates/t29-src_crop.png` 为有效 PNG 且宽高等于选区 → 返回列表共 2 个模板 → 经系统无障碍设置页开启服务，脚本 `findImage("t29-src_crop.png", ...)` 断言不报 `TEMPLATE_NOT_FOUND` → 关闭服务并清理恢复空态 → `logcat -b crash` 检查 → `RESULT: ALL PASS`。
- 构建与真机证据（HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK）：
  - `JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug` → `BUILD SUCCESSFUL`；`:app` debug APK 9,488,483 字节，sha256 `fe46999732a7db1debd77c0160fc165416ae1d4ceb49121249be7b337516c7d8`；
  - T28：`docs/evidence/app-T28-真机验收.txt`（`RESULT: ALL PASS`）、`docs/evidence/app-T28-manifest-check.txt`、`docs/evidence/app-T28-*.png`；导入 `64×48` PNG 后页面提示/列表/落盘字节一致，清理恢复空态；
  - T29：`docs/evidence/app-T29-真机验收.txt`（`RESULT: ALL PASS`）、`docs/evidence/app-T29-manifest-check.txt`、`docs/evidence/app-T29-*.png`；选区 `(79,74) 181×136` → `t29-src_crop.png` 有效 PNG `181×136` → 列表共 2 个 → 脚本加载成功（未抛 `TEMPLATE_NOT_FOUND`）；关闭无障碍服务并清理恢复初始状态。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T28.py docs/evidence/app-T28-真机验收.txt
bash scripts/run_verify.sh scripts/verify_app_T29.py docs/evidence/app-T29-真机验收.txt
```

## T24 `findMultiColor()` 基准 + 偏移点 ≤8（Wave 1，M2 图色闭环；2026-12-24，真机验收 PASS）

- 范围与约束：按 WBS 实现多点找色（基准色 + 最多 8 个偏移点）；复用 `ColorMatcher` 阈值/相似度语义与 `PixelBuffer`/`RegionConstraints`，不新增整图拷贝；不引入 `INTERNET`/OpenCV/新依赖、不改既有坐标语义/错误码/默认 NCC@0.90、`core-script` 边界未改动。
- `core-image`：新增 `MultiColorMatcher`（同文件含 `ColorOffset`、`MultiColorSearchStats`）：
  - `findMultiColor(firstColor, offsets, source: PixelBuffer, region, threshold/config, limits, stats)`（阈值 `Int` 与 `ColorMatchConfig` 两个重载）：先按 `ColorMatcher` 基准匹配，再逐个校验偏移点 `[dx, dy]` 处颜色；偏移点数 0..8（`MAX_OFFSETS=8`），默认 `CHANNEL_TOLERANCE@10`，算法与 `ColorMatcher` 一致（`CHANNEL_TOLERANCE`/`EUCLIDEAN_DISTANCE`/`SIMILARITY_PERCENT`）；返回源图绝对坐标与基准点 similarity score；未命中返回 `null`，`stats` 可观测（`hitCount`/`scannedPixels`/`baseCandidates`/`offsetChecks`/`offsetCount`/`searchedRegion`/`algorithm`/`threshold`/`elapsedMs`/`parameterError`/`rejected`）；偏移点越界只淘汰候选不崩溃；
  - 失败路径：偏移点 >8 / region 空或完全越界 / 非法 threshold / 区域约束拒绝（超扫描上限/小于最小区域/非法 limits）抛 `IllegalArgumentException`，已释放 buffer 抛 `IllegalStateException`，同时写入 `stats.parameterError`/`rejected`；直接读 `PixelBuffer.rawPixels()` + stride 跳过行尾 padding。
- `:app` 脚本桥（`ScriptHost`）：prelude 与宿主绑定新增 `findMultiColor(firstColor, offsets, region, options)`；`offsets` 为 `[[dx, dy, color], ...]`，`options` 支持 `{threshold?, algorithm?}`；返回标准 JS 对象：稳定字段 `x/y/score` + 扩展字段 `firstColor/offsetCount/algorithm/threshold/region/elapsedMs/scannedPixels/baseCandidates/offsetChecks`；未命中返回 `null`；错误经既有信封由 prelude 抛出（`INVALID_ARGUMENT` / `INVALID_REGION` / `NOT_CONNECTED` / `FRAME_UNAVAILABLE`）；`findColor`/`findImage` 既有语义与错误码未改动。
- 验收脚本与真机探针：
  - `scripts/t24_core_probe/T24CoreProbe.java`：不新增自检页/APK，用 `javac` + `d8` 打进 dex 后在真机上以 `app_process` 直接加载 `core-image` 类，覆盖命中/未命中/绝对坐标/score/stats/偏移越界/≤8 上限/越界与空 region/扫描上限/最小区域/非法 limits/已释放 buffer/三算法与 T23 `ColorMatcher` 逐项一致/alpha 忽略/负偏移/stride padding/stats 重置共 54 项检查；
  - `scripts/verify_app_T24.py`：Manifest/版本核对（`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、相关 Activity `exported=false`、`core-script` 边界未改动、无 OpenCV/新依赖）→ 编译并运行 `T24CoreProbe`（断言 `CORE RESULT: ALL PASS (54 checks)`）→ 安装/清空 → 隐私门禁 → 主界面 → 未连接失败路径 → 经系统无障碍设置页开启 `ScriptLite` → 截真实详情页选取纯色块生成并执行 `findMultiColor` 脚本（命中对象/未命中 `null`/8 偏移点/空偏移/三种算法/参数失败路径）→ 关闭服务并清理恢复空态 → 版本与 `logcat -b crash` 检查 → `RESULT: ALL PASS`。
- 构建与真机证据（HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK）：
  - `JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug` → `BUILD SUCCESSFUL`；`:app` debug APK 9,496,067 字节，sha256 `36ca78c70e68402915da45d36ff073c5c7a00c0e65127988a128c6f1ba71620e`；
  - `docs/evidence/app-T24-真机验收.txt`（`RESULT: ALL PASS`，含核心探针 54 项逐项 PASS 记录）、`docs/evidence/app-T24-manifest-check.txt`、`docs/evidence/app-T24-*.png`；
  - 关键结果：核心探针 54/54 PASS；`findMultiColor` 命中 `(18,202)` score=1.0、默认 `CHANNEL_TOLERANCE@10`、`offsetCount=5`、stats 可观测；未命中 `null`；8 偏移点与空偏移命中；`SIMILARITY_PERCENT@99.9` 与 `EUCLIDEAN_DISTANCE@0` 生效；未连接 `NOT_CONNECTED`、非法 region `INVALID_REGION`、偏移点 >8 `INVALID_ARGUMENT`、region 越界/非法 region/threshold 越界/algorithm 非法/非整数偏移/非法颜色/非法 threshold 字符串均同步抛错；关闭无障碍服务并清理后脚本页/模板页恢复空态。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T24.py docs/evidence/app-T24-真机验收.txt
```

## T30 节点选择器与节点句柄（M3 脚本闭环；2026-12-25，真机验收 PASS）

- 范围与约束：把 `findNodes` 提升为 `core-a11y` 正式选择器/节点句柄接口（不只在 `:app` 层）；补齐 `viewId`/`desc`/`className`/`textContains`/`clickable` 真机验收断言；句柄接口能支撑 T32 的 `.click()`/`.setText()`；失败路径（选择器空、节点不存在、节点已失效）可观测；不新增 `INTERNET`/OpenCV/新依赖、不改已通过的错误码/坐标语义/默认 NCC@0.90、不新增自检页、`core-script` 边界未改动。
- `core-a11y`：
  - 新增 `core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeSelector.kt`：
    - `NodeSelector`（`text`/`textContains`/`viewId`/`description`/`className`/`clickable`，AND 语义）与 `NodeSelectorParser`（空选择器 -> `EMPTY_SELECTOR`，字段类型不符/空字符串 -> `INVALID_SELECTOR`）；
    - `NodeLocator`（子节点下标路径 `path` + 身份指纹：包名/类名/id/desc/bounds，不含 `text` 以兼容 T32 `setText`）；
    - `NodeHandle`（`handleId`/只读快照/`locator`，提供 `resolve()`/`isStale()`，不持有系统 `AccessibilityNodeInfo`）与 `NodeHandleStore`（进程级句柄表，支持清理）；
    - `NodeHandleResolution`（`Alive`/`Stale`/`Failure`）与 `NodeFindResult`（`Success`/`Failure`）；
    - `AccessibilityNodeSelector`：`find(raw, limits, maxResults)` / `find(selector, ...)`（默认 `maxResults=50`、上限 500；`maxDepth`/`maxNodes` 复用 `NodeReadLimits` 默认 32/1000）、`resolveHandle(handleId)`（重新读取活动窗口，包名/路径/身份指纹任一变化 -> `NODE_STALE`）、`clearHandles()`、`handleCount()`；
    - 失败路径统一写入 `AccessibilityServiceStateStore.lastError` 与 `AccessibilityLog`。
  - `AccessibilityServiceState.kt`：`AccessibilityErrorCode` 新增 `EMPTY_SELECTOR`、`INVALID_SELECTOR`、`NODE_NOT_FOUND`、`NODE_STALE`。
- `:app`：
  - `ScriptHost.kt`：`findNodes` 切换为委托 `AccessibilityNodeSelector.find`（保持先检查服务连接：未连接任意选择器 -> `NOT_CONNECTED`，兼容既有 M3 语义）；成功返回 `ok/nodes/nodeCount/truncated` 并新增 `matchedCount/resultsTruncated/maxDepthReached/maxDepth/maxNodes/elapsedMs`；节点对象保留既有字段并新增 `handleId/path`；prelude 为节点对象挂载 `.refresh()` 与 `.isStale()`，另提供全局 `refreshNode(handleOrId)`、`isNodeStale(handleOrId)`，宿主新增 `__sl_resolveNode`/`__sl_isNodeStale` 绑定；`begin()`/`end()` 均调用 `AccessibilityNodeSelector.clearHandles()`，脚本结束后旧 `handleId` 解析返回 `NODE_STALE`；非法选项（如 `maxResults:"abc"`/`maxDepth:-1`）抛 `INVALID_ARGUMENT`，非法 handleId 抛 `INVALID_ARGUMENT`。
  - `ScriptDetailActivity.kt` + `app/src/main/res/values/ids.xml`：既有详情页补充语义 id 与 contentDescription（`script_detail_status`/`script_detail_log`/`script_detail_run`/`script_detail_back`，描述“脚本执行状态/脚本执行日志/执行脚本按钮/返回按钮”）供 `viewId`/`desc` 真机断言，未改 UI 结构/行为、未新增自检页。
- 验收脚本：`scripts/verify_app_T30.py`——Manifest/版本核对（`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、`core-script` 边界未改动、无 OpenCV/新依赖、`core-a11y` 正式接口与四个新错误码、`ScriptHost` 已切换、`app` 复用 `core-a11y`）→ 安装/清空 → 隐私门禁 → 主界面 → 未连接阶段 `findNodes` 任意选择器均抛 `NOT_CONNECTED` → 经系统无障碍设置页开启 `ScriptLite` → 在真实脚本详情页执行脚本断言六类选择条件/AND 组合/返回字段/限制与统计/句柄刷新 → 跨脚本清理后旧 `handleId` 的 `refreshNode()` 抛 `NODE_STALE`、`isNodeStale()=true` → 关闭服务并清理恢复空态 → 已安装版本与 `logcat -b crash` 检查 → `RESULT: ALL PASS`。
- 构建与 Manifest/版本证据：
  - `JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug` → `BUILD SUCCESSFUL`；`:app` debug APK 9,499,679 字节，sha256 `cbc07c86cb13d79ba2faa4e19c2b02d825593bbd4cb710bb901cf4b3df79638d`；
  - `docs/evidence/app-T30-manifest-check.txt`：`versionName=0.2.0-alpha`、`application-label='ScriptLite'`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、`core-script` 边界未改动、无 OpenCV 依赖、`core-a11y` 正式选择器/句柄接口与四个新错误码齐全、`ScriptHost.findNodes` 已切换正式接口、`app` 复用 `core-a11y`。
- 真机证据（HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，验收脚本 `RESULT: ALL PASS`）：
  - 记录：`docs/evidence/app-T30-真机验收.txt`；Manifest：`docs/evidence/app-T30-manifest-check.txt`；截图：`docs/evidence/app-T30-privacy.png`、`app-T30-home.png`、`app-T30-off-result.png`、`app-T30-settings.png`、`app-T30-select-result.png`、`app-T30-stale-result.png`、`app-T30-after-cleanup-settings.png`、`app-T30-home-final.png`；
  - 未开启服务：`findNodes({text:"执行脚本"})`、`findNodes({})`、`findNodes({clickable:"true"})` 均先抛 `NOT_CONNECTED`；
  - 开启服务后：`text`/`textContains`/`viewId`/`desc`/`className`/`clickable`（含 AND 组合）全部命中；`viewId=com.scriptlite.app:id/script_detail_log` 节点 `handleId=5`、`path=[0, 8]`、`bounds={x:70,y:2354,width:1124,height:66}`、`desc=脚本执行日志`、`className=android.widget.TextView`；`textStats=13 1 false 32 1000 2`（`nodeCount=13`、`matchedCount=1`、`resultsTruncated=false`、默认 `maxDepth=32`/`maxNodes=1000`）；`maxResults=2` 截断 `matchedCount=11`/`resultsTruncated=true`/`truncated=false`；`maxDepth=0`、`maxNodes=1` 限深限数生效（`NODE_NOT_FOUND`）；自定义 `maxDepth=20`/`maxNodes=500` 生效；`node.refresh()` 成功且保持同 `handleId`、`node.isStale()=false`；
  - 失败路径：空选择器/仅选项 -> `EMPTY_SELECTOR`，空字符串/非布尔 `clickable` -> `INVALID_SELECTOR`，无匹配/AND 不匹配/`clickable:false` -> `NODE_NOT_FOUND`，非法 `maxResults`/`maxDepth` -> `INVALID_ARGUMENT`；
  - 节点失效：脚本结束后旧 `handleId=5` 的 `refreshNode()` 抛 `NODE_STALE`、`isNodeStale()=true`，非法 handleId 抛 `INVALID_ARGUMENT`；
  - 清理与恢复：经系统无障碍设置页关闭服务（`enabled_accessibility_services` 空、`accessibility_enabled=0`），清理注入文件后脚本页/模板页恢复空态；已安装版本 `0.2.0-alpha`；`logcat -b crash` 无本应用 FATAL。
- 结论：T30 正式节点选择器与节点句柄接口已落地到 `core-a11y` 并串通 `:app` 脚本侧，失败路径与节点失效可观测，为 T31/T32/T33 提供基础；未新增依赖/权限/自检页。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T30.py docs/evidence/app-T30-真机验收.txt
```

## T53 沙箱与白名单（M3 脚本闭环；2026-12-25，真机验收 PASS）

- 范围与约束：不依赖“没有申请 `INTERNET` 权限”当作沙箱，必须有**引擎层白名单**；不新增 `INTERNET`/OpenCV/新依赖、不新增自检页、不改已通过的错误码/坐标语义/默认 NCC@0.90、复用现有 `core-*` 接口；模板标识统一为 `templates/` 下含扩展名的文件名，脚本侧不搞两种写法。
- 隔离方式（MVP 非进程隔离，边界由 QuickJS 执行上下文 + 引擎层白名单构成，见 [`docs/技术方案与接口定义 v0.4.md`](docs/技术方案与接口定义%20v0.4.md)）：
  1. **白名单注入**：`core-script` 新增 `ScriptApiWhitelist(publicApis, internalBindings, blockedGlobals)`；`QuickJsScriptEngine(apiWhitelist = ...)` 下 `defineFunction` 只允许白名单内名字，未列入直接抛 `IllegalArgumentException`，不进入 JS 全局；封存后 `defineFunction` 一律拒绝，防止执行期再注入。
  2. **绑定注入方式**：`:app` 在 `ScriptHost.API_WHITELIST` 声明 14 个公开 API（`log`/`isConnected`/`screenSize`/`capture`/`findImage`/`findImageJson`/`findColor`/`findMultiColor`/`findNodes`/`refreshNode`/`isNodeStale`/`click`/`swipe`/`longPress`）与 `__sl_*` 内部绑定；`ScriptDetailActivity` 创建引擎时传入该白名单 → `host.bind(engine)` 注入 `__sl_*` → 执行 `PRELUDE` 用闭包捕获内部绑定并生成公开 API → 调用 `engine.sealSandbox()` 封存 → 执行用户脚本。
  3. **封存与拦截**：`sealSandbox()` 删除全部非公开宿主绑定（含 `__sl_*`）与危险全局并安装不可配置 getter/setter（`java`/`android`/`javax`/`File`/`Files`/`require`/`process`/`fs`/`os`/`std`/`readFile`/`writeFile`/`open`/`fetch`/`XMLHttpRequest`/`WebSocket`/`HttpURLConnection`/`URL`/`Socket` 等），随后自检：公开 API 均为函数、非白名单名字访问必须抛 `SANDBOX_BLOCKED`，否则脚本执行前即失败，避免白名单与 prelude 漂移。
  4. **违规表现**：访问/写入危险全局或内部桥同步抛 `Error("SANDBOX_BLOCKED: ...")`（可见、可捕获、脚本不崩溃）；未绑定标识为 `undefined`、调用抛 `ReferenceError`；模板加载仍由宿主按 `templates/` 内文件名解析，含 `/`、`\`、`..` 的模板名直接 `INVALID_ARGUMENT`，脚本无法读取 `templates/` 之外路径。
  5. **能力保持**：标准 ECMAScript 内建与既有公开 API 照常可用；`findImage`/`findColor`/`findMultiColor`/`findNodes` 的坐标/错误码/默认 NCC@0.90/返回字段保持既有行为。
- 产品代码：
  - `core-script/src/main/kotlin/com/scriptlite/script/ScriptSandbox.kt`（新增）：`ScriptApiWhitelist`（`publicApis`/`internalBindings`/`blockedGlobals`、`allowsBinding`/`isPublic`、保留全局冲突校验）、`ScriptSandboxReport`、默认危险全局清单。
  - `core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt`：新增 `apiWhitelist` 构造参数（为 `null` 保留给 `:spikes:*` 与内部引擎测试套件，产品宿主强制非空）、`sealed` 标志、`defineFunction` 白名单与封存校验、`sealSandbox()`（安装拦截器 + 运行时自检）；`defineFunction(name, binding)` 签名与既有异常分类不变。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt`：新增 `API_WHITELIST`（14 个公开 API + 14 个 `__sl_*` 内部绑定），`bind()` 校验引擎白名单一致；`PRELUDE` 用闭包捕获 `__sl_*` 后由引擎封存统一拦截内部桥，不再在 prelude 里自行改写全局。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt`：创建 `QuickJsScriptEngine` 时传入 `ScriptHost.API_WHITELIST`，`host.bind(engine)` + `PRELUDE` 后调用 `engine.sealSandbox()` 再执行用户脚本。
  - 未改动：`core-image`/`core-a11y` 既有语义、底部四页导航与隐私门禁；未新增权限/依赖/自检页。
- 验收脚本：`scripts/verify_app_T53.py`——Manifest/版本/权限核对（`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、无 OpenCV/新依赖、核心白名单/封存源码与详情页调用断言）→ 安装/清空 → 隐私门禁 → 主界面 → 未连接阶段执行真实脚本断言 14 个公开 API 可见、危险全局/文件/网络/内部桥访问与写入均抛 `SANDBOX_BLOCKED`、`eval`/`Function` 绕行被拦截、未绑定 API 抛 `ReferenceError`、`capture` 未连接仍抛 `NOT_CONNECTED`、`screenSize=null`、标准 JS 可用 → 经系统无障碍设置页开启 `ScriptLite` → 真实详情页执行脚本断言 `isConnected=true`、`screenSize=1264x2800`、`capture`/`findColor`/`findNodes` 正常、模板路径穿越/绝对路径/反斜杠均 `INVALID_ARGUMENT`、沙箱拦截持续 → 关闭服务并清理恢复空态 → 已安装版本与 `logcat -b crash` 检查 → `RESULT: ALL PASS`。
- 构建与 Manifest/版本证据：
  - `JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug` → `BUILD SUCCESSFUL`；`:app` debug APK 9,501,923 字节，sha256 `829c6dd073728fa97342bd91a8ad8fb2a117186379c164b6ae8ca55bf98453a6`；
  - `docs/evidence/app-T53-manifest-check.txt`：`versionName=0.2.0-alpha`、`application-label='ScriptLite'`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、`core-script` 引擎层白名单/封箱接口与 `defineFunction` 签名兼容、`ScriptHost` 14 项公开白名单、详情页封箱、无 OpenCV/新依赖、`app` 复用既有 core 模块。
- 真机证据（HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，验收脚本 `RESULT: ALL PASS`）：
  - 记录：`docs/evidence/app-T53-真机验收.txt`；Manifest：`docs/evidence/app-T53-manifest-check.txt`；截图：`docs/evidence/app-T53-privacy.png`、`app-T53-home.png`、`app-T53-sandbox-off.png`、`app-T53-settings.png`、`app-T53-sandbox-on.png`、`app-T53-after-cleanup-settings.png`、`app-T53-home-final.png`；
  - 未开启服务：`pubCount=14 missing=`；`blockedJava`/`blockedAndroid`/`blockedFile`/`blockedFetch`/`blockedXhr`/`blockedWs`/`blockedHttp`/`blockedSocket`/`blockedRequire`/`blockedReadFile`/`blockedWriteAssign`/`blockedEval`/`blockedFunction` 与内部桥 `__sl_log`/`__sl_log("x")`/`__sl_findNodes`/`__sl_capture` 全部返回 `ERR:SANDBOX_BLOCKED:`；`unboundType=OK:undefined`、`unboundCall=ERR:'noSuchApi' is not defined`、`unboundWindow=OK:undefined`；`captureOff=ERR:NOT_CONNECTED:`、`screenSizeOff=OK:null`、`formula=OK:3`；
  - 开启服务后：`conn=true`、`screenSize=OK:1264x2800`、`capture=OK:true`、`findColor=OK:`、`findNodes=OK:1 com.scriptlite.app:id/script_detail_log`；`findImage("../secret.png", ...)`/`findImage("/etc/passwd", ...)`/反斜杠路径/`findImageJson("../secret.png", ...)` 均 `ERR:INVALID_ARGUMENT:`；`blockedJavaOn`/`blockedFetchOn`/`internalBridgeOn` 仍 `ERR:SANDBOX_BLOCKED:`；
  - 清理与恢复：经系统无障碍设置页关闭服务（`enabled_accessibility_services` 空、`accessibility_enabled=0`），清理注入文件后脚本页/模板页恢复空态；已安装版本 `0.2.0-alpha`；`logcat -b crash` 无本应用 FATAL。
- 结论：T53 引擎层白名单与沙箱封存已在 `core-script` 落地，并经 `:app` 脚本详情页真实执行验证：正常白名单 API 可用、非白名单/文件/网络/内部桥访问被拒且可观测、失败不崩溃，不依赖 manifest 缺权限；未新增依赖/权限/自检页。后续任务见 T60-T65 章节（2026-12-29 已完成并真机验收）与 [`docs/下一里程碑任务清单.md`](docs/下一里程碑任务清单.md)。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T53.py docs/evidence/app-T53-真机验收.txt
```

## T26 等待类 API `waitColor` / `waitMultiColor` / `waitImage`（M2 图色闭环；2026-12-25，真机验收 PASS）

- 范围与约束：实现轮询、超时、可中断的等待类 API；复用 T23/T24/T25 匹配核心与既有结果对象/错误码（不另起一套）；默认 `timeoutMs=5000`/`pollMs=200`，间隔/超时参数校验可观测；stats/日志记录轮询次数、耗时、最后错误；中断与 T54 对齐（stop 后等待快速返回，不卡满超时）；不新增 `INTERNET`/OpenCV/依赖/自检页，不改既有错误码/坐标语义/默认 NCC@0.90；模板标识仍统一为 `templates/` 下含扩展名的文件名。
- `core-image`：
  - 新增 `core-image/src/main/kotlin/com/scriptlite/image/WaitEngine.kt`：`WaitStats`（`timeoutMs`/`pollMs`/`pollCount`/`elapsedNanos`/`elapsedMs`/`lastError`/`hit`/`timedOut`/`stopped`）、`WaitPoll<Hit/Miss/Failed>`、`WaitEngine.waitFor(timeoutMs=5000, pollMs=200, stopRequested, stats, poll)`；
  - 进入先探测一次（`timeoutMs=0` 仅探测一次），之后按 `pollMs` 间隔；每轮前与等待间隙每 `STOP_CHECK_SLICE_MS=50ms` 检查 stop，stop 返回 `null` 并置 `stopped=true`；超时返回 `null` 并置 `timedOut=true`；`Failed` 写 `lastError`（`CODE: message`）后继续轮询；参数非法（`timeoutMs<0`、`pollMs<=0`）抛 `IllegalArgumentException`；异常路径 `finally` 仍更新耗时。
- `core-script`：
  - `core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt`：新增公开只读 `val isStopRequested: Boolean`（读取 `stopRequested` 停止信号，供宿主在等待轮询中检查；每次 `runEvaluation` 开头仍重置，不影响既有 stop/timeout 语义）。
- `:app`：
  - `app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt`：新增 `waitColor(color, region, options)`、`waitMultiColor(firstColor, offsets, region, options)`、`waitImage(templateName, region, options)` 宿主绑定与 `PRELUDE` 公开 API；`API_WHITELIST` 公开 API 由 14 项扩为 17 项、`__sl_waitColor`/`__sl_waitMultiColor`/`__sl_waitImage` 加入内部绑定；`bind()` 记录 `stopSignal = { engine.isStopRequested }`；每轮经 `captureBlocking()` 取新帧后复用 `matchColorValue`/`matchMultiColorValue`/`matchImageValue`（即 T23/T24/T25 既有匹配逻辑与结果字段）；命中对象附加 `wait` 统计（`outcome/hit/timedOut/stopped/pollCount/elapsedMs/timeoutMs/pollMs/lastError`）；日志输出 `waitColor/waitMultiColor/waitImage outcome=... pollCount=... elapsedMs=... timeoutMs=... pollMs=... lastError=...`（命中附坐标）；参数/region/模板/匹配错误沿用既有错误码与 `{"__err": "CODE: message"}` 信封（未连接先 `NOT_CONNECTED`、模板缺失即时报 `TEMPLATE_NOT_FOUND`、模板路径穿越即时报 `INVALID_ARGUMENT`）；`options` 新增 `timeoutMs`/`pollMs` 严格整数校验（非法转 `INVALID_ARGUMENT`）。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt` + `app/src/main/res/values/ids.xml`：详情页新增“停止脚本”按钮（`script_detail_stop`，contentDescription“停止脚本按钮”），运行时保存 `engineRef` 并在点击后调用 `engine.stop()`，结束后重置按钮；`begin()`/`end()` 与既有清理保持。
- 验收脚本与真机探针：
  - `scripts/t26_core_probe/T26CoreProbe.java`：不新增自检页/APK，`javac` + `d8` 打包 dex 后在真机上以 `app_process` 直接加载 `core-image`，覆盖 46 项 WaitEngine 检查（命中/超时/`pollMs` 间隔/失败后命中/持续失败保留 `lastError`/开始前与等待中 stop 快速返回/参数校验/异常传播/stats 复用与 `timeoutMs=0`）；
  - `scripts/verify_app_T26.py`：Manifest/版本核对（`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、`WaitEngine` 接口/`isStopRequested`/17 项白名单/停止入口、无 OpenCV/新依赖）→ 运行 `T26CoreProbe` → 安装/清空 → 隐私门禁 → 主界面 → 未连接与非法参数失败路径 → 经系统无障碍设置页开启 `ScriptLite` → 截真实详情页生成纯色块与“返回”按钮模板 → 执行主验证脚本（命中/超时 `null`/`timeoutMs=0`/轮询间隔/失败路径/模板标识）→ 点击“停止脚本”打断 8000ms 等待 → 关闭服务并清理恢复空态 → 已安装版本与 `logcat -b crash` 检查 → `RESULT: ALL PASS`。
  - 备注：本机（HONOR API 37）运行 `uiautomator dump` 会短暂解绑已开启的无障碍服务，故验收脚本在等待执行期间静默等待、结束后再读取状态/日志，避免测试工具自身干扰等待中的截图回调；生产脚本执行路径不受影响。
- 构建与 Manifest/版本证据：
  - `JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug` → `BUILD SUCCESSFUL`；`:app` debug APK 9,522,063 字节，sha256 `5bf7136fd5f6a958aeef4b8af91700c808baf8c272f481c8ca93efb9f5e06665`；
  - `docs/evidence/app-T26-manifest-check.txt`：`versionName=0.2.0-alpha`、`application-label='ScriptLite'`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptDetailActivity exported=false`、`WaitEngine` 正式接口、`isStopRequested`、`ScriptHost` wait API 进入公开/内部白名单与 `PRELUDE`、详情页停止入口、无 OpenCV/新依赖、`app` 复用既有 core 模块。
- 真机证据（HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，验收脚本 `RESULT: ALL PASS`）：
  - 记录：`docs/evidence/app-T26-真机验收.txt`；Manifest：`docs/evidence/app-T26-manifest-check.txt`；截图：`docs/evidence/app-T26-privacy.png`、`app-T26-home.png`、`app-T26-off.png`、`app-T26-settings.png`、`app-T26-main.png`、`app-T26-stop.png`、`app-T26-after-cleanup-settings.png`、`app-T26-home-final.png`；
  - 核心探针：`CORE RESULT: ALL PASS (46 checks)`；
  - 未开启服务：`pubCount=17 missing=`；`wcOff`/`wmcOff`/`wiOff` 均 `ERR:NOT_CONNECTED:`；负/小数/字符串 `timeoutMs`、`0`/负/`null` `pollMs`、非法 region/color/threshold/offsets/algorithm 均按既有错误码同步抛出；
  - 开启服务后：`waitColor`/`waitMultiColor` 命中 `(18,202)` score=1.0（`wait` 统计齐全），`waitImage("t26-btn.png")` 命中 `(60,2565)` score=0.9986（默认 NCC@0.90、`1144x175`、`searchedPixels=282940`）；`wcNull`/`wmcNull`/`wiNull` 超时返回 `null`，日志 `outcome=timeout`、`pollCount`、`elapsedMs` 覆盖 `timeoutMs`、`timeoutMs`/`pollMs`/`lastError=none`；`timeoutMs=0` 单次探测命中；同为 900ms 超时 `pollMs=50` 轮询 3 次（约 1086ms）、`pollMs=800` 仅 1 次（约 908ms）；`threshold` 越界/偏移 >8/负 `timeoutMs`/模板路径穿越均 `INVALID_ARGUMENT`，缺失模板 `TEMPLATE_NOT_FOUND`；
  - stop 打断：点击“停止脚本”后 1.76s 内结束（等待 `timeoutMs=8000`），日志 `waitColor outcome=stopped pollCount=5 elapsedMs=1797.5 lastError=none`，状态 `ScriptStoppedException`，未卡满超时；
  - 清理与恢复：关闭服务并清理注入文件后脚本页/模板页恢复空态；已安装版本 `0.2.0-alpha`；`logcat -b crash` 无本应用 FATAL。
- 结论：T26 等待类 API 以 `core-image` 正式 `WaitEngine` 落地并接入 `:app` 脚本宿主，命中/超时/可中断/非法参数/轮询间隔与统计日志均经真机验证，复用既有匹配结果/错误码与默认 NCC@0.90；未新增依赖/权限/自检页。后续任务见 T60-T65 章节（2026-12-29 已完成并真机验收）与 [`docs/下一里程碑任务清单.md`](docs/下一里程碑任务清单.md)。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T26.py docs/evidence/app-T26-真机验收.txt
```

## T31 `exists()` / `waitExist()` 节点存在与等待（M3 脚本闭环；2026-12-25，真机验收 PASS）

- 范围与约束：`exists(selector)` 返回布尔值、`waitExist(selector, timeoutMs?, pollMs?)` 轮询并返回节点或超时/stop 的 `null`；必须复用 T30 选择器与 T26 `WaitEngine`/stop 中断，不另写轮询；区分节点不存在（`exists=false`，不抛 `NODE_NOT_FOUND`）、等待超时（返回 `null`）、等待被 stop（返回 `null` 且日志 `outcome=stopped`）；未连接/空选择器/非法字段/非法参数可观测；不新增依赖/权限/自检页，不改既有错误码/坐标语义/默认 NCC@0.90，`core-script` 边界未改动。
- 产品代码：
  - `core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeSelector.kt`：新增 `NodeExistsResult` 与正式 `AccessibilityNodeSelector.exists(selector, limits)`（复用 `NodeSelectorParser` 解析、失败路径写 `lastError`/日志；无匹配返回 `exists=false`，未连接优先 `NOT_CONNECTED`）。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt`：新增 `exists`/`waitExist` 宿主绑定与 `PRELUDE` 公开 API；`waitExist` 支持位置参数与 `{timeoutMs, pollMs}` 选项，使用 `WaitEngine.waitFor(stopRequested = { engine.isStopRequested })` 轮询，命中复用 `findNodes` 节点对象并附加 `wait` 统计，日志输出 `waitExist outcome=hit|timeout|stopped pollCount elapsedMs timeoutMs pollMs lastError`；公开 API 白名单扩为 19 项（新增 `exists`/`waitExist`）、内部绑定同步新增 `__sl_exists`/`__sl_waitExist`。
- 验收脚本：`scripts/verify_app_T31.py`——Manifest/版本/核心接口核对（`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`NodeExistsResult` 正式接口、`WaitEngine` 保留、`ScriptHost.waitExist` 复用 `WaitEngine.waitFor` 与 stop 信号、公开/内部白名单同步、无自检页/新依赖）→ 安装/清空 → 隐私门禁 → 主界面 → 未开启服务 `exists`/`waitExist` 任意选择器先抛 `NOT_CONNECTED` → 开启服务后在真实详情页执行脚本断言 `exists` 命中/未命中与失败路径、`waitExist` 命中/options/超时/`pollMs` 间隔/非法参数 → 点击“停止脚本”打断 `timeoutMs=8000` 等待 → 关闭服务并清理恢复空态 → 已安装版本与 `logcat -b crash` 检查 → `RESULT: ALL PASS`。
- 真机证据（HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，验收脚本 `RESULT: ALL PASS`）：
  - 记录：`docs/evidence/app-T31-真机验收.txt`；Manifest：`docs/evidence/app-T31-manifest-check.txt`；截图：`docs/evidence/app-T31-privacy.png`、`app-T31-home.png`、`app-T31-off.png`、`app-T31-settings.png`、`app-T31-main.png`、`app-T31-stop.png`、`app-T31-after-cleanup-settings.png`、`app-T31-home-final.png`；
  - 未开启服务：`exists`/`waitExist` 任意选择器均先抛 `NOT_CONNECTED`；
  - 开启服务后：`exists` 命中 `true`/未命中 `false`（不抛 `NODE_NOT_FOUND`），空选择器 `EMPTY_SELECTOR`、非法字段 `INVALID_SELECTOR`、非法选项 `INVALID_ARGUMENT`，`findNodes` 未命中仍 `NODE_NOT_FOUND`；`waitExist` 命中返回节点（`handleId=1`、`text=执行脚本`、含 `.refresh/.click/.isStale=false`）与 `wait` 统计 `outcome=hit pollCount=1`，options 对象形式同样命中；`timeoutMs=400` 超时返回 `null`（约 402ms），`pollMs=100`/`300` 轮询次数 4/2，日志 `outcome=timeout lastError=none`；非法 `timeoutMs`/`pollMs` 均 `INVALID_ARGUMENT`；
  - stop 打断：点击“停止脚本”后 1.76s 内结束（等待 `timeoutMs=8000`），日志 `outcome=stopped pollCount=18 elapsedMs=1825.5`；
  - 清理与恢复：关闭服务并清理注入文件后脚本页/模板页恢复空态；已安装版本 `0.2.0-alpha`；`logcat -b crash` 无本应用 FATAL。
- 结论：T31 复用 T30 选择器与 T26 `WaitEngine`/stop 中断落地 `exists`/`waitExist`，节点不存在/等待超时/等待停止三种结果可区分，参数与连接错误可观测；未新增依赖/权限/自检页。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T31.py docs/evidence/app-T31-真机验收.txt
```

## T32 节点 `.click()` / `.setText()`（M3 脚本闭环；2026-12-25，真机验收 PASS）

- 范围与约束：节点句柄暴露 `.click()`/`.setText(text)`；基于 T13 手势与 T30 节点 `performAction`，`click` 优先节点 `performAction(ACTION_CLICK)`，失败可回退 T13 bounds 坐标点击并记录 `fallbackReason`；失效句柄返回 `NODE_STALE`、未连接 `NOT_CONNECTED`；`setText` 参数校验与不可编辑节点失败原因可观测；不新增依赖/权限/自检页，不改既有错误码/坐标语义/默认 NCC@0.90，`core-script` 边界未改动；跨脚本失效语义与 T30 一致。
- 产品代码：
  - `core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeSelector.kt`：新增 `NodeActionResult`（`Success`/`Failure`，含 `ok/action/method/fallback/fallbackReason/handleId/x/y/elapsedMs` 等）、`NodeHandle.click()`/`setText()` 与 `AccessibilityNodeSelector.click(handleId)`/`setText(handleId, text)`；`click` 先检查连接再 `lookupRawNode`（缺失/窗口/路径/身份变化 -> `NODE_STALE`），`performAction(ACTION_CLICK)` 返回 false 或异常时，非主线程回退 `AccessibilityGestureExecutor.click` 到 bounds 中心并记录 `fallback=true`/`fallbackReason`；主线程拒绝同步回退抛 `NODE_ACTION_FAILED`；`setText` 校验连接/句柄/`node.isEditable`，不可编辑抛 `NODE_NOT_EDITABLE`（原因含 `editable=false`/`enabled`/`className`），随后 `ACTION_SET_TEXT`，失败抛 `NODE_ACTION_FAILED`。
  - `core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeReader.kt`：节点快照新增 `editable`（读取 `node.isEditable`）。
  - `core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityServiceState.kt`：`AccessibilityErrorCode` 新增 `NODE_ACTION_FAILED`、`NODE_NOT_EDITABLE`。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt`：`PRELUDE` 为节点句柄挂载 `.click()`/`.setText(text)`，新增内部绑定 `__sl_nodeClick`/`__sl_nodeSetText` 并加入 `API_WHITELIST.internalBindings`；宿主 `nodeClick`/`nodeSetText` 校验 handleId/text 类型（缺参/数字/null/非法 handleId -> `INVALID_ARGUMENT`），透传 core 动作结果并输出 `node click`/`node setText`/`node action` 日志；节点对象返回 `editable` 字段。
- 验收脚本：`scripts/verify_app_T32.py`——Manifest/版本/核心接口核对（`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`NodeActionResult`/`click`/`setText` 正式接口、`NODE_ACTION_FAILED`/`NODE_NOT_EDITABLE` 错误码、`editable` 字段、`ScriptHost` prelude/绑定/白名单同步、无自检页/新依赖/`core-script` 边界未改动）→ 安装/清空 → 隐私门禁 → 主界面 → 未开启服务回归 `findNodes` 仍 `NOT_CONNECTED` → 开启服务后跨应用系统设置真实节点验证旧 handle `NODE_STALE`、`performAction` 点击成功跳转、不可点击节点坐标回退、可编辑节点 `setText` 真实生效/刷新、不可编辑 `NODE_NOT_EDITABLE`、参数/句柄 `INVALID_ARGUMENT` → 脚本运行中清空服务真实断开后 handle `click`/`setText` 抛 `NOT_CONNECTED`、`waitExist` 超时返回 `null` → 清理恢复空态 → 已安装版本与 `logcat -b crash` 检查 → `RESULT: ALL PASS`。
- 真机证据（HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，验收脚本 `RESULT: ALL PASS`）：
  - 记录：`docs/evidence/app-T32-真机验收.txt`；Manifest：`docs/evidence/app-T32-manifest-check.txt`；截图：`docs/evidence/app-T32-privacy.png`、`app-T32-home.png`、`app-T32-off.png`、`app-T32-settings.png`、`app-T32-settings-search.png`、`app-T32-main.png`、`app-T32-disconnect.png`、`app-T32-home-final.png`；
  - 跨应用真实节点：旧 ScriptLite handle `click()`/`setText()` 均 `NODE_STALE`、`isStale()=true`；设置页蓝牙 tile 节点句柄 `handleId=7` `performAction` 点击成功并跳转蓝牙页（`clickEffect=true 本设备名称`），“向上导航”节点 `click()` 成功返回设置根页；可编辑节点 `editable=true clickable=true android.widget.AutoCompleteTextView`，`setText("ScriptLiteT32")` 返回 `ok=true action=setText method=performAction fallback=false` 并真实打开搜索结果页，`refresh()` 文本一致/节点存活，第二次 `setText("T32-OK")` 更新成功；不可编辑节点 `.setText()` 抛 `NODE_NOT_EDITABLE`，缺参/数字/null/非法 handleId 均 `INVALID_ARGUMENT`；不可点击 `SearchView` 坐标回退成功 `method=gesture_click fallback=true fallbackReason=performAction(ACTION_CLICK) 返回 false`；
  - 运行中断开：`waitExist` 超时返回 `null`（实测 3501ms），`isConnected=false`，已持有 handle 的 `click()`/`setText()` 均抛 `NOT_CONNECTED` 并记录 node action failure；
  - 清理与恢复：关闭服务并清理注入文件后脚本页/模板页恢复空态；已安装版本 `0.2.0-alpha`；`logcat -b crash` 无本应用 FATAL。
- 结论：T32 节点 `.click()`/`.setText()` 已通过 `core-a11y` 正式接口与 `ScriptHost` 脚本句柄包装落地，`performAction` 优先、坐标回退可观测、失效/未连接/不可编辑/参数错误路径齐全，跨应用真实节点点击与输入均生效；未新增依赖/权限/自检页。后续任务见 T60-T65 章节（2026-12-29 已完成并真机验收；T42 已于 2026-12-28 完成）。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T32.py docs/evidence/app-T32-真机验收.txt
```

## T54 统一阻塞 API 中断机制（M3 脚本闭环；2026-12-28，真机验收 PASS）

- 范围与约束：把 `wait*`/`sleep`/图色匹配/节点遍历与操作/手势/截图等阻塞路径统一到同一套停止检查机制；所有阻塞 API 明确停止语义（返回 `null`/无宿主错误，最终由 `engine.stop()` 以 `ScriptStoppedException` 收尾）；覆盖重复 stop、脚本结束后 stop、stop 后重跑可观测；不新增依赖/权限/自检页，不改既有错误码/默认参数/坐标语义/默认 NCC@0.90，不改变 `core-a11y`/`core-image`/`core-script`/`app` 跨模块依赖。
- 产品代码：
  - `core-image/src/main/kotlin/com/scriptlite/image/WaitEngine.kt`：公开 `awaitInterruptible(timeoutMs, stopRequested, onCancelled, awaitSlice)` 与私有 `awaitInterruptibly`（`AwaitStatus = COMPLETED/TIMED_OUT/STOPPED`），统一 50ms 分片 stop 检查与取消回调；`sleepInterruptible`/`waitFor` 共用同一实现。
  - `core-image` 匹配循环：`ImageMatcher.findImage`、`TemplateMatcher.findImage`、`Matchers.kt`（`NccMatcher`/`SadMatcher`）、`ColorMatcher.findColor`/`findAllColors`/`scan`、`MultiColorMatcher.findMultiColor` 增加可选 `stopRequested: () -> Boolean = { false }` 检查点（默认不改变既有行为）。
  - `core-a11y`：`AccessibilityNodeReader.readActiveWindow(limits, stopRequested)` 与 `AccessibilityNodeSelector.find`/`exists`/`click`/`setText`/`resolveHandle`/`lookupRawNode`/`containsSelectorMatch`/`gestureClick` 增加可选停止钩子并产出 `INTERRUPTED`（手势回退按 50ms 分片），由宿主映射为脚本 `null`。
  - `core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt`：首次 `stop()` CAS 记录时间戳，重复 `stop()` 幂等重发 `interruptEvaluation()` 不重置首次时间，每次 `runEvaluation` 重置停止状态。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt`：`captureBlocking`/`runGesture` 统一改用 `WaitEngine.awaitInterruptible` + 取消请求；全部阻塞绑定接入 `stopSignal`，停止返回 `null`/无宿主错误并记 `<api> outcome=stopped elapsedMs=...`；`PRELUDE`/20 项公开 API 白名单不变。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt`：停止按钮始终可点；`requestStop()` 记录首次请求时间与累计次数，状态显示 `stop 请求 N 次，响应耗时 Mms`；未执行时提示 `未在执行（忽略停止请求）`；新执行重置 stop 状态。
- 验收脚本：`scripts/verify_app_T54.py`——Manifest/源码核对（版本/权限/无 INTERNET、统一 `WaitEngine.awaitInterruptible` 与各模块 stop 检查点、无跨模块依赖变化、20 项公开 API 不变、`ScriptDetailActivity exported=false`、无自检页/OpenCV/新依赖）→ 安装/清空/隐私门禁 → 开启无障碍服务 → 逐项测量 18 个阻塞 API 停止响应 → 重复 stop → 结束后 stop → stop 后重跑 → 关闭服务/清理恢复空态 → 版本与 `logcat -b crash` 检查 → `RESULT: ALL PASS`。
- 构建与 Manifest 证据：`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug`；APK 9,568,199 字节，sha256 `4626dfdad06992769807eddb47b63a4f87d5fb451c5f71d9865e269e3cfc4ac9`；`docs/evidence/app-T54-manifest-check.txt` 全部 PASS。
- 真机证据（HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，验收脚本 `RESULT: ALL PASS`）：
  - 记录：`docs/evidence/app-T54-真机验收.txt`；Manifest：`docs/evidence/app-T54-manifest-check.txt`；截图：`docs/evidence/app-T54-stop-sleep.png`、`app-T54-repeat-stop.png`、`app-T54-stop-after-end.png`、`app-T54-rerun.png`；
  - 18 个阻塞 API 停止响应：`sleep=27ms, waitColor=2ms, waitMultiColor=2ms, waitImage=14ms, waitExist=38ms, capture=58ms, findImage=8ms, findColor=4ms, findMultiColor=3ms, findNodes=4ms, exists=7ms, refreshNode=3ms, isNodeStale=6ms, node.click=26ms, node.setText=2ms, click=7ms, swipe=46ms, longPress=52ms`（均 < 2000ms，`ScriptStoppedException` 收尾）；
  - 重复 stop 显示 `stop 请求 2 次，响应耗时 21ms` 且 `sleep outcome=stopped` 仅 1 条；结束后 stop 提示 `未在执行（忽略停止请求）` 并保留日志；stop 后重跑 `rerunDone=251 ret=undefined`、`sleep outcome=done requestedMs=250`；
  - 清理与恢复：关闭服务并清理注入文件后恢复空态；已安装版本 `0.2.0-alpha`；`logcat -b crash` 无本应用 FATAL。
- 结论：T54 统一阻塞中断机制已在 `core-image`/`core-a11y`/`core-script`/`:app` 落地并真机验收通过，重复 stop、结束后 stop 与 stop 后重跑均可观测；未新增依赖/权限/自检页。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T54.py docs/evidence/app-T54-真机验收.txt
```

## T55 日志回传与错误堆栈（M3 脚本闭环；2026-12-28，真机验收 PASS）

- 范围与约束：日志回调携带级别/毫秒时间戳并保持产生顺序，异常时日志不丢失；`ScriptEvaluationException` 的 `file`/`line`/`column`/`stack` 完整传播并在 UI 可读；日志面板实时更新且清空生效；增加大日志行数/字节/单条长度上限保护；不新增依赖/权限/自检页，不改既有错误码/默认参数/坐标语义与 20 项公开 API 白名单。
- 产品代码：
  - `app/src/main/kotlin/com/scriptlite/app/ScriptLog.kt`（新增）：`ScriptLogLevel` INFO/WARN/ERROR；`ScriptLogEntry(sequence, timestampMs, level, message)` 与 `formatLine()` = `[HH:mm:ss.SSS][LEVEL] message`；线程安全 `ScriptLogBuffer` 限制 2000 行 / 512KiB / 单条 4096 字符，超限淘汰最旧并记录 `droppedCount`/`truncatedEntries`，支持 `clear()`/`snapshot()`。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt`：构造参数 `onLog: (ScriptLogEntry) -> Unit`；`emitLog` 统一附加顺序号/时间戳/级别；用户 `log` 为 INFO，wait/sleep/节点事件按 INFO/WARN/ERROR 输出；`logError` 供异常摘要使用。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt`：改用 `ScriptLogBuffer` + 主线程 `Handler` 合并增量渲染（`AtomicBoolean renderScheduled`）实时刷新；日志区固定 240dp 高度可滚动；新增“清空日志”按钮（`script_detail_log_clear`，`res/values/ids.xml` 同步），运行中清空不影响脚本且旧日志不复活；异常时展示 `ScriptEvaluationException` 文件/行/列/完整堆栈、追加 ERROR 摘要日志并保留异常前日志。
- 验收脚本：`scripts/verify_app_T55.py`——Manifest/源码核对（版本/权限/无 INTERNET、`ScriptLog` 能力、统一日志回调与异常摘要、实时/清空/堆栈 UI、20 项公开 API 不变、`ScriptDetailActivity exported=false`、无自检页/OpenCV/新依赖）→ 实时日志 → 运行中清空 → 异常堆栈 → 大日志行数 → 单条超长截断 → 关闭服务/清理恢复空态 → 版本与 `logcat -b crash` 检查 → `RESULT: ALL PASS`。
- 构建与 Manifest 证据：`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug`；APK 9,568,199 字节，sha256 `4626dfdad06992769807eddb47b63a4f87d5fb451c5f71d9865e269e3cfc4ac9`；`docs/evidence/app-T55-manifest-check.txt` 全部 PASS。
- 真机证据（HONOR PPG-AN00 / Android 17 API 37，1264x2800，只安装 `:app` debug APK，验收脚本 `RESULT: ALL PASS`）：
  - 记录：`docs/evidence/app-T55-真机验收.txt`；Manifest：`docs/evidence/app-T55-manifest-check.txt`；截图：`docs/evidence/app-T55-realtime.png`、`app-T55-clear.png`、`app-T55-error-stack.png`、`app-T55-large-log.png`、`app-T55-long-entry.png`、`app-T55-home-final.png`；
  - 实时日志：结束前读到 `rt-1`/`rt-2`，完成顺序 `rt-1, rt-2, rt-end`、级别 INFO、时间戳 `14:21:22.313 → 14:21:34.319` 单调不减；
  - 清空：运行中显示 `日志：（已清空）` 且旧日志消失，后续 `clr-after`/`clr-end` 追加且不复活；
  - 异常堆栈：状态与日志展示 `ScriptEvaluationException` 文件 `t55-error.js` 行 5 列 4、完整堆栈及 ERROR 摘要（含 file/line/column/stack），保留 `err-before` 与 WARN `sleep outcome=invalid`；
  - 大日志保护：2300 条仅保留最新 2000 条（`big-300..big-2299`）并显示省略最旧 300 条；6000+ 字符单条截断为 4106 字符并显示“（单条日志已截断）”/“1 条超长日志已截断”，后续 `long=done` 保留；
  - 清理与恢复：关闭服务并清理注入脚本后恢复空态；已安装版本 `0.2.0-alpha`；`logcat -b crash` 无本应用 FATAL。
- 结论：T55 结构化日志回调、错误堆栈 UI、实时日志面板与清空、有界大日志保护均已落地并真机验收通过；未新增依赖/权限/自检页。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T55.py docs/evidence/app-T55-真机验收.txt
```

## T60-T65 脚本 CRUD、WebView 编辑器、脚本与模板管理页（M3 脚本闭环；2026-12-29，真机验收 PASS）

- 范围与约束：T60 `scripts/` CRUD（新建/保存/重命名/删除、重名处理、原子写、路径校验，保持既有 `LocalLibrary` 扫描/排序/详情只读行为）；T61 WebView 脚本编辑器（新建/打开/保存、内容与磁盘一致、错误提示、JS 语法高亮、列表联动刷新）；T62 脚本列表删除与刷新；T63 运行/停止状态联动由编辑器“保存并运行”接入详情页统一执行入口；T64 复用 `ScriptDetailActivity` 既有日志面板/清空，不新增第二套日志实现；T65 模板列表删除与空态。不新增 `INTERNET`/OpenCV/依赖/自检页，不改已通过错误码/默认参数/坐标语义与 20 项公开 API 白名单；`ScriptEditorActivity`/`ScriptDetailActivity` 等均 `exported=false`。
- 产品代码：
  - `app/src/main/kotlin/com/scriptlite/app/ScriptStore.kt`（新增）：`validateName` 拒绝空名/超长/`..`/路径分隔符/隐藏文件/非法字符并规范 `.js`/`.mjs`；`createScript`/`saveNamedScript` 重名自动追加 `_2/_3`；`saveScript` 同目录临时文件 + `fsync` + 原子替换（失败清理）；`renameScript` 目标重名拒绝不覆盖；`deleteScript`/`readScript`/`isEditableScript` 校验 `scripts/` 父目录与扩展名，拒绝路径越界；统一复用 `LocalLibrary.scriptsDir`。
  - `feature-editor/src/main/assets/editor.html`（新增）与 `feature-editor/src/main/kotlin/com/scriptlite/editor/EditorAssets.kt`（新增）：本地 `<textarea>` 编辑区 + 语法高亮叠层（comment/string/keyword/number/builtin）+ `window.ScriptLiteEditor`（`isReady`/`setValue`/`getValue`/`focusEditor`）与 `window.ScriptBridge`（`onEditorReady`/`onEditorInput`/`save`/`run`/`stop`/`getScripts`）。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptEditorActivity.kt`（新增，`exported=false`）：WebView 加载本地 HTML，`javaScriptEnabled=true`、`blockNetworkLoads=true`、`allowFileAccess=false`、`allowContentAccess=false`、`domStorageEnabled=false`；原生脚本名输入框与“新建脚本/打开脚本/保存脚本/重命名/保存并运行/返回”按钮；未保存修改确认、打开脚本对话框、重名/路径穿越/未就绪错误提示；保存走 `ScriptStore`；“保存并运行”带 `EXTRA_AUTO_RUN=true` 进入 `ScriptDetailActivity`。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt`：新增 `EXTRA_AUTO_RUN` 自动执行、`script_detail_edit` “编辑脚本”入口、`onResume` 刷新文件信息/内容预览；既有 `ScriptLogBuffer`/主线程合并日志渲染/清空/停止/异常堆栈/20 项 API 行为保持不变。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptListFragment.kt`：顶部“新建脚本”入口（`script_list_new`）、行内标题/副标题仍点击进入详情、行内“编辑”“删除”、删除二次确认（`确认删除`/`取消`）、删除后“已删除：xxx”提示与刷新/空态、`onResume` 重新扫描。
  - `app/src/main/kotlin/com/scriptlite/app/TemplateListFragment.kt` 与 `Ui.kt`：模板行新增“删除”按钮与二次确认；`LocalLibrary.deleteTemplate` 校验 `templates/` 父目录与图片扩展名后删除并刷新/恢复空态。
  - `app/src/main/kotlin/com/scriptlite/app/HomeFragment.kt`：首页脚本/模板介绍文案更新为当前已开放的新建/编辑/保存/删除与导入/裁剪/删除能力。
  - `app/src/main/AndroidManifest.xml`：注册 `ScriptEditorActivity`（`exported=false`、`adjustResize`），权限仅 `SYSTEM_ALERT_WINDOW`；`app/src/main/res/values/ids.xml` 新增编辑器/列表/详情语义 id。
  - 兼容性调整（经用户明确授权）：`app`/`core-a11y`/`core-image`/`core-script`/`feature-editor` 的 `minSdk` 由 30 调整为 29，`AboutFragment` 最低系统文案改为“Android 10（API 29） · 目标 API 34（截图需 Android 11+）”，用于在当前 API 29 真机完成本轮真机验收；截图/无障碍能力仍按原 Android 11+ 语义使用（T20 等既有验收结论不变）。
- 验收脚本：`scripts/verify_app_T60.py`（Manifest/源码核对 + 脚本空态 → 新建 `new_script.js` → 重名 `new_script_2.js` → `../evil.js`/`sub/dir.js` 路径穿越拒绝 → 重命名 `renamed.js` → 保存内容 `var a = 1` 与磁盘逐字符一致 → 取消/确认删除、`已删除` 提示、全部删除恢复空态 → 注入 `t60-del.png` 模板并确认删除恢复空态 → 清理/崩溃日志检查）与 `scripts/verify_app_T61.py`（Manifest/源码/安全设置核对 + 新建 `t61-edit.js` 输入保存与磁盘一致 → 列表“编辑”重开显示“已打开（9 字符）”→ 追加 `2` 保存为 `var a = 12` → 打开对话框加载 `t61-open.js` 追加保存为 `var open = 23` → 语法高亮页面截图 → 重名重命名/路径穿越保存错误提示且不覆盖 → `t61-run.js`“保存并运行”自动进入详情页执行完成、日志面板显示 `[INFO] 123`、按钮齐全 → 详情页“编辑脚本”返回加载 → 清理/恢复空态/崩溃日志检查）。
- 构建与 Manifest 证据：`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug` → `BUILD SUCCESSFUL`；`:app` debug APK 9,960,529 字节，sha256 `c21d16edc887be1b6165317b23a4502109b261564e662f395d55cba3e41e98cf`；`docs/evidence/app-T60-manifest-check.txt`、`docs/evidence/app-T61-manifest-check.txt` 全部 PASS（版本 `0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、`ScriptEditorActivity` 等 `exported=false`、20 项公开 API 不变、无自检页/OpenCV/新依赖）。
- 真机证据（ONEPLUS A5010 / Android 10 API 29，1080×2160，只安装 `:app` debug APK，验收脚本 `RESULT: ALL PASS`；APK 字节数/sha256 与上述构建一致）：
  - 记录：`docs/evidence/app-T60-真机验收.txt`、`docs/evidence/app-T61-真机验收.txt`；Manifest：`docs/evidence/app-T60-manifest-check.txt`、`docs/evidence/app-T61-manifest-check.txt`；截图：`docs/evidence/app-T60-editor-new.png`、`app-T60-path-traversal-reject.png`、`app-T60-editor-save-rename.png`、`app-T60-delete-notice.png`、`app-T60-empty-after-delete.png`、`app-T60-template-delete-empty.png`、`app-T60-home-final.png`、`app-T61-editor-typing.png`、`app-T61-editor-save.png`、`app-T61-syntax-highlight.png`、`app-T61-error-prompt.png`、`app-T61-run-detail-log.png`、`app-T61-home-final.png`；
  - T60/T62/T65：空态（共 0 个脚本文件）→ 新建 `new_script.js` 空文件落盘、返回列表刷新为 1 个；重名新建落盘 `new_script_2.js` 并提示重名追加；`../evil.js` 与 `sub/dir.js` 均被拒绝且越界/两套存储根目录均无文件；重命名 `new_script_2.js → renamed.js`（旧文件消失/新文件存在）、保存后磁盘逐字符等于 `var a = 1`；取消删除保留文件、确认删除后磁盘消失并显示“已删除：renamed.js”、删完恢复“共 0 个脚本文件/暂无脚本”；模板删除取消/确认流程通过、`t60-del.png` 磁盘消失并恢复“共 0 个模板文件/暂无模板”；
  - T61/T63/T64：新建 `t61-edit.js` 经 WebView `<textarea>` 输入 `var a = 1`（状态：未保存修改（9 字符））→ 保存后磁盘逐字符一致；列表“编辑”重开状态“已打开（9 字符）”→ 追加 `2` 保存为 `var a = 12`；打开 `t61-open.js`（`var open = 2`）追加 `3` 保存为 `var open = 23`；`t61-color.js` 语法高亮截图；重命名为已存在 `t61-edit.js` 提示“同名脚本已存在”且不覆盖，保存 `../escape.js` 提示“脚本名非法”且双根目录无越界文件；`t61-run.js` 点击“保存并运行”进入 `ScriptDetailActivity` 自动执行完成，既有日志面板显示 `[INFO] 123`，保留“执行脚本/停止脚本/清空日志/编辑脚本”，详情页“编辑脚本”回到 WebView 编辑器加载 `t61-run.js`；
  - 清理与恢复：两轮均清理 `scripts/`、`templates/` 注入文件并恢复脚本/模板空态；无障碍服务保持关闭（`enabled_accessibility_services=null`、`accessibility_enabled=0`）；`logcat -b crash` 无本应用 FATAL。
- 结论：T60/T61/T62/T63/T64/T65 已全部落地并真机验收通过；脚本 CRUD 原子写/路径穿越拒绝/内容一致性/列表刷新/编辑器语法高亮/错误提示/详情日志面板复用与模板删除均闭环，未新增依赖/权限/自检页。下一步待用户确认后进入 T70/T71。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T60.py docs/evidence/app-T60-真机验收.txt
bash scripts/run_verify.sh scripts/verify_app_T61.py docs/evidence/app-T61-真机验收.txt
```

## T70/T71 悬浮窗权限引导与悬浮控制条（M3 脚本闭环；2026-12-30，真机验收 PASS）

- 范围与约束：T70 悬浮窗权限未授权提示 + 跳转系统悬浮窗权限设置，授权后可用；T71 悬浮运行控制条显示脚本状态、停止按钮、拖动与权限撤销处理，状态与脚本运行一致、停止有效。T70/T71 均落正式模块，不新增自检页；不改已通过错误码/默认参数/坐标语义与 20 项公开 API 白名单；不新增 `INTERNET`/OpenCV/依赖；Manifest 仍仅 `SYSTEM_ALERT_WINDOW` + 无障碍服务，内部 Activity 均 `exported=false`。
- 截图能力边界（`minSdk 29` 接受条件）：`core-a11y` `ScreenshotCapability` 以 `Build.VERSION_CODES.R`（API 30 / Android 11+）为 `MIN_API`，统一文案“截图功能需 Android 11+（当前系统 API N）…”；`ScreenshotProvider` 在连接检查前返回 `SCREENSHOT_CONFIG_INVALID`，`ScriptHost.captureBlocking()` 同样拦截；首页/产品自检/阶段 B/T27/脚本详情页展示持久提示，`ProductCheckActivity`/`StageBActivity`/`T27Activity` 的一键链路在 API<30 时短路并提示“完整链路未执行：…需 Android 11+…”且不崩溃/不静默失败；详情页未连接截图时仍可正常执行脚本；`AboutFragment` 注明“最低系统：Android 10（API 29） · 目标 API 34（截图需 Android 11+）”。
- 产品代码：
  - `core-a11y/src/main/kotlin/com/scriptlite/a11y/ScreenshotCapability.kt`（新增）与 `ScreenshotProvider.kt`：API 30 能力判定/统一文案/错误码前置拦截。
  - `app/src/main/kotlin/com/scriptlite/app/OverlayPermission.kt`（新增）：`Settings.canDrawOverlays`、`ACTION_MANAGE_OVERLAY_PERMISSION` + `package:` URI、状态文案与设置页跳转。
  - `app/src/main/kotlin/com/scriptlite/app/FloatingController.kt`（新增）：`TYPE_APPLICATION_OVERLAY` + `FLAG_NOT_FOCUSABLE` + `PixelFormat.TRANSLUCENT`、`Gravity.TOP|START`、初始 `x=100,y=200`、拖动 `updateViewLayout` 与边界钳制、状态标题 `ScriptLiteFloating|<状态>|<脚本名>`、停止/关闭按钮、500ms 权限监听与安全移除、语义 id/无障碍描述。
  - `app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt`：详情页权限状态/跳转、未授权运行提示但不阻断脚本、悬浮窗生命周期、运行/完成/停止状态同步、`requestStop()` 单一停止入口（同时承接详情页与悬浮窗停止、仅一次 stop 计数）、权限撤销后窗口安全移除并提示“脚本仍在运行，可在本页点击‘停止脚本’”、结束后刷新提示为“脚本已结束”、生命周期清理。
  - `app/src/main/kotlin/com/scriptlite/app/HomeFragment.kt`、`AboutFragment.kt`：首页悬浮窗权限卡片/跳转/`onResume` 刷新 + 截图边界提示；关于页权限清单显示悬浮窗当前授权状态。
  - `app/src/main/kotlin/com/scriptlite/app/ProductCheckActivity.kt`、`StageBActivity.kt`、`T27Activity.kt`：截图边界提示与 API<30 一键链路短路。
  - `app/src/main/res/values/ids.xml`：T70/T71 语义 id（悬浮窗权限卡片/按钮、悬浮窗容器/状态/按钮、截图能力提示等）。
- 验收脚本：
  - `scripts/verify_app_T70.py`：Manifest/源码/白名单核对（T70/T71 语义 id、OverlayPermission、ScreenshotCapability、五入口提示与拦截、20 项公开 API 不变、无自检页/OpenCV/新依赖）→ 首次启动隐私门禁 → 首页未授权提示与“去开启悬浮窗权限” → 真实跳转系统悬浮窗设置（HONOR MagicOS 为通用应用列表，脚本搜索 `ScriptLite` 进入 `com.hihonor.settingslib.SubSettings` 并点击开关；OnePlus 等直接进入应用专属页）→ 授权后首页/详情页 `onResume` 刷新为已授权 → 已授权详情页运行出现真实 `TYPE_APPLICATION_OVERLAY` 窗口（`NOT_FOCUSABLE`/`TRANSLUCENT`/`TOP|START`/`(100,200)`、标题 `运行中|t70-overlay.js`）并随脚本结束自动移除 → 未授权运行提示“未授予悬浮窗权限，本次运行不显示悬浮控制条”且不显示悬浮窗、脚本仍完成 → 详情页按钮跳转设置并授权返回刷新 → API≥30 跳过 API<30 拦截验证（API<30 时断言“需 Android 11+”提示与链路拦截）→ 清理脚本/模板/临时文件并恢复悬浮窗权限与无障碍开关、脚本/模板空态、无本应用 FATAL。
  - `scripts/verify_app_T71.py`：Manifest/源码核对（FloatingController 窗口类型/FLAG/初始坐标/拖动/状态按钮/权限监听与 id、详情页单一 `requestStop`、状态一致与生命周期清理、T70/截图边界保持、20 项公开 API 不变）→ 安装/隐私门禁 → 运行中：详情页“状态：运行中”，悬浮窗标题 `运行中|t71-run.js`、初始 `(100,200)`、frame 内深色底/橙色按钮像素可见 → 拖动：状态区滑动后坐标变化、状态仍运行且窗口可见 → 脚本完成：标题变“已完成”、位置保持拖动后坐标、按钮切换为“关闭”、详情页状态“执行完成”且日志含结束日志 → 点“关闭”窗口立即移除、详情页状态保持且不触发停止 → 停止按钮：运行中点悬浮窗“停止”，详情页显示 `ScriptStoppedException` 与 `stop 请求 1 次`、悬浮窗变“已停止”、日志 `sleep outcome=stopped` 且无结束日志、再点“关闭”后计数仍为 1 → 权限撤销：运行中 `appops deny SYSTEM_ALERT_WINDOW` 后 4s 内悬浮窗安全移除，详情页提示“悬浮窗权限已被撤销，悬浮控制条已隐藏；脚本仍在运行，可在本页点击‘停止脚本’。”且状态保持运行中；点击详情页“停止脚本”正常停止并提示刷新为“脚本已结束”、无崩溃/无残留窗口 → 清理恢复空态/权限/无障碍、无本应用 FATAL。
  - `scripts/run_verify.sh` 仅在 `RESULT: ALL PASS` 时原子替换证据；T70/T71 记录均带设备型号/API 标签；支持 `VERIFY_SHOT_PREFIX`/`VERIFY_MANIFEST_NAME` 供多设备分标签留证，禁止混用设备证据。
- 构建与 Manifest 证据：`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug` → `BUILD SUCCESSFUL`；`:app` debug APK 9,985,881 字节，sha256 `2fb8c16a94e069e874c20866a3bc60ec37225c5cbb565595a433edd3b12e343b`；`docs/evidence/app-T70-manifest-check.txt`、`docs/evidence/app-T71-manifest-check.txt` 全部 PASS（版本 `0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、内部 Activity `exported=false`、20 项公开 API 不变、无自检页/OpenCV/新依赖）。
- 真机证据（当前 APK，HONOR PPG-AN00 / Android 17 API 37，1264×2800，只安装 `:app` debug APK，验收脚本 `RESULT: ALL PASS`；APK 字节数/sha256 与上述构建一致；每条记录均显式标注 `PPG-AN00 API 37`）：
  - 记录：`docs/evidence/app-T70-真机验收.txt`、`docs/evidence/app-T71-真机验收.txt`；Manifest：`docs/evidence/app-T70-manifest-check.txt`、`docs/evidence/app-T71-manifest-check.txt`；
  - T70/T71 截图：`docs/evidence/app-T70-home-denied.png`、`app-T70-settings-jump.png`、`app-T70-home-granted.png`、`app-T70-detail-granted.png`、`app-T70-detail-running.png`、`app-T70-detail-denied-run.png`、`app-T70-detail-settings-jump.png`、`app-T70-detail-granted-after-settings.png`、`app-T70-home-final.png`、`app-T71-overlay-running.png`、`app-T71-overlay-dragged.png`、`app-T71-overlay-completed.png`、`app-T71-overlay-stopped.png`、`app-T71-overlay-revoked.png`、`app-T71-overlay-revoked-notice.png`、`app-T71-home-final.png`；
  - T70：未授权首页提示与跳转、系统设置搜索 ScriptLite 并开启开关（`SYSTEM_ALERT_WINDOW: allow`）后返回刷新已授权；授权后详情页运行真实出现 `APPLICATION_OVERLAY` 窗口（初始 `(100,200)`、frame `(100,335)-(782,495)`、标题 `运行中|t70-overlay.js`）并自动移除；未授权运行提示且脚本正常完成；详情页设置跳转/授权/返回刷新；API 37≥30 不显示“需 Android 11+”限制提示；清理恢复空态/default 权限/无障碍关闭、无 `com.scriptlite.app` FATAL；
  - T71：运行中/拖动 `(100,200)→(348,537)`/完成“已完成”+位置保持+关闭/停止 `stop 请求 1 次`+`sleep outcome=stopped`+无结束日志/已停止后关闭计数不变/权限撤销 4s 内安全移除+详情页提示+详情页停止成功+提示刷新“脚本已结束”；清理恢复空态/default 权限/无障碍关闭、无悬浮窗残留、无本应用 FATAL。
  - API 29 提示补充说明：`ScreenshotCapability`/五入口提示/API<30 链路拦截已纳入 Manifest/源码核对与 `verify_app_T70.py` 分支；早前（2026-12-29）曾在 ONEPLUS A5010 / Android 10 API 29 验证并留存 `docs/evidence/app-T70-screenshot-api29-*.png`（“需 Android 11+”提示/拦截），但 2026-12-30 尝试用当前 APK 复跑补充证据时该设备离线，当前 APK 的正式真机记录以 HONOR PPG-AN00 API 37 为准；ONEPLUS 恢复后可带 `VERIFY_SHOT_PREFIX=api29` 分标签补跑 `app-T70-Android10-真机验收.txt`/`app-T71-Android10-真机验收.txt`。
- 结论：T70/T71 已全部落地并在当前 APK 上通过真机验收；权限引导、授权刷新、未授权运行提示、悬浮窗真实绘制/状态一致/拖动/停止/关闭、权限撤销处理与详情页单一停止链路均闭环；截图 Android 11+ 边界提示与拦截贯穿 provider/host/入口页面；未新增依赖/权限/自检页，未改 20 项公开 API/错误码/默认参数/坐标语义。T80 后续已补齐 JVM 单测，T81/T82 已完成真机验收，下一步待用户确认后进入 T83-T84。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
bash scripts/run_verify.sh scripts/verify_app_T70.py docs/evidence/app-T70-真机验收.txt
bash scripts/run_verify.sh scripts/verify_app_T71.py docs/evidence/app-T71-真机验收.txt
```

## T80 核心算法单元测试（JVM 单测 ALL PASS；2026-12-30）

- 范围与约束：为 `core-image`（`PixelBuffer`/`ColorMatcher`/`MultiColorMatcher`/`TemplateMatcher`/`ImageMatcher`）与 `core-a11y`（`AccessibilityNodeSelector`/`NodeSelectorParser`/`AccessibilityNodeReader` 遍历预算）补齐 JVM 单测；仅新增测试依赖 `junit:junit:4.13.2`（`testImplementation`，无运行时依赖）、无权限/自检页变更、不改 20 项公开 API/错误码/默认参数/坐标语义。生产代码仅提取 `internal` 的 `PixelRegion` 重载、`resolveHandleInTree`/`collectMatchesInTree`、`NodeTraversalBudget` 供单测复用，公共行为不变。
- 测试文件与用例数（共 55）：
  - `core-image/src/test/kotlin/com/scriptlite/image/PixelBufferTest.kt`（10）：RGBA 通道/round-trip、拷贝/借用、stride 行步长/非法布局、region 裁剪/越界、crop 紧凑布局、`getPixels` stride/offset 边界、灰度 Bt.601、release 幂等、Gray→ARGB。
  - `core-image/src/test/kotlin/com/scriptlite/image/ColorMatcherTest.kt`（12）：默认值；通道容差/欧氏距离/相似度百分比阈值边界与小数 floor；alpha 忽略；region 裁剪与绝对坐标；stride 填充不扫描；`findAllColors` 行优先/`maxResults`；stop 信号；区域/像素上限/非法配置；released buffer；score 公式。
  - `core-image/src/test/kotlin/com/scriptlite/image/MultiColorMatcherTest.kt`（8）：偏移上限 8/第 9 个拒绝；0 偏移；偏移越界；region/stride/绝对坐标；三种阈值边界一致；失配短路与 stop；区域限制与 released buffer。
  - `core-image/src/test/kotlin/com/scriptlite/image/TemplateMatcherTest.kt`（8）：默认值；NCC 精确命中/stride/绝对坐标；NCC 阈值边界/平坦模板；SAD 精确分数/含边界阈值；模板大于区域/非法 region；null prepared/非法阈值 stats；区域限制/released buffer；stop 返回 null。
  - `core-a11y/src/test/kotlin/com/scriptlite/a11y/NodeSelectorTest.kt`（12）：解析拒绝/字段顺序/全字段；AND 与精确 text；前序路径；stop；句柄刷新；包名/路径/身份指纹过期；路径遍历 stop；clear/缺失 STALE；选择器前置校验/未连接不崩溃。
  - `core-a11y/src/test/kotlin/com/scriptlite/a11y/NodeReaderLimitsTest.kt`（5）：`NodeReadLimits` 默认/校验；`maxNodes` 截断；`maxDepth` 边界；stop 粘性；父循环中止强制截断。
- 构建配置：`gradle/libs.versions.toml` 新增 `junit = "4.13.2"`；`core-image`/`core-a11y` 启用 `testImplementation(libs.junit)` 与 `testOptions.unitTests.isReturnDefaultValues = true`（stub Android `Log`/`SystemClock`，测试不构造 `android.graphics.Rect`）。
- 结果与证据：`docs/evidence/app-T80-单元测试.txt`（纯 JVM，设备无关，逐用例 PASS 列表）；`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :core-image:testDebugUnitTest :core-a11y:testDebugUnitTest --rerun-tasks --console=plain` → `BUILD SUCCESSFUL`，55/55 PASS（`core-image` 38 + `core-a11y` 17，0 failed/0 skipped）；全量 `JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew test --console=plain` → `BUILD SUCCESSFUL`。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew test --console=plain
```

## T81 普通 App 节点场景真机验收（ALL PASS；2026-12-30）

- 范围与约束：使用正式脚本 + `ScriptHost` 链路，在 HONOR PPG-AN00 / Android 17 API 37（1264×2800）真机跨两个不同普通 App 验收；不新增自检页，不改 20 项公开 API 白名单/已通过错误码/默认参数/坐标语义，不新增权限/运行时依赖/OpenCV。
- 真机发现与最小修正：Honor 计算器的 `com.hihonor.calculator:id/formula` 等普通视图未标记 `importantForAccessibility`，默认无障碍节点树中缺失；`core-a11y/src/main/res/xml/accessibility_service_config.xml` 的无障碍标志由 `flagReportViewIds` 调整为 `flagReportViewIds|flagIncludeNotImportantViews`（保留读取窗口内容/手势/截图能力与配置校验），使普通 App 未标记重要性的视图可被正式节点 API 读取；无其他生产代码改动。
- 验收场景（`scripts/verify_app_T81.py`，正式页面脚本运行）：
  - Manifest/源码核对 12 项 PASS：`docs/evidence/app-T81-manifest-check.txt`（versionName=0.2.0-alpha、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、内部 Activity `exported=false`、无障碍配置启用 `flagReportViewIds|flagIncludeNotImportantViews`、节点错误码/`ScriptHost` 正式链路/选择器字段保留、20 项公开 API 不变、无自检页/OpenCV/新依赖）。
  - 隐私门禁 → 主界面 → 未连接失败路径：`findNodes`/`exists`/`waitExist` 均抛 `NOT_CONNECTED`，宿主不崩溃。
  - 场景 A 系统设置（`com.android.settings`）：切窗后旧句柄 `refreshNode`/`click` 抛 `NODE_STALE`、`isStale()`/`isNodeStale()=true`；`text` 定位“蓝牙”标题并按 bounds 匹配 `dashboard_tile` 后 `click()`（`performAction`）真实打开蓝牙页且 `waitExist(text="本设备名称")` 命中；向上导航返回后 `viewId` 定位搜索框并 `setText("蓝牙")` 成功，`waitExist(search_result_view/textContains="蓝牙")` 命中；不存在节点 `NODE_NOT_FOUND`、`exists=false`、`waitExist` 超时返回 `null`（1201ms，`outcome=timeout`）。
  - 场景 B 计算器（`com.hihonor.calculator`）：`text` 定位数字“7”并 `click(performAction)` 成功；`viewId` 定位清除/数字/加号/等号逐个 `click` 成功，输入 `12+3=` 后 `waitExist(viewId="formula" AND text="15")` 命中并记录结果 `15`，最后清除恢复显示。
  - 清理注入文件并恢复无障碍开关初始状态（enabled=0/services=null），脚本页/模板页恢复空态；已安装版本 `0.2.0-alpha`；`logcat -b crash` 无本应用 FATAL。
- 证据与截图：
  - 记录：`docs/evidence/app-T81-真机验收.txt`（`RESULT: ALL PASS`，逐条标注 `PPG-AN00 API 37`）；Manifest：`docs/evidence/app-T81-manifest-check.txt`；
  - 截图：`docs/evidence/app-T81-privacy.png`、`app-T81-home.png`、`app-T81-off.png`、`app-T81-settings.png`、`app-T81-settings-search.png`、`app-T81-settings-log.png`、`app-T81-calculator.png`、`app-T81-calculator-log.png`、`app-T81-home-final.png`。
- APK 体积核对：T70/T71 旧 APK 9,985,881 bytes（sha256 `2fb8c16a94e069e874c20866a3bc60ec37225c5cbb565595a433edd3b12e343b`）→ T80 APK 9,271,114 bytes（sha256 `113f9601f5d499b3301ac4eb00b5c25ebe6114884aead23f90c2a6a0bba1ea32`）的下降已核对为正常重新打包/对齐 gap 消除，无需修复代码或构建配置；T81 仅因无障碍配置标志新增 423 bytes，最新 APK 为 9,271,537 bytes（sha256 `f97a65b6f44e9b6667b97cb61f7b39d4efc18115188007adce6995187438b630`）。
- 复跑方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
ANDROID_SERIAL=<serial> bash scripts/run_verify.sh scripts/verify_app_T81.py docs/evidence/app-T81-真机验收.txt
```

- 结论：T81 完成；正式节点链路在系统设置与 Honor 计算器两个真实 App 上通过，失败路径/超时/过期句柄/未连接路径可观测且不崩溃；T82 已完成，下一步待用户确认后进入 T83-T84。

## T83 异常/中断/权限/无网络真机验收（ALL PASS；2026-12-31）

- 范围与约束：使用正式脚本 + `ScriptHost` 链路，不新增应用内自检页；在 HONOR PPG-AN00 / Android 17 API 37（1264×2800）真机验收；保持 20 项公开 API 白名单、既有错误码、默认参数与坐标语义不变；Manifest 仍仅 `SYSTEM_ALERT_WINDOW`，无 `INTERNET`、无 OpenCV/新依赖。
- 唯一生产代码改动：`core-a11y/src/main/kotlin/com/scriptlite/a11y/ScreenshotCapability.kt` 增加 `internal` 的 API 级别重载 `isSupported(apiLevel)` / `unsupportedMessage(apiLevel)`，对外行为与统一文案不变，仅用于纯 JVM 验证 API 29/30 边界；新增 `core-a11y/src/test/kotlin/com/scriptlite/a11y/ScreenshotCapabilityTest.kt`（2 项），当前 JVM 单测 57/57 PASS（`core-image` 38 + `core-a11y` 19），全量 `JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew test --console=plain` 通过。
- API<30 说明：当前在线真机为 Android 17 API 37，无 Android 10/API 29 真机在线；通过上述 JVM 单测（API 29 不支持、API 30 支持、提示含“需 Android 11+”“当前系统 API 29”）、源码核对与历史 API 29 真机截图 `docs/evidence/app-T70-screenshot-api29-*.png`（4/4）验证降级提示与入口拦截。需求中的 `NODE_NOT_CONNECTED` 对应既有错误码 `NOT_CONNECTED`，未新增错误码。
- 验收场景（`scripts/verify_app_T83.py`，`RESULT: ALL PASS`）：
  - Manifest/源码核对：`versionName=0.2.0-alpha`、仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、内部 Activity `exported=false`、无 T83 自检页、20 项公开 API 不变、引擎 `sealSandbox()` 与网络/文件全局拦截、异常错误码齐全、无障碍未开启错误路径覆盖核心 API、OOM 分类为 `ScriptEvaluationException`、历史 API 29 证据保留（`docs/evidence/app-T83-manifest-check.txt`）。
  - 无障碍未开启：`isConnected=false`、`screenSize=null`；`capture`/`findImage`/`waitImage`/`findColor`/`findMultiColor`/`findNodes`/`exists`/`waitExist` 明确返回 `NOT_CONNECTED`，`click` 返回 `ok=false` + `NOT_CONNECTED`，脚本正常完成不崩溃。
  - 无网络/沙箱：`fetch`/`XMLHttpRequest`/`WebSocket`/`HttpURLConnection`/`URL`/`Socket`/`require`/`readFile`/`File`/`eval` 绕行/`Function` 绕行/`java`/`android`/内部 `__sl_*` 桥访问均抛 `SANDBOX_BLOCKED`；Manifest 无 `INTERNET`，源码无 `java.net`/OkHttp 网络能力，关闭网络不影响核心流程。
  - 悬浮窗权限：未授权启动脚本时详情页提示“未授予悬浮窗权限，本次运行不显示悬浮控制条”，无悬浮窗窗口且脚本正常完成（`nodraw=end`）；运行中 `appops deny` 后 0.8s 内安全移除悬浮窗、脚本仍在运行，使用详情页“停止脚本”以 `stop 请求 1 次`/`ScriptStoppedException` 停止（脚本 `sleep 15000ms`），结束后提示“悬浮窗权限已被撤销，悬浮控制条已隐藏；脚本已结束。”，无残留窗口/崩溃。
  - 已连接沙箱/异常：模板名 `../`、绝对路径、子目录路径均 `INVALID_ARGUMENT`；缺失模板 `findImage`/`waitImage` 抛 `TEMPLATE_NOT_FOUND`；非法找色/`click`/`swipe`/`sleep` 参数 `INVALID_ARGUMENT`；真实切换系统设置后旧句柄 `handle.refresh()`/`handle.click()` 均抛 `NODE_STALE`；JS 运行时错误展示 `ScriptEvaluationException` + 文件/行/列/完整堆栈，日志保留异常前内容并追加 `[ERROR]` 摘要；无限分配 1MiB 字符串命中 8MiB 内存上限，分类为 `ScriptEvaluationException`，日志含 `oom-start` 与 `[ERROR]` 摘要，应用保持可用。
  - 中断与生命周期：`sleep`/`waitColor`/`waitMultiColor`/`waitImage`/`waitExist`/`while(true)` 全部被 stop 打断为 `ScriptStoppedException`（响应 44/12/30/5/40/4ms，均 <2000ms），等待/延时类记录 `outcome=stopped`；连续点击停止按钮 2 次统计 `stop 请求 2 次`（响应 55ms，首个计时不重置），`sleep outcome=stopped` 仅 1 条；脚本结束后点击停止提示“未在执行（忽略停止请求）”且保留日志；stop 后重跑 `sleep(250)` 正常 `outcome=done`（`rerunDone=252`），无残留 stopped；OOM/异常后仍可正常运行脚本。
  - 运行中关闭无障碍服务：真实断开 `enabled_accessibility_services=''`/`accessibility_enabled=0`，`waitExist` 超时返回 `null`（4002ms，`connAfter=false`），随后核心 API 均 `NOT_CONNECTED`、`click` 返回 `ok=false` + `NOT_CONNECTED`，脚本正常完成不崩溃。
  - 清理与恢复：清理注入脚本/模板/临时文件，恢复悬浮窗权限 `allow` 与无障碍初始状态（`enabled=0`、`services=null`），脚本页/模板页恢复空态、无悬浮窗残留；已安装版本 `0.2.0-alpha`；`logcat -b crash` 无本应用 FATAL。
- 证据与截图：记录 `docs/evidence/app-T83-真机验收.txt`（`RESULT: ALL PASS`，逐条标注 `PPG-AN00 API 37`）、`docs/evidence/app-T83-manifest-check.txt`；截图 `docs/evidence/app-T83-a11y-off.png`、`app-T83-overlay-denied.png`、`app-T83-settings-enabled.png`、`app-T83-sandbox-exceptions.png`、`app-T83-stale.png`、`app-T83-runtime-error.png`、`app-T83-oom.png`、`app-T83-stop-waitImage.png`、`app-T83-repeat-stop.png`、`app-T83-stop-after-end.png`、`app-T83-overlay-revoked.png`、`app-T83-a11y-disconnected.png`、`app-T83-home-final.png`。
- APK 与复跑方式：当前 APK `app/build/outputs/apk/debug/app-debug.apk` 9,559,717 bytes，sha256 `3ea0bfeda2b9bd33c618be08c878a4cbb1558a4a33ebe57684dee3eee54020a3`；`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug`；`ANDROID_SERIAL=<serial> bash scripts/run_verify.sh scripts/verify_app_T83.py docs/evidence/app-T83-真机验收.txt`。
- 结论：T83 完成；异常、中断、权限撤销/缺失、无网络/沙箱、API<30 降级说明与全流程无 FATAL 均通过真机/单测/历史证据组合验证，公开 API 与错误码未变；**T84 验收回归与使用文档已于 2027-01-01 完成（MVP 0.4.0 收口，WBS 45/45 ✅，M3/M4 达标）**。

## T82 2D 游戏图色场景真机验收（ALL PASS；2026-12-31）

- 范围与约束：正式脚本 + `ScriptHost` 链路，在 HONOR PPG-AN00 / Android 17 API 37（1264×2800）真机验收；不新增应用内自检页，不改 20 项公开 API 白名单/错误码/默认参数/NCC@0.90/坐标语义，不新增权限/运行时依赖/OpenCV，无生产代码改动。
- 真实 2D 场景与模板链路：使用仓库外置离线夹具 `scripts/fixtures/t82-game.html`（Canvas 2D 宝石点击游戏，点击得分 +10 并 1400ms 重生），经本地 HTTP + `adb reverse` 在真实浏览器 `mark.via` 打开（非 ScriptLite 页面）；截取真实游戏源画面 1264×2800，经 T28 系统 SAF 文件选择器导入为 `t82-game-source.png`，再经 T29 应用内真实拖动裁剪保存 `t82-game-source_crop.png`（356×364，PNG 尺寸与选区一致），后续找图直接使用该裁剪模板。
- T81 节点树补充确认（真实系统设置页，`flagIncludeNotImportantViews` 已启用）：`findNodes` 默认读取 107 节点/最深 16 层，耗时 1.4ms（墙钟 2.0ms）；`maxNodes=5` 截断为 5 节点且 `truncated=true`（0.5ms）；`maxDepth=2` 最深 2 层且 `truncated=true`（0.5ms）；无异常、无明显卡顿。
- T82 主闭环（`scripts/verify_app_T82.py`）：
  - `waitImage` 在搜索区命中裁剪模板 `(455,756) 356×364`，score `0.9993`，算法 `NCC` 阈值 `0.9000`，3 次轮询；脚本计算中心 `(633,938)` 并 `click`，页面标题/得分从“得分 0”变为“得分 10”。
  - 等待宝石重生后 `capture` + `findImage` 再次命中 `(454,756)`，score `1.0000`，匹配耗时 68.9ms；中心 `(632,938)` `click` 后页面得分从“得分 10”变为“得分 20”。
  - 失败路径：模板缺失时 `findImage`/`waitImage` 均抛 `TEMPLATE_NOT_FOUND`；无匹配 `findImage` 返回 `null`；`waitImage` 超时返回 `null`（实测 452ms，timeoutMs=450/pollMs=80，宿主日志 `outcome=timeout`）；点击“停止脚本”后 `waitImage` `outcome=stopped` elapsedMs=1756.8（timeoutMs=8000），无继续匹配；无障碍未开启时 `capture`/`findImage`/`waitImage` 均抛 `NOT_CONNECTED`。
  - 清理注入脚本/模板/Downloads 源图、停止本地服务并恢复无障碍开关初始状态，脚本页/模板页恢复空态；`logcat -b crash` 无本应用 FATAL。
- 证据与截图：记录 `docs/evidence/app-T82-真机验收.txt`（`RESULT: ALL PASS`，逐条标注 `PPG-AN00 API 37`）、Manifest `docs/evidence/app-T82-manifest-check.txt`；截图 `docs/evidence/app-T82-privacy.png`、`app-T82-home.png`、`app-T82-off.png`、`app-T82-game-source.png`、`app-T82-game-source-visible.png`、`app-T82-picker.png`、`app-T82-imported.png`、`app-T82-crop-selected.png`、`app-T82-crop-saved.png`、`app-T82-templates-after-crop.png`、`app-T82-settings-enabled.png`、`app-T82-settings-nodes.png`、`app-T82-node-metrics.png`、`app-T82-game-log.png`、`app-T82-stop.png`、`app-T82-home-final.png`。
- APK 与复跑方式：APK 未变（9,271,537 bytes，sha256 `f97a65b6f44e9b6667b97cb61f7b39d4efc18115188007adce6995187438b630`）；`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug`；`ANDROID_SERIAL=<serial> bash scripts/run_verify.sh scripts/verify_app_T82.py docs/evidence/app-T82-真机验收.txt`。
- 结论：T82 完成；裁剪模板 → `findImage`/`waitImage` → 中心点击 → 真实游戏得分变化的 2D 游戏图色闭环在真实浏览器 Canvas 2D 场景上通过，失败路径与 T81 节点树补充确认均可观测且无崩溃；下一步待用户确认后进入 T83-T84。

## E2E 集成门槛验证（无障碍 + 找图 + 脚本）

`:spikes:e2e-demo` 是验证专用 app（包名 `com.scriptlite.spike.e2e`，不声明任何权限 / INTERNET）。它绘制一个 120×120 目标图案，通过真实无障碍服务截图，再用 core-image 找图，并由 core-script 执行 JS 调用宿主绑定完成同一件事，最后校验坐标、分数、日志与异常分类。

真机结果（HONOR PPG-AN00 / Android 17 API 37 / arm64-v8a，原始 JSON 见 `spikes/e2e-demo/results/e2e-result.json`）：

| 检查 | 结果 |
|---|---|
| 无障碍服务连接 + `takeScreenshot` | ✅ 1264×2800，37 ms |
| core-image 默认 NCC + 0.90 找图 | ✅ 命中 `(160,555)`，期望 `(160,555)`，score 1.0000，7 ms |
| JS 脚本经宿主 `findImage` 绑定找图 | ✅ 返回 `(160,555)` score 0.99999，日志 `match 160 555 ...` 正常回传，脚本总耗时 6 ms |
| `evaluateInt("1 + 2")` | ✅ 3 |
| 超时分类 | ✅ `ScriptTimeoutException`，约 400 ms |
| stop 分类与响应 | ✅ `ScriptStoppedException`，0.28 ms；复用 `6*7=42` |
| JS 错误分类 | ✅ `ScriptEvaluationException`（lineNumber=1, fileName=script.js） |
| 8 MiB 内存上限 | ✅ `ScriptEvaluationException`（OOM，34.84 ms）；复用 `1+1=2` |

运行方式：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:e2e-demo:assembleDebug
adb install -r spikes/e2e-demo/build/outputs/apk/debug/e2e-demo-debug.apk

# 在手机“设置 → 无障碍 → 已下载的服务/下载服务”中手动开启 “ScriptLite E2E Gate”
# （HONOR 设备用 adb settings put 修改会被系统恢复，必须经系统确认弹窗开启）
adb shell am start -n com.scriptlite.spike.e2e/com.scriptlite.spike.e2e.E2EActivity
adb pull /sdcard/Android/data/com.scriptlite.spike.e2e/files/e2e-result.json
```

> 说明：**已知限制（T52）**：gate 中的 `findImage` 宿主绑定暂时以 JSON 字符串跨 JS 边界、脚本内 `JSON.parse` 后使用；完整 T52 会提供标准 JS 对象返回，该限制已记入 `docs/下一里程碑任务清单.md`。gate 只为验证“无障碍服务连接 + 截图 + core-image + core-script”链路，不代表 T10~T14/T20 的全部业务能力。

## 运行 Spike Demo

### Spike 1：quickjs-demo

```bash
adb install -r spikes/quickjs-demo/build/outputs/apk/withQjs/release/quickjs-demo-withQjs-release.apk
adb shell am start -n com.scriptlite.spike.quickjs.withqjs/com.scriptlite.spike.quickjs.MainActivity
adb pull /sdcard/Android/data/com.scriptlite.spike.quickjs.withqjs/files/spike-quickjs-result.json
```

- 启动后自动在后台执行用例（evaluate、native ABI、协程取消、手动 interrupt、1000ms 实例超时、API 绑定、内存上限），界面显示结果并写 logcat（tag `SpikeQuickJS`）与 JSON 文件。
- `baseline` 包只显示体积对照说明，不含 QuickJS。
- 体积对比：`quickjs-demo-baseline-release.apk` 3,468,135 字节 vs `quickjs-demo-withQjs-release.apk` 7,394,068 字节。
- 关键代码：`spikes/quickjs-demo/src/withQjs/kotlin/com/scriptlite/spike/quickjs/SpikeEngine.kt`

### Spike 2：template-demo

```bash
adb install -r spikes/template-demo/build/outputs/apk/release/template-demo-release.apk
adb shell am start -n com.scriptlite.spike.template/com.scriptlite.spike.template.MainActivity
adb pull /sdcard/Android/data/com.scriptlite.spike.template/files/spike-template-output
```

- 启动后在后台线程把 assets 中 `materials/` 拷贝到应用私有目录，预热 2 轮后跑完 NCC / SAD × 6 阈值 × 133 个基准用例 + 44 个边界用例，共 2124 条记录。
- 输出目录包含 `spike-template-result.json`、`spike-template-details.csv`、`spike-template-summary.md`。
- 可复用基准入口：`spikes/template-demo/src/main/kotlin/com/scriptlite/spike/template/TemplateMatchingBenchmark.kt`；算法在 `Matchers.kt`；灰度与积分图输入在 `GrayImage.kt`。
- 先粗后精检索：粗层积分图/对比度排序 + Cauchy–Schwarz 上界（NCC）或误差预算（SAD）召回候选，逐层 ±2px 细化，最细层全像素计算最终 score；不计 PNG 解码、灰度转换与模板预处理时间。
- 素材为**程序化生成的 1080×1920 2D 游戏风格 UI**（12 张截图、37 个精确裁剪正模板、8 个负模板、4 组边界集），原因与限制见结果文档 §1.1；未使用 OpenCV。

#### 重新生成素材（可选）

```bash
python3 -m pip install -r spikes/template-demo/tools/requirements.txt
python3 spikes/template-demo/tools/generate_materials.py
```

脚本会重建 `spikes/template-demo/src/main/assets/materials/`（截图、模板、边界变体与 `ground_truth.json`）。字体默认读取 Noto CJK 与 Liberation Sans，缺失时会回退到系统可用字体，字形可能略有差异。

## MVP 0.4.0 收口（T84 验收回归与使用文档）

> 日期：2027-01-01　版本：**`0.4.0`**（`versionCode = 2`）　WBS：**45/45 ✅**（T33/T40/T41/T50/T51/T52 六项 🟡 已全部逐项收口）
> 里程碑：**M1 ✅ 基础可用 / M2 ✅ 图色闭环 / M3 ✅ 脚本闭环 / M4 ✅ 验收**（均满足完成标准）

**验收结果**

- 最终 APK：`app/build/outputs/apk/debug/app-debug.apk`，9,271,106 字节，sha256 `d343a156a6220cc9545722dd2f6b54544063c8db9a8b62458a8747e82aa49848`（`versionName=0.4.0`、`versionCode=2`，仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`、内部 Activity `exported=false`）。 该 APK 由 `JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew clean :app:assembleDebug --no-build-cache` 清理重建；此前未 clean 的增量打包产物曾达 10,024,641 字节（多 753,535 字节），经 ZIP 逐条比对为增量打包遗留的约 751.7KB 无效填充/local header 空洞（非资源、依赖或构建配置增长），清理后已消除。
- 真机最终验收：HONOR PPG-AN00 / Android 17 API 37（1264×2800），`scripts/verify_app_T84.py` → `RESULT: ALL PASS`；证据 [`docs/evidence/app-T84-真机验收.txt`](docs/evidence/app-T84-真机验收.txt)、[`docs/evidence/app-T84-manifest-check.txt`](docs/evidence/app-T84-manifest-check.txt)、`docs/evidence/app-T84-*.png`。
- JVM 全量测试：`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew test --console=plain` → `BUILD SUCCESSFUL`，**57/57 PASS**（`core-image` 38 + `core-a11y` 19，0 failed / 0 skipped；含 T83 新增 API 29/30 边界 2 项）。
- 回归逐项清单：[`docs/evidence/app-T84-回归清单.md`](docs/evidence/app-T84-回归清单.md)（T00 §8 全部 10 条 + TC-IMG-01..12 + TC-API-01..08 + TC-E2E-01..08 + TC-PERF-01..05 + M1-M4 + T33/T40/T41/T50/T51/T52 收口逐项 PASS 与证据路径）。
- 使用说明（含 API 速查与模板制作）：[`docs/ScriptLite使用说明.md`](docs/ScriptLite使用说明.md)。

**本版本支持能力**

- 脚本管理：脚本页新建/编辑（本地 WebView 编辑器 + JS 语法高亮）/保存/重命名/删除/空态；详情页执行、停止、状态、实时日志、清空日志、错误堆栈与重跑。
- 脚本运行时：`quickjs-kt 1.1.4` 沙箱，25 项公开 API（`log`/`isConnected`/`screenSize`/`capture`/`findImage`/`findImageJson`/`findColor`/`findMultiColor`/`waitColor`/`waitMultiColor`/`waitImage`/`findNodes`/`refreshNode`/`isNodeStale`/`text`/`id`/`desc`/`className`/`exists`/`waitExist`/`click`/`swipe`/`longPress`/`sleep`/`stop`）；选择器链 `.text/.id/.desc/.className` 与 `.exists()/.waitExist()/.click()/.setText()`；节点 `.exists()/.waitExist()/.click()/.setText()`；六类图色/等待命中对象 `.click()`；全局 `stop()`；可中断阻塞 API（50ms 分片）。
- 图色与模板：`findColor`/`findMultiColor`/`findImage` 与 `wait*`，默认 NCC@0.90、region 必填/裁剪/扫描上限；模板页 SAF 导入 PNG、应用内单矩形裁剪保存、删除；模板详情“分辨率提示”（模板尺寸、当前设备物理屏幕尺寸、同分辨率约束与超屏警告）。
- 无障碍节点与手势：跨应用 `text/id/desc/className` 节点查找、`.click()` 优先 `performAction` 并坐标回退、`.setText()`、失效句柄 `NODE_STALE`；全局点击/滑动/长按。
- 悬浮控制条：授权后实时显示状态、拖动、停止/关闭；权限撤销安全移除并刷新提示。
- 无网络：Manifest 无 `INTERNET`，脚本不可访问文件/网络/Java/内部桥（`SANDBOX_BLOCKED`），离线可完成全部核心流程。

**已知限制（MVP 口径）**

- **API < 30 截图限制**：工程 `minSdk=29` 以兼容 Android 10，但截图能力要求 Android 11+（API 30）；API < 30 时统一提示“需 Android 11+（当前系统 API N）”并在 provider/host/首页/关于页/详情页/自检入口拦截截图相关链路，不崩溃。当前真机 API 37，无 Android 10 在线设备，采用 `ScreenshotCapabilityTest`（JVM 2 项）+ 源码核对 + 历史 `docs/evidence/app-T70-screenshot-api29-*.png`（4/4）组合验证。
- **模板同分辨率限制**：MVP 不做自动缩放/多分辨率模板集；模板详情页显示分辨率提示，跨分辨率模板不保证命中（请在本机重新裁剪或导入同分辨率 PNG）；模板大于当前屏幕时提示“模板尺寸超过当前设备屏幕，无法匹配”。
- **`findImageJson` 兼容窗口**：作为 0.4.x 兼容别名保留（返回 JSON 字符串），**下一主版本移除**；新脚本请使用返回标准 JS 对象的 `findImage`。
- 其余限制：`region` 必填且单次扫描默认上限 1,000,000 像素；多点偏移 ≤8；节点 `maxResults` 默认 50/上限 500、`maxDepth=32`、`maxNodes=1000`；日志保留最新 2000 行/512KiB/单条 4096 字符；不包含 OCR、多分辨率模板、脚本导入导出/打包、MediaProjection 兜底、网络/云控。详见 [`docs/ScriptLite使用说明.md`](docs/ScriptLite使用说明.md) 第 3 节。

**复跑命令**

```bash
# JVM 单元测试（57 项）
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew test --console=plain

# 构建 :app debug APK
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug --console=plain

# 真机 T84 最终验收（多设备时显式指定 ANDROID_SERIAL）
ANDROID_SERIAL='<serial>' bash scripts/run_verify.sh scripts/verify_app_T84.py docs/evidence/app-T84-真机验收.txt
```

**里程碑结论**

- **M3 脚本闭环：已满足**。可编辑（WebView 编辑器 + CRUD）、运行（QuickJS + 25 项 API 桥 + 图色/节点/手势/日志/错误堆栈）、停止（详情页/悬浮条/脚本内 `stop()` + 可中断阻塞 API）、悬浮控制条全部真机验收 PASS。
- **M4 验收：已满足**。T00 §8 全部 10 条验收标准通过（第 10 条分辨率提示本轮补齐并真机断言）；TC-IMG/API/E2E/PERF 全部 PASS（两处已记录语义差异：模板大于 region 返回 `null`、50ms 分片停止 + UI 点击延迟）；普通 App 节点场景（T81）、2D 游戏图色场景（T82）、异常/中断/权限/无网络（T83）、T84 最终回归/文档全部通过；JVM 单测 57/57 PASS；WBS 45/45 ✅。
- 当前未提交变更保留工作区，待用户确认后再做最终清理与提交。

## 当前阶段边界

- 已完成 T01 工程骨架、两个 Spike、Spike 结论在 `core-image` / `core-script` 的固化、最小集成门槛验证，以及 M1 的 T02（权限与隐私说明骨架）/ T03（基础页面框架）/ **T10（正式 AccessibilityService 注册、配置、事件策略与异常路径）** / **T20（截图正式封装与失败处理，真机验收 ALL PASS）** / **T21（截图缓存与频率限制，真机验收 ALL PASS）** / **T22（图像转换与像素访问层，真机验收 ALL PASS）** / **T23（`findColor()` 区域+阈值，真机验收 ALL PASS）** / **T25（`findImage()` 模板匹配产品接入，真机验收 ALL PASS）** / **T25 产品接入（`:app` 一键完整链路，真机验收 ALL PASS）** / **T27（图色性能与区域约束，真机验收 ALL PASS）** / **阶段 B（T11/T12/T13/T14 + core-script 接入 `:app`，真机验收 ALL PASS）** / **Phase-L 脚本页/模板页真实列表骨架（真机验收 ALL PASS）** / **Phase-C 脚本执行 + 模板匹配 + 无障碍能力调用链（真机验收 ALL PASS）** / **T28 外部导入 PNG 到 `templates/`（真机验收 ALL PASS）** / **T29 应用内单矩形裁剪并保存 PNG（真机验收 ALL PASS）** / **T24 `findMultiColor()` 基准 + 偏移点 ≤8（真机验收 ALL PASS）** / **T30 节点选择器与节点句柄（真机验收 ALL PASS）** / **T53 沙箱与白名单（真机验收 ALL PASS）** / **T31 `exists()`/`waitExist()` 节点存在与等待（真机验收 ALL PASS）** / **T32 节点 `.click()`/`.setText()`（真机验收 ALL PASS）** / **T42 可中断 `sleep(ms)`（真机验收 ALL PASS）**；`app` 已打通隐私页 → 主界面 → 无障碍状态/引导 → 截图 → PixelBuffer → 找图/找色/多点找色 → 节点读取/选择器/句柄 → 手势执行 → 脚本执行完整链路并具备真实帧性能/区域约束验收页，Phase-L 脚本页/模板页已改为真实本地列表与详情/执行、预览/裁剪入口，Phase-C 已把脚本执行、模板匹配与无障碍能力串成可用调用链（`ScriptHost`），T28/T29 已把模板页补齐为可 SAF 导入 PNG + 应用内单矩形裁剪保存 PNG，T24 已补齐 `MultiColorMatcher` 与脚本侧 `findMultiColor` 标准 JS 对象返回，T30 已把 `findNodes` 提升为 `core-a11y` 正式选择器/节点句柄接口并补齐 `viewId`/`desc`/`className`/`textContains`/`clickable` 真机断言，T53 已在 `core-script` 建立引擎层 API 白名单与 `sealSandbox()` 沙箱封存并由 `:app` 脚本详情页执行前强制封存，T31 已落地 `exists`/`waitExist` 并复用 `WaitEngine`/stop，T32 已落地节点 `.click()`/`.setText()`（`performAction` 优先、坐标回退可观测），T42 已落地可中断 `sleep(ms)`（复用 `WaitEngine` 50ms stop 分片、未连接可用、脚本结束清理 stop 信号），T60-T65 已落地 `ScriptStore` 脚本 CRUD（原子写/重名/路径穿越拒绝）、`ScriptEditorActivity` WebView 编辑器（新建/打开/保存/重命名/语法高亮/错误提示）、脚本列表新建/编辑/删除/空态、编辑器“保存并运行”接入详情页统一运行/停止/状态与既有日志面板、模板列表删除/空态；T70/T71 已落地 `OverlayPermission` 权限引导/状态刷新、`FloatingController` 悬浮控制条（状态/停止/关闭/拖动/权限撤销监听）与 `ScreenshotCapability` Android 11+ 截图边界提示/拦截，当前 APK 已在 HONOR PPG-AN00 / Android 17 API 37 真机验收 `RESULT: ALL PASS`；`feature-editor` 提供本地 `editor.html` 与 `EditorAssets` 加载入口，未改底部四页导航与隐私门禁；T80 已于 2026-12-30 完成 JVM 单测 55/55 PASS（证据 `docs/evidence/app-T80-单元测试.txt`）；**T81 普通 App 节点场景真机验收已于 2026-12-30 完成并 `RESULT: ALL PASS`**（HONOR PPG-AN00 / Android 17 API 37：系统设置 `com.android.settings` 的 `text`/`viewId` 定位、`click`、`setText`、`waitExist`、`NODE_STALE`/`NODE_NOT_FOUND`/超时路径，以及 Honor 计算器 `com.hihonor.calculator` 的 `text`/`viewId` 点击与 `waitExist` 结果 `15`；无障碍配置启用 `flagReportViewIds|flagIncludeNotImportantViews`；证据 `docs/evidence/app-T81-*`）；**T82 2D 游戏图色场景真机验收已于 2026-12-31 完成并 `RESULT: ALL PASS`**（HONOR PPG-AN00 / Android 17 API 37：真实 Canvas 2D 宝石点击游戏 + mark.via + 本地离线夹具，经 T28 SAF 导入真实游戏截图并由 T29 拖动裁剪出 356×364 模板，`waitImage`/`findImage` NCC@0.90 命中并中心 click 使得分 0→10→20；模板缺失/无匹配/超时/stop/未连接失败路径与 T81 节点树补充确认通过；证据 `docs/evidence/app-T82-*`）；**T83 异常/中断/权限/无网络真机验收已于 2026-12-31 完成并 `RESULT: ALL PASS`**（HONOR PPG-AN00 / Android 17 API 37：无障碍未开启/运行中断开、悬浮窗未授权/运行中撤销、无网络与引擎沙箱、模板缺失/非法参数/`NODE_STALE`/JS 运行时错误/8MiB OOM、`sleep`/`wait*`/纯 JS 循环停止/重复 stop/结束后 stop/stop 后重跑，清理恢复且无本应用 FATAL；API<30 由 `ScreenshotCapability` JVM 边界单测 + 源码 + 历史 API 29 截图验证，当前 JVM 单测 57/57；证据 `docs/evidence/app-T83-*`）；T84 已完成（见上）。
- `core-image` 现提供：`PixelBuffer`/`Rgba` 像素访问层（ARGB_8888 4 通道、stride 行步长、单像素/区域读取、边界校验、Bitmap↔PixelBuffer↔GrayImage 转换、拷贝/借用/释放所有权语义、`PixelBufferCache` 按帧 generation 复用）、`ColorMatcher` 找色（每通道容差/欧氏距离/相似度百分比、region 必填裁剪、源图绝对坐标、`findColor` 首命中/`findAllColors` 多结果、`ColorSearchStats` 可观测、直接扫描 `PixelBuffer` 不复制整图）、`MultiColorMatcher` 多点找色（基准色 + 偏移点 0..8、复用 `ColorMatcher` 三种阈值语义与 `RegionConstraints`、源图绝对坐标与 score、未命中 `null`、`MultiColorSearchStats` 可观测、失败路径同步抛错并记录 `parameterError`）、`ImageMatcher` 找图（`prepare` 模板预处理、region 必填裁剪、默认 NCC@0.90 可配置、统一 `ImageMatch` 源图绝对坐标/score/模板尺寸、`ImageSearchStats` 可观测与失败路径、复用 `PixelBufferCache`）、`RegionConstraints`/`RegionLimitConfig` 统一区域约束（最小区域 1x1、单次扫描上限 1,000,000 像素、多结果上限 1000/0 不限、拒绝可观测）、`GrayImage`/`GrayImages` 灰度转换、`TemplateMatcher`（默认 NCC + 0.90，支持 Bitmap 与 PixelBuffer 源图/模板）、`WaitEngine.sleepInterruptible`/`validateSleepMs`（T42，复用 T26 同一 50ms 分片 stop 检查点，最大 `MAX_SLEEP_MS=3600000`）；T54 公开 `WaitEngine.awaitInterruptible`/私有 `awaitInterruptibly` 统一 50ms 分片停止/取消，`TemplateMatcher`/`ImageMatcher`/`ColorMatcher`/`MultiColorMatcher`/`Matchers` 匹配循环均带可选 `stopRequested` 检查点（默认 `{ false }`）。T22 真机验收证据在 `docs/evidence/T22-真机验收.txt`、`docs/evidence/T22-manifest-check.txt`、`docs/evidence/T22-states/` 与 `docs/evidence/T22-*.png`；T23 真机验收证据在 `docs/evidence/T23-真机验收.txt`、`docs/evidence/T23-manifest-check.txt`、`docs/evidence/T23-states/` 与 `docs/evidence/T23-*.png`；T25 真机验收证据在 `docs/evidence/T25-真机验收.txt`、`docs/evidence/T25-manifest-check.txt`、`docs/evidence/T25-states/` 与 `docs/evidence/T25-*.png`。
- `core-a11y` 现提供：正式 XML 配置（description、`typeWindowStateChanged|typeWindowContentChanged`、`feedbackGeneric`、`notificationTimeout=100`、可读窗口内容/手势/截图能力）；`ScriptAccessibilityService.snapshot()` 状态快照与 `AccessibilityErrorCode` 错误码；`AccessibilityEventPolicy` 事件策略（默认所有应用，可配包名白名单，1s 日志节流不丢事件）；`AccessibilityLog`（logcat + 最近 200 条内存日志）；T20 `ScreenshotProvider` 正式异步截图封装（主线程回调、总超时、350ms 串行节流、连续失败熔断、等待中断连立即失败）与同步兼容包装 `AccessibilityScreenshot.capture()`（保持原异常类型/日志兼容，新增 `AccessibilityConfigException`）；T21 `ScreenshotCache`（TTL/容量/显式失效/并发合并/失败回退/断连与重连清空/Bitmap 借用与延迟回收/可观测快照与日志，统一经 T20 节流与熔断）；T11 `AccessibilityStatusMonitor`（状态检测/四态引导/系统设置页跳转/状态广播/T14 恢复状态）；T12 `AccessibilityNodeReader`（不可变节点快照、默认 `maxDepth=32`/`maxNodes=1000`、`stats.truncated` 可观测）；T30 `AccessibilityNodeSelector`/`NodeSelector`/`NodeSelectorParser`/`NodeLocator`/`NodeHandle`/`NodeHandleResolution`/`NodeFindResult`/`NodeHandleStore`（正式节点选择器与句柄：`text`/`textContains`/`viewId`/`desc`/`className`/`clickable` AND 语义、`maxResults` 默认 50/上限 500、路径+身份指纹定位、句柄 `resolve()`/`isStale()`/`clearHandles()`、错误码 `EMPTY_SELECTOR`/`INVALID_SELECTOR`/`NODE_NOT_FOUND`/`NODE_STALE` 并写 `lastError`/日志）；T31 `NodeExistsResult`/`AccessibilityNodeSelector.exists`（命中布尔、无匹配不写 `NODE_NOT_FOUND`）；T32 `NodeActionResult`/`NodeHandle.click()`/`setText()`（`performAction` 优先、`click` 失败回退 T13 bounds 坐标点击并记录 `fallbackReason`、`setText` 校验 `editable`、错误码 `NODE_ACTION_FAILED`/`NODE_NOT_EDITABLE`、快照 `editable`）；T13 `AccessibilityGestureExecutor`（`click`/`swipe`/`longPress`、主线程异步回调、超时/取消/非法参数/未连接分类与统计；**取消语义：`cancel()` 只保证宿主回调/统计为 `GESTURE_CANCELLED`，已派发到系统的在途手势仍可能完成**）；T14 断连/重连恢复状态与提示；T54 `AccessibilityNodeReader.readActiveWindow(limits, stopRequested)` 遍历停止产出 `INTERRUPTED`，`AccessibilityNodeSelector` 各查找/存在/操作/解析/手势回退方法带可选停止钩子（手势回退 50ms 分片）并由 `:app` 映射为脚本 `null`。T10 真机验收证据在 `docs/evidence/T10-真机验收.txt`、`docs/evidence/T10-manifest-check.txt`、`docs/evidence/T10-states/` 与 `docs/evidence/T10-*.png`；T20 真机验收证据在 `docs/evidence/T20-真机验收.txt`、`docs/evidence/T20-manifest-check.txt`、`docs/evidence/T20-states/` 与 `docs/evidence/T20-*.png`；T21 真机验收证据在 `docs/evidence/T21-真机验收.txt`、`docs/evidence/T21-manifest-check.txt`、`docs/evidence/T21-states/` 与 `docs/evidence/T21-*.png`。
- `:app` 产品链路真机验收证据在 `docs/evidence/app-T25-真机验收.txt`、`docs/evidence/app-T25-manifest-check.txt`、`docs/evidence/app-T25-states/` 与 `docs/evidence/app-T25-*.png`（与 `spikes/` 的 `T25-*` 证据分开）。
- `:app` T27 真机验收证据在 `docs/evidence/app-T27-真机验收.txt`、`docs/evidence/app-T27-性能报告.md`、`docs/evidence/app-T27-manifest-check.txt`、`docs/evidence/app-T27-states/` 与 `docs/evidence/app-T27-*.png`（与 `spikes/` 证据分开）。
- `:app` 阶段 B 真机验收证据在 `docs/evidence/app-stageB-真机验收.txt`、`docs/evidence/app-stageB-manifest-check.txt`、`docs/evidence/app-stageB-states/` 与 `docs/evidence/app-stageB-*.png`（与阶段 A `spikes/` 证据分开）。
- `:app` Phase-C 真机验收证据在 `docs/evidence/app-M3-真机验收.txt`、`docs/evidence/app-M3-manifest-check.txt` 与 `docs/evidence/app-M3-*.png`（文件名保留 `app-M3-*` 以追溯）；阶段 B 证据已于 Phase-C 同轮重跑恢复为 `RESULT: ALL PASS`。
- `:app` T28/T29 真机验收证据在 `docs/evidence/app-T28-真机验收.txt`、`docs/evidence/app-T28-manifest-check.txt`、`docs/evidence/app-T28-*.png` 与 `docs/evidence/app-T29-真机验收.txt`、`docs/evidence/app-T29-manifest-check.txt`、`docs/evidence/app-T29-*.png`。
- `:app` T24 真机验收证据在 `docs/evidence/app-T24-真机验收.txt`、`docs/evidence/app-T24-manifest-check.txt` 与 `docs/evidence/app-T24-*.png`。
- `:app` T30 真机验收证据在 `docs/evidence/app-T30-真机验收.txt`、`docs/evidence/app-T30-manifest-check.txt` 与 `docs/evidence/app-T30-*.png`。
- `:app` T53 真机验收证据在 `docs/evidence/app-T53-真机验收.txt`、`docs/evidence/app-T53-manifest-check.txt` 与 `docs/evidence/app-T53-*.png`。
- `:app` T31 真机验收证据在 `docs/evidence/app-T31-真机验收.txt`、`docs/evidence/app-T31-manifest-check.txt` 与 `docs/evidence/app-T31-*.png`。
- `:app` T32 真机验收证据在 `docs/evidence/app-T32-真机验收.txt`、`docs/evidence/app-T32-manifest-check.txt` 与 `docs/evidence/app-T32-*.png`。
- `:app` T42 真机验收证据在 `docs/evidence/app-T42-真机验收.txt`、`docs/evidence/app-T42-manifest-check.txt` 与 `docs/evidence/app-T42-*.png`。
- `:app` T54 真机验收证据在 `docs/evidence/app-T54-真机验收.txt`、`docs/evidence/app-T54-manifest-check.txt` 与 `docs/evidence/app-T54-*.png`。
- `:app` T55 真机验收证据在 `docs/evidence/app-T55-真机验收.txt`、`docs/evidence/app-T55-manifest-check.txt` 与 `docs/evidence/app-T55-*.png`。
- `:app` T60/T62/T65 真机验收证据在 `docs/evidence/app-T60-真机验收.txt`、`docs/evidence/app-T60-manifest-check.txt` 与 `docs/evidence/app-T60-*.png`；T61/T63/T64 真机验收证据在 `docs/evidence/app-T61-真机验收.txt`、`docs/evidence/app-T61-manifest-check.txt` 与 `docs/evidence/app-T61-*.png`。
- `:app` T70 真机验收证据在 `docs/evidence/app-T70-真机验收.txt`、`docs/evidence/app-T70-manifest-check.txt` 与 `docs/evidence/app-T70-*.png`；T71 真机验收证据在 `docs/evidence/app-T71-真机验收.txt`、`docs/evidence/app-T71-manifest-check.txt` 与 `docs/evidence/app-T71-*.png`（当前 APK 记录均显式标注 HONOR PPG-AN00 / Android 17 API 37）。
- `:app` T83 真机验收证据在 `docs/evidence/app-T83-真机验收.txt`、`docs/evidence/app-T83-manifest-check.txt` 与 `docs/evidence/app-T83-*.png`（当前 APK 记录显式标注 HONOR PPG-AN00 / Android 17 API 37；API<30 降级由 JVM 单测/源码/历史 API 29 截图验证）。
- `:app` T84 最终验收证据在 `docs/evidence/app-T84-真机验收.txt`、`docs/evidence/app-T84-manifest-check.txt`、`docs/evidence/app-T84-回归清单.md` 与 `docs/evidence/app-T84-*.png`；每次真机验收均标注设备型号与系统 API（本次为 HONOR PPG-AN00 / Android 17 API 37）。
- **T27 图色性能与区域约束已完成并真机验收 `RESULT: ALL PASS`（2026-12-23）**：`core-image` 统一 `RegionConstraints`/`RegionLimitConfig`（region 必填+越界裁剪、最小区域默认 1x1、单次扫描上限默认 1,000,000、多结果默认上限 1000/0 不限、拒绝可观测）；`:app` 新增 `T27Activity` 真实帧性能/约束/NCC 复核链路与 `scripts/verify_app_t27.py` 可复现性能报告；默认值保持兼容（NCC@0.90 不变）。**阶段 B（T11/T12/T13/T14 + core-script 接入 `:app`）已完成并真机验收 `RESULT: ALL PASS`（2026-12-23）**：新增 `StageBActivity` 一键完整链路与 `scripts/verify_app_stageB.py`，首页/关于页接入 T11/T14 状态引导与断连恢复提示，T12 截断标记 `stats.truncated` 可观测，T13 取消语义三处写明（`cancel()` 只保证宿主回调/统计为 `GESTURE_CANCELLED`，已派发到系统的在途手势仍可能完成），T52 已知限制保留（JS 边界的找图返回暂保留 JSON 字符串形态，正式 T52 改为标准 JS 对象返回）。**Phase-L 脚本页/模板页真实列表骨架已完成并真机验收 `RESULT: ALL PASS`（2026-12-23）**：`LocalLibrary` 扫描本地 `scripts/`、`templates/`，脚本页/模板页真实列表 + 空态 + 刷新，`ScriptDetailActivity`（详情/执行，复用 `core-script`）与 `TemplateDetailActivity`（预览/裁剪入口），版本 `0.2.0-alpha`；**Phase-C（脚本执行 + 模板匹配 + 无障碍能力调用链）已完成并真机验收 `RESULT: ALL PASS`（2026-12-23）**：`:app` 新增 `ScriptHost` 脚本宿主绑定层（绑定不下沉 `core-script`），`findImage` 按 [`docs/T52-findImage-JS对象返回-接口设计.md`](docs/T52-findImage-JS对象返回-接口设计.md) 返回**标准 JS 对象**（稳定字段 `x/y/width/height/score` + 扩展字段 stats），`findImageJson` 兼容别名保留一个版本周期，模板名含扩展名、未命中返回 `null`、错误以 `Error` 抛出并落 `ScriptEvaluationException`；同时提供 `isConnected`/`screenSize`/`capture`/`findColor`/`click`/`swipe`/`longPress`/`findNodes`；验收脚本统一走 `scripts/run_verify.sh` 原子写保护。**T30 节点选择器与节点句柄已完成并真机验收 `RESULT: ALL PASS`（2026-12-25）**：`core-a11y` 新增正式 `NodeSelector`/`NodeHandle`/`AccessibilityNodeSelector` 与 `EMPTY_SELECTOR`/`INVALID_SELECTOR`/`NODE_NOT_FOUND`/`NODE_STALE` 错误码，`:app` `ScriptHost.findNodes` 切换正式接口并支持六类条件、`maxResults`/`maxDepth`/`maxNodes`、节点 `.refresh()`/`.isStale()` 与 `refreshNode`/`isNodeStale`，脚本起止清理句柄使旧句柄可观测为 `NODE_STALE`，`core-script` 边界未改动。**T53 沙箱与白名单已完成并真机验收 `RESULT: ALL PASS`（2026-12-25）**：`core-script` 新增 `ScriptApiWhitelist` 与 `QuickJsScriptEngine.sealSandbox()` 引擎层白名单/封箱机制，`:app` `ScriptHost` 声明 14 项公开 API 与 `__sl_*` 内部绑定、详情页执行前封存，非白名单全局/文件/网络/内部桥访问统一抛 `SANDBOX_BLOCKED` 可观测，未绑定 API 抛 `ReferenceError`，模板路径穿越被拒，正常白名单 API 行为保持。**T31 `exists()`/`waitExist()` 已完成并真机验收 `RESULT: ALL PASS`（2026-12-25）**：`core-a11y` 新增正式 `NodeExistsResult`/`AccessibilityNodeSelector.exists`，`:app` `ScriptHost` 新增 `exists`/`waitExist`（复用 `WaitEngine.waitFor` 与 `engine.isStopRequested`，命中返回带句柄节点与 `wait` 统计、超时/停止返回 `null`，公开 API 白名单扩为 19 项），节点不存在/等待超时/等待停止可区分。**T32 节点 `.click()`/`.setText()` 已完成并真机验收 `RESULT: ALL PASS`（2026-12-25）**：`core-a11y` 新增 `NodeActionResult` 与句柄 `click`/`setText`（`performAction` 优先、坐标回退记录 `fallbackReason`、`NODE_STALE`/`NOT_CONNECTED`/`NODE_NOT_EDITABLE`/`NODE_ACTION_FAILED`/`INVALID_ARGUMENT` 可观测、快照 `editable`），`:app` `ScriptHost` 挂载 `.click()`/`.setText(text)` 并同步内部绑定/白名单，跨应用系统设置真实节点点击/输入与运行中断开路径均经真机验证。**T42 可中断 `sleep(ms)` 已完成并真机验收 `RESULT: ALL PASS`（2026-12-28）**：`core-image` `WaitEngine` 新增正式 `sleepInterruptible`/`validateSleepMs`/`MAX_SLEEP_MS`（复用 T26/T54 同一 50ms 分片 stop 检查点，不另写循环），`:app` `ScriptHost` 新增 `sleep(ms)`/`__sl_sleep` 并同步白名单为 20 项，非法参数均 `INVALID_ARGUMENT`、正常返回 `undefined`、stop 打断 `outcome=stopped` 快速退出、未连接无障碍服务也可用、`ScriptHost.end()` 清除 stop 信号。**T54 统一阻塞 API 中断机制已完成并真机验收 `RESULT: ALL PASS`（2026-12-28）**：`core-image` `WaitEngine.awaitInterruptible` 统一 50ms 分片停止机制并被 `sleep`/`wait*` 复用，图色匹配/节点遍历/操作/手势回退全部带 stop 检查点，`QuickJsScriptEngine` 首次 stop 时间戳/重复 stop 幂等/每次求值重置，`:app` `ScriptHost` 全部阻塞 API 接入 `stopSignal` 且停止返回 `null`/无宿主错误、`ScriptDetailActivity` 支持重复 stop 计数/结束后 stop 忽略/stop 后重跑（18 个阻塞 API 停止响应 2–58ms，重复 stop `stop 请求 2 次`，全部真机通过）。**T55 日志回传与错误堆栈已完成并真机验收 `RESULT: ALL PASS`（2026-12-28）**：新增 `ScriptLog.kt`（INFO/WARN/ERROR、毫秒时间戳、2000 行/512KiB/单条 4096 字符有界缓冲与省略计数），`ScriptHost` 统一 `onLog` 回调并输出异常 ERROR 摘要，`ScriptDetailActivity` 实时增量渲染日志、运行中清空生效、展示 `ScriptEvaluationException` 文件/行/列/完整堆栈、持久保留异常前日志，大日志行数/单条截断均真机验证。**T60-T65 脚本 CRUD / WebView 编辑器 / 脚本与模板管理页已完成并真机验收 `RESULT: ALL PASS`（2026-12-29）**：`ScriptStore` 原子写/重名/路径穿越拒绝，`ScriptEditorActivity` WebView 本地编辑器 + 语法高亮 + 新建/打开/保存/重命名/错误提示，脚本列表新建/编辑/删除/空态，编辑器“保存并运行”进入 `ScriptDetailActivity` 复用统一运行/停止/状态与既有日志面板，模板列表删除/空态；**下一步待用户确认后进入 T70/T71 悬浮窗等后续任务**。
- 没有引入 OpenCV；Spike demo 不被产品模块依赖；`core-script` 的 quickjs-kt 依赖来自正式选型而非 Spike 代码。
- 产品包与所有验证 demo 均不声明 `INTERNET` 权限；验证期间仅在构建阶段联网拉取依赖。
