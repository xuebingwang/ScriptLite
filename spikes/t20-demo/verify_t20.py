#!/usr/bin/env python3
"""T20 正式截图封装真机验收脚本（HONOR PPG-AN00 / Android 17 API 37 设计）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:t20-demo:assembleDebug
    adb install -r spikes/t20-demo/build/outputs/apk/debug/t20-demo-debug.apk
    python3 spikes/t20-demo/verify_t20.py

依赖：adb 可用、设备已安装 :spikes:t20-demo 的 debug APK。
证据输出：
    docs/evidence/T20-*.png
    docs/evidence/T20-states/*.json
    docs/evidence/T20-真机验收.txt（运行时 tee 保存，例如：
        python3 spikes/t20-demo/verify_t20.py | tee docs/evidence/T20-真机验收.txt）

说明：
    - 脚本通过系统无障碍设置页开关服务（模拟真实用户操作），不依赖 adb settings put；
    - T20 demo 内有四个服务：Normal（真实系统截图）、Invalid（缺少 canTakeScreenshot 的配置）、
      Timeout（吞掉系统回调）、Failure（回调 onFailure(6) 或抛 SecurityException），同一时间只开启一个；
    - 在 HONOR 设备上 `uiautomator dump` 可能触发系统短暂解绑/重绑无障碍服务；脚本把
      “等待系统回调期间服务断开”专门作为真实断连场景验证，其余步骤避免依赖精确 connectionCount；
    - 脚本结束时关闭所有 T20 测试服务，不修改其他应用的无障碍服务。
"""
import json
import os
import re
import subprocess
import time

PKG = "com.scriptlite.spike.t20"
SERVICE_CLASS = "com.scriptlite.a11y.ScriptAccessibilityService"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/t20-demo-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "T20-states")
os.makedirs(STATE_DIR, exist_ok=True)

SERVICES = {
    "normal": ("ScriptLite T20 Normal", f"{PKG}/com.scriptlite.spike.t20.T20Service"),
    "invalid": ("ScriptLite T20 Invalid", f"{PKG}/com.scriptlite.spike.t20.T20InvalidService"),
    "timeout": ("ScriptLite T20 Timeout", f"{PKG}/com.scriptlite.spike.t20.T20TimeoutService"),
    "failure": ("ScriptLite T20 Failure", f"{PKG}/com.scriptlite.spike.t20.T20FailureService"),
}


def adb(*args):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    return r.stdout


def tap(x, y, wait=0.7):
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(wait)


def do_action(action, wait=0.8):
    """通过 intent extra 触发 demo 动作（launchMode=singleTask → onNewIntent）。"""
    adb("shell", "am", "start", "-n", f"{PKG}/.T20Activity", "--es", "t20_action", action)
    time.sleep(wait)


def key(code, wait=0.7):
    adb("shell", "input", "keyevent", code)
    time.sleep(wait)


def swipe(x1, y1, x2, y2, ms=300, wait=0.5):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(ms))
    time.sleep(wait)


def shot(name):
    data = subprocess.check_output(["adb", "exec-out", "screencap", "-p"])
    path = os.path.join(EVID, name)
    with open(path, "wb") as f:
        f.write(data)
    print(f"[screenshot] {path} ({len(data)} bytes)")


def shot_top(name):
    do_action("scroll_top", wait=0.5)
    shot(name)


def shot_status(name):
    """滚动到 demo 底部状态区截图，再滚回顶部（不触发任何截图动作）。"""
    do_action("scroll_bottom", wait=0.7)
    shot(name)
    do_action("scroll_top", wait=0.5)


def ui_nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml")
    xml = adb("shell", "cat", "/sdcard/window_dump.xml")
    out = []
    for m in re.finditer(r"<node [^>]*>", xml):
        n = m.group(0)

        def attr(name):
            a = re.search(r" " + name + r'="([^"]*)"', n)
            return a.group(1) if a else ""

        bm = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", attr("bounds"))
        if not bm:
            continue
        out.append(
            {
                "text": attr("text"),
                "desc": attr("content-desc"),
                "cls": attr("class"),
                "checked": attr("checked"),
                "bounds": tuple(int(v) for v in bm.groups()),
            }
        )
    return out


