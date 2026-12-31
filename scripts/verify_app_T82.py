#!/usr/bin/env python3
""":app T82 真机验收脚本（裁剪模板 → findImage / waitImage → click 闭环 + T81 节点树补充确认）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T82.py docs/evidence/app-T82-真机验收.txt

依赖：adb 可用；本机 python3 可启动临时本地 HTTP 服务并执行 adb reverse。
脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T82-manifest-check.txt
    docs/evidence/app-T82-*.png

验收内容（正式脚本 + ScriptHost 链路，不新增应用内自检页）：
    1. Manifest/源码核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       内部 Activity exported=false、20 项公开 API 不变、NCC@0.90 默认值不变、
       无障碍配置保留 flagReportViewIds|flagIncludeNotImportantViews、无新增自检页/OpenCV/依赖；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 未连接失败路径：findImage / waitImage / capture 抛 NOT_CONNECTED；
    4. 真实 2D 游戏场景（mark.via 浏览器 + 本地 offline Canvas 2D 宝石点击游戏，非 ScriptLite 页面）：
       - 截取真实游戏画面并推送到设备 Downloads；
       - 通过 T28 系统 SAF 文件选择器导入为模板源图；
       - 通过 T29 应用内裁剪页真实拖动选区并保存 `<源名>_crop.png`；
    5. 开启无障碍服务后 T81 补充确认（当前真实系统设置页）：
       findNodes 默认读取耗时/节点数、maxNodes=5 截断、maxDepth=2 截断均正常且无异常/明显卡顿；
    6. T82 主闭环（cropped template → waitImage / findImage → 计算匹配中心 → click → 真实计分变化）：
       - waitImage 命中并 click 中心，页面标题/可见文本由“得分 0”变“得分 10”；
       - 等待宝石重生后 capture + findImage 命中并 click 中心，得分变“得分 20”；
    7. 失败路径：
       - 模板缺失：findImage / waitImage 抛 TEMPLATE_NOT_FOUND；
       - 无匹配：findImage 返回 null；
       - waitImage 超时：返回 null（实测耗时 >= timeoutMs）并记录 outcome=timeout；
       - stop 打断：点击“停止脚本”后 waitImage 快速返回并记录 outcome=stopped；
       - 未连接：NOT_CONNECTED（见第 3 步）；
    8. 清理注入文件/模板、停止本地服务、恢复无障碍开关初始状态，脚本页/模板页恢复空态；
       logcat -b crash 无本应用 FATAL。
"""
import hashlib
import os
import re
import shutil
import socket
import struct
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
BUILD_TMP = "/tmp/opencode/t82-accept"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "exists", "waitExist",
    "click", "swipe", "longPress", "sleep",
]

SOURCE_NAME = "t82-game-source.png"
CROPPED_NAME = "t82-game-source_crop.png"
DOWNLOAD_REMOTE = f"/sdcard/Download/{SOURCE_NAME}"
GAME_PORT = 18765
GAME_URL = f"http://127.0.0.1:{GAME_PORT}/t82-game.html"
FIXTURE_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "scripts", "fixtures")
FIXTURE_FILE = os.path.join(FIXTURE_DIR, "t82-game.html")

SHOT_PREFIX = os.environ.get("VERIFY_SHOT_PREFIX", "")
MANIFEST_NAME = os.environ.get("VERIFY_MANIFEST_NAME", "app-T82-manifest-check.txt")

DEVICE = "unknown"
API = "unknown"
_INITIAL_A11Y_SERVICES = "null"
_INITIAL_A11Y_ENABLED = "0"
_m3 = None
_stageb = None
_server_proc = None
_server_log = None

# 未连接阶段脚本：验证 3 个与截图/找图直接相关的入口先报 NOT_CONNECTED
SCRIPT_OFF = """function expectErr(name, fn) {
  try { fn(); log(name + "=BAD"); }
  catch (e) { log(name + "Err=" + e.message); }
}
var R={x:0,y:0,width:200,height:200};
log("conn=" + isConnected());
expectErr("capOff", function(){ capture(); });
expectErr("fiOff", function(){ findImage("t82-game-source_crop.png", R, {}); });
expectErr("wiOff", function(){ waitImage("t82-game-source_crop.png", R, {timeoutMs:200,pollMs:50}); });
log("offDone=1");
"""

# T81 补充确认：真实系统设置页读取/截断统计
SCRIPT_NODES = """log("conn=" + isConnected());
var ready = waitExist({viewId:"com.android.settings:id/search_view"}, 9000, 100);
log("ready=" + (ready !== null));
if (ready === null) { throw new Error("SETTINGS_NOT_READY"); }
function measure(name, sel) {
  var t0 = Date.now();
  try {
    var r = findNodes(sel);
    log(name + "=[nodeCount=" + r.nodeCount + ",truncated=" + r.truncated +
        ",maxDepthReached=" + r.maxDepthReached + ",maxDepth=" + r.maxDepth +
        ",maxNodes=" + r.maxNodes + ",matched=" + r.matchedCount +
        ",elapsedMs=" + r.elapsedMs + ",wallMs=" + (Date.now() - t0) + "]");
  } catch (e) {
    log(name + "Err=" + e.message);
  }
}
measure("allTextView", {className:"android.widget.TextView", maxResults:1});
// 截断场景用 clickable:false 确保在前几个节点内即可命中根节点，从而返回 Success + 截断统计
measure("node5", {clickable:false, maxNodes:5, maxResults:5});
measure("depth2", {clickable:false, maxDepth:2, maxResults:5});
log("metricsDone=1");
"""

