#!/usr/bin/env python3
"""T21 截图缓存与频率限制真机验收脚本（HONOR PPG-AN00 / Android 17 API 37 设计）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:t21-demo:assembleDebug
    adb install -r spikes/t21-demo/build/outputs/apk/debug/t21-demo-debug.apk
    python3 spikes/t21-demo/verify_t21.py 2>&1 | tee docs/evidence/T21-真机验收.txt

依赖：adb 可用、设备已安装 :spikes:t21-demo 的 debug APK。
证据输出：docs/evidence/T21-states/*.json、docs/evidence/T21-*.png。

说明：
    - 脚本通过系统无障碍设置页开关 ScriptLite T21 Normal 服务（模拟真实用户操作）；
    - 命中/TTL/合并/节流等对时序敏感的动作在 demo 内部完成，不依赖 adb 操作耗时；
    - 脚本结束时关闭 T21 测试服务，不修改其他应用的无障碍服务。
"""
import json
import os
import re
import subprocess
import time

PKG = "com.scriptlite.spike.t21"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/t21-demo-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "T21-states")
os.makedirs(STATE_DIR, exist_ok=True)

SERVICES = {
    "normal": ("ScriptLite T21 Normal", f"{PKG}/com.scriptlite.spike.t21.T21Service"),
}


def adb(*args):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    return r.stdout


def tap(x, y, wait=0.7):
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(wait)


def do_action(action, wait=0.8):
    """通过 intent extra 触发 demo 动作（launchMode=singleTask → onNewIntent）。"""
    adb("shell", "am", "start", "-n", f"{PKG}/.T21Activity", "--es", "t21_action", action)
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
    """滚动到 demo 底部状态区截图，再滚回顶部（不触发任何缓存动作）。"""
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
    adb("shell", "am", "start", "-n", f"{PKG}/.T21Activity")
    time.sleep(1.3)


def log_messages(d):
    return [x["message"] for x in d["recentLogs"]]


def step(message):
    print(f"[PASS] {message}")


