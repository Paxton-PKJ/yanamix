# Fix Report: Stage 8 player inline page region

## Background

用户要求进入播放器时先不做播放器独占整窗，而是只加载到应用页面区域内，以保持当前应用的边缘缩放、窗口控制组件、窗口拖拽功能和页面返回按钮继续生效。用户随后明确补充：播放器控制组件仍然使用叠加方案，且播放器区域不覆盖侧边栏。后续用户继续要求：横屏 UI 窗口状态下播放器 UI 只能跟随应用主窗口移动 / 缩放，不能单独被鼠标拖动或触发自身缩放；修复播放器 UI 偶发尺寸小于播放画面且定位不正确；点击播放时若处于竖屏 UI，必须切换为横屏 UI 且侧边栏处于收起状态。

此前 desktop 播放页在取得 owner window 后会创建 `DesktopPlayerOverlayWindow`，由独立透明 owned Compose 窗口承载播放器控件。该方案能绕开 Windows AWT heavyweight child window 遮挡 Compose 控件的问题，但 overlay 同步到主窗口客户区，容易覆盖当前 Stage 8 已建立的窗口 chrome 与统一返回入口体验。

后续排查确认 v1.58 的 `Compose scene bounds + owner client physical size` 换算仍不是正确几何权威：mpv 实际画面绑定在 `SwingPanel` 内的 AWT Canvas / child HWND，Compose `boundsInWindow()`、顶层 owner client 与 AWT child window 在初始创建、侧边栏宽度动画和窗口 frame / DPI 变化期间可能有不同原点和不同刷新节奏。这会导致 overlay 和视频画面分别从不同几何来源刷新，表现为初始尺寸位置错误、主窗口 resize 时频闪，以及侧边栏展开/收起时抖动后留下错误定位。

同时，desktop `DesktopSurfacePanel` 每次 resize 都会发布带新 `preferredSize` 的 `PlayerSurfaceRequest`。`BindPlayerSurfaceRequest` 以完整 request 作为 `LaunchedEffect` key，尺寸变化会触发旧 surface unbind 和新 surface bind；侧边栏动画和窗口 resize 会把普通尺寸变化放大成 mpv `--wid` 反复重绑，造成播放画面本身频闪。

## Change

- `DesktopPlayerSurfaceContent` 保留控制组件透明 overlay：mpv `--wid` 绑定页面内 `PlayerSurfaceHost`，`DesktopPlayerOverlayWindow` 继续承载 `PlayerOverlayContent`。
- `DesktopPlayerOverlayWindow` 的同步范围从主窗口客户区改为 `VideoPlayerUi` 页面 bounds，使控制 overlay 只覆盖播放器页面区域。
- `AppRoute.Player` 不再跳过 `YanamixNavigationScaffold` 的内容 padding，且保持顶层导航可见；横屏侧边栏由 app-shell 保留，播放器视频 surface 与透明 overlay 均限制在侧边栏右侧的页面内容区。
- `DesktopPlayerOverlayWindow` 设为不可 resize，并移除 overlay HWND 的 caption / thick frame style；overlay `WM_NCHITTEST` 只让控制区域接收事件，中间视频区域透传给 owner，避免 overlay 自身触发拖动或缩放。
- v1.58 的 Compose scene bounds 与 owner client physical size 换算已废弃；v1.59 改为让 `PlayerSurfaceHost` 发布 mpv 实际绑定的 AWT Canvas / source HWND，overlay 同步时重新读取该 HWND 的 `GetWindowRect`，使透明 overlay 与 mpv 画面共享同一个 Win32 窗口矩形。
- Desktop `PlayerSurfaceRequest` 不再携带 resize 期间变化的 `preferredSize`；只在 surface 出现 / 消失或实际 AWT Canvas 变化时影响绑定生命周期。Windows `--wid` 路径由同一个 child HWND 自身尺寸变化承载 resize，不需要通过重新 bind surface 传尺寸。
- `PlayerOverlayWindowSync` 在同一个 AWT EDT 事件轮中合并多次 move/resize 通知，只应用最新完整 surface HWND snapshot；这是事件队列级合并，不是固定时间 debounce、超时、重试上限或静默回退。
- overlay HWND 安装后先隐藏，首次成功读取有效 surface HWND 几何并 `SetWindowPos` 后再 `SW_SHOWNOACTIVATE` 显示，避免刚进入播放器时默认尺寸/位置的透明 overlay 闪现。
- app-shell 增加竖屏 UI 进入播放器前回调；desktop 入口在竖屏 UI 点击播放时把浮动窗口宽度提升到横屏 UI 断点；Player route 进入时横屏侧边栏初始收起。
- 公共播放器 UI 注释同步为 desktop 页面内布局。

## Limits / Guards

本次未新增任何超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

`PlayerOverlayWindowSync` 的合并策略只把同一 AWT EDT 布局/窗口消息轮内的多次同步请求延后到下一轮执行一次，目的是避免使用“旧 surface bounds + 新 owner 窗口事件”这类不完整组合。它不基于时间，不会因为等待较久而失败，也不会丢弃最终几何；下一次 surface 或 owner 窗口事件仍会重新读取 source HWND 的真实 `GetWindowRect`。

## Test Plan

