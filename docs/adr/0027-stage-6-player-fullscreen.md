# ADR 0027: 播放器全屏（Desktop 整窗铺满 + Android 沉浸式锁横屏）

- 状态: 已接受
- 日期: 2026-06-25
- 相关: ADR-0004、ADR-0020、ADR-0026、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

用户要求在播放器 overlay 增加全屏按钮与全屏行为，覆盖 Desktop 与 Android（移动端 + TV）。已确认的交互语义：

- 平台范围：Desktop + Android（移动端 + TV）。
- 移动端全屏语义：沉浸式隐藏系统栏 + 锁横屏。
- 进入 / 退出：按钮切换 + Esc / 返回键双端可用；鼠标双击仅桌面生效（Android 无双击）。
- 返回 / Esc 优先级：先退全屏，再退播放器。
- chrome 隐藏：导航骨架 + Windows 自定义标题栏（见 ADR-0020）全部隐藏，播放铺满客户区。
- 状态归属：app-shell 持有全屏状态，回调上提给平台入口。
- 能力门控：不门控，按钮始终显示（TV 除外）。
- 持久化：不持久化。
- TV：不显示全屏按钮；进入播放器即自动进入全屏态；跳过锁横屏；TV 返回键直接退出播放器。

桌面端的核心难点：mpv 通过 `--wid` 渲染进应用页面区域内的 AWT child Canvas（HWND），透明 overlay 跟随页面 bounds（见既有桌面播放架构与 ADR-0020）。要让画面铺满整块显示器，必须改变这一可见区域的几何。

向 overlay 控件层与 `VideoPlayerUi` 新增全屏入参、并在 app-shell 持有全屏态、回调上提到平台入口，影响页面职责、模块边界与导航流程（全屏时隐藏导航骨架与窗口 chrome、改写返回键优先级），属于中变更，按项目规则记录本 ADR。

## 决策

### 状态与回调链路（commonMain / app-shell）

- `PlayerOverlayContent` / `PlayerOverlayControls` / `PlayerControlRow` 新增 `isFullscreen: Boolean` 与 `onToggleFullscreen: (() -> Unit)?`。全屏按钮仅在 `onToggleFullscreen != null` 时显示；图标按 `isFullscreen` 在 `Icons.Filled.Fullscreen` / `FullscreenExit` 间切换；文案经 `localizedAppText` 提供简体中文 / 英文（全屏 / 退出全屏），符合 i18n 规则。
- 桌面双击切换：在 overlay 根 Box 上以 `detectTapGestures(onDoubleTap = ...)` 绑定，仅当 `LocalInputProfile == Pointer` 且 `onToggleFullscreen != null` 时安装；触摸 / 遥控不绑定双击。
- `VideoPlayerUi` 与 `PlatformPlayerSurfaceContent`（expect/actual，Desktop / Android）新增同名入参并逐层下传到 `PlayerOverlayContent`。
- `PlayerRoute` 新增 `isFullscreen` / `onToggleFullscreen`，由 app-shell 注入。
- app-shell（`AppShell`）持有 `playerFullscreen` 状态（`remember`，不持久化）：
  - 离开播放器路由时复位为 false；TV（`LocalIsTv == true`）进入播放器即置为 true（自动全屏）。
  - `fullscreenActive = playerActive && playerFullscreen`。
  - 全屏时 `showNavigation = false`（隐藏导航骨架），并跳过 `windowOverlay`（隐藏桌面自定义标题栏 chrome），播放铺满客户区。
  - 返回键优先级：非 TV 全屏时先退全屏（`playerFullscreen = false`），再退播放器；TV 返回直接退出播放器（`nav.goBack()`）。
  - `fullscreenActive` 变化经新增的 `onPlayerFullscreenChanged: (Boolean) -> Unit` 回调上提给平台入口。
  - TV 不显示全屏按钮：向 `PlayerRoute` 传 `onToggleFullscreen = null`。

### Desktop 全屏 = 整窗 SetWindowPos 铺满显示器（方案一）

- 平台入口（`app/desktop/main.kt`）持有 `WindowsFullscreenController`，在 `onPlayerFullscreenChanged` 中 `apply(fullscreen)`。
- 进入全屏：保存 owner 窗口当前外框 RECT（`GetWindowRect`），再用 `SetWindowPos` 把整个 owner 窗口移动 / 拉伸到所在显示器的完整显示区域（`MonitorFromWindow` + `GetMonitorInfo` 的 `rcMonitor`，铺满整块屏幕）。
- 退出全屏：用保存的 RECT 把 owner 窗口还原回原始位置与尺寸。
- 该方案**不修改** DWM 的 `WindowPlacement`（不触发系统最大化），**不操作任务栏**，整窗移动完全可逆；mpv child Canvas 与透明 overlay 仍按既有机制跟随页面 bounds，**零 reparent**。
- 该决策取代早期访谈中“不移动父窗口”的倾向：用户明确选择先用方案一验证。

#### 全屏尺寸锁定 + 消除边缘“白边”（去除 `WS_THICKFRAME`，2026-06-25 补充）