# T82 主闭环：真实 2D 游戏模板匹配 → 中心点击 → 计分变化；同时覆盖模板缺失/无匹配/超时
SCRIPT_GAME = """var SR={x:260,y:300,width:744,height:920};
var NGR={x:0,y:180,width:900,height:400};
var TPL="t82-game-source_crop.png";
log("conn=" + isConnected());
var t0 = Date.now();
var wi = waitImage(TPL, SR, {timeoutMs:10000, pollMs:250});
log("waitHit=" + (wi !== null) + " " +
    (wi ? [wi.x, wi.y, wi.width, wi.height, wi.score.toFixed(4), wi.algorithm, wi.threshold.toFixed(4), wi.wait.outcome, wi.wait.pollCount].join(" ") : "-") +
    " " + (Date.now() - t0));
if (wi === null) { throw new Error("WAIT_IMAGE_TIMEOUT"); }
var cx = Math.round(wi.x + wi.width / 2);
var cy = Math.round(wi.y + wi.height / 2);
log("waitCenter=" + cx + " " + cy);
var c1 = click(cx, cy);
log("click1=" + c1.ok + " " + c1.type + " " + c1.elapsedMs);
var s1 = waitExist({textContains:"得分 10"}, 3000, 100);
log("score1=" + (s1 !== null) + " " + (s1 ? s1.text : "-"));
if (s1 === null) { throw new Error("SCORE_10_NOT_OBSERVED"); }
sleep(1800);
var cap = capture();
log("capture=" + cap.width + "x" + cap.height);
var fi = findImage(TPL, SR, {});
log("findHit=" + (fi !== null) + " " +
    (fi ? [fi.x, fi.y, fi.width, fi.height, fi.score.toFixed(4), fi.algorithm, fi.threshold.toFixed(4), fi.elapsedMs.toFixed(1)].join(" ") : "-"));
if (fi === null) { throw new Error("FIND_IMAGE_NULL"); }
var cx2 = Math.round(fi.x + fi.width / 2);
var cy2 = Math.round(fi.y + fi.height / 2);
log("findCenter=" + cx2 + " " + cy2);
var c2 = click(cx2, cy2);
log("click2=" + c2.ok + " " + c2.type);
var s2 = waitExist({textContains:"得分 20"}, 3000, 100);
log("score2=" + (s2 !== null) + " " + (s2 ? s2.text : "-"));
if (s2 === null) { throw new Error("SCORE_20_NOT_OBSERVED"); }
capture();
var nm = findImage(TPL, NGR, {});
log("noMatch=" + (nm === null) + " " + (nm ? "hit" : "null"));
var wt0 = Date.now();
var wto = waitImage(TPL, NGR, {timeoutMs:450, pollMs:80});
log("waitTimeout=" + (wto === null) + " " + (Date.now() - wt0));
try { findImage("t82-missing.png", SR, {}); log("missingFi=BAD"); }
catch (e) { log("missingFiErr=" + e.message); }
try { waitImage("t82-missing.png", SR, {timeoutMs:200, pollMs:50}); log("missingWi=BAD"); }
catch (e) { log("missingWiErr=" + e.message); }
log("gameDone=1");
"""

# stop 打断：在 ScriptLite 详情页用无匹配区域等待，点击“停止脚本”后快速返回
SCRIPT_STOP = """var NGR={x:0,y:180,width:900,height:400};
var TPL="t82-game-source_crop.png";
log("stopScript=start");
var t0 = Date.now();
var r = waitImage(TPL, NGR, {timeoutMs:8000, pollMs:100});
log("stopScript=after:" + (r === null ? "null" : "hit") + ":" + (Date.now() - t0));
log("stopScript=done");
"""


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


def step(message):
    print(f"[PASS][{DEVICE} API {API}] {message}", flush=True)


def safe_shot(name):
    if SHOT_PREFIX:
        name = name.replace("app-T82-", f"app-T82-{SHOT_PREFIX}-", 1)
    data = subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=30)
    path = os.path.join(EVID, name)
    with open(path, "wb") as f:
        f.write(data)
    print(f"[screenshot] {path} ({len(data)} bytes)", flush=True)
    return data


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


def clean_local_files():
    for path in (SCRIPTS_DIR, TEMPLATES_DIR):
        run_as("rm", "-rf", path, check=False)
    for path in (f"{EXTERNAL_FILES}/scripts", f"{EXTERNAL_FILES}/templates"):
        adb("shell", "rm", "-rf", path, check=False)
    adb("shell", "rm", "-f", DOWNLOAD_REMOTE, f"{TMP_DIR}/t82-*", check=False)


def seed_script(name, content):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, name)
    with open(local, "w", encoding="utf-8") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/t82-{name}", check=True)
    run_as("mkdir", "-p", SCRIPTS_DIR, check=True)
    run_as("cp", f"{TMP_DIR}/t82-{name}", f"{SCRIPTS_DIR}/{name}", check=True)


