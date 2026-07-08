# Fix Report：播放器倍速调节控件（overlay 左中常驻列 + 0.25 档垂直轮盘）

- 日期：2026-07-08
- 关联：Stage 6；引用 ADR-0037（触摸手势）/ ADR-0038（长按加速）
- 变更类型：中变更（新增 overlay 常驻控件 + 后端 SpeedChanged 事件回传 + 弹幕时钟随倍速同步修复）

## 背景

用户要求为播放器加入倍速调节功能，放在 overlay 左中部：由上到下为「加速按钮 / 当前倍速值 / 减速按钮」；点击当前倍速值将该列展开为按 0.25 步进的垂直轮盘，通过滑动窗口（中心档吸附）选择倍速。经 `/grilling` 形成 12 项共识（Q1–Q12），要点如下：

- Q1：补齐后端 `SpeedChanged` 回传（引擎变速后要能把真实倍率回抛到 UI 状态）。
- Q2：范围 0.25×–4.0×。
- Q3：即时下发；展开轮盘允许遮盖 +/- 按钮；+/- 按 **0.1×** 步进（非 0.25×）。
- Q4：展开轮盘吸附到最近的 0.25 档。
- Q5：会话内保持，不持久化，不按分集重置。
- Q6：收起态跟随控件自动隐藏；展开态暂停自动隐藏直到收起。
- Q7：三种折叠方式——点中心档 + 点外部 + 返回键；展开态点外部消费用于折叠。
- Q8：数值格式取最少小数位，至少 1 位小数，去尾零，1.0× 保留 1 位。
- Q9：长按加速改为**相对**——基准倍率 × 配置倍率，上限 4.0，HUD 显示绝对倍率；基准 1.0× 时零回归。
- Q10：遥控 B 方案——收起态 3 元素可达，展开态方向键滚一档，OK/返回折叠。
- Q11：三个圆角矩形按钮，半透明深色底 + `cornerRadiusS`，底透明度 ~0.35 作具名可调常量（否则无底衬在视频画面上不明显）。
- Q12：能力门控 A——引擎不支持变速时整列隐藏。

## 实现要点

### 后端 SpeedChanged 回传（Q1）

引擎变速后要把真实倍率回抛给 UI，链路补齐如下：

- **common 事件类型**：`MpvEngine.kt` 新增 `data class Speed(val speed: PlaybackSpeed) : MpvEngineEvent`；`MpvEventAdapter` 新增 `is MpvEngineEvent.Speed -> emit(PlayerEvent.SpeedChanged(event.speed))`。
- **两端 observe**：`WindowsMpvEngine`（desktopMain）与 `AndroidMpvEngine`（androidMain）各新增 `ObservedProperty("speed", FormatDouble)`（沿用递增 userdata 编号约定），并在 `propertyEvent` 增 `"speed"` 分支，把 double 值包成 `PlaybackSpeed` 发出。
- **rate ≤ 0 守卫**：`PlaybackSpeed` 的 `init` 要求 `rate > 0f`，故两端 `"speed"` 分支对 `rate <= 0.0` 的异常值记日志并跳过（Windows 走 `logBackend`，Android 走 `Log.w`），不构造非法 `PlaybackSpeed`。**该守卫非防御兜底**：它对应 `PlaybackSpeed` 契约的客观前置条件（构造非法值会抛异常中断事件循环），且只在 mpv 上报异常值这一真实边界触发，不改正常成功路径。

### UI 常驻控件（Q11 / Q2 / Q3 / Q4 / Q8）

`PlayerOverlayContent` 新增 `PlayerSpeedColumn`，挂在 `CenterStart`：

