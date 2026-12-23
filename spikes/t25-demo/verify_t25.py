#!/usr/bin/env python3
"""T25 findImage() 模板匹配产品接入真机验收脚本（HONOR PPG-AN00 / Android 17 API 37 设计）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:t25-demo:assembleDebug
    adb install -r spikes/t25-demo/build/outputs/apk/debug/t25-demo-debug.apk
    python3 spikes/t25-demo/verify_t25.py 2>&1 | tee docs/evidence/T25-真机验收.txt

依赖：adb 可用、设备已安装 :spikes:t25-demo 的 debug APK。
证据输出：docs/evidence/T25-states/*.json、docs/evidence/T25-*.png。

说明：
    - 图像自检（默认 NCC@0.90 命中/绝对坐标、未命中与模板过大、SAD 阈值配置、多模板、region 裁剪与
      异常、stride/padding 与 findColor 坐标语义一致、PixelBufferCache 复用、失败路径可观测、性能）
      不依赖无障碍，启动即执行；
    - 缓存帧流程经系统无障碍设置页开启 ScriptLite T25 Normal 服务，使用真实 takeScreenshot 帧验证
      T21 缓存帧 → PixelBufferCache → ImageMatcher.findImage 不重复全量拷贝；
    - 脚本结束时关闭 T25 测试服务，不修改其他应用的无障碍服务。
"""
import json
import os
import re
import subprocess
import time

PKG = "com.scriptlite.spike.t25"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/t25-demo-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "T25-states")
os.makedirs(STATE_DIR, exist_ok=True)

SERVICES = {
    "normal": ("ScriptLite T25 Normal", f"{PKG}/com.scriptlite.spike.t25.T25Service"),
}

SELF_CHECKS = [
    "default_hit_and_absolute_coords",
    "not_found_and_template_larger",
    "threshold_config_and_sad",
    "multi_templates",
    "region_clip_and_errors",
    "stride_padding_and_coords_with_color",
    "pixel_buffer_cache_reuse",
    "validation_errors_observable",
    "performance_500x500",
]

