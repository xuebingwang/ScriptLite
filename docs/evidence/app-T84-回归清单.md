# T84 验收回归清单（MVP 0.4.0）

> 日期：2027-01-01　版本：`0.4.0`（`versionCode = 2`）　设备：HONOR PPG-AN00 / Android 17 API 37（1264×2800）
> 最终 APK：`app/build/outputs/apk/debug/app-debug.apk`，9,271,106 字节，sha256 `d343a156a6220cc9545722dd2f6b54544063c8db9a8b62458a8747e82aa49848`
> 最终真机验收：`docs/evidence/app-T84-真机验收.txt`（`RESULT: ALL PASS`）；Manifest/源码核对：`docs/evidence/app-T84-manifest-check.txt`；JVM 全量单测：`./gradlew test` 57/57 PASS（`core-image` 38 + `core-a11y` 19，含 T83 新增 `ScreenshotCapabilityTest` 2 项）。
> 使用说明：`docs/ScriptLite使用说明.md`。

说明：表中“证据”均为仓库内路径；历史证据中记录的旧版本 `0.2.0-alpha`/旧 API 数量为当时事实，回归结论以本表列出的实际断言内容为准；T84 当前版本证据统一为 `0.4.0`。

## 0. 最终 APK 体积复核（清理重建）

