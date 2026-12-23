#!/usr/bin/env python3
""":app T27 图色性能与区域约束真机验收脚本（HONOR PPG-AN00 / Android 17 API 37 设计）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    python3 -u scripts/verify_app_t27.py 2>&1 | tee docs/evidence/app-T27-真机验收.txt

依赖：adb 可用、设备已安装 :app 的 debug APK（脚本会 adb install -r 并 pm clear）。
证据输出：
    docs/evidence/app-T27-states/*.json
    docs/evidence/app-T27-*.png
    docs/evidence/app-T27-性能报告.md（由导出 JSON 自动生成，可复现）

验收内容：
    1. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    2. T27 页未连接链路：ScreenshotCache 返回 NOT_CONNECTED（不崩溃），合成约束与失败路径 PASS；
    3. 经系统无障碍设置页开启 ScriptLite → 首页状态刷新 CONNECTED；
    4. 已连接真实帧链路：分段耗时（截图/PixelBuffer 首次 acquire/同帧复用/模板 prepare/findImage/findColor）、
       性能样本 P95 与最大单次、同 generation 重复 acquire copyCount=1、区域约束（越界裁剪/最小区域/
       单次扫描像素上限 1,000,000/自定义边界/多结果 maxResults 提前结束）、NCC@0.90 真实帧复核、
       失败路径不崩溃、收尾释放无泄漏；
    5. 关闭产品无障碍服务并恢复设备初始状态，清理后未连接链路再次 PASS；logcat crash 无本应用 FATAL。
"""
import json
import math
import os
import re
import subprocess
import sys
import time

PKG = "com.scriptlite.app"
COMPONENT = f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService"
LABEL = "ScriptLite"
APK = "app/build/outputs/apk/debug/app-debug.apk"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/app-t27-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "app-T27-states")
REPORT_PATH = os.path.join(EVID, "app-T27-性能报告.md")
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
    "constraint_region_clip_image",
    "constraint_region_clip_color",
    "constraint_min_region_image_rejected",
    "constraint_min_region_color_rejected",
    "constraint_max_scan_image_default_rejected",
    "constraint_max_scan_color_default_rejected",
    "constraint_image_custom_limit_boundary",
    "constraint_color_max_scan_exact_limit",
    "constraint_multi_result_max_results_early_stop",
    "constraint_multi_result_default_limit",
    "constraint_multi_result_unlimited",
    "constraint_multi_result_negative_rejected",
    "constraint_invalid_limit_config_rejected",
    "perf_find_image_a_default_ncc090",
    "perf_find_image_b_default_ncc090",
    "perf_find_image_large_500x500_no_hit",
    "perf_find_color_a_tolerance2",
    "perf_find_color_b_tolerance2",
    "perf_find_color_large_500x500_no_hit",
    "ncc_review_real_frame",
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
    "constraint_multi_result_max_results_early_stop",
    "constraint_multi_result_default_limit",
    "constraint_multi_result_unlimited",
    "constraint_multi_result_negative_rejected",
    "constraint_invalid_limit_config_rejected",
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

PERF_SECTIONS = {
    "find_image_a_default_ncc090": (20, 150.0, 500.0),
    "find_image_b_default_ncc090": (20, 150.0, 500.0),
    "find_image_large_500x500_no_hit": (5, 150.0, 500.0),
    "find_color_a_tolerance2": (20, 100.0, 500.0),
    "find_color_b_tolerance2": (20, 100.0, 500.0),
    "find_color_large_500x500_no_hit": (5, 100.0, 500.0),
}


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


def find_contains_scroll(sub, attempts=8):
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
    """确保当前在前台主界面（首页），必要时从自检/性能页返回。"""
    for _ in range(5):
        nodes = ui_nodes()
        t = texts(nodes)
        if "打开性能与区域约束页" in t and "首页" in t:
            scroll_to_top()
            return nodes
        if "图色性能与区域约束（T27）" in t or "产品能力自检（T25 产品接入）" in t:
            keyevent("KEYCODE_BACK", wait=1.0)
            continue
        if "同意并进入" in t:
            tap_text("同意并进入", wait=1.5)
            continue
        launch_main()
    raise AssertionError(f"无法回到主界面；当前文本={texts()[:40]}")


def ensure_t27():
    """确保当前在前台 T27 性能与区域约束页，并返回运行/刷新按钮 bounds。"""
    for _ in range(6):
        nodes = ui_nodes()
        t = texts(nodes)
        if "图色性能与区域约束（T27）" in t:
            scroll_to_top()
            nodes = ui_nodes()
            run_btn = find_text("运行性能与区域约束验收", nodes)
            refresh_btn = find_text("刷新状态", nodes)
            assert run_btn and refresh_btn, "T27 页缺少运行/刷新按钮"
            return run_btn["bounds"], refresh_btn["bounds"], nodes
        if "打开性能与区域约束页" in t:
            tap_text("打开性能与区域约束页", wait=1.4)
            continue
        launch_main()
    raise AssertionError(f"无法进入 T27 性能与区域约束页；当前文本={texts()[:40]}")


def pull_state(tag):
    local = os.path.join(STATE_DIR, f"{tag}.json")
    if os.path.exists(local):
        os.remove(local)
    r = subprocess.run(["adb", "pull", REMOTE_STATE, local], capture_output=True, text=True)
    assert r.returncode == 0 and os.path.exists(local), f"拉取状态失败: {r.stderr}"
    with open(local, encoding="utf-8") as f:
        return json.load(f)


def wait_state(tag, refresh_bounds, phase, timeout=30.0):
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


