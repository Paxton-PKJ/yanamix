# Stage 6 Fix Report: Windows player overlay resize fallback

## Background

Windows desktop 播放页使用 libmpv `--wid` child window 渲染视频，播放器控制层是独立 Compose Desktop overlay window。用户拖拽主窗口边缘缩放时，Win32 进入 `WM_ENTERSIZEMOVE` / `WM_EXITSIZEMOVE` 模态 resize 循环。该循环期间 overlay HWND 几何可以跟随主窗口变化，但 Compose Desktop / Skiko 的 scene、surface 与重绘链路不能稳定同步。

用户可见症状是：拖拽中按钮位置能跟随新布局移动，但 overlay 画布区域不扩展，控件可能被旧画布裁切；松手后也不一定自动补全，通常需要侧边栏操作或系统级窗口操作触发 AWT resize 才恢复。

## Evidence

- Native HWND geometry sync works: `SetWindowPos` 后 overlay HWND rect 能跟随主窗口客户区变化。
- Compose scene size bridge works: 反射调用 `CanvasLayersComposeSceneImpl.setSize-fhxjrPA(IntSize)` 可同步更新 `scene.size`，且 B2 目标态中 `scene-set-size` 稳定 `mismatch=0`。
- Frame pump is not sufficient: `BroadcastFrameClock.sendFrame(System.nanoTime())` 只能唤醒部分 recompose；A5/A6 证明 Recomposer dispatcher 链路最终受 EDT / Swing dispatcher 阻塞影响。
- Flush is not sufficient: B3/B4 显示 `FlushCoroutineDispatcher.flush()` 可调用但 `recomposeDuringFlush=0` 或队列为空，说明 flush 是消费者，不是 frame task 生产者。
- Direct Skiko surface resize is unsafe: B5 中 `Direct3DRedrawer.changeSize(int,int)` 只有首次成功，后续 `70/71` 失败并出现 `device=0`、`Direct3DRedrawer_resizeBuffers` `EXCEPTION_ACCESS_VIOLATION`，证明该入口会破坏 D3D device 生命周期，不能作为生产修复。

## Decision

已废弃 / Superseded：采用 fallback G1：

- `WM_ENTERSIZEMOVE`：立即 `ShowWindow(overlayHwnd, SW_HIDE)` 隐藏 overlay。
- 拖拽期间：继续同步 overlay HWND 几何和 Compose `scene.size`，但不显示 overlay。
- `WM_EXITSIZEMOVE`：先按最终主窗口客户区同步 overlay HWND 几何，再同步 Compose `scene.size`，最后 `ShowWindow(overlayHwnd, SW_SHOWNOACTIVATE)` 显示 overlay。

同时保留生产 scene size bridge：overlay installation 创建时解析并缓存 Compose scene size setter，后续每次 overlay 几何同步后调用一次。该 bridge 绑定到当前 overlay installation 生命周期，不放入 application-scoped singleton。

## Update 2026-06-25: 预扩 overlay 画布替代 G1 隐藏/恢复

### Background

实际运行观察补充了两点：

- 主窗口移动时 overlay 已能稳定跟随，不需要隐藏。
- 主窗口边缘拖拽缩小时，overlay UI 能正常跟随；向更大方向扩展时，控件布局位置会更新，但 Compose / Skiko backing canvas 仍停留在初始尺寸，导致控件移动到旧画布外后不可见。

因此 G1 的默认隐藏 / 恢复策略会遮蔽可见交互，也没有利用“缩小时已有画布足够大”的事实。新策略改为在 overlay 安装时一次性预分配足够大的透明 overlay HWND 与 Compose scene，避免拖拽扩展期间要求 Skiko 动态扩容 surface。

### Decision

