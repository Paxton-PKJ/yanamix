# ADR 0027: 播放器全屏（Desktop canvas+overlay 独立全屏 + Android 沉浸式锁横屏）

- 状态: 已接受（v2，2026-06-26 修订）
- 日期: 2026-06-25（初版）；2026-06-26（v2 修订：Desktop 方案一 → 方案二）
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

### Desktop 全屏 = mpv Canvas + overlay 独立全屏（方案二，v2 2026-06-26）

> 已废弃 / Superseded：方案一（整窗 `SetWindowPos` 铺满显示器）。方案一将主 Compose 窗口全屏，mpv Canvas 和 overlay 被动跟随 Compose 布局扩展。实测暴露两个不可接受的问题：(1) 全屏后 Compose recomposition 隐藏 chrome 的时序与 Win32 `SetWindowPos` 异步，导致导航骨架/标题栏短暂残留；(2) Compose 渲染区域与 Win32 client area 之间存在 1-2px DWM border/shadow 残留（”白边”），无法在不绕过 Compose 渲染管线的前提下彻底消除。方案二彻底绕过 Compose 参与全屏渲染，从根因上解决这两个问题。

#### 核心思路

全屏时将 mpv Canvas HWND 从 Compose 树中 reparent 为独立顶层 `WS_POPUP` 窗口，直接铺满目标显示器；overlay HWND 独立调整为覆盖同一显示器。主 Compose 窗口保持原位不动（被遮挡），Compose 树中的播放器状态保持存活。退出全屏时 reparent canvas 回 Compose 容器。

#### 窗口层级与 Z-order

- 全屏态 canvas 为顶层 `WS_POPUP` 窗口，覆盖目标显示器 `rcMonitor`。
- overlay 通过 `SetWindowLongPtr(GWLP_HWNDPARENT, canvasHwnd)` 建立 owned 关系，自动保持在 canvas 上方。设置 owner 后立即 `SetWindowPos(overlay, canvas, ..., SWP_NOMOVE|SWP_NOSIZE|SWP_NOACTIVATE)` 强制 Z-order 刷新。
- 主 Compose 窗口保持原位、原 size，被 canvas + overlay 完全遮挡。

#### 进入全屏序列

```
1.  isTransitioning = true
2.  保存状态：canvas 原 parent HWND、原 WndProc、style/exstyle、相对 parent 的 rect；
    overlay 原 owner、原 rect；JPanel 原 layoutManager
3.  canvas.setIgnoreRepaint(true)
4.  JPanel.setLayout(null)
5.  SetThreadDpiAwarenessContext(PER_MONITOR_AWARE_V2) — 保存旧 context
6.  GetMonitorInfo(MonitorFromWindow(canvasHwnd, MONITOR_DEFAULTTONEAREST)) → rcMonitor
7.  canvas HWND: GetWindowLong → 去 WS_CHILD 加 WS_POPUP → SetWindowLong
8.  安装 canvas WndProc subclass（SetWindowLongPtr(GWLP_WNDPROC)，保留原 proc 链式调用）
9.  g_isFullscreen = true; g_ourPositionChangeInProgress = true
10. SetParent(canvasHwnd, NULL)
11. SetWindowLongPtr(overlay, GWLP_HWNDPARENT, canvasHwnd)
    SetWindowPos(overlay, canvas, ..., SWP_NOMOVE|SWP_NOSIZE|SWP_NOACTIVATE)
12. BeginDeferWindowPos(2)
      DeferWindowPos(canvas, HWND_TOP, rcMonitor, SWP_FRAMECHANGED|SWP_SHOWWINDOW)
      DeferWindowPos(overlay, HWND_TOP, rcMonitor, SWP_SHOWWINDOW)
    EndDeferWindowPos
13. g_ourPositionChangeInProgress = false
14. 还原 SetThreadDpiAwarenessContext
15. overlay WndProc 监听 WM_ACTIVATE → SetFocus 自己（focus pinning）
16. SetFocus(overlayHwnd)
17. overlay sync 禁用（全屏期间不跟踪 Compose bounds）
18. isTransitioning = false
19. emit state: isFullscreen = true
```

