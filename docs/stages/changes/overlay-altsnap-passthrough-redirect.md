# Stage Change Proposal: overlay 拖窗转移到主窗口（方案 A 拦截转发，取代无效的 WS_EX_TRANSPARENT）

> 类型：大变更（重写 overlay 外部拖窗处理，跨 video-player-ui desktop 平台层，修订 ADR-0034）。
> 模式：无人值守 grilling，用户在拷问中逐项确认（下记问题树 + 决策 + 理由）。
> 日期：2026-07-01。AltSnap 源码：`git clone https://github.com/RamonUnch/AltSnap`（临时研究）。

## Problem

上一版 ADR-0034 用「按区域动态 `WS_EX_TRANSPARENT`」让 `WindowFromPoint` 穿透到主窗口。**实测无效**：
overlay 仍被 AltSnap 拖动/缩放，未转移到主窗口。

### 根因（本轮更正上一版的错误前提）

`WS_EX_TRANSPARENT` **不改变 `WindowFromPoint` 的几何命中结果**——它只让**鼠标消息**在正常派发时穿透。
`WindowFromPoint` 只在窗口「隐藏 / 在 `SetWindowRgn` 区域外 / 经典 per-pixel-alpha 分层且该点 alpha=0」
时才穿透。我们的 overlay 是 Compose/Skiko 的 **D3D + DirectComposition** 窗口，透明靠 DWM 合成、非经典
分层，故 `WindowFromPoint` 无论有无 `WS_EX_TRANSPARENT` 都返回 overlay。这正是旧代码必须真正 `SW_HIDE`
的原因，也是「只设标志」完全无效的原因。

AltSnap 拖窗机制（源码确认）：
- 目标选择 hooks.c:5016 `MDIorNOT(WindowFromPoint(pt))` → `GetAncestor(GA_ROOT)`（owned overlay 的
  GA_ROOT 是自己）。
- 移动/缩放 apply hooks.c:1474 `SetWindowPos(hwnd, NULL, x, y, w, h, flag)`，起止发
  `WM_ENTERSIZEMOVE`/`WM_EXITSIZEMOVE`，异步 `SWP_ASYNCWINDOWPOS`。**不发 WM_MOVING/WM_SIZING**。
- 移动用绝对定位 hooks.c:1994 `ownd->left = pt.x - state.offset.x`（offset 在拖动起点一次性算好）。
- 缩放 hooks.c:2295 `wnd.right-wnd.left + 2*(pt-offset)`，每帧读 overlay 当前 `GetWindowRect`（相对累加）。

## 拷问问题树与决策

### Q1：用哪种机制？（WS_EX_TRANSPARENT 无法改道 WindowFromPoint）

- **决策：方案 A「拦截并转发」**——允许 AltSnap 抓到 overlay，在 overlay WndProc 拦截外部几何改动、否决它、
  把增量施加到主窗口。用户确认选 A。
- 否决 B（区域挖洞）：`SetWindowRgn` 同时裁剪渲染，视频区弹幕被切。
- 否决 C（经典分层 overlay）：侵入 D3D/airspace 设计（ADR-0027）与全屏遮罩，冲突大。
- **理由**：只有 A 既符合「转移到主窗口」又保住弹幕渲染，且不重新引入按键检测/隐藏。

### Q2：如何区分「AltSnap 的 SetWindowPos」与「我们自己 sync 的 SetWindowPos」？

- **决策：自发标志 guard**——`syncOverlayBounds` 里对 overlay 的每次 `SetWindowPos` 前后置
  `@Volatile applyingSelfSync=true/false`；overlay 的 `WM_WINDOWPOSCHANGING` 里仅当该标志为 false 才认定
  为外部（AltSnap）来源、才转发。用户确认。
- **意义**：overlay 位置被两个来源改（我们的每帧 sync + AltSnap 拖动），二者都表现为
  `WM_WINDOWPOSCHANGING`。不区分则我们自己的同步会被当成外部拖动反推主窗口 → 回环抖动。AltSnap 在独立
  进程不知我们的标志，其 SetWindowPos 时标志必为 false，故能可靠识别外部来源。无时间阈值。
