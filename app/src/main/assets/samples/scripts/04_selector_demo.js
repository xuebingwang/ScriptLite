// ScriptLite 示例 04：节点选择器（text / id / desc / className）
// 按目标界面修改选择器条件；点击与输入前请确认目标控件。

if (!isConnected()) {
  log("无障碍未开启，跳过选择器示例");
} else {
  // 也可以组合多个条件，例如 text("关于").className("android.widget.TextView")
  var selector = text("关于");
  log("exists=" + selector.exists());

  var node = selector.waitExist(500, 100);
  if (node) {
    log("bounds=" + node.bounds.x + "," + node.bounds.y);
    // 节点操作示例：node.click(); 或可编辑节点 node.setText("hello");
  } else {
    log("未找到节点（示例条件不适用于当前画面）");
  }
}
