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

采用 fallback G1：

- `WM_ENTERSIZEMOVE`：立即 `ShowWindow(overlayHwnd, SW_HIDE)` 隐藏 overlay。
- 拖拽期间：继续同步 overlay HWND 几何和 Compose `scene.size`，但不显示 overlay。
- `WM_EXITSIZEMOVE`：先按最终主窗口客户区同步 overlay HWND 几何，再同步 Compose `scene.size`，最后 `ShowWindow(overlayHwnd, SW_SHOWNOACTIVATE)` 显示 overlay。

同时保留生产 scene size bridge：overlay installation 创建时解析并缓存 Compose scene size setter，后续每次 overlay 几何同步后调用一次。该 bridge 绑定到当前 overlay installation 生命周期，不放入 application-scoped singleton。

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

拖拽主窗口边缘缩放期间 overlay 暂时不可见。松手后 overlay 在最终几何和 `scene.size` 同步完成后无激活显示。该限制是当前 Compose Desktop / Skiko 在 Win32 modal resize loop 下缺少非 EDT 安全 surface resize 入口的工程妥协。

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
  - 拖拽期间 overlay 是否隐藏；
  - 松手后 overlay 是否恢复到正确位置和尺寸；
  - 快速反复拖拽是否出现旧画布残留；
  - 最大化、恢复、最小化、跨屏 DPI 变化。

## Risk

当前修复依赖 Compose Desktop 内部反射路径：

`ComposePanel.composePanel -> _composeContainer -> mediator -> scene$delegate -> CanvasLayersComposeSceneImpl.setSize-fhxjrPA(IntSize)`

该路径不是公开 API。未来 Compose Desktop 升级可能改名、改签名或改变线程契约。实现已在 bridge 解析失败时向 stderr 输出 `[Yanamix overlay][error]`，避免静默误判为正常 resize 行为。
