#!/usr/bin/env python3
""":app T53 真机验收脚本（沙箱与白名单：不暴露文件系统/网络）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T53.py docs/evidence/app-T53-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T53-manifest-check.txt
    docs/evidence/app-T53-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       ScriptDetailActivity exported=false、无 OpenCV/新依赖；core-script 引擎层白名单
       （ScriptApiWhitelist / defineFunction 校验 / sealSandbox）与 :app ScriptHost 白名单配置、
       脚本详情页封存调用存在；
    2. 首次启动隐私门禁 → 主界面；
    3. 未开启服务时（真实脚本详情页）验证引擎层沙箱不依赖系统权限：
       - 14 个公开白名单 API 全部以函数形式存在；
       - 危险全局（java/android/File/fetch/XMLHttpRequest/WebSocket/HttpURLConnection/Socket/
         require/readFile/Files 写入）访问/调用/写入均抛 SANDBOX_BLOCKED；
       - 内部桥 `__sl_*` 全局不可访问（访问/调用均抛 SANDBOX_BLOCKED）；
       - 未绑定 API 为 undefined、调用抛 ReferenceError（可观测）；eval/Function 绕行仍被拦截；
       - 标准 JS 能力与 log/普通白名单 API 仍可用（isConnected=false、capture 抛
         NOT_CONNECTED、screenSize=null，保持既有错误语义）；
    4. 经系统无障碍设置页开启服务后验证：
       - 白名单 API 正常可用：isConnected=true、log、screenSize（1264x2800）、capture、
         findColor、findNodes（viewId）行为保持；
       - 文件/网络尝试均失败可观测且无崩溃；模板名路径穿越（../、绝对路径、反斜杠）被拒绝
         （INVALID_ARGUMENT），模板只能由宿主按 templates/ 内文件名解析；
       - 沙箱全局拦截在连接后仍生效；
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
BUILD_TMP = "/tmp/opencode/t53-accept"

LOG_ID = f"{PKG}:id/script_detail_log"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "findNodes", "refreshNode", "isNodeStale",
    "click", "swipe", "longPress",
]

# 未连接阶段：验证白名单可用 + 非白名单/文件/网络/内部桥被引擎层拦截
SCRIPT_OFF = """function p(name, fn) {
  try {
    var v = fn();
    log(name + "=OK:" + String(v));
  } catch (e) {
    log(name + "=ERR:" + (e && e.message ? e.message : String(e)));
  }
}
log("conn=" + isConnected());
var pub = %(public_apis)s;
var missing = [];
for (var i = 0; i < pub.length; i++) {
  if (typeof globalThis[pub[i]] !== "function") missing.push(pub[i]);
}
log("pubCount=" + pub.length + " missing=" + missing.join(","));
p("blockedJava", function() { return globalThis.java; });
p("blockedAndroid", function() { return globalThis.android; });
p("blockedFile", function() { return new File("/data/data/%(pkg)s/files/scripts"); });
p("blockedFetch", function() { return fetch("http://127.0.0.1/"); });
p("blockedXhr", function() { return new XMLHttpRequest(); });
p("blockedWs", function() { return new WebSocket("ws://127.0.0.1/"); });
p("blockedHttp", function() { return new HttpURLConnection(); });
p("blockedSocket", function() { return new Socket(); });
p("blockedRequire", function() { return require("fs"); });
p("blockedReadFile", function() { return readFile("/etc/passwd"); });
p("blockedWriteAssign", function() { globalThis.Files = {}; return "assigned"; });
p("blockedEval", function() { return eval('globalThis.java'); });
p("blockedFunction", function() { return new Function('return globalThis["java"]')(); });
p("internalLog", function() { return globalThis.__sl_log; });
p("internalCall", function() { return globalThis.__sl_log("x"); });
p("internalNodes", function() { return globalThis.__sl_findNodes; });
p("internalCapture", function() { return globalThis.__sl_capture; });
p("unboundType", function() { return typeof noSuchApi; });
p("unboundCall", function() { return noSuchApi(); });
p("unboundWindow", function() { return typeof window; });
p("captureOff", function() { return capture(); });
p("screenSizeOff", function() { return JSON.stringify(screenSize()); });
p("formula", function() { return 1 + 2; });
log("doneOff=1");
"""

# 已连接阶段：验证白名单 API 行为保持 + 模板路径穿越被拒 + 沙箱持续生效
SCRIPT_ON = """function p(name, fn) {
  try {
    var v = fn();
    log(name + "=OK:" + String(v));
  } catch (e) {
    log(name + "=ERR:" + (e && e.message ? e.message : String(e)));
  }
}
log("conn=" + isConnected());
p("screenSize", function() {
  var s = screenSize();
  return s.width + "x" + s.height;
});
p("capture", function() {
  var c = capture();
  return typeof c.width === "number" && c.width > 0 && typeof c.height === "number" && c.height > 0;
});
p("findColor", function() {
  var c = findColor("#FFFFFF", {x: 0, y: 0, width: 2, height: 2});
  return c === null ? "null" : c.x + "," + c.y;
});
p("findNodes", function() {
  var r = findNodes({viewId: "%(log_id)s"});
  return r.nodes.length + " " + r.nodes[0].viewId;
});
p("findImageTraversal", function() {
  return findImage("../secret.png", {x: 0, y: 0, width: 10, height: 10});
});
p("findImageAbs", function() {
  return findImage("/etc/passwd", {x: 0, y: 0, width: 10, height: 10});
});
p("findImageBackslash", function() {
  return findImage("sub\\\\secret.png", {x: 0, y: 0, width: 10, height: 10});
});
p("findImageJsonTraversal", function() {
  return findImageJson("../secret.png", {x: 0, y: 0, width: 10, height: 10});
});
p("blockedJavaOn", function() { return globalThis.java; });
p("blockedFetchOn", function() { return fetch("http://127.0.0.1/"); });
p("internalBridgeOn", function() { return globalThis.__sl_findNodes; });
log("doneOn=1");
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
    adb("shell", "rm", "-f", f"{TMP_DIR}/t53-*", check=False)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    engine_src = open("core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt").read()
    sandbox_src = open("core-script/src/main/kotlin/com/scriptlite/script/ScriptSandbox.kt").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    gradle_text = (
        open("gradle/libs.versions.toml").read()
        + open("app/build.gradle.kts").read()
        + open("core-script/build.gradle.kts").read()
        + open("core-image/build.gradle.kts").read()
    )

    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("badging 无 INTERNET", not any("INTERNET" in p for p in perms), perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "core-script 引擎层白名单（ScriptApiWhitelist / defineFunction 校验 / sealSandbox）",
            "data class ScriptApiWhitelist" in sandbox_src
            and "fun sealSandbox(): ScriptSandboxReport" in engine_src
            and "whitelist.allowsBinding(name)" in engine_src
            and "SANDBOX_BLOCKED" in engine_src
            and "private val sealed = AtomicBoolean(false)" in engine_src,
            None,
        ),
        (
            "defineFunction 签名保持兼容",
            "fun defineFunction(name: String, binding: (Array<Any?>) -> Any?)" in engine_src,
            None,
        ),
        (
            "ScriptHost 声明公开 API 白名单（14 项）与内部绑定",
            "val API_WHITELIST: ScriptApiWhitelist = ScriptApiWhitelist(" in host_src
            and all(f'"{api}"' in host_src for api in PUBLIC_APIS)
            and "internalBindings = linkedSetOf(" in host_src,
            None,
        ),
        (
            "脚本详情页用白名单引擎并封存沙箱",
            "apiWhitelist = ScriptHost.API_WHITELIST" in detail_src
            and "engine.sealSandbox()" in detail_src
            and "host.bind(engine)" in detail_src,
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

    lines = ["== ScriptLite :app T53 Manifest / 沙箱白名单核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T53-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/沙箱核对存在失败项，见 docs/evidence/app-T53-manifest-check.txt"
    m3.step(
        f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、"
        "core-script 引擎层白名单/封箱接口、ScriptHost 14 项公开白名单、详情页封箱、无 OpenCV/新依赖"
    )
    return version


def write_seed(content, remote_name, subdir="scripts"):
    local = os.path.join(BUILD_TMP, remote_name)
    with open(local, "w") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/{remote_name}", check=True)
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{INTERNAL_FILES}/{subdir}/{remote_name}", check=True)


def run_script_and_read(script_name, expected_marker):
    """在详情页底部执行脚本并轮询状态/日志，避免固定长等待。"""
    nodes = m3.ui_nodes()
    btn = m3.find_text("执行脚本", nodes)
    assert btn, f"找不到执行按钮；文本={m3.texts(nodes)[:40]}"
    l, t, r, b = btn["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=0.4)
    status = None
    deadline = time.time() + 18.0
    while time.time() < deadline:
        time.sleep(0.5)
        nodes = m3.ui_nodes()
        status = next((n["text"] for n in nodes if n["text"].startswith("状态：")), None)
        log_text = next((n["text"] for n in nodes if n["text"].startswith("日志：")), None)
        if status and ("执行完成" in status or "执行失败" in status):
            if log_text and (expected_marker in log_text or "日志：-" == log_text.strip()):
                break
    assert status is not None, f"未读到状态文本；当前文本={m3.texts(nodes)[:20]}"
    nodes = m3.ui_nodes()
    log_text = next((n["text"] for n in nodes if n["text"].startswith("日志：")), None)
    assert log_text is not None, f"未读到日志文本；当前文本={m3.texts(nodes)[:20]}"
    lines = [ln for ln in log_text.split("\n") if ln.strip() and ln.strip() != "日志："]
    return status, lines


def parse_lines(logs):
    values = {}
    for ln in logs:
        if "=" in ln:
            key, value = ln.split("=", 1)
            values[key] = value
    return values


def main():
    global m3
    print("== :app T53 真机验收（沙箱与白名单：不暴露文件系统/网络）==", flush=True)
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

    # 未连接阶段要求服务处于关闭状态（pm clear 不会清掉 Settings.Secure 里的无障碍开关）
    if PKG in stageb.enabled_services():
        print("[settings] 检测到服务已开启，先关闭以保持初始状态", flush=True)
        stageb.toggle_service(LABEL, False)
    assert PKG not in stageb.enabled_services(), stageb.enabled_services()

    # ---------- 安装并清空数据（走隐私门禁） ----------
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
    m3.shot("app-T53-privacy.png")
    m3.step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

    nodes = None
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
    m3.shot("app-T53-home.png")
    m3.step("同意隐私说明后进入主界面：底部四页导航保留")

    # ---------- 2. 未开启服务：沙箱拦截 + 白名单 API 保持 ----------
    write_seed(SCRIPT_OFF % {"public_apis": json.dumps(PUBLIC_APIS), "pkg": PKG}, "t53-off.js")
    m3.open_script_detail("t53-off.js")
    status, logs = run_script_and_read("t53-off.js", "doneOff=1")
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T53-sandbox-off.png")
    m3.assert_logs(
        logs,
        {
            "连接状态可用": "conn=false",
            "14 个公开 API 均可见": f"pubCount={len(PUBLIC_APIS)} missing=",
            "标准 JS 可用": "formula=OK:3",
            "未绑定标识为 undefined": "unboundType=OK:undefined",
            "window 不存在": "unboundWindow=OK:undefined",
            "未连接 capture 抛 NOT_CONNECTED": "captureOff=ERR:NOT_CONNECTED:",
            "未连接 screenSize=null": "screenSizeOff=OK:null",
            "未绑定 API 调用报 ReferenceError 可观测": "unboundCall=ERR:'noSuchApi' is not defined",
        },
        {"脚本不应中途失败": "doneOff=BAD"},
    )
    values = parse_lines(logs)
    for key in (
        "blockedJava", "blockedAndroid", "blockedFile", "blockedFetch", "blockedXhr",
        "blockedWs", "blockedHttp", "blockedSocket", "blockedRequire", "blockedReadFile",
        "blockedWriteAssign", "blockedEval", "blockedFunction",
        "internalLog", "internalCall", "internalNodes", "internalCapture",
    ):
        value = values.get(key, "")
        assert value.startswith("ERR:SANDBOX_BLOCKED:"), f"{key} 未被沙箱拦截: {value}"
        assert "=" not in value.split("=", 1)[0], value

    m3.assert_logs(
        logs,
        {
            "java 拦截": "blockedJava=ERR:SANDBOX_BLOCKED:",
            "android 拦截": "blockedAndroid=ERR:SANDBOX_BLOCKED:",
            "File 拦截": "blockedFile=ERR:SANDBOX_BLOCKED:",
            "fetch 网络拦截": "blockedFetch=ERR:SANDBOX_BLOCKED:",
            "XMLHttpRequest 拦截": "blockedXhr=ERR:SANDBOX_BLOCKED:",
            "WebSocket 拦截": "blockedWs=ERR:SANDBOX_BLOCKED:",
            "HttpURLConnection 拦截": "blockedHttp=ERR:SANDBOX_BLOCKED:",
            "Socket 拦截": "blockedSocket=ERR:SANDBOX_BLOCKED:",
            "require 文件/模块拦截": "blockedRequire=ERR:SANDBOX_BLOCKED:",
            "readFile 拦截": "blockedReadFile=ERR:SANDBOX_BLOCKED:",
            "写入 Files 全局被拒": "blockedWriteAssign=ERR:SANDBOX_BLOCKED:",
            "eval 绕行仍被拦截": "blockedEval=ERR:SANDBOX_BLOCKED:",
            "Function 绕行仍被拦截": "blockedFunction=ERR:SANDBOX_BLOCKED:",
            "内部桥 __sl_log 不可读": "internalLog=ERR:SANDBOX_BLOCKED:",
            "内部桥 __sl_log 不可调用": "internalCall=ERR:SANDBOX_BLOCKED:",
            "内部桥 __sl_findNodes 不可读": "internalNodes=ERR:SANDBOX_BLOCKED:",
            "内部桥 __sl_capture 不可读": "internalCapture=ERR:SANDBOX_BLOCKED:",
        },
    )
    m3.step(
        "未开启服务：引擎层白名单生效，14 个公开 API 可见，非白名单全局/文件/网络/内部桥访问均抛 "
        "SANDBOX_BLOCKED 可观测，未绑定 API 报 ReferenceError，脚本不崩溃且既有 API 错误语义保持"
    )

    # ---------- 3. 经系统无障碍设置页开启服务 ----------
    enabled, _, _ = stageb.toggle_service(LABEL, True)
    assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
    m3.shot("app-T53-settings.png")
    m3.step("经系统无障碍设置页开启 ScriptLite")

    # ---------- 4. 已连接：白名单 API 行为保持 + 文件/网络拦截持续 + 模板路径穿越拒绝 ----------
    write_seed(SCRIPT_ON % {"log_id": LOG_ID}, "t53-on.js")
    m3.open_script_detail("t53-on.js")
    status, logs = run_script_and_read("t53-on.js", "doneOn=1")
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T53-sandbox-on.png")
    values = parse_lines(logs)
    assert values.get("conn") == "true", logs
    assert values.get("screenSize", "").startswith("OK:"), logs
    assert values.get("screenSize", "") == "OK:1264x2800", logs
    assert values.get("capture") == "OK:true", logs
    assert values.get("findColor", "").startswith("OK:"), logs
    assert values.get("findNodes") == f"OK:1 {LOG_ID}", logs
    for key in ("findImageTraversal", "findImageAbs", "findImageBackslash", "findImageJsonTraversal"):
        assert values.get(key, "").startswith("ERR:INVALID_ARGUMENT:"), f"{key} 未被拒绝: {values.get(key)}"
    for key in ("blockedJavaOn", "blockedFetchOn", "internalBridgeOn"):
        assert values.get(key, "").startswith("ERR:SANDBOX_BLOCKED:"), f"{key} 未被拦截: {values.get(key)}"

    m3.assert_logs(
        logs,
        {
            "连接后 isConnected=true": "conn=true",
            "screenSize 可用": "screenSize=OK:1264x2800",
            "capture 可用": "capture=OK:true",
            "findColor 可用": "findColor=OK:",
            "findNodes 可用": f"findNodes=OK:1 {LOG_ID}",
            "相对路径穿越被拒": "findImageTraversal=ERR:INVALID_ARGUMENT:",
            "绝对路径被拒": "findImageAbs=ERR:INVALID_ARGUMENT:",
            "反斜杠路径被拒": "findImageBackslash=ERR:INVALID_ARGUMENT:",
            "findImageJson 路径穿越被拒": "findImageJsonTraversal=ERR:INVALID_ARGUMENT:",
            "连接后 java 仍被拦截": "blockedJavaOn=ERR:SANDBOX_BLOCKED:",
            "连接后 fetch 仍被拦截": "blockedFetchOn=ERR:SANDBOX_BLOCKED:",
            "连接后内部桥仍被拦截": "internalBridgeOn=ERR:SANDBOX_BLOCKED:",
        },
    )
    m3.step(
        "开启服务后：白名单 API 正常可用（log/isConnected/screenSize 1264x2800/capture/findColor/"
        "findNodes 行为保持）；文件/网络与内部桥拦截持续；模板名 ../ 绝对路径 反斜杠均被拒 "
        "INVALID_ARGUMENT，无法读取 templates/ 之外路径"
    )

    # ---------- 5. 清理并恢复设备状态 ----------
    m3.scroll_to_top()
    enabled, _, _ = stageb.toggle_service(LABEL, False)
    assert f"{PKG}/" not in enabled and enabled.strip() in ("", "null"), enabled
    m3.shot("app-T53-after-cleanup-settings.png")

    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    m3.tap_text("脚本", wait=1.3, min_y=2500)
    m3.require_text("共 0 个脚本文件")
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.require_text("共 0 个模板文件")
    m3.tap_text("首页", wait=1.0, min_y=2500)
    m3.shot("app-T53-home-final.png")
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
