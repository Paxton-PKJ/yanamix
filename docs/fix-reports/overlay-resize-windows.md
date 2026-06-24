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

### Limits / Guards

`2560x1440` fallback 只在 monitor work area 枚举没有任何有效结果时触发。该 fallback 是用户明确要求，用于避免 monitor API 异常时完全没有 overlay；它不是正常成功路径，也不改变正常 monitor 枚举成功时的最大 work area 选择。

该 fallback 的风险是：如果真实可用屏幕大于 `2560x1440` 且 monitor 枚举同时失败，向更大方向拖拽仍可能再次出现 backing canvas 裁切。日志必须记录枚举失败原因，便于排查为什么未能取得真实 work area。

### Test Plan

- 单元测试：
  - 多个显示器 work area 时选择面积最大的单个 work area。
  - monitor 枚举失败时 fallback 到 `2560x1440` 并标记 fallback。
  - overlay bounds 的 `x/y` 跟随 viewport 左上，`width/height` 保持预扩尺寸。
  - overlay window region 使用实际 viewport 尺寸，而不是预扩 canvas 尺寸。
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
  - 多屏下验证移动到较小屏、较大屏后不裁切；无法多屏实测时记录未覆盖风险。

## Rejected Paths

- AWT `setBounds` / `setSize`: 已复现会进入 `Component.setSize -> SkiaLayer.reshape -> Direct3DRedrawer.renderImmediately`，非 EDT 调用会崩溃或触发不安全路径。
- Frame pump only: Recomposer 触发率不足，且不能扩展 Skiko backing surface。
- Flush dispatcher: 队列为空时无法产生 recompose，也不能解决 surface 扩展。
- `Direct3DRedrawer.changeSize`: B5 证明会破坏 D3D device 生命周期。
- 继续显示旧 overlay: 用户看到的是半失效画布和被裁切控件，比拖拽期间暂时隐藏更差。

## Trigger And Scope

触发条件限定为：

- Windows desktop 播放页；
- overlay window 已安装；
- owner HWND 收到 `WM_ENTERSIZEMOVE` / `WM_EXITSIZEMOVE`；
- 当前路径是 Compose Desktop overlay window + libmpv `--wid` child window。

本次没有新增固定超时、重试次数、长度上限、条数上限、节流、截断逻辑、静默回退或默认成功状态。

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
