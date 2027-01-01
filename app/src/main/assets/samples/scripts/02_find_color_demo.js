// ScriptLite 示例 02：区域找色
// 按当前画面修改颜色值与 region；region 必填，单次扫描默认不超过 1,000,000 像素。

if (!isConnected()) {
  log("无障碍未开启，跳过找色示例");
} else {
  var frame = capture();
  var region = {
    x: 0,
    y: 0,
    width: Math.min(frame.width, 600),
    height: Math.min(frame.height, 600)
  };
  var hit = findColor("#FFFFFF", region, {threshold: 10});
  if (hit) {
    log("找到颜色: x=" + hit.x + ", y=" + hit.y + ", score=" + hit.score);
    // 命中对象可直接点击：hit.click();
  } else {
    log("区域中没有目标颜色（可修改颜色值后重试）");
  }
}
