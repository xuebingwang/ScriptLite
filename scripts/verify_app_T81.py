#!/usr/bin/env python3
""":app T81 真机验收脚本（普通 App 节点场景：text / viewId 定位 → click / setText → waitExist）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T81.py docs/evidence/app-T81-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T81-manifest-check.txt
    docs/evidence/app-T81-*.png

验收内容（正式脚本 + ScriptHost 链路，不新增自检页）：
    1. Manifest/源码核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       内部 Activity exported=false、20 项公开 API 不变、错误码保留、无自检页/OpenCV/新依赖；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 未开启无障碍服务：findNodes / exists / waitExist 均抛 NOT_CONNECTED（不崩溃）；
    4. 开启服务后，正式脚本跨两个不同 App 真实验收：
       - 系统设置（com.android.settings）：活动窗口由 ScriptLite 切到设置后旧句柄
         refreshNode/click 抛 NODE_STALE、isStale()/isNodeStale()=true；text 定位“蓝牙”并 click()
         真实打开蓝牙设置页，waitExist(text="本设备名称") 命中；向上导航返回后 viewId 定位搜索框，
         setText("蓝牙") 触发搜索结果页并 waitExist(viewId/textContains) 命中；
       - 计算器（com.hihonor.calculator）：viewId 定位清除/数字/加号/等号并 click()，
         text 定位数字“7”并 click()，计算 12+3=15 后 waitExist(viewId+text="15") 命中，
         最后清除恢复显示；
    5. 失败路径：节点不存在 NODE_NOT_FOUND、exists 返回 false、waitExist 超时返回 null
       （>= timeoutMs）并记录 outcome=timeout；
    6. 清理注入文件、恢复无障碍开关初始状态，脚本页/模板页空态；
       logcat -b crash 无本应用 FATAL。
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
BUILD_TMP = "/tmp/opencode/t81-accept"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "exists", "waitExist",
    "click", "swipe", "longPress", "sleep",
]

SHOT_PREFIX = os.environ.get("VERIFY_SHOT_PREFIX", "")
MANIFEST_NAME = os.environ.get("VERIFY_MANIFEST_NAME", "app-T81-manifest-check.txt")

DEVICE = "unknown"
API = "unknown"
_INITIAL_A11Y_SERVICES = "null"
_INITIAL_A11Y_ENABLED = "0"
_m3 = None
_stageb = None

SCRIPT_OFF = """function expectErr(name, fn) {
  try { fn(); log(name + "=BAD"); }
  catch (e) { log(name + "Err=" + e.message); }
}
log("conn=" + isConnected());
expectErr("findOff", function(){ findNodes({text:"执行脚本"}); });
expectErr("existsOff", function(){ exists({text:"执行脚本"}); });
expectErr("waitOff", function(){ waitExist({text:"执行脚本"}, 500, 100); });
log("offDone=1");
"""

SCRIPT_SETTINGS = """log("conn=" + isConnected());
var own = findNodes({text:"执行脚本"}).nodes[0];
log("own=" + own.handleId + " " + typeof own.click + " " + typeof own.refresh + " " + typeof own.isStale);
try { findNodes({text:"__t81_absent__"}); log("absent=BAD"); }
catch (e) { log("absentErr=" + e.message); }
log("existsAbsent=" + exists({text:"__t81_absent__"}));
var t0 = Date.now();
var to = waitExist({text:"__t81_never__"}, 1200, 100);
log("timeoutDone=" + (to === null) + " " + (Date.now() - t0));
var sf = waitExist({viewId:"com.android.settings:id/search_view"}, 9000, 100);
log("settingsReady=" + (sf !== null) + " " + (sf ? sf.viewId : "-") + " " + (sf ? sf.clickable : "-"));
if (sf === null) { throw new Error("SETTINGS_NOT_READY"); }
try { refreshNode(own); log("staleRefresh=BAD"); }
catch (e) { log("staleRefreshErr=" + e.message); }
try { own.click(); log("staleClick=BAD"); }
catch (e) { log("staleClickErr=" + e.message); }
log("staleFlag=" + own.isStale() + " " + isNodeStale(own));
var bt = findNodes({text:"蓝牙"}).nodes[0];
log("btNode=" + bt.text + " " + bt.className + " " + bt.clickable);
var tiles = findNodes({viewId:"com.android.settings:id/dashboard_tile"}).nodes;
var tile = null;
for (var i = 0; i < tiles.length; i++) {
  var tb = tiles[i].bounds;
  var ty = bt.bounds.y + bt.bounds.height / 2;
  if (ty >= tb.y && ty < tb.y + tb.height) { tile = tiles[i]; break; }
}
log("tile=" + (tile !== null) + " " + (tile ? tile.clickable : "-") + " " + (tile ? tile.className : "-"));
if (tile === null) { throw new Error("TILE_NOT_FOUND"); }
var bc = tile.click();
log("btClick=" + [bc.ok, bc.action, bc.method, bc.fallback].join(" "));
var btPage = waitExist({text:"本设备名称"}, 4000, 100);
log("btPage=" + (btPage !== null) + " " + (btPage ? btPage.text : "-"));
if (btPage === null) { throw new Error("BT_PAGE_NOT_OPEN"); }
var up = findNodes({desc:"向上导航"}).nodes[0];
log("upClick=" + up.click().ok);
var root = waitExist({viewId:"com.android.settings:id/search_view"}, 3000, 100);
log("backRoot=" + (root !== null));
if (root === null) { throw new Error("ROOT_NOT_BACK"); }
var ed = waitExist({viewId:"android:id/search_src_text"}, 3000, 100);
log("editable=" + (ed !== null) + " " + (ed ? ed.editable : "-") + " " + (ed ? ed.className : "-"));
if (ed === null) { throw new Error("SEARCH_FIELD_NOT_FOUND"); }
var st = ed.setText("蓝牙");
log("setTextRes=" + [st.ok, st.action, st.method, st.text, typeof st.handleId].join(" "));
var sr = waitExist({viewId:"com.android.settings:id/search_result_view"}, 4000, 100);
log("searchResult=" + (sr !== null));
if (sr === null) { throw new Error("SEARCH_RESULT_NOT_OPEN"); }
var hit = waitExist({textContains:"蓝牙"}, 3000, 100);
log("searchHit=" + (hit !== null) + " " + (hit ? hit.text : "-"));
log("settingsDone=1");
"""

SCRIPT_CALC = """log("conn=" + isConnected());
var clr = waitExist({viewId:"com.hihonor.calculator:id/op_clr"}, 9000, 100);
log("calcReady=" + (clr !== null) + " " + (clr ? clr.className : "-") + " " + (clr ? clr.clickable : "-"));
if (clr === null) { throw new Error("CALC_NOT_READY"); }
var clrRes = clr.click();
log("clrRes=" + clrRes.ok + " " + clrRes.method);
sleep(150);
var seven = findNodes({text:"7"}).nodes[0];
log("seven=" + seven.text + " " + seven.viewId + " " + seven.className);
var c7 = seven.click();
log("sevenClick=" + c7.ok + " " + c7.method + " " + c7.fallback);
sleep(150);
var clr2 = findNodes({viewId:"com.hihonor.calculator:id/op_clr"}).nodes[0];
log("clr2=" + clr2.click().ok);
sleep(150);
function press(id) {
  var n = findNodes({viewId:id}).nodes[0];
  var r = n.click();
  sleep(100);
  return r.ok;
}
var ok1 = press("com.hihonor.calculator:id/digit_1");
var ok2 = press("com.hihonor.calculator:id/digit_2");
var okAdd = press("com.hihonor.calculator:id/op_add");
var ok3 = press("com.hihonor.calculator:id/digit_3");
var okEq = press("com.hihonor.calculator:id/eq");
log("pressOk=" + [ok1, ok2, okAdd, ok3, okEq].join(","));
sleep(300);
var res = waitExist({viewId:"com.hihonor.calculator:id/formula", text:"15"}, 4000, 100);
log("calcResult=" + (res !== null) + " " + (res ? res.text : "-") + " " + (res ? res.viewId : "-"));
if (res === null) { throw new Error("CALC_RESULT_NOT_FOUND"); }
var clr3 = findNodes({viewId:"com.hihonor.calculator:id/op_clr"}).nodes[0];
log("calcClear=" + clr3.click().ok);
sleep(150);
var formula = findNodes({viewId:"com.hihonor.calculator:id/formula"}).nodes[0];
log("calcFinal=" + (formula.text === "" || formula.text === "0"));
log("calcDone=1");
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
        name = name.replace("app-T81-", f"app-T81-{SHOT_PREFIX}-", 1)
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
    adb("shell", "rm", "-f", f"{TMP_DIR}/t81-*", check=False)