#### 退出全屏序列

```
1.  isTransitioning = true
2.  隐藏 overlay (SetWindowPos SWP_HIDEWINDOW)
3.  SetWindowLongPtr(overlay, GWLP_HWNDPARENT, 原 owner)
4.  g_isFullscreen = false; g_ourPositionChangeInProgress = true
5.  SetThreadDpiAwarenessContext(PER_MONITOR_AWARE_V2)
6.  canvas style 改回 WS_CHILD（去 WS_POPUP 加 WS_CHILD）
7.  SetParent(canvasHwnd, 原 parent)
8.  BeginDeferWindowPos(2)
      DeferWindowPos(canvas, ..., 原相对 rect, SWP_FRAMECHANGED)
      DeferWindowPos(overlay, ..., 原 rect, SWP_SHOWWINDOW)
    EndDeferWindowPos
9.  g_ourPositionChangeInProgress = false
10. 还原 DPI context
11. 卸载 canvas WndProc subclass（恢复原 WndProc）
12. JPanel.setLayout(原 layoutManager)
13. canvas.setIgnoreRepaint(false)
14. JPanel.revalidate()
15. overlay sync 恢复（重新跟踪 Compose bounds）
16. isTransitioning = false
17. emit state: isFullscreen = false
```

#### AWT 防护：双层保护

1. **null layout**（步骤 4）：JPanel layout 设为 null，阻止 AWT `doLayout()` 触发 canvas `SetWindowPos`。
2. **WM_WINDOWPOSCHANGING 拦截**（canvas WndProc subclass）：全屏期间 `g_isFullscreen && !g_ourPositionChangeInProgress` 时，对外来 `SetWindowPos` 设置 `SWP_NOMOVE|SWP_NOSIZE`，阻止 AWT layoutContainer、DPI 变化或 Compose SwingPanel 同步逻辑干扰 canvas 位置。

```c
case WM_WINDOWPOSCHANGING:
    if (g_isFullscreen && !g_ourPositionChangeInProgress) {
        WINDOWPOS* wp = (WINDOWPOS*)lParam;
        wp->flags |= SWP_NOMOVE | SWP_NOSIZE;
    }
    break;
```

#### DPI 处理

reparent 工具函数内固定包裹 `SetThreadDpiAwarenessContext(PER_MONITOR_AWARE_V2)` → `SetWindowPos` / `DeferWindowPos` → 还原。确保坐标按 per-monitor 物理像素解释，不受 AWT Canvas HWND 可能为 system-DPI-aware 的影响。混合 DPI 多显示器场景下防止 canvas 和 overlay 尺寸不一致。

#### 焦点管理：focus pinning

全屏期间 overlay 必须持有焦点（ESC 退出全屏、空格暂停等快捷键走 overlay Compose 路径）：

- overlay WndProc subclass：`WM_ACTIVATE` 收到 `WA_ACTIVE` 时 `SetFocus` 自己。
- canvas WndProc subclass：全屏态收到 `WM_SETFOCUS` 时立即 `SetFocus(overlayHwnd)`。
- ESC 退出全屏走 overlay Compose 快捷键，与嵌入态一致。
- UI 上保留可见的退出全屏按钮作为可发现路径。

不使用 `RegisterHotKey`（线程模型复杂、全局拦截 ESC 副作用大、影响 overlay 内部 ESC 处理逻辑如关闭浮层菜单等）。

#### 状态机与重入保护

`isTransitioning` flag 用 try/finally 包裹，flag 清除先于 state emission。切换本身全为同步 Win32 调用，实际重入风险低，一个 flag 足够。

#### Alt+Tab / 显示器变化

- **Alt+Tab**：保持全屏（标准视频播放器行为）。owner 关系保证切回时 overlay 跟 canvas 一起激活。
- **WM_DISPLAYCHANGE**：目标显示器消失时自动退出全屏。
- **WM_DPICHANGED**：全屏态下重新 `GetMonitorInfo` + `DeferWindowPos` 刷新 canvas + overlay 尺寸。

#### overlay sync 全屏期间禁用

