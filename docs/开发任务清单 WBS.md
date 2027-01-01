> 估算单位为“开发人日”，不含产品设计、测试管理、发布上架。建议按依赖顺序推进。
>
> **状态更新：2027-01-01（T84 完成，MVP 0.4.0 收口）**
>
> 图例：✅ 已完成（已开发并完成验收/关键验证）｜🟡 部分完成（已有实现，但 WBS 任务尚未正式收口）｜⬜ 未开始
>
> 当前进度：**已完成 45 / 45 项，部分完成 0 项，未开始 0 项**。
> - 阶段 0：4/4 完成
> - 阶段 1：5/5 完成
> - 阶段 2：10/10 完成
> - 阶段 3：7/7 完成（T30/T31/T32/T33/T40/T41/T42 已全部收口）
> - 阶段 4：6/6 完成（T50/T51/T52/T53/T54/T55 已全部收口）
> - 阶段 5：6/6 完成（T60/T61/T62/T63/T64/T65）
> - 阶段 6：2/2 完成（T70/T71）
> - 阶段 7：5/5 完成（T80/T81/T82/T83/T84）
> - 里程碑：M1 ✅ 达标、M2 ✅ 达标、M3 ✅ 达标、M4 ✅ 达标（详见文末里程碑表）。
> - 本轮收口：T33/T40/T41/T50/T51/T52 六项既有 🟡 全部逐项收口为 ✅；T00 §8 第 10 条补充模板分辨率提示（`TemplateDetailActivity`“分辨率提示”卡片，T84 真机断言）；版本提升至 `0.4.0`（`versionCode = 2`）；T84 最终真机验收 `RESULT: ALL PASS`（HONOR PPG-AN00 / Android 17 API 37），JVM 单测 57/57 PASS，回归逐项清单见 `docs/evidence/app-T84-回归清单.md`，使用说明见 `docs/ScriptLite使用说明.md`。

## 阶段 0：项目准备与工程基础

| 任务ID | 任务                                                                | 依赖  | 优先级 | 产出/验收          | 估算  | 状态                               |
| ---- | ----------------------------------------------------------------- | --- | --- | -------------- | --- | -------------------------------- |
| T00  | 需求基线冻结与验收用例大纲                                                     | 无   | P0  | v0.4 需求、验收清单   | 0.5 | ✅ 已完成（v0.4 需求基线已冻结）              |
| T01  | Android 工程初始化：包名 `com.scriptlite.app`、minSdk 29、targetSdk 34、模块分层 | T00 | P0  | 可编译工程          | 1   | ✅ 已完成（模块分层与构建通过；2026-12-29 经用户授权将 minSdk 由 30 下调为 29 以兼容 Android 10 真机验收设备 ONEPLUS A5010 / API 29；截图能力仍需 Android 11+） |
| T02  | 权限清单与隐私说明骨架：无障碍、悬浮窗、无网络权限                                         | T01 | P0  | Manifest、隐私页文案 | 0.5 | ✅ 已完成（2026-12-21，证据 `T02-T03-*`） |
| T03  | 基础页面框架：首页、脚本页、模板页、关于页                                             | T01 | P0  | 导航可用           | 1   | ✅ 已完成（2026-12-21，证据 `T02-T03-*`） |

## 阶段 1：无障碍服务与基础操作

| 任务ID | 任务                             | 依赖  | 优先级 | 产出/验收                | 估算  | 状态                                                |
| ---- | ------------------------------ | --- | --- | -------------------- | --- | ------------------------------------------------- |
| T10  | AccessibilityService 注册与配置     | T01 | P0  | 服务可开启                | 1   | ✅ 已完成（2026-12-21，证据 `T10-*`）                      |
| T11  | 无障碍状态检测与开启引导跳转                 | T10 | P0  | 状态正确，可跳转设置页          | 0.5 | ✅ 已完成（2026-12-23，证据 `app-stageB-*` / `T11-T14-*`） |
| T12  | 节点树读取封装：text/id/desc/className | T10 | P0  | 可读取节点属性              | 1.5 | ✅ 已完成（2026-12-23，证据 `app-stageB-*` / `T12-T13-*`） |
| T13  | 手势执行封装：click/swipe/longPress   | T10 | P0  | `dispatchGesture` 可用 | 1.5 | ✅ 已完成（2026-12-23，证据 `app-stageB-*` / `T12-T13-*`） |
| T14  | 服务断连恢复与错误处理                    | T10 | P0  | 断连提示、可恢复             | 1   | ✅ 已完成（2026-12-23，证据 `app-stageB-*` / `T11-T14-*`） |