def find_text(label):
    for n in ui_nodes():
        if n["text"] == label:
            return n
    return None


def enabled_services():
    return adb("shell", "settings", "get", "secure", "enabled_accessibility_services").strip()


def toggle_service(label, enable):
    """经系统无障碍设置页开启/关闭服务（HONOR 上不能通过 adb settings put 开启）。"""
    adb("shell", "am", "force-stop", "com.android.settings")
    time.sleep(0.4)
    adb("shell", "am", "start", "-a", "android.settings.ACCESSIBILITY_SETTINGS")
    time.sleep(1.5)
    for _ in range(8):
        swipe(632, 700, 632, 2250)
    target = None
    for _ in range(14):
        target = find_text(label)
        if target and target["bounds"][1] > 150 and target["bounds"][3] < 2850:
            break
        target = None
        swipe(632, 2250, 632, 500)
    assert target, f"无障碍设置列表中找不到服务条目: {label}"
    print(f"[settings] list item {label}: {target['bounds']}")
    l, t, r, b = target["bounds"]
    tap((l + r) // 2, (t + b) // 2, wait=1.2)
    ns = ui_nodes()
    switch = next((n for n in ns if n["cls"] == "android.widget.Switch"), None)
    assert switch, "详情页未找到 Switch 控件: " + str([(n["text"], n["cls"]) for n in ns[:10]])
    print(f"[settings] detail switch bounds={switch['bounds']} checked={switch['checked']}")
    if (switch["checked"] == "true") != enable:
        tap(switch["bounds"][0], (switch["bounds"][1] + switch["bounds"][3]) // 2, wait=0.9)
        ns2 = ui_nodes()
        confirm = next(
            (n for n in ns2 if n["text"] in ("确定", "允许", "开启", "停用") and n["cls"] == "android.widget.Button"),
            None,
        )
        if confirm is None:
            confirm = next((n for n in ns2 if n["text"] == "确定"), None)
        assert confirm, "未找到系统确认弹窗按钮"
        print(f"[settings] confirm: {confirm['text']} {confirm['bounds']}")
        tap(confirm["bounds"][0], (confirm["bounds"][1] + confirm["bounds"][3]) // 2, wait=1.5)
    time.sleep(1.0)
    enabled = enabled_services()
    flag = adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()
    print(f"[settings] enabled_accessibility_services={enabled!r} accessibility_enabled={flag!r}")
    d = adb("shell", "dumpsys", "accessibility")
    bound = re.search(r"Bound services:\{(.*)", d)
    print("[settings] bound:", bound.group(1)[:300] if bound else "none")
    return enabled, flag, d


def start_demo():
    adb("shell", "am", "start", "-n", f"{PKG}/.T20Activity")
    time.sleep(1.3)


def log_messages(d):
    return [x["message"] for x in d["recentLogs"]]


def step(message):
    print(f"[PASS] {message}")


def summarize(tag, d):
    shot = d["screenshot"]
    last = d.get("lastOutcome")
    last_desc = (
        f"{last['tag']}:{'OK' if last['success'] else last['code']}"
        if last
        else "none"
    )
    print(
        f"[state {tag}] status={d['status']} connected={d['connected']} connCount={d['connectionCount']} "
        f"shot(success={shot['successCount']},failure={shot['failureCount']},streak={shot['consecutiveFailures']},"
        f"circuitUntil={shot['circuitOpenUntilElapsedMs']},lastErr={(shot['lastError'] or {}).get('code')}) "
        f"lastOutcome={last_desc} faultCalls={d['faultInjection']['failureServiceCalls']}/"
        f"{d['faultInjection']['timeoutServiceCalls']} actions={len(d['actions'])} logs={len(d['recentLogs'])}"
    )


def pull_state(tag):
    do_action("refresh", wait=0.7)
    local = os.path.join(STATE_DIR, f"{tag}.json")
    if os.path.exists(local):
        os.remove(local)
    r = subprocess.run(["adb", "pull", REMOTE_STATE, local], capture_output=True, text=True)
    assert r.returncode == 0 and os.path.exists(local), f"拉取状态失败: {r.stderr}"
    with open(local, encoding="utf-8") as f:
        d = json.load(f)
    summarize(tag, d)
    return d


def outcome_tail(d, n):
    return d["outcomes"][-n:]


def assert_success_outcome(o, tag, api="async", width=1264, height=2800):
    assert o["tag"] == tag, o
    assert o["api"] == api, o
    assert o["success"] is True, o
    assert o["code"] is None and o["platformErrorCode"] is None, o
    assert o["width"] == width and o["height"] == height, o
    if api == "async":
        assert o["callbackOnMain"] is True, o


def main():
    print("== T20 takeScreenshot() 正式封装真机验收 ==")
    print(
        "device:",
        adb("shell", "getprop", "ro.product.manufacturer").strip(),
        adb("shell", "getprop", "ro.product.model").strip(),
        "API",
        adb("shell", "getprop", "ro.build.version.sdk").strip(),
    )
    print("t20 demo apk bytes:", os.path.getsize("spikes/t20-demo/build/outputs/apk/debug/t20-demo-debug.apk"))

    initial_enabled = enabled_services()
    print("initial enabled_accessibility_services:", repr(initial_enabled))
    # 清理上次可能残留的 T20 测试服务（不动其他应用/产品的无障碍服务）。
    for key_name, (label, component) in SERVICES.items():
        if component in initial_enabled:
            toggle_service(label, False)
    assert not any(comp in enabled_services() for _, comp in SERVICES.values()), "T20 测试服务清理失败"

    adb("shell", "am", "force-stop", PKG)
    adb("shell", "pm", "clear", PKG)
    start_demo()

    # ---------- 1. 未连接：异步正式接口与同步兼容接口 ----------
    d0 = pull_state("01-disconnected")
    assert d0["status"] == "DISCONNECTED" and d0["connected"] is False, d0
    assert d0["config"] is None and d0["screenshot"]["successCount"] == 0 and d0["screenshot"]["failureCount"] == 0
    assert d0["lastOutcome"] is None
    step("未开启服务：初始状态 DISCONNECTED / config=null / 无截图记录")

    do_action("capture", wait=1.0)
    d1 = pull_state("02-not-connected-async")
    o1 = d1["lastOutcome"]
    assert o1["tag"] == "capture" and o1["api"] == "async" and o1["success"] is False, o1
    assert o1["code"] == "NOT_CONNECTED" and o1["platformErrorCode"] is None and o1["callbackOnMain"] is True, o1
    assert d1["lastError"]["code"] == "NOT_CONNECTED", d1["lastError"]
    assert d1["screenshot"]["lastError"]["code"] == "NOT_CONNECTED", d1["screenshot"]
    assert d1["screenshot"]["failureCount"] == 1 and d1["screenshot"]["consecutiveFailures"] == 0, d1["screenshot"]
    msgs1 = log_messages(d1)
    assert any("screenshot rejected: code=NOT_CONNECTED" in m for m in msgs1), msgs1
    assert any("demo: capture failed: code=NOT_CONNECTED" in m for m in msgs1), msgs1
    step("未连接（异步）：主线程回调 Failure(NOT_CONNECTED)，lastError/lastScreenshotError/日志均记录，不计入连续失败")

    do_action("sync_capture", wait=1.0)
    d2 = pull_state("03-not-connected-sync")
    o2 = d2["lastOutcome"]
    assert o2["tag"] == "sync_capture" and o2["api"] == "sync" and o2["success"] is False, o2
    assert o2["code"] == "NOT_CONNECTED" and "AccessibilityNotConnectedException" in o2["message"], o2
    assert d2["screenshot"]["failureCount"] == 2, d2["screenshot"]
    step("未连接（同步兼容接口）：仍抛 AccessibilityNotConnectedException，共用统一错误码/状态/日志")
    shot_top("T20-disconnected.png")
    shot_status("T20-disconnected-status.png")

    # ---------- 2. 配置无效（缺少 canTakeScreenshot 的真实服务配置） ----------
    label_invalid, comp_invalid = SERVICES["invalid"]
    enabled, _, _ = toggle_service(label_invalid, True)
    assert comp_invalid in enabled, (enabled, comp_invalid)
    start_demo()
    d3 = pull_state("04-config-invalid")
    assert d3["status"] == "CONFIG_INVALID" and d3["connected"] is True, d3["status"]
    assert len(d3["configWarnings"]) == 1 and "canTakeScreenshot" in d3["configWarnings"][0], d3["configWarnings"]
    assert d3["config"]["canTakeScreenshot"] is False, d3["config"]
    assert d3["lastError"]["code"] == "CONFIG_INCOMPLETE", d3["lastError"]
    step("配置无效：服务 CONFIG_INVALID，告警明确缺少 canTakeScreenshot，lastError=CONFIG_INCOMPLETE")

    do_action("capture", wait=1.0)
    d4 = pull_state("05-config-invalid-capture")
    o4 = d4["lastOutcome"]
    assert o4["tag"] == "capture" and o4["success"] is False and o4["callbackOnMain"] is True, o4
    assert o4["code"] == "SCREENSHOT_CONFIG_INVALID" and o4["platformErrorCode"] is None, o4
    assert "canTakeScreenshot" in o4["message"], o4["message"]
    assert d4["lastError"]["code"] == "SCREENSHOT_CONFIG_INVALID", d4["lastError"]
    assert d4["screenshot"]["lastError"]["code"] == "SCREENSHOT_CONFIG_INVALID", d4["screenshot"]
    assert d4["screenshot"]["consecutiveFailures"] == 0, d4["screenshot"]
    msgs4 = log_messages(d4)
    assert any("screenshot rejected: code=SCREENSHOT_CONFIG_INVALID" in m for m in msgs4), msgs4
    assert any("demo: capture failed: code=SCREENSHOT_CONFIG_INVALID" in m for m in msgs4), msgs4
    step("配置无效截图：提交系统前拒绝为 SCREENSHOT_CONFIG_INVALID，记录日志/快照，不计入连续失败")
    shot_status("T20-config-invalid-status.png")

    enabled, _, _ = toggle_service(label_invalid, False)
    assert comp_invalid not in enabled, enabled
    start_demo()
    d5 = pull_state("06-invalid-disabled")
    assert d5["status"] == "DISCONNECTED" and d5["lastDisconnect"]["code"] == "UNBOUND", d5

    # ---------- 3. 正常服务：异步成功 / 同步兼容成功 / 连续两次请求节流 ----------
    label_normal, comp_normal = SERVICES["normal"]
    enabled, _, _ = toggle_service(label_normal, True)
    assert comp_normal in enabled, (enabled, comp_normal)
    start_demo()
    d6 = pull_state("07-connected")
    assert d6["status"] == "CONNECTED" and d6["connected"] is True, d6["status"]
    assert d6["configWarnings"] == [], d6["configWarnings"]
    cfg = d6["config"]
    assert cfg["eventTypes"] == "0x820" and cfg["capabilities"] == "0xa1", cfg
    assert cfg["canTakeScreenshot"] is True and cfg["notificationTimeoutMs"] == 100, cfg
    assert d6["lastError"] is None and d6["screenshot"]["consecutiveFailures"] == 0, d6
    step("正常服务：CONNECTED，正式配置校验通过（eventTypes=0x820 / capabilities=0xa1 / 100ms）")

    do_action("capture", wait=1.2)
    d7 = pull_state("08-async-success")
    o7 = d7["lastOutcome"]
    assert_success_outcome(o7, "capture", "async")
    assert o7["elapsedMs"] >= 0, o7
    assert d7["lastError"] is None and d7["screenshot"]["lastError"] is None, d7
    assert d7["screenshot"]["successCount"] == 1 and d7["screenshot"]["consecutiveFailures"] == 0, d7["screenshot"]
    assert d7["screenshot"]["lastSuccessAtElapsedMs"] is not None
    msgs7 = log_messages(d7)
    assert any(m.startswith("screenshot request dispatched:") for m in msgs7), msgs7
    assert any(m.startswith("screenshot success: 1264x2800") for m in msgs7), msgs7
    assert any("demo: capture success: 1264x2800" in m for m in msgs7), msgs7
    step("成功截图（异步）：主线程回调 Success，1264x2800，lastError 清空，派发/成功日志与快照计数更新")

    do_action("sync_capture", wait=1.2)
    d8 = pull_state("09-sync-success")
    o8 = d8["lastOutcome"]
    assert_success_outcome(o8, "sync_capture", "sync")
    assert d8["screenshot"]["successCount"] == 2 and d8["screenshot"]["lastError"] is None, d8["screenshot"]
    assert any("demo: sync_capture success: 1264x2800" in m for m in log_messages(d8))
    step("同步兼容接口：后台线程调用仍返回 1264x2800，与异步接口共享节流/状态/日志")
    shot_top("T20-connected.png")
    shot_status("T20-connected-status.png")
    shot_top("T20-screenshot-success.png")

    do_action("capture_burst", wait=2.2)
    d9 = pull_state("10-burst-throttle")
    b1, b2 = outcome_tail(d9, 2)
    assert_success_outcome(b1, "burst_1", "async")
    assert_success_outcome(b2, "burst_2", "async")
    assert b2["elapsedMs"] >= 300, ("第二次请求应等待平台节流间隔（>=300ms）", b2)
    assert b1["elapsedMs"] < b2["elapsedMs"], (b1, b2)
    assert d9["screenshot"]["successCount"] == 4 and d9["screenshot"]["consecutiveFailures"] == 0, d9["screenshot"]
    assert not any("errorCode=3" in m for m in log_messages(d9)), "不应触发平台限频错误 errorCode=3"
    step(
        f"连续两次异步截图：均成功，burst_1={b1['elapsedMs']}ms / burst_2={b2['elapsedMs']}ms，"
        "第二次经封装层 350ms 节流队列等待，未触发平台限频 errorCode=3"
    )

    # ---------- 4. 断连后截图 / 超时 / 等待回调期间服务断开 ----------
    enabled, _, _ = toggle_service(label_normal, False)
    assert comp_normal not in enabled, enabled
    start_demo()
    d10 = pull_state("11-normal-disabled")
    assert d10["status"] == "DISCONNECTED" and d10["lastDisconnect"]["code"] == "UNBOUND", d10
    do_action("capture", wait=1.0)
    d11 = pull_state("12-disconnected-capture")
    o11 = d11["lastOutcome"]
    assert o11["tag"] == "capture" and o11["success"] is False and o11["code"] == "NOT_CONNECTED", o11
    assert o11["callbackOnMain"] is True and o11["platformErrorCode"] is None, o11
    assert d11["lastError"]["code"] == "NOT_CONNECTED", d11["lastError"]
    assert d11["screenshot"]["lastError"]["code"] == "NOT_CONNECTED", d11["screenshot"]
    assert d11["lastDisconnect"]["code"] == "UNBOUND", d11["lastDisconnect"]
    assert any("screenshot rejected: code=NOT_CONNECTED" in m for m in log_messages(d11))
    step("断连后截图：用户关闭服务后 lastDisconnect=UNBOUND，请求以 NOT_CONNECTED 拒绝，保留断开原因")

    label_timeout, comp_timeout = SERVICES["timeout"]
    enabled, _, _ = toggle_service(label_timeout, True)
    assert comp_timeout in enabled, (enabled, comp_timeout)
    start_demo()
    d12 = pull_state("13-timeout-connected")
    assert d12["status"] == "CONNECTED" and d12["connected"] is True, d12["status"]
    timeout_base = d12["faultInjection"]["timeoutServiceCalls"]

    do_action("capture_timeout", wait=1.3)
    d13 = pull_state("14-timeout")
    o13 = d13["lastOutcome"]
    assert o13["tag"] == "capture_timeout" and o13["success"] is False and o13["callbackOnMain"] is True, o13
    assert o13["code"] == "SCREENSHOT_TIMEOUT" and o13["platformErrorCode"] is None, o13
    assert "700" in o13["message"] and "超时" in o13["message"], o13["message"]
    assert o13["elapsedMs"] >= 650, o13
    assert d13["lastError"]["code"] == "SCREENSHOT_TIMEOUT", d13["lastError"]
    assert d13["screenshot"]["lastError"]["code"] == "SCREENSHOT_TIMEOUT", d13["screenshot"]
    assert d13["screenshot"]["consecutiveFailures"] == 1, d13["screenshot"]
    assert d13["screenshot"]["circuitOpenUntilElapsedMs"] is None, d13["screenshot"]
    assert d13["faultInjection"]["timeoutServiceCalls"] == timeout_base + 1, d13["faultInjection"]
    msgs13 = log_messages(d13)
    assert any("screenshot failed: code=SCREENSHOT_TIMEOUT timeoutMs=700" in m for m in msgs13), msgs13
    assert any("demo: capture_timeout failed: code=SCREENSHOT_TIMEOUT" in m for m in msgs13), msgs13
    step(
        f"超时：系统回调不返回，按总超时 700ms 回调 SCREENSHOT_TIMEOUT（实际 {o13['elapsedMs']}ms），"
        "连续失败=1，日志/状态/失败计数完整"
    )
    shot_status("T20-timeout-status.png")

    # 等待回调期间断开服务：60s 长请求不应等满超时，而应在 onUnbind 时立即以 NOT_CONNECTED 结束。
    do_action("capture_long", wait=0.8)
    d_pre = pull_state("15-inflight-pending")
    assert d_pre["lastOutcome"]["tag"] == "capture_timeout", "长请求在 0.8s 内不应结束（60s 超时）"
    assert d_pre["faultInjection"]["timeoutServiceCalls"] == timeout_base + 2, d_pre["faultInjection"]
    enabled, _, _ = toggle_service(label_timeout, False)
    assert comp_timeout not in enabled, enabled
    start_demo()
    d15 = pull_state("16-inflight-disconnect")
    o15 = d15["lastOutcome"]
    assert o15["tag"] == "capture_long" and o15["success"] is False and o15["callbackOnMain"] is True, o15
    assert o15["code"] == "NOT_CONNECTED" and o15["platformErrorCode"] is None, o15
    assert "断开" in o15["message"] and "UNBOUND" in o15["message"], o15["message"]
    assert o15["elapsedMs"] < 50_000, ("断连应立即结束等待，不应等满 60s 超时", o15)
    assert d15["status"] == "DISCONNECTED" and d15["lastDisconnect"]["code"] == "UNBOUND", d15
    # HONOR 上禁用服务前的 uiautomator dump 会触发系统临时解绑并自动重连；重连成功时
    # onConnected 会清空 lastError，因此 lastError 可能为 None（被重连清空）或 NOT_CONNECTED；
    # 截图失败事实以 lastScreenshotError / lastOutcome / 日志为准。
    assert d15["lastError"] is None or d15["lastError"]["code"] == "NOT_CONNECTED", d15["lastError"]
    assert d15["screenshot"]["lastError"]["code"] == "NOT_CONNECTED", d15["screenshot"]
    msgs15 = log_messages(d15)
    assert any("reason=service_disconnected_waiting" in m and "code=NOT_CONNECTED" in m for m in msgs15), msgs15
    assert any("demo: capture_long failed: code=NOT_CONNECTED" in m for m in msgs15), msgs15
    step(
        f"等待系统回调期间服务断开：60s 请求在 {o15['elapsedMs']}ms 内立即以 NOT_CONNECTED 结束，"
        "日志记录 reason=service_disconnected_waiting，lastScreenshotError=NOT_CONNECTED，lastDisconnect=UNBOUND"
    )

    do_action("capture", wait=1.0)
    d16 = pull_state("17-timeout-disabled-capture")
    o16 = d16["lastOutcome"]
    assert o16["tag"] == "capture" and o16["success"] is False and o16["code"] == "NOT_CONNECTED", o16
    assert d16["lastDisconnect"]["code"] == "UNBOUND", d16
    step("断连保持：服务关闭后再次截图仍为 NOT_CONNECTED，lastDisconnect=UNBOUND 保留")

    # ---------- 5. 系统拒绝（SecurityException / onFailure）+ 连续失败熔断 ----------
    label_failure, comp_failure = SERVICES["failure"]
    enabled, _, _ = toggle_service(label_failure, True)
    assert comp_failure in enabled, (enabled, comp_failure)
    start_demo()
    d17 = pull_state("18-failure-connected")
    assert d17["status"] == "CONNECTED" and d17["configWarnings"] == [], d17
    assert d17["screenshot"]["consecutiveFailures"] == 0 and d17["screenshot"]["circuitOpenUntilElapsedMs"] is None, d17
    fail_base = d17["faultInjection"]["failureServiceCalls"]

    do_action("security_on", wait=0.4)
    do_action("capture_fail", wait=0.9)
    d18 = pull_state("19-security-rejected")
    o18 = d18["lastOutcome"]
    assert o18["tag"] == "capture_fail" and o18["success"] is False and o18["callbackOnMain"] is True, o18
    assert o18["code"] == "SCREENSHOT_CONFIG_INVALID" and o18["platformErrorCode"] is None, o18
    assert "SecurityException" in o18["message"] and "系统拒绝" in o18["message"], o18["message"]
    assert d18["faultInjection"]["failureServiceCalls"] == fail_base + 1, d18["faultInjection"]
    assert d18["screenshot"]["consecutiveFailures"] == 0, d18["screenshot"]
    assert d18["lastError"]["code"] == "SCREENSHOT_CONFIG_INVALID", d18["lastError"]
    msgs18 = log_messages(d18)
    assert any("screenshot rejected: code=SCREENSHOT_CONFIG_INVALID" in m and "SecurityException" in m for m in msgs18), msgs18
    step("系统拒绝（SecurityException）：映射为 SCREENSHOT_CONFIG_INVALID，记录异常/日志/状态，不计入连续失败")

    do_action("security_off", wait=0.4)
    # 3 次 onFailure(6) 连续失败，随后立即第 4 次请求应被熔断拒绝（不调用系统）。
    for _ in range(3):
        do_action("capture_fail", wait=0.55)
    do_action("capture_fail", wait=0.35)
    d19 = pull_state("20-consecutive-failures")
    tail4 = outcome_tail(d19, 4)
    for o in tail4[:3]:
        assert o["tag"] == "capture_fail" and o["success"] is False and o["callbackOnMain"] is True, o
        assert o["code"] == "SCREENSHOT_FAILED" and o["platformErrorCode"] == 6, o
        assert "errorCode=6" in o["message"] and "安全窗口" in o["message"], o["message"]
    o4 = tail4[3]
    assert o4["tag"] == "capture_fail" and o4["success"] is False and o4["callbackOnMain"] is True, o4
    assert o4["code"] == "SCREENSHOT_FAILED" and o4["platformErrorCode"] is None, o4
    assert "冷却期" in o4["message"] and "连续截图失败 3 次" in o4["message"], o4["message"]
    assert d19["faultInjection"]["failureServiceCalls"] == fail_base + 4, d19["faultInjection"]
    assert d19["screenshot"]["consecutiveFailures"] == 3, d19["screenshot"]
    assert d19["screenshot"]["circuitOpenUntilElapsedMs"] is not None, d19["screenshot"]
    assert d19["lastError"]["code"] == "SCREENSHOT_FAILED" and "冷却期" in d19["lastError"]["message"], d19["lastError"]
    msgs19 = log_messages(d19)
    assert any("screenshot failed: code=SCREENSHOT_FAILED errorCode=6" in m for m in msgs19), msgs19
    assert any("screenshot circuit opened: consecutiveFailures=3" in m for m in msgs19), msgs19
    assert any("screenshot rejected: code=SCREENSHOT_FAILED circuitOpen" in m for m in msgs19), msgs19
    step(
        f"系统拒绝（onFailure errorCode=6）：3 次连续失败均回调 SCREENSHOT_FAILED/errorCode=6；"
        "第 4 次在冷却期被拒绝为 SCREENSHOT_FAILED（不调用系统，fault calls 保持 "
        f"{d19['faultInjection']['failureServiceCalls']}），连续失败=3、冷却截止已记录"
    )
    shot_status("T20-failure-circuit-status.png")

    # 冷却到期后允许探测请求：再次调用系统并失败，熔断重新开启。
    time.sleep(4.3)
    do_action("capture_fail", wait=0.9)
    d20 = pull_state("21-circuit-probe")
    o20 = d20["lastOutcome"]
    assert o20["tag"] == "capture_fail" and o20["success"] is False and o20["code"] == "SCREENSHOT_FAILED", o20
    assert o20["platformErrorCode"] == 6, o20
    assert d20["faultInjection"]["failureServiceCalls"] == fail_base + 5, d20["faultInjection"]
    assert d20["screenshot"]["consecutiveFailures"] == 4, d20["screenshot"]
    assert d20["screenshot"]["circuitOpenUntilElapsedMs"] is not None, d20["screenshot"]
    step("冷却到期探测：冷却 4s 后允许再次提交系统（fault calls +1，errorCode=6），失败后熔断重新开启（连续失败=4）")

    # ---------- 6. 切换回正常服务：断连重置连续失败，恢复后截图成功 ----------
    enabled, _, _ = toggle_service(label_failure, False)
    assert comp_failure not in enabled, enabled
    enabled, _, _ = toggle_service(label_normal, True)
    assert comp_normal in enabled, enabled
    start_demo()
    d21 = pull_state("22-recovered-connected")
    assert d21["status"] == "CONNECTED" and d21["connected"] is True and d21["configWarnings"] == [], d21
    assert d21["lastDisconnect"]["code"] == "UNBOUND", d21["lastDisconnect"]
    assert d21["screenshot"]["consecutiveFailures"] == 0, d21["screenshot"]
    assert d21["screenshot"]["circuitOpenUntilElapsedMs"] is None, d21["screenshot"]
    assert d21["lastError"] is None, d21["lastError"]
    success_before = d21["screenshot"]["successCount"]

    do_action("capture", wait=1.2)
    d22 = pull_state("23-recovered-capture")
    o22 = d22["lastOutcome"]
    assert_success_outcome(o22, "capture", "async")
    assert d22["lastError"] is None and d22["screenshot"]["lastError"] is None, d22
    assert d22["screenshot"]["successCount"] == success_before + 1, d22["screenshot"]
    assert d22["screenshot"]["consecutiveFailures"] == 0 and d22["screenshot"]["circuitOpenUntilElapsedMs"] is None, d22
    assert any("screenshot success: 1264x2800" in m for m in log_messages(d22))
    step("恢复：重连正常服务后连续失败/熔断清零，lastError 清空，再次截图成功 1264x2800")
    shot_top("T20-recovered.png")
    shot_status("T20-recovered-status.png")

    # ---------- 7. 清理：关闭 T20 所有测试服务 ----------
    enabled, _, _ = toggle_service(label_normal, False)
    assert comp_normal not in enabled, enabled
    final_enabled = enabled_services()
    assert not any(comp in final_enabled for _, comp in SERVICES.values()), final_enabled
    step("清理：关闭 T20 Normal/Invalid/Timeout/Failure 全部测试服务，不残留 T20 无障碍服务")

    print("RESULT: ALL PASS")


if __name__ == "__main__":
    main()