当前嵌入态 overlay 通过 `PlayerOverlayWindowSync` 跟踪 Compose bounds。全屏期间显式 `sync.disable()`，overlay 位置由 `FullscreenTransition` 管控。退出时 `sync.enable()` 恢复。

#### overlay Compose Window 尺寸

全屏切换通过 Win32 `DeferWindowPos` 直接改 overlay HWND 大小（精确物理像素坐标），Compose 被动收到 `WM_SIZE` 后自动更新 Skia surface / density。不通过 Compose `WindowState.size` 驱动——避免 recomposition 异步时序与 `DeferWindowPos` 原子操作冲突。

如果 overlay 有 size/position 持久化逻辑，全屏期间需加守卫避免把显示器尺寸持久化为嵌入态尺寸。

#### 应用关闭路径

`onCloseRequest` 时先 `awaitTransitionComplete(200ms)` 等待可能进行中的切换，再调 `exitForShutdown()`（只做 Win32 结构恢复，不 emit state、不 restore sync），确保 canvas 回到 child 状态后走正常 Compose dispose 链。

```kotlin
fun exit() = exitFullscreenInternal(emitState = true, restoreSync = true)
fun exitForShutdown() = exitFullscreenInternal(emitState = false, restoreSync = false)
```

#### 异常路径：Canvas HWND 被销毁

canvas WndProc subclass 收到 `WM_DESTROY` 时：

1. `SetWindowLongPtr(overlay, GWLP_HWNDPARENT, originalOwner)` — 防 overlay 跟着被系统销毁。
2. `ShowWindow(overlay, SW_HIDE)`。
3. `PostMessage(controllerHwnd, WM_USER_CANVAS_LOST, 0, 0)` — 通知 Kotlin 侧。
4. `g_isFullscreen = false`。

Kotlin 侧 `onCanvasLost()` 只清内部状态（不尝试 reparent 已死的 HWND），emit `isFullscreen = false`，让上层播放器状态机走正常关闭流程。

对称地，overlay WndProc subclass 收到 `WM_DESTROY` 时，通知 controller 进入 `OverlayLost` 状态，执行简化版 exit（跳过所有 overlay 步骤，只 reparent canvas 回容器）。

#### 代码归属

全屏 controller 位于 `video-player-ui` 的 `desktopMain`，与 `DesktopPlayerSurfaceHost` / `DesktopPlayerOverlayWindow` 同模块。对外暴露窄接口：

```kotlin
interface PlayerFullscreenController {
    val isFullscreen: StateFlow<Boolean>
    fun toggle()
    fun enter()
    fun exit()
}
```

`app/desktop` 层通过此接口交互，不接触 HWND。内部按职责拆分：

```
desktopMain/
├── fullscreen/
│   ├── PlayerFullscreenController.kt        — 公开接口 + 状态机
│   ├── internal/
│   │   ├── FullscreenTransition.kt          — 进入/退出序列编排
│   │   ├── Win32WindowReparenting.kt        — reparent + DPI 包裹
│   │   ├── Win32WindowSubclass.kt           — WndProc subclass 安装/卸载
│   │   └── Win32MonitorQuery.kt             — MonitorFromWindow + GetMonitorInfo
```

#### SwingPanel 在全屏期间的处理

SwingPanel **绝不能从 Compose composition 移除**（否则 AWT 触发 `removeNotify` → `DestroyWindow` 销毁 canvas HWND → mpv 渲染目标失效崩溃）。SwingPanel 留在树中，canvas 被 reparent 走后 SwingPanel 渲染为空壳，但主窗口在 canvas 全屏窗口后面被完全遮挡。`canvas.setIgnoreRepaint(true)` 阻止 AWT 派发无意义 paint 事件。

### Android 全屏（移动端 / TV）

- 平台入口（各 `MainActivity`）在 `onPlayerFullscreenChanged` 中切换沉浸式系统栏：`WindowInsetsControllerCompat.hide(systemBars())` + `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`；退出时 `show(systemBars())`。
- 移动端额外锁横屏：进入全屏 `requestedOrientation = SCREEN_ORIENTATION_LANDSCAPE`，退出 `SCREEN_ORIENTATION_UNSPECIFIED`。
- TV 跳过锁横屏（TV 固定横屏），仅切换沉浸式系统栏。