- 最终 APK：`app/build/outputs/apk/debug/app-debug.apk`，**9,271,106 字节**，sha256 `d343a156a6220cc9545722dd2f6b54544063c8db9a8b62458a8747e82aa49848`，`versionName=0.4.0`/`versionCode=2`，仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`。
- 构建命令：`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew clean :app:assembleDebug --no-build-cache --console=plain`（`BUILD SUCCESSFUL`）；`apksigner verify` v2 验签通过。
- 体积变化核对：T83/T84 此前未清理的增量打包 APK 曾增长到 9,559,717 / 10,024,641 字节；最终 clean 产物为 9,271,106 字节，较 10,024,641 减少 **753,535 字节**。ZIP 逐条比对确认清理前后条目集合、CRC、压缩/解压大小与条目内容完全一致（共 33 个条目）；差异来自旧 APK 中 `classes6.dex` 与 `lib/arm64-v8a/libquickjs.so` 之间的 751,702 字节空洞（12 个空文件名/0 长度 local header + 填充，`classes7.dex` 被增量打包移动到末尾后原位置未回收）及少量页对齐差异。属于**增量打包产物异常膨胀**，不是资源、依赖、构建配置或代码体积增长；clean 重建已消除。
- 最终 T84 真机验收已在上述 clean APK 上复跑：`docs/evidence/app-T84-真机验收.txt`、`docs/evidence/app-T84-manifest-check.txt` 均记录该 APK 的 `bytes=9271106` 与 sha256；结果 `RESULT: ALL PASS`。

## 1. T00 §8 MVP 验收标准（10 条）

来源：`docs/ScriptLite需求文档.md` §8。

| # | 验收标准（原文要点） | 结论 | 证据与实测结果 |
|---:|---|---|---|
| 1 | 2D 游戏 UI 中，应用内裁剪模板并保存，脚本 `findImage()` 找到并点击 | PASS | `docs/evidence/app-T82-真机验收.txt`：真实离线 Canvas 2D 宝石游戏，T29 拖动裁剪 356×364 模板 `t82-game-source_crop.png`，`waitImage` 命中 (455,756) score=0.9993 并中心 click 得分 0→10，`findImage` 命中 (454,756) score=1.0000 68.9ms 并 click 得分 10→20；`docs/evidence/app-T84-真机验收.txt`：真实详情页裁剪/注入 1092×123 模板 `findImage`/`waitImage` 命中并 `.click()` 真实点击“清空日志”按钮（`click=true CLICK 15`）；`app-T29-真机验收.txt` 验证应用内裁剪保存 PNG |
| 2 | 外部导入同分辨率 PNG 模板，脚本可匹配 | PASS | `docs/evidence/app-T28-真机验收.txt`：SAF 导入 PNG 到 `templates/`，落盘字节与源文件逐字节一致（sha256 相同）；`docs/evidence/app-T82-真机验收.txt`：经 SAF 导入真实本机同分辨率游戏截图后裁剪并由 `waitImage`/`findImage` NCC@0.90 命中；`docs/evidence/app-T84-真机验收.txt`：同分辨率 PNG 模板 `t84_clear.png` 在真实画面命中（findImage score≈1.0） |
| 3 | `findMultiColor()` 在指定区域找到基准点+偏移点颜色并点击 | PASS | `docs/evidence/app-T24-真机验收.txt`：`findMultiColor` 命中标准 JS 对象、基准+偏移点≤8、三算法/失败路径；`docs/evidence/app-T82-真机验收.txt`（场景夹具 + 脚本链路）；`docs/evidence/app-T84-真机验收.txt`：`findMultiColor` 命中章节对“清空日志”按钮命中点 `.click()` 成功（`click=true CLICK 11`）且日志被清空；`docs/evidence/app-T80-单元测试.txt` `MultiColorMatcherTest` 8 项 PASS |
| 4 | `waitImage()` / `waitMultiColor()` 超时返回 null，停止脚本时可中断 | PASS | `docs/evidence/app-T26-真机验收.txt`：`waitColor`/`waitMultiColor`/`waitImage` 超时返回 `null` 并记录 `outcome=timeout`，点击停止后 1.76s 内结束、日志 `outcome=stopped`（timeoutMs=8000）；`docs/evidence/app-T82-真机验收.txt`：`waitImage` 超时 452ms 返回 null、stop 打断 1756.8ms（timeoutMs=8000）；`docs/evidence/app-T83-真机验收.txt`：waitColor/waitMultiColor/waitImage 停止响应 12/30/5ms；`docs/evidence/app-T84-真机验收.txt`：`waitImage`/`waitMultiColor` 命中对象 `.click()` 生效 |
| 5 | 未指定 `region` 时，图色查找有明确限制或报错，不进行无约束全屏扫描 | PASS | `docs/evidence/app-T27-真机验收.txt` + `app-T27-性能报告.md`：region 必填/越界裁剪/空或完全越界拒绝，单次扫描上限默认 1,000,000 像素（全屏 3,539,200 拒绝、1,000,000 允许 / 1,001,000 拒绝），最小区域/多结果上限/非法 limits 可观测；`docs/evidence/app-T24-真机验收.txt`/`app-T26-真机验收.txt`/`app-T83-真机验收.txt`/`app-T84-真机验收.txt`：缺省/非法 region 抛 `INVALID_REGION`；`docs/evidence/app-T80-单元测试.txt`：`ColorMatcherTest`/`MultiColorMatcherTest`/`TemplateMatcherTest` region 裁剪与约束边界 PASS |
| 6 | 普通 App 中通过 `text()` / `id()` 找到控件并点击 | PASS | `docs/evidence/app-T81-真机验收.txt`：系统设置 `com.android.settings` `text`/`viewId` 定位并 click 进入蓝牙/搜索，Honor 计算器 `com.hihonor.calculator` `text`/`viewId` 输入 `12+3=` 得 `15`；`docs/evidence/app-T32-真机验收.txt`：跨应用 `performAction` 点击/输入与坐标回退；`docs/evidence/app-T84-真机验收.txt`：系统设置 `id('...search_view').click()`、`desc('向上导航').waitExist().click()`、选择器/节点 `.setText('蓝牙'/'WLAN')` 真实触发搜索结果并返回根页；`docs/evidence/app-T80-单元测试.txt` `NodeSelectorTest` 12 项 PASS |
| 7 | 脚本异常不导致宿主崩溃，日志可读 | PASS | `docs/evidence/app-T55-真机验收.txt`：`ScriptEvaluationException` 文件/行/列/完整堆栈、异常前日志保留、ERROR 摘要；`docs/evidence/app-T83-真机验收.txt`：JS 运行时错误与 8MiB OOM 均分类为 `ScriptEvaluationException`、日志含异常摘要、应用保持可用且无崩溃；`docs/evidence/app-T84-真机验收.txt`：清理后 `logcat -b crash` 无本应用 FATAL，脚本异常路径均正常收尾 |
| 8 | 悬浮窗可显示运行状态并停止脚本 | PASS | `docs/evidence/app-T70-真机验收.txt`：悬浮窗权限引导/跳转/未授权提示/授权后真实显示；`docs/evidence/app-T71-真机验收.txt`：运行中/已完成/已停止状态同步、拖动、停止/关闭按钮、权限撤销 4s 内安全移除；`docs/evidence/app-T83-真机验收.txt`：运行中 `appops deny` 0.8s 内移除、脚本继续运行并可经详情页停止、结束提示权限撤销且无残留；`docs/evidence/app-T84-真机验收.txt`：全局 `stop()` 与详情页停止复用单链路，stop 后重跑状态重置 |
| 9 | 无网络权限时核心流程可用 | PASS | `docs/evidence/app-T84-manifest-check.txt` + `app-T84-真机验收.txt`：Manifest 仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`，T84 全流程无网络依赖；`docs/evidence/app-T53-真机验收.txt`：脚本无法访问文件/网络/内部桥，`SANDBOX_BLOCKED`；`docs/evidence/app-T83-真机验收.txt`：`fetch`/`XMLHttpRequest`/`WebSocket`/`HttpURLConnection`/`URL`/`Socket`/`require`/`readFile`/`File`/`eval`/`Function`/`java`/`android`/`__sl_*` 均 `SANDBOX_BLOCKED` |
| 10 | 模板与当前设备分辨率不一致时，有提示且不保证匹配 | PASS | 生产实现：`app/src/main/kotlin/com/scriptlite/app/TemplateDetailActivity.kt` 新增“分辨率提示”卡片（`BitmapFactory` bounds 读取模板原始宽高 + 当前设备物理屏幕尺寸（API 30+ `WindowManager.maximumWindowMetrics`，API 29 回退 `Display.getRealMetrics`），常驻显示同分辨率约束与“跨分辨率模板不保证命中，请在本机重新裁剪或导入同分辨率 PNG”，模板大于屏幕时显示“模板尺寸超过当前设备屏幕，无法匹配”）；`docs/evidence/app-T84-manifest-check.txt` 源码断言 PASS；`docs/evidence/app-T84-真机验收.txt` 模板详情真机断言“分辨率提示”、模板尺寸 `1092 × 123` 与当前屏幕尺寸 `1264 × 2800`，截图 `docs/evidence/app-T84-resolution-hint.png`；跨分辨率不保证命中已写入 `docs/ScriptLite使用说明.md` 限制章节 |

