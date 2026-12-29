#!/usr/bin/env python3
""":app T26 真机验收脚本（waitColor / waitMultiColor / waitImage 轮询、超时、可中断）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T26.py docs/evidence/app-T26-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T26-manifest-check.txt
    docs/evidence/app-T26-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       ScriptDetailActivity exported=false、无 OpenCV/新依赖；core-image WaitEngine 正式接口、
       core-script isStopRequested、ScriptHost 17 项公开 API 白名单（含 wait*）、
       详情页“停止脚本”入口存在；
    2. core-image 真机探针（app_process 直接加载 WaitEngine）：
       命中返回、超时 null、pollMs 间隔生效、轮询失败 lastError 后继续、持续失败保留 lastError、
       开始前/等待中 stop 快速返回 null、参数非法抛错、poll 异常传播且 stats 更新、stats 复用重置；
    3. 未开启服务：waitColor/waitMultiColor/waitImage 合法参数抛 NOT_CONNECTED，
       非法 timeoutMs/pollMs/region/color/threshold/offsets/algorithm 可观测报错；
    4. 开启服务后在真实脚本详情页验证：
       - 真实帧纯色块 waitColor / waitMultiColor 命中返回既有坐标/score + wait stats 扩展字段；
       - waitImage 使用真实详情页“返回”按钮裁剪模板命中，模板标识仍为 templates/ 下含扩展名文件名；
       - 超时返回 null；wait stats/日志记录 pollCount、elapsedMs、timeoutMs、pollMs、lastError；
       - 短 pollMs 与长 pollMs 轮询次数不同，轮询间隔生效；
       - 模板路径穿越/缺失、threshold 越界、非法参数均复用既有错误码；
       - 点击“停止脚本”后等待类 API 快速返回（远小于 timeoutMs），日志 outcome=stopped；
    5. 关闭服务并清理注入文件后恢复空态；已安装版本正确；logcat -b crash 无本应用 FATAL。
"""
import glob
import hashlib
import json
import os
import re
import shutil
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
BUILD_TMP = "/tmp/opencode/t26-accept"
PROBE_DEX_REMOTE = f"{TMP_DIR}/t26-probe.dex"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "click", "swipe", "longPress",
]

SCRIPT_OFF_TMPL = """function p(name, fn) {
  try {
    var v = fn();
    log(name + "=OK:" + String(v));
  } catch (e) {
    log(name + "=ERR:" + (e && e.message ? e.message : String(e)));
  }
}
var R = {x:0, y:0, width:100, height:100};
log("conn=" + isConnected());
var pub = %(public_apis)s;
var missing = [];
for (var i = 0; i < pub.length; i++) {
  if (typeof globalThis[pub[i]] !== "function") missing.push(pub[i]);
}
log("pubCount=" + pub.length + " missing=" + missing.join(","));
p("wcOff", function() { return waitColor("#FF0000", R, {timeoutMs:100, pollMs:10}); });
p("wmcOff", function() { return waitMultiColor("#FF0000", [], R, {timeoutMs:100, pollMs:10}); });
p("wiOff", function() { return waitImage("t26-btn.png", R, {timeoutMs:100, pollMs:10}); });
p("negTimeout", function() { return waitColor("#FF0000", R, {timeoutMs:-1}); });
p("zeroPoll", function() { return waitColor("#FF0000", R, {pollMs:0}); });
p("negPoll", function() { return waitColor("#FF0000", R, {pollMs:-1}); });
p("fracTimeout", function() { return waitColor("#FF0000", R, {timeoutMs:1.5}); });
p("strTimeout", function() { return waitColor("#FF0000", R, {timeoutMs:"100"}); });
p("nullPoll", function() { return waitColor("#FF0000", R, {pollMs:null}); });
p("badRegion", function() { return waitColor("#FF0000", {x:0, y:0, width:0, height:10}, {}); });
p("badColor", function() { return waitColor("notcolor", R, {}); });
p("badThr", function() { return waitColor("#FF0000", R, {threshold:"abc"}); });
p("overOffsets", function() {
  return waitMultiColor("#FF0000", [
    [0,0,"#FF0000"],[0,0,"#FF0000"],[0,0,"#FF0000"],
    [0,0,"#FF0000"],[0,0,"#FF0000"],[0,0,"#FF0000"],
    [0,0,"#FF0000"],[0,0,"#FF0000"],[0,0,"#FF0000"]
  ], R, {});
});
p("badAlg", function() { return waitMultiColor("#FF0000", [], R, {algorithm:"NOPE"}); });
p("wiBadRegion", function() {
  return waitImage("t26-btn.png", {x:0, y:0, width:-1, height:10}, {});
});
p("wiBadTimeout", function() { return waitImage("t26-btn.png", R, {timeoutMs:-5}); });
log("doneOff=1");
"""

