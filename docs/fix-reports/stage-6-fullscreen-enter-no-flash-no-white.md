# Stage 6 Fix Report: 播放器进入全屏消除「先左上后铺满」与加载白屏

## Background

ADR-0027 v2 方案二：进入全屏时把 mpv `--wid` 的 AWT Canvas（HWND）reparent 为顶层 `WS_POPUP`
铺满显示器，overlay 独立覆盖同一显示器。用户复测发现两个可见缺陷：

1. **overlay 先以原窗口尺寸定位到屏幕左上角，再扩展到全屏**，变换过程可见。
2. **mpv 仍在加载视频时进入全屏**，mpv 窗口以原窗口尺寸停在左上角**白屏且不扩展**，
   直到视频成功开始播放才铺满；非加载态进入全屏没有白屏（是黑底）。

## Root Cause

两个问题同源于 v2 进入序列在**窗口可见**状态下做结构变更（见 `FullscreenTransition.enter()`）：

- **「先左上后铺满」**：v2 在 canvas 仍可见时执行 `SetParent(canvas, NULL)` + 去 `WS_CHILD`/加 `WS_POPUP`。
  reparent 成新顶层窗口的瞬间，Windows 以该 HWND 的旧 child 几何（相对原 parent 的坐标 ≈ 屏幕左上、
  嵌入尺寸）先显示，随后的 `SetWindowPos`/`DeferWindowPos` 才扩到显示器矩形。两步之间 Windows 合成了
  中间帧，overlay 同理（owner 改绑 + 后置 SetWindowPos）。

- **加载白屏**：v2 第 3 步 `canvas.setIgnoreRepaint(true)`。全屏态下该 Canvas 本身就是要显示的顶层窗口；
  mpv 在加载阶段（desktop `force-window=no`，尚无 VO child、无首帧）不会往这个 HWND 画任何东西，此时
  Canvas 的唯一像素来源是 AWT 的背景填充（黑）。`ignoreRepaint=true` 抑制了 AWT 重绘，于是窗口暴露未初始化
  像素（白）。嵌入态加载时是黑底，正是因为嵌入路径没有设 `ignoreRepaint`。

## Change

`FullscreenTransition.enter()` 重排为「先隐藏两窗 → 隐藏态完成全部结构变更与尺寸调整 → 原子显示到显示器矩形」，
并移除 `setIgnoreRepaint`：

1. 保存状态、`JPanel.setLayout(null)`（保留，阻止 AWT doLayout 干扰 canvas 位置）。**不再** `setIgnoreRepaint(true)`。
2. 先 `MonitorFromWindow` + `GetMonitorInfo` 解析 rcMonitor；失败则还原 layout 并 `return false`，不做任何结构变更。
3. 安装 WndProc subclass、置 `isFullscreen`/`ourPositionChangeInProgress`，禁用 overlay sync。
4. **`SetWindowPos(canvas, SWP_HIDEWINDOW)` + `SetWindowPos(overlay, SWP_HIDEWINDOW)` 隐藏两窗**。
5. 隐藏态依次：改 canvas style（WS_CHILD→WS_POPUP）、`SetParent(canvas, NULL)`、overlay 改 owner 为 canvas、
   清两窗 resize 边缘 region、`forceOverlayComposeResize(overlay, rcMonitor 宽高)`（显示前先把 Compose scene /
   Skia surface 调到全屏尺寸，使 overlay 不以旧嵌入尺寸出现）。
6. `SetWindowPos(canvas, HWND_TOP, rcMonitor, SWP_FRAMECHANGED|SWP_SHOWWINDOW)`、
   `SetWindowPos(overlay, canvas, rcMonitor, SWP_FRAMECHANGED|SWP_SHOWWINDOW)` —— 两窗首次出现即为最终全屏帧。
7. 清 `ourPositionChangeInProgress`、`SetFocus(overlay)`、`return true`。

`enter()` 返回类型由 `Unit` 改为 `Boolean`；`Win32PlayerFullscreenController.enter()` 仅在返回 `true` 时
`emit isFullscreen=true`（monitor 查询失败不再误置全屏态）。`exit()` 中与 `setIgnoreRepaint(true)` 配对的
`canvas.ignoreRepaint = false` 一并移除。

整个 `enter()` 全为同步 Win32 调用、运行在 AWT EDT，隐藏与显示之间没有事件循环回合，Windows 只合成最终全屏帧。
所有结构变更仍完全可逆，`exit()` 序列不变。

