#!/usr/bin/env python3
"""Spike A（T11 状态检测与开启引导 + T14 断连/重连恢复）真机验收脚本。

用法（仓库根目录）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:t11-demo:assembleDebug
    adb install -r spikes/t11-demo/build/outputs/apk/debug/t11-demo-debug.apk
    python3 spikes/t11-demo/verify_t11.py 2>&1 | tee docs/evidence/T11-T14-真机验收.txt
"""
import json
import os
import re
import subprocess
import time

PKG = "com.scriptlite.spike.t11"
LABEL = "ScriptLite T11 Demo"
COMP = f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/t11-demo-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "T11-T14-states")
os.makedirs(STATE_DIR, exist_ok=True)


def adb(*args):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    return r.stdout


def tap(x, y, wait=0.7):
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(wait)


def swipe(x1, y1, x2, y2, ms=300, wait=0.5):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(ms))
    time.sleep(wait)


def do_action(action, wait=0.8):
    adb("shell", "am", "start", "-n", f"{PKG}/.T11Activity", "--es", "t11_action", action)
    time.sleep(wait)


def start_demo(wait=1.2):
    adb("shell", "am", "start", "-n", f"{PKG}/.T11Activity")
    time.sleep(wait)


def shot(name):
    data = subprocess.check_output(["adb", "exec-out", "screencap", "-p"])
    path = os.path.join(EVID, name)
    with open(path, "wb") as f:
        f.write(data)
    print(f"[screenshot] {path} ({len(data)} bytes)")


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
        out.append({
            "text": attr("text"),
            "desc": attr("content-desc"),
            "cls": attr("class"),
            "checked": attr("checked"),
            "bounds": tuple(int(v) for v in bm.groups()),
        })
    return out


def find_text(label):
    for n in ui_nodes():
        if n["text"] == label:
            return n
    return None


def enabled_services():
    return adb("shell", "settings", "get", "secure", "enabled_accessibility_services").strip()