- overlay 安装时枚举所有显示器 `work area`，取面积最大的单个显示器宽高作为预扩物理像素尺寸。
- monitor 枚举失败时记录 `[Yanamix overlay][error]`，并按用户明确要求 fallback 到 `2560x1440` 物理像素。
- 播放页生命周期内 overlay HWND 和 Compose scene 保持预扩尺寸，不在普通 move / resize 后收回到播放器实际区域。
- overlay HWND 左上角始终锚定实际播放器 viewport 左上；允许预扩窗口右侧或底部超出屏幕，不做 keep-on-screen 修正。
- `WindowState` 只作为创建窗口占位；真实几何由 Win32 `SetWindowPos` 和 Compose scene size bridge 写入物理像素尺寸。
- 控件布局 viewport 与预扩 backing canvas 分离：`PlayerOverlayContent` 只在实际播放器 viewport 内布局，预扩画布只作为裁切缓冲。
- hit-test 先检查实际播放器 viewport：viewport 外全部 `HTTRANSPARENT`，viewport 内继续只让顶部 banner 和底部控制区返回 `HTCLIENT`，中间视频区域透传。
- 预扩成功时不再在 `WM_ENTERSIZEMOVE` 隐藏 overlay；`WM_ENTERSIZEMOVE` 只记录拖拽状态和起始偏移，`WM_EXITSIZEMOVE` 做最终 viewport 同步。
- 显示器拓扑 / DPI 变化时优先重建 overlay，不在线扩容旧 overlay。

## Update 2026-06-25: 原生 window region 裁剪预扩 HWND 输入范围

### Background

v1.38 后用户复测发现：overlay 预扩 HWND 从播放器定位点向右 / 向下覆盖的透明区域，即使没有实际渲染 UI，也会阻挡其他应用窗口通过点击获取焦点。

原因是 v1.38 只在 `WM_NCHITTEST` 中对 viewport 外返回 `HTTRANSPARENT`，但预扩 overlay 仍是一个很大的原生 HWND。该返回值不足以把跨进程窗口从 overlay 原生输入区域中移除；结果是其他应用可见但点击焦点被 overlay 所在窗口链路截获。

### Decision

- 保留 v1.38 的预扩 HWND / Compose scene 尺寸策略，避免回到拖边扩展时动态扩容 Skiko surface。
- 每次 overlay sync 时，根据实际播放器 viewport 创建 `CreateRectRgn(0, 0, viewportWidth, viewportHeight)`。
- 用 `SetWindowRgn` 将 overlay 原生 window region 裁到实际 viewport，viewport 之外不再属于 overlay HWND 的原生可见 / 可命中区域。
- `WM_NCHITTEST` 继续负责 viewport 内部控制区与视频区的命中：顶部 / 底部控制区为 `HTCLIENT`，中间视频区为 `HTTRANSPARENT`。
- `CreateRectRgn` / `SetWindowRgn` 失败时记录 `[Yanamix overlay][error]`，并让本次 sync 返回失败，沿用现有隐藏 overlay 路径。

### Limits / Guards

region 失败路径的触发条件仅限 Win32 `CreateRectRgn` 或 `SetWindowRgn` 返回失败。该路径的目的不是降级成功，而是避免继续显示一个未裁剪的预扩 HWND，因为它会复现“透明区域阻挡其他应用点击”的回归。

影响范围：region 失败时本次 overlay sync 会隐藏 overlay，播放器视频仍在原窗口中；下一次成功 sync 或 overlay rebuild 可恢复控制层。正常 region 成功路径不隐藏 overlay，不改变预扩画布尺寸，也不改变 monitor 枚举 fallback。

## Update 2026-06-25: 组合快捷键起始修饰键命中透传

### Background

AltSnap 这类外部窗口管理工具通常从鼠标所在 HWND 开始决定移动 / 缩放目标。播放器 overlay 位于视频区域上方，即使 v1.39 已把原生 region 裁到实际 viewport，工具在 viewport 内启动时仍可能选择 overlay HWND，而不是主应用窗口。

用户确认希望所有常见组合快捷键的起始按键按下时都触发同类处理，不只覆盖默认 AltSnap 的 `Alt`。

### Decision

- overlay `WM_NCHITTEST` 优先检查以下修饰键：`Alt` / `Ctrl` / `Shift` / `Win`。
- 检查同时覆盖 Win32 聚合虚拟键与左右实体键：`VK_MENU`、`VK_CONTROL`、`VK_SHIFT`、`VK_LMENU`、`VK_RMENU`、`VK_LCONTROL`、`VK_RCONTROL`、`VK_LSHIFT`、`VK_RSHIFT`、`VK_LWIN`、`VK_RWIN`。
- 任一修饰键按下时，overlay 全域返回 `HTTRANSPARENT`，使 AltSnap、FancyZones、全局鼠标手势等工具更容易命中主窗口或下层渲染窗口。
- 未按这些修饰键时，继续执行 v1.39 的 viewport region 和 viewport 内控制区 hit-test 策略。

### Limits / Guards

该策略的影响范围只在 `WM_NCHITTEST` 期间读取实时键态，不隐藏 overlay、不移动 overlay、不改变 region，也不拦截键盘事件。