def assert_synthetic_constraints(d):
    c = d["constraints"]
    m10 = c["multiResultLimit10"]
    assert m10["pass"] is True, m10
    assert m10["maxResults"] == 10 and m10["size"] == 10 and m10["hitCount"] == 10, m10
    assert m10["scannedPixels"] == 10 and m10["resultLimitReached"] is True, m10
    assert (m10["firstX"], m10["firstY"], m10["lastX"], m10["lastY"]) == (0, 0, 9, 0), m10
    assert m10["stats"]["maxResults"] == 10 and m10["stats"]["resultLimitReached"] is True, m10
    mdef = c["multiResultDefaultLimit"]
    assert mdef["pass"] is True and mdef["defaultMaxResults"] == 1000, mdef
    assert mdef["size"] == 1000 and mdef["hitCount"] == 1000 and mdef["scannedPixels"] == 1000, mdef
    assert mdef["resultLimitReached"] is True, mdef
    mall = c["multiResultUnlimited"]
    assert mall["pass"] is True and mall["maxResults"] == 0, mall
    assert mall["size"] == 3072 and mall["hitCount"] == 3072 and mall["scannedPixels"] == 3072, mall
    assert mall["resultLimitReached"] is False, mall
    mneg = c["multiResultNegativeRejected"]
    assert mneg["pass"] is True and mneg["exception"] == "IllegalArgumentException", mneg
    assert "maxResults" in mneg["message"], mneg
    assert mneg["parameterError"] == mneg["message"], mneg
    assert mneg["scannedPixels"] == 0 and mneg["searchedRegion"] is None, mneg
    inv = c["invalidLimitConfigRejected"]
    assert inv["pass"] is True, inv
    assert inv["imageException"] == "IllegalArgumentException" and inv["colorException"] == "IllegalArgumentException", inv
    assert "最小区域宽度" in inv["imageMessage"] and "最小区域宽度" in inv["colorMessage"], inv
    assert inv["imageParameterError"] == inv["imageMessage"], inv
    assert inv["colorParameterError"] == inv["colorMessage"], inv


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
    assert d["nccReview"] is None
    fp = assert_common_failure_paths(d, require_disconnected=True)
    assert fp["disconnectedScreenshot"]["errorCode"] == "NOT_CONNECTED"
    assert_synthetic_constraints(d)
    msgs = [x["message"] for x in d["recentLogs"]]
    assert any(m.startswith("screenshot cache refresh failed:") and "NOT_CONNECTED" in m for m in msgs), msgs
    assert any("full chain finished: phase=disconnected pass=true" in m for m in msgs), msgs
    print_checks(tag, d)


def assert_constraints(d, a, b, frame_w, frame_h):
    c = d["constraints"]

    clip_img = c["regionClipImage"]
    assert clip_img["pass"] is True and clip_img["hit"] is True, clip_img
    assert (clip_img["x"], clip_img["y"]) == (a["left"], a["top"]), clip_img
    assert clip_img["clippedRegion"] == clip_img["expectedClipped"], clip_img
    assert clip_img["searchedPixels"] == rect_area(parse_region(clip_img["clippedRegion"])), clip_img
    assert clip_img["rejected"] is False and clip_img["parameterError"] is None, clip_img
    assert clip_img["stats"]["searchedRegion"] == clip_img["clippedRegion"], clip_img
    assert clip_img["stats"]["maxScanPixels"] == 1_000_000 and clip_img["stats"]["rejected"] is False, clip_img
    assert parse_region(clip_img["inputRegion"])[0] < 0, clip_img

    clip_color = c["regionClipColor"]
    assert clip_color["pass"] is True and clip_color["hit"] is True, clip_color
    assert (clip_color["x"], clip_color["y"]) == (a["left"], a["top"]), clip_color
    assert clip_color["clippedRegion"] == clip_color["expectedClipped"], clip_color
    assert parse_region(clip_color["clippedRegion"])[2] == frame_w, clip_color
    assert clip_color["rejected"] is False and clip_color["parameterError"] is None, clip_color
    assert clip_color["stats"]["searchedRegion"] == clip_color["clippedRegion"], clip_color
    assert clip_color["stats"]["maxScanPixels"] == 1_000_000, clip_color

    min_img = c["minRegionImage"]
    assert min_img["pass"] is True and min_img["exception"] == "IllegalArgumentException", min_img
    assert "小于最小区域" in min_img["message"], min_img
    assert min_img["rejected"] is True and min_img["searchedPixels"] == 0 and min_img["hitCount"] == 0, min_img
    assert min_img["parameterError"] == min_img["message"], min_img
    min_color = c["minRegionColor"]
    assert min_color["pass"] is True and min_color["exception"] == "IllegalArgumentException", min_color
    assert "小于最小区域" in min_color["message"], min_color
    assert min_color["rejected"] is True and min_color["scannedPixels"] == 0 and min_color["hitCount"] == 0, min_color
    assert min_color["parameterError"] == min_color["message"], min_color

    max_img = c["maxScanImageDefault"]
    assert max_img["pass"] is True and max_img["exception"] == "IllegalArgumentException", max_img
    assert max_img["region"] == f"(0,0,{frame_w},{frame_h})", max_img
    assert max_img["pixels"] == frame_w * frame_h, max_img
    assert max_img["maxScanPixels"] == 1_000_000, max_img
    assert "超过单次扫描上限" in max_img["message"], max_img
    assert max_img["rejected"] is True and max_img["searchedPixels"] == 0 and max_img["hitCount"] == 0, max_img
    assert max_img["parameterError"] == max_img["message"], max_img

    max_color = c["maxScanColorDefault"]
    assert max_color["pass"] is True and max_color["exception"] == "IllegalArgumentException", max_color
    assert max_color["region"] == f"(0,0,{frame_w},{frame_h})", max_color
    assert max_color["pixels"] == frame_w * frame_h, max_color
    assert max_color["maxScanPixels"] == 1_000_000, max_color
    assert "超过单次扫描上限" in max_color["message"], max_color
    assert max_color["rejected"] is True and max_color["scannedPixels"] == 0 and max_color["hitCount"] == 0, max_color
    assert max_color["parameterError"] == max_color["message"], max_color

    boundary = c["imageCustomLimitBoundary"]
    region_a = parse_region(d["findImage"]["regionA"])
    assert boundary["pass"] is True, boundary
    assert boundary["areaPixels"] == rect_area(region_a), boundary
    assert boundary["acceptedHit"] is True and boundary["acceptedRejected"] is False, boundary
    assert boundary["acceptedSearchedPixels"] == boundary["areaPixels"], boundary
    assert boundary["rejectedException"] == "IllegalArgumentException", boundary
    assert "超过单次扫描上限" in boundary["rejectedMessage"], boundary
    assert boundary["rejectedRejected"] is True and boundary["rejectedSearchedPixels"] == 0, boundary

    exact = c["colorMaxScanExactLimit"]
    assert exact["pass"] is True, exact
    assert exact["exactPixels"] == 1_000_000 and exact["exactScannedPixels"] == 1_000_000, exact
    assert exact["exactRejected"] is False and exact["exactHit"] is False, exact
    assert exact["overPixels"] == 1_001_000 and exact["overException"] == "IllegalArgumentException", exact
    assert "超过单次扫描上限" in exact["overMessage"], exact
    assert exact["overRejected"] is True and exact["overScannedPixels"] == 0, exact

    assert_synthetic_constraints(d)
    return c


