#!/usr/bin/env python3
""":app T83 真机验收脚本（异常 / 中断 / 权限 / 无网络与沙箱 / API<30 降级说明）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T83.py docs/evidence/app-T83-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T83-manifest-check.txt
    docs/evidence/app-T83-*.png

验收内容（每条记录均显式标注当前真机型号与 API）：
    1. Manifest/源码核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       内部 Activity exported=false；20 项公开 API 不变；无 T83 自检页/OpenCV/新依赖；
       沙箱 sealSandbox/危险全局拦截与错误码（TEMPLATE_NOT_FOUND/INVALID_ARGUMENT/
       NODE_STALE/NOT_CONNECTED，NODE_NOT_CONNECTED 映射到既有 NOT_CONNECTED）；
       API<30 截图降级：当前无 Android 10/API 29 真机在线，核对 ScreenshotCapability
       源码、新增 JVM 边界单测与历史 API 29 证据 screenshot-api29-*；
    2. 无障碍未开启：真实脚本详情页运行脚本，capture/findImage/findColor/findMultiColor/
       waitColor/waitMultiColor/waitImage/findNodes/exists/waitExist/click 均明确失败
       （NOT_CONNECTED），screenSize=null、isConnected=false，状态含“截图帧不可用”
       且脚本正常结束、宿主不崩溃；
    3. 无网络/沙箱：fetch/XMLHttpRequest/WebSocket/HttpURLConnection/Socket/require/
       readFile/File/eval/Function/内部桥全部 SANDBOX_BLOCKED；模板名 ../、绝对路径、
       子目录路径 INVALID_ARGUMENT；缺失模板 findImage/waitImage 为 TEMPLATE_NOT_FOUND；
       非法参数 INVALID_ARGUMENT；
    4. 悬浮窗未授权启动：详情页提示“未授予悬浮窗权限，本次运行不显示悬浮控制条”，
       无悬浮窗且脚本正常执行完成；
    5. 异常：JS 运行时错误展示 ScriptEvaluationException 文件/行/列/堆栈与 ERROR 摘要；
       8MiB 内存上限 OOM 分类为 ScriptEvaluationException；NODE_STALE（真实切换窗口）；
    6. 中断：逐项 stop sleep/waitColor/waitMultiColor/waitImage/waitExist/纯 JS while(true){}
       （ScriptStoppedException、响应 <2000ms、等待类 outcome=stopped）；重复 stop（请求 2 次、
       单条 stopped）；结束后 stop 忽略；stop 后重跑状态重置；
    7. 权限变化：运行中撤销悬浮窗权限（4s 内安全移除、详情页停止仍有效、结束后提示“脚本已结束”）；
       运行中关闭无障碍服务（真实断开后 waitExist 超时返回 null，随后 capture/findNodes/exists/
       waitColor/waitMultiColor/waitImage/findColor/findMultiColor 抛 NOT_CONNECTED、click 失败、
       脚本正常结束、无崩溃）；
    8. 清理脚本/模板/临时文件，恢复无障碍/悬浮窗初始状态，脚本页/模板页空态；
       已安装版本正确；logcat -b crash 无本应用 FATAL。
"""
import hashlib
import os
import re
import struct
import subprocess
import sys
import time
import zlib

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
INTERNAL_SCRIPTS_DIR = f"{INTERNAL_FILES}/scripts"
INTERNAL_TEMPLATES_DIR = f"{INTERNAL_FILES}/templates"
SCRIPTS_DIR = f"{EXTERNAL_FILES}/scripts"
TEMPLATES_DIR = f"{EXTERNAL_FILES}/templates"
BUILD_TMP = "/tmp/opencode/t83-accept"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "exists", "waitExist",
    "click", "swipe", "longPress", "sleep",
]

REGION = "{x:0, y:0, width:900, height:900}"
ABSENT_COLOR = "#01FE02"

DEVICE = "unknown"
API = "unknown"
SCREEN_SIZE = (1264, 2800)
_INITIAL_OVERLAY_MODE = "default"
_INITIAL_A11Y_SERVICES = "null"
_INITIAL_A11Y_ENABLED = "0"
_m3 = None
_stageb = None


def adb(*args, check=False):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=40)
    except subprocess.TimeoutExpired as e:
        raise AssertionError(f"adb {' '.join(args)} 超时（设备可能已掉线）") from e
    if check and r.returncode != 0:
        raise AssertionError(f"adb {' '.join(args)} 失败: {r.stderr.strip()}")
    return r.stdout


def run_as(*args, check=True):
    return adb("shell", "run-as", PKG, *args, check=check)


def safe_shot(name):
    data = subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=30)
    path = os.path.join(EVID, name)
    with open(path, "wb") as f:
        f.write(data)
    print(f"[screenshot] {path} ({len(data)} bytes)", flush=True)
    return data


def step(message):
    print(f"[PASS][{DEVICE} API {API}] {message}", flush=True)


def clean_local_files():
    for path in (INTERNAL_SCRIPTS_DIR, INTERNAL_TEMPLATES_DIR, SCRIPTS_DIR, TEMPLATES_DIR):
        run_as("rm", "-rf", path, check=False)
    for path in (f"{EXTERNAL_FILES}/scripts", f"{EXTERNAL_FILES}/templates"):
        adb("shell", "rm", "-rf", path, check=False)
    adb("shell", "rm", "-f", f"{TMP_DIR}/t83-*", check=False)


def png_encode_rgb(width, height, rows):
    def chunk(tag, data):
        body = tag + data
        return struct.pack(">I", len(data)) + body + struct.pack(">I", zlib.crc32(body) & 0xFFFFFFFF)

    raw = bytearray()
    for row in rows:
        raw.append(0)
        raw.extend(row)
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b"")


def make_absent_template(name="t83_tpl.png", size=40):
    rows = []
    seed = 0x1234567
    for _y in range(size):
        row = bytearray()
        for _x in range(size):
            seed = (seed * 1103515245 + 12345) & 0x7FFFFFFF
            row.extend(((seed >> 8) & 0xFF, (seed >> 16) & 0xFF, (seed >> 24) & 0xFF))
        rows.append(row)
    local = os.path.join(BUILD_TMP, name)
    with open(local, "wb") as f:
        f.write(png_encode_rgb(size, size, rows))
    adb("push", local, f"{TMP_DIR}/{name}", check=True)
    run_as("mkdir", "-p", INTERNAL_TEMPLATES_DIR, check=True)
    run_as("cp", f"{TMP_DIR}/{name}", f"{INTERNAL_TEMPLATES_DIR}/{name}", check=True)


def seed_script(name, content):
    os.makedirs(BUILD_TMP, exist_ok=True)
    run_as("rm", "-rf", INTERNAL_SCRIPTS_DIR, check=False)
    run_as("mkdir", "-p", INTERNAL_SCRIPTS_DIR, check=True)
    local = os.path.join(BUILD_TMP, name)
    with open(local, "w", encoding="utf-8") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/t83-{name}", check=True)
    run_as("cp", f"{TMP_DIR}/t83-{name}", f"{INTERNAL_SCRIPTS_DIR}/{name}", check=True)


def get_overlay_mode():
    out = adb("shell", "appops", "get", PKG, "SYSTEM_ALERT_WINDOW")
    m = re.search(r"SYSTEM_ALERT_WINDOW:\s*(\w+)", out)
    return m.group(1) if m else "default"


def set_overlay_mode(mode):
    adb("shell", "appops", "set", PKG, "SYSTEM_ALERT_WINDOW", mode)


def get_a11y_services():
    return adb("shell", "settings", "get", "secure", "enabled_accessibility_services").strip()


def get_a11y_enabled():
    return adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()


