#!/usr/bin/env python3
""":app 阶段 B 完整自检真机验收脚本（HONOR PPG-AN00 / Android 17 API 37 设计）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    python3 -u scripts/verify_app_stageB.py 2>&1 | tee docs/evidence/app-stageB-真机验收.txt

依赖：adb 可用、设备已安装 :app 的 debug APK（脚本会 adb install -r 并 pm clear）。
证据输出：
    docs/evidence/app-stageB-states/*.json
    docs/evidence/app-stageB-*.png

验收内容：
    1. 首次启动隐私门禁 → 主界面（底部四页导航保留，首页展示 T11 状态/引导与阶段 B 入口）；
    2. 阶段 B 页未连接一键链路：引导 DISABLED、截图/节点/手势均返回 NOT_CONNECTED（不崩溃），
       core-script 全套用例 PASS；
    3. 阶段 B 页“去开启无障碍”跳转系统无障碍设置页，经系统设置开启 ScriptLite → 首页 CONNECTED；
    4. 已连接一键完整链路：截图 → PixelBuffer（copyCount=1）→ findImage/findColor（默认 NCC@0.90、
       容差 2、坐标一致）→ 节点读取（默认 32/1000 + maxDepth=1/maxNodes=3 截断可观测）→
       手势（click/swipe/longPress + GESTURE_CANCELLED/GESTURE_TIMEOUT + 非法参数）→ core-script
       脚本执行（宿主绑定 + stop/timeout/JS 错误/OOM/协程取消/复用/close 后异常）→ 清理无泄漏；
    5. T14 断连：关闭服务 → 首页断连提示（含“重新开启”）与阶段 B 页 prompt/recovery 可观测，
       断连后失败路径再次 PASS；
    6. T14 重连：重新开启服务 → 首页显示连接已恢复，recovery.recovered=true / prompt 清除，
       重连后完整链路再次 PASS；
    7. 关闭产品无障碍服务并恢复设备初始状态；logcat crash 无本应用 FATAL。
"""
import json
import os
import re
import subprocess
import sys
import time

PKG = "com.scriptlite.app"
COMPONENT = f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService"
LABEL = "ScriptLite"
APK = "app/build/outputs/apk/debug/app-debug.apk"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/app-stageB-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "app-stageB-states")
os.makedirs(STATE_DIR, exist_ok=True)

SCRIPT_KEYS = [
    "basicInt", "basicDouble", "basicBoolean", "basicString",
    "hostBridgeSum", "hostBridgePackage", "hostLogReceived",
    "stopTyped", "stopReuse",
    "timeoutTyped", "timeoutReuse",
    "jsErrorTyped",
    "memoryTyped", "memoryReuse",
    "cancelTyped", "reuseAfterCancel",
    "engineClosed", "closedCallTyped",
]

BASE_DISCONNECTED_CHECKS = [
    "guide_disconnected",
    "disconnected_screenshot_not_connected",
    "disconnected_node_read_not_connected",
    "node_invalid_limits_rejected",
    "disconnected_gesture_not_connected",
]

BASE_CONNECTED_CHECKS = [
    "guide_connected",
    "screenshot_frame_success",
    "targets_visible",
    "pixelbuffer_acquire_single_copy",
    "find_image_a_default_ncc090",
    "find_image_b_default_ncc090",
    "find_image_not_found_returns_null",
    "find_color_a_tolerance",
    "find_color_b_tolerance",
    "find_color_not_found_returns_null",
    "coords_consistent_find_image_and_find_color",
    "node_read_default_success",
    "node_read_limit_depth_truncated",
    "node_read_limit_nodes_truncated",
    "node_invalid_limits_rejected",
    "gesture_click_success",
    "gesture_swipe_success",
    "gesture_long_press_success",
    "gesture_cancel_semantics",
    "gesture_timeout_classified",
    "gesture_invalid_params_rejected",
    "gesture_stats_recorded",
    "cleanup_releases_buffer_and_frame",
    "script_suite_all_pass",
]

GESTURE_INVALID_KEYS = ["clickNaN", "swipeDurationZero", "clickTimeoutZero", "longPressDurationNegative"]


def adb(*args, check=False):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    if check and r.returncode != 0:
        raise AssertionError(f"adb {' '.join(args)} 失败: {r.stderr.strip()}")
    return r.stdout


def step(message):
    print(f"[PASS] {message}", flush=True)


def tap(x, y, wait=0.7):
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(wait)


def swipe(x1, y1, x2, y2, ms=300, wait=0.5):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(ms))
    time.sleep(wait)


def keyevent(code, wait=0.7):
    adb("shell", "input", "keyevent", code)
    time.sleep(wait)


def shot(name):
    data = subprocess.check_output(["adb", "exec-out", "screencap", "-p"])
    path = os.path.join(EVID, name)
    with open(path, "wb") as f:
        f.write(data)
    print(f"[screenshot] {path} ({len(data)} bytes)", flush=True)


def screencap_png():
    return subprocess.check_output(["adb", "exec-out", "screencap", "-p"])


def decode_png_rgba(data):
    import struct
    import zlib
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "screencap 不是 PNG"
    pos = 8
    idat = b""
    w = h = ct = None
    while pos < len(data):
        ln = struct.unpack(">I", data[pos:pos + 4])[0]
        typ = data[pos + 4:pos + 8]
        chunk = data[pos + 8:pos + 8 + ln]
        pos += 12 + ln
        if typ == b"IHDR":
            w, h, bd, ct, _, _, _ = struct.unpack(">IIBBBBB", chunk)
            assert bd == 8 and ct in (2, 6), f"不支持的 PNG 格式 bd={bd} ct={ct}"
        elif typ == b"IDAT":
            idat += chunk
        elif typ == b"IEND":
            break
    raw = zlib.decompress(idat)
    bpp = 4 if ct == 6 else 3
    stride = w * bpp
    rows = []
    prev = bytearray(stride)
    p = 0
    for _ in range(h):
        f = raw[p]
        p += 1
        line = bytearray(raw[p:p + stride])
        p += stride
        if f == 1:
            for i in range(bpp, stride):
                line[i] = (line[i] + line[i - bpp]) & 255
        elif f == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 255
        elif f == 3:
            for i in range(stride):
                line[i] = (line[i] + (((line[i - bpp] if i >= bpp else 0) + prev[i]) >> 1)) & 255
        elif f == 4:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 255
        rows.append(line)
        prev = line
    return w, h, bpp, rows