副作用是 overlay 自身无法接收 `Alt/Ctrl/Shift/Win + 鼠标点击` 组合交互。当前播放器 overlay 没有这类组合鼠标操作需求；如果后续加入 Shift+点击或 Ctrl+点击等控件语义，需要收窄修饰键集合或增加更精确的命中策略。

## Update 2026-06-25: AltSnap 主动隐藏 overlay HWND

### Background

用户复测 v1.40 后确认 AltSnap 仍会选中 overlay HWND。该现象说明仅在 `WM_NCHITTEST` 返回 `HTTRANSPARENT` 不足以覆盖 AltSnap 的目标选择路径；AltSnap 很可能在鼠标点上直接选择顶层 HWND，或在 `WM_NCHITTEST` 之前已经完成目标窗口选择。

### Decision

- 保留 v1.40 的 `WM_NCHITTEST` 修饰键透传。
- overlay 安装期间启动一个 Swing Timer，按 `16ms` 节奏读取 Win32 全局键鼠状态：`Alt` / `Ctrl` / `Shift` / `Win` 修饰键、鼠标按键、鼠标屏幕坐标与 overlay viewport。
- 当修饰键按下且鼠标位于实际播放器 viewport 内时，立即 `ShowWindow(SW_HIDE)` 隐藏 overlay HWND，让 AltSnap 的后续目标选择落到主应用窗口或下层渲染窗口。
- overlay 一旦因快捷键绕过隐藏，即使修饰键先释放，只要鼠标按键仍处于按下状态就继续隐藏；直到修饰键与鼠标按键都释放后，通过现有 overlay bounds 同步路径恢复显示。
- `WM_NCHITTEST` 发现修饰键时也会请求同一隐藏路径，减少轮询间隔内的竞态窗口。
- 隐藏期间主窗口 `WM_WINDOWPOSCHANGED` 仍会更新 overlay 的位置、region、viewport 和 Compose scene size，只是不执行 `SW_SHOWNOACTIVATE`。

### Limits / Guards

`16ms` 是检测节奏，不是失败超时、重试上限或判错阈值。必须有这层节奏的原因是：no-activate overlay 不会收到全局“仅修饰键按下”的键盘事件，而 AltSnap 可能在 `WM_NCHITTEST` 之前按屏幕点选择顶层 HWND；如果不提前隐藏 overlay，v1.40 已被实测证明仍会选中 overlay。

该节奏只在播放器 overlay 安装期间运行，页面销毁时停止；常量集中为 `SHORTCUT_BYPASS_POLL_INTERVAL_MS`，并在 probe 日志中记录 `pollIntervalMs`，后续可按真实冒烟结果调整。正常无修饰键路径不隐藏 overlay、不改变窗口同步成功路径。

触发范围限定为 Windows desktop overlay：修饰键按下、鼠标位于播放器 viewport 内。副作用是触发期间 overlay 控件短暂不可见；当前需求优先保证 AltSnap / 同类窗口管理器选择主应用窗口。

### Limits / Guards

`2560x1440` fallback 只在 monitor work area 枚举没有任何有效结果时触发。该 fallback 是用户明确要求，用于避免 monitor API 异常时完全没有 overlay；它不是正常成功路径，也不改变正常 monitor 枚举成功时的最大 work area 选择。

该 fallback 的风险是：如果真实可用屏幕大于 `2560x1440` 且 monitor 枚举同时失败，向更大方向拖拽仍可能再次出现 backing canvas 裁切。日志必须记录枚举失败原因，便于排查为什么未能取得真实 work area。

### Test Plan

- 单元测试：
  - 多个显示器 work area 时选择面积最大的单个 work area。
  - monitor 枚举失败时 fallback 到 `2560x1440` 并标记 fallback。
  - overlay bounds 的 `x/y` 跟随 viewport 左上，`width/height` 保持预扩尺寸。
  - overlay window region 使用实际 viewport 尺寸，而不是预扩 canvas 尺寸。
  - 常见组合起始修饰键按下时 shortcut passthrough 为 active；非修饰键按下时 inactive。
  - shortcut bypass 隐藏状态在触发后保持到鼠标按键释放，未触发隐藏时单独鼠标按下不会隐藏。
  - viewport 外 hit-test 透传；viewport 内顶部 / 底部控制区命中；中间视频区透传。
  - 实际播放器 bounds 变大 / 变小时，预扩尺寸不变，viewport 更新。