def open_script_detail(script_name):
    _m3.launch_main()
    nodes = _m3.ui_nodes()
    tab = next((n for n in nodes if n["text"] == "脚本" and n["bounds"][1] >= 2400), None)
    assert tab, f"找不到底部脚本页签；文本={_m3.texts(nodes)[:40]}"
    l, t, r, b = tab["bounds"]
    _m3.tap((l + r) // 2, (t + b) // 2, wait=1.3)
    for _ in range(8):
        nodes = _m3.ui_nodes()
        row = next((n for n in nodes if n["text"] == script_name), None)
        if row:
            l, t, r, b = row["bounds"]
            _m3.tap((l + r) // 2, (t + b) // 2, wait=1.5)
            break
        adb("shell", "input", "swipe", "632", "2100", "632", "800", "250")
        time.sleep(0.35)
    else:
        raise AssertionError(f"脚本列表找不到 {script_name!r}；文本={_m3.texts()[:40]}")
    deadline = time.time() + 6.0
    while time.time() < deadline:
        nodes = _m3.ui_nodes()
        if any("运行控制" in t for t in _m3.texts(nodes)):
            return
        time.sleep(0.3)
    raise AssertionError(f"未进入脚本详情页 {script_name!r}")


def tap_run_only():
    for _ in range(12):
        nodes = _m3.ui_nodes()
        btn = _m3.find_text("执行脚本", nodes)
        if btn:
            l, t, r, b = btn["bounds"]
            _m3.tap((l + r) // 2, (t + b) // 2, wait=0.0)
            return
        _m3.scroll_down(900)
    raise AssertionError(f"找不到执行按钮；文本={_m3.texts()[:40]}")


def fast_scroll_bottom(rounds=6):
    for _ in range(rounds):
        adb("shell", "input", "swipe", "632", "2300", "632", "500", "120")
    time.sleep(0.25)


def normalize_log_line(line):
    return re.sub(r"^(?:\[[^\]]*\])+\s*", "", line.strip())


def read_finished_status_and_logs(wait_s=14.0):
    deadline = time.time() + wait_s
    status = None
    log_text = None
    while time.time() < deadline:
        fast_scroll_bottom()
        nodes = _m3.ui_nodes()
        status = next((n["text"] for n in nodes if n["text"].startswith("状态：")), None)
        log_text = next((n["text"] for n in nodes if n["text"].startswith("日志：")), None)
        if status and ("执行完成" in status or "执行失败" in status or "停止" in status) and log_text is not None:
            break
        time.sleep(0.4)
    assert status and ("执行完成" in status or "执行失败" in status or "停止" in status), (
        f"脚本在 {wait_s}s 内未结束: status={status!r}; texts={_m3.texts()[:40]}"
    )
    assert log_text is not None, f"详情页日志不可见；文本={_m3.texts()[:40]}"
    lines = []
    for ln in log_text.split("\n"):
        s = normalize_log_line(ln)
        if s and s != "日志：":
            lines.append(s)
    return status, lines


def return_to_script_detail(max_back=10):
    for _ in range(max_back):
        top = _m3.top_resumed_activity()
        if top.endswith(".ScriptDetailActivity"):
            time.sleep(0.5)
            return top
        _m3.keyevent("KEYCODE_BACK", wait=0.8)
    raise AssertionError(f"无法回到脚本详情页；top={_m3.top_resumed_activity()!r}")


def parse_kv_logs(logs):
    values = {}
    for ln in logs:
        if "=" in ln:
            key, value = ln.split("=", 1)
            values[key.strip()] = value
    return values


def parse_metric_line(logs, name):
    prefix = f"{name}=["
    line = next((ln for ln in logs if ln.startswith(prefix)), None)
    assert line, f"缺少节点指标 {name}: {logs}"
    body = line[len(name) + 1:]
    assert body.startswith("[") and body.endswith("]"), line
    out = {}
    for item in body[1:-1].split(","):
        k, v = item.split("=", 1)
        if k in ("truncated",):
            out[k] = v == "true"
        elif k in ("elapsedMs", "wallMs"):
            out[k] = float(v)
        else:
            out[k] = int(v)
    return out


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    manifest_src = open("app/src/main/AndroidManifest.xml").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    crop_src = open("app/src/main/kotlin/com/scriptlite/app/TemplateCropActivity.kt").read()
    matcher_src = open("core-image/src/main/kotlin/com/scriptlite/image/TemplateMatcher.kt").read()
    image_matcher_src = open("core-image/src/main/kotlin/com/scriptlite/image/ImageMatcher.kt").read()
    reader_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeReader.kt").read()
    a11y_config = open("core-a11y/src/main/res/xml/accessibility_service_config.xml").read()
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
    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "全部内部 Activity exported=false 且未新增 T81/T82 应用内自检页",
            exported_ok
            and not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T81Activity.kt")
            and not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T82Activity.kt")
            and "T81Activity" not in merged
            and "T82Activity" not in merged,
            None,
        ),
        (
            "无障碍配置保留 flagReportViewIds 并启用 flagIncludeNotImportantViews",
            "flagReportViewIds" in a11y_config
            and "flagIncludeNotImportantViews" in a11y_config
            and 'canRetrieveWindowContent="true"' in a11y_config,
            None,
        ),
        (
            "公开 API 白名单保持 20 项不变",
            pub_apis == PUBLIC_APIS,
            pub_apis,
        ),
        (
            "ScriptHost 保留 capture/findImage/waitImage/click 与等待统计链路",
            all(tok in host_src for tok in (
                '"__sl_capture",',
                '"__sl_findImage",',
                '"__sl_waitImage",',
                '"__sl_click",',
                "ImageMatcher.findImage(",
                "WaitEngine.waitFor",
                "logWait(",
            )),
            None,
        ),
        (
            "默认匹配配置保持 NCC@0.90 且坐标/尺寸语义未变",
            "const val DEFAULT_THRESHOLD: Float = 0.90f" in image_matcher_src
            and "val DEFAULT_THRESHOLD: Float = 0.90f" in matcher_src
            and "val DEFAULT_ALGORITHM: TemplateAlgorithm = TemplateAlgorithm.NCC" in matcher_src
            and '"x" to match.x' in host_src
            and '"y" to match.y' in host_src
            and '"width" to match.width' in host_src
            and '"height" to match.height' in host_src,
            None,
        ),
        (
            "模板裁剪仍按源图像素坐标映射并输出 <源名>_crop.png",
            "displayRect.left + rect.left * sx" in crop_src
            and "saveCroppedPng(" in crop_src
            and "isUnderRoots" in crop_src,
            None,
        ),
        (
            "节点树最大节点/最大深度截断与统计字段保留",
            all(tok in reader_src for tok in (
                "DEFAULT_MAX_DEPTH = 32",
                "DEFAULT_MAX_NODES = 1000",
                "visited >= limits.maxNodes",
                "depth >= limits.maxDepth",
                "truncated = true",
            ))
            and all(tok in host_src for tok in (
                '"truncated" to result.stats.truncated',
                '"maxDepthReached" to result.stats.maxDepthReached',
                '"maxNodes" to result.stats.maxNodes',
                '"elapsedMs" to result.stats.elapsedMs',
            )),
            None,
        ),
        (
            "无新增 OpenCV/新依赖（quickjs 仍为 1.1.4）",
            "opencv" not in gradle_text.lower()
            and 'quickjs = "1.1.4"' in gradle_text
            and "android.permission.INTERNET" not in manifest_src,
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
            "T82 使用仓库外置 2D 游戏夹具（非 ScriptLite 页面）",
            os.path.isfile(FIXTURE_FILE)
            and "T82 2D Game" in open(FIXTURE_FILE, encoding="utf-8").read()
            and "<canvas" in open(FIXTURE_FILE, encoding="utf-8").read(),
            None,
        ),
    ]
    lines = [
        "== ScriptLite :app T82 Manifest / 裁剪模板找图链路核对 ==",
        f"device: {DEVICE} API {API}",
        f"apk: {APK} bytes={os.path.getsize(APK)} sha256={hashlib.sha256(open(APK, 'rb').read()).hexdigest()}",
        "",
    ]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, MANIFEST_NAME), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, f"Manifest/源码核对存在失败项，见 docs/evidence/{MANIFEST_NAME}"
    step(
        f"Manifest/源码核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、内部 Activity exported=false；"
        "20 项公开 API 不变；默认 NCC@0.90 与匹配坐标/尺寸语义保留；T28 裁剪坐标映射与 T81 节点截断统计保留；"
        "无障碍配置保留 flagReportViewIds|flagIncludeNotImportantViews；无新增应用内自检页/OpenCV/依赖"
    )
    return version


