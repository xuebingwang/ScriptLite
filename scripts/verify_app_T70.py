#!/usr/bin/env python3
""":app T70 真机验收脚本（悬浮窗权限引导 + API < 30 截图入口“需 Android 11+”提示）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T70.py docs/evidence/app-T70-真机验收.txt

验收内容（每条记录均显式标注当前真机型号与 API）：
    1. Manifest/源码核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       内部 Activity exported=false；OverlayPermission 统一 Settings.canDrawOverlays +
       ACTION_MANAGE_OVERLAY_PERMISSION(package URI)；首页/脚本详情页/关于页接入权限状态与跳转；
       截图能力边界 ScreenshotCapability 声明 Android 11+（API 30）并在 ScreenshotProvider /
       ScriptHost / 首页 / 详情页 / 产品自检 / 阶段 B / T27 给出“需 Android 11+”提示与入口拦截；
       20 项公开 API 不变、无新增自检页/OpenCV/新依赖；
    2. 首次启动隐私门禁 → 首页：未授权时显示“悬浮窗权限：未授权”与“去开启悬浮窗权限”；
       API 29 真机首页显示“提示：截图功能需 Android 11+（当前系统 API 29）...”；
    3. 点击“去开启悬浮窗权限”跳转到系统“显示在其他应用的上层”页（ScriptLite 专属页），
       在系统设置中打开开关授权，返回首页后状态刷新为“已授权”（onResume 刷新）；
    4. 授权后脚本详情页显示已授权并可实际运行脚本：运行中悬浮控制条真实出现；
    5. 未授权路径：撤销权限后首页/详情页提示未授权；运行脚本明确提示“未授予悬浮窗权限，
       本次运行不显示悬浮控制条”，不显示悬浮窗且脚本仍能执行完成；详情页权限按钮同样可跳转设置页；
    6. 截图入口在 API 29 真机全部给出“需 Android 11+”明确提示且不崩溃：
       首页、脚本详情页、产品自检页（一键链路被拦截并提示）、阶段 B 页面（一键链路被拦截并提示）、
       T27 页面（一键链路被拦截并提示）、脚本 capture() 失败信息；
    7. 清理脚本/模板/临时文件并恢复悬浮窗权限/无障碍开关初始状态；脚本页/模板页空态；
       logcat -b crash 无本应用 FATAL。
"""
import hashlib
import json
import os
import re
import struct
import subprocess
import sys
import time
import zlib

PKG = "com.scriptlite.app"
APK = "app/build/outputs/apk/debug/app-debug.apk"
AAPT2 = "/home/laoban/Android/Sdk/build-tools/35.0.0/aapt2"
MERGED = "app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml"
EVID = "docs/evidence"
EXPECTED_VERSION = "0.2.0-alpha"
LABEL = "ScriptLite"

INTERNAL_FILES = f"/data/data/{PKG}/files"
EXTERNAL_FILES = f"/storage/emulated/0/Android/data/{PKG}/files"
TMP_DIR = "/data/local/tmp"
INTERNAL_SCRIPTS_DIR = f"{INTERNAL_FILES}/scripts"
INTERNAL_TEMPLATES_DIR = f"{INTERNAL_FILES}/templates"
SCRIPTS_DIR = f"{EXTERNAL_FILES}/scripts"
TEMPLATES_DIR = f"{EXTERNAL_FILES}/templates"
BUILD_TMP = "/tmp/opencode/t70-accept"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "exists", "waitExist",
    "click", "swipe", "longPress", "sleep",
]

SHOT_PREFIX = os.environ.get("VERIFY_SHOT_PREFIX", "")
MANIFEST_NAME = os.environ.get("VERIFY_MANIFEST_NAME", "app-T70-manifest-check.txt")

DEVICE = "unknown"
API = "unknown"
_SCREEN = None
_INITIAL_OVERLAY_MODE = "default"
_INITIAL_A11Y_SERVICES = "null"
_INITIAL_A11Y_ENABLED = "0"


def adb(*args, check=False):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=40)
    except subprocess.TimeoutExpired as e:
        raise AssertionError(f"adb {' '.join(args)} 超时（设备可能已掉线）") from e
    if check and r.returncode != 0:
        raise AssertionError(f"adb {' '.join(args)} 失败: {r.stderr.strip()}")
    return r.stdout


def run_as(*args, check=True):
    return adb("shell", "run-as", PKG, *args, check=check)


def safe_shot(name):
    if SHOT_PREFIX:
        name = name.replace("app-T70-", f"app-T70-{SHOT_PREFIX}-", 1)
    data = subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=30)
    path = os.path.join(EVID, name)
    with open(path, "wb") as f:
        f.write(data)
    print(f"[screenshot] {path} ({len(data)} bytes)", flush=True)
    return data


def step(message):
    print(f"[PASS][{DEVICE} API {API}] {message}", flush=True)


def screen_size():
    global _SCREEN
    if _SCREEN is None:
        out = adb("shell", "wm", "size")
        m = re.search(r"(\d+)x(\d+)", out)
        assert m, f"无法解析屏幕尺寸: {out!r}"
        _SCREEN = (int(m.group(1)), int(m.group(2)))
    return _SCREEN