初版方案一只移动 / 拉伸窗口，未改变窗口样式，遗留两个问题：

1. 全屏后窗口边缘仍可触发系统 resize（`WS_THICKFRAME` 仍在，自定义标题栏 `WM_NCHITTEST` 仍按几何把边缘判为缩放边框）。
2. 边缘仍残留一圈页面色让出间隙（“白边”）：既有 v1.44 机制对 mpv Canvas 与 overlay 用 `SetWindowRgn` 内缩让出 owner resize 边框，铺满时这圈让出露出页面色 surface fill。

修正：`WindowsFullscreenController.enter()` 在铺满前去除 owner 窗口的 `WS_THICKFRAME`（保存原 `GWL_STYLE`），`exit()` 还原。该单一样式位作为全屏信号被三处读取：

- 自定义标题栏 `WM_NCHITTEST`（`WindowsWindowProcedure.computeHitResult`）：新增 `hasResizableFrame()` 守卫，无 `WS_THICKFRAME` 时跳过缩放边框命中，边缘回落客户区 / 标题区，光标与“系统已锁定尺寸”一致。
- overlay 区域让出（`playerOverlayResizeBorder`）与 mpv Canvas 区域让出（`applyMpvSurfaceResizeBorderRegion`）：经共享 helper `ownerWindowHasResizableFrame(ownerHwnd)` 判定，无 `WS_THICKFRAME` 时 resize 边框取零，不再内缩，画面贴到显示器边缘、消除页面色间隙。

去除 `WS_THICKFRAME` 在系统层面锁定尺寸（含禁止 Aero Snap 缩放），不依赖任何轮询 / 超时 / 兜底；样式与外框均保存原值并在退出时还原，完全可逆。三处读取以 owner HWND 的实时样式位为唯一信号，无需向 Compose 签名再加全屏入参。

### Android 全屏（移动端 / TV）

- 平台入口（各 `MainActivity`）在 `onPlayerFullscreenChanged` 中切换沉浸式系统栏：`WindowInsetsControllerCompat.hide(systemBars())` + `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`；退出时 `show(systemBars())`。
- 移动端额外锁横屏：进入全屏 `requestedOrientation = SCREEN_ORIENTATION_LANDSCAPE`，退出 `SCREEN_ORIENTATION_UNSPECIFIED`。
- TV 跳过锁横屏（TV 固定横屏），仅切换沉浸式系统栏。

## 否决的替代方案

1. **方案二（备选）：把 mpv child Canvas reparent 到覆盖整块显示器**。可在不移动 owner 窗口的前提下让画面铺满，但需要对运行中的 child Canvas 做 reparent / 还原，复杂度与回归风险更高，且在当前环境难以可验证。按用户指示先用方案一；若后续验证方案一不合适（例如 child Canvas 在整窗移动后出现裁剪 / 不铺满 / overlay 错位），再切换到方案二。记录于 `docs/stage-follow-ups.md`。
2. **桌面使用 DWM `WindowPlacement.Maximized`（系统最大化）**。最大化仍受任务栏与系统边框影响，不是“铺满整块显示器”的真全屏，且与自定义标题栏窗口过程（ADR-0020）的最大化内缩逻辑耦合。否决。
3. **持久化全屏偏好**。用户明确不持久化。否决。
4. **TV 显示全屏按钮 / TV 锁横屏**。TV 固定横屏、遥控操作，进入即全屏更自然；用户明确 TV 不显示按钮、返回直接退播放器。否决。

## 后果

正面:

- feature / playback / UI 仅新增后端中性的全屏入参；全屏状态集中在 app-shell 持有，平台差异（窗口移动 / 沉浸式 / 锁横屏）封装在各平台入口。
- 桌面方案一整窗移动完全可逆（保存 / 还原 RECT），不触碰 DWM placement 与任务栏，不 reparent child Canvas，不引入固定超时 / 重试 / 截断 / 静默兜底。
- 返回键优先级（先退全屏再退播放器）与 chrome 隐藏在 app-shell 统一处理，双端一致；TV 行为单独分支。

成本 / 已知限制:

- 桌面方案一是否在所有多显示器 / 高 DPI 组合下让 child Canvas 完整铺满，需真机验证；若不合适需切换方案二（已记录 fallback）。
- `WindowsFullscreenController` 仅 Windows 生效；非 Windows 桌面平台 `enter` / `exit` 为 no-op（当前桌面正式入口即 Windows）。
- Android 沉浸式 + 锁横屏在不同厂商 ROM 下的系统栏行为需真机验证。

## 验证

- `:shared:video-player:video-player-ui:compileKotlinDesktop`、`:shared:video-player:video-player-ui:compileAndroidMain`
- `:shared:feature:player`、`:shared:app-shell` 编译
- `:app:desktop` 编译；Windows desktop 真机：全屏按钮 / 双击 / Esc 进退全屏，窗口铺满显示器并可还原，导航骨架与标题栏隐藏。
- `:app:android-mobile`、`:app:android-tv` 编译；Android 真机：移动端沉浸式 + 锁横屏、返回先退全屏再退播放器；TV 进入即全屏、返回直接退播放器。
