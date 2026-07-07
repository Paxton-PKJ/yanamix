# Fix Report: overlay「已装载 N 条弹幕」提示横幅

## 背景 / 需求

用户要求：当弹幕系统成功匹配到弹幕时，在 overlay 层加载第一条弹幕前，在 overlay 中渲染一条
「已装载 N 条弹幕」的特殊样式提示弹幕。

**需求修订（本次）**：该特殊弹幕的载入时机与正常弹幕一致（受弹幕时钟驱动、暂停/加载时一并冻结），
但入场时间要**明显领先于最早的一条弹幕**，且**同样从右边缘滑入**（不再是固定于顶部、按墙钟计时
到点消失的静态横幅）。

## 根因 / 现状

匹配成功后各路径（自动 `resolve`、手动绑定 `manualFetch`、手动选集 `onManualSelect`）都会
`danmakuState.repopulate(outcome.danmaku, 0L)` 把弹幕注入渲染层，但注入后没有任何一次性提示告知
用户「已成功装载多少条弹幕」。此前 overlay 仅有面板顶部的「当前弹幕：源 · 番名」静态信息，且需
用户主动打开面板才可见；播放画面上没有即时反馈。

## 改动

### 1. `shared/danmaku/danmaku-ui/DanmakuHostState.kt`

- 新增 `notice: String?`（快照状态）与 `noticeEntryTimeMs`（弹幕时钟入场时间，含 globalOffset）。
- `showNotice(text)`：上层匹配成功、`repopulate` 之后调用，文本已本地化。入场时间
  = 最早一条尚未入场弹幕的入场时间 − `NOTICE_LEAD_MS`（不早于当前位置，避免 pop-in 到屏幕中部），
  使其**明显领先于最早弹幕**；无后续弹幕时立即从当前位置（右边缘）滑入。
- `expireNotice()`：在 `tick` 内（`paused` 早退之后）调用，故与普通滚动弹幕**同受弹幕时钟驱动、
  暂停/加载时一并冻结**。以 `estimatedPositionMs` 相对 `noticeEntryTimeMs` 推导位移，仅当整条真正
  滚出左边缘（`x + 实测宽 < 0`）才清除（与滚动弹幕过期一致）。
  - 载入时机与正常弹幕一致：不再用独立墙钟。视频加载（弹幕时钟暂停）期间提示冻结在原位，随播放
    推进而滑入/滑出，符合「与正常弹幕一致的载入/滚动时机」。
- `repopulate` 末尾清空 `notice`：切集（Loading→repopulate 空）与 seek 都经此清除上一次残留；
  匹配成功路径由上层在 `repopulate` 之后另调 `showNotice` 覆盖，顺序保证本次提示不被清空吞掉。

### 2. `shared/danmaku/danmaku-ui/DanmakuHost.kt`

- 帧循环仅 `state.tick(frameTimeNanos)`（提示的推进/过期已并入 `tick` 内的 `expireNotice`，
  不再需要独立的 `tickNotice` 调用）。
- 新增 `DrawScope.drawNotice(...)`：在与弹幕同一 `scale(s)` 设计坐标系内绘制
  「半透明圆角底板 + 高亮青色描边文本、字号略大」的特殊样式横幅；水平位置随弹幕时钟以
  `rollingPxPerSec`（与弹幕**同速**）从右边缘匀速左移，垂直固定于顶部一段边距（不占轨道、允许与
  首行弹幕短暂交叠）；尚未到入场时间（`elapsed<0`）时不绘制。不受屏蔽词/密度/类型开关影响
  （与普通弹幕样式区分）。

### 3. `shared/feature/player/PlayerDanmakuEffect.kt`

- 新增 `showLoadedNotice(count)`：仅在 `count > 0` 时调用 `danmakuState.showNotice(...)`
  （count=0 即源命中但无弹幕内容，不构成「已装载」，不误导用户）。
- 三处匹配成功路径在 `repopulate` 之后调用 `showLoadedNotice(outcome.danmaku.size)`。
- 新增 `danmakuLoadedNoticeText(count)`：经 `localizedAppText` 本地化
  （简中「已装载 N 条弹幕」/ 英文「Loaded N danmaku」），遵守 AGENTS i18n 规则；danmaku-ui 不依赖
  i18n，故文案在 feature 层本地化后经 `showNotice` 注入（同 fontFamily 注入范式）。

**续播场景修正（本次追加）**：进入播放器即从续播位置 P 边加载边播放时，弹幕匹配是异步网络请求，
完成时刻播放器可能已推进到 P。原三处成功路径硬编码 `repopulate(outcome.danmaku, 0L)`，随后
`PositionChanged` 的 `syncPosition` 会把弹幕时钟跳到 P，提示横幅（锚定在 ~0）与首条弹幕立即被判定
滚出屏幕而清除、不再从右侧滑入。

- 第一步（记住真实位置）：新增 `lastKnownPositionMs`，由 `PositionChanged` / `SeekCompleted` 更新，
  `Loading`（切集）复位为 0；三处匹配成功路径改为按此位置 `repopulate`，使提示不被随后的
  `syncPosition` 判过期。