## 2. 图色测试用例（TC-IMG-01..12）

来源：`docs/QuickJS API桥_ 图色引擎详细设计_测试用例清单.md`。

| 用例 | 验收点 | 结论 | 证据与说明 |
|---|---|---|---|
| TC-IMG-01 | 纯色图 `findColor` 命中返回正确坐标 | PASS | `docs/evidence/T23-真机验收.txt`（真实缓存帧命中色块左上角 `(140,312)`，region/绝对坐标正确）；`docs/evidence/app-T24-真机验收.txt`/`app-T84-真机验收.txt`（脚本 API `findColor` 命中并 `.click()`）；`docs/evidence/app-T80-单元测试.txt` `ColorMatcherTest` |
| TC-IMG-02 | 阈值内颜色命中 | PASS | `docs/evidence/T23-真机验收.txt`（每通道容差 ±10 边界、欧氏/相似度边界）；`docs/evidence/app-T80-单元测试.txt` `ColorMatcherTest`（`channelToleranceBoundaryIsInclusiveAndFractionalThresholdFloors`/`euclideanBoundaryIsInclusiveAndOverFails`/`similarityPercentBoundaryAndExactMatch`） |
| TC-IMG-03 | 阈值外颜色返回 `null` | PASS | `docs/evidence/T23-真机验收.txt`（色块上方 region 不命中返回 null）；`docs/evidence/app-T80-单元测试.txt` 阈值边界用例；`docs/evidence/app-T24-真机验收.txt` 多点未命中返回 null |
| TC-IMG-04 | region 越界裁剪到边界后查找 | PASS | `docs/evidence/T23-真机验收.txt`（越界 region 裁剪后命中且 `scannedPixels` 正确）；`docs/evidence/T25-真机验收.txt`（越界 region 裁剪 `(-20,507,...)` / `(64,507,1764,...)`）；`docs/evidence/app-T80-单元测试.txt` `PixelBufferTest.clipRegionClipsToBoundsAndRejectsEmptyOrOutside`/`ColorMatcherTest.regionIsClippedAndCoordinatesRemainAbsolute` |
| TC-IMG-05 | region 非法/缺省抛错误 | PASS | 实现错误码 `INVALID_REGION`（旧文档 `E_REGION` 映射，见使用说明第 4 节）；`docs/evidence/app-T24-真机验收.txt`（非法 region `INVALID_REGION`）、`app-T26-真机验收.txt`、`app-T83-真机验收.txt`、`app-T84-真机验收.txt`；`docs/evidence/app-T80-单元测试.txt` region 完全越界/空 region 抛 `IllegalArgumentException` |
| TC-IMG-06 | 多点找色 2 个偏移点命中返回基准坐标 | PASS | `docs/evidence/app-T24-真机验收.txt`（基准+偏移命中标准 JS 对象 `(18,202)` score=1.0，含 5/8 偏移点）；`docs/evidence/app-T82-真机验收.txt` 场景链路；`docs/evidence/app-T84-真机验收.txt` `findMultiColor` 命中并 `.click()`；`docs/evidence/app-T80-单元测试.txt` `MultiColorMatcherTest` 8 项 |
| TC-IMG-07 | 偏移点超 8 抛错误 | PASS | 实现错误码 `INVALID_ARGUMENT`（旧 `E_OFFSETS` 映射）；`docs/evidence/app-T24-真机验收.txt`（偏移点 >8 失败路径）、`app-T26-真机验收.txt`、`app-T83-真机验收.txt`；`docs/evidence/app-T80-单元测试.txt` `MultiColorMatcherTest.eightOffsetsMatchAndNineOffsetsAreRejected` |
| TC-IMG-08 | 偏移点越界不命中、不崩溃 | PASS | `docs/evidence/app-T24-真机验收.txt`（偏移点越界不崩溃/未命中）；`docs/evidence/app-T80-单元测试.txt` `MultiColorMatcherTest.offsetOutsideImageFailsCandidateWhileOffsetOutsideRegionIsAllowed`；`docs/evidence/app-T83-真机验收.txt` 异常路径无崩溃 |
| TC-IMG-09 | 模板与截图同图返回 score≥0.9 | PASS | `docs/evidence/T25-真机验收.txt`（NCC@0.90 命中 score 0.9999、多模板交叉/亮度+20/500×500 等 11/11）；`docs/evidence/app-T82-真机验收.txt`（score 0.9993/1.0000）；`docs/evidence/app-T84-真机验收.txt`（`findImage`/`waitImage` score≈1.0）；`docs/evidence/app-T80-单元测试.txt` `TemplateMatcherTest` 8 项（含 NCC/SAD 边界、stride、平坦模板） |
| TC-IMG-10 | 模板不存在抛错误 | PASS | 实现错误码 `TEMPLATE_NOT_FOUND`（旧 `E_TEMPLATE` 映射）；`docs/evidence/app-M3-真机验收.txt`、`app-T26-真机验收.txt`、`app-T82-真机验收.txt`、`app-T83-真机验收.txt`、`app-T84-真机验收.txt`：缺失模板 `findImage`/`waitImage` 均抛 `TEMPLATE_NOT_FOUND`；`app-T53`/`app-T83` 路径穿越 `../` 抛 `INVALID_ARGUMENT` |
| TC-IMG-11 | 模板大于 region 抛错误（原清单 `E_REGION`） | PASS（实现语义调整，已记录） | 实际产品语义按 T25 约定：模板大于 region 返回 `null` 不命中（不抛异常、不扫描非法区域），见 `docs/evidence/T25-真机验收.txt`（“模板大于 region 返回 null”）；`docs/evidence/T80-单元测试.txt` `TemplateMatcherTest.templateLargerThanRegionReturnsNullAndInvalidRegionThrows`；`docs/evidence/app-T82-真机验收.txt` 无匹配返回 null；使用说明与错误码映射已明确标注此差异，默认契约/坐标/错误语义其余不变 |
| TC-IMG-12 | 查找中停止快速返回/停止 | PASS | 实现语义：停止信号使匹配循环返回 `null`、引擎以 `ScriptStoppedException` 收尾并记 `outcome=stopped`（旧 `E_STOPPED` 映射）；`docs/evidence/app-T54-真机验收.txt`（findImage/findColor/findMultiColor 停止响应 8/4/3ms）、`app-T82-真机验收.txt`（waitImage stop 1756.8ms）、`app-T83-真机验收.txt`（wait* 5–30ms、sleep/loop 4–44ms）；`docs/evidence/app-T80-单元测试.txt` 停止信号用例（`stopSignalInterruptsBeforeAndDuringScan`/`stopSignalReturnsNull`/`stopSignalInterrupts`） |

