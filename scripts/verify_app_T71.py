#!/usr/bin/env python3
""":app T71 真机验收脚本（悬浮控制条：状态/停止/拖动 + 权限撤销处理）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T71.py docs/evidence/app-T71-真机验收.txt

验收内容（每条记录均显式标注当前真机型号与 API）：
    1. Manifest/源码核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       内部 Activity exported=false；FloatingController 使用 TYPE_APPLICATION_OVERLAY +
       FLAG_NOT_FOCUSABLE + PixelFormat.TRANSLUCENT，gravity=TOP|START，初始 (100,200)，
       触摸拖动走 updateViewLayout，状态文案/停止-关闭按钮/权限监听与安全移除齐全；
       ScriptDetailActivity 以单一 requestStop() 同时承接悬浮窗“停止”和详情页“停止脚本”，
       运行/正在停止/已停止/执行失败/已完成状态与详情页状态一致，onStop/onDestroy 清理窗口；
       20 项公开 API 不变；无新增自检页/OpenCV/新依赖；
    2. 运行中：详情页状态“运行中”，悬浮控制条真实绘制（dumpsys 校验窗口类型/FLAG/初始坐标/标题，
       截图像素校验深色悬浮条与橙色按钮可见）；
    3. 拖动：在悬浮条状态区域滑动后窗口 x/y 与 frame 同步移动，脚本完成状态更新为“已完成”且
       保留拖动后的位置，按钮切换为“关闭”（点击后窗口移除、详情页状态保持“执行完成”）；
    4. 停止：长脚本运行中点击悬浮窗“停止”按钮（截图像素定位按钮），详情页状态进入
       “脚本已停止（stop 请求 1 次…）”，悬浮窗状态变为“已停止”，日志出现 sleep outcome=stopped
       且不出现脚本结束日志；点击悬浮窗“关闭”按钮移除窗口；
    5. 权限撤销：运行中通过 appops 撤销 SYSTEM_ALERT_WINDOW，悬浮窗在监听周期内安全移除、
       不崩溃；详情页明确提示“悬浮窗权限已被撤销，悬浮控制条已隐藏；脚本仍在运行…”且脚本保持运行；
       点击详情页“停止脚本”可正常停止（stop 请求 1 次），无残留悬浮窗；
    6. 清理脚本/模板/临时文件并恢复悬浮窗权限/无障碍开关初始状态；脚本页/模板页空态；
       logcat -b crash 无本应用 FATAL。
"""
import hashlib
import os
import re
import subprocess
import sys
import time

PKG = "com.scriptlite.app"
APK = "app/build/outputs/apk/debug/app-debug.apk"
AAPT2 = "/home/laoban/Android/Sdk/build-tools/35.0.0/aapt2"
MERGED = "app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml"
EVID = "docs/evidence"
EXPECTED_VERSION = "0.2.0-alpha"

INTERNAL_FILES = f"/data/data/{PKG}/files"
EXTERNAL_FILES = f"/storage/emulated/0/Android/data/{PKG}/files"
TMP_DIR = "/data/local/tmp"
INTERNAL_SCRIPTS_DIR = f"{INTERNAL_FILES}/scripts"
INTERNAL_TEMPLATES_DIR = f"{INTERNAL_FILES}/templates"
SCRIPTS_DIR = f"{EXTERNAL_FILES}/scripts"
TEMPLATES_DIR = f"{EXTERNAL_FILES}/templates"
BUILD_TMP = "/tmp/opencode/t71-accept"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "exists", "waitExist",
    "click", "swipe", "longPress", "sleep",
]

WARNING_RGB = (180, 83, 9)
OVERLAY_BG_RGB = (39, 47, 62)

SHOT_PREFIX = os.environ.get("VERIFY_SHOT_PREFIX", "")
MANIFEST_NAME = os.environ.get("VERIFY_MANIFEST_NAME", "app-T71-manifest-check.txt")

DEVICE = "unknown"
API = "unknown"
_SCREEN = None
_INITIAL_OVERLAY_MODE = "default"
_INITIAL_A11Y_SERVICES = "null"
_INITIAL_A11Y_ENABLED = "0"
_m3 = None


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
        name = name.replace("app-T71-", f"app-T71-{SHOT_PREFIX}-", 1)
    data = subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=30)
    path = os.path.join(EVID, name)
    with open(path, "wb") as f:
        f.write(data)
    print(f"[screenshot] {path} ({len(data)} bytes)", flush=True)
    return data