## 否决的替代方案

1. **方案一（已废弃）：整窗 `SetWindowPos` 铺满显示器**。将主 Compose 窗口全屏，mpv Canvas 和 overlay 被动跟随 Compose 布局扩展。实测暴露：(a) Compose recomposition 时序与 Win32 窗口拉伸异步导致 chrome 残留；(b) Compose 渲染区域与 Win32 client area 之间 1-2px DWM border/shadow 残留（”白边”）无法在不绕过 Compose 渲染管线前提下消除。2026-06-26 由方案二替代。
2. **桌面使用 DWM `WindowPlacement.Maximized`（系统最大化）**。最大化仍受任务栏与系统边框影响，不是”铺满整块显示器”的真全屏，且与自定义标题栏窗口过程（ADR-0020）的最大化内缩逻辑耦合。否决。
3. **持久化全屏偏好**。用户明确不持久化。否决。
4. **TV 显示全屏按钮 / TV 锁横屏**。TV 固定横屏、遥控操作，进入即全屏更自然；用户明确 TV 不显示按钮、返回直接退播放器。否决。
5. **全屏时使用 `RegisterHotKey` 注册全局 ESC 热键**。线程模型复杂（WM_HOTKEY 需要特定线程 pump）、全局拦截 ESC 副作用大（overlay 内部 ESC 处理如关闭浮层菜单无法执行）、focus pinning 方案已能保证 overlay 焦点稳定。否决，改用 focus pinning。

## 后果

正面:

- feature / playback / UI 仅新增后端中性的全屏入参；全屏状态集中在 app-shell 持有，平台差异封装在各平台入口。
- 桌面方案二彻底绕过 Compose 渲染管线参与全屏：mpv Canvas 直接由 Win32 铺满显示器，overlay 独立覆盖，不存在 Compose 布局/recomposition 时序问题，消除白边和 chrome 残留。
- reparent 完全可逆（保存/还原 parent、style、rect），不触碰 DWM placement 与任务栏，不引入固定超时 / 重试 / 截断 / 静默兜底。
- 主 Compose 窗口保持不动，播放器组件在 Compose 树里存活，所有 state（播放进度、音量、UI 状态）不需要持久化/恢复。
- 返回键优先级（先退全屏再退播放器）与 chrome 隐藏在 app-shell 统一处理，双端一致；TV 行为单独分支。
- HWND 不出 `video-player-ui` 模块边界，`app/desktop` 只通过 `PlayerFullscreenController` 接口交互。

成本 / 已知限制:

- reparent 需要处理 AWT Canvas HWND 生命周期与 Compose SwingPanel 的交互（null layout + WM_WINDOWPOSCHANGING 双层防护、setIgnoreRepaint）。
- 混合 DPI 多显示器场景需要 `SetThreadDpiAwarenessContext` 包裹（AWT Canvas HWND 可能为 system-DPI-aware）。
- `PlayerFullscreenController` 仅 Windows 生效；非 Windows 桌面平台 `enter` / `exit` 为 no-op（当前桌面正式入口即 Windows）。
- canvas / overlay WM_DESTROY 异常路径增加了状态机复杂度（CanvasLost / OverlayLost），但概率极低且代码量小。
- Android 沉浸式 + 锁横屏在不同厂商 ROM 下的系统栏行为需真机验证。

## 验证

- `:shared:video-player:video-player-ui:compileKotlinDesktop`、`:shared:video-player:video-player-ui:compileAndroidMain`
- `:shared:feature:player`、`:shared:app-shell` 编译
- `:app:desktop` 编译；Windows desktop 真机：全屏按钮 / 双击 / Esc 进退全屏，窗口铺满显示器并可还原，导航骨架与标题栏隐藏。
- `:app:android-mobile`、`:app:android-tv` 编译；Android 真机：移动端沉浸式 + 锁横屏、返回先退全屏再退播放器；TV 进入即全屏、返回直接退播放器。