- **收起态**（`PlaybackSpeedCollapsedColumn`）：竖排三段圆角矩形（`SpeedRectButton`）——加速（+0.1×，触顶 `< MaxPercent` 禁用）/ 数值（点击展开）/ 减速（−0.1×，触底 `> MinPercent` 禁用）。每个按钮半透明深色底（`PlaybackSpeedButtonBackgroundAlpha = 0.35f` 具名常量，Q11）+ `cornerRadiusS`。
- **展开态**（`PlaybackSpeedWheel`）：`LazyColumn` + `rememberSnapFlingBehavior` 的 0.25 档垂直轮盘，中心行为选中档；上下各留 `(visibleTicks/2)` 档 `contentPadding` 使首/末档能滚到中心；中心档随 `snapshotFlow { centeredIndex }` 变化即时下发（Q3），`drop(1)` 跳过初始定位的冗余首值；展开瞬间无动画 `scrollToItem` 定位到当前倍率最近的 0.25 档（Q4）。
- **数值格式**（`formatPlaybackSpeedPercent`，Q8）：以「百分之一倍」整数存储避免 Float 漂移；格式取最少小数位、至少 1 位、去尾零。
- **步进差异**（Q3）：收起 +/- 按 `ButtonStepPercent=10`（0.1×）以原始 `rawPercent` 为准（不吸附 0.25，能如实显示 1.1×/1.35× 等中间档）；展开轮盘按 `TickStepPercent=25`（0.25×）。

### 折叠（Q7，已落地两种）

- **点中心档**：轮盘中心行点击 → `onCenterTickTapped` → 收起。
- **点外部**：展开时铺一层全屏透明 `scrim` Box（z 序在列之下），`detectTapGestures` 捕获列外点击 → 收起。
- **返回键**：**未落地**（见下「未完成项」）。

### 自动隐藏联动（Q6）

`speedWheelExpanded` 状态接入自动隐藏判定（`state == Playing && !menuExpanded && !speedWheelExpanded` 才计时淡出）与 Touch 手势门（展开时手势层让位）：收起态跟随控件自动隐藏；展开态暂停自动隐藏直到收起。

### 长按加速改为相对（Q9）

长按加速的 boost 从「绝对固定倍率」改为「基准倍率 × 配置倍率」：`longPressBoostedSpeed(baseRate, multiplier)` = `(baseRate * multiplier).coerceAtMost(MaxPercent/100f)`；`onLongPressStart/Adjust` 用 `currentSpeedState.value.rate` 作基准算出绝对倍率，HUD 显示该绝对值。基准 1.0× 时行为与原「绝对倍率」一致（零回归）。

### 能力门控（Q12）

`onSpeedSelected` 在 `VideoPlayerUi` 调用点按 `capabilities.supportsPlaybackSpeedChange` 决定为回调或 null；`PlayerOverlayContent` 中 `onSpeedSelected == null` 时整列不渲染。

### 状态接线（expect/actual 参数链）

`currentSpeed` / `onSpeedSelected` 经 `PlatformPlayerSurfaceContent`（expect/actual）参数链一路透传：`VideoPlayerUi` → `Android/DesktopPlayerSurfaceContent` → `DesktopPlayerOverlayWindow` → `PlayerOverlayContent`。`VideoPlayerUi` 在 `SpeedChanged` 事件（且非长按 boost 期）时同步 `currentSpeed` 状态。

### 弹幕时钟随倍速同步（顺带修复的既有 bug）

`PlayerDanmakuEffect` 原先 `syncPosition(positionMs, speed = 1.0f)` 在每次 `PositionChanged` 用硬编码 `1.0f` 覆盖了 `updateSpeed(rate)` 写入的倍率（二者都写 `DanmakuHostState.speed`）。修复：新增 `clockSpeed` 追踪变量，`SpeedChanged` 时更新 `clockSpeed` 并 `updateSpeed`，`syncPosition` 用 `speed = clockSpeed`，使弹幕滚动速度随播放倍速一致。

## 关于新增数值与常量（AGENTS 强制说明）

| 常量 | 值 | 依据 |
|---|---|---|
| `PlaybackSpeedMinPercent` / `MaxPercent` | 25 / 400 | 倍速范围 0.25×–4.0×，Q2 产品共识 |
| `PlaybackSpeedButtonStepPercent` | 10 | +/- 按钮 0.1× 步进，Q3 产品共识 |
| `PlaybackSpeedTickStepPercent` | 25 | 轮盘 0.25× 档，Q2/Q4 产品共识 |
| `PlaybackSpeedButtonBackgroundAlpha` | 0.35f | 按钮半透明底透明度，Q11 共识具名可调常量（无底衬在视频上不明显）|
| `PlaybackSpeedWheelVisibleTicks` | 5 | 轮盘可见档位数（奇数，中心档与收起态对齐）|
| `PlaybackSpeedWheelHighlightAlpha` | 0.18f | 中心高亮窗透明度（微弱高亮标示选中行）|
| `speed` ObservedProperty userdata | 6 | 沿用两端引擎 ObservedProperty 递增编号既有约定 |
| `rate <= 0.0` 跳过守卫 | — | 对应 `PlaybackSpeed` 契约前置条件（构造非法值会抛异常中断事件循环），仅 mpv 上报异常值时触发，不改成功路径；记日志暴露而非静默吞 |

