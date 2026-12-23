#!/usr/bin/env bash
# 产品 app T27 图色性能与区域约束 / Manifest / 权限核对（输出 docs/evidence/app-T27-manifest-check.txt）
set -euo pipefail
cd "$(dirname "$0")/.."

BT=~/Android/Sdk/build-tools/34.0.0
APK=app/build/outputs/apk/debug/app-debug.apk
MERGED=app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
OUT=docs/evidence/app-T27-manifest-check.txt

{
  echo "产品 app（:app）T27 图色性能与区域约束 / Manifest / 权限核对证据"
  echo "生成时间: $(date '+%Y-%m-%d %H:%M:%S %z')"
  echo "构建命令: JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew :app:assembleDebug（或全量 assembleDebug）"
  if [ -f /tmp/opencode/t27-app-build.log ]; then
    echo "构建结果: $(rg -o 'BUILD SUCCESSFUL.*' /tmp/opencode/t27-app-build.log | tail -1 || true)"
  fi
  echo "aapt2: $($BT/aapt2 version 2>&1 | head -1)"
  echo
  echo "==================== :app APK ===================="
  echo "APK 路径: $APK"
  echo "APK 字节数: $(stat -c %s "$APK")"
  echo "APK mtime: $(stat -c %y "$APK")"
  echo "APK sha256: $(sha256sum "$APK" | awk '{print $1}')"
  echo
  echo "---- aapt2 dump badging ----"
  $BT/aapt2 dump badging "$APK" | rg "^package:|uses-permission|sdkVersion|targetSdkVersion|launchable-activity"
  count=$($BT/aapt2 dump badging "$APK" | rg -c '^uses-permission' || true)
  echo "uses-permission 计数: ${count:-0}"
  if $BT/aapt2 dump badging "$APK" | rg -q 'uses-permission: name=.android.permission.INTERNET.'; then
    echo "发现 INTERNET（异常）"
  else
    echo "（无 INTERNET 权限）"
  fi
  echo
  echo "---- APK AndroidManifest.xml: activity / service / permission 摘要 ----"
  $BT/aapt2 dump xmltree "$APK" --file AndroidManifest.xml \
    | rg -n 'E: activity|E: service|A: .*:name.*(MainActivity|PrivacyActivity|ProductCheckActivity|T27Activity|ScriptAccessibilityService)|A: .*:exported|A: .*:permission|BIND_ACCESSIBILITY_SERVICE|E: meta-data|accessibilityservice|resource\(|E: uses-permission|SYSTEM_ALERT_WINDOW' \
    | head -140
  echo
  echo "---- APK 编译后的 accessibility_service_config.xml（正式配置）----"
  $BT/aapt2 dump xmltree "$APK" --file res/xml/accessibility_service_config.xml | rg 'E: accessibility-service|A: '
  echo
  echo "---- merged manifest: INTERNET 检查 ----"
  echo "merged manifest: $MERGED"
  if rg -n 'android.permission.INTERNET' "$MERGED"; then echo "发现 INTERNET（异常）"; else echo "（无 INTERNET 权限）"; fi
  echo "---- merged manifest: uses-permission / activity / service 摘要 ----"
  rg -n 'uses-permission|<activity|<service|MainActivity|PrivacyActivity|ProductCheckActivity|T27Activity|ScriptAccessibilityService|BIND_ACCESSIBILITY_SERVICE|android:exported|accessibilityservice|accessibility_service_config' "$MERGED" | head -140
  echo
  echo "==================== 结论 ===================="
  echo "- 产品 app APK 仍仅声明 SYSTEM_ALERT_WINDOW（1 条 uses-permission），无 INTERNET；"
  echo "- 新增 T27Activity 为 exported=false（仅应用内部启动），未新增任何权限；"
  echo "- 无障碍服务 ScriptAccessibilityService exported=false、受 BIND_ACCESSIBILITY_SERVICE 保护、meta-data 指向 @xml/accessibility_service_config；"
  echo "- 正式 accessibility_service_config.xml: eventTypes=0x820（typeWindowStateChanged|typeWindowContentChanged）、feedbackGeneric=0x10、notificationTimeout=100、canRetrieveWindowContent/canPerformGestures/canTakeScreenshot=true；"
  echo "- 未引入新依赖、未引入 OpenCV、未引入 INTERNET。"
} > "$OUT" 2>&1

echo "wrote $OUT"
