#!/usr/bin/env python3
""":app T29 真机验收脚本（应用内单矩形裁剪并保存 PNG，依赖 T28）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T29.py docs/evidence/app-T29-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T29-manifest-check.txt
    docs/evidence/app-T29-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       模板裁剪页 TemplateCropActivity exported=false；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 模板页 → 模板详情 → 点击“裁剪模板”进入应用内裁剪页（真实产品页面）；
    4. 在裁剪预览上拖动选择单个矩形，页面显示源图像素坐标/尺寸；
    5. 点击“保存裁剪”，保存为 templates/ 下 PNG，落盘字节可解码且尺寸与选区一致；
    6. 返回模板列表可扫描到裁剪产物（共 2 个模板）；
    7. 开启无障碍服务后，脚本调用 findImage("t29-src_crop.png", ...) 能加载裁剪模板
       （不抛 TEMPLATE_NOT_FOUND；未命中返回 null）；
    8. 关闭服务并清理注入文件后恢复空态；无崩溃、已安装版本正确。
"""
import hashlib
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

SOURCE_NAME = "t29-src.png"
CROPPED_NAME = "t29-src_crop.png"
SOURCE_W, SOURCE_H = 400, 300


def adb(*args, check=False):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    if check and r.returncode != 0:
        raise AssertionError(f"adb {' '.join(args)} 失败: {r.stderr.strip()}")
    return r.stdout


def run_as(*args, check=True):
    return adb("shell", "run-as", PKG, *args, check=check)


