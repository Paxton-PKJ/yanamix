# ADR-0034: overlay 拖窗转移到主窗口——拦截 WM_WINDOWPOSCHANGING 并转发（取代无效的 WS_EX_TRANSPARENT）

- 状态：已接受（v6 修订 v3-v5 的错误前提：缩放帧改光标锚定，不信 AltSnap 按大画布算的 WINDOWPOS）
- 日期：2026-07-01
- 关联：ADR-0027（桌面 overlay 独立透明 HWND）、`docs/stages/changes/overlay-altsnap-passthrough-redirect.md`
- 研究来源：AltSnap 源码（`git clone https://github.com/RamonUnch/AltSnap`，临时研究）

## 背景

桌面播放器 overlay 是 owned（`GWL_HWNDPARENT` 指向主窗口）+ 透明 Compose 窗口，覆盖在主窗口（mpv
`--wid` 子窗口渲染视频）客户区之上。AltSnap 等拖窗工具用全局低级鼠标钩子实现「拖动 = 移动/缩放窗口」，
目标窗口选择为 `GetAncestor(WindowFromPoint(pt), GA_ROOT)`（hooks.c:5016/3104）。owned overlay 的 `GA_ROOT`
是它自己，故拖窗工具把 overlay 当目标。

## v1 方案的错误与更正（重要）

v1（已废弃）：按区域动态置 `WS_EX_TRANSPARENT`，期望 `WindowFromPoint` 穿透到主窗口。**实测无效。**

更正：`WS_EX_TRANSPARENT` **不改变 `WindowFromPoint` 的几何命中结果**——它只让**鼠标消息**在正常派发时
穿透。`WindowFromPoint` 只在窗口「隐藏 / 在 `SetWindowRgn` 区域外 / 经典 per-pixel-alpha 分层
（`UpdateLayeredWindow`）且该点 alpha=0」时才穿透。我们的 overlay 是 Compose/Skiko 的 **D3D +
DirectComposition** 窗口，透明靠 DWM 合成、非经典分层 → `WindowFromPoint` 无论有无 `WS_EX_TRANSPARENT`
都返回 overlay。这也是旧代码必须真正 `SW_HIDE` 的原因。

## 决策（v2）

**方案 A「拦截并转发」**：允许拖窗工具抓到 overlay，但在 overlay 的 `WM_WINDOWPOSCHANGING` 里拦截其
移动/缩放、**否决 overlay 自身几何改动**（写回 `WINDOWPOS.flags` 加 `SWP_NOMOVE|SWP_NOSIZE`），并把
增量**转发给主窗口**；主窗口移动/缩放触发既有 sync，把 overlay 贴回主窗口客户区。

AltSnap apply 方式（源码确认）：钩子内 `SetWindowPos(hwnd, NULL, x, y, w, h, flag)`（hooks.c:1474），
不发 WM_MOVING/WM_SIZING，故拦截点是 `WM_WINDOWPOSCHANGING`（每次 SetWindowPos 都发）。

### 关键子决策（拷问确认）

- **区分内外来源 = 自发标志 guard**（`OverlaySelfSyncGuard`）：sync 对 overlay 的每次 `SetWindowPos`
  包在 `withSelfSync{}` 内；overlay WndProc 的拦截仅当 `guard.active==false` 才认定为外部来源、才转发。
  避免把自己的每帧同步误判为外部拖动而反推主窗口 → 回环抖动。AltSnap 在独立进程，其 SetWindowPos 时
  guard 必为 false，故可靠。无时间阈值。
- **移动与缩放统一策略**：窗口化下都「否决 overlay（`SWP_NOMOVE|SWP_NOSIZE`）+ 只把 delta 转发主窗口 +
  sync 归位」。overlay 位置只由 sync 决定（单一数据源，永不脱节）；主窗口最小尺寸/clamp 约束天然生效；
  单一路径、回环面最小。跟手代价：overlay 晚一帧归位，异步移动下肉眼基本无感。
