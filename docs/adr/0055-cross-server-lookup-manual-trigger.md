# ADR-0055: 详情页跨服务器判同改为用户显式触发

## Status

Accepted（2026-08-25）

**Supersedes**：ADR-0042 §7 中「进详情页**自动触发**判同」这一句。§7 的其余部分全部保留——
包含当前服务器在内、永不为空、聚合关闭时整栏隐藏、强键 `AnyProviderIdEquals` / 弱键确定性判等的
分层判同规则、§7.1–§7.10 的单集质量对照与优选展示契约，**一字未改**。本 ADR 只改**什么时候开始查**。

Builds on ADR-0042（聚合模式）、ADR-0053（详情页 cache-first 首屏）、
`.trellis/spec/frontend/request-ownership.md`（请求归属）。

用户主诉（2026-08-25）：

> 现在进入媒体详情页不再发生全页 loading 了，但是为什么还要等待页面内组件加载，
> 不是应该都已经有缓存了吗

在逐项核对「页内还有什么在等」之后，用户对本项的判断原话：

> 其他服务器上的同一部可以改为不要自动查询，用户在页面内点击按钮才启动跨服务器查询

## Context

### 1. 这一栏的成本与它的信息价值不成比例

ADR-0053 让详情页首屏不再整页转圈，于是页内各组件各自的等待暴露了出来。跨服判同是其中**唯一
一个纯扇出**的：`FindSameMediaAcrossServersUseCase.findSameMedia` 要

- 先拿源条目的 `externalIds`（**只有服务器详情里有**，缓存摘要没有 ⇒ 必须等 `details()` 回来），
- 再对**每台**参与聚合的服务器各发一次搜索（强键走 `AnyProviderIdEquals`，弱键走标题+年份），
- 每台失败还各自走 `RetrySpec` 退避重试（ADR-0042 v1.21）。

即「参与聚合服务器台数」条网络请求，且每条都可能慢到退避重试。而这一栏在页面**下部**——
用户要滚下去才看得见，多数访问根本不会看它。

### 2. 它与页内其他等待项的性质不同

同一轮核对里另外三类等待，都不是「白等」：

| 等待项 | 性质 | 本轮处置 |
|---|---|---|
| 季 / 集 rail / 演职人员 / 章节 / 外部链接 | 本地**从未存过**（`details` 不进 SQL 缓存） | ADR-0056 让 `details` 入缓存 |
| 选轨胶囊 / 媒体信息栏 | 需要 `PlaybackInfo`，但页面消费的是**文件固有属性** | ADR-0057 让这部分入缓存 |
| 图片像素 | 已经是本地缓存，只是解码要时间 | 不动（用户已认可） |
| **跨服判同** | **跨机查询，本地无解** | **本 ADR：改手动** |

前三类都能靠缓存消掉，跨服判同**结构上不可缓存**——它问的是「别的服务器现在有没有这部」，
那是别人的实时状态。既然消不掉，就不该让它默认发生。

### 3. 「自动触发」当初的理由在今天仍然成立，但只对**看这一栏的人**成立

ADR-0042 §7 定「进详情页自动触发」时，详情页首屏本来就要等一次完整网络往返（那时还没有
ADR-0053 的摘要态），跨服扇出与详情请求并发跑，用户感知不到额外代价。ADR-0053 之后首屏提前了，
这一栏的扇出反而变成页面上**最后结束**的那件事，而且它一直在为不看它的人消耗请求。

## Decision

### 1. 新增 `CrossServerMatchState.Idle`，作为聚合开启时的默认初始态

```kotlin
sealed interface CrossServerMatchState {
    data object Hidden : CrossServerMatchState   // 聚合关闭，整栏不渲染（仍是唯一隐藏入口）
    data object Idle : CrossServerMatchState     // 本 ADR 新增：聚合开但本次访问尚未查找
    data object Loading : CrossServerMatchState
    data class Ready(…) : CrossServerMatchState
    data class Error(val message: String) : CrossServerMatchState
}
```

`Idle` **不是**「查过了没找到」——那是 `Ready` 里各分区的 `NotFound`。`Idle` 的语义严格是
「还没问过任何服务器」，UI 据此渲染一句说明 + 一个按钮，**零请求**。

### 2. 初始态收敛到唯一一处 `initialCrossServerState()`

改动前有三处各自写 `if (aggregationActive) Loading else Hidden`（`load()` 提交真详情、
`commitCachedSummary()` 提交摘要态、`observeAggregationEnabled()` 开关打开时）。三处都改为调用：

```kotlin
private fun initialCrossServerState(): CrossServerMatchState = when {
    !aggregationActive -> CrossServerMatchState.Hidden
    crossServerLookupRequested -> CrossServerMatchState.Loading
    else -> CrossServerMatchState.Idle
}
```

### 3. `crossServerLookupRequested` 使显式意图跨重载存活

