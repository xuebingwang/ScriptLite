#!/usr/bin/env python3
""":app T42 真机验收脚本（可中断 sleep(ms)：复用 T26/T54 WaitEngine 50ms stop 检查点）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T42.py docs/evidence/app-T42-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T42-manifest-check.txt
    docs/evidence/app-T42-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       ScriptDetailActivity exported=false、core-image WaitEngine 正式 sleepInterruptible/validateSleepMs/
       MAX_SLEEP_MS 且 waitFor 与 sleep 共用同一 50ms 分片实现、ScriptHost 复用 WaitEngine 与 stop 信号且
       未另写 Thread.sleep、PRELUDE/绑定/公开 API 白名单同步 sleep、无自检页、无 OpenCV/新依赖；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 未开启无障碍服务：sleep 不依赖无障碍连接，正常到点返回且日志 outcome=done（不是 NOT_CONNECTED）；
    4. 开启服务后在真实脚本详情页验证：
       - sleep(0) 立即返回、正常 sleep(600) 到点返回且 JS 返回值 undefined（void）；
       - 缺失/null/字符串/负数/小数/布尔/NaN/Infinity/超过上限 3600000ms/1e15/对象全部抛
         INVALID_ARGUMENT（错误消息可观测），脚本继续执行；
       - 点击“停止脚本”打断 sleep(8000)：快速结束，日志 outcome=stopped，与 8000ms 请求时长对比；
       - 脚本结束后的行为：停止后的脚本不再产生延迟日志；再次执行脚本 stop 状态重置，sleep 正常到点返回；
    5. 关闭服务并清理注入文件后恢复空态；已安装版本正确；logcat -b crash 无本应用 FATAL。
"""
import hashlib
import os
import re
import subprocess
import sys
import time

PKG = "com.scriptlite.app"
APK = "app/build/outputs/apk/debug/app-debug.apk"
AAPT2 = "/home/laoban/Android/Sdk/build-tools/35.0.0/aapt2"
MERGED = "app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml"
EVID = "docs/evidence"
EXPECTED_VERSION = "0.2.0-alpha"
LABEL = "ScriptLite"

INTERNAL_FILES = f"/data/data/{PKG}/files"
EXTERNAL_FILES = f"/storage/emulated/0/Android/data/{PKG}/files"
TMP_DIR = "/data/local/tmp"
SCRIPTS_DIR = f"{INTERNAL_FILES}/scripts"
TEMPLATES_DIR = f"{INTERNAL_FILES}/templates"
BUILD_TMP = "/tmp/opencode/t42-accept"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "exists", "waitExist",
    "click", "swipe", "longPress", "sleep",
]

SCRIPT_OFF = """log("conn=" + isConnected());
log("api=" + (typeof sleep));
var t0 = Date.now();
var ret = sleep(220);
log("offSleep=" + (Date.now() - t0) + " ret=" + String(ret));
log("doneOff=1");
"""

SCRIPT_MAIN = """function p(name, fn) {
  try { log(name + "=OK:" + String(fn())); }
  catch (e) { log(name + "=ERR:" + (e && e.message ? e.message : String(e))); }
}
log("conn=" + isConnected());
log("api=" + (typeof sleep));
var ret0 = sleep(0);
log("zeroDone=ret:" + String(ret0));
var t0 = Date.now();
var ret1 = sleep(600);
log("sleepDone=" + (Date.now() - t0) + " ret=" + String(ret1));
p("missing", function() { return sleep(); });
p("nullArg", function() { return sleep(null); });
p("strArg", function() { return sleep("100"); });
p("neg", function() { return sleep(-1); });
p("frac", function() { return sleep(1.5); });
p("bool", function() { return sleep(true); });
p("nan", function() { return sleep(NaN); });
p("inf", function() { return sleep(Infinity); });
p("over", function() { return sleep(3600001); });
p("huge", function() { return sleep(1e15); });
p("obj", function() { return sleep({}); });
log("doneOn=1");
"""

SCRIPT_STOP = """log("stopStart=start");
var t0 = Date.now();
var r = sleep(8000);
log("stopAfter=" + (Date.now() - t0) + " ret=" + String(r));
"""

SCRIPT_AFTER_STOP = """log("afterStop=start");
var t0 = Date.now();
var r = sleep(250);
log("afterStopDone=" + (Date.now() - t0) + " ret=" + String(r));
log("afterStopEnd=1");
"""


