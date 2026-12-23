# T25 findImage() 模板匹配产品接入验收 demo

`spikes:t25-demo` 仅用于 T25 真机验收，不依赖产品 `app`，不申请任何 `uses-permission`（无 `INTERNET`），
依赖 `core-image`（`ImageMatcher` / `TemplateMatcher` / `PixelBuffer` / `PixelBufferCache` / `ColorMatcher`）与
`core-a11y`（验证 T21 缓存帧 → `PixelBufferCache` → `findImage` 不重复全量拷贝的真实链路）。

## 实现范围

- `core-image/.../ImageMatcher.kt`（新增 T25 产品接入门面）：
  - `ImageSearchStats`（风格对齐 T23 `ColorSearchStats`）：
    - `elapsedNanos` / `elapsedMs`：本次调用总耗时（含参数校验、region 裁剪、区域灰度转换与匹配）；
    - `searchedRegion`：裁剪到图像边界后的实际搜索区域（参数校验失败为 `null`）；
    - `searchedPixels`：实际搜索区域像素数（= 裁剪后 region 面积，参数校验失败为 0）；
    - `templateWidth` / `templateHeight`：模板尺寸（未 prepare 时为 0）；
    - `hitCount`（首命中模式 0/1）、`bestScore`（命中返回的 score，未命中 `null`）；
    - `algorithm` / `threshold`：本次使用的算法与阈值；
    - `coarseCandidates` / `pruned` / `refinedPositions`：底层金字塔匹配候选/剪枝/细化计数（供 T27 调优）；
    - `parameterError`：参数校验或失败原因（与抛出的异常消息一致；正常未命中为 `null`）。
  - `ImageMatcher`：
    - `DEFAULT_ALGORITHM = TemplateAlgorithm.NCC`、`DEFAULT_THRESHOLD = 0.90f`（保持 Spike 2 标定）；
    - `prepare(PixelBuffer)` / `prepare(Bitmap)`：预处理模板（委托 `TemplateMatcher.prepare`，拷贝为灰度金字塔，
      不持有源 Bitmap / PixelBuffer，同一模板反复查找只需 prepare 一次）；
    - `findImage(prepared: PreparedTemplate?, source: PixelBuffer, region: Rect, config = TemplateMatchConfig(), stats: ImageSearchStats? = null): ImageMatch?`：
      产品主入口；`prepared == null`（模板未 prepare）抛 `IllegalArgumentException`；
    - `findImage(source: PixelBuffer, template: Bitmap, region: Rect, config = TemplateMatchConfig(), stats: ImageSearchStats? = null): ImageMatch?`：
      便捷重载，每次重新 prepare（用于一次性调用，计时不含模板预处理）；
    - 返回统一 `ImageMatch(x, y, score, width, height)`：`x/y` 为模板左上角在**源 PixelBuffer** 中的绝对坐标
      （已含 region 偏移，与 T23 `ColorMatcher.findColor` 的 `MatchPoint` 坐标语义一致），`score ∈ [0,1]`（1 为完全相同），
      `width/height` 为模板尺寸；命中条件 `score >= threshold`，返回满足条件的最佳匹配；
    - 失败路径：
      | 场景 | 行为 |
      |---|---|
      | 未命中（含模板大于搜索区域、NCC 平坦模板方差为 0） | 返回 `null`；`hitCount=0`、`bestScore=null`、`parameterError=null` |
      | region 超出图像边界 | 按 `PixelBuffer.clipRegion` 自动裁剪后搜索；`searchedRegion` 记录裁剪后区域 |
      | region 为空 / 完全越界 | 抛 `IllegalArgumentException`；`stats.parameterError` 记录原因，`searchedRegion=null`、`searchedPixels=0` |
      | 模板未 prepare（传 `null`） | 抛 `IllegalArgumentException`（消息含“未 prepare”）；`stats.parameterError` 记录原因 |
      | 源 `PixelBuffer` 已释放 | 抛 `IllegalStateException`（消息含“已释放”）；`stats.parameterError` 记录原因 |
      | 非法 threshold（`<0`/`>1`/NaN/Infinity） | 抛 `IllegalArgumentException`（消息含 threshold）；`stats.parameterError` 记录原因 |
      | 模板 `PixelBuffer` 已释放后 prepare | 抛 `IllegalStateException` |
      | 已回收 Bitmap 的便捷重载 | 抛 `IllegalStateException`（来自 Bitmap 读取），`stats.parameterError` 记录原因 |
    - 约束：不新增依赖、不引入 OpenCV；复用 T22 `PixelBuffer` / `PixelBufferCache`（同 generation 只全量拷贝一次）；
      只把 region 区域转灰度（`PixelBuffer.toGrayImage(clipped)`），不复制整图 RGB；`TemplateMatchConfig` 可配置
      算法（NCC/SAD）与阈值，为 T27 性能/阈值调优预留开关；region 必填。

## 验收动作（intent extra `t25_action`）

