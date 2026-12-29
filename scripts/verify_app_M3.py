#!/usr/bin/env python3
""":app M3 真机验收脚本（脚本执行 + 模板匹配 + 无障碍能力串成可用调用链）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_M3.py docs/evidence/app-M3-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-M3-manifest-check.txt
    docs/evidence/app-M3-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       新增宿主绑定相关 Activity 仍 exported=false；
    2. 首次启动隐私门禁 → 主界面（底部四页导航保留）；
    3. 未开启服务：脚本里 isConnected=false，findImage/findColor/findNodes 抛
       NOT_CONNECTED，click 返回 ok=false（ScriptEvaluationException 分类）；
    4. 开启服务后：findImage 返回**标准 JS 对象**（稳定字段 + 扩展字段）、findImageJson
       兼容别名返回 JSON 字符串且与对象一致、未命中返回 null、未知模板抛
       TEMPLATE_NOT_FOUND、findColor 命中、findNodes 读到节点、click/swipe 真实成功；
    5. 关闭服务恢复初始状态、清理注入文件、无崩溃。
"""
import hashlib
import html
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

INTERNAL = f"/data/data/{PKG}/files"
TMP_DIR = "/data/local/tmp"

SCRIPTS_DIR = f"{INTERNAL}/scripts"
TEMPLATES_DIR = f"{INTERNAL}/templates"

# 未连接阶段脚本（region 用固定合法值，保证先校验 region 再报 NOT_CONNECTED）
SCRIPT_OFF = """var R={x:0,y:0,width:100,height:100};
log("conn="+isConnected());
log("screen="+JSON.stringify(screenSize()));
try{findImage("back.png",R,{});log("img=BAD");}
catch(e){log("imgErr="+e.message);}
try{findColor("#FF0000",R,{});log("color=BAD");}
catch(e){log("colorErr="+e.message);}
try{findNodes({});log("nodes=BAD");}
catch(e){log("nodesErr="+e.message);}
log("click="+JSON.stringify(click(632,1000)));
"""

# 已连接阶段脚本模板：REGION/CLICK/SWIPE 由验收过程按真实 bounds 注入
SCRIPT_ON_TMPL = """var R={x:%(rx)d,y:%(ry)d,width:%(rw)d,height:%(rh)d};
log("conn="+isConnected());
log("screen="+JSON.stringify(screenSize()));
var m=findImage("back.png",R,{});
log("img="+JSON.stringify(m));
var j=findImageJson("back.png",R,{});
var p=JSON.parse(j);
log("same="+(p.x===m.x&&p.y===m.y&&p.score===m.score));
log("absent="+JSON.stringify(findImage("absent.png",R,{})));
try{findImage("missing.png",R,{});log("missing=BAD");}
catch(e){log("missingErr="+e.message);}
var CR={x:%(cx)d,y:%(cy)d,width:50,height:500};
var c=findColor("#F5F7FB",CR,{threshold:2});
log("color="+JSON.stringify(c));
var n=findNodes({text:"执行脚本"});
log("nodes="+n.ok+" "+n.nodes.length+" "+n.nodeCount);
log("click="+JSON.stringify(click(%(kx)d,%(ky)d)));
log("swipe="+JSON.stringify(swipe(%(sx1)d,%(sy1)d,%(sx2)d,%(sy2)d,200)));
"""

# 未连接阶段日志断言
OFF_EXPECT = {
    "conn": "conn=false",
    "screen": "screen=null",
    "img": "imgErr=NOT_CONNECTED",
    "color": "colorErr=NOT_CONNECTED",
    "nodes": "nodesErr=NOT_CONNECTED",
    "click": '"ok":false',
}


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
    return data


# ---------------------------------------------------------------- UI dump