def make_png(w, h):
    rows = []
    for y in range(h):
        row = bytearray([0])
        for x in range(w):
            if (x // 50 + y // 50) % 2 == 0:
                r, g, b = 40, 130, 210
            else:
                r, g, b = 240, 190, 50
            if 80 <= x < 180 and 70 <= y < 160:
                r, g, b = 220, 60, 80
            row += bytes([r, g, b, 255])
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(t, d):
        c = t + d
        return struct.pack(">I", len(d)) + c + struct.pack(">I", zlib.crc32(c) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", ihdr)
        + chunk(b"IDAT", zlib.compress(raw, 9))
        + chunk(b"IEND", b"")
    )


def png_dimensions(data):
    assert data[:8] == b"\x89PNG\r\n\x1a\n", f"不是 PNG 文件: {data[:8]!r}"
    assert data[12:16] == b"IHDR", f"PNG 缺少 IHDR: {data[12:16]!r}"
    w, h = struct.unpack(">II", data[16:24])
    return w, h


def clean_local_files():
    for path in (
        f"{INTERNAL_FILES}/scripts",
        f"{INTERNAL_FILES}/templates",
    ):
        run_as("rm", "-rf", path, check=False)
    for path in (
        f"{EXTERNAL_FILES}/scripts",
        f"{EXTERNAL_FILES}/templates",
    ):
        adb("shell", "rm", "-rf", path, check=False)
    adb("shell", "rm", "-f", f"{TMP_DIR}/t29-*", check=False)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()

    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("badging 无 INTERNET", not any("INTERNET" in p for p in perms), perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
    ]
    for act in ("TemplateDetailActivity", "TemplateCropActivity", "ScriptDetailActivity", "StageBActivity"):
        m = re.search(
            r'android:name="(?:com\.scriptlite\.app\.)?' + act + r'"[^>]*?android:exported="false"',
            merged,
            re.S,
        )
        checks.append((f"{act} exported=false", m is not None, None))
    main_block = re.search(
        r'android:name="(?:com\.scriptlite\.app\.)?MainActivity".*?</activity>',
        merged,
        re.S,
    )
    checks.append(
        (
            "MainActivity label=@string/app_name",
            bool(main_block) and 'android:label="@string/app_name"' in main_block.group(0),
            None,
        )
    )

    lines = ["== ScriptLite :app T29 Manifest / 版本核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T29-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/版本核对存在失败项，见 docs/evidence/app-T29-manifest-check.txt"
    m3.step(f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、TemplateCropActivity exported=false")
    return version


def read_selection():
    for text in m3.texts():
        m = re.match(r"选区：\((\d+), (\d+)\) (\d+) × (\d+)", text)
        if m:
            return tuple(int(v) for v in m.groups())
    return None


def main():
    global m3
    print("== :app T29 真机验收（应用内单矩形裁剪并保存 PNG）==", flush=True)
    device = adb("shell", "getprop", "ro.product.model").strip()
    api = adb("shell", "getprop", "ro.build.version.sdk").strip()
    print(f"device: {device} API {api}", flush=True)
    print(f"wm size: {adb('shell', 'wm', 'size').strip()}", flush=True)
    apk_bytes = os.path.getsize(APK)
    apk_sha = hashlib.sha256(open(APK, "rb").read()).hexdigest()
    print(f"apk: {APK} bytes={apk_bytes} sha256={apk_sha}", flush=True)

    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import verify_app_M3 as m3
    import verify_app_stageB as stageb

    manifest_and_version_checks()

    # 未连接阶段要求服务处于关闭状态（pm clear 不会清掉 Settings.Secure 里的无障碍开关）
    if PKG in stageb.enabled_services():
        print("[settings] 检测到服务已开启，先关闭以保持初始状态", flush=True)
        stageb.toggle_service(LABEL, False)
    assert PKG not in stageb.enabled_services(), stageb.enabled_services()

    # ---------- 准备源模板 + 脚本种子 ----------
    os.makedirs("/tmp/opencode", exist_ok=True)
    local_png = "/tmp/opencode/t29-src.png"
    png_bytes = make_png(SOURCE_W, SOURCE_H)
    with open(local_png, "wb") as f:
        f.write(png_bytes)
    script_local = "/tmp/opencode/t29-load.js"
    with open(script_local, "w") as f:
        f.write(
            'log("start");\n'
            'try {\n'
            f'  var m = findImage("{CROPPED_NAME}", {{x:0,y:0,width:300,height:300}}, {{}});\n'
            '  log("load=" + (m === null ? "null" : "hit"));\n'
            '} catch (e) {\n'
            '  log("loadErr=" + e.message);\n'
            '}\n'
        )

    # ---------- 安装并清空数据（走隐私门禁） ----------
    print("[install] adb install -r " + APK, flush=True)
    print(adb("install", "-r", APK), end="", flush=True)
    adb("shell", "pm", "clear", PKG, check=True)
    time.sleep(1.0)
    clean_local_files()

    # 源模板注入应用内部 templates/（应用本地根目录之一，List 可扫描）
    adb("push", local_png, f"{TMP_DIR}/t29-src.png", check=True)
    run_as("mkdir", "-p", f"{INTERNAL_FILES}/templates", f"{INTERNAL_FILES}/scripts")
    run_as("cp", f"{TMP_DIR}/t29-src.png", f"{INTERNAL_FILES}/templates/{SOURCE_NAME}")
    adb("push", script_local, f"{TMP_DIR}/t29-load.js", check=True)
    run_as("cp", f"{TMP_DIR}/t29-load.js", f"{INTERNAL_FILES}/scripts/t29-load.js")
    print(f"[seed] 已注入 {SOURCE_NAME} ({SOURCE_W}x{SOURCE_H}) 与 t29-load.js", flush=True)

    # ---------- 1. 隐私门禁 → 主界面 ----------
    m3.launch_main()
    m3.require_text("隐私说明与权限清单")
    m3.forbid_text("首页")
    m3.shot("app-T29-privacy.png")
    m3.step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

    m3.tap_text("同意并进入", wait=1.5)
    nodes = m3.require_text("本地自动化脚本工具")
    for label in ("首页", "脚本", "模板", "关于"):
        assert any(t == label for t in m3.texts(nodes)), f"底部导航缺少 {label}: {m3.texts(nodes)[:40]}"
    m3.shot("app-T29-home.png")
    m3.step("同意隐私说明后进入主界面：底部四页导航保留")

    # ---------- 2. 模板页 → 详情 → 裁剪页 ----------
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.tap_text("刷新列表", wait=1.2)
    m3.require_text(SOURCE_NAME)
    m3.require_text("共 1 个模板文件")
    m3.require_text(f"{SOURCE_W}×{SOURCE_H}")
    m3.shot("app-T29-templates-list.png")
    m3.step(f"模板页扫描到 {SOURCE_NAME}（{SOURCE_W}×{SOURCE_H}）")

    m3.tap_text(SOURCE_NAME, wait=1.5)
    m3.require_text("预览")
    m3.require_text(f"{SOURCE_W} × {SOURCE_H}")
    m3.require_text("裁剪模板")
    m3.shot("app-T29-template-detail.png")
    m3.tap_text("裁剪模板", wait=1.5)
    m3.require_text("裁剪模板")
    m3.require_text(f"源模板：{SOURCE_NAME} · {SOURCE_W} × {SOURCE_H}")
    m3.require_text("选区：（未选择）")
    m3.require_text("保存裁剪")
    m3.shot("app-T29-crop-empty.png")
    m3.step("模板详情进入应用内裁剪页：显示源模板信息、未选择选区与“保存裁剪”按钮")

    # ---------- 3. 拖动选择单矩形 ----------
    nodes = m3.ui_nodes()
    crop_node = next(
        (n for n in nodes if n["desc"] == "裁剪选区预览" or n["text"] == "裁剪选区预览"),
        None,
    )
    assert crop_node, f"未找到裁剪预览控件；节点={[(n['text'], n['desc'], n['bounds']) for n in nodes[:20]]}"
    l, t, r, b = crop_node["bounds"]
    vw, vh = r - l, b - t
    scale = min(vw / SOURCE_W, vh / SOURCE_H)
    dw, dh = SOURCE_W * scale, SOURCE_H * scale
    dl = l + (vw - dw) / 2.0
    dt = t + (vh - dh) / 2.0
    x1 = int(dl + dw * 0.20)
    y1 = int(dt + dh * 0.25)
    x2 = int(dl + dw * 0.65)
    y2 = int(dt + dh * 0.70)
    print(f"[crop] view={crop_node['bounds']} display=({dl:.1f},{dt:.1f},{dw:.1f},{dh:.1f}) drag=({x1},{y1})->({x2},{y2})", flush=True)
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), "600")
    time.sleep(1.2)
    selection = read_selection()
    assert selection is not None, f"拖动后未显示选区；文本={m3.texts()[:40]}"
    sx, sy, sw, sh = selection
    assert 120 <= sw <= 240 and 90 <= sh <= 180, f"选区尺寸异常: {selection}"
    assert sx >= 0 and sy >= 0 and sx + sw <= SOURCE_W and sy + sh <= SOURCE_H, selection
    m3.shot("app-T29-crop-selected.png")
    m3.step(f"拖动选择单矩形成功：源图选区 ({sx},{sy}) {sw}×{sh}")

    # ---------- 4. 保存裁剪 PNG ----------
    m3.tap_text("保存裁剪", wait=1.5)
    m3.require_text(f"已保存：{CROPPED_NAME}")
    m3.shot("app-T29-crop-saved.png")
    remote = f"{EXTERNAL_FILES}/templates/{CROPPED_NAME}"
    listing = adb("shell", "ls", "-l", remote)
    assert CROPPED_NAME in listing, f"裁剪结果未落盘到 {remote}: {listing!r}"
    saved = subprocess.check_output(["adb", "exec-out", "cat", remote])
    sw2, sh2 = png_dimensions(saved)
    assert (sw2, sh2) == (sw, sh), f"裁剪 PNG 尺寸 {(sw2, sh2)} 与选区 {(sw, sh)} 不一致"
    print(f"[verify] {remote} 存在，PNG {sw2}x{sh2} sha256={hashlib.sha256(saved).hexdigest()}", flush=True)
    m3.step(f"保存裁剪成功：templates/{CROPPED_NAME} 为有效 PNG，尺寸 {sw2}×{sh2} 与选区一致")

    # ---------- 5. 返回模板列表可扫描到裁剪产物 ----------
    m3.keyevent("KEYCODE_BACK")  # 裁剪页 -> 模板详情
    m3.keyevent("KEYCODE_BACK")  # 模板详情 -> 模板列表（onResume 重扫）
    time.sleep(1.2)
    m3.require_text(SOURCE_NAME)
    m3.require_text(CROPPED_NAME)
    m3.require_text("共 2 个模板文件")
    m3.shot("app-T29-templates-after-crop.png")
    m3.step("返回模板列表：源模板与裁剪产物 t29-src_crop.png 均被扫描到（共 2 个）")

    # ---------- 6. 脚本可加载裁剪模板（需开启无障碍服务取帧） ----------
    enabled, _, _ = stageb.toggle_service(LABEL, True)
    assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
    m3.step("经系统无障碍设置页开启 ScriptLite，准备验证脚本加载裁剪模板")

    m3.open_script_detail("t29-load.js")
    status, logs = m3.run_script_and_read("t29-load.js")
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    assert not any("loadErr=" in ln for ln in logs), f"裁剪模板加载失败: {logs}"
    assert any(ln == "load=null" or ln == "load=hit" for ln in logs), f"缺少 load 结果日志: {logs}"
    m3.shot("app-T29-script-load.png")
    load_line = next(ln for ln in logs if ln.startswith("load="))
    m3.step(f"脚本调用 findImage({CROPPED_NAME!r}) 成功加载裁剪模板：{load_line}（未抛 TEMPLATE_NOT_FOUND）")

    # ---------- 7. 清理并恢复设备状态 ----------
    m3.scroll_to_top()
    enabled, _, _ = stageb.toggle_service(LABEL, False)
    assert f"{PKG}/" not in enabled and enabled.strip() in ("", "null"), enabled
    m3.shot("app-T29-after-cleanup-settings.png")

    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    m3.tap_text("脚本", wait=1.3, min_y=2500)
    m3.require_text("共 0 个脚本文件")
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.require_text("共 0 个模板文件")
    m3.tap_text("首页", wait=1.0, min_y=2500)
    m3.shot("app-T29-home-final.png")
    m3.step("关闭服务并清理注入/裁剪文件后：脚本页/模板页恢复空态，设备状态恢复初始")

    installed_version = ""
    for line in adb("shell", "dumpsys", "package", PKG).splitlines():
        if "versionName=" in line:
            installed_version = line.split("versionName=")[1].strip()
            break
    assert installed_version == EXPECTED_VERSION, installed_version
    m3.step(f"已安装 APK 版本号为 {installed_version}")

    crash = adb("logcat", "-b", "crash", "-d")
    bad = [line for line in crash.splitlines() if "FATAL EXCEPTION" in line or PKG in line]
    assert not bad, f"logcat crash 缓冲存在本应用崩溃记录: {bad[:10]}"
    print("[crash] logcat -b crash 无本应用 FATAL 记录", flush=True)

    print("RESULT: ALL PASS", flush=True)


if __name__ == "__main__":
    main()
