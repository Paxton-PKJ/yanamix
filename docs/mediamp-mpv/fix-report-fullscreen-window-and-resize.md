# MediaMP 全屏、窗口恢复与连续 resize 修复报告

## 覆盖问题

- 8：全屏顶部未铺满，露出媒体详情页。
- 9：全屏时点击其他显示器导致全屏态消失。
- 12：退出全屏及返回路径明显卡顿。
- 13：退出全屏并返回详情后，偶现渲染区域/比例与真实窗口不符及大片白区。
- 14：窗口化播放时反复 resize 导致应用长时间卡死。
- 15：最大化进入全屏后退出变为窗口化。

## 根因

1. `YanamixNavigationScaffold` 的 Rail/Side 分支在 `showNavigation=false` 时只隐藏 SideNavigation，本身仍创建
   带 `contentTopInset` 和 `NavigationContentCornerRadius` overlap 的页面 Surface；播放器继续应用该 padding。
2. MediaMP 通过 `WindowPlacement.Fullscreen/Floating` 切换主 Compose/Skiko 窗口。该路径是独占全屏语义，
   失焦与退出会让主窗口 placement、客户区和 Skiko scene 同时重配；退出还无条件写 Floating，未保存
   Maximized。
3. MediaMP surface 通过 D3D11 shared texture 与 Skiko D3D12 设备互操作。手动拖边时两端跟随每一帧尺寸
   变化，连续操作会积累 GPU/context 重配阻塞。

## 修复

- 隐藏导航时 Rail/Side scaffold 直接下发零 padding 的完整客户区。
- MediaMP 改用 `WindowsComposeFullscreenController` 非独占无边框铺满：保存并恢复完整 Win32 placement/style，
  不再写 `WindowPlacement.Fullscreen/Floating`。
- 自定义窗口过程发布 Windows 原生交互 resize 生命周期；期间只卸载 MediaMP GPU surface，结束后重新挂载。
- 最大化窗口的 `WM_NCCALCSIZE` 内缩只在仍有 `WS_THICKFRAME` 时执行，避免无边框全屏被额外内缩。
- mpv child-window/overlay 全屏路径不修改。

## 新增降级逻辑说明

- **触发条件**：仅 Windows 发出 `WM_ENTERSIZEMOVE` 后、`WM_EXITSIZEMOVE` 前。
- **目的**：阻止 MediaMP D3D11 surface ring 与 Skiko D3D12 swapchain 在每个手动拖边帧同时重配，解决已真实
  复现的长时间卡死。
- **影响范围**：仅 MediaMP Compose-canvas 视频画布；拖边期间视频区域为既有黑底，音频、播放时钟、会话
  与 mpv 后端均不受影响。
- **退出条件**：系统明确的 `WM_EXITSIZEMOVE`，没有固定超时、轮询次数或猜测性 settle 延时。
- **风险**：若窗口过程未收到退出消息，surface 会保持卸载；窗口过程销毁时主入口显式清除状态，避免跨窗口
  生命周期残留。后续真机需继续覆盖 Alt+F4、最小化和显示器热插拔。

## 验证

```text
:app:desktop:test
:shared:ui:foundation:desktopTest
```

- 全屏控制器测试覆盖 Maximized/Floating 原状态恢复与重复请求幂等。
- resize 门控纯策略覆盖 active/inactive 两态。
- 真实 `YanamixNavigationScaffold` Compose 测试覆盖 `800×600` 四边边界、中心与边框像素，并输出
  `shared/ui/foundation/build/reports/navigation-scaffold/fullscreen-content.png` 供人工核验。
- 仍需用户在真实多显示器环境验证问题 9、12–15 的运行时手感；自动化不把 Win32 多显示器交互伪装为已验收。
