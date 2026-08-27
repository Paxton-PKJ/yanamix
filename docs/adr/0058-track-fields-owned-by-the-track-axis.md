# ADR-0058: 选轨字段归选轨轴所有，加载轴不得抹平

## Status

Accepted（用户 2026-08-26 报告症状、逐条确认预期行为后批准；手动刷新口径由用户选定选项 A）

- 修复 [ADR-0056](0056-media-detail-snapshot-cache.md) §6.1 与
  [ADR-0057](0057-playback-tracks-intrinsic-cache.md) 落地时引入的在架缺陷。
  那两个 ADR 让选轨**提前一个往返**发起，却没有同时规定「谁拥有选轨字段」——
  提前发起把一个原本不可见的既有缺陷推到了台面上。
- 沿用 `.trellis/spec/frontend/request-ownership.md` 的请求归属纪律，并把它从
  「请求」推广到「**状态字段**」：一条异步轴算出来的字段，只能由那条轴写。

## Context

用户 2026-08-26 报告：**进入媒体详情页时有时候会导致选轨胶囊二次加载，即使内容没有更新**。

### 根因：加载轴每次提交都把选轨轴的字段重建为默认值

`DetailsStateHolder` 有两条并行的异步轴：

| 轴 | 入口 | 拥有的状态 |
|---|---|---|
| 加载轴 | `startLoad` → `load` → `projectContent` | `detail` / `seasonEpisodes` / `overview` / `playbackButton` / `provenance` … |
| 选轨轴 | `resolveTracksFor` → `commitCachedTracks` → `applyResolvedTracks` | `tracks` / `sources` / `cachedSources` / `trackPreviewState` / `tracksError` / `selectedTracks` / `persistedTrackSelection` |

`load()` 在真详情到达后执行 `_state.value = projectContent(detail, Server)`，而
`projectContent` 是**从默认值重建**一个 `Content` ⇒ 上表右列第二行那七个字段全部被抹平，
`trackPreviewState` 还被显式置回 `Loading`。

胶囊的相位由这几个字段推导（`DetailsScreen.kt` 的 `CapsulePhase`），所以抹平当场表现为
**胶囊从真值退回三段占位**。而这与详情内容有没有变化无关——即使 `details()` 返回的东西
与上一次逐字节相同，抹平照样发生。

### 「有时候」= 两条轴谁先返回

ADR-0056 §6.1 让详情缓存命中时提前发起选轨，于是两条轴天然赛跑：

**情形 A：`details()` 先返回，`resolvePlayback` 还在途。**
胶囊从 `CachedPreview` 退回 `Loading`。`shouldResolveTracks` 此时因
`resolveTracksJob?.isActive == true` 返回 false，所以**没有**重复请求——但
`commitCachedTracks` 只在 job 启动时跑一次，不会再补，于是胶囊要一路空转到协商回来。
纯视觉倒退。

**情形 B：`resolvePlayback` 先返回，`details()` 后到。**
`applyResolvedTracks` 已经写好 `tracks` / `sources` / `Ready`，随即被抹掉。此时 job 已结束，
`shouldResolveTracks` 走到最后一行 `(_state.value as? Content)?.tracks == null`——它读的是
**已经被抹平后**的 state，故恒为 true ⇒ 真的再发一次 `PlaybackInfo`。
这才是用户说的「二次加载」，多花一个完整往返。

ADR-0056 §6.1 加 `shouldResolveTracks` 正是为了防这件事，但它被放在抹平**之后**调用，
唯一的实质判据自我失效，只剩「job 还活着」这一条还管用——也正是 A 与 B 的分水岭。
**一道门读的是它自己刚刚被破坏过的状态，这道门就等于不存在。**

### 更常见的触发路径不是首次进入

`onVisible()` 的携脏重读（从播放器返回）与 `forceRefresh()` 都走
`startLoad(preserveOnError = …)`，那条路**跳过** cache-first 首屏块，但照样走到同一个
`_state.value = projectContent(...)`。所以：

- 看完一集从播放器返回详情页 ⇒ 必然命中情形 B ⇒ 重新协商一次，胶囊转圈。
- 手动刷新同理。

这两条比首次进入更容易被察觉，因为此前胶囊已经稳定显示了很久。

## Decision

### 1. 那七个字段只由选轨轴写；加载轴提交时原样继承

`projectContent` 新增 `inheritTracksFrom` 参数。加载轴提交前把当前 `Content` 传进去，
七个字段照原样带过去，不再落回默认值。