## Why Hidden Reparent Is Safe

- `SetWindowPos(SWP_HIDEWINDOW)` 与显示是同一同步序列，不引入定时器 / 延迟 / 轮询。
- `forceOverlayComposeResize` 走的是既有反射路径（`Direct3DRedrawer.changeSize` + `ComposeScene.setSize`），
  仅作用于 HWND 的 backing swap chain，与窗口可见性无关；隐藏态比可见态更不易出现 paint 竞态。
- mpv 的 `--wid` Canvas 在隐藏期间不被 destroy（只 SVP_HIDEWINDOW，不 removeNotify），渲染目标 HWND 不变。

## Limits / Guards

本次没有新增任何固定超时、长度上限、条数上限、重试上限、截断逻辑、降级或静默回退。
`enter()` 返回 `false` 仅在 `GetMonitorInfo`/`MonitorFromWindow` 客观失败时发生，此时显式不进入全屏、不 emit 状态、
还原 `JPanel` layout，不伪造成功。隐藏→显示为同步原子序列，不基于时间等待，不会因「等待较久」判失败。

## Test Plan

- `.\gradlew.bat :shared:video-player:video-player-ui:compileKotlinDesktop --console=plain` → `BUILD SUCCESSFUL`
- `.\gradlew.bat :shared:video-player:video-player-ui:desktopTest --console=plain` → `BUILD SUCCESSFUL`
- Windows desktop 真机冒烟（待用户复测）：
  - 视频**已开始播放**时点全屏：直接铺满显示器，无「先左上再扩展」过程。
  - 视频**仍在加载**时点全屏：mpv 窗口直接铺满显示器，加载期间为黑底，**无白屏、无左上停留**，首帧到达后正常显示画面。
  - 退出全屏：canvas 回到页面内容区，尺寸 / 位置正确；导航骨架与标题栏恢复。
  - 反复进退全屏、加载中途进退全屏、Esc / 双击 / 按钮三种入口均无中间帧。

## Risk

- 依赖隐藏态下 `Direct3DRedrawer.changeSize` 仍能正确 resize swap chain（既有反射路径，未改其调用语义，仅调用时机从
  可见态改为隐藏态）。若后续 Skiko 升级改变隐藏窗口 swap chain 行为，需在「进入全屏 + 加载中」场景复测。
- 多显示器 / 混合 DPI 下的最终铺满正确性沿用 ADR-0027 v2 既有 `SetThreadDpiAwarenessContext` 包裹，未改；
  仍属 stage-follow-ups 中「真机 / 多显示器验证全屏」未决项。

---

# v4 追加：加载态进全屏「左上残留白框」定性与修复（2026-06-27）

## Symptom

v3 消除了加载白屏（黑底）后，仍残留一个独立缺陷：**仅当片源加载未完成（mpv 无 VO / 首帧）时进入全屏**，全屏黑底左上角残留约嵌入尺寸（如 720×512，随嵌入布局变化）的**白边框**（边缘白、内部黑）。保持全屏到加载完成、mpv 出首帧后白框自愈；「播放中进全屏」永不出现。

## Root Cause（经探针实测坐实）

白框**不在任何窗口几何层**。带周期采样的诊断证明：enter() 之后 canvas HWND 与 mpv 渲染子窗口恒为显示器尺寸 2560×1440，mpv `osd` 从 `0×0` 直接跳到 `2560×1440`，无 720 中间值——720 对 `GetWindowRect`/`GetClientRect`/`EnumChildWindows`/`osd-width` 全部不可见。

决定性探针：让合成在 canvas 之上的 owned overlay 在全屏期间画满不透明黑——白框被完全覆盖，证明它在 overlay 之下的 **canvas 表面层**。结合 mpv 日志 `bind --wid ... size=720x512` 与 `vo=gpu-next / gpu-api=d3d11`（直接渲进 `--wid`、无独立子窗口），坐实白框 = **mpv 的 d3d11/DXGI swapchain，按 `--wid` 绑定时客户区 720×512 创建**，合成于 canvas GDI 之上、overlay 之下；对所有 Win32 窗口 API 不可见，随 mpv 首帧（VO 按当前 2560 客户区重配 swapchain）自愈。

这解释了此前 14 次窗口层尝试（`SetWindowPos`/`WM_SIZE`/子窗口 resize/delta jiggle/重写 `--wid`/vid toggle/`notifySurfaceResized`）全部无效或破坏性：目标尺寸在 mpv 内部 swapchain，不在窗口层；`wid=0`/vid toggle 会让 VO 归零、闪屏、reconfig 死循环。

