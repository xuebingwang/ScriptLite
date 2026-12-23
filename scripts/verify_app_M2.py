#!/usr/bin/env python3
""":app M2 真机验收脚本（脚本页/模板页真实列表骨架 + 版本 0.2.0-alpha）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    python3 -u scripts/verify_app_M2.py 2>&1 | tee docs/evidence/app-M2-真机验收.txt

依赖：adb 可用、设备已安装 :app 的 debug APK（脚本会 adb install -r 并 pm clear）。
证据输出：
    docs/evidence/app-M2-manifest-check.txt
    docs/evidence/app-M2-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       新增详情页 exported=false；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 脚本页空态（本地目录扫描为 0）→ 注入本地脚本后列表出现（并过滤非脚本扩展名）；
    4. 脚本详情/执行：正常脚本执行成功并输出日志、语法错误脚本分类为 ScriptEvaluationException；
    5. 模板页空态 → 注入本地模板后列表出现（带尺寸、过滤非图片）；
    6. 模板详情：图片预览解码成功并展示尺寸、提供裁剪入口；
    7. 清理注入的本地文件、检查无崩溃。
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

TAB_LABELS = ["首页", "脚本", "模板", "关于"]

# 通过 run-as 注入到应用本地目录的种子文件（仅验收用）
SCRIPT_SEEDS = {
    "hello.js": 'log("hello", 1 + 1);\n',
    "broken.js": "this is not javascript ((\n",
    "notes.dat": "not a script\n",
}
TEMPLATE_SEEDS = {
    "readme.md": "readme\n",
}
TEMPLATE_IMAGE_SEED = "demo.png"  # 由仓库内已有 PNG 推送（1264x2800）

INTERNAL = f"/data/data/{PKG}/files"
TMP_DIR = "/data/local/tmp"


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


def keyevent(code, wait=0.8):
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
    for _ in range(6):
        adb("shell", "rm", "-f", "/sdcard/window_dump.xml")
        out = adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml")
        if "dumped to" in out or "UI hierchary dumped" in out:
            xml = adb("shell", "cat", "/sdcard/window_dump.xml")
            if "<hierarchy" in xml:
                break
        time.sleep(0.5)
    out_nodes = []
    for m in re.finditer(r"<node [^>]*>", xml):
        n = m.group(0)

        def attr(name):
            a = re.search(r" " + name + r'="([^"]*)"', n)
            return a.group(1) if a else ""

        bm = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", attr("bounds"))
        if not bm:
            continue
        out_nodes.append(
            {
                "text": attr("text"),
                "desc": attr("content-desc"),
                "cls": attr("class"),
                "pkg": attr("package"),
                "bounds": tuple(int(v) for v in bm.groups()),
            }
        )
    return out_nodes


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


def tap_text(label, wait=0.8, min_y=0):
    nodes = ui_nodes()
    target = None
    for n in nodes:
        if n["text"] == label and n["bounds"][1] >= min_y:
            target = n
            break
    assert target, f"找不到可点击文本: {label!r}；当前文本={texts(nodes)[:40]}"
    l, t, r, b = target["bounds"]
    tap((l + r) // 2, (t + b) // 2, wait=wait)
    return target


def require_text(sub, nodes=None):
    nodes = nodes if nodes is not None else ui_nodes()
    assert any(sub in t for t in texts(nodes)), f"页面缺少文本 {sub!r}；当前文本={texts(nodes)[:40]}"
    return nodes


def forbid_text(sub, nodes=None):
    nodes = nodes if nodes is not None else ui_nodes()
    assert not any(sub in t for t in texts(nodes)), f"页面不应出现 {sub!r}；当前文本={texts(nodes)[:40]}"
    return nodes


def launch_main():
    adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
    time.sleep(1.6)


def run_as(*args, check=True):
    return adb("shell", "run-as", PKG, *args, check=check)


def seed_file(remote_name, content_path, subdir):
    """把本地种子文件推到 /data/local/tmp 再由 run-as 拷贝进应用本地目录。"""
    adb("push", content_path, f"{TMP_DIR}/m2-{remote_name}")
    run_as("cp", f"{TMP_DIR}/m2-{remote_name}", f"{INTERNAL}/{subdir}/{remote_name}")


def prepare_seed_files():
    os.makedirs("/tmp/opencode/m2", exist_ok=True)
    for name, content in SCRIPT_SEEDS.items():
        with open(f"/tmp/opencode/m2/{name}", "w") as f:
            f.write(content)
    for name, content in TEMPLATE_SEEDS.items():
        with open(f"/tmp/opencode/m2/{name}", "w") as f:
            f.write(content)
    # 模板图片：复用仓库已有 PNG（1264x2800）
    src = os.path.join(EVID, "app-stageB-privacy.png")
    assert os.path.exists(src), f"缺少模板图片来源: {src}"


def clean_local_files():
    run_as("rm", "-rf", f"{INTERNAL}/scripts", f"{INTERNAL}/templates", check=False)
    adb("shell", "rm", "-f", f"{TMP_DIR}/m2-*", check=False)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    launch = [l for l in badging.splitlines() if l.startswith("launchable-activity:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()

    checks = []
    checks.append(("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version))
    checks.append(("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label))
    checks.append(("launchable label == ScriptLite", "label='ScriptLite'" in launch, launch))
    checks.append(("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms))
    checks.append(("badging 无 INTERNET", not any("INTERNET" in p for p in perms), perms))
    checks.append(("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None))
    for act in ("ScriptDetailActivity", "TemplateDetailActivity", "StageBActivity"):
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
    main_ok = bool(main_block) and 'android:label="@string/app_name"' in main_block.group(0)
    checks.append(("MainActivity label=@string/app_name", main_ok, None))

    lines = ["== ScriptLite :app M2 Manifest / 版本核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-M2-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/版本核对存在失败项，见 docs/evidence/app-M2-manifest-check.txt"
    step(f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、详情页 exported=false")
    return version


def main():
    print("== :app M2 真机验收（脚本页/模板页真实列表骨架）==", flush=True)
    device = adb("shell", "getprop", "ro.product.model").strip()
    api = adb("shell", "getprop", "ro.build.version.sdk").strip()
    size = adb("shell", "wm", "size").strip()
    print(f"device: {device} API {api}", flush=True)
    print(f"wm size: {size}", flush=True)
    apk_bytes = os.path.getsize(APK)
    apk_sha = hashlib.sha256(open(APK, "rb").read()).hexdigest()
    print(f"apk: {APK} bytes={apk_bytes} sha256={apk_sha}", flush=True)

    version = manifest_and_version_checks()

    # ---------- 安装并清空数据（走隐私门禁） ----------
    print("[install] adb install -r " + APK, flush=True)
    print(adb("install", "-r", APK), end="", flush=True)
    adb("shell", "pm", "clear", PKG, check=True)
    time.sleep(1.0)
    clean_local_files()

    # ---------- 1. 隐私门禁 → 主界面 ----------
    launch_main()
    require_text("隐私说明与权限清单")
    forbid_text("首页")
    shot("app-M2-privacy.png")
    step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

    tap_text("同意并进入", wait=1.5)
    nodes = require_text("本地自动化脚本工具")
    for label in TAB_LABELS:
        assert any(t == label for t in texts(nodes)), f"底部导航缺少 {label}: {texts(nodes)[:40]}"
    shot("app-M2-home.png")
    step("同意隐私说明后进入主界面：底部四页导航保留（首页/脚本/模板/关于）")

    # ---------- 2. 脚本页空态 ----------
    tap_text("脚本", wait=1.3, min_y=2500)
    require_text("暂无脚本")
    require_text("共 0 个脚本文件")
    shot("app-M2-scripts-empty.png")
    step("脚本页空态：本地目录扫描为 0 时展示空态提示与刷新入口")

    # ---------- 3. 注入本地脚本后列表 ----------
    prepare_seed_files()
    run_as("mkdir", "-p", f"{INTERNAL}/scripts", f"{INTERNAL}/templates")
    for name in SCRIPT_SEEDS:
        seed_file(name, f"/tmp/opencode/m2/{name}", "scripts")
    seed_file(TEMPLATE_IMAGE_SEED, os.path.join(EVID, "app-stageB-privacy.png"), "templates")
    for name in TEMPLATE_SEEDS:
        seed_file(name, f"/tmp/opencode/m2/{name}", "templates")
    print("[seed] 已注入本地脚本 hello.js/broken.js/notes.dat 与模板 demo.png/readme.md", flush=True)

    tap_text("刷新列表", wait=1.5)
    require_text("hello.js")
    require_text("broken.js")
    forbid_text("notes.dat")
    require_text("共 2 个脚本文件")
    shot("app-M2-scripts-list.png")
    step("脚本页列表：扫描出 hello.js/broken.js（2 个），非脚本扩展名 notes.dat 被过滤")

    # ---------- 4. 脚本详情/执行 ----------
    tap_text("hello.js", wait=1.3)
    require_text("文件信息")
    require_text("执行脚本")
    require_text("内容预览")
    shot("app-M2-script-detail.png")
    tap_text("执行脚本", wait=2.5)
    require_text("状态：执行完成")
    nodes = require_text("hello 2")
    shot("app-M2-script-detail-run.png")
    step("脚本详情/执行：hello.js 执行完成，log 输出 “hello 2”")

    keyevent("KEYCODE_BACK")
    tap_text("broken.js", wait=1.3)
    tap_text("执行脚本", wait=2.5)
    require_text("状态：执行失败")
    require_text("ScriptEvaluationException")
    shot("app-M2-script-error.png")
    step("脚本执行异常分类：语法错误脚本返回 ScriptEvaluationException（类型化异常）")

    keyevent("KEYCODE_BACK")

    # ---------- 5. 模板页空态（先清空模板再看空态） ----------
    # 模板种子已在上面注入，因此这里先清理模板目录以验证空态，再重新注入。
    run_as("rm", "-rf", f"{INTERNAL}/templates", check=False)
    tap_text("模板", wait=1.3, min_y=2500)
    require_text("暂无模板")
    require_text("共 0 个模板文件")
    shot("app-M2-templates-empty.png")
    step("模板页空态：本地目录扫描为 0 时展示空态提示与刷新入口")

    # ---------- 6. 注入模板后列表 ----------
    run_as("mkdir", "-p", f"{INTERNAL}/templates")
    seed_file(TEMPLATE_IMAGE_SEED, os.path.join(EVID, "app-stageB-privacy.png"), "templates")
    for name in TEMPLATE_SEEDS:
        seed_file(name, f"/tmp/opencode/m2/{name}", "templates")
    tap_text("刷新列表", wait=1.5)
    require_text("demo.png")
    forbid_text("readme.md")
    require_text("共 1 个模板文件")
    require_text("1264×2800")
    shot("app-M2-templates-list.png")
    step("模板页列表：扫描出 demo.png（1264×2800），非图片扩展名 readme.md 被过滤")

    # ---------- 7. 模板详情预览/裁剪入口 ----------
    tap_text("demo.png", wait=1.5)
    require_text("预览")
    require_text("1264 × 2800")
    require_text("裁剪模板")
    require_text("返回")
    shot("app-M2-template-detail.png")
    step("模板详情：图片预览解码成功并展示尺寸 1264 × 2800，提供裁剪入口（T29）")

    keyevent("KEYCODE_BACK")

    # ---------- 8. 清理与收尾 ----------
    clean_local_files()
    time.sleep(0.5)
    launch_main()
    tap_text("脚本", wait=1.3, min_y=2500)
    require_text("共 0 个脚本文件")
    tap_text("模板", wait=1.3, min_y=2500)
    require_text("共 0 个模板文件")
    tap_text("首页", wait=1.0, min_y=2500)
    shot("app-M2-home-final.png")
    step("清理注入的本地文件后，脚本页/模板页恢复空态")

    installed_version = ""
    for line in adb("shell", "dumpsys", "package", PKG).splitlines():
        if "versionName=" in line:
            installed_version = line.split("versionName=")[1].strip()
            break
    assert installed_version == EXPECTED_VERSION, installed_version
    step(f"已安装 APK 版本号为 {installed_version}")

    crash = adb("logcat", "-b", "crash", "-d")
    bad = [line for line in crash.splitlines() if "FATAL EXCEPTION" in line or PKG in line]
    assert not bad, f"logcat crash 缓冲存在本应用崩溃记录: {bad[:10]}"
    print("[crash] logcat -b crash 无本应用 FATAL 记录", flush=True)

    print("RESULT: ALL PASS", flush=True)


if __name__ == "__main__":
    main()