**续播「从右侧滑入」根因修正（本次核心）**：仅按位置 P 重排仍不够——`repopulate(P)` 内部
`resetNextIndex(P)` 把发射游标落在 `P − globalOffset − maxLifetimeMs()`（约 24s 回补窗口）处，
`emitNewDanmaku` 随即把 P 之前约 24s 内「本应在途」的历史弹幕**一次性全部发射**。这些弹幕的
`entryTimeMs < P`，渲染层按 `x = hostWidth − pxPerSec×(pos − entryTime)` 计算，落点散布在屏幕中段，
于是表现为「续播瞬间当前时间轴的全部弹幕铺满屏幕」，而非从右侧滑入。这是原 seek 语义（拖拽后展示
当前在途弹幕于屏幕中段）被复用到首次加载/续播路径导致的。

- `repopulate` / `resetNextIndex` 新增 `enterFromRightEdge` 形参（默认 false）：
  - `true`：游标落在「有效入场时间 ≥ 当前位置」的首条，**不回补** P 之前的历史窗口 → 只有尚未入场的
    弹幕会被发射，全部自右边缘 `elapsed=0` 滑入（`rawThreshold = positionMs − globalOffsetMs`）。
  - `false`（默认）：保留 `− maxLifetimeMs()` 回补窗口，seek 后仍在屏幕中段展示在途弹幕（拖拽语义不变）。
- 三处匹配成功路径（自动 / 手动绑定 / 手动选集）传 `enterFromRightEdge = true`：续播/首次加载时弹幕与
  提示均从右边缘滑入。
- `SeekCompleted` 保持默认 false（拖拽后展示当前在途弹幕于屏幕中段，语义不变）。
- `media == null` 与 `Loading` 两处 `repopulate(emptyList(), 0L)` 保持默认（清空场景，无内容可锚）。

## 新增参数说明（AGENTS「新增时长/系数」要求）

- **`NOTICE_LEAD_MS = 1000L`**（`DanmakuHostState`）：提示相对「最早一条弹幕」的领先量（弹幕时钟 ms）。
  - 触发条件/含义：提示入场时间 = 最早弹幕入场时间 − 此值（不早于当前位置）。
  - 目的：量化「明显领先于最早弹幕」需求——与后续弹幕同速时，提示恒定领先约 `pxPerSec×此值` 像素。
  - 影响范围：仅提示自身入场时机，**不影响**弹幕加载/播放/网络任何链路，非「无依据兜底」。
  - 可调性：常量集中在 companion object，后续可调；不改变任何成功路径。
  - 注意：不再有可见时长上限（`NOTICE_VISIBLE_MS` 已移除）。提示改为像滚动弹幕一样自然滚出左边缘后
    回收，无固定超时/兜底。
- 提示样式/字号系数（`NOTICE_FONT_SCALE` 等）：纯呈现参数，非链路阈值。

## 测试 / 验证

- `:shared:danmaku:danmaku-ui:desktopTest` 通过（28 tests，仅 1 项**既有**无关失败，见下）；
  `:shared:feature:player:compileKotlinDesktop` 编译通过（仅既有 deprecation 警告）。新增/改写的提示
  用例覆盖：
  - `showNotice_leadsEarliestUpcomingDanmaku`：入场时间 = 最早弹幕入场时间 − `NOTICE_LEAD_MS`。
  - `showNotice_noUpcoming_entersAtCurrentPosition`：无后续弹幕时从当前位置（右边缘）滑入。
  - `notice_expiresAfterScrollingOutLeftEdge`：随弹幕时钟推进，整条滚出左边缘后回收。
  - `notice_frozenWhilePaused`：暂停/加载期间弹幕时钟冻结，提示不推进、不回收。
  - `repopulate_clearsNotice`：切集/seek 经 `repopulate` 清除残留。
  - `repopulate_enterFromRightEdge_skipsBacklog`：`enterFromRightEdge=true` 时不回补 P 之前历史弹幕，
    只有尚未入场者从右边缘滑入（续播「从右侧加载」根因验证）。
- `:shared:feature:player:compileKotlinDesktop` 等 `desktop` 主源集编译通过（BUILD SUCCESSFUL）。
- 顺带修复 `DanmakuHostStateTest.kt` 的**既有**编译错误：`setHostSize` 在 commit 43080b8 增加
  `density` 形参后，该测试未同步更新（自 43080b8 起该测试源集一直无法编译）。补 `density = 1f`。

## 已知遗留（非本次改动引入）

- `DanmakuHostStateTest.rolling_danmaku_entersOnDifferentTracks` 断言两条同 playTime 滚动弹幕分到
  不同轨道，但错峰（`ROLLING_ENTRY_JITTER_MS`，780fa38 引入）使两条有效入场时间差可能超过轨道
  blocking 窗口（本例约 600ms），第二条复用已清空的轨道 0 → 与第一条同轨，断言失败。该测试自
  43080b8 起即无法编译、从未运行，属**既有**问题，与本次提示横幅改动无关。已记入
  `docs/stage-follow-ups.md`。