# ---------------------------------------------------------------- 本地 2D 游戏场景

def start_game_server():
    global _server_proc, _server_log
    assert os.path.isfile(FIXTURE_FILE), f"缺少 2D 游戏夹具: {FIXTURE_FILE}"
    with socket.socket() as s:
        if s.connect_ex(("127.0.0.1", GAME_PORT)) == 0:
            raise AssertionError(f"本地端口 {GAME_PORT} 已被占用")
    os.makedirs(BUILD_TMP, exist_ok=True)
    _server_log = open(os.path.join(BUILD_TMP, "http-server.log"), "w")
    _server_proc = subprocess.Popen(
        [sys.executable, "-m", "http.server", str(GAME_PORT), "--bind", "127.0.0.1"],
        cwd=FIXTURE_DIR,
        stdout=_server_log,
        stderr=subprocess.STDOUT,
    )
    deadline = time.time() + 5.0
    while time.time() < deadline:
        with socket.socket() as s:
            if s.connect_ex(("127.0.0.1", GAME_PORT)) == 0:
                break
        time.sleep(0.1)
    else:
        raise AssertionError("本地 2D 游戏 HTTP 服务未能启动")
    adb("reverse", "tcp:%d" % GAME_PORT, "tcp:%d" % GAME_PORT, check=True)
    reverse_list = adb("reverse", "--list")
    assert f"tcp:{GAME_PORT} tcp:{GAME_PORT}" in reverse_list, f"adb reverse 失败: {reverse_list!r}"
    print(f"[game] 本地 HTTP 服务已启动 fixture={FIXTURE_FILE} url={GAME_URL} reverse=ok", flush=True)


def stop_game_server():
    global _server_proc, _server_log
    adb("reverse", "--remove", f"tcp:{GAME_PORT}", check=False)
    if _server_proc is not None:
        try:
            _server_proc.terminate()
            _server_proc.wait(timeout=3)
        except Exception:
            try:
                _server_proc.kill()
            except Exception:
                pass
        _server_proc = None
    if _server_log is not None:
        try:
            _server_log.close()
        except Exception:
            pass
        _server_log = None


def open_game_browser(wait_title=True):
    adb("shell", "am", "force-stop", "mark.via", check=False)
    time.sleep(0.3)
    adb(
        "shell", "am", "start", "-W",
        "-a", "android.intent.action.VIEW",
        "-d", GAME_URL,
        "-t", "text/html",
        "-p", "mark.via",
        check=True,
    )
    if not wait_title:
        return
    deadline = time.time() + 12.0
    joined = ""
    while time.time() < deadline:
        nodes = _m3.ui_nodes()
        joined = " ".join(_m3.texts(nodes))
        if "T82 2D Game | 得分 0" in joined:
            return
        time.sleep(0.4)
    raise AssertionError(f"真实浏览器游戏页未就绪；texts={_m3.texts()[:30]}")


def capture_game_source():
    open_game_browser(wait_title=True)
    time.sleep(0.5)
    data = subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=30)
    w, h, rows = _m3.png_decode(data)
    # 确认画面中确实绘制了彩色宝石（橙色/青色像素数量），而非空白/错误页
    bright = 0
    for y in range(int(h * 0.20), int(h * 0.48), 2):
        row = rows[y]
        for x in range(int(w * 0.30), int(w * 0.70), 2):
            r, g, b, a = row[x * 4:x * 4 + 4]
            if (r > 200 and b < 150) or (r < 130 and g > 200 and b > 200):
                bright += 1
    assert bright > 500, f"游戏源截图未检测到 2D 宝石主体: {w}x{h} bright={bright}"
    path = os.path.join(EVID, "app-T82-game-source.png")
    with open(path, "wb") as f:
        f.write(data)
    print(
        f"[game] 真实 2D 游戏源截图 {w}x{h} bytes={len(data)} "
        f"sha256={hashlib.sha256(data).hexdigest()} brightPixels={bright} path={path}",
        flush=True,
    )
    return data, w, h


