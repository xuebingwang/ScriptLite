# T22 图像转换与像素访问层验收 demo

`spikes:t22-demo` 仅用于 T22 真机验收，不依赖产品 `app`，不申请任何 `uses-permission`（无 `INTERNET`），
依赖 `core-image` 与 `core-a11y`（用于验证 T21 缓存帧 → PixelBuffer 的真实交接）。

## 实现范围

- `core-image/.../PixelBuffer.kt`：
  - `Rgba(r, g, b, a = 255)`：通道 0..255 校验、`toArgb()`（`0xAARRGGBB`）、`fromArgb()`；
  - `PixelBuffer`：只读 ARGB_8888 像素缓冲区；
    - 布局：每像素 32 位 Android 颜色整数 `0xAARRGGBB`（4 通道 × 8 位 = 4 字节）；
      行步长 `stride` 以**像素**为单位（`stride >= width`，允许行尾 padding，下标 `y * stride + x`）；
      `GrayImage` 为单通道 8-bit、紧凑布局（步长 = width）；
    - 访问：`argbAt / rgbAt / alphaAt / redAt / greenAt / blueAt / rgbaAt`（单像素越界抛
      `IndexOutOfBoundsException`）；`getPixels(...)`（与 Android `Bitmap.getPixels` 一致的严格边界、
      `destOffset`/`destStride` 支持，越界/容量不足抛 `IllegalArgumentException`）；`clipRegion(region)`
      自动裁剪到图像边界，空或完全越界抛 `IllegalArgumentException`；
    - 转换：`crop(region)`、`toGrayImage(region?)`（BT.601 定点与 `GrayImages.fromBitmap` 共用同一
      `rgbToLuma`，只转换 region 不拷贝整图 RGB）、`toBitmap(region?)`（新建可变 ARGB_8888 Bitmap，
      所有权归调用方需 `recycle()`）、`copy()`、`fromGray(gray)` / `GrayImage.toPixelBuffer()`；
    - 所有权语义：
      - `fromBitmap / fromPixels / crop / fromGray / copy` 为**拷贝语义**，自有 `IntArray`、不持有 Bitmap，
        源 Bitmap 之后被 recycle 不影响 PixelBuffer，`isOwned=true`；
      - `wrap` 为**零拷贝借用语义**，直接引用调用方传入 `IntArray`（调用方保证使用期间不修改），
        `isOwned=false`，`release()` 只解除引用不改原数组；
      - 任何 `PixelBuffer` 都不持有也不 recycle Bitmap；`release()`（幂等，`AutoCloseable`）后任何读取/转换
        抛 `IllegalStateException`；自有 buffer 释放责任在持有者；
      - 支持软件 Bitmap（推荐 ARGB_8888），已回收/HARDWARE/尺寸非法抛 `IllegalArgumentException`；
  - `PixelBufferCache`：按帧 `generation` 复用 `PixelBuffer` 的适配器；同一 generation 再次 `acquire`
    返回同一实例（不重复 `getPixels`），generation 变化时先校验新 Bitmap 再释放旧 buffer 并做一次全量拷贝，
    `invalidate()` 释放并清空；提供 `PixelBufferCacheSnapshot`（generation/hasBuffer/尺寸/copy/reuse/release 计数）。
  - 与 T21 衔接：在 `ScreenshotCache.get` 回调内用 `PixelBufferCache.acquire(frame.generation, frame.bitmap)`；
    同一缓存帧只做一次全量 `getPixels` 拷贝，同帧内多次找色/找图/区域读取复用该 buffer；T21 回收旧帧 Bitmap 后
    PixelBuffer 仍可读（无悬空）；跨帧长期持有用 `PixelBuffer.copy()`。
  - 模板匹配衔接：`TemplateMatcher.prepare(PixelBuffer)` 与 `TemplateMatcher.findImage(prepared, source: PixelBuffer, region, ...)`
    重载，只把 region 转灰度（不拷贝整图 RGB），坐标/分数语义与 Bitmap 重载一致，供 T23/T25 使用。