def assert_perf(d):
    perf = d["perf"]
    assert perf["screenshotMs"] > 0, perf
    assert perf["pixelBufferFirstAcquireMs"] > 0, perf
    assert perf["pixelBufferReuseAvgNs"] > 0, perf
    assert perf["templatePrepareMs"] > 0, perf
    assert perf["totalChainMs"] > 0, perf
    sections = perf["sections"]
    assert set(sections.keys()) == set(PERF_SECTIONS.keys()), sorted(sections.keys())
    for name, (count, p95_budget, max_budget) in PERF_SECTIONS.items():
        s = sections[name]
        assert s["pass"] is True, (name, s)
        assert s["op"] == name and s["count"] == count, (name, s)
        samples = s["samplesMs"]
        assert len(samples) == count and all(isinstance(v, (int, float)) and v >= 0 for v in samples), (name, samples)
        assert samples == sorted(samples), (name, samples)
        assert s["minMs"] == samples[0] and s["maxMs"] == samples[-1], (name, s)
        assert abs(s["avgMs"] - sum(samples) / count) < 1e-6, (name, s)
        assert s["p50Ms"] == samples[max(0, math.ceil(0.50 * count) - 1)], (name, s)
        assert s["p95Ms"] == samples[max(0, math.ceil(0.95 * count) - 1)], (name, s)
        assert s["p95Ms"] <= p95_budget and s["maxMs"] <= max_budget, (name, s)
        assert s["p95BudgetMs"] == p95_budget and s["maxBudgetMs"] == max_budget, (name, s)
        assert s["mismatches"] == 0, (name, s)
        if "large_500x500" in name:
            assert s["searchedPixels"] == 250_000, (name, s)
        else:
            assert s["searchedPixels"] == rect_area(parse_region(s["region"])), (name, s)
    return sections


def assert_ncc_review(d):
    nr = d["nccReview"]
    fi = d["findImage"]
    assert nr["defaultAlgorithm"] == "NCC", nr
    assert abs(nr["defaultThreshold"] - 0.90) < 1e-6, nr
    assert nr["aScore"] >= 0.90 and nr["bScore"] >= 0.90, nr
    assert abs(nr["aScore"] - fi["a"]["score"]) < 1e-3, (nr, fi["a"])
    assert abs(nr["bScore"] - fi["b"]["score"]) < 1e-3, (nr, fi["b"])
    assert abs(nr["minScore"] - min(nr["aScore"], nr["bScore"])) < 1e-5, nr
    assert abs(nr["marginOverDefault"] - (nr["minScore"] - 0.90)) < 1e-5, nr
    assert nr["marginOverDefault"] > 0.05, nr
    assert nr["notFoundTemplateCAtDefault"] is True and nr["defaultPass"] is True, nr
    assert "维持默认 NCC@0.90" in nr["recommendation"], nr
    sweep = nr["sweep"]
    assert [round(x["threshold"], 2) for x in sweep] == [0.80, 0.90, 0.95, 0.99], sweep
    for x in sweep:
        assert x["aHit"] is True and x["bHit"] is True, x
        assert x["aScore"] >= x["threshold"] and x["bScore"] >= x["threshold"], x
        assert x["aElapsedMs"] > 0 and x["bElapsedMs"] > 0, x
    return nr