FLOW_CHECKS = [
    "frame_cache_success",
    "targets_visible",
    "pixelbuffer_acquire_single_copy",
    "find_image_a_default_ncc090",
    "find_image_b_default_ncc090",
    "multi_template_cross_not_found",
    "region_clipped_and_stride_correct",
    "coords_consistent_with_find_color",
    "repeated_find_image_no_recopy",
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
    adb("shell", "am", "start", "-n", f"{PKG}/.T25Activity", "--es", "t25_action", action)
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
    adb("shell", "am", "start", "-n", f"{PKG}/.T25Activity")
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


def rect_area(region):
    left, top, right, bottom = region
    return (right - left) * (bottom - top)


def main():
    print("== T25 findImage() 模板匹配产品接入真机验收 ==")
    print(
        "device:",
        adb("shell", "getprop", "ro.product.manufacturer").strip(),
        adb("shell", "getprop", "ro.product.model").strip(),
        "API",
        adb("shell", "getprop", "ro.build.version.sdk").strip(),
    )
    print("t25 demo apk bytes:", os.path.getsize("spikes/t25-demo/build/outputs/apk/debug/t25-demo-debug.apk"))

    initial_enabled = enabled_services()
    print("initial enabled_accessibility_services:", repr(initial_enabled))
    label_normal, comp_normal = SERVICES["normal"]
    if comp_normal in initial_enabled:
        toggle_service(label_normal, False)
    assert comp_normal not in enabled_services(), "T25 测试服务清理失败"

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
    assert sm["defaultHitX"] == 34 and sm["defaultHitY"] == 22, sm
    assert sm["defaultHitScore"] >= 0.99, sm
    assert sm["nccShiftScore"] >= 0.99, sm
    assert abs(sm["sadLowScore"] - (1.0 - 20.0 / 255.0)) < 0.002, sm
    assert sm["multiTemplateAX"] == 18 and sm["multiTemplateAY"] == 16, sm
    assert sm["multiTemplateBX"] == 92 and sm["multiTemplateBY"] == 58, sm
    assert sm["strideBuffer"] == "width=96 height=72 stride=112", sm
    assert sm["perfNoHitAvgMs"] < 100.0, sm
    assert sm["perfHitAvgMs"] < 100.0, sm
    assert sm["perfHitX"] == 173 and sm["perfHitY"] == 241, sm
    step(
        f"图像自检（未启用无障碍）：9/9 PASS —— 默认 NCC+0.90 命中 (34,22) score={sm['defaultHitScore']:.4f} 与源图绝对坐标；"
        f"未命中/模板大于 region/平坦模板返回 null；亮度 +20 下 NCC 仍命中 score={sm['nccShiftScore']:.4f}、"
        f"SAD 阈值 0.95 不命中 / 0.90 命中 score={sm['sadLowScore']:.4f}（期望 {sm['sadExpectedScore']:.4f}）；"
        f"多模板 A(18,16)/B(92,58) 命中与交叉未命中/模板 C 未命中；region 裁剪/空/越界异常；stride=112 padding 不读取且与 "
        f"findColor 坐标一致；PixelBufferCache copyCount=1/reuse=4；失败路径与 parameterError 可观测；"
        f"500x500 NCC 无命中平均 {sm['perfNoHitAvgMs']:.2f}ms（最佳 {sm['perfNoHitBestMs']:.2f}ms）、"
        f"命中平均 {sm['perfHitAvgMs']:.2f}ms（最佳 {sm['perfHitBestMs']:.2f}ms），均 < 100ms"
    )
    shot_top("T25-self-tests.png")
    shot_status("T25-self-tests-status.png")

    # ---------- 2. 开启 T25 Normal 服务 ----------
    enabled, _, _ = toggle_service(label_normal, True)
    assert comp_normal in enabled, (enabled, comp_normal)
    start_demo()
    d02 = pull_state("02-connected")
    assert d02["service"]["status"] == "CONNECTED" and d02["service"]["connected"] is True, d02["service"]
    assert d02["screenshotCache"]["hasFrame"] is False, d02["screenshotCache"]
    assert d02["flowDone"] is False, d02
    step("开启 T25 Normal 服务：CONNECTED、T21 缓存为空，等待真实截图帧找图流程")
    shot_top("T25-connected.png")

    # ---------- 3. 真实缓存帧 → PixelBuffer → findImage 流程 ----------
    do_action("scroll_top", wait=0.5)
    do_action("frame_flow", wait=3.0)
    d03 = pull_state("03-frame-flow")
    assert d03["flowDone"] is True and d03["flowPass"] is True, d03["flowChecks"]
    print_checks("flow", d03["flowChecks"])
    names = [c["name"] for c in d03["flowChecks"]]
    for expected in FLOW_CHECKS:
        assert expected in names, f"缺少流程检查项 {expected}: {names}"

    fm = d03["flowMetrics"]
    fr = d03["flowFrame"]
    tg = d03["flowTargets"]
    a = tg["a"]
    b = tg["b"]
    assert fr["width"] == 1264 and fr["height"] == 2800, fr
    assert fr["callbackOnMain"] is True, fr
    assert a["width"] == 120 and a["height"] == 90, a
    assert b["width"] == 96 and b["height"] == 72, b
    assert a["left"] >= 0 and a["top"] >= 0 and a["right"] <= fr["width"] and a["bottom"] <= fr["height"], a
    assert b["left"] >= 0 and b["top"] >= 0 and b["right"] <= fr["width"] and b["bottom"] <= fr["height"], b
    assert b["left"] >= a["right"], (a, b)
    assert fm["hitAX"] == a["left"] and fm["hitAY"] == a["top"], (fm, a)
    assert fm["hitBX"] == b["left"] and fm["hitBY"] == b["top"], (fm, b)
    assert fm["hitAScore"] >= 0.90 and fm["hitBScore"] >= 0.90, fm
    assert fm["hitAElapsedMs"] > 0 and fm["hitBElapsedMs"] > 0, fm

    region_a = parse_region(fm["regionA"])
    region_b = parse_region(fm["regionB"])
    assert fm["regionAPixels"] == rect_area(region_a), (fm, region_a)
    assert fm["regionBPixels"] == rect_area(region_b), (fm, region_b)
    # regionA 不包含目标 B，regionB 不包含目标 A
    assert region_a[2] <= b["left"] and region_b[0] >= a["right"], (region_a, region_b, a, b)

    assert fm["crossBInAHit"] is False and fm["crossAInBHit"] is False and fm["templateCInAHit"] is False, fm

    clip1 = parse_region(fm["clipSearched1"])
    clip1_expected = (0, max(0, a["top"] - 20), min(fr["width"], a["right"] + 40), min(fr["height"], a["bottom"] + 40))
    assert clip1 == clip1_expected, (clip1, clip1_expected)
    assert fm["clipSearched1Pixels"] == rect_area(clip1), (fm, clip1)
    clip2 = parse_region(fm["clipSearched2"])
    clip2_expected = (max(0, a["left"] - 20), max(0, a["top"] - 20), fr["width"], min(fr["height"], a["bottom"] + 60))
    assert clip2 == clip2_expected, (clip2, clip2_expected)
    assert fm["clipSearched2Pixels"] == rect_area(clip2), (fm, clip2)

    assert fm["colorAX"] == a["left"] and fm["colorAY"] == a["top"], (fm, a)
    assert fm["colorBX"] == b["left"] and fm["colorBY"] == b["top"], (fm, b)
    assert fm["colorAX"] == fm["hitAX"] and fm["colorAY"] == fm["hitAY"], fm
    assert fm["colorBX"] == fm["hitBX"] and fm["colorBY"] == fm["hitBY"], fm

    assert fm["repeatAcquireCount"] == 5 and fm["repeatCopyDelta"] == 0 and fm["repeatReuseDelta"] == 5, fm
    assert fm["realPerfAvgMs"] < 100.0 and fm["realPerfSearchedPixels"] == 250000, fm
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
        f"真实缓存帧流程：11/11 PASS —— 1264x2800 帧 gen={fr['generation']}；PixelBufferCache 首次 acquire 全量拷贝 1 次"
        f"（{fm['copyMs']}ms，copyCount=1）；模板 prepare 一次耗时 {fm['prepareMs']:.2f}ms（A=120x90, B=96x72, C=40x30）；"
        f"目标 A ({a['left']},{a['top']})-({a['right']},{a['bottom']})：默认 NCC+0.90 在 region={fm['regionA']} 命中 "
        f"({fm['hitAX']},{fm['hitAY']}) score={fm['hitAScore']:.4f} elapsed={fm['hitAElapsedMs']:.3f}ms"
        f"（searchedPixels={fm['regionAPixels']}）；目标 B ({b['left']},{b['top']})-({b['right']},{b['bottom']})：在 region={fm['regionB']} 命中 "
        f"({fm['hitBX']},{fm['hitBY']}) score={fm['hitBScore']:.4f} elapsed={fm['hitBElapsedMs']:.3f}ms；"
        f"多模板交叉未命中（B 在 A 区域 null、A 在 B 区域 null、模板 C 在 A 区域 null）；"
        f"越界 region 裁剪：{fm['clipInput1']}→{fm['clipSearched1']}（searchedPixels={fm['clipSearched1Pixels']}）、"
        f"{fm['clipInput2']}→{fm['clipSearched2']}（searchedPixels={fm['clipSearched2Pixels']}，elapsed={fm['clip2ElapsedMs']:.3f}ms）；"
        f"与 T23 findColor 坐标语义一致：A findColor(#7A1FA2)=({fm['colorAX']},{fm['colorAY']})、B findColor(#1FA27A)=({fm['colorBX']},{fm['colorBY']})；"
        f"同 generation 再次 acquire+findImage 5 次 copyCount 不变、reuseCount +5（平均 acquire {fm['repeatAcquireAvgNs']:.1f}ns、"
        f"findImage {fm['repeatFindAvgMs']:.3f}ms）；真实帧右下角 500x500 无命中 5 次平均 {fm['realPerfAvgMs']:.2f}ms"
        f"（最佳 {fm['realPerfBestMs']:.2f}ms）< 100ms，searchedPixels=250000；收尾 invalidate 后旧帧 Bitmap 回收"
        f"（recycledCount {fm['recycledBaseline']}→{sc['recycledCount']}）、PixelBuffer 释放且 findImage 抛 IllegalStateException、"
        f"pixelCache copy=1/reuse=5/release=1 无泄漏"
    )
    shot_status("T25-frame-flow-status.png")

    # ---------- 4. 清理：关闭 T25 测试服务 ----------
    enabled, _, _ = toggle_service(label_normal, False)
    assert comp_normal not in enabled, enabled
    start_demo()
    d04 = pull_state("04-disconnected")
    assert d04["service"]["status"] == "DISCONNECTED", d04["service"]
    assert d04["screenshotCache"]["hasFrame"] is False, d04["screenshotCache"]
    final_enabled = enabled_services()
    assert comp_normal not in final_enabled, final_enabled
    step("清理：关闭 ScriptLite T25 Normal 测试服务，设备无残留 T25 无障碍服务，缓存为空")
    shot_top("T25-disconnected.png")

    print("RESULT: ALL PASS")


if __name__ == "__main__":
    main()
