# Fix Report: overlay 拖窗转移到主窗口（AltSnap 类工具）

## Background

桌面 overlay（owned + 透明 Compose 窗口）覆盖主窗口视频区。AltSnap 等拖窗工具用
`GetAncestor(WindowFromPoint(pt), GA_ROOT)` 选目标窗口；owned overlay 的 `GA_ROOT` 是它自己，导致拖窗
工具把 overlay 当目标，拖不动主窗口。用户要求：把拖窗工具对 overlay 的 resize/move 转移到主应用窗口，
不用「检测按键即隐藏 overlay」方式。允许重构。

## v1 尝试与失败

v1（ADR-0034 初版）：按区域动态置 `WS_EX_TRANSPARENT`，期望 `WindowFromPoint` 穿透到主窗口。**实测无效**，
overlay 仍被 AltSnap 拖动/缩放。

根因更正：`WS_EX_TRANSPARENT` 不改变 `WindowFromPoint` 的几何命中，只让鼠标消息在派发时穿透。
`WindowFromPoint` 仅在窗口隐藏 / 在 `SetWindowRgn` 外 / 经典 per-pixel-alpha 分层且该点 alpha=0 时穿透。
overlay 是 D3D+DirectComposition 窗口（非经典分层），故 `WindowFromPoint` 恒返回 overlay。这也是旧代码
必须真正 `SW_HIDE` 的原因。

## Investigation（AltSnap 源码）

`git clone https://github.com/RamonUnch/AltSnap`（临时研究后删除）。确认：
- 目标选择 hooks.c:5016 `MDIorNOT(WindowFromPoint(pt))` → 3104 `GetAncestor(GA_ROOT)`。
- 移动/缩放 apply hooks.c:1474 `SetWindowPos(hwnd, NULL, x, y, w, h, flag)`，不发 WM_MOVING/WM_SIZING，
  异步 `SWP_ASYNCWINDOWPOS`。
- 移动绝对定位 hooks.c:1994 `pt - state.offset`（offset 拖动起点算好）；缩放 hooks.c:2295 每帧读 overlay
  当前 rect（相对累加）。
- 全程 `WindowFromPoint`，无 `WindowFromPhysicalPoint`/`RealChildWindowFromPoint`，不特判本 overlay；
  AltSnap 自身提示窗用 `WS_EX_LAYERED|WS_EX_TRANSPARENT`（hooks.c:6493）避免被自己命中。

## Change（v2：拦截并转发）

- `OverlayWindowProc.WM_WINDOWPOSCHANGING`：`guard.active` 放行；否则读 `WindowPos`（自定义 JNA
  Structure）、`decideOverlayExternalPos` 决策、写回 `flags|=SWP_NOMOVE|SWP_NOSIZE` 否决 overlay 自身几何、
  `forwardToOwner(dx,dy,dw,dh)` 转发主窗口。
- `OverlaySelfSyncGuard`：sync 的 overlay `SetWindowPos` 包 `withSelfSync{}`；区分本应用同步 vs 外部拖动，
  避免回环。
- `decideOverlayExternalPos`（纯函数）：全屏钉住不转发；窗口化否决 + 算 move/resize delta（快照法防累加）。
- `PlayerOverlayWindowSync.forwardExternalDragToOwner`：主窗口当前 rect 施加 delta 后 SetWindowPos，触发
  既有 sync 让 overlay 归位。
- 删除 v1 的 `applyClickThrough`/`WS_EX_TRANSPARENT` 切换及常量。保留 `WM_NCHITTEST` 的 HTCLIENT/
  HTTRANSPARENT 几何（应用内鼠标穿透，与本机制正交）。

## Protection Logic

未新增固定超时/重试/长度上限/静默回退/伪成功。`SWP_NOMOVE|SWP_NOSIZE` 否决与 delta 转发均基于真实
WINDOWPOS 与 GetWindowRect 快照，无时间阈值。全屏钉住是明确的正确性边界（全屏窗口不该被拖/缩），非兜底。
`forwardExternalDragToOwner` 对 `newW/newH<=0` 提前返回，是防非法尺寸的边界校验，非静默降级。