## Change

不碰 mpv 内部，改为**用已在 canvas 之上的 overlay 在加载期遮黑**：`DesktopPlayerOverlayWindow` 的全屏内容 Box 仅当 `isFullscreen && state == Loading` 时填充不透明黑（新增 `maskFullscreenLoadingSurface` Modifier 扩展），mpv 出首帧、状态离开 `Loading`（→ `Ready`/`Playing`）后转全透明露出视频。

随本次定性，回退 / 删除此前的诊断与失效尝试：删除 `notifySurfaceResized` 全栈（API/Engine/Adapter/Fake/Windows/Android + 契约测试，均未提交、确认对 swapchain 无效）；删除 `refitFullscreenChildren` 死链路；清除 wid-tree 采样、overlay 几何采样、`logCanvasChildRects`、`InvalidateRect` 重绘、各 `System.err` 诊断日志、GRAY_BRUSH 与红色 AWT 探针、为诊断新增的 User32/Gdi32 绑定。保留 v3 既有有效改动（隐藏态原子进入、`enter(): Boolean`、canvas WM_ERASEBKGND 黑刷）。

## Why `Loading`-only Gate

- 白框生命周期恰为 `Loading`（`vo=no`、stale 720 swapchain）；`file-loaded` 后 mpv 把 VO 重配到 2560、状态 `Loading→Ready`、白框消失。
- 播放中途的 `Buffering` 仍保留 mpv 末帧，故**不**纳入遮黑，避免缓冲误黑屏。
- 与 canvas WM_ERASEBKGND 黑刷叠加：后者保证 canvas 自身无 VO 时黑底，前者保证 swapchain 残留框被 overlay 盖住。

## Limits / Guards

本次未新增任何固定超时、长度 / 条数 / 重试上限、截断、降级或静默回退。遮黑门控是纯 `state == Loading` 的状态驱动布尔，随真实播放状态自动开合，不基于时间等待、不会因「加载较久」判失败或强制黑屏。

## Test Plan

- `.\gradlew.bat :shared:video-player:video-player-ui:compileKotlinDesktop` → `BUILD SUCCESSFUL`
- `.\gradlew.bat :shared:video-player:video-player-backend-mpv:desktopTest :shared:video-player:video-player-api:desktopTest :shared:video-player:video-player-backend-fake:desktopTest` → `BUILD SUCCESSFUL`
- `.\gradlew.bat :shared:video-player:video-player-ui:checkKotlinAbi` → `BUILD SUCCESSFUL`；`:app:desktop:compileKotlin` → `BUILD SUCCESSFUL`
- Windows desktop 真机冒烟（待用户复测）：
  - 视频**仍在加载**时点全屏：全屏纯黑、**左上无白框**；mpv 出首帧后正常显示画面、遮黑消失。
  - 视频**已开始播放**时点全屏：直接显示画面，无遮黑闪烁。
  - 播放中途 `Buffering`（卡顿）：保留画面末帧，**不**误黑屏。

## Risk

- 依赖 mpv 加载完成时状态可靠地经过 `Loading→Ready`/`Playing` 离开 `Loading`；若后端状态机变更，需复测遮黑揭开时机。
- 遮黑由 Compose overlay 绘制，依赖 overlay 在全屏期间持续合成于 canvas 之上（既有 owner Z-order 保证）。

---

# v5 追加：遮黑门控由 `state==Loading` 改为首帧事件（2026-06-27）

## Symptom（v4 门控被实测推翻）

v4 用 `state == Loading` 做遮黑门控。真机复测**仍有白框**：截图显示进入全屏后播放状态已是 `播放中`（position 00:00），白框依旧残留在左上。

## Root Cause

`state == Loading` 揭开太早。mpv 在 `file-loaded` 事件就让后端上报 `Playing`/`Ready`（见 `WindowsMpvEngine` EventFileLoaded 分支），但此刻 mpv 的 d3d11 VO/swapchain **尚未**按全屏客户区重新配置、**尚未呈现首帧**。于是 `Loading` 在首帧前结束，遮黑被揭开，stale 720×512 swapchain box 暴露。白框真正的生命周期是「`enter()` → mpv 首帧呈现」，不对应任何播放*意图*状态（`Loading`/`Ready`/`Playing` 都不行）。

## Change

