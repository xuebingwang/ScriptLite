#!/usr/bin/env python3
"""T10 真机验收脚本（HONOR PPG-AN00 / Android 17 API 37 实测通过）。

用法（在仓库根目录执行）：
    python3 spikes/t10-demo/verify_t10.py

依赖：adb 可用、设备已安装 :spikes:t10-demo 与 :app 的 debug APK（脚本会校验并提示）。
证据输出：
    docs/evidence/T10-*.png
    docs/evidence/T10-states/*.json
说明：
    - 脚本通过系统无障碍设置页开关服务（模拟真实用户操作），不依赖 adb settings put；
    - 在 HONOR 设备上 `uiautomator dump` 会触发系统短暂解绑并自动重绑无障碍服务，
      因此步骤 7 专门把它作为“系统解绑 + 自动重连”的真实场景验证，其余步骤的断言不依赖
      精确的 connectionCount，只比较前后变化；
    - 脚本结束时关闭所有测试用的无障碍服务，恢复设备原设置（无启用服务）。
"""
import json
import os
import re
import shutil
import subprocess
import sys
import time

PKG = "com.scriptlite.spike.t10"
PRODUCT_PKG = "com.scriptlite.app"
SERVICE_CLASS = "com.scriptlite.a11y.ScriptAccessibilityService"
DEMO_LABEL = "ScriptLite T10 Demo"
PRODUCT_LABEL = "ScriptLite"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/t10-demo-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "T10-states")
os.makedirs(STATE_DIR, exist_ok=True)


def adb(*args):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    return r.stdout


def tap(x, y, wait=0.7):
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(wait)


def do_action(action, wait=0.8):
    """通过 intent extra 触发 demo 动作（launchMode=singleTask → onNewIntent），不依赖屏幕坐标。"""
    adb("shell", "am", "start", "-n", f"{PKG}/.T10Activity", "--es", "t10_action", action)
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
    """滚动到 demo 底部状态区截图，再滚回顶部（动作触发不依赖滚动位置）。"""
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


def toggle_service(label, enable):
    """经系统无障碍设置页开启/关闭服务（HONOR 上不能通过 adb settings put 开启）。"""
    adb("shell", "am", "force-stop", "com.android.settings")
    time.sleep(0.4)
    adb("shell", "am", "start", "-a", "android.settings.ACCESSIBILITY_SETTINGS")
    time.sleep(1.5)
    # 先回到列表顶部再向下滚动，保证每次定位一致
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
    enabled = adb("shell", "settings", "get", "secure", "enabled_accessibility_services").strip()
    flag = adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()
    print(f"[settings] enabled_accessibility_services={enabled!r} accessibility_enabled={flag!r}")
    d = adb("shell", "dumpsys", "accessibility")
    bound = re.search(r"Bound services:\{(.*)", d)
    print("[settings] bound:", bound.group(1)[:260] if bound else "none")
    return enabled, flag, d


def start_demo():
    adb("shell", "am", "start", "-n", f"{PKG}/.T10Activity")
    time.sleep(1.3)


def summarize(tag, d):
    ev = d["events"]
    dis = d["lastDisconnect"]["code"] if d["lastDisconnect"] else None
    err = d["lastError"]["code"] if d["lastError"] else None
    shot_err = d["screenshot"]["lastError"]["code"] if d["screenshot"]["lastError"] else None
    print(
        f"[state {tag}] status={d['status']} connected={d['connected']} connCount={d['connectionCount']} "
        f"events(total={ev['total']},accepted={ev['accepted']},filtered={ev['filtered']},suppressedLogs={ev['suppressedEventLogs']}) "
        f"lastPkg={ev['lastEventPackage']} disconnect={dis} lastError={err} shotErr={shot_err} "
        f"actions={len(d['actions'])} logs={len(d['recentLogs'])}"
    )


def pull_state(tag):
    do_action("refresh", wait=0.7)
    local = os.path.join(STATE_DIR, f"{tag}.json")
    subprocess.run(["adb", "pull", REMOTE_STATE, local], capture_output=True)
    d = json.load(open(local))
    summarize(tag, d)
    return d


def events_consistent(d):
    ev = d["events"]
    assert ev["total"] == ev["accepted"] + ev["filtered"], ev