- `core-image/.../GrayImage.kt`：抽出 `internal fun rgbToLuma(r,g,b)` 供 `GrayImages.fromBitmap` 与
  `PixelBuffer.toGrayImage` 共用，灰度结果逐像素一致；`GrayImage` 注释补充单通道紧凑布局说明。
- `core-image/.../TemplateMatcher.kt`：新增 `prepare(PixelBuffer)`、`findImage(PixelBuffer, Bitmap, ...)`、
  `findImage(prepared, PixelBuffer, ...)` 重载，既有 Bitmap API 不变。

## 验收动作（intent extra `t22_action`）

`refresh` / `run_self_tests` / `frame_flow` / `clear_actions` / `scroll_top` / `scroll_bottom`。

- 启动即执行 `run_self_tests`（不依赖无障碍）：
  1. `rgba_argb_roundtrip`：`Rgba↔ARGB` 往返、通道解析、越界校验；
  2. `bitmap_pixelbuffer_channels_alpha`：3x2 含半透明/全透明 ARGB_8888，Bitmap↔PixelBuffer 尺寸/stride/
     4 通道/alpha/逐像素一致；`toBitmap()` 整图与 region 往返；源 Bitmap 回收后 buffer 仍可读；`release()` 后
     读取/转换抛 `IllegalStateException`；
  3. `from_pixels_wrap_stride`：`fromPixels` 拷贝独立 vs `wrap` 零拷贝借用；stride=5 行尾 padding 不参与读取；
     `getPixels` 的 `destOffset/destStride`；`crop` 紧凑布局；stride>width 灰度与手工 BT.601 公式一致；
     `toBitmap` 正确；`wrap.release()` 不修改原数组；
  4. `region_read_boundaries`：`clipRegion` 自动裁剪；左上/右下越界 `crop`；空/完全越界 region 抛
     `IllegalArgumentException`；`getPixels` 越界/destStride<width/dest 容量不足抛 `IllegalArgumentException`；
     单像素越界抛 `IndexOutOfBoundsException`；
  5. `gray_consistency`：64x48 伪随机 ARGB，`PixelBuffer.toGrayImage` 与 `GrayImages.fromBitmap` 整图 3072 像素
     及 region(7,5,40,30) 33x25 完全一致；`GrayImage→PixelBuffer(r=g=b,a=255)→GrayImage` 往返一致；
  6. `template_matcher_pixelbuffer_boundary`：PixelBuffer 源图/模板重载命中 (20,12) score=1.0，与 Bitmap 重载
     坐标/分数一致；region 裁剪/越界/模板过大语义正确；
  7. `pixel_buffer_cache_selfcheck`：同 generation 复用同一实例；换代释放旧 buffer；`invalidate()` 释放并清空；
     已释放访问抛 `IllegalStateException`。
- `frame_flow`（需要 `ScriptLite T22 Normal` 服务，走真实 `takeScreenshot`）：
  invalidate 缓存与 pixelCache → 获取 frame1（gen=1）→ `PixelBufferCache.acquire` 一次全量拷贝 → 抽样 4 坐标与
  `frame.bitmap.getPixel` 对比（argb/rgb/alpha）→ 再次 acquire 同 generation 复用同一实例（不新增拷贝）→
  10000 次 `rgbAt` 计时 → 整帧灰度与 `GrayImages.fromBitmap` 对比 → region(100,200,300,400) 200x200 crop 与
  Bitmap.getPixels 对比 → region 灰度与 `GrayImages.fromBitmap(region)` 对比 → 80ms 后确认缓存帧 Bitmap 有效，
  再 `ScreenshotCache.invalidate` 回收旧帧 Bitmap，确认 PixelBuffer 仍可读（无悬空）→ `pixelCache.invalidate()`
  释放 buffer 且访问抛 `IllegalStateException` → 获取 frame2（gen=2）→ 新拷贝一次 + 同 generation 复用 →
  收尾 `ScreenshotCache.invalidate` + `pixelCache.invalidate()`，80ms 后确认第二帧 Bitmap 已回收、T21 缓存为空、
  pixelCache 计数 copy=2 / reuse=2 / release=2。