引入 mpv 的**首帧信号**，遮黑门控改为 `isFullscreen && !hasRenderedFirstFrame`：

1. **API**：新增 `PlayerEvent.FirstFrameRendered`（data object）。语义：当前 load 的首个解码帧已呈现到绑定 surface，区别于 `Playing` 状态。
2. **mpv 后端**（`WindowsMpvEngine`）：新增 `firstFrameRendered` 标志，在 `MPV_EVENT_START_FILE` 复位、在每次 load 后首个 `MPV_EVENT_PLAYBACK_RESTART`（libmpv 首帧呈现事件，起播或起播即暂停都会触发）一次性发 `MpvEngineEvent.Player(FirstFrameRendered)`。seek 后的 `PLAYBACK_RESTART` 因标志已置位不会重发。
3. **UI**（`VideoPlayerUi`）：收集 `FirstFrameRendered` 为 `hasRenderedFirstFrame` 布尔，`StateChanged→Loading` 时复位（下次 load 重新遮黑），经 `PlatformPlayerSurfaceContent`（expect/actual 新增 `hasRenderedFirstFrame` 入参）下传到桌面 overlay。
4. **遮黑**（`DesktopPlayerOverlayWindow`）：`maskFullscreenLoadingSurface` 改名 `maskFullscreenUntilFirstFrame`，门控由 `state == Loading` 改为 `!hasRenderedFirstFrame`。
5. **Fake / 测试**：`FakeMediaPlayer.load()` 在 Ready/TracksChanged 后补发 `FirstFrameRendered` 以符合契约；`PlayerPlaybackEventBridge` 穷举 `when` 增加 no-op 分支；`PlayerPlaybackEventBridgeTest` 的 `take(6)`→`take(7)` 吸收新增事件。Android actual 收下入参但不使用（SurfaceView 无 swapchain 残留问题）。

## Limits / Guards

未新增任何固定超时 / 长度 / 条数 / 重试上限 / 截断 / 降级 / 静默回退。遮黑门控是纯事件驱动布尔，随 mpv 真实首帧自动开合，不基于时间等待、不会因「加载较久」判失败或强制黑屏。`FirstFrameRendered` 每 load 至多一次。

## Test Plan

- `:shared:video-player:video-player-api/-backend-mpv/-backend-fake:desktopTest`、`:shared:feature:player:desktopTest` → `BUILD SUCCESSFUL`
- `:shared:video-player:video-player-ui:compileKotlinDesktop` + `compileAndroidMain`、`checkKotlinAbi`、`:app:desktop:compileKotlin` → `BUILD SUCCESSFUL`
- Windows 真机（待复测）：视频加载中进全屏左上**无白框**，mpv 首帧到达后遮黑揭开正常显示；起播即暂停同样在首帧后揭开；播放中途 Buffering 不误黑屏。

## Risk

- 依赖 mpv 每次 load 可靠地发出首个 `PLAYBACK_RESTART`（libmpv 标准首帧事件）。若后端事件语义变更，需复测揭开时机。
- 非 Windows 桌面无 swapchain 残留问题；Android SurfaceView 同理，actual 忽略该入参。



## Update: 窗口化启动同因白屏（视频区首帧前 1-2s）

### 现象

用户实测：**窗口化**（非全屏）开始播放前，视频区一片白屏，约 1-2 秒，mpv 首帧出现后消失。

### Root Cause

与上文全屏加载白屏**同因**：desktop mpv `force-window=no`，加载阶段（尚无 VO child、无首帧）不往 `--wid`
Canvas HWND 画任何东西，Windows 用窗口类默认白 brush 擦背景。AWT `Canvas.background=BLACK` 只在 AWT 自身
paint 时生效，mpv 接管 `--wid` 后 AWT 不再 paint，覆盖不到这段空窗期。

### 失败尝试（已回退）：WM_ERASEBKGND 黑刷 subclass

先给 Canvas 装持久 WndProc subclass 拦 `WM_ERASEBKGND` 黑刷（复用全屏路径逻辑）。诊断日志（临时 `System.err`
埋点）证明：subclass 装上了、黑刷执行了，但 **`WM_ERASEBKGND` 全程只触发 1 次**（`#1`）——它是**一次性事件**，
只在窗口早期首次显示时发一次，且那次 canvas 还没到最终尺寸/位置。之后 canvas resize 到最终尺寸、mpv 接管渲染
前的空窗期，Windows **不再发 `WM_ERASEBKGND`**，新暴露区域仍是白的。故单次擦背景盖不住「加载全过程」。全屏路径
能用它，是因为全屏 enter 时窗口刚显示会触发一次、且时序紧接遮黑；窗口化启动的空窗期跨越了 resize，单次不够。
已删除该 subclass。