def toggle_service(label, enable):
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
    l, t, r, b = target["bounds"]
    tap((l + r) // 2, (t + b) // 2, wait=1.2)
    ns = ui_nodes()
    switch = next((n for n in ns if n["cls"] == "android.widget.Switch"), None)
    assert switch, "详情页未找到 Switch 控件: " + str([(n["text"], n["cls"]) for n in ns[:10]])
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
        tap(confirm["bounds"][0], (confirm["bounds"][1] + confirm["bounds"][3]) // 2, wait=1.5)
    time.sleep(1.0)
    enabled = enabled_services()
    flag = adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()
    print(f"[settings] enabled_accessibility_services={enabled!r} accessibility_enabled={flag!r}")
    return enabled, flag


def pull_state(tag):
    do_action("refresh", wait=0.8)
    local = os.path.join(STATE_DIR, f"{tag}.json")
    if os.path.exists(local):
        os.remove(local)
    r = subprocess.run(["adb", "pull", REMOTE_STATE, local], capture_output=True, text=True)
    assert r.returncode == 0 and os.path.exists(local), f"拉取状态失败: {r.stderr}"
    with open(local, encoding="utf-8") as f:
        d = json.load(f)
    g = d["guide"]
    rec = d["recovery"]
    print(
        f"[state {tag}] status={d['status']} connected={d['connected']} connCount={d['connectionCount']} "
        f"guide={g['state']}(enabledInSettings={g['enabledInSettings']}) "
        f"recovery(dis={rec['disconnectCount']},re={rec['reconnectCount']},recovered={rec['recovered']},"
        f"prompt={rec['showDisconnectPrompt']}) events={len(d['events'])}"
    )
    return d


def step(message):
    print(f"[PASS] {message}")


def main():
    print("== Spike A：T11 状态检测与开启引导 + T14 断连/重连恢复 真机验收 ==")
    print(
        "device:",
        adb("shell", "getprop", "ro.product.manufacturer").strip(),
        adb("shell", "getprop", "ro.product.model").strip(),
        "API",
        adb("shell", "getprop", "ro.build.version.sdk").strip(),
    )
    initial_enabled = enabled_services()
    print("initial enabled_accessibility_services:", repr(initial_enabled))
    if COMP in initial_enabled:
        toggle_service(LABEL, False)
    assert COMP not in enabled_services(), "T11 测试服务清理失败"

    adb("shell", "am", "force-stop", PKG)
    adb("shell", "pm", "clear", PKG)
    start_demo()

    # 1. 未连接：状态检测 + 引导态 + 断连提示初始态
    d01 = pull_state("01-disconnected")
    assert d01["status"] == "DISCONNECTED" and d01["connected"] is False, d01
    assert d01["connectionCount"] == 0, d01
    g = d01["guide"]
    assert g["state"] == "DISABLED", g
    assert g["needsSettings"] is True, g
    assert g["enabledInSettings"] is False, g
    assert g["settingsIntentResolvable"] is True, g
    assert g["actionLabel"] and g["title"] and g["message"], g
    rec = d01["recovery"]
    assert rec["disconnectCount"] == 0 and rec["reconnectCount"] == 0, rec
    assert rec["recovered"] is False and rec["showDisconnectPrompt"] is False and rec["prompt"] is None, rec
    step(
        f"T11 未连接状态检测：DISCONNECTED / connected=false；引导态=DISABLED，按钮“{g['actionLabel']}”，"
        f"系统设置可解析={g['settingsIntentResolvable']}；初始无断连提示"
    )
    shot("T11-T14-disconnected.png")

    # 2. T14 断连错误处理：未连接截图返回 NOT_CONNECTED
    do_action("screenshot", wait=1.5)
    d02 = pull_state("02-disconnected-screenshot")
    ls = d02["lastScreenshot"]
    assert ls and ls["success"] is False and ls["errorCode"] == "NOT_CONNECTED", ls
    assert ls["callbackOnMain"] is True, ls
    assert d02["lastError"]["code"] == "NOT_CONNECTED", d02["lastError"]
    step("T14 未连接错误处理：截图失败 NOT_CONNECTED（主线程回调），lastError 同步记录，未崩溃")

    # 3. T11 开启引导：跳转系统无障碍设置页
    do_action("open_settings", wait=1.5)
    focus = adb("shell", "dumpsys", "window")
    m = re.search(r"mCurrentFocus=Window\{[^}]*\}", focus)
    focus_line = m.group(0) if m else ""
    print("[focus]", focus_line)
    assert "settings" in focus_line.lower() or "设置" in focus_line, focus_line
    d03 = pull_state("03-guide-settings-opened")
    assert any("open_accessibility_settings -> true" in a for a in d03["actions"]), d03["actions"][-10:]
    shot("T11-T14-guide-settings.png")
    step(f"T11 开启引导跳转：openAccessibilitySettings=true，当前前台为系统设置页（{focus_line[:90]}）")
    start_demo()

    # 4. 开启服务：CONNECTED + 引导态 CONNECTED + 状态广播
    enabled, flag = toggle_service(LABEL, True)
    assert COMP in enabled and flag == "1", (enabled, flag)
    start_demo()
    d04 = pull_state("04-connected")
    assert d04["status"] == "CONNECTED" and d04["connected"] is True, d04
    assert d04["connectionCount"] >= 1, d04
    assert d04["guide"]["state"] == "CONNECTED" and d04["guide"]["needsSettings"] is False, d04["guide"]
    assert d04["recovery"]["showDisconnectPrompt"] is False, d04["recovery"]
    assert d04["lastError"] is None, d04["lastError"]
    assert any(e["change"] == "CONNECTED" for e in d04["events"]), d04["events"]
    step(
        f"T11 开启后状态：CONNECTED / connectionCount={d04['connectionCount']}，引导态=CONNECTED，"
        f"状态广播收到 CONNECTED 事件"
    )
    shot("T11-T14-connected.png")

    # 5. 已连接截图成功（作为恢复后的对照）
    do_action("screenshot", wait=1.5)
    d05 = pull_state("05-connected-screenshot")
    ls5 = d05["lastScreenshot"]
    assert ls5 and ls5["success"] is True and ls5["callbackOnMain"] is True, ls5
    assert ls5["width"] == 1264 and ls5["height"] == 2800, ls5
    step(f"T14 已连接截图正常：{ls5['width']}x{ls5['height']}，主线程回调，耗时 {ls5['elapsedMs']}ms")

    # 6. T14 断连：关闭服务 -> DISCONNECTED + 断连提示 + 状态广播
    c_before = d05["connectionCount"]
    rec_before = d05["recovery"]
    enabled, flag = toggle_service(LABEL, False)
    assert COMP not in enabled, enabled
    start_demo()
    d06 = pull_state("06-disconnected-after-disable")
    assert d06["status"] == "DISCONNECTED" and d06["connected"] is False, d06
    assert d06["lastDisconnect"] is not None and d06["lastDisconnect"]["code"] in ("UNBOUND", "DESTROYED"), d06
    rec6 = d06["recovery"]
    assert rec6["disconnectCount"] > rec_before["disconnectCount"], (rec_before, rec6)
    assert rec6["recovered"] is False, rec6
    assert rec6["showDisconnectPrompt"] is True and rec6["prompt"], rec6
    assert "重新开启" in rec6["prompt"], rec6["prompt"]
    assert rec6["lastDisconnect"]["code"] == d06["lastDisconnect"]["code"], rec6
    assert d06["guide"]["state"] in ("DISABLED", "ENABLED_NOT_CONNECTED"), d06["guide"]
    assert any(e["change"] == "DISCONNECTED" and e["showDisconnectPrompt"] is True for e in d06["events"]), d06["events"]
    step(
        f"T14 断连检测：关闭服务后 DISCONNECTED，lastDisconnect={d06['lastDisconnect']['code']}，"
        f"断连提示已展示（disconnectCount {rec_before['disconnectCount']}→{rec6['disconnectCount']}，"
        f"prompt=“{rec6['prompt']}”），状态广播收到 DISCONNECTED"
    )
    shot("T11-T14-disconnected-prompt.png")

    # 7. T14 断连后错误处理：截图返回 NOT_CONNECTED
    do_action("screenshot", wait=1.5)
    d07 = pull_state("07-disconnected-screenshot")
    ls7 = d07["lastScreenshot"]
    assert ls7 and ls7["success"] is False and ls7["errorCode"] == "NOT_CONNECTED", ls7
    assert ls7["callbackOnMain"] is True, ls7
    assert d07["lastError"]["code"] == "NOT_CONNECTED", d07["lastError"]
    assert d07["lastDisconnect"]["code"] in ("UNBOUND", "DESTROYED"), d07["lastDisconnect"]
    step("T14 断连后截图：返回 NOT_CONNECTED（主线程回调），lastError 记录且保留 lastDisconnect，未崩溃")

    # 8. T14 重连恢复：重新开启服务 -> CONNECTED + recovered + 截图恢复
    rec7 = d07["recovery"]
    enabled, flag = toggle_service(LABEL, True)
    assert COMP in enabled and flag == "1", (enabled, flag)
    start_demo()
    d08 = pull_state("08-reconnected")
    assert d08["status"] == "CONNECTED" and d08["connected"] is True, d08
    assert d08["connectionCount"] > c_before, (c_before, d08["connectionCount"])
    rec8 = d08["recovery"]
    assert rec8["reconnectCount"] > rec7["reconnectCount"], (rec7, rec8)
    assert rec8["recovered"] is True, rec8
    assert rec8["showDisconnectPrompt"] is False and rec8["prompt"] is None, rec8
    assert rec8["lastDisconnect"]["code"] in ("UNBOUND", "DESTROYED"), rec8["lastDisconnect"]
    assert d08["guide"]["state"] == "CONNECTED", d08["guide"]
    assert d08["lastError"] is None, d08["lastError"]
    changes = [e["change"] for e in d08["events"]]
    assert "DISCONNECTED" in changes and "CONNECTED" in changes, changes
    step(
        f"T14 重连恢复：重新开启后 CONNECTED，connectionCount {c_before}→{d08['connectionCount']}，"
        f"recovered=true（reconnectCount {rec7['reconnectCount']}→{rec8['reconnectCount']}），断连提示清除，"
        f"状态广播包含 DISCONNECTED→CONNECTED"
    )
    do_action("screenshot", wait=1.5)
    d09 = pull_state("09-reconnected-screenshot")
    ls9 = d09["lastScreenshot"]
    assert ls9 and ls9["success"] is True and ls9["callbackOnMain"] is True, ls9
    assert ls9["width"] == 1264 and ls9["height"] == 2800, ls9
    assert d09["status"] == "CONNECTED" and d09["lastError"] is None, d09
    step(
        f"T14 恢复后功能验证：截图成功 {ls9['width']}x{ls9['height']}，主线程回调，"
        f"耗时 {ls9['elapsedMs']}ms；lastError 清空"
    )
    shot("T11-T14-reconnected.png")

    # 9. 清理并恢复设备状态
    enabled, flag = toggle_service(LABEL, False)
    assert COMP not in enabled and flag in ("0", "null", ""), (enabled, flag)
    start_demo()
    d10 = pull_state("10-cleanup")
    assert d10["status"] == "DISCONNECTED" and d10["connected"] is False, d10
    final_enabled = enabled_services()
    final_flag = adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()
    assert final_enabled in ("", "null") and final_flag in ("0", "null", ""), (final_enabled, final_flag)
    step("清理：关闭 T11 Demo 服务，enabled_accessibility_services 为空、accessibility_enabled=0，设备恢复初始状态")

    print("RESULT: ALL PASS")


if __name__ == "__main__":
    main()