- `.\gradlew.bat :shared:video-player:video-player-ui:allTests :shared:app-shell:allTests :app:desktop:compileKotlin`
- `.\gradlew.bat :shared:video-player:video-player-ui:desktopTest :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin`
- Desktop 人工冒烟：从详情页进入播放器，确认视频只在侧边栏右侧的页面内容区域内加载；播放器控制组件仍叠加在视频区域；侧边栏、右上窗口控制按钮、顶部拖拽区、窗口边缘缩放和页面返回按钮可用。
- Desktop 人工冒烟补充：横屏 UI 播放时拖动或缩放只能作用于主窗口，overlay 自身不可作为独立窗口被拖动或缩放；高 DPI / 拖动 / 缩放后 overlay 尺寸与视频区域一致；从竖屏 UI 点击播放后切到横屏 UI 且侧边栏初始收起。

## Verification

- Windows Gradle 验证已重新执行：`.\gradlew.bat :shared:video-player:video-player-ui:allTests :shared:app-shell:allTests :app:desktop:compileKotlin`，结果 `BUILD SUCCESSFUL`。
- Windows Gradle 验证已执行：`.\gradlew.bat :shared:video-player:video-player-ui:desktopTest :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin`，结果 `BUILD SUCCESSFUL`。
- v1.59 Windows Gradle 验证已执行：`.\gradlew.bat :shared:video-player:video-player-ui:desktopTest :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin`，结果 `BUILD SUCCESSFUL in 10s`。
- Desktop 人工冒烟尚未在本轮执行。

---

## Update 2026-06-23: overlay 改用主窗口客户区坐标定位（stage plan v1.60）

### Background

提交 `b23c83c5266dc3cfafe592ccf3c9072e8dfb0122` 修复了上一次实现后的文档缺口。用户在 grilling 会话中继续指出：播放器 UI overlay 的定位准确性和稳定性不足，倾向改为以主应用窗口定位，而不是读取播放器 child window rect；同时主窗口频繁 resize、侧边栏展开 / 收起时，播放器窗口不应因子窗口几何刷新节奏造成错误定位或崩溃风险。

v1.59 曾把 mpv 实际 AWT child window HWND 的 `GetWindowRect` 作为 overlay 几何源。该方案仍让 overlay UI 依赖 child HWND rect 的发布 / 刷新节奏。v1.60 将 overlay 几何改为主窗口客户区内的 Compose 播放器内容 bounds，再由 owner HWND 转换到屏幕坐标。

### Change

- 新增 `PlayerContentBounds(leftPx, topPx, widthPx, heightPx)` 表示播放器内容区在主窗口客户区内的坐标和尺寸。
- 删除 `PlayerOverlayScreenBounds` 的 `sourceHwnd` 路径和 `latestUsableOverlayBounds()`。
- `DesktopPlayerSurfaceContent` 通过 `onGloballyPositioned` / `positionInWindow()` 获取播放器内容 bounds，并用正尺寸 bounds 作为 overlay 创建条件。
- `PlayerOverlayWindowSync` 持有 owner HWND；同步时用 `ClientToScreen(ownerHwnd, POINT(leftPx, topPx))` 转为屏幕坐标，再通过 `DeferWindowPos` 定位 overlay。
- `DesktopPlayerSurfaceHost` 不再通过 AWT `ComponentListener` 发布 overlay bounds，也不再读取 child HWND `GetWindowRect`；该类只负责 surface request 的出现 / 消失。
- `PlayerSurfaceHost` expect / actual 签名移除 `onDesktopScreenBoundsChanged`，Android actual 同步精简。
- `User32Ext` 新增 `ClientToScreen` JNA 绑定；`WM_WINDOWPOSCHANGED` 仍保留为主窗口移动 / 缩放后的补充同步触发。

### Limits / Guards

本次未新增任何超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

overlay 创建条件只检查 `PlayerContentBounds` 是否为正尺寸；无有效内容 bounds 时不创建 / 不显示 overlay，不伪造定位成功。`PlayerOverlayWindowSync` 沿用事件队列合并方式，仅在同一 AWT EDT 事件轮中合并同步请求，不基于固定时间等待，也不会因等待时间较长判失败。

### Verification

- 附件聊天记录显示 Desktop 编译通过：`:shared:video-player:video-player-ui:compileKotlinDesktop`。
- 附件聊天记录显示 Desktop 测试通过：`:shared:video-player:video-player-ui:desktopTest`。
- 附件聊天记录显示 Android 编译通过：`:shared:video-player:video-player-ui:compileAndroidMain`，结果 `BUILD SUCCESSFUL in 18s`。
- Desktop GUI 人工冒烟尚未在本轮执行，仍需在真实窗口环境复核进入播放器、主窗口缩放和侧边栏展开 / 收起期间 overlay 与播放画面对齐。

### Risk

该修复把 overlay UI 的几何源切回主窗口客户区内的 Compose 内容 bounds，而 mpv 视频仍渲染在 AWT child window 中。理论上可避免读取 child HWND rect 的刷新节奏问题，但仍需真实窗口冒烟确认 Compose 内容 bounds 与 AWT child window 在 DPI、侧边栏动画和窗口 resize 期间保持视觉一致。

## Risk

- 已废弃 / Superseded by stage plan v1.60：v1.59 风险曾记录“透明 overlay 仍是单独 owned Compose 窗口，但位置和尺寸改由 mpv surface HWND 的真实屏幕矩形驱动”。当前几何源已改为主窗口客户区内的 `PlayerContentBounds`，详见上方 2026-06-23 更新段落。
- 页面区域内的控制 overlay 可能仍与视频内容重叠；这是播放器控制组件继续使用叠加方案的预期行为，不应扩展到窗口控制或返回按钮区域。
- 竖屏 UI 进入播放时 desktop 入口只在浮动窗口状态下提升窗口宽度；最大化状态本身已满足横屏 UI 空间，仍需人工冒烟确认实际窗口管理器行为。