- **全屏钉住**：全屏（主窗口去 `WS_THICKFRAME`，`ownerWindowHasResizableFrame` 判据）时对外部来源加
  `SWP_NOMOVE|SWP_NOSIZE` 否决、不转发，overlay 钉在全屏位置，不被拖走。
- **避免坐标 runaway/累加**：delta 用「WINDOWPOS 新值 − overlay 当前 rect（GetWindowRect）」快照计算。
  overlay 被否决后不动，AltSnap 每帧目标基于固定基准，delta 稳定不漂。

## 实现要点

- `OverlayWindowProc`：`WM_WINDOWPOSCHANGING` → 若 `guard.active` 放行；否则读 `WindowPos`（自定义 JNA
  Structure，jna-platform 5.13 无内置）、`decideOverlayExternalPos(...)` 得决策、写回 flags 否决、
  `forwardToOwner(dx,dy,dw,dh)`。保留 `WM_NCHITTEST` 的 HTCLIENT/HTTRANSPARENT 几何（应用内鼠标穿透，正交）。
- `decideOverlayExternalPos`：纯函数，全屏→钉住不转发；窗口化→否决 + 算 move/resize delta。单测覆盖。
- `PlayerOverlayWindowSync.forwardExternalDragToOwner`：在主窗口当前 rect 上施加 delta 后 `SetWindowPos`。
- `syncOverlayBounds` 的 overlay `SetWindowPos` 包在 `selfSyncGuard.withSelfSync{}` 内。
- 删除 v1 的 `applyClickThrough` / `WS_EX_TRANSPARENT` 切换及相关常量。

## v2 修订：缩放失步修复（实测反馈）

v2 初版对**移动和缩放都**用「否决 overlay + 转发 delta」。实测：移动可用，但**缩放抖动/巨额/反向**、
**移动掉帧**。

### 根因（AltSnap 源码二次核查 hooks.c:2295-2360）

- 移动**绝对定位**（`pt - state.offset`，offset 拖动起点固定，不读窗口 rect）→ 抗「否决」，delta 干净。
- 缩放**相对 + 每帧回读窗口 rect**（`wndwidth = pt.x - wnd.left + offset`，`wnd`=每帧 GetWindowRect(overlay)），
  且帧末把内部 `wnd` 更新成「我以为生效的新尺寸」，**假设自己的设值已生效**。
- 我们对缩放帧加 `SWP_NOSIZE` 否决 overlay，但又要 overlay 经 sync 跟随主窗口缩放 → overlay 真实 rect 在
  「否决(不变)」与「sync(变)」间跨帧跳变 → AltSnap 每帧读到的 `wnd` 忽大忽小 → 目标忽大忽小/符号翻转。
  **根因＝AltSnap 内部状态假设 与「否决 + 异步 sync」的三方失步（非简单累加）。**

### 决策（非对称，用户逐项拷问确认）

移动与缩放对 AltSnap 是两套数学，无法用同一「否决」模型（详见 change proposal 第二轮 Q4）：

- **移动帧**（WINDOWPOS 未改尺寸）：维持「否决 overlay(SWP_NOMOVE|SWP_NOSIZE) + 转发位移 delta 给主窗口」。
- **缩放帧**（WINDOWPOS 改尺寸，cx/cy 变）：**不否决 overlay**（放行其真实缩放，AltSnap 面对真实响应缩放的
  窗口、自读逻辑自洽）；读 overlay 目标尺寸**反推主窗口外框尺寸**（`overlay 目标 + 非客户区边距`）并设主窗口；
  **缩放区间内抑制 sync 对 overlay 的写**（防 sync 与 AltSnap 争 overlay）；`WM_EXITSIZEMOVE` 恢复 sync 并
  权威归位（overlay=主窗口客户区）。
- **缩放：overlay 做主、主窗口反向跟随；移动：主窗口做主、overlay 跟随**（非对称）。
- 每帧用「WINDOWPOS 是否改尺寸」区分移动/缩放帧；`WM_ENTERSIZEMOVE`/`WM_EXITSIZEMOVE` 界定缩放抑制区间
  （AltSnap 拖动起止对目标 PostMessage 这两消息，hooks.c:576/1462/1483）。

### 实现（v2 修订）