以上均非「拍脑袋防御」：范围/步进/档位是产品共识（Q2/Q3/Q4），透明度是 Q11 明确要求的可调常量，userdata 编号沿用既有约定，rate 守卫对应 `PlaybackSpeed` 客观契约且暴露日志。

## 追加重构：三分区整体胶囊 + 收起↔展开过渡动画（grilling B 系列）

原实现收起态是三颗独立圆角矩形按钮（各自底衬 + 间隙），展开是另一颗独立轮盘 Box，二者硬切换（`if(expanded) Wheel else Column`）无过渡。本次按 grilling B 系列 15 项共识重构为**一颗连续胶囊**：

- **B-Q1/B-Q7 整体胶囊**：`PlayerSpeedColumn` 改为单个连续底衬 `Box`（`cornerRadiusL` 大圆角 + `PlaybackSpeedButtonBackgroundAlpha`），收起/展开内容共用同一底衬。原三颗按钮各自的 `cornerRadiusS` 底衬与 `spacingXS` 间隙移除。
- **B-Q2 分区示界**：收起态三等分区（加速/数值/减速，各 `weight(1f)`）之间夹两条 `HorizontalDivider`（`PlaybackSpeedDividerAlpha=0.12f` 低透明度），仅示可点边界不破坏整体感。分隔线属内容层，展开时随 Crossfade 一起淡出（B-Q11）。
- **B-Q3/B-Q4/B-Q5 高度伸展 + 内容 crossfade**：胶囊高度 `animateDpAsState` 在收起 `PlaybackSpeedCollapsedHeight`（=3×40dp=120dp）↔ 展开 `PlaybackSpeedExpandedHeight`（=5×40dp=200dp）间 `tween(260ms, FastOutSlowIn)` 伸展；内容用同时长 `Crossfade` 在三分区 ↔ 轮盘间交叉淡入淡出。轮盘比三区更高（200 vs 120），伸展制造动态感（B-Q3 用户明确要求）。
- **B-Q6 锚定对齐**：胶囊挂 `Alignment.CenterStart`，伸展时中点（数值/中心档）原地对齐。
- **B-Q9 过渡锁点击**：`transitioning`（高度未到目标即为真）时收起/展开内容 `interactive=false`，淡入淡出叠加期两套内容重叠，避免点击语义歧义。
- **B-Q10 过渡暂停自动隐藏**：`PlayerSpeedColumn` 经 `onTransitioningChange` 回传 `transitioning` 给宿主 `speedTransitioning` 状态，与 `speedWheelExpanded` 同口径接入自动隐藏 `LaunchedEffect` 门控，避免伸展动画中途被淡出打断。
- **B-Q13-C 轮盘无跳帧定位**：`PlaybackSpeedWheel` 由 `rememberLazyListState()` + `LaunchedEffect{scrollToItem}` 改为 `rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)`，首帧即落在当前档中心行，消除先渲染 0.25× 顶部再跳中心的跳帧；同时移除轮盘自身底衬 Box 与固定高度（改 `fillMaxSize` 填满胶囊），Crossfade 期间背景连续不闪。

### 本次新增常量（AGENTS 强制说明）

| 常量 | 值 | 依据 |
|---|---|---|
| `PlaybackSpeedCollapsedHeight` | `40dp×3=120dp` | 三等分区各一档行高，收起态总高，派生自既有 `PlaybackSpeedTickHeight` |
| `PlaybackSpeedExpandedHeight` | `40dp×5=200dp` | 轮盘可见档数×行高，展开态总高，派生自既有常量；比收起更高实现 B-Q3 动态伸展 |
| `PlaybackSpeedTransitionMillis` | 260 | 伸展 + crossfade 共用时长，对齐同模块选集抽屉 `EPISODE_DRAWER_SLIDE_MS=260`（同属 overlay 展开/收起类过渡），另立具名常量避免语义误导 |
| `PlaybackSpeedDividerAlpha` | 0.12f | 收起态三分区细分隔线透明度，B-Q2 明确要求低透明度仅示界，具名可调 |

