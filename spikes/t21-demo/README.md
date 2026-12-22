# T21 截图缓存与频率限制验收 demo

`spikes:t21-demo` 仅用于 T21 真机验收，不依赖产品 `app`，不申请任何 `uses-permission`（无 `INTERNET`），
只依赖 `core-a11y`。

## 实现范围

- `core-a11y/.../ScreenshotCache.kt`：
  - 进程级单例 `ScreenshotCache`，不持有 Activity/Context；
  - `get(forceRefresh, timeoutMs, callback): ScreenshotCacheRequest`：TTL 内命中直接返回缓存帧；
    `forceRefresh=true` 跳过命中；并发未命中/强制刷新合并到同一 in-flight 刷新；回调始终在主线程异步恰好一次
    （取消且回调未送达除外）；
  - 默认 `ttlMs=400ms`、`capacity=1`（可配 1..8）；`configure(ttlMs, capacity)` 动态调整，缩容立即淘汰回收；
  - 显式 `invalidate(reason)`：立即清空缓存帧并回收，取消进行中的刷新并以 `SCREENSHOT_FAILED` 通知等待者；
  - 失效条件：显式失效、服务断开（同步清空）、服务重连（清空）、服务不可截图（未连接/配置无效时先清空再交给
    T20 拒绝）、刷新失败且不可回退、容量淘汰；
  - 失败回退：刷新失败但缓存有旧帧且错误码为 `SCREENSHOT_FAILED` / `SCREENSHOT_TIMEOUT` 时，返回旧帧
    （`source=STALE_FALLBACK`、`stale=true`、携带 `refreshError`/`refreshPlatformErrorCode`）；
    `NOT_CONNECTED` / 配置无效错误不回退，直接 `Failure` 并清空；
  - 频率衔接：缓存层**不另设限频**，所有系统截图都经 `ScreenshotProvider`，统一由 T20 的 350ms 串行节流、
    连续 3 次失败 4s 熔断冷却、统一 `AccessibilityErrorCode` 处理；
  - 可观测：每次命中/未命中/过期/合并/失效/刷新成功/失败/回退/淘汰/回收均写 `AccessibilityLog`
    （tag `ScriptLiteA11y`），并在 `ScriptAccessibilityService.snapshot().screenshotCache` 暴露计数与状态；
  - Bitmap 生命周期：缓存帧的 `bitmap` 为只读借用（不得 recycle、仅在回调内有效）；需要跨回调/跨线程持有用
    `ScreenshotFrame.copyBitmap()`（调用方负责 recycle）；被替换/淘汰/失效/断连的帧由缓存回收，回调期间通过
    引用计数延迟回收避免 use-after-recycle。
- T22 边界：`ScreenshotCache` 只负责“拿到一张所有权/生命周期明确的截图或统一错误”，不解析像素、不做灰度/
  颜色/模板匹配。T22 `PixelBuffer` 应在构造时从 `frame.bitmap` 一次性 `getPixels()` 复制到 `IntArray`，
  不持有 Bitmap；缓存层与像素层职责不重叠。

## 错误码（复用 T10/T20，不另起一套）

| 场景 | 结果 |
|---|---|
| TTL 命中 | `Frame(source=HIT)`，不调用 `ScreenshotProvider`，系统截图调用数不变 |
| TTL 过期 / `forceRefresh` / 缓存空 | 经 `ScreenshotProvider` 刷新；并发请求合并为一次系统截图 |
| 刷新失败且有旧帧（`onFailure(6)` / 超时等） | `Frame(source=STALE_FALLBACK, stale=true, refreshError=..., refreshPlatformErrorCode=...)` |
| 未连接 / 断连后 | 缓存已清空，不回退；`Failure(NOT_CONNECTED)` |
| 配置无效 | 缓存已清空，不回退；`Failure(SCREENSHOT_CONFIG_INVALID)` |
| 连续 3 次提交失败后冷却期 | T20 直接拒绝，不调用系统；无旧帧时 `Failure(SCREENSHOT_FAILED, platformErrorCode=null)`，消息含“冷却期” |

## 验收动作（intent extra `t21_action`）

`refresh` / `cache_get` / `cache_force` / `cache_hit_flow` / `cache_ttl_flow` / `cache_burst_flow` /
`cache_force_twice_flow` / `cache_capacity_flow` / `cache_capacity_default` / `cache_invalidate` /
`cache_fallback_flow` / `cache_circuit_flow` / `fail_on` / `fail_off` / `clear_actions` / `scroll_top` /
`scroll_bottom`。

- `cache_hit_flow`：invalidate → get（REFRESH）→ 立即 get（HIT），验证命中不触发系统截图；
- `cache_ttl_flow`：invalidate → get（REFRESH）→ 等待 `ttlMs+120ms` → get（REFRESH，expiredCount+1）；
- `cache_burst_flow`：invalidate → 同时 3 个 `forceRefresh`，只调用系统 1 次，后两个 `COALESCED`；
- `cache_force_twice_flow`：invalidate → forceRefresh → 成功后立即 forceRefresh，第二次经 T20 350ms 节流队列排队；
- `cache_capacity_flow`：`configure(capacity=2)` → invalidate → 连续 3 次 forceRefresh，淘汰最旧帧；
- `cache_capacity_default`：`configure(capacity=1)`，缩容淘汰；
- `cache_fallback_flow`：invalidate → get（旧帧）→ `failMode=true` → forceRefresh（失败回退旧帧）→
  `failMode=false` → forceRefresh（恢复成功替换旧帧）；
