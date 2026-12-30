# 默认启用独立视频绘制层与窗口 VBlank 帧源

<!-- agent-docs {"kind":"decision","status":"accepted","id":"e214d108-f600-42f9-9c66-2fed220d1f18","scope":["feature/danmaku","desktop/frame-pacing"],"sources":["docs/architecture/danmaku.md","docs/history/archive.md"],"archived_sources":["docs/work/a2d1c779-30fb-41c7-b3aa-82d4535caa1d-danmaku-fix-checkpoint/record.md","docs/work/0b4e769f-83a4-4c21-951d-ec0927c2c3ca-vblank-capture-analysis/analysis.md","docs/work/f0518437-e275-4474-9bae-e87f9fb85a9a-vblank-window-close/record.md"]} -->

2026-10-17 用户明确要求：“同时将这两项设定为默认启用，修改到刚刚的提交中，再次强调classic mpv将要废弃，无需关注”。该指令授权变更此前显式候选的默认接入方式，并修订本地检查点。

## 决定

桌面 MediaMP 路径普通启动同时启用以下两项，不依赖额外启动参数：

1. 视频节点使用独立 `graphicsLayer`，`CompositingStrategy.Auto`；只隔离视频节点的绘制失效边界，不包入弹幕和控制层。
2. 弹幕 Host 使用主窗口绑定的 VBlank 帧源；后台按窗口对应 DXGI output 等待显示脉冲，UI 消费最新已观察时刻并串行推进 tick/draw。

沿用既有 `yanamix.experiment.videoDrawLayer`、`yanamix.experiment.danmakuFrameSource` 属性名作为诊断覆盖。未设置分别解析为 `true` 和 `vblank`；显式 `false` 或 `compose` 用于对照，非法参数继续明确报错，不静默降级。公共 common／Android 的 Compose 帧源适配器不变。

应用、PowerShell 和 Python 采集入口保持相同默认。采集命令继续显式记录其有效配置以保证来源可核验；默认启用优化不意味着默认开启 JFR、逐帧导出或系统采集。旧采集回执缺帧源字段时仍按历史 Compose 格式解释，不能据当前默认值补造成 VBlank 证据。

窗口关闭继续先取消帧源再销毁窗口；UI 不 join native 等待，COM 由创建线程释放，未声明关闭的真实故障继续传播。本次不新增 classic mpv 兼容工作，不改后端选择、弹幕位移公式、暂停、seek 或倍速。

## 依据与边界

保留既有独立视频层改善逐帧顿挫的用户观察；VBlank 实采显示持续运动步长与显示间隔的错配明显收敛。关闭竞态另有真实窗口／DXGI 回归证据。本决定落实用户希望普通启动获得同一组合改善的目标。

默认接入不宣称偶发长尾已全部修复，也不把受扰动的深探针视为 GPU 根因证明；光学、多屏、所有设备与正式播放验收边界继续保留。修订阶段的直接测试及源码版本另记在检查点工作记录，不把旧候选测试当作新默认版本全量通过。