def screencap_data():
    return subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=30)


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
    adb("shell", "rm", "-f", f"{TMP_DIR}/t71-*", check=False)


def seed_script(name, content):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, name)
    with open(local, "w", encoding="utf-8") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/t71-{name}", check=True)
    # 使用应用内部 files/scripts 作为种子目录：API 31+ 上 run-as 无外部存储访问权限，
    # LocalLibrary 会同时扫描外部与内部根目录，脚本列表/详情页可正常识别。
    run_as("mkdir", "-p", INTERNAL_SCRIPTS_DIR, check=True)
    run_as("cp", f"{TMP_DIR}/t71-{name}", f"{INTERNAL_SCRIPTS_DIR}/{name}", check=True)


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
    return _m3.texts(_m3.ui_nodes())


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
        time.sleep(0.25)
    raise AssertionError(f"{desc} 在 {timeout}s 内未满足（last={last}）")


def wait_text(sub, timeout=8.0):
    return wait_until(
        lambda: any(sub in t for t in page_texts()) or None,
        timeout=timeout,
        desc=f"页面文本 {sub!r}",
    )


def find_visible_text(label, exact=True):
    w, h = screen_size()
    for n in _m3.ui_nodes():
        t = n["text"]
        if (t == label) if exact else (label in t):
            l, top, r, b = n["bounds"]
            if top >= 0 and b <= h + 1 and r > 0 and l < w and b > top:
                return n
    return None