def summarize(tag, d):
    c = d["cache"]
    last = d.get("lastOutcome")
    last_desc = (
        f"{last['tag']}:{'OK/' + str(last['source']) if last['success'] else last['code']}"
        if last
        else "none"
    )
    print(
        f"[state {tag}] status={d['status']} connected={d['connected']} "
        f"cache(frames={c['frameCount']},has={c['hasFrame']},fresh={c['hasFreshFrame']},gen={c['generation']},"
        f"hit={c['hitCount']},miss={c['missCount']},expired={c['expiredCount']},inv={c['invalidateCount']},"
        f"ok={c['refreshSuccessCount']},fail={c['refreshFailureCount']},coal={c['coalescedCount']},"
        f"stale={c['staleFallbackCount']},evict={c['evictedCount']},recycled={c['recycledCount']},"
        f"inFlight={c['inFlight']}) lastOutcome={last_desc} "
        f"serviceCalls={d['faultInjection']['serviceCalls']} logs={len(d['recentLogs'])}"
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


def assert_frame(o, tag, source, generation=None, stale=False):
    assert o["tag"] == tag, o
    assert o["success"] is True, o
    assert o["source"] == source, o
    assert o["stale"] is stale, o
    assert o["code"] is None and o["message"] is None and o["platformErrorCode"] is None, o
    assert o["width"] == 1264 and o["height"] == 2800, o
    assert o["callbackOnMain"] is True, o
    if generation is not None:
        assert o["generation"] == generation, o


def assert_failure(o, tag, code, platform=None):
    assert o["tag"] == tag, o
    assert o["success"] is False, o
    assert o["source"] is None and o["stale"] is False, o
    assert o["code"] == code, o
    assert o["platformErrorCode"] == platform, o
    assert o["callbackOnMain"] is True, o


def main():
    print("== T21 截图缓存与频率限制真机验收 ==")
    print(
        "device:",
        adb("shell", "getprop", "ro.product.manufacturer").strip(),
        adb("shell", "getprop", "ro.product.model").strip(),
        "API",
        adb("shell", "getprop", "ro.build.version.sdk").strip(),
    )
    print("t21 demo apk bytes:", os.path.getsize("spikes/t21-demo/build/outputs/apk/debug/t21-demo-debug.apk"))

    initial_enabled = enabled_services()
    print("initial enabled_accessibility_services:", repr(initial_enabled))
    for key_name, (label, component) in SERVICES.items():
        if component in initial_enabled:
            toggle_service(label, False)
    assert not any(comp in enabled_services() for _, comp in SERVICES.values()), "T21 测试服务清理失败"

    adb("shell", "am", "force-stop", PKG)
    adb("shell", "pm", "clear", PKG)
    start_demo()

    # ---------- 1. 初始未连接 / 缓存空 ----------
    d01 = pull_state("01-disconnected")
    assert d01["status"] == "DISCONNECTED" and d01["connected"] is False, d01
    c01 = d01["cache"]
    assert c01["hasFrame"] is False and c01["frameCount"] == 0, c01
    assert c01["hitCount"] == 0 and c01["missCount"] == 0 and c01["invalidateCount"] == 0, c01
    assert c01["refreshSuccessCount"] == 0 and c01["refreshFailureCount"] == 0, c01
    assert c01["generation"] == 0 and d01["lastOutcome"] is None, d01
    assert d01["faultInjection"]["serviceCalls"] == 0, d01["faultInjection"]
    step("初始未连接：DISCONNECTED、缓存空、无命中/失效/刷新计数、serviceCalls=0")

    # ---------- 2. 开启 T21 Normal 服务 ----------
    label_normal, comp_normal = SERVICES["normal"]
    enabled, _, _ = toggle_service(label_normal, True)
    assert comp_normal in enabled, (enabled, comp_normal)
    start_demo()
    d02 = pull_state("02-connected")
    assert d02["status"] == "CONNECTED" and d02["connected"] is True, d02["status"]
    assert d02["config"]["canTakeScreenshot"] is True and d02["configWarnings"] == [], d02["config"]
    assert d02["cache"]["hasFrame"] is False and d02["cache"]["frameCount"] == 0, d02["cache"]
    assert d02["faultInjection"]["serviceCalls"] == 0, d02["faultInjection"]
    step("开启服务：CONNECTED、正式配置校验通过、缓存空、尚未触发系统截图")
    shot_top("T21-connected.png")
    shot_status("T21-connected-status.png")

    # ---------- 3. 缓存命中不触发系统截图 ----------
    base = d02
    do_action("cache_hit_flow", wait=1.6)
    d03 = pull_state("03-cache-hit-flow")
    r, h = outcome_tail(d03, 2)
    assert_frame(r, "flow_refresh", "REFRESH", generation=base["cache"]["generation"] + 1)
    assert_frame(h, "flow_hit", "HIT", generation=r["generation"])
    assert h["capturedAtElapsedMs"] == r["capturedAtElapsedMs"], (h, r)
    assert h["ageMs"] < 400 and h["elapsedMs"] < 300, h
    c = d03["cache"]
    assert c["hitCount"] == base["cache"]["hitCount"] + 1, c
    assert c["missCount"] == base["cache"]["missCount"] + 1, c
    assert c["refreshSuccessCount"] == base["cache"]["refreshSuccessCount"] + 1, c
    assert c["frameCount"] == 1 and c["hasFrame"] is True, c
    assert d03["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"] + 1, d03["faultInjection"]
    assert d03["screenshot"]["successCount"] == base["screenshot"]["successCount"] + 1, d03["screenshot"]
    msgs = log_messages(d03)
    assert any(m.startswith("screenshot cache hit: generation=") for m in msgs), msgs
    assert any(m.startswith("screenshot cache refresh success: generation=") and "waiters=1" in m for m in msgs), msgs
    assert any("demo: flow_hit frame: source=HIT" in m for m in msgs), msgs
    step(
        f"缓存命中不触发系统截图：flow_refresh=REFRESH(gen={r['generation']})，"
        f"flow_hit=HIT(gen={h['generation']}, age={h['ageMs']}ms, elapsed={h['elapsedMs']}ms)，"
        "serviceCalls 仅 +1，T20 successCount 仅 +1"
    )
    shot_status("T21-cache-hit-status.png")

    # ---------- 4. TTL 过期后重新截图 ----------
    base = d03
    do_action("cache_ttl_flow", wait=1.9)
    d04 = pull_state("04-ttl-expired")
    t1, t2 = outcome_tail(d04, 2)
    assert_frame(t1, "ttl_1", "REFRESH", generation=base["cache"]["generation"] + 1)
    assert_frame(t2, "ttl_2", "REFRESH", generation=t1["generation"] + 1)
    assert t2["capturedAtElapsedMs"] > t1["capturedAtElapsedMs"], (t1, t2)
    assert t2["ageMs"] < 400, t2
    c = d04["cache"]
    assert c["expiredCount"] == base["cache"]["expiredCount"] + 1, c
    assert c["missCount"] == base["cache"]["missCount"] + 2, c
    assert c["refreshSuccessCount"] == base["cache"]["refreshSuccessCount"] + 2, c
    assert c["invalidateCount"] == base["cache"]["invalidateCount"] + 1, c
    assert c["evictedCount"] == base["cache"]["evictedCount"] + 1, c
    assert c["recycledCount"] == base["cache"]["recycledCount"] + 2, c
    assert c["frameCount"] == 1 and c["hasFrame"] is True, c
    assert d04["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"] + 2, d04["faultInjection"]
    msgs = log_messages(d04)
    assert any("expired=true" in m and "coalesced=false" in m for m in msgs), msgs
    assert sum(1 for m in msgs if m.startswith("screenshot cache refresh success:")) >= 2, msgs
    step(
        f"TTL 过期后重新截图：ttl_1=REFRESH(gen={t1['generation']}) → 等待 {d04['cache']['ttlMs']}+120ms → "
        f"ttl_2=REFRESH(gen={t2['generation']})，expiredCount+1，旧帧回收（recycledCount+2, evictedCount+1），serviceCalls+2"
    )
    shot_status("T21-ttl-refresh-status.png")

    # ---------- 5. 显式失效 ----------
    base = d04
    do_action("cache_invalidate", wait=0.9)
    d05 = pull_state("05-invalidated")
    c = d05["cache"]
    assert c["hasFrame"] is False and c["frameCount"] == 0, c
    assert c["invalidateCount"] == base["cache"]["invalidateCount"] + 1, c
    assert c["recycledCount"] == base["cache"]["recycledCount"] + 1, c
    assert c["lastInvalidateReason"] == "manual", c
    assert c["generation"] == base["cache"]["generation"], c
    assert c["refreshSuccessCount"] == base["cache"]["refreshSuccessCount"], c
    assert d05["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"], d05["faultInjection"]
    assert any(
        "screenshot cache invalidated: reason=manual frames=1 recycled=1" in m for m in log_messages(d05)
    ), log_messages(d05)
    step(
        "显式失效：invalidate('manual') 立即清空并回收帧（hasFrame=false, frameCount=0, "
        "recycledCount+1, invalidateCount+1），不调用系统"
    )
    shot_status("T21-invalidated-status.png")

    base = d05
    do_action("cache_get", wait=1.3)
    d06 = pull_state("06-get-after-invalidate")
    o = d06["lastOutcome"]
    assert_frame(o, "get", "REFRESH", generation=base["cache"]["generation"] + 1)
    c = d06["cache"]
    assert c["hasFrame"] is True and c["frameCount"] == 1, c
    assert c["missCount"] == base["cache"]["missCount"] + 1, c
    assert c["hitCount"] == base["cache"]["hitCount"], c
    assert c["refreshSuccessCount"] == base["cache"]["refreshSuccessCount"] + 1, c
    assert d06["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"] + 1, d06["faultInjection"]
    msgs = log_messages(d06)
    assert any("coalesced=false" in m and "expired=false" in m for m in msgs), msgs
    step(
        f"失效后下一次获取：miss 并重新截图（get=REFRESH, gen={o['generation']}），"
        "serviceCalls+1，缓存重新填充"
    )

    # ---------- 6. 并发请求合并（只触发一次系统截图） ----------
    base = d06
    do_action("cache_burst_flow", wait=1.8)
    d07 = pull_state("07-burst-coalesced")
    b1, b2, b3 = outcome_tail(d07, 3)
    g = base["cache"]["generation"] + 1
    assert_frame(b1, "burst_1", "REFRESH", generation=g)
    assert_frame(b2, "burst_2", "COALESCED", generation=g)
    assert_frame(b3, "burst_3", "COALESCED", generation=g)
    assert b1["capturedAtElapsedMs"] == b2["capturedAtElapsedMs"] == b3["capturedAtElapsedMs"], (b1, b2, b3)
    c = d07["cache"]
    assert c["coalescedCount"] == base["cache"]["coalescedCount"] + 2, c
    assert c["refreshSuccessCount"] == base["cache"]["refreshSuccessCount"] + 1, c
    assert c["missCount"] == base["cache"]["missCount"] + 3, c
    assert c["hitCount"] == base["cache"]["hitCount"], c
    assert c["invalidateCount"] == base["cache"]["invalidateCount"] + 1, c
    assert c["recycledCount"] == base["cache"]["recycledCount"] + 1, c
    assert d07["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"] + 1, d07["faultInjection"]
    assert d07["screenshot"]["successCount"] == base["screenshot"]["successCount"] + 1, d07["screenshot"]
    msgs = log_messages(d07)
    assert any("waiters=3" in m and m.startswith("screenshot cache refresh success:") for m in msgs), msgs
    assert sum(1 for m in msgs if m.startswith("screenshot cache miss:") and "coalesced=true" in m) >= 2, msgs
    step(
        f"并发请求合并：3 个同时 forceRefresh 仅 1 次系统截图（serviceCalls+1），"
        f"burst_1=REFRESH、burst_2/3=COALESCED，同 generation={g}、同 capturedAt，coalescedCount+2"
    )
    shot_status("T21-burst-status.png")

    # ---------- 7. 频率限制下请求排队（T20 350ms 节流） ----------
    base = d07
    do_action("cache_force_twice_flow", wait=1.9)
    d08 = pull_state("08-throttle-queue")
    s1, s2 = outcome_tail(d08, 2)
    assert_frame(s1, "seq_1", "REFRESH", generation=base["cache"]["generation"] + 1)
    assert_frame(s2, "seq_2", "REFRESH", generation=s1["generation"] + 1)
    assert s2["elapsedMs"] >= 250, ("第二次强制刷新应等待 T20 350ms 节流队列", s2)
    assert s2["capturedAtElapsedMs"] > s1["capturedAtElapsedMs"], (s1, s2)
    c = d08["cache"]
    assert c["coalescedCount"] == base["cache"]["coalescedCount"], c
    assert c["refreshSuccessCount"] == base["cache"]["refreshSuccessCount"] + 2, c
    assert c["invalidateCount"] == base["cache"]["invalidateCount"] + 1, c
    assert c["recycledCount"] == base["cache"]["recycledCount"] + 2, c
    assert c["frameCount"] == 1 and c["hasFrame"] is True, c
    assert d08["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"] + 2, d08["faultInjection"]
    msgs = log_messages(d08)
    assert not any("errorCode=3" in m for m in msgs), "不应触发平台限频 errorCode=3"
    assert sum(1 for m in msgs if m.startswith("screenshot cache refresh success:")) >= 2, msgs
    step(
        f"频率限制下排队：连续两次 forceRefresh 均成功（seq_1={s1['elapsedMs']}ms / seq_2={s2['elapsedMs']}ms），"
        "第二次经 T20 350ms 节流队列等待，serviceCalls+2，无平台限频 errorCode=3，缓存层未另设限频"
    )
    shot_status("T21-throttle-status.png")

    # ---------- 8. 容量策略：capacity=2 淘汰 + 缩容回 1 ----------
    base = d08
    do_action("cache_capacity_flow", wait=3.0)
    d09 = pull_state("09-capacity-2")
    cap1, cap2, cap3 = outcome_tail(d09, 3)
    assert_frame(cap1, "cap_1", "REFRESH", generation=base["cache"]["generation"] + 1)
    assert_frame(cap2, "cap_2", "REFRESH", generation=cap1["generation"] + 1)
    assert_frame(cap3, "cap_3", "REFRESH", generation=cap2["generation"] + 1)
    assert cap2["elapsedMs"] >= 250 and cap3["elapsedMs"] >= 250, (cap2, cap3)
    c = d09["cache"]
    assert c["capacity"] == 2 and c["frameCount"] == 2 and c["hasFrame"] is True, c
    assert c["evictedCount"] == base["cache"]["evictedCount"] + 1, c
    assert c["recycledCount"] == base["cache"]["recycledCount"] + 2, c
    assert c["refreshSuccessCount"] == base["cache"]["refreshSuccessCount"] + 3, c
    assert c["invalidateCount"] == base["cache"]["invalidateCount"] + 1, c
    assert d09["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"] + 3, d09["faultInjection"]
    msgs = log_messages(d09)
    assert any("screenshot cache configured: ttlMs=400 capacity=2" in m for m in msgs), msgs
    assert any(
        m.startswith("screenshot cache refresh success: generation=10") and "evicted=1" in m for m in msgs
    ), msgs
    step(
        f"容量策略：capacity=2 下连续 3 次强制刷新（{cap2['elapsedMs']}ms / {cap3['elapsedMs']}ms 经节流），"
        "仅保留最近 2 帧（frameCount=2），最旧帧淘汰回收（evictedCount+1, recycledCount+2）"
    )
    shot_status("T21-capacity-status.png")

    base = d09
    do_action("cache_capacity_default", wait=0.9)
    d10 = pull_state("10-capacity-1")
    c = d10["cache"]
    assert c["capacity"] == 1 and c["frameCount"] == 1 and c["hasFrame"] is True, c
    assert c["evictedCount"] == base["cache"]["evictedCount"] + 1, c
    assert c["recycledCount"] == base["cache"]["recycledCount"] + 1, c
    assert d10["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"], d10["faultInjection"]
    assert any(
        "screenshot cache configured: ttlMs=400 capacity=1 evicted=1" in m for m in log_messages(d10)
    ), log_messages(d10)
    step(
        "缩容淘汰：capacity 2→1 立即淘汰最旧帧并回收（frameCount=1, evictedCount+1, "
        "recycledCount+1），不调用系统"
    )

    # ---------- 9. 刷新失败回退旧帧（stale fallback） ----------
    base = d10
    do_action("cache_fallback_flow", wait=2.2)
    d11 = pull_state("11-stale-fallback")
    fb_base, fb_fail, fb_recover = outcome_tail(d11, 3)
    assert_frame(fb_base, "fb_base", "REFRESH", generation=base["cache"]["generation"] + 1)
    assert_frame(fb_fail, "fb_fail", "STALE_FALLBACK", generation=fb_base["generation"], stale=True)
    assert fb_fail["capturedAtElapsedMs"] == fb_base["capturedAtElapsedMs"], (fb_fail, fb_base)
    assert fb_fail["refreshErrorCode"] == "SCREENSHOT_FAILED", fb_fail
    assert fb_fail["refreshPlatformErrorCode"] == 6, fb_fail
    assert "安全窗口" in fb_fail["refreshErrorMessage"], fb_fail
    assert_frame(fb_recover, "fb_recover", "REFRESH", generation=fb_base["generation"] + 1)
    assert fb_recover["refreshErrorCode"] is None and fb_recover["refreshPlatformErrorCode"] is None, fb_recover
    assert fb_recover["capturedAtElapsedMs"] > fb_base["capturedAtElapsedMs"], (fb_recover, fb_base)
    c = d11["cache"]
    assert c["staleFallbackCount"] == base["cache"]["staleFallbackCount"] + 1, c
    assert c["refreshFailureCount"] == base["cache"]["refreshFailureCount"] + 1, c
    assert c["refreshSuccessCount"] == base["cache"]["refreshSuccessCount"] + 2, c
    assert c["invalidateCount"] == base["cache"]["invalidateCount"] + 1, c
    assert c["recycledCount"] == base["cache"]["recycledCount"] + 2, c
    assert c["evictedCount"] == base["cache"]["evictedCount"] + 1, c
    assert c["hasFrame"] is True and c["frameCount"] == 1, c
    assert c["lastRefreshError"] is None, c
    assert d11["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"] + 3, d11["faultInjection"]
    assert d11["screenshot"]["successCount"] == base["screenshot"]["successCount"] + 2, d11["screenshot"]
    assert d11["screenshot"]["failureCount"] == base["screenshot"]["failureCount"] + 1, d11["screenshot"]
    assert d11["screenshot"]["consecutiveFailures"] == 0, d11["screenshot"]
    assert d11["screenshot"]["circuitOpenUntilElapsedMs"] is None, d11["screenshot"]
    assert d11["lastError"] is None, d11["lastError"]
    msgs = log_messages(d11)
    assert any("staleFallback=true" in m and "code=SCREENSHOT_FAILED" in m and "platformErrorCode=6" in m for m in msgs), msgs
    assert any("demo: fb_fail frame: source=STALE_FALLBACK stale=true" in m for m in msgs), msgs
    assert any("screenshot failed: code=SCREENSHOT_FAILED errorCode=6" in m for m in msgs), msgs
    assert any(m.startswith("screenshot cache refresh success:") for m in msgs), msgs
    step(
        f"失败回退：fb_base 缓存 gen={fb_base['generation']} 后 onFailure(6)，fb_fail 返回旧帧"
        f"（STALE_FALLBACK, stale=true, gen={fb_fail['generation']}, refreshError=SCREENSHOT_FAILED/6），"
        "staleFallbackCount+1、refreshFailureCount+1；关闭失败后 fb_recover 重新截图成功并替换旧帧"
    )
    shot_status("T21-stale-fallback-status.png")

    # ---------- 10. 频率限制下拒绝：T20 连续失败熔断/冷却期 ----------
    base = d11
    do_action("cache_circuit_flow", wait=2.4)
    d12 = pull_state("12-circuit-rejected")
    c1, c2, c3, c4 = outcome_tail(d12, 4)
    for o in (c1, c2, c3):
        assert_failure(o, o["tag"], "SCREENSHOT_FAILED", 6)
        assert "errorCode=6" in o["message"] and "安全窗口" in o["message"], o
    assert_failure(c4, "circuit_4", "SCREENSHOT_FAILED", None)
    assert "冷却期" in c4["message"] and "连续截图失败 3 次" in c4["message"], c4
    c = d12["cache"]
    assert c["hasFrame"] is False and c["frameCount"] == 0, c
    assert c["staleFallbackCount"] == base["cache"]["staleFallbackCount"], c
    assert c["refreshFailureCount"] == base["cache"]["refreshFailureCount"] + 4, c
    assert c["refreshSuccessCount"] == base["cache"]["refreshSuccessCount"], c
    assert c["invalidateCount"] == base["cache"]["invalidateCount"] + 1, c
    assert c["recycledCount"] == base["cache"]["recycledCount"] + 1, c
    assert c["evictedCount"] == base["cache"]["evictedCount"], c
    assert c["generation"] == base["cache"]["generation"], c
    assert c["missCount"] == base["cache"]["missCount"] + 4, c
    assert c["lastInvalidateReason"] == "circuit_flow_start", c
    assert c["lastRefreshError"]["code"] == "SCREENSHOT_FAILED", c
    assert c["lastRefreshPlatformErrorCode"] is None, c
    assert d12["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"] + 3, d12["faultInjection"]
    assert d12["screenshot"]["failureCount"] == base["screenshot"]["failureCount"] + 4, d12["screenshot"]
    assert d12["screenshot"]["consecutiveFailures"] == 3, d12["screenshot"]
    assert d12["screenshot"]["circuitOpenUntilElapsedMs"] is not None, d12["screenshot"]
    assert d12["lastError"]["code"] == "SCREENSHOT_FAILED" and "冷却期" in d12["lastError"]["message"], d12["lastError"]
    msgs = log_messages(d12)
    assert any("screenshot circuit opened: consecutiveFailures=3" in m for m in msgs), msgs
    assert any("screenshot rejected: code=SCREENSHOT_FAILED circuitOpen" in m for m in msgs), msgs
    assert any("screenshot cache refresh failed: code=SCREENSHOT_FAILED platformErrorCode=none staleFallback=false" in m for m in msgs), msgs
    assert any("demo: circuit_4 failed: code=SCREENSHOT_FAILED" in m for m in msgs), msgs
    step(
        "频率限制下拒绝（熔断冷却）：无旧帧时 3 次 onFailure(6) 连续失败（serviceCalls+3）→ 第 4 次"
        f"在冷却期被 T20 直接拒绝为 SCREENSHOT_FAILED（不调用系统，platformErrorCode=None，耗时 {c4['elapsedMs']}ms），"
        "缓存无旧帧不回退（Failure），refreshFailureCount+4、staleFallbackCount 不变"
    )
    shot_status("T21-circuit-status.png")

    do_action("fail_off", wait=0.5)
    time.sleep(4.4)
    base = d12
    do_action("cache_get", wait=1.3)
    d13 = pull_state("13-recovered")
    o = d13["lastOutcome"]
    assert_frame(o, "get", "REFRESH", generation=base["cache"]["generation"] + 1)
    c = d13["cache"]
    assert c["hasFrame"] is True and c["frameCount"] == 1, c
    assert c["refreshSuccessCount"] == base["cache"]["refreshSuccessCount"] + 1, c
    assert c["refreshFailureCount"] == base["cache"]["refreshFailureCount"], c
    assert c["staleFallbackCount"] == base["cache"]["staleFallbackCount"], c
    assert c["evictedCount"] == base["cache"]["evictedCount"], c
    assert c["missCount"] == base["cache"]["missCount"] + 1, c
    assert d13["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"] + 1, d13["faultInjection"]
    assert d13["screenshot"]["consecutiveFailures"] == 0, d13["screenshot"]
    assert d13["screenshot"]["circuitOpenUntilElapsedMs"] is None, d13["screenshot"]
    assert d13["screenshot"]["lastError"] is None and d13["lastError"] is None, d13
    assert d13["screenshot"]["successCount"] == base["screenshot"]["successCount"] + 1, d13["screenshot"]
    msgs = log_messages(d13)
    assert any("screenshot success: 1264x2800" in m for m in msgs), msgs
    assert any(m.startswith("screenshot cache refresh success:") for m in msgs), msgs
    step(
        "冷却到期后恢复：fail_off + 等待 4.4s 后 cache_get 经 T20 成功刷新（REFRESH, "
        f"gen={o['generation']}），连续失败/熔断清零，serviceCalls+1，缓存重新填充"
    )
    shot_status("T21-recovered-status.png")

    # ---------- 11. 断连后缓存失效（不返回断连前旧帧） ----------
    do_action("cache_get", wait=1.3)
    d14 = pull_state("14-before-disconnect")
    o14 = d14["lastOutcome"]
    assert o14["tag"] == "get" and o14["success"] is True, o14
    assert o14["source"] in ("HIT", "REFRESH"), o14
    assert d14["cache"]["hasFrame"] is True and d14["cache"]["frameCount"] == 1, d14["cache"]
    base = d14
    step(f"断连前准备：缓存持有一帧（{o14['source']}, gen={o14['generation']}），准备关闭服务验证失效")

    enabled, _, _ = toggle_service(label_normal, False)
    assert comp_normal not in enabled, enabled
    start_demo()
    d15 = pull_state("15-disconnected-cache-cleared")
    c = d15["cache"]
    assert d15["status"] == "DISCONNECTED" and d15["connected"] is False, d15["status"]
    assert d15["lastDisconnect"]["code"] == "UNBOUND", d15["lastDisconnect"]
    assert c["hasFrame"] is False and c["frameCount"] == 0, c
    assert c["invalidateCount"] > base["cache"]["invalidateCount"], c
    assert c["recycledCount"] > base["cache"]["recycledCount"], c
    assert c["lastInvalidateReason"] in ("service_disconnected:UNBOUND", "service_reconnected"), c
    assert d15["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"], d15["faultInjection"]
    msgs = log_messages(d15)
    assert any(
        "screenshot cache invalidated: reason=service_disconnected:" in m
        or "screenshot cache invalidated: reason=service_reconnected" in m
        for m in msgs
    ), msgs
    step(
        "断连后缓存失效：关闭服务后缓存立即清空并回收（hasFrame=false, frameCount=0, "
        f"invalidateCount {base['cache']['invalidateCount']}→{c['invalidateCount']}, "
        f"recycledCount {base['cache']['recycledCount']}→{c['recycledCount']}, "
        f"reason={c['lastInvalidateReason']}），未触发系统截图"
    )

    base = d15
    do_action("cache_get", wait=1.2)
    d16 = pull_state("16-disconnected-get")
    o = d16["lastOutcome"]
    assert_failure(o, "get", "NOT_CONNECTED", None)
    c = d16["cache"]
    assert c["hasFrame"] is False and c["frameCount"] == 0, c
    assert c["staleFallbackCount"] == base["cache"]["staleFallbackCount"], c
    assert c["refreshFailureCount"] == base["cache"]["refreshFailureCount"] + 1, c
    assert c["lastRefreshError"]["code"] == "NOT_CONNECTED", c
    assert d16["faultInjection"]["serviceCalls"] == base["faultInjection"]["serviceCalls"], d16["faultInjection"]
    assert d16["lastDisconnect"]["code"] == "UNBOUND", d16["lastDisconnect"]
    msgs = log_messages(d16)
    assert any("screenshot cache refresh failed: code=NOT_CONNECTED" in m and "staleFallback=false" in m for m in msgs), msgs
    assert any("screenshot rejected: code=NOT_CONNECTED" in m for m in msgs), msgs
    step(
        "断连后获取：缓存为空且不回退旧帧，复用 T20 以 NOT_CONNECTED 失败（staleFallbackCount 不变，"
        "serviceCalls 不变，lastDisconnect=UNBOUND）"
    )
    shot_top("T21-disconnected.png")
    shot_status("T21-disconnected-status.png")

    # ---------- 12. 清理：关闭 T21 测试服务 ----------
    if comp_normal in enabled_services():
        toggle_service(label_normal, False)
    final_enabled = enabled_services()
    assert comp_normal not in final_enabled, final_enabled
    step("清理：关闭 ScriptLite T21 Normal 测试服务，不残留 T21 无障碍服务")

    print("RESULT: ALL PASS")


if __name__ == "__main__":
    main()