## 阶段 2：截图与图色引擎

| 任务ID | 任务 | 依赖 | 优先级 | 产出/验收 | 估算 | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| T20 | `takeScreenshot()` 封装与失败处理 | T10 | P0 | Android 11+ 可截图 | 2 | ✅ 已完成（2026-12-22，证据 `T20-*`） |
| T21 | 截图缓存与频率限制 | T20 | P0 | 连续查找不重复高频截屏 | 1 | ✅ 已完成（2026-12-22，证据 `T21-*`） |
| T22 | 图像转换与像素访问层：Bitmap/RGBA | T20 | P0 | 可供找色/模板使用 | 1 | ✅ 已完成（2026-12-22，证据 `T22-*`） |
| T23 | `findColor()` 区域+阈值 | T22 | P0 | 找到返回坐标，否则 null | 1.5 | ✅ 已完成（2026-12-22，证据 `T23-*`） |
| T24 | `findMultiColor()` 基准+偏移点 ≤8 | T23 | P0 | 满足条件返回基准坐标 | 2 | ✅ 已完成（2026-12-24，证据 `app-T24-*`） |
| T25 | `findImage()` 模板匹配与相似度 | T22 | P0 | 返回坐标与分数 | 3 | ✅ 已完成（2026-12-22 算法 + 2026-12-23 `:app` 产品接入，证据 `T25-*` / `app-T25-*`） |
| T26 | `waitColor/waitMultiColor/waitImage` 轮询、超时、可中断 | T23/T24/T25 | P0 | 超时 null，停止可打断 | 2 | ✅ 已完成（2026-12-25，证据 `app-T26-*`） |
| T27 | 图色性能与区域约束：region 必填、默认受限区域、日志分数 | T23/T25 | P0 | 无无约束全屏扫描 | 1 | ✅ 已完成（2026-12-23，证据 `app-T27-*`） |
| T28 | 外部导入 PNG 到 `templates/` | T03 | P0 | 文件选择器导入成功 | 1 | ✅ 已完成（2026-12-24，证据 `app-T28-*`） |
| T29 | 应用内单矩形裁剪并保存 PNG | T20/T28 | P0 | 裁剪后脚本可加载 | 2 | ✅ 已完成（2026-12-24，证据 `app-T29-*`） |

## 阶段 3：节点选择器与操作 API