def adb(*args, check=False):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    if check and r.returncode != 0:
        raise AssertionError(f"adb {' '.join(args)} 失败: {r.stderr.strip()}")
    return r.stdout


def run_as(*args, check=True):
    return adb("shell", "run-as", PKG, *args, check=check)


def clean_local_files():
    for path in (
        f"{INTERNAL_FILES}/scripts",
        f"{INTERNAL_FILES}/templates",
    ):
        run_as("rm", "-rf", path, check=False)
    for path in (
        f"{EXTERNAL_FILES}/scripts",
        f"{EXTERNAL_FILES}/templates",
    ):
        adb("shell", "rm", "-rf", path, check=False)
    adb("shell", "rm", "-f", f"{TMP_DIR}/t42-*", check=False)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    engine_src = open("core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt").read()
    wait_path = "core-image/src/main/kotlin/com/scriptlite/image/WaitEngine.kt"
    wait_src = open(wait_path).read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    ids_src = open("app/src/main/res/values/ids.xml").read()
    gradle_text = (
        open("gradle/libs.versions.toml").read()
        + open("app/build.gradle.kts").read()
        + open("core-image/build.gradle.kts").read()
    )
    pub_block = host_src.split("publicApis = linkedSetOf(", 1)[1].split("),", 1)[0]
    pub_apis = re.findall(r'"([^"]+)"', pub_block)

    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("badging 无 INTERNET", not any("INTERNET" in p for p in perms), perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "core-image WaitEngine 提供正式可中断 sleep 接口与参数校验",
            "const val MAX_SLEEP_MS: Long = 3_600_000L" in wait_src
            and "fun validateSleepMs(ms: Long)" in wait_src
            and "fun sleepInterruptible(ms: Long, stopRequested: () -> Boolean = { false }): Boolean" in wait_src
            and "validateSleepMs(ms)" in wait_src
            and "return sleepInterruptibly(millisToNanos(ms), stopRequested)" in wait_src,
            wait_path,
        ),
        (
            "WaitEngine sleep 与 waitFor 共用同一 50ms stop 分片实现（不另写睡眠/轮询）",
            "STOP_CHECK_SLICE_MS: Long = 50L" in wait_src
            and "sleepInterruptibly(sleepNanos, stopRequested)" in wait_src
            and "private fun sleepInterruptibly(durationNanos: Long, stopRequested: () -> Boolean): Boolean" in wait_src,
            None,
        ),
        (
            "ScriptHost.sleep 复用 WaitEngine.sleepInterruptible + stopSignal，未另写 Thread.sleep",
            "WaitEngine.sleepInterruptible(ms) { stopSignal() }" in host_src
            and "WaitEngine.validateSleepMs(value)" in host_src
            and 'parseWaitPositional(rawMs, "ms")' in host_src
            and "Thread.sleep" not in host_src
            and 'sleep outcome=$outcome requestedMs=' in host_src
            and "stopSignal = { false }" in host_src,
            None,
        ),
        (
            "ScriptHost PRELUDE/绑定/公开白名单同步 sleep（20 项公开 API）",
            "__sl.sleep = __sl_sleep;" in host_src
            and "globalThis.sleep = function(ms)" in host_src
            and "__slDecode(__sl.sleep(ms))" in host_src
            and 'engine.defineFunction("__sl_sleep")' in host_src
            and '"__sl_sleep"' in host_src
            and pub_apis == PUBLIC_APIS,
            pub_apis,
        ),
        (
            "ScriptDetailActivity 保留停止入口并调用 engine.stop()",
            "script_detail_stop" in detail_src
            and "private fun requestStop()" in detail_src
            and "engineRef?.stop()" in detail_src
            and "script_detail_stop" in ids_src,
            None,
        ),
        (
            "core-script 边界未改动（defineFunction 签名不变，isStopRequested 可供 sleep 检查）",
            "fun defineFunction(name: String, binding: (Array<Any?>) -> Any?)" in engine_src
            and "val isStopRequested: Boolean" in engine_src,
            None,
        ),
        (
            "无新增自检页面（无 T42Activity / 新 Activity 注入）",
            not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T42Activity.kt")
            and "T42Activity" not in merged,
            None,
        ),
        (
            "无 OpenCV / 新依赖（quickjs 仍为 1.1.4）",
            "opencv" not in gradle_text.lower() and 'quickjs = "1.1.4"' in gradle_text,
            None,
        ),
        (
            "app 复用既有 core 模块（未新增模块依赖）",
            all(
                f'project(":{mod}")' in open("app/build.gradle.kts").read()
                for mod in ("core-a11y", "core-image", "core-script", "feature-editor")
            ),
            None,
        ),
    ]
    m = re.search(
        r'android:name="(?:com\.scriptlite\.app\.)?ScriptDetailActivity"[^>]*?android:exported="false"',
        merged,
        re.S,
    )
    checks.append(("ScriptDetailActivity exported=false", m is not None, None))

    lines = ["== ScriptLite :app T42 Manifest / sleep 核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T42-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/版本核对存在失败项，见 docs/evidence/app-T42-manifest-check.txt"
    m3.step(
        f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、"
        "WaitEngine sleep 与 waitFor 共用 50ms stop 分片、ScriptHost 复用 WaitEngine/stop 信号、"
        "20 项公开白名单同步、无自检页/新依赖"
    )
    return version


def write_seed(content, remote_name, subdir="scripts"):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, remote_name)
    with open(local, "w") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/{remote_name}", check=True)
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{INTERNAL_FILES}/{subdir}/{remote_name}", check=True)