- `OverlayExternalPos.kt`：`decideOverlayExternalPos` 返回 `mode`(Pin/ForwardMove/ForwardResize)；缩放帧
  `addFlags=0`（不否决）+ `overlayTargetW/H`。
- `WindowProc.kt`：按 mode 分派——移动转发 delta、缩放转发 overlay 目标尺寸、Pin 不动；`WM_ENTERSIZEMOVE`/
  `WM_EXITSIZEMOVE` 调 `onExternalResizeBegin/End`。
- `PlayerOverlayWindowSync`：`forwardMoveToOwner(dx,dy)` / `forwardResizeToOwner(overlayW,overlayH)`（反推
  主窗口外框）/ `externalResizeActive` 抑制两条 sync 写路径 / `onExternalResizeEnd` 权威归位。

## 影响

- 模块：`shared/video-player/video-player-ui`（desktop）：`platform/WindowProc.kt`、
  `platform/OverlaySelfSyncGuard.kt`（guard + `WindowPos` 结构）、`platform/OverlayExternalPos.kt`
  （决策纯函数，v2 加 mode）、`DesktopPlayerOverlayWindow.kt`（sync 加 guard/转发/缩放抑制、包裹
  SetWindowPos、setup 接线）、`platform/User32Ext.kt`（移除 v1 的 WS_EX_LAYERED/TRANSPARENT 常量）。
- 测试：`DesktopPlayerOverlayGeometryTest` 用 `decideOverlayExternalPos` 覆盖移动转发/缩放不否决报目标尺寸/
  带 size 标志但尺寸未变按移动/全屏钉住 + hit-test 分类。
- 行为：外部拖窗对 overlay 的移动/缩放转移到主窗口（移动否决转发、缩放放行反推）；全屏钉住。无按键检测、
  无隐藏、无固定超时。

## 待真机验证（follow-up）

- [ ] AltSnap 窗口化：拖 overlay → 主窗口移动、overlay 跟随、不掉帧；缩放 → 主窗口缩放、overlay 跟随，
      **无抖动/巨额/反向**，撞主窗口最小尺寸不脱节。
- [ ] 全屏：AltSnap 拖/缩无效、overlay 不飞走。
- [ ] 纯鼠标（不按修饰键）拖窗工具同样生效。
- [ ] 多显示器/混合 DPI 正确。

## v3 修订：区间冻结 sync + 帧间 delta 平行驱动（v2 实测更严重，整体推翻 v2）

v2 修订（缩放放行 overlay + 反推主窗口尺寸 + `externalResizeActive` 抑制 sync）实测**更糟**：巨额缩放、
不可控抖动、操作后脱同步、不跟随意图。

### v2 失败根因（我方案的正反馈环 + 脆弱假设）

1. 反推链路仍回写 overlay：`forwardResizeToOwner` 设主窗口 → `onOwnerWindowPosChanged` →
   `syncFromCurrentOwnerClient` 把 overlay 设回主窗口客户区。抑制标志靠 overlay 异步 `WM_ENTERSIZEMOVE` 才
   置上，**首帧反推时标志未置** → sync 照样回写 → 正反馈环。
2. 非客户区边距反推不精确（边距/DPI/时序错位）→ overlay 与 AltSnap 期望尺寸不一致 → AltSnap 下帧基于错值
   再算 → 巨额/抖动/反向。
3. `WM_EXITSIZEMOVE`（异步 PostMessage）丢失 → 抑制标志永久 true → sync 永久停摆 → 脱同步。

### v3 决策（用户提出并逐项确认）

「操作 overlay 缩放/移动时同步把参数传给主窗口，此时不做两窗口 sync，拖动结束后再 sync。」——反馈环根源＝
「转发→主窗口变→sync 回写 overlay→AltSnap 下帧读到被回写的 overlay」，**只要拖动全程 sync 全关，环就断**。

