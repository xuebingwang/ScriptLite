#!/usr/bin/env python3
"""Spike B（T12 节点树读取 + T13 手势执行）真机验收脚本。

用法（仓库根目录）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:t12-demo:assembleDebug
    adb install -r spikes/t12-demo/build/outputs/apk/debug/t12-demo-debug.apk
    python3 spikes/t12-demo/verify_t12.py 2>&1 | tee docs/evidence/T12-T13-真机验收.txt
"""
import json
import os
import re
import subprocess
import time

PKG = "com.scriptlite.spike.t12"
LABEL = "ScriptLite T12 Demo"
COMP = f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/t12-demo-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "T12-T13-states")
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
    adb("shell", "am", "start", "-n", f"{PKG}/.T12Activity", "--es", "t12_action", action)
    time.sleep(wait)


def start_demo(wait=1.2):
    adb("shell", "am", "start", "-n", f"{PKG}/.T12Activity")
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
    nr = d["nodeRead"]
    print(
        f"[state {tag}] status={d['status']} connected={d['connected']} "
        f"nodeRead(ok={nr['ok'] if nr else None},err={nr.get('errorCode') if nr else None},"
        f"stats={nr.get('stats') if nr else None}) "
        f"gestures={len(d['gestures'])} counters={d['counters']}"
    )
    return d


def gesture_by_name(d, name, seq=None):
    matches = [g for g in d["gestures"] if g["name"] == name]
    assert matches, f"缺少手势记录 {name}: {[g['name'] for g in d['gestures']]}"
    if seq is not None:
        matches = [g for g in matches if g.get("seq") == seq]
    return matches[-1]


def step(message):
    print(f"[PASS] {message}")


def find_node(flat, id_suffix=None, text=None, desc=None):
    for n in flat:
        if id_suffix is not None and not str(n.get("id") or "").endswith(id_suffix):
            continue
        if text is not None and n.get("text") != text:
            continue
        if desc is not None and n.get("desc") != desc:
            continue
        return n
    return None