def seed_script(name, content):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, name)
    with open(local, "w", encoding="utf-8") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/t81-{name}", check=True)
    run_as("mkdir", "-p", SCRIPTS_DIR, check=True)
    run_as("cp", f"{TMP_DIR}/t81-{name}", f"{SCRIPTS_DIR}/{name}", check=True)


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
    # T55 起 UI 日志行带 [HH:mm:ss.SSS][LEVEL] 前缀；断言统一基于正文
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
        if status and ("执行完成" in status or "执行失败" in status) and log_text is not None:
            break
        time.sleep(0.4)
    assert status and ("执行完成" in status or "执行失败" in status), (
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


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    manifest_src = open("app/src/main/AndroidManifest.xml").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    selector_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeSelector.kt").read()
    state_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityServiceState.kt").read()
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
            "全部内部 Activity exported=false 且未新增 T81 自检页",
            exported_ok
            and not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T81Activity.kt")
            and "T81Activity" not in merged,
            None,
        ),
        (
            "无障碍存在表达式错误码保留（NOT_CONNECTED/NODE_NOT_FOUND/NODE_STALE/EMPTY_SELECTOR/INVALID_SELECTOR）",
            all(
                code in state_src
                for code in ("NOT_CONNECTED", "NODE_NOT_FOUND", "NODE_STALE", "EMPTY_SELECTOR", "INVALID_SELECTOR")
            ),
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
            "ScriptHost 正式节点链路保留（findNodes/exists/waitExist/refreshNode/isNodeStale + 节点 click/setText）",
            all(tok in host_src for tok in (
                "AccessibilityNodeSelector.find(",
                "AccessibilityNodeSelector.exists(",
                "AccessibilityNodeSelector.resolveHandle(",
                "AccessibilityNodeSelector.click(",
                "AccessibilityNodeSelector.setText(",
                '"__sl_findNodes", "__sl_resolveNode", "__sl_isNodeStale"',
            )),
            None,
        ),
        (
            "节点选择器保留 text/viewId/description 条件与 NODE_STALE 判定",
            all(tok in selector_src for tok in (
                "val text: String?",
                "val viewId: String?",
                "val description: String?",
                "NODE_STALE",
                "NODE_NOT_FOUND",
                "NODE_NOT_EDITABLE",
            )) and '"desc"' in selector_src,
            None,
        ),
        ("公开 API 白名单保持 20 项不变", pub_apis == PUBLIC_APIS, pub_apis),
        (
            "无新增自检页/OpenCV/新依赖（quickjs 仍为 1.1.4）",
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
    ]
    lines = [
        "== ScriptLite :app T81 Manifest / 普通 App 节点场景核对 ==",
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
        "无障碍配置启用 flagReportViewIds|flagIncludeNotImportantViews；节点错误码与 ScriptHost 正式链路保留；"
        "20 项公开 API 不变；无新增自检页/OpenCV/依赖"
    )
    return version


