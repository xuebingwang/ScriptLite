#!/usr/bin/env python3
""":app T25 产品接入真机验收脚本（HONOR PPG-AN00 / Android 17 API 37 设计）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    python3 -u scripts/verify_app_t25.py 2>&1 | tee docs/evidence/app-T25-真机验收.txt

依赖：adb 可用、设备已安装 :app 的 debug APK（脚本会 adb install -r 并 pm clear）。
证据输出：docs/evidence/app-T25-states/*.json、docs/evidence/app-T25-*.png。

验收内容：
    1. 首次启动隐私门禁：隐私页 → 同意 → 主界面（未开启无障碍，状态展示/引导可见）；
    2. 产品自检页：目标 A/B 1:1 显示；未连接一键运行完整链路，ScreenshotCache 返回
       NOT_CONNECTED（不崩溃），全部失败路径 PASS；
    3. 从自检页“去开启无障碍”跳转系统设置 → 经系统无障碍设置页开启 ScriptLite →
       首页/关于页状态刷新为 CONNECTED；
    4. 已连接一键运行完整链路：真实 takeScreenshot 帧 → PixelBufferCache.acquire 同帧
       copyCount=1 → findImage(A/B/未命中) → findColor(A/B，容差 2) → findImage 与
       findColor 源图绝对坐标完全一致 → 同 generation 重复 acquire 5 次 copyCount 不变 →
       未命中/越界/空 region/非法 threshold/未 prepare/已释放 buffer 失败路径 →
       收尾 invalidate 释放 buffer 与 Bitmap；
    5. 关闭产品无障碍服务并恢复设备初始状态；再次运行未连接检查确认 NOT_CONNECTED；
       logcat crash 缓冲无本应用 FATAL。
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
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/app-check-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "app-T25-states")
os.makedirs(STATE_DIR, exist_ok=True)

EXPECTED_CHECKS_CONNECTED = [
    "frame_cache_success",
    "targets_visible",
    "pixelbuffer_acquire_single_copy",
    "find_image_a_default_ncc090",
    "find_image_b_default_ncc090",
    "find_image_not_found_returns_null",
    "find_color_a_tolerance",
    "find_color_b_tolerance",
    "coords_consistent_find_image_and_find_color",
    "repeated_acquire_same_generation_copy_count_unchanged",
    "find_color_not_found_returns_null",
    "failure_not_found_returns_null",
    "failure_region_out_of_bounds",
    "failure_empty_region",
    "failure_invalid_threshold",
    "failure_not_prepared",
    "failure_released_buffer",
    "failure_color_region_out_of_bounds",
    "failure_color_empty_region",
    "cleanup_releases_buffer_and_frame",
]

EXPECTED_CHECKS_DISCONNECTED = [
    "disconnected_screenshot_not_connected",
    "failure_not_found_returns_null",
    "failure_region_out_of_bounds",
    "failure_empty_region",
    "failure_invalid_threshold",
    "failure_not_prepared",
    "failure_released_buffer",
    "failure_color_region_out_of_bounds",
    "failure_color_empty_region",
]

FAILURE_PATH_KEYS = [
    "notFound",
    "regionOutOfBounds",
    "emptyRegion",
    "invalidThreshold",
    "notPrepared",
    "releasedBuffer",
    "colorRegionOutOfBounds",
    "colorEmptyRegion",
]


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


def ui_nodes():
    xml = ""
    for _ in range(5):
        adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml")
        xml = adb("shell", "cat", "/sdcard/window_dump.xml")
        if "<hierarchy" in xml:
            break
        time.sleep(0.4)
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


def scroll_to_top(swipes=4):
    for _ in range(swipes):
        swipe(632, 700, 632, 2200, ms=180, wait=0.25)


def find_contains_scroll(sub, attempts=6):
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


def launch_main():
    adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity")
    time.sleep(1.6)


def ensure_home():
    """确保当前在前台主界面（首页），必要时从自检页返回。"""
    for _ in range(4):
        nodes = ui_nodes()
        t = texts(nodes)
        if "打开产品自检页" in t and "首页" in t:
            scroll_to_top()
            return nodes
        if "产品能力自检（T25 产品接入）" in t:
            keyevent("KEYCODE_BACK", wait=1.0)
            continue
        if "同意并进入" in t:
            tap_text("同意并进入", wait=1.5)
            continue
        launch_main()
    raise AssertionError(f"无法回到主界面；当前文本={texts()[:40]}")


def ensure_product_check():
    """确保当前在前台产品自检页，并返回运行/刷新按钮坐标。"""
    for _ in range(5):
        nodes = ui_nodes()
        t = texts(nodes)
        if "产品能力自检（T25 产品接入）" in t:
            scroll_to_top()
            nodes = ui_nodes()
            run_btn = find_text("一键运行完整链路", nodes)
            refresh_btn = find_text("刷新状态", nodes)
            assert run_btn and refresh_btn, "自检页缺少运行/刷新按钮"
            return run_btn["bounds"], refresh_btn["bounds"], nodes
        if "打开产品自检页" in t:
            tap_text("打开产品自检页", wait=1.4)
            continue
        launch_main()
    raise AssertionError(f"无法进入产品自检页；当前文本={texts()[:40]}")


def pull_state(tag):
    local = os.path.join(STATE_DIR, f"{tag}.json")
    if os.path.exists(local):
        os.remove(local)
    r = subprocess.run(["adb", "pull", REMOTE_STATE, local], capture_output=True, text=True)
    assert r.returncode == 0 and os.path.exists(local), f"拉取状态失败: {r.stderr}"
    with open(local, encoding="utf-8") as f:
        return json.load(f)


def wait_state(tag, refresh_bounds, phase, timeout=20.0):
    rx, ry = (refresh_bounds[0] + refresh_bounds[2]) // 2, (refresh_bounds[1] + refresh_bounds[3]) // 2
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        tap(rx, ry, wait=0.65)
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
        time.sleep(0.4)
    raise AssertionError(f"等待链路完成超时: tag={tag} phase={phase} last={last and last.get('fullChain')}")


def checks_summary(d):
    checks = d["checks"]
    passed = sum(1 for c in checks if c["pass"])
    failed = [c for c in checks if not c["pass"]]
    assert not failed, f"存在失败检查项: {failed}"
    return passed, len(checks)


def print_checks(tag, d):
    for c in d["checks"]:
        print(f"  [{'PASS' if c['pass'] else 'FAIL'}] {tag}.{c['name']}: {c['detail']}", flush=True)
    passed, total = checks_summary(d)
    print(f"  [{tag}] {passed}/{total} PASS", flush=True)


def parse_region(text):
    m = re.match(r"\((-?\d+),(-?\d+),(-?\d+),(-?\d+)\)", text)
    assert m, f"无法解析 region: {text}"
    return tuple(int(v) for v in m.groups())


def rect_area(region):
    left, top, right, bottom = region
    return (right - left) * (bottom - top)


def assert_common_failure_paths(d, require_disconnected):
    fp = d["failurePaths"]
    if require_disconnected:
        ds = fp["disconnectedScreenshot"]
        assert ds["pass"] is True and ds["attempted"] is True, ds
        assert ds["errorCode"] == "NOT_CONNECTED", ds
        assert ds["callbackOnMain"] is True and ds["crashed"] is False, ds
    for key in FAILURE_PATH_KEYS:
        item = fp[key]
        assert item["pass"] is True, (key, item)
        if key in ("regionOutOfBounds", "emptyRegion", "invalidThreshold", "notPrepared", "colorRegionOutOfBounds", "colorEmptyRegion"):
            assert item["exception"] == "IllegalArgumentException", (key, item)
            assert item["parameterError"], (key, item)
            assert item["searchedRegion"] is None, (key, item)
        if key in ("regionOutOfBounds", "emptyRegion", "invalidThreshold", "notPrepared", "releasedBuffer"):
            assert item["searchedPixels"] == 0 and item["hitCount"] == 0, (key, item)
        if key == "releasedBuffer":
            assert item["exception"] == "IllegalStateException", item
            assert "已释放" in item["parameterError"], item
        if key == "notFound":
            assert item["hit"] is False and item["hitCount"] == 0 and item["bestScore"] is None, item
            assert item["parameterError"] is None, item
    return fp


def assert_disconnected_state(d, tag):
    assert d["service"]["status"] == "DISCONNECTED" and d["service"]["connected"] is False, d["service"]
    fc = d["fullChain"]
    assert fc["done"] is True and fc["pass"] is True and fc["phase"] == "disconnected", fc
    assert fc["failed"] == 0, fc
    names = [c["name"] for c in d["checks"]]
    for expected in EXPECTED_CHECKS_DISCONNECTED:
        assert expected in names, f"{tag} 缺少检查项 {expected}: {names}"
    sc = d["screenshot"]
    assert sc["attempted"] is True and sc["success"] is False, sc
    assert sc["errorCode"] == "NOT_CONNECTED", sc
    assert sc["callbackOnMain"] is True, sc
    assert sc["width"] == 0 and sc["height"] == 0, sc
    assert d["pixelBuffer"] is None or d["pixelBuffer"].get("acquired") is False, d["pixelBuffer"]
    assert d["findImage"] is None and d["findColor"] is None and d["coordsConsistent"] is None
    fp = assert_common_failure_paths(d, require_disconnected=True)
    assert fp["disconnectedScreenshot"]["errorCode"] == "NOT_CONNECTED"
    msgs = [x["message"] for x in d["recentLogs"]]
    assert any(m.startswith("screenshot cache refresh failed:") and "NOT_CONNECTED" in m for m in msgs), msgs
    assert any("full chain finished: phase=disconnected pass=true" in m for m in msgs), msgs
    print_checks(tag, d)


def main():
    print("== :app T25 产品接入真机验收 ==", flush=True)
    print(
        "device:",
        adb("shell", "getprop", "ro.product.manufacturer").strip(),
        adb("shell", "getprop", "ro.product.model").strip(),
        "API",
        adb("shell", "getprop", "ro.build.version.sdk").strip(),
        flush=True,
    )
    print("wm size:", adb("shell", "wm", "size").strip(), flush=True)
    print(
        f"apk: {APK} bytes={os.path.getsize(APK)} "
        f"sha256={subprocess.check_output(['sha256sum', APK], text=True).split()[0]}",
        flush=True,
    )

    # 设备解锁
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

    # ---------- 1. 首次启动隐私门禁 ----------
    launch_main()
    nodes = ui_nodes()
    t = texts(nodes)
    assert "隐私说明与权限清单" in t, t[:30]
    assert "同意并进入" in t, t[:30]
    assert "打开产品自检页" not in t, "未同意隐私说明前不应进入主界面"
    shot("app-T25-privacy.png")
    step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

    tap_text("同意并进入", wait=1.6)
    nodes = ensure_home()
    t = texts(nodes)
    for label in ("ScriptLite", "当前状态", "无障碍与产品自检", "打开产品自检页", "去开启无障碍设置", "首页", "脚本", "模板", "关于"):
        assert label in t, f"主界面缺少 {label}: {t[:40]}"
    assert find_contains("未开启（DISCONNECTED）", nodes), "首页未展示无障碍未开启状态"
    shot("app-T25-home-disconnected.png")
    step("同意隐私说明后进入主界面：底部四页导航保留，首页展示无障碍 DISCONNECTED 状态与开启引导/自检入口")

    # 关于页（未连接）状态展示
    tap_text("关于", wait=0.9)
    nodes = ui_nodes()
    assert find_contains("当前未开启", nodes), f"关于页未展示无障碍未开启状态: {texts(nodes)[:40]}"
    shot("app-T25-about-disconnected.png")
    tap_text("首页", wait=0.9)
    step("关于页无障碍状态动态展示为未开启（DISCONNECTED）")

    # ---------- 2. 产品自检页未连接链路 ----------
    tap_text("打开产品自检页", wait=1.4)
    run_bounds, refresh_bounds, nodes = ensure_product_check()
    assert find_text("清理结果", nodes), "自检页缺少清理结果按钮"
    ta = find_desc("targetA", nodes)
    tb = find_desc("targetB", nodes)
    assert ta and tb, "自检页缺少目标 A/B 视图"
    al, at, ar, ab = ta["bounds"]
    bl, bt, br, bb = tb["bounds"]
    assert (ar - al, ab - at) == (120, 90), f"目标 A 非 1:1 120x90: {ta['bounds']}"
    assert (br - bl, bb - bt) == (96, 72), f"目标 B 非 1:1 96x72: {tb['bounds']}"
    assert bl >= ar, f"目标 A/B 重叠: A={ta['bounds']} B={tb['bounds']}"
    step(f"进入产品自检页：目标 A {ta['bounds']} 120x90、目标 B {tb['bounds']} 96x72 1:1 显示且不重叠")

    run_bounds, refresh_bounds, _ = ensure_product_check()
    rx, ry = (run_bounds[0] + run_bounds[2]) // 2, (run_bounds[1] + run_bounds[3]) // 2
    tap(rx, ry, wait=0.4)
    d01 = wait_state("01-disconnected", refresh_bounds, "disconnected", timeout=15.0)
    assert_disconnected_state(d01, "disconnected")
    status_node = find_contains_scroll("fullChain: phase=disconnected done=true pass=true")
    assert status_node, f"自检页未展示未连接链路通过状态: {texts()[:40]}"
    shot("app-T25-check-disconnected.png")
    scroll_to_top()
    step(
        "未连接一键运行完整链路：ScreenshotCache.get 返回 Failure(NOT_CONNECTED)（主线程回调、未崩溃、无帧），"
        "未命中/region 越界/空 region/非法 threshold/未 prepare/已释放 buffer/找色越界与空 region 失败路径全部 PASS"
    )

    # ---------- 3. 从自检页跳转系统无障碍设置并开启 ScriptLite ----------
    tap_text("去开启无障碍", wait=1.5)
    nodes = ui_nodes()
    pkgs = {n["pkg"] for n in nodes}
    assert "com.android.settings" in pkgs, f"未跳转到系统设置页: pkgs={pkgs} texts={texts(nodes)[:20]}"
    shot("app-T25-settings.png")
    step("自检页“去开启无障碍”按钮跳转到系统无障碍设置页（com.android.settings）")

    enabled, _, _ = toggle_service(LABEL, True)
    assert COMPONENT in enabled, (enabled, COMPONENT)
    launch_main()
    ensure_home()
    nodes = ui_nodes()
    assert find_contains("已开启（CONNECTED）", nodes), f"首页未刷新为 CONNECTED: {texts(nodes)[:40]}"
    shot("app-T25-home-connected.png")
    tap_text("关于", wait=0.9)
    nodes = ui_nodes()
    assert find_contains("当前已开启（CONNECTED）", nodes), f"关于页未刷新为 CONNECTED: {texts(nodes)[:40]}"
    shot("app-T25-about-connected.png")
    tap_text("首页", wait=0.9)
    step("经系统无障碍设置页开启 ScriptLite：服务 CONNECTED，首页与关于页无障碍状态刷新为已开启")

    tap_text("打开产品自检页", wait=1.4)
    run_bounds, refresh_bounds, _ = ensure_product_check()
    tap((refresh_bounds[0] + refresh_bounds[2]) // 2, (refresh_bounds[1] + refresh_bounds[3]) // 2, wait=0.7)
    d02 = pull_state("02-connected-idle")
    svc = d02["service"]
    assert svc["status"] == "CONNECTED" and svc["connected"] is True, svc
    assert svc["configWarnings"] == [], svc
    cfg = svc["config"]
    assert cfg and cfg["canTakeScreenshot"] is True and cfg["canRetrieveWindowContent"] is True and cfg["canPerformGestures"] is True, cfg
    assert svc["lastError"] is None, svc
    assert d02["service"]["screenshotCache"]["hasFrame"] is False, d02["service"]["screenshotCache"]
    step(
        f"产品自检页服务状态 CONNECTED：configWarnings=[]、capabilities={cfg['capabilities']}、"
        f"canTakeScreenshot=true、lastError=null、T21 缓存为空"
    )

    # ---------- 4. 已连接真实帧完整链路 ----------
    run_bounds, refresh_bounds, _ = ensure_product_check()
    rx, ry = (run_bounds[0] + run_bounds[2]) // 2, (run_bounds[1] + run_bounds[3]) // 2
    tap(rx, ry, wait=0.4)
    d03 = wait_state("03-connected-full", refresh_bounds, "connected", timeout=25.0)
    fc = d03["fullChain"]
    assert fc["pass"] is True and fc["failed"] == 0, fc
    names = [c["name"] for c in d03["checks"]]
    for expected in EXPECTED_CHECKS_CONNECTED:
        assert expected in names, f"已连接链路缺少检查项 {expected}: {names}"
    print_checks("connected", d03)

    svc = d03["service"]
    assert svc["status"] == "CONNECTED" and svc["connected"] is True, svc
    assert svc["configWarnings"] == [] and svc["config"]["canTakeScreenshot"] is True, svc
    assert svc["lastError"] is None, svc
    assert svc["screenshotCache"]["hasFrame"] is False and svc["screenshotCache"]["frameCount"] == 0, svc["screenshotCache"]

    sc = d03["screenshot"]
    assert sc["attempted"] is True and sc["success"] is True, sc
    assert sc["source"] == "REFRESH" and sc["stale"] is False, sc
    assert sc["width"] == 1264 and sc["height"] == 2800, sc
    assert sc["callbackOnMain"] is True and sc["elapsedMs"] > 0, sc
    assert sc["generation"] > 0 and sc["errorCode"] is None, sc

    tg = d03["targets"]
    a, b = tg["a"], tg["b"]
    assert (a["width"], a["height"]) == (120, 90), a
    assert (b["width"], b["height"]) == (96, 72), b
    assert a["left"] >= 0 and a["top"] >= 0 and a["right"] <= sc["width"] and a["bottom"] <= sc["height"], a
    assert b["left"] >= 0 and b["top"] >= 0 and b["right"] <= sc["width"] and b["bottom"] <= sc["height"], b
    assert b["left"] >= a["right"], (a, b)
    assert a["uniqueColor"] == "0x7A1FA2" and b["uniqueColor"] == "0x1FA27A", tg
    assert tg["prepareMs"] > 0, tg

    pb = d03["pixelBuffer"]
    assert pb["acquired"] is True, pb
    assert pb["generation"] == sc["generation"], pb
    assert (pb["width"], pb["height"], pb["stride"]) == (sc["width"], sc["height"], sc["width"]), pb
    assert pb["baseCopy"] == 0 and pb["baseReuse"] == 0 and pb["baseRelease"] == 0, pb
    assert pb["firstAcquireCopyCount"] == 1, pb
    assert pb["copyCount"] == 1, pb
    assert pb["repeatAcquireCount"] == 5, pb
    assert pb["repeatCopyDelta"] == 0, pb
    assert pb["repeatReuseDelta"] == 5, pb
    assert pb["reuseCount"] == 5, pb
    assert pb["hasBufferDuring"] is True and pb["hasBufferFinal"] is False, pb
    assert pb["releasedFinal"] is True, pb
    assert pb["releaseCount"] == 1, pb
    assert pb["frameBitmapRecycled"] is True, pb
    assert pb["finalRecycledCount"] >= pb["recycledBaseline"] + 1, pb
    assert "已释放" in pb["releasedBufferFindImageError"], pb
    assert pb["repeatAcquireAvgNs"] > 0 and pb["repeatFindAvgMs"] > 0, pb

    fi = d03["findImage"]
    for key, target, w, h in (("a", a, 120, 90), ("b", b, 96, 72)):
        r = fi[key]
        assert r["hit"] is True and r["target"] == f"target{key.upper()}", r
        assert (r["x"], r["y"]) == (target["left"], target["top"]), (r, target)
        assert (r["width"], r["height"]) == (w, h), r
        assert r["score"] >= 0.90, r
        assert r["elapsedMs"] > 0, r
        st = r["stats"]
        assert st["algorithm"] == "NCC" and abs(st["threshold"] - 0.90) < 1e-6, st
        assert st["templateWidth"] == w and st["templateHeight"] == h, st
        assert st["hitCount"] == 1 and st["bestScore"] == r["score"], st
        assert st["parameterError"] is None, st
        assert st["searchedPixels"] == rect_area(parse_region(r["region"])), (st, r)
        assert st["searchedRegion"] == r["region"], st
        assert st["elapsedNanos"] > 0, st
    nf = fi["notFound"]
    assert nf["hit"] is False and nf["pass"] is True and nf["score"] is None, nf
    assert nf["stats"]["hitCount"] == 0 and nf["stats"]["bestScore"] is None and nf["stats"]["parameterError"] is None, nf
    assert nf["stats"]["templateWidth"] == 40 and nf["stats"]["templateHeight"] == 30, nf

    fco = d03["findColor"]
    for key, target, color_hex in (("a", a, "0x7A1FA2"), ("b", b, "0x1FA27A")):
        r = fco[key]
        assert r["hit"] is True, r
        assert (r["x"], r["y"]) == (target["left"], target["top"]), (r, target)
        assert r["color"] == color_hex, r
        assert r["algorithm"] == "CHANNEL_TOLERANCE" and r["threshold"] == 2, r
        assert r["score"] >= 0.99, r
        assert r["elapsedMs"] > 0, r
        assert r["hitCount"] == 1 and r["parameterError"] is None, r
        assert r["searchedRegion"] == r["region"], r
        assert r["stats"]["hitCount"] == 1 and r["stats"]["parameterError"] is None, r
        assert r["stats"]["searchedRegion"] == r["region"], r
        assert r["pixelAtHit"] is not None, r
    cnf = fco["notFound"]
    assert cnf["pass"] is True and cnf["hit"] is False and cnf["hitCount"] == 0, cnf
    assert cnf["parameterError"] is None, cnf

    cc = d03["coordsConsistent"]
    assert cc["pass"] is True, cc
    for key, target in (("a", a), ("b", b)):
        c = cc[key]
        assert c["match"] is True, c
        assert (c["imageX"], c["imageY"]) == (target["left"], target["top"]), (c, target)
        assert (c["colorX"], c["colorY"]) == (target["left"], target["top"]), (c, target)
        assert (c["imageX"], c["imageY"]) == (c["colorX"], c["colorY"]), c

    fp = assert_common_failure_paths(d03, require_disconnected=True)
    for key in ("colorNotFound", "releasedBufferAfterCleanup"):
        assert fp[key]["pass"] is True, (key, fp[key])
    assert fp["disconnectedScreenshot"]["errorCode"] == "NOT_CONNECTED", fp["disconnectedScreenshot"]
    assert fp["releasedBufferAfterCleanup"]["exception"] == "IllegalStateException", fp["releasedBufferAfterCleanup"]
    assert "已释放" in fp["releasedBufferAfterCleanup"]["parameterError"], fp["releasedBufferAfterCleanup"]
    assert fp["colorNotFound"]["hit"] is False and fp["colorNotFound"]["hitCount"] == 0, fp["colorNotFound"]

    msgs = [x["message"] for x in d03["recentLogs"]]
    assert any(m.startswith("screenshot cache refresh success: generation=") for m in msgs), msgs
    assert any("app check: full chain finished: phase=connected pass=true" in m for m in msgs), msgs
    assert d03["recentLogsTotal"] > 0 and len(d03["recentLogs"]) > 0, d03

    shot("app-T25-check-connected-result.png")
    # 滚动到状态区域截取状态文本
    status_node = find_contains_scroll("fullChain: phase=connected done=true pass=true", attempts=8)
    assert status_node, "滚动后未找到已连接链路状态文本"
    shot("app-T25-check-connected-status.png")
    scroll_to_top()
    step(
        f"已连接真实帧完整链路：20/20 PASS —— 截图 {sc['width']}x{sc['height']} gen={sc['generation']} "
        f"（{sc['elapsedMs']}ms、主线程回调）；PixelBufferCache 首次 acquire 全量拷贝 1 次（{pb['copyMs']}ms，"
        f"copyCount=1），同 generation 重复 acquire 5 次 copyCount 不变（delta=0、reuse +5，平均 acquire "
        f"{pb['repeatAcquireAvgNs']:.1f}ns）；目标 A {a['left']},{a['top']} 默认 NCC@0.90 命中 score={fi['a']['score']:.4f} "
        f"({fi['a']['elapsedMs']:.3f}ms)、目标 B {b['left']},{b['top']} 命中 score={fi['b']['score']:.4f} "
        f"({fi['b']['elapsedMs']:.3f}ms)，真实帧不存在模板 C 返回 null；findColor 容差 2 命中 A={fco['a']['color']} "
        f"score={fco['a']['score']:.4f} ({fco['a']['elapsedMs']:.3f}ms)、B={fco['b']['color']} "
        f"score={fco['b']['score']:.4f} ({fco['b']['elapsedMs']:.3f}ms)，findImage 与 findColor 源图绝对坐标完全一致；"
        f"失败路径（未连接/未命中/region 越界/空 region/非法 threshold/未 prepare/已释放 buffer/找色越界与空 region）"
        f"异常与 stats.parameterError 均可观测；收尾 invalidate 释放 buffer（releaseCount=1）并回收旧帧 Bitmap "
        f"（recycledCount {pb['recycledBaseline']}→{pb['finalRecycledCount']}），无泄漏"
    )

    # ---------- 5. 清理：关闭产品无障碍服务并恢复设备状态 ----------
    enabled, _, _ = toggle_service(LABEL, False)
    assert COMPONENT not in enabled, enabled
    launch_main()
    ensure_product_check()
    run_bounds, refresh_bounds, _ = ensure_product_check()
    tap((refresh_bounds[0] + refresh_bounds[2]) // 2, (refresh_bounds[1] + refresh_bounds[3]) // 2, wait=0.8)
    d04 = pull_state("04-after-cleanup-idle")
    assert d04["service"]["status"] == "DISCONNECTED" and d04["service"]["connected"] is False, d04["service"]
    assert d04["service"]["screenshotCache"]["hasFrame"] is False, d04["service"]["screenshotCache"]
    step("关闭 ScriptLite 无障碍服务后：服务状态 DISCONNECTED、T21 缓存为空")

    run_bounds, refresh_bounds, _ = ensure_product_check()
    rx, ry = (run_bounds[0] + run_bounds[2]) // 2, (run_bounds[1] + run_bounds[3]) // 2
    tap(rx, ry, wait=0.4)
    d05 = wait_state("05-disconnected-after-cleanup", refresh_bounds, "disconnected", timeout=15.0)
    assert_disconnected_state(d05, "disconnected-after-cleanup")
    status_node = find_contains_scroll("fullChain: phase=disconnected done=true pass=true")
    assert status_node, f"自检页未展示清理后未连接链路通过状态: {texts()[:40]}"
    shot("app-T25-check-disconnected-after-cleanup.png")
    scroll_to_top()
    step("清理后再次运行未连接链路：仍返回 NOT_CONNECTED（不崩溃），全部失败路径 PASS")

    keyevent("KEYCODE_BACK", wait=1.0)
    nodes = ensure_home()
    assert find_contains("未开启（DISCONNECTED）", nodes), f"清理后首页未恢复未开启状态: {texts(nodes)[:40]}"
    shot("app-T25-home-after-cleanup.png")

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