- Gradle：
  - `.\gradlew.bat :shared:video-player:video-player-ui:desktopTest --console=plain`
  - `.\gradlew.bat :shared:video-player:video-player-ui:compileKotlinDesktop --console=plain`
- Windows GUI 冒烟：
  - 主窗口移动时 overlay 不隐藏且跟随。
  - 边缘拖拽向更大方向扩展时，overlay 控件不被旧画布裁切。
  - 边缘拖拽向更小方向缩小时不回归。
  - 右、下、右下、左、上、左上方向都检查。
  - 侧边栏展开 / 收起后 overlay viewport 对齐。
  - 窗口按钮、拖拽区、返回按钮、侧边栏在 overlay 大透明区域下仍可点击。
  - overlay 定位点右 / 下透明预扩区域覆盖到其他应用时，其他应用可通过点击获得焦点。
  - 按住 `Alt` / `Ctrl` / `Shift` / `Win` 且鼠标位于播放器 viewport 内时，overlay 应短暂隐藏；从 overlay 上方触发 AltSnap 或同类工具时，目标应为主应用窗口或下层渲染窗口，而不是 overlay HWND。
  - 松开鼠标和修饰键后 overlay 应按最终主窗口几何恢复，不残留隐藏状态。
  - 多屏下验证移动到较小屏、较大屏后不裁切；无法多屏实测时记录未覆盖风险。

## Rejected Paths

- AWT `setBounds` / `setSize`: 已复现会进入 `Component.setSize -> SkiaLayer.reshape -> Direct3DRedrawer.renderImmediately`，非 EDT 调用会崩溃或触发不安全路径。
- Frame pump only: Recomposer 触发率不足，且不能扩展 Skiko backing surface。
- Flush dispatcher: 队列为空时无法产生 recompose，也不能解决 surface 扩展。
- `Direct3DRedrawer.changeSize`: B5 证明会破坏 D3D device 生命周期。
- 继续显示旧 overlay: 用户看到的是半失效画布和被裁切控件，比拖拽期间暂时隐藏更差。

## Update 2026-06-25: overlay 选项菜单按真实 viewport 定位

### Background

预扩画布后，Windows overlay HWND 与 Compose scene 可能大于真实播放器 viewport。上一轮把视频轨、音轨、字幕轨菜单做成固定向上偏移，只改变了菜单相对按钮的位置；但 Material3 `DropdownMenu` 仍以扩展后的 popup window / scene 尺寸判断可用空间，底部按钮菜单在某些窗口尺寸下仍可能被放进真实 viewport 之外，随后被 overlay window region 裁切。

### Decision

- 播放器 overlay 菜单不再使用通用 `YanamixDropdownMenu` 的固定 `offset`。
- `PlayerOverlayContent` 通过根布局 `onSizeChanged` 记录当前实际可见 viewport 尺寸，并传入底部选项菜单。
- 播放器选项菜单改用 overlay 专用 `PopupPositionProvider`：纵向优先把菜单底部对齐到按钮顶部；若上方空间不足，再在真实 viewport 高度内夹紧。横向同样按真实 viewport 宽度夹紧。
- 源、视频轨、音轨、字幕轨菜单使用同一定位策略，避免同类 overlay 菜单行为分裂。

### 新增限制说明

新增的 `heightIn(max = viewportHeight)` 只在 overlay 根布局已测得真实 viewport 高度后生效。触发条件是：播放器 overlay 菜单展开，且菜单内容高度大于当前真实 viewport 高度。目的：让菜单内容在真实播放器可见区域内滚动，而不是继续按预扩 canvas 高度布局后被 Win32 window region 裁切。

该限制不改变菜单数据、不截断轨道列表、不隐藏合法选项；只是限制 popup 容器的可见高度，内容仍通过滚动访问。影响范围仅为播放器 overlay 的源 / 视频轨 / 音轨 / 字幕轨选项菜单，不影响应用其它 `YanamixDropdownMenu`。

### Test Plan

- 单元测试：
  - overlay 菜单纵向位置使用真实 viewport 高度，底部按钮场景下优先向上弹出；若错误使用预扩 canvas 高度，会得到不同 y 坐标。
  - overlay 菜单横向位置在真实 viewport 宽度内夹紧。
- Gradle：
  - `& '.\gradlew.bat' :shared:video-player:video-player-ui:desktopTest --console=plain`
  - `& '.\gradlew.bat' :shared:ui:foundation:compileKotlinMetadata :shared:video-player:video-player-ui:compileKotlinDesktop`