- **区分正常系统操作 vs AltSnap（用户追问）**：天然分流。overlay 无边框/无标题/owned/NOACTIVATE，用户/系统
  无途径直接移/缩它（无标题栏、无缩放边框、`WM_NCHITTEST` 从不返回 HTCAPTION/HTxxx）。用户正常拖**主窗口** →
  `MainWindowProc` → 现有 sync 跟随，不触发 overlay 外部拦截；AltSnap 直接操作 **overlay** →
  `OverlayWindowProc` 的 `!guard.active` 几何帧 = 外部工具，无歧义。
- **区间界定（取代脆弱的 ENTER/EXIT 消息）**：**开始** = overlay 首个 `!guard.active` 外部几何帧 → 冻结全部
  sync + 快照 overlay 上一帧 rect + 启动鼠标松开轮询；**结束** = 鼠标键松开（`GetAsyncKeyState`，物理真值，
  不依赖 AltSnap 消息，天然自愈——消息丢失也不会永久停摆）→ 停轮询 + 重开 sync + 权威对齐。
- **区间内平行驱动主窗口**：sync 全关；overlay 由 AltSnap 放行、真实变化；每帧 `delta = overlay 新 rect −
  上一帧 rect`（位置+尺寸），`SetWindowPos(主窗口 + delta)`，更新上一帧 rect。移动缩放**统一用帧间 delta**，
  **不再反推非客户区边距、不再区分 move/resize 帧、不再否决 overlay**（全屏除外，仍钉住）。
- 无反馈：sync 关，主窗口变化不回写 overlay、overlay 变化不被覆盖；主窗口不参与 AltSnap 读取回路，AltSnap
  永远读到自己设的 overlay rect。区间内两窗口因各自 min-size 可能微漂移，**结束 sync 权威对齐一次性消除**。

### v3 实现

- `OverlayExternalPos.kt`：`computeOverlayExternalDelta`（帧间 delta；全屏→pin）替代 v2 的
  `decideOverlayExternalPos`。
- `WindowProc.kt`：`OverlayWindowProc` 参数收敛为单个 `onExternalOverlayFrame(newX,newY,newW,newH,hasMove,
  hasSize)->Int`（返回 addFlags：pin 否决 / 0 放行），删 v2 的 ENTER/EXIT 处理与多回调。
- `PlayerOverlayWindowSync`：`onExternalOverlayFrame`（首帧开区间+冻结 sync+快照、每帧算 delta 驱动主窗口+
  更新上一帧、pin 返回否决）、`externalDragActive` 冻结两条 sync 写路径、鼠标松开 Swing `Timer`
  （`EXTERNAL_DRAG_POLL_INTERVAL_MS=16`，仅区间内跑）+ `endExternalDrag` 重开 sync 对齐、`close()` 停 timer。
- `isAnyMouseButtonDown`（GetAsyncKeyState L/R/M）。删 v2 的 `forwardMoveToOwner`/`forwardResizeToOwner`/
  `onExternalResizeBegin/End`/`externalResizeActive`。
- 测试：`computeOverlayExternalDelta` 覆盖移动帧间 delta/缩放帧间 delta（含尺寸分量）/无变化零 delta/全屏 pin。

### v3 待真机验证（覆盖上文 follow-up）

- [ ] 缩放：无抖动/巨额/反向，overlay 与主窗口同步缩放；结束后对齐、不脱同步。
- [ ] 移动：不掉帧、跟手、跟随意图。
- [ ] 鼠标松开即结束区间（EXIT 消息丢失也自愈，不永久停摆）。
- [ ] 用户正常拖主窗口边缘/标题栏不受影响；全屏钉住；多显示器/DPI。

## v4 修订：掐断 owner→owned 连带触发的寄生帧（v3 实测残留抖动/掉帧）

v3 实测：不可控随机缩放消失（方向对了），但残留**移动掉帧**、**缩放小范围抖动**。用户直觉「sync 屏蔽没生效」。

### 根因（非 sync 屏蔽漏，而是 owner→owned 寄生帧）

排查确认所有写 overlay 的路径（`syncBounds`/`syncLatestContentBounds`/`syncFromCurrentOwnerClient`/
`scheduleSync`/`onOwnerWindowPosChanged`）都汇入被 `externalDragActive` 冻结的两个入口，**屏蔽本身完整**。

