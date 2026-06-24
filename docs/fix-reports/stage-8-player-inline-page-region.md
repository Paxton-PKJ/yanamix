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

- 已废弃 / Superseded by stage plan v1.60：v1.59 风险曾记录”透明 overlay 仍是单独 owned Compose 窗口，但位置和尺寸改由 mpv surface HWND 的真实屏幕矩形驱动”。当前几何源已改为主窗口客户区内的 `PlayerContentBounds`，详见上方 2026-06-23 更新段落。
- 页面区域内的控制 overlay 可能仍与视频内容重叠；这是播放器控制组件继续使用叠加方案的预期行为，不应扩展到窗口控制或返回按钮区域。
- 竖屏 UI 进入播放时 desktop 入口只在浮动窗口状态下提升窗口宽度；最大化状态本身已满足横屏 UI 空间，仍需人工冒烟确认实际窗口管理器行为。

---

## Update 2026-06-24: 修复 overlay 位置振荡与尺寸不跟随（v1.61）

### Background

v1.60 上线后用户冒烟发现三个问题：

1. **视频未加载完成时调整主窗口尺寸，overlay 不跟随。** 加载完成后尺寸和位置都不正确。
2. **展开/收起侧边栏触发重定位后仍有向左上方固定偏移。**
3. **偶发振荡：** 窗口焦点回到应用时，overlay 在左上和正确位置间反复运动，直到拖动窗口或调整尺寸。

### Root Cause

通过 grilling 分析确认根因：

1. **双权威竞争（主因）：** `DesktopPlayerOverlayWindow` 每次 `contentBounds` 变化时重新计算 `initialWidth`/`initialHeight` 并构造新 `WindowState`，其 `position = WindowPosition.PlatformDefault`。Compose Desktop 在重组时将 `WindowState` 应用到原生窗口（移向平台默认位置），而 `DeferWindowPos` 随后又纠正回来。两个权威交替控制 → 振荡。
2. **`WM_ACTIVATE` 放大振荡：** 焦点回到应用时 `onActivationChanged(true)` 触发 sync，此时 Compose 正好重组并争夺位置 → 无限循环。
3. **Compose sync 延迟一帧：** 即使已在 EDT 上，`scheduleSync()` 仍通过 `invokeLater` 额外延迟一个 event-loop turn 才执行实际定位。窗口 resize 或侧边栏动画时 overlay 永远慢一帧。

### Change

- `WindowState` 改为 `remember` 创建一次（`position = PlatformDefault`, 固定初始尺寸 800x600dp），后续不再随 `contentBounds` 变化重建。Compose 不再参与 overlay 几何管理，`DeferWindowPos` 是唯一权威。
- `syncBounds(bounds: PlayerContentBounds)` 从 Compose 调用时，如果已在 EDT 则直接执行 `syncNow()`，不再额外 `invokeLater`。实现逐帧跟随。
- Win32 消息驱动的 `syncBounds()`（无参数版，用 `lastBounds`）保留 coalescing，避免 `WM_WINDOWPOSCHANGED` 高频冗余调用。
- 移除 `WM_ACTIVATE` 触发的 sync 和 `onActivationChanged` 方法。Owned window 的 z-order 由 Windows 自动维护，激活事件不应触发位置重算。
- 清理 `User32Ext` 中不再使用的 `WM_ACTIVATE` 和 `WA_INACTIVE` 常量。

### Limits / Guards

本次未新增任何超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

`PlayerOverlayWindowSync` 的同步策略区分两条路径：Compose bounds 更新时同步执行（不延迟），Win32 消息驱动时保留事件队列合并（避免高频冗余）。两条路径都不基于固定时间等待，不会因等待较久而判失败。

### Verification

- Desktop 编译验证待执行。
- Desktop GUI 人工冒烟待执行：进入播放器后调整主窗口尺寸（视频加载前后）、展开/收起侧边栏、切换窗口焦点，确认 overlay 逐帧跟随且无振荡。

### Risk

- `WindowState` 初始尺寸 800x600dp 仅用于 Compose window 创建时的瞬间，首次 `syncNow()` 会立即用 `DeferWindowPos` 覆盖为正确尺寸。如果首次 sync 延迟（overlay HWND 初始化慢），用户可能看到一帧错误尺寸的 overlay——但 `setupOverlayWindow` 已先 `SW_HIDE`，直到首次 sync 成功才 `SW_SHOWNOACTIVATE`，所以实际不可见。
- 移除 `WM_ACTIVATE` sync 后，如果 Windows 在某些极端情况下不维护 owned window z-order（理论上不应发生），overlay 可能被遮挡。发生时需重新引入仅做 z-order 提升（`SWP_NOMOVE | SWP_NOSIZE`）的 activate 处理。

---

## Update 2026-06-24: 修复主窗口原生拖拽 resize 期间 overlay 不跟随（v1.62）

### Background

用户继续反馈：通过应用主窗口边缘拖拽调整尺寸时，播放器 overlay UI 的尺寸不会跟随调整；通过 AltSnap 触发的主窗口尺寸调整，overlay 能跟随。grilling 结论是：Windows 原生边缘拖拽进入 modal size/move loop 后，主窗口 composition 与 overlay `Window` composition 都不会运行。旧实现依赖 `DisposableEffect(installation, contentBounds)` 与 `lastBounds` 的最新尺寸，因此在 modal loop 期间读到 stale bounds；AltSnap resize 不走同一 modal loop，表现正常。