def main():
    print("== Spike B：T12 节点树读取 + T13 手势执行 真机验收 ==")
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
    assert COMP not in enabled_services(), "T12 测试服务清理失败"

    adb("shell", "am", "force-stop", PKG)
    adb("shell", "pm", "clear", PKG)
    start_demo()

    # 1. 未连接路径：节点读取 / 手势 / 非法参数 / 非法限制
    do_action("read_tree", wait=0.8)
    d01 = pull_state("01-read-not-connected")
    nr = d01["nodeRead"]
    assert nr["ok"] is False and nr["errorCode"] == "NOT_CONNECTED", nr
    assert nr["stats"]["nodeCount"] == 0, nr
    assert d01["lastError"]["code"] == "NOT_CONNECTED", d01["lastError"]
    step("T12 未连接节点读取：Failure NOT_CONNECTED（stats.nodeCount=0），lastError 记录，未崩溃")

    do_action("gesture_not_connected", wait=1.0)
    d02 = pull_state("02-gesture-not-connected")
    g = gesture_by_name(d02, "not_connected")
    assert g["success"] is False and g["errorCode"] == "NOT_CONNECTED", g
    assert g["callbackOnMain"] is True, g
    assert d02["gesture"]["failureCount"] >= 1, d02["gesture"]
    assert d02["gesture"]["lastGestureError"]["code"] == "NOT_CONNECTED", d02["gesture"]
    step("T13 未连接手势：Failure NOT_CONNECTED（主线程回调），gesture 统计与 lastError 记录，未崩溃")

    do_action("gesture_invalid", wait=0.8)
    d03 = pull_state("03-gesture-invalid-args")
    inv = gesture_by_name(d03, "invalid")
    for key in ("clickNaN", "swipeDurationZero", "clickTimeoutZero", "longPressDurationNegative"):
        assert inv[key]["threw"] is True and inv[key]["exceptionType"] == "IllegalArgumentException", (key, inv)
    step("T13 非法参数：NaN 坐标 / duration=0 / timeout=0 / duration<0 均抛 IllegalArgumentException")

    do_action("invalid_limits", wait=0.8)
    d04 = pull_state("04-invalid-limits")
    il = d04["invalidLimitChecks"]
    assert il["maxDepthNegative"]["threw"] is True and il["maxDepthNegative"]["exceptionType"] == "IllegalArgumentException", il
    assert il["maxNodesZero"]["threw"] is True and il["maxNodesZero"]["exceptionType"] == "IllegalArgumentException", il
    step("T12 非法限制：maxDepth<0 / maxNodes=0 均抛 IllegalArgumentException")
    shot("T12-T13-disconnected.png")

    # 2. 开启服务
    enabled, flag = toggle_service(LABEL, True)
    assert COMP in enabled and flag == "1", (enabled, flag)
    start_demo()
    d05 = pull_state("05-connected")
    assert d05["status"] == "CONNECTED" and d05["connected"] is True, d05
    assert d05["lastError"] is None, d05["lastError"]
    step("开启 T12 Demo 服务：CONNECTED，配置校验通过（读取窗口内容 + 手势能力）")
    shot("T12-T13-connected.png")

    # 3. T12 节点树读取：字段/嵌套/坐标
    do_action("read_tree", wait=0.8)
    d06 = pull_state("06-read-tree")
    nr = d06["nodeRead"]
    assert nr["ok"] is True, nr
    st = nr["stats"]
    assert st["nodeCount"] >= 8 and st["truncated"] is False, st
    assert st["maxDepthReached"] >= 3, st
    assert st["maxDepth"] == 32 and st["maxNodes"] == 1000, st
    assert nr["rootPackage"] == PKG, nr
    flat = nr["flat"]
    assert nr["flattenCount"] == st["nodeCount"], (nr["flattenCount"], st)
    root_node = find_node(flat, id_suffix=":id/node_root")
    assert "FrameLayout" in nr["rootClass"] or "LinearLayout" in nr["rootClass"], nr
    title = find_node(flat, id_suffix=":id/node_title")
    assert title and title["text"] == "T12/T13 节点与手势验收（Spike B）", title
    assert title["desc"] == "node_title_desc" and title["className"] == "android.widget.TextView", title
    assert title["packageName"] == PKG, title
    b = title["bounds"]
    assert 0 <= b["left"] < b["right"] <= 1264 and 0 <= b["top"] < b["bottom"] <= 2800, b
    assert title["visibleToUser"] is True, title
    leaf = find_node(flat, id_suffix=":id/node_nested_leaf")
    assert leaf and leaf["text"] == "nested_leaf_text" and leaf["desc"] == "nested_leaf_desc", leaf
    assert leaf["depth"] >= 3, leaf
    click_node = find_node(flat, id_suffix=":id/target_click")
    assert click_node and click_node["clickable"] is True, click_node
    assert click_node["text"] == "点击目标 click_target" and click_node["desc"] == "click_target_desc", click_node
    swipe_node = find_node(flat, id_suffix=":id/target_swipe")
    assert swipe_node and swipe_node["desc"] == "swipe_target_desc", swipe_node
    long_node = find_node(flat, id_suffix=":id/target_long_press")
    assert long_node and long_node["text"] == "长按目标 long_press_target", long_node
    assert long_node["clickable"] is True, long_node
    step(
        f"T12 节点树读取：ok=true，共 {st['nodeCount']} 个节点（maxDepthReached={st['maxDepthReached']}，"
        f"{st['elapsedMs']}ms）；text/id/desc/className/packageName/bounds/clickable/enabled/visibleToUser "
        f"字段正确，3 层嵌套叶子 depth={leaf['depth']}，包名={nr['rootPackage']}"
    )

    # 4. T12 限制：maxDepth / maxNodes 截断
    do_action("read_limits", wait=0.8)
    d07 = pull_state("07-read-limits")
    ld = d07["limitDepthRead"]
    ln = d07["limitNodesRead"]
    assert ld["ok"] is True, ld
    assert ld["stats"]["maxDepth"] == 1 and ld["stats"]["maxDepthReached"] <= 1, ld["stats"]
    assert ld["stats"]["truncated"] is True, ld["stats"]
    assert ld["stats"]["nodeCount"] < st["nodeCount"], (ld["stats"], st)
    assert ln["ok"] is True, ln
    assert ln["stats"]["maxNodes"] == 3 and ln["stats"]["nodeCount"] == 3, ln["stats"]
    assert ln["stats"]["truncated"] is True and ln["flattenCount"] == 3, ln
    step(
        f"T12 深度/数量限制：maxDepth=1 截断（maxDepthReached={ld['stats']['maxDepthReached']}，"
        f"nodeCount={ld['stats']['nodeCount']}，truncated=true）；maxNodes=3 截断（nodeCount=3，truncated=true）"
    )

    # 5. T13 真实 click
    before = d07["counters"]
    succ_before = d07["gesture"]["successCount"]
    do_action("gesture_click", wait=1.3)
    d08 = pull_state("08-gesture-click")
    g = gesture_by_name(d08, "click")
    assert g["success"] is True and g["type"] == "CLICK" and g["callbackOnMain"] is True, g
    assert g["clickCountAfter"] > before["click"], (before, g)
    assert d08["counters"]["click"] > before["click"], (before, d08["counters"])
    assert d08["gesture"]["successCount"] > succ_before, d08["gesture"]
    assert any("click_target clicked" in a for a in d08["actions"]), d08["actions"][-10:]
    step(
        f"T13 click：真实 dispatchGesture 成功（{g['elapsedMs']}ms，主线程回调），"
        f"点击目标计数 {before['click']}→{d08['counters']['click']}"
    )
    shot("T12-T13-gesture-click.png")

    # 6. T13 真实 swipe
    before = d08["counters"]
    succ_before = d08["gesture"]["successCount"]
    do_action("gesture_swipe", wait=1.3)
    d09 = pull_state("09-gesture-swipe")
    g = gesture_by_name(d09, "swipe")
    assert g["success"] is True and g["type"] == "SWIPE" and g["callbackOnMain"] is True, g
    assert g["swipeCountAfter"] > before["swipe"], (before, g)
    assert d09["counters"]["swipe"] > before["swipe"], (before, d09["counters"])
    assert d09["counters"]["lastSwipeDeltaX"] > 40, d09["counters"]
    assert d09["gesture"]["successCount"] > succ_before, d09["gesture"]
    assert any("swipe_target received" in a for a in d09["actions"]), d09["actions"][-10:]
    step(
        f"T13 swipe：真实滑动成功（{g['elapsedMs']}ms，主线程回调），滑动目标收到 dx="
        f"{d09['counters']['lastSwipeDeltaX']}px（次数 {before['swipe']}→{d09['counters']['swipe']}）"
    )

    # 7. T13 真实 longPress
    before = d09["counters"]
    succ_before = d09["gesture"]["successCount"]
    do_action("gesture_long_press", wait=1.7)
    d10 = pull_state("10-gesture-long-press")
    g = gesture_by_name(d10, "long_press")
    assert g["success"] is True and g["type"] == "LONG_PRESS" and g["callbackOnMain"] is True, g
    assert g["longPressCountAfter"] > before["longPress"], (before, g)
    assert d10["counters"]["longPress"] > before["longPress"], (before, d10["counters"])
    assert d10["gesture"]["successCount"] > succ_before, d10["gesture"]
    assert any("long_press_target triggered" in a for a in d10["actions"]), d10["actions"][-10:]
    step(
        f"T13 longPress：真实长按成功（{g['elapsedMs']}ms，主线程回调），长按目标计数 "
        f"{before['longPress']}→{d10['counters']['longPress']}"
    )

    # 8. T13 取消路径
    cancel_before = d10["gesture"]["cancelCount"]
    fail_before = d10["gesture"]["failureCount"]
    do_action("gesture_cancel", wait=1.3)
    d11 = pull_state("11-gesture-cancel")
    g = gesture_by_name(d11, "cancel")
    assert g["success"] is False and g["errorCode"] == "GESTURE_CANCELLED", g
    assert g["cancelled"] is True and g["timedOut"] is False and g["callbackOnMain"] is True, g
    assert d11["gesture"]["cancelCount"] > cancel_before, (cancel_before, d11["gesture"])
    assert d11["gesture"]["failureCount"] > fail_before, d11["gesture"]
    assert d11["gesture"]["lastGestureError"]["code"] == "GESTURE_CANCELLED", d11["gesture"]
    step("T13 取消：GestureRequest.cancel() 回调 GESTURE_CANCELLED（cancelled=true，主线程回调），统计记录")

    # 9. T13 超时路径
    timeout_before = d11["gesture"]["timeoutCount"]
    do_action("gesture_timeout", wait=1.3)
    d12 = pull_state("12-gesture-timeout")
    g = gesture_by_name(d12, "timeout")
    assert g["success"] is False and g["errorCode"] == "GESTURE_TIMEOUT", g
    assert g["timedOut"] is True and g["cancelled"] is False and g["callbackOnMain"] is True, g
    assert d12["gesture"]["timeoutCount"] > timeout_before, (timeout_before, d12["gesture"])
    assert d12["gesture"]["lastGestureError"]["code"] == "GESTURE_TIMEOUT", d12["gesture"]
    step("T13 超时：timeoutMs=1ms 未收到系统回调前触发 GESTURE_TIMEOUT（timedOut=true，主线程回调），统计记录")

    # 10. 清理并恢复设备状态
    enabled, flag = toggle_service(LABEL, False)
    assert COMP not in enabled and flag in ("0", "null", ""), (enabled, flag)
    start_demo()
    d13 = pull_state("13-cleanup")
    assert d13["status"] == "DISCONNECTED" and d13["connected"] is False, d13
    final_enabled = enabled_services()
    final_flag = adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()
    assert final_enabled in ("", "null") and final_flag in ("0", "null", ""), (final_enabled, final_flag)
    step("清理：关闭 T12 Demo 服务，enabled_accessibility_services 为空、accessibility_enabled=0，设备恢复初始状态")

    print("RESULT: ALL PASS")


if __name__ == "__main__":
    main()
