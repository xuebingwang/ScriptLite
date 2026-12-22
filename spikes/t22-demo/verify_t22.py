#!/usr/bin/env python3
"""T22 图像转换与像素访问层真机验收脚本（HONOR PPG-AN00 / Android 17 API 37 设计）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:t22-demo:assembleDebug
    adb install -r spikes/t22-demo/build/outputs/apk/debug/t22-demo-debug.apk
    python3 spikes/t22-demo/verify_t22.py 2>&1 | tee docs/evidence/T22-真机验收.txt

依赖：adb 可用、设备已安装 :spikes:t22-demo 的 debug APK。
证据输出：docs/evidence/T22-states/*.json、docs/evidence/T22-*.png。

说明：
    - 图像自检（Rgba / Bitmap↔PixelBuffer / 通道与 alpha / stride / 区域边界 / 灰度一致性 /
      模板匹配 PixelBuffer 重载 / PixelBufferCache）不依赖无障碍，启动即执行；
    - 缓存帧流程经系统无障碍设置页开启 ScriptLite T22 Normal 服务，使用真实 takeScreenshot
      帧验证 T21 缓存帧 → PixelBufferCache 的借用/复用/释放与无悬空语义；
    - 脚本结束时关闭 T22 测试服务，不修改其他应用的无障碍服务。
"""
import json
import os
import re
import subprocess
import time

PKG = "com.scriptlite.spike.t22"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/t22-demo-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "T22-states")
os.makedirs(STATE_DIR, exist_ok=True)

SERVICES = {
    "normal": ("ScriptLite T22 Normal", f"{PKG}/com.scriptlite.spike.t22.T22Service"),
}


def adb(*args):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    return r.stdout


def tap(x, y, wait=0.7):
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(wait)


def do_action(action, wait=0.8):
    """通过 intent extra 触发 demo 动作（launchMode=singleTask → onNewIntent）。"""
    adb("shell", "am", "start", "-n", f"{PKG}/.T22Activity", "--es", "t22_action", action)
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
    adb("shell", "am", "start", "-n", f"{PKG}/.T22Activity")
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


