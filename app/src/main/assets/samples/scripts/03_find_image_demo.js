// ScriptLite 示例 03：模板匹配（findImage）
// 示例模板 sample_blue_button.png 仅用于演示；请用“模板”页裁剪/导入自己的同分辨率 PNG 并替换文件名。
// region 必须包含模板；模板大于 region 时返回 null。

if (!isConnected()) {
  log("无障碍未开启，跳过找图示例");
} else {
  var frame = capture();
  var region = {
    x: 0,
    y: 0,
    width: Math.min(frame.width, 800),
    height: Math.min(frame.height, 800)
  };
  var hit = findImage("sample_blue_button.png", region, {threshold: 0.90});
  if (hit) {
    log("命中模板: x=" + hit.x + ", y=" + hit.y + ", score=" + hit.score);
    // 命中对象可直接点击：hit.click();
  } else {
    log("未找到模板。请换成自己从当前屏幕裁剪的同分辨率模板");
  }
}
