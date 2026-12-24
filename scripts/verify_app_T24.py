#!/usr/bin/env python3
""":app T24 真机验收脚本（findMultiColor 基准色 + 偏移点 ≤8，语义对齐 T23 ColorMatcher）。

用法（仓库根目录执行）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug
    bash scripts/run_verify.sh scripts/verify_app_T24.py docs/evidence/app-T24-真机验收.txt

依赖：adb 可用；脚本会 adb install -r 并 pm clear（走隐私门禁）。
证据输出：
    docs/evidence/app-T24-manifest-check.txt
    docs/evidence/app-T24-*.png

验收内容：
    1. Manifest/版本核对：versionName=0.2.0-alpha、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、
       相关 Activity exported=false、core-script 边界未改动、无 OpenCV/新依赖；
    2. core-image 真机探针（不新增自检页/不安装额外 APK，app_process 直接加载 core-image 类）：
       命中/未命中返回 null、源图绝对坐标、score、stats 可观测、偏移点 ≤8（9 个抛错且
       parameterError 记录）、region 越界/空、已释放 buffer、RegionConstraints 上限/最小区域/
       非法 limits、三种阈值算法与 T23 ColorMatcher 逐项一致、alpha 忽略、负偏移、
       stride padding 不扫描、stats 复用重置；
    3. 应用侧脚本桥（真实 :app 脚本执行）：
       - 未开启服务：findMultiColor 合法参数抛 NOT_CONNECTED，非法 region 抛 INVALID_REGION，
         偏移点超过 8 抛 INVALID_ARGUMENT；
       - 开启服务后：按真实详情页截图选取纯色块生成脚本，命中返回标准 JS 对象
         （稳定字段 x/y/score + 扩展字段 firstColor/offsetCount/algorithm/threshold/
         region/elapsedMs/scannedPixels/baseCandidates/offsetChecks）、未命中返回 null、
         8 个偏移点允许、整数颜色/空偏移、SIMILARITY_PERCENT/EUCLIDEAN_DISTANCE 选项生效；
         偏移点 >8、region 完全越界、region 非法形状、threshold 越界、algorithm 非法、
         非整数偏移、非法 firstColor 均按错误码抛出；
    4. 关闭服务并清理注入文件后恢复空态；已安装版本正确；logcat -b crash 无本应用 FATAL。
"""
import glob
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time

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
SCRIPTS_DIR = f"{INTERNAL_FILES}/scripts"
TEMPLATES_DIR = f"{INTERNAL_FILES}/templates"

BUILD_TMP = "/tmp/opencode/t24-accept"
PROBE_DEX_REMOTE = f"{TMP_DIR}/t24-probe.dex"

# 未连接阶段脚本：合法参数应先报 NOT_CONNECTED；region 形状/偏移点数量校验在连接检查之前完成。
SCRIPT_OFF = """var R={x:0,y:0,width:100,height:100};
log("conn="+isConnected());
try{findMultiColor("#FF0000",[[1,0,"#00FF00"]],R,{});log("multi=BAD");}
catch(e){log("multiErr="+e.message);}
try{findMultiColor("#FF0000",[],{x:0,y:0,width:0,height:10},{});log("region=BAD");}
catch(e){log("regionErr="+e.message);}
try{findMultiColor("#FF0000",[[0,0,"#FF0000"],[0,0,"#FF0000"],[0,0,"#FF0000"],[0,0,"#FF0000"],[0,0,"#FF0000"],[0,0,"#FF0000"],[0,0,"#FF0000"],[0,0,"#FF0000"],[0,0,"#FF0000"]],R,{});log("over=BAD");}
catch(e){log("overErr="+e.message);}
"""


def adb(*args, check=False):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    if check and r.returncode != 0:
        raise AssertionError(f"adb {' '.join(args)} 失败: {r.stderr.strip()}")
    return r.stdout


def run_as(*args, check=True):
    return adb("shell", "run-as", PKG, *args, check=check)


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
    adb("shell", "rm", "-f", f"{TMP_DIR}/t24-*", check=False)