真正根因：区间内 `onExternalOverlayFrame`（overlay WndProc 的 AWT-Windows 原生线程）每帧对**主窗口**
`SetWindowPos`。主窗口是 overlay 的 **owner**；Win32 改 owner 几何时，系统会**同步（同线程同栈）**给 owned
overlay 连带发 `WM_WINDOWPOSCHANGING`。该连带帧 `!guard.active`，于是**递归重入** `onExternalOverlayFrame`，
被误判为「AltSnap 又一帧」，算出**寄生 delta** 再驱动主窗口 → 次级反馈 → 缩放小范围抖动；每帧双倍
SetWindowPos + 寄生重入 → 移动掉帧。

### 决策与实现

区间内驱动主窗口的 `SetWindowPos` 用 `selfSyncGuard.withSelfSync { }` 包裹。`SetWindowPos` 同步派发，
`withSelfSync` 区间覆盖到那次连带消息；连带帧在 WndProc 层 `if (selfSyncGuard.active) return` 直接放行
（overlay 自然跟随 owner 移动——正是区间内两窗口同步所需），不再算寄生 delta。移动与缩放同一处包裹，一并
消除掉帧与抖动。

### 已知次要隐患（记录，未处理）

`OverlaySelfSyncGuard.depth++/--` 非原子（`@Volatile` 仅保证可见性）。本次主路径是**同线程递归重入**，安全；
理论上 WndProc 原生线程与 EDT sync 并发 `enter/exit` 可致计数错乱使 guard 卡非零（外部拦截失效）。区间极短、
sync 已被 `externalDragActive` 挡在更外层，实际并发窗口极小；若真机复现再改原子计数或线程约束。

### v4 待真机验证

- [ ] 移动不再掉帧、流畅跟手。
- [ ] 缩放小范围抖动消除。
- [ ] 仍无不可控随机缩放；结束后对齐、不脱同步。

## v6 修订：缩放帧改「光标锚定」——v3-v5 全部建立在错误前提上（缩放彻底重做）

v5 实测残留：**缩放随时长放大**（微小鼠标位移→巨额缩放）、且**斜向误触发**（光标在可见视频右侧中间却触发斜向
缩放）。用户提供的这条「方向也判错」的新线索是决定性的——它证明问题不在 delta 数学（v3/v4/v5 一直在改这里），
而在更上游：**AltSnap 对 overlay 的缩放从一开始就基于错误的窗口矩形判方向和幅度。**

### 根因（v3-v5 共同的错误前提）

overlay 的**真实 HWND 是一块预分配大画布**：`left/top` 锚定可见视频区左上，但 `width/height` = 最大显示器
尺寸（如 2560×1440），只用 `SetWindowRgn` 把**看得见的部分**裁到视频区（见 `overlay-resize-windows.md`
2026-06-25 系列：故意固定大画布尺寸，绕开 Compose/Skiko 在 Win32 无法非 EDT 安全动态 resize surface 的崩溃
缺陷——`Direct3DRedrawer.changeSize` 会破坏 D3D device 生命周期，已被明令禁止重启用）。

AltSnap 缩放（hooks.c:2295-2360）在拖动起点用 `GetWindowRect(overlay)` 读到**整块大画布**，把光标切 9 宫格
判缩放边、并按大画布尺寸算相对缩放量：

- 光标在「可见视频右侧中间」相对**大画布**其实落在内部偏左上 → 判成角落 → **斜向缩放**。
- 缩放幅度相对大画布算 → 可见视频区越小于画布，**微小鼠标位移→巨额缩放**比例越夸张，且随拖动持续累积。

v3-v5 无论怎么改 delta 转发都无效，因为 AltSnap 在调用 `SetWindowPos` **之前**就已基于错误 rect 判错了方向和
幅度；我们转发的是已经错了的 WINDOWPOS。

### v6 决策（用户逐项拷问确认；先报文档冲突再定方向）

- **不改 overlay 真实尺寸**：缩到视频区 = 要求每次缩放动态 resize Skiko surface = 那个会崩溃、被
  `overlay-resize-windows.md` 明令禁止的操作。故大画布 + `SetWindowRgn` 保持不变。