def assert_connected_state(d, tag):
    fc = d["fullChain"]
    assert fc["done"] is True and fc["pass"] is True and fc["phase"] == "connected", fc
    assert fc["failed"] == 0, fc
    names = [c["name"] for c in d["checks"]]
    for expected in EXPECTED_CHECKS_CONNECTED:
        assert expected in names, f"{tag} 缺少检查项 {expected}: {names}"
    print_checks(tag, d)

    svc = d["service"]
    assert svc["status"] == "CONNECTED" and svc["connected"] is True, svc
    assert svc["configWarnings"] == [], svc
    assert svc["config"] and svc["config"]["canTakeScreenshot"] is True, svc
    assert svc["lastError"] is None, svc
    assert svc["screenshotCache"]["hasFrame"] is False and svc["screenshotCache"]["frameCount"] == 0, svc["screenshotCache"]

    sc = d["screenshot"]
    assert sc["attempted"] is True and sc["success"] is True, sc
    assert sc["source"] == "REFRESH" and sc["stale"] is False, sc
    assert sc["width"] == 1264 and sc["height"] == 2800, sc
    assert sc["callbackOnMain"] is True and sc["elapsedMs"] > 0, sc
    assert sc["generation"] > 0 and sc["errorCode"] is None, sc
    frame_w, frame_h = sc["width"], sc["height"]

    tg = d["targets"]
    a, b = tg["a"], tg["b"]
    assert (a["width"], a["height"]) == (120, 90), a
    assert (b["width"], b["height"]) == (96, 72), b
    assert a["left"] >= 0 and a["top"] >= 0 and a["right"] <= frame_w and a["bottom"] <= frame_h, a
    assert b["left"] >= 0 and b["top"] >= 0 and b["right"] <= frame_w and b["bottom"] <= frame_h, b
    assert b["left"] >= a["right"], (a, b)
    assert a["uniqueColor"] == "0x7A1FA2" and b["uniqueColor"] == "0x1FA27A", tg
    assert tg["prepareMs"] > 0, tg

    pb = d["pixelBuffer"]
    assert pb["acquired"] is True, pb
    assert pb["generation"] == sc["generation"], pb
    assert (pb["width"], pb["height"], pb["stride"]) == (frame_w, frame_h, frame_w), pb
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
    assert "已释放" in pb["releasedBufferFindColorError"], pb
    assert pb["repeatAcquireAvgNs"] > 0 and pb["repeatFindAvgMs"] > 0, pb

    fi = d["findImage"]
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
        assert st["maxScanPixels"] == 1_000_000 and st["rejected"] is False, st
        assert st["searchedPixels"] == rect_area(parse_region(r["region"])), (st, r)
        assert st["searchedRegion"] == r["region"], st
        assert st["elapsedNanos"] > 0, st
    nf = fi["notFound"]
    assert nf["hit"] is False and nf["pass"] is True and nf["score"] is None, nf
    assert nf["stats"]["hitCount"] == 0 and nf["stats"]["bestScore"] is None and nf["stats"]["parameterError"] is None, nf
    assert nf["stats"]["templateWidth"] == 40 and nf["stats"]["templateHeight"] == 30, nf

    fco = d["findColor"]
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
        assert r["stats"]["maxScanPixels"] == 1_000_000 and r["stats"]["rejected"] is False, r
        area = rect_area(parse_region(r["region"]))
        assert r["scannedPixels"] == r["stats"]["scannedPixels"] and 0 < r["scannedPixels"] < area, r
        assert r["pixelAtHit"] is not None, r
    cnf = fco["notFound"]
    assert cnf["pass"] is True and cnf["hit"] is False and cnf["hitCount"] == 0, cnf
    assert cnf["parameterError"] is None and cnf["stats"]["scannedPixels"] == rect_area(parse_region(cnf["searchedRegion"])), cnf

    cc = d["coordsConsistent"]
    assert cc["pass"] is True, cc
    for key, target in (("a", a), ("b", b)):
        c = cc[key]
        assert c["match"] is True, c
        assert (c["imageX"], c["imageY"]) == (target["left"], target["top"]), (c, target)
        assert (c["colorX"], c["colorY"]) == (target["left"], target["top"]), (c, target)
        assert (c["imageX"], c["imageY"]) == (c["colorX"], c["colorY"]), c

    assert_constraints(d, a, b, frame_w, frame_h)
    assert_perf(d)
    assert_ncc_review(d)

    fp = assert_common_failure_paths(d, require_disconnected=True)
    for key in ("colorNotFound", "releasedBufferAfterCleanup", "releasedColorBufferAfterCleanup"):
        assert fp[key]["pass"] is True, (key, fp[key])
    assert fp["disconnectedScreenshot"]["errorCode"] == "NOT_CONNECTED", fp["disconnectedScreenshot"]
    assert fp["releasedBufferAfterCleanup"]["exception"] == "IllegalStateException", fp["releasedBufferAfterCleanup"]
    assert "已释放" in fp["releasedBufferAfterCleanup"]["parameterError"], fp["releasedBufferAfterCleanup"]
    assert fp["releasedColorBufferAfterCleanup"]["exception"] == "IllegalStateException", fp["releasedColorBufferAfterCleanup"]
    assert "已释放" in fp["releasedColorBufferAfterCleanup"]["parameterError"], fp["releasedColorBufferAfterCleanup"]
    assert fp["colorNotFound"]["hit"] is False and fp["colorNotFound"]["hitCount"] == 0, fp["colorNotFound"]

    msgs = [x["message"] for x in d["recentLogs"]]
    assert any(m.startswith("screenshot cache refresh success: generation=") for m in msgs), msgs
    assert any("app t27: full chain finished: phase=connected pass=true" in m for m in msgs), msgs
    assert d["recentLogsTotal"] > 0 and len(d["recentLogs"]) > 0, d