**继承的前提是播放目标没变**：`playbackTargetRef` 一致才谈得上「同一次协商的结果仍然有效」。
判据只看这一个 ref，**不看**详情内容是否变化——换了简介、改了评分、集列表多一集但续播目标
还是那一集，都不构成重新协商的理由。

`targetRef == null` 不参与继承：那种情况选轨轴本就无事可做（`Idle`）。

### 2. `trackPreviewState` 连相位一起继承，包括 `Unavailable`

已经 `Ready` 就保持 `Ready`（胶囊不倒退）；已经 `Unavailable` 也保持 `Unavailable`。
后者是刻意的：一次详情刷新不该把「真实协商失败」洗成 `Loading` 假装还在努力——那是
AGENTS.md 禁止的「把真实错误伪装成正常状态」。

### 3. `shouldResolveTracks` 改收即将提交的 `Content`，不读 `_state`

签名从 `(targetRef: MediaRef?)` 改为 `(content: DetailsUiState.Content)`。调用点在加载轴提交
之后，读 `_state` 就是读那次提交的结果；参数化之后判据回到它本该表达的意思。

这一条与 §1 是同一个修复的两半：只做 §1 不做 §3，情形 B 仍会白发第二次请求
（因为门读的仍是提交后的值——虽然此刻它已经被继承过，但把「读全局可变状态」这个形状留在
代码里，下一次有人在提交点之间插一行就又坏了）。

### 4. 手动刷新显式重新协商（选项 A），但期间保持真值可见可点

`forceRefresh()` 传 `renegotiateTracks = true`，绕过 §3 那道门强制重来一次。四个加载意图里
**只有它**这样做：

| 意图 | `renegotiateTracks` | 理由 |
|---|---|---|
| `init` | false | 首次加载，选轨轴自己会跑 |
| `retry()` | false | 冲着详情的错误来的 |
| `onVisible()` 携脏重读 | false | 从播放器返回，不是冲着胶囊的手势 |
| `forceRefresh()` | **true** | 「刷新」承诺重读一遍 |

用户在两个口径间选了 A。决定性的理由是 `Unavailable`：若刷新不重新协商，胶囊停在协商失败
时那个刷新按钮对它**毫无作用**，而那恰恰是用户最想靠刷新救回来的东西——按钮就成了骗人的。

重协商期间**不清空**当前真值：`preserveOnError` 与 §1 的继承规则共同保证胶囊保持可见可点，
拿到新结果后由 `applyResolvedTracks` 原子替换。代价是每次手动刷新多一个往返，这是选项 A
明知且接受的。

### 5. 刻意不变的部分

- `trackSelectionEnabled` 仍严格等于 `sources.isNotEmpty()`。缓存态照旧只能看不能选
  （ADR-0057 的理由未变：缓存里的 source id 可能已不在服务器上）。
- 跨服质量评估仍只读 `sources`。继承 `sources` 意味着评估输入不变，它也不会被无谓重跑。
- `selectSeason` / `selectEpisode` 仍**显式清空**那七个字段再重新解析。它们改的就是播放目标，
  清空是正确行为，与 §1 的「目标变了不继承」同一判据、只是由调用点直接表达。

## Consequences

| 场景 | 胶囊 | `PlaybackInfo` 请求数 |
|---|---|---|
| 首次进入，两级缓存全空 | 占位转圈 → 真值可点 | 1（不变） |
| 首次进入，命中轨道缓存 | 首帧真文案（不可点）→ 就地可点 | 1（不变） |
| 二次进入，详情+轨道缓存双命中 | 首帧真文案，全程不再转圈 | 1 |
| `resolvePlayback` 先于 `details()` 返回 | 变可点后**保持**可点 | 1（**原为 2**） |
| 从播放器返回（携脏重读） | 完全不动 | **0**（原为 1） |
| 手动刷新 | 保持可点，显示页面级 refreshing | 1（显式，选项 A） |
| 切季 / 切集 | 目标变了 ⇒ 转圈 → 可点 | 1 |
| 缓存陈旧导致续播集不同 | 同上 | 1 |
| 协商连续失败到重试上限 | `Unavailable`，刷新可救 | 3 次重试后停 |

- **胶囊在同一个播放目标上永不倒退**：显示出真文案就不再退回占位，可点了就不再变不可点。
- 首次进入 + 全空缓存的路径**零回归**，节奏与改动前逐帧一致。
- 从播放器返回省掉一次 `PlaybackInfo`；协商先返回的情形省掉一次。

### 已知未覆盖