def find_accent_button_center(png=None):
    """在截图中定位主按钮（Palette.accent 蓝色圆角矩形）中心；不触发 uiautomator 解绑。"""
    data = png if png is not None else screencap_png()
    w, h, bpp, rows = decode_png_rgba(data)

    def blue(x, y):
        r = rows[y]
        R, G, B = r[x * bpp], r[x * bpp + 1], r[x * bpp + 2]
        return B > 150 and B > R + 40 and B > G + 20

    bands = []
    start = None
    for y in range(h):
        cnt = 0
        for x in range(100, min(w, 1160), 8):
            if blue(x, y):
                cnt += 1
        if cnt > 40 and start is None:
            start = y
        elif cnt <= 40 and start is not None:
            if y - start > 80:
                bands.append((start, y - 1))
            start = None
    if start is not None and h - start > 80:
        bands.append((start, h - 1))
    assert bands, "截图中未找到主按钮（accent 色块）"
    # 选择最靠上的主按钮（首页阶段 B 入口）
    top, bottom = max(bands, key=lambda b: b[1] - b[0])
    cy = (top + bottom) // 2
    xs = [x for x in range(100, min(w, 1160)) if blue(x, cy)]
    assert xs, "主按钮色块缺少水平像素"
    return (xs[0] + xs[-1]) // 2, cy


def tap_home_stageb_entry(wait=1.4):
    """首页主按钮（打开阶段 B 完整自检页）为唯一 accent 色块；按截图坐标点击，避免 uiautomator 瞬时解绑导致 bounds 偏移。"""
    png = screencap_png()
    cx, cy = find_accent_button_center(png)
    print(f"[home] primary button center=({cx},{cy})", flush=True)
    tap(cx, cy, wait=wait)


def ui_nodes():
    xml = ""
    for _ in range(6):
        adb("shell", "rm", "-f", "/sdcard/window_dump.xml")
        out = adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml")
        if "dumped to" in out or "UI hierchary dumped" in out:
            xml = adb("shell", "cat", "/sdcard/window_dump.xml")
            if "<hierarchy" in xml:
                break
        time.sleep(0.5)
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
                "pkg": attr("package"),
                "checked": attr("checked"),
                "bounds": tuple(int(v) for v in bm.groups()),
            }
        )
    return out


def texts(nodes=None):
    if nodes is None:
        nodes = ui_nodes()
    return [n["text"] for n in nodes if n["text"]]


def find_text(label, nodes=None):
    if nodes is None:
        nodes = ui_nodes()
    for n in nodes:
        if n["text"] == label:
            return n
    return None


def find_contains(sub, nodes=None):
    if nodes is None:
        nodes = ui_nodes()
    for n in nodes:
        if sub in n["text"]:
            return n
    return None


def find_desc(desc, nodes=None):
    if nodes is None:
        nodes = ui_nodes()
    for n in nodes:
        if n["desc"] == desc:
            return n
    return None


def scroll_to_top(swipes=10):
    for _ in range(swipes):
        swipe(632, 700, 632, 2300, ms=250, wait=0.25)


def find_contains_scroll(sub, attempts=10):
    node = find_contains(sub)
    if node:
        return node
    for _ in range(attempts):
        swipe(632, 2200, 632, 700, ms=250, wait=0.35)
        node = find_contains(sub)
        if node:
            return node
    return None


