# T20 截图封装真机验收说明

本目录是 T20「`takeScreenshot()` 正式封装与失败处理」的**仅验收用** demo（包名 `com.scriptlite.spike.t20`），
依赖 `:core-a11y`，不依赖产品 `:app`，不申请任何 `uses-permission`（无 `INTERNET`）。

## 1. 验收范围

- 正式异步接口：`ScreenshotProvider.capture(timeoutMs, callback): ScreenshotRequest`
  - 任意线程调用，回调始终在主线程恰好一次（取消且回调未送达除外）；
  - 总超时从调用起算（含 350ms 节流排队与系统回调）；
  - 连续 3 次提交失败后冷却 4s（冷却期内直接返回 `SCREENSHOT_FAILED`，不调用系统）。
- 兼容同步接口：`AccessibilityScreenshot.capture(timeoutMs)`（后台线程阻塞；主线程调用抛 `IllegalStateException`）。
- 统一错误码复用 T10 `AccessibilityErrorCode`，不另起一套：

| 场景 | `AccessibilityErrorCode` | `platformErrorCode` | 同步异常（兼容） |
|---|---|---|---|
| 未连接 / 断开后截图 / 等待回调期间断开 | `NOT_CONNECTED` | `null` | `AccessibilityNotConnectedException` |
| 配置缺失/不完整、`canTakeScreenshot=false`、`SecurityException` 系统拒绝 | `SCREENSHOT_CONFIG_INVALID` | `null` | `AccessibilityConfigException` |
| 总超时（排队或系统未回调） | `SCREENSHOT_TIMEOUT` | `null` | `ScreenshotTimeoutException` |
| 系统 `onFailure` / Bitmap 转换失败 / 冷却期拒绝 | `SCREENSHOT_FAILED` | Android `ERROR_TAKE_SCREENSHOT_*`（冷却/转换失败为 `null` 或 `1`） | `ScreenshotFailedException(errorCode)` |

- 状态与日志：`ScriptAccessibilityService.snapshot()` 增加 `screenshotSuccessCount` / `screenshotFailureCount` /
  `screenshotConsecutiveFailures` / `screenshotCircuitOpenUntilElapsedMs`；`lastScreenshotError` / `lastError` /
  `AccessibilityLog`（logcat `ScriptLiteA11y` + 最近 200 条内存日志）同步更新。

## 2. 四个验收服务（同一时间只开启一个）

| 设置页显示名 | 类 | 用途 |
|---|---|---|
| ScriptLite T20 Normal | `T20Service` | 正式 XML 配置，走真实系统 `takeScreenshot`：成功截图、连续两次节流、恢复后截图 |
| ScriptLite T20 Invalid | `T20InvalidService` | 使用 `t20_invalid_service_config.xml`（故意缺少 `canTakeScreenshot`）：配置无效路径 |
| ScriptLite T20 Timeout | `T20TimeoutService` | 吞掉系统回调永不返回：超时、等待回调期间服务断开 |
| ScriptLite T20 Failure | `T20FailureService` | 模拟 `onFailure(ERROR_TAKE_SCREENSHOT_SECURE_WINDOW=6)` 或同步抛 `SecurityException`：系统拒绝、连续失败熔断 |

## 3. 真机验收步骤（2026-12-22 已在 HONOR PPG-AN00 / Android 17 API 37 执行，`RESULT: ALL PASS`）

在仓库根目录执行：

```bash
# 1) 构建（全部模块）
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew assembleDebug

# 2) 安装 T20 验收 demo
adb install -r spikes/t20-demo/build/outputs/apk/debug/t20-demo-debug.apk

# 3) 运行真机验收脚本并保存证据（脚本结束会自动关闭全部 T20 测试服务）
python3 spikes/t20-demo/verify_t20.py 2>&1 | tee docs/evidence/T20-真机验收.txt
```

脚本末尾输出 `RESULT: ALL PASS`，并生成：

- `docs/evidence/T20-states/01-disconnected.json` … `23-recovered-capture.json`（每步状态/结果/日志 JSON）
- `docs/evidence/T20-disconnected.png`、`T20-disconnected-status.png`、`T20-config-invalid-status.png`、
  `T20-connected.png`、`T20-connected-status.png`、`T20-screenshot-success.png`、`T20-timeout-status.png`、
  `T20-failure-circuit-status.png`、`T20-recovered.png`、`T20-recovered-status.png`