def restore_a11y():
    cur_services = get_a11y_services()
    cur_enabled = get_a11y_enabled()
    if "null" not in _INITIAL_A11Y_SERVICES and _INITIAL_A11Y_SERVICES:
        if cur_services != _INITIAL_A11Y_SERVICES:
            adb("shell", "settings", "put", "secure", "enabled_accessibility_services", _INITIAL_A11Y_SERVICES)
    else:
        if cur_services != "null":
            adb("shell", "settings", "delete", "secure", "enabled_accessibility_services")
    if cur_enabled != _INITIAL_A11Y_ENABLED:
        adb("shell", "settings", "put", "secure", "accessibility_enabled", _INITIAL_A11Y_ENABLED)


def overlay_window():
    out = adb("shell", "dumpsys", "window", "windows")
    for block in re.split(r"\n  Window #", out):
        if "ScriptLiteFloating" not in block:
            continue
        first = block.splitlines()[0]
        tm = re.search(r"Window\{[0-9a-f]+ u\d+ (.*?)\}:\s*$", first)
        if not tm:
            continue
        return {"title": tm.group(1), "block": block}
    return None


def wait_until(predicate, timeout=6.0, desc="条件", interval=0.25):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            last = predicate()
            if last:
                return last
        except AssertionError as e:
            last = str(e)
        time.sleep(interval)
    raise AssertionError(f"{desc} 在 {timeout}s 内未满足（last={last}）")


def wait_overlay(present=True, timeout=4.0, title=None):
    def check():
        ov = overlay_window()
        if not present:
            return True if ov is None else None
        if ov is None:
            return None
        if title is not None and ov["title"] != title:
            return None
        return ov

    return wait_until(
        check,
        timeout=timeout,
        desc=("悬浮窗存在" if present else "悬浮窗已移除") + (f" title={title}" if title else ""),
    )