## Test Plan

- `:shared:video-player:video-player-ui:compileKotlinDesktop` ✅
- `:shared:video-player:video-player-ui:desktopTest` ✅：`decideOverlayExternalPos` 覆盖移动转发/缩放转发/
  全屏钉住 + hit-test 分类。
- 真机 follow-up（见 ADR-0034）：AltSnap 窗口化拖/缩转移主窗口、全屏钉住、无回环、纯鼠标工具生效、
  多显示器/混合 DPI。

## Risk

- `WM_WINDOWPOSCHANGING` 拦截频率：拖动中每帧一次，逻辑轻量（读结构 + 一次 GetWindowRect + 一次转发
  SetWindowPos）。
- 缩放跟手性略低于移动（overlay 晚一帧归位），异步移动下肉眼基本无感；正确性（不脱节/不 runaway）优先。
- 真机行为（多显示器/DPI、具体拖窗工具配置）需 follow-up 验证。

## 第二轮修订（实测：缩放抖动/巨额/反向 + 移动掉帧）

实测 v2 初版（移动/缩放都「否决+转发 delta」）：缩放抖动严重、轻微移动→巨额缩放、易反向，移动掉帧。

### 根因

AltSnap 缩放每帧读 overlay 当前 GetWindowRect 当基准、且假设自己设的尺寸已生效（hooks.c:2295-2360 末尾
「Update the static wnd」）。我们对缩放帧加 SWP_NOSIZE 否决 overlay、又要 overlay 经 sync 跟随主窗口缩放 →
overlay 真实 rect 在「否决(不变)/sync(变)」间跨帧跳变 → AltSnap 读到的基准忽大忽小 → 目标忽大忽小/反向。
根因是 AltSnap 内部状态假设与我们「否决+异步 sync」的三方失步（非简单累加）。移动是绝对定位、抗否决，但
每帧「overlay→转发主窗口→sync 回写 overlay+Compose 重排」链路重，故掉帧。

### 修复（非对称，见 ADR-0034 v2 修订）

- 缩放帧：不否决 overlay（放行真实缩放，AltSnap 自读逻辑自洽），读 overlay 目标尺寸反推主窗口外框尺寸
  （overlay 目标 + 非客户区边距 GetWindowRect−GetClientRect）并设主窗口；WM_ENTERSIZEMOVE..EXITSIZEMOVE
  区间内抑制 sync 对 overlay 的写，EXIT 权威归位。
- 移动帧：维持否决 overlay + 转发位移 delta；转发用 SWP_NOSIZE|NOACTIVATE|NOZORDER 最小标志。
- 每帧按 WINDOWPOS 是否改尺寸区分移动/缩放帧。

### Protection Logic

未新增固定超时/重试/长度上限/静默回退。缩放抑制区间由 AltSnap 的真实 ENTER/EXIT SIZEMOVE 界定，非时间
阈值。反推尺寸对 `overlayW/H<=0` 与 `ownerW/H<=0` 提前返回，是非法尺寸边界校验。

### Test

- `:shared:video-player:video-player-ui:desktopTest` ✅：`decideOverlayExternalPos` 覆盖移动转发/缩放不否决
  报目标尺寸/带 size 标志但尺寸未变按移动/全屏钉住。
- 真机 follow-up：缩放无抖动/巨额/反向、移动不掉帧、overlay 跟随、全屏钉住。

## 第三轮修订（v2 实测更严重：巨额缩放/抖动/脱同步/不跟随意图，整体推翻 v2）

v2「缩放放行 overlay + 反推主窗口尺寸 + externalResizeActive 抑制 sync」实测更糟。

### v2 失败根因