- 否决「几何比较目标是否等于主窗口客户区」：拖动中 overlay 目标本在变，脆弱且抖动。

### Q3：全屏态？

- **决策：全屏钉住**——全屏时对外部来源在 `WM_WINDOWPOSCHANGING` 加 `SWP_NOMOVE|SWP_NOSIZE` 否决，overlay
  钉在全屏位置，不拖走也不转发。判据用现有 `ownerWindowHasResizableFrame`（全屏去 WS_THICKFRAME）。用户确认。
- **理由**：全屏窗口本不该被拖/缩；若只「不转发」overlay 会被 AltSnap 拖飞。

### Q4 & 追问：移动与缩放统一策略？

- **决策：窗口化下移动与缩放统一为「否决 overlay（`SWP_NOMOVE|SWP_NOSIZE`）+ 只把 delta 转发给主窗口 +
  sync 让 overlay 归位」**。用户追问「为何移动不和缩放一样」后确认统一。
- **理由**：overlay 位置只由 sync 决定（单一数据源，永不脱节）；主窗口的最小尺寸/clamp 约束天然生效并反映
  到 overlay；实现单一路径、回环面最小。跟手代价：overlay 晚一帧（sync 帧）归位，异步移动下肉眼基本无感，
  且用户看的是主窗口视频在动。
- 移动转发改主窗口 x/y；缩放转发改主窗口 w/h（缩放拉左/上边同时改 x/y/w/h，一并转发）。

### Q5（实现级正确性，直接定）：避免坐标 runaway / 累加

- 移动：AltSnap 绝对定位，overlay 被钉住不动 → AltSnap 每帧目标 = 起始位置 + 光标净位移，delta 稳定不漂。
- 缩放：AltSnap 每帧读 overlay 当前 rect（相对累加）。overlay 被 `SWP_NOSIZE` 钉住尺寸不变 → AltSnap 读到
  的 rect 恒为起始尺寸，其 `2*(pt-offset)` 基于固定基准，delta 不累加。转发用「WINDOWPOS 新值 − overlay
  当前 rect」快照法计算，避免累加。

## Decision（最终方案）

overlay `WM_WINDOWPOSCHANGING` 拦截：
- `applyingSelfSync==true`（我们自己的 sync）→ 放行，不转发。
- 外部来源（false）：
  - 全屏 → 加 `SWP_NOMOVE|SWP_NOSIZE` 钉住，不转发。
  - 窗口化 → 加 `SWP_NOMOVE|SWP_NOSIZE` 否决 overlay 自身几何改动；计算 delta（move: 新 x,y − 当前 x,y；
    resize: 新 w,h − 当前 w,h）；把 delta 转发给主窗口 `SetWindowPos`（相对当前主窗口 rect）；主窗口移动/
    缩放触发既有 sync（受标志保护），overlay 贴回主窗口客户区。
- 删除上一版无效的 `WS_EX_TRANSPARENT` 按区域切换（`applyClickThrough`），保留 `WM_NCHITTEST` 的
  HTCLIENT/HTTRANSPARENT 几何（控件区/穿透区仍用于应用内鼠标穿透，与本机制正交）。

## Impact

- 模块：`shared/video-player/video-player-ui`（desktop）：`platform/WindowProc.kt`（`OverlayWindowProc` 去掉
  `applyClickThrough`，`WM_WINDOWPOSCHANGING` 加拦截转发；需注入主窗口 HWND、`applyingSelfSync` 读取、全屏
  判据、self-sync 转发回调）、`DesktopPlayerOverlayWindow.kt`（`syncOverlayBounds` 包裹 `applyingSelfSync`；
  overlay setup 传入主窗口 HWND 与转发所需依赖）、`User32Ext.kt`（`WINDOWPOS` 结构、`SWP_NOMOVE/NOSIZE`
  已有则复用）。