def manifest_and_version_checks():
    badging = subprocess.check_output([AAPT2, "dump", "badging", APK], text=True)
    version = re.search(r"versionName='([^']*)'", badging).group(1)
    label = [l for l in badging.splitlines() if l.startswith("application-label:")][0]
    perms = [l for l in badging.splitlines() if l.startswith("uses-permission:")]
    merged = open(MERGED).read()
    engine_src = open("core-script/src/main/kotlin/com/scriptlite/script/QuickJsScriptEngine.kt").read()
    gradle_text = (
        open("gradle/libs.versions.toml").read()
        + open("app/build.gradle.kts").read()
        + open("core-image/build.gradle.kts").read()
    )

    checks = [
        ("versionName == 0.2.0-alpha", version == EXPECTED_VERSION, version),
        ("application-label == ScriptLite", "application-label:'ScriptLite'" in label, label),
        ("仅 SYSTEM_ALERT_WINDOW", perms == ["uses-permission: name='android.permission.SYSTEM_ALERT_WINDOW'"], perms),
        ("badging 无 INTERNET", not any("INTERNET" in p for p in perms), perms),
        ("merged manifest 无 INTERNET 权限", "android.permission.INTERNET" not in merged, None),
        (
            "core-script 边界未改动（defineFunction(name, binding: (Array<Any?>) -> Any?)）",
            "fun defineFunction(name: String, binding: (Array<Any?>) -> Any?)" in engine_src,
            None,
        ),
        ("无 OpenCV 依赖", "opencv" not in gradle_text.lower(), None),
        (
            "复用 core-image（未新增图色依赖）",
            "project(\":core-image\")" in open("app/build.gradle.kts").read(),
            None,
        ),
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

    lines = ["== ScriptLite :app T24 Manifest / 版本核对 ==", f"apk: {APK}", ""]
    ok = True
    for name, passed, detail in checks:
        lines.append(f"{'PASS' if passed else 'FAIL'}: {name}" + (f" -> {detail}" if detail is not None else ""))
        ok = ok and passed
    with open(os.path.join(EVID, "app-T24-manifest-check.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    assert ok, "Manifest/版本核对存在失败项，见 docs/evidence/app-T24-manifest-check.txt"
    m3.step(
        f"Manifest/版本核对通过：versionName={version}、仅 SYSTEM_ALERT_WINDOW、无 INTERNET、"
        "相关 Activity exported=false、core-script 边界未改动、无 OpenCV/新依赖"
    )
    return version


def run_core_probe():
    """编译 T24CoreProbe（Java 探针）→ d8 → 真机 app_process 直接验证 core-image。"""
    jdk_home = os.environ.get("JAVA_HOME", "/home/laoban/Downloads/jdk21")
    javac = os.path.join(jdk_home, "bin", "javac")
    jar_tool = os.path.join(jdk_home, "bin", "jar")
    if not os.path.isfile(javac):
        javac = shutil.which("javac")
        jar_tool = shutil.which("jar")
    assert javac and jar_tool, f"找不到 javac/jar（JAVA_HOME={jdk_home}）"

    d8 = "/home/laoban/Android/Sdk/build-tools/35.0.0/d8"
    android_jar = "/home/laoban/Android/Sdk/platforms/android-35/android.jar"
    core_classes = "core-image/build/tmp/kotlin-classes/debug"
    probe_src = "scripts/t24_core_probe/T24CoreProbe.java"
    assert os.path.isfile(d8), d8
    assert os.path.isfile(android_jar), android_jar
    assert os.path.isdir(core_classes), f"缺少 {core_classes}，请先执行 :app:assembleDebug"
    stdlib_jars = glob.glob(
        os.path.expanduser(
            "~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.4.21/*/kotlin-stdlib-2.4.21.jar"
        )
    )
    assert stdlib_jars, "找不到 kotlin-stdlib-2.4.21.jar（Gradle 缓存）"
    stdlib_jar = stdlib_jars[0]

    shutil.rmtree(BUILD_TMP, ignore_errors=True)
    classes_out = os.path.join(BUILD_TMP, "classes")
    dex_out = os.path.join(BUILD_TMP, "dex")
    os.makedirs(classes_out)
    os.makedirs(dex_out)

    def run_cmd(cmd, what):
        r = subprocess.run(cmd, capture_output=True, text=True)
        if r.returncode != 0:
            print(f"[core-probe] {what} 失败 rc={r.returncode}", flush=True)
            print((r.stdout + "\n" + r.stderr)[-4000:], flush=True)
            raise AssertionError(f"{what} 失败")
        return r

    run_cmd(
        [
            javac, "-encoding", "UTF-8", "-source", "17", "-target", "17",
            "-cp", f"{core_classes}:{android_jar}", "-d", classes_out, probe_src,
        ],
        "javac T24CoreProbe",
    )
    probe_jar = os.path.join(BUILD_TMP, "probe.jar")
    core_jar = os.path.join(BUILD_TMP, "core-image.jar")
    run_cmd([jar_tool, "cf", probe_jar, "-C", classes_out, "."], "jar probe")
    run_cmd([jar_tool, "cf", core_jar, "-C", core_classes, "."], "jar core-image")
    # d8 会输出大量 Kotlin 2.4 metadata 兼容提示（不影响 dex 可用性），仅在失败时回显。
    run_cmd(
        [
            d8, "--release", "--min-api", "30", "--lib", android_jar,
            "--output", dex_out, probe_jar, core_jar, stdlib_jar,
        ],
        "d8 dex",
    )
    dex_file = os.path.join(dex_out, "classes.dex")
    assert os.path.isfile(dex_file), "d8 未产出 classes.dex"
    adb("push", dex_file, PROBE_DEX_REMOTE, check=True)
    out = subprocess.run(
        ["adb", "shell", f"CLASSPATH={PROBE_DEX_REMOTE} app_process /system/bin T24CoreProbe"],
        capture_output=True,
        text=True,
    )
    combined = out.stdout + out.stderr
    print("== core-image 真机探针（app_process 直接加载 core-image）==", flush=True)
    print(combined.rstrip(), flush=True)
    assert out.returncode == 0, f"core 探针退出码 {out.returncode}"
    assert "CORE RESULT: ALL PASS" in combined, "core 探针未通过"
    m3.step("core-image 真机探针全部通过：命中/未命中/偏移≤8/越界/已释放/区域约束/三算法/stats")


def find_uniform_block(w, h, rows, nodes, size=12):
    """在真实详情页截图中找一块 size×size 纯色块，避开所有 UI 节点（含变化区域）与屏幕边缘。"""
    blocked = []
    for n in nodes:
        # uiautomator 也会导出全屏容器节点；只避开文本/描述节点（状态/日志/按钮/预览等变化区域）。
        if not (n["text"] or n["desc"]):
            continue
        l, t, r, b = n["bounds"]
        blocked.append((l - 16, t - 16, r + 16, b + 16))

    def intersects(x0, y0, x1, y1):
        for l, t, r, b in blocked:
            if x0 < r and x1 > l and y0 < b and y1 > t:
                return True
        return False

    for y in range(200, h - 260, 8):
        for x in range(16, w - 16 - size, 8):
            if intersects(x, y, x + size, y + size):
                continue
            px = rows[y][x * 4:x * 4 + 4]
            if px[3] == 0:
                continue
            expected = px * size
            ok = True
            for dy in range(size):
                if rows[y + dy][x * 4:(x + size) * 4] != expected:
                    ok = False
                    break
            if ok:
                return x, y, px[0], px[1], px[2]
    return None


def write_seed(content, remote_name, subdir):
    local = os.path.join(BUILD_TMP, remote_name)
    with open(local, "w") as f:
        f.write(content)
    adb("push", local, f"{TMP_DIR}/{remote_name}", check=True)
    run_as("cp", f"{TMP_DIR}/{remote_name}", f"{INTERNAL_FILES}/{subdir}/{remote_name}", check=True)


def run_script_and_read_t24(script_name, expected_marker):
    """在详情页底部执行脚本并轮询状态/日志：T24 日志较长，不依赖 14s 固定等待。"""
    nodes = m3.ui_nodes()
    btn = m3.find_text("执行脚本", nodes)
    assert btn, f"找不到执行按钮；文本={m3.texts(nodes)[:40]}"
    l, t, r, b = btn["bounds"]
    m3.tap((l + r) // 2, (t + b) // 2, wait=0.4)
    status = None
    deadline = time.time() + 18.0
    while time.time() < deadline:
        time.sleep(0.5)
        nodes = m3.ui_nodes()
        status = next((n["text"] for n in nodes if n["text"].startswith("状态：")), None)
        log_text = next((n["text"] for n in nodes if n["text"].startswith("日志：")), None)
        if status and ("执行完成" in status or "执行失败" in status):
            if log_text and (expected_marker in log_text or "日志：-" == log_text.strip()):
                break
    assert status is not None, f"未读到状态文本；当前文本={m3.texts(nodes)[:20]}"
    nodes = m3.ui_nodes()
    log_text = next((n["text"] for n in nodes if n["text"].startswith("日志：")), None)
    assert log_text is not None, f"未读到日志文本；当前文本={m3.texts(nodes)[:20]}"
    lines = [ln for ln in log_text.split("\n") if ln.strip() and ln.strip() != "日志："]
    return status, lines


def main():
    global m3
    print("== :app T24 真机验收（findMultiColor 基准+偏移点 ≤8）==", flush=True)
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

    os.makedirs(BUILD_TMP, exist_ok=True)

    manifest_and_version_checks()

    # ---------- core-image 真机探针 ----------
    try:
        run_core_probe()
    finally:
        adb("shell", "rm", "-f", PROBE_DEX_REMOTE, check=False)

    # 未连接阶段要求服务处于关闭状态（pm clear 不会清掉 Settings.Secure 里的无障碍开关）
    if PKG in stageb.enabled_services():
        print("[settings] 检测到服务已开启，先关闭以保持初始状态", flush=True)
        stageb.toggle_service(LABEL, False)
    assert PKG not in stageb.enabled_services(), stageb.enabled_services()

    # ---------- 安装并清空数据（走隐私门禁） ----------
    print("[install] adb install -r " + APK, flush=True)
    print(adb("install", "-r", APK), end="", flush=True)
    adb("shell", "pm", "clear", PKG, check=True)
    time.sleep(1.0)
    clean_local_files()
    run_as("mkdir", "-p", SCRIPTS_DIR, TEMPLATES_DIR)

    # ---------- 1. 隐私门禁 → 主界面 ----------
    m3.launch_main()
    m3.require_text("隐私说明与权限清单")
    m3.forbid_text("首页")
    m3.shot("app-T24-privacy.png")
    m3.step("首次启动隐私门禁：显示隐私说明与权限清单，未同意前不进入主界面")

    # 首次启动动画/窗口切换偶尔吞掉第一次点击：确认进入主界面，必要时重试点击。
    nodes = None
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
    m3.shot("app-T24-home.png")
    m3.step("同意隐私说明后进入主界面：底部四页导航保留")

    # ---------- 2. 未开启服务失败路径 ----------
    write_seed(SCRIPT_OFF, "t24-off.js", "scripts")
    m3.open_script_detail("t24-off.js")
    status, logs = m3.run_script_and_read("t24-off.js")
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.assert_logs(
        logs,
        {
            "conn=false": "conn=false",
            "findMultiColor NOT_CONNECTED": "multiErr=NOT_CONNECTED",
            "非法 region 形状 INVALID_REGION": "regionErr=INVALID_REGION",
            "偏移点 >8 INVALID_ARGUMENT": "overErr=INVALID_ARGUMENT",
        },
        {"findMultiColor 不应成功": "multi=BAD", "region 不应成功": "region=BAD", "over 不应成功": "over=BAD"},
    )
    assert any("overErr=INVALID_ARGUMENT" in ln and "8" in ln for ln in logs), f"偏移点超限错误不符: {logs}"
    assert any("regionErr=INVALID_REGION" in ln and "region" in ln for ln in logs), f"region 形状错误不符: {logs}"
    m3.shot("app-T24-off-result.png")
    m3.step("未开启服务：findMultiColor 合法参数抛 NOT_CONNECTED、非法 region 抛 INVALID_REGION、偏移点 >8 抛 INVALID_ARGUMENT")

    # ---------- 3. 经系统无障碍设置页开启服务 ----------
    enabled, _, _ = stageb.toggle_service(LABEL, True)
    assert f"{PKG}/com.scriptlite.a11y.ScriptAccessibilityService" in enabled, enabled
    m3.step("经系统无障碍设置页开启 ScriptLite")

    # ---------- 4. 已连接：按真实详情页纯色块生成并执行 findMultiColor 脚本 ----------
    # 第一遍：用占位脚本打开详情页，从真实截图中选取纯色块（不依赖固定坐标/固定配色）。
    write_seed("// probe\n" * 36, "t24-multi.js", "scripts")
    nodes = m3.open_script_detail("t24-multi.js")
    live = subprocess.check_output(["adb", "exec-out", "screencap", "-p"])
    w, h, rows = m3.png_decode(live)
    block = find_uniform_block(w, h, rows, nodes, size=12)
    assert block is not None, "详情页截图中未找到 12×12 纯色块"
    bx, by, cr, cg, cb = block
    color = "#%02X%02X%02X" % (cr, cg, cb)
    inv = "#%02X%02X%02X" % ((cr + 128) % 256, (cg + 128) % 256, (cb + 128) % 256)
    c_int = (cr << 16) | (cg << 8) | cb
    rx, ry = bx + 2, by + 2
    print(f"[pixel-block] uniform 12x12 at ({bx},{by}) color={color} region=({rx},{ry},6,6)", flush=True)

    script = f"""var R={{x:{rx},y:{ry},width:6,height:6}};
var C="{color}";
var INV="{inv}";
log("conn="+isConnected());
var hit=findMultiColor(C,[[1,0,C],[0,1,C],[1,1,C],[-1,0,C],[0,-1,C]],R,{{}});
log("hit="+JSON.stringify(hit));
log("miss="+JSON.stringify(findMultiColor(C,[[1,0,INV]],R,{{}})));
var eight=[];
for(var i=0;i<8;i++) eight.push([0,0,C]);
log("eight="+JSON.stringify(findMultiColor(C,eight,R,{{}})));
log("hitInt="+JSON.stringify(findMultiColor(0x{c_int:06X},[],R,{{}})));
log("hitSim="+JSON.stringify(findMultiColor(C,[[1,0,C]],R,{{algorithm:"SIMILARITY_PERCENT",threshold:99.9}})));
log("hitEuc="+JSON.stringify(findMultiColor(C,[[1,0,C]],R,{{algorithm:"EUCLIDEAN_DISTANCE",threshold:0}})));
try{{findMultiColor(C,[[0,0,C],[0,0,C],[0,0,C],[0,0,C],[0,0,C],[0,0,C],[0,0,C],[0,0,C],[0,0,C]],R,{{}});log("over=BAD");}}
catch(e){{log("overErr="+e.message);}}
try{{findMultiColor(C,[],{{x:99999,y:99999,width:10,height:10}},{{}});log("oob=BAD");}}
catch(e){{log("oobErr="+e.message);}}
try{{findMultiColor(C,[],{{x:0,y:0,width:0,height:10}},{{}});log("badR=BAD");}}
catch(e){{log("badRErr="+e.message);}}
try{{findMultiColor(C,[],R,{{threshold:300}});log("thr=BAD");}}
catch(e){{log("thrErr="+e.message);}}
try{{findMultiColor(C,[],R,{{algorithm:"NOPE"}});log("alg=BAD");}}
catch(e){{log("algErr="+e.message);}}
try{{findMultiColor(C,[[1.5,0,C]],R,{{}});log("frac=BAD");}}
catch(e){{log("fracErr="+e.message);}}
try{{findMultiColor("notcolor",[],R,{{}});log("badC=BAD");}}
catch(e){{log("badCErr="+e.message);}}
try{{findMultiColor(C,[],R,{{threshold:"abc"}});log("badT=BAD");}}
catch(e){{log("badTErr="+e.message);}}
"""
    # 第二遍：回到主界面后写入最终脚本，再重新打开详情页（详情页预览与执行内容一致，不在打开期间改文件）。
    m3.launch_main()
    write_seed(script, "t24-multi.js", "scripts")
    m3.open_script_detail("t24-multi.js")
    final_shot = subprocess.check_output(["adb", "exec-out", "screencap", "-p"])
    fw, fh, frows = m3.png_decode(final_shot)
    expected_px = bytes([cr, cg, cb, 255]) * 12
    for dy in range(12):
        assert frows[by + dy][bx * 4:(bx + 12) * 4] == expected_px, (
            f"最终详情页纯色块 ({bx},{by}) 颜色发生变化，拒绝继续"
        )
    status, logs = run_script_and_read_t24("t24-multi.js", "badTErr=")
    assert "执行完成" in status, f"脚本执行失败: {status} / {logs}"
    m3.shot("app-T24-script-multi.png")
    m3.assert_logs(
        logs,
        {"conn=true": "conn=true"},
        {
            "miss 不应成功": "miss=BAD",
            "over 不应成功": "over=BAD",
            "oob 不应成功": "oob=BAD",
            "badR 不应成功": "badR=BAD",
            "thr 不应成功": "thr=BAD",
            "alg 不应成功": "alg=BAD",
            "frac 不应成功": "frac=BAD",
            "badC 不应成功": "badC=BAD",
            "badT 不应成功": "badT=BAD",
        },
    )

    def json_log(prefix):
        line = next((ln for ln in logs if ln.startswith(prefix)), None)
        assert line, f"缺少日志 {prefix}: {logs}"
        assert line != prefix + "null", f"{prefix} 不应为 null: {logs}"
        return json.loads(line[len(prefix):])

    hit = json_log("hit=")
    for key in (
        "x", "y", "score", "firstColor", "offsetCount", "algorithm", "threshold",
        "region", "elapsedMs", "scannedPixels", "baseCandidates", "offsetChecks",
    ):
        assert key in hit, f"findMultiColor 返回对象缺少字段 {key}: {hit}"
    assert hit["x"] == rx and hit["y"] == ry, f"命中坐标应为源图绝对坐标 ({rx},{ry}): {hit}"
    assert abs(hit["score"] - 1.0) < 1e-6, hit
    assert hit["firstColor"] == color, hit
    assert hit["offsetCount"] == 5, hit
    assert hit["algorithm"] == "CHANNEL_TOLERANCE" and abs(hit["threshold"] - 10.0) < 1e-9, hit
    assert hit["region"] == {"x": rx, "y": ry, "width": 6, "height": 6}, hit
    assert hit["elapsedMs"] >= 0 and hit["scannedPixels"] >= 1, hit
    assert hit["baseCandidates"] >= 1 and hit["offsetChecks"] >= 5, hit
    m3.step(
        f"findMultiColor 命中返回标准 JS 对象：({hit['x']},{hit['y']}) score={hit['score']:.4f} "
        f"offsetCount={hit['offsetCount']} default CHANNEL_TOLERANCE@10、stats 可观测"
    )

    assert "miss=null" in logs, f"未命中应返回 null: {logs}"
    m3.step("未命中返回 null（偏移点颜色不符）")

    eight = json_log("eight=")
    assert eight["x"] == rx and eight["y"] == ry and eight["offsetCount"] == 8, eight
    assert eight["offsetChecks"] >= 8 and eight["baseCandidates"] >= 1, eight
    m3.step(f"8 个偏移点允许并命中：offsetCount=8 offsetChecks={eight['offsetChecks']}")

    hit_int = json_log("hitInt=")
    assert hit_int["x"] == rx and hit_int["y"] == ry and hit_int["offsetCount"] == 0, hit_int
    assert hit_int["offsetChecks"] == 0 and hit_int["firstColor"] == color, hit_int
    m3.step("整数颜色 + 空偏移点命中：offsetCount=0 offsetChecks=0")

    hit_sim = json_log("hitSim=")
    assert hit_sim["algorithm"] == "SIMILARITY_PERCENT" and abs(hit_sim["threshold"] - 99.9) < 1e-9, hit_sim
    assert hit_sim["x"] == rx and hit_sim["y"] == ry and abs(hit_sim["score"] - 1.0) < 1e-6, hit_sim
    hit_euc = json_log("hitEuc=")
    assert hit_euc["algorithm"] == "EUCLIDEAN_DISTANCE" and abs(hit_euc["threshold"] - 0.0) < 1e-9, hit_euc
    assert hit_euc["x"] == rx and hit_euc["y"] == ry and abs(hit_euc["score"] - 1.0) < 1e-6, hit_euc
    m3.step("options.algorithm 生效：SIMILARITY_PERCENT@99.9 与 EUCLIDEAN_DISTANCE@0 均命中")

    over_line = next(ln for ln in logs if ln.startswith("overErr="))
    assert "INVALID_ARGUMENT" in over_line and "8" in over_line, over_line
    oob_line = next(ln for ln in logs if ln.startswith("oobErr="))
    assert "INVALID_ARGUMENT" in oob_line and "region" in oob_line, oob_line
    badr_line = next(ln for ln in logs if ln.startswith("badRErr="))
    assert "INVALID_REGION" in badr_line, badr_line
    thr_line = next(ln for ln in logs if ln.startswith("thrErr="))
    assert "INVALID_ARGUMENT" in thr_line and "threshold" in thr_line, thr_line
    alg_line = next(ln for ln in logs if ln.startswith("algErr="))
    assert "INVALID_ARGUMENT" in alg_line and "algorithm" in alg_line, alg_line
    frac_line = next(ln for ln in logs if ln.startswith("fracErr="))
    assert "INVALID_ARGUMENT" in frac_line and "dx" in frac_line, frac_line
    badc_line = next(ln for ln in logs if ln.startswith("badCErr="))
    assert "INVALID_ARGUMENT" in badc_line and "firstColor" in badc_line, badc_line
    badt_line = next(ln for ln in logs if ln.startswith("badTErr="))
    assert "INVALID_ARGUMENT" in badt_line and "threshold" in badt_line, badt_line
    m3.step("失败路径均同步抛错：偏移点 >8、region 完全越界、region 形状非法、threshold/algorithm 非法、非整数偏移、非法颜色")

    # ---------- 5. 清理并恢复设备状态 ----------
    m3.scroll_to_top()
    enabled, _, _ = stageb.toggle_service(LABEL, False)
    assert f"{PKG}/" not in enabled and enabled.strip() in ("", "null"), enabled
    m3.shot("app-T24-after-cleanup-settings.png")

    clean_local_files()
    time.sleep(0.5)
    m3.launch_main()
    m3.tap_text("脚本", wait=1.3, min_y=2500)
    m3.require_text("共 0 个脚本文件")
    m3.tap_text("模板", wait=1.3, min_y=2500)
    m3.require_text("共 0 个模板文件")
    m3.tap_text("首页", wait=1.0, min_y=2500)
    m3.shot("app-T24-home-final.png")
    m3.step("关闭服务并清理注入文件后：脚本页/模板页恢复空态，设备状态恢复初始")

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
