#!/usr/bin/env python3
"""Spike C（core-script 最小脚本执行闭环）真机验收脚本。

用法（仓库根目录）：
    JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :spikes:script-demo:assembleDebug
    adb install -r spikes/script-demo/build/outputs/apk/debug/script-demo-debug.apk
    python3 spikes/script-demo/verify_script.py 2>&1 | tee docs/evidence/script-spike-真机验收.txt
"""
import json
import os
import subprocess
import time

PKG = "com.scriptlite.spike.script"
REMOTE_STATE = f"/sdcard/Android/data/{PKG}/files/script-demo-state.json"
EVID = "docs/evidence"
STATE_DIR = os.path.join(EVID, "script-spike-states")
os.makedirs(STATE_DIR, exist_ok=True)


def adb(*args):
    r = subprocess.run(["adb", *args], capture_output=True, text=True)
    return r.stdout


def do_action(action, wait=0.8):
    adb("shell", "am", "start", "-n", f"{PKG}/.ScriptDemoActivity", "--es", "script_action", action)
    time.sleep(wait)


def start_demo(wait=1.2):
    adb("shell", "am", "start", "-n", f"{PKG}/.ScriptDemoActivity")
    time.sleep(wait)


def shot(name):
    data = subprocess.check_output(["adb", "exec-out", "screencap", "-p"])
    path = os.path.join(EVID, name)
    with open(path, "wb") as f:
        f.write(data)
    print(f"[screenshot] {path} ({len(data)} bytes)")


def pull_state(tag):
    local = os.path.join(STATE_DIR, f"{tag}.json")
    if os.path.exists(local):
        os.remove(local)
    r = subprocess.run(["adb", "pull", REMOTE_STATE, local], capture_output=True, text=True)
    assert r.returncode == 0 and os.path.exists(local), f"拉取状态失败: {r.stderr}"
    with open(local, encoding="utf-8") as f:
        d = json.load(f)
    print(f"[state {tag}] running={d['running']} done={d['done']} passed={d['passed']} lastError={d['lastError']}")
    return d


def step(message):
    print(f"[PASS] {message}")


def main():
    print("== Spike C：core-script 最小脚本执行闭环 真机验收 ==")
    print(
        "device:",
        adb("shell", "getprop", "ro.product.manufacturer").strip(),
        adb("shell", "getprop", "ro.product.model").strip(),
        "API",
        adb("shell", "getprop", "ro.build.version.sdk").strip(),
    )
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "pm", "clear", PKG)
    start_demo()

    d = None
    for _ in range(40):
        time.sleep(0.5)
        try:
            d = pull_state("01-run-all")
            if d["done"] is True:
                break
        except AssertionError:
            continue
    assert d is not None and d["done"] is True, "脚本用例未在 20 秒内完成"
    assert d["passed"] is True and d["lastError"] is None, d
    r = d["results"]
    assert r["allChecksPass"] is True, r["checks"]
    checks = r["checks"]
    for key, value in checks.items():
        assert value is True, (key, checks)
    step(f"脚本全部用例通过：{len(checks)}/{len(checks)} checks=true，QuickJS {r['quickJsVersion']}")

    assert r["defaultTimeoutMs"] == 1000, r
    assert r["defaultMemoryLimitBytes"] == 8 * 1024 * 1024, r
    step("默认配置：timeout=1000ms，memoryLimit=8MiB")

    basic = r["basic"]
    assert basic["int"] == 3 and abs(basic["double"] - 3.75) < 1e-9, basic
    assert basic["boolean"] is True and basic["string"] == "script-ok", basic
    bridge = basic["bridge"]
    assert bridge["sum"] == 42 and bridge["pkg"] == PKG, bridge
    assert any(x.startswith("hello 1 2") for x in basic["logs"]), basic["logs"]
    assert any(x.startswith("hello 1 2") for x in d["logs"]), d["logs"]
    step("基础求值与宿主绑定：int/double/boolean/string 正确；hostAdd(20,22)=42、hostPackage() 返回应用包名、log 收到参数")

    stop = r["stop"]
    assert stop["isScriptStoppedException"] is True and stop["exceptionType"] == "ScriptStoppedException", stop
    assert 0 <= stop["elapsedMs"] < 500, stop
    assert stop["reuseAfterStop"] == 42, stop
    step(f"stop：ScriptStoppedException（响应 {stop['elapsedMs']}ms < 500ms），stop 后复用 evaluate(6*7)=42")

    timeout = r["timeout"]
    assert timeout["isScriptTimeoutException"] is True and timeout["timeoutMs"] == 400, timeout
    assert 250 <= timeout["elapsedMs"] <= 2000, timeout
    assert timeout["reuseAfterTimeout"] == 2, timeout
    step(f"timeout：ScriptTimeoutException（{timeout['elapsedMs']}ms，timeoutMs=400），超时后复用 evaluate(1+1)=2")

    js_error = r["jsError"]
    assert js_error["isScriptEvaluationException"] is True and js_error["exceptionType"] == "ScriptEvaluationException", js_error
    assert js_error["fileName"] == "boom.js" and js_error["lineNumber"] is not None, js_error
    assert js_error["hasStack"] is True, js_error
    step(
        f"JS 异常分类：ScriptEvaluationException（file={js_error['fileName']} line={js_error['lineNumber']} "
        f"col={js_error['columnNumber']} stack=true）"
    )

    mem = r["memoryLimit"]
    assert mem["isScriptEvaluationException"] is True, mem
    assert mem["elapsedMs"] < 2500, mem
    assert mem["reuseAfterOom"] == 4, mem
    step(f"内存上限 OOM 分类：ScriptEvaluationException（{mem['elapsedMs']}ms，8MiB 上限生效），OOM 后复用 evaluate(2+2)=4")

    cancelled = r["cancelled"]
    assert cancelled["isScriptCancelledException"] is True and cancelled["exceptionType"] == "ScriptCancelledException", cancelled
    assert r["reuseAfterCancel"] == 9, r
    step("协程取消分类：ScriptCancelledException，取消后复用 evaluate(3*3)=9")

    assert r["engineClosed"] is True, r
    after_close = r["afterClose"]
    assert after_close["isScriptEngineClosedException"] is True, after_close
    step("生命周期：engine.close() 后 isClosed=true，继续调用抛 ScriptEngineClosedException")

    shot("script-spike-result.png")

    # 重新触发一次 run_all，确认同一 app 内可重复运行
    do_action("run_all", wait=0.5)
    d2 = None
    for _ in range(40):
        time.sleep(0.5)
        d2 = pull_state("02-rerun")
        if d2["done"] is True and d2["passed"] is True:
            break
    assert d2 is not None and d2["done"] is True and d2["passed"] is True, d2
    step("重复运行：再次触发 run_all 仍通过（应用内可重复执行）")

    print("RESULT: ALL PASS")


if __name__ == "__main__":
    main()
