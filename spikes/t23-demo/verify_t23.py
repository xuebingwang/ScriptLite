#!/usr/bin/env python3
"""T23 findColor() 区域+阈值真机验收脚本（HONOR PPG-AN00 / Android 17 API 37 设计）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:t23-demo:assembleDebug
    adb install -r spikes/t23-demo/build/outputs/apk/debug/t23-demo-debug.apk
    python3 spikes/t23-demo/verify_t23.py 2>&1 | tee docs/evidence/T23-真机验收.txt

依赖：adb 可用、设备已安装 :spikes:t23-demo 的 debug APK。
证据输出：docs/evidence/T23-states/*.json、docs/evidence/T23-*.png。

说明：
    - 图像自检（精确命中、阈值边界、三种算法、区域外不命中、半透明/亮度、stride/padding、
      多结果、参数校验可观测、性能、PixelBufferCache 复用）不依赖无障碍，启动即执行；
    - 缓存帧流程经系统无障碍设置页开启 ScriptLite T23 Normal 服务，使用真实 takeScreenshot
      帧验证 T21 缓存帧 → PixelBufferCache → findColor 不重复全量拷贝；
    - 脚本结束时关闭 T23 测试服务，不修改其他应用的无障碍服务。
"""
import json
import os
import re
import subprocess
import time

PKG = "com.scriptlite.spike.t23"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/t23-demo-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "T23-states")
os.makedirs(STATE_DIR, exist_ok=True)

SERVICES = {
    "normal": ("ScriptLite T23 Normal", f"{PKG}/com.scriptlite.spike.t23.T23Service"),
}

SELF_CHECKS = [
    "exact_hit_and_absolute_coords",
    "not_found_and_region_errors",
    "channel_tolerance_boundary",
    "euclidean_algorithm",
    "similarity_percent_algorithm",
    "alpha_and_brightness",
    "stride_padding_and_region_clip",
    "multi_results_order_limit",
    "pixel_buffer_cache_reuse",
    "validation_errors_observable",
    "performance_500x500",
]

FLOW_CHECKS = [
    "frame_cache_success",
    "target_block_visible",
    "pixelbuffer_acquire_single_copy",
    "block_pixel_matches_target",
    "find_color_first_hit_exact",
    "region_outside_block_not_found",
    "find_all_colors_in_block",
    "find_all_colors_limit",
    "region_clipped_stride_correct",
    "repeated_find_color_no_recopy",
    "performance_real_frame_region",
    "cleanup_releases_buffer_and_frame",
]


def adb(*args):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    return r.stdout


def tap(x, y, wait=0.7):
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(wait)


def do_action(action, wait=0.8):
    """通过 intent extra 触发 demo 动作（launchMode=singleTask → onNewIntent）。"""
    adb("shell", "am", "start", "-n", f"{PKG}/.T23Activity", "--es", "t23_action", action)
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
    adb("shell", "am", "start", "-n", f"{PKG}/.T23Activity")
    time.sleep(1.4)


def step(message):
    print(f"[PASS] {message}")


def checks_summary(checks):
    passed = sum(1 for c in checks if c["pass"])
    failed = [c for c in checks if not c["pass"]]
    return passed, len(checks), failed


def print_checks(tag, checks):
    for c in checks:
        print(f"  [{'PASS' if c['pass'] else 'FAIL'}] {tag}.{c['name']}: {c['detail']}")
    passed, total, failed = checks_summary(checks)
    assert not failed, f"{tag} 存在失败项: {failed}"
    print(f"  [{tag}] {passed}/{total} PASS")


def pull_state(tag):
    do_action("refresh", wait=0.7)
    local = os.path.join(STATE_DIR, f"{tag}.json")
    if os.path.exists(local):
        os.remove(local)
    r = subprocess.run(["adb", "pull", REMOTE_STATE, local], capture_output=True, text=True)
    assert r.returncode == 0 and os.path.exists(local), f"拉取状态失败: {r.stderr}"
    with open(local, encoding="utf-8") as f:
        d = json.load(f)
    pc = d["pixelCache"]
    sc = d["screenshotCache"]
    print(
        f"[state {tag}] selfTests(done={d['selfTestsDone']},pass={d['selfTestsPass']},n={len(d['selfTests'])}) "
        f"flow(done={d['flowDone']},pass={d['flowPass']},n={len(d['flowChecks'])}) "
        f"pixelCache(gen={pc['generation']},has={pc['hasBuffer']},copy={pc['copyCount']},"
        f"reuse={pc['reuseCount']},release={pc['releaseCount']}) "
        f"screenshotCache(gen={sc['generation']},has={sc['hasFrame']},recycled={sc['recycledCount']}) "
        f"service(connected={d['service']['connected']},status={d['service']['status']}) logs={len(d['recentLogs'])}"
    )
    return d