- **缩放与移动非对称，只外科式改缩放**：
  - **移动帧**（WINDOWPOS 未改尺寸）：AltSnap 用绝对定位 `pt − offset`（与窗口 rect 无关，干净），**维持 v5
    路径**——delta = AltSnap 目标位置 − overlay 当前旧 rect，镜像驱动主窗口。
  - **缩放帧**（WINDOWPOS 改尺寸）：**不信 AltSnap 的 cx/cy**。改用**光标屏幕坐标 vs 可见视频区 3×3 分区**
    自判缩放边（左 1/3 拉左、右 1/3 拉右、中段不缩，纵向同理；角落得两条边，正中无缩放意图），首帧快照光标
    与主窗口起点；之后每帧用**光标相对起点位移 1:1** 驱动主窗口对应边（左/上边挪原点并反向改宽高，右/下边只
    改宽高）。**否决 overlay 自身几何**（返回 `SWP_NOMOVE|SWP_NOSIZE`，overlay 不动、不触发 Skiko 崩溃），靠
    区间结束 sync 权威归位。
- **一举解决两症状**：边由可见区判定→不再斜向误触发；光标 1:1 位移→不再按画布比例放大、不随时长累积。
- 区间开关/鼠标松开轮询/guard 包裹 owner SetWindowPos 沿用 v3/v4（缩放帧的 owner SetWindowPos 同样包 guard，
  放行 owned 连带帧）。

### v6 实现

- `OverlayExternalPos.kt`：新增纯函数 `classifyOverlayResizeEdges`（光标 vs 可见视频区 3×3→`OverlayResizeEdges`）
  与 `computeOwnerResizeRect`（按边 + 光标位移算主窗口新外框→`OwnerResizeRect`）。`computeOverlayExternalDelta`
  保留给移动帧。
- `PlayerOverlayWindowSync.onExternalOverlayFrame`：`fullscreen`→钉住；`hasSize`→`handleExternalResizeFrame()`
  + 返回否决位；否则移动帧走既有 delta 路径。新增 `handleExternalResizeFrame`（`GetCursorPos` + 首帧锁边快照
  + 每帧光标位移驱动主窗口，`SetWindowPos` 包 guard）与缩放会话字段（边 + 光标起点 + 主窗口起点）。
  `endExternalDrag` 复位 `resizeSessionActive`。
- 测试：`classifyOverlayResizeEdges` 覆盖右边中段/角落两轴/正中空集；`computeOwnerResizeRect` 覆盖右边 1:1/
  左上挪原点反向。移动帧既有测试不变。

### v6 待真机验证

- [ ] 缩放：光标在可见视频右侧中间只拉右边（不再斜向）；微小位移只产生微小缩放（不再随时长巨额放大）。
- [ ] 缩放各边/角方向正确、跟手；结束后 overlay 与主窗口对齐、不脱同步。
- [ ] 移动仍可用（未改）。
- [ ] 全屏钉住；多显示器/DPI。

### v6.1 补丁：缩放帧内主动重贴 overlay（修复偶发溢出）

v6 实测缩放/移动基本可用，但**缩放时 overlay 偶发溢出主窗口、随后 sync 才归位**。根因：缩放帧否决了 overlay
自身几何（`SWP_NOMOVE|SWP_NOSIZE`），且所有 sync 路径在 `externalDragActive` 时早退——于是缩小主窗口时
overlay 冻结在旧尺寸/旧位置，直到鼠标松开 `endExternalDrag` 才归位，中间帧溢出可见。

修复：缩放帧驱动主窗口后，立即 `reglueOverlayToCurrentOwnerClient()` 把 overlay 重贴到主窗口**当前**客户区
（读 `GetClientRect(owner)` 得新尺寸→`playerOverlayBoundsInOwnerClient`→复用 `syncOverlayBounds`）。overlay 始终
预分配大画布尺寸，重贴只更新**位置 + window region**（Compose scene 尺寸恒为预分配值、不变），**不触发 Skiko
动态 resize 崩溃路径**。overlay 是 owned 窗，重贴不改 owner→无回环；其 `SetWindowPos` 已包 guard。只在缩放帧
重贴（移动帧 overlay 自身放行、无需），不改 `externalDragActive` 对其他 sync 路径的冻结。

