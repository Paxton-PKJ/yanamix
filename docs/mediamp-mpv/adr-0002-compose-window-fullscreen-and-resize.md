# ADR-0002: MediaMP 主画布使用非独占 Win32 全屏与交互 resize 渲染门控

- 状态：Accepted
- 日期：2026-07-22
- 范围：Windows MediaMP Compose-canvas 后端

## Context

MediaMP 视频是主 Compose/Skiko 场景中的普通 draw call。初版直接把主窗口切换为
`WindowPlacement.Fullscreen/Floating`，并复用窗口态导航壳的 content padding。真实测试暴露出一组同源问题：

- 全屏顶部仍保留桌面标题栏 inset，露出下层详情页；
- 点击另一显示器后 Compose 独占全屏态会退出；
- 退出全屏或返回页面时主 Skiko 窗口 placement/scene 重配卡顿，偶现画面尺寸与点击坐标系不一致；
- 从 Maximized 进入全屏后，无条件写回 Floating 丢失原窗口状态；
- 连续手动拖边 resize 时，MediaMP 的 D3D11 shared texture 与 Skiko D3D12 swapchain 同时重配，应用可能长时间阻塞。

这些问题只属于 MediaMP 主窗口画布路径。mpv 后端已经通过独立的 child Canvas + overlay reparent
控制器实现全屏，不能让本决策改变其 HWND 生命周期。

## Decision

1. MediaMP 不再使用 Compose Desktop 的 `WindowPlacement.Fullscreen`。`app/desktop` 新增专用
   `WindowsComposeFullscreenController`：
   - 进入时保存完整 Win32 `WINDOWPLACEMENT` 与 `GWL_STYLE`；
   - 去除 caption/thickframe/maximized 样式位，并用一次 `SetWindowPos` 铺满当前显示器 `rcMonitor`；
   - 退出时恢复原 style 与原 `WINDOWPLACEMENT`，因此 Floating/Maximized 都按进入前状态恢复；
   - 不使用 exclusive fullscreen，不因另一显示器获得焦点而改变全屏状态。
2. `YanamixNavigationScaffold(showNavigation=false)` 在 Rail/Side 布局直接把完整客户区交给内容，传入零
   `PaddingValues`，不再保留窗口态的 title inset 或侧栏 overlap。
3. Windows 自定义窗口过程把 `WM_ENTERSIZEMOVE/WM_EXITSIZEMOVE` 作为唯一的交互 resize 生命周期信号。
   仅在这段明确生命周期内卸载 `MpvMediampPlayerSurface`，由既有黑色播放器容器承接；播放与音频不停，
   释放鼠标后重新挂载 surface ring。
4. mpv 的 `Win32PlayerFullscreenController`、Canvas reparent、透明 overlay 和 resize 策略保持不变。

## Consequences

- MediaMP 全屏不再触发 Compose `WindowPlacement` 独占切换，退出路径只做有限的 Win32 style/placement 恢复。
- 从最大化进入全屏后会恢复最大化；从浮动窗口进入则恢复原 normal bounds。
- 交互拖边期间视频区域短暂为黑色，但播放器时钟、音频和会话保持运行；这是由明确 Windows 消息驱动的
  可见降级，不含超时、重试次数或 resize settle 猜测。
- 程序化 resize 不触发该门控；如果后续证据表明程序化 resize 也会稳定复现 GPU 阻塞，应另行记录并设计，
  不扩张当前触发范围。

## Verification

- `WindowsComposeFullscreenControllerTest`：完整 placement 恢复、Maximized 恢复、重复 enter/exit 幂等。
- `WindowsComposeFullscreenControllerTest.interactiveResizeSuspendsOnlyTheMediampGpuSurface`：门控边界。
- `YanamixNavigationScaffoldDesktopTest`：真实 Side scaffold 在隐藏导航时内容边界为完整 `800×600`，并保存
  带边框截图验证四边覆盖。
- mpv 后端编译/测试继续通过，确认未进入 MediaMP 控制器。