def parse_region(text):
    m = re.match(r"\((-?\d+),(-?\d+),(-?\d+),(-?\d+)\)", text)
    assert m, f"无法解析 region: {text}"
    return tuple(int(v) for v in m.groups())


def expected_scanned(region, hit_x, hit_y):
    left, top, right, bottom = region
    assert left <= hit_x < right and top <= hit_y < bottom
    return (hit_y - top) * (right - left) + (hit_x - left) + 1


def main():
    print("== T23 findColor() 区域+阈值真机验收 ==")
    print(
        "device:",
        adb("shell", "getprop", "ro.product.manufacturer").strip(),
        adb("shell", "getprop", "ro.product.model").strip(),
        "API",
        adb("shell", "getprop", "ro.build.version.sdk").strip(),
    )
    print("t23 demo apk bytes:", os.path.getsize("spikes/t23-demo/build/outputs/apk/debug/t23-demo-debug.apk"))

    initial_enabled = enabled_services()
    print("initial enabled_accessibility_services:", repr(initial_enabled))
    label_normal, comp_normal = SERVICES["normal"]
    if comp_normal in initial_enabled:
        toggle_service(label_normal, False)
    assert comp_normal not in enabled_services(), "T23 测试服务清理失败"

    adb("shell", "am", "force-stop", PKG)
    adb("shell", "pm", "clear", PKG)
    start_demo()

    # ---------- 1. 图像自检（不依赖无障碍） ----------
    d01 = pull_state("01-self-tests")
    assert d01["selfTestsDone"] is True and d01["selfTestsPass"] is True, d01["selfTests"]
    print_checks("self", d01["selfTests"])
    names = [c["name"] for c in d01["selfTests"]]
    for expected in SELF_CHECKS:
        assert expected in names, f"缺少自检项 {expected}: {names}"
    assert d01["service"]["connected"] is False and d01["service"]["status"] == "DISCONNECTED", d01["service"]
    pc01 = d01["pixelCache"]
    assert pc01["hasBuffer"] is False and pc01["copyCount"] == 0 and pc01["releaseCount"] == 0, pc01
    sm = d01["selfMetrics"]
    assert sm["perf500ChannelAvgMs"] < 100.0 and sm["perf500EuclideanAvgMs"] < 100.0 and sm["perf500SimilarityAvgMs"] < 100.0, sm
    step(
        f"图像自检（未启用无障碍）：11/11 PASS —— 精确命中/源图绝对坐标/首命中提前结束；找不到返回 null 与区域外不命中、"
        f"空/越界 region 异常及 stats.parameterError；每通道容差 ±边界、欧氏距离、相似度百分比三种阈值语义；"
        f"半透明/全透明 alpha 忽略与亮度 ±10/±11 边界；stride=7 padding 不扫描与 region 裁剪；多结果行优先与 maxResults 上限；"
        f"PixelBufferCache 复用（copyCount=1/reuse=4）与释放；参数校验失败原因可观测；500x500 全扫描性能"
        f"（每通道 {sm['perf500ChannelAvgMs']:.2f}ms / 欧氏 {sm['perf500EuclideanAvgMs']:.2f}ms / 相似度 {sm['perf500SimilarityAvgMs']:.2f}ms，均 < 100ms）"
    )
    shot_top("T23-self-tests.png")
    shot_status("T23-self-tests-status.png")

    # ---------- 2. 开启 T23 Normal 服务 ----------
    enabled, _, _ = toggle_service(label_normal, True)
    assert comp_normal in enabled, (enabled, comp_normal)
    start_demo()
    d02 = pull_state("02-connected")
    assert d02["service"]["status"] == "CONNECTED" and d02["service"]["connected"] is True, d02["service"]
    assert d02["screenshotCache"]["hasFrame"] is False, d02["screenshotCache"]
    assert d02["flowDone"] is False, d02
    step("开启 T23 Normal 服务：CONNECTED、T21 缓存为空，等待真实截图帧找色流程")
    shot_top("T23-connected.png")

    # ---------- 3. 真实缓存帧 → PixelBuffer → findColor 流程 ----------
    do_action("frame_flow", wait=2.8)
    d03 = pull_state("03-frame-flow")
    assert d03["flowDone"] is True and d03["flowPass"] is True, d03["flowChecks"]
    print_checks("flow", d03["flowChecks"])
    names = [c["name"] for c in d03["flowChecks"]]
    for expected in FLOW_CHECKS:
        assert expected in names, f"缺少流程检查项 {expected}: {names}"

    fm = d03["flowMetrics"]
    fr = d03["flowFrame"]
    block = d03["flowBlock"]
    assert fr["width"] == 1264 and fr["height"] == 2800, fr
    assert fr["callbackOnMain"] is True, fr
    assert block["width"] == 240 and block["height"] == 140, block
    assert block["left"] >= 0 and block["top"] >= 0 and block["right"] <= fr["width"] and block["bottom"] <= fr["height"], block
    assert fm["firstHitX"] == block["left"] and fm["firstHitY"] == block["top"], (fm, block)
    assert fm["firstHitScore"] == 1.0, fm
    region = parse_region(fm["findRegion"])
    assert fm["firstScanned"] == expected_scanned(region, block["left"], block["top"]), (fm, region)
    assert fm["blockAllCount"] == block["width"] * block["height"], (fm, block)
    assert fm["limitCount"] == 10 and fm["limitScanned"] == 10, fm
    assert fm["repeatAcquireCount"] == 5 and fm["repeatCopyDelta"] == 0 and fm["repeatReuseDelta"] == 5, fm
    assert fm["realPerfAvgMs"] < 100.0 and fm["realPerfScanned"] == 250000, fm
    assert fm["pixelCacheBaseCopy"] == 0 and fm["pixelCacheBaseReuse"] == 0 and fm["pixelCacheBaseRelease"] == 0, fm
    assert fm["frameBitmapRecycled"] is True and fm["bufferReleased"] is True, fm
    assert fm["finalPixelCacheCopy"] == 1 and fm["finalPixelCacheReuse"] == 5 and fm["finalPixelCacheRelease"] == 1, fm

    pc = d03["pixelCache"]
    sc = d03["screenshotCache"]
    assert pc["hasBuffer"] is False and pc["generation"] is None, pc
    assert pc["copyCount"] == 1 and pc["reuseCount"] == 5 and pc["releaseCount"] == 1, pc
    assert sc["hasFrame"] is False and sc["frameCount"] == 0, sc
    assert sc["recycledCount"] >= fm["recycledBaseline"] + 1, (sc, fm)

    msgs = [x["message"] for x in d03["recentLogs"]]
    assert any(m.startswith("screenshot cache refresh success: generation=") for m in msgs), msgs
    assert any("demo: frame_flow finished: pass=true" in m for m in msgs), msgs

    step(
        f"真实缓存帧流程：12/12 PASS —— 1264x2800 帧 gen={fr['generation']}；PixelBufferCache 首次 acquire 全量拷贝 1 次"
        f"（{fm['copyMs']}ms，copyCount=1），同 generation 再次 acquire+findColor 5 次均复用同一实例（copyCount 不变，"
        f"reuseCount=5，平均复用 {fm['repeatReuseAvgNs']:.1f}ns）；色块 ({block['left']},{block['top']})-"
        f"({block['right']},{block['bottom']}) 240x140；region={fm['findRegion']} 首命中色块左上角 "
        f"({fm['firstHitX']},{fm['firstHitY']}) score={fm['firstHitScore']}，scannedPixels={fm['firstScanned']}"
        f"（首命中提前结束，elapsed={fm['firstElapsedMs']:.3f}ms）；色块上方 region 不命中返回 null；"
        f"色块内 findAllColors(maxResults=0) 返回全部 {fm['blockAllCount']} 像素（{fm['blockAllElapsedMs']:.3f}ms）；"
        f"maxResults=10 返回首行前 10 个（scanned=10）；越界 region 裁剪后命中且 scanned 正确；"
        f"真实帧 500x500 无命中全扫描 5 次平均 {fm['realPerfAvgMs']:.2f}ms（最佳 {fm['realPerfBestMs']:.2f}ms）< 100ms；"
        f"收尾 invalidate 后旧帧 Bitmap 回收（recycledCount {fm['recycledBaseline']}→{sc['recycledCount']}）、"
        f"PixelBuffer 释放（releaseCount=1）访问抛 IllegalStateException、pixelCache copy=1/reuse=5/release=1 无泄漏"
    )
    shot_status("T23-frame-flow-status.png")

    # ---------- 4. 清理：关闭 T23 测试服务 ----------
    enabled, _, _ = toggle_service(label_normal, False)
    assert comp_normal not in enabled, enabled
    start_demo()
    d04 = pull_state("04-disconnected")
    assert d04["service"]["status"] == "DISCONNECTED", d04["service"]
    assert d04["screenshotCache"]["hasFrame"] is False, d04["screenshotCache"]
    final_enabled = enabled_services()
    assert comp_normal not in final_enabled, final_enabled
    step("清理：关闭 ScriptLite T23 Normal 测试服务，设备无残留 T23 无障碍服务，缓存为空")
    shot_top("T23-disconnected.png")

    print("RESULT: ALL PASS")


if __name__ == "__main__":
    main()