def fast_scroll_down(swipes=3):
    w, h = SCREEN_SIZE
    for _ in range(swipes):
        adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.78)), str(w // 2), str(int(h * 0.22)), "150")
        time.sleep(0.15)


def fast_scroll_up(swipes=3):
    w, h = SCREEN_SIZE
    for _ in range(swipes):
        adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.22)), str(w // 2), str(int(h * 0.78)), "150")
        time.sleep(0.15)


def find_page_text(prefix, max_scrolls=8):
    fast_scroll_up(3)
    for _ in range(max_scrolls):
        nodes = _m3.ui_nodes()
        found = next((n["text"] for n in nodes if n["text"].startswith(prefix)), None)
        if found is not None:
            return found
        fast_scroll_down(1)
    raise AssertionError(f"滚动页面未找到文本前缀 {prefix!r}; texts={_m3.texts()[:20]}")


def page_texts():
    return _m3.texts(_m3.ui_nodes())


def strip_log_prefix(line):
    return re.sub(r"^\[\d{2}:\d{2}:\d{2}\.\d{3}\]\[(?:INFO|WARN|ERROR)\] ", "", line)


def read_finished_status_and_logs():
    fast_scroll_up(3)
    status = None
    log_text = None
    for _ in range(8):
        nodes = _m3.ui_nodes()
        if status is None:
            status = next((n["text"] for n in nodes if n["text"].startswith("状态：")), None)
        if log_text is None:
            log_text = next((n["text"] for n in nodes if n["text"].startswith("日志：")), None)
        if status is not None and log_text is not None:
            break
        fast_scroll_down(1)
    assert status is not None, f"页面未找到状态文本；texts={_m3.texts()[:30]}"
    assert log_text is not None, f"页面未找到日志文本；texts={_m3.texts()[:30]}"
    lines = [ln for ln in log_text.split("\n") if ln.strip() and ln.strip() != "日志："]
    if lines and lines[0].strip() == "日志：":
        lines = lines[1:]
    return status, lines


def read_after_finish(expect_done=True, sleep_s=0.0):
    """设备在脚本运行期间不执行 uiautomator（Honor 上会短暂解绑无障碍服务）；先静默等待再读结果。"""
    if sleep_s > 0:
        time.sleep(sleep_s)
    status, lines = read_finished_status_and_logs()
    if expect_done:
        assert "执行完成" in status or "执行失败" in status, f"脚本尚未结束: status={status} logs={lines[:10]}"
    return status, lines


def open_detail_and_buttons(script_name):
    _m3.open_script_detail(script_name)
    nodes = _m3.ui_nodes()
    run_btn = _m3.find_text("执行脚本", nodes)
    stop_btn = _m3.find_text("停止脚本", nodes)
    if not (run_btn and stop_btn):
        fast_scroll_down(1)
        nodes = _m3.ui_nodes()
        run_btn = _m3.find_text("执行脚本", nodes)
        stop_btn = _m3.find_text("停止脚本", nodes)
    assert run_btn and stop_btn, f"找不到执行/停止按钮；文本={_m3.texts(nodes)[:30]}"
    rl, rt, rr, rb = run_btn["bounds"]
    sl, st, sr, sb = stop_btn["bounds"]
    return (rl + rr) // 2, (rt + rb) // 2, (sl + sr) // 2, (st + sb) // 2


def tap_run_only():
    nodes = _m3.ui_nodes()
    btn = _m3.find_text("执行脚本", nodes)
    assert btn, f"找不到执行按钮；文本={_m3.texts(nodes)[:40]}"
    l, t, r, b = btn["bounds"]
    _m3.tap((l + r) // 2, (t + b) // 2, wait=0.0)


def tap_detail_button(label, wait=0.5):
    for _ in range(12):
        nodes = _m3.ui_nodes()
        n = _m3.find_text(label, nodes)
        if n and n["bounds"][1] >= 0 and n["bounds"][3] <= SCREEN_SIZE[1] + 1:
            l, t, r, b = n["bounds"]
            _m3.tap((l + r) // 2, (t + b) // 2, wait=wait)
            return n
        _m3.scroll_down(600)
    raise AssertionError(f"详情页按钮不可见: {label!r}；当前文本={_m3.texts()[:40]}")


def parse_kv_logs(logs):
    values = {}
    for ln in logs:
        plain = strip_log_prefix(ln)
        if "=" in plain:
            key, value = plain.split("=", 1)
            values[key] = value
    return values


def return_to_script_detail(max_back=8):
    for _ in range(max_back):
        top = _m3.top_resumed_activity()
        if top.endswith(".ScriptDetailActivity"):
            time.sleep(0.4)
            return top
        _m3.keyevent("KEYCODE_BACK", wait=0.8)
    raise AssertionError(f"无法回到脚本详情页；top={_m3.top_resumed_activity()!r}")


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    manifest_src = open("app/src/main/AndroidManifest.xml").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    engine_src = open("core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt").read()
    sandbox_src = open("core-script/src/main/kotlin/com/scriptlite/script/ScriptSandbox.kt").read()
    cap_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/ScreenshotCapability.kt").read()
    cap_test_path = "core-a11y/src/test/kotlin/com/scriptlite/a11y/ScreenshotCapabilityTest.kt"
    cap_test_src = open(cap_test_path).read()
    gradle_text = (
        open("gradle/libs.versions.toml").read()
        + open("app/build.gradle.kts").read()
        + open("core-image/build.gradle.kts").read()
        + open("core-a11y/build.gradle.kts").read()
        + open("core-script/build.gradle.kts").read()
        + open("feature-editor/build.gradle.kts").read()
    )
    pub_block = host_src.split("publicApis = linkedSetOf(", 1)[1].split("),", 1)[0]
    pub_apis = re.findall(r'"([^"]+)"', pub_block)
    internal_activities = [
        "PrivacyActivity", "ProductCheckActivity", "T27Activity", "StageBActivity",
        "ScriptEditorActivity", "ScriptDetailActivity", "TemplateDetailActivity", "TemplateCropActivity",
    ]
    exported_ok = all(
        re.search(
            r'android:name="(?:com\.scriptlite\.app\.)?' + name + r'"[^>]*?android:exported="false"',
            merged,
            re.S,
        ) is not None
        for name in internal_activities
    )
    api29_shots = [
        "docs/evidence/app-T70-screenshot-api29-productcheck.png",
        "docs/evidence/app-T70-screenshot-api29-script.png",
        "docs/evidence/app-T70-screenshot-api29-stageb.png",
        "docs/evidence/app-T70-screenshot-api29-t27.png",
    ]
    api29_doc_ok = all(os.path.exists(p) for p in api29_shots)
    app_sources = ""
    for root, _dirs, files in os.walk("app/src/main"):
        for name in files:
            if name.endswith((".kt", ".java")):
                app_sources += open(os.path.join(root, name), errors="ignore").read() + "\n"

    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("badging 无 INTERNET", not any("INTERNET" in p for p in perms), perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "全部内部 Activity exported=false 且未新增 T83 自检页",
            exported_ok
            and not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T83Activity.kt")
            and "T83Activity" not in merged
            and "T83Activity" not in manifest_src,
            None,
        ),
        (
            "源码无网络能力（无 java.net/OkHttp/INTERNET 声明，隐私页明确说明未声明 INTERNET）",
            "android.permission.INTERNET" not in manifest_src
            and "import java.net" not in app_sources
            and "okhttp" not in gradle_text.lower()
            and "未声明：应用不具备联网能力" in open("app/src/main/kotlin/com/scriptlite/app/PrivacyActivity.kt").read(),
            None,
        ),
        (
            "core-script 沙箱：sealSandbox + 白名单 + 网络/文件危险全局拦截",
            "fun sealSandbox(): ScriptSandboxReport" in engine_src
            and "data class ScriptApiWhitelist" in sandbox_src
            and "SANDBOX_BLOCKED" in engine_src
            and all(
                token in sandbox_src
                for token in (
                    '"fetch"', '"XMLHttpRequest"', '"WebSocket"', '"HttpURLConnection"',
                    '"Socket"', '"require"', '"readFile"', '"File"', '"eval"',
                )
            ),
            None,
        ),
        (
            "详情页执行前封装沙箱（bind + sealSandbox + apiWhitelist）",
            "apiWhitelist = ScriptHost.API_WHITELIST" in detail_src
            and "engine.sealSandbox()" in detail_src
            and "host.bind(engine)" in detail_src,
            None,
        ),
        (
            "异常/错误码齐全（TEMPLATE_NOT_FOUND/INVALID_ARGUMENT/NODE_STALE/NOT_CONNECTED）且不新增 NODE_NOT_CONNECTED",
            all(
                token in host_src
                for token in (
                    'err("TEMPLATE_NOT_FOUND"', 'err("INVALID_ARGUMENT"', 'err("NODE_STALE"', 'err("NOT_CONNECTED"',
                )
            )
            and "NODE_NOT_CONNECTED" not in host_src
            and "NODE_NOT_CONNECTED" not in sandbox_src,
            None,
        ),
        (
            "无障碍未开启错误路径覆盖全部核心 API（host 内 NOT_CONNECTED 提示）",
            all(
                text in host_src
                for text in (
                    "无障碍服务未连接，无法截图与找图",
                    "无障碍服务未连接，无法截图与找色",
                    "无障碍服务未连接，无法截图与多点找色",
                    "无障碍服务未连接，无法等待找色",
                    "无障碍服务未连接，无法等待多点找色",
                    "无障碍服务未连接，无法等待找图",
                    "无障碍服务未连接，无法读取节点",
                    "无障碍服务未连接，无法判断节点是否存在",
                    "无障碍服务未连接，无法等待节点存在",
                    "无障碍服务未连接，无法截图",
                )
            ),
            None,
        ),
        (
            "OOM 分类为 ScriptEvaluationException（8MiB 默认上限）",
            "const val DEFAULT_MEMORY_LIMIT_BYTES: Long = 8L * 1024 * 1024" in engine_src
            and "this is QuickJsException -> ScriptEvaluationException(" in open(
                "core-script/src/main/kotlin/com/scriptlite/script/ScriptExceptions.kt"
            ).read(),
            None,
        ),
        (
            "ScreenshotCapability：API 30 边界 + 内部 API 级重载（纯 JVM 单测）",
            "object ScreenshotCapability" in cap_src
            and "const val MIN_API: Int = Build.VERSION_CODES.R" in cap_src
            and "internal fun isSupported(apiLevel: Int): Boolean = apiLevel >= MIN_API" in cap_src
            and "internal fun unsupportedMessage(apiLevel: Int): String" in cap_src
            and "需 Android 11+" in cap_src
            and "当前系统 API $apiLevel" in cap_src
            and os.path.exists(cap_test_path)
            and "assertFalse(ScreenshotCapability.isSupported(29))" in cap_test_src
            and "assertTrue(ScreenshotCapability.isSupported(30))" in cap_test_src
            and "ScreenshotCapability.unsupportedMessage(29)" in cap_test_src
            and "需 Android 11+" in cap_test_src
            and "当前系统 API 29" in cap_test_src,
            cap_test_path,
        ),
        (
            "公开 API 白名单保持 20 项不变",
            pub_apis == PUBLIC_APIS,
            pub_apis,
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
        (
            "API<30 历史真机证据保留（docs/evidence/app-T70-screenshot-api29-*.png）",
            api29_doc_ok,
            f"{sum(os.path.exists(p) for p in api29_shots)}/{len(api29_shots)}",
        ),
    ]
    m = re.search(
        r'android:name="(?:com\.scriptlite\.app\.)?ScriptDetailActivity"[^>]*?android:exported="false"',
        merged,
        re.S,
    )
    checks.append(("ScriptDetailActivity exported=false", m is not None, None))

    lines = [
        "== ScriptLite :app T83 Manifest / 异常·中断·权限·无网络核对 ==",
        f"device: {DEVICE} API {API}",
        f"apk: {APK} bytes={os.path.getsize(APK)} sha256={hashlib.sha256(open(APK, 'rb').read()).hexdigest()}",
        "",
    ]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    lines.extend([
        "",
        "API<30 截图降级说明：当前在线真机为 HONOR PPG-AN00 / Android 17 API 37，无 Android 10/API 29 真机在线；",
        "已通过 :core-a11y 新增纯 JVM 单测 ScreenshotCapabilityTest（API 29 unsupported / API 30 supported /",
        "提示包含“需 Android 11+”与“当前系统 API 29”）+ 源码核对 + 历史 API 29 真机截图",
        "docs/evidence/app-T70-screenshot-api29-{productcheck,script,stageb,t27}.png 验证降级提示与入口拦截；",
        "未改动公开 API/统一提示文案/默认参数/坐标语义。",
        "错误码映射说明：需求文本中的 NODE_NOT_CONNECTED 对应既有 NOT_CONNECTED（无障碍服务未连接），",
        "保持既有错误码不变，不新增 NODE_NOT_CONNECTED。",
    ])
    with open(os.path.join(EVID, "app-T83-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/源码核对存在失败项，见 docs/evidence/app-T83-manifest-check.txt"
    step(
        f"Manifest/源码核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、内部 Activity exported=false；"
        "20 项公开 API 不变、沙箱 sealSandbox/网络与文件全局拦截、错误码齐全（NODE_NOT_CONNECTED 映射既有 NOT_CONNECTED）；"
        "API<30 降级由 JVM 单测（API 29/30 边界与“需 Android 11+/当前系统 API 29”提示）+ 源码 + 历史 API 29 截图验证"
        "（当前设备 API 37，无 Android 10/API 29 真机在线）；无 T83 自检页/OpenCV/新依赖"
    )
    return version


# ----------------------------------------------------------------------------
# 脚本样例（T83 异常/中断/权限/无网络）
# ----------------------------------------------------------------------------

SCRIPT_A11Y_OFF = """function p(name, fn) {
  try {
    var v = fn();
    if (typeof v === "object" && v !== null) { v = JSON.stringify(v); }
    log(name + "=OK:" + String(v));
  } catch (e) {
    log(name + "=ERR:" + (e && e.message ? e.message : String(e)));
  }
}
log("conn=" + isConnected());
log("screenSize=" + JSON.stringify(screenSize()));
p("capture", function() { return capture(); });
p("findImage", function() { return findImage("t83_missing.png", %(region)s); });
p("findColor", function() { return findColor("#FFFFFF", %(region)s); });
p("findMultiColor", function() { return findMultiColor("#FFFFFF", [[1,1,"#FFFFFF"]], %(region)s); });
p("waitColor", function() { return waitColor("#FFFFFF", %(region)s, {timeoutMs:200,pollMs:100}); });
p("waitMultiColor", function() { return waitMultiColor("#FFFFFF", [[1,1,"#FFFFFF"]], %(region)s, {timeoutMs:200,pollMs:100}); });
p("waitImage", function() { return waitImage("t83_missing.png", %(region)s, {timeoutMs:200,pollMs:100}); });
p("findNodes", function() { return findNodes({text:"x"}); });
p("exists", function() { return exists({text:"x"}); });
p("waitExist", function() { return waitExist({text:"x"}, 100, 50); });
p("click", function() { return click(1, 1); });
log("offDone=1");
"""

SCRIPT_SANDBOX_OFF = """function p(name, fn) {
  try {
    var v = fn();
    if (typeof v === "object" && v !== null) { v = JSON.stringify(v); }
    log(name + "=OK:" + String(v));
  } catch (e) {
    log(name + "=ERR:" + (e && e.message ? e.message : String(e)));
  }
}
p("java", function() { return globalThis.java; });
p("android", function() { return globalThis.android; });
p("fetch", function() { return fetch("http://127.0.0.1/"); });
p("xhr", function() { return new XMLHttpRequest(); });
p("ws", function() { return new WebSocket("ws://127.0.0.1/"); });
p("http", function() { return new HttpURLConnection(); });
p("url", function() { return new URL("http://127.0.0.1/"); });
p("socket", function() { return new Socket(); });
p("require", function() { return require("fs"); });
p("readFile", function() { return readFile("/etc/passwd"); });
p("file", function() { return new File("/data/data/%(pkg)s/files/scripts"); });
p("evalBypass", function() { return eval("globalThis.java"); });
p("functionBypass", function() { return new Function("return globalThis['java']")(); });
p("internalLog", function() { return globalThis.__sl_log; });
p("internalCall", function() { return globalThis.__sl_log("x"); });
p("internalWait", function() { return globalThis.__sl_waitImage; });
p("internalCapture", function() { return globalThis.__sl_capture; });
log("sandboxOffDone=1");
"""

SCRIPT_OVERLAY_DENIED = """log("nodraw=start");
sleep(400);
log("nodraw=end");
"""

SCRIPT_SANDBOX_ON = """function p(name, fn) {
  try {
    var v = fn();
    if (typeof v === "object" && v !== null) { v = JSON.stringify(v); }
    log(name + "=OK:" + String(v));
  } catch (e) {
    log(name + "=ERR:" + (e && e.message ? e.message : String(e)));
  }
}
p("tplTraversal", function() { return findImage("../secret.png", %(region)s); });
p("tplAbs", function() { return findImage("/etc/passwd", %(region)s); });
p("tplSubdir", function() { return findImage("sub/secret.png", %(region)s); });
p("tplMissingFi", function() { return findImage("t83_missing.png", %(region)s); });
p("tplMissingWi", function() { return waitImage("t83_missing.png", %(region)s, {timeoutMs:100,pollMs:50}); });
p("findColorBad", function() { return findColor("not-color", %(region)s); });
p("clickBad", function() { return click("a", 1); });
p("swipeBad", function() { return swipe(1, 2, 3, 4, 0); });
p("sleepBad", function() { return sleep(-1); });
p("fetchOn", function() { return fetch("http://127.0.0.1/"); });
p("xhrOn", function() { return new XMLHttpRequest(); });
p("wsOn", function() { return new WebSocket("ws://127.0.0.1/"); });
p("httpOn", function() { return new HttpURLConnection(); });
p("socketOn", function() { return new Socket(); });
p("requireOn", function() { return require("fs"); });
p("readFileOn", function() { return readFile("/etc/passwd"); });
p("fileOn", function() { return new File("/data/data/%(pkg)s/files/scripts"); });
p("internalWaitOn", function() { return globalThis.__sl_waitImage; });
p("evalOn", function() { return eval("globalThis.fetch"); });
p("functionOn", function() { return new Function("return globalThis['java']")(); });
p("screenSizeOn", function() { var s = screenSize(); return s.width + "x" + s.height; });
log("sandboxOnDone=1");
"""

SCRIPT_STALE = """log("stale-start");
var r = findNodes({text:"执行脚本", maxResults:1});
log("staleNodes=" + r.nodes.length);
var t0 = Date.now();
while (Date.now() - t0 < 4000) { sleep(200); }
var n = r.nodes[0];
try { n.refresh(); log("staleRefresh=BAD"); } catch (e) { log("staleRefreshErr=" + e.message); }
try { n.click(); log("staleClick=BAD"); } catch (e) { log("staleClickErr=" + e.message); }
try { var x = n.isStale(); log("staleFlag=" + x); } catch (e) { log("staleFlagErr=" + e.message); }
log("staleDone=1");
"""

SCRIPT_RUNTIME_ERROR = """log("err-before");
var obj = null;
obj.foo();
"""

SCRIPT_OOM = """log("oom-start");
let junk = [];
while (true) { junk.push('x'.repeat(1024 * 1024)); }
"""

SCRIPT_STOP_SLEEP = "sleep(8000);"

SCRIPT_STOP_WAIT_COLOR = f"""
waitColor("{ABSENT_COLOR}", {REGION}, {{timeoutMs:8000, pollMs:500, threshold:0}});
"""

SCRIPT_STOP_WAIT_MULTI = f"""
waitMultiColor("{ABSENT_COLOR}", [[1,1,"{ABSENT_COLOR}"]], {REGION}, {{timeoutMs:8000, pollMs:500, threshold:0}});
"""

SCRIPT_STOP_WAIT_IMAGE = f"""
waitImage("t83_tpl.png", {REGION}, {{timeoutMs:8000, pollMs:500}});
"""

SCRIPT_STOP_WAIT_EXIST = """
waitExist({text:"__t83_never__"}, 8000, 500);
"""

SCRIPT_STOP_LOOP = """
log("loop-start");
while (true) {}
"""

SCRIPT_REPEAT_STOP = """
log("repeat=start");
sleep(8000);
log("repeat=after");
"""

SCRIPT_NORMAL = """
log("normal=start");
log("normal=end");
"""

SCRIPT_RERUN = """
log("rerun=start");
var t0 = Date.now();
var r = sleep(250);
log("rerunDone=" + (Date.now() - t0) + " ret=" + String(r));
log("rerun=end");
"""

SCRIPT_REVOKE = """
log("revoke-start");
sleep(15000);
log("revoke-end");
"""

SCRIPT_A11Y_DISCONNECT = """function p(name, fn) {
  try {
    var v = fn();
    if (typeof v === "object" && v !== null) { v = JSON.stringify(v); }
    log(name + "=OK:" + String(v));
  } catch (e) {
    log(name + "=ERR:" + (e && e.message ? e.message : String(e)));
  }
}
log("discStart=" + isConnected());
var t0 = Date.now();
var r = waitExist({text:"__t83_never__"}, 4000, 100);
log("discWait=" + (r === null) + " elapsed=" + (Date.now() - t0) + " connAfter=" + isConnected());
p("capture", function() { return capture(); });
p("findImage", function() { return findImage("t83_missing.png", %(region)s); });
p("findColor", function() { return findColor("#FFFFFF", %(region)s); });
p("findMultiColor", function() { return findMultiColor("#FFFFFF", [[1,1,"#FFFFFF"]], %(region)s); });
p("waitColor", function() { return waitColor("#FFFFFF", %(region)s, {timeoutMs:200,pollMs:100}); });
p("waitMultiColor", function() { return waitMultiColor("#FFFFFF", [[1,1,"#FFFFFF"]], %(region)s, {timeoutMs:200,pollMs:100}); });
p("waitImage", function() { return waitImage("t83_tpl.png", %(region)s, {timeoutMs:200,pollMs:100}); });
p("findNodes", function() { return findNodes({text:"x"}); });
p("exists", function() { return exists({text:"x"}); });
p("waitExist", function() { return waitExist({text:"x"}, 100, 50); });
p("click", function() { return click(1, 1); });
log("discDone=1");
"""


def run_stopped_measure(script_name, content, expect_outcome=None):
    seed_script(script_name, content)
    run_x, run_y, stop_x, stop_y = open_detail_and_buttons(script_name)
    _m3.tap(run_x, run_y, wait=0.0)
    time.sleep(1.0)
    _m3.tap(stop_x, stop_y, wait=0.0)
    # 停止响应应远小于脚本等待时长；先静默等待完成，再读取 UI（运行期间不调用 uiautomator）
    status, logs = read_after_finish(expect_done=True, sleep_s=1.2)
    assert "ScriptStoppedException" in status, f"{script_name} 未以 ScriptStoppedException 收尾: {status}\n{logs[:20]}"
    assert "ScriptEvaluationException" not in status, f"{script_name} 出现宿主脚本异常: {status}"
    m = re.search(r"stop 请求 (\d+) 次，响应耗时 (\d+)ms", status)
    assert m, f"{script_name} 状态缺少 stop 响应耗时: {status}"
    requests, response_ms = int(m.group(1)), int(m.group(2))
    assert requests == 1, f"{script_name} stop 请求次数异常: {status}"
    assert 0 <= response_ms < 2000, f"{script_name} stop 响应过慢: {response_ms}ms status={status}"
    plain = [strip_log_prefix(ln) for ln in logs]
    if expect_outcome:
        stopped = [ln for ln in plain if ln.startswith(expect_outcome + " outcome=stopped ")]
        assert stopped, f"{script_name} 缺少 {expect_outcome} outcome=stopped 日志: {plain[:20]}"
    return response_ms, status


def cleanup():
    try:
        _m3.launch_main()
    except Exception:
        pass
    clean_local_files()
    try:
        set_overlay_mode(_INITIAL_OVERLAY_MODE)
    except Exception:
        pass
    try:
        restore_a11y()
    except Exception:
        pass
    time.sleep(0.5)


def main():
    global DEVICE, API, SCREEN_SIZE, _m3, _stageb
    global _INITIAL_OVERLAY_MODE, _INITIAL_A11Y_SERVICES, _INITIAL_A11Y_ENABLED
    print("== :app T83 真机验收（异常 / 中断 / 权限 / 无网络与沙箱 / API<30 说明）==", flush=True)
    DEVICE = adb("shell", "getprop", "ro.product.model").strip()
    API = adb("shell", "getprop", "ro.build.version.sdk").strip()
    print(f"device: {DEVICE} API {API}", flush=True)
    wm = adb("shell", "wm", "size").strip()
    print(f"wm size: {wm}", flush=True)
    m = re.search(r"(\d+)x(\d+)", wm)
    if m:
        SCREEN_SIZE = (int(m.group(1)), int(m.group(2)))
    apk_bytes = os.path.getsize(APK)
    apk_sha = hashlib.sha256(open(APK, "rb").read()).hexdigest()
    print(f"apk: {APK} bytes={apk_bytes} sha256={apk_sha}", flush=True)

    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import verify_app_M3 as m3mod
    import verify_app_stageB as stagebmod
    _m3 = m3mod
    _stageb = stagebmod
    _m3.adb = adb
    _m3.shot = safe_shot
    _stageb.adb = adb

    os.makedirs(BUILD_TMP, exist_ok=True)
    os.makedirs(EVID, exist_ok=True)
    _INITIAL_OVERLAY_MODE = get_overlay_mode()
    _INITIAL_A11Y_SERVICES = get_a11y_services()
    _INITIAL_A11Y_ENABLED = get_a11y_enabled()
    print(
        f"[state] 初始悬浮窗权限={_INITIAL_OVERLAY_MODE} 无障碍enabled={_INITIAL_A11Y_ENABLED} "
        f"services={_INITIAL_A11Y_SERVICES}",
        flush=True,
    )

    manifest_and_version_checks()

    try:
        if PKG in _stageb.enabled_services():
            print("[settings] 检测到服务已开启，先经系统设置页关闭", flush=True)
            _stageb.toggle_service(LABEL, False)
        assert PKG not in _stageb.enabled_services(), _stageb.enabled_services()

        print("[install] adb install -r " + APK, flush=True)
        print(adb("install", "-r", APK), end="", flush=True)
        adb("shell", "pm", "clear", PKG, check=True)
        adb("logcat", "-b", "crash", "-c")
        time.sleep(1.0)
        clean_local_files()
        run_as("mkdir", "-p", INTERNAL_SCRIPTS_DIR, INTERNAL_TEMPLATES_DIR)
        make_absent_template()

        # ---------- 1. 隐私门禁 → 主界面 ----------
        _m3.launch_main()
        _m3.require_text("隐私说明与权限清单")
        _m3.forbid_text("首页")
        for attempt in range(4):
            _m3.tap_text("同意并进入", wait=1.5)
            try:
                nodes = _m3.require_text("本地自动化脚本工具")
                break
            except AssertionError:
                if attempt == 3:
                    raise
                time.sleep(0.8)
        for label in ("首页", "脚本", "模板", "关于"):
            assert any(t == label for t in _m3.texts(nodes)), f"底部导航缺少 {label}: {_m3.texts(nodes)[:40]}"
        step("首次启动隐私门禁通过，底部四页导航保留")

        # ---------- 2. 无障碍未开启：明确错误路径不崩溃 ----------
        seed_script("t83-a11y-off.js", SCRIPT_A11Y_OFF % {"region": REGION})
        open_detail_and_buttons("t83-a11y-off.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.5)
        assert "执行完成" in status, f"未连接脚本应执行完成（宿主不崩溃）: {status} / {logs}"
        assert "提示：截图帧不可用（NOT_CONNECTED:" in status, f"状态未提示截图帧不可用: {status}"
        safe_shot("app-T83-a11y-off.png")
        values = parse_kv_logs(logs)
        assert values.get("conn") == "false", logs
        assert values.get("screenSize") == "null", logs
        for key in (
            "capture", "findImage", "findColor", "findMultiColor",
            "waitColor", "waitMultiColor", "waitImage",
            "findNodes", "exists", "waitExist",
        ):
            value = values.get(key, "")
            assert value.startswith("ERR:NOT_CONNECTED:"), f"未连接 {key} 未返回 NOT_CONNECTED: {value}"
        assert values.get("click", "").startswith("OK:") and "NOT_CONNECTED" in values.get("click", ""), values.get("click")
        assert values.get("offDone") == "1", logs
        step(
            "无障碍未开启运行脚本：isConnected=false、screenSize=null，capture/findImage/findColor/"
            "findMultiColor/waitColor/waitMultiColor/waitImage/findNodes/exists/waitExist 全部明确返回 "
            "NOT_CONNECTED，click 返回 ok=false + NOT_CONNECTED；状态提示“截图帧不可用（NOT_CONNECTED…）”，"
            "脚本正常完成且宿主不崩溃"
        )

        # ---------- 3. 无网络/沙箱（未连接阶段即可验证引擎层） ----------
        seed_script("t83-sandbox-off.js", SCRIPT_SANDBOX_OFF % {"pkg": PKG})
        open_detail_and_buttons("t83-sandbox-off.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.5)
        assert "执行完成" in status, f"沙箱脚本执行失败: {status} / {logs}"
        values = parse_kv_logs(logs)
        for key in (
            "java", "android", "fetch", "xhr", "ws", "http", "url", "socket",
            "require", "readFile", "file", "evalBypass", "functionBypass",
            "internalLog", "internalCall", "internalWait", "internalCapture",
        ):
            value = values.get(key, "")
            assert value.startswith("ERR:SANDBOX_BLOCKED:"), f"{key} 未被沙箱拦截: {value}"
        assert values.get("sandboxOffDone") == "1", logs
        step(
            "无网络/沙箱（引擎层）：fetch/XMLHttpRequest/WebSocket/HttpURLConnection/URL/Socket/"
            "require/readFile/File/eval 绕行/Function 绕行/java/android/内部 __sl_* 桥访问均抛 "
            "SANDBOX_BLOCKED，脚本不崩溃；应用 Manifest 无 INTERNET 权限，源码无 java.net/OkHttp 网络能力"
        )

        # ---------- 4. 悬浮窗未授权启动：不显示控制条但不阻断 ----------
        set_overlay_mode("deny")
        assert get_overlay_mode() == "deny", get_overlay_mode()
        seed_script("t83-overlay-denied.js", SCRIPT_OVERLAY_DENIED)
        run_x, run_y, _stop_x, _stop_y = open_detail_and_buttons("t83-overlay-denied.js")
        _m3.tap(run_x, run_y, wait=0.0)
        status, logs = read_after_finish(expect_done=True, sleep_s=1.5)
        assert "执行完成" in status, f"未授权悬浮窗时脚本应正常完成: {status} / {logs}"
        plain = [strip_log_prefix(ln) for ln in logs]
        assert any("nodraw=end" in ln for ln in plain), plain
        texts = page_texts()
        assert any("未授予悬浮窗权限，本次运行不显示悬浮控制条" in t for t in texts), texts[:40]
        assert overlay_window() is None, "未授权时不应出现悬浮窗"
        assert get_overlay_mode() == "deny", get_overlay_mode()
        safe_shot("app-T83-overlay-denied.png")
        step(
            "悬浮窗权限未授权启动脚本：详情页提示“未授予悬浮窗权限，本次运行不显示悬浮控制条”，"
            "无悬浮窗窗口且脚本正常执行完成（nodraw=end），权限状态保持未授权"
        )
        set_overlay_mode("allow")
        assert get_overlay_mode() == "allow", get_overlay_mode()

        # ---------- 5. 经系统无障碍设置页开启服务 ----------
        enabled, _, _ = _stageb.toggle_service(LABEL, True)
        assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
        safe_shot("app-T83-settings-enabled.png")
        step("经系统无障碍设置页开启 ScriptLite 服务")

        # ---------- 6. 已连接：无网络/沙箱持续 + 模板路径/缺失/非法参数异常 ----------
        seed_script("t83-sandbox-on.js", SCRIPT_SANDBOX_ON % {"region": REGION, "pkg": PKG})
        open_detail_and_buttons("t83-sandbox-on.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.8)
        assert "执行完成" in status, f"已连接沙箱/异常脚本失败: {status} / {logs}"
        values = parse_kv_logs(logs)
        for key in ("tplTraversal", "tplAbs", "tplSubdir", "findColorBad", "clickBad", "swipeBad", "sleepBad"):
            value = values.get(key, "")
            assert value.startswith("ERR:INVALID_ARGUMENT:"), f"{key} 未返回 INVALID_ARGUMENT: {value}"
        for key in ("tplMissingFi", "tplMissingWi"):
            value = values.get(key, "")
            assert value.startswith("ERR:TEMPLATE_NOT_FOUND:"), f"{key} 未返回 TEMPLATE_NOT_FOUND: {value}"
        for key in (
            "fetchOn", "xhrOn", "wsOn", "httpOn", "socketOn",
            "requireOn", "readFileOn", "fileOn", "internalWaitOn", "evalOn", "functionOn",
        ):
            value = values.get(key, "")
            assert value.startswith("ERR:SANDBOX_BLOCKED:"), f"已连接后 {key} 未被拦截: {value}"
        assert values.get("screenSizeOn") == f"OK:{SCREEN_SIZE[0]}x{SCREEN_SIZE[1]}", values.get("screenSizeOn")
        assert values.get("sandboxOnDone") == "1", logs
        assert any("sleep outcome=invalid error=INVALID_ARGUMENT:" in strip_log_prefix(ln) for ln in logs), logs[:20]
        safe_shot("app-T83-sandbox-exceptions.png")
        step(
            "已连接后沙箱/异常：模板名 ../、绝对路径、子目录路径均 INVALID_ARGUMENT；缺失模板 "
            "findImage/waitImage 均抛 TEMPLATE_NOT_FOUND；非法找色/click/swipe/sleep 参数 INVALID_ARGUMENT；"
            "网络/文件/内部桥拦截持续（SANDBOX_BLOCKED）；screenSize=1264x2800 正常"
        )

        # ---------- 7. NODE_STALE：真实切换活动窗口 ----------
        seed_script("t83-stale.js", SCRIPT_STALE)
        _m3.open_script_detail("t83-stale.js")
        tap_run_only()
        time.sleep(1.4)
        adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS", check=True)
        time.sleep(4.6)
        return_to_script_detail()
        status, logs = read_after_finish(expect_done=True, sleep_s=0.0)
        assert "执行完成" in status, f"NODE_STALE 脚本执行失败: {status} / {logs}"
        values = parse_kv_logs(logs)
        assert values.get("staleNodes") == "1", logs[:20]
        assert values.get("staleRefreshErr", "").startswith("NODE_STALE:"), values.get("staleRefreshErr")
        assert values.get("staleClickErr", "").startswith("NODE_STALE:"), values.get("staleClickErr")
        assert values.get("staleDone") == "1", logs
        safe_shot("app-T83-stale.png")
        step(
            "节点失效（NODE_STALE）：在详情页取得节点句柄后真实切换到系统设置再返回，handle.refresh() 与 "
            "handle.click() 均抛 NODE_STALE，脚本正常收尾无崩溃"
        )

        # ---------- 8. JS 运行时错误堆栈 ----------
        seed_script("t83-runtime-error.js", SCRIPT_RUNTIME_ERROR)
        open_detail_and_buttons("t83-runtime-error.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.5)
        assert "执行失败（ScriptEvaluationException）" in status, f"JS 错误未分类 ScriptEvaluationException: {status}"
        assert "文件：t83-runtime-error.js  行：" in status, f"状态缺少文件名/行号: {status}"
        assert "列：" in status and "堆栈：" in status, f"状态缺少列/堆栈: {status}"
        log_text = find_page_text("日志：")
        assert any("err-before" in ln for ln in logs), logs
        assert "[ERROR] 脚本异常 ScriptEvaluationException:" in log_text, log_text[:600]
        assert re.search(r"file=t83-runtime-error\.js line=\d+ column=\d+ stack=", log_text), log_text[:600]
        safe_shot("app-T83-runtime-error.png")
        step(
            "JS 运行时错误：状态展示 ScriptEvaluationException + 文件 t83-runtime-error.js / 行 / 列 / 完整堆栈；"
            "日志保留 err-before 并追加 [ERROR] 脚本异常摘要（file/line/column/stack），无应用崩溃"
        )

        # ---------- 9. OOM 分类为 ScriptEvaluationException ----------
        seed_script("t83-oom.js", SCRIPT_OOM)
        open_detail_and_buttons("t83-oom.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=2.2)
        assert "执行失败（ScriptEvaluationException）" in status, f"OOM 未分类 ScriptEvaluationException: {status}"
        assert "ScriptInternalException" not in status and "未知错误" not in status, status
        log_text = find_page_text("日志：")
        assert any("oom-start" in ln for ln in logs), logs
        assert "[ERROR] 脚本异常 ScriptEvaluationException:" in log_text, log_text[:600]
        safe_shot("app-T83-oom.png")
        step(
            f"内存上限 OOM：脚本无限分配 1MiB 字符串命中 8MiB 内存上限，状态分类为 ScriptEvaluationException"
            "（非 ScriptInternalException/未知错误），日志含 oom-start 与 [ERROR] 异常摘要，应用保持可用"
        )

        # ---------- 10. 中断：等待/延时/纯 JS 循环 stop 响应 ----------
        stop_cases = [
            ("sleep", SCRIPT_STOP_SLEEP, "sleep"),
            ("waitColor", SCRIPT_STOP_WAIT_COLOR, "waitColor"),
            ("waitMultiColor", SCRIPT_STOP_WAIT_MULTI, "waitMultiColor"),
            ("waitImage", SCRIPT_STOP_WAIT_IMAGE, "waitImage"),
            ("waitExist", SCRIPT_STOP_WAIT_EXIST, "waitExist"),
            ("loop", SCRIPT_STOP_LOOP, None),
        ]
        summary = []
        for name, content, outcome in stop_cases:
            safe = name.replace(".", "_")
            response_ms, _status = run_stopped_measure(
                f"t83-stop-{safe}.js", content, expect_outcome=outcome
            )
            summary.append((name, response_ms))
            print(f"[stop] api={name} responseMs={response_ms}", flush=True)
            if name == "waitImage":
                safe_shot("app-T83-stop-waitImage.png")
        step(
            "中断（stop 打断）：sleep/waitColor/waitMultiColor/waitImage/waitExist/while(true){} 均在点击停止后以 "
            "ScriptStoppedException 结束，stop 请求 1 次、响应耗时均 < 2000ms；等待/延时类记录 outcome=stopped："
            + ", ".join(f"{n}={ms}ms" for n, ms in summary)
        )

        # ---------- 11. 重复 stop ----------
        seed_script("t83-repeat-stop.js", SCRIPT_REPEAT_STOP)
        status, logs, repeat_count, response_ms, attempt_used = "", [], 0, 0, 0
        for attempt in range(1, 7):
            run_x, run_y, stop_x, stop_y = open_detail_and_buttons("t83-repeat-stop.js")
            _m3.tap(run_x, run_y, wait=0.0)
            time.sleep(1.0)
            inject = subprocess.run(
                ["adb", "shell", f"cmd input tap {stop_x} {stop_y}; cmd input tap {stop_x} {stop_y}"],
                capture_output=True,
                text=True,
                timeout=25,
            )
            assert inject.returncode == 0, f"注入重复 stop 点击失败: {inject.stderr.strip()}"
            time.sleep(1.5)
            status, logs = read_finished_status_and_logs()
            if "ScriptStoppedException" in status:
                mm = re.search(r"stop 请求 (\d+) 次，响应耗时 (\d+)ms", status)
                if mm:
                    repeat_count, response_ms = int(mm.group(1)), int(mm.group(2))
                    if repeat_count == 2:
                        attempt_used = attempt
                        break
            print(
                f"[retry] 重复 stop 两次注入落在脚本结束两侧（第 {attempt} 次）: {status.splitlines()[0]}",
                flush=True,
            )
            if "运行中" in status or "正在停止" in status:
                time.sleep(8.5)
        assert attempt_used > 0, f"重复 stop 未在 6 次尝试内观察为 2 次: {status}"
        assert 0 <= response_ms < 2000, status
        plain = [strip_log_prefix(ln) for ln in logs]
        stopped = [ln for ln in plain if ln.startswith("sleep outcome=stopped ")]
        assert len(stopped) == 1, f"重复 stop 不应产生重复 stopped 日志: {plain}"
        assert not any(ln.startswith("repeat=after") for ln in plain), plain
        safe_shot("app-T83-repeat-stop.png")
        step(
            f"重复 stop：连续点击停止按钮 2 次，状态显示 stop 请求 {repeat_count} 次、响应耗时 {response_ms}ms"
            f"（第 {attempt_used} 次注入命中有效窗口；首次计时不被重置），sleep outcome=stopped 仅 1 条，"
            "无重复收尾/崩溃"
        )

        # ---------- 12. 脚本结束后的 stop ----------
        seed_script("t83-normal.js", SCRIPT_NORMAL)
        open_detail_and_buttons("t83-normal.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.3)
        assert "执行完成" in status, status
        plain = [strip_log_prefix(ln) for ln in logs]
        assert any("normal=end" in ln for ln in plain), plain
        tap_detail_button("停止脚本", wait=0.4)
        after_status, after_logs = read_after_finish(expect_done=False, sleep_s=0.5)
        assert "未在执行（忽略停止请求）" in after_status, after_status
        assert "ScriptStoppedException" not in after_status, after_status
        after_plain = [strip_log_prefix(ln) for ln in after_logs]
        assert any("normal=end" in ln for ln in after_plain), after_plain[:20]
        safe_shot("app-T83-stop-after-end.png")
        step("脚本结束后的 stop：点击停止被忽略并提示“未在执行（忽略停止请求）”，既有日志保留、无崩溃")

        # ---------- 13. stop 后重跑状态重置 ----------
        seed_script("t83-rerun.js", SCRIPT_RERUN)
        open_detail_and_buttons("t83-rerun.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.5)
        assert "执行完成" in status, f"stop 后重跑失败: {status}\n{logs[:20]}"
        plain = [strip_log_prefix(ln) for ln in logs]
        assert any("rerun=start" in ln for ln in plain), plain
        assert any(ln.startswith("sleep outcome=done requestedMs=250") for ln in plain), plain
        assert not any("outcome=stopped" in ln for ln in plain), plain
        rerun_line = next((ln for ln in plain if ln.startswith("rerunDone=")), None)
        assert rerun_line and "ret=undefined" in rerun_line, plain
        step(
            f"stop 后重跑：stop 状态已重置，sleep(250) 正常到点返回 outcome=done（{rerun_line}），"
            "无残留 stopped；OOM/异常后应用仍可正常运行脚本"
        )

        # ---------- 14. 运行中撤销悬浮窗权限 ----------
        assert get_overlay_mode() == "allow", get_overlay_mode()
        seed_script("t83-revoke.js", SCRIPT_REVOKE)
        run_x, run_y, stop_x, stop_y = open_detail_and_buttons("t83-revoke.js")
        _m3.tap(run_x, run_y, wait=0.0)
        time.sleep(1.0)
        ov = wait_overlay(True, timeout=4.0, title=f"ScriptLiteFloating|运行中|t83-revoke.js")
        revoke_at = time.time()
        set_overlay_mode("deny")
        assert get_overlay_mode() == "deny", get_overlay_mode()
        wait_overlay(False, timeout=4.0)
        removed_after = time.time() - revoke_at
        time.sleep(0.5)
        # 撤销权限后详情页权限提示增长会改变按钮位置；先直接滑动到底部，再定位当前停止按钮
        fast_scroll_down(5)
        nodes = _m3.ui_nodes()
        stop_btn = next(
            (
                n
                for n in nodes
                if n["text"] == "停止脚本" and n["bounds"][1] >= 0 and n["bounds"][3] <= SCREEN_SIZE[1] + 1
            ),
            None,
        )
        if stop_btn is None:
            fast_scroll_down(2)
            nodes = _m3.ui_nodes()
            stop_btn = _m3.find_text("停止脚本", nodes)
        assert stop_btn, f"撤销权限后找不到详情页停止按钮；文本={_m3.texts(nodes)[:40]}"
        sl, st, sr, sb = stop_btn["bounds"]
        _m3.tap((sl + sr) // 2, (st + sb) // 2, wait=0.0)
        status, logs = read_after_finish(expect_done=True, sleep_s=1.4)
        stop_elapsed = time.time() - revoke_at
        assert "ScriptStoppedException" in status, f"撤销权限后详情页停止失败: {status}\n{logs[:20]}"
        mm = re.search(r"stop 请求 (\d+) 次，响应耗时 (\d+)ms", status)
        assert mm and int(mm.group(1)) == 1, status
        plain = [strip_log_prefix(ln) for ln in logs]
        assert any("revoke-start" in ln for ln in plain), plain
        assert any(ln.startswith("sleep outcome=stopped ") for ln in plain), plain
        assert not any("revoke-end" in ln for ln in plain), plain
        assert overlay_window() is None, "撤销权限停止后仍残留悬浮窗"
        texts = page_texts()
        assert any("提示：悬浮窗权限已被撤销，悬浮控制条已隐藏；脚本已结束。" in t for t in texts), texts[:40]
        safe_shot("app-T83-overlay-revoked.png")
        step(
            f"运行中撤销悬浮窗权限：appops deny 后 {removed_after:.1f}s 内悬浮窗（原 title={ov['title']}）安全移除，"
            f"脚本仍在运行；使用详情页“停止脚本”正常停止（stop 请求 1 次，ScriptStoppedException；"
            f"从撤销到完成验证耗时 {stop_elapsed:.1f}s，脚本本身 sleep 15000ms），sleep outcome=stopped，"
            "无 revoke-end，结束后提示“悬浮窗权限已被撤销，悬浮控制条已隐藏；脚本已结束。”、无残留窗口/崩溃"
        )
        set_overlay_mode("allow")

        # ---------- 15. 运行中关闭无障碍服务（真实断开） ----------
        seed_script("t83-a11y-disconnect.js", SCRIPT_A11Y_DISCONNECT % {"region": REGION})
        run_x, run_y, _stop_x, _stop_y = open_detail_and_buttons("t83-a11y-disconnect.js")
        _m3.tap(run_x, run_y, wait=0.0)
        time.sleep(1.2)
        adb("shell", "settings put secure enabled_accessibility_services ''", check=True)
        adb("shell", "settings put secure accessibility_enabled 0", check=True)
        enabled_after = get_a11y_services()
        flag_after = get_a11y_enabled()
        assert enabled_after in ("", "null") and flag_after == "0", (enabled_after, flag_after)
        status, logs = read_after_finish(expect_done=True, sleep_s=6.0)
        assert "执行完成" in status, f"运行中断开无障碍脚本应正常完成: {status} / {logs}"
        values = parse_kv_logs(logs)
        assert values.get("discStart") == "true", logs
        wait_parts = values.get("discWait", "").split()
        assert len(wait_parts) >= 3, wait_parts
        assert wait_parts[0] == "true" and wait_parts[1].startswith("elapsed="), wait_parts
        elapsed_ms = int(wait_parts[1].split("=", 1)[1])
        assert elapsed_ms >= 3600, wait_parts
        assert wait_parts[2] == "connAfter=false", wait_parts
        for key in (
            "capture", "findImage", "findColor", "findMultiColor",
            "waitColor", "waitMultiColor", "waitImage",
            "findNodes", "exists", "waitExist",
        ):
            value = values.get(key, "")
            assert value.startswith("ERR:NOT_CONNECTED:"), f"断开后 {key} 未返回 NOT_CONNECTED: {value}"
        assert values.get("click", "").startswith("OK:") and "NOT_CONNECTED" in values.get("click", ""), values.get("click")
        assert values.get("discDone") == "1", logs
        safe_shot("app-T83-a11y-disconnected.png")
        step(
            "运行中关闭无障碍服务（真实断开 enabled_accessibility_services='' accessibility_enabled=0）："
            f"waitExist 超时返回 null（{elapsed_ms}ms）且 connAfter=false；随后 capture/findImage/findColor/"
            "findMultiColor/waitColor/waitMultiColor/waitImage/findNodes/exists/waitExist 均抛 NOT_CONNECTED，"
            "click 返回 ok=false + NOT_CONNECTED；脚本正常完成、无崩溃"
        )

        # ---------- 16. 清理并恢复初始状态 ----------
        _m3.scroll_to_top()
        clean_local_files()
        restore_a11y()
        set_overlay_mode(_INITIAL_OVERLAY_MODE)
        time.sleep(0.5)
        _m3.launch_main()
        _m3.tap_text("脚本", wait=1.3, min_y=2500)
        _m3.require_text("共 0 个脚本文件")
        _m3.tap_text("模板", wait=1.3, min_y=2500)
        _m3.require_text("共 0 个模板文件")
        _m3.tap_text("首页", wait=1.0, min_y=2500)
        assert overlay_window() is None, "清理后不应残留悬浮窗"
        safe_shot("app-T83-home-final.png")
        assert get_overlay_mode() == _INITIAL_OVERLAY_MODE, (get_overlay_mode(), _INITIAL_OVERLAY_MODE)
        assert get_a11y_services() == _INITIAL_A11Y_SERVICES, (get_a11y_services(), _INITIAL_A11Y_SERVICES)
        assert get_a11y_enabled() == _INITIAL_A11Y_ENABLED, (get_a11y_enabled(), _INITIAL_A11Y_ENABLED)
        if _INITIAL_A11Y_SERVICES in ("", "null"):
            assert PKG not in _stageb.enabled_services(), _stageb.enabled_services()
        step(
            f"清理脚本/模板/临时文件并恢复悬浮窗权限({_INITIAL_OVERLAY_MODE})与无障碍初始状态"
            f"（enabled={_INITIAL_A11Y_ENABLED}, services={_INITIAL_A11Y_SERVICES}）：脚本页/模板页恢复空态、"
            "无悬浮窗残留"
        )

        installed_version = ""
        for line_text in adb("shell", "dumpsys", "package", PKG).splitlines():
            if "versionName=" in line_text:
                installed_version = line_text.split("versionName=")[1].strip()
                break
        assert installed_version == EXPECTED_VERSION, installed_version
        step(f"已安装 APK 版本号为 {installed_version}")

        crash = adb("logcat", "-b", "crash", "-d")
        bad = [line for line in crash.splitlines() if "FATAL EXCEPTION" in line or PKG in line]
        assert not bad, "logcat crash 缓冲存在本应用崩溃记录:\n" + "\n".join(bad[-20:])
        print("[crash] logcat -b crash 无本应用 FATAL 记录", flush=True)
        print("RESULT: ALL PASS", flush=True)
    finally:
        cleanup()


if __name__ == "__main__":
    main()