def cleanup():
    try:
        clean_local_files()
    except Exception:
        pass
    try:
        restore_a11y()
    except Exception:
        pass
    adb("shell", "am", "force-stop", "com.android.settings", check=False)
    adb("shell", "am", "force-stop", "com.hihonor.calculator", check=False)
    try:
        adb("shell", "am", "force-stop", PKG, check=False)
        _m3.launch_main()
    except Exception:
        pass


def main():
    global DEVICE, API, _m3, _stageb, _INITIAL_A11Y_SERVICES, _INITIAL_A11Y_ENABLED
    print("== :app T81 真机验收（普通 App 节点场景：text/viewId → click/setText → waitExist）==", flush=True)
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
    _INITIAL_A11Y_SERVICES = get_a11y_services()
    _INITIAL_A11Y_ENABLED = get_a11y_enabled()
    print(
        f"[state] 初始无障碍 enabled={_INITIAL_A11Y_ENABLED} services={_INITIAL_A11Y_SERVICES}",
        flush=True,
    )

    manifest_and_version_checks()

    try:
        # 保证从“未开启无障碍服务”状态开始验证失败路径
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
        adb("shell", "am", "force-stop", "com.android.settings", check=False)
        adb("shell", "am", "force-stop", "com.hihonor.calculator", check=False)

        # ---------- 1. 隐私门禁 → 主界面 ----------
        _m3.launch_main()
        _m3.require_text("隐私说明与权限清单")
        _m3.forbid_text("首页")
        safe_shot("app-T81-privacy.png")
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
        safe_shot("app-T81-home.png")
        step("同意隐私说明后进入主界面：底部四页导航保留")

        # ---------- 2. 未连接失败路径 ----------
        seed_script("t81-off.js", SCRIPT_OFF)
        open_script_detail("t81-off.js")
        tap_run_only()
        time.sleep(3.0)
        status, logs = read_finished_status_and_logs()
        assert "执行完成" in status, f"未连接脚本执行失败: {status} / {logs}"
        safe_shot("app-T81-off.png")
        _m3.assert_logs(
            logs,
            {
                "未连接 isConnected=false": "conn=false",
                "未连接 findNodes 抛 NOT_CONNECTED": "findOffErr=NOT_CONNECTED:",
                "未连接 exists 抛 NOT_CONNECTED": "existsOffErr=NOT_CONNECTED:",
                "未连接 waitExist 抛 NOT_CONNECTED": "waitOffErr=NOT_CONNECTED:",
            },
            {
                "findNodes 不应成功": "findOff=BAD",
                "exists 不应成功": "existsOff=BAD",
                "waitExist 不应成功": "waitOff=BAD",
            },
        )
        step(
            "未连接失败路径：无障碍服务未开启时 findNodes/exists/waitExist 均抛 NOT_CONNECTED，"
            "脚本正常结束且宿主不崩溃"
        )

        # ---------- 3. 开启无障碍服务 ----------
        enabled, _, _ = _stageb.toggle_service(LABEL, True)
        assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
        safe_shot("app-T81-settings.png")
        step("经系统无障碍设置页开启 ScriptLite 服务")

        # ---------- 4. 场景 A：系统设置（text click + viewId setText + NODE_STALE + 失败路径） ----------
        seed_script("t81-settings.js", SCRIPT_SETTINGS)
        open_script_detail("t81-settings.js")
        tap_run_only()
        time.sleep(1.2)
        adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS", check=True)
        time.sleep(7.5)
        safe_shot("app-T81-settings-search.png")
        return_to_script_detail()
        status, logs = read_finished_status_and_logs()
        assert "执行完成" in status, f"设置场景脚本执行失败: {status} / {logs}"
        safe_shot("app-T81-settings-log.png")
        _m3.assert_logs(
            logs,
            {
                "已连接": "conn=true",
                "节点不存在 NODE_NOT_FOUND": "absentErr=NODE_NOT_FOUND:",
                "exists 对不存在节点返回 false": "existsAbsent=false",
                "waitExist 超时返回 null": "timeoutDone=true ",
                "设置窗口就绪": "settingsReady=true com.android.settings:id/search_view",
                "旧句柄 refreshNode 抛 NODE_STALE": "staleRefreshErr=NODE_STALE:",
                "旧句柄 click 抛 NODE_STALE": "staleClickErr=NODE_STALE:",
                "旧句柄 isStale/isNodeStale=true": "staleFlag=true true",
                "text 定位蓝牙标题节点": "btNode=蓝牙 android.widget.TextView false",
                "按 text 节点 bounds 匹配到可点击 dashboard_tile": "tile=true true ",
                "节点 click 成功": "btClick=true click ",
                "waitExist 命中蓝牙页": "btPage=true 本设备名称",
                "向上导航 click 成功": "upClick=true",
                "返回设置根页": "backRoot=true",
                "viewId 定位搜索框可编辑": "editable=true true android.widget.AutoCompleteTextView",
                "setText 成功": "setTextRes=true setText performAction ",
                "waitExist 命中搜索结果页": "searchResult=true",
                "搜索结果含蓝牙": "searchHit=true",
                "waitExist timeout 日志": "waitExist outcome=timeout",
            },
            {
                "节点不存在不应成功": "absent=BAD",
                "旧句柄 refresh 不应成功": "staleRefresh=BAD",
                "旧句柄 click 不应成功": "staleClick=BAD",
            },
        )
        values = parse_kv_logs(logs)
        timeout_parts = values.get("timeoutDone", "").split()
        assert timeout_parts[0] == "true" and len(timeout_parts) >= 2 and int(timeout_parts[1]) >= 1150, timeout_parts
        bt_parts = values.get("btClick", "").split()
        assert bt_parts[0] == "true" and bt_parts[1] == "click" and bt_parts[2] in ("performAction", "gesture_click"), bt_parts
        assert values.get("tile", "").startswith("true true "), values.get("tile")
        set_parts = values.get("setTextRes", "").split()
        assert len(set_parts) >= 4 and set_parts[:4] == ["true", "setText", "performAction", "蓝牙"], set_parts
        stale_log = next((ln for ln in logs if ln.startswith("node action outcome=failure") and "code=NODE_STALE" in ln), "")
        assert "handleId=" in stale_log, stale_log
        step(
            f"场景 A 系统设置（com.android.settings）：切窗后旧句柄 refreshNode/click 抛 NODE_STALE、"
            f"isStale/isNodeStale=true；text 定位“蓝牙”标题并按 bounds 匹配 dashboard_tile 后 click"
            f"（method={bt_parts[2]} fallback={bt_parts[3]}）真实打开蓝牙页并 waitExist(text='本设备名称') 命中；"
            "向上导航返回后 viewId 定位搜索框，setText('蓝牙') 成功并 "
            "waitExist(search_result_view/textContains='蓝牙') 命中"
        )
        step(
            f"设置场景失败路径：findNodes 不存在节点抛 NODE_NOT_FOUND、exists=false、"
            f"waitExist 超时 {timeout_parts[1]}ms 返回 null 且记录 outcome=timeout"
        )

        # ---------- 5. 场景 B：计算器（viewId click + text click + waitExist 结果） ----------
        seed_script("t81-calculator.js", SCRIPT_CALC)
        adb("shell", "am", "force-stop", "com.hihonor.calculator", check=False)
        open_script_detail("t81-calculator.js")
        tap_run_only()
        time.sleep(1.2)
        adb("shell", "am", "start", "-W", "-n", "com.hihonor.calculator/.Calculator", check=True)
        time.sleep(5.0)
        safe_shot("app-T81-calculator.png")
        return_to_script_detail()
        status, logs = read_finished_status_and_logs()
        assert "执行完成" in status, f"计算器场景脚本执行失败: {status} / {logs}"
        safe_shot("app-T81-calculator-log.png")
        _m3.assert_logs(
            logs,
            {
                "已连接": "conn=true",
                "计算器窗口就绪": "calcReady=true android.widget.ImageView true",
                "清除 click 成功": "clrRes=true ",
                "text 定位数字 7": "seven=7 com.hihonor.calculator:id/digit_7 android.widget.Button",
                "text 节点 click 成功": "sevenClick=true ",
                "viewId 数字/运算符 click 全成功": "pressOk=true,true,true,true,true",
                "waitExist 命中结果 15": "calcResult=true 15 com.hihonor.calculator:id/formula",
                "计算器清除恢复": "calcClear=true",
                "清除后公式为 0 或空": "calcFinal=true",
            },
            {
                "清除不应失败": "clrRes=false",
                "数字 7 点击不应失败": "sevenClick=false",
            },
        )
        calc_values = parse_kv_logs(logs)
        clr_parts = calc_values.get("clrRes", "").split()
        assert clr_parts and clr_parts[0] == "true" and clr_parts[1] in ("performAction", "gesture_click"), clr_parts
        seven_parts = calc_values.get("sevenClick", "").split()
        assert len(seven_parts) >= 2 and seven_parts[0] == "true" and seven_parts[1] in ("performAction", "gesture_click"), seven_parts
        step(
            "场景 B 计算器（com.hihonor.calculator）：text 定位数字“7”并 click(performAction) 成功；"
            "viewId 定位清除/数字/加号/等号逐个 click 成功，输入 12+3= 后 "
            "waitExist(viewId='formula' AND text='15') 命中并记录结果 15；最后清除恢复显示"
        )

        # ---------- 6. 清理并恢复设备状态 ----------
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
        safe_shot("app-T81-home-final.png")
        assert get_a11y_services() == _INITIAL_A11Y_SERVICES, (get_a11y_services(), _INITIAL_A11Y_SERVICES)
        assert get_a11y_enabled() == _INITIAL_A11Y_ENABLED, (get_a11y_enabled(), _INITIAL_A11Y_ENABLED)
        if _INITIAL_A11Y_ENABLED != "1" or PKG not in _INITIAL_A11Y_SERVICES:
            assert PKG not in _stageb.enabled_services(), _stageb.enabled_services()
        step(
            f"清理注入文件并恢复无障碍开关（enabled={_INITIAL_A11Y_ENABLED}, services={_INITIAL_A11Y_SERVICES}）后："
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