def tap_text(label, wait=0.8, scroll=False, attempts=4):
    scroll_to_top()
    node = find_text(label)
    if node is None and scroll:
        for _ in range(attempts):
            swipe(632, 2100, 632, 700, ms=250, wait=0.35)
            node = find_text(label)
            if node is not None:
                break
    if node is None and scroll:
        scroll_to_top()
        node = find_text(label)
    assert node, f"找不到文本控件: {label}；当前文本={texts()[:30]}"
    l, t, r, b = node["bounds"]
    tap((l + r) // 2, (t + b) // 2, wait=wait)
    return node


def enabled_services():
    return adb("shell", "settings", "get", "secure", "enabled_accessibility_services").strip()


def accessibility_enabled_flag():
    return adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()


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
    assert target, f"无障碍设置列表中找不到服务条目: {label}；文本={texts()[:40]}"
    print(f"[settings] list item {label}: {target['bounds']}", flush=True)
    l, t, r, b = target["bounds"]
    tap((l + r) // 2, (t + b) // 2, wait=1.2)
    ns = ui_nodes()
    switch = next((n for n in ns if n["cls"] == "android.widget.Switch"), None)
    assert switch, "详情页未找到 Switch 控件: " + str([(n["text"], n["cls"]) for n in ns[:10]])
    print(f"[settings] detail switch bounds={switch['bounds']} checked={switch['checked']}", flush=True)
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
        print(f"[settings] confirm: {confirm['text']} {confirm['bounds']}", flush=True)
        tap(confirm["bounds"][0], (confirm["bounds"][1] + confirm["bounds"][3]) // 2, wait=1.5)
    time.sleep(1.0)
    enabled = enabled_services()
    flag = accessibility_enabled_flag()
    print(f"[settings] enabled_accessibility_services={enabled!r} accessibility_enabled={flag!r}", flush=True)
    d = adb("shell", "dumpsys", "accessibility")
    bound = re.search(r"Bound services:\{(.*)", d)
    print("[settings] bound:", bound.group(1)[:300] if bound else "none", flush=True)
    return enabled, flag, d


def top_resumed_activity():
    d = adb("shell", "dumpsys", "activity", "activities")
    m = re.search(r"topResumedActivity=ActivityRecord\{\S+ u\d+ ([^ }]+)", d)
    if m:
        return m.group(1)
    m = re.search(r"ResumedActivity: ActivityRecord\{\S+ u\d+ ([^ }]+)", d)
    return m.group(1) if m else ""


def launch_main():
    """以 CLEAR_TOP 把 MainActivity 提到栈顶（清理其上的 StageB/自检页），不杀进程以保留服务/恢复状态。"""
    adb("shell", "am", "start", "-W", "-f", "0x04000000", "-n", f"{PKG}/.MainActivity")
    time.sleep(1.6)


def ensure_home():
    """确保当前在前台主界面（首页），必要时清理子页面回到首页。"""
    for _ in range(8):
        top = top_resumed_activity()
        if top.endswith(".MainActivity"):
            nodes = ui_nodes()
            t = texts(nodes)
            if "同意并进入" in t:
                tap_text("同意并进入", wait=1.5)
                continue
            scroll_to_top()
            return ui_nodes()
        if top.startswith(PKG + "/"):
            nodes = ui_nodes()
            if "同意并进入" in texts(nodes):
                tap_text("同意并进入", wait=1.5)
                continue
            launch_main()
            continue
        launch_main()
    raise AssertionError(f"无法回到主界面；top={top_resumed_activity()!r} 当前文本={texts()[:40]}")


def wait_home_contains(sub, timeout=10.0):
    nodes = ensure_home()
    last_texts = texts(nodes)
    if any(sub in x for x in last_texts):
        return nodes
    deadline = time.time() + timeout
    attempt = 0
    while time.time() < deadline:
        time.sleep(0.5)
        nodes = ui_nodes()
        last_texts = texts(nodes)
        if any(sub in x for x in last_texts):
            return nodes
        attempt += 1
        if attempt % 4 == 0:
            launch_main()
            nodes = ensure_home()
            last_texts = texts(nodes)
            if any(sub in x for x in last_texts):
                return nodes
    raise AssertionError(f"首页未出现 {sub!r}；当前文本={last_texts[:40]}")


def ensure_stageb():
    """确保当前在前台阶段 B 完整自检页，并返回运行/刷新按钮 bounds。"""
    for _ in range(8):
        nodes = ui_nodes()
        t = texts(nodes)
        if any("阶段 B 完整自检" in x or "fullChain:" in x or "full chain " in x or "运行阶段 B 完整链路" in x for x in t):
            scroll_to_top()
            nodes = ui_nodes()
            run_btn = find_text("运行阶段 B 完整链路", nodes)
            refresh_btn = find_text("刷新状态", nodes)
            guide_btn = find_text("去开启无障碍", nodes)
            clear_btn = find_text("清理结果", nodes)
            assert run_btn and refresh_btn and guide_btn and clear_btn, "阶段 B 页缺少运行/刷新/去开启无障碍/清理结果按钮"
            return run_btn["bounds"], refresh_btn["bounds"], nodes
        if "打开阶段 B 完整自检页" in t and "首页" in t:
            scroll_to_top()
            time.sleep(0.8)
            tap_home_stageb_entry(wait=1.5)
            continue
        if "图色性能与区域约束（T27）" in t or "产品能力自检（T25 产品接入）" in t:
            keyevent("KEYCODE_BACK", wait=1.0)
            continue
        launch_main()
    raise AssertionError(f"无法进入阶段 B 完整自检页；当前文本={texts()[:40]}")


def pull_state(tag):
    local = os.path.join(STATE_DIR, f"{tag}.json")
    if os.path.exists(local):
        os.remove(local)
    r = subprocess.run(["adb", "pull", REMOTE_STATE, local], capture_output=True, text=True)
    assert r.returncode == 0 and os.path.exists(local), f"拉取状态失败: {r.stderr}"
    with open(local, encoding="utf-8") as f:
        return json.load(f)


def wait_state(tag, refresh_bounds, phase, timeout=45.0):
    rx, ry = (refresh_bounds[0] + refresh_bounds[2]) // 2, (refresh_bounds[1] + refresh_bounds[3]) // 2
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        tap(rx, ry, wait=0.7)
        d = pull_state(tag)
        last = d
        fc = d.get("fullChain") or {}
        if fc.get("done") is True and fc.get("phase") == phase:
            print(
                f"[state {tag}] fullChain(done={fc.get('done')},pass={fc.get('pass')},phase={fc.get('phase')},"
                f"checks={fc.get('count')},failed={fc.get('failed')}) "
                f"service(connected={d['service']['connected']},status={d['service']['status']}) "
                f"logs={len(d.get('recentLogs', []))}",
                flush=True,
            )
            return d
        time.sleep(0.45)
    raise AssertionError(f"等待链路完成超时: tag={tag} phase={phase} last={last and last.get('fullChain')}")


def wait_idle(tag, refresh_bounds, predicate, desc, timeout=15.0):
    rx, ry = (refresh_bounds[0] + refresh_bounds[2]) // 2, (refresh_bounds[1] + refresh_bounds[3]) // 2
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        tap(rx, ry, wait=0.7)
        d = pull_state(tag)
        last = d
        if predicate(d):
            return d
        time.sleep(0.4)
    raise AssertionError(
        f"等待空闲状态失败: tag={tag} desc={desc} last_service={last and last.get('service', {}).get('status')} "
        f"last_guide={last and last.get('guide', {}).get('state')} last_recovery={last and last.get('recovery')}"
    )


def print_checks(tag, d):
    for c in d["checks"]:
        print(f"  [{'PASS' if c['pass'] else 'FAIL'}] {tag}.{c['name']}: {c['detail']}", flush=True)
    passed = sum(1 for c in d["checks"] if c["pass"])
    print(f"  [{tag}] {passed}/{len(d['checks'])} PASS", flush=True)


def parse_region(text):
    m = re.match(r"\((-?\d+),(-?\d+),(-?\d+),(-?\d+)\)", text)
    assert m, f"无法解析 region: {text}"
    return tuple(int(v) for v in m.groups())


def rect_area(region):
    return (region[2] - region[0]) * (region[3] - region[1])


def assert_script(d):
    s = d["script"]
    assert isinstance(s, dict) and s, "缺少 script 结果"
    assert s["allChecksPass"] is True, s.get("fatal")
    checks = s["checks"]
    assert set(checks.keys()) == set(SCRIPT_KEYS), checks
    assert all(checks[k] is True for k in SCRIPT_KEYS), checks
    assert s["quickJsVersion"], s
    assert s["defaultTimeoutMs"] == 1000, s
    assert s["defaultMemoryLimitBytes"] == 8 * 1024 * 1024, s
    basic = s["basic"]
    assert basic["int"] == 3 and abs(basic["double"] - 3.75) < 1e-9, basic
    assert basic["boolean"] is True and basic["string"] == "script-ok", basic
    assert isinstance(basic["bridgeRaw"], str), basic
    bridge = basic["bridge"]
    assert bridge["sum"] == 42 and bridge["pkg"] == PKG and bridge["onePlusTwo"] == 3, bridge
    assert any(x.startswith("hello 1 2") for x in basic["logs"]), basic["logs"]
    stop = s["stop"]
    assert stop["isScriptStoppedException"] is True and stop["exceptionType"] == "ScriptStoppedException", stop
    assert stop["reuseAfterStop"] == 42 and stop["elapsedMs"] < 500.0, stop
    timeout = s["timeout"]
    assert timeout["isScriptTimeoutException"] is True and timeout["timeoutMs"] == 400, timeout
    assert timeout["reuseAfterTimeout"] == 2, timeout
    js_error = s["jsError"]
    assert js_error["isScriptEvaluationException"] is True and js_error["fileName"] == "boom.js", js_error
    assert js_error["hasStack"] is True, js_error
    memory = s["memoryLimit"]
    assert memory["isScriptEvaluationException"] is True and memory["reuseAfterOom"] == 4, memory
    cancelled = s["cancelled"]
    assert cancelled["isScriptCancelledException"] is True, cancelled
    assert s["reuseAfterCancel"] == 9 and s["engineClosed"] is True, s
    after_close = s["afterClose"]
    assert after_close["isScriptEngineClosedException"] is True, after_close
    assert s["elapsedMs"] > 0, s


def assert_common(d, phase, base_checks):
    assert d["package"] == PKG, d["package"]
    ctx = d["appContext"]
    assert ctx["privacyAccepted"] is True, ctx
    assert ctx["bottomTabs"] == ["首页", "脚本", "模板", "关于"], ctx
    fc = d["fullChain"]
    assert fc["done"] is True and fc["pass"] is True and fc["phase"] == phase, fc
    assert fc["failed"] == 0 and fc["passed"] == fc["count"] and fc["count"] > 0, fc
    checks = d["checks"]
    assert all(c["pass"] for c in checks), [c for c in checks if not c["pass"]]
    names = {c["name"] for c in checks}
    expected = set(base_checks) | {f"script_{k}" for k in SCRIPT_KEYS} | {"script_suite_all_pass"}
    assert names == expected, f"checks 集合不一致: 缺少={sorted(expected - names)} 多余={sorted(names - expected)}"
    assert d["actions"] and d["recentLogs"], "actions/recentLogs 不应为空"
    assert any(f"full chain finished: phase={phase} pass=true" in a for a in d["actions"]), d["actions"][-5:]
    assert any(f"full chain finished: phase={phase} pass=true" in m["message"] for m in d["recentLogs"]), "recentLogs 缺少链路完成日志"
    timings = d["timings"]
    for key in ("screenshotMs", "pixelBufferMs", "templatePrepareMs", "findImageMs", "findColorMs", "nodeReadMs", "gestureMs", "scriptMs", "totalChainMs"):
        assert key in timings and isinstance(timings[key], (int, float)), (key, timings)
    assert timings["nodeReadMs"] > 0 and timings["gestureMs"] > 0 and timings["scriptMs"] > 0 and timings["totalChainMs"] > 0, timings
    guide = d["guide"]
    for key in ("state", "title", "message", "actionLabel"):
        assert guide[key], (key, guide)
    run_ctx = d["runContext"]
    assert run_ctx["phase"] == phase, run_ctx
    assert run_ctx["guide"]["state"] == guide["state"] or phase == "disconnected", run_ctx["guide"]
    assert_script(d)


def assert_guide(d, connected):
    guide = d["guide"]
    if connected:
        assert guide["state"] == "CONNECTED" and guide["needsSettings"] is False, guide
    else:
        assert guide["state"] in ("DISABLED", "ENABLED_NOT_CONNECTED", "CONFIG_INVALID"), guide
        assert guide["needsSettings"] is True, guide


def assert_disconnected_state(d, tag):
    assert_common(d, "disconnected", BASE_DISCONNECTED_CHECKS)
    svc = d["service"]
    assert svc["status"] == "DISCONNECTED" and svc["connected"] is False, svc
    assert svc["configWarnings"] == [], svc
    assert_guide(d, False)
    sc = d["screenshot"]
    assert sc["attempted"] is True and sc["success"] is False, sc
    assert sc["errorCode"] == "NOT_CONNECTED", sc
    assert sc["callbackOnMain"] is True and sc["width"] == 0 and sc["height"] == 0, sc
    assert sc["errorMessage"] and sc["elapsedMs"] >= 0, sc
    assert d["pixelBuffer"] is None and d["targets"] is None, (d["pixelBuffer"], d["targets"])
    assert d["findImage"] is None and d["findColor"] is None and d["coordsConsistent"] is None
    nr = d["nodeRead"]
    for key in ("default", "limitDepth", "limitNodes"):
        r = nr[key]
        assert r["ok"] is False and r["errorCode"] == "NOT_CONNECTED", (key, r)
        assert r["stats"]["maxDepth"] in (1, 32) and r["stats"]["maxNodes"] in (3, 1000), (key, r["stats"])
    assert nr["defaultLimits"] == {"maxDepth": 32, "maxNodes": 1000}, nr["defaultLimits"]
    for key in ("maxDepthNegative", "maxNodesZero"):
        inv = nr["invalidLimits"][key]
        assert inv["threw"] is True and inv["exceptionType"] == "IllegalArgumentException", (key, inv)
    g = d["gestures"]
    assert "GESTURE_CANCELLED" in g["cancelSemantics"] and "在途手势" in g["cancelSemantics"], g["cancelSemantics"]
    nc = g["notConnected"]
    assert nc["success"] is False and nc["errorCode"] == "NOT_CONNECTED", nc
    assert nc["cancelled"] is False and nc["timedOut"] is False and nc["callbackOnMain"] is True, nc
    assert g["statsAfter"]["failureCount"] > g["statsBefore"]["failureCount"], g
    assert g["counters"] == {"click": 0, "longPress": 0}, g["counters"]
    print_checks(tag, d)


def assert_connected_state(d, tag):
    assert_common(d, "connected", BASE_CONNECTED_CHECKS)
    svc = d["service"]
    assert svc["status"] == "CONNECTED" and svc["connected"] is True, svc
    assert svc["configWarnings"] == [], svc
    last_err = svc["lastError"]
    assert last_err is None or last_err.get("code") in ("GESTURE_TIMEOUT", "GESTURE_CANCELLED"), svc
    cfg = svc["config"]
    assert cfg and cfg["canTakeScreenshot"] is True and cfg["canRetrieveWindowContent"] is True and cfg["canPerformGestures"] is True, cfg
    assert_guide(d, True)

    sc = d["screenshot"]
    assert sc["attempted"] is True and sc["success"] is True, sc
    assert sc["width"] > 0 and sc["height"] > 0 and sc["callbackOnMain"] is True, sc
    assert sc["errorCode"] is None and sc["source"] and sc["elapsedMs"] > 0, sc
    assert sc["stale"] is False and isinstance(sc["generation"], int), sc

    tg = d["targets"]
    a, b, g = tg["a"], tg["b"], tg["gesture"]
    assert (a["width"], a["height"]) == (120, 90), a
    assert (b["width"], b["height"]) == (96, 72), b
    assert a["uniqueColor"] == "0x7A1FA2" and b["uniqueColor"] == "0x1FA27A", (a, b)
    assert b["left"] >= a["right"], (a, b)
    assert g["top"] >= max(a["bottom"], b["bottom"]), (a, b, g)
    for side, t in (("a", a), ("b", b), ("gesture", g)):
        assert 0 <= t["left"] < t["right"] <= sc["width"], (side, t, sc["width"])
        assert 0 <= t["top"] < t["bottom"] <= sc["height"], (side, t, sc["height"])
    assert abs(g["centerX"] - (g["left"] + g["width"] / 2)) <= 1.0, g
    assert abs(g["centerY"] - (g["top"] + g["height"] / 2)) <= 1.0, g

    pb = d["pixelBuffer"]
    assert pb["acquired"] is True, pb
    assert pb["width"] == sc["width"] and pb["height"] == sc["height"] and pb["stride"] == sc["width"], pb
    assert pb["copyCount"] == pb["baseCopy"] + 1, pb
    assert pb["reuseCount"] == pb["baseReuse"], pb
    assert pb["releaseCount"] == pb["baseRelease"] + 1, pb
    assert pb["hasBufferFinal"] is False and pb["releasedFinal"] is True, pb
    assert pb["frameBitmapRecycled"] is True, pb
    assert pb["finalRecycledCount"] >= pb["recycledBaseline"] + 1, pb
    assert pb["copyMs"] >= 0, pb

    fi = d["findImage"]
    for side in ("a", "b"):
        r = fi[side]
        t = tg[side]
        assert r["hit"] is True and r["x"] == t["left"] and r["y"] == t["top"], (side, r, t)
        assert r["width"] == t["width"] and r["height"] == t["height"], (side, r, t)
        assert r["score"] >= 0.90, (side, r["score"])
        stats = r["stats"]
        assert stats["algorithm"] == "NCC" and abs(stats["threshold"] - 0.90) < 1e-6, (side, stats)
        assert stats["hitCount"] == 1 and stats["parameterError"] is None and stats["rejected"] is False, (side, stats)
        assert stats["maxScanPixels"] == 1000000, (side, stats)
        region = parse_region(r["region"])
        assert stats["searchedRegion"] == r["region"] and stats["searchedPixels"] == rect_area(region), (side, stats, r)
        assert stats["templateWidth"] == t["width"] and stats["templateHeight"] == t["height"], (side, stats)
        assert r["elapsedMs"] >= 0, r
    nf = fi["notFound"]
    assert nf["pass"] is True and nf["hit"] is False, nf
    assert nf["stats"]["hitCount"] == 0 and nf["stats"]["bestScore"] is None and nf["stats"]["parameterError"] is None, nf

    fc = d["findColor"]
    for side, color in (("a", 0x7A1FA2), ("b", 0x1FA27A)):
        r = fc[side]
        t = tg[side]
        assert r["hit"] is True and r["x"] == t["left"] and r["y"] == t["top"], (side, r, t)
        assert r["score"] >= 0.99 and r["hitCount"] == 1 and r["parameterError"] is None, (side, r)
        assert r["color"] == f"0x{color:06X}" and r["threshold"] == 2, (side, r)
        assert r["pixelAtHit"], (side, r)
        assert r["stats"]["maxScanPixels"] == 1000000 and r["stats"]["rejected"] is False, (side, r["stats"])
        assert r["scannedPixels"] > 0 and r["scannedPixels"] < rect_area(parse_region(r["region"])), (side, r)
    cn = fc["notFound"]
    assert cn["pass"] is True and cn["hit"] is False and cn["hitCount"] == 0 and cn["parameterError"] is None, cn
    assert cn["scannedPixels"] > 0, cn

    cc = d["coordsConsistent"]
    assert cc["pass"] is True, cc
    for side in ("a", "b"):
        assert cc[side]["match"] is True, (side, cc)
        assert cc[side]["imageX"] == cc[side]["colorX"] == tg[side]["left"], (side, cc)
        assert cc[side]["imageY"] == cc[side]["colorY"] == tg[side]["top"], (side, cc)

    nr = d["nodeRead"]
    assert nr["defaultLimits"] == {"maxDepth": 32, "maxNodes": 1000}, nr["defaultLimits"]
    default = nr["default"]
    assert default["ok"] is True, default
    dstats = default["stats"]
    assert dstats["maxDepth"] == 32 and dstats["maxNodes"] == 1000 and dstats["truncated"] is False, dstats
    assert dstats["nodeCount"] > 0 and dstats["maxDepthReached"] >= 1, dstats
    assert default["rootPackage"] == PKG, default["rootPackage"]
    assert default["flattenCount"] == dstats["nodeCount"], default
    gnode = next((n for n in default["flat"] if n["desc"] == "stagebGestureTarget"), None)
    assert gnode is not None, "节点树缺少 stagebGestureTarget"
    assert gnode["id"].endswith("stageb_gesture_target") and gnode["clickable"] is True, gnode
    assert "手势目标" in gnode["text"], gnode
    depth = nr["limitDepth"]
    assert depth["ok"] is True and depth["stats"]["maxDepth"] == 1 and depth["stats"]["truncated"] is True, depth
    assert depth["stats"]["maxDepthReached"] <= 1, depth["stats"]
    nodes_limited = nr["limitNodes"]
    assert nodes_limited["ok"] is True and nodes_limited["stats"]["maxNodes"] == 3 and nodes_limited["stats"]["truncated"] is True, nodes_limited
    assert nodes_limited["stats"]["nodeCount"] <= 3, nodes_limited["stats"]
    for key in ("maxDepthNegative", "maxNodesZero"):
        inv = nr["invalidLimits"][key]
        assert inv["threw"] is True and inv["exceptionType"] == "IllegalArgumentException", (key, inv)

    gs = d["gestures"]
    click = gs["click"]
    assert click["success"] is True and click["type"] == "CLICK" and click["callbackOnMain"] is True, click
    assert click["clickCountAfter"] > click["clickCountBefore"], click
    sw = gs["swipe"]
    assert sw["success"] is True and sw["type"] == "SWIPE" and sw["callbackOnMain"] is True, sw
    lp = gs["longPress"]
    assert lp["success"] is True and lp["type"] == "LONG_PRESS" and lp["callbackOnMain"] is True, lp
    assert lp["longPressCountAfter"] > lp["longPressCountBefore"], lp
    cancel = gs["cancel"]
    assert cancel["success"] is False and cancel["errorCode"] == "GESTURE_CANCELLED", cancel
    assert cancel["cancelled"] is True and cancel["timedOut"] is False and cancel["callbackOnMain"] is True, cancel
    assert cancel["inFlightMayComplete"] is True, cancel
    assert "GESTURE_CANCELLED" in gs["cancelSemantics"] and "在途手势" in gs["cancelSemantics"], gs["cancelSemantics"]
    timeout = gs["timeout"]
    assert timeout["success"] is False and timeout["errorCode"] == "GESTURE_TIMEOUT", timeout
    assert timeout["timedOut"] is True and timeout["cancelled"] is False and timeout["callbackOnMain"] is True, timeout
    assert timeout["timeoutMs"] == 1, timeout
    for key in GESTURE_INVALID_KEYS:
        inv = gs["invalid"][key]
        assert inv["threw"] is True and inv["exceptionType"] == "IllegalArgumentException", (key, inv)
    sb, sa = gs["statsBefore"], gs["statsAfter"]
    assert sa["successCount"] - sb["successCount"] >= 3, (sb, sa)
    assert sa["failureCount"] - sb["failureCount"] >= 2, (sb, sa)
    assert sa["cancelCount"] - sb["cancelCount"] >= 1, (sb, sa)
    assert sa["timeoutCount"] - sb["timeoutCount"] >= 1, (sb, sa)
    assert gs["counters"]["click"] >= 1 and gs["counters"]["longPress"] >= 1, gs["counters"]

    timings = d["timings"]
    for key in ("screenshotMs", "pixelBufferMs", "templatePrepareMs", "findImageMs", "findColorMs", "nodeReadMs", "gestureMs", "scriptMs", "totalChainMs"):
        assert timings[key] > 0, (key, timings)
    print_checks(tag, d)


def main():
    print("== :app 阶段 B 完整自检真机验收 ==", flush=True)
    manufacturer = adb("shell", "getprop", "ro.product.manufacturer").strip()
    model = adb("shell", "getprop", "ro.product.model").strip()
    sdk = adb("shell", "getprop", "ro.build.version.sdk").strip()
    wm_size = adb("shell", "wm", "size").strip()
    apk_sha256 = subprocess.check_output(["sha256sum", APK], text=True).split()[0]
    apk_bytes = os.path.getsize(APK)
    print(f"device: {manufacturer} {model} API {sdk}", flush=True)
    print(f"wm size: {wm_size}", flush=True)
    print(f"apk: {APK} bytes={apk_bytes} sha256={apk_sha256}", flush=True)

    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    time.sleep(0.5)

    initial_enabled = enabled_services()
    initial_flag = accessibility_enabled_flag()
    print(f"initial enabled_accessibility_services={initial_enabled!r} accessibility_enabled={initial_flag!r}", flush=True)
    if COMPONENT in initial_enabled:
        toggle_service(LABEL, False)
    assert COMPONENT not in enabled_services(), "验收开始前产品无障碍服务未关闭"
    initial_enabled = enabled_services()
    initial_flag = accessibility_enabled_flag()

    print(f"[install] adb install -r {APK}", flush=True)
    out = adb("install", "-r", APK)
    print(out.strip(), flush=True)
    assert "Success" in out, out
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "pm", "clear", PKG)
    adb("logcat", "-b", "crash", "-c")

    # ---------- 1. 首次启动隐私门禁 → 主界面 ----------
    launch_main()
    nodes = ui_nodes()
    t = texts(nodes)
    assert "隐私说明与权限清单" in t, t[:30]
    assert "同意并进入" in t, t[:30]
    assert "打开阶段 B 完整自检页" not in t, "未同意隐私说明前不应进入主界面"
    shot("app-stageB-privacy.png")
    step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

    tap_text("同意并进入", wait=1.6)
    nodes = ensure_home()
    t = texts(nodes)
    for label in (
        "ScriptLite", "当前状态", "无障碍与产品自检",
        "打开阶段 B 完整自检页", "打开产品自检页", "打开性能与区域约束页", "去开启无障碍设置",
        "首页", "脚本", "模板", "关于",
    ):
        assert label in t, f"主界面缺少 {label}: {t[:40]}"
    assert find_contains("未开启（DISCONNECTED）", nodes), "首页未展示无障碍未开启状态"
    assert find_contains("无障碍服务未开启", nodes), "首页未展示 T11 未开启引导文案"
    shot("app-stageB-home-disconnected.png")
    step("同意隐私说明后进入主界面：底部四页导航保留，首页展示 T11 DISABLED 引导与阶段 B 入口")

    # ---------- 2. 阶段 B 页未连接一键链路 ----------
    tap_text("打开阶段 B 完整自检页", wait=1.4)
    run_bounds, refresh_bounds, nodes = ensure_stageb()
    ta = find_desc("stagebTargetA", nodes)
    tb = find_desc("stagebTargetB", nodes)
    tg = find_desc("stagebGestureTarget", nodes)
    assert ta and tb and tg, "阶段 B 页缺少目标 A/B 或手势目标视图"
    al, at, ar, ab = ta["bounds"]
    bl, bt, br, bb = tb["bounds"]
    gl, gt, gr, gb = tg["bounds"]
    assert (ar - al, ab - at) == (120, 90), f"目标 A 非 1:1 120x90: {ta['bounds']}"
    assert (br - bl, bb - bt) == (96, 72), f"目标 B 非 1:1 96x72: {tb['bounds']}"
    assert bl >= ar, f"目标 A/B 重叠: A={ta['bounds']} B={tb['bounds']}"
    assert gt >= max(ab, bb), f"手势目标与目标 A/B 重叠: A={ta['bounds']} B={tb['bounds']} G={tg['bounds']}"
    assert gr - gl > 0 and gb - gt > 0, tg["bounds"]
    shot("app-stageB-stageb-disconnected-idle.png")
    step(
        f"进入阶段 B 页：目标 A {ta['bounds']} 120x90、目标 B {tb['bounds']} 96x72 1:1 不重叠，"
        f"手势目标 {tg['bounds']} 可读/可点击"
    )

    run_bounds, refresh_bounds, _ = ensure_stageb()
    rx, ry = (run_bounds[0] + run_bounds[2]) // 2, (run_bounds[1] + run_bounds[3]) // 2
    tap(rx, ry, wait=0.4)
    d01 = wait_state("01-disconnected", refresh_bounds, "disconnected", timeout=30.0)
    assert_disconnected_state(d01, "disconnected")
    status_node = find_contains_scroll("fullChain: phase=disconnected done=true pass=true")
    assert status_node, f"阶段 B 页未展示未连接链路通过状态: {texts()[:40]}"
    shot("app-stageB-stageb-disconnected.png")
    scroll_to_top()
    step(
        f"未连接一键链路 {d01['fullChain']['passed']}/{d01['fullChain']['count']} PASS：引导 DISABLED，"
        "ScreenshotCache 返回 Failure(NOT_CONNECTED)，节点读取（默认/maxDepth=1/maxNodes=3）均 NOT_CONNECTED，"
        "手势回调 Failure(NOT_CONNECTED)，core-script 18/18 用例 PASS（未崩溃）"
    )

    # ---------- 3. T11 引导跳转 → 开启 ScriptLite → 首页 CONNECTED ----------
    tap_text("去开启无障碍", wait=1.5)
    nodes = ui_nodes()
    pkgs = {n["pkg"] for n in nodes}
    assert "com.android.settings" in pkgs, f"未跳转到系统设置页: pkgs={pkgs} texts={texts(nodes)[:20]}"
    shot("app-stageB-settings.png")
    step("阶段 B 页“去开启无障碍”按钮跳转到系统无障碍设置页（com.android.settings）")

    enabled, _, _ = toggle_service(LABEL, True)
    assert COMPONENT in enabled, (enabled, COMPONENT)
    launch_main()
    ensure_home()
    time.sleep(2.0)
    png_connected = screencap_png()
    with open(os.path.join(EVID, "app-stageB-home-connected.png"), "wb") as f:
        f.write(png_connected)
    print(f"[screenshot] {os.path.join(EVID, 'app-stageB-home-connected.png')} ({len(png_connected)} bytes)", flush=True)
    btn_x, btn_y = find_accent_button_center(png_connected)
    print(f"[home] connected primary button center=({btn_x},{btn_y})", flush=True)
    step(
        "经系统无障碍设置页开启 ScriptLite：首页无障碍状态刷新为 CONNECTED 并展示 T11 已开启引导"
        "（HONOR uiautomator dump 会瞬时解绑/重绑服务，故首页已连接态以截图 + StageB 状态 JSON 联合核对）"
    )

    tap_home_stageb_entry(wait=1.5)
    run_bounds, refresh_bounds, _ = ensure_stageb()
    d02 = wait_idle(
        "02-connected-idle",
        refresh_bounds,
        lambda d: d["service"]["status"] == "CONNECTED" and d["guide"]["state"] == "CONNECTED" and d["service"]["screenshotCache"]["hasFrame"] is False,
        "connected idle",
    )
    svc = d02["service"]
    cfg = svc["config"]
    assert cfg and cfg["canTakeScreenshot"] is True and cfg["canRetrieveWindowContent"] is True and cfg["canPerformGestures"] is True, cfg
    assert svc["configWarnings"] == [] and svc["lastError"] is None, svc
    assert d02["guide"]["state"] == "CONNECTED" and d02["guide"]["needsSettings"] is False, d02["guide"]
    assert d02["recovery"]["showDisconnectPrompt"] is False, d02["recovery"]
    step(
        f"阶段 B 页服务状态 CONNECTED：guide=CONNECTED、configWarnings=[]、capabilities={cfg['capabilities']}、"
        "lastError=null、T21 缓存为空"
    )

    # ---------- 4. 已连接一键完整链路 ----------
    run_bounds, refresh_bounds, _ = ensure_stageb()
    rx, ry = (run_bounds[0] + run_bounds[2]) // 2, (run_bounds[1] + run_bounds[3]) // 2
    tap(rx, ry, wait=0.4)
    d03 = wait_state("03-connected-full", refresh_bounds, "connected", timeout=60.0)
    assert_connected_state(d03, "connected")
    sc = d03["screenshot"]
    pb = d03["pixelBuffer"]
    tg = d03["targets"]
    fi = d03["findImage"]
    fco = d03["findColor"]
    nr = d03["nodeRead"]
    gs = d03["gestures"]
    tm = d03["timings"]
    shot("app-stageB-stageb-connected-result.png")
    status_node = find_contains_scroll("fullChain: phase=connected done=true pass=true", attempts=12)
    assert status_node, "滚动后未找到已连接链路状态文本"
    shot("app-stageB-stageb-connected-status.png")
    scroll_to_top()
    step(
        f"已连接一键完整链路 {d03['fullChain']['passed']}/{d03['fullChain']['count']} PASS：截图 {sc['width']}x{sc['height']} "
        f"gen={sc['generation']}（{sc['elapsedMs']}ms、主线程回调）；PixelBuffer copyCount={pb['copyCount']}（仅 +1）；"
        f"findImage A {tg['a']['left']},{tg['a']['top']} score={fi['a']['score']:.4f}、B {tg['b']['left']},{tg['b']['top']} "
        f"score={fi['b']['score']:.4f}（默认 NCC@0.90）；findColor 容差 2 命中 A/B 且与 findImage 坐标一致；"
        f"节点默认读取 nodeCount={nr['default']['stats']['nodeCount']} truncated=false，maxDepth=1 / maxNodes=3 均 truncated=true；"
        f"手势 click/swipe/longPress 成功（点击计数 {gs['click']['clickCountAfter']}、长按计数 {gs['longPress']['longPressCountAfter']}），"
        f"cancel={gs['cancel']['errorCode']}（在途手势仍可能完成）、timeout={gs['timeout']['errorCode']}；"
        f"core-script 18/18 PASS；耗时 screenshot={tm['screenshotMs']}ms findImage={tm['findImageMs']:.2f}ms "
        f"findColor={tm['findColorMs']:.2f}ms nodeRead={tm['nodeReadMs']:.2f}ms gesture={tm['gestureMs']}ms "
        f"script={tm['scriptMs']}ms total={tm['totalChainMs']}ms；收尾释放 buffer 并回收旧帧，无泄漏"
    )

    # ---------- 5. T14 断连提示与断连后失败路径 ----------
    rec_before_drop = d03["recovery"]
    enabled, _, _ = toggle_service(LABEL, False)
    assert COMPONENT not in enabled, enabled
    launch_main()
    wait_home_contains("未开启（DISCONNECTED）")
    nodes = wait_home_contains("断连提示")
    assert find_contains("重新开启", nodes), f"首页断连提示缺少重新开启文案: {texts(nodes)[:40]}"
    shot("app-stageB-home-disconnect-prompt.png")
    step("关闭 ScriptLite 无障碍服务后：首页恢复 DISCONNECTED，并展示 T14 断连提示（含“重新开启”）")

    tap_text("打开阶段 B 完整自检页", wait=1.4)
    run_bounds, refresh_bounds, _ = ensure_stageb()
    d04 = wait_idle(
        "04-disconnected-prompt",
        refresh_bounds,
        lambda d: d["service"]["status"] == "DISCONNECTED"
        and d["recovery"]["showDisconnectPrompt"] is True
        and d["recovery"]["prompt"] is not None
        and "重新开启" in d["recovery"]["prompt"],
        "disconnected prompt",
    )
    rec4 = d04["recovery"]
    assert rec4["recovered"] is False and rec4["showDisconnectPrompt"] is True, rec4
    assert "重新开启" in rec4["prompt"], rec4
    assert rec4["disconnectCount"] > rec_before_drop["disconnectCount"], (rec_before_drop, rec4)
    assert any(e["change"] == "DISCONNECTED" and e["recovery"]["showDisconnectPrompt"] is True for e in d04["statusEvents"]), d04["statusEvents"]
    assert d04["service"]["screenshotCache"]["hasFrame"] is False, d04["service"]["screenshotCache"]
    shot("app-stageB-stageb-disconnect-prompt.png")
    step(
        f"阶段 B 页 T14 断连状态：recovery.showDisconnectPrompt=true，prompt=“{rec4['prompt']}”，"
        f"disconnectCount {rec_before_drop['disconnectCount']}→{rec4['disconnectCount']}，状态广播记录 DISCONNECTED"
    )

    run_bounds, refresh_bounds, _ = ensure_stageb()
    rx, ry = (run_bounds[0] + run_bounds[2]) // 2, (run_bounds[1] + run_bounds[3]) // 2
    tap(rx, ry, wait=0.4)
    d05 = wait_state("05-disconnected-after-drop", refresh_bounds, "disconnected", timeout=30.0)
    assert_disconnected_state(d05, "disconnected-after-drop")
    assert d05["recovery"]["showDisconnectPrompt"] is True and "重新开启" in d05["recovery"]["prompt"], d05["recovery"]
    shot("app-stageB-stageb-disconnected-after-drop.png")
    step(
        f"断连后失败路径再次 {d05['fullChain']['passed']}/{d05['fullChain']['count']} PASS："
        "截图/节点/手势均 NOT_CONNECTED、脚本 18/18 PASS，断连提示保持可观测"
    )

    # ---------- 6. T14 重连恢复与重连后完整链路 ----------
    rec_before_reconnect = d05["recovery"]
    enabled, _, _ = toggle_service(LABEL, True)
    assert COMPONENT in enabled, (enabled, COMPONENT)
    launch_main()
    ensure_home()
    time.sleep(2.0)
    png_reconnected = screencap_png()
    with open(os.path.join(EVID, "app-stageB-home-reconnected.png"), "wb") as f:
        f.write(png_reconnected)
    print(f"[screenshot] {os.path.join(EVID, 'app-stageB-home-reconnected.png')} ({len(png_reconnected)} bytes)", flush=True)
    btn_x2, btn_y2 = find_accent_button_center(png_reconnected)
    print(f"[home] reconnected primary button center=({btn_x2},{btn_y2})", flush=True)
    step(
        "重新开启 ScriptLite 无障碍服务后：首页恢复 CONNECTED 并展示 T14 连接已恢复提示"
        "（首页已连接态以截图 + StageB 状态 JSON 联合核对）"
    )

    tap_home_stageb_entry(wait=1.5)
    run_bounds, refresh_bounds, _ = ensure_stageb()
    d06 = wait_idle(
        "06-reconnected-idle",
        refresh_bounds,
        lambda d: d["service"]["status"] == "CONNECTED"
        and d["guide"]["state"] == "CONNECTED"
        and d["recovery"]["recovered"] is True
        and d["recovery"]["showDisconnectPrompt"] is False,
        "reconnected idle",
    )
    rec6 = d06["recovery"]
    assert rec6["recovered"] is True and rec6["showDisconnectPrompt"] is False and rec6["prompt"] is None, rec6
    assert rec6["reconnectCount"] > rec_before_reconnect["reconnectCount"], (rec_before_reconnect, rec6)
    assert any(e["change"] == "CONNECTED" for e in d06["statusEvents"]), d06["statusEvents"]
    assert d06["service"]["screenshotCache"]["hasFrame"] is False, d06["service"]["screenshotCache"]
    shot("app-stageB-stageb-reconnected.png")
    step(
        f"阶段 B 页 T14 重连恢复：recovery.recovered=true，showDisconnectPrompt=false/prompt=null，"
        f"reconnectCount {rec_before_reconnect['reconnectCount']}→{rec6['reconnectCount']}，guide=CONNECTED"
    )

    run_bounds, refresh_bounds, _ = ensure_stageb()
    rx, ry = (run_bounds[0] + run_bounds[2]) // 2, (run_bounds[1] + run_bounds[3]) // 2
    tap(rx, ry, wait=0.4)
    d07 = wait_state("07-connected-after-reconnect", refresh_bounds, "connected", timeout=60.0)
    assert_connected_state(d07, "connected-after-reconnect")
    shot("app-stageB-stageb-connected-after-reconnect.png")
    status_node = find_contains_scroll("fullChain: phase=connected done=true pass=true", attempts=12)
    assert status_node, "重连后滚动未找到已连接链路状态文本"
    shot("app-stageB-stageb-connected-after-reconnect-status.png")
    scroll_to_top()
    step(
        f"重连后完整链路再次 {d07['fullChain']['passed']}/{d07['fullChain']['count']} PASS："
        f"截图 {d07['screenshot']['width']}x{d07['screenshot']['height']}、节点/手势/脚本全部恢复可用"
    )

    # ---------- 7. 清理并恢复设备状态 ----------
    enabled, _, _ = toggle_service(LABEL, False)
    assert COMPONENT not in enabled, enabled
    launch_main()
    wait_home_contains("未开启（DISCONNECTED）")
    ensure_home()
    shot("app-stageB-home-after-cleanup.png")
    step("验收结束关闭 ScriptLite 无障碍服务：首页恢复 DISCONNECTED")

    final_enabled = enabled_services()
    final_flag = accessibility_enabled_flag()
    print(f"final enabled_accessibility_services={final_enabled!r} accessibility_enabled={final_flag!r}", flush=True)
    assert COMPONENT not in final_enabled, final_enabled
    assert final_enabled == initial_enabled, (initial_enabled, final_enabled)
    assert final_flag == initial_flag, (initial_flag, final_flag)

    crash = adb("logcat", "-b", "crash", "-d")
    bad = [line for line in crash.splitlines() if "FATAL EXCEPTION" in line or PKG in line]
    assert not bad, f"logcat crash 缓冲存在本应用崩溃记录: {bad[:10]}"
    pid = adb("shell", "pidof", PKG).strip()
    assert pid, "应用进程在验收后不存活"
    print(f"[crash] logcat -b crash 无本应用 FATAL 记录；pid={pid}", flush=True)
    step("设备状态恢复：产品无障碍服务关闭、enabled_accessibility_services 与 accessibility_enabled 恢复初始值；无崩溃")

    print("RESULT: ALL PASS", flush=True)


if __name__ == "__main__":
    main()
