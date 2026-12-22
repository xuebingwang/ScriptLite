# T23 findColor() 区域+阈值验收 demo

`spikes:t23-demo` 仅用于 T23 真机验收，不依赖产品 `app`，不申请任何 `uses-permission`（无 `INTERNET`），
依赖 `core-image`（`ColorMatcher` / `PixelBuffer` / `PixelBufferCache`）与 `core-a11y`（验证 T21 缓存帧 →
`PixelBufferCache` → `findColor` 不重复全量拷贝的真实链路）。

## 实现范围

- `core-image/.../ColorMatcher.kt`：
  - `ColorMatchAlgorithm`：三种阈值语义
    - `CHANNEL_TOLERANCE`（默认）：每通道容差 `|ΔR|<=t && |ΔG|<=t && |ΔB|<=t`，`t ∈ [0,255]`，边界包含；
    - `EUCLIDEAN_DISTANCE`：RGB 欧氏距离 `sqrt(ΔR²+ΔG²+ΔB²) <= t`，`t ∈ [0, 255*sqrt(3)]`；
    - `SIMILARITY_PERCENT`：相似度百分比 `(1 - distance/(255*sqrt(3))) * 100 >= t`，`t ∈ [0,100]`，100 仅精确匹配；
  - `ColorMatchConfig(algorithm, threshold: Double)`：切换算法时显式传入对应量纲的阈值（默认 10.0 仅对应每通道容差）；
  - `MatchPoint(x, y, score)`：`x/y` 为**源 PixelBuffer 绝对坐标**（非 region 相对偏移）；`score ∈ [0,1]`，
    1 为完全相同；每通道算法为 `1 - max(|Δ|)/255`，欧氏/相似度为 `1 - distance/(255*sqrt(3))`；
  - `ColorMatcher.findColor(buffer, color, region, threshold=10, stats?)` 与 `findColor(buffer, color, region, config, stats?)`：
    行优先（从上到下、每行从左到右）返回首个命中，未找到返回 `null`；
  - `ColorMatcher.findAllColors(...)`（支持 `maxResults`，默认 1000，`0` 表示不限制；未找到返回空列表）：
    多结果扩展预留；`matches` / `similarityScore` 供 T24 偏移点校验与 T27 日志复用；
  - 区域：`region` 必填，按 `PixelBuffer.clipRegion` 自动裁剪到图像边界；空或完全越界抛 `IllegalArgumentException`；
  - 颜色：仅比较 RGB，目标色与源像素的 alpha 均忽略；直接读 `PixelBuffer` 内部 `IntArray` 按 `y*stride+x` 扫描，
    不复制整图、不逐像素调用 `argbAt`，正确跳过行尾 padding；
  - 可观测：`ColorSearchStats`（`elapsedNanos/elapsedMs`、`scannedPixels`、`hitCount`、`searchedRegion`、
    `parameterError`），参数校验失败时异常消息与 `parameterError` 一致；
  - 参数校验：非法 region、threshold 越界/NaN/Infinity、负数 maxResults 抛 `IllegalArgumentException`；
    已释放 `PixelBuffer` 抛 `IllegalStateException`；
  - 未引入新依赖、未引入 OpenCV；复用 T22 `PixelBuffer`/`PixelBufferCache`。

## 验收动作（intent extra `t23_action`）

`refresh` / `run_self_tests` / `frame_flow` / `clear_actions` / `scroll_top` / `scroll_bottom`。

- 启动即执行 `run_self_tests`（不依赖无障碍）：
  1. `exact_hit_and_absolute_coords`：精确命中、源图绝对坐标、首命中提前结束、stats 字段；
  2. `not_found_and_region_errors`：找不到返回 null、区域外不命中、空/完全越界 region 异常与 `parameterError`；
  3. `channel_tolerance_boundary`：±10 命中（`<=` 边界）、±11 不命中、threshold=9 不命中、threshold=0 精确；
  4. `euclidean_algorithm`：dist=10 命中、sqrt(101) 在 10.0 不命中 / 在 sqrt(101) 命中 / 在 10.049 不命中、最大距离边界；
  5. `similarity_percent_algorithm`：相似度百分比边界、100% 仅精确、0% 命中最大距离；
  6. `alpha_and_brightness`：半透明/全透明像素与带 alpha 目标色忽略 alpha；亮度 ±10 命中、±11 不命中、threshold=11 命中；
  7. `stride_padding_and_region_clip`：stride=7 width=4 行尾 padding 填目标色不被扫描；负坐标/右下越界 region 裁剪与绝对坐标；
  8. `multi_results_order_limit`：行优先顺序、maxResults 提前结束、默认上限、无命中空列表、非法 maxResults；
  9. `pixel_buffer_cache_reuse`：同 generation 重复 acquire+findColor 复用同一 PixelBuffer（copyCount=1/reuse=4），
     invalidate 后释放且访问抛 `IllegalStateException`；
  10. `validation_errors_observable`：8 组非法 threshold + Int threshold=256 + matches 校验 + 已释放 buffer，
      异常类型、消息与 `stats.parameterError` 一致；
  11. `performance_500x500`：500x500 无命中全扫描三种算法，均 < 100ms。