- `cache_circuit_flow`：invalidate（无旧帧）→ `failMode=true` → 间隔 450ms 连续 4 次 forceRefresh，
  前 3 次 `onFailure(6)` 失败，第 4 次在冷却期被 T20 拒绝且不调用系统。

`T21Service` 正常走真实系统 `takeScreenshot`；`failMode=true` 时在系统截图调用边界模拟
`onFailure(ERROR_TAKE_SCREENSHOT_SECURE_WINDOW=6)`，用于保持服务连接/缓存不失效的情况下验证失败回退与熔断。

## 真机验收步骤

在仓库根目录执行：

```bash
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew assembleDebug
adb install -r spikes/t21-demo/build/outputs/apk/debug/t21-demo-debug.apk
python3 spikes/t21-demo/verify_t21.py 2>&1 | tee docs/evidence/T21-真机验收.txt
```

脚本末尾输出 `RESULT: ALL PASS`，并生成 `docs/evidence/T21-states/*.json` 与 `docs/evidence/T21-*.png`；
脚本结束自动关闭 `ScriptLite T21 Normal` 测试服务。

设备注意（HONOR PPG-AN00 / Android 17 API 37）：
- HONOR 上不能用 `adb shell settings put secure enabled_accessibility_services` 开启服务，脚本经系统无障碍设置页
  开关（与 T20 相同）；
- `uiautomator dump` 在系统设置页操作时可能触发已开启无障碍服务短暂解绑并自动重连；重连会清空缓存，
  因此“断连后缓存失效”允许 `lastInvalidateReason` 为 `service_disconnected:UNBOUND` 或 `service_reconnected`；
- 设备 `adb logcat` 被 HKS 密文缓冲占用，验收 JSON 的 `recentLogs` 来自 `AccessibilityLog.recentEntries()`。

## 验收结果（2026-12-22，HONOR PPG-AN00 / Android 17 API 37）

`python3 spikes/t21-demo/verify_t21.py` 输出 `RESULT: ALL PASS`，共 16 步全部通过，证据：
`docs/evidence/T21-真机验收.txt`、`docs/evidence/T21-states/01-*.json` … `16-*.json`、
`docs/evidence/T21-*.png`（13 张）、`docs/evidence/T21-manifest-check.txt`。

| 验收点 | 结果 |
|---|---|
| 初始未连接 | `DISCONNECTED`、缓存空、计数 0、`serviceCalls=0` |
| 开启服务 | `CONNECTED`、`canTakeScreenshot=true`、`configWarnings=[]`、缓存空 |
| 缓存命中不触发系统截图 | `REFRESH` gen=1 → 立即 `HIT` gen=1（age=3ms，elapsed=4ms，同 `capturedAt`），`serviceCalls` 仅 +1，T20 `successCount` 仅 +1 |
| TTL 过期后重新截图 | 等待 520ms 后 `ttl_1` gen=2 → `ttl_2` gen=3，`expiredCount+1`，旧帧回收（`recycledCount+2`、`evictedCount+1`），`serviceCalls+2` |
| 显式失效 | `invalidate("manual")` 立即清空回收（`hasFrame=false`、`recycledCount+1`、`invalidateCount+1`），不调用系统；随后 `cache_get` 重新 `REFRESH` gen=4 |
| 并发合并 | 3 个同时 `forceRefresh` 仅 1 次系统截图，`burst_1=REFRESH`、`burst_2/3=COALESCED`，同 gen=5、同 `capturedAt`，`coalescedCount+2` |
| 频率限制下排队 | 连续两次 `forceRefresh`：`seq_1=44ms`、`seq_2=360ms`（经 T20 350ms 节流），无 `errorCode=3`，`serviceCalls+2` |
| 容量策略 | `capacity=2` 连续 3 次刷新保留 2 帧、淘汰最旧（`evictedCount+1`、`recycledCount+2`）；缩容 2→1 立即淘汰回收，不调用系统 |
| 刷新失败回退 | 旧帧 gen=11 + `onFailure(6)` → `STALE_FALLBACK`/`stale=true`/gen=11，`refreshError=SCREENSHOT_FAILED`/`refreshPlatformErrorCode=6`，`staleFallbackCount+1`；关闭失败后 gen=12 恢复成功 |
| 熔断冷却拒绝 | 无旧帧 3 次 `onFailure(6)` 失败（`serviceCalls+3`，`consecutiveFailures=3`）→ 第 4 次冷却期被 T20 直接拒绝（`SCREENSHOT_FAILED`、`platformErrorCode=None`、耗时 1ms、不调用系统），无旧帧不回退；`fail_off` + 4.4s 后恢复 `REFRESH` gen=13 |
| 断连后缓存失效 | 关闭服务后 `DISCONNECTED`/`lastDisconnect=UNBOUND`，缓存立即清空（`invalidateCount 8→9`、`recycledCount 13→14`、`reason=service_disconnected:UNBOUND`），未调用系统；断连后获取 `NOT_CONNECTED` 且不回退旧帧 |
| 清理 | 关闭 `ScriptLite T21 Normal` 服务，设备 `enabled_accessibility_services` 为空、`accessibility_enabled=0`、Bound/Enabled services 为空 |