反推链路仍回写 overlay（抑制标志靠异步 WM_ENTERSIZEMOVE，首帧未置 → sync 回写 → 正反馈环）；非客户区边距
反推不精确 → overlay 与 AltSnap 期望尺寸不一致 → 下帧基于错值再算 → 巨额/抖动/反向；WM_EXITSIZEMOVE 丢失
→ 抑制标志永久 true → sync 永久停摆 → 脱同步。

### v3 修复（用户方案：区间冻结 sync + 帧间 delta 平行驱动）

- 区间开始（overlay 首个 !guard.active 外部几何帧）→ 冻结全部 sync + 快照 overlay 上一帧 rect + 启动鼠标
  松开轮询。
- 区间内每帧：放行 overlay 真实变化；delta = overlay 新 rect − 上一帧 rect（位置+尺寸）；SetWindowPos(主窗口
  + delta)；更新上一帧 rect。移动缩放统一，不反推边距、不否决 overlay（全屏钉住除外）。
- 区间结束（鼠标键松开，GetAsyncKeyState 物理真值，不依赖 AltSnap 消息，天然自愈）→ 停轮询 + 重开 sync +
  权威对齐 overlay=主窗口客户区。
- 无反馈环：sync 全关，主窗口变化不回写 overlay、overlay 不被覆盖，主窗口不参与 AltSnap 读取回路。
- 正常拖主窗口 vs AltSnap 天然分流：overlay 无边框/无标题，用户/系统无途径直接移/缩它，故 OverlayWindowProc
  的 !guard.active 几何帧只可能是外部工具；正常拖主窗口走 MainWindowProc + 现有 sync，不触发外部拦截。

### Protection Logic

删除了 v2 依赖异步 ENTER/EXIT 消息的脆弱抑制。区间结束改用鼠标键物理真值（松开即结束），无消息丢失导致的
永久停摆。EXTERNAL_DRAG_POLL_INTERVAL_MS=16 是观测「拖动是否结束」的一帧级采样节奏（非超时/非失败判定），
仅区间内运行；close() 停 timer。SetWindowPos 对 nw/nh<=0 提前跳过，是非法尺寸边界校验。

### Test

- `:shared:video-player:video-player-ui:desktopTest` ✅：computeOverlayExternalDelta 覆盖移动帧间 delta/
  缩放帧间 delta/无变化零 delta/全屏 pin。
- 真机 follow-up：缩放无抖动/巨额/反向、移动不掉帧、鼠标松开即结束自愈、正常拖主窗口不受影响、全屏钉住。

## 第四轮修订（v3 残留：移动掉帧 + 缩放小范围抖动）

### 根因

非 sync 屏蔽漏（所有写 overlay 路径都汇入被 externalDragActive 冻结的两入口，屏蔽完整）。真正根因：区间内
对主窗口 SetWindowPos，主窗口是 overlay 的 owner，Win32 改 owner 几何会同步（同线程同栈）给 owned overlay
连带发 WM_WINDOWPOSCHANGING → 递归重入 onExternalOverlayFrame → 误判为外部又一帧 → 寄生 delta → 抖动；
每帧双倍 SetWindowPos + 寄生重入 → 掉帧。

### 修复

区间内驱动主窗口的 SetWindowPos 用 selfSyncGuard.withSelfSync{} 包裹。连带帧在 WndProc 层 guard.active
直接放行（overlay 自然跟随 owner），不再算寄生 delta。移动缩放同一处包裹。

### Protection Logic

无新增超时/阈值。仅把一次已有的 SetWindowPos 包进已有的 guard 区间。已知次要隐患：guard depth 非原子，
本次主路径同线程递归安全，理论并发隐患记录待真机复现再处理。

### Test

- `:shared:video-player:video-player-ui:desktopTest` ✅（纯函数测试不受影响，改动仅一处 guard 包裹）。
- 真机 follow-up：移动不掉帧、缩放无小范围抖动、仍无随机缩放、结束对齐不脱同步。

## 第六轮修订（v5 残留：缩放随时长巨额放大 + 斜向误触发 → 缩放彻底重做）

### 决定性新线索