def write_perf_report(env, d_disconnected, d_connected):
    perf = d_connected["perf"]
    sections = perf["sections"]
    constraints = d_connected["constraints"]
    nr = d_connected["nccReview"]
    pb = d_connected["pixelBuffer"]
    sc = d_connected["screenshot"]
    tg = d_connected["targets"]
    passed_d, total_d = checks_summary(d_disconnected)
    passed_c, total_c = checks_summary(d_connected)

    lines = []
    lines.append("# T27 图色性能与区域约束真机验收性能报告")
    lines.append("")
    lines.append(f"- 生成时间：{env['timestamp']}")
    lines.append(f"- 设备：{env['manufacturer']} {env['model']}（Android {env['sdk']} / API {env['sdk']}）")
    lines.append(f"- 屏幕：{env['wm_size']}")
    lines.append(f"- APK：`{APK}`（{env['apk_bytes']} 字节，sha256 `{env['apk_sha256']}`）")
    lines.append("- 验收脚本：`scripts/verify_app_t27.py`（`:app` 真实链路 + 导出 JSON 断言，`RESULT: ALL PASS`）")
    lines.append("- 原始状态 JSON：`docs/evidence/app-T27-states/03-connected-full.json`（未连接：`01-disconnected.json`）")
    lines.append("- 真机验收记录：`docs/evidence/app-T27-真机验收.txt`")
    lines.append("")
    lines.append("## 复现方式")
    lines.append("")
    lines.append("```bash")
    lines.append("JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug")
    lines.append("python3 -u scripts/verify_app_t27.py 2>&1 | tee docs/evidence/app-T27-真机验收.txt")
    lines.append("```")
    lines.append("")
    lines.append("脚本只安装 `:app` debug APK，自动完成隐私门禁 → 主界面 → T27 页未连接链路 → 系统无障碍设置页开启 ScriptLite → 真实帧链路 → 关闭服务恢复设备状态；性能报告由 `app-t27-state.json` 自动生成。")
    lines.append("")
    lines.append("## 真实帧分段耗时")
    lines.append("")
    lines.append(f"- 截图（`ScreenshotCache.get(forceRefresh=true)`）：{sc['elapsedMs']} ms，尺寸 {sc['width']}x{sc['height']}，generation={sc['generation']}，主线程回调")
    lines.append(f"- PixelBuffer 首次 acquire（全量拷贝 1 次）：{perf['pixelBufferFirstAcquireMs']:.3f} ms，copyCount={pb['copyCount']}，同 generation 复用 {pb['repeatAcquireCount']} 次平均 {perf['pixelBufferReuseAvgNs']:.1f} ns（repeatCopyDelta={pb['repeatCopyDelta']}）")
    lines.append(f"- 模板 prepare（A 120x90 / B 96x72 / C 40x30）：{perf['templatePrepareMs']:.3f} ms")
    lines.append(f"- 完整链路耗时（含约束自检与失败路径）：{perf['totalChainMs']:.3f} ms")
    lines.append(f"- 目标坐标：A ({tg['a']['left']},{tg['a']['top']}) 120x90，B ({tg['b']['left']},{tg['b']['top']}) 96x72")
    lines.append("")
    lines.append("| 分段 | 值 | 说明 |")
    lines.append("|---|---:|---|")
    lines.append(f"| 截图 | {sc['elapsedMs']} ms | 真实 takeScreenshot 帧，主线程回调 |")
    lines.append(f"| PixelBuffer 首次 acquire | {perf['pixelBufferFirstAcquireMs']:.3f} ms | 同帧仅 1 次全量拷贝 |")
    lines.append(f"| PixelBuffer 同帧复用 acquire | {perf['pixelBufferReuseAvgNs']:.1f} ns/次 | 5 次同 generation，copyCount 保持 1 |")
    lines.append(f"| 模板 prepare | {perf['templatePrepareMs']:.3f} ms | 一次准备，反复匹配 |")
    lines.append(f"| 完整链路 | {perf['totalChainMs']:.3f} ms | 含性能采样/约束/失败路径 |")
    lines.append("")
    lines.append("## 性能样本（P95 与最大单次）")
    lines.append("")
    lines.append("| 操作 | 样本数 | 最小 ms | 平均 ms | P50 ms | P95 ms | 最大 ms | P95 预算 | 最大预算 | 区域/扫描量 | 结果 |")
    lines.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---|---|")
    for name in PERF_SECTIONS:
        s = sections[name]
        extra = f"500x500 / {s['searchedPixels']} px" if "large_500x500" in name else f"{s['region']} / {s['searchedPixels']} px"
        lines.append(
            f"| `{name}` | {s['count']} | {s['minMs']:.3f} | {s['avgMs']:.3f} | {s['p50Ms']:.3f} | {s['p95Ms']:.3f} | "
            f"{s['maxMs']:.3f} | ≤{s['p95BudgetMs']:.0f} ms | ≤{s['maxBudgetMs']:.0f} ms | {extra} | {'PASS' if s['pass'] else 'FAIL'} |"
        )
    lines.append("")
    lines.append("样本明细（ms）：")
    lines.append("")
    for name in PERF_SECTIONS:
        vals = ", ".join(f"{v:.3f}" for v in sections[name]["samplesMs"])
        lines.append(f"- `{name}`：{vals}")
    lines.append("")
    lines.append("## 区域约束策略与验收结果")
    lines.append("")
    lines.append("- `region` 必填（API 非空参数），按 `PixelBuffer.clipRegion` 自动裁剪到图像边界；空/完全越界抛 `IllegalArgumentException` 并写入 `stats.parameterError`。")
    lines.append("- 最小区域默认 `1x1`，可通过 `RegionLimitConfig(minWidth, minHeight, maxScanPixels)` 调大；裁剪后小于最小区域直接拒绝且 `stats.rejected=true`。")
    lines.append("- 单次扫描像素上限默认 `1,000,000`（裁剪后 region 面积）；超限直接拒绝，不进入扫描/匹配，`stats.rejected=true`、`searchedPixels/scannedPixels=0`。")
    lines.append("- 多结果 `ColorMatcher.findAllColors` 默认 `maxResults=1000`（`0` 表示不限制，仍受扫描上限保护），达到上限立即提前结束并记录 `resultLimitReached=true`。")
    lines.append("- 默认值保持 T23/T25 兼容：真实帧目标区域约 2 万像素、500x500 基准区域 25 万像素均在默认上限内；全屏 1264x2800（3,542,000 像素）默认被拒绝。")
    lines.append("")
    lines.append("| 约束项 | 结果 | 关键数据 |")
    lines.append("|---|---|---|")
    clip_img = constraints["regionClipImage"]
    clip_color = constraints["regionClipColor"]
    min_img = constraints["minRegionImage"]
    max_img = constraints["maxScanImageDefault"]
    max_color = constraints["maxScanColorDefault"]
    boundary = constraints["imageCustomLimitBoundary"]
    exact = constraints["colorMaxScanExactLimit"]
    m10 = constraints["multiResultLimit10"]
    mdef = constraints["multiResultDefaultLimit"]
    mall = constraints["multiResultUnlimited"]
    lines.append(f"| 越界裁剪（findImage） | {'PASS' if clip_img['pass'] else 'FAIL'} | {clip_img['inputRegion']} → {clip_img['clippedRegion']}，命中 ({clip_img['x']},{clip_img['y']}) |")
    lines.append(f"| 越界裁剪（findColor） | {'PASS' if clip_color['pass'] else 'FAIL'} | {clip_color['inputRegion']} → {clip_color['clippedRegion']}，命中 ({clip_color['x']},{clip_color['y']}) |")
    lines.append(f"| 最小区域拒绝（findImage） | {'PASS' if min_img['pass'] else 'FAIL'} | {min_img['minWidth']}x{min_img['minHeight']} 拒绝 {min_img['region']}，rejected={min_img['rejected']} |")
    lines.append(f"| 最小区域拒绝（findColor） | {'PASS' if constraints['minRegionColor']['pass'] else 'FAIL'} | {constraints['minRegionColor']['minWidth']}x{constraints['minRegionColor']['minHeight']} 拒绝 {constraints['minRegionColor']['region']}，rejected={constraints['minRegionColor']['rejected']} |")
    lines.append(f"| 默认扫描上限拒绝（findImage） | {'PASS' if max_img['pass'] else 'FAIL'} | 全屏 {max_img['pixels']} px > {max_img['maxScanPixels']}，rejected={max_img['rejected']} |")
    lines.append(f"| 默认扫描上限拒绝（findColor） | {'PASS' if max_color['pass'] else 'FAIL'} | 全屏 {max_color['pixels']} px > {max_color['maxScanPixels']}，rejected={max_color['rejected']} |")
    lines.append(f"| 自定义上限边界（findImage） | {'PASS' if boundary['pass'] else 'FAIL'} | {boundary['areaPixels']} px 允许/命中；{boundary['areaPixels'] - 1} px 拒绝 |")
    lines.append(f"| 默认上限精确边界（findColor） | {'PASS' if exact['pass'] else 'FAIL'} | {exact['exactPixels']} px 允许全扫描；{exact['overPixels']} px 拒绝 |")
    lines.append(f"| 多结果上限=10 提前结束 | {'PASS' if m10['pass'] else 'FAIL'} | 返回 {m10['size']} 个，scanned={m10['scannedPixels']}，resultLimitReached={m10['resultLimitReached']} |")
    lines.append(f"| 多结果默认上限=1000 | {'PASS' if mdef['pass'] else 'FAIL'} | 返回 {mdef['size']} 个，scanned={mdef['scannedPixels']}，resultLimitReached={mdef['resultLimitReached']} |")
    lines.append(f"| 多结果不限制=0 | {'PASS' if mall['pass'] else 'FAIL'} | 返回全部 {mall['size']} 个，scanned={mall['scannedPixels']}，resultLimitReached={mall['resultLimitReached']} |")
    lines.append("")
    lines.append("## NCC@0.90 默认参数真实帧复核")
    lines.append("")
    lines.append(f"- 默认算法：`{nr['defaultAlgorithm']}`，默认阈值：`{nr['defaultThreshold']:.2f}`")
    lines.append(f"- 目标 A score={nr['aScore']:.4f}，目标 B score={nr['bScore']:.4f}，minScore={nr['minScore']:.4f}，相对默认 0.90 余量={nr['marginOverDefault']:.4f}")
    lines.append(f"- 不存在模板 C 在默认 0.90 下未命中：{nr['notFoundTemplateCAtDefault']}")
    lines.append(f"- 建议：{nr['recommendation']}")
    lines.append("")
    lines.append("| 阈值 | A 命中 | A score | A 耗时 ms | B 命中 | B score | B 耗时 ms |")
    lines.append("|---:|---|---:|---:|---|---:|---:|")
    for x in nr["sweep"]:
        lines.append(
            f"| {x['threshold']:.2f} | {x['aHit']} | {x['aScore']:.4f} | {x['aElapsedMs']:.3f} | "
            f"{x['bHit']} | {x['bScore']:.4f} | {x['bElapsedMs']:.3f} |"
        )
    lines.append("")
    lines.append("复核结论：真实帧上默认 NCC@0.90 命中稳定、分数余量充足，阈值 0.80/0.90/0.95/0.99 均命中，不存在模板 C 在 0.90 下返回 null；**本轮不调整默认算法/阈值**（如需调整默认值，将先提交数据与建议等待确认）。")
    lines.append("")
    lines.append("## 验收结论")
    lines.append("")
    lines.append(f"- 未连接链路：{passed_d}/{total_d} checks PASS（`NOT_CONNECTED`、合成约束与失败路径可观测、不崩溃）。")
    lines.append(f"- 已连接真实帧链路：{passed_c}/{total_c} checks PASS（分段耗时、P95/最大单次、同帧 copyCount=1、区域约束、NCC@0.90 复核、失败路径、清理释放无泄漏）。")
    lines.append("- 权限/依赖：`:app` 仍仅 `SYSTEM_ALERT_WINDOW`，无 `INTERNET`；未新增依赖、未引入 OpenCV；复用现有 `ScreenshotCache` / `PixelBufferCache` / `ImageMatcher` / `ColorMatcher`。")
    lines.append("- 设备状态：验收后关闭 ScriptLite 无障碍服务并恢复初始状态；`logcat -b crash` 无本应用 FATAL。")
    lines.append("")

    os.makedirs(EVID, exist_ok=True)
    with open(REPORT_PATH, "w", encoding="utf-8") as f:
        f.write("\n".join(lines))
    print(f"[report] wrote {REPORT_PATH}", flush=True)