### Change（有效方案）：复用 overlay 遮黑，去掉「仅全屏」门控

真正可靠的层是 **overlay**——它是持续合成在 canvas 之上的独立透明 Compose 窗口（全屏遮黑正是靠它），不依赖
一次性的 Windows 擦背景事件。原 `maskFullscreenUntilFirstFrame` 的门控是 `isFullscreen && !hasRenderedFirstFrame`，
把窗口化排除了。改为 `maskUntilFirstFrame`：门控只看 `!hasRenderedFirstFrame`——**全屏与窗口化启动都在首帧前
遮黑**，收到 `FirstFrameRendered` 后转全透明。窗口化下 overlay 内容 Box 尺寸 = 视频 viewport（`bounds`），遮黑
正好盖住白屏区。`background(Color.Black)` 在 Box modifier 上、位于内容之下，控件/弹幕仍绘于黑底之上，不被遮。

### Limits / Guards

未新增超时/重试/长度/条数上限/截断/降级/静默回退。遮黑是纯事件驱动布尔（`hasRenderedFirstFrame`），随 mpv 真实
首帧自动揭开，不基于时间等待。已移除失败的 WM_ERASEBKGND subclass 与临时诊断日志。

### Test Plan

- `:shared:video-player:video-player-ui:compileKotlinDesktop`
- Windows 真机（待复测）：窗口化开始播放前视频区为黑底、无白屏；全屏路径遮黑不回归；首帧到达后揭开正常显示；
  拖边缩放/进退全屏后 Canvas 仍正常。


## Update: 进出播放器视频区一帧白闪（已知限制，暂不修）

### 现象

进入切入 / 退出切走播放器的瞬间，**视频区（中间 Canvas 块）一帧白闪**；播放页周围边缘为黑，白只在 Canvas 矩形内。与 mpv 首帧前白屏（已由 overlay maskUntilFirstFrame 解决）不同：这是**页面切换瞬间**、无进出动画。

### Root Cause

SwingPanel（mpv --wid heavyweight Canvas）的 interop hole 在 peer 挂载（切入）/ 卸载（切走）的单帧，洞已在 Compose 场景里挖出但 Canvas native 内容未就绪，露出 **Skiko GPU 合成对 interop 洞矩形的清屏白**。

### 视觉诊断逐层证伪（销钉根因）

- Canvas peer 背景改红 → 白闪不变红（非 Canvas peer 层）。
- SwingPanel interop `background` 参数改绿 → 中间仍白、只外围变绿（该参数只填 Canvas 外围边，填不进洞中心）。
- SkiaLayer（`contentComponent$receiver`，现有全屏反射链已证实是 `org.jetbrains.skiko.SkiaLayer`）AWT `background` 设黑 → 无效。
- 顶层 Window 背景 → 页面边缘为黑、白只在洞矩形内，排除铺满区背景。
- 外层 Box / SwingPanel modifier 等 Compose 层背景 → 都填不进 heavyweight 洞。

结论：白锁定在 **Skiko GPU 层 interop 洞清屏**，所有应用层（AWT / Compose）背景入口都够不着。

### 为何暂不修

overlay 遮黑对“切换瞬间”无效：切入时 overlay 晚于 Canvas 创建、切走时 overlay 先拆，盖不住过渡帧。真正入口在 Skiko GPU 合成，极深、可能硬编码无可反射入口、跨版本极脆；而收益仅消除**一帧**、不影响功能。按“不做无依据埋雷”原则，记为已知限制，待 Compose Multiplatform 升级（当前 1.11.1）后复查：是否提供 interop 洞背景/清屏色公开 API，或改为 SwingPanel 常驻复用（不随页面进出创建/销毁）规避切换帧挖洞。见 `docs/stage-follow-ups.md`。

### 已证伪的修法（不采用，留档防重踩）

- Canvas peer / SkiaLayer / 顶层 Window / SwingPanel background / 外层 Compose Box 背景——均已视觉证伪，都填不进 heavyweight interop 洞。
- overlay maskUntilFirstFrame ——只盖稳态首帧前，盖不住页面切换瞬间（overlay 尚未建/已拆）。
