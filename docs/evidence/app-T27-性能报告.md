# T27 图色性能与区域约束真机验收性能报告

- 生成时间：2026-12-23 09:58:19 +0800
- 设备：HONOR PPG-AN00（Android 37 / API 37）
- 屏幕：Physical size: 1264x2800
- APK：`app/build/outputs/apk/debug/app-debug.apk`（8694007 字节，sha256 `6927dd6ea7d6415e1becce154832489557e5fc44c4d515a1e213746a73a47591`）
- 验收脚本：`scripts/verify_app_t27.py`（`:app` 真实链路 + 导出 JSON 断言，`RESULT: ALL PASS`）
- 原始状态 JSON：`docs/evidence/app-T27-states/03-connected-full.json`（未连接：`01-disconnected.json`）
- 真机验收记录：`docs/evidence/app-T27-真机验收.txt`

## 复现方式

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
python3 -u scripts/verify_app_t27.py 2>&1 | tee docs/evidence/app-T27-真机验收.txt
```

脚本只安装 `:app` debug APK，自动完成隐私门禁 → 主界面 → T27 页未连接链路 → 系统无障碍设置页开启 ScriptLite → 真实帧链路 → 关闭服务恢复设备状态；性能报告由 `app-t27-state.json` 自动生成。

## 真实帧分段耗时

- 截图（`ScreenshotCache.get(forceRefresh=true)`）：54 ms，尺寸 1264x2800，generation=1，主线程回调
- PixelBuffer 首次 acquire（全量拷贝 1 次）：67.000 ms，copyCount=1，同 generation 复用 5 次平均 479.0 ns（repeatCopyDelta=0）
- 模板 prepare（A 120x90 / B 96x72 / C 40x30）：136.678 ms
- 完整链路耗时（含约束自检与失败路径）：400.000 ms
- 目标坐标：A (84,485) 120x90，B (364,494) 96x72

| 分段 | 值 | 说明 |
|---|---:|---|
| 截图 | 54 ms | 真实 takeScreenshot 帧，主线程回调 |
| PixelBuffer 首次 acquire | 67.000 ms | 同帧仅 1 次全量拷贝 |
| PixelBuffer 同帧复用 acquire | 479.0 ns/次 | 5 次同 generation，copyCount 保持 1 |
| 模板 prepare | 136.678 ms | 一次准备，反复匹配 |
| 完整链路 | 400.000 ms | 含性能采样/约束/失败路径 |

## 性能样本（P95 与最大单次）

| 操作 | 样本数 | 最小 ms | 平均 ms | P50 ms | P95 ms | 最大 ms | P95 预算 | 最大预算 | 区域/扫描量 | 结果 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|---|
| `find_image_a_default_ncc090` | 20 | 0.631 | 0.647 | 0.642 | 0.666 | 0.666 | ≤150 ms | ≤500 ms | (60,461,228,599) / 23184 px | PASS |
| `find_image_b_default_ncc090` | 20 | 0.420 | 0.433 | 0.430 | 0.463 | 0.465 | ≤150 ms | ≤500 ms | (340,470,484,590) / 17280 px | PASS |
| `find_image_large_500x500_no_hit` | 5 | 1.731 | 1.943 | 1.753 | 2.251 | 2.251 | ≤150 ms | ≤500 ms | 500x500 / 250000 px | PASS |
| `find_color_a_tolerance2` | 20 | 0.008 | 0.009 | 0.008 | 0.009 | 0.013 | ≤100 ms | ≤500 ms | (60,461,228,599) / 23184 px | PASS |
| `find_color_b_tolerance2` | 20 | 0.007 | 0.008 | 0.008 | 0.008 | 0.011 | ≤100 ms | ≤500 ms | (340,470,484,590) / 17280 px | PASS |
| `find_color_large_500x500_no_hit` | 5 | 0.409 | 0.419 | 0.410 | 0.456 | 0.456 | ≤100 ms | ≤500 ms | 500x500 / 250000 px | PASS |

样本明细（ms）：

- `find_image_a_default_ncc090`：0.631, 0.633, 0.635, 0.639, 0.640, 0.641, 0.641, 0.641, 0.642, 0.642, 0.648, 0.648, 0.650, 0.654, 0.654, 0.655, 0.656, 0.658, 0.666, 0.666
- `find_image_b_default_ncc090`：0.420, 0.422, 0.424, 0.425, 0.425, 0.425, 0.425, 0.427, 0.427, 0.430, 0.431, 0.431, 0.431, 0.432, 0.433, 0.439, 0.440, 0.446, 0.463, 0.465
- `find_image_large_500x500_no_hit`：1.731, 1.733, 1.753, 2.249, 2.251
- `find_color_a_tolerance2`：0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.009, 0.009, 0.009, 0.009, 0.009, 0.009, 0.013
- `find_color_b_tolerance2`：0.007, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.008, 0.011
- `find_color_large_500x500_no_hit`：0.409, 0.409, 0.410, 0.412, 0.456

## 区域约束策略与验收结果

- `region` 必填（API 非空参数），按 `PixelBuffer.clipRegion` 自动裁剪到图像边界；空/完全越界抛 `IllegalArgumentException` 并写入 `stats.parameterError`。
- 最小区域默认 `1x1`，可通过 `RegionLimitConfig(minWidth, minHeight, maxScanPixels)` 调大；裁剪后小于最小区域直接拒绝且 `stats.rejected=true`。
- 单次扫描像素上限默认 `1,000,000`（裁剪后 region 面积）；超限直接拒绝，不进入扫描/匹配，`stats.rejected=true`、`searchedPixels/scannedPixels=0`。
- 多结果 `ColorMatcher.findAllColors` 默认 `maxResults=1000`（`0` 表示不限制，仍受扫描上限保护），达到上限立即提前结束并记录 `resultLimitReached=true`。
- 默认值保持 T23/T25 兼容：真实帧目标区域约 2 万像素、500x500 基准区域 25 万像素均在默认上限内；全屏 1264x2800（3,542,000 像素）默认被拒绝。

| 约束项 | 结果 | 关键数据 |
|---|---|---|
| 越界裁剪（findImage） | PASS | (-10,461,228,599) → (0,461,228,599)，命中 (84,485) |
| 越界裁剪（findColor） | PASS | (60,461,1364,599) → (60,461,1264,599)，命中 (84,485) |
| 最小区域拒绝（findImage） | PASS | 169x139 拒绝 (60,461,228,599)，rejected=True |
| 最小区域拒绝（findColor） | PASS | 169x139 拒绝 (60,461,228,599)，rejected=True |
| 默认扫描上限拒绝（findImage） | PASS | 全屏 3539200 px > 1000000，rejected=True |
| 默认扫描上限拒绝（findColor） | PASS | 全屏 3539200 px > 1000000，rejected=True |
| 自定义上限边界（findImage） | PASS | 23184 px 允许/命中；23183 px 拒绝 |
| 默认上限精确边界（findColor） | PASS | 1000000 px 允许全扫描；1001000 px 拒绝 |
| 多结果上限=10 提前结束 | PASS | 返回 10 个，scanned=10，resultLimitReached=True |
| 多结果默认上限=1000 | PASS | 返回 1000 个，scanned=1000，resultLimitReached=True |
| 多结果不限制=0 | PASS | 返回全部 3072 个，scanned=3072，resultLimitReached=False |

## NCC@0.90 默认参数真实帧复核

- 默认算法：`NCC`，默认阈值：`0.90`
- 目标 A score=0.9999，目标 B score=0.9999，minScore=0.9999，相对默认 0.90 余量=0.0999
- 不存在模板 C 在默认 0.90 下未命中：True
- 建议：维持默认 NCC@0.90（真实帧命中 score 余量充足，未发现需要调整默认值的证据）

| 阈值 | A 命中 | A score | A 耗时 ms | B 命中 | B score | B 耗时 ms |
|---:|---|---:|---:|---|---:|---:|
| 0.80 | True | 0.9999 | 0.928 | True | 0.9999 | 0.607 |
| 0.90 | True | 0.9999 | 0.892 | True | 0.9999 | 0.600 |
| 0.95 | True | 0.9999 | 0.902 | True | 0.9999 | 0.639 |
| 0.99 | True | 0.9999 | 0.908 | True | 0.9999 | 0.600 |

复核结论：真实帧上默认 NCC@0.90 命中稳定、分数余量充足，阈值 0.80/0.90/0.95/0.99 均命中，不存在模板 C 在 0.90 下返回 null；**本轮不调整默认算法/阈值**（如需调整默认值，将先提交数据与建议等待确认）。

## 验收结论

- 未连接链路：14/14 checks PASS（`NOT_CONNECTED`、合成约束与失败路径可观测、不崩溃）。
- 已连接真实帧链路：46/46 checks PASS（分段耗时、P95/最大单次、同帧 copyCount=1、区域约束、NCC@0.90 复核、失败路径、清理释放无泄漏）。
- 权限/依赖：`:app` 仍仅 `SYSTEM_ALERT_WINDOW`，无 `INTERNET`；未新增依赖、未引入 OpenCV；复用现有 `ScreenshotCache` / `PixelBufferCache` / `ImageMatcher` / `ColorMatcher`。
- 设备状态：验收后关闭 ScriptLite 无障碍服务并恢复初始状态；`logcat -b crash` 无本应用 FATAL。
