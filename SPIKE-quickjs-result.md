# Spike 1 结果：QuickJS 在 Android 上的集成验证

> **结论一句话**：`quickjs-kt 1.1.4`（QuickJS `2026-06-04`）**通过** Spike 1 全部必测项，推荐作为 ScriptLite MVP 的脚本引擎；中断/取消响应均 < 1ms，1000ms 实例超时实测 999.77ms，`memoryLimit` 字段可用且 8 MiB 限制在真机生效；备选 Zipline 无需验证。

- 验证日期：2026-12-21
- 验证文档：`docs/验证文档.md` § Spike 1
- 真机：`HONOR PPG-AN00`（SoC SM8750，arm64-v8a，Android 17 / API 37）
- 测试包：`:spikes:quickjs-demo` 的 `withQjs` / `baseline` flavor 的 **release** 包（`isDebuggable=false`，debug keystore 签名）
- 原始结果：`spikes/quickjs-demo/results/spike-quickjs-result.json`（真机生成）
- 依赖：`io.github.dokar3:quickjs-kt:1.1.4`（Maven Central 当前最新稳定版）

## 1. 记录表

| 用例 | 方案 | 结果 | 异常类型 | 耗时 | 备注 |
|---|---|---|---|---|---|
| evaluate `1+2` | quickjs-kt 1.1.4 | 通过 | — | 4.90 ms（首次调用，含初始上下文） | 返回值 `3`；QuickJS 版本 `2026-06-04` |
| native 库加载 / ABI | quickjs-kt 1.1.4 | 通过 | — | — | `SUPPORTED_ABIS=arm64-v8a`，`libquickjs.so` 已加载，`1+1=2` |
| `while(true)` + 协程取消 | quickjs-kt 1.1.4 | 通过 | `TimeoutCancellationException`（`withTimeout(1000)`）；手动 `cancel()` 为 `JobCancellationException` | `withTimeout(1000)` 实测 **1000.94 ms**；取消信号→返回 **0.27 ms** | 取消后同一实例复用 `evaluate("6*7") = 42`，进程未崩溃 |
| `while(true)` + `interruptEvaluation()` | quickjs-kt 1.1.4 | 通过 | `QuickJsInterruptedException` | 中断信号→返回 **0.15 ms** | 继承 `QuickJsException=true`；中断后复用 `evaluate("1+2") = 3` |
| 实例超时 `evaluationTimeoutMillis = 1000` | quickjs-kt 1.1.4 | 通过 | `QuickJsInterruptedException` | **999.77 ms** | 超时后置 0 并复用 `evaluate("21+21") = 42` |
| API 绑定 `host.add(2,3)` + 全局 `log` | quickjs-kt 1.1.4 | 通过 | — | 0.17 ms（两次调用合计） | `host.add(2,3)=5`；`log('hello','quickjs')` 返回参数个数 `2`，Kotlin 收到 `["hello quickjs"]` |
| 内存上限 API / 实测限制 | quickjs-kt 1.1.4 | 有；限制生效 | `QuickJsException`（非 `QuickJsInterruptedException`） | 20.02 ms（触发 OOM） | 字段 `memoryLimit = 8,388,608`（8 MiB）；初始 `memoryUsedSize=71,698`，触发后 `7,412,479`；重置为 `-1` 后复用 `1+1=2` |
| 同一组用例（Zipline） | 未执行 | — | — | — | 按验证文档，仅主方案不通过时才验证备选 |

### 内存上限细节

- 字段名：`QuickJs.memoryLimit`（Long，-1 表示不限制）；`memoryUsage.memoryUsedSize` 可读取当前用量。
- 在 `memoryLimit = 8 MiB`、`evaluationTimeoutMillis = 3000` 下执行持续分配 1 MiB 字符串的循环，实际由内存限制先触发（20.02 ms），抛出 `QuickJsException`，message 为 `InternalError: out of memory at <eval> (main.js:1:51)`。
- 该用例不计入必测集合（`required = evaluate, abi, cancel, interrupt, timeout, binding`），但作为“API 是否存在/是否生效”的补充结论记录为通过。
- `memoryLimit` 在本版本可正常读写；源码为字段而非注解配置，建议在 T50 实现时于每次创建实例后统一下发上限，并在关闭前不依赖自动回收。

## 2. 通过标准核对

| # | 通过标准（验证文档 §5） | 实测 | 结论 |
|---|---|---|---|
| 1 | `evaluate` 返回正确结果 | `1+2=3`；版本 `2026-06-04` | ✅ |
| 2 | 无限循环可被协程取消或 `interruptEvaluation()` 中断，中断耗时 < 500ms | 协程 `withTimeout(1000)` 实测 1000.94ms，异常 `TimeoutCancellationException`；手动取消响应 0.27ms；`interruptEvaluation()` 响应 0.15ms，异常 `QuickJsInterruptedException` | ✅ |
| 3 | 中断后宿主进程不崩溃，异常可捕获并识别为“被停止” | 7 个用例全部跑完，进程存活；中断/取消/超时后实例均可继续 `evaluate` 并返回正确结果 | ✅ |
| 4 | API 绑定可接收 JS 参数并返回 Kotlin 结果 | `host.add(2,3)=5`，`log` 收到参数与返回值正确 | ✅ |
| 5 | Android 11+ 真机运行，无 `UnsatisfiedLinkError` 或 ABI 加载失败 | Android 17（API 37）真机，arm64-v8a，`libquickjs.so` 加载成功 | ✅ |