## 3. 脚本 API / 端到端 / 性能用例（TC-API、TC-E2E、TC-PERF）

来源：`docs/QuickJS API桥_ 图色引擎详细设计_测试用例清单.md`。

### TC-API-01..08

| 用例 | 验收点 | 结论 | 证据与说明 |
|---|---|---|---|
| TC-API-01 | `findColor` 命中后 `click` 点击坐标正确 | PASS | `docs/evidence/app-M3-真机验收.txt`（全局 `click`/`swipe` 真实成功，`click={"ok":true,"type":"CLICK","elapsedMs":3}`）；`docs/evidence/app-T84-真机验收.txt`（`findColor` 命中对象 `.click()` 点击真实“清空日志”按钮，点击后日志清空并继续输出 `after=1`，证明落在命中点）；`docs/evidence/app-T54-真机验收.txt`（click 停止响应 7ms） |
| TC-API-02 | `waitImage` 超时返回 null，日志记录 | PASS | `docs/evidence/app-T26-真机验收.txt`（超时返回 null，日志记录 `outcome=timeout`/`pollCount`/`elapsedMs`/`timeoutMs`/`pollMs`/`lastError`）；`docs/evidence/app-T82-真机验收.txt`（waitImage 超时 452ms、`timeoutMs=450 pollMs=80`）；`docs/evidence/app-T84-真机验收.txt` `waitImage` 命中对象 `.click()` 路径 |
| TC-API-03 | `while(true){}` 后 `stop()` 脚本被中断 | PASS | `docs/evidence/app-T83-真机验收.txt`（纯 JS 循环停止响应 4ms、`stop 请求 1 次`、以 `ScriptStoppedException` 结束）；`docs/evidence/app-T84-真机验收.txt`（脚本内全局 `stop()` 记录 `stop outcome=requested`，stop 后代码不再执行，宿主不崩溃；重跑 stop 状态重置） |
| TC-API-04 | `sleep(10000)` 后停止在约 50ms 分片内退出 | PASS（分片机制已达标，端到端响应受 UI 点击链路影响） | 实现：`WaitEngine.sleepInterruptible` 使用 50ms 分片检查 stop（见技术方案 T42/T54）；`docs/evidence/app-T42-真机验收.txt`（sleep(8000) 点击停止后 1.78s 内结束并记 `outcome=stopped`）、`app-T54-真机验收.txt`（18 个阻塞 API 停止响应 2–58ms，sleep=27ms）、`app-T83-真机验收.txt`（sleep 停止响应 44ms）；端到端点击停止包含 adb/UI 请求延迟，实际均远小于 10000ms |
| TC-API-05 | 访问 `java`/`File` 不可用 | PASS | `docs/evidence/app-T53-真机验收.txt` + `app-T83-真机验收.txt`：引擎封箱后 `java`/`android`/`File`/`eval`/`Function`/`fetch`/内部桥等访问/写入抛 `SANDBOX_BLOCKED`，未绑定 API 报 `ReferenceError`；`docs/evidence/app-T80-单元测试.txt` + `app-T84-manifest-check.txt`（25 项白名单与 `__sl_*` 内部绑定同步断言） |
| TC-API-06 | 模板名 `../x.png` 抛错误 | PASS | 实现错误码 `INVALID_ARGUMENT`（旧 `E_TEMPLATE` 映射）；`docs/evidence/app-T26-真机验收.txt`、`app-T53-真机验收.txt`、`app-T83-真机验收.txt`、`app-T84-真机验收.txt`：`../`/绝对路径/反斜杠/子目录路径均被拒 `INVALID_ARGUMENT`；`docs/evidence/app-T84-manifest-check.txt` 源码断言 `findImageJson` 兼容窗口说明与路径校验保留 |
| TC-API-07 | 脚本语法/运行时错误日志可读，宿主不崩溃 | PASS | `docs/evidence/app-T55-真机验收.txt`（异常堆栈 file/line/column/stack、ERROR 摘要、异常前日志保留）；`docs/evidence/app-T83-真机验收.txt`（JS 运行时错误 + 8MiB OOM 分类为 `ScriptEvaluationException`、应用可用）；`docs/evidence/app-M2-真机验收.txt`（`broken.js` 语法错误分类 `ScriptEvaluationException`）；`docs/evidence/app-T84-真机验收.txt` 无本应用 FATAL |
| TC-API-08 | 节点失效后 `click` 返回失败/错误 | PASS | `docs/evidence/app-T30-真机验收.txt`（脚本结束旧句柄 `NODE_STALE`）；`docs/evidence/app-T32-真机验收.txt`（切换窗口后 `click`/`setText` 抛 `NODE_STALE`）；`docs/evidence/app-T81-真机验收.txt` + `app-T83-真机验收.txt`（真实切窗 `NODE_STALE`）；`docs/evidence/app-T84-真机验收.txt`（旧 ScriptLite 节点切窗后 `isStale=true`/`exists=false`/`waitExist` 超时返回 null/`click`/`refresh` 抛 `NODE_STALE`） |