def pick_in_documents(target_name):
    """在系统 SAF 文件选择器（DocumentsUI）中打开 Downloads 并点击目标文件。"""
    for _ in range(16):
        nodes = _m3.ui_nodes()
        for n in nodes:
            if target_name in f"{n['text']} {n['desc']}":
                l, t, r, b = n["bounds"]
                _m3.tap((l + r) // 2, (t + b) // 2, wait=1.8)
                return
        pick = None
        for n in nodes:
            label = f"{n['text']} {n['desc']}".strip()
            if re.search(r"^(Downloads|下载|下载内容)$", label, re.I):
                pick = n
                break
        if pick is None:
            for n in nodes:
                label = f"{n['text']} {n['desc']}"
                if re.search(r"Show roots|显示根|显示根目录|根目录|打开导航|导航抽屉|菜单", label, re.I):
                    pick = n
                    break
        if pick is not None:
            l, t, r, b = pick["bounds"]
            _m3.tap((l + r) // 2, (t + b) // 2, wait=1.2)
            continue
        adb("shell", "input", "swipe", "632", "1900", "632", "900", "300")
        time.sleep(0.8)
    raise AssertionError(f"SAF 选择器中未能找到 {target_name!r}；当前文本={_m3.texts()[:50]}")


def read_selection():
    for text in _m3.texts():
        m = re.match(r"选区：\((\d+), (\d+)\) (\d+) × (\d+)", text)
        if m:
            return tuple(int(v) for v in m.groups())
    return None


def png_dimensions(data):
    assert data[:8] == b"\x89PNG\r\n\x1a\n", f"不是 PNG 文件: {data[:8]!r}"
    assert data[12:16] == b"IHDR", f"PNG 缺少 IHDR: {data[12:16]!r}"
    w, h = struct.unpack(">II", data[16:24])
    return w, h


def import_and_crop_game_template(source_bytes, source_w, source_h):
    # ---------- T28: 推送源截图到 Downloads 并经系统 SAF 导入 ----------
    adb("shell", "mkdir", "-p", "/sdcard/Download", check=False)
    local_png = os.path.join(BUILD_TMP, SOURCE_NAME)
    with open(local_png, "wb") as f:
        f.write(source_bytes)
    adb("push", local_png, DOWNLOAD_REMOTE, check=True)
    print(f"[seed] 已推送真实游戏截图到 {DOWNLOAD_REMOTE} ({len(source_bytes)} bytes)", flush=True)

    _m3.launch_main()
    _m3.tap_text("模板", wait=1.3, min_y=2500)
    _m3.require_text("暂无模板")
    _m3.require_text("导入模板")
    _m3.tap_text("导入模板", wait=1.8)
    _m3.shot("app-T82-picker.png")
    pick_in_documents(SOURCE_NAME)
    time.sleep(1.2)
    nodes = _m3.require_text(f"已导入：{SOURCE_NAME}")
    _m3.require_text(SOURCE_NAME, nodes)
    _m3.require_text("共 1 个模板文件", nodes)
    _m3.require_text(f"{source_w}×{source_h}", nodes)
    _m3.shot("app-T82-imported.png")
    remote = f"{EXTERNAL_FILES}/templates/{SOURCE_NAME}"
    listing = adb("shell", "ls", "-l", remote)
    assert SOURCE_NAME in listing, f"导入文件未落盘到 {remote}: {listing!r}"
    imported = subprocess.check_output(["adb", "exec-out", "cat", remote])
    assert imported == source_bytes, "导入到应用模板目录的文件字节与真实游戏截图不一致"
    step(
        f"T28 系统 SAF 导入成功：真实游戏截图 {source_w}×{source_h} 已导入为 {SOURCE_NAME}，"
        f"落盘字节一致 sha256={hashlib.sha256(imported).hexdigest()}"
    )

    # ---------- T29: 进入裁剪页，拖动选区覆盖游戏宝石 ----------
    _m3.tap_text(SOURCE_NAME, wait=1.5)
    _m3.require_text("预览")
    _m3.require_text(f"{source_w} × {source_h}")
    _m3.tap_text("裁剪模板", wait=1.5)
    _m3.require_text("裁剪模板")
    _m3.require_text(f"源模板：{SOURCE_NAME} · {source_w} × {source_h}")
    _m3.require_text("选区：（未选择）")
    nodes = _m3.ui_nodes()
    crop_node = next(
        (n for n in nodes if n["desc"] == "裁剪选区预览" or n["text"] == "裁剪选区预览"),
        None,
    )
    assert crop_node, f"未找到裁剪预览控件；节点={[(n['text'], n['desc'], n['bounds']) for n in nodes[:20]]}"
    l, t, r, b = crop_node["bounds"]
    vw, vh = r - l, b - t
    scale = min(vw / source_w, vh / source_h)
    dw, dh = source_w * scale, source_h * scale
    dl = l + (vw - dw) / 2.0
    dt = t + (vh - dh) / 2.0
    # 源截图中宝石主体约 x=0.36..0.64W, y=0.27..0.40H；取含白色描边与少量背景的矩形
    src_left = int(round(source_w * 0.36))
    src_top = int(round(source_h * 0.27))
    src_right = int(round(source_w * 0.64))
    src_bottom = int(round(source_h * 0.40))
    x1 = int(round(dl + src_left * scale))
    y1 = int(round(dt + src_top * scale))
    x2 = int(round(dl + src_right * scale))
    y2 = int(round(dt + src_bottom * scale))
    print(
        f"[crop] view={crop_node['bounds']} display=({dl:.1f},{dt:.1f},{dw:.1f},{dh:.1f}) "
        f"source_target=({src_left},{src_top})-({src_right},{src_bottom}) drag=({x1},{y1})->({x2},{y2})",
        flush=True,
    )
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), "600")
    time.sleep(1.2)
    selection = read_selection()
    assert selection is not None, f"拖动后未显示选区；文本={_m3.texts()[:40]}"
    sx, sy, sw, sh = selection
    assert sx <= src_left + 4 and sy <= src_top + 4, (selection, (src_left, src_top))
    assert sx + sw >= src_right - 4 and sy + sh >= src_bottom - 4, (selection, (src_right, src_bottom))
    assert 250 <= sw <= 450 and 250 <= sh <= 500, f"选区尺寸异常: {selection}"
    assert sx >= 0 and sy >= 0 and sx + sw <= source_w and sy + sh <= source_h, selection
    _m3.shot("app-T82-crop-selected.png")
    step(
        f"T29 应用内裁剪：真实拖动选择单个矩形，源图选区 ({sx},{sy}) {sw}×{sh} 覆盖 2D 宝石主体"
    )

    _m3.tap_text("保存裁剪", wait=1.5)
    _m3.require_text(f"已保存：{CROPPED_NAME}")
    _m3.shot("app-T82-crop-saved.png")
    remote_crop = f"{EXTERNAL_FILES}/templates/{CROPPED_NAME}"
    listing = adb("shell", "ls", "-l", remote_crop)
    assert CROPPED_NAME in listing, f"裁剪结果未落盘到 {remote_crop}: {listing!r}"
    saved = subprocess.check_output(["adb", "exec-out", "cat", remote_crop])
    sw2, sh2 = png_dimensions(saved)
    assert (sw2, sh2) == (sw, sh), f"裁剪 PNG 尺寸 {(sw2, sh2)} 与选区 {(sw, sh)} 不一致"
    _m3.png_decode(saved)
    print(
        f"[crop] {remote_crop} exists PNG {sw2}x{sh2} bytes={len(saved)} "
        f"sha256={hashlib.sha256(saved).hexdigest()}",
        flush=True,
    )
    step(
        f"T29 保存裁剪成功：templates/{CROPPED_NAME} 为有效 PNG，尺寸 {sw2}×{sh2} 与选区一致；"
        "该模板即后续 findImage/waitImage 使用的真实输入"
    )

    _m3.keyevent("KEYCODE_BACK")
    _m3.keyevent("KEYCODE_BACK")
    time.sleep(1.2)
    _m3.require_text(SOURCE_NAME)
    _m3.require_text(CROPPED_NAME)
    _m3.require_text("共 2 个模板文件")
    _m3.shot("app-T82-templates-after-crop.png")
    return selection, (src_left, src_top, src_right, src_bottom)