| 任务ID | 任务 | 依赖 | 优先级 | 产出/验收 | 估算 | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| T30 | 选择器 `text/id/desc/className` | T12 | P0 | 能返回节点对象 | 2 | ✅ 已完成（2026-12-25，证据 `app-T30-*`） |
| T31 | `waitExist()` / `exists()` | T30 | P0 | 超时 null；存在 true | 1 | ✅ 已完成（2026-12-25，证据 `app-T31-*`） |
| T32 | 节点 `.click()` / `.setText()` | T13/T30 | P0 | 点击/输入成功 | 1.5 | ✅ 已完成（2026-12-25，证据 `app-T32-*`） |
| T33 | 节点查找深度与数量限制 | T30 | P0 | 极端页面不卡死 | 1 | ✅ 已完成（2027-01-01 收口：`NodeReadLimits` 默认 `maxDepth=32`/`maxNodes=1000`、`maxResults` 默认 50/上限 500，超限返回 `truncated`/`resultsTruncated` 统计；JVM `NodeReaderLimitsTest`(5)/`NodeSelectorTest`(12) 覆盖深度边界、节点预算、停止信号与路径遍历；真机系统设置页默认读取 107 节点/最深 16 层/1.4ms，`maxNodes=5`/`maxDepth=2` 截断正常无卡顿，T30 限制统计与 T84 选择器/节点验收通过；证据 `docs/evidence/app-T30-真机验收.txt`、`app-T82-真机验收.txt`、`app-T84-真机验收.txt`、`app-T80-单元测试.txt`） |
| T40 | 全局 `click(x,y)` | T13 | P0 | 坐标点击成功 | 0.5 | ✅ 已完成（2027-01-01 收口：`ScriptHost` 全局 `click(x,y)` 走 `AccessibilityGestureExecutor.click`，返回 `{ok:true,type:"CLICK",elapsedMs}`；真机 T84 图色六类命中对象 `.click()` 复用全局 `click` 成功点击“清空日志”按钮，历史 `app-M3-真机验收.txt` 全局 `click` 成功、T54 停止响应 7ms、T83 未连接返回 `ok=false`；证据 `docs/evidence/app-M3-真机验收.txt`、`app-T54-真机验收.txt`、`app-T83-真机验收.txt`、`app-T84-真机验收.txt`） |
| T41 | 全局 `swipe(x1,y1,x2,y2,duration)` | T13 | P0 | 滑动成功 | 0.5 | ✅ 已完成（2027-01-01 收口：脚本全局 `swipe(x1,y1,x2,y2,durationMs?)` 与 `longPress(x,y,durationMs?)` 已绑定，默认 300ms/600ms、参数校验、`GESTURE_*` 错误可观测；真机 `app-M3` `swipe` 真实成功（201ms）、T54 阻塞停止响应 `swipe=46ms`/`longPress=52ms`、T83 未连接/非法参数路径；证据 `docs/evidence/app-M3-真机验收.txt`、`app-T54-真机验收.txt`、`app-T83-真机验收.txt`） |
| T42 | `sleep(ms)` 可中断 | T26 | P0 | 停止可打断 | 0.5 | ✅ 已完成（2026-12-28，证据 `app-T42-*`） |

## 阶段 4：QuickJS 运行时与 API 桥

| 任务ID | 任务 | 依赖 | 优先级 | 产出/验收 | 估算 | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| T50 | QuickJS JNI 集成 | T01 | P0 | 可执行 JS | 3 | ✅ 已完成（2027-01-01 收口：`core-script` 集成 `quickjs-kt 1.1.4`，Spike 1 7/7 PASS，阶段 B 真机 `core-script` 18 项全部通过（宿主绑定/stop/timeout/JS 错误/OOM/协程取消/复用/close 后异常），T83 真机验证 JS 运行时错误/8MiB OOM 分类为 `ScriptEvaluationException`，T84 真机验证 25 项公开 API 沙箱/脚本执行；证据 `SPIKE-quickjs-result.md`、`docs/evidence/app-stageB-真机验收.txt`、`app-T83-真机验收.txt`、`app-T84-真机验收.txt`） |
| T51 | 脚本生命周期：启动/停止/异常捕获 | T50 | P0 | 异常不崩溃 | 2 | ✅ 已完成（2027-01-01 收口：`QuickJsScriptEngine` 启动/停止/超时/异常分类与每次求值重置，`ScriptDetailActivity` 统一执行/停止/状态/错误摘要/重跑，`ScriptHost.begin()/end()` 清理帧/模板/句柄/stop 信号；T54/T55/T83/T84 真机覆盖停止、重复 stop、结束后 stop、stop 后重跑、运行中断开/撤销、JS 运行时错误、8MiB OOM、脚本内 `stop()` 立即以 `ScriptStoppedException` 收尾且宿主不崩溃；证据 `docs/evidence/app-T54-真机验收.txt`、`app-T55-真机验收.txt`、`app-T83-真机验收.txt`、`app-T84-真机验收.txt`） |
| T52 | API 桥：选择器/图色/操作/日志/stop | T30/T23/T40/T50 | P0 | 脚本可调用全部 MVP API | 3 | ✅ 已完成（2027-01-01 收口：公开 API 扩为 25 项，新增全局 `text`/`id`/`desc`/`className`/`stop` 与内部 `__sl_stop`；选择器支持 `.text/.id/.desc/.className` 链式组合及 `.exists()/.waitExist()/.click()/.setText()`；节点支持 `.exists()/.waitExist()/.click()/.setText()`；`findImage`/`waitImage`/`findColor`/`waitColor`/`findMultiColor`/`waitMultiColor` 命中对象统一带 `.click()`；`stop()` 记录 `stop outcome=requested` 并复用引擎停止链路；`findImageJson` 保留为 0.4.x 兼容别名（返回 JSON 字符串，下一主版本移除）；T84 真机逐项验证选择器/节点/命中 `.click()`/跨应用系统设置/全局 `stop()` 与重跑，T53/T83 沙箱与异常路径持续通过；证据 `docs/evidence/app-T84-真机验收.txt`、`app-T84-manifest-check.txt`、`app-T53-真机验收.txt`、`app-T83-真机验收.txt`） |
| T53 | 沙箱与白名单：不暴露文件系统/网络 | T50 | P0 | 脚本无法直接访问文件/网络 | 1 | ✅ 已完成（2026-12-25，证据 `app-T53-*`） |
| T54 | 阻塞 API 中断机制 | T26/T51 | P0 | 停止后等待类 API 可取消 | 2 | ✅ 已完成（2026-12-28，证据 `app-T54-*`） |
| T55 | 日志回传与错误堆栈 | T51 | P0 | 日志面板可读 | 1 | ✅ 已完成（2026-12-28，证据 `app-T55-*`） |