用户复测 v5：缩放**随拖动持续时长**放大（微小鼠标位移→巨额缩放），且**斜向误触发**——光标已在可见视频区右侧
中间高度，仍触发斜向缩放。这条「方向也判错」的线索证明问题不在 delta 数学（v3/v4/v5 一直改这里），而在更上游。

### 根因（v3-v5 共同的错误前提）

overlay 真实 HWND 是**预分配大画布**（`left/top` 锚定视频区，`width/height`=最大显示器尺寸，只用 `SetWindowRgn`
裁可见部分；这是 `overlay-resize-windows.md` 为绕开 Skiko 无法非 EDT 安全动态 resize surface 的崩溃缺陷而**故意
固定**的尺寸）。AltSnap 缩放在拖动起点用 `GetWindowRect(overlay)` 读到**整块大画布**，按它切 9 宫格判缩放边、
按它算相对缩放量 → 光标在可见区右中却落在大画布内部偏左上→判斜向；幅度按大画布算→微小位移巨额缩放且随时长
累积。转发再准也没用，AltSnap 在 SetWindowPos **之前**已判错方向和幅度。

### 文档冲突处理

用户初选「overlay 缩到视频区」，但该方案 = 每次缩放动态 resize Skiko surface = `overlay-resize-windows.md`
明令禁止的崩溃操作（`Direct3DRedrawer.changeSize` 破坏 D3D device 生命周期）。按项目「代码与文档冲突先报告」
规则，已停下报告冲突并重新拷问，最终选「主窗口为锚、光标锚定驱动」——不改 overlay 真实尺寸。

### 修复（非对称，只外科式改缩放）

- **移动帧**：AltSnap 绝对定位 `pt−offset`（与 rect 无关，干净），维持 v5 路径不动。
- **缩放帧**：不信 AltSnap 的 cx/cy。用**光标屏幕坐标 vs 可见视频区 3×3 分区**自判缩放边，首帧快照光标与主窗口
  起点；每帧用**光标相对起点位移 1:1** 驱动主窗口对应边；**否决 overlay 自身几何**（`SWP_NOMOVE|SWP_NOSIZE`，
  不触发 Skiko 崩溃），区间结束 sync 归位。
- 新增纯函数 `classifyOverlayResizeEdges` / `computeOwnerResizeRect`（`OverlayExternalPos.kt`）+ `handleExternalResizeFrame`
  与缩放会话字段（`PlayerOverlayWindowSync`）。缩放帧 owner SetWindowPos 同样包 guard。

### Protection Logic

无新增超时/重试/长度/条数上限、截断或静默回退。3×3 分区来自可见视频区几何（客观），光标 1:1 位移无比例放大。
「正中无缩放意图→忽略本帧」不是兜底，而是 3×3 中段的自然语义。overlay 缩放帧被否决靠区间结束 sync 权威归位，
非静默降级。

### Test

- 单测新增：`classifyOverlayResizeEdges`（右边中段/角落两轴/正中空集）、`computeOwnerResizeRect`（右边 1:1/
  左上挪原点反向）。移动帧既有测试不变。
- Gradle 编译+测试：用户中断未跑，待后续执行 `:shared:video-player:video-player-ui:compileKotlinDesktop
  :shared:video-player:video-player-ui:desktopTest`。
- 真机 follow-up：光标在视频右中只拉右边（不斜向）、微小位移微小缩放（不随时长放大）、各边跟手、结束对齐。

## 第六轮补丁 v6.1（缩放偶发溢出）

### 现象

v6 缩放/移动基本可用，但缩放时 overlay 偶发溢出主窗口，随后 sync 才归位。

### 根因

缩放帧否决 overlay 自身几何（`SWP_NOMOVE|SWP_NOSIZE`），且所有 sync 路径在 `externalDragActive` 时早退 →
缩小主窗口时 overlay 冻结在旧尺寸/位置，直到鼠标松开才归位，中间帧溢出。

### 修复

