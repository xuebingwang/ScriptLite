## ADB 设备规则（永久生效）

- 真机开发时，如果 `adb devices` 显示设备 offline / unauthorized / 无设备，或 adb 命令报连接失败：
  - **不要自动执行 `adb reconnect`、`adb kill-server`、`adb start-server`、`adb connect`、`adb usb` 等重连/重启操作。**
  - 不要反复轮询等待设备恢复。
  - 立即停止当前真机相关步骤，向用户报告：设备已掉线、当前正在执行哪一步、需要用户手动重新连接 adb。
  - 等用户明确回复“已连上”或“继续”后，再重新检查 `adb devices` 并继续。

- 允许的只读检查：`adb devices`、`adb get-state`，用于确认状态；一旦确认掉线就停止，不再尝试修复。


## 真机验收规则

- 验收脚本运行中断时，不要覆盖已有 PASS 证据；先写临时文件，成功后原子替换。
- 真机验收结束后关闭产品无障碍服务并恢复设备状态。