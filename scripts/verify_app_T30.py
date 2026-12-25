#!/usr/bin/env python3
""":app T30 真机验收脚本（正式节点选择器与节点句柄接口）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T30.py docs/evidence/app-T30-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T30-manifest-check.txt
    docs/evidence/app-T30-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       ScriptDetailActivity exported=false、core-script 边界未改动、无 OpenCV/新依赖；
       T30 正式选择器/句柄接口位于 core-a11y（AccessibilityNodeSelector.kt），ScriptHost 已切换；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 未开启服务：findNodes 任意选择器均抛 NOT_CONNECTED（先检查连接，保持既有语义）；
    4. 开启服务后在真实脚本详情页验证：
       - 六类选择条件 text / textContains / viewId / desc / className / clickable（含 AND 组合）；
       - 返回结构 ok/nodes/nodeCount/truncated + matchedCount/resultsTruncated/maxDepthReached/
         maxDepth/maxNodes/elapsedMs；节点含 handleId/path 与既有字段；
       - maxResults 截断、maxDepth/maxNodes 限制生效、自定义统计回传；
       - 句柄 node.refresh() 成功、node.isStale()=false；节点跨脚本清理后 refreshNode() 抛
         NODE_STALE、isNodeStale()=true；
       - 失败路径：空选择器 EMPTY_SELECTOR、非法字段/类型 INVALID_SELECTOR、无匹配 NODE_NOT_FOUND、
         非法选项 INVALID_ARGUMENT；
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
BUILD_TMP = "/tmp/opencode/t30-accept"

LOG_ID = f"{PKG}:id/script_detail_log"

# 未连接阶段脚本：任意选择器都应先报 NOT_CONNECTED
SCRIPT_OFF = """try{findNodes({text:"执行脚本"});log("text=BAD");}
catch(e){log("textErr="+e.message);}
try{findNodes({});log("empty=BAD");}
catch(e){log("emptyErr="+e.message);}
try{findNodes({clickable:"true"});log("bad=BAD");}
catch(e){log("badErr="+e.message);}
log("doneOff=1");
"""

SCRIPT_ON_TMPL = """var ID="%(log_id)s";
log("conn="+isConnected());
var byText=findNodes({text:"执行脚本"});
log("textHit="+byText.ok+" "+byText.nodes.length+" "+byText.nodes[0].text+" "+byText.nodes[0].clickable);
log("textStats="+byText.nodeCount+" "+byText.matchedCount+" "+byText.resultsTruncated+" "+byText.maxDepth+" "+byText.maxNodes+" "+byText.maxDepthReached);
var ST="状"+"态：";
var byContains=findNodes({textContains:ST});
log("containsHit="+(byContains.nodes[0].text.indexOf(ST)===0)+" "+byContains.nodes[0].clickable);
var containsBtn=findNodes({textContains:"执行脚本", clickable:true});
log("containsBtn="+containsBtn.nodes.length+" "+containsBtn.nodes[0].text);
var byDesc=findNodes({desc:"脚本执行日志"});
log("descHit="+byDesc.nodes[0].desc+" "+byDesc.nodes[0].viewId+" "+byDesc.nodes[0].className);
var byId=findNodes({viewId:ID});
var idNode=byId.nodes[0];
log("idHit="+idNode.viewId+" "+idNode.text+" "+idNode.desc+" "+idNode.className+" "+idNode.clickable);
log("handle="+idNode.handleId+" path="+JSON.stringify(idNode.path)+" bounds="+JSON.stringify(idNode.bounds));
log("fields="+(typeof idNode.handleId)+" "+(typeof idNode.refresh)+" "+(typeof idNode.isStale));
log("stale0="+idNode.isStale());
var fresh=idNode.refresh();
log("refresh="+(fresh.handleId===idNode.handleId)+" "+(fresh.text===idNode.text)+" "+(fresh.viewId===ID)+" "+(typeof fresh.refresh==="function"));
var byClass=findNodes({className:"android.widget.TextView", text:"执行脚本"});
log("classHit="+byClass.nodes[0].className+" "+byClass.nodes[0].text);
var clickTrue=findNodes({text:"返回", clickable:true});
log("clickTrue="+clickTrue.nodes[0].text+" "+clickTrue.nodes[0].clickable);
try{findNodes({text:"执行脚本", clickable:false});log("clickFalse=BAD");}
catch(e){log("clickFalseErr="+e.message);}
try{findNodes({text:"执行脚本", viewId:ID});log("andBad=BAD");}
catch(e){log("andErr="+e.message);}
var many=findNodes({className:"android.widget.TextView", maxResults:2});
log("limits="+many.nodes.length+" "+many.matchedCount+" "+many.resultsTruncated+" "+many.nodeCount+" "+many.truncated);
try{findNodes({viewId:ID, maxDepth:0});log("depth=BAD");}
catch(e){log("depthErr="+e.message);}
try{findNodes({viewId:ID, maxNodes:1});log("nodesLimit=BAD");}
catch(e){log("nodesLimitErr="+e.message);}
var custom=findNodes({viewId:ID, maxDepth:20, maxNodes:500});
log("custom="+custom.maxDepth+" "+custom.maxNodes+" "+custom.maxDepthReached+" "+(typeof custom.elapsedMs==="number"));
try{findNodes({});log("empty=BAD");}
catch(e){log("emptyErr="+e.message);}
try{findNodes({maxResults:5});log("optsEmpty=BAD");}
catch(e){log("optsEmptyErr="+e.message);}
try{findNodes({text:""});log("badStr=BAD");}
catch(e){log("badStrErr="+e.message);}
try{findNodes({clickable:"true"});log("badBool=BAD");}
catch(e){log("badBoolErr="+e.message);}
try{findNodes({text:"不存在节点xyz"});log("absent=BAD");}
catch(e){log("absentErr="+e.message);}
try{findNodes({text:"执行脚本", maxResults:"abc"});log("badOpt=BAD");}
catch(e){log("badOptErr="+e.message);}
try{findNodes({text:"执行脚本", maxDepth:-1});log("badDepth=BAD");}
catch(e){log("badDepthErr="+e.message);}
log("doneOn=1");
"""

SCRIPT_STALE_TMPL = """var saved=%(handle_id)d;
log("saved="+saved);
try{refreshNode(saved);log("refreshOld=BAD");}
catch(e){log("refreshOldErr="+e.message);}
log("staleOld="+isNodeStale(saved));
try{refreshNode("abc");log("badHandle=BAD");}
catch(e){log("badHandleErr="+e.message);}
log("doneStale=1");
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
    adb("shell", "rm", "-f", f"{TMP_DIR}/t30-*", check=False)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    engine_src = open("core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt").read()
    gradle_text = (
        open("gradle/libs.versions.toml").read()
        + open("app/build.gradle.kts").read()
        + open("core-image/build.gradle.kts").read()
    )
    selector_path = "core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeSelector.kt"
    selector_src = open(selector_path).read() if os.path.isfile(selector_path) else ""
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()

    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("badging 无 INTERNET", not any("INTERNET" in p for p in perms), perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "core-script 边界未改动（defineFunction(name, binding: (Array<Any?>) -> Any?)）",
            "fun defineFunction(name: String, binding: (Array<Any?>) -> Any?)" in engine_src,
            None,
        ),
        ("无 OpenCV 依赖", "opencv" not in gradle_text.lower(), None),
        (
            "T30 正式选择器/句柄接口位于 core-a11y",
            "object AccessibilityNodeSelector" in selector_src
            and "class NodeHandle" in selector_src
            and "enum class AccessibilityErrorCode" in open(
                "core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityServiceState.kt"
            ).read(),
            selector_path,
        ),
        (
            "T30 新错误码齐全（EMPTY_SELECTOR/INVALID_SELECTOR/NODE_NOT_FOUND/NODE_STALE）",
            all(
                code in open("core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityServiceState.kt").read()
                for code in ("EMPTY_SELECTOR", "INVALID_SELECTOR", "NODE_NOT_FOUND", "NODE_STALE")
            ),
            None,
        ),
        (
            "ScriptHost.findNodes 已切换正式接口（AccessibilityNodeSelector）",
            "AccessibilityNodeSelector.find(" in host_src and "private fun matchesSelector(" not in host_src,
            None,
        ),
        (
            "app 复用 core-a11y（未新增依赖）",
            'project(":core-a11y")' in open("app/build.gradle.kts").read(),
            None,
        ),
    ]
    m = re.search(
        r'android:name="(?:com\.scriptlite\.app\.)?ScriptDetailActivity"[^>]*?android:exported="false"',
        merged,
        re.S,
    )
    checks.append(("ScriptDetailActivity exported=false", m is not None, None))

    lines = ["== ScriptLite :app T30 Manifest / 版本核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T30-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/版本核对存在失败项，见 docs/evidence/app-T30-manifest-check.txt"
    m3.step(
        f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、"
        "core-a11y 正式选择器/句柄接口、core-script 边界未改动、无 OpenCV/新依赖"
    )
    return version


def write_seed(content, remote_name, subdir):
    local = os.path.join(BUILD_TMP, remote_name)
    with open(local, "w") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/{remote_name}", check=True)
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{INTERNAL_FILES}/{subdir}/{remote_name}", check=True)


def run_script_and_read_t30(script_name, expected_marker):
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


def main():
    global m3
    print("== :app T30 真机验收（正式节点选择器与节点句柄接口）==", flush=True)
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
    m3.shot("app-T30-privacy.png")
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
    m3.shot("app-T30-home.png")
    m3.step("同意隐私说明后进入主界面：底部四页导航保留")

    # ---------- 2. 未开启服务失败路径 ----------
    write_seed(SCRIPT_OFF, "t30-off.js", "scripts")
    m3.open_script_detail("t30-off.js")
    status, logs = run_script_and_read_t30("t30-off.js", "doneOff=1")
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.assert_logs(
        logs,
        {
            "conn=false 前置": "textErr=NOT_CONNECTED",
            "空选择器未连接也报 NOT_CONNECTED": "emptyErr=NOT_CONNECTED",
            "非法字段未连接也报 NOT_CONNECTED": "badErr=NOT_CONNECTED",
        },
        {"text 不应成功": "text=BAD", "empty 不应成功": "empty=BAD", "bad 不应成功": "bad=BAD"},
    )
    m3.shot("app-T30-off-result.png")
    m3.step("未开启服务：findNodes 任意选择器均抛 NOT_CONNECTED（连接检查优先，兼容既有语义）")

    # ---------- 3. 经系统无障碍设置页开启服务 ----------
    enabled, _, _ = stageb.toggle_service(LABEL, True)
    assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
    m3.shot("app-T30-settings.png")
    m3.step("经系统无障碍设置页开启 ScriptLite")

    # ---------- 4. 已连接：真实详情页选择器/句柄接口 ----------
    write_seed("// probe\n" * 8, "t30-select.js", "scripts")
    m3.open_script_detail("t30-select.js")
    # 确认详情页语义节点（新增 id/desc 仅作用于既有控件，不新增页面）
    write_seed(SCRIPT_ON_TMPL % {"log_id": LOG_ID}, "t30-select.js", "scripts")
    m3.open_script_detail("t30-select.js")
    status, logs = run_script_and_read_t30("t30-select.js", "doneOn=1")
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T30-select-result.png")

    m3.assert_logs(
        logs,
        {
            "conn=true": "conn=true",
            "text 选择": "textHit=true 1 执行脚本 true",
            "textContains 选择": "containsHit=true false",
            "textContains+clickable 组合": "containsBtn=1 执行脚本",
            "desc 选择": f"descHit=脚本执行日志 {LOG_ID} android.widget.TextView",
            "viewId 选择": f"idHit={LOG_ID} 日志：- 脚本执行日志 android.widget.TextView false",
            "className 选择": "classHit=android.widget.TextView 执行脚本",
            "clickable=true 选择": "clickTrue=返回 true",
            "NodeHandle 刷新": "stale0=false",
        },
        {
            "text 不应成功": "=BAD",
            "text 非法 clickable=false 不应成功": "clickFalse=BAD",
            "AND 组合不应成功": "andBad=BAD",
            "maxDepth=0 不应匹配": "depth=BAD",
            "maxNodes=1 不应匹配": "nodesLimit=BAD",
            "空选择器不应成功": "empty=BAD",
            "仅选项空选择器不应成功": "optsEmpty=BAD",
            "非法字符串字段不应成功": "badStr=BAD",
            "非法布尔字段不应成功": "badBool=BAD",
            "无匹配不应成功": "absent=BAD",
            "非法 maxResults 不应成功": "badOpt=BAD",
            "非法 maxDepth 不应成功": "badDepth=BAD",
        },
    )

    def line(prefix):
        value = next((ln for ln in logs if ln.startswith(prefix)), None)
        assert value is not None, f"缺少日志 {prefix}: {logs}"
        return value[len(prefix):]

    text_stats = line("textStats=").split()
    assert len(text_stats) == 6, text_stats
    node_count, matched_count, results_truncated, max_depth, max_nodes, depth_reached = text_stats
    assert int(node_count) > 0 and int(matched_count) >= 1, text_stats
    assert results_truncated == "false" and max_depth == "32" and max_nodes == "1000", text_stats
    assert 0 <= int(depth_reached) <= 32, text_stats

    handle_line = line("handle=")
    m = re.search(r"(\d+) path=(\[.*?\]) bounds=(\{.*?\})", handle_line)
    assert m, f"handle 日志格式不符: {handle_line}"
    handle_id = int(m.group(1))
    path = json.loads(m.group(2))
    bounds = json.loads(m.group(3))
    assert isinstance(path, list) and len(path) >= 1, handle_line
    assert all(isinstance(v, int) for v in path), handle_line
    assert set(bounds.keys()) == {"x", "y", "width", "height"}, bounds
    assert bounds["width"] > 0 and bounds["height"] > 0, bounds
    assert line("fields=") == "number function function", line("fields=")
    assert line("refresh=") == "true true true true", line("refresh=")

    limits = line("limits=").split()
    assert len(limits) == 5, limits
    result_len, result_matched, result_truncated, limit_node_count, tree_truncated = limits
    assert result_len == "2", limits
    assert int(result_matched) > 2 and result_truncated == "true", limits
    assert int(limit_node_count) > 0, limits

    custom = line("custom=").split()
    assert len(custom) == 4, custom
    assert custom[0] == "20" and custom[1] == "500", custom
    assert 0 <= int(custom[2]) <= 20 and custom[3] == "true", custom

    for prefix, code in (
        ("clickFalseErr=", "NODE_NOT_FOUND"),
        ("andErr=", "NODE_NOT_FOUND"),
        ("depthErr=", "NODE_NOT_FOUND"),
        ("nodesLimitErr=", "NODE_NOT_FOUND"),
        ("absentErr=", "NODE_NOT_FOUND"),
        ("emptyErr=", "EMPTY_SELECTOR"),
        ("optsEmptyErr=", "EMPTY_SELECTOR"),
        ("badStrErr=", "INVALID_SELECTOR"),
        ("badBoolErr=", "INVALID_SELECTOR"),
        ("badOptErr=", "INVALID_ARGUMENT"),
        ("badDepthErr=", "INVALID_ARGUMENT"),
    ):
        value = line(prefix)
        assert value.startswith(code + ":"), f"{prefix} 错误码不符: {value}"

    m3.step(
        f"六类选择条件全部命中并返回句柄：text/textContains/viewId({LOG_ID})/desc/className/clickable；"
        f"节点 handleId={handle_id} path={path} bounds={bounds}"
    )
    m3.step(
        f"查找限制与统计：默认 maxDepth=32/maxNodes=1000、nodeCount={node_count}、"
        f"maxResults=2 截断 matchedCount={result_matched} resultsTruncated=true、"
        f"maxDepth=0/maxNodes=1 限深限数生效、自定义 maxDepth=20/maxNodes=500 生效"
    )
    m3.step("句柄接口：node.refresh() 成功且保持同一 handleId，node.isStale()=false，返回字段含 path/bounds")

    # ---------- 5. 节点句柄失效路径（跨脚本清理后旧 handleId） ----------
    stale_script = SCRIPT_STALE_TMPL % {"handle_id": handle_id}
    write_seed(stale_script, "t30-stale.js", "scripts")
    m3.open_script_detail("t30-stale.js")
    status, logs = run_script_and_read_t30("t30-stale.js", "doneStale=1")
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T30-stale-result.png")
    m3.assert_logs(
        logs,
        {
            "保存旧 handleId": f"saved={handle_id}",
            "旧句柄 refreshNode 抛 NODE_STALE": "refreshOldErr=NODE_STALE:",
            "旧句柄 isNodeStale=true": "staleOld=true",
            "非法 handleId 抛 INVALID_ARGUMENT": "badHandleErr=INVALID_ARGUMENT:",
        },
        {"旧句柄不应刷新成功": "refreshOld=BAD", "非法 handleId 不应成功": "badHandle=BAD"},
    )
    m3.step(
        f"节点失效可观测：上一轮脚本结束后句柄已清理，旧 handleId={handle_id} 的 refreshNode() 抛 "
        "NODE_STALE、isNodeStale()=true；非法 handleId 抛 INVALID_ARGUMENT"
    )

    # ---------- 6. 清理并恢复设备状态 ----------
    m3.scroll_to_top()
    enabled, _, _ = stageb.toggle_service(LABEL, False)
    assert f"{PKG}/" not in enabled and enabled.strip() in ("", "null"), enabled
    m3.shot("app-T30-after-cleanup-settings.png")

    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    m3.tap_text("脚本", wait=1.3, min_y=2500)
    m3.require_text("共 0 个脚本文件")
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.require_text("共 0 个模板文件")
    m3.tap_text("首页", wait=1.0, min_y=2500)
    m3.shot("app-T30-home-final.png")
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