## 阶段 5：脚本管理、编辑器与模板管理 UI

| 任务ID | 任务 | 依赖 | 优先级 | 产出/验收 | 估算 | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| T60 | `scripts/` 目录 CRUD | T01 | P0 | 脚本持久化 | 1 | ✅ 已完成（2026-12-29，证据 `app-T60-*`：`ScriptStore` 新建/保存/重命名/删除/重名追加 `_2/_3`/同目录临时文件原子写入/路径穿越拒绝；既有 `LocalLibrary` 扫描排序详情只读行为保持） |
| T61 | WebView 脚本编辑器：新建/打开/保存 | T60/T03 | P0 | 保存内容一致 | 2 | ✅ 已完成（2026-12-29，证据 `app-T61-*`：`ScriptEditorActivity` 本地 WebView `editor.html` + `<textarea>` + JS 语法高亮 + `ScriptBridge`；新建/打开/保存/重命名/未保存确认/错误提示；保存内容逐字符一致，列表自动刷新） |
| T62 | 脚本列表页 | T60 | P0 | 可查看/打开/删除 | 1 | ✅ 已完成（2026-12-29，证据 `app-T60-*`：列表行内“编辑”/“删除”、删除二次确认（`确认删除`/`取消`）、删除后提示/刷新/空态恢复；点击标题仍进入详情） |
| T63 | 运行/停止按钮与状态联动 | T51/T61 | P0 | 状态正确变化 | 1 | ✅ 已完成（2026-12-29，证据 `app-T61-*`：编辑器“保存并运行”保存后带 `EXTRA_AUTO_RUN` 进入 `ScriptDetailActivity` 复用统一执行/停止/状态联动；详情页“编辑脚本”返回编辑器） |
| T64 | 日志面板与清空 | T55/T61 | P0 | 实时显示、清空生效 | 1 | ✅ 已完成（2026-12-29，证据 `app-T61-*`：编辑器不新增第二套日志实现，复用 `ScriptDetailActivity` 既有 `ScriptLogBuffer`/日志面板/清空按钮；保存并运行后日志显示 `[INFO] 123`） |
| T65 | 模板管理页：列表/导入/裁剪入口/删除 | T28/T29 | P0 | 模板可管理 | 2 | ✅ 已完成（2026-12-29，证据 `app-T60-*`：模板行新增“删除”二次确认，`LocalLibrary.deleteTemplate` 校验 `templates/` 越界与图片扩展名，删除后磁盘消失/提示/刷新/空态；既有列表/预览/SAF 导入/裁剪入口保持） |

## 阶段 6：悬浮窗与运行控制