def log_messages(d):
    return [x["message"] for x in d["recentLogs"]]


def step(message):
    print(f"[PASS] {message}")


def main():
    print("== T10 AccessibilityService 真机验收 ==")
    print(
        "device:",
        adb("shell", "getprop", "ro.product.manufacturer").strip(),
        adb("shell", "getprop", "ro.product.model").strip(),
        "API",
        adb("shell", "getprop", "ro.build.version.sdk").strip(),
    )
    print("t10 demo apk bytes:", os.path.getsize("spikes/t10-demo/build/outputs/apk/debug/t10-demo-debug.apk"))
    initial_enabled = adb("shell", "settings", "get", "secure", "enabled_accessibility_services").strip()
    print("initial enabled_accessibility_services:", repr(initial_enabled))
    # 如果上次运行残留了测试服务，先经系统设置页关闭
    if f"{PKG}/{SERVICE_CLASS}" in initial_enabled:
        toggle_service(DEMO_LABEL, False)
    if f"{PRODUCT_PKG}/{SERVICE_CLASS}" in initial_enabled:
        toggle_service(PRODUCT_LABEL, False)
    # 清理旧状态，确保从“未开启服务”的干净状态开始
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "pm", "clear", PKG)
    start_demo()

    # ---------- 1. 未连接：状态、截图异常、配置缺失/不完整校验 ----------
    d0 = pull_state("01-disconnected")
    assert d0["status"] == "DISCONNECTED" and d0["connected"] is False and d0["connectionCount"] == 0
    assert d0["config"] is None and d0["configWarnings"] == []
    assert d0["screenshot"]["lastSuccessAtElapsedMs"] is None
    step("未开启服务：初始状态 DISCONNECTED / connected=false / connectionCount=0")

    do_action("screenshot", wait=1.4)
    d1 = pull_state("02-not-connected-screenshot")
    assert d1["lastError"]["code"] == "NOT_CONNECTED", d1["lastError"]
    assert d1["screenshot"]["lastError"]["code"] == "NOT_CONNECTED"
    msgs1 = log_messages(d1)
    assert any("demo: screenshot failed: AccessibilityNotConnectedException" in m for m in msgs1), msgs1
    assert any("screenshot rejected: code=NOT_CONNECTED" in m for m in msgs1)
    step("未连接截图：抛 AccessibilityNotConnectedException，lastError=NOT_CONNECTED，状态与日志均记录")

    do_action("validate_null", wait=0.4)
    do_action("validate_empty", wait=0.4)
    d2 = pull_state("03-synthetic-config")
    syn = d2["syntheticConfigValidation"]
    assert syn["nullInfoValid"] is False and syn["emptyInfoValid"] is False
    assert any("serviceInfo 为空" in w for w in syn["nullInfoWarnings"]), syn["nullInfoWarnings"]
    assert len(syn["emptyInfoWarnings"]) == 5, syn["emptyInfoWarnings"]
    assert any("canTakeScreenshot" in w for w in syn["emptyInfoWarnings"])
    msgs2 = log_messages(d2)
    assert any("demo: synthetic config=null" in m for m in msgs2), msgs2
    assert any("demo: synthetic config=empty" in m for m in msgs2), msgs2
    step("配置缺失/不完整：serviceInfo=null 报 CONFIG_MISSING 语义告警；空配置报 5 项缺失（含 canTakeScreenshot/事件类型/节流）")
    shot_top("T10-disconnected.png")
    shot_status("T10-disconnected-status.png")

    # ---------- 2. 开启服务：配置校验通过 ----------
    enabled, flag, dumpsys = toggle_service(DEMO_LABEL, True)
    assert f"{PKG}/{SERVICE_CLASS}" in enabled and flag == "1", (enabled, flag)
    start_demo()
    d3 = pull_state("04-connected")
    assert d3["status"] == "CONNECTED" and d3["connected"] is True
    assert d3["connectionCount"] >= 1
    assert d3["configWarnings"] == [], d3["configWarnings"]
    cfg = d3["config"]
    assert cfg["eventTypes"] == "0x820", cfg
    assert cfg["notificationTimeoutMs"] == 100, cfg
    assert cfg["capabilities"] == "0xa1", cfg
    assert cfg["canRetrieveWindowContent"] and cfg["canPerformGestures"] and cfg["canTakeScreenshot"], cfg
    assert d3["policy"] == {"packageAllowlist": None, "logThrottleMs": 1000}, d3["policy"]
    assert d3["lastError"] is None
    msgs = log_messages(d3)
    assert any("service onCreate" in m for m in msgs), msgs[:5]
    assert any("service connected: eventTypes=0x820" in m and "canTakeScreenshot=true" in m for m in msgs), msgs[:8]
    assert any("demo: synthetic config=empty" in m for m in msgs), "跨 Activity 重建后日志缓冲应保留（进程级）"
    step("开启服务：CONNECTED；配置校验 eventTypes=0x820 / capabilities=0xa1(含 canTakeScreenshot) / notificationTimeout=100ms；告警为空")
    step("服务日志（内存日志缓冲，设备 logcat 被 HONOR HKS 占用时仍可取证）：onCreate + connected 配置摘要")
    shot_top("T10-connected.png")
    shot_status("T10-connected-status.png")

    # ---------- 3. 已连接截图 ----------
    do_action("screenshot", wait=1.6)
    d4 = pull_state("05-connected-screenshot")
    assert d4["screenshot"]["lastSuccessAtElapsedMs"] is not None
    assert d4["screenshot"]["lastError"] is None and d4["lastError"] is None
    msgs4 = log_messages(d4)
    success_lines = [m for m in msgs4 if m.startswith("screenshot success: ")]
    assert success_lines, msgs4[-5:]
    success_text = success_lines[-1]
    assert re.fullmatch(r"screenshot success: \d+x\d+", success_text), success_text
    assert any("demo: screenshot success: " in m for m in msgs4), msgs4[-5:]
    step(f"已连接截图：成功（{success_text.split('screenshot success: ')[-1]}），lastError 清空，日志记录 screenshot success")
    shot_top("T10-screenshot-success.png")

    # ---------- 4. 默认事件策略：事件接收 + 日志节流不丢事件 ----------
    base = d4["events"]
    for _ in range(3):
        do_action("trigger_event", wait=0.15)
    time.sleep(0.6)
    d5 = pull_state("06-events-default")
    e5 = d5["events"]
    events_consistent(d5)
    assert e5["accepted"] >= base["accepted"] + 3, (base, e5)
    assert e5["lastEventPackage"] == PKG and e5["lastEventType"] in ("0x800", "0x20"), e5
    assert e5["suppressedEventLogs"] > base["suppressedEventLogs"], (base, e5)
    emsgs = [m for m in log_messages(d5) if m.startswith("event accepted:")]
    assert emsgs, "未找到 event accepted 日志"
    assert any("suppressedSinceLastLog=" in m for m in emsgs)
    step(
        f"默认事件策略(不按包名过滤)：accepted {base['accepted']}→{e5['accepted']}，total=accepted+filtered；"
        f"1s 日志节流抑制 {e5['suppressedEventLogs']} 条日志但事件计数完整（未丢弃事件）"
    )

    # ---------- 5. 包名白名单过滤 ----------
    do_action("filter_own", wait=0.8)
    d6 = pull_state("07-filter-own")
    assert d6["policy"]["packageAllowlist"] == [PKG], d6["policy"]
    assert any("event policy updated: allowlist=[" in m for m in log_messages(d6))
    f_before = d6["events"]["filtered"]
    key("KEYCODE_HOME", wait=1.5)
    start_demo()
    d7 = pull_state("08-filter-after-home")
    assert d7["events"]["filtered"] > f_before, (f_before, d7["events"])
    events_consistent(d7)
    step(
        f"包名白名单(仅 {PKG})：HOME 触发其他应用事件被过滤，filtered {f_before}→{d7['events']['filtered']}，"
        f"filtered 事件不计入 accepted、仍计入 total"
    )
    shot_top("T10-filtered.png")

    # ---------- 6. 恢复默认策略：其他应用事件重新被接受 ----------
    do_action("filter_all", wait=0.8)
    d8 = pull_state("09-policy-all")
    assert d8["policy"]["packageAllowlist"] is None, d8["policy"]
    a_before = d8["events"]["accepted"]
    f_fixed = d8["events"]["filtered"]
    key("KEYCODE_HOME", wait=1.5)
    start_demo()
    d9 = pull_state("10-after-home-all")
    assert d9["events"]["accepted"] > a_before, (a_before, d9["events"])
    assert d9["events"]["filtered"] == f_fixed, (f_fixed, d9["events"])
    events_consistent(d9)
    all_msgs = log_messages(d9)
    other_pkg_logs = [m for m in all_msgs if m.startswith("event accepted:") and f"pkg={PKG}" not in m]
    assert other_pkg_logs, "ALL 策略下应记录到其他应用包名的事件日志"
    step(
        f"恢复默认策略(ALL)：HOME 期间其他应用事件重新被接受（accepted {a_before}→{d9['events']['accepted']}，filtered 保持 {f_fixed}），"
        f"日志出现其他包名事件（如 {other_pkg_logs[-1].split('pkg=')[-1].split(' ')[0]}）"
    )

    # ---------- 7. 系统解绑并自动重连（uiautomator dump 在 HONOR/API37 上会触发系统解绑重绑） ----------
    d_before = pull_state("11-before-system-unbind")
    c_before = d_before["connectionCount"]
    assert d_before["status"] == "CONNECTED"
    adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml")
    d_after = None
    for attempt in range(3):
        time.sleep(1.5 if attempt == 0 else 1.0)
        d_after = pull_state("12-after-system-rebind")
        if d_after["connectionCount"] >= c_before + 1 and d_after["status"] == "CONNECTED":
            break
    assert d_after["connectionCount"] >= c_before + 1, (c_before, d_after["connectionCount"])
    assert d_after["lastDisconnect"] is not None and d_after["lastDisconnect"]["code"] == "UNBOUND", d_after["lastDisconnect"]
    assert d_after["status"] == "CONNECTED" and d_after["connected"] is True
    assert d_after["configWarnings"] == []
    rebind_msgs = log_messages(d_after)
    assert any("onUnbind: code=UNBOUND" in m for m in rebind_msgs), "缺少 onUnbind 日志"
    assert any("service connected: eventTypes=0x820" in m for m in rebind_msgs), "缺少重连日志"
    prev_shot = d_after["screenshot"]["lastSuccessAtElapsedMs"]
    do_action("screenshot", wait=1.5)
    d_rebind_shot = pull_state("13-after-rebind-screenshot")
    assert d_rebind_shot["screenshot"]["lastError"] is None
    assert d_rebind_shot["screenshot"]["lastSuccessAtElapsedMs"] >= (prev_shot or 0)
    assert any("demo: screenshot success: " in m for m in log_messages(d_rebind_shot))
    step(
        f"系统解绑 + 自动重连：onUnbind(UNBOUND) 记录 lastDisconnect，随后自动 onServiceConnected，"
        f"connectionCount {c_before}→{d_after['connectionCount']}，状态恢复 CONNECTED，重连后截图成功"
    )
    shot_top("T10-system-rebind.png")

    # ---------- 8. 用户关闭无障碍服务：解绑、保持断开、截图未连接 ----------
    toggle_service(DEMO_LABEL, False)
    start_demo()
    d15 = pull_state("14-user-disabled")
    assert d15["status"] == "DISCONNECTED" and d15["connected"] is False
    assert d15["lastDisconnect"] is not None and d15["lastDisconnect"]["code"] == "UNBOUND", d15["lastDisconnect"]
    c_off = d15["connectionCount"]
    dis_at = d15["lastDisconnect"]["atElapsedMs"]
    step("用户关闭无障碍：onUnbind 记录 lastDisconnect=UNBOUND，状态 DISCONNECTED")
    time.sleep(3.0)
    d16 = pull_state("15-user-disabled-stable")
    assert d16["status"] == "DISCONNECTED" and d16["connected"] is False
    assert d16["connectionCount"] == c_off, (c_off, d16["connectionCount"])
    assert d16["lastDisconnect"]["atElapsedMs"] == dis_at
    step("用户关闭后保持断开 3 秒：无自动重连（connectionCount 与断开时间稳定），与系统解绑自动重绑区分")

    do_action("screenshot", wait=1.4)
    d17 = pull_state("16-disabled-screenshot")
    assert d17["lastError"]["code"] == "NOT_CONNECTED", d17["lastError"]
    assert d17["screenshot"]["lastError"]["code"] == "NOT_CONNECTED"
    assert d17["lastDisconnect"]["code"] == "UNBOUND"
    assert any("demo: screenshot failed: AccessibilityNotConnectedException" in m for m in log_messages(d17))
    step("关闭服务后截图：抛 AccessibilityNotConnectedException，lastError=NOT_CONNECTED，lastDisconnect=UNBOUND 保留")
    shot_top("T10-disabled.png")

    # ---------- 9. 重新开启：成功重连并恢复截图 ----------
    toggle_service(DEMO_LABEL, True)
    start_demo()
    d18 = pull_state("17-reconnected")
    assert d18["status"] == "CONNECTED" and d18["connected"] is True
    assert d18["connectionCount"] > c_off, (c_off, d18["connectionCount"])
    assert d18["configWarnings"] == [] and d18["lastError"] is None
    assert d18["lastDisconnect"]["code"] == "UNBOUND", "重连后应保留上次断开原因便于诊断"
    prev_shot2 = d18["screenshot"]["lastSuccessAtElapsedMs"]
    do_action("screenshot", wait=1.5)
    d19 = pull_state("18-reconnected-screenshot")
    assert d19["screenshot"]["lastError"] is None
    assert d19["screenshot"]["lastSuccessAtElapsedMs"] >= (prev_shot2 or 0)
    assert any("demo: screenshot success: " in m for m in log_messages(d19))
    step(
        f"重新开启服务：CONNECTED，connectionCount {c_off}→{d18['connectionCount']}（重连成功），"
        f"配置校验通过，lastError 清空，保留 lastDisconnect=UNBOUND；截图恢复成功"
    )
    shot_top("T10-reconnected.png")
    shot_status("T10-reconnected-status.png")

    # ---------- 10. 清理 demo 服务 ----------
    enabled, flag, _ = toggle_service(DEMO_LABEL, False)
    assert enabled in ("", "null"), repr(enabled)
    assert flag in ("0", "null", ""), flag
    step("清理：关闭 T10 Demo 无障碍服务，enabled_accessibility_services 恢复为空")

    # ---------- 11. 产品 app 自身的服务声明真机验证（开启/配置/关闭） ----------
    enabled, flag, dumpsys = toggle_service(PRODUCT_LABEL, True)
    assert f"{PRODUCT_PKG}/{SERVICE_CLASS}" in enabled and flag == "1", (enabled, flag)
    bound_line = re.search(r"Bound services:\{(.*)", dumpsys)
    assert bound_line, "产品 app 服务未出现在 Bound services"
    bound = bound_line.group(1)
    assert "label=ScriptLite," in bound, bound[:200]
    assert "capabilities=161" in bound and "TYPE_WINDOW_STATE_CHANGED" in bound and "TYPE_WINDOW_CONTENT_CHANGED" in bound, bound[:260]
    assert "notificationTimeout=100" in bound, bound[:260]
    adb("shell", "am", "start", "-n", f"{PRODUCT_PKG}/.MainActivity")
    time.sleep(1.2)
    focus = adb("shell", "dumpsys", "window")
    assert f"mCurrentFocus=Window{{" in focus and f"{PRODUCT_PKG}/" in focus, "产品主界面未正常前台显示"
    step("产品 app 服务：设置页开启后系统绑定成功，capabilities=161 / 事件类型与 100ms 节流符合正式配置；主界面正常运行")
    enabled, flag, _ = toggle_service(PRODUCT_LABEL, False)
    assert enabled in ("", "null"), repr(enabled)
    assert flag in ("0", "null", ""), flag
    final_enabled = adb("shell", "settings", "get", "secure", "enabled_accessibility_services").strip()
    final_flag = adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()
    assert final_enabled in ("", "null") and final_flag in ("0", "null", ""), (final_enabled, final_flag)
    step("清理：关闭产品 app 无障碍服务，最终 enabled_accessibility_services 为空、accessibility_enabled=0（已恢复设备原设置）")

    print("RESULT: ALL PASS")


if __name__ == "__main__":
    main()