### TC-E2E-01..08

| 用例 | 验收点 | 结论 | 证据与说明 |
|---|---|---|---|
| TC-E2E-01 | 2D 游戏裁剪模板 → 找图点击成功 | PASS | `docs/evidence/app-T82-真机验收.txt`（真实 Canvas 2D 宝石游戏 + mark.via，T29 裁剪 356×364 模板，`waitImage`/`findImage` 命中并点击得分 0→10→20） |
| TC-E2E-02 | 外部导入同分辨率 PNG → 找图成功 | PASS | `docs/evidence/app-T28-真机验收.txt`（SAF 导入 PNG 字节一致落盘）；`docs/evidence/app-T82-真机验收.txt`（SAF 导入真实游戏截图后由 T29 裁剪并 `waitImage`/`findImage` 命中）；`docs/evidence/app-T84-真机验收.txt`（同分辨率模板 `t84_clear.png` 在真实详情页命中并点击，“模板详情分辨率提示”亦在 T84 验证） |
| TC-E2E-03 | 多点找色命中并点击成功 | PASS | `docs/evidence/app-T24-真机验收.txt`（`findMultiColor` 命中标准对象及 stats）；`docs/evidence/app-T82-真机验收.txt`（2D 游戏场景夹具脚本链路）；`docs/evidence/app-T84-真机验收.txt`（`findMultiColor`/`waitMultiColor` 命中对象 `.click()` 真实点击“清空日志”按钮，六类命中 `.click()` 全通过） |
| TC-E2E-04 | 普通 App `text("登录").click()` 成功 | PASS | `docs/evidence/app-T81-真机验收.txt`（系统设置 `text('蓝牙')`→click 进入蓝牙页、`viewId` 搜索框 setText；Honor 计算器 `text('7')` 与 `viewId` 点击输入 `12+3=15`）；`docs/evidence/app-T32-真机验收.txt`；`docs/evidence/app-T84-真机验收.txt`（T52 选择器链 `text().className()`、`desc().waitExist().click()`、`id().click()`、选择器/节点 `.setText()` 跨应用系统设置真实验证） |
| TC-E2E-05 | 无障碍未开启运行明确提示、不崩溃 | PASS | `docs/evidence/app-T83-真机验收.txt`（未开启时全部核心 API 明确 `NOT_CONNECTED`/`click ok=false`，脚本正常完成）；`docs/evidence/app-T84-真机验收.txt`（新选择器 `.exists()/.waitExist()/.click()/.setText()` 与 `findNodes`/`exists`/`waitExist`/`findColor` 均明确 `NOT_CONNECTED` 且正常收尾）；首页/详情页“需开启无障碍服务”引导见 `T11-T14-真机验收.txt`/`app-T81` |
| TC-E2E-06 | 无网络权限运行全流程成功 | PASS | `docs/evidence/app-T84-manifest-check.txt`（仅 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`）；`docs/evidence/app-T84-真机验收.txt`、`app-T81-*`、`app-T82-*`、`app-T83-*` 全程离线真机执行成功；`app-T53-*`/`app-T83-*` 脚本网络/文件访问 `SANDBOX_BLOCKED` |
| TC-E2E-07 | 悬浮窗停止：状态变已停止、脚本退出 | PASS | `docs/evidence/app-T71-真机验收.txt`（悬浮窗“停止”点击后详情页 `ScriptStoppedException`、`stop 请求 1 次`响应 17ms、悬浮窗“已停止”、日志 `sleep outcome=stopped` 且无结束日志、再关闭不重复计数）；`docs/evidence/app-T83-真机验收.txt`（运行中权限撤销后安全移除、详情页停止成功、无残留悬浮窗） |
| TC-E2E-08 | 模板分辨率不一致时有提示、不保证命中 | PASS | `app/src/main/kotlin/com/scriptlite/app/TemplateDetailActivity.kt`“分辨率提示”卡片（模板原始尺寸 + 当前设备物理屏幕尺寸 + MVP 同分辨率要求 + 跨分辨率不保证命中 + 超屏警告“模板尺寸超过当前设备屏幕，无法匹配”）；`docs/evidence/app-T84-manifest-check.txt` 断言；`docs/evidence/app-T84-真机验收.txt` 真机模板详情断言 + 截图 `docs/evidence/app-T84-resolution-hint.png`；使用说明限制章节说明不做自动缩放/跨分辨率不保证命中 |

### TC-PERF-01..05

| 用例 | 验收点 | 结论 | 证据与说明 |
|---|---|---|---|
| TC-PERF-01 | `findColor` 500×500 区域耗时 <100ms | PASS | `docs/evidence/app-T27-性能报告.md`：真实帧 500×500 findColor P95 0.456ms（T23 实测 500×500 5 次平均 0.85ms <100ms，`docs/evidence/T23-真机验收.txt`）；`docs/evidence/app-T27-真机验收.txt` 全 PASS |
| TC-PERF-02 | `findImage` 100×100 模板/大区域耗时可控、无 ANR | PASS | `docs/evidence/app-T27-性能报告.md`：真实帧 findImage 目标 A P95 0.666ms、目标 B P95 0.463ms、500×500 P95 2.251ms（<100ms）；T25 500×500 NCC 无命中平均 5.96ms（`docs/evidence/T25-真机验收.txt`）；`docs/evidence/app-T82-真机验收.txt`：真实 356×364 模板 findImage 命中 68.9ms 且无 ANR；截图 54ms、PixelBuffer 首 acquire 67ms/copyCount=1、复用平均 479ns（`app-T27-性能报告.md`） |
| TC-PERF-03 | 连续 `findImage` 不触发截图限频错误 | PASS | `docs/evidence/app-T27-性能报告.md` + `app-T27-真机验收.txt`：同帧 PixelBuffer `copyCount=1`、连续 acquire/findImage 复用同实例不重复截图；`docs/evidence/T21-真机验收.txt`（截图缓存 TTL/并发合并/节流/熔断/恢复）；`docs/evidence/app-T82-真机验收.txt` 多轮 `capture`/`waitImage`/`findImage` 无截图限频错误 |
| TC-PERF-04 | 长时间等待脚本可随时停止 | PASS | `docs/evidence/app-T26-真机验收.txt`（timeoutMs=8000 stop 1.76s 内结束）；`docs/evidence/app-T82-真机验收.txt`（waitImage stop 1756.8ms）；`docs/evidence/app-T83-真机验收.txt`（sleep/waitColor/waitMultiColor/waitImage/waitExist/while(true) 停止响应 44/12/30/5/40/4ms，均 <2000ms）；`docs/evidence/app-T54-真机验收.txt`（18 个阻塞 API 2–58ms） |
| TC-PERF-05 | 日志上限 2000 行、内存不持续增长 | PASS | `docs/evidence/app-T55-真机验收.txt`：2300 条日志仅保留最新 2000 条（`big-300..big-2299`）并显示“已省略最旧 300 条”；单条 6000+ 字符截断为 4106 字符带截断提示；500ms 合并增量渲染；`scripts/ScriptLog.kt` 另有 512KiB 总量与单条 4096 上限保护 |

## 4. WBS 剩余 🟡 项逐项收口（T33/T40/T41/T50/T51/T52）

| 任务 | 收口结论 | 收口依据与证据 |
|---|---|---|
| T33 节点查找深度与数量限制 | ✅ 已完成 | `core-a11y` `NodeReadLimits`/`AccessibilityNodeReader` 默认 `maxDepth=32`/`maxNodes=1000`，`AccessibilityNodeSelector.findNodes` `maxResults` 默认 50/上限 500，结果回显 `nodeCount/truncated/matchedCount/resultsTruncated/maxDepthReached/maxDepth/maxNodes/elapsedMs`；JVM `NodeReaderLimitsTest`(5)+`NodeSelectorTest`(12) 覆盖预算、深度边界、停止信号、路径遍历（`docs/evidence/app-T80-单元测试.txt`）；真机 `app-T30-真机验收.txt`（默认限制/限制生效/自定义限制/统计）、`app-T82-真机验收.txt`（真实系统设置页 107 节点/16 层/1.4ms，`maxNodes=5`/`maxDepth=2` 截断 0.5ms 无卡顿）、`app-T84-真机验收.txt` 节点/选择器场景；无未满足子项 |
| T40 全局 `click(x,y)` | ✅ 已完成 | `ScriptHost` 公开全局 `click(x,y)` 走 `AccessibilityGestureExecutor.click`，返回 `{ok:true,type:"CLICK",elapsedMs}`，未连接/非法参数可观测；真机 `app-M3-真机验收.txt` 全局 click 成功（3ms）、`app-T32-真机验收.txt` 节点点击回退坐标 click、`app-T54-真机验收.txt` click 停止响应 7ms、`app-T83-真机验收.txt` 未连接 `ok=false`/非法参数 `INVALID_ARGUMENT`、`app-T84-真机验收.txt` 六类图色命中 `.click()` 复用全局 click 真实点击清空日志按钮 |
| T41 全局 `swipe(x1,y1,x2,y2,duration)` | ✅ 已完成 | `ScriptHost` 公开 `swipe(x1,y1,x2,y2,durationMs?)` 与 `longPress(x,y,durationMs?)`，默认 300ms/600ms、参数校验与手势错误对象可观测；真机 `app-M3-真机验收.txt` `swipe` 真实成功（`{"ok":true,"type":"SWIPE","elapsedMs":201}`）、`app-T54-真机验收.txt` 阻塞停止响应 swipe=46ms/longPress=52ms、`app-T83-真机验收.txt` 非法参数/未连接路径、JVM 手势封装测试在阶段 A/B（`docs/evidence/app-stageB-真机验收.txt`）；使用说明 5.4 已列出参数与语义 |
| T50 QuickJS JNI 集成 | ✅ 已完成 | 选型 `quickjs-kt 1.1.4`（`gradle/libs.versions.toml` 统一管理，封装在 `core-script`）；`SPIKE-quickjs-result.md` 7/7 PASS（evaluate/中断/超时/绑定/ABI/8MiB 内存上限）；`docs/evidence/app-stageB-真机验收.txt` 真机 `core-script` 18 项全部通过；`docs/evidence/app-T83-真机验收.txt` JS 运行时错误/8MiB OOM 分类与日志；`docs/evidence/app-T84-真机验收.txt` 25 项 API 脚本绑定/沙箱封箱/选择器/节点/图色/stop 全链路通过；无未满足子项 |
| T51 脚本生命周期：启动/停止/异常捕获 | ✅ 已完成 | `QuickJsScriptEngine` 启动/求值/stop/timeout/异常分类/每次求值重置，`ScriptHost.begin()/end()` 清理帧/模板/句柄/stop 信号，`ScriptDetailActivity` 统一执行/停止/状态/错误摘要/重跑；真机 `app-T54`（重复 stop 幂等/结束后 stop 忽略/stop 后重跑）、`app-T55`（异常堆栈/日志/清空）、`app-T83`（无障碍运行中断开/悬浮窗权限撤销/JS 错误/8MiB OOM/stop 打断/重跑无残留）、`app-T84`（脚本内 `stop()` 立即以 `ScriptStoppedException` 收尾、stop 后代码不执行、宿主不崩溃、重跑重置）；无未满足子项 |
| T52 API 桥：选择器/图色/操作/日志/stop | ✅ 已完成 | 公开 API 25 项（新增全局 `text`/`id`/`desc`/`className`/`stop`，内部 `__sl_stop` 同步白名单）；选择器链 `.text/.id/.desc/.className` + `.exists()/.waitExist()/.click()/.setText()`；节点 `.exists()/.waitExist()/.click()/.setText()`；六类图色/等待命中对象 `.click()`；`findImageJson` 明确为 0.4.x 兼容别名（返回 JSON 字符串，下一主版本移除，`docs/T52-findImage-JS对象返回-接口设计.md` + `ScriptHost.kt` 注释）；`docs/evidence/app-T84-manifest-check.txt` 静态断言 + `app-T84-真机验收.txt` 真机选择器/节点/未命中/跨应用系统设置/命中 .click()/stop() 全部通过 |

## 5. 里程碑完成标准核对（M1-M4）

完成标志来源：`docs/开发任务清单 WBS.md` 文末里程碑表与 `docs/下一里程碑任务清单.md` §2。

| 里程碑 | WBS 完成标志 | 结论 | 依据 |
|---|---|---|---|
| M1 基础可用 | 能开启无障碍服务、截图并完成基础找色（T02/T03/T10/T11/T12/T13/T14/T20/T21/T22/T23/T25/T27） | ✅ 已达标 | 全部任务完成并真机验收 `RESULT: ALL PASS`：T02/T03（`docs/evidence/T02-T03-真机验收.txt`）、T10（`T10-真机验收.txt`）、T11-T14（`T11-T14-真机验收.txt` / `T12-T13-真机验收.txt` / `app-stageB-真机验收.txt`）、T20（`T20-真机验收.txt`）、T21（`T21-真机验收.txt`）、T22（`T22-真机验收.txt`）、T23（`T23-真机验收.txt`）、T25（`T25-真机验收.txt` + `app-T25-真机验收.txt`）、T27（`app-T27-真机验收.txt` + `app-T27-性能报告.md`）；T00 §8 第 1/2/5/6 等基础链路在 T84 回归亦 PASS |
| M2 图色闭环 | 模板匹配 + 多点找色 + 等待 + 裁剪，2D 游戏脚本可跑（T24/T25/T26/T27/T28/T29） | ✅ 已达标 | T24（`app-T24-真机验收.txt`）、T25（`T25-真机验收.txt` + `app-T25-真机验收.txt`）、T26（`app-T26-真机验收.txt`）、T27（`app-T27-真机验收.txt`）、T28（`app-T28-真机验收.txt`）、T29（`app-T29-真机验收.txt`）；真实 2D 游戏闭环 `app-T82-真机验收.txt` 得分 0→10→20；TC-IMG/E2E/PERF 相关项见本清单第 2/3 节全部 PASS |
| M3 脚本闭环 | 可编辑、运行、停止脚本（QuickJS + API 桥 + 编辑器 + 悬浮窗；T30/T31/T32/T33/T40/T41/T42/T50/T51/T52/T53/T54/T55/T60-T65/T70/T71） | ✅ 已达标（T84 收口后满足） | 节点 T30/T31/T32/T33（`app-T30..T32` + T84 + T82/80）、全局操作 T40/T41（`app-M3`/`app-T54`/`app-T84`）、T42（`app-T42-真机验收.txt`）、运行时 T50/T51/T52/T53/T54/T55（`SPIKE-quickjs-result.md`、`app-stageB`、`app-T53..T55`、`app-T83`、`app-T84`）、编辑器与脚本/模板管理 T60-T65（`app-T60`/`app-T61`）、悬浮窗 T70/T71（`app-T70`/`app-T71`）；T84 真机验证 25 项 API 桥、选择器链、节点/命中 `.click()`、全局 `stop()` 与重跑，`RESULT: ALL PASS` |
| M4 验收 | 验收标准全部通过（T80/T81/T82/T83/T84） | ✅ 已达标（T84 收口后满足） | T80（`docs/evidence/app-T80-单元测试.txt`，当前全量 `./gradlew test` 57/57 PASS）、T81（`app-T81-真机验收.txt`）、T82（`app-T82-真机验收.txt`）、T83（`app-T83-真机验收.txt`）、T84（`app-T84-真机验收.txt` + `app-T84-manifest-check.txt` + 本清单）；T00 §8 10/10 PASS（第 10 条分辨率提示本轮补齐并真机断言），TC-IMG-01..12、TC-API-01..08、TC-E2E-01..08、TC-PERF-01..05 全 PASS（含两处已记录的实现语义调整：TC-IMG-11 模板大于 region 返回 null、TC-API-04 50ms 分片 + 端到端点击延迟）；WBS 45/45 ✅ |

## 6. 限制、边界与证据缺口说明

- **API<30 截图降级**：工程 `minSdk=29`，截图能力以 Android 11 / API 30 为统一边界；当前在线真机为 API 37，无 Android 10 在线设备，采用 `ScreenshotCapabilityTest`（2 项 JVM 边界单测：API 29 不支持/文案“需 Android 11+，当前系统 API 29”、API 30 边界）+ 源码核对 + 历史 API 29 设备截图证据组合验证：`docs/evidence/app-T70-screenshot-api29-productcheck.png`、`app-T70-screenshot-api29-script.png`、`app-T70-screenshot-api29-stageb.png`、`app-T70-screenshot-api29-t27.png`（4/4）。API<30 时首页/详情页/关于页/自检入口/阶段 B/T27 均提示“需 Android 11+（当前系统 API N）”并拦截截图相关链路，不崩溃。
- **跨分辨率模板**：MVP 不做自动缩放/多分辨率模板集；同分辨率约束与提示见 T00 §8 第 10 条/TC-E2E-08 及 `docs/ScriptLite使用说明.md`；模板大于屏幕时详情页警告“模板尺寸超过当前设备屏幕，无法匹配”。跨分辨率是否命中不保证，未将该场景标为必过匹配。
- **`findImageJson` 兼容窗口**：0.4.x 保留返回 JSON 字符串的兼容别名，下一主版本移除；新脚本统一使用 `findImage` 标准 JS 对象；证据 `app-T84-manifest-check.txt` 源码断言 + 使用说明。
- **旧设计错误码映射**：`E_REGION`/`E_COLOR`/`E_OFFSETS`/`E_TEMPLATE`/`E_NODE_STALE`/`E_GESTURE`/`E_STOPPED` 已在正式实现映射为稳定错误码，详见 `docs/ScriptLite使用说明.md` 第 4 节；未引入应用内自检页、OpenCV、`INTERNET` 权限或新运行时依赖。
- **遗留历史失败记录**：`docs/evidence/app-T84-真机验收.txt.failed-*` 与更早失败记录仅为迭代留档，最终验收以无 `.failed` 后缀的 `docs/evidence/app-T84-真机验收.txt` 与当前 APK hash 为准。