`DetailsStateHolder` 新增一个 `Boolean`，在 `findSameMediaAcrossServers()` 里置位。

**为什么必须有这一位**：详情页有四个加载入口（`init` / `retry()` / `forceRefresh()` /
`onVisible()` 携脏重读），后三个都会走 `load()` 并提交一份新 `Content`。若初始态只看
`aggregationActive`，一次手动刷新就会把用户**已经点过、已经查出来**的卡片区打回 `Idle` 那个按钮。
那是丢弃用户显式要求的结果，与 ADR-0041 §4.5「重读失败保留旧内容」同一条原则的反面。

有了这一位，`load()` 在提交新 `Content` 后按 `if (crossServerLookupRequested && aggregationActive)`
重新发起查找，刷新即连带刷新这一栏——这正是点过按钮的用户期望的。

该位**不跨条目**：它是 holder 的字段，而每个 `Details` 栈条目各有自己的 holder（ADR-0033），
所以「在 A 片点过查找」不会让 B 片自动查。这是刻意的：显式意图针对的是那一部片子。

### 4. `findSameMediaAcrossServers()` 是唯一替代入口，且幂等

```kotlin
fun findSameMediaAcrossServers() {
    val current = _state.value as? DetailsUiState.Content ?: return
    if (!aggregationActive) return
    when (current.crossServer) {
        CrossServerMatchState.Idle, is CrossServerMatchState.Error -> Unit
        CrossServerMatchState.Hidden, CrossServerMatchState.Loading, is CrossServerMatchState.Ready -> return
    }
    crossServerLookupRequested = true
    _state.value = current.copy(crossServer = CrossServerMatchState.Loading)
    resolveCrossServerMatches()
}
```

`Loading` / `Ready` 早退使连点不会重复扇出（没有这道门，两次点击就是两倍请求）。
`Error` 放行，所以再点一次就是重试——见下条。

### 5. `Error` 态新增重试按钮

改动前 `Error` 只显示一行错误文字。那时它可以只显示文字，因为下一次进页面会自动重来；
**改成手动触发后，那一趟自动重来不存在了**，只留一句错误文字就等于把用户堵死在失败态。
故 `Error` 分支同样渲染按钮（文案复用既有 `retry`），点击即经 `findSameMediaAcrossServers()`
再查一次。

注意这与**分区级**重试是两件事：`retryCrossServerPartition(server)` 仍然只重试某一台服务器
（ADR-0042 v1.21/v1.23 的既有契约，未改）；本条新增的是**整轮查找失败**时的重试。

### 6. 新增两条用户可见文案，走 `AppDisplayLanguage` 分支

按 AGENTS.md「全局前提：i18n」——新增用户可见文本必须经当前展示语言分支提供：

| key | 简体中文 | English |
|---|---|---|
| `idleHint` | 跨服务器查找需要逐台搜索，故不在进入页面时自动进行。 | Looking across servers searches each one in turn, so it does not start automatically. |
| `findAcrossServers` | 在其他服务器上查找 | Look on other servers |

`idleHint` 刻意**说明原因**而不只是标个按钮：用户看到的是一栏「本该有内容却是个按钮」的区域，
不解释就会被当成加载失败。

## Consequences

- **进详情页不再为这一栏发任何请求**。省掉的是「参与聚合服务器台数」条搜索请求 + 各自的退避重试，
  以及等 `externalIds` 那份依赖。不看这一栏的访问从此零成本。
- **看这一栏要多点一次**。这是本 ADR 接受的代价，由用户明确选择。
- 手动刷新 / 携脏重读会**连带**刷新已查出的卡片区（靠 §3 那一位），不会把结果打回按钮。
- 整轮失败**不再自动重来**，改为显式重试按钮（§5）——这是从「自动」改「手动」的必然配套，
  不是新增限制。
- 聚合总开关关→开时，若本次访问点过查找则直接重查，否则落 `Idle`（§2 的第三处调用点）。
- ADR-0042 §7 的判同规则、§7.1–§7.10 的单集质量对照与优选、分区级退避重试与单服务器回退提示，
  **全部不变**。

### 已知未覆盖

1. **不提供「总是自动查找」设置项**。用户要的是「不要自动查询」，加一个开关把老行为放回来
   属于无依据的可配置化（AGENTS.md：无明确需求依据不加）。若后续有人要，那是一条独立需求。
2. **不做「查过就记住、下次进同一部直接自动查」**。那需要一份跨 holder 的持久意图存储 +
   淘汰策略，而它的收益仅限于「反复进同一部详情页且每次都看这一栏」这一窄路径。未登记为 follow-up
   前不实现。

## Alternatives Considered

