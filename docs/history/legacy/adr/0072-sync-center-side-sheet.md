# ADR-0072：同步中心 side sheet（待同步队列的可发现界面）

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0072-sync-center-side-sheet.md`，原SHA`afecec4a8d8864ee3d22646dd17b676ac65dd2d71c895873044d55b861d0035c`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[sync-center.md](../../../architecture/sync-center.md)。


> v-docs-3（2026-10-02，文档治理）：当前操作规范统一见 [同步中心契约](../../../architecture/sync-center.md)，阶段目标与未验收项见 [收敛后的计划（归档索引）](../../archive.md#source-b61652e4185e7d98cb690ec949bbfe4b7cb3530b)。本文继续保留 A–H、用户反馈及修订原文；早期 clock/退避角标、壳外挂载、完全无 store 事件等文字不能覆盖已校准契约。业务实现冻结与合并后再改的裁定不因文档整理而撤销。

- 状态：**Implemented（2026-09-17）。决策 A–H 全部生效**——`.1`–`.4` 落地，`.5` 全量门禁与桌面 canary
  通过，`.6` 的两处真机返修（角标判据去闪烁 / 面板跟随侧边栏毛玻璃）已随 v1.5 / v1.6 落地。
  真机十一条清单已由用户逐条走查（结果表见 v1.7），其中第 1、10 条首测不过并已返修复测通过。
  **（v1.8 修订，2026-09-30）本 ADR 实现冻结：用户 2026-09-30 裁定「同步中心在本分支不再修改，
  合并后另行修改」——下方剩余事项第 4 项的「分支合并」条件被取代（见该项内注），side sheet 的
  后续修改（含 UI 打磨）后置为合并后的独立任务，本分支不再为同步中心派开发单。**
  **剩余四项**（均不在规划层，故本 ADR 不再新增决策）：
  1. **side sheet 整体 UI 打磨** —— 由用户直接与执行层进行，**不属本阶段验收项**（用户 2026-09-17 裁定）；
     **（v1.8 修订，2026-09-30）打磨时机明确为合并后另行处理、本分支不再修改——打磨未完成，不勾。**
  2. **真机清单第 6 / 7 / 8 条**（制造失败、重试 / 丢弃、Blocked 重新登录）—— 待用户自建服务端后补测，
     补测后若有缺陷另立工单；
  3. **Android 路径复验** —— `.6-B` 把 sheet 移进导航壳内之后，Android 端的四条关闭路径未再上真机
     （第 9 条「桌面已验、Android 路径待验」）；
  4. **分支合并** —— 等第 1 项 UI 打磨完成后再合（用户 2026-09-17 裁定）。
     **（已废弃 / Superseded，v1.8，2026-09-30）**：本分支合并**不再以上述 UI 打磨为前置条件**；
     同步中心后续修改改为合并后的独立任务（登记见 `docs/stage-follow-ups.md` 与
     `docs/stages/stage-sync-center-plan.md` v1.10 状态块）。本条原文保留不改。

  状态与归宿的权威记录：[`docs/stages/stage-sync-center-plan.md`（归档索引）](../../archive.md#source-b61652e4185e7d98cb690ec949bbfe4b7cb3530b)
  头部状态块与 `.5` 节、[`docs/stage-follow-ups.md`（归档索引）](../../archive.md#source-d45dd88d67a946ca56e8bda50937fcf39e462e39)、
  [`docs/fix-reports/sync-center.md`（归档索引）](../../archive.md#source-ba58a054d02e0147e9b836d1d7b2321d39a2e080) 的 `.5` / `.6` 节
- 日期：2026-09-16
- 阶段：**本地优先数据层重构 P4 之后的独立功能阶段**，不绑 Stage 编号；计划见
  [`docs/stages/stage-sync-center-plan.md`（归档索引）](../../archive.md#source-b61652e4185e7d98cb690ec949bbfe4b7cb3530b)
- 关联：**推翻** [ADR-0068](0068-local-first-write-queue-and-overlay.md) §11 的结论「不新建待同步列表页」
  （该节原文保留、加注 Superseded，见本 ADR「背景」）；依赖 ADR-0068 §5（三类操作 set-to-value 幂等）
  与 §10（多端「后同步者赢」）；沿用 ADR-0069 §4.8.4（P5o.4）本机声明成员行的释放语义；
  沿用 ADR-0071（日志已落盘）作为真机排查前提；
  视觉与几何沿用现有竖屏 Drawer 覆盖层范式（`YanamixNavigationScaffold.kt`，见决策 E）

## 背景

### ADR-0068 §11 的原始结论与它自陈的代价

ADR-0068 §11（`docs/adr/0068-local-first-write-queue-and-overlay.md:226-235`）原文：

> 界面**回退到服务端确认值**，不继续显示本地值——本地值已经确定同步不上去了。
> 复用详情页既有红字槽位（`DetailsScreen.kt:467-501`），触发源从「同步写入返回 Failure」
> 改为「队列中有该条目的失败记录」。**不新建待同步列表页。**

同节末尾（`:235`）自陈了由此产生的可发现性缺口：

> Snackbar 是一次性事件，而服务器卡片是常驻状态。因此用户错过 Snackbar 后，应用内仍可通过
> 服务器管理页的红点与"登录失效"发现 Blocked；离开该页后没有全局常驻提醒，用户需要进入服务器
> 管理页才能重新看到状态。这是当前设计的已知可发现性代价，不在本轮擅自改动。

即：**失败记录持久化在队列表**（杀进程重启仍在），但界面侧唯一常驻的入口是「服务器管理页卡片」，
而它只覆盖 **Blocked** 一种状态。队列里的 Failed 行、以及「离线时攒了一批还没发出去的 Pending 行」，
在离开详情页红字槽位之后就**没有任何全局可发现入口**。

### 用户裁定（2026-09-15 / 2026-09-16）

用户推翻 §11 的「不新建待同步列表页」，要求为待同步队列提供可发现的全局界面。形态经逐轮质询后
定为 **side sheet（覆盖层）**，不是独立页面、不是 route——理由见决策 E。

本 ADR 只固化**形态与语义**，实现分六单推进（见 stage plan）。

## 决策

### A. 取消语义：Pending 可取消 = 删行；InFlight 不可取消

| 状态 | 是否可取消 | 动作 | 依据 |
|---|---|---|---|
| `Pending` | 是 | 删行 | 尚未发出，删行即撤销意图 |
| `InFlight` | 否 | — | 请求已在发送中 |
| `Failed` | — | 沿用既有「重试」/「丢弃」 | `retryFailed`（`PendingOperationStore.kt:396`）/ `discardFailed`（`:420`） |

**成功用删行表达**是本队列的既有约定（`PendingOperation.sq` 的 `markSucceeded: DELETE FROM PendingOperation WHERE id = ?`），
故「取消一个 Pending 操作」与「一个操作同步成功」在存储层是**同一件事**：那一行消失。

原子性由**单条 SQL 语句**保证，不靠先查后删：

```sql
DELETE FROM PendingOperation WHERE id = ? AND state = 'Pending';
```

「核 state」与「删行」在同一条语句内完成，返回受影响行数（0 或 1）⇒ 该方法的 `Boolean` 返回
就是「这次取消是否真的生效」。语句在 `PendingOperationStore` 的 `writeMutex`（`PendingOperationStore.kt:103`）内执行，
与 `drainBucket`（`:471`）里 `markInFlight` 的加锁路径（`:479` 的 `writeMutex.withLock`）
**互斥**，因此不存在「刚判定为 Pending、转手已经被同步器标成 InFlight」的窗口。

**为什么 InFlight 不可取消。** 同步器由 `NetworkMonitor` 门控，离线时**不发**请求（ADR-0068 §7），
故离线期间队列里**全是 Pending**，取消在任何时候都可用——「想撤销一个还没发出去的改动」这个真实
诉求被完整覆盖。反过来说，InFlight 只出现在**在线且正在发**的短暂窗口里；要撤销它只能发一次反向
的 set-to-value，那是另一条语义（需要等原请求落地、失败还要补偿），不在本阶段。

**清空 = Pending + Failed，不动 InFlight。** 清空动作带确认框，框内必须显式写明
「**N 项正在发送，不会被清除**」（N = 当前 InFlight 计数）。写这句话的原因是：清空按钮的语义容易被
读成「把队列清干净」，而 InFlight 行**故意留在队列里**——不写清楚就会让用户以为出错了。

**UI 跟随不需要新机制（本 ADR 的硬约束）。** effective 值由 SQL 派生：`CachedMediaUserState.sq`
的 `selectEffectiveByMediaIds` 用四个相关子查询分别取 `SetFavorite` / `SetWatched` / `SetProgress`
的最新 `Pending`/`InFlight` 载荷（`:26-69`），派生列表按 effective 过滤
（`CachingMediaRepository.kt:1587` 的 `DerivedListKind.Favorites -> item.isFavorite`）。
因此**删掉一行 Pending ⇒ SQL 订阅重发射 ⇒ 页面立即回到服务端确认值**——与 P4f 的 Failed 回退
（ADR-0068 §11）是同一个机制，不是新机制。

> **明确禁止**任何「取消后手动通知各页面刷新」的实现（事件总线、逐 holder 调 `onVisible()`、
> 手工刷新各页面缓存等）。那会引入第二套失效传播路径，并让「本地状态变更只经 SQL 派生」这条
> 不变量（[用户态单一权威 ADR-0065](0065-user-state-single-local-authority.md) / ADR-0066）出现例外。若实测发现某页面没有跟随，那是**该页面的订阅缺失**，
> 应当修订阅，不得在取消路径上加通知。

### B. 已接受的遗留：取消后成员行留存

`enqueue` 在提交事务内调用 `admitLocalMember`（`PendingOperationStore.kt:170`），为被操作的条目写
一行 `local_intent = 1` 的本地所有权成员行（`CachedMediaLibraryMembership.sq:46`）。

取消（删 Pending 行）**不会**删除这行成员行。这是**已知且接受**的：

- **不可见**：派生列表按 effective 过滤（决策 A），该条目 effective 上已不是收藏，故不会出现在收藏页。
- **有 GC 副作用，方向是「多保护」**：成员行是 GC 根（`CachedMediaItem.sq:89-105` 的
  `deleteUnreferencedByScopeWithPendingOperations`，P5o.1 起「任何成员行均保护，与 local_intent 无关」），
  故该条目摘要会**多留一段时间**，不会被过早回收。多留不产生用户可见的错误。
- **下次同步观察到即释放**：`replaceMembersAndWatermark` 拉的是收藏/Resume 的**完整清单**，
  清单内的条目按 `releaseLocallyOwnedByMediaIds` 释放本机所有权（`MediaMembershipStore.kt:84-86`，
  P5o.4 语义）；本机声明行本身只随显式清除（`deleteByServer` / `deleteByUser` / `deleteAll`）消失
  （`CachedMediaLibraryMembership.sq:50-54`）。

> **本条只对「取消后服务器端本来就是该值」的情形有界。** 若取消的操作本会把某条目**从无变成有**
> （如离线收藏一个服务器上并非收藏的条目，随后用户取消），服务器清单里永远不会出现它，本机声明行
> 会留到该条目被别的路径清理为止。此路径的代价仅是**一条不可见的成员行 + 一份被保护的摘要行**，
> 无用户可见行为差异；本 ADR 明确**不为它增设即时删除逻辑**（那需要在取消路径上重算成员关系与
> 列表归属，属 ADR-0069 §4.10 的派生职责，不在本阶段）。

### C. 统一状态源 `SyncUiState`

新增 `SyncUiState`，作为同步中心**唯一**的状态来源：

```text
pendingCount       // Pending 行数
inFlightCount      // InFlight 行数
failedCount        // Failed 行数
blockedServerIds   // 被 401/403 暂停的服务器集合
isOnline           // 网络门控当前状态
attention          // 见决策 D
```

三个输入，全部是既有事实源，不新增状态：

1. **`PendingOperation` 表的 SQL 订阅**（`.asFlow()`）——沿用仓内既有反应式读范式
   （`CachingMediaRepository.kt:314-318` 的 `asFlow() + mapToList(storageContext) + shareIn(Eagerly, replay = 1)`）。
   **必须走 SQL 订阅而不是 `PendingOperationStore.stateChanges`**：后者由 store 的公开方法手工
   `tryEmit`（`:113`、`:184`、`:224`、`:242`、`:247`、`:369`、`:414`、`:424`、`:448`），而
   决定 UI 的两个跃迁恰恰都不在其中——`markInFlight`（`:196-201`）与 `markSucceeded`（`:203-205`）
   **自身就不发射**，且 `drainBucket` 的排空热路径**直接调 SQLDelight 语句**
   （`:479-489` 的 `selectNextPendingByBucket` / `markInFlight`），连 store 方法都不过。
   ⇒ `stateChanges` **收不到** Pending→InFlight 与成功删行这两次跃迁，用它做状态源会让 badge 与列表
   卡在旧值上。SQL 订阅经驱动的查询通知器，对任何写入都发射，覆盖排空路径。
2. **`PendingOperationSynchronizer.blockedServers`**（`PendingOperationSynchronizer.kt:81` 的
   `StateFlow<Set<String>>`）。
3. **网络监视器**（`NetworkMonitor.state: StateFlow<NetworkState>`，`NetworkState.isOnline`）。

**没有 `conflictCount`。** 三类操作（`SetFavorite` / `SetWatched` / `SetProgress`）都是
**set-to-value**：每次写入携带完整目标值，重放天然幂等（ADR-0068 §5）；跨端语义是
「后同步者赢」（ADR-0068 §10 / v1.13 / P5p），设计上**不假装做自动合并**。因此队列模型里
**不存在「冲突态」**——`PendingOperationState` 只有 `Pending` / `InFlight` / `Failed` 三个值
（`PendingOperationStore.kt:35-39`），没有任何一行能表示「需要用户裁决」。界面不得凭空显示
一个数据里不存在的冲突计数。

### D. Badge 判据：三档优先级，零定时器、零阈值

> **v1.5 修订（2026-09-17，.6-A 真机返修）**：下面「Backlog = 存在 `Pending` 行，且至少一行
> `next_attempt_at_epoch_ms > now`（在退避窗口内）」这一条**判据被替换**；原文保留在下方作为历史记录，
> 不删。
>
> **真机缺陷 #1：角标在重试周期里闪烁。** 机制（已核实到 file:line）：一次在线写入重试的轨迹是
> `Pending+退避 → markInFlight（InFlight）→ 再失败 markRetry → … → markSucceeded（删行）`。
> 旧判据只对 `state == Pending` 的行求值（`SyncQueueObserver` 的 `snapshotOf` 先 `filter { state == Pending }`
> 再交 `attentionOf`），且窗口条件 `next_attempt_at > now` 一旦到点就不再命中 ⇒ **`markInFlight` 落库那一次
> 发射角标就熄灭，下一次 `markRetry` 又点亮**，用户看到的是「一次请求重试闪一次」。
>
> **新判据（.6-A 落地）**：Backlog = 存在**尚未成功**的行（`Pending` 或 `InFlight`），且至少一行满足其一：
> - `state == Pending && !isOnline`（离线攒着），或
> - `last_error_kind != null`（**已至少失败过一次**）——不论当前是 Pending 退避中、Pending 且退避
>   已到期但同步器还没取走、还是 InFlight 重发中。
>
> **为什么这是严格覆盖，不是放宽。** `markRetry` 写 `next_attempt_at` 的同时**必写** `last_error_kind`：
> `PendingOperationStore.kt:73-77` 的 `Retry.errorKind` 是**非空** `String`，同步器
> `PendingOperationSynchronizer.kt:206/317/391/473` 四处 `Retry` 全部传值；故「在退避窗口内」⊂
> 「失败过一次」。`markInFlight`（`PendingOperation.sq:80-82`）**不清** `last_error_kind`，所以整个重试
> 周期里该行的积压计数恒为 1、不再闪；**`markSucceeded`（删行）是唯一的熄灭路径**。
>
> **副作用 1（已落地）**：`attentionOf` 不再读时钟 ⇒ `SyncQueueObserver` 的 `clock` 参数零用点，**已删除**
> （`DataModule` 本就未传该参数；测试构造同步去掉）。入参从 `pendingRows`（仅 Pending）改为
> `unsettledRows`（Pending + InFlight），`Failed` 仍由上一档 `failedCount > 0` 吸收。
>
> **副作用 2（有意保留）**：离线期间同步器产生 `Retry(errorKind = "Offline")`
> （`PendingOperationSynchronizer.kt:206` 一带），联网后该行**首次重发（InFlight）期间仍会亮**，直到成功。
> 这是刻意的——联网收敛完成前它确实还没同步上去。与「正常路径不亮」不冲突：首次尝试的新行
> `last_error_kind == null`，仍是 None（④ 态由 `onlineQueueWithoutBackoffShowsNoBadge` 守住）。
>
> `retryFailed`（手动重试，`PendingOperation.sq:110-114`）清 `last_error_kind` ⇒ 手动重试当作**新的首次
> 尝试**，在线发送期间 None（`manualRetryFromFailedIsAFreshAttempt`）。

`attention` 是三档枚举，按优先级取**第一档命中**：

```text
Blocked  >  Failed  >  Backlog  >  None
```

- **Blocked**：`blockedServerIds` 非空。
- **Failed**：`failedCount > 0`。
- **Backlog**：存在 `Pending` 行，且**至少一行**满足下列任一条件：
  - `!isOnline`（离线攒着），或
  - 该行 `server_id ∈ blockedServerIds`（该服务器被暂停），或
  - 该行 `next_attempt_at_epoch_ms > now`（在退避窗口内）。
- **None**：在线、无退避、只有正常排队与在飞 ⇒ **不显示 badge**。

Badge 数字 = 该档对应的计数（Blocked 档为服务器数，Failed 档为失败行数，Backlog 档为积压行数）。

**为什么这天然没有闪烁。** 一次正常的在线写入走 `Pending → InFlight → 删除` 三态，逐档检查：
Pending 时 `isOnline = true`、服务器未 blocked、`next_attempt_at` 为空 ⇒ 不命中 Backlog；
InFlight 与删除后更是 `None`。**整条正常路径上 badge 一次都不会亮**。只有「真的没发出去」
（离线 / 被 blocked / 在退避中）才会亮，且亮的是**积压**这一事实本身。

> **v1.5 补注**：上面这段只对**首次尝试就成功**的路径成立。它当年被读成「重试周期也不会闪」——那是
> 错的，真机缺陷 #1 正是反例（见本节开头的 v1.5 修订注）。原文保留不改，因为「首次尝试的 Pending/InFlight
> 不亮」这条结论今天仍然成立，且由 `onlineQueueWithoutBackoffShowsNoBadge` 守住。

**为什么没有新数字。** 退避窗口来自既有的 `RetryBackoffSpec`（`shared/domain/.../retry/RetryBackoffSpec.kt`：
`initialDelay = 2.seconds` / `maxDelay = 30.seconds` / `×2`），不是本 ADR 新增的阈值；
判定只读 `next_attempt_at_epoch_ms` 这一列与当前时刻比较，不引入超时、不引入轮询。

**为什么没有定时器。** `now` 不需要自己推进。退避到期的推进者是**同步器**：v1.12 的
`rescheduleDeferredRetries` 按持久化的 `next_attempt_at` 排一次唤醒，到点时 `drainBucket` 把该行
标成 InFlight ⇒ 写入 ⇒ SQL 订阅重发射 ⇒ `SyncUiState` 用新的行状态重算，Backlog 条件不再命中。
即：**badge 熄灭由同步器的真实行为驱动，不由界面计时器驱动**。这也意味着界面在「同步器已经死了」
这种异常情况下**不会**自己把 badge 抹掉——那正是应该显示积压的时候。

### E. 形态：自绘覆盖层，不是 route、不是页面

**side sheet 是 app-shell 的覆盖层**，与「播放器是独立全屏覆盖层」
（`docs/adr/0032-stage-8-per-tab-backstack-and-page-transitions.md`）同级。

| 属性 | 取值 |
|---|---|
| 侧别 | 窗口**左缘**（与侧边栏同侧，符合「这是导航面的一部分」的直觉） |
| 宽度 | `360.dp`（新常量；比侧边栏展开宽 `SideNavigationExpandedWidth = 220.dp`（`YanamixNavigationScaffold.kt:185`）宽，因为队列行要在一行里放下标题 + 类型/季集 + 服务器名） |
| scrim | 覆盖**整个窗口**（含底部导航栏），沿用竖屏 Drawer 的既有做法（`YanamixNavigationScaffold.kt:636-659`） |
| 动效 | 左侧滑入 + 淡入（`slideInHorizontally(initialOffsetX = { -it })` + `fadeIn()`，同 `:660-665`） |
| 面板质感 | **跟随侧边栏**（v1.6）：非毛玻璃 = 不透明抬升面（`surface + tonalElevation = 1.dp` 的等价色），毛玻璃 = `background @ sidebarScrimAlpha` 遮罩。实现 = `Modifier.navigationOverlaySurface`，经导航壳的 `overlay` 槽位进入 frosted 上下文 |
| 状态 | **一份 `syncSheetOpen: Boolean`**，横竖屏共用；不做「横屏一份、竖屏一份」 |
| 返回键 | 关闭 sheet（app-shell 的 `systemBackHandler` LIFO 槽位，范式同 `App.kt:1368` 的 `systemBackHandler(sidebarSorting) { … }`） |
| 导航切换 | 自动关闭（`nav.activeTab` / `nav.currentRoute` 变化即关） |

> **v1.4 修订（2026-09-17，.4 落地）**：上表「返回键」一格的「LIFO 槽位」**说得不够**，实施时按实测补正。
> `systemBackHandler` 是实现方注入的 `@Composable (enabled, onBack) -> Unit`：Android 两端注入 AndroidX
> `BackHandler`（`app/android-mobile/.../MainActivity.kt:38`、`app/android-tv/.../MainActivity.kt:39`），
> 桌面走默认空实现（`App.kt:301`，**桌面没有系统返回键**，sheet 靠点击遮罩关闭）。`BackHandler` 经
> `OnBackPressedDispatcher.onBackPressed()` 取**最后注册且启用**的回调，而深层子树的槽位注册更晚 ⇒
> **只靠 LIFO 会让播放器 / 毛玻璃预览的槽位压过顶层 sheet 槽位**。故沿用本仓既有做法（播放器槽位上的
> `!sidebarSorting` 是先例）：顶层注册 + **深层槽位显式让位**，两处深层槽位都加了 `!syncSheetOpen`。
> 后来的维护者若删掉这两处让位条件，「sheet 打开时按返回键只关 sheet」会在那两个页面上静默失效。
>
> 同时裁定：**不给 sheet 加任何延时**。竖屏点「同步」后 Drawer 收起（foundation 的选项点击处理里已自行
> 收起）与 sheet 滑入同帧并发；两者同在左缘的观感留 .5 真机判定，若不可接受，再由 foundation 提供
> 「Drawer 退场完成」信号驱动（仍无计时器），不在 .4 做。

> **v1.6 修订（2026-09-17，.6-B 真机返修）**：上表新增「面板质感」一行。真机缺陷 #10 是
> **面板是一块纯灰平面、与侧边栏的磨砂不是一套**。机制（已核实）：本仓「浮层跟随侧边栏质感」的唯一
> 实现是 `Modifier.navigationOverlaySurface`（`YanamixNavigationScaffold.kt:287-303`），它读
> `LocalNavigationFrosted` —— 那个 `staticCompositionLocalOf` **只在该函数内部的
> `CompositionLocalProvider` 里被 provide**（`:594-597`）。`.2` 把 `YanamixSideSheet` 写成通用
> 组件、`.4` 把它放在导航壳**外面**的同一个 `Box` 里（z 序在壳之上），于是它读到的永远是默认上下文
> （`alpha = 0`）⇒ **结构上不可能**跟随毛玻璃。
>
> 修法（两处，缺一不可）：
> 1. **导航壳新增 `overlay: @Composable BoxScope.() -> Unit = {}` 槽位**，在
>    `CompositionLocalProvider` **之内**、`when (layout)` 整块**之后**调用 ⇒ 既拿得到 frosted 上下文，
>    又压在内容区 / 底部栏 / 竖屏 Drawer 之上。默认空 lambda，既有调用点零改动。
>    **不**把 `LocalNavigationFrosted` 放宽为 public：那会让任何外部组件都能读一个语义上是「导航壳内部
>    呈现状态」的局部量，且把「浮层必须画在壳内」这条几何约束悄悄抹掉。
> 2. `YanamixSideSheet` 面板底色改 `Modifier.navigationOverlaySurface(shape = RectangleShape,
>    baseColor = MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp))`，`Surface` 自身
>    `color = Color.Transparent` 并去掉 `tonalElevation`（否则两层同画会把抬升色与磨砂遮罩叠两次）。
>    `baseColor` 取 `surfaceColorAtElevation(1.dp)` 而不是 `surface`：**非毛玻璃观感逐字不变**这一条
>    由渲染测试的**对照面**钉住（就地再画一块旧式 `Surface(tonalElevation = 1.dp)`，两者像素必须相等），
>    而不是靠人眼。
>
> **本仓对「跟随侧边栏质感」的定义**：透出的是侧边栏同款遮罩 + 其下的内容，**不做**真正的
> 「模糊页面内容」（`Modifier.blur` 在 Android 12 以下不可用）。这与媒体库页服务器胶囊浮层
> （`LibraryScreen.kt:841-847` 用的同一个 modifier）是同一份契约。
>
> 副作用：`App.kt` 的 `YanamixSideSheet` 从外层 `Box` 移进 `overlay` 槽位。**这个位置是质感契约的
> 一部分**——放回壳外不会报错，只会静默退回纯色平面。

**触发点按形态分工**（同一个 sheet，两种到达方式）：

- **横屏**：左侧 Sidebar 底部的工具区（「设置」所在区）内新增「同步」项，点击直接开 sheet。
- **竖屏**：底部导航**不含**「同步」项（见决策 G），故须先点左上角悬浮按钮
  （`PortraitNavigationAction`，定义在 `YanamixNavigationScaffold.kt:964`，调用点 `:622`）展开 Drawer，
  在 Drawer 内点「同步」；**Drawer 先收起，sheet 再滑出**。

**为什么自绘，不用现成组件：**

- **Compose M3 没有 `SideSheet` 组件。** 依据：本项目锁定的 `material3 = "1.11.0-alpha07"`
  （`gradle/libs.versions.toml:26`）的 desktop artifact 内**零个** `SideSheet` 类
  （对 `material3-desktop-1.11.0-alpha07.jar` 的条目枚举，`sidesheet` 命中数 = 0；同 jar 内
  `BottomSheet*` / `NavigationDrawer*` 均在）。故「用 M3 的 SideSheet」这条路不存在。
- **不用 `ModalNavigationDrawer`。** 该组件在 M3 里存在（同 jar，6 处命中），但**全仓零使用**。
  它是「带手势与预测性返回的抽屉容器」，会自带一套自己的 scrim / 手势 / 关闭语义，与现有导航壳
  **已有的手写覆盖层**（`:638-665` 的 scrim + `AnimatedVisibility` + `SideNavigation`）并存时，
  两套关闭手势与两套 scrim 会互相打架。既有竖屏 Drawer 已经用自绘覆盖层解决了同一个问题
  （整窗 scrim + 左滑入 + 点击遮罩关闭 + 拖动关闭），新 sheet 沿用同一形状，不引入第二套机制。

> **v1.2 修订（2026-09-16，.2 落地）**：上面这句「沿用同一形状」**不含拖动关闭**。.2 实现的
> `YanamixSideSheet` 只搬了 scrim / 左滑入 / 点击遮罩关闭三项；Drawer 的拖动关闭
> （`YanamixNavigationScaffold.kt:464` 的 `portraitNavigationDragOffsetPx` + `:762-792` 的
> 水平拖拽手势）**没有搬**。理由：拖动关闭不在本决策 E 的属性表里（该表只列了侧别 / 宽度 / scrim /
> 动效 / 状态 / 返回键 / 导航切换），而它需要自己维护拖拽偏移、回弹阈值与取消语义——在 .5 真机走查
> 确认「左滑关闭」确实是用户对这一层的预期之前，不先加一条自己要养的输入路径。原文保留不改，
> 待 .5 结论出来后再决定是补齐还是把这条差异固化进决策 E。
- **不是 route。** 登记为 route 会把它变成「目的地」，进而需要：进 per-tab 回退栈、参与
  tab 高亮推导、切服时被清栈、出现在导航地图的目的地表里。它实际上是**当前页面上的一层临时视图**，
  关掉后用户还在原页面原位置，这正是不该进栈的形态。

### F. 异常提示：新出现的失败一次性提示，去重按 id 集合

- **Failed 新出现**：一次性 Snackbar「N 项更改同步失败 · 查看」，动作「查看」= 打开 sheet。
- **Blocked 沿用 P4f 的既有提示**（`App.kt:1280-1297` 的 `showBlockedServerPrompt`），
  但动作标签从「重新登录」改为「**查看**」，动作改为打开 sheet；重新登录的入口保留在 sheet 内
  的分组头（该服务器分组显示「重新登录」并跳转服务器管理页）。
- **去重范式**：与 `App.kt:1315-1318` 的 `announcedBlockedServers` 同形——持一个
  `remember { mutableStateOf(emptySet<Long>()) }` 的 id 集合，`LaunchedEffect` 里做差集，
  只对**新增**的 id 提示，随后把集合置为当前值。这样反复重组不会重复弹，且不依赖时间窗。
- Snackbar 消息用 `AppSnackbarMessage`（`AppSnackbar.kt:50-57`）的 `dedupeKey` + `actionLabel`。

### G. 入口：导航项加 badge 字段，新增 Bottom 区动作项

1. `YanamixNavigationItem`（`YanamixNavigationScaffold.kt:162-170`）新增 `badge` 字段
   （可空；含档位与数字），默认 null ⇒ 既有调用点零改动。
2. **新增 Bottom 区项「同步」**，置于「设置」之前。现状：`NavId`（`App.kt:3088-3097`）无同步项，
   「设置」是唯一的 `placement = YanamixNavigationPlacement.Bottom` 项（`App.kt:3155-3161`）。
3. **该项是「动作」不是「目的地」**：
   - `navRouteFor(id)` 对它返回 `null`——与 `NavId.Cache` 的既有分支同形（`App.kt:3164-3173`，其中
     `:3171` 为 `NavId.Cache -> null`）。
   - 点击时**不切 tab**、不改 `activeTab`、不动任何标签栈；其 `onItemSelected` 分支只把
     `syncSheetOpen` 置 true。
   - 因此它**不出现在导航地图的目的地表**里（那是对 route 的登记）。
4. **不进 `compactItems`**：`compactNavigationItems`（`App.kt:1229-1233`）当前只放
   ServerManagement / Library / Cache；同步项不加入，理由是竖屏底部栏席位有限（Material ≤5）且
   同步是**低频查看**动作而非高频切换入口——竖屏经 Drawer 两跳可达即可。
5. **悬浮按钮聚合 badge**：竖屏 `PortraitNavigationAction`（`:964`，调用点 `:622`）显示
   **Bottom 区各项 badge 的最高档**，使 Drawer 收起状态下积压/失败仍可被发现。这与「抽屉里的项
   自己带 badge」配合：收起态看按钮，展开态看具体项。

### H. 缓存占位隐藏（同批）

现状：`NavId.Cache` 项以 `enabled = false` + `disabledLabel = "未接入"` 的**显式不可用占位**
出现在导航面（`App.kt:3147-3154`），并同时是 `compactItems` 成员（`:1229-1233`）。

**决策：隐藏它。** 保留 `NavId.Cache` 常量与 `navRouteFor` 的 null 分支不删，便于日后接入时
只改渲染层。

**不做配套登记**：不为这次隐藏新建 ADR、不提 change proposal、不写 follow-up 条目（用户裁定）。
本 ADR 的 H 节与三份契约文档里的「已隐藏」标注即为全部记录。

## 明确不做

- **冲突态**：队列模型里不存在（决策 C），不显示 conflictCount、不做裁决 UI。
- **时间防抖**：badge 不做「积压超过 N 秒才显示」之类的延时/去抖。判据只有真实状态
  （离线 / blocked / 退避中），加时间窗只会让真实积压晚出现。
- **InFlight 撤销**：决策 A。
- **独立页面 / route**：决策 E。
- **side sheet 的 Expanded 双栏 / list-detail 容器**：不做宽屏双栏、不做「列表 + 详情」两级容器。
  360.dp 单栏，行内展示足够信息。

## i18n

本功能**全部**新增用户可见文案（导航项标签「同步」、sheet 标题、分组头、空态、行内状态词、
按钮「取消」「重试」「丢弃」「清空」「查看」「重新登录」、确认框正文与「N 项正在发送，不会被清除」、
Snackbar 文案、无障碍 `contentDescription`）一律经 `AppDisplayLanguage` 分支提供
（范式：`App.kt:3080-3230` 的 `appShellStrings()` 一族 `when (this)`，以及
`ui/foundation` 的 `AppDisplayText`）。**不得硬编码单一语言**——与 AGENTS.md 的国际化前提一致：
当前即使只支持简体中文锁定，也必须保留唯一语言入口。

## 验证（计划）

完整清单见 [`docs/stages/stage-sync-center-plan.md`（归档索引）](../../archive.md#source-b61652e4185e7d98cb690ec949bbfe4b7cb3530b)，此处只列判据形状：

- **数据层（.1）**：主判据是**行为级**的——取消一条 Pending 收藏后，`observeFavorites` /
  `observeDetails` 回服务端确认值（**不是**断言「行没了」）。护栏：InFlight 取消返回 false 且行不动；
  清空不动 InFlight；backlog 判据四态表逐条；取消与 `markInFlight` 同锁。
- **foundation（.2）**：`YanamixSideSheet` 渲染测试 + badge 三档渲染；「与现有侧边栏视觉/间距/选中态
  一致」写成快照或布局断言，不靠人工目视。
- **feature（.3）**：`SyncCenterStateHolder` 的订阅次数（SubscriptionCount 范式，同
  `FavoritesSubscriptionCountTest` 一类）与空态区分。
- **接线（.4）**：`DataModuleTest` 的生产接线断言（范式 `DataModuleTest.kt:75-92`）。
- **门禁（.5）**：全量三任务对齐基线；真机清单见 stage plan（桌面 + 手机各一遍，
  含断网取消回退、清空、联网收敛、制造 404、Blocked 分组头、竖屏 Drawer→sheet→返回键）。

## 修订记录

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-09-16 | v1.0 | 建立决策：待同步队列的可发现界面定为 **side sheet 覆盖层**（非 route / 非页面）；取消语义 = Pending 删行、InFlight 不可取消、清空不动 InFlight；UI 跟随即 SQL 派生不做手动通知；统一状态源 `SyncUiState`（三输入，无 conflictCount）；badge 三档判据（Blocked > Failed > Backlog），零定时器零新阈值；自绘覆盖层而非 `ModalNavigationDrawer`（M3 1.11.0-alpha07 无 `SideSheet`）；失败提示与去重范式；入口 = 导航项 `badge` 字段 + Bottom 区动作项 + 悬浮按钮聚合 badge；同批隐藏缓存占位（不建 ADR/提案/follow-up） | 用户 2026-09-15/16 裁定推翻 ADR-0068 §11「不新建待同步列表页」。该节自陈的「已知可发现性代价」只覆盖 Blocked 一种状态，Failed 与离线积压缺全局入口。全部 file:line 在本单逐条复核；与工单不一致处已在提交报告中登记 |
| 2026-09-16 | v1.1 | **转 Accepted 并落地 .1 数据层**（决策 A / B / C / D）。①**受影响行数的取数路径实测选定 `SELECT changes()`**：SQLDelight `2.0.2` 对 DELETE 生成的函数签名是 `public fun cancelPending(id: Long)` → **返回 `Unit`**，其 `driver.execute(...)` 的 `QueryResult<Long>` 被 generated 代码丢弃（`PendingOperationQueries.kt`），故走不了 `.value > 0`；改为在同一 `cache.transaction { }` 内、紧接删除语句执行新增的 `selectChanges: SELECT changes();`。②决策 D 里 Backlog 的第三个条件「该行服务器 ∈ blockedServerIds」在最终计算中**被 Blocked 档吸收**（blockedServerIds 非空即已返回 Blocked），实现按吸收后的等价形式写，不留恒假分支。③`SyncQueueObserver.state` 定为 `SharedFlow`（`shareIn(Eagerly, replay = 1)`）而非带初值的 `stateIn`：初值只能伪造一个「空队列」快照，会让 .3 要求的「未读到 vs 队列为空」两个状态再也分不开。④实现文件：`PendingOperationStore.kt` 的 `cancelPending`/`clearQueue`、`PendingOperation.sq` 的五条语句、新建 `SyncQueueObserver.kt`、`DataModule.kt` 注册（**不加 `createdAtStart`**） | 本单逐条复核工单预判：`cache.driver` 在本仓**不存在**（`YanamixCache` 是 generated interface，无 driver 访问器），主判据的红侧因此改用两条互补变异（见 `docs/fix-reports/sync-center.md` .1 节）。红绿证据、@Test 台账与偏差登记均在该 fix report |
| 2026-09-16 | v1.2 | **落地 .2 foundation**（决策 E 的组件、决策 G 的 badge 渲染部分）。①`YanamixSideSheet`（`shared/ui/foundation/.../component/YanamixSideSheet.kt`，新建）：`open` / `onDismissRequest` / `scrimContentDescription` 三个参数，形状逐项沿用竖屏 Drawer 覆盖层（`YanamixNavigationScaffold.kt:677-704`），复用**同一个** `PortraitNavigationScrimColor`（该常量由 `private` 放宽为 `internal`，不复制第二份；现位于 `:230`）；面板宽 `SideSheetWidth = 360.dp`（`internal`），`tonalElevation` 与侧边栏非毛玻璃态同档取 `1.dp`（`:1374`）。②**badge 的严重度三档在 foundation 侧的通用命名定为 `YanamixNavigationBadgeSeverity.Notice / Failure / Critical`，声明顺序即优先级**；到同步业务三态的映射由调用方写死：**Backlog → Notice、Failed → Failure、Blocked → Critical**（.4 接线按此表；本 ADR 决策 D 的 `Blocked > Failed > Backlog` 与枚举序 `Critical > Failure > Notice` 同序）。③**`count <= 0` 与 `badge == null` 同效：不渲染角标**（数字 0 没有语义）。④**不做拖动关闭**：竖屏 Drawer 的 `portraitNavigationDragOffsetPx`（`:464`）拖动机制未搬入 sheet——拖关不在决策 E 列出的属性里，且它需要自己维护偏移量、回弹与取消语义；待 .5 真机走查确认该手势确为用户预期后再按 Drawer 形状补齐。⑤三条渲染路径复核为**两处渲染点**：`BottomNavigation` 的 `NavigationBarItem` 图标槽与 `SideNavigationActionSurface` 的图标槽；横屏侧边栏与竖屏 Drawer 共用后者（同一函数），不是第三处。⑥实现文件：新建 `YanamixSideSheet.kt`、改 `YanamixNavigationScaffold.kt`（新增 `YanamixNavigationBadge` / `YanamixNavigationBadgeSeverity`、`YanamixNavigationItem.badge`、`BadgedNavigationIcon`、`PortraitNavigationAction` 的聚合 badge 参数） | .2 实施落地。本行与决策 E 的 v1.2 修订注里的 file:line 均为 **.2 落地后**口径（该文件在本单净增约 24 行；同文件 v1.0 正文里的行号保留当时的改动前口径，不追改）。三档映射必须写死在 ADR 里，否则 .4 接线时实施层会自行发明一套同义异名的档位名（与 .1 记录 `SyncUiState`→`SyncQueueObserver` 的命名对应同一考虑）。红绿证据、变异矩阵与预判偏差（含「`badge ?: Notice(0)` 兜底**不**产生红」「三条渲染路径实为两处」）见 `docs/fix-reports/sync-center.md` .2 节 |
| 2026-09-17 | v1.3 | **落地 .3 feature**（决策 A / C / E / F / G 的界面侧）：新建 `shared/feature/sync-center`（`SyncCenterStateHolder` / `SyncCenterUiState` / `SyncCenterContent`，`.3` 段尾「实施记录（v1.3）」给出完整接口与裁定）。五条与工单不同的实现裁定：①**状态源按 `Flow<SyncQueueSnapshot>` 注入**（生产唯一来源仍是 `SyncQueueObserver.state`，.4 直接传它），**动作面收成 `SyncQueueActions` 四动作接口**（`cancel`/`retry`/`discard`/`clearQueue`，均不返回结果）+ 一个委托适配器——该适配器文件是本模块**唯一**允许出现 `PendingOperationStore` / 缓存 / sqldelight 的地方；②**确认框正文的「N 项正在发送，不会被清除」与 `InFlight` 行状态词共用同一个文案属性**（不写两份），且 **N = 0 时那句不显示**（没有在途行时它是噪音）；③**摘要缺失行不显示类型**——`RowSummary.Missing` 不带类型字段：`CachedMediaItem.title` 与 `type` 同属一行且均 `NOT NULL`，LEFT JOIN 未命中即整行缺席、两列同时为 null，「类型（若有）」在当前 schema 下恒为「无类型可显示」；④`confirmClear()` 在确认框不可见时**不转发**清空（批量且不可撤销的动作只能由一次真实确认触发）；⑤holder **不设 `clock` 参数**——.3 的判据里没有一项需要时间（「等待重试」按 `next_attempt_at != null` 判定，退避到期的推进者是同步器，界面不计时），加一个无人消费的时钟参数属死参数 | .3 实施落地。另登记两条**不实施**项：`Content.isOnline` 与 `RowUi.kind` / `attemptCount` 已按工单进入状态模型但 .3 无渲染消费方（.4/后续如需离线提示或「改动类型」文案再接线）；`clearQueue` 的删除行数（.1 为「确认框如实报数」而返回）在 .3 的确认框规格里没有消费方。红绿证据、变异矩阵与预判偏差见 `docs/fix-reports/sync-center.md` .3 节 |
| 2026-09-17 | v1.5 | **真机返修 A：角标判据去闪烁**（决策 D）。Backlog 判据从「存在 `Pending` 行且至少一行在退避窗口内（`next_attempt_at > now`）」改为「存在**尚未成功**的行（`Pending` / `InFlight`），且至少一行**离线**或 `last_error_kind != null`（已失败过一次）」。删除时钟依赖 ⇒ `SyncQueueObserver.clock` 参数零用点、**已删除**；`attentionOf` 入参 `pendingRows`（仅 Pending）→ `unsettledRows`（Pending + InFlight）。决策 D 段首加 v1.5 修订注，「为什么这天然没有闪烁」段加补注（原文均保留，该段的结论只对首次尝试成立） | 真机缺陷 #1：重试周期角标闪烁——`markInFlight` 让行不再是 `Pending`，旧判据当场不命中 ⇒ 熄灭；下一次 `markRetry` 又点亮。新判据是旧判据的**严格超集**（`markRetry` 必写非空 `last_error_kind`，`markInFlight` 不清它），唯一熄灭路径是 `markSucceeded` 删行。红绿证据、变异与 @Test 台账见 `docs/fix-reports/sync-center.md` .6-A 节 |
| 2026-09-17 | v1.6 | **真机返修 B：side sheet 面板跟随侧边栏毛玻璃**（决策 E）。①导航壳新增 `overlay: @Composable BoxScope.() -> Unit = {}` 槽位，在 `CompositionLocalProvider` 之内、`when (layout)` 之后调用（默认空 lambda，既有调用点零改动）；**不**把 `LocalNavigationFrosted` 放宽为 public。②`YanamixSideSheet` 面板底色改 `Modifier.navigationOverlaySurface(RectangleShape, surfaceColorAtElevation(1.dp))`，`Surface` 自身透明 + 去 `tonalElevation` + 显式 `contentColor = onSurface`。③`App.kt` 把 sheet 从外层 `Box` 移进 `overlay` 槽位（其余接线不动）。决策 E 属性表加「面板质感」一行并加 v1.6 修订注 | 真机缺陷 #10：面板是纯灰平面。`LocalNavigationFrosted` 只在导航壳内部 provide，`.4` 把 sheet 放在壳外层 ⇒ alpha 恒 0 ⇒ 结构上不可能跟随毛玻璃。位置是该契约的一部分：放回壳外不报错、只静默退回纯色。红绿证据、像素探针与变异见 `docs/fix-reports/sync-center.md` .6-B 节 |
| 2026-09-17 | v1.4 | **落地 .4 app-shell 接线**（决策 E / F / G / H 的壳层部分）：`syncSheetOpen` 一份（`rememberSaveable`）；「同步」项进导航面 Bottom 区（横屏侧边栏 / 竖屏 Drawer），点击只开 sheet；`systemBackHandler(syncSheetOpen)` 关闭；导航切换自动关；新 Failed 行一次性提示；Blocked 两处提示动作改「查看」；同提交隐藏缓存占位。五条与工单不同的实现裁定：①**返回键仲裁不能只靠 LIFO**——Android 端注入的是 AndroidX `BackHandler`，`OnBackPressedDispatcher` 取「最后注册且启用」的回调，而深层子树的槽位（毛玻璃预览、播放器）注册更晚，故按本文件既有约定（播放器槽位上的 `!sidebarSorting` 是先例）给这两处深层槽位加 `!syncSheetOpen` 显式让位；桌面端注入的是默认空实现，**桌面没有系统返回键**，sheet 靠点击遮罩关闭；②**不加任何延时**（Drawer 收起与 sheet 滑入同帧并发）——两者同在左缘的观感留 .5 真机判定，若不可接受再由 foundation 提供「Drawer 退场完成」信号驱动（仍无计时器）；③`showBlockedServerPrompt` 末尾那条无条件的 `requestServerLogin` **保留**：它是「用户在 Blocked 期间主动发起写操作」（`runBlockedAction`）的既有 P4f 行为，不是 Snackbar 动作，本决策只改 Snackbar 的动作标签与去向；④`strings.relogin` **不删**——它仍有其它用点（`ServerReloginContent` 的 actionLabel），不是零用点字段；⑤新增的失败提示用**新的**文案属性 `syncFailedTemplate`（「N 项更改同步失败」），不动既有的、零消费者的 `syncFailedSummaryTemplate`（「有 N 条同步失败记录」）——AGENTS.md 的 i18n 前提是已写文本不改，即便它当前无人引用 | .4 实施落地。返回键的仲裁依据必须写进本决策：只写「LIFO」会让后来者以为 sheet 的顶层槽位天然优先，从而删掉那两处让位条件、把「返回键关 sheet」在播放器/预览页上悄悄打破。偏差登记（含 `Module.mappings` 这一 Koin 内部 API 的取用）见 `docs/fix-reports/sync-center.md` .4 节 |
| 2026-09-17 | v1.7 | **真机十一条清单结果落档 + 规划侧收口**。用户逐条走查并给出结果（表见下），其中第 1 条首测不过（重试期角标闪烁）→ `.6-A` 返修 → 复测过；第 10 条行为过但首测要求质感对齐 → `.6-B` → 复测过；第 6/7/8 条待用户自建服务端补测；**第 9 条只勾桌面**（`.6-B` 后手机未复测，桌面无系统返回键）。开放项裁定：并发动画**接受**、拖动关闭**不做**、面板与侧边栏重叠条「双遮罩更白」用户复测未提异议（归后续 UI 打磨）。状态行附注改为剩余四项 | 真机结果必须原样落档：它是本 ADR 全部决策唯一的端到端证据来源。第 9 条**刻意不下勾**——`.6-B` 改的是渲染位置，Android 的返回键与 `Drawer→sheet` 两条路径在改动后**没有任何证据**，勾上等于把「未验证」写成「已通过」。第 10 条的「整体 UI 仍粗糙」由用户裁定**不属本阶段验收项**，故只记不追 |
| 2026-09-30 | v1.8 | **交付边界调整（中变更）：本 ADR 实现冻结，后续修改后置合并后。** 状态行加 v1.8 修订注：「剩余四项」中第 4 项「分支合并 —— 等 UI 打磨完成后再合」标记 **已废弃 / Superseded**（原文保留），本分支合并不再以同步中心 UI 打磨为前置；第 1 项（UI 打磨）注明时机改为合并后另行处理、**未完成不勾**；决策 A–H 与全部已归档测试 / 真机结果不变。对应登记：`docs/stages/stage-sync-center-plan.md` v1.10、`docs/stage-follow-ups.md` 待分配新增条目、`docs/fix-reports/local-first-branch-closeout.md` D1 改「已裁定」+ BR.2 章节 | 用户 2026-09-30 裁定「同步中心在本分支不再修改，合并后另行修改」。本 ADR 的决策层（A–H）不受影响，故不新增决策、不新建 ADR；只更新交付边界与合并前置条件。分类依据与全部锚点见 closeout 报告的 BR.2 章节 |

**真机十一条结果表（用户 2026-09-17 提供，原文）**

| # | 结果 | 处置 |
|---|---|---|
| 1 | 首测不过（重试期角标闪烁）→ `.6-A`（`9936ed5d`）返修 → **复测过** | 关闭 |
| 2 / 3 / 4 / 5 / 11 | 过（11 于桌面触发的竖屏 UI 复确认） | — |
| 9 | 过（首测）；`.6-B` 把 sheet 移进壳内后**手机未复测**，桌面无系统返回键 ⇒ 「返回键关 sheet」「Drawer→sheet」两路径无 `.6` 后真机证据 | 复选框**不勾**，注明「桌面已验、Android 路径待验」 |
| 10 | 行为过；首测要求质感对齐 → `.6-B`（`725cd1a4`）→ **复测过**；用户判 side sheet 整体 UI 仍粗糙，**后续打磨由用户直接与执行层进行，不属本阶段验收项** | 关闭 |
| 6 / 7 / 8 | 待用户自建服务端（follow-ups 已登记） | 不勾 |
| 开放项 | 并发动画：接受；拖动关闭：不做；面板与侧边栏重叠条双遮罩更白：用户复测未提异议，归入后续 UI 打磨 | 关闭 |