SCRIPT_MAIN_TMPL = """var R = {x:%(rx)d, y:%(ry)d, width:6, height:6};
var C = "%(color)s";
var INV = "%(inv)s";
var IR = {x:%(irx)d, y:%(iry)d, width:%(irw)d, height:%(irh)d};
var AR = {x:0, y:0, width:300, height:300};
log("conn=" + isConnected());
var wc = waitColor(C, R, {threshold:0, timeoutMs:2000, pollMs:200});
log("wc=" + JSON.stringify(wc));
var wcNull = waitColor(INV, R, {threshold:0, timeoutMs:300, pollMs:100});
log("wcNull=" + (wcNull === null ? "null" : "hit"));
var wcZero = waitColor(C, R, {threshold:0, timeoutMs:0, pollMs:50});
log("wcZero=" + JSON.stringify(wcZero));
var wmc = waitMultiColor(C, [[1,0,C],[0,1,C]], R, {algorithm:"CHANNEL_TOLERANCE", threshold:10, timeoutMs:2000, pollMs:200});
log("wmc=" + JSON.stringify(wmc));
var wmcNull = waitMultiColor(C, [[1,0,INV]], R, {timeoutMs:250, pollMs:50});
log("wmcNull=" + (wmcNull === null ? "null" : "hit"));
var wi = waitImage("t26-btn.png", IR, {timeoutMs:3000, pollMs:200});
log("wi=" + JSON.stringify(wi));
var wiNull = waitImage("t26-absent.png", AR, {timeoutMs:250, pollMs:50});
log("wiNull=" + (wiNull === null ? "null" : "hit"));
var pp1 = waitColor(INV, R, {threshold:0, timeoutMs:900, pollMs:50});
log("pollShort=" + (pp1 === null ? "null" : "hit"));
var pp2 = waitColor(INV, R, {threshold:0, timeoutMs:900, pollMs:800});
log("pollLong=" + (pp2 === null ? "null" : "hit"));
try { waitColor(C, R, {threshold:300, timeoutMs:100}); log("thr=BAD"); }
catch (e) { log("thrErr=" + e.message); }
try {
  waitMultiColor(C, [[0,0,C],[0,0,C],[0,0,C],[0,0,C],[0,0,C],[0,0,C],[0,0,C],[0,0,C],[0,0,C]], R, {});
  log("over=BAD");
} catch (e) { log("overErr=" + e.message); }
try { waitImage("../secret.png", IR, {}); log("trav=BAD"); }
catch (e) { log("travErr=" + e.message); }
try { waitImage("t26-missing.png", IR, {}); log("missing=BAD"); }
catch (e) { log("missingErr=" + e.message); }
try { waitImage("t26-btn.png", IR, {threshold:2.0}); log("imgThr=BAD"); }
catch (e) { log("imgThrErr=" + e.message); }
try { waitColor(C, R, {timeoutMs:-5}); log("neg=BAD"); }
catch (e) { log("negErr=" + e.message); }
log("doneOn=1");
"""

