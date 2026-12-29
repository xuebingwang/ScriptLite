#!/usr/bin/env python3
""":app T54 真机验收脚本（统一阻塞 API 中断机制）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T54.py docs/evidence/app-T54-真机验收.txt

验收内容：
    1. Manifest/版本/源码核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       ScriptDetailActivity exported=false、无自检页/OpenCV/新依赖/跨模块依赖变化；
       WaitEngine 提供统一 awaitInterruptible 50ms 分片机制并被 sleep/waitFor 复用；
       ScriptHost 将 capture/手势/图色/节点/等待类 API 统一接入 stopSignal（返回 null、不抛宿主错误）；
       core-a11y 节点遍历/手势回退与 core-image 匹配循环带 stop 检查点；QuickJsScriptEngine
       记录首次 stop 时间且重复 stop 幂等、每次执行重置；20 项公开 API 白名单不变；
    2. 开启无障碍服务后，逐项真机测量所有阻塞 API 的停止响应：
       sleep / waitColor / waitMultiColor / waitImage / waitExist /
       capture / findImage / findColor / findMultiColor /
       findNodes / exists / refreshNode / isNodeStale / node.click / node.setText /
       click / swipe / longPress；
       每个脚本均以 ScriptStoppedException 收尾（无宿主错误、无 ScriptEvaluationException），
       状态栏记录可观测响应耗时；等待/延时类日志记录 outcome=stopped；
    3. 重复 stop：并发双击停止按钮，状态记录 stop 请求 2 次，首次响应计时不被重置，
       日志只出现一次 stopped、无重复结束/崩溃；
    4. 脚本结束后的 stop：点击停止被忽略并提示“未在执行（忽略停止请求）”，既有日志保留；
    5. stop 后重跑：新脚本 stop 状态重置，sleep 正常到点返回 outcome=done；
    6. 关闭服务、清理文件、恢复空态；logcat -b crash 无本应用 FATAL。
"""
import hashlib
import html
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
SCRIPTS_DIR = f"{INTERNAL_FILES}/scripts"
TEMPLATES_DIR = f"{INTERNAL_FILES}/templates"
BUILD_TMP = "/tmp/opencode/t54-accept"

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

API_SCRIPTS = [
    ("sleep", """
sleep(8000);
"""),
    ("waitColor", f"""
waitColor("{ABSENT_COLOR}", {REGION}, {{timeoutMs:8000, pollMs:500, threshold:0}});
"""),
    ("waitMultiColor", f"""
waitMultiColor("{ABSENT_COLOR}", [[1,1,"{ABSENT_COLOR}"]], {REGION}, {{timeoutMs:8000, pollMs:500, threshold:0}});
"""),
    ("waitImage", f"""
waitImage("t54_tpl.png", {REGION}, {{timeoutMs:8000, pollMs:500}});
"""),
    ("waitExist", """
waitExist({text:"__t54_never__"}, 8000, 500);
"""),
    ("capture", """
while (true) { capture(); }
"""),
    ("findImage", f"""
while (true) {{ findImage("t54_tpl.png", {REGION}); }}
"""),
    ("findColor", f"""
while (true) {{ findColor("{ABSENT_COLOR}", {REGION}, {{threshold:0}}); }}
"""),
    ("findMultiColor", f"""
while (true) {{ findMultiColor("{ABSENT_COLOR}", [[1,1,"{ABSENT_COLOR}"]], {REGION}, {{threshold:0}}); }}
"""),
    ("findNodes", """
while (true) { try { findNodes({text:"__t54_never__", maxDepth:30, maxNodes:2000}); } catch (e) {} }
"""),
    ("exists", """
while (true) { exists({text:"__t54_never__", maxDepth:30, maxNodes:2000}); }
"""),
    ("refreshNode", """
var r = findNodes({text:"内容预览", maxResults:1});
var n = r.nodes[0];
while (true) { refreshNode(n); }
"""),
    ("isNodeStale", """
var r = findNodes({text:"内容预览", maxResults:1});
var n = r.nodes[0];
while (true) { n.isStale(); }
"""),
    ("node.click", """
var r = findNodes({text:"内容预览", maxResults:1});
var n = r.nodes[0];
while (true) { n.click(); }
"""),
    ("node.setText", """
var r = findNodes({text:"内容预览", maxResults:1});
var n = r.nodes[0];
while (true) {
  try { n.setText("t54"); } catch (e) {}
  var t = Date.now();
  while (Date.now() - t < 80) {}
}
"""),
    ("click", """
while (true) { click(5, 1500); }
"""),
    ("swipe", """
swipe(5, 1500, 5, 1550, 1500);
while (true) { click(5, 1500); }
"""),
    ("longPress", """
longPress(5, 1500, 1500);
while (true) { click(5, 1500); }
"""),
]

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