- 行为：外部拖窗工具对 overlay 的移动/缩放转移到主窗口；全屏钉住。无按键检测、无隐藏、无固定超时。
- 测试：delta 计算与「外部/自发」判定的纯函数单测。

## Follow-up（真机验证）

- [ ] AltSnap 窗口化：拖动 overlay → 主窗口移动、overlay 跟随；缩放 overlay → 主窗口缩放、overlay 跟随，
      撞主窗口最小尺寸时不脱节/不跳变。
- [ ] 全屏：AltSnap 拖/缩无效、overlay 不飞走。
- [ ] 无回环抖动；多显示器/混合 DPI 正确。
- [ ] 纯鼠标（不按修饰键）拖窗工具同样生效。

---

## 第二轮拷问（v2 实测反馈：缩放抖动/巨额/反向 + 移动掉帧）

实测：移动/缩放已转移到主窗口（v1 方案 A 通了），但缩放**抖动严重、轻微移动→巨额缩放、易反向**，
移动**掉帧**。

### 根因（AltSnap 源码二次核查 hooks.c:2295-2360）

- 移动是**绝对定位**：`posx = pt.x - state.offset.x`（offset 拖动起点固定），**不读窗口当前 rect** → 抗
  「否决 overlay」，delta 干净。
- 缩放是**相对 + 每帧回读窗口**：`wndwidth = pt.x - wnd.left + offset`（`wnd`=每帧 GetWindowRect(overlay)），
  且帧末「Update the static wnd」把内部 `wnd` 更新成「我以为生效的新尺寸」，**假设自己的设值已生效**。
- 我们对缩放帧加 `SWP_NOSIZE` 否决 overlay，但又要求 overlay 经 sync 跟随主窗口缩放 → overlay 真实 rect 在
  「否决(不变)」与「sync(变)」之间跨帧跳变 → AltSnap 每帧读到的 `wnd` 忽大忽小 → 目标忽大忽小/符号翻转。
  **根因＝AltSnap 内部状态假设 与 我们「否决+异步 sync」之间的三方失步（非简单累加）。**

### Q1：缩放要转发还是禁掉？→ 用户选「转发」（A）。

### Q2/Q3：能否冻结 overlay rect 斩断累加？→ 否。用户要求「缩放期间 overlay 必须经 sync 跟随主窗口缩放」，
overlay 尺寸不能冻结。且 AltSnap 缩放读的是真实 GetWindowRect，无法既让 overlay 真跟随又让 AltSnap 读到
固定基准。

### Q4/追问：为何移动能「否决 overlay + 转发主窗口 + sync 跟随」而缩放不能统一用同一模型？

- 该统一模型的隐含前提：每帧能从 AltSnap 操作解出「净增量」。**移动满足**（绝对定位，目标不依赖窗口当前
  rect，抗否决）；**缩放不满足**（目标每帧依赖窗口当前 rect 且假设自己设值生效，被「否决+异步 sync」制造的
  rect 跳变直接破坏）。不是我们没统一，是 AltSnap 对两手势用两套数学。→ 缩放**只有让目标窗口真实响应缩放**
  才自洽。

### Q4 决策：缩放非对称处理（用户确认 A）

- **缩放帧**：**放行** overlay 缩放（不加 SWP_NOSIZE），让 AltSnap 面对一个真实响应缩放的窗口、其自读-自洽
  逻辑正常工作；读 overlay 新尺寸**反推主窗口外框尺寸**并设主窗口；**拖动区间内抑制 sync**（防 sync 与
  AltSnap 争 overlay）；`WM_EXITSIZEMOVE` 恢复 sync 并权威归位（overlay=主窗口客户区）。
- **移动帧**：维持「否决 overlay(SWP_NOMOVE|SWP_NOSIZE) + 转发位移 delta 给主窗口 + sync 跟随」。
- **缩放时 overlay 做主、主窗口反向跟随；移动时主窗口做主、overlay 跟随**（非对称，各取所需）。