`refresh` / `run_self_tests` / `frame_flow` / `clear_actions` / `scroll_top` / `scroll_bottom`。

- 启动即执行 `run_self_tests`（不依赖无障碍，9 项）：
  1. `default_hit_and_absolute_coords`：默认 NCC@0.90 命中、源图绝对坐标、`ImageMatch`（x/y/score/width/height）与
     `ImageSearchStats` 全字段、region 偏移、prepare 后释放模板 buffer 仍可匹配、Bitmap 便捷重载；
  2. `not_found_and_template_larger`：区域外不命中返回 `null`、模板大于 region 返回 `null`、纯色平坦模板返回 `null`；
  3. `threshold_config_and_sad`：亮度整体 +20 下 NCC 仍命中（对亮度平移不变）；可配置 SAD 阈值 0.95 不命中 / 0.90 命中
     （score≈1-20/255）；NCC 严格阈值 0.999 命中；
  4. `multi_templates`：同一源图/同一 buffer 模板 A(18x14)@(18,16)、B(16x12)@(92,58) 分别命中，交换顺序一致，
     交叉 region 不命中，不存在模板 C 整图不命中；
  5. `region_clip_and_errors`：左上/右下越界裁剪、恰好模板大小 region、模板大于 region 返回 null、奇数坐标目标在
     未对齐 region 下仍命中、空/完全越界 region 抛 `IllegalArgumentException` 且 stats 记录原因；
  6. `stride_padding_and_coords_with_color`：stride=112 width=96，行尾 padding 填满模板图案不被读取；可见区嵌入模板
     命中 (34,22)；与 T23 `ColorMatcher.findColor`（唯一色 #7A1FA2）返回同一源图绝对坐标；
  7. `pixel_buffer_cache_reuse`：`PixelBufferCache.acquire` 一次全量拷贝，同 generation 重复 acquire+findImage 4 次
     复用（copyCount=1/reuse=4），invalidate 后释放且 findImage 抛 `IllegalStateException`；
  8. `validation_errors_observable`：模板未 prepare、5 组非法 threshold、已释放源 buffer、已释放模板 buffer 的 prepare、
     已回收 Bitmap 便捷重载，异常类型/消息与 `stats.parameterError` 一致；
  9. `performance_500x500`：500x500 默认 NCC@0.90 无命中全扫描（100x100 模板）5 次平均/最佳耗时、命中场景 3 次平均/最佳，
     均 < 100ms，`searchedPixels=250000`。
- `frame_flow`（需要 `ScriptLite T25 Normal` 服务，走真实 `takeScreenshot`）：
  invalidate 缓存与 pixelCache → 获取 frame（gen）→ `PixelBufferCache.acquire` 一次全量拷贝 → 模板 A/B/C 各 prepare 一次
  → 目标 A/B（1:1 ImageView 图案，左上角唯一色）可见且不重叠 → 默认 NCC@0.90 分别在 regionA/regionB 命中 A/B 左上角
  （源图绝对坐标、score≥0.90、stats 全字段）→ 多模板交叉未命中（B 在 A 区域、A 在 B 区域、模板 C 在 A 区域均 null）→
  越界 region 裁剪（左/上越界与右侧越界）命中且 searchedRegion/searchedPixels 正确 → 与 T23 `findColor` 唯一色坐标一致 →
  同 generation 再次 acquire+findImage 5 次不新增拷贝 → 真实帧右下角 500x500 无命中全扫描 5 次平均 < 100ms →
  收尾 invalidate，旧帧 Bitmap 回收、PixelBuffer 释放且 findImage 抛 `IllegalStateException`、无泄漏。

## 真机验收步骤