## 真机验收步骤

在仓库根目录执行：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew assembleDebug
adb install -r spikes/t22-demo/build/outputs/apk/debug/t22-demo-debug.apk
python3 spikes/t22-demo/verify_t22.py 2>&1 | tee docs/evidence/T22-真机验收.txt
```

脚本末尾输出 `RESULT: ALL PASS`，并生成 `docs/evidence/T22-states/*.json` 与 `docs/evidence/T22-*.png`；
脚本结束自动关闭 `ScriptLite T22 Normal` 测试服务。Manifest/权限核对：

```bash
bash spikes/t22-demo/check_manifest.sh   # 输出 docs/evidence/T22-manifest-check.txt
```

设备注意（HONOR PPG-AN00 / Android 17 API 37）：
- 设备锁屏时脚本无法操作无障碍设置页，需先解锁屏幕；
- HONOR 上不能用 `adb shell settings put secure enabled_accessibility_services` 开启服务，脚本经系统无障碍设置页
  开关（与 T20/T21 相同）；
- 设备 `adb logcat` 被 HKS 密文缓冲占用，验收 JSON 的 `recentLogs` 来自 `AccessibilityLog.recentEntries()`。

## 验收结果（2026-12-22，HONOR PPG-AN00 / Android 17 API 37）

`python3 spikes/t22-demo/verify_t22.py` 输出 `RESULT: ALL PASS`：图像自检 7/7、真实缓存帧流程 17/17，
证据：`docs/evidence/T22-真机验收.txt`、`docs/evidence/T22-states/01-*.json` … `04-*.json`、
`docs/evidence/T22-*.png`（5 张）、`docs/evidence/T22-manifest-check.txt`。

| 验收点 | 结果 |
|---|---|
| 图像自检（未启用无障碍） | 7/7 PASS：Rgba↔ARGB、Bitmap↔PixelBuffer 尺寸/通道/alpha/半透明、拷贝 vs 借用/stride、区域边界、灰度整图与区域一致、模板匹配 PixelBuffer 重载、PixelBufferCache 复用/换代/失效 |
| 开启服务 | `CONNECTED`、T21 缓存空，等待真实截图帧 |
| 首帧拷贝与一致性 | gen=1 1264x2800 stride=1264；一次 `getPixels` 全量拷贝 108ms（copyCount=1）；抽样 4 坐标 argb/rgb/alpha 与 `frame.bitmap.getPixel` 完全一致 |
| 同帧复用 | 同 generation 再次 acquire 返回同一实例（reuseCount=1，复用耗时 2187ns，不新增拷贝） |
| 单像素读取性能 | 10000 次 `rgbAt` 约 10.1ms（约 1008.7ns/次，含测试循环/边界检查） |
| 灰度一致性 | 整帧 1264x2800（3,539,200 像素）与 `GrayImages.fromBitmap` 完全一致（63ms）；region (100,200,300,400) 200x200 灰度完全一致 |
| 区域裁剪 | 200x200 crop 与 `Bitmap.getPixels` 全部 40,000 像素一致，stride=200 紧凑布局 |
| 借用/回收无悬空 | `ScreenshotCache.invalidate` 后旧帧 Bitmap 已回收（isRecycled=true，recycledCount 0→1），PixelBuffer 仍可读（像素保持 `0xFFF5F7FB`） |
| 释放与无泄漏 | `pixelCache.invalidate()` 后旧 buffer 释放（releaseCount=1），访问抛 `IllegalStateException`；第二帧 gen=2 重新拷贝 131ms 并复用；收尾后 pixelCache copy=2/reuse=2/release=2，T21 缓存为空且 recycledCount=2 |
| 清理 | 关闭 `ScriptLite T22 Normal` 服务，设备 `enabled_accessibility_services` 为空、`accessibility_enabled=0`、Bound/Enabled services 为空 |