### Q5：一次拖动是移动还是缩放，如何每帧区分？→ 每帧看 WINDOWPOS 是否改尺寸（`!SWP_NOSIZE` 且 cx/cy 变）：
含尺寸变化＝缩放帧，否则＝移动帧。ENTER/EXIT SIZEMOVE 仅用于管「缩放区间内抑制 sync」的状态。用户确认。

---

## 第三轮拷问（v2 修订实测：更严重——巨额缩放/抖动/脱同步/不跟随意图）

v2 修订（缩放放行 overlay + 反推主窗口尺寸 + `externalResizeActive` 抑制 sync）实测**更糟**：巨额缩放、
不可控抖动、操作后 overlay 与主窗口脱离同步、不跟随操作意图。

### 根因（我方案的正反馈环 + 三个脆弱假设）

1. **反推链路仍回写 overlay**：缩放帧 `forwardResizeToOwner` 设主窗口 → 主窗口 `WM_WINDOWPOSCHANGED` →
   `onOwnerWindowPosChanged` → `syncFromCurrentOwnerClient` 把 overlay 设回主窗口客户区。我只在两条 sync
   函数体首部加了 `externalResizeActive` 抑制，但该标志靠 overlay 的 `WM_ENTERSIZEMOVE`（AltSnap
   `PostMessage` 异步）才置上，**首帧反推时标志往往还没置** → sync 照样回写 → 正反馈环。
2. **非客户区边距反推不精确**：`主窗口 = overlayW + ncW`，边距/DPI/时序任一错位 → overlay 与 AltSnap 期望
   尺寸不一致 → AltSnap 下帧读到「设了 W₁ 但窗口是 W₂」→ 基于 W₂ 再算 → 巨额/抖动/反向。
3. **EXIT 丢失致永久停摆**：`externalResizeActive` 靠 overlay 收 `WM_EXITSIZEMOVE`（异步 PostMessage）清除；
   消息丢失/晚到 → 标志永久 true → sync 永久停摆 → 「操作后脱离同步」。

**结论：v2「缩放让 overlay 做主 + 反推主窗口 + 半吊子抑制 sync」方向错误，整体推翻。**

### 用户提出的正解（v3）：区间内冻结 sync + 平行 delta 驱动

「操作 overlay 缩放/移动时，同步把缩放/移动参数传给主窗口，此时不做两窗口 sync；拖动结束后再 sync。」

- 反馈环根源＝「转发→主窗口变→sync 回写 overlay→AltSnap 下帧读到被回写的 overlay」。**只要拖动全程 sync
  全关，环就断**：overlay 由 AltSnap 直接驱动（自读自洽），主窗口由我们平行驱动，互不回写。

### Q（区分正常系统操作 vs AltSnap）：能，天然分流

overlay 是无边框/无标题/owned/NOACTIVATE 窗口，用户/系统**无途径直接移动或缩放它**（无标题栏可拖、无缩放
边框、`WM_NCHITTEST` 从不返回 HTCAPTION/HTxxx）。故：
- 用户正常拖**主窗口**边缘/标题栏 → `MainWindowProc` 收 ENTER/WINDOWPOSCHANGED/EXIT → 现有 sync 跟随，
  **不触发 overlay 外部拦截**。
- AltSnap 直接操作 **overlay** → `OverlayWindowProc` 收 `!guard.active` 的 `WM_WINDOWPOSCHANGING` → 外部
  转发。
- 判据：`OverlayWindowProc` 里一个 `!guard.active` 改几何的 `WM_WINDOWPOSCHANGING` = 外部工具直接操作
  overlay，无歧义。

### Q1（区间界定，取代脆弱的 ENTER/EXIT 消息）：用户确认

- **区间开始** = overlay 收到首个 `!guard.active` 的外部 `WM_WINDOWPOSCHANGING` → 置「外部拖动中」、**关
  全部 sync**。
- **区间结束** = 鼠标键（左/右）松开（`GetAsyncKeyState`，物理真值，不依赖 AltSnap 任何消息，天然自愈）→
  **重开 sync + 权威对齐**（overlay=主窗口客户区）。