| 任务ID | 任务 | 依赖 | 优先级 | 产出/验收 | 估算 | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| T70 | 悬浮窗权限引导 | T03 | P0 | 未授权提示，授权可用 | 0.5 | ✅ 已完成（2026-12-30，当前 APK 证据 `app-T70-*`，设备 HONOR PPG-AN00 / Android 17 API 37：`OverlayPermission` 统一检测/package URI 跳转系统悬浮窗权限设置；首页/详情页/关于页状态与 `onResume` 刷新；未授权明确提示且不阻断脚本；授权后详情页运行真实出现 `TYPE_APPLICATION_OVERLAY` 悬浮窗并自动移除；截图边界 `ScreenshotCapability` API 30“需 Android 11+”贯穿 provider/host/五入口提示并拦截 API<30 一键链路） |
| T71 | 悬浮窗显示状态/停止/拖动 | T70/T51 | P0 | 状态一致，停止有效 | 1.5 | ✅ 已完成（2026-12-30，当前 APK 证据 `app-T71-*`，设备 HONOR PPG-AN00 / Android 17 API 37：`FloatingController` `TYPE_APPLICATION_OVERLAY`/`FLAG_NOT_FOCUSABLE`/`TRANSLUCENT`/`TOP|START`/初始 `(100,200)`；运行中/已完成/已停止状态同步、停止/关闭按钮、拖动与边界钳制；`ScriptDetailActivity` 单一 `requestStop()` 承接详情页与悬浮窗停止（`stop 请求 1 次`）；权限撤销 4s 内安全移除并刷新提示/结束后提示“脚本已结束”；无残留窗口/无本应用 FATAL） |

## 阶段 7：测试与验收

| 任务ID | 任务                | 依赖              | 优先级 | 产出/验收          | 估算  | 状态                                |
| ---- | ----------------- | --------------- | --- | -------------- | --- | --------------------------------- |
| T80  | 单元测试：找色/多点/模板/选择器 | T23/T24/T25/T30 | P0  | 核心算法用例通过       | 2   | ✅ 已完成（2026-12-30，JVM 单测 55/55 PASS：`core-image` 38 + `core-a11y` 17；覆盖阈值边界/region 裁剪/stride/多点偏移上限 8/节点过期与遍历限制；证据 `docs/evidence/app-T80-单元测试.txt`） |
| T81  | 真机集成：普通 App 节点场景  | T32/T52         | P0  | `text/id` 点击通过 | 1.5 | ✅ 已完成（2026-12-30，HONOR PPG-AN00 / Android 17 API 37 真机 `RESULT: ALL PASS`；系统设置 `com.android.settings` 与 Honor 计算器 `com.hihonor.calculator` 跨两个普通 App 验证 `text`/`viewId` → `click`/`setText` → `waitExist`，含 `NODE_NOT_FOUND`/超时/`NODE_STALE`/`NOT_CONNECTED` 失败路径；无障碍配置启用 `flagReportViewIds\|flagIncludeNotImportantViews` 使未标记 importantForAccessibility 的视图可读；证据 `docs/evidence/app-T81-*`） |
| T82  | 真机集成：2D 游戏图色场景    | T25/T26/T29     | P0  | 裁剪模板找图点击通过     | 2   | ✅ 已完成（2026-12-31，HONOR PPG-AN00 / Android 17 API 37 真机 `RESULT: ALL PASS`；真实浏览器 mark.via 打开本地离线 Canvas 2D 宝石点击游戏，经 T28 SAF 导入真实游戏截图并由 T29 拖动裁剪 356×364 模板，`waitImage`/`findImage` NCC@0.90 命中并中心 click 使得分 0→10→20；模板缺失/无匹配/超时/stop/未连接失败路径通过；同场记录 T81 节点树补充确认 107 节点/最深 16 层/1.4ms 及 maxNodes=5/maxDepth=2 截断正常；证据 `docs/evidence/app-T82-*`） |
| T83  | 异常/中断/权限/无网络测试    | T54/T70/T42     | P0  | 异常不崩溃，停止有效     | 1.5 | ✅ 已完成（2026-12-31，HONOR PPG-AN00 / Android 17 API 37 真机 `RESULT: ALL PASS`；无障碍未开启/运行中断开、悬浮窗未授权/运行中撤销、无网络与引擎沙箱、模板缺失/非法参数/`NODE_STALE`/JS 运行时错误/8MiB OOM、`sleep`/`wait*`/纯 JS 循环停止/重复 stop/结束后 stop/stop 后重跑，清理恢复且无本应用 FATAL；API<30 由 `ScreenshotCapability` JVM 边界单测 + 源码 + 历史 API 29 截图验证，当前 JVM 单测 57/57；证据 `docs/evidence/app-T83-*`） |
| T84  | 验收回归与使用文档         | T80-T83         | P0  | 验收清单通过         | 1   | ✅ 已完成（2027-01-01，版本 `0.4.0`/`versionCode=2`，HONOR PPG-AN00 / Android 17 API 37 真机 `RESULT: ALL PASS`：T00 §8 全部 10 条、TC-IMG-01..12、TC-API-01..08、TC-E2E-01..08、TC-PERF-01..05 逐项 PASS 并有证据路径，见 `docs/evidence/app-T84-回归清单.md`；补模板详情“分辨率提示”卡片（T00 §8 第 10 条）并在 T84 真机断言；完成 `docs/ScriptLite使用说明.md`（能力/限制/25 项 API 速查/模板制作/复跑命令）与 README/WBS/技术方案/任务清单收口；T33/T40/T41/T50/T51/T52 全部收口，WBS 45/45 ✅，M3/M4 达标；JVM 单测 57/57 PASS；证据 `docs/evidence/app-T84-*`） |