def adb(*args, check=False):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=25)
    except subprocess.TimeoutExpired as e:
        raise AssertionError(f"adb {' '.join(args)} 超时（设备可能已掉线）") from e
    if check and r.returncode != 0:
        raise AssertionError(f"adb {' '.join(args)} 失败: {r.stderr.strip()}")
    return r.stdout


def run_as(*args, check=True):
    return adb("shell", "run-as", PKG, *args, check=check)


def clean_local_files():
    for path in (SCRIPTS_DIR, TEMPLATES_DIR):
        run_as("rm", "-rf", path, check=False)
    for path in (f"{EXTERNAL_FILES}/scripts", f"{EXTERNAL_FILES}/templates"):
        adb("shell", "rm", "-rf", path, check=False)
    adb("shell", "rm", "-f", f"{TMP_DIR}/t54-*", check=False)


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


def make_absent_template(name="t54_tpl.png", size=40):
    rows = []
    seed = 0x1234567
    for y in range(size):
        row = bytearray()
        for x in range(size):
            seed = (seed * 1103515245 + 12345) & 0x7FFFFFFF
            row.extend(((seed >> 8) & 0xFF, (seed >> 16) & 0xFF, (seed >> 24) & 0xFF))
        rows.append(row)
    local = os.path.join(BUILD_TMP, name)
    with open(local, "wb") as f:
        f.write(png_encode_rgb(size, size, rows))
    adb("push", local, f"{TMP_DIR}/{name}", check=True)
    run_as("cp", f"{TMP_DIR}/{name}", f"{TEMPLATES_DIR}/{name}", check=True)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    engine_src = open("core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt").read()
    wait_src = open("core-image/src/main/kotlin/com/scriptlite/image/WaitEngine.kt").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    ids_src = open("app/src/main/res/values/ids.xml").read()
    reader_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeReader.kt").read()
    selector_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/AccessibilityNodeSelector.kt").read()
    matchers_src = open("core-image/src/main/kotlin/com/scriptlite/image/Matchers.kt").read()
    color_src = open("core-image/src/main/kotlin/com/scriptlite/image/ColorMatcher.kt").read()
    multi_src = open("core-image/src/main/kotlin/com/scriptlite/image/MultiColorMatcher.kt").read()
    template_src = open("core-image/src/main/kotlin/com/scriptlite/image/TemplateMatcher.kt").read()
    image_src = open("core-image/src/main/kotlin/com/scriptlite/image/ImageMatcher.kt").read()
    gradle_text = (
        open("gradle/libs.versions.toml").read()
        + open("app/build.gradle.kts").read()
        + open("core-image/build.gradle.kts").read()
        + open("core-a11y/build.gradle.kts").read()
        + open("core-script/build.gradle.kts").read()
    )
    pub_block = host_src.split("publicApis = linkedSetOf(", 1)[1].split("),", 1)[0]
    pub_apis = re.findall(r'"([^"]+)"', pub_block)

    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "WaitEngine 提供统一 awaitInterruptible 分片机制且保留 T42 sleep/waitFor 复用",
            "const val STOP_CHECK_SLICE_MS: Long = 50L" in wait_src
            and "fun awaitInterruptible(" in wait_src
            and "private fun awaitInterruptibly(" in wait_src
            and "onCancelled: (() -> Unit)?" in wait_src
            and "sleepInterruptibly(millisToNanos(ms), stopRequested)" in wait_src
            and "sleepInterruptibly(sleepNanos, stopRequested)" in wait_src
            and "private fun sleepInterruptibly(durationNanos: Long, stopRequested: () -> Boolean): Boolean" in wait_src,
            None,
        ),
        (
            "ScriptHost.captureBlocking/runGesture 统一使用 WaitEngine.awaitInterruptible + 取消请求",
            host_src.count("WaitEngine.awaitInterruptible(") >= 2
            and "onCancelled = { runCatching { request?.cancel() } }" in host_src
            and "request.cancel()" in host_src
            and "onCancelled = { runCatching { request.cancel() } }" in host_src
            and "Thread.sleep" not in host_src,
            host_src.count("WaitEngine.awaitInterruptible("),
        ),
        (
            "ScriptHost 图色/节点/等待/延时全部接入 stopSignal 检查点",
            "stopRequested = { stopSignal() }" in host_src
            and "ImageMatcher.findImage(\n            prepared, source, rect, TemplateMatchConfig(threshold = threshold), stats, RegionLimitConfig(),\n            stopRequested," in host_src
            and "ColorMatcher.findColor(\n            source, color, rect, threshold, stats, RegionLimitConfig(), stopRequested," in host_src
            and "stopRequested = stopRequested," in host_src
            and "AccessibilityNodeSelector.find(\n                selector, limits, maxResults, stopRequested = { stopSignal() }," in host_src
            and "AccessibilityNodeSelector.exists(\n                selector, limits, stopRequested = { stopSignal() }," in host_src
            and "AccessibilityNodeSelector.resolveHandle(\n            handleId, stopRequested = { stopSignal() }," in host_src
            and "AccessibilityNodeSelector.click(handleId, stopRequested = { stopSignal() })" in host_src
            and "AccessibilityNodeSelector.setText(handleId, rawText, stopRequested = { stopSignal() })" in host_src,
            None,
        ),
        (
            "ScriptHost stop 语义：INTERRUPTED 返回 null/无宿主错误并记 outcome=stopped",
            "AccessibilityErrorCode.INTERRUPTED" in host_src
            and 'logBlockingStopped("findNodes", startNanos)' in host_src
            and 'logBlockingStopped("exists", startNanos)' in host_src
            and 'logBlockingStopped("refreshNode", startNanos)' in host_src
            and 'logBlockingStopped("capture", startNanos)' in host_src
            and 'logBlockingStopped(apiName, startNanos)' in host_src
            and "if (stopSignal()) WaitPoll.Miss" in host_src
            and "if (result === null || result === undefined) { return null; }" in host_src,
            None,
        ),
        (
            "core-image 匹配循环带 stop 检查点（findImage/findColor/findMultiColor）",
            "stopRequested: () -> Boolean = { false }" in template_src
            and "stopRequested: () -> Boolean = { false }" in image_src
            and "stopRequested: () -> Boolean = { false }" in color_src
            and "stopRequested: () -> Boolean = { false }" in multi_src
            and "if (stopRequested()) return null" in matchers_src
            and "if (stopRequested()) break" in color_src
            and "if (stopRequested()) break" in multi_src,
            None,
        ),
        (
            "core-a11y 节点遍历/手势回退带 stop 检查点（不新增跨模块依赖）",
            "private val stopRequested: () -> Boolean," in reader_src
            and "if (stopRequested()) {" in reader_src
            and "stopRequested: () -> Boolean = { false }" in selector_src
            and "if (stopRequested()) {" in selector_src
            and "val totalWaitNanos = (timeoutMs + 800L) * 1_000_000L" in selector_src
            and "runCatching { request.cancel() }" in selector_src
            and "AccessibilityErrorCode.INTERRUPTED" in selector_src
            and 'project(":core-image")' not in open("core-a11y/build.gradle.kts").read()
            and 'project(":core-a11y")' not in open("core-image/build.gradle.kts").read(),
            None,
        ),
        (
            "QuickJsScriptEngine：首次 stop 时间戳、重复 stop 幂等、每次求值重置",
            "val stopRequestedAtNanos: Long" in engine_src
            and "if (stopRequested.compareAndSet(false, true))" in engine_src
            and "stopRequestedAtNanosValue = System.nanoTime()" in engine_src
            and "stopRequested.set(false)" in engine_src
            and "stopRequestedAtNanosValue = -1L" in engine_src
            and "runCatching { quickJs.interruptEvaluation() }" in engine_src,
            None,
        ),
        (
            "ScriptDetailActivity 支持重复 stop/结束后 stop 可观测（含响应耗时）",
            "script_detail_stop" in detail_src
            and "script_detail_stop" in ids_src
            and "stop 请求 ${stopRequestCount} 次，响应耗时" in detail_src
            and "状态：未在执行（忽略停止请求）" in detail_src
            and "engineRef?.stop()" in detail_src,
            None,
        ),
        (
            "公开 API 白名单保持 20 项不变",
            pub_apis == PUBLIC_APIS,
            pub_apis,
        ),
        (
            "无新增自检页/OpenCV/新依赖（quickjs 仍为 1.1.4）",
            not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T54Activity.kt")
            and "T54Activity" not in merged
            and "opencv" not in gradle_text.lower()
            and 'quickjs = "1.1.4"' in gradle_text,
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

    lines = ["== ScriptLite :app T54 Manifest / 阻塞中断核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T54-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/源码核对存在失败项，见 docs/evidence/app-T54-manifest-check.txt"
    m3.step(
        f"Manifest/源码核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET；"
        "WaitEngine.awaitInterruptible 统一 50ms 分片并接入 capture/手势/图色/节点/等待/延时；"
        "core-a11y/core-image 无跨模块依赖变化；20 项公开 API 不变；无自检页/新依赖"
    )
    return version


def write_seed(content, remote_name):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, remote_name)
    with open(local, "w") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/{remote_name}", check=True)
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{SCRIPTS_DIR}/{remote_name}", check=True)


def find_page_text(prefix, max_scrolls=26):
    m3.scroll_to_top()
    m3.scroll_to_top()
    for _ in range(max_scrolls):
        nodes = m3.ui_nodes()
        found = next((n["text"] for n in nodes if n["text"].startswith(prefix)), None)
        if found is not None:
            return found
        m3.scroll_down(900)
    raise AssertionError(f"滚动页面未找到文本前缀 {prefix!r}; texts={m3.texts()[:20]}")


def strip_log_prefix(line):
    return re.sub(r"^\[\d{2}:\d{2}:\d{2}\.\d{3}\]\[(?:INFO|WARN|ERROR)\] ", "", line)


def read_finished_status_and_logs():
    log_text = find_page_text("日志：")
    status = find_page_text("状态：")
    lines = [ln for ln in log_text.split("\n") if ln.strip() and ln.strip() != "日志："]
    if lines and lines[0].strip() == "日志：":
        lines = lines[1:]
    return status, lines


def wait_for_status_done(max_wait=4.0):
    deadline = time.time() + max_wait
    while True:
        status, lines = read_finished_status_and_logs()
        if "执行完成" in status or "执行失败" in status:
            return status, lines
        if time.time() >= deadline:
            raise AssertionError(f"脚本在 {max_wait}s 内未结束: status={status} logs={lines[:10]}")


def open_detail_and_buttons(script_name):
    m3.open_script_detail(script_name)
    m3.scroll_to_bottom(6)
    nodes = m3.ui_nodes()
    run_btn = m3.find_text("执行脚本", nodes)
    stop_btn = m3.find_text("停止脚本", nodes)
    if not (run_btn and stop_btn):
        m3.scroll_down(600)
        nodes = m3.ui_nodes()
        run_btn = m3.find_text("执行脚本", nodes)
        stop_btn = m3.find_text("停止脚本", nodes)
    assert run_btn and stop_btn, f"找不到执行/停止按钮；文本={m3.texts(nodes)[:30]}"
    rl, rt, rr, rb = run_btn["bounds"]
    sl, st, sr, sb = stop_btn["bounds"]
    return (rl + rr) // 2, (rt + rb) // 2, (sl + sr) // 2, (st + sb) // 2


def stop_api_measure(script_name, content):
    write_seed(content, script_name)
    run_x, run_y, stop_x, stop_y = open_detail_and_buttons(script_name)
    m3.tap(run_x, run_y, wait=0.0)
    time.sleep(1.0)
    # 运行期间不使用 uiautomator（避免干扰在途无障碍/截图请求），直接点击运行前测得的停止按钮坐标。
    # 日志面板为固定高度可滚动区域，运行中日志增长不会挤压下方执行/停止按钮。
    m3.tap(stop_x, stop_y, wait=0.0)
    status, logs = wait_for_status_done(max_wait=4.0)
    assert "ScriptStoppedException" in status, f"{script_name} 未以 ScriptStoppedException 收尾: {status}\n{logs[:20]}"
    assert "ScriptEvaluationException" not in status, f"{script_name} 出现宿主脚本异常: {status}"
    m = re.search(r"stop 请求 (\d+) 次，响应耗时 (\d+)ms", status)
    assert m, f"{script_name} 状态缺少 stop 响应耗时: {status}"
    requests, response_ms = int(m.group(1)), int(m.group(2))
    assert requests == 1, f"{script_name} stop 请求次数异常: {status}"
    assert 0 <= response_ms < 2000, f"{script_name} stop 响应过慢: {response_ms}ms status={status}"
    plain = [strip_log_prefix(ln) for ln in logs]
    if script_name in ("sleep", "waitColor", "waitMultiColor", "waitImage", "waitExist"):
        api = script_name
        stopped = [ln for ln in plain if ln.startswith(api + " outcome=stopped ")]
        assert stopped, f"{script_name} 缺少 outcome=stopped 日志: {plain[:20]}"
    return response_ms, status, plain


def main():
    global m3
    print("== :app T54 真机验收（统一阻塞 API 中断）==", flush=True)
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
    # 设备掉线时快速失败，避免无超时 adb 命令把验收脚本挂住。
    m3.adb = adb
    stageb.adb = adb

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
    make_absent_template()

    m3.launch_main()
    m3.require_text("隐私说明与权限清单")
    m3.forbid_text("首页")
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
    m3.step("安装并进入主界面：隐私门禁通过，底部四页导航保留")

    enabled, _, _ = stageb.toggle_service(LABEL, True)
    assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
    m3.step("经系统无障碍设置页开启 ScriptLite")

    summary = []
    for name, content in API_SCRIPTS:
        safe = name.replace(".", "_")
        response_ms, status, plain = stop_api_measure(f"t54-{safe}.js", content)
        summary.append((name, response_ms))
        print(f"[stop] api={name} responseMs={response_ms} status={status.splitlines()[0]}", flush=True)
        if name == "sleep":
            m3.shot("app-T54-stop-sleep.png")
    m3.step(
        "逐项真机测量阻塞 API 停止响应（status 记录 stop 请求 1 次、响应耗时均 < 2000ms）："
        + ", ".join(f"{n}={ms}ms" for n, ms in summary)
    )

    # ---------- 重复 stop ----------
    write_seed(SCRIPT_REPEAT_STOP, "t54-repeat-stop.js")
    run_x, run_y, stop_x, stop_y = open_detail_and_buttons("t54-repeat-stop.js")
    m3.tap(run_x, run_y, wait=0.0)
    time.sleep(1.0)
    # 连续注入两次点击（`cmd input` 直接调用系统命令服务，桥接间隔远小于停止响应耗时），
    # 确保两次 requestStop 都落在脚本结束前；旧的 `input` 包装每次启动 app_process 会慢到第二次点击已结束。
    inject = subprocess.run([
        "adb", "shell",
        f"cmd input tap {stop_x} {stop_y}; cmd input tap {stop_x} {stop_y}",
    ], capture_output=True, text=True, timeout=25)
    assert inject.returncode == 0, f"注入重复 stop 点击失败: {inject.stderr.strip()}"
    status, logs = wait_for_status_done(max_wait=4.0)
    m3.shot("app-T54-repeat-stop.png")
    assert "ScriptStoppedException" in status, status
    m = re.search(r"stop 请求 (\d+) 次，响应耗时 (\d+)ms", status)
    assert m, status
    repeat_count, response_ms = int(m.group(1)), int(m.group(2))
    assert repeat_count == 2, f"重复 stop 未被观察为 2 次: {status}"
    assert 0 <= response_ms < 2000, status
    plain = [strip_log_prefix(ln) for ln in logs]
    stopped = [ln for ln in plain if ln.startswith("sleep outcome=stopped ")]
    assert len(stopped) == 1, f"重复 stop 不应产生重复 stopped 日志: {plain}"
    assert not any(ln.startswith("repeat=after") for ln in plain), plain
    m3.step(
        f"重复 stop：并发点击停止按钮 2 次，状态显示 stop 请求 {repeat_count} 次、"
        f"响应耗时 {response_ms}ms（首次计时不被重置），sleep outcome=stopped 仅 1 条，无重复收尾/崩溃"
    )

    # ---------- 脚本结束后的 stop ----------
    write_seed(SCRIPT_NORMAL, "t54-normal.js")
    run_x, run_y, _, _ = open_detail_and_buttons("t54-normal.js")
    m3.tap(run_x, run_y, wait=0.0)
    status, logs = wait_for_status_done(max_wait=4.0)
    assert "执行完成" in status, status
    plain = [strip_log_prefix(ln) for ln in logs]
    assert any("normal=end" in ln for ln in plain), plain
    nodes = m3.ui_nodes()
    stop_btn = m3.find_text("停止脚本", nodes)
    assert stop_btn, f"找不到停止按钮；文本={m3.texts(nodes)[:30]}"
    sl, st, sr, sb = stop_btn["bounds"]
    stop_x, stop_y = (sl + sr) // 2, (st + sb) // 2
    m3.tap(stop_x, stop_y, wait=0.6)
    after_status = find_page_text("状态：")
    assert "未在执行（忽略停止请求）" in after_status, after_status
    log_text = find_page_text("日志：")
    plain_after = [strip_log_prefix(ln) for ln in log_text.split("\n")]
    assert any("normal=end" in ln for ln in plain_after), plain_after[:20]
    assert "ScriptStoppedException" not in after_status, after_status
    m3.shot("app-T54-stop-after-end.png")
    m3.step("脚本结束后的 stop：点击停止被忽略并提示“未在执行（忽略停止请求）”，既有日志保留、无崩溃")

    # ---------- stop 后重跑 ----------
    write_seed(SCRIPT_RERUN, "t54-rerun.js")
    run_x, run_y, _, _ = open_detail_and_buttons("t54-rerun.js")
    m3.tap(run_x, run_y, wait=0.0)
    time.sleep(2.2)
    status, logs = wait_for_status_done(max_wait=4.0)
    assert "执行完成" in status, f"stop 后重跑失败: {status}\n{logs[:20]}"
    plain = [strip_log_prefix(ln) for ln in logs]
    assert any("rerun=start" in ln for ln in plain), plain
    assert any(ln.startswith("sleep outcome=done requestedMs=250") for ln in plain), plain
    assert not any("outcome=stopped" in ln for ln in plain), plain
    rerun_line = next((ln for ln in plain if ln.startswith("rerunDone=")), None)
    assert rerun_line and "ret=undefined" in rerun_line, plain
    m3.shot("app-T54-rerun.png")
    m3.step(f"stop 后重跑：stop 状态已重置，sleep(250) 正常到点返回 outcome=done（{rerun_line}），无残留 stopped")

    # ---------- 清理 ----------
    m3.scroll_to_top()
    enabled, _, _ = stageb.toggle_service(LABEL, False)
    assert f"{PKG}/" not in enabled and enabled.strip() in ("", "null"), enabled
    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    m3.tap_text("脚本", wait=1.3, min_y=2500)
    m3.require_text("共 0 个脚本文件")
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.require_text("共 0 个模板文件")
    m3.tap_text("首页", wait=1.0, min_y=2500)
    m3.step("关闭服务并清理注入文件后恢复空态")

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