- 不碰 `MainWindowProc` 的正常拖动路径。

### Q2（区间内如何平行驱动主窗口）：用户确认——overlay 帧间 delta

- 区间内 sync 全关。overlay 由 AltSnap 放行、真实变化。
- 每帧 `delta = overlay 新 rect − overlay 上一帧 rect`（位置 delta + 尺寸 delta），施加到主窗口当前 rect
  `SetWindowPos(主窗口, 主窗口 rect + delta)`，然后更新「上一帧 rect = 新 rect」。
- 移动缩放**统一用这套 delta**（移动只有位置分量、缩放有尺寸分量），**不再反推非客户区边距**、不再区分
  move/resize 帧。
- 无反馈：sync 关着，主窗口变化不回写 overlay、overlay 变化不被 sync 覆盖；主窗口不参与 AltSnap 读取回路，
  AltSnap 永远读到自己设的 overlay rect，无跳变/累加/反向。
- 区间内两窗口因各自 min-size 可能微漂移，**区间结束 sync 权威对齐**一次性消除。

## Decision v3（覆盖 v1/v2，标记前文 Decision/Decision v2 为 Superseded）

- overlay `WM_WINDOWPOSCHANGING`（`!guard.active` 且改几何）：
  - 首帧 → 开区间（关全部 sync，快照 overlay 上一帧 rect）。
  - 每帧 → **放行 overlay**（不否决）；`delta = overlay 新 rect − 上一帧 rect`；`SetWindowPos(主窗口 +
    delta)`；更新上一帧 rect。全屏则钉住不转发。
- 鼠标键松开轮询（仅区间内跑）→ 关区间（重开 sync + 权威对齐）。
- 全部 sync 路径（`syncLatestContentBounds` / `syncFromCurrentOwnerClient` / `onOwnerWindowPosChanged`
  等经由它们的）在区间内一律不写 overlay。


### 前提核实（hooks.c:576, 1462/1483, 5119/5228）

AltSnap 移动与缩放都在真正 start/end 给目标 `PostMessage(WM_ENTERSIZEMOVE/EXITSIZEMOVE)`（除非目标在
`SSizeMove` 黑名单，默认不在）→ 可用 ENTER/EXIT 界定缩放区间。

### 反推主窗口尺寸的换算

overlay 尺寸 ≈ 主窗口**客户区**尺寸（sync 就是把 overlay 贴到主窗口客户区）。故「主窗口外框目标尺寸 =
overlay 目标尺寸 + (主窗口外框 − 主窗口客户区) 的非客户区边距」。用 `GetWindowRect`−`GetClientRect` 求边距。

### 移动掉帧

移动每帧链路：overlay WINDOWPOSCHANGING → 转发 SetWindowPos(主窗口) → 主窗口 WINDOWPOSCHANGED → sync
SetWindowPos(overlay) + Compose 重排。每帧多次跨线程 SetWindowPos + 重排 → 掉帧。缓解：移动转发用
`SWP_NOSIZE|SWP_NOACTIVATE|SWP_NOZORDER` 已最小；sync 在拖动区间可合并/节流（实现时评估，不引入固定超时）。

## Decision v2（覆盖上文 Decision，标记 v1 否决段为 Superseded）

overlay `WM_WINDOWPOSCHANGING`（`guard.active` 放行）：
- 全屏 → `SWP_NOMOVE|SWP_NOSIZE` 钉住不转发。
- 窗口化 + **移动帧**（含 SWP_NOSIZE）→ 否决 overlay + 转发位移 delta 给主窗口。
- 窗口化 + **缩放帧**（改尺寸）→ **不否决 overlay**（放行其缩放）；反推主窗口外框尺寸并 SetWindowPos 主窗口；
  缩放区间（ENTER..EXIT）内**抑制 sync 对 overlay 的写**；EXIT 时恢复 sync 并权威归位。

## Decision v6（覆盖 Decision v3，标记 v3/v4/v5 的对称帧间 delta 与 extPrev 为 Superseded）

