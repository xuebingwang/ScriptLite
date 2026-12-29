#!/usr/bin/env python3
""":app T55 真机验收脚本（日志回调 / 错误堆栈 / 实时日志面板 / 大日志上限）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T55.py docs/evidence/app-T55-真机验收.txt

验收内容：
    1. Manifest/源码核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       ScriptDetailActivity exported=false；ScriptLog 定义 INFO/WARN/ERROR、时间戳格式
       `[HH:mm:ss.SSS][LEVEL]`、2000 行 / 512KiB / 单条 4096 字符上限与 clear/snapshot；
       ScriptHost 统一附加顺序号/时间戳/级别并回调 onLog，异常写入 ERROR 摘要；
       ScriptDetailActivity 使用 ScriptLogBuffer、主线程合并增量渲染、清空按钮
       script_detail_log_clear、ScriptEvaluationException 文件/行/列/堆栈展示；
       20 项公开 API 不变、无新增自检页/OpenCV/新依赖；
    2. 实时日志：脚本执行期间读取界面，确认尚未结束时已显示日志 rt-1，随后实时追加 rt-2，
       完成前不出现 rt-end；最终日志按产生顺序排列，含级别与毫秒时间戳且时间单调不减；
    3. 清空日志：脚本运行中点击“清空日志”，界面立即显示“（已清空）”且旧日志消失；
       清空后脚本继续产生的新日志实时追加，旧日志不会复活；
    4. 错误堆栈：脚本含 INFO 日志、WARN 日志（sleep(-1) 被 catch）与运行期异常；
       状态栏完整显示 ScriptEvaluationException、文件/行/列/堆栈；日志完整保留异常前日志，
       并新增 `[ERROR] 脚本异常 ScriptEvaluationException ... file=... line=... column=... stack=...`；
    5. 大日志保护：连续输出 2300 条日志后仅保留最新 2000 条并显示“已省略最旧 300 条”；
       单条 6000+ 字符日志被截断为 4096 字符以内并显示“单条日志已截断”/“1 条超长日志已截断”；
    6. 关闭无障碍服务并清理注入脚本，恢复空态；logcat -b crash 无本应用 FATAL。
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
BUILD_TMP = "/tmp/opencode/t55-accept"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "exists", "waitExist",
    "click", "swipe", "longPress", "sleep",
]

LOG_LINE_RE = re.compile(r"^\[(\d{2}:\d{2}:\d{2}\.\d{3})\]\[(INFO|WARN|ERROR)\] (.*)$")

SCRIPT_REALTIME = """
log("rt-1");
sleep(6000);
log("rt-2");
sleep(6000);
log("rt-end");
"""

SCRIPT_CLEAR = """
log("clr-before");
sleep(12000);
log("clr-after");
log("clr-end");
"""

SCRIPT_ERROR = """
log("err-before");
try { sleep(-1); } catch (e) {}
var obj = null;
obj.foo();
"""

SCRIPT_BIG_LINES = """
for (var i = 0; i < 2300; i++) { log("big-" + i); }
"""

SCRIPT_LONG_ENTRY = """
var s = "";
for (var i = 0; i < 6000; i++) { s += "A"; }
log("long=" + s);
log("long=done");
"""


def adb(*args, check=False):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=30)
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


def clean_local_files():
    for path in (SCRIPTS_DIR, TEMPLATES_DIR):
        run_as("rm", "-rf", path, check=False)
    for path in (f"{EXTERNAL_FILES}/scripts", f"{EXTERNAL_FILES}/templates"):
        adb("shell", "rm", "-rf", path, check=False)
    adb("shell", "rm", "-f", f"{TMP_DIR}/t55-*", check=False)


def write_only_script(content, remote_name):
    os.makedirs(BUILD_TMP, exist_ok=True)
    run_as("rm", "-rf", SCRIPTS_DIR, check=False)
    run_as("mkdir", "-p", SCRIPTS_DIR, check=True)
    local = os.path.join(BUILD_TMP, remote_name)
    with open(local, "w") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/{remote_name}", check=True)
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{SCRIPTS_DIR}/{remote_name}", check=True)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    log_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptLog.kt").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    ids_src = open("app/src/main/res/values/ids.xml").read()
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
            "ScriptLog：级别/时间戳格式/有界缓冲上限/省略计数/清空与快照",
            "enum class ScriptLogLevel" in log_src
            and 'INFO("INFO")' in log_src
            and 'WARN("WARN")' in log_src
            and 'ERROR("ERROR")' in log_src
            and 'ofPattern("HH:mm:ss.SSS"' in log_src
            and "const val MAX_LOG_LINES: Int = 2000" in log_src
            and "const val MAX_LOG_CHARS: Int = 512 * 1024" in log_src
            and "const val MAX_ENTRY_CHARS: Int = 4096" in log_src
            and "while (entries.size > maxLines || (totalChars > maxChars && entries.size > 1))" in log_src
            and "droppedCount++" in log_src
            and "truncatedEntries++" in log_src
            and "fun clear()" in log_src
            and "fun snapshot(): Snapshot" in log_src,
            None,
        ),
        (
            "ScriptHost：统一日志出口附加顺序号/时间戳/级别并支持异常 ERROR 摘要",
            "private val onLog: (ScriptLogEntry) -> Unit" in host_src
            and "ScriptLogEntry(logSequence.getAndIncrement(), System.currentTimeMillis(), level, message)" in host_src
            and "fun logError(message: String)" in host_src
            and "host.logError(exceptionLogSummary(e))" in detail_src,
            None,
        ),
        (
            "ScriptDetailActivity：ScriptLogBuffer + 主线程合并实时渲染 + 清空按钮 + 异常堆栈展示",
            "private var activeLogBuffer = ScriptLogBuffer()" in detail_src
            and "private val mainHandler = Handler(Looper.getMainLooper())" in detail_src
            and "private val renderScheduled = AtomicBoolean(false)" in detail_src
            and "buffer.append(entry)" in detail_src
            and "scheduleLogRender(runId, buffer)" in detail_src
            and 'id = R.id.script_detail_log_clear' in detail_src
            and 'script_detail_log_clear' in ids_src
            and "private fun clearLogs()" in detail_src
            and "activeLogBuffer.clear()" in detail_src
            and "e is ScriptEvaluationException" in detail_src
            and "文件：$file  行：$line  列：$column" in detail_src
            and "堆栈：" in detail_src
            and "file=${eval.fileName ?: \"unknown\"} line=${eval.lineNumber ?: -1} column=${eval.columnNumber ?: -1}" in detail_src
            and "renderLogs(runId, buffer)" in detail_src,
            None,
        ),
        (
            "ScriptHost 日志回调覆盖 log/sleep/wait/节点异常等级（INFO/WARN/ERROR 均有产出点）",
            'emitLog(ScriptLogLevel.INFO, message)' in host_src
            and 'logWarn("sleep outcome=invalid error=' in host_src
            and "logInfo(\"sleep outcome=$outcome" in host_src
            and 'emitLog(ScriptLogLevel.ERROR, message)' in host_src,
            None,
        ),
        (
            "公开 API 白名单保持 20 项不变",
            pub_apis == PUBLIC_APIS,
            pub_apis,
        ),
        (
            "无新增自检页/OpenCV/新依赖（quickjs 仍为 1.1.4）",
            not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T55Activity.kt")
            and "T55Activity" not in merged
            and "opencv" not in gradle_text.lower()
            and 'quickjs = "1.1.4"' in gradle_text,
            None,
        ),
    ]
    m = re.search(
        r'android:name="(?:com\.scriptlite\.app\.)?ScriptDetailActivity"[^>]*?android:exported="false"',
        merged,
        re.S,
    )
    checks.append(("ScriptDetailActivity exported=false", m is not None, None))

    lines = ["== ScriptLite :app T55 Manifest / 日志与异常堆栈核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T55-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/源码核对存在失败项，见 docs/evidence/app-T55-manifest-check.txt"
    m3.step(
        f"Manifest/源码核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET；"
        "ScriptLog 定义 INFO/WARN/ERROR、毫秒时间戳与 2000 行/512KiB/单条 4096 上限；"
        "ScriptHost 统一回调附加顺序/时间戳/级别并记录异常 ERROR 摘要；"
        "ScriptDetailActivity 使用有界缓冲 + 主线程增量渲染 + 清空按钮 + 异常文件/行/列/堆栈展示；"
        "20 项公开 API 不变；无自检页/新依赖"
    )
    return version


def open_detail(script_name):
    nodes = m3.open_script_detail(script_name)
    m3.scroll_to_bottom(8)
    nodes = m3.ui_nodes()
    run_btn = m3.find_text("执行脚本", nodes)
    clear_btn = m3.find_text("清空日志", nodes)
    stop_btn = m3.find_text("停止脚本", nodes)
    if not (run_btn and clear_btn and stop_btn):
        m3.scroll_down(600)
        nodes = m3.ui_nodes()
        run_btn = m3.find_text("执行脚本", nodes)
        clear_btn = m3.find_text("清空日志", nodes)
        stop_btn = m3.find_text("停止脚本", nodes)
    assert run_btn and clear_btn and stop_btn, f"找不到执行/清空/停止按钮；文本={m3.texts(nodes)[:40]}"

    def center(btn):
        l, t, r, b = btn["bounds"]
        return (l + r) // 2, (t + b) // 2

    return center(run_btn), center(clear_btn), center(stop_btn)


def visible_status_and_log():
    """读取当前底部视口的状态与日志节点（运行期间不使用滚动，避免干扰布局/按钮坐标）。"""
    nodes = m3.ui_nodes()
    status = next((n["text"] for n in nodes if n["text"].startswith("状态：")), None)
    log_text = next(
        (n["text"] for n in nodes if n["text"].startswith("日志：") or n["text"].startswith("日志：（")),
        None,
    )
    if status is None:
        status = m3.find_page_text("状态：")
    if log_text is None:
        log_text = m3.find_page_text("日志：")
    return status, log_text


def log_lines(log_text):
    return [ln for ln in log_text.split("\n") if ln.strip() and ln.strip() != "日志："]


def parse_log(line):
    m = LOG_LINE_RE.match(line.strip())
    assert m, f"日志行缺少 [HH:mm:ss.SSS][LEVEL] 前缀: {line!r}"
    return m.group(1), m.group(2), m.group(3)


def parse_entries(log_text):
    """按结构化日志行解析；异常摘要等消息内嵌换行的后续行归并到上一条日志。"""
    entries = []
    for raw in log_lines(log_text):
        line = raw.rstrip()
        m = LOG_LINE_RE.match(line)
        if m:
            entries.append({"time": m.group(1), "level": m.group(2), "lines": [m.group(3)]})
        elif entries:
            entries[-1]["lines"].append(line)
        elif line.startswith("日志："):
            continue
        else:
            raise AssertionError(f"首行日志缺少 [HH:mm:ss.SSS][LEVEL] 前缀: {line!r}")
    for entry in entries:
        entry["message"] = "\n".join(entry["lines"])
        entry["full"] = f"[{entry['time']}][{entry['level']}] {entry['message']}"
    return entries


def wait_done(max_wait=15.0):
    deadline = time.time() + max_wait
    while True:
        status, log_text = visible_status_and_log()
        if "执行完成" in status or "执行失败" in status:
            return status, log_text
        if time.time() >= deadline:
            raise AssertionError(f"脚本在 {max_wait}s 内未结束: status={status} log_tail={log_text[-300:]}")
        time.sleep(0.8)


def test_realtime():
    name = "t55-realtime.js"
    write_only_script(SCRIPT_REALTIME, name)
    (run_x, run_y), _, _ = open_detail(name)
    m3.tap(run_x, run_y, wait=0.0)
    time.sleep(0.8)

    status1, log1 = visible_status_and_log()
    assert "执行完成" not in status1, f"脚本尚未结束就显示完成: {status1}"
    entries1 = parse_entries(log1)
    assert any(e["message"] == "rt-1" for e in entries1), f"运行中未实时显示 rt-1: {entries1[:10]}"
    assert not any(e["message"] == "rt-end" for e in entries1), f"运行中不应出现 rt-end: {entries1}"
    e1 = next(e for e in entries1 if e["message"] == "rt-1")
    assert e1["level"] == "INFO", e1
    m3.shot("app-T55-realtime.png")

    # 等到第二条日志产生，此时脚本仍在最后 6s sleep 中。
    time.sleep(3.6)
    status2, log2 = visible_status_and_log()
    entries2 = parse_entries(log2)
    assert "执行完成" not in status2, f"第二段日志时脚本应仍在运行: {status2}"
    assert any(e["message"] == "rt-2" for e in entries2), f"运行中未实时追加 rt-2: {entries2}"
    assert not any(e["message"] == "rt-end" for e in entries2), f"结束日志不应提前出现: {entries2}"

    status3, log3 = wait_done(max_wait=12.0)
    assert "执行完成" in status3, status3
    entries3 = parse_entries(log3)
    rt_entries = [e for e in entries3 if e["message"].startswith("rt-")]
    msgs = [e["message"] for e in rt_entries]
    times = [e["time"] for e in rt_entries]
    assert all(e["level"] == "INFO" for e in rt_entries), rt_entries
    assert msgs == ["rt-1", "rt-2", "rt-end"], f"日志顺序异常: {msgs} // {entries3}"
    assert times == sorted(times), f"日志时间戳非单调不减: {times}"
    assert len(set(msgs)) == 3, msgs
    m3.step(
        f"实时日志：运行中依次读到 rt-1 / rt-2（均未结束），完成后顺序为 {msgs}，"
        f"级别=INFO，时间戳 {times[0]} → {times[-1]} 单调不减"
    )


def test_clear():
    name = "t55-clear.js"
    write_only_script(SCRIPT_CLEAR, name)
    (run_x, run_y), (clear_x, clear_y), _ = open_detail(name)
    m3.tap(run_x, run_y, wait=0.0)
    time.sleep(0.8)
    status1, log1 = visible_status_and_log()
    assert "执行完成" not in status1, status1
    assert any(e["message"] == "clr-before" for e in parse_entries(log1)), log1[:300]

    m3.tap(clear_x, clear_y, wait=0.5)
    status2, log2 = visible_status_and_log()
    assert "执行完成" not in status2, status2
    assert "日志：（已清空）" in log2, f"清空后日志面板未显示已清空: {log2!r}"
    assert "clr-before" not in log2, f"清空后旧日志仍存在: {log2[:300]}"
    m3.shot("app-T55-clear.png")

    status3, log3 = wait_done(max_wait=16.0)
    assert "执行完成" in status3, status3
    entries3 = parse_entries(log3)
    assert "clr-before" not in log3, f"清空后旧日志复活: {entries3[:20]}"
    relevant = [e["message"] for e in entries3 if e["message"].startswith("clr-")]
    assert relevant == ["clr-after", "clr-end"], f"清空后追加顺序异常: {relevant}"
    m3.step("清空日志：运行中点击清空立即显示“（已清空）”且 clr-before 消失；随后 clr-after/clr-end 实时追加，旧日志未复活")


def test_error():
    name = "t55-error.js"
    write_only_script(SCRIPT_ERROR, name)
    (run_x, run_y), _, _ = open_detail(name)
    m3.tap(run_x, run_y, wait=0.0)
    status, log_text = wait_done(max_wait=8.0)
    assert "ScriptEvaluationException" in status, f"状态未显示脚本异常类型: {status!r}"
    assert "ScriptStoppedException" not in status, status
    m_file = re.search(r"文件：(\S+)\s+行：(\d+)\s+列：(\d+)", status)
    assert m_file, f"状态未显示文件/行/列: {status!r}"
    file_name, line_no, col_no = m_file.group(1), int(m_file.group(2)), int(m_file.group(3))
    assert file_name == name, (file_name, status)
    assert line_no >= 3 and col_no >= 1, (line_no, col_no, status)
    assert "堆栈：" in status and "t55-error.js" in status, f"状态未显示堆栈: {status!r}"
    m3.shot("app-T55-error-stack.png")

    entries = parse_entries(log_text)
    assert any(e["level"] == "INFO" and e["message"] == "err-before" for e in entries), entries[:10]
    warn = [e["message"] for e in entries if e["level"] == "WARN"]
    assert any(m.startswith("sleep outcome=invalid") for m in warn), entries[:10]
    err = [e for e in entries if e["level"] == "ERROR"]
    assert err, f"异常未产出 ERROR 日志: {entries[:10]}"
    err_msg = err[-1]["message"]
    assert "ScriptEvaluationException" in err_msg, err_msg
    assert f"file={name}" in err_msg and "line=" in err_msg and "column=" in err_msg and "stack=" in err_msg, err_msg
    assert "err-before" in log_text, "异常时丢失异常前日志"
    normal_msgs = [e["message"] for e in entries if e["level"] in ("INFO", "WARN")]
    assert normal_msgs.index("err-before") < next(i for i, m in enumerate(normal_msgs) if m.startswith("sleep outcome=invalid")), (
        f"日志顺序异常（INFO/WARN）: {normal_msgs}"
    )
    times = [e["time"] for e in entries]
    assert times == sorted(times), f"异常路径日志时间戳非单调: {times}"
    m3.step(
        f"异常堆栈：状态显示 ScriptEvaluationException 文件={file_name} 行={line_no} 列={col_no} 与完整堆栈；"
        "日志保留 err-before，含 WARN sleep outcome=invalid 与 ERROR 脚本异常摘要（file/line/column/stack），顺序与时间戳保持"
    )


def test_big_lines():
    name = "t55-big-lines.js"
    write_only_script(SCRIPT_BIG_LINES, name)
    (run_x, run_y), _, _ = open_detail(name)
    m3.tap(run_x, run_y, wait=0.0)
    status, log_text = wait_done(max_wait=30.0)
    assert "执行完成" in status, status
    entries = parse_entries(log_text)
    big_entries = [e for e in entries if e["message"].startswith("big-")]
    assert len(big_entries) == 2000, f"行数上限未生效，实际保留 {len(big_entries)} 条"
    names = [e["message"].split("\n")[0] for e in big_entries]
    assert names[-1] == "big-2299", f"最新日志 big-2299 丢失: {names[-3:]}"
    assert "big-0" not in names, "最旧日志 big-0 未被淘汰"
    assert names[0] == "big-300", f"第 300 条应保留为最旧: {names[:3]}"
    assert "big-299" not in names, "第 299 条应被淘汰"
    assert "日志超过上限，已省略最旧 300 条" in log_text, log_text[-200:]
    for e in big_entries[:3] + big_entries[-3:]:
        assert e["level"] == "INFO" and LOG_LINE_RE.match("[" + e["time"] + "][" + e["level"] + "] " + e["lines"][0])
    m3.shot("app-T55-large-log.png")
    m3.step("大日志行数上限：2300 条日志仅保留最新 2000 条（big-300..big-2299），面板显示“已省略最旧 300 条”")


def test_long_entry():
    name = "t55-long-entry.js"
    write_only_script(SCRIPT_LONG_ENTRY, name)
    (run_x, run_y), _, _ = open_detail(name)
    m3.tap(run_x, run_y, wait=0.0)
    status, log_text = wait_done(max_wait=30.0)
    assert "执行完成" in status, status
    entries = parse_entries(log_text)
    long_entries = [
        e for e in entries
        if e["lines"][0].startswith("long=") and e["lines"][0] != "long=done"
    ]
    assert len(long_entries) == 1, f"超长日志条数异常: {len(long_entries)}"
    long_entry = long_entries[0]
    assert long_entry["level"] == "INFO", long_entry
    msg = long_entry["lines"][0]
    assert msg.startswith("long="), msg[:20]
    assert "…（单条日志已截断）" in msg, f"单条超长日志未截断: {msg[-40:]!r}"
    assert msg.count("A") <= 4096, f"截断后长度超限: A*{msg.count('A')}"
    assert len(msg) < 4200, f"截断后消息过长: {len(msg)}"
    assert "1 条超长日志已截断" in log_text, log_text[-200:]
    assert any(e["lines"][0] == "long=done" for e in entries), f"后续日志丢失: {entries[-3:]}"
    m3.shot("app-T55-long-entry.png")
    m3.step(
        f"大日志单条上限：6000+ 字符日志截断为 {len(msg)} 字符并带“（单条日志已截断）”，"
        "面板显示“1 条超长日志已截断”，后续 long=done 正常保留"
    )


def main():
    global m3
    print("== :app T55 真机验收（日志回调 / 错误堆栈 / 实时日志 / 大日志上限）==", flush=True)
    device = adb("shell", "getprop", "ro.product.model").strip()
    api = adb("shell", "getprop", "ro.build.version.sdk").strip()
    print(f"device: {device} API {api}", flush=True)
    print(f"wm size: {adb('shell', 'wm', 'size').strip()}", flush=True)
    apk_bytes = os.path.getsize(APK)
    apk_sha = hashlib.sha256(open(APK, "rb").read()).hexdigest()
    print(f"apk: {APK} bytes={apk_bytes} sha256={apk_sha}", flush=True)

    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import verify_app_M3 as m3mod
    import verify_app_stageB as stageb
    global m3
    m3 = m3mod
    # 设备掉线时快速失败，避免无超时 adb 命令把验收脚本挂住。
    m3.adb = adb
    m3.shot = safe_shot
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

    test_realtime()
    test_clear()
    test_error()
    test_big_lines()
    test_long_entry()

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
    m3.shot("app-T55-home-final.png")
    m3.step("关闭服务并清理注入脚本后：脚本页/模板页恢复空态，设备状态恢复初始")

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