1. **保留自动触发，只把它推迟到用户滚动到该栏时**（懒加载）。省掉了「不看的人」的成本，
   且不需要用户多点一次，看起来更优。放弃的理由是它需要把 rail 的可见性接进 holder
   ——详情页是一整棵 `Column` + 外层滚动，要为此引入「某一栏是否进入视口」的上报通道，
   而这条通道在本仓库尚不存在。且它把「发不发请求」绑到滚动位置这种易变的 UI 状态上，
   一次误触快速滚过也会触发整轮扇出。**若将来引入了视口上报能力，这条值得重新评估。**
2. **自动触发但只查第一台服务器，其余按需**。既没有消掉自动请求，又把「永不为空、包含全部
   参与服务器」这条 ADR-0042 §7 的既有契约拆了。放弃。
3. **把判同结果缓存起来**（像 ADR-0056 对 `details` 那样）。它问的是别的服务器的**当前**状态，
   缓存出来的答案陈旧且无法判断陈旧到什么程度——「那台服务器上还有没有这部」不是本地能推断的事。
   而且首次进入照样得查，帮不到主诉。放弃。
4. **`Idle` 态只画按钮、不写说明文字**。改动更小，但用户会把一个孤零零的按钮读成「加载失败重试」。
   放弃（见 §6）。

## Verification

落地后已验证（desktop 路径，Windows `gradlew.bat`）：`:shared:feature:details:desktopTest` **78 tests / 0 failed**
（`CrossServerDetailsStateHolderTest` 由 12 例增至 16 例）。

新增 4 例：

- **进页面零扇出**：`crossServerLookupIsIdleOnEntryAndFansOutNothing`——`advanceUntilIdle()` 后卡片区为
  `Idle`（不是 `Loading`）、`findCalls == 0`、评估请求为空。这是本 ADR 的全部目的。
- **显式触发且幂等**：`explicitLookupFansOutExactlyOnceEvenWhenClickedRepeatedly`——点一次 `findCalls == 1`
  并进 `Ready`；再连点两次仍为 1。
- **刷新不丢用户已要来的结果**：`manualRefreshKeepsTheLookupTheUserAlreadyAskedForInsteadOfFallingBackToTheButton`——
  刷新后、结果回来前那一刻断言 `Loading`（不是 `Idle`），且 `findCalls == 2`。
- **聚合关仍整栏隐藏**：`aggregationOffStillHidesTheWholeSectionWithoutOfferingTheButton`——`Hidden`，
  且此时调 `findSameMediaAcrossServers()` 也 `findCalls == 0`（守 holder 自身的门，不依赖 UI 不渲染按钮）。

既有 12 例全部保留、行为未改，只是改为经辅助函数显式触发（见 `holder(...)` 的 KDoc）；其中
`evaluationWaitsForCurrentTrackPreviewToReachTerminalState` 与
`externalFailureStaysLoadingUntilAutomaticSingleServerRetrySucceeds` 两例在原地补了显式触发 +
说明为何本例必须先把 `Ready` 建起来（否则 `Idle` 本身就让断言变成假绿）。

**红检（两轮，其中第一轮先证伪了一个错误的测试装置）**：

1. 删掉 `initialCrossServerState()` 里 `crossServerLookupRequested -> Loading` 那条分支 →
   **第一次尝试时测试全绿**，说明当时的用例并没有钉住它。根因：装置用 `flowOf` 同一轮就提交 `Ready`，
   「提交 Content 那一刻卡片区是什么」根本不可观察。故新增 `GateFindMatches`（每次扇出各持一道
   `CompletableDeferred` 闸，因为本场景要「查一次 → 刷新 → 再查一次」，共用一道闸第二趟会直接放行），
   改写该用例在开闸前断言。**重做红检：恰好 1 例转红**，且正是 `manualRefreshKeeps...` 的 `Loading` 断言。
2. 把 `load()` 尾部的 `if (crossServerLookupRequested && aggregationActive)` 改回
   `if (aggregationActive)`（即恢复自动扇出）→ **恰好 3 例转红**，且都是断言零扇出的那三例。

真机验收：**待用户人工测试**。验证点：进详情页滚到「其他服务器上的同一部」一栏应看到说明文字 +
「在其他服务器上查找」按钮而**不是转圈**；点击后逐台出卡片；出结果后按刷新，该栏应显示「正在查找」
而不是退回按钮。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-25 | v1.0 | 详情页跨服判同由「进页面自动触发」改为「用户点击按钮触发」：新增 `CrossServerMatchState.Idle`、初始态收敛到 `initialCrossServerState()`、`crossServerLookupRequested` 使显式意图跨重载存活、`findSameMediaAcrossServers()` 作唯一幂等入口、`Error` 态补整轮重试按钮、两条文案走 `AppDisplayLanguage`。Supersedes ADR-0042 §7「自动触发」一句，§7 其余部分不变 | ADR-0053 让详情首屏提前后，这一栏成了页面上最后结束的事，且它是页内唯一「结构上不可缓存」的等待——跨机查询问的是别的服务器的实时状态。既然消不掉，就不该让不看它的人默认付费。用户明确选择改手动 |