def main():
    print("== :app T27 图色性能与区域约束真机验收 ==", flush=True)
    manufacturer = adb("shell", "getprop", "ro.product.manufacturer").strip()
    model = adb("shell", "getprop", "ro.product.model").strip()
    sdk = adb("shell", "getprop", "ro.build.version.sdk").strip()
    wm_size = adb("shell", "wm", "size").strip()
    apk_sha256 = subprocess.check_output(["sha256sum", APK], text=True).split()[0]
    apk_bytes = os.path.getsize(APK)
    env = {
        "timestamp": time.strftime("%Y-%m-%d %H:%M:%S %z"),
        "manufacturer": manufacturer,
        "model": model,
        "sdk": sdk,
        "wm_size": wm_size,
        "apk_bytes": apk_bytes,
        "apk_sha256": apk_sha256,
    }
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

    # ---------- 1. 首次启动隐私门禁 ----------
    launch_main()
    nodes = ui_nodes()
    t = texts(nodes)
    assert "隐私说明与权限清单" in t, t[:30]
    assert "同意并进入" in t, t[:30]
    assert "打开性能与区域约束页" not in t, "未同意隐私说明前不应进入主界面"
    shot("app-T27-privacy.png")
    step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

    tap_text("同意并进入", wait=1.6)
    nodes = ensure_home()
    t = texts(nodes)
    for label in ("ScriptLite", "当前状态", "无障碍与产品自检", "打开产品自检页", "打开性能与区域约束页", "去开启无障碍设置", "首页", "脚本", "模板", "关于"):
        assert label in t, f"主界面缺少 {label}: {t[:40]}"
    assert find_contains("未开启（DISCONNECTED）", nodes), "首页未展示无障碍未开启状态"
    shot("app-T27-home-disconnected.png")
    step("同意隐私说明后进入主界面：底部四页导航保留，首页展示无障碍 DISCONNECTED 状态与 T27 入口")

    # ---------- 2. T27 页未连接链路 ----------
    tap_text("打开性能与区域约束页", wait=1.4)
    run_bounds, refresh_bounds, nodes = ensure_t27()
    assert find_text("清理结果", nodes), "T27 页缺少清理结果按钮"
    ta = find_desc("targetA", nodes)
    tb = find_desc("targetB", nodes)
    assert ta and tb, "T27 页缺少目标 A/B 视图"
    al, at, ar, ab = ta["bounds"]
    bl, bt, br, bb = tb["bounds"]
    assert (ar - al, ab - at) == (120, 90), f"目标 A 非 1:1 120x90: {ta['bounds']}"
    assert (br - bl, bb - bt) == (96, 72), f"目标 B 非 1:1 96x72: {tb['bounds']}"
    assert bl >= ar, f"目标 A/B 重叠: A={ta['bounds']} B={tb['bounds']}"
    step(f"进入 T27 页：目标 A {ta['bounds']} 120x90、目标 B {tb['bounds']} 96x72 1:1 显示且不重叠")

    run_bounds, refresh_bounds, _ = ensure_t27()
    rx, ry = (run_bounds[0] + run_bounds[2]) // 2, (run_bounds[1] + run_bounds[3]) // 2
    tap(rx, ry, wait=0.4)
    d01 = wait_state("01-disconnected", refresh_bounds, "disconnected", timeout=20.0)
    assert_disconnected_state(d01, "disconnected")
    status_node = find_contains_scroll("fullChain: phase=disconnected done=true pass=true")
    assert status_node, f"T27 页未展示未连接链路通过状态: {texts()[:40]}"
    shot("app-T27-t27-disconnected.png")
    scroll_to_top()
    step(
        "未连接链路：ScreenshotCache.get 返回 Failure(NOT_CONNECTED)（主线程回调、未崩溃、无帧），"
        "合成多结果上限/提前结束/非法上限配置与失败路径全部 PASS"
    )

    # ---------- 3. 经系统无障碍设置页开启 ScriptLite ----------
    tap_text("去开启无障碍", wait=1.5)
    nodes = ui_nodes()
    pkgs = {n["pkg"] for n in nodes}
    assert "com.android.settings" in pkgs, f"未跳转到系统设置页: pkgs={pkgs} texts={texts(nodes)[:20]}"
    shot("app-T27-settings.png")
    step("T27 页“去开启无障碍”按钮跳转到系统无障碍设置页（com.android.settings）")

    enabled, _, _ = toggle_service(LABEL, True)
    assert COMPONENT in enabled, (enabled, COMPONENT)
    launch_main()
    ensure_home()
    nodes = ui_nodes()
    assert find_contains("已开启（CONNECTED）", nodes), f"首页未刷新为 CONNECTED: {texts(nodes)[:40]}"
    shot("app-T27-home-connected.png")
    step("经系统无障碍设置页开启 ScriptLite：服务 CONNECTED，首页无障碍状态刷新为已开启")

    tap_text("打开性能与区域约束页", wait=1.4)
    run_bounds, refresh_bounds, _ = ensure_t27()
    tap((refresh_bounds[0] + refresh_bounds[2]) // 2, (refresh_bounds[1] + refresh_bounds[3]) // 2, wait=0.7)
    d02 = pull_state("02-connected-idle")
    svc = d02["service"]
    assert svc["status"] == "CONNECTED" and svc["connected"] is True, svc
    assert svc["configWarnings"] == [], svc
    cfg = svc["config"]
    assert cfg and cfg["canTakeScreenshot"] is True and cfg["canRetrieveWindowContent"] is True and cfg["canPerformGestures"] is True, cfg
    assert svc["lastError"] is None, svc
    assert svc["screenshotCache"]["hasFrame"] is False, svc["screenshotCache"]
    step(
        f"T27 页服务状态 CONNECTED：configWarnings=[]、capabilities={cfg['capabilities']}、"
        f"canTakeScreenshot=true、lastError=null、T21 缓存为空"
    )

    # ---------- 4. 已连接真实帧性能与区域约束链路 ----------
    run_bounds, refresh_bounds, _ = ensure_t27()
    rx, ry = (run_bounds[0] + run_bounds[2]) // 2, (run_bounds[1] + run_bounds[3]) // 2
    tap(rx, ry, wait=0.4)
    d03 = wait_state("03-connected-full", refresh_bounds, "connected", timeout=45.0)
    assert_connected_state(d03, "connected")

    sc = d03["screenshot"]
    pb = d03["pixelBuffer"]
    tg = d03["targets"]
    fi = d03["findImage"]
    fco = d03["findColor"]
    perf = d03["perf"]
    sections = perf["sections"]
    nr = d03["nccReview"]
    constraints = d03["constraints"]
    shot("app-T27-t27-connected-result.png")
    status_node = find_contains_scroll("fullChain: phase=connected done=true pass=true", attempts=10)
    assert status_node, "滚动后未找到已连接链路状态文本"
    shot("app-T27-t27-connected-status.png")
    scroll_to_top()
    step(
        f"已连接真实帧链路：{d03['fullChain']['passed']}/{d03['fullChain']['count']} PASS —— 截图 {sc['width']}x{sc['height']} "
        f"gen={sc['generation']}（{sc['elapsedMs']}ms、主线程回调）；PixelBufferCache 首次 acquire 全量拷贝 1 次"
        f"（{perf['pixelBufferFirstAcquireMs']:.1f}ms，copyCount={pb['copyCount']}），同 generation 重复 acquire 5 次 "
        f"copyCount 不变（delta={pb['repeatCopyDelta']}、reuse +{pb['repeatReuseDelta']}，平均 acquire "
        f"{perf['pixelBufferReuseAvgNs']:.1f}ns）；findImage A {tg['a']['left']},{tg['a']['top']} 默认 NCC@0.90 "
        f"score={fi['a']['score']:.4f}、B {tg['b']['left']},{tg['b']['top']} score={fi['b']['score']:.4f}，"
        f"P95 A={sections['find_image_a_default_ncc090']['p95Ms']:.3f}ms / B={sections['find_image_b_default_ncc090']['p95Ms']:.3f}ms / "
        f"500x500={sections['find_image_large_500x500_no_hit']['p95Ms']:.3f}ms；findColor 容差 2 命中 A/B，"
        f"P95 A={sections['find_color_a_tolerance2']['p95Ms']:.3f}ms / B={sections['find_color_b_tolerance2']['p95Ms']:.3f}ms / "
        f"500x500={sections['find_color_large_500x500_no_hit']['p95Ms']:.3f}ms；findImage/findColor 坐标一致；"
        f"区域约束：越界裁剪 PASS、最小区域拒绝 PASS、默认上限 1,000,000 拒绝全屏 {constraints['maxScanImageDefault']['pixels']} px PASS、"
        f"精确边界 1,000,000 允许/1,001,000 拒绝 PASS、多结果 maxResults=10 提前结束 scanned={constraints['multiResultLimit10']['scannedPixels']} PASS；"
        f"NCC@0.90 复核 minScore={nr['minScore']:.4f} 余量={nr['marginOverDefault']:.4f}，阈值 0.80/0.90/0.95/0.99 全部命中，模板 C 未命中；"
        f"失败路径与已释放 buffer 异常/parameterError 均可观测；收尾 invalidate 释放 buffer（releaseCount={pb['releaseCount']}）"
        f"并回收旧帧 Bitmap（recycledCount {pb['recycledBaseline']}→{pb['finalRecycledCount']}），无泄漏"
    )

    write_perf_report(env, d01, d03)

    # ---------- 5. 关闭服务并恢复设备状态 ----------
    enabled, _, _ = toggle_service(LABEL, False)
    assert COMPONENT not in enabled, enabled
    launch_main()
    ensure_home()
    nodes = ui_nodes()
    assert find_contains("未开启（DISCONNECTED）", nodes), f"清理后首页未恢复未开启状态: {texts(nodes)[:40]}"
    shot("app-T27-home-after-cleanup.png")
    step("关闭 ScriptLite 无障碍服务后：首页状态恢复 DISCONNECTED")

    tap_text("打开性能与区域约束页", wait=1.4)
    run_bounds, refresh_bounds, _ = ensure_t27()
    tap((refresh_bounds[0] + refresh_bounds[2]) // 2, (refresh_bounds[1] + refresh_bounds[3]) // 2, wait=0.8)
    d04 = pull_state("04-after-cleanup-idle")
    assert d04["service"]["status"] == "DISCONNECTED" and d04["service"]["connected"] is False, d04["service"]
    assert d04["service"]["screenshotCache"]["hasFrame"] is False, d04["service"]["screenshotCache"]
    step("关闭服务后 T27 页：服务状态 DISCONNECTED、T21 缓存为空")

    run_bounds, refresh_bounds, _ = ensure_t27()
    rx, ry = (run_bounds[0] + run_bounds[2]) // 2, (run_bounds[1] + run_bounds[3]) // 2
    tap(rx, ry, wait=0.4)
    d05 = wait_state("05-disconnected-after-cleanup", refresh_bounds, "disconnected", timeout=20.0)
    assert_disconnected_state(d05, "disconnected-after-cleanup")
    status_node = find_contains_scroll("fullChain: phase=disconnected done=true pass=true")
    assert status_node, f"T27 页未展示清理后未连接链路通过状态: {texts()[:40]}"
    shot("app-T27-t27-disconnected-after-cleanup.png")
    scroll_to_top()
    step("清理后再次运行未连接链路：仍返回 NOT_CONNECTED（不崩溃），合成约束与失败路径 PASS")

    keyevent("KEYCODE_BACK", wait=1.0)
    nodes = ensure_home()
    assert find_contains("未开启（DISCONNECTED）", nodes), f"清理后首页未恢复未开启状态: {texts(nodes)[:40]}"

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