def ui_nodes():
    """解析 uiautomator dump（同时支持 text="..." 与 text='...'，日志含引号时会用单引号）。"""
    xml = ""
    for _ in range(6):
        adb("shell", "rm", "-f", "/sdcard/window_dump.xml")
        out = adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml")
        if "dumped to" in out or "UI hierchary dumped" in out:
            xml = adb("shell", "cat", "/sdcard/window_dump.xml")
            if "<hierarchy" in xml:
                break
        time.sleep(0.5)
    nodes = []
    for m in re.finditer(r"<node [^>]*>", xml):
        n = m.group(0)

        def attr(name):
            a = re.search(r" " + name + r'=(["\'])(.*?)\1', n, re.S)
            # uiautomator 用 &#10;/&quot; 等实体转义换行与引号，必须还原
            return html.unescape(a.group(2)) if a else ""

        bm = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", attr("bounds"))
        if not bm:
            continue
        nodes.append(
            {
                "text": attr("text"),
                "desc": attr("content-desc"),
                "cls": attr("class"),
                "bounds": tuple(int(v) for v in bm.groups()),
            }
        )
    return nodes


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


def scroll_down(pixels=1800, ms=300, wait=0.45):
    adb("shell", "input", "swipe", "632", "2400", "632", str(2400 - pixels), str(ms))
    time.sleep(wait)


def scroll_up(pixels=1800, ms=300, wait=0.45):
    adb("shell", "input", "swipe", "632", "700", "632", str(700 + pixels), str(ms))
    time.sleep(wait)


def scroll_to_bottom(rounds=6):
    for _ in range(rounds):
        scroll_down()


def scroll_to_top(rounds=6):
    for _ in range(rounds):
        scroll_up()


# ---------------------------------------------------------------- PNG

def png_decode(data):
    assert data[:8] == b"\x89PNG\r\n\x1a\n"
    pos = 8
    idat = b""
    w = h = ct = None
    while pos < len(data):
        ln = struct.unpack(">I", data[pos:pos + 4])[0]
        typ = data[pos + 4:pos + 8]
        chunk = data[pos + 8:pos + 8 + ln]
        pos += 12 + ln
        if typ == b"IHDR":
            w, h, bd, ct, _, _, _ = struct.unpack(">IIBBBBB", chunk)
            assert bd == 8 and ct == 6, f"不支持的 PNG 格式 bd={bd} ct={ct}"
        elif typ == b"IDAT":
            idat += chunk
        elif typ == b"IEND":
            break
    raw = zlib.decompress(idat)
    stride = w * 4
    rows = []
    prev = bytearray(stride)
    p = 0
    for _ in range(h):
        f = raw[p]
        p += 1
        line = bytearray(raw[p:p + stride])
        p += stride
        if f == 1:
            for i in range(4, stride):
                line[i] = (line[i] + line[i - 4]) & 255
        elif f == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 255
        elif f == 3:
            for i in range(stride):
                line[i] = (line[i] + (((line[i - 4] if i >= 4 else 0) + prev[i]) >> 1)) & 255
        elif f == 4:
            for i in range(stride):
                a = line[i - 4] if i >= 4 else 0
                b = prev[i]
                c = prev[i - 4] if i >= 4 else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 255
        rows.append(line)
        prev = line
    return w, h, rows