### v6.2 补丁：全屏期间抑制外部拦截器（修复全屏 overlay 部分消失）

现象：全屏后 overlay 部分消失。**注意 v6.1 之前一版误判为「预分配画布用 rcWork 偏矮」并改 rcMonitor——无效，
已回退**：桌面全屏根本不走 sync/预分配画布路径。

根因：桌面全屏由**独立**的 `fullscreen/FullscreenTransition` 处理——把 mpv `--wid` canvas reparent 到桌面
（WS_CHILD→WS_POPUP）、overlay re-own 到 canvas，并在 canvas/overlay 上各叠一层 `Fullscreen*Subclass`（本
`OverlayWindowProc` 成为 overlay 子类的 `originalProc`）。进入全屏时该转换用 `SetWindowPos(overlay, 显示器 rect)`
（不含 NOMOVE/NOSIZE）把 overlay 铺满，并把「我方帧」forward 给本 proc（`Win32WindowSubclass.kt` overlay 子类
`ourPositionChangeInProgress` 分支）。此时本 `OverlayWindowProc.handleWindowPosChanging` 收到 `!guard.active` 且
`hasMove&&hasSize` 的帧 → **误判为 AltSnap 缩放** → 跑 `handleExternalResizeFrame()` 并返回 `SWP_NOMOVE|SWP_NOSIZE`
**否决全屏定位** → overlay 尺寸错乱、部分消失。且 v6 的 `fullscreen` 判据读**主窗口** WS_THICKFRAME，而
canvas-reparent 全屏下主窗口仍保留该样式 → 连「全屏钉住」也误判成窗口化拖动、不生效。即 AltSnap 拦截器与全屏
转换互斗。

修复：`onExternalOverlayFrame` 顶部 `if (disabled) return 0`。`disabled` 由全屏进入 `onSyncDisable()`→`sync.disable()`
置位、退出 `onSyncEnable()` 清除，与 `onExternalOverlayFrame` 同属一个 `PlayerOverlayWindowSync` 实例，覆盖整个
全屏会话——全屏全程本拦截器不介入，全屏转换的 SetWindowPos 正常生效。复用现有生命周期信号，无新增状态、无新增
限制。

### v6.3 补丁：正常拖主窗口时放行 owner 连带寄生帧（修复 overlay 拖动中不跟随）

现象：**不使用 AltSnap、正常拖主窗口移动**时，overlay 拖动中不跟随，只在松手后才 sync（回归）。

根因：主窗口是 overlay 的 owner。Win32 改 owner 几何会**同步连带**给 owned overlay 发 `WM_WINDOWPOSCHANGING`
（寄生帧）。用户正常拖主窗口时，这些寄生帧 `!guard.active`（不是本应用 sync 的 SetWindowPos），被
`onExternalOverlayFrame` **误判为「AltSnap 拖 overlay」** → 置 `externalDragActive=true` → 冻结全部 sync →
`MainWindowProc`→`onOwnerWindowPosChanged`→`syncFromCurrentOwnerClient` 的正常跟随被挡 → overlay 拖动中静止，
直到鼠标松开 `endExternalDrag` 才 sync。v4 的 guard 只覆盖「**本应用**驱动主窗口」产生的寄生帧，未覆盖「**用户
正常拖主窗口**」产生的寄生帧——此前未测正常拖动故未暴露。

修复：`onExternalOverlayFrame` 顶部 `if (isDragging) return 0`。`isDragging` 由主窗口 `WM_ENTERSIZEMOVE`（在寄生
帧之前触发）置位、`WM_EXITSIZEMOVE` 清除，恰好覆盖「用户正常拖主窗口」全程；放行让既有 sync 正常跟随。AltSnap
直接拖 overlay 时主窗口不进 sizemove 模态循环、`isDragging=false`，不受影响，故不误伤 AltSnap 转发。复用现有
状态，无新增字段/限制。