以上均非「拍脑袋防御」：时长沿用同模块既有过渡约定（既有约定沿用），高度派生自既有行高常量（非新增魔数），分隔线透明度是 B-Q2 产品共识的可调常量。动画对所有 InputProfile（Touch/Pointer/Remote）一致生效，不改变任何成功路径与倍率下发逻辑。

## 验证

- **编译**：`video-player-ui` + `video-player-backend-mpv` + `feature:player` 三模块 desktop + Android 均 `BUILD SUCCESSFUL`（仅既有无关警告）。胶囊重构后 `video-player-ui` desktop + Android 复验 `BUILD SUCCESSFUL in 1m 1s`。
- **单测**：`video-player-ui` desktopTest 新增 `PlaybackSpeedFormatTest`（6 用例）覆盖 `formatPlaybackSpeedPercent`（整数/十分位/四分位）、`playbackSpeedToNearestTickPercent`（吸附/夹取）、`longPressBoostedSpeed`（相对基准 1.0/0.5、夹取 4.0）——全绿。

## 未完成项（记入 stage-follow-ups.md，需真机/交互验证）

- **Q7 返回键折叠**：返回键处理在项目里走 app-shell 的 `systemBackHandler` 槽位（LIFO），`video-player-ui` 的 commonMain 层无 `BackHandler`/按键处理基础设施。把该槽位下钻到 overlay 属中变更（影响导航流/模块边界），且需真机验证不破坏正常退出播放。当前已落地「点中心档 + 点外部」两种折叠方式。
- **Q10 遥控方向键**：overlay 层无任何 key-event/焦点处理代码（与 follow-up 中「选集抽屉 TV 焦点导航」同一现状——本阶段先做指针/触摸，DPAD 留待 TV 深化阶段）。遥控收起态 3 元素可达、展开态方向键滚档、OK/返回折叠需引入焦点基础设施并真机验证。
- **测试侧缺口**：`FakeMediaPlayer.setPlaybackSpeed` 不发 `SpeedChanged`，无法在纯 fake 环境端到端验证倍率回抛（真实回抛已在两端 mpv 引擎接通）。

## 追加调整：所有倍数值统一补足两位小数

用户要求「将所有倍数值的小数位都补充为两位」。原两处倍率文案小数位不统一：

- `formatPlaybackSpeedPercent`（常驻倍速控件档位文案）原为「最小小数、去尾零」：`100→"1.0×"`、`150→"1.5×"`、`400→"4.0×"`，仅四分位档才两位（`125→"1.25×"`）。
- `formatSpeedMultiplier`（长按加速 HUD 倍率文案）原为「保留一位小数」：`2.0→"2.0×"`、`2.34→"2.3×"`、`1.75→"1.8×"`（长按加速值 = 基准档 × 配置倍率，可能带百分位，一位小数会丢精度）。

本次统一为**四舍五入到百分位并补足两位小数**：

- `formatPlaybackSpeedPercent`：`100→"1.00×"`、`150→"1.50×"`、`400→"4.00×"`，四分位档 `125→"1.25×"` 等不变（百分位补零对齐两位，0.25 步进最多两位小数）。
- `formatSpeedMultiplier`：`2.0→"2.00×"`、`2.344→"2.34×"`、`1.75→"1.75×"`（不再退化到一位，保留百分位精度）。

均为纯格式函数改动，语言中立（纯数字/符号）无需本地化，不改任何倍率下发/量化逻辑与成功路径。同步更新单测：`PlaybackSpeedFormatTest`（common）`formatPadsWholeAndTenthToTwoDecimals` 与 `PlayerTouchGestureMathTest`（desktop）`formatSpeedMultiplier` 三条断言改为两位小数期望；四分位档断言不变。

**验证**：`video-player-ui` desktop + Android `compileKotlinDesktop` + `compileAndroidMain` + `desktopTest` 全绿（`BUILD SUCCESSFUL in 3m 39s`）。