def cleanup():
    try:
        stop_game_server()
    except Exception:
        pass
    try:
        adb("shell", "am", "force-stop", "mark.via", check=False)
        adb("shell", "am", "force-stop", "com.android.settings", check=False)
        adb("shell", "am", "force-stop", "com.hihonor.calculator", check=False)
        clean_local_files()
    except Exception:
        pass
    try:
        restore_a11y()
    except Exception:
        pass
    try:
        _m3.launch_main()
    except Exception:
        pass


def main():
    global DEVICE, API, _m3, _stageb, _INITIAL_A11Y_SERVICES, _INITIAL_A11Y_ENABLED
    print("== :app T82 真机验收（裁剪模板 → findImage/waitImage → click 闭环 + T81 节点树补充确认）==", flush=True)
    DEVICE = adb("shell", "getprop", "ro.product.model").strip()
    API = adb("shell", "getprop", "ro.build.version.sdk").strip()
    print(f"device: {DEVICE} API {API}", flush=True)
    print(f"wm size: {adb('shell', 'wm', 'size').strip()}", flush=True)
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

    os.makedirs(BUILD_TMP, exist_ok=True)
    os.makedirs(EVID, exist_ok=True)
    _INITIAL_A11Y_SERVICES = get_a11y_services()
    _INITIAL_A11Y_ENABLED = get_a11y_enabled()
    print(
        f"[state] 初始无障碍 enabled={_INITIAL_A11Y_ENABLED} services={_INITIAL_A11Y_SERVICES}",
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
        run_as("mkdir", "-p", SCRIPTS_DIR, TEMPLATES_DIR)

        # ---------- 1. 隐私门禁 → 主界面 ----------
        _m3.launch_main()
        _m3.require_text("隐私说明与权限清单")
        _m3.forbid_text("首页")
        safe_shot("app-T82-privacy.png")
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
        safe_shot("app-T82-home.png")
        step("同意隐私说明后进入主界面：底部四页导航保留")

        # ---------- 2. 未连接失败路径（截图/找图入口） ----------
        seed_script("t82-off.js", SCRIPT_OFF)
        open_script_detail("t82-off.js")
        tap_run_only()
        time.sleep(3.0)
        status, logs = read_finished_status_and_logs()
        assert "执行完成" in status, f"未连接脚本执行失败: {status} / {logs}"
        safe_shot("app-T82-off.png")
        _m3.assert_logs(
            logs,
            {
                "未连接 isConnected=false": "conn=false",
                "未连接 capture 抛 NOT_CONNECTED": "capOffErr=NOT_CONNECTED:",
                "未连接 findImage 抛 NOT_CONNECTED": "fiOffErr=NOT_CONNECTED:",
                "未连接 waitImage 抛 NOT_CONNECTED": "wiOffErr=NOT_CONNECTED:",
                "脚本正常收尾": "offDone=1",
            },
            {
                "capture 不应成功": "capOff=BAD",
                "findImage 不应成功": "fiOff=BAD",
                "waitImage 不应成功": "wiOff=BAD",
            },
        )
        step(
            "未连接失败路径（T82）：无障碍服务未开启时 capture/findImage/waitImage 均抛 NOT_CONNECTED，"
            "脚本正常结束且宿主不崩溃"
        )

        # ---------- 3. 真实 2D 游戏源截图 + T28 导入 + T29 裁剪 ----------
        start_game_server()
        source_bytes, source_w, source_h = capture_game_source()
        safe_shot("app-T82-game-source-visible.png")
        adb("shell", "am", "force-stop", "mark.via", check=False)
        selection, target_box = import_and_crop_game_template(source_bytes, source_w, source_h)
        sx, sy, sw, sh = selection

        # ---------- 4. 开启无障碍服务 ----------
        enabled, _, _ = _stageb.toggle_service(LABEL, True)
        assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
        safe_shot("app-T82-settings-enabled.png")
        step("经系统无障碍设置页开启 ScriptLite 服务，准备执行 T81 补充确认与 T82 主闭环")

        # ---------- 5. T81 补充确认：真实设置页节点读取/截断/耗时 ----------
        seed_script("t82-nodes.js", SCRIPT_NODES)
        open_script_detail("t82-nodes.js")
        tap_run_only()
        time.sleep(0.3)
        adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS", check=True)
        time.sleep(6.5)
        safe_shot("app-T82-settings-nodes.png")
        return_to_script_detail()
        status, logs = read_finished_status_and_logs()
        assert "执行完成" in status, f"T81 补充确认脚本执行失败: {status} / {logs}"
        safe_shot("app-T82-node-metrics.png")
        _m3.assert_logs(
            logs,
            {
                "已连接": "conn=true",
                "设置页就绪": "ready=true",
                "默认树读取完成": "allTextView=[",
                "maxNodes=5 读取完成": "node5=[",
                "maxDepth=2 读取完成": "depth2=[",
                "指标脚本收尾": "metricsDone=1",
            },
            {
                "默认树读取异常": "allTextViewErr=",
                "maxNodes=5 读取异常": "node5Err=",
                "maxDepth=2 读取异常": "depth2Err=",
            },
        )
        all_m = parse_metric_line(logs, "allTextView")
        node5 = parse_metric_line(logs, "node5")
        depth2 = parse_metric_line(logs, "depth2")
        assert all_m["nodeCount"] >= 10, all_m
        assert all_m["maxDepth"] == 32 and all_m["maxNodes"] == 1000, all_m
        assert all_m["maxDepthReached"] >= 2 and all_m["matched"] >= 1, all_m
        assert all_m["elapsedMs"] < 1500.0 and all_m["wallMs"] < 2000.0, all_m
        assert node5["nodeCount"] == 5 and node5["maxNodes"] == 5, node5
        assert node5["truncated"] is True, node5
        assert node5["elapsedMs"] < 1000.0, node5
        assert depth2["maxDepth"] == 2 and depth2["maxDepthReached"] <= 2, depth2
        assert depth2["truncated"] is True and depth2["nodeCount"] > 0, depth2
        assert depth2["elapsedMs"] < 1000.0, depth2
        print(
            "[T81-followup] flagIncludeNotImportantViews=true; "
            f"allTextView nodeCount={all_m['nodeCount']} maxDepthReached={all_m['maxDepthReached']} "
            f"matched={all_m['matched']} elapsedMs={all_m['elapsedMs']:.1f} wallMs={all_m['wallMs']}; "
            f"maxNodes=5 -> nodeCount={node5['nodeCount']} truncated={node5['truncated']} "
            f"elapsedMs={node5['elapsedMs']:.1f}; "
            f"maxDepth=2 -> nodeCount={depth2['nodeCount']} maxDepthReached={depth2['maxDepthReached']} "
            f"truncated={depth2['truncated']} elapsedMs={depth2['elapsedMs']:.1f}",
            flush=True,
        )
        step(
            f"T81 补充确认（真实系统设置页，flagIncludeNotImportantViews 已启用）：默认读取 {all_m['nodeCount']} 节点/"
            f"最深 {all_m['maxDepthReached']} 层，耗时 {all_m['elapsedMs']:.1f}ms（墙钟 {all_m['wallMs']}ms）；"
            f"maxNodes=5 截断为 {node5['nodeCount']} 节点 truncated=true（{node5['elapsedMs']:.1f}ms）；"
            f"maxDepth=2 最深 {depth2['maxDepthReached']} 层 truncated={str(depth2['truncated']).lower()}"
            f"（{depth2['elapsedMs']:.1f}ms）；均无异常、无明显卡顿"
        )

        # ---------- 6. T82 主闭环：waitImage / findImage → 中心 click → 游戏得分变化 ----------
        seed_script("t82-game.js", SCRIPT_GAME)
        open_script_detail("t82-game.js")
        tap_run_only()
        time.sleep(0.2)
        open_game_browser(wait_title=False)
        # 运行期间不能调用 uiautomator（Honor 上会短暂解绑无障碍服务）；静默等待脚本完成
        time.sleep(12.0)
        return_to_script_detail()
        status, logs = read_finished_status_and_logs(wait_s=20.0)
        assert "执行完成" in status, f"T82 主闭环脚本执行失败: {status} / {logs}"
        safe_shot("app-T82-game-log.png")
        _m3.assert_logs(
            logs,
            {
                "T82 已连接": "conn=true",
                "waitImage 命中裁剪模板": "waitHit=true ",
                "waitImage 中心点击成功": "click1=true CLICK ",
                "页面得分变为 10": "score1=true ",
                "capture 成功": f"capture={source_w}x{source_h}",
                "findImage 命中裁剪模板": "findHit=true ",
                "findImage 中心点击成功": "click2=true CLICK",
                "页面得分变为 20": "score2=true ",
                "无匹配 findImage 返回 null": "noMatch=true null",
                "waitImage 超时返回 null": "waitTimeout=true ",
                "模板缺失 findImage 抛 TEMPLATE_NOT_FOUND": "missingFiErr=TEMPLATE_NOT_FOUND:",
                "模板缺失 waitImage 抛 TEMPLATE_NOT_FOUND": "missingWiErr=TEMPLATE_NOT_FOUND:",
                "主闭环收尾": "gameDone=1",
            },
            {
                "findImage 缺失模板不应成功": "missingFi=BAD",
                "waitImage 缺失模板不应成功": "missingWi=BAD",
                "waitImage 命中不应为空": "waitHit=false",
                "findImage 命中不应为空": "findHit=false",
                "得分 10 不应缺失": "score1=false",
                "得分 20 不应缺失": "score2=false",
            },
        )
        gm = parse_kv_logs(logs)
        wait_parts = gm.get("waitHit", "").split()
        assert len(wait_parts) >= 10 and wait_parts[0] == "true", wait_parts
        wx, wy, ww, wh = map(int, wait_parts[1:5])
        assert abs(wx - sx) <= 12 and abs(wy - sy) <= 12, (wait_parts, (sx, sy))
        assert (ww, wh) == (sw, sh), (wait_parts, selection)
        assert float(wait_parts[5]) >= 0.90, wait_parts
        assert wait_parts[6] == "NCC" and wait_parts[7] == "0.9000" and wait_parts[8] == "hit", wait_parts
        assert int(wait_parts[9]) >= 1, wait_parts
        assert any(ln.startswith("waitImage outcome=hit ") for ln in logs), logs
        assert gm.get("score1", "").startswith("true T82 2D Game"), gm.get("score1")
        find_parts = gm.get("findHit", "").split()
        assert len(find_parts) >= 9 and find_parts[0] == "true", find_parts
        fx, fy, fw, fh = map(int, find_parts[1:5])
        assert abs(fx - sx) <= 12 and abs(fy - sy) <= 12, (find_parts, (sx, sy))
        assert (fw, fh) == (sw, sh), (find_parts, selection)
        assert float(find_parts[5]) >= 0.90 and find_parts[6] == "NCC" and find_parts[7] == "0.9000", find_parts
        assert gm.get("score2", "").startswith("true T82 2D Game"), gm.get("score2")
        timeout_parts = gm.get("waitTimeout", "").split()
        assert len(timeout_parts) >= 2 and timeout_parts[0] == "true", timeout_parts
        timeout_ms = int(timeout_parts[1])
        assert timeout_ms >= 400, timeout_parts
        timeout_log = next((ln for ln in logs if ln.startswith("waitImage outcome=timeout ")), "")
        assert "timeoutMs=450" in timeout_log and "pollMs=80" in timeout_log, timeout_log
        print(
            f"[T82] waitImage hit=({wx},{wy}) {ww}x{wh} score={wait_parts[5]} algorithm={wait_parts[6]} "
            f"threshold={wait_parts[7]} polls={wait_parts[9]}; waitCenter={gm.get('waitCenter')}; "
            f"findImage hit=({fx},{fy}) {fw}x{fh} score={find_parts[5]} elapsedMs={find_parts[8]}; "
            f"findCenter={gm.get('findCenter')}; waitImage timeout elapsedMs={timeout_ms}; "
            f"title1={gm.get('score1')} title2={gm.get('score2')}",
            flush=True,
        )
        step(
            f"T82 主闭环（真实 2D 游戏 Canvas + mark.via）：T29 裁剪模板 {CROPPED_NAME} 经 waitImage 命中"
            f"（({wx},{wy}) {ww}×{wh} score={wait_parts[5]} NCC@0.90），脚本计算中心并 click 后真实得分 0→10；"
            f"宝石重生后 capture + findImage 再次命中（({fx},{fy}) score={find_parts[5]}，匹配耗时 {find_parts[8]}ms），"
            "中心 click 后得分 10→20"
        )
        step(
            f"T82 失败路径：模板缺失 findImage/waitImage 抛 TEMPLATE_NOT_FOUND；无匹配 findImage 返回 null；"
            f"waitImage 超时 {timeout_ms}ms 返回 null 且宿主日志 outcome=timeout（timeoutMs=450 pollMs=80）"
        )

        # ---------- 7. stop 打断 waitImage ----------
        adb("shell", "am", "force-stop", "mark.via", check=False)
        seed_script("t82-stop.js", SCRIPT_STOP)
        open_script_detail("t82-stop.js")
        for _ in range(4):
            _m3.scroll_down(1600)
        nodes = _m3.ui_nodes()
        run_btn = _m3.find_text("执行脚本", nodes)
        stop_btn = _m3.find_text("停止脚本", nodes)
        assert run_btn and stop_btn, f"详情页缺少执行/停止按钮；文本={_m3.texts(nodes)[:40]}"
        rl, rt, rr, rb = run_btn["bounds"]
        sl, st, sr, sb = stop_btn["bounds"]
        run_x, run_y = (rl + rr) // 2, (rt + rb) // 2
        stop_x, stop_y = (sl + sr) // 2, (st + sb) // 2
        _m3.tap(run_x, run_y, wait=0.0)
        time.sleep(0.9)
        _m3.scroll_down(600)
        clicked_at = time.time()
        _m3.tap(stop_x, stop_y, wait=0.0)
        time.sleep(1.6)
        stop_elapsed = time.time() - clicked_at
        status, stop_logs = read_finished_status_and_logs(wait_s=10.0)
        assert "执行完成" in status or "停止" in status or "ScriptStoppedException" in status, (
            f"点击停止后脚本未快速结束: status={status} / {stop_logs}"
        )
        assert stop_elapsed < 4.5, stop_elapsed
        safe_shot("app-T82-stop.png")
        _m3.assert_logs(
            stop_logs,
            {"停止前已输出日志": "stopScript=start"},
            {"停止后不应继续命中": "stopScript=after:hit"},
        )
        stopped_line = next((ln for ln in stop_logs if ln.startswith("waitImage outcome=stopped ")), None)
        assert stopped_line, f"缺少 waitImage outcome=stopped 日志: {stop_logs}"
        assert "timeoutMs=8000" in stopped_line and "pollMs=100" in stopped_line, stopped_line
        assert "lastError=none" in stopped_line, stopped_line
        m = re.search(r"elapsedMs=([0-9.]+)", stopped_line)
        assert m and float(m.group(1)) < 3500.0, stopped_line
        print(
            f"[T82] stop clicked, wall elapsed={stop_elapsed:.2f}s, host={stopped_line}",
            flush=True,
        )
        step(
            f"T82 stop 打断：真实点击“停止脚本”后 {stop_elapsed:.2f}s 内结束，waitImage 日志 "
            f"outcome=stopped elapsedMs={m.group(1)}（timeoutMs=8000，远小于超时）且无继续匹配"
        )

        # ---------- 8. 清理并恢复设备状态 ----------
        stop_game_server()
        adb("shell", "am", "force-stop", "mark.via", check=False)
        clean_local_files()
        adb("shell", "am", "force-stop", "com.android.settings", check=False)
        adb("shell", "am", "force-stop", "com.hihonor.calculator", check=False)
        restore_a11y()
        time.sleep(0.5)
        _m3.launch_main()
        nodes = _m3.ui_nodes()
        tab_script = next((n for n in nodes if n["text"] == "脚本" and n["bounds"][1] >= 2400), None)
        assert tab_script, f"找不到底部脚本页签；文本={_m3.texts(nodes)[:40]}"
        l, t, r, b = tab_script["bounds"]
        _m3.tap((l + r) // 2, (t + b) // 2, wait=1.3)
        _m3.require_text("共 0 个脚本文件")
        nodes = _m3.ui_nodes()
        tab_tpl = next((n for n in nodes if n["text"] == "模板" and n["bounds"][1] >= 2400), None)
        assert tab_tpl, f"找不到底部模板页签；文本={_m3.texts(nodes)[:40]}"
        l, t, r, b = tab_tpl["bounds"]
        _m3.tap((l + r) // 2, (t + b) // 2, wait=1.3)
        _m3.require_text("共 0 个模板文件")
        _m3.launch_main()
        safe_shot("app-T82-home-final.png")
        assert get_a11y_services() == _INITIAL_A11Y_SERVICES, (get_a11y_services(), _INITIAL_A11Y_SERVICES)
        assert get_a11y_enabled() == _INITIAL_A11Y_ENABLED, (get_a11y_enabled(), _INITIAL_A11Y_ENABLED)
        if _INITIAL_A11Y_ENABLED != "1" or PKG not in _INITIAL_A11Y_SERVICES:
            assert PKG not in _stageb.enabled_services(), _stageb.enabled_services()
        step(
            f"清理注入脚本/裁剪模板/Downloads 源图并停止本地 HTTP 服务，恢复无障碍开关"
            f"（enabled={_INITIAL_A11Y_ENABLED}, services={_INITIAL_A11Y_SERVICES}）后："
            "脚本页/模板页恢复空态，设备状态恢复初始"
        )

        installed_version = ""
        for line_text in adb("shell", "dumpsys", "package", PKG).splitlines():
            if "versionName=" in line_text:
                installed_version = line_text.split("versionName=")[1].strip()
                break
        assert installed_version == EXPECTED_VERSION, installed_version
        step(f"已安装 APK 版本号为 {installed_version}")

        crash = adb("logcat", "-b", "crash", "-d")
        bad = [line_text for line_text in crash.splitlines() if "FATAL EXCEPTION" in line_text or PKG in line_text]
        assert not bad, f"logcat crash 缓冲存在本应用崩溃记录: {bad[:10]}"
        print("[crash] logcat -b crash 无本应用 FATAL 记录", flush=True)

        print("RESULT: ALL PASS", flush=True)
    finally:
        cleanup()


if __name__ == "__main__":
    main()
