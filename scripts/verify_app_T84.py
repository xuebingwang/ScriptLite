#!/usr/bin/env python3
""":app T84 最终验收脚本（版本 0.4.0 / 25 项公开 API / T52 桥接补齐 / 回归收口）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T84.py docs/evidence/app-T84-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T84-manifest-check.txt
    docs/evidence/app-T84-*.png

验收内容（每条记录均显式标注当前真机型号与 API）：
    1. Manifest/源码核对：versionName=0.4.0 / versionCode=2、仅 SYSTEM_ALERT_WINDOW、
       无 INTERNET、内部 Activity exported=false；公开 API 扩为 25 项（新增 text/id/desc/
       className/stop）；T52 选择器链、节点 .exists()/.waitExist()、图色命中 .click()、
       __sl_stop 白名单与 findImageJson 0.4.x 兼容窗口说明；无自检页/OpenCV/新依赖；
       API<30 截图降级由 ScreenshotCapability JVM 边界单测 + 源码 + 历史 API 29 截图验证；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 无障碍未开启：新选择器 API（text/id/desc/className + .exists/.waitExist/.click/.setText）
       与 findNodes/exists/waitExist/findColor 均明确返回 NOT_CONNECTED，脚本正常收尾；
    4. 开启服务后在真实脚本详情页验证 T52：
       - 全局 text/id/desc/className 选择器与链式组合（.text/.id/.desc/.className）、
         .exists()/.waitExist()、传入 findNodes/exists/waitExist 的选择器对象；
       - 节点 .exists()/.waitExist()、不可编辑节点 .setText() 抛 NODE_NOT_EDITABLE；
       - 选择器未命中 .click()/.setText() 抛 NODE_NOT_FOUND；
    5. 图色命中结果 .click()：findImage/waitImage/findColor/waitColor/findMultiColor/
       waitMultiColor 六类命中对象均提供 .click() 且返回全局 click 手势结果；
       在详情页用“清空日志”按钮作为真实点击目标，逐项验证点击后日志被清空并继续输出；
    6. 普通 App 节点场景（系统设置）：desc 选择器 .waitExist/.click 返回、id 选择器 .click
       打开搜索、节点/选择器 .setText 触发搜索结果、链式 className 命中；旧 ScriptLite 节点
       在真实切换窗口后 .isStale()=true/.exists()=false/.waitExist() 超时返回 null/.click()
       抛 NODE_STALE；文本选择器不存在时 .click() 抛 NODE_NOT_FOUND；
    7. 全局 stop()：脚本内调用 stop() 立即以 ScriptStoppedException 收尾（日志含
       stop outcome=requested，stop 后代码不执行），宿主不崩溃；随后重跑脚本 stop 状态重置；
    8. 清理脚本/模板/临时文件，恢复无障碍/悬浮窗初始状态，脚本页/模板页空态；
       已安装版本 0.4.0；logcat -b crash 无本应用 FATAL。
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
EXPECTED_VERSION = "0.4.0"
EXPECTED_VERSION_CODE = "2"
LABEL = "ScriptLite"

INTERNAL_FILES = f"/data/data/{PKG}/files"
EXTERNAL_FILES = f"/storage/emulated/0/Android/data/{PKG}/files"
TMP_DIR = "/data/local/tmp"
INTERNAL_SCRIPTS_DIR = f"{INTERNAL_FILES}/scripts"
INTERNAL_TEMPLATES_DIR = f"{INTERNAL_FILES}/templates"
SCRIPTS_DIR = f"{EXTERNAL_FILES}/scripts"
TEMPLATES_DIR = f"{EXTERNAL_FILES}/templates"
BUILD_TMP = "/tmp/opencode/t84-accept"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "text", "id", "desc", "className",
    "exists", "waitExist",
    "click", "swipe", "longPress", "sleep", "stop",
]

DEVICE = "unknown"
API = "unknown"
SCREEN_SIZE = (1264, 2800)
_RUN_BTN_COORDS = None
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
    adb("shell", "rm", "-f", f"{TMP_DIR}/t84-*", check=False)


def seed_script(name, content):
    os.makedirs(BUILD_TMP, exist_ok=True)
    run_as("rm", "-rf", INTERNAL_SCRIPTS_DIR, check=False)
    run_as("mkdir", "-p", INTERNAL_SCRIPTS_DIR, check=True)
    local = os.path.join(BUILD_TMP, name)
    with open(local, "w", encoding="utf-8") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/t84-{name}", check=True)
    run_as("cp", f"{TMP_DIR}/t84-{name}", f"{INTERNAL_SCRIPTS_DIR}/{name}", check=True)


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
        if tm:
            return {"title": tm.group(1), "block": block}
    return None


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
    global _RUN_BTN_COORDS
    _RUN_BTN_COORDS = ((rl + rr) // 2, (rt + rb) // 2)
    return (rl + rr) // 2, (rt + rb) // 2, (sl + sr) // 2, (st + sb) // 2


def tap_run_only():
    global _RUN_BTN_COORDS
    if _RUN_BTN_COORDS is not None:
        x, y = _RUN_BTN_COORDS
        _RUN_BTN_COORDS = None
        _m3.tap(x, y, wait=0.0)
        return
    for _ in range(4):
        nodes = _m3.ui_nodes()
        btn = _m3.find_text("执行脚本", nodes)
        if btn:
            l, t, r, b = btn["bounds"]
            _m3.tap((l + r) // 2, (t + b) // 2, wait=0.0)
            return
        fast_scroll_down(1)
    raise AssertionError(f"找不到执行按钮；文本={_m3.texts()[:40]}")


def return_to_script_detail(max_back=8):
    for _ in range(max_back):
        top = _m3.top_resumed_activity()
        if top.endswith(".ScriptDetailActivity"):
            time.sleep(0.4)
            return top
        _m3.keyevent("KEYCODE_BACK", wait=0.8)
    raise AssertionError(f"无法回到脚本详情页；top={_m3.top_resumed_activity()!r}")


def parse_kv_logs(logs):
    values = {}
    for ln in logs:
        plain = strip_log_prefix(ln)
        if "=" in plain:
            key, value = plain.split("=", 1)
            values[key] = value
    return values


def strip_log_prefix(line):
    return re.sub(r"^\[\d{2}:\d{2}:\d{2}\.\d{3}\]\[(?:INFO|WARN|ERROR)\] ", "", line)


def find_visible_text(label, max_scrolls=8):
    for _ in range(max_scrolls):
        nodes = _m3.ui_nodes()
        n = next(
            (
                x
                for x in nodes
                if x["text"] == label and x["bounds"][1] >= 0 and x["bounds"][3] <= SCREEN_SIZE[1] + 1
            ),
            None,
        )
        if n is not None:
            return n
        fast_scroll_down(1)
    raise AssertionError(f"页面上找不到可见文本 {label!r}；texts={_m3.texts()[:40]}")


def make_clear_button_fixture():
    """在真实脚本详情页截屏，裁剪“清空日志”按钮作为 findImage/waitImage 模板，并采样按钮背景色。"""
    ensure = find_visible_text("清空日志")
    l, t, r, b = ensure["bounds"]
    shot = subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=30)
    with open(os.path.join(EVID, "app-T84-clear-button-source.png"), "wb") as f:
        f.write(shot)
    w, h, rows = _m3.png_decode(shot)
    x0, y0, x1, y1 = l + 16, t + 16, r - 16, b - 16
    assert 0 <= x0 < x1 <= w and 0 <= y0 < y1 <= h, (w, h, (l, t, r, b))
    crop = _m3.png_crop_encode(w, h, rows, (x0, y0, x1, y1))
    local = os.path.join(BUILD_TMP, "t84_clear.png")
    with open(local, "wb") as f:
        f.write(crop)
    adb("push", local, f"{TMP_DIR}/t84_clear.png", check=True)
    run_as("mkdir", "-p", INTERNAL_TEMPLATES_DIR, check=True)
    run_as("cp", f"{TMP_DIR}/t84_clear.png", f"{INTERNAL_TEMPLATES_DIR}/t84_clear.png", check=True)

    def pixel_hex(x, y):
        row = rows[y]
        r_, g_, b_ = row[x * 4], row[x * 4 + 1], row[x * 4 + 2]
        return f"#{r_:02X}{g_:02X}{b_:02X}"

    color_x, color_y = l + 16, (t + b) // 2
    color = pixel_hex(color_x, color_y)
    color2 = pixel_hex(color_x + 8, color_y)
    region = {"x": l + 10, "y": t + 10, "width": (r - l) - 20, "height": (b - t) - 20}
    assert region["width"] > 40 and region["height"] > 20, region
    print(
        f"[fixture] 清空日志按钮 bounds={(l, t, r, b)} template={x1 - x0}x{y1 - y0} "
        f"crop_sha256={hashlib.sha256(crop).hexdigest()} color={color}/{color2} region={region}",
        flush=True,
    )
    return region, color, color2


# ----------------------------------------------------------------------------
# 脚本样例
# ----------------------------------------------------------------------------

SCRIPT_OFF = """function p(name, fn) {
  try {
    var v = fn();
    if (typeof v === "object" && v !== null) { v = JSON.stringify(v); }
    log(name + "=OK:" + String(v));
  } catch (e) {
    log(name + "=ERR:" + (e && e.message ? e.message : String(e)));
  }
}
log("conn=" + isConnected());
log("apis=" + [typeof text, typeof id, typeof desc, typeof className, typeof stop].join(","));
p("selExists", function() { return text("x").exists(); });
p("selWait", function() { return text("x").waitExist(100, 50); });
p("selClick", function() { return text("x").click(); });
p("selSetText", function() { return text("x").setText("a"); });
p("idClick", function() { return id("x").click(); });
p("descExists", function() { return desc("x").exists(); });
p("classExists", function() { return className("x").exists(); });
p("findNodesSel", function() { return findNodes(text("x")); });
p("existsSel", function() { return exists(text("x")); });
p("waitSel", function() { return waitExist(id("x"), 100, 50); });
p("findColor", function() { return findColor("#FFFFFF", {x:0,y:0,width:100,height:100}); });
log("offDone=1");
"""

SCRIPT_MAIN = """function p(name, fn) {
  try {
    var v = fn();
    if (typeof v === "object" && v !== null) { v = JSON.stringify(v); }
    log(name + "=OK:" + String(v));
  } catch (e) {
    log(name + "=ERR:" + (e && e.message ? e.message : String(e)));
  }
}
log("conn=" + isConnected());
log("types=" + [typeof text, typeof id, typeof desc, typeof className, typeof stop, typeof findImageJson].join(","));
var own = text("执行脚本");
log("selChain=" + [typeof own.exists, typeof own.waitExist, typeof own.click, typeof own.setText,
  typeof own.text, typeof own.id, typeof own.desc, typeof own.className].join(","));