缩放帧驱动主窗口后立即 `reglueOverlayToCurrentOwnerClient()`：读 `GetClientRect(owner)` 新尺寸 →
`playerOverlayBoundsInOwnerClient` → 复用 `syncOverlayBounds` 重贴 overlay。overlay 恒为预分配大画布尺寸，重贴
只更新位置 + window region（Compose scene 尺寸不变），不触发 Skiko 崩溃路径。owned 窗重贴不改 owner，无回环。

### Protection Logic

无新增超时/上限/截断/静默回退。仅在缩放帧补一次已有的 `syncOverlayBounds` 重贴，绕过 `externalDragActive`
冻结（该冻结本为让 overlay 真实响应外部工具，但缩放帧我们否决了 overlay，故需主动重贴）；不改其他 sync 路径。

## 第六轮补丁 v6.2（全屏 overlay 部分消失）

### 现象

全屏后 overlay 部分消失。（先前一版误判为「预分配画布 rcWork 偏矮」并改 rcMonitor —— 无效，已回退：桌面
全屏不走 sync/预分配路径。）

### 根因

桌面全屏由独立的 `fullscreen/FullscreenTransition` 处理：mpv canvas reparent 到桌面、overlay re-own 到 canvas，
并在 overlay 上叠 `FullscreenOverlaySubclass`（本 `OverlayWindowProc` 成为其 originalProc）。进入全屏时该转换用
`SetWindowPos(overlay, 显示器 rect)`（无 NOMOVE/NOSIZE）铺满 overlay，并把「我方帧」forward 给本 proc。本
`OverlayWindowProc.handleWindowPosChanging` 收到 `!guard.active` 且 hasMove&&hasSize 帧 → 误判为 AltSnap 缩放 →
`handleExternalResizeFrame` + 返回 SWP_NOMOVE|SWP_NOSIZE 否决全屏定位 → overlay 尺寸错乱、部分消失。且 v6 的
fullscreen 判据读主窗口 WS_THICKFRAME，canvas-reparent 全屏下主窗口仍有该样式 → 全屏钉住也误判失效。

### 修复

`onExternalOverlayFrame` 顶部 `if (disabled) return 0`。disabled 由全屏 onSyncDisable()/onSyncEnable() 置位/清除，
与拦截器同实例，覆盖整个全屏会话。全屏全程拦截器不介入，全屏转换 SetWindowPos 正常生效。

### Protection Logic

无新增限制/状态。复用现有全屏生命周期信号 disabled。同时回退上一版无效的 rcMonitor 改动（诊断错误、无效果，
按 AGENTS.md 不保留无依据的行为改动）。

## 第六轮补丁 v6.3（正常拖主窗口时 overlay 不跟随）

### 现象

不使用 AltSnap、正常拖主窗口移动时，overlay 拖动中不跟随，只在松手后 sync（回归）。

### 根因

主窗口是 overlay 的 owner，Win32 改 owner 几何会同步连带给 owned overlay 发 WM_WINDOWPOSCHANGING（寄生帧）。
用户正常拖主窗口时这些寄生帧 !guard.active，被 onExternalOverlayFrame 误判为 AltSnap 拖 overlay → 置
externalDragActive=true → 冻结全部 sync → MainWindowProc→onOwnerWindowPosChanged 的正常跟随被挡，直到松手才
sync。v4 的 guard 只覆盖本应用驱动主窗口产生的寄生帧，未覆盖用户正常拖主窗口产生的寄生帧。

### 修复

onExternalOverlayFrame 顶部 `if (isDragging) return 0`。isDragging 由主窗口 WM_ENTERSIZEMOVE（寄生帧之前）置位、
WM_EXITSIZEMOVE 清除，覆盖正常拖主窗口全程，放行让既有 sync 跟随。AltSnap 直接拖 overlay 时主窗口不进 sizemove
循环、isDragging=false，不受影响。

### Protection Logic

无新增限制/状态。复用现有 isDragging。不改 AltSnap 转发路径（isDragging=false 时逻辑不变）。