1. **情形 A 的空转窗口未消除**：`details()` 先返回时胶囊保持缓存态（不再倒退，已修），但
   `commitCachedTracks` 只在 job 启动时跑一次，若那次缓存读未命中而协商很慢，胶囊仍会长时间
   停在 `Loading`。这是 ADR-0057 的缓存命中率问题，不是本 ADR 的所有权问题。
2. **`selectSeason` / `selectEpisode` 的清空仍是手写的七个字段**（见 §5）。它们与
   `projectContent` 的默认值分支表达同一件事，两处各写一遍存在渐渐走偏的风险。收敛成一个
   「清空选轨轴」的具名函数是纯重构，本轮不做。

## Alternatives Considered

1. **在 `load()` 提交后手动 `copy` 回那七个字段**。等于把所有权规则散在调用点上，
   下一个提交点（本轮之前已经有六个）照样会忘。所有权必须写在唯一的投影函数里。
2. **把选轨字段从 `Content` 拆成独立 `StateFlow`**。结构上最干净（两条轴各持自己的 state，
   物理上无法互相覆盖），但 UI 侧十余处调用点都从 `Content` 读这些字段，且
   `trackSelectionEnabled` / `displaySources` 等派生属性都挂在 `Content` 上，拆分是跨模块
   大变更。§1 的继承规则用一个参数达到同样的不变式，代价小得多。留作后续可选重构。
3. **手动刷新也不重新协商（选项 B）**。用户否决。理由见 §4：胶囊停在 `Unavailable` 时刷新
   按钮会变成一个不做事的按钮。
4. **让 `shouldResolveTracks` 继续读 `_state`，只做 §1**。见 §3：能修好当下，但把
   「读自己刚改过的全局状态」这个易碎形状留在代码里。

## Verification

- **状态持有者**（`DetailsStateHolderTest`，88 tests / 0 failures，新增 4 例）：
  - `detailsArrivalNeitherPushesTheCapsuleBackToPlaceholderNorRenegotiates`——闸住 `details()`
    让缓存路径先把协商跑完，放闸后断言 `provenance` 已换成 `Server` 而
    `trackPreviewState` / `tracks` / `sources` / `trackSelectionEnabled` 一动不动，
    且 `resolveCount == 1`。**一个用例同时钉住两个症状**（视觉倒退 + 二次请求），因为它们同源。
  - `dirtyRereadOnReturnFromPlayerDoesNotRenegotiateTracks`——`resolveCount == 1`（改动前必为 2）。
  - `manualRefreshRenegotiatesButKeepsTheCurrentTracksVisibleMeanwhile`——闸住**第二次**协商，
    断言在途期间胶囊仍 `Ready` 且可点，放闸后 `resolveCount == 2`。
  - `aChangedPlaybackTargetStillRenegotiatesInsteadOfInheritingAnotherEpisodesTracks`——反向门：
    缓存陈旧（只有 e1）而服务器详情续播目标是 e2 ⇒ 必须清空重协商。
- **三次红检**：
  1. 令 `inherited = null`（= 改动前的抹平）⇒ 3 例转红，且是**正确的三例**：新增的两例
     加上既有的 `cachedDetailWinsOverTheSummaryBecauseItIsAStrictSuperset`。
  2. 去掉 `forceRefresh` 的 `renegotiateTracks = true` ⇒ **恰好** 1 例转红（手动刷新那例）。
  3. 令继承无条件（去掉 `takeIf { playbackTargetRef == targetRef }`）⇒ 目标变更那例转红。
     **本例第一版是假绿**：我最初只断言 `resolveCount == 2`，而那个数字在破坏后仍然成立——
     目标变更本就被 `activeTargetRef != targetRef` 那一行挡住了。改为断言「新目标的
     `trackPreviewState` 回到 `Loading` 且 `sources` 已清空、不得留着 e1 的轨道」后才真正钉住。
- 编译：`:shared:feature:details` desktop + Android 均 BUILD SUCCESSFUL。

真机验收：**未做**。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-26 | v1.0 | 初始决策：选轨轴七个字段归选轨轴所有，`projectContent` 按 `playbackTargetRef` 一致性继承而非重建；`shouldResolveTracks` 改收即将提交的 `Content` 不读 `_state`；手动刷新显式重新协商但期间保持真值可见可点（选项 A） | 用户报告「进详情页选轨胶囊二次加载即使内容没更新」。定位为 ADR-0056 §6.1 / ADR-0057 让选轨提前发起后暴露的所有权缺陷：加载轴每次提交都从默认值重建那七个字段，且 ADR-0056 §6.1 加的那道门读的正是它自己刚被抹平的状态，故只剩「job 还活着」一条有效 |