### 验收点对照

1. **成功截图**：Normal 服务 `CONNECTED`，`capture` 主线程回调 `Success`，尺寸 `1264x2800`，`lastError` 清空，
   日志含 `screenshot request dispatched`、`screenshot success: 1264x2800`。
2. **连续两次请求节流**：`burst_1` 与 `burst_2` 均成功，`burst_2` 等待约 350ms 节流配额，未触发平台限频 `errorCode=3`。
3. **未连接**：未开启任何服务时，异步回调 `Failure(NOT_CONNECTED)`，同步接口抛 `AccessibilityNotConnectedException`；
   `lastError` / `lastScreenshotError` / 日志均记录，不计入连续失败。
4. **配置无效**：Invalid 服务 `CONFIG_INVALID`，告警缺少 `canTakeScreenshot`，`lastError=CONFIG_INCOMPLETE`；
   截图提交系统前拒绝为 `SCREENSHOT_CONFIG_INVALID`，不计入连续失败。
5. **超时**：Timeout 服务吞掉回调，700ms 总超时后回调 `SCREENSHOT_TIMEOUT`（实际约 700ms），连续失败=1。
6. **等待回调期间服务断开**：60s 长请求发出后在系统设置页关闭 Timeout 服务，请求立即（远小于 60s）以
   `NOT_CONNECTED` 结束，日志含 `reason=service_disconnected_waiting`，`lastScreenshotError=NOT_CONNECTED`，
   `lastDisconnect=UNBOUND`。注：HONOR 上禁用服务前的 `uiautomator dump` 会触发系统临时解绑并自动重连，
   重连 `onConnected` 会清空 `lastError`，因此脚本允许 `lastError` 为 `None` 或 `NOT_CONNECTED`，以
   `lastOutcome`、`lastScreenshotError`、日志与 `lastDisconnect` 判定。
7. **断连后截图**：关闭 Normal 服务后截图返回 `NOT_CONNECTED`，保留 `lastDisconnect=UNBOUND`。
8. **系统拒绝**：Failure 服务抛 `SecurityException` → `SCREENSHOT_CONFIG_INVALID`；回调 `onFailure(6)` →
   `SCREENSHOT_FAILED` + `platformErrorCode=6`，消息含“安全窗口”。
9. **连续失败冷却**：3 次 `onFailure(6)` 后第 4 次在冷却期被拒绝为 `SCREENSHOT_FAILED`（消息含“冷却期”，
   不调用系统）；4s 后探测请求允许再次提交系统，失败后熔断重新开启（连续失败=4）。
10. **恢复后截图**：关闭 Failure 服务、开启 Normal 服务，重连后连续失败/熔断清零、`lastError` 清空，再次截图成功 `1264x2800`。

### 手动验证（可选，不运行脚本时）

安装后打开 `ScriptLite T20 Demo`，在系统「设置 → 无障碍」中开启对应测试服务，使用界面按钮
“异步截图（正式接口）/ 同步截图（后台线程兼容）/ 连续两次异步截图 / 超时截图（700ms）/
长等待截图（60s，用于断连中）/ 系统失败模式：onFailure(6) / 系统失败模式：SecurityException”逐项操作；
状态与最近动作会显示在页面底部，并写入
`/sdcard/Android/data/com.scriptlite.spike.t20/files/t20-demo-state.json`（`adb pull` 可取证）。
验证完成后请在系统设置页关闭所有 T20 测试服务。

## 4. 设备注意事项

- HONOR PPG-AN00（Android 17 / API 37）上不能用 `adb shell settings put secure enabled_accessibility_services`
  开启服务（会被系统恢复），必须经系统无障碍设置页确认弹窗；验收脚本已模拟该操作。
- 该设备上 `uiautomator dump` 会触发无障碍服务短暂解绑并自动重绑，脚本在切换服务时依赖系统页开关与短暂等待，
  不依赖精确的 `connectionCount`。
- 该设备 `adb logcat` 被 HKS 缓冲占用，无法直接读取应用 logcat；验收 JSON 中的 `recentLogs` 来自
  `AccessibilityLog.recentEntries()` 内存日志缓冲，可完整取证。

## 5. Manifest / 权限核对

```bash
./spikes/t20-demo/check_manifest.sh
# 输出：docs/evidence/T20-manifest-check.txt
```
