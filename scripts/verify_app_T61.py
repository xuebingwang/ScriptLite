#!/usr/bin/env python3
""":app T61 真机验收脚本（WebView 脚本编辑器：新建/打开/保存/错误提示/语法高亮 + 列表/详情联动）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T61.py docs/evidence/app-T61-真机验收.txt

验收内容：
    1. Manifest/源码核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       ScriptEditorActivity exported=false；ScriptEditorActivity 使用 WebView +
       EditorAssets.load + loadDataWithBaseURL，启用 JS 且关闭文件/内容/网络加载，
       addJavascriptInterface(ScriptBridge, "ScriptBridge") 暴露 save/run/stop/getScripts；
       `feature-editor/src/main/assets/editor.html` 提供 `<textarea>`、语法高亮叠层
       （keyword/string/comment/number/builtin）与 ScriptLiteEditor setValue/getValue/onEditorReady/onEditorInput；
       编辑器保存走 ScriptStore（原子写/路径穿越拒绝），复用 ScriptDetailActivity 统一执行入口与
       既有日志面板（不新增第二套日志面板/执行实现，T63/T64 收口）；
       20 项公开 API 不变、无新增依赖/自检页/OpenCV；
    2. 新建 `t61-edit.js` → 在 WebView `<textarea>` 输入 `var a = 1` → 未保存状态 → 保存后
       磁盘内容逐字符一致（编辑器 → 磁盘）；
    3. 返回脚本列表自动刷新可见 `t61-edit.js`，从列表“编辑”重新打开显示“已打开（9 字符）”；
       追加 `2` 保存后磁盘为 `var a = 12`（磁盘 → 编辑器 → 磁盘，内容一致）；
    4. 打开脚本对话框：加载磁盘种子 `t61-open.js`（`var open = 2`）→ 追加 `3` 保存后
       磁盘为 `var open = 23`；打开 `t61-color.js` 截图展示 JS 语法高亮；
    5. 错误提示：重命名为已存在脚本名 `t61-edit.js` 显示“同名脚本已存在”且不覆盖；
       保存/新建 `../escape.js` 显示路径穿越非法错误且越界目录无文件；
    6. 运行/日志联动（T63/T64）：在编辑器打开 `t61-run.js`（`log(123);`）点击“保存并运行”，
       自动进入 ScriptDetailActivity 并执行完成；既有日志面板显示 `[INFO] 123`，
       保留“执行脚本/停止脚本/清空日志/编辑脚本”且编辑器页无日志面板；
    7. 清理脚本/模板/临时文件，恢复空态，logcat -b crash 无本应用 FATAL。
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
# LocalLibrary.primaryRoot 优先 getExternalFilesDir(null)，编辑器保存/种子脚本落在这里；
# 扫描同时覆盖内部目录，因此清理与越界校验两个目录都检查。
SCRIPTS_DIR = f"{EXTERNAL_FILES}/scripts"
TEMPLATES_DIR = f"{EXTERNAL_FILES}/templates"
BUILD_TMP = "/tmp/opencode/t61-accept"

PUBLIC_APIS = [
    "log", "isConnected", "screenSize", "capture",
    "findImage", "findImageJson", "findColor", "findMultiColor",
    "waitColor", "waitMultiColor", "waitImage",
    "findNodes", "refreshNode", "isNodeStale",
    "exists", "waitExist",
    "click", "swipe", "longPress", "sleep",
]

SEED_OPEN = "var open = 2"
SEED_RUN = "log(123);\n"
SEED_COLOR = '// T61 comment\nvar msg = "hello";\nlog(42);\n'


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
    adb("shell", "rm", "-f", f"{TMP_DIR}/t61-*", check=False)


def seed_script(name, content):
    os.makedirs(BUILD_TMP, exist_ok=True)
    local = os.path.join(BUILD_TMP, name)
    with open(local, "w", encoding="utf-8") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/t61-{name}", check=True)
    run_as("mkdir", "-p", SCRIPTS_DIR, check=True)
    run_as("cp", f"{TMP_DIR}/t61-{name}", f"{SCRIPTS_DIR}/{name}", check=True)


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


def list_names(dir_path):
    out = run_as("ls", "-1", dir_path, check=False)
    return [line.strip() for line in out.splitlines() if line.strip() and "No such file" not in line]


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    editor_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptEditorActivity.kt").read()
    detail_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptDetailActivity.kt").read()
    store_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptStore.kt").read()
    list_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptListFragment.kt").read()
    assets_src = open("feature-editor/src/main/kotlin/com/scriptlite/editor/EditorAssets.kt").read()
    html = open("feature-editor/src/main/assets/editor.html").read()
    host_src = open("app/src/main/kotlin/com/scriptlite/app/ScriptHost.kt").read()
    ids_src = open("app/src/main/res/values/ids.xml").read()
    manifest_src = open("app/src/main/AndroidManifest.xml").read()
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
            "ScriptEditorActivity exported=false 且 manifest 未声明 INTERNET",
            re.search(
                r'android:name="(?:com\.scriptlite\.app\.)?ScriptEditorActivity"[^>]*?android:exported="false"',
                merged,
                re.S,
            ) is not None
            and "android.permission.INTERNET" not in manifest_src,
            None,
        ),
        (
            "ScriptEditorActivity：WebView 本地 HTML + EditorAssets + JS 桥 save/run/stop/getScripts",
            "class ScriptEditorActivity : Activity()" in editor_src
            and "private lateinit var webView: WebView" in editor_src
            and "EditorAssets.load(this)" in editor_src
            and 'webView.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "UTF-8", null)' in editor_src
            and 'webView.addJavascriptInterface(ScriptBridge(), "ScriptBridge")' in editor_src
            and "fun save(name: String, content: String): String" in editor_src
            and "fun run(name: String): String" in editor_src
            and "fun stop(): String" in editor_src
            and "fun getScripts(): String" in editor_src
            and editor_src.count("@JavascriptInterface") >= 6,
            None,
        ),
        (
            "WebView 安全设置：JS 开启、文件/内容/网络加载关闭、无外部 URL",
            "javaScriptEnabled = true" in editor_src
            and "blockNetworkLoads = true" in editor_src
            and "allowFileAccess = false" in editor_src
            and "allowContentAccess = false" in editor_src
            and "domStorageEnabled = false" in editor_src
            and "http://" not in html
            and "https://" not in html
            and "src=" not in html,
            None,
        ),
        (
            "ScriptEditorActivity 使用 ScriptStore 原子 CRUD 并接入原生控件/语义 id",
            "ScriptStore.createScript(this, rawName, \"\")" in editor_src
            and "ScriptStore.validateName(rawName)" in editor_src
            and "ScriptStore.saveScript(" in editor_src
            and "ScriptStore.renameScript(" in editor_src
            and "ScriptStore.readScript(this, file)" in editor_src
            and "saveNamedScript(" in editor_src
            and "id = R.id.script_editor_name" in editor_src
            and "id = R.id.script_editor_status" in editor_src
            and "id = R.id.script_editor_webview" in editor_src
            and all(
                rid in ids_src
                for rid in (
                    "script_editor_name",
                    "script_editor_status",
                    "script_editor_webview",
                    "script_editor_new",
                    "script_editor_open",
                    "script_editor_save",
                    "script_editor_rename",
                    "script_editor_run",
                    "script_editor_back",
                )
            ),
            None,
        ),
        (
            "feature-editor 内置 editor.html：textarea + 语法高亮叠层 + ScriptLiteEditor 接口",
            "const val EDITOR_ASSET = \"editor.html\"" in assets_src
            and "context.assets.open(EDITOR_ASSET)" in assets_src
            and "<textarea" in html
            and 'id="editor"' in html
            and 'id="highlight"' in html
            and "highlightSource" in html
            and ".tok-comment" in html
            and ".tok-string" in html
            and ".tok-keyword" in html
            and ".tok-number" in html
            and ".tok-builtin" in html
            and "window.ScriptLiteEditor" in html
            and "setValue: function" in html
            and "getValue: function" in html
            and "onEditorReady" in html
            and "onEditorInput" in html
            and "window.ScriptBridge" in html,
            None,
        ),
        (
            "编辑器错误提示/未保存确认/文件校验齐全",
            'setStatus("错误：' in editor_src
            and "编辑器尚未就绪" in editor_src
            and "脚本名非法" not in editor_src  # 错误信息统一来自 ScriptStore.validateName
            and "未保存的修改" in editor_src
            and "放弃修改" in editor_src
            and "showOpenDialog()" in editor_src
            and "openFile(file)" in editor_src,
            None,
        ),
        (
            "T63/T64 收口：编辑器“保存并运行”复用 ScriptDetailActivity 统一执行/日志面板，无第二套日志实现",
            "openDetailAndRun(" in editor_src
            and "ScriptDetailActivity.EXTRA_AUTO_RUN, true" in editor_src
            and "EXTRA_AUTO_RUN" in detail_src
            and "intent.getBooleanExtra(EXTRA_AUTO_RUN, false)" in detail_src
            and "script_detail_edit" in detail_src
            and "script_detail_log" in detail_src
            and "script_detail_log_clear" in detail_src
            and "ScriptLogBuffer" in detail_src
            and "ScriptLogBuffer" not in editor_src
            and "script_detail_log" not in editor_src
            and "日志：" not in editor_src
            and "script_detail_edit" in ids_src,
            None,
        ),
        (
            "脚本列表/详情与编辑器互联（新建/编辑入口 + 列表 onResume 刷新 + 详情编辑按钮）",
            "id = R.id.script_list_new" in list_src
            and "ScriptEditorActivity::class.java" in list_src
            and "override fun onResume()" in list_src
            and "ScriptEditorActivity::class.java" in detail_src
            and "script_detail_edit" in ids_src,
            None,
        ),
        (
            "ScriptStore 原子写入/重名校验/路径穿越拒绝保持（编辑器不重复实现存储）",
            "object ScriptStore" not in editor_src
            and "object ScriptStore" in store_src
            and "StandardCopyOption.ATOMIC_MOVE" in store_src
            and 'trimmed.contains("..")' in store_src
            and 'trimmed.contains(\'/\') || trimmed.contains(\'\\\\\')' in store_src,
            None,
        ),
        (
            "公开 API 白名单保持 20 项不变",
            pub_apis == PUBLIC_APIS,
            pub_apis,
        ),
        (
            "无新增自检页/OpenCV/新依赖（quickjs 仍为 1.1.4）",
            not os.path.exists("app/src/main/kotlin/com/scriptlite/app/T61Activity.kt")
            and "T61Activity" not in merged
            and "opencv" not in gradle_text.lower()
            and 'quickjs = "1.1.4"' in gradle_text
            and 'implementation(project(":core-image"))' in open("feature-editor/build.gradle.kts").read()
            and 'implementation(project(":core-script"))' in open("feature-editor/build.gradle.kts").read(),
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

    lines = ["== ScriptLite :app T61 Manifest / WebView 编辑器核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T61-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/源码核对存在失败项，见 docs/evidence/app-T61-manifest-check.txt"
    m3.step(
        f"Manifest/源码核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET；"
        "ScriptEditorActivity WebView + ScriptBridge + 安全设置；feature-editor editor.html textarea/语法高亮；"
        "错误提示/未保存确认；保存并运行复用详情页执行与既有日志面板；"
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


def editor_status():
    for n in m3.ui_nodes():
        t = n["text"]
        if t.startswith("状态：") or t.startswith("错误："):
            return t
    return None


def wait_status(predicate, timeout=8.0, desc="编辑器状态"):
    return wait_until(
        lambda: (editor_status() if editor_status() and predicate(editor_status()) else None),
        timeout=timeout,
        desc=desc,
    )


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


def scroll_to_bottom(rounds=8):
    w, h = screen_size()
    for _ in range(rounds):
        x = w // 2
        start_y = int(h * 0.78)
        end_y = int(h * 0.25)
        adb("shell", "input", "swipe", str(x), str(start_y), str(x), str(end_y), "300")
        time.sleep(0.45)


def open_new_editor_from_list():
    open_scripts_page()
    m3.tap_text("新建脚本", wait=1.4)
    wait_status_contains("新建脚本", timeout=8.0)
    assert current_edit_text()["text"] == "new_script.js", f"默认脚本名异常: {current_edit_text()}"


def return_from_editor_to_list():
    m3.tap_text("返回", wait=1.4)


def choose_open_script(name):
    m3.tap_text("打开脚本", wait=0.9)
    wait_text("打开脚本")
    wait_text(name)
    m3.tap_text(name, wait=1.3)


def test_editor():
    open_scripts_page()
    wait_text("共 0 个脚本文件")

    # 1) 新建并通过 WebView textarea 输入内容 → 保存（编辑器 → 磁盘）
    open_new_editor_from_list()
    set_editor_name("t61-edit.js")
    m3.tap_text("新建脚本", wait=1.3)
    st = wait_status_contains("已新建 t61-edit.js", timeout=6.0)
    assert "空文件" in st, st
    assert list_names(SCRIPTS_DIR) == ["t61-edit.js"], list_names(SCRIPTS_DIR)
    assert read_text(f"{SCRIPTS_DIR}/t61-edit.js") == ""

    focus_webview_and_type("var a = 1")
    st = wait_status_contains("未保存修改", timeout=6.0)
    assert st == "状态：未保存修改（9 字符）", st
    m3.shot("app-T61-editor-typing.png")
    m3.tap_text("保存脚本", wait=1.3)
    st = wait_status_contains("已保存 t61-edit.js", timeout=6.0)
    assert "9 字符" in st, st
    disk = read_text(f"{SCRIPTS_DIR}/t61-edit.js")
    assert disk == "var a = 1", f"编辑器保存内容与磁盘不一致: {disk!r}"
    m3.shot("app-T61-editor-save.png")
    return_from_editor_to_list()
    wait_text("共 1 个脚本文件")
    wait_text("t61-edit.js")
    m3.step(
        "新建 t61-edit.js → WebView textarea 输入 `var a = 1`（状态：未保存修改（9 字符））→ "
        "保存后磁盘内容逐字符一致；返回列表自动刷新可见 t61-edit.js"
    )

    # 2) 列表“编辑”重新打开 → 加载内容（9 字符）→ 追加 2 → 保存（磁盘 → 编辑器 → 磁盘）
    tap_row_action("t61-edit.js", "编辑")
    st = wait_status_contains("已打开 t61-edit.js（9 字符）", timeout=8.0)
    assert st.startswith("状态：已打开"), st
    focus_webview_and_type("2")
    wait_status_contains("未保存修改", timeout=6.0)
    m3.tap_text("保存脚本", wait=1.3)
    st = wait_status_contains("已保存 t61-edit.js", timeout=6.0)
    assert "10 字符" in st, st
    disk = read_text(f"{SCRIPTS_DIR}/t61-edit.js")
    assert disk == "var a = 12", f"追加保存后磁盘内容不一致: {disk!r}"
    m3.step(
        "列表“编辑”重新打开 t61-edit.js 状态显示“已打开（9 字符）”；追加 `2` 保存后磁盘为 "
        "`var a = 12`（10 字符），磁盘 → 编辑器 → 磁盘内容逐字符一致"
    )

    # 3) 打开脚本对话框 + 磁盘种子内容加载/保存
    seed_script("t61-open.js", SEED_OPEN)
    seed_script("t61-run.js", SEED_RUN)
    seed_script("t61-color.js", SEED_COLOR)
    choose_open_script("t61-open.js")
    st = wait_status_contains(f"已打开 t61-open.js（{len(SEED_OPEN)} 字符）", timeout=8.0)
    assert st.startswith("状态：已打开"), st
    focus_webview_and_type("3")
    wait_status_contains("未保存修改", timeout=6.0)
    m3.tap_text("保存脚本", wait=1.3)
    st = wait_status_contains("已保存 t61-open.js", timeout=6.0)
    assert f"{len('var open = 23')} 字符" in st, st
    disk = read_text(f"{SCRIPTS_DIR}/t61-open.js")
    assert disk == "var open = 23", f"打开后保存内容不一致: {disk!r}"
    m3.step("打开脚本对话框加载 t61-open.js（var open = 2）→ 追加 `3` 保存后磁盘为 `var open = 23`")

    # 4) 语法高亮页面截图
    choose_open_script("t61-color.js")
    wait_status_contains(f"已打开 t61-color.js（{len(SEED_COLOR)} 字符）", timeout=8.0)
    time.sleep(0.8)
    m3.shot("app-T61-syntax-highlight.png")
    m3.step("打开 t61-color.js 显示注释/字符串/关键字/数字/内置 API 多色语法高亮并截图")

    # 5) 错误提示：重名重命名、路径穿越保存
    set_editor_name("t61-edit.js")
    m3.tap_text("重命名", wait=1.2)
    st = wait_until(
        lambda: (editor_status() if (editor_status() or "").startswith("错误：") else None),
        timeout=6.0,
        desc="重名重命名错误提示",
    )
    assert "同名脚本已存在" in st, st
    assert read_text(f"{SCRIPTS_DIR}/t61-open.js") == "var open = 23", "重命名失败不应覆盖目标脚本"
    assert read_text(f"{SCRIPTS_DIR}/t61-edit.js") == "var a = 12", "重命名失败不应覆盖已有脚本"

    set_editor_name("../escape.js")
    m3.tap_text("保存脚本", wait=1.3)
    st = wait_until(
        lambda: (editor_status() if (editor_status() or "").startswith("错误：") else None),
        timeout=6.0,
        desc="路径穿越保存错误提示",
    )
    assert "脚本名非法" in st and "路径穿越" in st, st
    assert not file_exists(f"{SCRIPTS_DIR}/escape.js"), "越界保存不应落盘到 external scripts/"
    assert not file_exists(f"{INTERNAL_SCRIPTS_DIR}/escape.js"), "越界保存不应落盘到 internal scripts/"
    assert not file_exists(f"{INTERNAL_FILES}/escape.js"), "越界保存不应落盘到 internal files/"
    assert not file_exists(f"{EXTERNAL_FILES}/escape.js"), "越界保存不应落盘到 external files/"
    assert read_text(f"{SCRIPTS_DIR}/t61-open.js") == "var open = 23", "路径穿越失败不应改写当前脚本"
    m3.shot("app-T61-error-prompt.png")
    m3.step(
        "错误提示：重命名为已存在 t61-edit.js 显示“同名脚本已存在”且不覆盖；"
        "保存 ../escape.js 显示路径穿越“脚本名非法”且磁盘无越界/改写文件"
    )

    # 6) 打开 t61-run.js → 保存并运行 → 复用详情页执行与日志面板
    choose_open_script("t61-run.js")
    wait_status_contains(f"已打开 t61-run.js（{len(SEED_RUN)} 字符）", timeout=8.0)
    m3.tap_text("保存并运行", wait=1.4)
    # 进入脚本详情页（可能需滚动到日志/按钮区域）
    scroll_to_bottom(8)
    wait_until(
        lambda: any("执行完成" in t for t in page_texts()) or None,
        timeout=15.0,
        desc="脚本详情页执行完成状态",
    )
    nodes = m3.ui_nodes()
    texts_all = m3.texts(nodes)
    status_line = next((t for t in texts_all if t.startswith("状态：")), "")
    log_block = next((t for t in texts_all if t.startswith("日志：")), "")
    assert "执行完成" in status_line, status_line
    assert "123" in log_block and "[INFO]" in log_block, f"既有日志面板未显示 [INFO] 123: {log_block!r}"
    for label in ("执行脚本", "停止脚本", "清空日志", "编辑脚本"):
        assert any(t == label for t in texts_all), f"详情页缺少 {label}: {texts_all[:40]}"
    assert read_text(f"{SCRIPTS_DIR}/t61-run.js") == SEED_RUN, "保存并运行后磁盘内容发生变化"
    m3.shot("app-T61-run-detail-log.png")
    m3.step(
        "编辑器打开 t61-run.js 点击“保存并运行” → 自动进入 ScriptDetailActivity 执行完成；"
        "既有日志面板显示 [INFO] 123，保留执行/停止/清空日志/编辑脚本按钮（复用单一日志面板）"
    )

    # 详情页“编辑脚本”回到编辑器
    m3.tap_text("编辑脚本", wait=1.3)
    wait_status_contains("已打开 t61-run.js", timeout=8.0)
    assert current_edit_text()["text"] == "t61-run.js", current_edit_text()["text"]
    m3.step("详情页“编辑脚本”返回 WebView 编辑器并加载当前脚本 t61-run.js")


def main():
    global m3
    print("== :app T61 真机验收（WebView 编辑器 + 列表/详情/运行日志联动）==", flush=True)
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

    test_editor()

    # ---------- 清理 ----------
    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    tap_tab("脚本")
    m3.require_text("共 0 个脚本文件")
    tap_tab("模板")
    m3.require_text("共 0 个模板文件")
    tap_tab("首页", wait=1.0)
    m3.shot("app-T61-home-final.png")

    crash = adb("logcat", "-b", "crash", "-d")
    bad = [line for line in crash.splitlines() if PKG in line or "FATAL EXCEPTION" in line]
    assert not bad, "存在本应用崩溃日志:\n" + "\n".join(bad[-20:])
    m3.step("清理脚本/模板/临时文件后恢复脚本页/模板页空态；logcat -b crash 无本应用 FATAL")
    print("RESULT: ALL PASS", flush=True)


if __name__ == "__main__":
    main()