### Change

- `WM_WINDOWPOSCHANGED` 只作为同步触发，不再依赖 `WINDOWPOS` 推导几何。
- 几何源统一为 `GetClientRect(ownerHwnd)` + `ClientToScreen(ownerHwnd, POINT(...))`，避免手算 non-client 区、DPI、`WM_NCCALCSIZE` hook 与系统主题差异。
- `WM_ENTERSIZEMOVE` 记录 `isDragging` 与 `dragStartLeftPx` / `dragStartTopPx`；拖拽中用起始偏移和实时 owner client size 计算 overlay bounds；`WM_EXITSIZEMOVE` 先沿用拖拽算法最终同步一次，再清空拖拽状态。
- `WM_ENTERSIZEMOVE` 时若 `lastBounds == null`，拖拽起始偏移按 `(0, 0)` 记录；该路径只覆盖 overlay 还未拿到 Compose 内容 bounds 时的原生拖拽，后续 Compose relayout 会写入真实 `lastBounds`。
- `DisposableEffect(installation, contentBounds)` 移到主窗口 composition 作用域，非拖拽路径继续把 Compose relayout 后的 `PlayerContentBounds` 写入 `lastBounds`，不再依赖 overlay `Window` composition 执行。
- overlay 原生定位使用 `SetWindowPos(overlayHwnd, null, x, y, width, height, SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOCOPYBITS)`。当前 overlay 已通过 `GWL_HWNDPARENT` 建立 owned window 关系，因此不使用运行时 `HWND_TOPMOST` 纠正 z-order；`SWP_NOREDRAW` 已在 v1.63 移除，避免透明 Compose overlay resize 只在偶然动画 / 交互 invalidation 时才重新布局。
- 几何同步入口增加 `IsIconic(ownerHwnd)` guard，最小化期间跳过 owner client 几何读取和 overlay 定位。

### Update 2026-06-24: 移除 overlay resize 的 `SWP_NOREDRAW`（v1.63）

用户补充确认：主窗口右边缘原生 resize 期间，overlay 只有在刚被鼠标唤出、控制层显示且存在动画 / 交互 invalidation 时偶现能够跟随重新布局。该证据反证了 v1.62 中“Skiko 自己管理 overlay 重绘，因此可以传 `SWP_NOREDRAW`”的假设。

处理方式：`SetWindowPos` flags 改为 `SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOCOPYBITS`，只移除 `SWP_NOREDRAW`，不额外叠加 `InvalidateRect`。这样让 Windows 在 overlay native bounds 改变时按正常路径触发重绘；不激活、不改变 z-order、不拷贝旧 bits 的约束保持不变。

### Limits / Guards

本次未新增任何超时、长度上限、条数上限、重试上限、截断或静默 fallback。

Win32 拖拽同步路径假设从 `WM_ENTERSIZEMOVE` 到 `WM_EXITSIZEMOVE` 期间，播放器内容区在 owner client 内的偏移保持为该次拖拽开始时 `lastBounds` 记录的值。侧边栏可在拖拽前后展开或收起；这类布局变化由 Compose relayout 更新 `lastBounds`，不在 Win32 拖拽同步路径中重新推导。拖拽过程中跨响应式布局断点时，overlay 按起始偏移定位，`WM_EXITSIZEMOVE` 后 relayout 纠正，可能视觉跳变。

`IsIconic(ownerHwnd)` guard 不是超时 / 重试类防御逻辑；它基于 Win32 最小化窗口 client 几何不可作为 overlay 定位依据的客观限制，影响范围仅为最小化期间跳过几何同步。

### Verification

- 红色反馈 loop：`.\gradlew.bat :shared:video-player:video-player-ui:desktopTest --console=plain` 曾失败于 `playerOverlayBoundsInOwnerClient` 未实现。
- Windows Gradle 验证已执行：`.\gradlew.bat :shared:video-player:video-player-ui:desktopTest --console=plain`，结果 `BUILD SUCCESSFUL in 6s`。
- Windows Gradle 验证已执行：`.\gradlew.bat :shared:video-player:video-player-ui:desktopTest :shared:app-shell:allTests :app:desktop:compileKotlin --console=plain`，结果 `BUILD SUCCESSFUL in 24s`。
- Desktop GUI 人工冒烟尚未执行；仍需真实窗口复核：主窗口边缘拖拽时 overlay 跟手、AltSnap resize 不回归、`WM_EXITSIZEMOVE` 后最终状态不回弹 / 不跳到旧尺寸、最小化 / 恢复 / 最大化确认 owned window 自动可见性。

### Risk

- 拖拽期间跨响应式布局断点时可能在松手后发生一次视觉纠正跳变；该限制来自不在 modal resize loop 中运行 Compose relayout，也不在 Win32 路径推导响应式布局。
- 当前仍保留 `WM_SIZE` 的最小化 / 恢复分支。若后续真实桌面冒烟确认 owned window 已自动隐藏 / 恢复，可删除该分支；若不自动恢复，则保留并在验证记录中说明依据。