## 3. APK 体积增量（release，通用包）

| 构建 | 包名 | APK 大小（字节） | 说明 |
|---|---|---:|---|
| `baselineRelease` | `com.scriptlite.spike.quickjs.baseline` | 3,468,135 | 不含 quickjs-kt 的空壳对照 |
| `withQjsRelease` | `com.scriptlite.spike.quickjs.withqjs` | 7,394,068 | 含 quickjs-kt 1.1.4 |
| **差值** | — | **+3,925,933（约 +3.74 MiB，+113.2%）** | 主要来自 4 个 ABI 的 `libquickjs.so`（arm64-v8a 单 ABI 约 990,944 字节）及依赖 dex |

> 说明：两个 release 包均 `isDebuggable=false`、未开启 minify，因此体积差可直接归因于 quickjs-kt 引入。若后续只需 arm64-v8a，可通过 ABI split/`abiFilters` 显著降低增量（预估约 1 MB 量级），本 Spike 为保持通用安装未启用分包。

## 4. 行为观察与已知限制（供 T50 实现参考）

1. **异常识别**：
   - `withTimeout` 取消执行中协程时，向上抛的是 `TimeoutCancellationException`；手动 `evalJob.cancel()` 时协程内捕获到 `JobCancellationException`（均为 `CancellationException` 子类）。
   - `interruptEvaluation()` 和 `evaluationTimeoutMillis` 触发时抛 `QuickJsInterruptedException`（`QuickJsException` 子类）。
   - 三者需要分别按类型处理为“用户停止 / 超时 / 宿主中断”，不要依赖 message 文本。
2. **message 文本不作为判断依据**：`interruptEvaluation()` 与实例超时在本次真机上 message 均为 `InternalError: stack overflow`；内存 OOM 才是 `InternalError: out of memory ...`。请始终按异常类型区分。
3. **中断后实例可复用**：取消、`interruptEvaluation()`、实例超时、OOM 后，同一 `QuickJs` 实例在重置超时/内存配置后仍可正确执行新脚本；`close()` 后不可再调用（源码中会抛 `Already closed`），因此不要在 `close()` 之后调用 `interruptEvaluation()`。
4. **线程模型**：`QuickJs` 的 `evaluate` 必须放在后台调度器（如 `Dispatchers.Default`）执行，不可在 Android 主线程同步跑用户脚本；内置 script runner 会复用 QuickJS 上下文，销毁时应确保协程取消后再 `close()`。
5. **实例级超时配置**：`evaluationTimeoutMillis` 作用于后续所有 evaluate，设置一次即可；若只想给单次调用限时，使用 `withTimeout` 并在捕获 `TimeoutCancellationException` 后继续复用实例。
6. **内存限制行为**：触发的是 `QuickJsException` 而非 `QuickJsInterruptedException`；若脚本里主动捕获 JS 异常，OOM 可能以 JS `InternalError` 形式暴露，需要在宿主层确保最终抛出并被捕获，避免逃逸到主线程导致崩溃。
7. **未验证项**：未做多实例并发压力、长时间运行稳定性、JS 与宿主互调的大数据量吞吐测试；这些属于后续 T50/T52 的工程验证范围。
8. **Zipline**：按验证文档规则未触发备选方案验证。

## 5. 复现方式

```bash
# 1) 构建（需要 JDK 21；仓库默认 java 若高于 21 请显式指定 JAVA_HOME）
JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew \
  :spikes:quickjs-demo:assembleWithQjsRelease \
  :spikes:quickjs-demo:assembleBaselineRelease

# 2) 安装并启动真机 demo（withQjs）
adb install -r spikes/quickjs-demo/build/outputs/apk/withQjs/release/quickjs-demo-withQjs-release.apk
adb shell am start -n com.scriptlite.spike.quickjs.withqjs/com.scriptlite.spike.quickjs.MainActivity

# 3) 拉取结果（真机外部私有目录）
adb pull /sdcard/Android/data/com.scriptlite.spike.quickjs.withqjs/files/spike-quickjs-result.json
```

Demo 启动后自动在后台线程顺序执行全部用例，结果同时显示在界面文本、写入 logcat（tag `SpikeQuickJS`）并保存为应用外部私有目录下的 `spike-quickjs-result.json`。比较 APK 体积时直接看 `withQjs/release` 与 `baseline/release` 两个 APK 的字节数即可。

### 关键源码位置

- `spikes/quickjs-demo/src/withQjs/kotlin/com/scriptlite/spike/quickjs/SpikeEngine.kt`：全部用例实现
- `spikes/quickjs-demo/src/main/kotlin/com/scriptlite/spike/quickjs/SpikeReport.kt`：结果模型与 JSON 输出
- `spikes/quickjs-demo/src/main/kotlin/com/scriptlite/spike/quickjs/MainActivity.kt`：Demo 入口
- `spikes/quickjs-demo/src/baseline/kotlin/com/scriptlite/spike/quickjs/SpikeEngine.kt`：baseline 体积对照空壳