def clean_local_files():
    for path in (SCRIPTS_DIR, TEMPLATES_DIR, INTERNAL_SCRIPTS_DIR, INTERNAL_TEMPLATES_DIR):
        run_as("rm", "-rf", path, check=False)
    for path in (f"{EXTERNAL_FILES}/scripts", f"{EXTERNAL_FILES}/templates"):
        adb("shell", "rm", "-rf", path, check=False)
    adb("shell", "rm", "-f", f"{TMP_DIR}/t70-*", check=False)


def seed_script(name, content):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, name)
    with open(local, "w", encoding="utf-8") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/t70-{name}", check=True)
    # 使用应用内部 files/scripts 作为种子目录：API 31+ 上 run-as 无外部存储访问权限，
    # LocalLibrary 会同时扫描外部与内部根目录，脚本列表/详情页可正常识别。
    run_as("mkdir", "-p", INTERNAL_SCRIPTS_DIR, check=True)
    run_as("cp", f"{TMP_DIR}/t70-{name}", f"{INTERNAL_SCRIPTS_DIR}/{name}", check=True)


def get_overlay_mode():
    out = adb("shell", "appops", "get", PKG, "SYSTEM_ALERT_WINDOW")
    m = re.search(r"SYSTEM_ALERT_WINDOW:\s*(\w+)", out)
    return m.group(1) if m else "default"


def set_overlay_mode(mode):
    adb("shell", "appops", "set", PKG, "SYSTEM_ALERT_WINDOW", mode)


def get_a11y_services():
    return adb("shell", "settings", "get", "secure", "enabled_accessibility_services").strip()


def get_a11y_enabled():
    return adb("shell", "settings", "get", "secure", "accessibility_enabled").strip()


def restore_a11y():
    cur_services = get_a11y_services()
    cur_enabled = get_a11y_enabled()
    if "null" not in _INITIAL_A11Y_SERVICES and _INITIAL_A11Y_SERVICES:
        if cur_services != _INITIAL_A11Y_SERVICES:
            adb("shell", "settings", "put", "secure", "enabled_accessibility_services", _INITIAL_A11Y_SERVICES)
    else:
        if cur_services != "null":
            adb("shell", "settings", "delete", "secure", "enabled_accessibility_services")
    if cur_enabled != _INITIAL_A11Y_ENABLED:
        adb("shell", "settings", "put", "secure", "accessibility_enabled", _INITIAL_A11Y_ENABLED)


def page_texts():
    return m3.texts(m3.ui_nodes())


def wait_until(predicate, timeout=8.0, desc="条件"):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            last = predicate()
            if last:
                return last
        except AssertionError as e:
            last = str(e)
        time.sleep(0.35)
    raise AssertionError(f"{desc} 在 {timeout}s 内未满足（last={last}）")


def wait_text(sub, timeout=8.0):
    return wait_until(lambda: any(sub in t for t in page_texts()) or None, timeout=timeout, desc=f"页面文本 {sub!r}")


def find_visible_text(label, exact=True):
    w, h = screen_size()
    for n in m3.ui_nodes():
        t = n["text"]
        if (t == label) if exact else (label in t):
            l, top, r, b = n["bounds"]
            if top >= 0 and b <= h + 1 and r > 0 and l < w and b > top:
                return n
    return None


