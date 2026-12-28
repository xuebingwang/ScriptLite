#!/usr/bin/env python3
""":app T32 真机验收脚本（节点 .click() / .setText()：复用 T13 手势与 T30 节点定位）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T32.py docs/evidence/app-T32-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T32-manifest-check.txt
    docs/evidence/app-T32-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       ScriptDetailActivity exported=false、core-a11y 正式 click/setText 接口与错误码、
       ScriptHost node.click()/setText() 包装与内部绑定同步、无自检页、无 OpenCV/新依赖；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 未开启服务：既有 findNodes 仍抛 NOT_CONNECTED；
    4. 开启服务后在真实详情页执行脚本，并切到系统“设置”页验证跨应用真实节点：
       - ScriptLite 详情页 handle 在活动窗口切到设置后 click()/setText() 抛 NODE_STALE，isStale()=true；
       - 设置页蓝牙 dashboard_tile 节点 .click() 走 performAction 成功并真实跳转蓝牙设置页；
       - “向上导航”节点 click() 返回设置根页；不可点击节点 .click() 走 ACTION_CLICK 失败 →
         bounds 坐标点击回退 gesture_click，返回 fallback=true 且记录 fallbackReason；
       - 可编辑 AutoCompleteTextView 节点 editable=true，.setText("ScriptLiteT32") 成功并打开搜索结果页，
         节点文本更新为 ScriptLiteT32，refresh() 后文本一致且节点仍 alive；再次 setText 更新为 T32-OK；
       - 不可编辑节点 .setText() 抛 NODE_NOT_EDITABLE，原因包含 editable=false/enabled/className；
       - setText 缺参/数字/null 抛 INVALID_ARGUMENT；非法 handleId 的 click/setText 抛 INVALID_ARGUMENT；
    5. 脚本运行中清空系统无障碍服务（真实断开）后，已持有 handle 的 click()/setText() 抛
       NOT_CONNECTED，waitExist 超时返回 null；日志记录 node action failure；
    6. 清理注入文件后脚本页/模板页恢复空态；已安装版本正确；logcat -b crash 无本应用 FATAL。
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
BUILD_TMP = "/tmp/opencode/t32-accept"

SCRIPT_OFF = """try{findNodes({text:"执行脚本"});log("off=BAD");}
catch(e){log("offErr="+e.message);}
log("doneOff=1");
"""

SCRIPT_MAIN = """log("conn="+isConnected());
var own=findNodes({text:"执行脚本"}).nodes[0];
log("own="+own.handleId+" "+typeof own.refresh+" "+typeof own.isStale+" "+typeof own.click+" "+typeof own.setText);
log("waitSettings=start");
var sf=waitExist({viewId:"com.android.settings:id/search_view"}, 9000, 100);
log("settingsReady="+(sf!==null)+" "+[sf?sf.clickable:"-",sf?sf.editable:"-",sf?sf.className:"-"].join(" "));
if (sf === null) { throw new Error("SETTINGS_NOT_READY"); }
try{own.click();log("staleClick=BAD");}catch(e){log("staleClickErr="+e.message);}
try{own.setText("x");log("staleText=BAD");}catch(e){log("staleTextErr="+e.message);}
log("ownStale="+own.isStale());
var title=findNodes({text:"蓝牙"}).nodes[0];
var tiles=findNodes({viewId:"com.android.settings:id/dashboard_tile"}).nodes;
var tile=null;
for (var i=0;i<tiles.length;i++){
  var tb=tiles[i].bounds;
  var ty=title.bounds.y+title.bounds.height/2;
  if(ty>=tb.y && ty<tb.y+tb.height){tile=tiles[i];break;}
}
log("tile="+(tile!==null)+" "+[tile?tile.className:"-",tile?tile.clickable:"-",JSON.stringify(tile?tile.bounds:"-")].join(" "));
if (tile === null) { throw new Error("TILE_NOT_FOUND"); }
var c=tile.click();
log("clickRes="+[c.ok,c.action,c.method,c.fallback,c.fallbackReason===null,c.handleId,typeof c.elapsedMs].join(" "));
var bt=waitExist({text:"本设备名称"}, 3000, 100);
log("clickEffect="+(bt!==null)+" "+(bt?bt.text:"-"));
if (bt === null) { throw new Error("BT_PAGE_NOT_OPEN"); }
var up=findNodes({desc:"向上导航"}).nodes[0];
var cb=up.click();
log("backClick="+[cb.ok,cb.method,cb.fallback].join(" "));
var root=waitExist({viewId:"com.android.settings:id/search_view"}, 3000, 100);
log("backEffect="+(root!==null));
if (root === null) { throw new Error("ROOT_NOT_BACK"); }
var ed=findNodes({viewId:"android:id/search_src_text"}).nodes[0];
log("editable="+ed.editable+" "+ed.clickable+" "+ed.className);
var st=ed.setText("ScriptLiteT32");
log("setTextRes="+[st.ok,st.action,st.method,st.fallback,st.fallbackReason===null,st.text,st.handleId,typeof st.elapsedMs].join(" "));
var res=waitExist({viewId:"com.android.settings:id/search_result_view"}, 3000, 100);
log("resultPage="+(res!==null));
if (res === null) { throw new Error("RESULT_PAGE_NOT_OPEN"); }
var ed2=waitExist({viewId:"android:id/search_src_text"}, 1000, 100);
log("editable2="+(ed2!==null)+" "+[ed2?ed2.editable:"-",ed2?ed2.clickable:"-",ed2?ed2.text:"-"].join(" "));
if (ed2 === null) { throw new Error("ED2_NOT_FOUND"); }
var ref=ed2.refresh();
log("refresh="+ref.text+" stale="+ed2.isStale());
var st2=ed2.setText("T32-OK");
var after2=waitExist({text:"T32-OK"}, 800, 100);
log("setText2="+[st2.ok,after2!==null,after2?after2.text:"-"].join(" "));
var ref2=ed2.refresh();
log("refresh2="+ref2.text+" stale="+ed2.isStale());
var nav=findNodes({desc:"向上导航"}).nodes[0];
log("nonEditableNode="+nav.editable+" "+nav.clickable+" "+nav.className);
try{nav.setText("x");log("nonEditableText=BAD");}catch(e){log("nonEditableTextErr="+e.message);}
try{nav.setText();log("missingText=BAD");}catch(e){log("missingTextErr="+e.message);}
try{nav.setText(123);log("numText=BAD");}catch(e){log("numTextErr="+e.message);}
try{nav.setText(null);log("nullText=BAD");}catch(e){log("nullTextErr="+e.message);}
var fake=findNodes({viewId:"android:id/search_src_text"}).nodes[0];
fake.handleId="abc";
try{fake.click();log("badClickHandle=BAD");}catch(e){log("badClickHandleErr="+e.message);}
try{fake.setText("x");log("badTextHandle=BAD");}catch(e){log("badTextHandleErr="+e.message);}
var nc=findNodes({viewId:"com.android.settings:id/search_result_view", clickable:false}).nodes[0];
log("fallbackNode="+nc.clickable+" "+nc.editable+" "+nc.className);
var fc=nc.click();
log("fallbackClick="+[fc.ok,fc.action,fc.method,fc.fallback,(fc.fallbackReason!==null&&String(fc.fallbackReason).length>0),fc.x!==null,fc.y!==null].join(" "));
log("done=1");
"""

SCRIPT_DISCONNECT = """log("connStart="+isConnected());
var n=findNodes({text:"执行脚本"}).nodes[0];
log("handle="+n.handleId);
var t0=Date.now();
var r=waitExist({text:"__t32_never_match__"}, 3500, 100);
log("waitDone="+(r===null)+" "+(Date.now()-t0));
log("connAfter="+isConnected());
try{n.click();log("clickOff=BAD");}catch(e){log("clickOffErr="+e.message);}
try{n.setText("x");log("textOff=BAD");}catch(e){log("textOffErr="+e.message);}
log("doneDisc=1");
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
    adb("shell", "rm", "-f", f"{TMP_DIR}/t32-*", check=False)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    engine_src = open("core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt").read()
    selector_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeSelector.kt").read()
    reader_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeReader.kt").read()
    state_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityServiceState.kt").read()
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
            "core-a11y 提供正式 NodeActionResult / click / setText 接口",
            "sealed class NodeActionResult" in selector_src
            and "fun click(" in selector_src
            and "fun setText(" in selector_src
            and "performAction(AccessibilityNodeInfo.ACTION_CLICK)" in selector_src
            and "ACTION_SET_TEXT" in selector_src
            and "gestureClick(" in selector_src
            and "NodeActionResult.Success(" in selector_src
            and "NodeActionResult.Failure(" in selector_src,
            "core-a11y/AccessibilityNodeSelector.kt",
        ),
        (
            "T32 错误码齐全（NODE_ACTION_FAILED / NODE_NOT_EDITABLE）",
            "NODE_ACTION_FAILED" in state_src and "NODE_NOT_EDITABLE" in state_src,
            None,
        ),
        (
            "节点快照提供 editable 字段（读取 node.isEditable）",
            "val editable: Boolean = false" in reader_src and "editable = node.isEditable" in reader_src,
            "core-a11y/AccessibilityNodeReader.kt",
        ),
        (
            "ScriptHost PRELUDE/绑定/白名单同步 node.click() 与 node.setText(text)",
            "node.click = function()" in host_src
            and "node.setText = function(text)" in host_src
            and "__sl.nodeClick = __sl_nodeClick;" in host_src
            and "__sl.nodeSetText = __sl_nodeSetText;" in host_src
            and 'engine.defineFunction("__sl_nodeClick")' in host_src
            and 'engine.defineFunction("__sl_nodeSetText")' in host_src
            and '"__sl_nodeClick", "__sl_nodeSetText"' in host_src
            and "AccessibilityNodeSelector.click(handleId)" in host_src
            and "AccessibilityNodeSelector.setText(handleId, rawText)" in host_src
            and 'rawText !is String' in host_src
            and '"editable" to node.editable' in host_src,
            None,
        ),
        (
            "既有公开 API 白名单保留 findNodes/exists/waitExist/click",
            "val API_WHITELIST: ScriptApiWhitelist = ScriptApiWhitelist(" in host_src
            and all(f'"{api}"' in host_src for api in ("findNodes", "exists", "waitExist", "click")),
            None,
        ),
        (
            "无新增自检页面（无 T32Activity / 新 Activity 注入）",
            not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T32Activity.kt")
            and "T32Activity" not in merged,
            None,
        ),
        (
            "core-script 边界未改动（defineFunction 签名不变）",
            "fun defineFunction(name: String, binding: (Array<Any?>) -> Any?)" in engine_src,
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

    lines = ["== ScriptLite :app T32 Manifest / 节点 click-setText 核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T32-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/版本核对存在失败项，见 docs/evidence/app-T32-manifest-check.txt"
    m3.step(
        f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、"
        "core-a11y 正式 click/setText 与错误码、ScriptHost 包装/绑定同步、无自检页、无新依赖"
    )
    return version


def write_seed(content, remote_name, subdir="scripts"):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, remote_name)
    with open(local, "w") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/{remote_name}", check=True)
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{INTERNAL_FILES}/{subdir}/{remote_name}", check=True)


def find_page_text(prefix, max_scrolls=18):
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
    lines = [ln for ln in log_text.split("\n") if ln.strip() and ln.strip() != "日志："]
    if lines and lines[0].strip() == "日志：":
        lines = lines[1:]
    return status, lines


def run_script_and_read(wait_s=4.0):
    nodes = m3.ui_nodes()
    btn = m3.find_text("执行脚本", nodes)
    assert btn, f"找不到执行按钮；文本={m3.texts(nodes)[:40]}"
    l, t, r, b = btn["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=0.4)
    time.sleep(wait_s)
    status, lines = read_finished_status_and_logs()
    assert "执行完成" in status or "执行失败" in status, f"脚本在 {wait_s}s 内未结束: status={status}"
    return status, lines


def tap_run_only():
    nodes = m3.ui_nodes()
    btn = m3.find_text("执行脚本", nodes)
    assert btn, f"找不到执行按钮；文本={m3.texts(nodes)[:40]}"
    l, t, r, b = btn["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=0.0)


def return_to_script_detail(max_back=8):
    for _ in range(max_back):
        top = m3.top_resumed_activity()
        if top.endswith(".ScriptDetailActivity"):
            time.sleep(0.4)
            return top
        m3.keyevent("KEYCODE_BACK", wait=0.8)
    raise AssertionError(f"无法回到脚本详情页；top={m3.top_resumed_activity()!r}")


def parse_kv_logs(logs):
    values = {}
    for ln in logs:
        if "=" in ln:
            key, value = ln.split("=", 1)
            values[key] = value
    return values


def main():
    global m3
    print("== :app T32 真机验收（节点 click / setText）==", flush=True)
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
        print("[settings] 检测到服务已开启，先经系统设置页关闭", flush=True)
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
    m3.shot("app-T32-privacy.png")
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
    m3.shot("app-T32-home.png")
    m3.step("同意隐私说明后进入主界面：底部四页导航保留")

    # ---------- 2. 未开启服务回归 ----------
    write_seed(SCRIPT_OFF, "t32-off.js")
    m3.open_script_detail("t32-off.js")
    status, logs = run_script_and_read(wait_s=3.0)
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T32-off.png")
    m3.assert_logs(
        logs,
        {"未开启服务 findNodes 回归 NOT_CONNECTED": "offErr=NOT_CONNECTED:"},
        {"不应成功": "off=BAD"},
    )
    m3.step("未开启服务：既有 findNodes 语义保持不变（NOT_CONNECTED）")

    # ---------- 3. 经系统无障碍设置页开启服务 ----------
    enabled, _, _ = stageb.toggle_service(LABEL, True)
    assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
    m3.shot("app-T32-settings.png")
    m3.step("经系统无障碍设置页开启 ScriptLite")

    # ---------- 4. 已连接：跨应用真实节点 click / setText ----------
    write_seed(SCRIPT_MAIN, "t32-main.js")
    m3.open_script_detail("t32-main.js")
    tap_run_only()
    # 先让脚本在 ScriptLite 详情页取到节点句柄并进入 waitExist，再切到系统设置窗口；
    # 脚本运行期间不能调用 uiautomator（会临时解绑服务）。
    time.sleep(1.8)
    adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS")
    time.sleep(5.0)
    m3.shot("app-T32-settings-search.png")
    return_to_script_detail()
    status, logs = read_finished_status_and_logs()
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T32-main.png")

    m3.assert_logs(
        logs,
        {
            "已连接": "conn=true",
            "节点方法可见": "function function function function",
            "设置窗口就绪": "settingsReady=true true false android.widget.SearchView",
            "旧 handle click 抛 NODE_STALE": "staleClickErr=NODE_STALE:",
            "旧 handle setText 抛 NODE_STALE": "staleTextErr=NODE_STALE:",
            "旧 handle isStale=true": "ownStale=true",
            "点击 performAction 成功": "clickRes=true click performAction false true ",
            "点击打开蓝牙设置页": "clickEffect=true 本设备名称",
            "向上导航节点点击成功": "backClick=true performAction false",
            "返回设置根页": "backEffect=true",
            "可编辑节点": "editable=true true android.widget.AutoCompleteTextView",
            "setText performAction 成功": "setTextRes=true setText performAction false true ScriptLiteT32 ",
            "setText 打开搜索结果页": "resultPage=true",
            "搜索框文本更新为 ScriptLiteT32": "editable2=true true true ScriptLiteT32",
            "refresh 后文本一致且存活": "refresh=ScriptLiteT32 stale=false",
            "第二次 setText 成功": "setText2=true true T32-OK",
            "第二次 setText 后文本更新": "refresh2=T32-OK stale=false",
            "不可编辑节点 editable=false": "nonEditableNode=false true android.widget.ImageButton",
            "不可编辑 setText NODE_NOT_EDITABLE": "nonEditableTextErr=NODE_NOT_EDITABLE:",
            "setText 缺参 INVALID_ARGUMENT": "missingTextErr=INVALID_ARGUMENT:",
            "setText 数字参数 INVALID_ARGUMENT": "numTextErr=INVALID_ARGUMENT:",
            "setText null 参数 INVALID_ARGUMENT": "nullTextErr=INVALID_ARGUMENT:",
            "非法 handleId click INVALID_ARGUMENT": "badClickHandleErr=INVALID_ARGUMENT:",
            "非法 handleId setText INVALID_ARGUMENT": "badTextHandleErr=INVALID_ARGUMENT:",
            "不可点击节点": "fallbackNode=false false android.widget.SearchView",
            "坐标回退点击成功": "fallbackClick=true click gesture_click true true true true",
            "node click 日志": "node click outcome=success",
            "node setText 日志": "node setText outcome=success",
        },
        {
            "旧 handle 不应点击成功": "staleClick=BAD",
            "旧 handle 不应写文本成功": "staleText=BAD",
            "不可编辑节点不应写文本成功": "nonEditableText=BAD",
            "缺参不应成功": "missingText=BAD",
            "数字参数不应成功": "numText=BAD",
            "null 参数不应成功": "nullText=BAD",
            "非法 click handle 不应成功": "badClickHandle=BAD",
            "非法 setText handle 不应成功": "badTextHandle=BAD",
        },
    )
    values = parse_kv_logs(logs)
    assert values.get("own", "").endswith("function function function function"), values.get("own")
    assert values.get("clickRes", "").startswith("true click performAction false true "), values.get("clickRes")
    assert values.get("setTextRes", "").startswith("true setText performAction false true ScriptLiteT32 "), values.get("setTextRes")
    assert values.get("fallbackClick", "").startswith("true click gesture_click true true true true"), values.get("fallbackClick")
    noneditable_msg = values.get("nonEditableTextErr", "")
    assert "editable=false" in noneditable_msg and "className=" in noneditable_msg and "enabled=" in noneditable_msg, noneditable_msg

    # 动作日志细节：performAction 成功、坐标回退记录 fallbackReason、失败记录错误码
    click_log = next((ln for ln in logs if ln.startswith("node click outcome=success") and "method=performAction" in ln), "")
    fallback_log = next(
        (ln for ln in logs if ln.startswith("node click outcome=success") and "method=gesture_click" in ln),
        "",
    )
    set_logs = [ln for ln in logs if ln.startswith("node setText outcome=success")]
    stale_logs = [ln for ln in logs if ln.startswith("node action outcome=failure") and "code=NODE_STALE" in ln]
    nonedit_logs = [ln for ln in logs if ln.startswith("node action outcome=failure") and "code=NODE_NOT_EDITABLE" in ln]
    assert "fallback=false fallbackReason=none" in click_log, click_log
    assert "fallback=true fallbackReason=performAction(ACTION_CLICK)" in fallback_log, fallback_log
    assert len(set_logs) >= 2, set_logs
    assert all("method=performAction fallback=false fallbackReason=none" in ln for ln in set_logs), set_logs
    assert len(stale_logs) >= 2, stale_logs
    assert nonedit_logs, logs

    m3.step(
        "节点句柄迭代失效：活动窗口由 ScriptLite 切到系统设置后，旧 handle 的 click()/setText() 均抛 "
        "NODE_STALE、isStale()=true；selectors/handles 与 T30 语义一致"
    )
    m3.step(
        f"node.click() 生效：设置页蓝牙 dashboard_tile 节点句柄 handleId={values['clickRes'].split()[5]} 走 "
        "performAction(ACTION_CLICK) 成功（fallback=false），真实跳转到系统蓝牙设置页；随后“向上导航”节点 click() 返回设置根页"
    )
    m3.step(
        "node.setText() 生效：设置页搜索框 AutoCompleteTextView editable=true，setText('ScriptLiteT32') 后"
        "真实打开搜索结果页并显示 ScriptLiteT32，refresh() 文本一致且节点存活；再 setText('T32-OK') 文本更新为 T32-OK"
    )
    m3.step(
        "setText 失败可观测：不可编辑节点抛 NODE_NOT_EDITABLE（原因含 editable=false/enabled/className）；"
        "缺参/数字/null 与非法 handleId 的 click/setText 均抛 INVALID_ARGUMENT"
    )
    m3.step(
        "click 回退路径可观测：不可点击 SearchView 节点 ACTION_CLICK 返回 false 后按 bounds 中心走 T13 "
        "坐标点击回退，method=gesture_click fallback=true 且 fallbackReason 记录 performAction 失败原因"
    )

    # ---------- 5. 运行中断开服务：已持有 handle 的 click/setText 抛 NOT_CONNECTED ----------
    write_seed(SCRIPT_DISCONNECT, "t32-disconnect.js")
    m3.open_script_detail("t32-disconnect.js")
    tap_run_only()
    # 先让脚本在已连接状态取到 handle 并进入 waitExist，再清空系统无障碍服务设置真实断开；
    # 脚本运行期间不使用 uiautomator，等待 waitExist 超时后执行动作。
    time.sleep(1.5)
    adb("shell", "settings put secure enabled_accessibility_services ''", check=True)
    adb("shell", "settings put secure accessibility_enabled 0", check=True)
    time.sleep(5.0)
    enabled_after = adb("shell", "settings", "get", "secure", "enabled_accessibility_services").strip()
    flag_after = adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()
    assert enabled_after in ("", "null") and flag_after == "0", (enabled_after, flag_after)
    status, logs = read_finished_status_and_logs()
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T32-disconnect.png")
    m3.assert_logs(
        logs,
        {
            "断开前已连接": "connStart=true",
            "断开后 waitExist 超时返回 null": "waitDone=true ",
            "断开后 isConnected=false": "connAfter=false",
            "断开后 click 抛 NOT_CONNECTED": "clickOffErr=NOT_CONNECTED:",
            "断开后 setText 抛 NOT_CONNECTED": "textOffErr=NOT_CONNECTED:",
            "断开 action 日志": "code=NOT_CONNECTED",
        },
        {
            "断开后 click 不应成功": "clickOff=BAD",
            "断开后 setText 不应成功": "textOff=BAD",
        },
    )
    disc_values = parse_kv_logs(logs)
    wait_parts = disc_values.get("waitDone", "").split()
    assert wait_parts[0] == "true" and len(wait_parts) >= 2 and int(wait_parts[1]) >= 3300, wait_parts
    disc_click_log = next(
        (ln for ln in logs if ln.startswith("node action outcome=failure") and "code=NOT_CONNECTED" in ln),
        "",
    )
    assert "handleId=" in disc_click_log, disc_click_log
    m3.step(
        f"运行中真实断开服务（enabled_accessibility_services='' accessibility_enabled=0）后：waitExist 超时返回 null"
        f"（{wait_parts[1]}ms），已持有 handle 的 click()/setText() 均抛 NOT_CONNECTED 并记录 node action failure"
    )

    # ---------- 6. 清理并恢复设备状态 ----------
    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    m3.tap_text("脚本", wait=1.3, min_y=2500)
    m3.require_text("共 0 个脚本文件")
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.require_text("共 0 个模板文件")
    m3.tap_text("首页", wait=1.0, min_y=2500)
    m3.shot("app-T32-home-final.png")
    enabled_final = adb("shell", "settings", "get", "secure", "enabled_accessibility_services").strip()
    flag_final = adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()
    assert enabled_final in ("", "null") and flag_final == "0", (enabled_final, flag_final)
    assert PKG not in stageb.enabled_services(), stageb.enabled_services()
    m3.step("清理注入文件并保持无障碍服务关闭后：脚本页/模板页恢复空态，设备状态恢复初始")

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