def find_page_text(prefix, max_scrolls=22):
    m3.scroll_to_top()
    for _ in range(max_scrolls):
        nodes = m3.ui_nodes()
        found = next((n["text"] for n in nodes if n["text"].startswith(prefix)), None)
        if found is not None:
            return found
        m3.scroll_down(900)
    raise AssertionError(f"滚动页面未找到文本前缀 {prefix!r}; texts={m3.texts()[:20]}")


def read_finished_status_and_logs():
    log_text = find_page_text("日志：")
    status = find_page_text("状态：")
    lines = [
        re.sub(r"^\[\d{2}:\d{2}:\d{2}\.\d{3}\]\[(?:INFO|WARN|ERROR)\] ", "", ln)
        for ln in log_text.split("\n")
        if ln.strip() and ln.strip() != "日志："
    ]
    if lines and lines[0].strip() == "日志：":
        lines = lines[1:]
    return status, lines


def run_script_and_read(wait_s=4.0):
    nodes = m3.ui_nodes()
    btn = m3.find_text("执行脚本", nodes)
    assert btn, f"找不到执行按钮；文本={m3.texts(nodes)[:40]}"
    l, t, r, b = btn["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=0.4)
    # 运行期间不使用 uiautomator，静默等待脚本完成后再读取状态/日志。
    time.sleep(wait_s)
    status, lines = read_finished_status_and_logs()
    assert "执行完成" in status or "执行失败" in status, f"脚本在 {wait_s}s 内未结束: status={status}"
    return status, lines


def parse_kv_logs(logs):
    values = {}
    for ln in logs:
        if "=" in ln:
            key, value = ln.split("=", 1)
            values[key] = value
    return values


def parse_sleep_line(line):
    m = re.match(
        r"^sleep outcome=(\w+) requestedMs=(\d+) elapsedMs=([0-9.]+)$",
        line.strip(),
    )
    if not m:
        return None
    return {
        "outcome": m.group(1),
        "requestedMs": int(m.group(2)),
        "elapsedMs": float(m.group(3)),
    }


def main():
    global m3
    print("== :app T42 真机验收（可中断 sleep(ms)）==", flush=True)
    device = adb("shell", "getprop", "ro.product.model").strip()
    api = adb("shell", "getprop", "ro.build.version.sdk").strip()
    print(f"device: {device} API {api}", flush=True)
    print(f"wm size: {adb('shell', 'wm', 'size').strip()}", flush=True)
    apk_bytes = os.path.getsize(APK)
    apk_sha = hashlib.sha256(open(APK, "rb").read()).hexdigest()
    print(f"apk: {APK} bytes={apk_bytes} sha256={apk_sha}", flush=True)

    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import verify_app_M3 as m3
    import verify_app_stageB as stageb

    os.makedirs(BUILD_TMP, exist_ok=True)
    manifest_and_version_checks()

    if PKG in stageb.enabled_services():
        print("[settings] 检测到服务已开启，先关闭以保持初始状态", flush=True)
        stageb.toggle_service(LABEL, False)
    assert PKG not in stageb.enabled_services(), stageb.enabled_services()

    print("[install] adb install -r " + APK, flush=True)
    print(adb("install", "-r", APK), end="", flush=True)
    adb("shell", "pm", "clear", PKG, check=True)
    time.sleep(1.0)
    clean_local_files()
    run_as("mkdir", "-p", SCRIPTS_DIR, TEMPLATES_DIR)

    # ---------- 1. 隐私门禁 → 主界面 ----------
    m3.launch_main()
    m3.require_text("隐私说明与权限清单")
    m3.forbid_text("首页")
    m3.shot("app-T42-privacy.png")
    m3.step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

    for attempt in range(4):
        m3.tap_text("同意并进入", wait=1.5)
        try:
            nodes = m3.require_text("本地自动化脚本工具")
            break
        except AssertionError:
            if attempt == 3:
                raise
            time.sleep(0.8)
    for label in ("首页", "脚本", "模板", "关于"):
        assert any(t == label for t in m3.texts(nodes)), f"底部导航缺少 {label}: {m3.texts(nodes)[:40]}"
    m3.shot("app-T42-home.png")
    m3.step("同意隐私说明后进入主界面：底部四页导航保留")

    # ---------- 2. 未开启服务：sleep 正常到点返回（不依赖无障碍连接） ----------
    write_seed(SCRIPT_OFF, "t42-off.js")
    m3.open_script_detail("t42-off.js")
    status, logs = run_script_and_read(wait_s=3.0)
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T42-off.png")
    m3.assert_logs(
        logs,
        {
            "公开 API 可见": "api=function",
            "未开启服务连接状态为 false": "conn=false",
            "sleep 未连接仍到点返回": "offSleep=",
            "sleep 返回 undefined": "ret=undefined",
            "脚本正常结束": "doneOff=1",
        },
        {
            "sleep 不应报 NOT_CONNECTED": "NOT_CONNECTED",
            "脚本不应中途失败": "doneOff=BAD",
        },
    )
    off_values = parse_kv_logs(logs)
    off_parts = off_values.get("offSleep", "").split()
    assert len(off_parts) >= 2 and off_parts[1] == "ret=undefined", off_parts
    off_ms = int(off_parts[0])
    assert 200 <= off_ms < 2000, off_ms
    off_sleep_lines = [parse_sleep_line(ln) for ln in logs if ln.startswith("sleep ")]
    off_done = [s for s in off_sleep_lines if s and s["outcome"] == "done" and s["requestedMs"] == 220]
    assert off_done and off_done[0]["elapsedMs"] >= 200.0, off_sleep_lines
    m3.step(
        f"未开启无障碍服务：sleep 不依赖连接，sleep(220) 正常到点返回（脚本观测 {off_ms}ms，"
        f"宿主日志 outcome=done elapsedMs={off_done[0]['elapsedMs']:.1f}）；返回值为 undefined"
    )

    # ---------- 3. 经系统无障碍设置页开启服务 ----------
    enabled, _, _ = stageb.toggle_service(LABEL, True)
    assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
    m3.shot("app-T42-settings.png")
    m3.step("经系统无障碍设置页开启 ScriptLite")

    # ---------- 4. 已连接：sleep 正常/边界/非法参数 ----------
    write_seed(SCRIPT_MAIN, "t42-main.js")
    m3.open_script_detail("t42-main.js")
    status, logs = run_script_and_read(wait_s=4.5)
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T42-main.png")

    invalid_keys = [
        "missing", "nullArg", "strArg", "neg", "frac", "bool",
        "nan", "inf", "over", "huge", "obj",
    ]
    expected = {
        "已连接": "conn=true",
        "公开 API 可见": "api=function",
        "sleep(0) 返回 undefined": "zeroDone=ret:undefined",
        "sleep(600) 返回 undefined": "ret=undefined",
        "脚本正常结束": "doneOn=1",
    }
    for key in invalid_keys:
        expected[f"{key} 抛 INVALID_ARGUMENT"] = f"{key}=ERR:INVALID_ARGUMENT:"
    forbidden = {
        "脚本不应中途失败": "doneOn=BAD",
        "sleep(0) 不应失败": "zeroDone=ret:ERR",
        "sleep(600) 不应失败": "sleepDone=ERR",
    }
    for key in invalid_keys:
        forbidden[f"{key} 不应成功"] = f"{key}=OK:"
    m3.assert_logs(logs, expected, forbidden)
    values = parse_kv_logs(logs)

    done_parts = values.get("sleepDone", "").split()
    assert len(done_parts) >= 2 and done_parts[1] == "ret=undefined", done_parts
    sleep_ms = int(done_parts[0])
    assert 580 <= sleep_ms < 2000, sleep_ms
    for key in invalid_keys:
        assert "INVALID_ARGUMENT" in values.get(key, ""), (key, values.get(key))
    assert "不能为负数" in values.get("neg", ""), values.get("neg")
    assert "不能超过 3600000ms" in values.get("over", ""), values.get("over")
    assert "不能超过 3600000ms" in values.get("huge", ""), values.get("huge")
    assert "ms 需要有限整数" in values.get("frac", ""), values.get("frac")
    assert "ms 需要有限整数" in values.get("strArg", ""), values.get("strArg")

    sleep_lines = [parse_sleep_line(ln) for ln in logs if ln.startswith("sleep ")]
    done_lines = [s for s in sleep_lines if s and s["outcome"] == "done"]
    zero_done = [s for s in done_lines if s["requestedMs"] == 0]
    normal_done = [s for s in done_lines if s["requestedMs"] == 600]
    assert zero_done and zero_done[0]["elapsedMs"] < 100.0, done_lines
    assert normal_done and normal_done[0]["elapsedMs"] >= 580.0, done_lines
    assert not any(s and s["outcome"] == "stopped" for s in sleep_lines), sleep_lines
    invalid_logs = [ln for ln in logs if ln.startswith("sleep outcome=invalid")]
    assert len(invalid_logs) == len(invalid_keys), invalid_logs
    assert all("error=INVALID_ARGUMENT:" in ln for ln in invalid_logs), invalid_logs

    m3.step(
        f"正常 sleep 到点返回：sleep(0) 立即返回（宿主 elapsedMs={zero_done[0]['elapsedMs']:.1f}）、"
        f"sleep(600) 脚本观测 {sleep_ms}ms（宿主 elapsedMs={normal_done[0]['elapsedMs']:.1f}），"
        "返回值均为 undefined（void）"
    )
    m3.step(
        "非法参数全部可观测：缺失/null/字符串/小数/布尔/NaN/Infinity/对象均 INVALID_ARGUMENT(ms 需要有限整数)，"
        "负数 -1 与超大值 3600001/1e15 明确拒绝（上限 3600000ms），错误不中断脚本"
    )

    # ---------- 5. stop 打断 sleep(8000)（真实点击“停止脚本”） ----------
    write_seed(SCRIPT_STOP, "t42-stop.js")
    m3.open_script_detail("t42-stop.js")
    for _ in range(4):
        m3.scroll_down(1600)
    nodes = m3.ui_nodes()
    run_btn = m3.find_text("执行脚本", nodes)
    stop_btn = m3.find_text("停止脚本", nodes)
    assert run_btn and stop_btn, f"详情页缺少执行/停止按钮；文本={m3.texts(nodes)[:40]}"
    rl, rt, rr, rb = run_btn["bounds"]
    sl, st, sr, sb = stop_btn["bounds"]
    run_x, run_y = (rl + rr) // 2, (rt + rb) // 2
    stop_x, stop_y = (sl + sr) // 2, (st + sb) // 2
    m3.tap(run_x, run_y, wait=0.0)
    time.sleep(0.9)
    m3.scroll_down(600)
    clicked_at = time.time()
    m3.tap(stop_x, stop_y, wait=0.0)
    time.sleep(1.6)
    stop_elapsed = time.time() - clicked_at
    status, stop_logs = read_finished_status_and_logs()
    assert "执行完成" in status or "ScriptStoppedException" in status, (
        f"点击停止后脚本未快速结束（请求 sleep 8000ms）: status={status} elapsed={stop_elapsed:.2f}s logs={stop_logs}"
    )
    assert stop_elapsed < 4.5, stop_elapsed
    m3.shot("app-T42-stop.png")
    m3.assert_logs(
        stop_logs,
        {"停止前已输出日志": "stopStart=start"},
        {"sleep(8000) 不应正常到点": "sleep outcome=done requestedMs=8000"},
    )
    stop_sleeps = [parse_sleep_line(ln) for ln in stop_logs if ln.startswith("sleep ")]
    stopped = [s for s in stop_sleeps if s and s["outcome"] == "stopped" and s["requestedMs"] == 8000]
    assert stopped, f"缺少 sleep stop 日志: {stop_logs}"
    sw = stopped[0]
    assert sw["elapsedMs"] < 3500.0, sw
    if any(ln.startswith("stopAfter=") for ln in stop_logs):
        after_line = next(ln for ln in stop_logs if ln.startswith("stopAfter="))
        after_parts = after_line.split("=", 1)[1].split()
        assert int(after_parts[0]) < 3500, after_line
        assert after_parts[1] == "ret=undefined", after_line
    stop_status, stop_logs_2 = read_finished_status_and_logs()
    assert stop_status == status and stop_logs_2 == stop_logs, (
        f"停止后脚本结束仍产生延迟输出: status1={status!r} status2={stop_status!r} "
        f"logs1={stop_logs} logs2={stop_logs_2}"
    )
    m3.step(
        f"点击“停止脚本”快速打断 sleep(8000)：请求 8000ms，宿主日志 outcome=stopped "
        f"elapsedMs={sw['elapsedMs']:.1f}（点击停止后 {stop_elapsed:.2f}s 内结束），"
        "远小于 8000ms；停止后不再产生延迟日志/后台输出"
    )

    # ---------- 6. 脚本结束后的行为：再次执行脚本，stop 状态重置且 sleep 正常 ----------
    write_seed(SCRIPT_AFTER_STOP, "t42-after-stop.js")
    m3.open_script_detail("t42-after-stop.js")
    status, aft_logs = run_script_and_read(wait_s=3.0)
    assert "执行完成" in status, f"停止后的下一次脚本执行失败: {status} / {aft_logs}"
    m3.shot("app-T42-after-stop.png")
    m3.assert_logs(
        aft_logs,
        {
            "再次执行已开始": "afterStop=start",
            "sleep 正常返回 undefined": "ret=undefined",
            "脚本正常结束": "afterStopEnd=1",
        },
        {
            "新脚本不应被旧 stop 打断": "outcome=stopped",
            "新脚本不应失败": "afterStopEnd=BAD",
        },
    )
    aft_values = parse_kv_logs(aft_logs)
    aft_parts = aft_values.get("afterStopDone", "").split()
    assert len(aft_parts) >= 2 and aft_parts[1] == "ret=undefined", aft_parts
    aft_ms = int(aft_parts[0])
    assert 230 <= aft_ms < 1500, aft_ms
    aft_done = [parse_sleep_line(ln) for ln in aft_logs if ln.startswith("sleep ")]
    aft_done = [s for s in aft_done if s and s["outcome"] == "done" and s["requestedMs"] == 250]
    assert aft_done and aft_done[0]["elapsedMs"] >= 230.0, aft_logs
    m3.step(
        f"脚本结束后的行为：停止的脚本已结束且无残留输出；再次执行新脚本时 stop 状态重置，"
        f"sleep(250) 正常到点返回（脚本观测 {aft_ms}ms，宿主 elapsedMs={aft_done[0]['elapsedMs']:.1f}）"
    )

    # ---------- 7. 清理并恢复设备状态 ----------
    m3.scroll_to_top()
    enabled, _, _ = stageb.toggle_service(LABEL, False)
    assert f"{PKG}/" not in enabled and enabled.strip() in ("", "null"), enabled
    m3.shot("app-T42-after-cleanup-settings.png")

    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    m3.tap_text("脚本", wait=1.3, min_y=2500)
    m3.require_text("共 0 个脚本文件")
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.require_text("共 0 个模板文件")
    m3.tap_text("首页", wait=1.0, min_y=2500)
    m3.shot("app-T42-home-final.png")
    m3.step("关闭服务并清理注入文件后：脚本页/模板页恢复空态，设备状态恢复初始")

    installed_version = ""
    for line_text in adb("shell", "dumpsys", "package", PKG).splitlines():
        if "versionName=" in line_text:
            installed_version = line_text.split("versionName=")[1].strip()
            break
    assert installed_version == EXPECTED_VERSION, installed_version
    m3.step(f"已安装 APK 版本号为 {installed_version}")

    crash = adb("logcat", "-b", "crash", "-d")
    bad = [line_text for line_text in crash.splitlines() if "FATAL EXCEPTION" in line_text or PKG in line_text]
    assert not bad, f"logcat crash 缓冲存在本应用崩溃记录: {bad[:10]}"
    print("[crash] logcat -b crash 无本应用 FATAL 记录", flush=True)

    print("RESULT: ALL PASS", flush=True)


if __name__ == "__main__":
    main()