def scroll_down(points=0.42):
    w, h = screen_size()
    adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.78)), str(w // 2), str(int(h * (0.78 - points))), "300")
    time.sleep(0.35)


def scroll_up(points=0.42):
    w, h = screen_size()
    adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.30)), str(w // 2), str(int(h * (0.30 + points))), "300")
    time.sleep(0.35)


def tap_text_scroll(label, wait=1.0, max_scrolls=8):
    for _ in range(max_scrolls + 1):
        n = find_visible_text(label)
        if n:
            l, t, r, b = n["bounds"]
            m3.tap((l + r) // 2, (t + b) // 2, wait=wait)
            return n
        scroll_down()
    raise AssertionError(f"找不到页面可见文本 {label!r}；当前文本={page_texts()[:40]}")


def tap_bottom_tab(label, wait=1.3):
    w, h = screen_size()
    nodes = [n for n in m3.ui_nodes() if n["text"] == label and n["bounds"][0] >= 0 and n["bounds"][2] <= w]
    assert nodes, f"找不到底部导航 {label!r}；当前文本={page_texts()[:40]}"
    target = max(nodes, key=lambda n: n["bounds"][1])
    l, t, r, b = target["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=wait)


def open_scripts_page():
    m3.launch_main()
    tap_bottom_tab("脚本")


def open_script_detail(script_name):
    m3.launch_main()
    tap_bottom_tab("脚本")
    tap_text_scroll(script_name, wait=1.5)
    wait_text("运行控制", timeout=6.0)


def ensure_detail_buttons_visible():
    for _ in range(10):
        n_run = find_visible_text("执行脚本")
        n_stop = find_visible_text("停止脚本")
        if n_run and n_stop:
            return n_run, n_stop
        scroll_down(0.35)
    raise AssertionError(f"详情页执行/停止按钮不可见；当前文本={page_texts()[:40]}")


def tap_detail_button(label, wait=0.5):
    for _ in range(10):
        n = find_visible_text(label)
        if n:
            l, t, r, b = n["bounds"]
            m3.tap((l + r) // 2, (t + b) // 2, wait=wait)
            return n
        scroll_down(0.35)
    raise AssertionError(f"详情页按钮不可见: {label!r}")


def overlay_window():
    out = adb("shell", "dumpsys", "window", "windows")
    for block in re.split(r"\n  Window #", out):
        if "ScriptLiteFloating" not in block:
            continue
        first = block.splitlines()[0]
        tm = re.search(r"Window\{[0-9a-f]+ u\d+ (.*?)\}:\s*$", first)
        am = re.search(r"mAttrs=\{\((-?\d+),(-?\d+)\)\(wrapxwrap\)", block)
        fm = re.search(r"mFrame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", block)
        if not fm:
            # Android 17 / MagicOS 的 dumpsys window 输出：Frames: ... frame=[l,t][r,b] last=...
            fm = re.search(r"Frames:.*?frame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", block)
        sm = re.search(r"Requested w=(\d+) h=(\d+)", block)
        if not (tm and am and fm and sm):
            continue
        return {
            "title": tm.group(1),
            "x": int(am.group(1)),
            "y": int(am.group(2)),
            "frame": (int(fm.group(1)), int(fm.group(2)), int(fm.group(3)), int(fm.group(4))),
            "w": int(sm.group(1)),
            "h": int(sm.group(2)),
            "block": block,
        }
    return None


def wait_overlay(present, timeout=4.0):
    return wait_until(
        lambda: overlay_window() if present else (overlay_window() is None),
        timeout=timeout,
        desc="悬浮窗存在" if present else "悬浮窗已移除",
    )


def top_resumed_activity():
    d = adb("shell", "dumpsys", "activity", "activities")
    m = re.search(r"topResumedActivity=ActivityRecord\{\S+ u\d+ ([^ }]+)", d)
    if m:
        return m.group(1)
    m = re.search(r"ResumedActivity: ActivityRecord\{\S+ u\d+ ([^ }]+)", d)
    return m.group(1) if m else ""


def clear_app_data():
    """清除应用数据并确认本地隐私确认标记已删除，避免首启门禁被旧状态跳过。"""
    prefs = "/data/data/com.scriptlite.app/shared_prefs/scriptlite_prefs.xml"
    for attempt in range(3):
        adb("shell", "pm", "clear", PKG, check=True)
        adb("shell", "am", "force-stop", PKG, check=True)
        time.sleep(0.8)
        current = run_as("cat", prefs, check=False)
        if "privacy_accepted_v1" not in current:
            return
        time.sleep(1.0)
    raise AssertionError("pm clear 后隐私确认标记仍存在，无法验证首启隐私门禁")


def accept_privacy_and_enter_home():
    m3.launch_main()
    wait_until(
        lambda: any("隐私说明与权限清单" in t for t in m3.texts(m3.ui_nodes())),
        timeout=6.0,
        desc="首次启动隐私说明页",
    )
    m3.forbid_text("首页")
    for attempt in range(4):
        m3.tap_text("同意并进入", wait=1.5)
        try:
            nodes = m3.require_text("本地自动化脚本工具")
            break
        except AssertionError:
            if attempt == 3:
                raise
            time.sleep(0.8)
    for label in ("首页", "脚本", "模板", "关于"):
        assert any(t == label for t in m3.texts(nodes)), f"底部导航缺少 {label}: {m3.texts(nodes)[:40]}"
    return nodes


def open_overlay_settings_from_current():
    """点击当前页面的悬浮窗权限按钮，进入系统悬浮窗权限页并定位到 ScriptLite 授权开关。

    - 部分系统/ROM（如 OnePlus Android 10）的 package URI 会直接落到 ScriptLite 专属页；
    - 部分 ROM（如 HONOR MagicOS）会打开“显示在其他应用的上层”应用列表，需要搜索并进入 ScriptLite。
    """
    wait_until(
        lambda: find_visible_text("去开启悬浮窗权限") or find_visible_text("打开悬浮窗权限设置"),
        timeout=6.0,
        desc="悬浮窗权限按钮",
    )
    n = find_visible_text("去开启悬浮窗权限") or find_visible_text("打开悬浮窗权限设置")
    l, t, r, b = n["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=1.5)
    wait_until(
        lambda: top_resumed_activity().startswith("com.android.settings/")
        and "Settings" in top_resumed_activity(),
        timeout=6.0,
        desc="系统悬浮窗权限设置页",
    )
    entry_activity = top_resumed_activity()

    nodes = m3.ui_nodes()
    texts = m3.texts(nodes)
    has_switch = any("Switch" in x["cls"] for x in nodes)
    is_app_page = has_switch or any("允许显示在其他应用的上层" in x for x in texts) or any(
        "在其他应用上层显示" in x for x in texts
    )
    if not is_app_page:
        # 系统打开的是应用列表：搜索并进入 ScriptLite 详情页
        search = next(
            (
                x
                for x in nodes
                if x["cls"].endswith("AutoCompleteTextView")
                or x["desc"] in ("搜索查询", "搜索应用")
                or x["text"] in ("搜索应用", "搜索")
            ),
            None,
        )
        assert search, f"系统悬浮窗设置页既无 ScriptLite 开关也无搜索框: {texts[:40]}"
        sl, st, sr, sb = search["bounds"]
        m3.tap((sl + sr) // 2, (st + sb) // 2, wait=0.7)
        nodes = m3.ui_nodes()
        search = next(
            (
                x
                for x in nodes
                if x["cls"].endswith("AutoCompleteTextView")
                or x["desc"] in ("搜索查询", "搜索应用")
            ),
            search,
        )
        if search.get("text"):
            clear_btn = next((x for x in nodes if "删除" in x.get("desc", "")), None)
            if clear_btn:
                cl, ct, cr, cb = clear_btn["bounds"]
                m3.tap((cl + cr) // 2, (ct + cb) // 2, wait=0.4)
            else:
                adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
                for _ in range(len(search["text"])):
                    adb("shell", "input", "keyevent", "KEYCODE_DEL")
        adb("shell", "input", "text", "ScriptLite")
        wait_text("ScriptLite", timeout=6.0)
        # 搜索列表可能出现键盘遮挡/首次点击收起键盘：最多尝试两次进入详情
        for _ in range(3):
            result = find_visible_text("ScriptLite")
            assert result, f"悬浮窗设置搜索结果缺少 ScriptLite: {page_texts()[:40]}"
            rl, rt, rr, rb = result["bounds"]
            m3.tap((rl + rr) // 2, (rt + rb) // 2, wait=1.2)
            texts = page_texts()
            if any(("在其他应用上层显示" in x) or ("允许显示在其他应用的上层" in x) for x in texts):
                break
        texts = page_texts()
        assert any(
            ("在其他应用上层显示" in x) or ("允许显示在其他应用的上层" in x) for x in texts
        ), f"未能进入 ScriptLite 悬浮窗权限页: {texts[:40]}"
    else:
        assert any("ScriptLite" in x for x in texts), f"ScriptLite 专属悬浮窗权限页缺少应用名: {texts[:40]}"
    final_activity = top_resumed_activity()
    if final_activity != entry_activity:
        return f"{entry_activity} -> {final_activity}"
    return final_activity


def return_to_scriptlite_from_settings():
    for _ in range(5):
        if top_resumed_activity().startswith(PKG + "/"):
            return
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(1.1)
    raise AssertionError(f"无法从系统设置返回 ScriptLite，当前页面={top_resumed_activity()!r}")


def enable_overlay_switch_in_settings():
    nodes = m3.ui_nodes()
    w, h = screen_size()
    switch = next((x for x in nodes if "Switch" in x["cls"]), None)
    if switch is not None:
        if switch["text"] != "开启":
            l, t, r, b = switch["bounds"]
            m3.tap((l + r) // 2, (t + b) // 2, wait=1.2)
            wait_until(lambda: get_overlay_mode() == "allow", timeout=5.0, desc="悬浮窗权限开关已开启")
    else:
        # HONOR MagicOS 等 ROM 的开关不暴露为 Switch 节点：按页面文案找到行，点击右侧开关区域
        label = next(
            (
                x
                for x in nodes
                if x["text"] in ("允许显示在其他应用的上层", "在其他应用上层显示")
            ),
            None,
        )
        assert label, f"系统设置页找不到悬浮窗开关；当前文本={page_texts()[:30]}"
        l, t, r, b = label["bounds"]
        cy = (t + b) // 2
        for x in (w - 200, w - 180, w - 220, w - 160, w - 240):
            if get_overlay_mode() == "allow":
                break
            m3.tap(x, cy, wait=0.9)
        wait_until(lambda: get_overlay_mode() == "allow", timeout=4.0, desc="悬浮窗权限开关已开启")
    assert get_overlay_mode() == "allow", get_overlay_mode()
    return_to_scriptlite_from_settings()
    time.sleep(0.8)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    manifest_src = open("app/src/main/AndroidManifest.xml").read()
    overlay_src = open("app/src/main/kotlin/com/scriptlite/app/OverlayPermission.kt").read()
    home_src = open("app/src/main/kotlin/com/scriptlite/app/HomeFragment.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    about_src = open("app/src/main/kotlin/com/scriptlite/app/AboutFragment.kt").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    cap_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/ScreenshotCapability.kt").read()
    provider_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/ScreenshotProvider.kt").read()
    product_src = open("app/src/main/kotlin/com/scriptlite/app/ProductCheckActivity.kt").read()
    stageb_src = open("app/src/main/kotlin/com/scriptlite/app/StageBActivity.kt").read()
    t27_src = open("app/src/main/kotlin/com/scriptlite/app/T27Activity.kt").read()
    ids_src = open("app/src/main/res/values/ids.xml").read()
    gradle_text = (
        open("gradle/libs.versions.toml").read()
        + open("app/build.gradle.kts").read()
        + open("core-image/build.gradle.kts").read()
        + open("core-a11y/build.gradle.kts").read()
        + open("core-script/build.gradle.kts").read()
        + open("feature-editor/build.gradle.kts").read()
    )
    pub_block = host_src.split("publicApis = linkedSetOf(", 1)[1].split("),", 1)[0]
    pub_apis = re.findall(r'"([^"]+)"', pub_block)
    internal_activities = [
        "PrivacyActivity", "ProductCheckActivity", "T27Activity", "StageBActivity",
        "ScriptEditorActivity", "ScriptDetailActivity", "TemplateDetailActivity", "TemplateCropActivity",
    ]
    exported_ok = all(
        re.search(
            r'android:name="(?:com\.scriptlite\.app\.)?' + name + r'"[^>]*?android:exported="false"',
            merged,
            re.S,
        ) is not None
        for name in internal_activities
    )
    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "全部内部 Activity exported=false 且未新增自检页",
            exported_ok
            and not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T70Activity.kt")
            and "T70Activity" not in merged
            and "T71Activity" not in merged,
            None,
        ),
        (
            "OverlayPermission：Settings.canDrawOverlays + ACTION_MANAGE_OVERLAY_PERMISSION(package URI)",
            "object OverlayPermission" in overlay_src
            and "Settings.canDrawOverlays(context)" in overlay_src
            and '"com.scriptlite.app"' not in overlay_src
            and "Settings.ACTION_MANAGE_OVERLAY_PERMISSION" in overlay_src
            and 'Uri.parse("package:${context.packageName}")' in overlay_src
            and "fun openSettings(context: Context): Boolean" in overlay_src
            and "FLAG_ACTIVITY_NEW_TASK" in overlay_src
            and "悬浮窗权限：未授权" in overlay_src
            and "悬浮窗权限：已授权" in overlay_src,
            None,
        ),
        (
            "首页接入 T70：未授权/已授权状态、跳转按钮、onResume 刷新与截图能力提示",
            "id = R.id.home_overlay_status" in home_src
            and "id = R.id.home_overlay_permission" in home_src
            and 'context.horizontalButton("去开启悬浮窗权限"' in home_src
            and "OverlayPermission.openSettings(context)" in home_src
            and "refreshOverlayStatus()" in home_src
            and "onResume()" in home_src
            and "ScreenshotCapability.isSupported()" in home_src
            and "id = R.id.screenshot_availability_notice" in home_src,
            None,
        ),
        (
            "脚本详情页接入 T70：权限状态/跳转按钮/未授权运行提示 + 总开关 show",
            "id = R.id.script_detail_overlay_status" in detail_src
            and "id = R.id.script_detail_overlay_permission" in detail_src
            and "OverlayPermission.openSettings(this@ScriptDetailActivity)" in detail_src
            and "未授予悬浮窗权限，本次运行不显示悬浮控制条" in detail_src
            and "OverlayPermission.canDrawOverlays(this)" in detail_src
            and "floatingController?.show(file.name, \"运行中\")" in detail_src
            and "id = R.id.screenshot_availability_notice" in detail_src,
            None,
        ),
        (
            "关于页权限清单展示悬浮窗当前授权状态",
            "Settings.canDrawOverlays(context)" in about_src
            and "当前已授权" in about_src
            and "当前未授权" in about_src,
            None,
        ),
        (
            "T70/T71 语义 id 齐全",
            all(
                rid in ids_src
                for rid in (
                    "home_overlay_status", "home_overlay_permission",
                    "script_detail_overlay_status", "script_detail_overlay_permission",
                    "floating_root", "floating_status", "floating_stop",
                    "screenshot_availability_notice",
                )
            ),
            None,
        ),
        (
            "ScreenshotCapability：Android 11+（API 30）边界与“需 Android 11+”统一文案",
            "object ScreenshotCapability" in cap_src
            and "const val MIN_API: Int = Build.VERSION_CODES.R" in cap_src
            and "Build.VERSION.SDK_INT >= MIN_API" in cap_src
            and "需 Android 11+" in cap_src
            and "unsupportedMessage()" in cap_src,
            None,
        ),
        (
            "ScreenshotProvider / ScriptHost 在 API < 30 优先返回“需 Android 11+”",
            "private fun preconditionRejection(now: Long): AccessibilityError? {" in provider_src
            and provider_src.index("if (!ScreenshotCapability.isSupported())")
            < provider_src.index("val service = ScriptAccessibilityService.instance")
            and "ScreenshotCapability.unsupportedMessage()" in provider_src
            and 'return err("SCREENSHOT_CONFIG_INVALID", ScreenshotCapability.unsupportedMessage())' in host_src,
            None,
        ),
        (
            "产品自检/阶段 B/T27 三个截图入口页显示提示并在 API < 30 拦截一键链路",
            all(
                "id = R.id.screenshot_availability_notice" in src
                and "if (!ScreenshotCapability.isSupported()) {" in src
                and "完整链路未执行：$message" in src
                and "Toast.makeText(this, message, Toast.LENGTH_LONG).show()" in src
                for src in (product_src, stageb_src, t27_src)
            ),
            None,
        ),
        (
            "公开 API 白名单保持 20 项不变",
            pub_apis == PUBLIC_APIS,
            pub_apis,
        ),
        (
            "无新增自检页/OpenCV/新依赖（quickjs 仍为 1.1.4）",
            "opencv" not in gradle_text.lower()
            and 'quickjs = "1.1.4"' in gradle_text
            and "android.permission.INTERNET" not in manifest_src,
            None,
        ),
        (
            "app 复用既有 core 模块（未新增模块依赖）",
            all(
                f'project(":{mod}")' in open("app/build.gradle.kts").read()
                for mod in ("core-a11y", "core-image", "core-script", "feature-editor")
            ),
            None,
        ),
    ]
    lines = [
        "== ScriptLite :app T70 Manifest / 悬浮窗权限引导与截图能力提示核对 ==",
        f"device: {DEVICE} API {API}",
        f"apk: {APK} bytes={os.path.getsize(APK)} sha256={hashlib.sha256(open(APK, 'rb').read()).hexdigest()}",
        "",
    ]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, MANIFEST_NAME), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, f"Manifest/源码核对存在失败项，见 docs/evidence/{MANIFEST_NAME}"
    step(
        f"Manifest/源码核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、内部 Activity exported=false；"
        "OverlayPermission 统一权限检测/跳转；首页/详情页/关于页接入；"
        "ScreenshotCapability(API 30/需 Android 11+) 并在 provider/host/五个入口提示与拦截；"
        "20 项公开 API 不变；无新自检页/OpenCV/依赖"
    )
    return version


def force_resume_home():
    """触发 MainActivity 暂停/恢复，确保首页 onResume 重新读取权限状态。"""
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    time.sleep(0.8)
    m3.launch_main()


def test_home_overlay_permission_flow():
    set_overlay_mode("deny")
    assert get_overlay_mode() == "deny", get_overlay_mode()
    force_resume_home()
    wait_text("悬浮窗权限：未授权", timeout=6.0)
    wait_text("去开启悬浮窗权限", timeout=6.0)
    texts = page_texts()
    if int(API) < 30:
        assert any("需 Android 11+" in t for t in texts), f"API {API} 首页缺少截图能力提示: {texts[:40]}"
        shot_note = f"API {API} 首页明确提示“截图功能需 Android 11+”（当前系统 API {API}）"
    else:
        assert not any("需 Android 11+" in t for t in texts), f"API {API} 首页不应出现截图版本限制提示: {texts[:40]}"
        shot_note = f"API {API} >= 30 截图能力可用，首页不显示“需 Android 11+”限制提示"
    safe_shot("app-T70-home-denied.png")
    step(
        f"{DEVICE} API {API} 首页未授权提示 + “去开启悬浮窗权限”按钮可见；{shot_note}"
    )

    activity = open_overlay_settings_from_current()
    safe_shot("app-T70-settings-jump.png")
    step(f"{DEVICE} API {API} 首页点击“去开启悬浮窗权限”跳转到系统悬浮窗权限设置（{activity}），并定位到 ScriptLite 授权开关")

    enable_overlay_switch_in_settings()
    wait_text("悬浮窗权限：已授权", timeout=6.0)
    wait_text("打开悬浮窗权限设置", timeout=6.0)
    safe_shot("app-T70-home-granted.png")
    step(f"{DEVICE} API {API} 系统设置页打开悬浮窗开关后返回首页：onResume 刷新为“已授权 / 打开悬浮窗权限设置”")


def test_detail_granted_run():
    assert get_overlay_mode() == "allow", get_overlay_mode()
    seed_script("t70-overlay.js", 'log("t70-run-start");\nsleep(5000);\nlog("t70-run-end");\n')
    open_script_detail("t70-overlay.js")
    wait_text("悬浮窗权限：已授权", timeout=6.0)
    wait_text("打开悬浮窗权限设置", timeout=6.0)
    safe_shot("app-T70-detail-granted.png")
    tap_detail_button("执行脚本", wait=0.6)
    ov = wait_overlay(True, timeout=4.0)
    assert "ScriptLiteFloating|运行中|t70-overlay.js" == ov["title"], ov["title"]
    assert "ty=APPLICATION_OVERLAY" in ov["block"], ov["block"][:500]
    assert "fl=NOT_FOCUSABLE" in ov["block"], ov["block"][:500]
    assert "package=com.scriptlite.app" in ov["block"], ov["block"][:500]
    assert (ov["x"], ov["y"]) == (100, 200), (ov["x"], ov["y"])
    safe_shot("app-T70-detail-running.png")
    wait_text("执行完成（超时上限 20000ms）", timeout=12.0)
    wait_overlay(False, timeout=17.0)
    step(
        f"{DEVICE} API {API} 授权后详情页显示“已授权”；执行脚本时悬浮控制条真实出现"
        "（TYPE_APPLICATION_OVERLAY/FLAG_NOT_FOCUSABLE/x=100,y=200，标题=运行中|t70-overlay.js），"
        "脚本结束后自动移除"
    )
    # 返回主界面，避免详情页残留
    m3.launch_main()


def test_detail_denied_run_and_jump():
    set_overlay_mode("deny")
    force_resume_home()
    wait_text("悬浮窗权限：未授权", timeout=6.0)
    seed_script("t70-noperm.js", 'log("t70-noperm-start");\nsleep(1200);\nlog("t70-noperm-end");\n')
    open_script_detail("t70-noperm.js")
    wait_text("悬浮窗权限：未授权", timeout=6.0)
    tap_detail_button("执行脚本", wait=0.6)
    wait_text("未授予悬浮窗权限，本次运行不显示悬浮控制条", timeout=5.0)
    assert overlay_window() is None, "未授权时不应出现悬浮窗"
    safe_shot("app-T70-detail-denied-run.png")
    wait_text("执行完成（超时上限 20000ms）", timeout=12.0)
    assert any("t70-noperm-end" in t for t in page_texts()), "未授权时脚本仍应正常执行完成"
    assert overlay_window() is None, "未授权运行结束后仍不应出现悬浮窗"
    step(
        f"{DEVICE} API {API} 未授权运行脚本：详情页明确提示“未授予悬浮窗权限，本次运行不显示悬浮控制条”，"
        "不显示悬浮窗且脚本正常执行完成"
    )

    # 详情页权限按钮跳转系统设置页并授权，返回后刷新为已授权
    scroll_to_detail_top()
    activity = open_overlay_settings_from_current()
    safe_shot("app-T70-detail-settings-jump.png")
    enable_overlay_switch_in_settings()
    wait_text("悬浮窗权限：已授权", timeout=6.0)
    safe_shot("app-T70-detail-granted-after-settings.png")
    step(f"{DEVICE} API {API} 详情页权限按钮跳转系统悬浮窗权限设置（{activity}）并授权成功，返回详情页刷新为已授权")
    m3.launch_main()


def scroll_to_detail_top():
    for _ in range(8):
        scroll_up(0.45)


def test_screenshot_api29_entries():
    assert API != "unknown"
    api_int = int(API)
    if api_int >= 30:
        # 当前脚本面向 API 29 真机条件；如果未来在 Android 11+ 设备上执行，明确标注并可跳过拦截断言
        step(f"{DEVICE} API {API} 为 Android 11+，跳过 API < 30 拦截验证")
        return

    m3.launch_main()
    wait_text("需 Android 11+", timeout=5.0)
    assert any(t.startswith("提示：截图功能需 Android 11+") for t in page_texts()), page_texts()[:40]
    step(f"{DEVICE} API {API} 首页显示“提示：截图功能需 Android 11+（当前系统 API {API}）...”")

    def check_chain_page(button_label, run_label, shot_name, page_name):
        m3.launch_main()
        tap_text_scroll(button_label, wait=1.4)
        wait_text("需 Android 11+", timeout=5.0)
        assert any(t.startswith("提示：截图功能需 Android 11+") for t in page_texts()), f"{page_name} 缺少提示: {page_texts()[:30]}"
        tap_text_scroll(run_label, wait=0.8)
        wait_text("完整链路未执行：截图功能需 Android 11+", timeout=5.0)
        texts = page_texts()
        assert any("完整链路未执行：截图功能需 Android 11+" in t for t in texts), f"{page_name} 未拦截一键链路: {texts[:30]}"
        safe_shot(shot_name)
        step(f"{DEVICE} API {API} {page_name}：页面提示“需 Android 11+”，点击一键链路给出“完整链路未执行：截图功能需 Android 11+”且不崩溃")
        m3.launch_main()

    check_chain_page("打开产品自检页", "一键运行完整链路", "app-T70-screenshot-api29-productcheck.png", "产品自检页")
    check_chain_page("打开阶段 B 完整自检页", "运行阶段 B 完整链路", "app-T70-screenshot-api29-stageb.png", "阶段 B 页面")
    check_chain_page("打开性能与区域约束页", "运行性能与区域约束验收", "app-T70-screenshot-api29-t27.png", "T27 页面")

    # 脚本入口：详情页提示 + capture() 失败信息明确给出“需 Android 11+”
    seed_script("t70-capture.js", 'log("t70-capture-before");\ncapture();\nlog("t70-capture-after");\n')
    open_script_detail("t70-capture.js")
    wait_text("需 Android 11+", timeout=5.0)
    assert find_visible_text("提示：截图功能需 Android 11+", exact=False) or any(
        "提示：截图功能需 Android 11+" in t for t in page_texts()
    ), f"详情页缺少截图提示: {page_texts()[:40]}"
    tap_detail_button("执行脚本", wait=0.6)
    wait_until(
        lambda: any(("需 Android 11+" in t and ("执行失败" in t or "截图帧不可用" in t)) for t in page_texts()) or None,
        timeout=8.0,
        desc="脚本截图入口返回需 Android 11+",
    )
    texts = page_texts()
    assert any("需 Android 11+" in t for t in texts), texts[:40]
    log_texts = [t for t in texts if t.startswith("日志：")]
    assert any("[INFO] t70-capture-before" in t for t in log_texts), log_texts[:2]
    assert not any("[INFO] t70-capture-after" in t for t in log_texts), "capture() 不应在 API 29 上静默成功"
    safe_shot("app-T70-screenshot-api29-script.png")
    step(
        f"{DEVICE} API {API} 脚本详情页显示“需 Android 11+”；运行 capture() 脚本不会静默成功或崩溃，"
        "状态明确返回“截图功能需 Android 11+”（SCREENSHOT_CONFIG_INVALID）"
    )
    m3.launch_main()


def cleanup():
    try:
        m3.launch_main()
    except Exception:
        pass
    # 清理注入的脚本/模板与临时文件
    clean_local_files()
    # 恢复悬浮窗权限与无障碍开关初始状态
    set_overlay_mode(_INITIAL_OVERLAY_MODE)
    restore_a11y()
    time.sleep(0.5)
    m3.launch_main()


def main():
    global DEVICE, API, m3, _INITIAL_OVERLAY_MODE, _INITIAL_A11Y_SERVICES, _INITIAL_A11Y_ENABLED
    print("== :app T70 真机验收（悬浮窗权限引导 + 截图入口需 Android 11+ 提示）==", flush=True)
    DEVICE = adb("shell", "getprop", "ro.product.model").strip()
    API = adb("shell", "getprop", "ro.build.version.sdk").strip()
    print(f"device: {DEVICE} API {API}", flush=True)
    print(f"wm size: {adb('shell', 'wm', 'size').strip()}", flush=True)
    apk_bytes = os.path.getsize(APK)
    apk_sha = hashlib.sha256(open(APK, "rb").read()).hexdigest()
    print(f"apk: {APK} bytes={apk_bytes} sha256={apk_sha}", flush=True)

    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import verify_app_M3 as m3mod
    global m3
    m3 = m3mod
    m3.adb = adb
    m3.shot = safe_shot

    os.makedirs(BUILD_TMP, exist_ok=True)
    _INITIAL_OVERLAY_MODE = get_overlay_mode()
    _INITIAL_A11Y_SERVICES = get_a11y_services()
    _INITIAL_A11Y_ENABLED = get_a11y_enabled()
    print(
        f"[state] 初始悬浮窗权限={_INITIAL_OVERLAY_MODE} 无障碍enabled={_INITIAL_A11Y_ENABLED} "
        f"services={_INITIAL_A11Y_SERVICES}",
        flush=True,
    )

    manifest_and_version_checks()

    try:
        print("[install] adb install -r " + APK, flush=True)
        print(adb("install", "-r", APK), end="", flush=True)
        clear_app_data()
        clean_local_files()
        run_as("mkdir", "-p", INTERNAL_SCRIPTS_DIR, INTERNAL_TEMPLATES_DIR)

        accept_privacy_and_enter_home()
        step(f"{DEVICE} API {API} 首次启动隐私门禁通过，底部四页导航保留")

        test_home_overlay_permission_flow()
        test_detail_granted_run()
        test_detail_denied_run_and_jump()
        test_screenshot_api29_entries()

        # 清理并核对空态
        clean_local_files()
        set_overlay_mode(_INITIAL_OVERLAY_MODE)
        restore_a11y()
        time.sleep(0.5)
        m3.launch_main()
        tap_bottom_tab("脚本")
        wait_text("共 0 个脚本文件", timeout=5.0)
        tap_bottom_tab("模板")
        wait_text("共 0 个模板文件", timeout=5.0)
        m3.launch_main()
        safe_shot("app-T70-home-final.png")

        installed_version = ""
        for line_text in adb("shell", "dumpsys", "package", PKG).splitlines():
            if "versionName=" in line_text:
                installed_version = line_text.split("versionName=")[1].strip()
                break
        assert installed_version == EXPECTED_VERSION, installed_version
        crash = adb("logcat", "-b", "crash", "-d")
        bad = [line for line in crash.splitlines() if PKG in line]
        assert not bad, "存在本应用崩溃日志:\n" + "\n".join(bad[-20:])
        assert get_overlay_mode() == _INITIAL_OVERLAY_MODE, (get_overlay_mode(), _INITIAL_OVERLAY_MODE)
        assert get_a11y_services() == _INITIAL_A11Y_SERVICES, (get_a11y_services(), _INITIAL_A11Y_SERVICES)
        step(
            f"{DEVICE} API {API} 清理脚本/模板/临时文件并恢复悬浮窗权限({_INITIAL_OVERLAY_MODE})与无障碍开关后："
            "脚本页/模板页恢复空态，logcat -b crash 无本应用 FATAL"
        )
        print("RESULT: ALL PASS", flush=True)
    finally:
        cleanup()


if __name__ == "__main__":
    main()