### Risk

当前实现复用 Compose `Popup` 和 Material3 `Surface` / `DropdownMenuItem` 外观，不再使用 Material3 私有 `DropdownMenuPositionProvider`。风险是菜单开合动画与官方 `DropdownMenu` 不完全一致；本次优先保证 overlay 特有的真实 viewport 定位正确性。

## Trigger And Scope

触发条件限定为：

- Windows desktop 播放页；
- overlay window 已安装；
- owner HWND 收到 `WM_ENTERSIZEMOVE` / `WM_EXITSIZEMOVE`；
- v1.41 快捷键路径中，`Alt` / `Ctrl` / `Shift` / `Win` 任一修饰键按下且鼠标位于播放器 viewport 内；
- 当前路径是 Compose Desktop overlay window + libmpv `--wid` child window。
- overlay 选项菜单展开时，按当前真实 viewport 约束菜单位置和容器高度。

v1.41 新增 `16ms` 快捷键状态检测节奏，触发条件、目的、影响范围、测试方式和风险已在上方 "AltSnap 主动隐藏 overlay HWND" 段落记录。overlay 菜单新增的 viewport 高度约束已在上方 "overlay 选项菜单按真实 viewport 定位" 段落记录。除此之外，本修复没有新增固定超时、重试次数、长度上限、条数上限、截断逻辑、静默回退或默认成功状态。

## Known Limitation

已废弃 / Superseded by 2026-06-25 update：拖拽主窗口边缘缩放期间 overlay 暂时不可见。松手后 overlay 在最终几何和 `scene.size` 同步完成后无激活显示。该限制是当前 Compose Desktop / Skiko 在 Win32 modal resize loop 下缺少非 EDT 安全 surface resize 入口的工程妥协。

当前限制：预扩画布不会强制 Win32 modal resize loop 中的 Compose relayout。拖拽中 native viewport / hit-test 可实时更新；控件布局是否逐帧变化仍取决于 Compose Desktop 是否实际 relayout。松手后必须同步到最终 viewport。

## Upstream

待上报 Compose Desktop / Skiko upstream issue。建议标题：

`Compose Desktop Windows modal resize loop blocks non-EDT-safe scene surface resize`

建议上游修复目标：

- 暴露非 EDT 安全的 surface / swap chain resize 入口；或
- 提供可在 Win32 modal resize callback 中同步推进 scene size + surface size 的受控 API；或
- 允许 overlay scene 使用不依赖 EDT/Swing dispatcher 的 resize / recompose 路径。

当前上游 issue 链接：待创建。目标仓库：`https://github.com/JetBrains/compose-multiplatform/issues`。

## Future Re-evaluation Checklist

- Compose Desktop / Skiko 升级后重新验证 `CanvasLayersComposeSceneImpl.setSize-fhxjrPA(IntSize)` 签名和线程行为。
- 重新探测 Skiko 是否新增非 EDT 安全 surface resize API。
- 禁止重新启用 `Direct3DRedrawer.changeSize(int,int)`，除非新版 Skiko 明确修复 D3D device lifecycle 并通过动态拖拽复测。
- 若上游提供公开 API，优先替换当前反射 bridge，并删除 Compose 内部字段路径依赖。
- 重新跑人工拖拽覆盖：右、下、右下、左、上、左上、快速反复缩放、最大化/恢复、最小化/恢复、跨屏 DPI 变化。

## Test Plan

- `.\gradlew.bat :shared:video-player:video-player-ui:compileKotlinDesktop`
- 人工复测 Windows desktop 播放页：
  - 拖边缩放各方向；
  - 拖拽期间 overlay 不应因预扩成功而隐藏；
  - 松手后 overlay 是否恢复到正确位置和尺寸；
  - 快速反复拖拽是否出现旧画布残留；
  - 最大化、恢复、最小化、跨屏 DPI 变化。

## Risk

当前修复依赖 Compose Desktop 内部反射路径：

`ComposePanel.composePanel -> _composeContainer -> mediator -> scene$delegate -> CanvasLayersComposeSceneImpl.setSize-fhxjrPA(IntSize)`

该路径不是公开 API。未来 Compose Desktop 升级可能改名、改签名或改变线程契约。实现已在 bridge 解析失败时向 stderr 输出 `[Yanamix overlay][error]`，避免静默误判为正常 resize 行为。