- `frame_flow`（需要 `ScriptLite T23 Normal` 服务，走真实 `takeScreenshot`）：
  invalidate 缓存与 pixelCache → 获取 frame（gen=1）→ `PixelBufferCache.acquire` 一次全量拷贝 → 色块中心像素与目标色
  一致 → 色块周边 region `findColor` 首命中色块左上角（绝对坐标，scanned 精确等于首命中位置）→ 色块上方 region 不命中 →
  色块内 `findAllColors(maxResults=0)` 返回 240x140 全部像素、`maxResults=10` 返回首行前 10 个 →
  越界 region 裁剪后命中且 scanned 正确 → 同 generation 再次 acquire+findColor 5 次不新增拷贝 →
  真实帧 500x500 无命中全扫描 5 次平均 < 100ms → 收尾 invalidate，旧帧 Bitmap 回收、PixelBuffer 释放、无泄漏。

## 真机验收步骤

在仓库根目录执行：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew assembleDebug
adb install -r spikes/t23-demo/build/outputs/apk/debug/t23-demo-debug.apk
python3 spikes/t23-demo/verify_t23.py 2>&1 | tee docs/evidence/T23-真机验收.txt
```

脚本末尾输出 `RESULT: ALL PASS`，并生成 `docs/evidence/T23-states/*.json` 与 `docs/evidence/T23-*.png`；
脚本结束自动关闭 `ScriptLite T23 Normal` 测试服务。Manifest/权限核对：

```bash
bash spikes/t23-demo/check_manifest.sh   # 输出 docs/evidence/T23-manifest-check.txt
```

设备注意（HONOR PPG-AN00 / Android 17 API 37）：
- 设备锁屏时脚本无法操作无障碍设置页，需先解锁屏幕；
- HONOR 上不能用 `adb shell settings put secure enabled_accessibility_services` 开启服务，脚本经系统无障碍设置页开关；
- 设备 `adb logcat` 被 HKS 密文缓冲占用，验收 JSON 的 `recentLogs` 来自 `AccessibilityLog.recentEntries()`。

## 验收结果（2026-12-22，HONOR PPG-AN00 / Android 17 API 37）

`python3 spikes/t23-demo/verify_t23.py` 输出 `RESULT: ALL PASS`：图像自检 11/11、真实缓存帧流程 12/12，
证据：`docs/evidence/T23-真机验收.txt`、`docs/evidence/T23-states/01-self-tests.json` … `04-disconnected.json`、
`docs/evidence/T23-*.png`（5 张）、`docs/evidence/T23-manifest-check.txt`。

| 验收点 | 结果 |
|---|---|
| 图像自检（未启用无障碍） | 11/11 PASS：精确命中/绝对坐标/首命中提前结束、找不到 null 与区域外不命中/空与越界 region 异常、每通道容差 ±10 边界、欧氏距离边界、相似度百分比边界、alpha 忽略与亮度 ±10/±11、stride=7 padding 不扫描与 region 裁剪、多结果行优先与 maxResults、PixelBufferCache 复用/释放、参数校验失败原因可观测、500x500 全扫描性能 |
| 500x500 全扫描性能 | 250,000 像素无命中：每通道容差 5 次平均 29.29ms（最佳 29.20ms）；欧氏距离 3 次平均 18.34ms；相似度 3 次平均 0.91ms；均 < 100ms，`scannedPixels=250000` |
| 开启服务 | `CONNECTED`、T21 缓存空，等待真实截图帧找色流程 |
| 真实帧与拷贝 | 1264x2800（gen=1，主线程回调 57ms）；色块屏幕坐标 (140,312)-(380,452) 240x140；`PixelBufferCache.acquire` 一次全量拷贝 109ms（copyCount=1）；色块中心 (260,382) argb=`0xFF7A1FA2` 与目标色一致 |
| 真实帧找色 | region (60,232,460,532) 首命中色块左上角 (140,312) score=1.0，`scannedPixels=32081`（=首命中位置，提前结束），elapsed=0.143ms；色块上方 region (0,0,1264,292) 不命中返回 null（scanned=369088）；色块内 `findAllColors(maxResults=0)` 返回全部 33,600 像素（13.718ms，行优先首 (140,312)、末 (379,451)）；`maxResults=10` 返回首行前 10 个（scanned=10） |
| 区域裁剪与复用 | 越界 region (130,302,1764,3300) 裁剪为 (130,302,1264,2800) 后命中 (140,312)，scanned=11351（stride=1264 行优先，不读 padding/越界）；同 generation 再次 acquire+findColor 5 次均复用同一 PixelBuffer（copyCount 仍为 1，reuseCount=5，平均复用 874.8ns） |
| 真实帧性能 | 右下角 region (764,2300,1264,2800) 500x500 无命中全扫描 5 次平均 0.85ms（最佳 0.84ms）< 100ms，scanned=250000 |
| 释放与无泄漏 | 收尾 invalidate 后旧帧 Bitmap 已回收（recycledCount 0→1）、T21 缓存清空；PixelBuffer 释放（releaseCount=1）访问抛 `IllegalStateException`；pixelCache copy=1/reuse=5/release=1、hasBuffer=false |
| 清理 | 关闭 `ScriptLite T23 Normal` 服务，设备 `enabled_accessibility_services` 为空、`accessibility_enabled=0`、Bound/Enabled services 为空 |