在仓库根目录执行：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew assembleDebug
adb install -r spikes/t25-demo/build/outputs/apk/debug/t25-demo-debug.apk
python3 spikes/t25-demo/verify_t25.py 2>&1 | tee docs/evidence/T25-真机验收.txt
```

脚本末尾输出 `RESULT: ALL PASS`，并生成 `docs/evidence/T25-states/*.json` 与 `docs/evidence/T25-*.png`；
脚本结束自动关闭 `ScriptLite T25 Normal` 测试服务。Manifest/权限核对：

```bash
bash spikes/t25-demo/check_manifest.sh   # 输出 docs/evidence/T25-manifest-check.txt
```

设备注意（HONOR PPG-AN00 / Android 17 API 37）：
- 设备锁屏时脚本无法操作无障碍设置页，需先解锁屏幕；
- HONOR 上不能用 `adb shell settings put secure enabled_accessibility_services` 开启服务，脚本经系统无障碍设置页开关；
- 设备 `adb logcat` 被 HKS 密文缓冲占用，验收 JSON 的 `recentLogs` 来自 `AccessibilityLog.recentEntries()`。

## 验收结果

**2026-12-22，HONOR PPG-AN00 / Android 17 (API 37) / arm64-v8a：`RESULT: ALL PASS`。**

- 构建：`JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew assembleDebug` → `BUILD SUCCESSFUL`（全模块）；`t25-demo-debug.apk` 3,222,727 字节。
- Manifest/权限：`docs/evidence/T25-manifest-check.txt` —— 产品 `app` 仍仅 1 条 `SYSTEM_ALERT_WINDOW`、无 `INTERNET`；`spikes:t25-demo` 0 条 `uses-permission`、无 `INTERNET`，`T25Service` `exported=false`、受 `BIND_ACCESSIBILITY_SERVICE` 保护、使用正式 `accessibility_service_config.xml`。
- 图像自检（未启用无障碍）：**9/9 PASS**（详见 `docs/evidence/T25-真机验收.txt` 与 `docs/evidence/T25-states/01-self-tests.json`）：
  - 默认 NCC+0.90 命中 (34,22) score=1.0000，源图绝对坐标/模板尺寸/stats 全字段正确；region 偏移、prepare 后释放模板 buffer、Bitmap 便捷重载均通过；
  - 未命中/模板大于 region/纯色平坦模板返回 `null`；亮度 +20 下 NCC 仍命中，SAD 0.95 不命中 / 0.90 命中 score=0.9216；多模板 A/B 命中与交叉未命中；
  - region 越界裁剪、恰好模板大小、奇数坐标 (35,23) 在未对齐 region 下仍命中；空/完全越界 region 抛 `IllegalArgumentException` 且 stats 记录；
  - stride=112 padding 不读取；`findColor` 与 `findImage` 返回同一源图绝对坐标；`PixelBufferCache` copy=1 / reuse=4 / release=1；
  - 未 prepare、5 组非法 threshold、已释放 buffer、recycled Bitmap 失败路径与 `parameterError` 可观测；
  - 性能：500x500 默认 NCC+0.90（100x100 模板）无命中 5 次平均 14.02ms（最佳 13.43ms），命中 3 次平均 16.36ms（最佳 16.25ms），均 < 100ms。
- 真实缓存帧流程（`ScriptLite T25 Normal` 服务）：**11/11 PASS**（`docs/evidence/T25-states/03-frame-flow.json`）：
  - 真实截图 1264x2800（gen=1，主线程回调 58ms）；`PixelBufferCache.acquire` 一次全量拷贝 104ms（copyCount=1）；模板 prepare 57.54ms；
  - 目标 A 在 region=(60,503,228,641) 命中 (84,527) score=0.9999 elapsed=1.711ms；目标 B 在 region=(340,512,484,632) 命中 (364,536) score=0.9999 elapsed=1.123ms；多模板交叉未命中；
  - 越界 region 裁剪（`(-20,507,244,657)→(0,507,244,657)`、`(64,507,1764,677)→(64,507,1264,677)`）命中且按 stride=1264 读取；
  - 与 T23 `findColor` 坐标一致：A=(84,527)、B=(364,536)（B 帧像素 `0x20A27A` 相对设计色 `#1FA27A` 有 ≤1 通道取整偏差，`findColor` 用容差 2；纹理生成已避开唯一色 ±4 邻域）；
  - 同 generation 再次 acquire+findImage 5 次 copyCount 仍 1 / reuse=5 / 平均复用 958.4ns / findImage 平均 1.697ms；
  - 真实帧 500x500 无命中 5 次平均 5.96ms（最佳 5.75ms）< 100ms；
  - 收尾 invalidate 后旧帧 Bitmap 回收（recycledCount 0→1）、PixelBuffer 释放且 findImage 抛 `IllegalStateException`，pixelCache copy=1 / reuse=5 / release=1 无泄漏。
- 设备清理：脚本结束已关闭 `ScriptLite T25 Normal` 测试服务，`enabled_accessibility_services` 为空、`accessibility_enabled=0`，无残留。
- 证据：`docs/evidence/T25-真机验收.txt`、`docs/evidence/T25-manifest-check.txt`、`docs/evidence/T25-states/01-self-tests.json`…`04-disconnected.json`、`docs/evidence/T25-*.png`（5 张）。

### 实现备注（T25 验收过程中确认的边界）

- 自检模板采用确定性低频平滑纹理（类 UI 色块双线性插值，cell≈min(w,h)/8）而非纯高频随机噪声：Spike 2 基准与真实截图均为自然低频图像；纯高频噪声在金字塔最粗层（scale=8）遇到 region 裁剪相位偏移时 NCC 粗层分数会显著下降，属于测试素材失真而非产品回归。自检仍包含奇数坐标 (35,23) 的未对齐 region 用例；真实帧越界裁剪用例同样覆盖非对齐 region 并命中。
- 真实 `takeScreenshot` 帧与设计色可能存在 ±1 通道取整偏差（如 `#1FA27A` → `0x20A27A`），自检图案生成避开唯一色 ±4 邻域，真实帧坐标一致性检查使用 `ColorMatcher` 容差 2，并断言 `findImage` 与 `findColor` 返回的源图绝对坐标完全一致。