def fast_scroll_down(swipes=5):
    w, h = screen_size()
    for _ in range(swipes):
        adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.75)), str(w // 2), str(int(h * 0.15)), "150")
        time.sleep(0.15)


def fast_scroll_up(swipes=5):
    w, h = screen_size()
    for _ in range(swipes):
        adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.25)), str(w // 2), str(int(h * 0.85)), "150")
        time.sleep(0.15)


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
            _m3.tap((l + r) // 2, (t + b) // 2, wait=wait)
            return n
        scroll_down()
    raise AssertionError(f"找不到页面可见文本 {label!r}；当前文本={page_texts()[:40]}")


def tap_bottom_tab(label, wait=1.3):
    w, h = screen_size()
    nodes = [n for n in _m3.ui_nodes() if n["text"] == label and n["bounds"][0] >= 0 and n["bounds"][2] <= w]
    assert nodes, f"找不到底部导航 {label!r}；当前文本={page_texts()[:40]}"
    target = max(nodes, key=lambda n: n["bounds"][1])
    l, t, r, b = target["bounds"]
    _m3.tap((l + r) // 2, (t + b) // 2, wait=wait)


def force_resume_home():
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    time.sleep(0.8)
    _m3.launch_main()


def open_script_detail(script_name):
    _m3.launch_main()
    tap_bottom_tab("脚本")
    tap_text_scroll(script_name, wait=1.5)
    wait_text("运行控制", timeout=6.0)


def tap_detail_button(label, wait=0.5):
    for _ in range(12):
        n = find_visible_text(label)
        if n:
            l, t, r, b = n["bounds"]
            _m3.tap((l + r) // 2, (t + b) // 2, wait=wait)
            return n
        scroll_down(0.35)
    raise AssertionError(f"详情页按钮不可见: {label!r}；当前文本={page_texts()[:40]}")


def overlay_window():
    out = adb("shell", "dumpsys", "window", "windows")
    for block in re.split(r"\n  Window #", out):
        if "ScriptLiteFloating" not in block:
            continue
        first = block.splitlines()[0]
        tm = re.search(r"Window\{[0-9a-f]+ u\d+ (.*?)\}:\s*$", first)
        am = re.search(r"mAttrs=\{\{?\((-?\d+),(-?\d+)\)\(wrapxwrap\)", block)
        if not am:
            am = re.search(r"mAttrs=\{\{?\((-?\d+),(-?\d+)\)", block)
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


def wait_overlay(present=True, timeout=4.0, title=None):
    def check():
        ov = overlay_window()
        if not present:
            return True if ov is None else None
        if ov is None:
            return None
        if title is not None and ov["title"] != title:
            return None
        return ov

    return wait_until(
        check,
        timeout=timeout,
        desc=("悬浮窗存在" if present else "悬浮窗已移除") + (f" title={title}" if title else ""),
    )


def overlay_pixels(ov, data):
    """统计悬浮窗 frame 内深色底与橙色按钮像素，返回 (dark_count, orange_bbox|None)。"""
    w, h, rows = _m3.png_decode(data)
    l, t, r, b = ov["frame"]
    l, t = max(0, l), max(0, t)
    r, b = min(w, r), min(h, b)
    assert r > l and b > t, f"悬浮窗 frame 无效: {ov['frame']}"
    dark = 0
    xs = []
    ys = []
    for py in range(t, b):
        row = rows[py]
        for px in range(l, r):
            rr, gg, bb, _ = row[px * 4:px * 4 + 4]
            # 不同 ROM 的色彩管理/截图转换会让同一颜色有偏差（如警告橙 180,83,9 在 MagicOS 截图约 168,88,35），
            # 因此使用色域范围判定而不是精确 RGB 相等。
            if rr < 75 and gg < 80 and bb < 105 and bb >= gg - 6:
                dark += 1
            elif rr > 140 and 35 < gg < 135 and bb < 95 and (rr - gg) > 40 and (gg - bb) > 15:
                xs.append(px)
                ys.append(py)
    orange = (min(xs), min(ys), max(xs), max(ys), len(xs)) if xs else None
    return dark, orange


def assert_overlay_drawn(ov, data, label):
    dark, orange = overlay_pixels(ov, data)
    assert dark > 800, f"{label}: 悬浮窗深色底像素过少 dark={dark} frame={ov['frame']}"
    assert orange and orange[4] > 300, f"{label}: 悬浮窗橙色按钮不可见 orange={orange} frame={ov['frame']}"
    return dark, orange


def button_center(ov, data):
    _, orange = assert_overlay_drawn(ov, data, "定位按钮")
    x1, y1, x2, y2, _ = orange
    return (x1 + x2) // 2, (y1 + y2) // 2, orange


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
    _m3.launch_main()
    wait_until(
        lambda: any("隐私说明与权限清单" in t for t in _m3.texts(_m3.ui_nodes())),
        timeout=6.0,
        desc="首次启动隐私说明页",
    )
    _m3.forbid_text("首页")
    for attempt in range(4):
        _m3.tap_text("同意并进入", wait=1.5)
        try:
            nodes = _m3.require_text("本地自动化脚本工具")
            break
        except AssertionError:
            if attempt == 3:
                raise
            time.sleep(0.8)
    for label in ("首页", "脚本", "模板", "关于"):
        assert any(t == label for t in _m3.texts(nodes)), f"底部导航缺少 {label}: {_m3.texts(nodes)[:40]}"
    return nodes


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    manifest_src = open("app/src/main/AndroidManifest.xml").read()
    floating_src = open("app/src/main/kotlin/com/scriptlite/app/FloatingController.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    overlay_src = open("app/src/main/kotlin/com/scriptlite/app/OverlayPermission.kt").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    cap_src = open("core-a11y/src/main/kotlin/com/scriptlite/a11y/ScreenshotCapability.kt").read()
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
            "全部内部 Activity exported=false 且未新增 T70/T71 自检页",
            exported_ok
            and not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T70Activity.kt")
            and not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T71Activity.kt")
            and "T70Activity" not in merged
            and "T71Activity" not in merged,
            None,
        ),
        (
            "FloatingController：TYPE_APPLICATION_OVERLAY + NOT_FOCUSABLE + TRANSLUCENT + TOP|START + (100,200)",
            "WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY" in floating_src
            and "WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE" in floating_src
            and "PixelFormat.TRANSLUCENT" in floating_src
            and "gravity = Gravity.TOP or Gravity.START" in floating_src
            and "const val INITIAL_X = 100" in floating_src
            and "const val INITIAL_Y = 200" in floating_src
            and "x = INITIAL_X" in floating_src
            and "y = INITIAL_Y" in floating_src,
            None,
        ),
        (
            "FloatingController：拖动 updateViewLayout + bounds 钳制 + 安全 add/remove",
            "windowManager.addView(view, params)" in floating_src
            and "windowManager.updateViewLayout(view, params)" in floating_src
            and "windowManager.removeView(view)" in floating_src
            and "coerceIn(0, maxX)" in floating_src
            and "coerceIn(0, maxY)" in floating_src
            and "attachDrag(view, params)" in floating_src,
            None,
        ),
        (
            "FloatingController：状态同步/停止与关闭按钮/权限监听/撤销回调",
            'stopButton?.text = if (running) "停止" else "关闭"' in floating_src
            and "if (running) onStop() else hide()" in floating_src
            and 'statusView?.text = if (name.isBlank()) stateLabel else "$stateLabel · $name"' in floating_src
            and "OverlayPermission.canDrawOverlays(context)" in floating_src
            and "PERMISSION_CHECK_MS = 500L" in floating_src
            and "handlePermissionRevoked()" in floating_src
            and "onPermissionRevoked()" in floating_src
            and 'params.setTitle(title)' in floating_src
            and '"ScriptLiteFloating|$stateLabel' in floating_src,
            None,
        ),
        (
            "FloatingController：语义 id 与无障碍描述齐全",
            all(
                rid in floating_src
                for rid in ("floating_root", "floating_status", "floating_stop")
            )
            and 'contentDescription = "悬浮控制条"' in floating_src
            and 'contentDescription = "悬浮窗状态"' in floating_src
            and 'contentDescription = "悬浮窗停止按钮"' in floating_src
            and all(
                rid in ids_src
                for rid in ("floating_root", "floating_status", "floating_stop", "screenshot_availability_notice")
            ),
            None,
        ),
        (
            "ScriptDetailActivity：同一 requestStop 承接悬浮窗停止与详情页停止按钮（仅一处计数）",
            "onStop = { requestStop() }" in detail_src
            and "onPermissionRevoked = { onOverlayPermissionRevoked() }" in detail_src
            and "onStop = { requestStop() }" in detail_src
            and detail_src.count("stopRequestCount++") == 1
            and 'stopButton = horizontalButton("停止脚本"' in detail_src
            and "{ requestStop() }" in detail_src.split('stopButton = horizontalButton("停止脚本"', 1)[1][:200]
            and "floatingController?.updateStatus(\"正在停止…\")" in detail_src
            and "engineRef?.stop()" in detail_src,
            None,
        ),
        (
            "ScriptDetailActivity：运行/结束状态与悬浮窗状态一致 + 自动隐藏/生命周期清理",
            'statusText.text = "状态：运行中（准备截图帧…）"' in detail_src
            and 'floatingController?.show(file.name, "运行中")' in detail_src
            and 'stoppedByUser -> "已停止"' in detail_src
            and 'statusLine.startsWith("状态：执行失败") -> "执行失败"' in detail_src
            and 'else -> "已完成"' in detail_src
            and "floatingController?.updateStatus(finalOverlayLabel)" in detail_src
            and "floatingController?.setRunning(false)" in detail_src
            and "private const val FLOATING_FINAL_HIDE_MS = 15_000L" in detail_src
            and "mainHandler.postDelayed(floatingHideRunnable, FLOATING_FINAL_HIDE_MS)" in detail_src
            and detail_src.count("floatingController?.hide()") >= 2,
            None,
        ),
        (
            "ScriptDetailActivity：权限撤销提示/结束后刷新与未授权不阻断脚本",
            "悬浮窗权限已被撤销，悬浮控制条已隐藏；脚本仍在运行，可在本页点击“停止脚本”。" in detail_src
            and "悬浮窗权限已被撤销，悬浮控制条已隐藏；脚本已结束。" in detail_src
            and "overlayRevokedWhileRunning" in detail_src
            and "未授予悬浮窗权限，本次运行不显示悬浮控制条" in detail_src
            and "提示：悬浮控制条显示失败" in detail_src,
            None,
        ),
        (
            "T70 权限引导与截图能力边界保持：OverlayPermission + ScreenshotCapability(API 30)",
            "Settings.canDrawOverlays(context)" in overlay_src
            and "Settings.ACTION_MANAGE_OVERLAY_PERMISSION" in overlay_src
            and 'Uri.parse("package:${context.packageName}")' in overlay_src
            and "const val MIN_API: Int = Build.VERSION_CODES.R" in cap_src
            and "需 Android 11+" in cap_src,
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
        "== ScriptLite :app T71 Manifest / 悬浮控制条（状态/停止/拖动/权限撤销）核对 ==",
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
        "FloatingController 窗口类型/FLAG/初始坐标/拖动/状态按钮/权限监听与 id 齐全；"
        "详情页单一 requestStop 承接悬浮窗与详情页停止，状态流转一致且生命周期清理；"
        "T70 引导与截图能力边界保持；20 项公开 API 不变；无新自检页/OpenCV/依赖"
    )
    return version


def test_running_drag_complete_close():
    name = "t71-run.js"
    seed_script(name, 'log("t71-run-start");\nsleep(10000);\nlog("t71-run-end");\n')
    open_script_detail(name)
    wait_text("悬浮窗权限：已授权", timeout=6.0)
    tap_detail_button("执行脚本", wait=0.7)

    ov = wait_overlay(True, timeout=4.0, title=f"ScriptLiteFloating|运行中|{name}")
    block = ov["block"]
    assert "ty=APPLICATION_OVERLAY" in block, block[:500]
    assert "fmt=TRANSLUCENT" in block, block[:500]
    assert "fl=NOT_FOCUSABLE" in block, block[:500]
    assert "gr=TOP START" in block, block[:500]
    assert "package=com.scriptlite.app" in block, block[:500]
    assert "appop=SYSTEM_ALERT_WINDOW" in block, block[:500]
    assert (ov["x"], ov["y"]) == (100, 200), (ov["x"], ov["y"])
    assert ov["w"] > 100 and ov["h"] > 40, (ov["w"], ov["h"])
    assert "mViewVisibility=0x0" in block and "mHaveFrame=true" in block, block[:500]
    status = wait_until(
        lambda: next((t for t in page_texts() if t.startswith("状态：运行中")), None),
        timeout=4.0,
        desc="详情页运行中状态",
    )
    assert "执行完成" not in status, status
    data = safe_shot("app-T71-overlay-running.png")
    dark, orange = assert_overlay_drawn(ov, data, "运行中悬浮窗")
    step(
        f"{DEVICE} API {API} 运行中：详情页状态“{status}”，悬浮控制条真实绘制 "
        f"（标题={ov['title']}，TYPE_APPLICATION_OVERLAY/fmt=TRANSLUCENT/fl=NOT_FOCUSABLE/gr=TOP START，"
        f"初始坐标(100,200)，frame={ov['frame']}，深色底像素={dark}，橙色按钮像素={orange[4]}）"
    )

    # 拖动：从悬浮窗顶部内边距区域开始滑动（命中根布局本身，避开状态文本与右侧“停止”按钮）
    l, t, r, b = ov["frame"]
    sx = l + 80
    sy = t + 10
    dx, dy = 250, 340
    adb("shell", "input", "swipe", str(sx), str(sy), str(sx + dx), str(sy + dy), "900")
    time.sleep(0.9)
    moved = wait_until(
        lambda: (lambda o: o if o and o["title"] == f"ScriptLiteFloating|运行中|{name}" and
                 o["x"] >= ov["x"] + 150 and o["y"] >= ov["y"] + 200 else None)(overlay_window()),
        timeout=4.0,
        desc="悬浮窗拖动后坐标变化",
    )
    assert moved["frame"][0] >= ov["frame"][0] + 150 and moved["frame"][1] >= ov["frame"][1] + 150, (
        ov["frame"], moved["frame"], sx, sy, dx, dy
    )
    data2 = safe_shot("app-T71-overlay-dragged.png")
    dark2, orange2 = assert_overlay_drawn(moved, data2, "拖动后悬浮窗")
    step(
        f"{DEVICE} API {API} 拖动：从状态区 ({sx},{sy}) 滑到 ({sx + dx},{sy + dy}) 后窗口坐标 "
        f"({ov['x']},{ov['y']})→({moved['x']},{moved['y']})，frame {ov['frame']}→{moved['frame']}，"
        f"状态仍为运行中且可见（深色底={dark2}，橙色按钮={orange2[4]}）"
    )

    # 脚本完成：状态更新为已完成，保持拖动位置，按钮切为关闭
    completed = wait_until(
        lambda: (lambda o: o if o and o["title"] == f"ScriptLiteFloating|已完成|{name}" else None)(overlay_window()),
        timeout=15.0,
        desc="悬浮窗完成状态",
    )
    assert abs(completed["x"] - moved["x"]) <= 4 and abs(completed["y"] - moved["y"]) <= 4, (
        moved["x"], moved["y"], completed["x"], completed["y"]
    )
    status = wait_text("执行完成（超时上限 20000ms）", timeout=6.0)
    assert any("t71-run-end" in t and t.startswith("日志：") for t in page_texts()), "脚本结束日志缺失"
    completed_shot = safe_shot("app-T71-overlay-completed.png")
    _, orange_c = assert_overlay_drawn(completed, completed_shot, "完成后悬浮窗")
    step(
        f"{DEVICE} API {API} 脚本完成：悬浮窗状态更新为“已完成”（标题={completed['title']}），"
        f"位置保持拖动后的 ({completed['x']},{completed['y']})，按钮切换为“关闭”（橙色按钮像素={orange_c[4]}），"
        "详情页状态“执行完成（超时上限 20000ms）”且日志含 t71-run-end"
    )

    # 点击“关闭”按钮：窗口移除，详情页状态保持完成
    cx, cy, _ = button_center(completed, completed_shot)
    assert cx > (completed["frame"][0] + completed["frame"][2]) // 2, (
        "关闭按钮应位于悬浮窗右侧", cx, completed["frame"]
    )
    _m3.tap(cx, cy, wait=0.0)
    wait_overlay(False, timeout=2.0)
    statuses = [t for t in page_texts() if t.startswith("状态：")]
    assert statuses and "执行完成" in statuses[0], statuses[:3]
    step(
        f"{DEVICE} API {API} 点击悬浮窗“关闭”按钮 ({cx},{cy}) 后窗口立即移除，不触发停止请求，"
        f"详情页状态保持“{statuses[0].splitlines()[0]}”"
    )
    _m3.launch_main()


def test_stop_button():
    name = "t71-stop.js"
    seed_script(name, 'log("t71-stop-start");\nsleep(12000);\nlog("t71-stop-end");\n')
    open_script_detail(name)
    wait_text("悬浮窗权限：已授权", timeout=6.0)
    tap_detail_button("执行脚本", wait=0.7)

    ov = wait_overlay(True, timeout=4.0, title=f"ScriptLiteFloating|运行中|{name}")
    wait_until(
        lambda: next((t for t in page_texts() if t.startswith("状态：运行中")), None),
        timeout=4.0,
        desc="详情页运行中状态",
    )
    wait_until(
        lambda: any("t71-stop-start" in t and t.startswith("日志：") for t in page_texts()) or None,
        timeout=5.0,
        desc="停止测试脚本启动日志",
    )
    shot = screencap_data()
    cx, cy, orange = button_center(ov, shot)
    l, t, r, b = ov["frame"]
    assert (cx, cy) != (ov["x"], ov["y"]), (cx, cy, ov)
    assert cx > (l + r) // 2 and t < cy < b, (cx, cy, ov["frame"])
    _m3.tap(cx, cy, wait=0.0)
    status = wait_until(
        lambda: next((t for t in page_texts() if "脚本已停止" in t and "stop 请求 1 次" in t), None),
        timeout=6.0,
        desc="悬浮窗停止后详情页状态",
    )
    assert "ScriptStoppedException" in status, status
    assert "响应耗时" in status, status
    stopped = wait_overlay(True, timeout=4.0, title=f"ScriptLiteFloating|已停止|{name}")
    time.sleep(0.3)
    stopped_shot = safe_shot("app-T71-overlay-stopped.png")
    _, orange_s = assert_overlay_drawn(stopped, stopped_shot, "已停止悬浮窗")
    log_text = next((t for t in page_texts() if t.startswith("日志：")), "")
    assert "sleep outcome=stopped" in log_text, log_text[:400]
    assert "[INFO] t71-stop-end" not in log_text, log_text[:400]
    step(
        f"{DEVICE} API {API} 停止按钮：点击悬浮窗橙色“停止”按钮中心 ({cx},{cy})（按钮像素={orange[4]}），"
        f"详情页状态“{status.splitlines()[0]}”，悬浮窗状态变为“已停止”（标题={stopped['title']}，"
        f"按钮仍可见像素={orange_s[4]}），日志含 sleep outcome=stopped 且无结束日志"
    )

    # 已停止后点击“关闭”按钮移除窗口
    cx2, cy2, _ = button_center(stopped, stopped_shot)
    _m3.tap(cx2, cy2, wait=0.0)
    wait_overlay(False, timeout=2.0)
    statuses = wait_until(
        lambda: [t for t in page_texts() if t.startswith("状态：") and "脚本已停止" in t and "stop 请求 1 次" in t]
        or None,
        timeout=4.0,
        desc="已停止后关闭悬浮窗详情页状态保持",
    )
    assert statuses, "关闭后详情页状态丢失"
    step(
        f"{DEVICE} API {API} 已停止后点击悬浮窗“关闭”按钮 ({cx2},{cy2}) 移除窗口；"
        "详情页状态与 stop 请求计数保持“stop 请求 1 次”不变"
    )
    _m3.launch_main()


def test_permission_revoked_while_running():
    assert get_overlay_mode() == "allow", f"权限撤销测试前需已授权，当前={get_overlay_mode()}"
    name = "t71-revoke.js"
    seed_script(name, 'log("t71-revoke-start");\nsleep(18000);\nlog("t71-revoke-end");\n')
    open_script_detail(name)
    wait_text("悬浮窗权限：已授权", timeout=6.0)
    tap_detail_button("执行脚本", wait=0.7)

    ov = wait_overlay(True, timeout=4.0, title=f"ScriptLiteFloating|运行中|{name}")
    wait_until(
        lambda: next((t for t in page_texts() if t.startswith("状态：运行中")), None),
        timeout=4.0,
        desc="详情页运行中状态",
    )
    assert ov["x"] == 100 and ov["y"] == 200, (ov["x"], ov["y"])

    set_overlay_mode("deny")
    assert get_overlay_mode() == "deny", get_overlay_mode()
    wait_overlay(False, timeout=4.0)

    def revoked_ready():
        texts = page_texts()
        if not any("悬浮窗权限：未授权" in t for t in texts):
            return None
        if not any("悬浮窗权限已被撤销，悬浮控制条已隐藏；脚本仍在运行" in t for t in texts):
            return None
        status_lines = [t for t in texts if t.startswith("状态：运行中")]
        return status_lines[0] if status_lines else None

    status = wait_until(revoked_ready, timeout=5.0, desc="权限撤销后详情页提示且脚本仍在运行")
    assert overlay_window() is None, "撤销权限后悬浮窗应保持移除状态"
    safe_shot("app-T71-overlay-revoked.png")

    # 通过快速滚动到按钮区定位详情页“停止脚本”，验证撤销权限后仍可通过详情页停止
    fast_scroll_down(5)
    nodes = _m3.ui_nodes()
    stop_btn = next(
        (n for n in nodes if n["text"] == "停止脚本" and n["bounds"][1] >= 0 and n["bounds"][3] <= screen_size()[1] + 1),
        None,
    )
    if stop_btn is None:
        fast_scroll_down(2)
        nodes = _m3.ui_nodes()
        stop_btn = _m3.find_text("停止脚本", nodes)
    assert stop_btn, f"撤销权限后找不到详情页停止按钮；文本={_m3.texts(nodes)[:40]}"
    sl, st, sr, sb = stop_btn["bounds"]
    _m3.tap((sl + sr) // 2, (st + sb) // 2, wait=0.0)

    def stopped_ready():
        texts = page_texts()
        stopped_lines = [t for t in texts if "脚本已停止" in t and "stop 请求 1 次" in t]
        ended_notice = [t for t in texts if "悬浮窗权限已被撤销，悬浮控制条已隐藏；脚本已结束。" in t]
        if not stopped_lines or not ended_notice:
            return None
        return stopped_lines[0], ended_notice[0]

    stopped_status, ended_notice = wait_until(
        stopped_ready, timeout=6.0, desc="撤销权限后详情页停止按钮仍有效且提示刷新为脚本已结束"
    )
    assert "ScriptStoppedException" in stopped_status, stopped_status
    texts = page_texts()
    log_text = next((t for t in texts if t.startswith("日志：")), "")
    assert "[INFO] t71-revoke-start" in log_text, log_text[:400]
    assert "[INFO] t71-revoke-end" not in log_text, log_text[:400]
    assert overlay_window() is None, "停止后仍残留悬浮窗"
    fast_scroll_up(5)
    safe_shot("app-T71-overlay-revoked-notice.png")
    step(
        f"{DEVICE} API {API} 权限撤销：运行中 appops deny SYSTEM_ALERT_WINDOW 后 4s 内悬浮窗安全移除"
        f"（原窗口 title={ov['title']}），详情页提示“悬浮窗权限已被撤销，悬浮控制条已隐藏；脚本仍在运行，"
        f"可在本页点击‘停止脚本’。”且状态保持“{status}”；点击详情页“停止脚本”正常停止"
        f"（stop 请求 1 次，响应耗时见状态），提示刷新为“脚本已结束”，无崩溃/无残留悬浮窗"
        "（截图 app-T71-overlay-revoked.png / app-T71-overlay-revoked-notice.png）"
    )
    _m3.launch_main()

def cleanup():
    try:
        _m3.launch_main()
    except Exception:
        pass
    clean_local_files()
    set_overlay_mode(_INITIAL_OVERLAY_MODE)
    restore_a11y()
    time.sleep(0.5)
    try:
        _m3.launch_main()
    except Exception:
        pass


def main():
    global DEVICE, API, _m3, _INITIAL_OVERLAY_MODE, _INITIAL_A11Y_SERVICES, _INITIAL_A11Y_ENABLED
    print("== :app T71 真机验收（悬浮控制条：状态/停止/拖动 + 权限撤销处理）==", flush=True)
    DEVICE = adb("shell", "getprop", "ro.product.model").strip()
    API = adb("shell", "getprop", "ro.build.version.sdk").strip()
    print(f"device: {DEVICE} API {API}", flush=True)
    print(f"wm size: {adb('shell', 'wm', 'size').strip()}", flush=True)
    apk_bytes = os.path.getsize(APK)
    apk_sha = hashlib.sha256(open(APK, "rb").read()).hexdigest()
    print(f"apk: {APK} bytes={apk_bytes} sha256={apk_sha}", flush=True)

    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import verify_app_M3 as m3mod
    _m3 = m3mod
    _m3.adb = adb
    _m3.shot = safe_shot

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
        # 测试前置：悬浮窗权限已授权（T70 已真机验证系统设置开关授权路径；T71 聚焦悬浮窗行为）
        set_overlay_mode("allow")
        assert get_overlay_mode() == "allow", get_overlay_mode()

        accept_privacy_and_enter_home()
        step(
            f"{DEVICE} API {API} 安装并进入主界面：隐私门禁通过，底部四页导航保留；"
            "测试前置悬浮窗权限=allow（真实绘制 TYPE_APPLICATION_OVERLAY 窗口）"
        )

        test_running_drag_complete_close()
        test_stop_button()
        test_permission_revoked_while_running()

        # 清理并核对空态与恢复状态
        clean_local_files()
        set_overlay_mode(_INITIAL_OVERLAY_MODE)
        restore_a11y()
        time.sleep(0.5)
        _m3.launch_main()
        tap_bottom_tab("脚本")
        wait_text("共 0 个脚本文件", timeout=5.0)
        tap_bottom_tab("模板")
        wait_text("共 0 个模板文件", timeout=5.0)
        _m3.launch_main()
        assert overlay_window() is None, "清理后不应残留悬浮窗"
        safe_shot("app-T71-home-final.png")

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
            "脚本页/模板页恢复空态、无悬浮窗残留，logcat -b crash 无本应用 FATAL"
        )
        print("RESULT: ALL PASS", flush=True)
    finally:
        cleanup()


if __name__ == "__main__":
    main()
