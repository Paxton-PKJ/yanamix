# Fix Report: Stage 8 player inline page region

## Background

用户要求进入播放器时先不做播放器独占整窗，而是只加载到应用页面区域内，以保持当前应用的边缘缩放、窗口控制组件、窗口拖拽功能和页面返回按钮继续生效。用户随后明确补充：播放器控制组件仍然使用叠加方案，且播放器区域不覆盖侧边栏。

此前 desktop 播放页在取得 owner window 后会创建 `DesktopPlayerOverlayWindow`，由独立透明 owned Compose 窗口承载播放器控件。该方案能绕开 Windows AWT heavyweight child window 遮挡 Compose 控件的问题，但 overlay 同步到主窗口客户区，容易覆盖当前 Stage 8 已建立的窗口 chrome 与统一返回入口体验。

## Change

- `DesktopPlayerSurfaceContent` 保留控制组件透明 overlay：mpv `--wid` 绑定页面内 `PlayerSurfaceHost`，`DesktopPlayerOverlayWindow` 继续承载 `PlayerOverlayContent`。
- `DesktopPlayerOverlayWindow` 的同步范围从主窗口客户区改为 `VideoPlayerUi` 页面 bounds，使控制 overlay 只覆盖播放器页面区域。
- `AppRoute.Player` 不再跳过 `YanamixNavigationScaffold` 的内容 padding，且保持顶层导航可见；横屏侧边栏由 app-shell 保留，播放器视频 surface 与透明 overlay 均限制在侧边栏右侧的页面内容区。
- 公共播放器 UI 注释同步为 desktop 页面内布局。

## Limits / Guards

本次未新增任何超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

## Test Plan

- `.\gradlew.bat :shared:video-player:video-player-ui:allTests :shared:app-shell:allTests :app:desktop:compileKotlin`
- Desktop 人工冒烟：从详情页进入播放器，确认视频只在侧边栏右侧的页面内容区域内加载；播放器控制组件仍叠加在视频区域；侧边栏、右上窗口控制按钮、顶部拖拽区、窗口边缘缩放和页面返回按钮可用。

## Verification

- Windows Gradle 验证已重新执行：`.\gradlew.bat :shared:video-player:video-player-ui:allTests :shared:app-shell:allTests :app:desktop:compileKotlin`，结果 `BUILD SUCCESSFUL`。
- Desktop 人工冒烟尚未在本轮执行。

## Risk

- 透明 overlay 仍是单独 owned Compose 窗口，但覆盖范围被限制为播放器页面区域；仍需实跑验证拖动、缩放、DPI 变化时与页面区域的同步精度。
- 页面区域内的控制 overlay 可能仍与视频内容重叠；这是播放器控制组件继续使用叠加方案的预期行为，不应扩展到窗口控制或返回按钮区域。
