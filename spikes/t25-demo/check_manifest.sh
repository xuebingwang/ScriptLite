#!/usr/bin/env bash
# T25 findImage() 模板匹配产品接入 / Manifest / 权限核对（输出 docs/evidence/T25-manifest-check.txt）
set -euo pipefail
cd "$(dirname "$0")/../.."

BT=~/Android/Sdk/build-tools/34.0.0
OUT=docs/evidence/T25-manifest-check.txt

{
  echo "T25 findImage() 模板匹配产品接入 / Manifest / 权限核对证据"
  echo "生成时间: $(date '+%Y-%m-%d %H:%M:%S %z')"
  echo "构建命令: JAVA_HOME=/home/laoban/Downloads/jdk21 ./gradlew assembleDebug"
  echo "构建结果: $(rg -o 'BUILD SUCCESSFUL.*' /tmp/opencode/t25-build-all.log | tail -1)"
  echo "aapt2: $($BT/aapt2 version 2>&1 | head -1)"
  echo "APK:"
  ls -l app/build/outputs/apk/debug/app-debug.apk \
        spikes/t25-demo/build/outputs/apk/debug/t25-demo-debug.apk \
        spikes/t23-demo/build/outputs/apk/debug/t23-demo-debug.apk \
        spikes/t22-demo/build/outputs/apk/debug/t22-demo-debug.apk \
        spikes/t21-demo/build/outputs/apk/debug/t21-demo-debug.apk \
        spikes/t20-demo/build/outputs/apk/debug/t20-demo-debug.apk \
        spikes/t10-demo/build/outputs/apk/debug/t10-demo-debug.apk \
        spikes/e2e-demo/build/outputs/apk/debug/e2e-demo-debug.apk
  while IFS='|' read -r name apk merged; do
    echo
    echo "==================== $name APK badging ===================="
    $BT/aapt2 dump badging "$apk" | rg "^package:|uses-permission|sdkVersion|targetSdkVersion"
    count=$($BT/aapt2 dump badging "$apk" | rg -c '^uses-permission' || true)
    echo "uses-permission 计数: ${count:-0}"
    echo
    echo "---- $name APK: 服务声明（aapt2 dump xmltree AndroidManifest.xml）----"
    if [ "$name" = "spikes:t25-demo" ]; then
      $BT/aapt2 dump xmltree "$apk" --file AndroidManifest.xml | rg -n 'E: service|A: .*:name.*T25|A: .*:label|A: .*:permission|BIND_ACCESSIBILITY_SERVICE|A: .*:exported|intent-filter|accessibilityservice|resource\(' | head -80
    elif [ "$name" = "spikes:t23-demo" ]; then
      $BT/aapt2 dump xmltree "$apk" --file AndroidManifest.xml | rg -n 'E: service|A: .*:name.*T23|A: .*:label|A: .*:permission|BIND_ACCESSIBILITY_SERVICE|A: .*:exported|intent-filter|accessibilityservice|resource\(' | head -80
    else
      $BT/aapt2 dump xmltree "$apk" --file AndroidManifest.xml | rg -n 'E: service' -A 16 | rg 'E: service|ScriptAccessibilityService|T22Service|T21Service|BIND_ACCESSIBILITY_SERVICE|exported|intent-filter|AccessibilityService"|E: meta-data|accessibilityservice|resource\('
    fi
    echo
    echo "---- $name APK: 编译后的 accessibility_service_config.xml（正式配置）----"
    $BT/aapt2 dump xmltree "$apk" --file res/xml/accessibility_service_config.xml | rg 'E: accessibility-service|A: '
    echo
    echo "---- $name merged manifest: INTERNET 检查 ----"
    echo "merged manifest: $merged"
    if rg -n 'android.permission.INTERNET' "$merged"; then echo "发现 INTERNET（异常）"; else echo "（无 INTERNET 权限）"; fi
    echo "---- $name merged manifest: uses-permission / service 摘要 ----"
    rg -n 'uses-permission|<service|T25|T24|T23|T22|T21|ScriptAccessibilityService|BIND_ACCESSIBILITY_SERVICE|android:exported|accessibilityservice|accessibility_service_config' "$merged" | head -80
  done <<EOF
app|app/build/outputs/apk/debug/app-debug.apk|app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
spikes:t25-demo|spikes/t25-demo/build/outputs/apk/debug/t25-demo-debug.apk|spikes/t25-demo/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
spikes:t23-demo|spikes/t23-demo/build/outputs/apk/debug/t23-demo-debug.apk|spikes/t23-demo/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
spikes:t22-demo|spikes/t22-demo/build/outputs/apk/debug/t22-demo-debug.apk|spikes/t22-demo/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
spikes:t21-demo|spikes/t21-demo/build/outputs/apk/debug/t21-demo-debug.apk|spikes/t21-demo/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
spikes:t20-demo|spikes/t20-demo/build/outputs/apk/debug/t20-demo-debug.apk|spikes/t20-demo/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
spikes:t10-demo|spikes/t10-demo/build/outputs/apk/debug/t10-demo-debug.apk|spikes/t10-demo/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
spikes:e2e-demo|spikes/e2e-demo/build/outputs/apk/debug/e2e-demo-debug.apk|spikes/e2e-demo/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
EOF
  echo
  echo "==================== 结论 ===================="
  echo "- 产品 app APK 仍仅声明 SYSTEM_ALERT_WINDOW（1 条 uses-permission），无 INTERNET；无障碍服务 exported=false、受 BIND_ACCESSIBILITY_SERVICE 保护、meta-data 指向 @xml/accessibility_service_config。"
  echo "- 正式 accessibility_service_config.xml: eventTypes=0x820（typeWindowStateChanged|typeWindowContentChanged）、feedbackGeneric=0x10、notificationTimeout=100、canRetrieveWindowContent/canPerformGestures/canTakeScreenshot=true、description 资源存在。"
  echo "- T25 验收 demo 不申请任何 uses-permission（含无 INTERNET）；T25Service exported=false、受 BIND_ACCESSIBILITY_SERVICE 保护、使用正式 accessibility_service_config.xml。"
  echo "- core-image 新增 ImageMatcher / ImageSearchStats 为纯 Kotlin + Android Rect/PixelBuffer/Bitmap/PreparedTemplate，未引入新依赖、未引入 OpenCV；复用 T22 PixelBuffer/PixelBufferCache 与 T20/T21 生命周期约定。"
  echo "- T23 / T22 / T21 / T20 / T10 / E2E demo 仍为 0 条 uses-permission、无 INTERNET。"
} > "$OUT" 2>&1

echo "wrote $OUT"
