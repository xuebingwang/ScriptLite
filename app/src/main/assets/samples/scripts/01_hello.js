// ScriptLite 示例 01：日志、连接状态与屏幕信息
// 首次启动会复制到本地 scripts/ 目录，可直接编辑或删除。

log("ScriptLite 示例脚本：hello");
log("connected=" + isConnected());

if (isConnected()) {
  var frame = capture();
  log("screen=" + frame.width + "x" + frame.height);
} else {
  log("请先在首页开启无障碍服务，再运行本脚本");
}

log("done");