def png_crop_encode(w, h, rows, box):
    x0, y0, x1, y1 = box
    out = bytearray()
    for y in range(y0, y1):
        out.append(0)
        out += rows[y][x0 * 4:x1 * 4]

    def chunk(t, d):
        c = t + d
        return struct.pack(">I", len(d)) + c + struct.pack(">I", zlib.crc32(c) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", x1 - x0, y1 - y0, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(out), 9)) + chunk(b"IEND", b"")


# ---------------------------------------------------------------- 本地文件注入

def run_as(*args, check=True):
    return adb("shell", "run-as", PKG, *args, check=check)


def push_seed(local_path, remote_name, subdir):
    adb("push", local_path, f"{TMP_DIR}/{remote_name}")
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{INTERNAL}/{subdir}/{remote_name}")


def write_seed(content, remote_name, subdir):
    local = f"/tmp/opencode/m3-{remote_name}"
    with open(local, "w") as f:
        f.write(content)
    push_seed(local, remote_name, subdir)


def clean_local_files():
    run_as("rm", "-rf", SCRIPTS_DIR, TEMPLATES_DIR, check=False)
    adb("shell", "rm", "-f", f"{TMP_DIR}/m3-*", f"{TMP_DIR}/preview.png", f"{TMP_DIR}/absent.png", check=False)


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
    for act in ("ScriptDetailActivity", "TemplateDetailActivity", "StageBActivity", "MainActivity"):
        m = re.search(
            r'android:name="(?:com\.scriptlite\.app\.)?' + act + r'"[^>]*?android:exported="false"',
            merged,
            re.S,
        )
        if act == "MainActivity":
            continue
        checks.append((f"{act} exported=false", m is not None, None))
    engine_src = open("core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt").read()
    checks.append(
        (
            "core-script 边界未改动（defineFunction(name, binding: (Array<Any?>) -> Any?)）",
            "fun defineFunction(name: String, binding: (Array<Any?>) -> Any?)" in engine_src,
            None,
        )
    )

    lines = ["== ScriptLite :app M3 Manifest / 版本核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-M3-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/版本核对存在失败项，见 docs/evidence/app-M3-manifest-check.txt"
    step(f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、详情页 exported=false")
    return version


# ---------------------------------------------------------------- 日志读取

def read_status_and_logs():
    """滚到底部并返回 (状态文本, 日志行列表)。"""
    scroll_to_bottom()
    nodes = ui_nodes()
    status = None
    log_text = None
    for n in nodes:
        if n["text"].startswith("状态："):
            status = n["text"]
        if n["text"].startswith("日志："):
            log_text = n["text"]
    if status is None or log_text is None:
        # 再滚一次
        scroll_to_bottom(4)
        nodes = ui_nodes()
        for n in nodes:
            if n["text"].startswith("状态："):
                status = n["text"]
            if n["text"].startswith("日志："):
                log_text = n["text"]
    assert status is not None, f"未读到状态文本；当前文本={texts(nodes)[:40]}"
    assert log_text is not None, f"未读到日志文本；当前文本={texts(nodes)[:40]}"
    lines = [
        re.sub(r"^\[\d{2}:\d{2}:\d{2}\.\d{3}\]\[(?:INFO|WARN|ERROR)\] ", "", ln)
        for ln in log_text.split("\n")
        if ln.strip() and ln.strip() != "日志："
    ]
    if lines and lines[0].strip() in ("日志：", "日志：（脚本没有输出日志）"):
        lines = lines[1:]
    return status, lines


def assert_logs(lines, expect_map, forbid_map=None):
    for key, needle in expect_map.items():
        assert any(needle in ln for ln in lines), f"日志缺少 {key}（期望含 {needle!r}）: {lines}"
    for key, needle in (forbid_map or {}).items():
        assert not any(needle in ln for ln in lines), f"日志不应出现 {key}（不应含 {needle!r}）: {lines}"


# ---------------------------------------------------------------- 主流程

def open_script_detail(script_name, max_scrolls=8):
    """回到脚本列表并打开指定脚本详情页（CLEAR_TOP 保证落在首页，必要时滚动直到「执行脚本」可见）。"""
    launch_main()
    tap_text("脚本", wait=1.3, min_y=2500)
    tap_text(script_name, wait=1.5)
    for _ in range(max_scrolls):
        nodes = ui_nodes()
        if find_text("执行脚本", nodes) and find_text("返回", nodes):
            return ui_nodes()
        scroll_down(1600)
    nodes = ui_nodes()
    assert find_text("执行脚本", nodes) and find_text("返回", nodes), f"详情页未出现执行按钮；文本={texts(nodes)[:40]}"
    return nodes


def top_resumed_activity():
    d = adb("shell", "dumpsys", "activity", "activities")
    m = re.search(r"topResumedActivity=ActivityRecord\{\S+ u\d+ ([^ }]+)", d)
    if m:
        return m.group(1)
    m = re.search(r"ResumedActivity: ActivityRecord\{\S+ u\d+ ([^ }]+)", d)
    return m.group(1) if m else ""


def launch_main():
    """以 CLEAR_TOP 把 MainActivity 提到栈顶（清理其上的详情页/自检页），必要时 BACK 兜底。"""
    top = ""
    for _ in range(5):
        adb("shell", "am", "start", "-W", "-f", "0x04000000", "-n", f"{PKG}/.MainActivity")
        time.sleep(1.5)
        top = top_resumed_activity()
        # PrivacyActivity 是 pm clear 后的首启门禁，属于预期落点
        if top.endswith(".MainActivity") or top.endswith(".PrivacyActivity"):
            return
        if top.startswith(PKG + "/"):
            keyevent("KEYCODE_BACK", wait=0.9)
            continue
        time.sleep(0.6)
    raise AssertionError(f"无法回到主界面，top={top!r}")


def run_script_and_read(script_name):
    nodes = ui_nodes()
    btn = find_text("执行脚本", nodes)
    assert btn, f"找不到执行按钮；文本={texts(nodes)[:40]}"
    l, t, r, b = btn["bounds"]
    tap((l + r) // 2, (t + b) // 2, wait=0.4)
    time.sleep(14.0)
    return read_status_and_logs()


def main():
    print("== :app M3 真机验收（脚本执行 + 模板匹配 + 无障碍能力调用链）==", flush=True)
    device = adb("shell", "getprop", "ro.product.model").strip()
    api = adb("shell", "getprop", "ro.build.version.sdk").strip()
    print(f"device: {device} API {api}", flush=True)
    print(f"wm size: {adb('shell', 'wm', 'size').strip()}", flush=True)
    apk_bytes = os.path.getsize(APK)
    apk_sha = hashlib.sha256(open(APK, "rb").read()).hexdigest()
    print(f"apk: {APK} bytes={apk_bytes} sha256={apk_sha}", flush=True)

    version = manifest_and_version_checks()

    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import verify_app_stageB as stageb

    # 未连接阶段要求服务处于关闭状态（pm clear 不会清掉 Settings.Secure 里的无障碍开关）
    if PKG in stageb.enabled_services():
        print("[settings] 检测到服务已开启，先关闭以进入未连接阶段", flush=True)
        stageb.toggle_service(LABEL, False)
    assert PKG not in stageb.enabled_services(), stageb.enabled_services()

    # ---------- 安装并清空数据（走隐私门禁） ----------
    print("[install] adb install -r " + APK, flush=True)
    print(adb("install", "-r", APK), end="", flush=True)
    adb("shell", "pm", "clear", PKG, check=True)
    time.sleep(1.0)
    clean_local_files()
    run_as("mkdir", "-p", SCRIPTS_DIR, TEMPLATES_DIR)

    # 不存在的模板：取首页截图的一块（当前详情页必然不含）
    home_png = os.path.join(EVID, "app-M2-home.png")
    assert os.path.exists(home_png), f"缺少模板来源: {home_png}"
    w, h, rows = png_decode(open(home_png, "rb").read())
    absent_box = (140, min(h, 1650), min(w, 420), min(h, 1780))
    with open("/tmp/opencode/m3-absent.png", "wb") as f:
        f.write(png_crop_encode(w, h, rows, absent_box))
    push_seed("/tmp/opencode/m3-absent.png", "absent.png", "templates")

    # ---------- 1. 隐私门禁 → 主界面 ----------
    launch_main()
    require_text("隐私说明与权限清单")
    forbid_text("首页")
    shot("app-M3-privacy.png")
    step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

    tap_text("同意并进入", wait=1.5)
    nodes = require_text("本地自动化脚本工具")
    for label in ("首页", "脚本", "模板", "关于"):
        assert any(t == label for t in texts(nodes)), f"底部导航缺少 {label}: {texts(nodes)[:40]}"
    shot("app-M3-home.png")
    step("同意隐私说明后进入主界面：底部四页导航保留")

    # ---------- 2. 未开启服务的失败路径 ----------
    write_seed(SCRIPT_OFF, "m3-off.js", "scripts")
    open_script_detail("m3-off.js")
    shot("app-M3-off-detail.png")
    status, logs = run_script_and_read("m3-off.js")
    assert "执行完成" in status, status
    assert_logs(
        logs,
        {
            "connected=false": "conn=false",
            "screenSize=null": "screen=null",
            "findImage NOT_CONNECTED": "imgErr=NOT_CONNECTED",
            "findColor NOT_CONNECTED": "colorErr=NOT_CONNECTED",
            "findNodes NOT_CONNECTED": "nodesErr=NOT_CONNECTED",
            "click ok=false": '"ok":false',
            "click NOT_CONNECTED": "NOT_CONNECTED",
        },
        {"findImage 不应成功": "img=BAD", "findNodes 不应成功": "nodes=BAD"},
    )
    shot("app-M3-off-result.png")
    step("未开启服务：isConnected=false，findImage/findColor/findNodes 均抛 NOT_CONNECTED，click 返回 ok=false")

    # ---------- 3. 经系统无障碍设置页开启服务 ----------
    enabled, _, _ = stageb.toggle_service(LABEL, True)
    assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
    shot("app-M3-settings.png")
    step("经系统无障碍设置页开启 ScriptLite")

    # ---------- 4. 已连接完整调用链 ----------
    # 先打开详情页并滚动到「执行脚本」可见，再按真实 bounds 裁模板/注入 region/点击坐标
    write_seed("// placeholder\n", "m3-chain.js", "scripts")
    nodes = open_script_detail("m3-chain.js")

    back = find_text("返回", nodes)
    run_btn = find_text("执行脚本", nodes)
    assert back and run_btn, f"详情页缺少按钮：{texts(nodes)[:40]}"
    bl, bt, br, bb = back["bounds"]
    # 模板取「返回」按钮（执行期间不会改变外观）
    tpl_pad = 10
    tpl_box = (
        max(0, bl - tpl_pad), max(0, bt - tpl_pad),
        min(1264, br + tpl_pad), min(2800, bb + tpl_pad),
    )
    live = subprocess.check_output(["adb", "exec-out", "screencap", "-p"])
    w, h, rows = png_decode(live)
    with open("/tmp/opencode/m3-back.png", "wb") as f:
        f.write(png_crop_encode(w, h, rows, tpl_box))
    push_seed("/tmp/opencode/m3-back.png", "back.png", "templates")
    print(f"[template] back.png crop={tpl_box} size={tpl_box[2]-tpl_box[0]}x{tpl_box[3]-tpl_box[1]}", flush=True)

    # 搜索 region：模板外扩 40px（面积需 < 1,000,000）
    region = (
        max(0, bl - 40), max(0, bt - 40),
        min(1264, br + 40), min(2800, bb + 40),
    )
    rw, rh = region[2] - region[0], region[3] - region[1]
    assert rw * rh < 1_000_000, f"搜索区域过大: {rw}x{rh}"

    # 安全点击/滑动落点：优先「内容预览」标题（TextView 不可点击、执行期间外观不变）
    anchor = find_text("内容预览")
    if anchor is None:
        for n in ui_nodes():
            if n["cls"] == "android.widget.TextView" and len(n["text"]) > 20 and n["bounds"][1] < bt:
                anchor = n
    assert anchor, "未找到安全点击落点"
    pl, pt_, pr, pb = anchor["bounds"]
    kx = (pl + pr) // 2
    ky = (pt_ + pb) // 2
    for box in (back["bounds"], run_btn["bounds"]):
        assert not (box[0] <= kx <= box[2] and box[1] <= ky <= box[3]), f"点击落点落在按钮上: {box}"
    sx1 = min(pr - 40, pl + 200)
    sx2 = min(pr - 10, sx1 + 500)
    sy = ky
    color_region_x = 0

    script_on = SCRIPT_ON_TMPL % {
        "rx": region[0], "ry": region[1], "rw": rw, "rh": rh,
        "cx": color_region_x, "cy": 400,
        "kx": kx, "ky": ky,
        "sx1": sx1, "sy1": sy, "sx2": sx2, "sy2": sy,
    }
    write_seed(script_on, "m3-chain.js", "scripts")
    print(f"[region] {region} click=({kx},{ky}) swipe=({sx1},{sy})->({sx2},{sy})", flush=True)

    status, logs = run_script_and_read("m3-chain.js")
    assert "执行完成" in status, status
    shot("app-M3-on-result.png")

    # 逐条断言
    assert_logs(logs, {"connected=true": "conn=true", "screenSize": '"width":1264'})
    img_line = next((ln for ln in logs if ln.startswith("img=")), None)
    assert img_line, f"缺少 img 日志: {logs}"
    img = json.loads(img_line[len("img="):])
    for key in ("x", "y", "width", "height", "score"):
        assert key in img, f"findImage 返回对象缺少稳定字段 {key}: {img}"
    assert abs(img["x"] - tpl_box[0]) <= 2 and abs(img["y"] - tpl_box[1]) <= 2, (
        f"findImage 坐标与模板裁剪原点不一致: hit=({img['x']},{img['y']}) crop=({tpl_box[0]},{tpl_box[1]})",
    )
    assert img["score"] >= 0.90, img
    assert "region" in img and "algorithm" in img and "threshold" in img and "searchedPixels" in img, img
    assert img["algorithm"] == "NCC" and abs(img["threshold"] - 0.90) < 1e-6, img
    step(
        f"findImage 返回标准 JS 对象：x={img['x']} y={img['y']} score={img['score']:.4f} "
        f"{img['width']}x{img['height']}、稳定字段与扩展字段齐全、默认 NCC@0.90"
    )

    same_line = next((ln for ln in logs if ln.startswith("same=")), None)
    assert same_line == "same=true", f"findImageJson 与 findImage 结果不一致: {same_line}"
    json_line = next((ln for ln in logs if ln.startswith("absent=")), None)
    assert json_line == "absent=null", f"未命中应返回 null: {json_line}"
    assert any(ln.startswith("missingErr=TEMPLATE_NOT_FOUND") for ln in logs), f"未知模板错误码不符: {logs}"
    assert not any("missing=BAD" in ln for ln in logs), logs
    step("findImageJson 兼容别名返回 JSON 字符串且与对象一致；未命中返回 null；未知模板抛 TEMPLATE_NOT_FOUND")

    color_line = next((ln for ln in logs if ln.startswith("color=")), None)
    assert color_line and color_line != "color=null", f"findColor 未命中: {color_line}"
    color = json.loads(color_line[len("color="):])
    assert color["x"] == 0 and color["y"] == 400, color
    assert "scannedPixels" in color and "threshold" in color, color
    step(f"findColor(#F5F7FB, tol=2) 命中 ({color['x']},{color['y']}) score={color['score']:.4f}，stats 可观测")

    nodes_line = next((ln for ln in logs if ln.startswith("nodes=")), None)
    assert nodes_line and nodes_line.startswith("nodes=true 1 "), f"findNodes 结果不符: {nodes_line}"
    step(f"findNodes 读取到节点并按选择器过滤：{nodes_line}")

    click_line = next((ln for ln in logs if ln.startswith("click=")), None)
    swipe_line = next((ln for ln in logs if ln.startswith("swipe=")), None)
    assert click_line and '"ok":true' in click_line, f"click 未成功: {click_line}"
    assert swipe_line and '"ok":true' in swipe_line, f"swipe 未成功: {swipe_line}"
    step(f"手势真实执行成功：{click_line} / {swipe_line}")

    step(
        "已连接完整调用链：脚本执行 + 截图帧 + 模板匹配（findImage/findImageJson）+ 找色 + 节点读取 + 手势全部通过"
    )

    # ---------- 5. 清理并恢复设备状态 ----------
    scroll_to_top()
    enabled, _, _ = stageb.toggle_service(LABEL, False)
    assert f"{PKG}/" not in enabled and enabled.strip() in ("", "null"), enabled
    shot("app-M3-after-cleanup-settings.png")

    clean_local_files()
    time.sleep(0.5)
    launch_main()
    tap_text("脚本", wait=1.3, min_y=2500)
    require_text("共 0 个脚本文件")
    tap_text("模板", wait=1.3, min_y=2500)
    require_text("共 0 个模板文件")
    tap_text("首页", wait=1.0, min_y=2500)
    shot("app-M3-home-final.png")
    step("关闭服务并清理注入文件后：脚本页/模板页恢复空态，设备状态恢复初始")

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