log("existsOwn=" + text("执行脚本").exists());
log("existsAbsent=" + text("__t84_absent__").exists());
var w0 = Date.now();
var absent = text("__t84_absent__").waitExist(300, 100);
log("waitAbsent=" + (absent === null) + " elapsed=" + (Date.now() - w0));
var n = id("com.scriptlite.app:id/script_detail_run").waitExist(2000, 100);
log("idWait=" + (n !== null) + " " + (n ? n.text : "-") + " " + (n ? n.viewId : "-"));
log("nodeExists=" + (n !== null && n.exists()));
log("nodeWait=" + (n !== null && n.waitExist(1000, 100) !== null));
log("descExists=" + desc("执行脚本按钮").exists());
log("classExists=" + className("android.widget.TextView").exists());
log("chainTextClass=" + text("执行脚本").className("android.widget.TextView").exists());
log("chainIdDesc=" + id("com.scriptlite.app:id/script_detail_run").desc("执行脚本按钮").exists());
log("findNodesSel=" + findNodes(text("执行脚本")).nodes.length);
log("existsSel=" + exists(text("执行脚本")));
var n2 = waitExist(text("执行脚本"), 2000, 100);
log("waitSel=" + (n2 !== null) + " " + (n2 ? n2.text : "-"));
p("absentClick", function() { return text("__t84_absent__").click(); });
p("absentSetText", function() { return text("__t84_absent__").setText("x"); });
p("nonEditable", function() { return n2.setText("x"); });
p("findNodesAbsent", function() { return findNodes(text("__t84_absent__")); });
log("mainDone=1");
"""

SCRIPT_MATCH = """var m = %(match_expr)s;
var hasClick = (m !== null && m !== undefined && typeof m.click === "function");
log("before=1");
var result = hasClick ? m.click() : null;
log("hasClick=" + hasClick);
log("match=" + (m ? [m.x, m.y, m.width, m.height, m.score].join(",") : "null"));
log("click=" + (result ? [result.ok, result.type, result.elapsedMs].join(" ") : "null"));
log("after=1");
"""

SCRIPT_SETTINGS = """function p(name, fn) {
  try {
    var v = fn();
    if (typeof v === "object" && v !== null) { v = JSON.stringify(v); }
    log(name + "=OK:" + String(v));
  } catch (e) {
    log(name + "=ERR:" + (e && e.message ? e.message : String(e)));
  }
}
log("conn=" + isConnected());
var own = text("执行脚本").waitExist(1500, 100);
log("own=" + (own !== null) + " " + (own ? own.handleId : "-"));
if (own === null) { throw new Error("OWN_NOT_FOUND"); }
var search = id("com.android.settings:id/search_view").waitExist(9000, 100);
log("searchId=" + (search !== null) + " " + (search ? search.viewId : "-"));
if (search === null) { throw new Error("SEARCH_VIEW_NOT_FOUND"); }
log("staleFlag=" + own.isStale() + " exists=" + own.exists() + " isNodeStale=" + isNodeStale(own));
var tw = Date.now();
var staleWait = own.waitExist(250, 50);
log("staleWait=" + (staleWait === null) + " elapsed=" + (Date.now() - tw));
try { own.click(); log("staleClick=BAD"); } catch (e) { log("staleClickErr=" + e.message); }
try { own.refresh(); log("staleRefresh=BAD"); } catch (e) { log("staleRefreshErr=" + e.message); }
var searchClick = id("com.android.settings:id/search_view").click();
log("selClick=" + [searchClick.ok, searchClick.action, searchClick.method, searchClick.fallback].join(" "));
var ed = id("android:id/search_src_text").waitExist(4000, 100);
log("editable=" + (ed !== null) + " " + (ed ? ed.editable : "-") + " " + (ed ? ed.className : "-"));
if (ed === null) { throw new Error("SEARCH_FIELD_NOT_FOUND"); }
var st = ed.setText("蓝牙");
log("nodeSetText=" + [st.ok, st.action, st.method, st.text, typeof st.handleId].join(" "));
var sr = id("com.android.settings:id/search_result_view").waitExist(4000, 100);
log("searchResult=" + (sr !== null));
if (sr === null) { throw new Error("SEARCH_RESULT_NOT_FOUND"); }
log("searchHit=" + (text("蓝牙").waitExist(2000, 100) !== null));
var st2 = id("android:id/search_src_text").setText("WLAN");
log("selSetText=" + [st2.ok, st2.action, st2.method, st2.text].join(" "));
var sr2 = id("com.android.settings:id/search_result_view").waitExist(4000, 100);
log("searchResult2=" + (sr2 !== null));
var up = desc("向上导航").waitExist(3000, 100);
log("upWait=" + (up !== null) + " " + (up ? up.className : "-") + " " + (up ? up.desc : "-"));
if (up === null) { throw new Error("UP_NOT_FOUND"); }
log("upNodeExists=" + up.exists());
log("upNodeWait=" + (up.waitExist(1000, 100) !== null));
var upRes = up.click();
log("upClick=" + [upRes.ok, upRes.action, upRes.method].join(" "));
var backRoot = id("com.android.settings:id/search_view").waitExist(4000, 100);
log("backRoot=" + (backRoot !== null));
log("settingsDone=1");
"""

SCRIPT_STOP = """log("stopStart=1");
var r = stop();
log("stopReturn=" + String(r));
log("stopAfter=1");
"""

SCRIPT_RERUN = """log("rerunStart=1");
var t0 = Date.now();
var r = sleep(200);
log("rerunDone=" + (Date.now() - t0) + " ret=" + String(r));
log("rerunEnd=1");
"""


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    version_code = re.search(r"versionCode='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    manifest_src = open("app/src/main/AndroidManifest.xml").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    template_detail_src = open("app/src/main/kotlin/com/scriptlite/app/TemplateDetailActivity.kt").read()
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
    app_gradle = open("app/build.gradle.kts").read()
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
        ("versionName == 0.4.0", version == EXPECTED_VERSION, version),
        ("versionCode == 2", version_code == EXPECTED_VERSION_CODE, version_code),
        (
            "app/build.gradle.kts 版本同步为 0.4.0 / versionCode 2",
            'versionCode = 2' in app_gradle and 'versionName = "0.4.0"' in app_gradle,
            None,
        ),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("badging 无 INTERNET", not any("INTERNET" in p for p in perms), perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "全部内部 Activity exported=false 且未新增 T84 自检页",
            exported_ok
            and not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T84Activity.kt")
            and "T84Activity" not in merged
            and "T84Activity" not in manifest_src,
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
            "公开 API 白名单为 25 项（新增 text/id/desc/className/stop）",
            pub_apis == PUBLIC_APIS,
            pub_apis,
        ),
        (
            "T52 选择器全局与链式 API 已进入 PRELUDE（text/id/desc/className + .text/.id/.desc/.className）",
            all(
                token in host_src
                for token in (
                    "globalThis.text = function",
                    "globalThis.id = function",
                    "globalThis.desc = function",
                    "globalThis.className = function",
                    "sel.text = function",
                    "sel.id = function",
                    "sel.desc = function",
                    "sel.className = function",
                    "sel.exists = function",
                    "sel.waitExist = function",
                    "sel.click = function",
                    "sel.setText = function",
                )
            ),
            None,
        ),
        (
            "T52 节点 .exists()/.waitExist() 与图色命中 .click() 已实现",
            all(
                token in host_src
                for token in (
                    "node.exists = function",
                    "node.waitExist = function",
                    "function __slWrapMatch(result)",
                    "result.click = function",
                    "globalThis.findImage = function(templateName, region, options) { return __slWrapMatch",
                    "globalThis.findColor = function(color, region, options) { return __slWrapMatch",
                    "globalThis.findMultiColor = function(firstColor, offsets, region, options) { return __slWrapMatch",
                    "globalThis.waitColor = function(color, region, options) { return __slWrapMatch",
                    "globalThis.waitMultiColor = function(firstColor, offsets, region, options) { return __slWrapMatch",
                    "globalThis.waitImage = function(templateName, region, options) { return __slWrapMatch",
                )
            ),
            None,
        ),
        (
            "T52 全局 stop() 绑定与 __sl_stop 内部白名单同步",
            "globalThis.stop = function() { __sl.stop(); };" in host_src
            and '__sl_stop' in host_src
            and 'engine.defineFunction("__sl_stop")' in host_src
            and 'engine.stop()' in host_src
            and '"__sl_stop"' in host_src,
            None,
        ),
        (
            "findImageJson 保留为 0.4.x 兼容别名（文档注释标注下一主版本移除）",
            "globalThis.findImageJson = function" in host_src
            and "findImageJson" in pub_apis
            and "0.4.x" in host_src
            and "下一主版本移除" in host_src,
            None,
        ),
        (
            "异常/错误码齐全（TEMPLATE_NOT_FOUND/INVALID_ARGUMENT/NODE_STALE/NOT_CONNECTED/NODE_NOT_FOUND/NODE_NOT_EDITABLE）",
            all(
                token in host_src
                for token in (
                    'err("TEMPLATE_NOT_FOUND"', 'err("INVALID_ARGUMENT"', 'err("NODE_STALE"', 'err("NOT_CONNECTED"',
                )
            )
            and "NODE_NOT_CONNECTED" not in host_src
            and "NODE_NOT_CONNECTED" not in sandbox_src
            and "NODE_NOT_FOUND" in host_src,
            None,
        ),
        (
            "T00 验收标准 10：模板详情展示模板尺寸/设备屏幕并提示同分辨率约束与不保证匹配",
            all(
                token in template_detail_src
                for token in (
                    'sectionTitle("分辨率提示")',
                    '"模板尺寸：${bounds.outWidth} × ${bounds.outHeight}；当前设备屏幕：${screenWidth} × ${screenHeight}"',
                    "wm.maximumWindowMetrics.bounds",
                    "getRealMetrics",
                    "模板尺寸超过当前设备屏幕，无法匹配",
                    "MVP 仅保证与当前设备同分辨率截图裁剪/导入的模板匹配；跨分辨率模板不保证命中",
                )
            ),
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
        "== ScriptLite :app T84 Manifest / T52 桥接补齐 / 版本 0.4.0 核对 ==",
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
        "已通过 :core-a11y 纯 JVM 单测 ScreenshotCapabilityTest（API 29 unsupported / API 30 supported /",
        "提示包含“需 Android 11+”与“当前系统 API 29”）+ 源码核对 + 历史 API 29 真机截图",
        "docs/evidence/app-T70-screenshot-api29-{productcheck,script,stageb,t27}.png 验证降级提示与入口拦截。",
        "findImageJson 兼容窗口：0.4.x 保留兼容别名（返回 JSON 字符串），下一主版本移除；新脚本应使用 findImage 对象。",
        "错误码映射说明：需求文本中的 NODE_NOT_CONNECTED 对应既有 NOT_CONNECTED（无障碍服务未连接）。",
    ])
    with open(os.path.join(EVID, "app-T84-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/源码核对存在失败项，见 docs/evidence/app-T84-manifest-check.txt"
    step(
        f"Manifest/源码核对通过：versionName={version}（versionCode={version_code}）、仅 SYSTEM_ALERT_WINDOW、"
        "无 INTERNET、内部 Activity exported=false；25 项公开 API 与 T52 选择器/节点/命中对象 .click()/全局 stop() "
        "及 __sl_stop 白名单同步；findImageJson 0.4.x 兼容窗口；无 T84 自检页/OpenCV/新依赖"
    )
    return version


def run_match_click_case(name, script_expr, expected_kind):
    seed_script(f"t84-match-{name}.js", SCRIPT_MATCH % {"match_expr": script_expr})
    open_detail_and_buttons(f"t84-match-{name}.js")
    tap_run_only()
    status, logs = read_after_finish(expect_done=True, sleep_s=1.4)
    assert "执行完成" in status, f"{name} 脚本执行失败: {status} / {logs[:20]}"
    plain = [strip_log_prefix(ln) for ln in logs]
    joined = "\n".join(plain)
    assert "before=1" not in plain, f"{name} .click() 后日志未被清空（before=1 仍存在）: {plain[:20]}"
    assert any(ln.startswith("hasClick=true") for ln in plain), f"{name} 命中对象缺少 .click(): {plain[:20]}"
    assert any(ln.startswith("after=1") for ln in plain), f"{name} 缺少点击后日志 after=1: {plain[:20]}"
    match_line = next((ln for ln in plain if ln.startswith("match=")), None)
    click_line = next((ln for ln in plain if ln.startswith("click=")), None)
    assert match_line and match_line != "match=null", f"{name} 未命中: {plain[:20]}"
    assert click_line and click_line.startswith("click=true "), f"{name} .click() 未返回成功手势结果: {click_line}"
    assert expected_kind in click_line, f"{name} click 类型异常: {click_line}"
    assert "before=1" not in joined
    return match_line, click_line


def cleanup():
    try:
        adb("shell", "am", "force-stop", "com.android.settings", check=False)
        adb("shell", "am", "force-stop", "com.hihonor.calculator", check=False)
    except Exception:
        pass
    try:
        clean_local_files()
    except Exception:
        pass
    try:
        restore_a11y()
    except Exception:
        pass
    try:
        set_overlay_mode(_INITIAL_OVERLAY_MODE)
    except Exception:
        pass
    try:
        _m3.launch_main()
    except Exception:
        pass


def main():
    global DEVICE, API, SCREEN_SIZE, _m3, _stageb
    global _INITIAL_OVERLAY_MODE, _INITIAL_A11Y_SERVICES, _INITIAL_A11Y_ENABLED
    print("== :app T84 最终验收（版本 0.4.0 / 25 项公开 API / T52 桥接补齐 / 回归收口）==", flush=True)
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

        # ---------- 1. 隐私门禁 → 主界面 ----------
        _m3.launch_main()
        _m3.require_text("隐私说明与权限清单")
        _m3.forbid_text("首页")
        safe_shot("app-T84-privacy.png")
        step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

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
        safe_shot("app-T84-home.png")
        step("同意隐私说明后进入主界面：底部四页导航保留")

        # ---------- 2. 无障碍未开启：新选择器 API 均 NOT_CONNECTED ----------
        seed_script("t84-off.js", SCRIPT_OFF)
        open_detail_and_buttons("t84-off.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.5)
        assert "执行完成" in status, f"未连接脚本应执行完成: {status} / {logs}"
        values = parse_kv_logs(logs)
        assert values.get("conn") == "false", logs
        assert values.get("apis") == "function,function,function,function,function", values.get("apis")
        for key in (
            "selExists", "selWait", "selClick", "selSetText", "idClick",
            "descExists", "classExists", "findNodesSel", "existsSel", "waitSel", "findColor",
        ):
            value = values.get(key, "")
            assert value.startswith("ERR:NOT_CONNECTED:"), f"未连接 {key} 未返回 NOT_CONNECTED: {value}"
        assert values.get("offDone") == "1", logs
        safe_shot("app-T84-a11y-off.png")
        step(
            "无障碍未开启：text/id/desc/className 选择器与 .exists()/.waitExist()/.click()/.setText()、"
            "findNodes/exists/waitExist/findColor 全部明确返回 NOT_CONNECTED，脚本正常收尾"
        )

        # ---------- 3. 经系统无障碍设置页开启服务 ----------
        enabled, _, _ = _stageb.toggle_service(LABEL, True)
        assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
        safe_shot("app-T84-settings-enabled.png")
        step("经系统无障碍设置页开启 ScriptLite 服务")

        # ---------- 4. T52 主脚本：选择器/节点 API ----------
        seed_script("t84-main.js", SCRIPT_MAIN)
        open_detail_and_buttons("t84-main.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.6)
        assert "执行完成" in status, f"T52 主脚本执行失败: {status} / {logs[:20]}"
        values = parse_kv_logs(logs)
        assert values.get("conn") == "true", logs
        assert values.get("types") == "function,function,function,function,function,function", values.get("types")
        assert values.get("selChain") == "function,function,function,function,function,function,function,function", values.get("selChain")
        assert values.get("existsOwn") == "true", values.get("existsOwn")
        assert values.get("existsAbsent") == "false", values.get("existsAbsent")
        assert values.get("waitAbsent", "").startswith("true elapsed="), values.get("waitAbsent")
        wait_absent_ms = int(values.get("waitAbsent").split("elapsed=", 1)[1])
        assert wait_absent_ms >= 280, wait_absent_ms
        assert values.get("idWait", "").startswith("true 执行脚本 com.scriptlite.app:id/script_detail_run"), values.get("idWait")
        assert values.get("nodeExists") == "true", values.get("nodeExists")
        assert values.get("nodeWait") == "true", values.get("nodeWait")
        assert values.get("descExists") == "true", values.get("descExists")
        assert values.get("classExists") == "true", values.get("classExists")
        assert values.get("chainTextClass") == "true", values.get("chainTextClass")
        assert values.get("chainIdDesc") == "true", values.get("chainIdDesc")
        assert values.get("findNodesSel") == "1", values.get("findNodesSel")
        assert values.get("existsSel") == "true", values.get("existsSel")
        assert values.get("waitSel", "").startswith("true 执行脚本"), values.get("waitSel")
        assert values.get("absentClick", "").startswith("ERR:NODE_NOT_FOUND:"), values.get("absentClick")
        assert values.get("absentSetText", "").startswith("ERR:NODE_NOT_FOUND:"), values.get("absentSetText")
        assert values.get("nonEditable", "").startswith("ERR:NODE_NOT_EDITABLE:"), values.get("nonEditable")
        assert values.get("findNodesAbsent", "").startswith("ERR:NODE_NOT_FOUND:"), values.get("findNodesAbsent")
        assert values.get("mainDone") == "1", logs
        safe_shot("app-T84-selectors.png")
        step(
            "T52 选择器与节点（真实脚本详情页）：text/id/desc/className 全局选择器与链式组合、"
            "exists/waitExist 命中与超时、选择器对象传入 findNodes/exists/waitExist、节点 .exists()/.waitExist()、"
            f"未命中 .click()/.setText() 抛 NODE_NOT_FOUND、不可编辑节点抛 NODE_NOT_EDITABLE（超时耗时 {wait_absent_ms}ms）"
        )

        # ---------- 5. 图色命中对象 .click()（六类） ----------
        seed_script("t84-match-fixture.js", "log(\"fixture\");\n")
        open_detail_and_buttons("t84-match-fixture.js")
        region, color, color2 = make_clear_button_fixture()
        region_js = f"{{x:{region['x']}, y:{region['y']}, width:{region['width']}, height:{region['height']}}}"
        multi_offsets = f'[[8, 0, "{color2}"]]'
        match_cases = [
            (
                "findImage",
                f'findImage("t84_clear.png", {region_js})',
                "CLICK",
            ),
            (
                "waitImage",
                f'waitImage("t84_clear.png", {region_js}, {{timeoutMs:2000, pollMs:100}})',
                "CLICK",
            ),
            (
                "findColor",
                f'findColor("{color}", {region_js}, {{threshold:0}})',
                "CLICK",
            ),
            (
                "waitColor",
                f'waitColor("{color}", {region_js}, {{timeoutMs:2000, pollMs:100, threshold:0}})',
                "CLICK",
            ),
            (
                "findMultiColor",
                f'findMultiColor("{color}", {multi_offsets}, {region_js}, {{threshold:0, algorithm:"CHANNEL_TOLERANCE"}})',
                "CLICK",
            ),
            (
                "waitMultiColor",
                f'waitMultiColor("{color}", {multi_offsets}, {region_js}, {{timeoutMs:2000, pollMs:100, threshold:0, algorithm:"CHANNEL_TOLERANCE"}})',
                "CLICK",
            ),
        ]
        match_summary = []
        for name, expr, kind in match_cases:
            match_line, click_line = run_match_click_case(name, expr, kind)
            match_summary.append(f"{name}:{match_line.split('=', 1)[1]} -> {click_line}")
            print(f"[match-click] {name} {match_line} {click_line}", flush=True)
            if name == "findImage":
                safe_shot("app-T84-match-click.png")
        step(
            "图色命中结果 .click()（真实详情页“清空日志”按钮）：findImage/waitImage/findColor/waitColor/"
            "findMultiColor/waitMultiColor 六类命中对象均提供 .click()，逐项返回 click 成功手势结果，"
            "点击后日志面板被真实清空并继续输出 after=1（证明点击落在按钮中心/命中点）"
        )

        # ---------- 6. 普通 App 节点场景：系统设置 ----------
        seed_script("t84-settings.js", SCRIPT_SETTINGS)
        open_detail_and_buttons("t84-settings.js")
        tap_run_only()
        time.sleep(1.2)
        adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS", check=True)
        time.sleep(9.0)
        return_to_script_detail()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.0)
        assert "执行完成" in status, f"T52 设置页脚本执行失败: {status} / {logs[:30]}"
        values = parse_kv_logs(logs)
        assert values.get("conn") == "true", logs
        assert values.get("own", "").startswith("true "), values.get("own")
        assert values.get("searchId", "").startswith("true com.android.settings:id/search_view"), values.get("searchId")
        assert values.get("staleFlag") == "true exists=false isNodeStale=true", values.get("staleFlag")
        assert values.get("staleWait", "").startswith("true elapsed="), values.get("staleWait")
        stale_wait_ms = int(values.get("staleWait").split("elapsed=", 1)[1])
        assert stale_wait_ms >= 220, stale_wait_ms
        assert values.get("staleClickErr", "").startswith("NODE_STALE:"), values.get("staleClickErr")
        assert values.get("staleRefreshErr", "").startswith("NODE_STALE:"), values.get("staleRefreshErr")
        assert values.get("selClick", "").startswith("true click "), values.get("selClick")
        assert values.get("editable", "").startswith("true true "), values.get("editable")
        assert values.get("nodeSetText", "").startswith("true setText "), values.get("nodeSetText")
        assert "蓝牙" in values.get("nodeSetText", ""), values.get("nodeSetText")
        assert values.get("searchResult") == "true", values.get("searchResult")
        assert values.get("searchHit") == "true", values.get("searchHit")
        assert values.get("selSetText", "").startswith("true setText "), values.get("selSetText")
        assert "WLAN" in values.get("selSetText", ""), values.get("selSetText")
        assert values.get("searchResult2") == "true", values.get("searchResult2")
        assert values.get("upWait", "").startswith("true "), values.get("upWait")
        assert values.get("upNodeExists") == "true", values.get("upNodeExists")
        assert values.get("upNodeWait") == "true", values.get("upNodeWait")
        assert values.get("upClick", "").startswith("true click "), values.get("upClick")
        assert values.get("backRoot") == "true", values.get("backRoot")
        assert values.get("settingsDone") == "1", logs
        safe_shot("app-T84-settings-nodes.png")
        step(
            "T52 跨应用节点（系统设置）：id('...search_view').click() 打开搜索、节点 .setText('蓝牙') 与选择器 "
            ".setText('WLAN') 触发搜索结果、text('蓝牙').waitExist() 命中、desc('向上导航').waitExist().click() "
            "返回设置根页并再次命中 search_view；旧 ScriptLite 节点真实切换窗口后 isStale=true/"
            f"exists=false/waitExist 超时 {stale_wait_ms}ms 返回 null/click/refresh 抛 NODE_STALE"
        )

        # ---------- 7. 全局 stop() 与 stop 后重跑 ----------
        adb("shell", "am", "force-stop", "com.android.settings", check=False)
        seed_script("t84-stop.js", SCRIPT_STOP)
        open_detail_and_buttons("t84-stop.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.4)
        assert "ScriptStoppedException" in status, f"全局 stop() 未以 ScriptStoppedException 收尾: {status} / {logs[:20]}"
        assert "ScriptEvaluationException" not in status, status
        plain = [strip_log_prefix(ln) for ln in logs]
        assert any(ln == "stopStart=1" for ln in plain), plain[:20]
        assert any(ln.startswith("stop outcome=requested") for ln in plain), plain[:20]
        assert not any(ln.startswith("stopReturn=") for ln in plain), f"stop() 后仍执行后续代码: {plain[:20]}"
        assert not any(ln.startswith("stopAfter=1") for ln in plain), f"stop() 后仍执行后续代码: {plain[:20]}"
        safe_shot("app-T84-stop.png")
        step(
            "全局 stop()：脚本内调用 stop() 立即以 ScriptStoppedException 结束，日志含 stopStart=1 与 "
            "stop outcome=requested，stop() 之后的 stopReturn/stopAfter 均未执行，宿主不崩溃"
        )

        seed_script("t84-rerun.js", SCRIPT_RERUN)
        open_detail_and_buttons("t84-rerun.js")
        tap_run_only()
        status, logs = read_after_finish(expect_done=True, sleep_s=1.5)
        assert "执行完成" in status, f"全局 stop 后重跑失败: {status} / {logs[:20]}"
        plain = [strip_log_prefix(ln) for ln in logs]
        assert any(ln.startswith("rerunDone=") and "ret=undefined" in ln for ln in plain), plain
        assert any(ln.startswith("sleep outcome=done requestedMs=200") for ln in plain), plain
        assert not any("outcome=stopped" in ln for ln in plain), plain
        step("全局 stop 后重跑：stop 状态已重置，sleep(200) 正常到点返回 outcome=done，无残留 stopped")

        # ---------- 8. 模板分辨率提示（T00 验收标准 10） ----------
        _m3.launch_main()
        _m3.tap_text("模板", wait=1.3, min_y=2500)
        _m3.require_text("t84_clear.png")
        _m3.tap_text("t84_clear.png", wait=1.3)
        _m3.require_text("分辨率提示")
        _m3.require_text("跨分辨率模板不保证命中")
        _m3.require_text(f"当前设备屏幕：{SCREEN_SIZE[0]} × {SCREEN_SIZE[1]}")
        _m3.require_text(f"模板尺寸：1092 × 123；当前设备屏幕：{SCREEN_SIZE[0]} × {SCREEN_SIZE[1]}")
        safe_shot("app-T84-resolution-hint.png")
        step(
            f"模板分辨率提示（T00 验收标准 10）：模板详情页展示模板尺寸 1092 × 123 与当前设备屏幕 "
            f"{SCREEN_SIZE[0]} × {SCREEN_SIZE[1]}，明确提示同分辨率约束及“跨分辨率模板不保证命中，请在本机重新裁剪或导入同分辨率 PNG”"
        )

        # ---------- 9. 清理并恢复设备状态 ----------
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
        safe_shot("app-T84-home-final.png")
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