def main():
    print("== T22 图像转换与像素访问层真机验收 ==")
    print(
        "device:",
        adb("shell", "getprop", "ro.product.manufacturer").strip(),
        adb("shell", "getprop", "ro.product.model").strip(),
        "API",
        adb("shell", "getprop", "ro.build.version.sdk").strip(),
    )
    print("t22 demo apk bytes:", os.path.getsize("spikes/t22-demo/build/outputs/apk/debug/t22-demo-debug.apk"))

    initial_enabled = enabled_services()
    print("initial enabled_accessibility_services:", repr(initial_enabled))
    label_normal, comp_normal = SERVICES["normal"]
    if comp_normal in initial_enabled:
        toggle_service(label_normal, False)
    assert comp_normal not in enabled_services(), "T22 测试服务清理失败"

    adb("shell", "am", "force-stop", PKG)
    adb("shell", "pm", "clear", PKG)
    start_demo()

    # ---------- 1. 图像自检（不依赖无障碍） ----------
    d01 = pull_state("01-self-tests")
    assert d01["selfTestsDone"] is True and d01["selfTestsPass"] is True, d01["selfTests"]
    print_checks("self", d01["selfTests"])
    names = [c["name"] for c in d01["selfTests"]]
    for expected in (
        "rgba_argb_roundtrip",
        "bitmap_pixelbuffer_channels_alpha",
        "from_pixels_wrap_stride",
        "region_read_boundaries",
        "gray_consistency",
        "template_matcher_pixelbuffer_boundary",
        "pixel_buffer_cache_selfcheck",
    ):
        assert expected in names, f"缺少自检项 {expected}: {names}"
    assert d01["service"]["connected"] is False and d01["service"]["status"] == "DISCONNECTED", d01["service"]
    pc01 = d01["pixelCache"]
    assert pc01["hasBuffer"] is False and pc01["copyCount"] == 0 and pc01["releaseCount"] == 0, pc01
    step(
        "图像自检（未启用无障碍）：7/7 PASS —— Rgba↔ARGB 往返与越界、Bitmap↔PixelBuffer 尺寸/4 通道/alpha/"
        "半透明/源回收后仍可读/release 后拒绝访问、fromPixels 拷贝 vs wrap 借用/stride 行尾 padding/"
        "crop/getPixels、区域自动裁剪与边界异常、灰度整图与区域同 GrayImages.fromBitmap 逐像素一致、"
        "GrayImage↔PixelBuffer 往返、模板匹配 PixelBuffer 重载与 Bitmap 结果一致、PixelBufferCache 复用/换代/失效"
    )
    shot_top("T22-self-tests.png")
    shot_status("T22-self-tests-status.png")

    # ---------- 2. 开启 T22 Normal 服务 ----------
    enabled, _, _ = toggle_service(label_normal, True)
    assert comp_normal in enabled, (enabled, comp_normal)
    start_demo()
    d02 = pull_state("02-connected")
    assert d02["service"]["status"] == "CONNECTED" and d02["service"]["connected"] is True, d02["service"]
    assert d02["screenshotCache"]["hasFrame"] is False, d02["screenshotCache"]
    assert d02["flowDone"] is False, d02
    step("开启 T22 Normal 服务：CONNECTED、T21 缓存为空，等待真实截图帧流程")
    shot_top("T22-connected.png")

    # ---------- 3. 真实缓存帧 → PixelBuffer 复用/回收流程 ----------
    do_action("frame_flow", wait=2.8)
    d03 = pull_state("03-frame-flow")
    assert d03["flowDone"] is True and d03["flowPass"] is True, d03["flowChecks"]
    print_checks("flow", d03["flowChecks"])
    names = [c["name"] for c in d03["flowChecks"]]
    for expected in (
        "frame1_cache_success",
        "pixelbuffer_acquire_first",
        "pixelbuffer_matches_frame_bitmap",
        "pixelbuffer_reuse_same_generation",
        "pixel_access_speed",
        "gray_full_frame_consistency",
        "region_crop_matches_frame",
        "region_gray_consistency",
        "frame_bitmap_valid_before_invalidate",
        "frame_bitmap_recycled_after_cache_invalidate",
        "pixelbuffer_alive_after_frame_recycle",
        "pixelbuffer_released_by_pixel_cache_invalidate",
        "frame2_cache_success",
        "pixelbuffer_acquire_second_frame",
        "pixelbuffer_reuse_second_generation",
        "flow_cleanup_releases_pixelbuffer",
        "frame2_bitmap_recycled_after_callback",
    ):
        assert expected in names, f"缺少流程检查项 {expected}: {names}"

    fm = d03["flowMetrics"]
    f1 = d03["flowFrame1"]
    f2 = d03["flowFrame2"]
    assert f1["width"] == 1264 and f1["height"] == 2800, f1
    assert f2["width"] == 1264 and f2["height"] == 2800, f2
    assert f2["generation"] == f1["generation"] + 1, (f1, f2)
    assert fm["firstGeneration"] == f1["generation"] and fm["secondGeneration"] == f2["generation"], fm
    assert fm["pixelCacheBaseCopy"] == 0 and fm["pixelCacheBaseReuse"] == 0 and fm["pixelCacheBaseRelease"] == 0, fm
    assert fm["samplesCompared"] == 4, fm
    assert fm["firstFrameBitmapRecycled"] is True, fm
    assert fm["firstBufferAliveAfterFrameRecycle"] is True, fm
    assert fm["firstBufferReleased"] is True, fm
    assert fm["firstBufferAccessFailedAfterRelease"] is True, fm
    assert fm["secondFrameBitmapRecycled"] is True, fm
    assert fm["secondBufferReleased"] is True, fm
    assert fm["finalRecycledCount"] >= fm["recycledBaseline"] + 2, fm

    pc = d03["pixelCache"]
    sc = d03["screenshotCache"]
    assert pc["hasBuffer"] is False and pc["generation"] is None, pc
    assert pc["copyCount"] == 2, pc
    assert pc["reuseCount"] == 2, pc
    assert pc["releaseCount"] == 2, pc
    assert sc["hasFrame"] is False and sc["frameCount"] == 0, sc
    assert sc["recycledCount"] == fm["finalRecycledCount"], (sc, fm)

    msgs = [x["message"] for x in d03["recentLogs"]]
    assert any(m.startswith("screenshot cache refresh success: generation=") for m in msgs), msgs
    assert any("screenshot cache invalidated: reason=t22_after_frame" in m for m in msgs), msgs
    assert any("screenshot cache invalidated: reason=t22_flow_end" in m for m in msgs), msgs
    assert any("demo: frame_flow finished: pass=true" in m for m in msgs), msgs

    step(
        f"真实缓存帧流程：17/17 PASS —— 1264x2800 帧 gen={f1['generation']}→gen={f2['generation']}；"
        f"同一 generation 二次 acquire 复用同一实例（copyCount={pc['copyCount']} 每帧仅 1 次全量拷贝，"
        f"reuseCount={pc['reuseCount']}，首帧拷贝 {fm['firstCopyMs']}ms、复用 {fm['firstReuseNs']}ns、"
        f"单像素读取约 {fm['firstAccessNs'] / 10000.0:.1f}ns）；抽样 {fm['samplesCompared']} 坐标与 "
        f"frame.bitmap.getPixel 一致；整帧灰度与 GrayImages.fromBitmap 一致（{fm['grayFullMs']}ms）；"
        f"region {fm['region']} 裁剪与灰度同 Bitmap 一致（{fm['regionCropMs']}ms/{fm['regionGrayMs']}ms）；"
        f"invalidate 后缓存帧 Bitmap 回收但 PixelBuffer 仍可读（无悬空）；pixelCache.invalidate 后旧 buffer 释放；"
        f"两帧结束后 T21 缓存清空（recycledCount={sc['recycledCount']}），pixelCache copy={pc['copyCount']}/"
        f"reuse={pc['reuseCount']}/release={pc['releaseCount']} 无泄漏"
    )
    shot_status("T22-frame-flow-status.png")

    # ---------- 4. 清理：关闭 T22 测试服务 ----------
    enabled, _, _ = toggle_service(label_normal, False)
    assert comp_normal not in enabled, enabled
    start_demo()
    d04 = pull_state("04-disconnected")
    assert d04["service"]["status"] == "DISCONNECTED", d04["service"]
    assert d04["screenshotCache"]["hasFrame"] is False, d04["screenshotCache"]
    final_enabled = enabled_services()
    assert comp_normal not in final_enabled, final_enabled
    step("清理：关闭 ScriptLite T22 Normal 测试服务，设备无残留 T22 无障碍服务，缓存为空")
    shot_top("T22-disconnected.png")

    print("RESULT: ALL PASS")


if __name__ == "__main__":
    main()
