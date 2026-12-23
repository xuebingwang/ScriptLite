#!/usr/bin/env bash
# 验收脚本运行包装器：**只有拿到 RESULT: ALL PASS 才原子替换证据文件**。
#
# 用法：
#   bash scripts/run_verify.sh <验收脚本> <证据文件> [额外参数...]
# 例：
#   bash scripts/run_verify.sh scripts/verify_app_stageB.py docs/evidence/app-stageB-真机验收.txt
#   bash scripts/run_verify.sh scripts/verify_app_M3.py     docs/evidence/app-M3-真机验收.txt
#
# 语义：
#   1. 本次输出先写到 <证据文件>.run-<pid>.tmp（同目录，保证同一文件系统）；
#   2. 脚本退出码为 0 且输出包含 "RESULT: ALL PASS" -> 用 mv 原子替换 <证据文件>；
#      中途被 Ctrl-C / kill / 断言失败时**不碰已有证据**，原 PASS 记录保持不变；
#   3. 未通过的输出另存为 <证据文件>.failed-<时间戳>.txt，便于排查；
#   4. 无论通过与否，本次完整输出都会回显到终端。
set -uo pipefail

if [ $# -lt 2 ]; then
    echo "用法: $0 <验收脚本> <证据文件> [额外参数...]" >&2
    exit 2
fi

VERIFY="$1"
EVID="$2"
shift 2

if [ ! -f "$VERIFY" ]; then
    echo "找不到验收脚本: $VERIFY" >&2
    exit 2
fi

mkdir -p "$(dirname "$EVID")"
TMP="${EVID}.run-$$.tmp"
trap 'rm -f "$TMP"' EXIT

python3 -u "$VERIFY" "$@" >"$TMP" 2>&1
RC=$?
cat "$TMP"

if [ "$RC" -eq 0 ] && grep -q "RESULT: ALL PASS" "$TMP"; then
    mv -f "$TMP" "$EVID"
    echo ""
    echo "[evidence] 已原子更新: $EVID"
else
    FAILED="${EVID}.failed-$(date +%Y%m%d-%H%M%S).txt"
    cp "$TMP" "$FAILED"
    echo ""
    echo "[evidence] 本次未通过（rc=$RC），已有证据未被覆盖: $EVID"
    echo "[evidence] 本次输出另存: $FAILED"
    exit "$RC"
fi
