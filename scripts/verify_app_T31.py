#!/usr/bin/env python3
""":app T31 真机验收脚本（exists / waitExist：复用 T30 选择器与 T26 WaitEngine）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T31.py docs/evidence/app-T31-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T31-manifest-check.txt
    docs/evidence/app-T31-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       ScriptDetailActivity exported=false、core-a11y 正式 exists 接口、core-image WaitEngine 复用、
       core-script 边界未改动、无 OpenCV/新依赖、ScriptHost 公开 API 白名单同步；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 未开启服务：exists / waitExist 合法选择器均抛 NOT_CONNECTED；
    4. 开启服务后在真实脚本详情页验证：
       - exists 命中 true / 未命中 false（不抛 NODE_NOT_FOUND）；
       - 空选择器 EMPTY_SELECTOR、非法字段 INVALID_SELECTOR、非法 maxDepth/maxNodes INVALID_ARGUMENT；
       - findNodes 未命中仍抛 NODE_NOT_FOUND（与 exists=false / waitExist timeout null 可区分）；
       - waitExist 命中返回带句柄节点对象 + wait 统计（outcome=hit / pollCount / elapsedMs 等）；
       - waitExist 超时返回 null + wait 日志 outcome=timeout；pollMs 间隔生效；
       - 非法 timeoutMs/pollMs（负数/0/小数/字符串/null 选项）抛 INVALID_ARGUMENT；
       - 点击“停止脚本”后 waitExist 快速返回（远小于 timeoutMs），日志 outcome=stopped；
    5. 关闭服务并清理注入文件后恢复空态；已安装版本正确；logcat -b crash 无本应用 FATAL。
"""
import hashlib
import json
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
BUILD_TMP = "/tmp/opencode/t31-accept"

SCRIPT_OFF = """function p(name, fn) {
  try { log(name + "=OK:" + String(fn())); }
  catch (e) { log(name + "=ERR:" + (e && e.message ? e.message : String(e))); }
}
log("conn=" + isConnected());
log("api=" + (typeof exists) + " " + (typeof waitExist));
p("existsOff", function() { return exists({text:"执行脚本"}); });
p("waitOff", function() { return waitExist({text:"执行脚本"}, 200, 100); });
try { exists({}); log("emptyOff=BAD"); } catch (e) { log("emptyOffErr=" + e.message); }
log("doneOff=1");
"""

SCRIPT_ON = """function p(name, fn) {
  try { log(name + "=OK:" + String(fn())); }
  catch (e) { log(name + "=ERR:" + (e && e.message ? e.message : String(e))); }
}
log("conn=" + isConnected());
log("api=" + (typeof exists) + " " + (typeof waitExist));
log("existsHit=" + exists({text:"执行脚本"}));
log("existsMiss=" + exists({text:"不存在节点xyz"}));
log("existsAnd=" + exists({text:"执行脚本", clickable:true}));
p("emptyErr", function() { return exists({}); });
p("optsEmptyErr", function() { return exists({maxResults:5}); });
p("badStrErr", function() { return exists({text:""}); });
p("badBoolErr", function() { return exists({clickable:"true"}); });
p("badDepthErr", function() { return exists({text:"执行脚本", maxDepth:-1}); });
p("absentNodesErr", function() { return findNodes({text:"不存在节点xyz"}); });

var tHit = Date.now();
var w = waitExist({text:"执行脚本"}, 3000, 100);
log("waitHit=" + (w !== null) + " " + (w ? w.text : "") + " " + (w ? w.handleId : "") + " " + (Date.now() - tHit));
log("waitNode=" + (w ? ((typeof w.refresh) + " " + (typeof w.click) + " " + w.isStale()) : "null"));
log("waitStats=" + (w ? [w.wait.outcome, w.wait.hit, w.wait.timedOut, w.wait.stopped, w.wait.pollCount, w.wait.timeoutMs, w.wait.pollMs, String(w.wait.lastError)].join(" ") : "null"));
var w2 = waitExist({text:"执行脚本"}, {timeoutMs: 2000, pollMs: 100});
log("waitOpt=" + (w2 !== null) + " " + (w2 ? w2.wait.outcome : "null"));
p("waitEmptyErr", function() { return waitExist({}, 1000, 100); });
p("waitBadSelErr", function() { return waitExist({clickable:"true"}, 1000, 100); });
p("waitNegTimeout", function() { return waitExist({text:"执行脚本"}, -1, 100); });
p("waitZeroPoll", function() { return waitExist({text:"执行脚本"}, 100, 0); });
p("waitNegPoll", function() { return waitExist({text:"执行脚本"}, 100, -5); });
p("waitFracTimeout", function() { return waitExist({text:"执行脚本"}, 1.5, 100); });
p("waitStrTimeout", function() { return waitExist({text:"执行脚本"}, "100", 100); });
p("waitOptNullPoll", function() { return waitExist({text:"执行脚本"}, {timeoutMs:100, pollMs:null}); });
p("waitBadDepth", function() { return waitExist({text:"执行脚本", maxDepth:-1}, 1000, 100); });

var tT = Date.now();
var nT = waitExist({text:"不存在节点xyz"}, 400, 100);
log("timeout=" + (nT === null) + " " + (Date.now() - tT));
var tT2 = Date.now();
var nT2 = waitExist({text:"不存在节点xyz"}, 400, 300);
log("timeoutSlow=" + (nT2 === null) + " " + (Date.now() - tT2));
log("doneOn=1");
"""