SCRIPT_STOP_TMPL = """var R = {x:%(rx)d, y:%(ry)d, width:6, height:6};
var INV = "%(inv)s";
log("stopScript=start");
var t0 = Date.now();
var r = waitColor(INV, R, {threshold:0, timeoutMs:8000, pollMs:100});
log("stopScript=after:" + (r === null ? "null" : "hit") + ":" + (Date.now() - t0));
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
    adb("shell", "rm", "-f", f"{TMP_DIR}/t26-*", check=False)


def make_checker_png(w, h, cell=6):
    rows = []
    for y in range(h):
        row = bytearray([0])
        for x in range(w):
            if (x // cell + y // cell) % 2 == 0:
                r, g, b = 40, 130, 210
            else:
                r, g, b = 240, 190, 50
            row += bytes([r, g, b, 255])
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(t, d):
        c = t + d
        return struct.pack(">I", len(d)) + c + struct.pack(">I", zlib.crc32(c) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", ihdr)
        + chunk(b"IDAT", zlib.compress(raw, 9))
        + chunk(b"IEND", b"")
    )


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    engine_src = open("core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt").read()
    wait_path = "core-image/src/main/kotlin/com/scriptlite/image/WaitEngine.kt"
    wait_src = open(wait_path).read() if os.path.isfile(wait_path) else ""
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    ids_src = open("app/src/main/res/values/ids.xml").read()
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
            "core-image WaitEngine 正式接口（waitFor/WaitStats/WaitPoll/参数校验）",
            "object WaitEngine" in wait_src
            and "fun <T : Any> waitFor(" in wait_src
            and "class WaitStats" in wait_src
            and "sealed class WaitPoll" in wait_src
            and "fun validateParameters(timeoutMs: Long, pollMs: Long)" in wait_src
            and "STOP_CHECK_SLICE_MS" in wait_src,
            wait_path,
        ),
        (
            "core-script 暴露 isStopRequested 停止信号",
            "val isStopRequested: Boolean" in engine_src and "stopRequested.get()" in engine_src,
            None,
        ),
        (
            "ScriptHost wait APIs 进入公开/内部白名单与 PRELUDE",
            "val API_WHITELIST: ScriptApiWhitelist = ScriptApiWhitelist(" in host_src
            and all(f'"{api}"' in host_src for api in PUBLIC_APIS)
            and all(f'"__sl_{api}"' in host_src for api in ("waitColor", "waitMultiColor", "waitImage"))
            and "__sl.waitColor = __sl_waitColor;" in host_src
            and "__sl.waitMultiColor = __sl_waitMultiColor;" in host_src
            and "__sl.waitImage = __sl_waitImage;" in host_src
            and "globalThis.waitImage = function(templateName, region, options)" in host_src
            and "WaitEngine.waitFor" in host_src,
            None,
        ),
        (
            "ScriptDetailActivity 提供停止入口并调用 engine.stop()",
            "script_detail_stop" in detail_src
            and "private fun requestStop()" in detail_src
            and "engineRef?.stop()" in detail_src
            and "script_detail_stop" in ids_src,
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

    lines = ["== ScriptLite :app T26 Manifest / 等待类 API 核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T26-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/等待类 API 核对存在失败项，见 docs/evidence/app-T26-manifest-check.txt"
    m3.step(
        f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、"
        "WaitEngine 接口、isStopRequested、ScriptHost 17 项公开白名单、详情页停止入口、无 OpenCV/新依赖"
    )
    return version


def run_core_probe():
    """编译 T26CoreProbe（Java 探针）→ d8 → 真机 app_process 直接验证 WaitEngine。"""
    jdk_home = os.environ.get("JAVA_HOME", "/home/laoban/Downloads/jdk21")
    javac = os.path.join(jdk_home, "bin", "javac")
    jar_tool = os.path.join(jdk_home, "bin", "jar")
    if not os.path.isfile(javac):
        javac = shutil.which("javac")
        jar_tool = shutil.which("jar")
    assert javac and jar_tool, f"找不到 javac/jar（JAVA_HOME={jdk_home}）"

    d8 = "/home/laoban/Android/Sdk/build-tools/35.0.0/d8"
    android_jar = "/home/laoban/Android/Sdk/platforms/android-35/android.jar"
    core_classes = "core-image/build/tmp/kotlin-classes/debug"
    probe_src = "scripts/t26_core_probe/T26CoreProbe.java"
    assert os.path.isfile(d8), d8
    assert os.path.isfile(android_jar), android_jar
    assert os.path.isdir(core_classes), f"缺少 {core_classes}，请先执行 :app:assembleDebug"
    stdlib_jars = glob.glob(
        os.path.expanduser(
            "~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.4.21/*/kotlin-stdlib-2.4.21.jar"
        )
    )
    assert stdlib_jars, "找不到 kotlin-stdlib-2.4.21.jar（Gradle 缓存）"
    stdlib_jar = stdlib_jars[0]

    shutil.rmtree(BUILD_TMP, ignore_errors=True)
    classes_out = os.path.join(BUILD_TMP, "classes")
    dex_out = os.path.join(BUILD_TMP, "dex")
    os.makedirs(classes_out)
    os.makedirs(dex_out)

    def run_cmd(cmd, what):
        r = subprocess.run(cmd, capture_output=True, text=True)
        if r.returncode != 0:
            print(f"[core-probe] {what} 失败 rc={r.returncode}", flush=True)
            print((r.stdout + "\n" + r.stderr)[-4000:], flush=True)
            raise AssertionError(f"{what} 失败")
        return r

    run_cmd(
        [
            javac, "-encoding", "UTF-8", "-source", "17", "-target", "17",
            "-cp", f"{core_classes}:{android_jar}:{stdlib_jar}", "-d", classes_out, probe_src,
        ],
        "javac T26CoreProbe",
    )
    probe_jar = os.path.join(BUILD_TMP, "probe.jar")
    core_jar = os.path.join(BUILD_TMP, "core-image.jar")
    run_cmd([jar_tool, "cf", probe_jar, "-C", classes_out, "."], "jar probe")
    run_cmd([jar_tool, "cf", core_jar, "-C", core_classes, "."], "jar core-image")
    run_cmd(
        [
            d8, "--release", "--min-api", "30", "--lib", android_jar,
            "--output", dex_out, probe_jar, core_jar, stdlib_jar,
        ],
        "d8 dex",
    )
    dex_file = os.path.join(dex_out, "classes.dex")
    assert os.path.isfile(dex_file), "d8 未产出 classes.dex"
    adb("push", dex_file, PROBE_DEX_REMOTE, check=True)
    out = subprocess.run(
        ["adb", "shell", f"CLASSPATH={PROBE_DEX_REMOTE} app_process /system/bin T26CoreProbe"],
        capture_output=True,
        text=True,
    )
    combined = out.stdout + out.stderr
    print("== core-image WaitEngine 真机探针（app_process 直接加载 core-image）==", flush=True)
    print(combined.rstrip(), flush=True)
    assert out.returncode == 0, f"core 探针退出码 {out.returncode}"
    assert "CORE RESULT: ALL PASS" in combined, "core 探针未通过"
    m3.step(
        "core-image WaitEngine 真机探针全部通过：命中/超时/pollMs 间隔/失败 lastError/stop 快速打断/"
        "参数校验/异常路径/stats 复用"
    )


def write_seed(content, remote_name, subdir="scripts"):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, remote_name)
    with open(local, "w") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/{remote_name}", check=True)
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{INTERNAL_FILES}/{subdir}/{remote_name}", check=True)


def push_file(local_path, remote_name, subdir):
    adb("push", local_path, f"{TMP_DIR}/{remote_name}", check=True)
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{INTERNAL_FILES}/{subdir}/{remote_name}", check=True)


def find_page_text(prefix, max_scrolls=14):
    """脚本结束后滚动页面查找以 prefix 开头的文本（长日志会把状态/日志推到视口外）。"""
    m3.scroll_to_top()
    for _ in range(max_scrolls):
        nodes = m3.ui_nodes()
        found = next((n["text"] for n in nodes if n["text"].startswith(prefix)), None)
        if found is not None:
            return found
        m3.scroll_down(800)
    raise AssertionError(f"滚动页面未找到文本前缀 {prefix!r}; texts={m3.texts()[:20]}")


def read_finished_status_and_logs():
    log_text = find_page_text("日志：")
    status = find_page_text("状态：")
    lines = [
        re.sub(r"^\[\d{2}:\d{2}:\d{2}\.\d{3}\]\[(?:INFO|WARN|ERROR)\] ", "", ln)
        for ln in log_text.split("\n")
        if ln.strip() and ln.strip() != "日志："
    ]
    return status, lines


def run_script_and_read(script_name, expected_marker="doneOn=1", wait_s=14.0):
    """点击执行后静默等待脚本完成再读取状态/日志。

    注意：本机（Honor API 37）上运行 `uiautomator dump` 会短暂解绑已开启的无障碍服务，
    导致脚本等待期间的截图回调拿到 NOT_CONNECTED。因此脚本运行期间**不能**用 uiautomator 轮询界面，
    只能按脚本最大耗时静默等待，完成后再读取一次状态/日志（生产执行路径不受影响）。
    """
    nodes = m3.ui_nodes()
    btn = m3.find_text("执行脚本", nodes)
    assert btn, f"找不到执行按钮；文本={m3.texts(nodes)[:40]}"
    l, t, r, b = btn["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=0.4)
    time.sleep(wait_s)
    status, lines = read_finished_status_and_logs()
    assert "执行完成" in status or "执行失败" in status, (
        f"脚本在 {wait_s}s 内未结束: status={status}"
    )
    if expected_marker and "执行完成" in status:
        assert any(expected_marker in ln for ln in lines), f"缺少日志标记 {expected_marker}: {lines}"
    return status, lines


def parse_kv_logs(logs):
    values = {}
    for ln in logs:
        if "=" in ln:
            key, value = ln.split("=", 1)
            values[key] = value
    return values


def find_uniform_block(w, h, rows, nodes, size=12):
    blocked = []
    for n in nodes:
        if not (n["text"] or n["desc"]):
            continue
        l, t, r, b = n["bounds"]
        blocked.append((l - 16, t - 16, r + 16, b + 16))

    def intersects(x0, y0, x1, y1):
        for l, t, r, b in blocked:
            if x0 < r and x1 > l and y0 < b and y1 > t:
                return True
        return False

    for y in range(200, h - 260, 8):
        for x in range(16, w - 16 - size, 8):
            if intersects(x, y, x + size, y + size):
                continue
            px = rows[y][x * 4:x * 4 + 4]
            if px[3] == 0:
                continue
            expected = px * size
            ok = True
            for dy in range(size):
                if rows[y + dy][x * 4:(x + size) * 4] != expected:
                    ok = False
                    break
            if ok:
                return x, y, px[0], px[1], px[2]
    return None


def parse_wait_line(line):
    """解析 ScriptHost 等待日志：`waitColor outcome=hit pollCount=1 elapsedMs=... ...`"""
    m = re.match(
        r"^(waitColor|waitMultiColor|waitImage) outcome=(\w+) pollCount=(\d+) "
        r"elapsedMs=([0-9.]+) timeoutMs=(\d+) pollMs=(\d+) lastError=(.*?)( x=-?\d+ y=-?\d+ score=[0-9.]+)?$",
        line.strip(),
    )
    assert m, f"等待日志格式不符: {line}"
    return {
        "api": m.group(1),
        "outcome": m.group(2),
        "pollCount": int(m.group(3)),
        "elapsedMs": float(m.group(4)),
        "timeoutMs": int(m.group(5)),
        "pollMs": int(m.group(6)),
        "lastError": m.group(7),
        "coords": m.group(8) or "",
    }


def json_log(logs, prefix):
    line = next((ln for ln in logs if ln.startswith(prefix)), None)
    assert line, f"缺少日志 {prefix}: {logs}"
    assert line != prefix + "null", f"{prefix} 不应为 null: {logs}"
    return json.loads(line[len(prefix):])


def main():
    global m3
    print("== :app T26 真机验收（waitColor/waitMultiColor/waitImage 轮询、超时、可中断）==", flush=True)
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

    # ---------- core-image WaitEngine 真机探针 ----------
    try:
        run_core_probe()
    finally:
        adb("shell", "rm", "-f", PROBE_DEX_REMOTE, check=False)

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
    m3.shot("app-T26-privacy.png")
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
    m3.shot("app-T26-home.png")
    m3.step("同意隐私说明后进入主界面：底部四页导航保留")

    # ---------- 2. 未连接与非法参数失败路径 ----------
    write_seed(SCRIPT_OFF_TMPL % {"public_apis": json.dumps(PUBLIC_APIS)}, "t26-off.js")
    m3.open_script_detail("t26-off.js")
    nodes = m3.ui_nodes()
    assert m3.find_text("停止脚本", nodes), f"详情页缺少停止按钮；文本={m3.texts(nodes)[:40]}"
    status, logs = run_script_and_read("t26-off.js", "doneOff=1", wait_s=3.0)
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T26-off.png")
    m3.assert_logs(
        logs,
        {
            "连接状态可用": "conn=false",
            "17 个公开 API 均可见": f"pubCount={len(PUBLIC_APIS)} missing=",
            "waitColor 未连接 NOT_CONNECTED": "wcOff=ERR:NOT_CONNECTED:",
            "waitMultiColor 未连接 NOT_CONNECTED": "wmcOff=ERR:NOT_CONNECTED:",
            "waitImage 未连接 NOT_CONNECTED": "wiOff=ERR:NOT_CONNECTED:",
            "timeoutMs<0 INVALID_ARGUMENT": "negTimeout=ERR:INVALID_ARGUMENT:",
            "pollMs=0 INVALID_ARGUMENT": "zeroPoll=ERR:INVALID_ARGUMENT:",
            "pollMs<0 INVALID_ARGUMENT": "negPoll=ERR:INVALID_ARGUMENT:",
            "非整数 timeoutMs INVALID_ARGUMENT": "fracTimeout=ERR:INVALID_ARGUMENT:",
            "字符串 timeoutMs INVALID_ARGUMENT": "strTimeout=ERR:INVALID_ARGUMENT:",
            "null pollMs INVALID_ARGUMENT": "nullPoll=ERR:INVALID_ARGUMENT:",
            "非法 region INVALID_REGION": "badRegion=ERR:INVALID_REGION:",
            "非法 color INVALID_ARGUMENT": "badColor=ERR:INVALID_ARGUMENT:",
            "非法 threshold INVALID_ARGUMENT": "badThr=ERR:INVALID_ARGUMENT:",
            "偏移点 >8 INVALID_ARGUMENT": "overOffsets=ERR:INVALID_ARGUMENT:",
            "非法 algorithm INVALID_ARGUMENT": "badAlg=ERR:INVALID_ARGUMENT:",
            "waitImage 非法 region INVALID_REGION": "wiBadRegion=ERR:INVALID_REGION:",
            "waitImage 非法 timeoutMs INVALID_ARGUMENT": "wiBadTimeout=ERR:INVALID_ARGUMENT:",
        },
        {"脚本不应中途失败": "doneOff=BAD"},
    )
    values = parse_kv_logs(logs)
    assert values.get("pubCount") == f"{len(PUBLIC_APIS)} missing=", (values.get("pubCount"), logs)
    assert "timeoutMs" in values.get("negTimeout", ""), values.get("negTimeout")
    assert "pollMs" in values.get("zeroPoll", "") or "pollMs" in values.get("negPoll", ""), logs
    assert "8" in values.get("overOffsets", ""), values.get("overOffsets")
    m3.step(
        "未开启服务：17 个公开 API 可见，waitColor/waitMultiColor/waitImage 合法参数抛 NOT_CONNECTED；"
        "非法 timeoutMs/pollMs/region/color/threshold/offset/algorithm 均按既有错误码可观测报错"
    )

    # ---------- 3. 经系统无障碍设置页开启服务 ----------
    enabled, _, _ = stageb.toggle_service(LABEL, True)
    assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
    m3.shot("app-T26-settings.png")
    m3.step("经系统无障碍设置页开启 ScriptLite")

    # ---------- 4. 准备真实模板/纯色块并执行主验证脚本 ----------
    write_seed("// probe\n" * 36, "t26-main.js")
    nodes = m3.open_script_detail("t26-main.js")
    live = subprocess.check_output(["adb", "exec-out", "screencap", "-p"])
    w, h, rows = m3.png_decode(live)
    block = find_uniform_block(w, h, rows, nodes, size=12)
    assert block is not None, "详情页截图中未找到 12×12 纯色块"
    bx, by, cr, cg, cb = block
    color = "#%02X%02X%02X" % (cr, cg, cb)
    inv = "#%02X%02X%02X" % ((cr + 128) % 256, (cg + 128) % 256, (cb + 128) % 256)
    rx, ry = bx + 2, by + 2
    print(f"[pixel-block] uniform 12x12 at ({bx},{by}) color={color} region=({rx},{ry},6,6)", flush=True)

    back = m3.find_text("返回", nodes)
    assert back, f"详情页缺少返回按钮；文本={m3.texts(nodes)[:40]}"
    bl, bt, br, bb = back["bounds"]
    tpl_pad = 10
    tpl_box = (
        max(0, bl - tpl_pad), max(0, bt - tpl_pad),
        min(w, br + tpl_pad), min(h, bb + tpl_pad),
    )
    with open(os.path.join(BUILD_TMP, "t26-btn.png"), "wb") as f:
        f.write(m3.png_crop_encode(w, h, rows, tpl_box))
    push_file(os.path.join(BUILD_TMP, "t26-btn.png"), "t26-btn.png", "templates")

    # 非同屏的棋盘模板：用于 waitImage 超时返回 null
    absent_path = os.path.join(BUILD_TMP, "t26-absent.png")
    with open(absent_path, "wb") as f:
        f.write(make_checker_png(24, 24, 6))
    push_file(absent_path, "t26-absent.png", "templates")

    img_region = (
        max(0, bl - 40), max(0, bt - 40),
        min(w, br + 40), min(h, bb + 40),
    )
    irx, iry = img_region[0], img_region[1]
    irw, irh = img_region[2] - img_region[0], img_region[3] - img_region[1]
    assert irw * irh < 1_000_000, f"找图区域过大: {irw}x{irh}"
    print(
        f"[template] t26-btn.png crop={tpl_box} size={tpl_box[2]-tpl_box[0]}x{tpl_box[3]-tpl_box[1]} "
        f"region=({irx},{iry},{irw},{irh})",
        flush=True,
    )

    script_main = SCRIPT_MAIN_TMPL % {
        "rx": rx, "ry": ry, "color": color, "inv": inv,
        "irx": irx, "iry": iry, "irw": irw, "irh": irh,
    }
    m3.launch_main()
    write_seed(script_main, "t26-main.js")
    m3.open_script_detail("t26-main.js")
    final_shot = subprocess.check_output(["adb", "exec-out", "screencap", "-p"])
    fw, fh, frows = m3.png_decode(final_shot)
    expected_px = bytes([cr, cg, cb, 255]) * 12
    for dy in range(12):
        assert frows[by + dy][bx * 4:(bx + 12) * 4] == expected_px, (
            f"最终详情页纯色块 ({bx},{by}) 颜色发生变化，拒绝继续"
        )

    status, logs = run_script_and_read("t26-main.js", "doneOn=1", wait_s=14.0)
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T26-main.png")
    m3.assert_logs(
        logs,
        {
            "connected=true": "conn=true",
            "waitColor 超时 null": "wcNull=null",
            "waitMultiColor 超时 null": "wmcNull=null",
            "waitImage 超时 null": "wiNull=null",
            "短间隔轮询返回 null": "pollShort=null",
            "长间隔轮询返回 null": "pollLong=null",
            "waitColor threshold 越界 INVALID_ARGUMENT": "thrErr=INVALID_ARGUMENT:",
            "waitMultiColor 偏移点 >8 INVALID_ARGUMENT": "overErr=INVALID_ARGUMENT:",
            "waitImage 路径穿越 INVALID_ARGUMENT": "travErr=INVALID_ARGUMENT:",
            "waitImage 缺失模板 TEMPLATE_NOT_FOUND": "missingErr=TEMPLATE_NOT_FOUND",
            "waitImage threshold 越界 INVALID_ARGUMENT": "imgThrErr=INVALID_ARGUMENT:",
            "waitColor 负 timeout INVALID_ARGUMENT": "negErr=INVALID_ARGUMENT:",
        },
        {
            "waitColor 不应中途失败": "thr=BAD",
            "waitMultiColor 不应中途失败": "over=BAD",
            "waitImage 路径穿越不应成功": "trav=BAD",
            "缺失模板不应成功": "missing=BAD",
            "waitImage threshold 不应成功": "imgThr=BAD",
            "负 timeout 不应成功": "neg=BAD",
        },
    )

    def check_wait_fields(obj, timeout_ms, poll_ms, label):
        assert obj.get("wait"), f"{label} 缺少 wait stats: {obj}"
        wait = obj["wait"]
        for key in (
            "outcome", "hit", "timedOut", "stopped", "pollCount",
            "elapsedMs", "timeoutMs", "pollMs", "lastError",
        ):
            assert key in wait, f"{label} wait stats 缺少字段 {key}: {wait}"
        assert wait["outcome"] == "hit" and wait["hit"] is True, wait
        assert wait["timedOut"] is False and wait["stopped"] is False, wait
        assert wait["timeoutMs"] == timeout_ms and wait["pollMs"] == poll_ms, wait
        assert wait["pollCount"] >= 1 and wait["elapsedMs"] >= 0, wait
        assert wait["lastError"] is None, wait

    wc = json_log(logs, "wc=")
    for key in ("x", "y", "score", "color", "threshold", "region", "elapsedMs", "scannedPixels"):
        assert key in wc, f"waitColor 命中缺少既有字段 {key}: {wc}"
    assert wc["x"] == rx and wc["y"] == ry and abs(wc["score"] - 1.0) < 1e-6, wc
    assert wc["color"] == color and wc["threshold"] == 0, wc
    check_wait_fields(wc, 2000, 200, "waitColor")

    wc_zero = json_log(logs, "wcZero=")
    assert wc_zero["x"] == rx and wc_zero["y"] == ry, wc_zero
    check_wait_fields(wc_zero, 0, 50, "waitColor(timeout=0)")

    wmc = json_log(logs, "wmc=")
    for key in (
        "x", "y", "score", "firstColor", "offsetCount", "algorithm", "threshold",
        "region", "elapsedMs", "scannedPixels", "baseCandidates", "offsetChecks",
    ):
        assert key in wmc, f"waitMultiColor 命中缺少既有字段 {key}: {wmc}"
    assert wmc["x"] == rx and wmc["y"] == ry and abs(wmc["score"] - 1.0) < 1e-6, wmc
    assert wmc["firstColor"] == color and wmc["offsetCount"] == 2, wmc
    assert wmc["algorithm"] == "CHANNEL_TOLERANCE" and abs(wmc["threshold"] - 10.0) < 1e-9, wmc
    check_wait_fields(wmc, 2000, 200, "waitMultiColor")

    wi = json_log(logs, "wi=")
    for key in (
        "x", "y", "width", "height", "score", "region", "algorithm",
        "threshold", "elapsedMs", "searchedPixels",
    ):
        assert key in wi, f"waitImage 命中缺少既有字段 {key}: {wi}"
    assert abs(wi["x"] - tpl_box[0]) <= 2 and abs(wi["y"] - tpl_box[1]) <= 2, (
        f"waitImage 坐标与模板裁剪原点不一致: hit=({wi['x']},{wi['y']}) crop=({tpl_box[0]},{tpl_box[1]})"
    )
    assert wi["width"] == tpl_box[2] - tpl_box[0] and wi["height"] == tpl_box[3] - tpl_box[1], wi
    assert wi["score"] >= 0.90 and wi["algorithm"] == "NCC", wi
    assert abs(wi["threshold"] - 0.90) < 1e-6, wi
    check_wait_fields(wi, 3000, 200, "waitImage")
    m3.step(
        f"waitColor/waitMultiColor 命中 ({rx},{ry})；waitImage 命中 ({wi['x']},{wi['y']}) "
        f"score={wi['score']:.4f}，既有稳定/扩展字段与 wait stats 齐全"
    )

    wait_lines = [parse_wait_line(ln) for ln in logs if ln.startswith(("waitColor ", "waitMultiColor ", "waitImage "))]
    assert wait_lines, f"缺少等待日志: {logs}"
    for entry in wait_lines:
        assert entry["pollCount"] >= 1, entry
        assert entry["elapsedMs"] >= 0, entry

    def find_wait(api, outcome, timeout_ms, poll_ms):
        matches = [
            e for e in wait_lines
            if e["api"] == api and e["outcome"] == outcome
            and e["timeoutMs"] == timeout_ms and e["pollMs"] == poll_ms
        ]
        assert matches, f"缺少等待日志 {api} outcome={outcome} timeoutMs={timeout_ms} pollMs={poll_ms}: {wait_lines}"
        return matches

    hit_wc = find_wait("waitColor", "hit", 2000, 200)[0]
    assert hit_wc["lastError"] == "none" and f"x={rx} y={ry}" in hit_wc["coords"], hit_wc
    hit_wmc = find_wait("waitMultiColor", "hit", 2000, 200)[0]
    assert f"x={rx} y={ry}" in hit_wmc["coords"], hit_wmc
    hit_wi = find_wait("waitImage", "hit", 3000, 200)[0]
    assert hit_wi["coords"] and hit_wi["lastError"] == "none", hit_wi

    to_wc = find_wait("waitColor", "timeout", 300, 100)[0]
    to_wmc = find_wait("waitMultiColor", "timeout", 250, 50)[0]
    to_wi = find_wait("waitImage", "timeout", 250, 50)[0]
    for entry in (to_wc, to_wmc, to_wi):
        assert entry["lastError"] == "none", entry
        assert entry["elapsedMs"] >= entry["timeoutMs"] - 20.0, entry
    m3.step(
        "超时返回 null；日志记录 outcome=timeout、pollCount、elapsedMs（覆盖 timeoutMs）、"
        "timeoutMs、pollMs、lastError=none"
    )

    poll_short = find_wait("waitColor", "timeout", 900, 50)[0]
    poll_long = find_wait("waitColor", "timeout", 900, 800)[0]
    assert poll_short["pollCount"] >= 2, poll_short
    assert poll_long["pollCount"] == 1, poll_long
    assert poll_short["pollCount"] > poll_long["pollCount"], (poll_short, poll_long)
    assert poll_short["elapsedMs"] >= 880.0 and poll_long["elapsedMs"] >= 880.0, (poll_short, poll_long)
    m3.step(
        f"轮询间隔生效：同为 900ms 超时，pollMs=50 轮询 {poll_short['pollCount']} 次，"
        f"pollMs=800 仅轮询 {poll_long['pollCount']} 次，耗时分别约 {poll_short['elapsedMs']:.0f}/"
        f"{poll_long['elapsedMs']:.0f}ms"
    )

    values = parse_kv_logs(logs)
    assert "INVALID_ARGUMENT" in values.get("thrErr", "") and "threshold" in values.get("thrErr", ""), logs
    assert "INVALID_ARGUMENT" in values.get("overErr", "") and "8" in values.get("overErr", ""), logs
    assert "INVALID_ARGUMENT" in values.get("travErr", ""), logs
    assert values.get("missingErr", "").startswith("TEMPLATE_NOT_FOUND"), logs
    assert "INVALID_ARGUMENT" in values.get("imgThrErr", "") and "threshold" in values.get("imgThrErr", ""), logs
    assert "INVALID_ARGUMENT" in values.get("negErr", "") and "timeoutMs" in values.get("negErr", ""), logs
    m3.step(
        "已连接失败路径复用既有错误码：threshold 越界/偏移 >8/负 timeout INVALID_ARGUMENT、"
        "模板路径穿越 INVALID_ARGUMENT、未知模板 TEMPLATE_NOT_FOUND"
    )

    # ---------- 5. stop 打断等待（真实点击“停止脚本”） ----------
    # 运行期间不能用 uiautomator 重新定位按钮（会临时解绑无障碍服务），
    # 因此先滚到页面底部记录按钮坐标（底部布局固定），运行后用 input swipe 滚到底再点同一坐标。
    script_stop = SCRIPT_STOP_TMPL % {"rx": rx, "ry": ry, "inv": inv}
    write_seed(script_stop, "t26-stop.js")
    m3.open_script_detail("t26-stop.js")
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
    # 日志新增一行使内容变高：轻滑到底，让底部按钮回到与预记录一致的屏幕位置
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
    m3.shot("app-T26-stop.png")
    m3.assert_logs(
        stop_logs,
        {"停止前已输出日志": "stopScript=start"},
        {"点击停止后不应命中": "stopScript=BAD"},
    )
    stop_wait = [
        parse_wait_line(ln) for ln in stop_logs
        if ln.startswith("waitColor ")
    ]
    assert stop_wait, f"缺少 stop 等待日志: {stop_logs}"
    sw = stop_wait[0]
    assert sw["outcome"] == "stopped" and sw["timeoutMs"] == 8000 and sw["pollMs"] == 100, sw
    assert sw["lastError"] == "none", sw
    assert sw["elapsedMs"] < 3500.0, sw
    m3.step(
        f"点击“停止脚本”后等待类 API 快速返回：{stop_elapsed:.2f}s 内结束（timeoutMs=8000），"
        f"日志 outcome=stopped pollCount={sw['pollCount']} elapsedMs={sw['elapsedMs']:.1f} 远小于超时"
    )

    # ---------- 6. 清理并恢复设备状态 ----------
    m3.scroll_to_top()
    enabled, _, _ = stageb.toggle_service(LABEL, False)
    assert f"{PKG}/" not in enabled and enabled.strip() in ("", "null"), enabled
    m3.shot("app-T26-after-cleanup-settings.png")

    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    m3.tap_text("脚本", wait=1.3, min_y=2500)
    m3.require_text("共 0 个脚本文件")
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.require_text("共 0 个模板文件")
    m3.tap_text("首页", wait=1.0, min_y=2500)
    m3.shot("app-T26-home-final.png")
    m3.step("关闭服务并清理注入文件后：脚本页/模板页恢复空态，设备状态恢复初始")

    installed_version = ""
    for line in adb("shell", "dumpsys", "package", PKG).splitlines():
        if "versionName=" in line:
            installed_version = line.split("versionName=")[1].strip()
            break
    assert installed_version == EXPECTED_VERSION, installed_version
    m3.step(f"已安装 APK 版本号为 {installed_version}")

    crash = adb("logcat", "-b", "crash", "-d")
    bad = [line for line in crash.splitlines() if "FATAL EXCEPTION" in line or PKG in line]
    assert not bad, f"logcat crash 缓冲存在本应用崩溃记录: {bad[:10]}"
    print("[crash] logcat -b crash 无本应用 FATAL 记录", flush=True)

    print("RESULT: ALL PASS", flush=True)


if __name__ == "__main__":
    main()
