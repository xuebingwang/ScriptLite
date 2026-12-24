#!/usr/bin/env python3
""":app T28 真机验收脚本（外部导入 PNG 到 templates/，SAF 文件选择器）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T28.py docs/evidence/app-T28-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T28-manifest-check.txt
    docs/evidence/app-T28-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       模板详情/裁剪页 exported=false；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 模板页空态（共 0 个模板文件）展示“导入模板”入口；
    4. 点击“导入模板”打开系统 SAF 文件选择器，在 Downloads 中选择测试 PNG 并导入；
    5. 导入成功（页面显示“已导入：<文件名>”+ 列表展示尺寸）、文件落盘到应用本地 templates/ 且字节一致；
    6. 清理导入文件与临时文件后恢复空态；无崩溃、已安装版本正确。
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

INTERNAL_FILES = f"/data/data/{PKG}/files"
EXTERNAL_FILES = f"/storage/emulated/0/Android/data/{PKG}/files"
TMP_DIR = "/data/local/tmp"

IMPORT_NAME = "scriptlite-t28-import.png"
IMPORT_W, IMPORT_H = 64, 48
DOWNLOAD_REMOTE = f"/sdcard/Download/{IMPORT_NAME}"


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
            if (x // 16 + y // 16) % 2 == 0:
                r, g, b = 30, 120, 220
            else:
                r, g, b = 250, 200, 40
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
    adb("shell", "rm", "-f", DOWNLOAD_REMOTE, f"{TMP_DIR}/t28-*", check=False)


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

    lines = ["== ScriptLite :app T28 Manifest / 版本核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T28-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/版本核对存在失败项，见 docs/evidence/app-T28-manifest-check.txt"
    m3.step(f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、TemplateCropActivity exported=false")
    return version


def pick_in_documents(target_name):
    """在系统 SAF 文件选择器（DocumentsUI）中打开 Downloads 并点击目标文件。"""
    navigated = False
    for attempt in range(16):
        nodes = m3.ui_nodes()
        for n in nodes:
            label = f"{n['text']} {n['desc']}"
            if target_name in label:
                l, t, r, b = n["bounds"]
                m3.tap((l + r) // 2, (t + b) // 2, wait=1.8)
                return
        pick = None
        # 优先点击 Downloads/下载 根目录条目（导航抽屉展开时）
        for n in nodes:
            label = f"{n['text']} {n['desc']}".strip()
            if re.search(r"^(Downloads|下载|下载内容)$", label, re.I):
                pick = n
                break
        # 否则点击打开导航抽屉 / 显示根目录的按钮
        if pick is None:
            for n in nodes:
                label = f"{n['text']} {n['desc']}"
                if re.search(r"Show roots|显示根|显示根目录|根目录|打开导航|导航抽屉|菜单", label, re.I):
                    pick = n
                    break
        if pick is not None:
            l, t, r, b = pick["bounds"]
            m3.tap((l + r) // 2, (t + b) // 2, wait=1.2)
            navigated = True
            continue
        # 列表可能需要滚动
        adb("shell", "input", "swipe", "632", "1900", "632", "900", "300")
        time.sleep(0.8)
    raise AssertionError(
        f"SAF 选择器中未能找到 {target_name!r}（navigated={navigated}）；当前文本={m3.texts()[:50]}"
    )


def main():
    global m3
    print("== :app T28 真机验收（外部导入 PNG 到 templates/）==", flush=True)
    device = adb("shell", "getprop", "ro.product.model").strip()
    api = adb("shell", "getprop", "ro.build.version.sdk").strip()
    print(f"device: {device} API {api}", flush=True)
    print(f"wm size: {adb('shell', 'wm', 'size').strip()}", flush=True)
    apk_bytes = os.path.getsize(APK)
    apk_sha = hashlib.sha256(open(APK, "rb").read()).hexdigest()
    print(f"apk: {APK} bytes={apk_bytes} sha256={apk_sha}", flush=True)

    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import verify_app_M3 as m3

    manifest_and_version_checks()

    # ---------- 准备测试 PNG 并推到设备 Downloads ----------
    os.makedirs("/tmp/opencode", exist_ok=True)
    local_png = "/tmp/opencode/t28-import.png"
    png_bytes = make_png(IMPORT_W, IMPORT_H)
    with open(local_png, "wb") as f:
        f.write(png_bytes)
    # ---------- 安装并清空数据（走隐私门禁） ----------
    print("[install] adb install -r " + APK, flush=True)
    print(adb("install", "-r", APK), end="", flush=True)
    adb("shell", "pm", "clear", PKG, check=True)
    time.sleep(1.0)
    clean_local_files()
    adb("shell", "mkdir", "-p", "/sdcard/Download", check=False)
    adb("push", local_png, f"/sdcard/Download/{IMPORT_NAME}", check=True)
    print(f"[seed] 已推送测试 PNG 到 {DOWNLOAD_REMOTE} ({len(png_bytes)} bytes)", flush=True)

    # ---------- 1. 隐私门禁 → 主界面 ----------
    m3.launch_main()
    m3.require_text("隐私说明与权限清单")
    m3.forbid_text("首页")
    m3.shot("app-T28-privacy.png")
    m3.step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

    m3.tap_text("同意并进入", wait=1.5)
    nodes = m3.require_text("本地自动化脚本工具")
    for label in ("首页", "脚本", "模板", "关于"):
        assert any(t == label for t in m3.texts(nodes)), f"底部导航缺少 {label}: {m3.texts(nodes)[:40]}"
    m3.shot("app-T28-home.png")
    m3.step("同意隐私说明后进入主界面：底部四页导航保留")

    # ---------- 2. 模板页空态 + 导入入口 ----------
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.require_text("暂无模板")
    m3.require_text("共 0 个模板文件")
    m3.require_text("导入模板")
    m3.shot("app-T28-templates-empty.png")
    m3.step("模板页空态展示“导入模板”入口（共 0 个模板文件）")

    # ---------- 3. SAF 导入 PNG ----------
    m3.tap_text("导入模板", wait=1.8)
    top = m3.top_resumed_activity()
    print(f"[picker] topResumedActivity={top}", flush=True)
    m3.shot("app-T28-picker.png")
    pick_in_documents(IMPORT_NAME)
    time.sleep(1.2)
    nodes = m3.require_text(f"已导入：{IMPORT_NAME}")
    m3.require_text(IMPORT_NAME, nodes)
    m3.require_text("共 1 个模板文件", nodes)
    m3.require_text(f"{IMPORT_W}×{IMPORT_H}", nodes)
    m3.shot("app-T28-imported.png")
    m3.step(f"系统文件选择器导入成功：页面显示“已导入：{IMPORT_NAME}”，列表展示 {IMPORT_W}×{IMPORT_H}")

    # ---------- 4. 落盘核对（应用外部私有目录 templates/） ----------
    remote = f"{EXTERNAL_FILES}/templates/{IMPORT_NAME}"
    listing = adb("shell", "ls", "-l", remote)
    assert IMPORT_NAME in listing, f"导入文件未落盘到 {remote}: {listing!r}"
    data = subprocess.check_output(["adb", "exec-out", "cat", remote])
    assert data == png_bytes, f"导入文件字节与应用内落盘不一致: got {len(data)} bytes, expected {len(png_bytes)}"
    print(f"[verify] {remote} 存在且字节一致 sha256={hashlib.sha256(data).hexdigest()}", flush=True)
    m3.step("导入文件已落盘到应用本地 templates/，字节与源 PNG 完全一致")

    # ---------- 5. 清理与收尾 ----------
    clean_local_files()
    time.sleep(0.5)
    m3.tap_text("刷新列表", wait=1.3)
    m3.require_text("暂无模板")
    m3.require_text("共 0 个模板文件")
    m3.shot("app-T28-templates-cleanup.png")
    m3.tap_text("首页", wait=1.0, min_y=2500)
    m3.shot("app-T28-home-final.png")
    m3.step("清理导入文件与临时文件后，模板页恢复空态")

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