SCRIPT_STOP = """log("stopExist=start");
var t0 = Date.now();
var r = waitExist({text:"不存在节点xyz"}, 8000, 100);
log("stopExist=after:" + (r === null ? "null" : "hit") + ":" + (Date.now() - t0));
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
    adb("shell", "rm", "-f", f"{TMP_DIR}/t31-*", check=False)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    engine_src = open("core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt").read()
    wait_path = "core-image/src/main/kotlin/com/scriptlite/image/WaitEngine.kt"
    wait_src = open(wait_path).read() if os.path.isfile(wait_path) else ""
    selector_path = "core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeSelector.kt"
    selector_src = open(selector_path).read() if os.path.isfile(selector_path) else ""
    a11y_state = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityServiceState.kt").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    gradle_text = (
        open("gradle/libs.versions.toml").read()
        + open("app/build.gradle.kts").read()
        + open("core-image/build.gradle.kts").read()
    )

    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("badging 无 INTERNET", not any("INTERNET" in p for p in perms), perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "core-a11y 提供正式 exists 接口（NodeExistsResult / AccessibilityNodeSelector.exists）",
            "sealed class NodeExistsResult" in selector_src
            and "fun exists(" in selector_src
            and "containsSelectorMatch" in selector_src
            and "EMPTY_SELECTOR" in a11y_state
            and "INVALID_SELECTOR" in a11y_state,
            selector_path,
        ),
        (
            "core-image WaitEngine 正式接口保留（T31 复用，不另写轮询）",
            "object WaitEngine" in wait_src
            and "fun <T : Any> waitFor(" in wait_src
            and "STOP_CHECK_SLICE_MS" in wait_src
            and "class WaitStats" in wait_src,
            wait_path,
        ),
        (
            "ScriptHost.waitExist 复用 WaitEngine.waitFor + Stop 信号",
            "WaitEngine.waitFor<Map<String, Any?>>(" in host_src
            and "stopRequested = { stopSignal() }" in host_src
            and "AccessibilityNodeSelector.exists(" in host_src
            and "NodeSelectorParser.parse(" in host_src,
            None,
        ),
        (
            "ScriptHost PRELUDE/白名单同步 exists、waitExist",
            "val API_WHITELIST: ScriptApiWhitelist = ScriptApiWhitelist(" in host_src
            and all(f'"{api}"' in host_src for api in ("exists", "waitExist"))
            and "__sl.exists = __sl_exists;" in host_src
            and "__sl.waitExist = __sl_waitExist;" in host_src
            and "globalThis.exists = function(selector)" in host_src
            and "globalThis.waitExist = function(selector, timeoutMs, pollMs)" in host_src
            and '"__sl_exists"' in host_src
            and '"__sl_waitExist"' in host_src,
            None,
        ),
        (
            "core-script 边界未改动（defineFunction 签名不变，isStopRequested 可供等待中断）",
            "fun defineFunction(name: String, binding: (Array<Any?>) -> Any?)" in engine_src
            and "val isStopRequested: Boolean" in engine_src,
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

    lines = ["== ScriptLite :app T31 Manifest / exists-waitExist 核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T31-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/版本核对存在失败项，见 docs/evidence/app-T31-manifest-check.txt"
    m3.step(
        f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、"
        "core-a11y exists 正式接口、ScriptHost 复用 WaitEngine 与 stop 信号、白名单同步、无新依赖"
    )
    return version


def write_seed(content, remote_name, subdir="scripts"):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, remote_name)
    with open(local, "w") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/{remote_name}", check=True)
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{INTERNAL_FILES}/{subdir}/{remote_name}", check=True)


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


def find_page_text(prefix, max_scrolls=16):
    m3.scroll_to_top()
    for _ in range(max_scrolls):
        nodes = m3.ui_nodes()
        found = next((n["text"] for n in nodes if n["text"].startswith(prefix)), None)
        if found is not None:
            return found
        m3.scroll_down(900)
    raise AssertionError(f"滚动页面未找到文本前缀 {prefix!r}; texts={m3.texts()[:20]}")


def run_script_and_read(wait_s=5.5):
    nodes = m3.ui_nodes()
    btn = m3.find_text("执行脚本", nodes)
    assert btn, f"找不到执行按钮；文本={m3.texts(nodes)[:40]}"
    l, t, r, b = btn["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=0.4)
    # 运行期间不能用 uiautomator（会临时解绑无障碍服务），静默等待完成后再读取。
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


def parse_wait_exist_line(line):
    m = re.match(
        r"^waitExist outcome=(\w+) pollCount=(\d+) elapsedMs=([0-9.]+) timeoutMs=(\d+) "
        r"pollMs=(\d+) lastError=(.*?)( handleId=\d+ text=.*)?$",
        line.strip(),
    )
    assert m, f"waitExist 日志格式不符: {line}"
    return {
        "outcome": m.group(1),
        "pollCount": int(m.group(2)),
        "elapsedMs": float(m.group(3)),
        "timeoutMs": int(m.group(4)),
        "pollMs": int(m.group(5)),
        "lastError": m.group(6),
        "node": (m.group(7) or "").strip(),
    }


def main():
    global m3
    print("== :app T31 真机验收（exists / waitExist）==", flush=True)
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
    m3.shot("app-T31-privacy.png")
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
    m3.shot("app-T31-home.png")
    m3.step("同意隐私说明后进入主界面：底部四页导航保留")

    # ---------- 2. 未开启服务失败路径 ----------
    write_seed(SCRIPT_OFF, "t31-off.js")
    m3.open_script_detail("t31-off.js")
    status, logs = run_script_and_read(wait_s=3.0)
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T31-off.png")
    m3.assert_logs(
        logs,
        {
            "公开 API 可见": "api=function function",
            "exists 未连接 NOT_CONNECTED": "existsOff=ERR:NOT_CONNECTED:",
            "waitExist 未连接 NOT_CONNECTED": "waitOff=ERR:NOT_CONNECTED:",
            "空选择器未连接先报 NOT_CONNECTED": "emptyOffErr=NOT_CONNECTED:",
        },
        {
            "exists 不应成功": "existsOff=OK",
            "waitExist 不应成功": "waitOff=OK",
            "空选择器不应成功": "emptyOff=BAD",
        },
    )
    m3.step("未开启服务：exists / waitExist 任意选择器均抛 NOT_CONNECTED（连接检查优先）")

    # ---------- 3. 经系统无障碍设置页开启服务 ----------
    enabled, _, _ = stageb.toggle_service(LABEL, True)
    assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
    m3.shot("app-T31-settings.png")
    m3.step("经系统无障碍设置页开启 ScriptLite")

    # ---------- 4. 已连接：exists / waitExist 主验证 ----------
    write_seed("// probe\n" * 10, "t31-main.js")
    m3.open_script_detail("t31-main.js")
    write_seed(SCRIPT_ON, "t31-main.js")
    m3.open_script_detail("t31-main.js")
    status, logs = run_script_and_read(wait_s=6.5)
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T31-main.png")

    m3.assert_logs(
        logs,
        {
            "公开 API 可见": "api=function function",
            "conn=true": "conn=true",
            "exists 命中 true": "existsHit=true",
            "exists 未命中 false": "existsMiss=false",
            "exists AND 命中 true": "existsAnd=true",
            "空选择器 EMPTY_SELECTOR": "emptyErr=ERR:EMPTY_SELECTOR:",
            "仅选项空选择器 EMPTY_SELECTOR": "optsEmptyErr=ERR:EMPTY_SELECTOR:",
            "非法字符串 INVALID_SELECTOR": "badStrErr=ERR:INVALID_SELECTOR:",
            "非法布尔 INVALID_SELECTOR": "badBoolErr=ERR:INVALID_SELECTOR:",
            "非法 maxDepth INVALID_ARGUMENT": "badDepthErr=ERR:INVALID_ARGUMENT:",
            "findNodes 未命中 NODE_NOT_FOUND": "absentNodesErr=ERR:NODE_NOT_FOUND:",
            "waitExist 命中节点": "waitHit=true 执行脚本 ",
            "waitExist 节点方法/未失效": "waitNode=function function false",
            "waitExist 命中统计": "waitStats=hit true false false ",
            "waitExist options 形式命中": "waitOpt=true hit",
            "waitExist 空选择器 EMPTY_SELECTOR": "waitEmptyErr=ERR:EMPTY_SELECTOR:",
            "waitExist 非法字段 INVALID_SELECTOR": "waitBadSelErr=ERR:INVALID_SELECTOR:",
            "waitExist 负超时 INVALID_ARGUMENT": "waitNegTimeout=ERR:INVALID_ARGUMENT:",
            "waitExist pollMs=0 INVALID_ARGUMENT": "waitZeroPoll=ERR:INVALID_ARGUMENT:",
            "waitExist 负 pollMs INVALID_ARGUMENT": "waitNegPoll=ERR:INVALID_ARGUMENT:",
            "waitExist 小数超时 INVALID_ARGUMENT": "waitFracTimeout=ERR:INVALID_ARGUMENT:",
            "waitExist 字符串超时 INVALID_ARGUMENT": "waitStrTimeout=ERR:INVALID_ARGUMENT:",
            "waitExist options null pollMs INVALID_ARGUMENT": "waitOptNullPoll=ERR:INVALID_ARGUMENT:",
            "waitExist 非法 maxDepth INVALID_ARGUMENT": "waitBadDepth=ERR:INVALID_ARGUMENT:",
            "waitExist 超时返回 null": "timeout=true ",
            "waitExist 慢轮询超时返回 null": "timeoutSlow=true ",
        },
        {
            "exists 不应抛错": "existsHit=ERR",
            "waitExist 不应抛错": "waitHit=ERR",
            "超时不应命中": "timeout=false",
            "慢轮询不应命中": "timeoutSlow=false",
            "脚本不应中途失败": "doneOn=BAD",
        },
    )
    values = parse_kv_logs(logs)
    assert "doneOn" in values and values["doneOn"] == "1", values.get("doneOn")
    for key in ("waitNegTimeout", "waitZeroPoll", "waitNegPoll", "waitFracTimeout", "waitStrTimeout", "waitOptNullPoll"):
        msg = values.get(key, "")
        assert "INVALID_ARGUMENT" in msg, (key, msg)
    assert "timeoutMs" in values.get("waitNegTimeout", "") or "timeoutMs" in values.get("waitFracTimeout", ""), logs
    assert "pollMs" in values.get("waitZeroPoll", "") or "pollMs" in values.get("waitNegPoll", ""), logs
    assert "timeoutMs" in values.get("waitOptNullPoll", "") or "pollMs" in values.get("waitOptNullPoll", ""), logs

    hit_line = values.get("waitHit", "").split()
    assert len(hit_line) >= 4 and hit_line[0] == "true" and hit_line[1] == "执行脚本", hit_line
    assert int(hit_line[2]) > 0, hit_line
    hit_ms = int(hit_line[3])
    assert 0 <= hit_ms < 2500, hit_ms
    stats_line = values.get("waitStats", "").split()
    assert len(stats_line) == 8, stats_line
    assert stats_line[0] == "hit" and stats_line[1] == "true" and stats_line[2] == "false" and stats_line[3] == "false", stats_line
    assert int(stats_line[4]) >= 1 and stats_line[5] == "3000" and stats_line[6] == "100" and stats_line[7] == "null", stats_line

    timeout_parts = values.get("timeout", "").split()
    assert timeout_parts[0] == "true", timeout_parts
    timeout_ms_observed = int(timeout_parts[1])
    assert timeout_ms_observed >= 350, timeout_ms_observed
    timeout_slow_parts = values.get("timeoutSlow", "").split()
    assert timeout_slow_parts[0] == "true", timeout_slow_parts
    timeout_slow_ms = int(timeout_slow_parts[1])
    assert timeout_slow_ms >= 350, timeout_slow_ms

    wait_lines = [parse_wait_exist_line(ln) for ln in logs if ln.startswith("waitExist ")]
    hit_lines = [w for w in wait_lines if w["outcome"] == "hit" and w["timeoutMs"] == 3000]
    assert hit_lines, wait_lines
    hit_w = hit_lines[0]
    assert hit_w["lastError"] == "none" and hit_w["pollMs"] == 100 and hit_w["pollCount"] >= 1, hit_w
    assert "text=执行脚本" in hit_w["node"], hit_w
    opt_lines = [w for w in wait_lines if w["outcome"] == "hit" and w["timeoutMs"] == 2000]
    assert opt_lines and opt_lines[0]["pollMs"] == 100, wait_lines
    timeout_lines = [w for w in wait_lines if w["outcome"] == "timeout" and w["timeoutMs"] == 400]
    assert len(timeout_lines) >= 2, wait_lines
    fast_t = next(w for w in timeout_lines if w["pollMs"] == 100)
    slow_t = next(w for w in timeout_lines if w["pollMs"] == 300)
    assert fast_t["lastError"] == "none" and slow_t["lastError"] == "none", timeout_lines
    assert fast_t["pollCount"] > slow_t["pollCount"], (fast_t, slow_t)
    assert fast_t["elapsedMs"] >= 380.0 and slow_t["elapsedMs"] >= 380.0, (fast_t, slow_t)

    m3.step(
        "exists 命中 true / 未命中 false（不抛 NODE_NOT_FOUND）；空选择器/非法字段/非法选项分别抛 "
        "EMPTY_SELECTOR/INVALID_SELECTOR/INVALID_ARGUMENT；findNodes 未命中仍抛 NODE_NOT_FOUND 可区分"
    )
    m3.step(
        f"waitExist 命中返回节点（handleId={hit_line[2]}，text=执行脚本，含 .refresh/.click/.isStale=false）"
        f"与 wait 统计 outcome=hit pollCount={hit_w['pollCount']}；options 对象形式同样命中"
    )
    m3.step(
        f"waitExist 超时返回 null：timeoutMs=400 观测耗时 {timeout_ms_observed}ms/{timeout_slow_ms}ms，"
        f"日志 outcome=timeout pollCount(pollMs=100)={fast_t['pollCount']} > pollCount(pollMs=300)={slow_t['pollCount']}，"
        "lastError=none；非法 timeoutMs/pollMs 全部抛 INVALID_ARGUMENT"
    )

    # ---------- 5. stop 打断 waitExist（真实点击“停止脚本”） ----------
    write_seed(SCRIPT_STOP, "t31-stop.js")
    m3.open_script_detail("t31-stop.js")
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
        f"点击停止后脚本未快速结束（timeoutMs=8000）: status={status} elapsed={stop_elapsed:.2f}s logs={stop_logs}"
    )
    assert stop_elapsed < 4.5, stop_elapsed
    m3.shot("app-T31-stop.png")
    m3.assert_logs(
        stop_logs,
        {"停止前已输出日志": "stopExist=start"},
        {"点击停止后不应命中": "stopExist=hit"},
    )
    stop_waits = [parse_wait_exist_line(ln) for ln in stop_logs if ln.startswith("waitExist ")]
    stopped = [w for w in stop_waits if w["outcome"] == "stopped"]
    assert stopped, f"缺少 waitExist stop 日志: {stop_logs}"
    sw = stopped[0]
    assert sw["timeoutMs"] == 8000 and sw["pollMs"] == 100 and sw["lastError"] == "none", sw
    assert sw["elapsedMs"] < 3500.0, sw
    m3.step(
        f"点击“停止脚本”后 waitExist 快速返回：{stop_elapsed:.2f}s 内结束（timeoutMs=8000），"
        f"日志 outcome=stopped pollCount={sw['pollCount']} elapsedMs={sw['elapsedMs']:.1f} 远小于超时"
    )

    # ---------- 6. 清理并恢复设备状态 ----------
    m3.scroll_to_top()
    enabled, _, _ = stageb.toggle_service(LABEL, False)
    assert f"{PKG}/" not in enabled and enabled.strip() in ("", "null"), enabled
    m3.shot("app-T31-after-cleanup-settings.png")

    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    m3.tap_text("脚本", wait=1.3, min_y=2500)
    m3.require_text("共 0 个脚本文件")
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.require_text("共 0 个模板文件")
    m3.tap_text("首页", wait=1.0, min_y=2500)
    m3.shot("app-T31-home-final.png")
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
