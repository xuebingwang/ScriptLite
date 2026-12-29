#!/usr/bin/env python3
""":app T60 真机验收脚本（scripts/ 目录 CRUD + 脚本列表删除/刷新 + T65 模板删除收口）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T60.py docs/evidence/app-T60-真机验收.txt

验收内容：
    1. Manifest/源码核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       ScriptEditorActivity/ScriptDetailActivity/TemplateDetailActivity/TemplateCropActivity exported=false；
       ScriptStore 提供 create/save/rename/delete/saveNamedScript，同目录临时文件原子替换、
       重名追加 `_2/_3`、路径穿越/路径分隔符/隐藏文件拒绝、路径越界校验；
       LocalLibrary 既有扫描/排序/详情只读行为保留并新增 deleteTemplate 越界校验；
       ScriptListFragment 提供新建脚本入口、编辑入口、删除二次确认与刷新；
       TemplateListFragment 提供删除二次确认；20 项公开 API 不变、无新增依赖/自检页/OpenCV；
    2. 脚本列表空态（共 0 个脚本文件）→ 新建脚本（new_script.js 空文件落盘）→ 返回列表刷新；
    3. 重名新建自动追加后缀（new_script_2.js）并在状态中提示；
    4. 路径穿越拒绝：`../evil.js` 新建被拒（错误提示 + 磁盘/越界目录均无文件）；
    5. 保存内容：在编辑器中输入 `var a = 1` 保存到磁盘，校验字节/字符完全一致；
    6. 重命名：new_script_2.js → renamed.js，旧文件消失、新文件存在、列表刷新一致；
    7. 删除：取消不删除；确认删除后磁盘文件消失、列表刷新与“已删除”提示；全部删除后恢复
       空态（共 0 个脚本文件 / 暂无脚本）；
    8. T65 模板删除：注入 1 个 PNG 模板 → 模板列表可见 → 确认删除后磁盘消失、恢复空态
       （共 0 个模板文件 / 暂无模板）；
    9. 清理脚本/模板/临时文件，恢复空态，logcat -b crash 无本应用 FATAL。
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
INTERNAL_SCRIPTS_DIR = f"{INTERNAL_FILES}/scripts"
INTERNAL_TEMPLATES_DIR = f"{INTERNAL_FILES}/templates"
# LocalLibrary.primaryRoot 优先 getExternalFilesDir(null)，CRUD/新脚本/新模板落在这里；
# 扫描同时覆盖内部目录，因此清理与越界校验两个目录都检查。
SCRIPTS_DIR = f"{EXTERNAL_FILES}/scripts"
TEMPLATES_DIR = f"{EXTERNAL_FILES}/templates"
BUILD_TMP = "/tmp/opencode/t60-accept"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "exists", "waitExist",
    "click", "swipe", "longPress", "sleep",
]


def adb(*args, check=False):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=30)
    except subprocess.TimeoutExpired as e:
        raise AssertionError(f"adb {' '.join(args)} 超时（设备可能已掉线）") from e
    if check and r.returncode != 0:
        raise AssertionError(f"adb {' '.join(args)} 失败: {r.stderr.strip()}")
    return r.stdout


def run_as(*args, check=True):
    return adb("shell", "run-as", PKG, *args, check=check)


def safe_shot(name):
    data = subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=30)
    path = os.path.join(EVID, name)
    with open(path, "wb") as f:
        f.write(data)
    print(f"[screenshot] {path} ({len(data)} bytes)", flush=True)
    return data


def clean_local_files():
    for path in (SCRIPTS_DIR, TEMPLATES_DIR, INTERNAL_SCRIPTS_DIR, INTERNAL_TEMPLATES_DIR):
        run_as("rm", "-rf", path, check=False)
    for path in (f"{EXTERNAL_FILES}/scripts", f"{EXTERNAL_FILES}/templates"):
        adb("shell", "rm", "-rf", path, check=False)
    adb("shell", "rm", "-f", f"{TMP_DIR}/t60-*", check=False)


def list_names(dir_path):
    out = run_as("ls", "-1", dir_path, check=False)
    return [line.strip() for line in out.splitlines() if line.strip() and "No such file" not in line]


def read_text(path):
    r = subprocess.run(
        ["adb", "shell", "run-as", PKG, "cat", path],
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert r.returncode == 0, f"读取失败 {path}: {r.stderr.strip()}"
    return r.stdout


def file_exists(path):
    out = run_as("ls", path, check=False)
    return bool(out.strip()) and "No such file" not in out


def make_png(w, h):
    rows = []
    for y in range(h):
        row = bytearray([0])
        for x in range(w):
            if (x // 8 + y // 8) % 2 == 0:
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


def seed_file(local_name, content, remote_dir, remote_name):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, local_name)
    with open(local, "wb" if isinstance(content, bytes) else "w") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/{local_name}", check=True)
    run_as("mkdir", "-p", remote_dir, check=True)
    run_as("cp", f"{TMP_DIR}/{local_name}", f"{remote_dir}/{remote_name}", check=True)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    store_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptStore.kt").read()
    library_src = open("app/src/main/kotlin/com/scriptlite/app/LocalLibrary.kt").read()
    script_list_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptListFragment.kt").read()
    template_list_src = open("app/src/main/kotlin/com/scriptlite/app/TemplateListFragment.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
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

    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "ScriptEditorActivity / ScriptDetailActivity / Template 详情与裁剪页 exported=false",
            all(
                re.search(
                    r'android:name="(?:com\.scriptlite\.app\.)?' + act + r'"[^>]*?android:exported="false"',
                    merged,
                    re.S,
                ) is not None
                for act in ("ScriptEditorActivity", "ScriptDetailActivity", "TemplateDetailActivity", "TemplateCropActivity")
            ),
            None,
        ),
        (
            "ScriptStore 提供 create/save/rename/delete/saveNamedScript 且复用 LocalLibrary.scriptsDir",
            "object ScriptStore" in store_src
            and "LocalLibrary.scriptsDir(context)" in store_src
            and "fun createScript(context: Context, rawName: String, content: String): File" in store_src
            and "fun saveScript(context: Context, file: File, content: String): File" in store_src
            and "fun saveNamedScript(context: Context, rawName: String, content: String): File" in store_src
            and "fun renameScript(context: Context, file: File, rawNewName: String): File" in store_src
            and "fun deleteScript(context: Context, file: File): Boolean" in store_src,
            None,
        ),
        (
            "ScriptStore 原子写入（同目录临时文件 + fsync + 原子改名 + 失败清理）",
            "File(parent, \".${dest.name}.${System.nanoTime()}.tmp\")" in store_src
            and "out.fd.sync()" in store_src
            and "StandardCopyOption.ATOMIC_MOVE" in store_src
            and "StandardCopyOption.REPLACE_EXISTING" in store_src
            and "if (tmp.exists()) tmp.delete()" in store_src,
            None,
        ),
        (
            "ScriptStore 重名追加 _2/_3 且重命名冲突不覆盖",
            "private fun uniqueName(dir: File, requestedName: String): String" in store_src
            and "\"${base}_$index$extension\"" in store_src
            and "同名脚本已存在：$newName" in store_src
            and "canonicalDest.exists()" in store_src,
            None,
        ),
        (
            "ScriptStore 路径穿越/分隔符/隐藏文件拒绝与 scripts 目录越界校验",
            'trimmed.contains("..")' in store_src
            and "trimmed.contains('/') || trimmed.contains('\\\\')" in store_src
            and "trimmed.startsWith('.')" in store_src
            and "canonicalDest.parentFile != canonicalDir" in store_src
            and "canonicalDest.parentFile != canonicalParent" in store_src
            and "private fun requireScriptFile(context: Context, file: File): File" in store_src
            and "不在本地 scripts/ 目录内" in store_src,
            None,
        ),
        (
            "LocalLibrary 保留既有扫描/排序/详情并新增 deleteTemplate（templates 越界拒绝）",
            "fun scanScripts(context: Context): List<ScriptEntry>" in library_src
            and "fun scanTemplates(context: Context): List<TemplateEntry>" in library_src
            and "fun isUnderRoots(context: Context, file: File): Boolean" in library_src
            and "fun deleteTemplate(context: Context, file: File): Boolean" in library_src
            and "不在本地 templates/ 目录内" in library_src
            and "模板扩展名不支持" in library_src,
            None,
        ),
        (
            "脚本列表页：新建入口/行内编辑/删除二次确认/ScriptStore 删除/刷新",
            "id = R.id.script_list_new" in script_list_src
            and "script_list_new" in ids_src
            and "ScriptEditorActivity::class.java" in script_list_src
            and "contentDescription = \"编辑脚本 ${entry.name}\"" in script_list_src
            and "contentDescription = \"删除脚本 ${entry.name}\"" in script_list_src
            and "ScriptStore.deleteScript(context, entry.file)" in script_list_src
            and 'setPositiveButton("确认删除")' in script_list_src
            and "已删除：${entry.name}" in script_list_src,
            None,
        ),
        (
            "模板列表页：删除二次确认/deleteTemplate/刷新",
            "LocalLibrary.deleteTemplate(context, entry.file)" in template_list_src
            and 'setPositiveButton("确认删除")' in template_list_src
            and "已删除：${entry.name}" in template_list_src,
            None,
        ),
        (
            "详情页保留执行/停止/清空日志与日志面板，并提供编辑脚本入口",
            "script_detail_log" in detail_src
            and "script_detail_log_clear" in detail_src
            and "script_detail_edit" in detail_src
            and "ScriptEditorActivity::class.java" in detail_src,
            None,
        ),
        (
            "公开 API 白名单保持 20 项不变",
            pub_apis == PUBLIC_APIS,
            pub_apis,
        ),
        (
            "无新增自检页/OpenCV/新依赖（quickjs 仍为 1.1.4）",
            not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T60Activity.kt")
            and "T60Activity" not in merged
            and "T61Activity" not in merged
            and "opencv" not in gradle_text.lower()
            and 'quickjs = "1.1.4"' in gradle_text,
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

    lines = ["== ScriptLite :app T60/T65 Manifest / 脚本 CRUD 与模板删除核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T60-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/源码核对存在失败项，见 docs/evidence/app-T60-manifest-check.txt"
    m3.step(
        f"Manifest/源码核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET；"
        "ScriptStore CRUD/原子写入/重名追加/路径穿越拒绝；LocalLibrary deleteTemplate；"
        "脚本列表新建/编辑/删除确认/刷新；模板列表删除确认；详情页入口保留；"
        "20 项公开 API 不变；无自检页/新依赖"
    )
    return version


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


def page_texts():
    return m3.texts(m3.ui_nodes())


def wait_text(sub, timeout=8.0):
    return wait_until(
        lambda: any(sub in t for t in page_texts()) or None,
        timeout=timeout,
        desc=f"页面文本 {sub!r}",
    )


def require_absent(sub):
    texts = page_texts()
    # 仅检查独立展示的列表标题/文本节点，排除“已删除：xxx”等提示语中包含的文件名。
    assert not any(sub in t for t in texts if len(t) < 80 and not t.startswith(("已删除：", "本地脚本目录：", "状态：", "错误："))), \
        f"页面不应出现 {sub!r}: {texts[:40]}"


def editor_status():
    for n in m3.ui_nodes():
        t = n["text"]
        if t.startswith("状态：") or t.startswith("错误："):
            return t
    return None


def wait_status(predicate, timeout=8.0, desc="编辑器状态"):
    def probe():
        st = editor_status()
        if st and predicate(st):
            return st
        return None

    return wait_until(probe, timeout=timeout, desc=desc)


def wait_status_contains(sub, timeout=8.0):
    return wait_status(lambda st: sub in st, timeout=timeout, desc=f"编辑器状态包含 {sub!r}")


def current_edit_text():
    node = next((n for n in m3.ui_nodes() if "EditText" in n["cls"]), None)
    assert node, f"找不到编辑器名称输入框；文本={page_texts()[:40]}"
    return node


def set_editor_name(value):
    node = current_edit_text()
    l, t, r, b = node["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=0.4)
    # 光标移到末尾后批量退格清空已有名称
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END", *(["KEYCODE_DEL"] * 80))
    time.sleep(0.25)
    if value:
        adb("shell", "input", "text", value.replace(" ", "%s"))
    time.sleep(0.45)


def focus_webview_and_type(value):
    node = next(
        (
            n
            for n in m3.ui_nodes()
            if "WebView" in n["cls"] or n["desc"] == "WebView 脚本编辑器"
        ),
        None,
    )
    assert node, f"找不到 WebView 编辑器节点；文本={page_texts()[:40]}"
    l, t, r, b = node["bounds"]
    assert r - l > 100 and b - t > 100, f"WebView 区域异常: {node['bounds']}"
    m3.tap(l + min(60, (r - l) // 4), t + min(60, (b - t) // 4), wait=0.9)
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    if value:
        adb("shell", "input", "text", value.replace(" ", "%s"))
    time.sleep(0.6)


def tap_row_action(name, action):
    nodes = m3.ui_nodes()
    title = next((n for n in nodes if n["text"] == name), None)
    assert title, f"列表行未找到 {name!r}；文本={m3.texts(nodes)[:40]}"
    ty = title["bounds"][1]
    candidates = [
        n
        for n in nodes
        if n["text"] == action and -80 <= n["bounds"][1] - ty <= 700
    ]
    assert candidates, f"未找到 {name!r} 行内的 {action!r} 按钮；文本={m3.texts(nodes)[:40]}"
    target = min(candidates, key=lambda n: abs(n["bounds"][1] - ty))
    l, t, r, b = target["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=0.9)


_SCREEN = None


def screen_size():
    global _SCREEN
    if _SCREEN is None:
        out = adb("shell", "wm", "size")
        m = re.search(r"(\d+)x(\d+)", out)
        assert m, f"无法解析屏幕尺寸: {out!r}"
        _SCREEN = (int(m.group(1)), int(m.group(2)))
    return _SCREEN


def tap_tab(label, wait=1.3):
    _, h = screen_size()
    m3.tap_text(label, wait=wait, min_y=int(h * 0.85))


def open_scripts_page():
    m3.launch_main()
    tap_tab("脚本")


def open_templates_page():
    m3.launch_main()
    tap_tab("模板")


def open_new_editor_from_list():
    open_scripts_page()
    m3.tap_text("新建脚本", wait=1.4)
    wait_status_contains("新建脚本", timeout=8.0)
    assert current_edit_text()["text"] == "new_script.js", f"默认脚本名异常: {current_edit_text()}"


def return_from_editor_to_list():
    m3.tap_text("返回", wait=1.4)


def test_script_crud():
    open_scripts_page()
    wait_text("共 0 个脚本文件")

    # 1) 新建默认脚本
    open_new_editor_from_list()
    m3.tap_text("新建脚本", wait=1.4)
    st = wait_status_contains("已新建 new_script.js")
    assert "空文件" in st, st
    assert list_names(SCRIPTS_DIR) == ["new_script.js"], list_names(SCRIPTS_DIR)
    assert read_text(f"{SCRIPTS_DIR}/new_script.js") == "", "新建脚本应为空文件"
    m3.shot("app-T60-editor-new.png")
    return_from_editor_to_list()
    wait_text("共 1 个脚本文件")
    wait_text("new_script.js")
    m3.step("脚本列表空态 → 编辑器新建 new_script.js（空文件落盘）→ 返回列表自动刷新为 1 个脚本")

    # 2) 重名新建自动追加 _2
    open_new_editor_from_list()
    m3.tap_text("新建脚本", wait=1.4)
    st = wait_status_contains("已新建 new_script_2.js")
    assert "重名已自动追加后缀" in st, st
    assert current_edit_text()["text"] == "new_script_2.js", current_edit_text()["text"]
    names = sorted(list_names(SCRIPTS_DIR))
    assert names == ["new_script.js", "new_script_2.js"], names
    return_from_editor_to_list()
    wait_text("共 2 个脚本文件")
    wait_text("new_script_2.js")
    m3.step("重名新建自动追加后缀：new_script.js 已存在时新建落盘为 new_script_2.js，状态提示重名改名")

    # 3) 路径穿越拒绝
    open_new_editor_from_list()
    set_editor_name("../evil.js")
    m3.tap_text("新建脚本", wait=1.2)
    st = wait_until(
        lambda: (editor_status() if (editor_status() or "").startswith("错误：") else None),
        timeout=6.0,
        desc="路径穿越错误提示",
    )
    assert "脚本名非法" in st and "路径穿越" in st, st
    assert not file_exists(f"{SCRIPTS_DIR}/evil.js"), "越界脚本不应落盘到 external scripts/"
    assert not file_exists(f"{INTERNAL_SCRIPTS_DIR}/evil.js"), "越界脚本不应落盘到 internal scripts/"
    assert not file_exists(f"{INTERNAL_FILES}/evil.js"), "越界脚本不应落盘到 internal files/"
    assert not file_exists(f"{EXTERNAL_FILES}/evil.js"), "越界脚本不应落盘到 external files/"
    assert sorted(list_names(SCRIPTS_DIR)) == ["new_script.js", "new_script_2.js"], list_names(SCRIPTS_DIR)
    m3.shot("app-T60-path-traversal-reject.png")

    # 同页验证分隔符路径也被拒绝（改名入口）
    set_editor_name("sub/dir.js")
    m3.tap_text("新建脚本", wait=1.2)
    st = wait_until(
        lambda: (editor_status() if "路径分隔符" in (editor_status() or "") else None),
        timeout=6.0,
        desc="路径分隔符错误提示",
    )
    assert st.startswith("错误："), st
    assert not file_exists(f"{SCRIPTS_DIR}/dir.js"), "分隔符脚本不应落盘"
    return_from_editor_to_list()
    wait_text("共 2 个脚本文件")
    m3.step("路径穿越拒绝：`../evil.js` 与 `sub/dir.js` 均被校验拒绝并显示错误提示，磁盘无越界/新增文件")

    # 4) 编辑 Existing new_script_2.js：输入内容保存 + 重命名
    tap_row_action("new_script_2.js", "编辑")
    wait_status_contains("已打开 new_script_2.js", timeout=8.0)
    focus_webview_and_type("var a = 1")
    st = wait_status_contains("未保存修改", timeout=6.0)
    assert st == "状态：未保存修改（9 字符）", st
    set_editor_name("renamed.js")
    m3.tap_text("重命名", wait=1.2)
    st = wait_status_contains("已重命名 new_script_2.js → renamed.js", timeout=6.0)
    assert not file_exists(f"{SCRIPTS_DIR}/new_script_2.js"), "重命名后旧文件未删除"
    assert file_exists(f"{SCRIPTS_DIR}/renamed.js"), "重命名后新文件不存在"
    assert read_text(f"{SCRIPTS_DIR}/renamed.js") == "", "保存前重命名不应写入未保存的编辑内容"
    m3.tap_text("保存脚本", wait=1.3)
    st = wait_status_contains("已保存 renamed.js", timeout=6.0)
    assert "9 字符" in st, st
    disk = read_text(f"{SCRIPTS_DIR}/renamed.js")
    assert disk == "var a = 1", f"保存内容与磁盘不一致: {disk!r}"
    m3.shot("app-T60-editor-save-rename.png")
    return_from_editor_to_list()
    wait_text("共 2 个脚本文件")
    wait_text("renamed.js")
    require_absent("new_script_2.js")
    m3.step(
        "编辑器输入 `var a = 1` → 重命名 new_script_2.js → renamed.js（旧文件消失/新文件存在）→ "
        "保存后磁盘内容逐字符一致；返回列表显示 renamed.js 且无旧名"
    )

    # 5) 删除：取消不删，确认删除并刷新，最后恢复空态
    open_scripts_page()
    tap_row_action("renamed.js", "删除")
    wait_text("删除脚本？")
    m3.tap_text("取消", wait=0.8)
    wait_text("共 2 个脚本文件")
    assert file_exists(f"{SCRIPTS_DIR}/renamed.js"), "取消删除后文件不应消失"

    tap_row_action("renamed.js", "删除")
    wait_text("删除脚本？")
    m3.tap_text("确认删除", wait=1.3)
    wait_text("共 1 个脚本文件")
    wait_text("已删除：renamed.js")
    require_absent("renamed.js")
    assert not file_exists(f"{SCRIPTS_DIR}/renamed.js"), "确认删除后磁盘文件仍存在"
    assert list_names(SCRIPTS_DIR) == ["new_script.js"], list_names(SCRIPTS_DIR)
    m3.shot("app-T60-delete-notice.png")

    tap_row_action("new_script.js", "删除")
    wait_text("删除脚本？")
    m3.tap_text("确认删除", wait=1.3)
    wait_text("共 0 个脚本文件")
    wait_text("暂无脚本")
    assert list_names(SCRIPTS_DIR) == [], list_names(SCRIPTS_DIR)
    assert not file_exists(f"{SCRIPTS_DIR}/new_script.js"), "最后脚本未从磁盘删除"
    m3.shot("app-T60-empty-after-delete.png")
    m3.step(
        "删除：取消保留文件；确认删除后磁盘删除、显示“已删除：renamed.js”并刷新；"
        "删除全部脚本后恢复空态（共 0 个脚本文件 / 暂无脚本）"
    )


def test_template_delete():
    png = make_png(16, 16)
    seed_file("t60-del.png", png, TEMPLATES_DIR, "t60-del.png")
    assert file_exists(f"{TEMPLATES_DIR}/t60-del.png")
    open_templates_page()
    wait_text("共 1 个模板文件")
    wait_text("t60-del.png")
    tap_row_action("t60-del.png", "删除")
    wait_text("删除模板？")
    m3.tap_text("确认删除", wait=1.3)
    wait_text("共 0 个模板文件")
    wait_text("已删除：t60-del.png")
    wait_text("暂无模板")
    require_absent("t60-del.png")
    assert not file_exists(f"{TEMPLATES_DIR}/t60-del.png"), "模板确认删除后磁盘文件仍存在"
    assert list_names(TEMPLATES_DIR) == [], list_names(TEMPLATES_DIR)
    m3.shot("app-T60-template-delete-empty.png")
    m3.step("T65 模板删除：注入 16×16 PNG → 列表可见 → 确认删除后磁盘消失并恢复空态（共 0 个模板文件 / 暂无模板）")


def main():
    global m3
    print("== :app T60/T65 真机验收（scripts/ CRUD + 脚本列表删除刷新 + 模板删除）==", flush=True)
    device = adb("shell", "getprop", "ro.product.model").strip()
    api = adb("shell", "getprop", "ro.build.version.sdk").strip()
    print(f"device: {device} API {api}", flush=True)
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
    manifest_and_version_checks()

    print("[install] adb install -r " + APK, flush=True)
    print(adb("install", "-r", APK), end="", flush=True)
    adb("shell", "pm", "clear", PKG, check=True)
    time.sleep(1.0)
    clean_local_files()
    run_as("mkdir", "-p", SCRIPTS_DIR, TEMPLATES_DIR)

    m3.launch_main()
    m3.require_text("隐私说明与权限清单")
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
    m3.step("安装并进入主界面：隐私门禁通过，底部四页导航保留")

    test_script_crud()
    test_template_delete()

    # ---------- 清理 ----------
    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    tap_tab("脚本")
    m3.require_text("共 0 个脚本文件")
    tap_tab("模板")
    m3.require_text("共 0 个模板文件")
    tap_tab("首页", wait=1.0)
    m3.shot("app-T60-home-final.png")

    crash = adb("logcat", "-b", "crash", "-d")
    bad = [line for line in crash.splitlines() if PKG in line or "FATAL EXCEPTION" in line]
    assert not bad, "存在本应用崩溃日志:\n" + "\n".join(bad[-20:])
    m3.step("清理脚本/模板/临时文件后恢复脚本页/模板页空态；logcat -b crash 无本应用 FATAL")
    print("RESULT: ALL PASS", flush=True)


if __name__ == "__main__":
    main()