> 完整演进（v3→v6.3）记录在 ADR-0034，本节只摘要最终态与推翻 v3 的关键前提。

### 推翻 v3 的错误前提（决定性线索：缩放方向也判错）

v3-v5 都建立在「AltSnap 对 overlay 的缩放 delta 可信、只需正确转发」之上。实测反馈「光标在可见视频区右侧中间
却触发斜向缩放 + 缩放随时长巨额放大」证明**方向和幅度从源头就错**：overlay 真实 HWND 是**预分配大画布**
（显示器工作区尺寸，仅 `SetWindowRgn` 裁可见区，为绕开 Skiko 无法非 EDT 安全动态 resize surface 的崩溃而故意
固定，见 `overlay-resize-windows.md`）。AltSnap 缩放在拖动起点用 `GetWindowRect(overlay)` 读到整块大画布，按它
切 9 宫格判缩放边、按它算相对缩放量 → 光标落在大画布内部偏左上→斜向；幅度按大画布算→微小位移巨额缩放随时长
累积。故 v3 的「帧间 delta 平行驱动」再准也无效——AltSnap 在 `SetWindowPos` 之前已判错。

### 文档冲突处理（先报告再定方向）

初选「overlay 缩到视频区」= 每次缩放动态 resize Skiko surface = `overlay-resize-windows.md` 明令禁止的崩溃操作。
按项目「代码与文档冲突先报告」规则停下报告并重新拷问，最终定为「不改 overlay 真实尺寸，主窗口为锚、光标锚定
驱动缩放」。

### 最终决策（非对称，用户逐项拷问确认）

- **移动帧**（WINDOWPOS 未改尺寸）：AltSnap 绝对定位 `pt−offset`（与窗口 rect 无关，干净），否决 overlay 自身
  几何，`delta = AltSnap 目标 − overlay 当前旧 rect` 镜像驱动主窗口。
- **缩放帧**（WINDOWPOS 改尺寸）：不信 AltSnap 的 cx/cy，改用**光标屏幕坐标 vs 可见视频区 3×3 分区**判缩放边，
  首帧快照光标与主窗口起点，每帧用**光标相对起点位移 1:1** 驱动主窗口对应边；否决 overlay 自身几何（不触发
  Skiko 崩溃）。缩放帧内 `reglueOverlayToCurrentOwnerClient` 把 overlay 贴回主窗口当前客户区（只改位置+region，
  scene 尺寸不变），修复缩小时 overlay 溢出（v6.1）。
- **全屏抑制拦截器**（v6.2）：桌面全屏走独立 `FullscreenTransition`（canvas reparent 到桌面、overlay re-own 到
  canvas、叠 `FullscreenOverlaySubclass`），其铺满 overlay 的 SetWindowPos forward 给本 proc 会被误判为 AltSnap
  缩放并否决 → overlay 部分消失。修复：`onExternalOverlayFrame` 顶部 `if (disabled) return 0`（disabled 由全屏
  `onSyncDisable/onSyncEnable` 覆盖整个全屏会话）。
- **正常拖主窗口放行**（v6.3）：owner 改几何连带给 owned overlay 发寄生 `WM_WINDOWPOSCHANGING`，正常拖主窗口时
  被误判为 AltSnap → 冻结 sync → overlay 拖动中不跟随只在松手 sync。修复：顶部 `if (isDragging) return 0`
  （isDragging 由主窗口 `WM_ENTERSIZEMOVE/EXITSIZEMOVE` 覆盖正常拖动全程；AltSnap 直接拖 overlay 时主窗口不进
  sizemove 循环、isDragging=false，不误伤转发）。
- 保留：`OverlaySelfSyncGuard`（区分内外来源）、鼠标松开轮询关区间、全屏（去 WS_THICKFRAME）钉住。
- 废弃：v3 的对称「帧间 delta」与 v5 的 `extPrev` 影子态（缩放改光标锚定后不再需要）；v2 的反推非客户区边距。