---

## 关键路径

`T01 ✅ → T10 ✅ → T20 ✅ → T22 ✅ → T23 ✅ / T25 ✅ → T26 ✅ → T42 ✅ → T54 ✅ / T55 ✅ → T52 ✅ → T60 ✅ → T61 ✅ → T63 ✅ → T70 ✅ → T71 ✅ → T80 ✅ → T81 ✅ → T82 ✅ → T83 ✅ → T84 ✅`（WBS 全部 45/45 ✅）

## 里程碑建议

| 里程碑 | 内容 | 完成标志 | 当前状态 |
| --- | --- | --- | --- |
| M1 基础可用 | 无障碍 + 截图 + 基础找色 | 能截图并找色 | ✅ 已达标（T02/T03/T10-T14/T20-T23/T25/T27 均已完成） |
| M2 图色闭环 | 模板匹配 + 多点找色 + 等待 + 裁剪 | 2D 游戏脚本可跑 | ✅ 已达标（T24-T29 均已完成并真机验收 `RESULT: ALL PASS`） |
| M3 脚本闭环 | QuickJS + API 桥 + 编辑器 + 悬浮窗 | 可编辑运行停止 | ✅ 已达标（2027-01-01：T30/T31/T32/T33/T40/T41/T42/T50/T51/T52/T53/T54/T55/T60/T61/T62/T63/T64/T65/T70/T71 全部 ✅；25 项公开 API、选择器链、节点/命中对象 `.click()`、全局 `stop()`、可中断阻塞 API、日志/错误堆栈、WebView 编辑器、脚本 CRUD、悬浮控制条均真机验收 PASS；证据 `docs/evidence/app-T84-*` 及历史 `app-T30..T71-*`） |
| M4 验收 | 普通 App 兼容 + 异常测试 + 回归 | 验收标准全部通过 | ✅ 已达标（2027-01-01：T80 JVM 单测 57/57 PASS（含 T83 新增 API 29/30 边界 2 项）、T81 普通 App 节点场景、T82 2D 游戏图色场景、T83 异常/中断/权限/无网络、T84 最终回归/使用文档全部完成且真机 `RESULT: ALL PASS`；T00 §8 全部 10 条与 TC-IMG/API/E2E/PERF 逐项 PASS（证据路径见 `docs/evidence/app-T84-回归清单.md`）；当前 APK 0.4.0 `app-debug.apk` 10,024,641 字节 sha256 `46aa847d78d879c6c52b808b5c9c410e7e639149a4436e6dc111ad2e4c455387`） |

---
