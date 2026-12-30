# ADR-0068：本地优先写入 —— 待同步队列与派生覆盖层

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0068-local-first-write-queue-and-overlay.md`，原SHA`b95671c870629749f9aaa29c8c146e414d482c77ea2a1b375611ec68dfc4d5ce`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[local-membership.md](../../../development/data/local-membership.md)、[request-cache-lifecycle.md](../../../development/data/request-cache-lifecycle.md)、[sync-center.md](../../../architecture/sync-center.md)。


<!-- migration-b4-review:start -->

## B4来源裁定与当前归属（2026-10-04）

本批以`a49bfae6`审定来源；当前规则见[local-membership](../../../development/data/local-membership.md)、[request-cache-lifecycle](../../../development/data/request-cache-lifecycle.md)、[sync-center](../../../architecture/sync-center.md)。原状态、决定、修订、失败与验收正文保留；部分替代不宣布整份失效。

实体FIFO/队列意图/Blocked/无限次数由现规则承接；旧全局指示器/无队列页被后续UI与0072取代，不恢复通用GET重试。

读取范围及旧引用定位见[本批审计（归档索引）](../../archive.md#source-ad288b78c15cf70173226505de16576d099632b6)与[迁移映射（归档索引）](../../archive.md#source-64b57de1f3cdec771aa834ea7a4a8de35bae802b)。原Stage/Trellis/GO/旧执行命令不自动生效；本批不重跑业务、平台、性能或许可验证，不把原“已完成/待验”改成当前全通过。
<!-- migration-b4-review:end -->

- 状态：**Accepted / Implemented (P4f，2026-09-05)——P4a–P4f 已完成：收藏、已看与播放进度本地优先写入、覆盖层、生产生命周期门禁、取消传播、401/403 服务器级 Blocked、失败可见性与显式重试/丢弃均已落地；列表成员关系仍归 P5。**
- 日期：2026-08-30
- 阶段：本地优先数据层重构 **P4**（需 P1 / P2 / P3 全部就位）
- 关联：需 [ADR-0065](0065-user-state-single-local-authority.md)（单一权威点使覆盖层只需一处 JOIN）、
  [ADR-0066](0066-reactive-read-boundary-and-resource-type.md)（写本地后立即驱动 UI）、
  [ADR-0067](0067-storage-foundation-persistent-migrations-gc-roots.md)（持久目录 + 真迁移 + GC 根）；
  兑现 `.trellis/spec/backend/network-retry-cache-governance.md` §3 从未实现的错误分类；
  为 [ADR-0070](0070-transitional-cleanup-scope-and-exit-criteria.md) §5 提供删除前置（错误映射断言）
- 提案：[`local-first-data-layer-redesign.md`（归档索引）](../../archive.md#source-ab29bab775dfc9889c6be50e6129cde8362aeb5f)

> **P4a 实施边界**：新增 `PendingOperation` 表与 `2.sqm` 迁移；状态持久化为 `Pending` / `InFlight` / `Failed`，成功通过删除行表达；同 `coalesce_key` 的 Pending 操作原地替换，InFlight 产生后继；按 `(server_id, user_id, entity_id)` 分桶并保证实体内 FIFO、桶间并行；重启将 InFlight 重置为 Pending。待同步实体通过纯 SQL 根集合保护，登出保留队列、删除服务器显式丢弃，跨用户按复合 scope 隔离。本段不接任何收藏、已看或播放进度生产写入口，也不实现覆盖层 JOIN、退避排空、错误分类或失败 UI。

> **P4b 实施边界**：`EmbyErrorMapper` 显式区分瞬时（5xx / 网络 / 超时来源）、永久（400 / 404）和鉴权（401 / 403），`statusCode` 参与域映射；`DomainError` 增加网络、响应和存储失败变体，`PartitionRetryEligibility` 只接受网络与 5xx 响应。`CachingMediaRepository` 已有 `InvalidSession`、网络、5xx/4xx 响应的仓储级断言；任意非取消存储异常映射为不可重试 `StorageFailure`，资源约束违规映射为 `Validation`。本段不接同步器消费者、不实现读路径自动重试、不改变队列表 schema。

> **P4c 实施边界（2026-09-03，历史记录）**：当时 `CachedMediaUserState.selectEffectiveByMediaIds` 以确认行与
> `Pending`/`InFlight` 收藏行的并集为候选集合，单处 `LEFT JOIN PendingOperation` 派生覆盖层；`Failed`
> 行被排除。`setFavorite` 只写队列并立即返回，确认层仅由刷新/同步成功写入；同步器按实体桶复用
> `drainBucket`，由 `NetworkMonitor` 唤醒并沿用 2s/×2/30s 曲线，不设尝试上限。响应接收时刻用于
> 乱序保护。P4c 数据层验收已覆盖冲突窗口、Failed 回退/重启、离线自动排空、完整虚拟退避、
> 乱序/幂等、GC 与查询/请求计数；P4d 随后补齐了 `markWatched`/`markUnwatched` 与 Blocked。
>
> **本 ADR 记录的是决策与分段实施状态。** P4a–P4f 均已执行；P5 仍负责列表成员关系，P7 负责过渡期清理。

## 背景

### 全部用户写入都是服务端优先、无队列、失败即丢

| 写入 | 本地 | 服务端 | 失败后 |
|---|---|---|---|
| `setFavorite`（`:492-518`） | 服务端成功**之后**写 `CachedMediaUserState` | 先 | 不写本地，返回 `Failure` |
| `markWatched` / `markUnwatched`（`RealMediaUserDataUseCase.kt:33-66`） | **完全不写** | 唯一动作 | 返回 `Failure` |
| 播放进度（`DefaultPlaybackSessionManager`） | **完全不写** | 唯一动作 | 见下 |

`RealMediaUserDataUseCase` 的构造参数里**根本没有 `YanamixCache`**——它在结构上就写不了本地。

### 一条 A 级缺陷：失败的 start 上报会让整场播放的进度既不入本地也不入服务端，且返回 `Success`

`started` 只在 `reportStarted` 成功分支置 `true`（`:80-86`）。而在 `!started` 时：

- `stopStartedSession`（`:165-169`）、`close`（`:135-139`）、`closeForReplacement`（`:151-154`）
  三处**都直接清 session 并 `return DomainResult.Success(Unit)`，不发终态上报**。
- 桥层 `PlayerPlaybackEventBridge` 的 `started` 镜像标志在 `false` 时跳过全部进度上报（`:41`、`:116`）。

⇒ **一次失败的 start 上报，静默地让整场播放的续播位置既不入本地、也不入服务端，
而每一次调用都返回 `Success`。** 这是 AGENTS.md 明令禁止的伪造成功状态，且发生在数据丢失路径上。

### 全仓无离线能力

`NetworkMonitor` 的**唯一**生产消费者是诊断页的一行字符串
（`App.kt:643` 收集 → `:2019` → `toDiagnosticsText()` → `DiagnosticsRoute.kt:106`）。
全仓**零** outbox / 队列 / 待同步表（`Outbox|PendingOperation|SyncQueue|...` 全部零命中）。

### 错误分类不存在，重试只在读路径

`EmbyErrorMapper`（47 行）只特判 401 / 403，**其余一律 `ResponseFailure`**。
`statusCode` 被保留但**从未被任何重试逻辑读取**。
`DatasourceDomainMapping.kt:6-13` 进一步把 `NetworkFailure` 和 `ResponseFailure` **一起**映射成
`ExternalFailure` ⇒ **域层分不清「本地 SQLite 挂了」「网络不通」「服务端返回 404」**，
而 `PartitionRetryEligibility` 把三者一律判为可重试。

`RetrySpec`（3 次、2s/×2/上限 30s）**只在 UI 读路径使用，写路径零使用**。

### 一处结构性障碍

写请求走 `client.sendUnit(...)`，**Emby 返回的 `UserItemDataDto` 被丢弃** ⇒
一次写入**无法自证服务端最终值**。这决定了 §6 的「响应接收时刻」是唯一可得的排序依据。

## 决策

### 1. 覆盖层是派生投影，不存储 —— 这是「陈旧刷新不回退本地修改」的结构性保证

本地当前值 = **服务端确认值 ⊕ 待同步覆盖层**，由一句 `LEFT JOIN PendingOperation` 派生，**不落库**。

刷新**只写确认层**（`CachedMediaUserState`），覆盖层不动。
⇒ **陈旧的后台刷新在结构上不可能回退尚未同步的本地修改**——
不是靠「比较时间戳后决定不覆盖」这种可能写漏的判断，而是因为它根本写不到那一层。

这直接回应本轮任务的硬约束：「尤其不得出现后台 refresh 使用旧服务端状态覆盖尚未同步的本地用户修改」。

**能这样做的前提是 ADR-0065**：用户态收敛为单一权威点后，覆盖层只需**一处** JOIN，
全部页面自动获得本地优先。若用户态仍分散在详情 blob 里，就得在反序列化之后再手动叠一遍——
多一条容易漏的路径，且那正是已复现 bug 的所在地。

**能这样做的前提还有单库**（ADR-0067 决策 1）：跨 driver 不能 JOIN。

#### P4c 实测结论（2026-09-03）

- 7 个生产展示读取点均经 `selectEffectiveUserStates`；保留的 4 个 `selectByMediaIds` 调用只服务确认层写入、重投影与同步完成，不构成漏网页面。
- browse 一次快照仍为 4 条 SELECT，详情缓存仍为 2 条；覆盖层进入原用户态 SELECT，没有新增点查或 N+1。
- 冲突窗口测试在刷新飞行中和旧响应落库后均保持本地收藏值；临时移除 CASE 覆盖时测试稳定变红，恢复后通过。

#### v1.11：effective 播放空值的所有权（2026-09-08）

P5 取证中另发现 P4 映射缺陷：SetWatched 已在 effective 覆盖层清空播放列，CacheMappers 却
逐列用 Elvis 回退到 CachedMediaItem 的 legacy 值，复活旧进度。已确立 effective watched
状态时，同一投影拥有 position/duration/lastPlayed 三列，包含有意清空的 null；只有尚未确立
effective watched 状态时才保留既有 legacy 兼容路径。该修复只修字段权威性，不改变列表成员
关系，也不证明当前集会从继续观看移除或下一集会补入，故独立于 G1/G3 提交。

核对 ADR-0070 §2/§2.2：本次不删除 legacy 列、不做 schema 迁移、不移除未知状态的兼容分支，
也不据此认定 P7 删列前置已满足。将来删列仍须按该 ADR 验证独立用户态行、GC 和损坏快照边界。

原始反证：`build/p5-gates/gate-3-ownership-red/after-xml/` 中重放用例读取到被复活的 legacy
30 秒进度；修后同一重放场景在 `gate-3-modules-android`、`full-final` 与 `full-confirmation`
的仓储 XML 中通过。该测试与集级场景共处于后续 G3 取证提交，不能声称本独立提交新增了测试。
完整原始结果、源码哈希及全量失败身份见 gate-3 报告；两轮全量仍有 8/9 项失败，未写成全绿。

### 2. `PendingOperation` 表：与缓存同库，但排除在一切清除之外

四态：`Pending` → `InFlight` → （成功即删 / `Failed`）。

**硬边界**（须写入 spec）：禁止 `DROP`、禁止进入 `SqlCacheLifecycle` 的三处按表清除、
禁止进入引用回收。同时「有待同步操作的条目」**加入**引用回收的根集合（ADR-0067 已铺好该机制）——
否则队列能保住操作，保不住 UI 正在读的乐观值。

### 3. FIFO 范围 = `(server_id, user_id, entity_id)` 内串行、跨实体并行

沿用 `CacheInFlightCoordinator` 的既有形态：按 identity 分桶、每桶一把锁、
桶之间互不阻塞（`:22-23`、`:130`）。

**但语义不同，须写明**：`CacheInFlightCoordinator` 是 **join/dedupe**（后来者等前者的结果），
本队列是 **有序重放**。不能直接复用该类，复用的是它的**分桶形状**。

（另一处先例 `SidebarServerMutationQueue` 是 `Channel(UNLIMITED)` 串行消费，
但**失败即丢弃全部排队命令**——那是对的，因为它们建立在已失败的乐观状态上；本队列不能这样做。）

### 4. 合并：同 `coalesce_key` 且状态为 `Pending` 时原地替换

**进度必须合并**：10 秒节流（`PlaybackReportingPolicy.minimumProgressInterval`）× 2 小时
= 720 行 → 1 行。这是必需项而非优化——逐条持久化会淹没队列。

`InFlight` 的行**不被合并**，而是产生后继（它已经在网络上了）。

**P4e 排序不变量**：同一实体桶内，`PendingOperation.id ASC` 同时表示用户意图先后、effective 覆盖优先级的反向顺序以及同步重放顺序。合并是同事务 DELETE+INSERT，把新意图搬到桶尾并取得新 id；该不变量成立的前提是 `id` 使用 `INTEGER PRIMARY KEY AUTOINCREMENT`，SQLite 删除后不会复用 id。合并保留旧行的 `attempt_count`，避免持续 5xx 下每次进度更新都把退避重置为最短间隔；保留 `created_at_epoch_ms`，因为它表达用户首次表达该意图的时刻，且 pending-only 时间只满足派生行合约，不参与 Resource freshness。曾评估的 `updated_at_epoch_ms` 复用方案被否决，因为 `markRetry` / `markBlocked` 也会更新该列，会静默改变用户意图顺序；独立 `intent_order` 列被否决，因为它会新增一对看似等价但必须长期同步的排序字段。

### 5. 幂等：三类操作全部 set-to-value，重放安全

收藏、已看、进度都是「设成某个值」而非「增减」⇒ 重放两次与一次等价，
**不需要服务端令牌、不需要 revision 号**。

### 6. 唯一需要新增的同步元数据是「响应接收时刻」

明确**不需要**：revision 号、dirty 位、field source、服务端时间戳。

理由：写请求丢弃了服务端响应体（见背景），服务端时间戳拿不到；
而乱序保护只需要知道「这个响应是在我这次本地修改之前还是之后收到的」。

### 7. 退避沿用既有曲线，但**不设尝试上限**，改以 `isOnline` 门控

沿用 `RetrySpec`（2s / ×2 / 上限 30s）。**不设次数上限**——
「飞行模式 3 小时后回到有网」必须能收敛，设上限等于无依据地丢弃用户意图。
排空由 `NetworkMonitor` 门控，这是它**首次获得真实消费者**。

P4c 实测还发现 SQLDelight worker 在 Windows 普通用户环境可能把 sqlite-jdbc native 解压目标解析为不可写的 `C:\WINDOWS`。构建配置通过可配置的 `yanamix.sqlite.tmpdir` 将 `org.sqlite.tmpdir` 指向工作区可写目录；这只是平台权限约束，不改变退避或并发策略。

P4c 同步器测试使用注入时钟与调度器推进，实测曲线为 2s / 4s / 8s / 16s / 30s / 30s；每个 `next_attempt_at_epoch_ms` 到期前重复排空均不增加请求。离线启动同步器后入队为零网络请求，`NetworkMonitor` 状态流恢复在线会自动排空，无 sleep 轮询。

P4c 真机复核随后暴露一处生产生命周期缺口：同步器最初以 Koin 懒 `single` 注册，且没有任何生产获取点，导致 `.start()` 永不执行；按钮只由覆盖层立即变化，在线队列却始终零请求。现已改为 `single(createdAtStart = true)`，并以生产 module eager-definition 红绿测试钉住。修复后 Desktop 真实运行产生收藏 POST/DELETE 200，持久队列表归零。

### 8. 错误分类：扩展 `EmbyErrorMapper`，同时关闭一处规范分歧

分三类：**瞬时**（5xx / 网络 / 超时）→ 退避重试；**永久**（400 / 404）→ 标记 `Failed` 且可见；
**鉴权**（401 / 403）→ 整服务器 `Blocked`。

这**不是新发明**：`network-retry-cache-governance.md` §3 早已规定但从未实现（整节 12 行契约全空）。
实施它同时关闭该处规范分歧。

**但读路径的自动重试明确不做**（决策 17）：现无重试也无证据说造成问题，凭空加属无依据防御性编程。

#### P4d 实施结论（2026-09-04）

401/403 在同步器内提升为以 `serverId` 为键的整服务器 `Blocked`：该服务器全部实体桶停止排空，
其它服务器继续并行。受阻行回到 `Pending` 并保留 `Blocked` 原因元数据，不标记 `Failed`、不删除，
不设置时间阈值、Blocked 超时或重试上限。解除源是 `RealServerRepository` 在 token 与服务器记录
均持久化成功后的 `onSessionUpdated(serverId)` 回调；网络恢复本身不会解除鉴权阻塞。同步器以会话
generation 防止旧会话的迟到 401 在新登录后再次阻塞服务器。

**C 组真机补充：** `Blocked` 期间读路径仍会向服务器请求并收到 401；cache-first 路径可以继续
显示缓存中的陈旧内容，实时刷新、详情和用户态读取则失败。故用户可见语义是“能看旧内容但刷不动”，
而非单纯“同步暂停”。持久状态应落在服务器卡片的“登录失效”，即时事件才使用一次性 Snackbar。

#### P4e 实施边界（2026-09-04）

播放进度通过 `PlaybackProgressSink` 先写入 `PendingOperation`，同一条目的连续上报共享 `SetProgress` coalesce key；同步器成功后再写入确认层的三个播放列。`SetWatched` 与 `SetProgress` 交错时，三列播放字段由较新 id 的意图决定，`watched_status` 仍只接受确认值或合法 Watched payload。Playing 已发生但 start 上报失败时，终态返回记录的 start 错误；从未进入 Playing 的关闭/替换仍是成功 no-op。

本段不改变列表成员关系：离线看完一集时，“继续观看”不会立即移除该集或补入下一集；离线播到一半的新条目不会立即出现在“继续观看”列表；季的 `unplayed_item_count` 仍是服务端派生值。这些表现影响继续观看、详情季计数及相关聚合界面，属于 P5 边界。

#### P4f 实施边界（2026-09-05）

**已废弃 / Superseded：原呈现方案。** `PendingOperation.sq` 的 `replacePending` 已改名为 `deleteCoalescedPending`，SQL 行旁保留 ADR-0068 §4 搬尾不变量说明，行为不变。原方案把持久 `Failed` 与服务器级 `Blocked` 汇总为 app-shell 全局 `SyncAttentionIndicator`，仅在两者任一非空时出现，空状态零占位；Blocked 按服务器列出并提供重新登录动作，不在收藏/已看/进度动作点弹警告。该方案在真机目视中被逐轮否决：初版全局指示器不可见，迁入 Material 3 `snackbarHost` 槽位后仍像顶部红横幅，随后改为居中悬浮紧凑 Snackbar，并以 `spacingM` 增加窗口底部留白。

**当前呈现方案。** 持久 `Failed` 行仍接入详情页既有红字槽位，并提供显式重试与丢弃；重试在数据层事务内检查同 `coalesce_key` 的 `Pending`/`InFlight` 意图：存在更新意图时删除过时 Failed 行，否则原地转为 `Pending`，保留 `id` 与 `attempt_count`、清空 `next_attempt_at_epoch_ms`，不搬尾。认证 `Blocked` 在服务器管理卡片的用户名行显示红点与“登录失效”，并提供页面内复用的 `ServerLoginDialog`；401 首次发生及被阻止服务器上的收藏、已看、进度、播放等主动操作使用一次性 Material 3 Snackbar，并可直接打开该服务器登录窗口。无 `Failed` 且无 `Blocked` 时，Snackbar 队列不发射占位消息，服务器卡片也不显示认证失效状态。所有新增静态文案均经 `AppDisplayLanguage` 分支。

**Blocked 的读路径发现（C 组真机验证）。** Blocked 期间读请求仍向服务器发出并收到 401；cache-first 路径可以继续显示缓存中的陈旧内容，但实时刷新、详情或用户态读取会失败。因此用户体验是“能看旧内容但刷不动”，而不是单纯“同步暂停”。这改变了 §8 Blocked 的用户可见语义，也决定 §11 的持久文案落在服务器卡片的“登录失效”，而不是“同步暂停”。

**v1.1 追加一项交付物**：三类分类须在 `CachingMediaRepository` 上有**仓储级断言**
（`InvalidSession → Unauthorized`、`NetworkFailure`、`ResponseFailure(5xx/4xx)`）。

这不是为本 ADR 新增的工作，而是把一处既有的测试归属讲清楚：这三条断言今天**只存在于**
`RealMediaRepositoryTest.kt:146,165,179`，而那个类是未 DI 绑定的旧实现
（`DataModuleTest.kt:106` 断言生产用的是 `CachingMediaRepository`）。
⇒ **本阶段写下这三条断言，同时成为 P7 删除 `RealMediaRepository` 的前置条件**
（见 [ADR-0070](0070-transitional-cleanup-scope-and-exit-criteria.md) §5）。
顺序不能反：先删掉唯一的映射断言再改分类，等于在没有网的地方改错误分类。

#### P4b 实测结论（2026-09-03）

- `EmbyErrorMapper` 已通过 400/404/401/403/5xx、网络及未知状态测试；`statusCode` 已用于区分 5xx 瞬时响应与 4xx/未知不可重试响应。
- `DatasourceDomainMapping` 已区分 `NetworkFailure`、`ResponseFailure(statusCode)`、`StorageFailure` 与 `Unauthorized`。`CachingMediaRepository` 的仓储级断言已就位，`RealMediaRepository` 保留为 P7 外的旧实现与对照测试。
- `PartitionRetryEligibility` 的自动重试条件从“所有 `ExternalFailure`”收紧为网络失败或 5xx 响应；本轮未新增读路径重试。数据库/存储损坏与 `Resource` 约束违规均不可重试。
- 最终全量快照为 **213 classes / 1630 tests / 7 failures / 0 errors / 0 skipped**；7 项全部为既有 G2 基线，P4b 新增测试全部通过。两项已登记波动本轮未复现。

### 9. 重启恢复：`InFlight` 重置为 `Pending`

用幂等性换取恢复逻辑的简单性。不试图判断「它到底发出去没有」——那是不可判定的。

### 10. 隔离与多端语义

- 登出**保留**队列、删除服务器**丢弃**、跨用户互不可见。
- **多端冲突 = 后同步者赢，写死在文档里，不假装自动合并。**
  Emby 天生多端；收藏/已看是布尔值，没有可合并的中间态。
  设计文档必须写明，**不得暗示做了自动合并**。

**【v1.14 注（2026-09-16）】本节「不新建待同步列表页」与「可发现性代价…不在本轮擅自改动」两句已被 [ADR-0072](0072-sync-center-side-sheet.md) Superseded；原文保留。**

### 11. 失败表达：持久化在队列表，界面回退到服务端确认值

失败记录**持久化在队列表**（不是一次性事件）⇒ 杀进程重启后仍能看到。
界面**回退到服务端确认值**，不继续显示本地值——本地值已经确定同步不上去了。
复用详情页既有红字槽位（`DetailsScreen.kt:467-501`），触发源从「同步写入返回 Failure」
改为「队列中有该条目的失败记录」。**不新建待同步列表页。**

P4c 实测：`Failed` 行不参与 effective JOIN，读取立即回退确认值；文件数据库关闭并重开 driver 后，`last_error_kind/detail` 仍在。临时把 `Failed` 加回 JOIN 时回退测试稳定变红。P4f 已将该持久失败源接到详情页红字槽位；服务器卡片承担跨页面的 Blocked 持久状态，Snackbar 只承担首次事件与主动操作的即时提醒。

Snackbar 是一次性事件，而服务器卡片是常驻状态。因此用户错过 Snackbar 后，应用内仍可通过服务器管理页的红点与“登录失效”发现 Blocked；离开该页后没有全局常驻提醒，用户需要进入服务器管理页才能重新看到状态。这是当前设计的已知可发现性代价，不在本轮擅自改动。

### 12. 顺带修的两条

- **假成功必须单独修**：P4 把进度改为入队后本地不再丢，但
  `!started` 时跳过终态上报却返回 `Success` 这件事**本身**仍是伪造成功，须单独修。
- **P4d 已修复**：`RealMediaUserDataUseCase` 删除重复的 `readSession`/私有 DTO，统一使用
  `StoredSessionReader`；其 `withStorageErrorMapping` 以及 `RealTrackSelectionRepository`、
  `RealLibraryCategoryPreferenceRepository` 的同名映射均先重抛 `CancellationException`，
  因此取消不会伪装成用户可见失败。回归断言见 P4d fix report。

## 明确不做的事

- **不存储覆盖层**（存了就会与确认层不一致）。
- **不设重试次数上限**（§7）。
- **不做读路径自动重试**（决策 17）。
- **不假装解决多端冲突**（§10）。
- **不新建待同步列表页**（§11）。**【v1.14 注（2026-09-16）】本条已被 [ADR-0072](0072-sync-center-side-sheet.md) Superseded——待同步队列改为以 side sheet 覆盖层提供全局可发现入口；本行保留为 P4 当时范围的历史记录。**
- **不引入 revision / dirty 位 / field source / 服务端时间戳**（§6）。
- **Blocked 服务器的用户动作必须先阻止**；提示使用一次性 Snackbar 并打开该服务器的页面内登录窗口，持久状态由服务器管理卡片承担。
- **P4 改不了列表成员关系** —— 见下。

## 已知边界：覆盖层够不着列表成员关系

离线看完一集，该集「已看」立即生效，但「继续观看」里它**不会消失**、下一集**不会补上**；
离线收藏一部电影，收藏页里**不会出现它**。

因为列表成员关系由服务端响应决定（`CachedQueryResult` 是响应的存档），
覆盖层贴在**条目字段**上，够不着**名单**。

**这是覆盖层的固有边界，写明不掩盖。** 补上它是 P5 的职责——
P5 因此从「可选优化」重新定位为「本地优先的最后一块」（决策 20）。

## 影响

| 位置 | 改动 |
|---|---|
| `shared/data/.../sync/`（新建） | `PendingOperation` 表、同步器、覆盖层 JOIN |
| `CachingMediaRepository.setFavorite` | 改为写队列 + 立即返回 |
| `RealMediaUserDataUseCase` | 同上；顺带删重复 `readSession`、修 `CancellationException` |
| `DefaultPlaybackSessionManager` | 进度改为入队（需合并）；修 `!started` 假成功 |
| `datasource/emby/.../EmbyErrorMapper.kt` | 三类分类 |
| `shared/platform/.../NetworkMonitor` | 首个真实消费者（排空门控） |
| `DataChangeEvent` | 三个变体补齐用户身份（当前只有 `CachedContentRefreshed` 带 `userId`） |
| `DetailsScreen.kt` | 红字触发源改为队列失败记录 |
| `.trellis/spec/backend/database-guidelines.md` | **追加**队列表硬边界（P3 已写入另两条，见 ADR-0067「硬边界」）。**必须与建表同批**——建完表再写规范等于没写 |

## 验证（P4a–P4f 已分段执行）

- **幂等**：同一操作重放两次，服务端状态与一次相同。
- **合并**：同键连续 100 次入队 ⇒ 队列深度恒为 1；`InFlight` 行不被合并而产生后继。
- **实体内 FIFO / 跨实体并行**：一个实体卡住不阻塞其它实体。
- **重启恢复**：`InFlight` 重置为 `Pending`，进程重启后队列完整。
- **隔离**：登出保留、删服务器丢弃；跨用户不串。
- **分类**：5xx 退避重试；400/404 标记失败且可见；401 整服务器 `Blocked`。
- **仓储级错误映射断言**（v1.1）：`InvalidSession → Unauthorized`、`NetworkFailure`、
  `ResponseFailure` 三条在 `CachingMediaRepository` 上成立。**这同时是 P7 删除
  `RealMediaRepository` 的前置**——今天这三条只存在于那个未绑定实现的测试里。
- **失败记录持久化**：永久失败后杀进程重启、重开该条目，失败提示仍在。
- **失败后回退到服务端确认值**，不继续显示本地值。
- **冲突窗口（核心）**：本地改 → 发起刷新 → 刷新返回**旧**服务端值 → 断言 UI 仍显示本地值；
  再断言同步成功后覆盖层消失、显示确认值。
- **乱序保护**：同步成功后一个更早的响应到达，断言不覆盖。
- **GC 保护**：有待同步操作的条目掉出所有列表快照后仍不被回收。
- **假成功回归**：start 上报失败后，终态上报**不得**返回 `Success`。
- 飞行模式下切换收藏与已看，UI 立即变化；恢复网络后自动收敛。
- **已看覆盖层**：冲突窗口、离线零请求/恢复、Failed 回退、幂等、乱序与四列联动均通过；四列生成类型保持可空，browse/详情 SELECT 仍为 4/2。
- **Blocked**：401/403 后整服务器排空停止、队列行保留为 Pending、其它服务器不受影响；session 更新事件解除并恢复排空。
- **Failed 可见性与动作**：持久 Failed 行进入对应详情状态并渲染红字；显式重试在同键更新意图存在时删除过时 Failed 行，否则原地 `Failed → Pending` 且保留 id/attempt_count、清空 next-attempt；显式丢弃只删除目标行。
- **认证可见性**：无 Failed 且无 Blocked 时不显示 Snackbar 或服务器卡片认证失效状态；任一服务器 Blocked 时，服务器管理卡片显示登录失效，401 事件和被阻止的主动操作显示可行动 Snackbar。
- **i18n**：P4f 新增失败、阻塞、重试、丢弃、重新登录文案均经 `AppDisplayLanguage` 分支。
- **生产接线门禁**：`DataModuleTest` 具体断言 `PendingOperationSynchronizer` 与 `SettingsRepository`；Desktop/Android `PlatformServices` 及 Desktop `SettingsDrivenMediaPlayerFactory` 的生产 module 也有对应 eager 根断言。扫描确认其它生产 module 没有额外构造期 `start`/`init`/监听/Flow 订阅定义。

**测试纪律**：同步器测试**不得**用真实时钟赌时序——仓内现有两个 flaky 正是
`delay(500)` 赌后台协程完成造成的。必须用可推进的调度器或 `CompletableDeferred`。

## 一条阶段间依赖，须在开工前确认

**日志前提已由 [ADR-0071](0071-application-log-persistence.md) 解决**：日志已落盘，`InMemoryLogStorage` 的内存环形缓冲实际为 **5000 条**。
因此真机排查同步失败不再被进程退出丢日志阻塞。

## 修订记录

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-30 | v1.0 | 建立决策：`PendingOperation` 队列 + 派生覆盖层（不存储）；四态模型；FIFO 分桶沿用 `CacheInFlightCoordinator` 形状但语义不同；进度强制合并；不设重试上限改以 `isOnline` 门控；错误三分类兑现 spec §3；多端为后同步者赢；失败记录持久化且界面回退确认值；写明覆盖层够不着列表成员关系 | 见提案 v3.4 §P4 与调研 §11、§12。「写请求丢弃服务端响应体」与「`markWatched` 结构上写不了本地」两条为定向复核新发现，分别决定了 §6 与背景表 |
| 2026-08-30 | v1.1 | **§8 追加一项交付物**：三类错误分类须在 `CachingMediaRepository` 上有仓储级断言（`InvalidSession` / `NetworkFailure` / `ResponseFailure`），并写明它同时是 P7 删除 `RealMediaRepository` 的前置。**spec 写入时机明确**：队列表硬边界必须与建表同批，不得推迟到 P7 | 质询 P7 时发现这三条断言今天**只存在于** `RealMediaRepositoryTest.kt:146,165,179`，而 `RealMediaRepository` 是未 DI 绑定的旧实现（`DataModuleTest.kt:106` 断言生产用 `CachingMediaRepository`）。提案原排期是「P7 删除该类」，若照此执行，等于在改错误分类之前先删掉浏览路径上唯一的映射断言，顺序反了。另：「队列表禁止 `DROP`」若排在 P7 写入，规范落地时表已存在，失去约束意义 |
| 2026-09-03 | v1.2 | 标记 P4a 部分实施；新增队列表 schema/迁移、四态存储、Pending 合并与 InFlight 后继、实体分桶 FIFO、重启恢复、纯 SQL GC 根与服务器/用户隔离；更正日志前提已由 ADR-0071 解决，并将内存环形缓冲由 2000 更正为 5000 | P4a 只交付待同步队列基座，不接生产写入口；实现与测试已按当前代码行号复核 |
| 2026-09-03 | v1.3 | 标记 P4b 部分实施；完成错误三分类、域层映射、缓存仓储断言、存储/程序错误不可重试与 supersede 删除命名拆分 | 最终全量 XML 快照为 213 classes / 1630 tests / 7 既有 G2 failures；P4b 未接同步器消费者或读路径自动重试 |
| 2026-09-03 | v1.4 | 记录 P4c 初步实施：派生收藏覆盖层、`setFavorite` 入队、实体桶同步器、NetworkMonitor 门控、确认层响应时刻保护 | 代码已完成 Desktop/Android 主代码编译；完整冲突窗口、Failed UI、真机与全量快照验收仍待补齐，避免将初步实现误记为最终验收 |
| 2026-09-03 | v1.5 | 补齐 P4c 关键验收：冲突窗口、离线零请求、完整虚拟时间退避、失败文件库重启、乱序/幂等、排空请求上界、真实写入口 GC 与 joined SELECT 计数；记录 sqlite worker 可配置解压目录及 pending-only freshness 断言 | SQLDelight 实际 worker 已带 `org.sqlite.tmpdir`，不再访问 `C:\WINDOWS`；最终全量 XML 为 213 classes / 1640 tests / 8 failures，其中 7 项为 G2 基线、1 项为已登记波动，无 P4c 新失败 |
| 2026-09-03 | v1.6 | 修复生产同步器懒注册导致队列永不排空；补 Koin eager 生命周期红绿断言并完成 Desktop 真实队列排空验证 | 用户实测发现按钮立即变化但在线零请求；根因是自动化只手动构造同步器，未覆盖生产 DI 创建时机。修后全量为 213 classes / 1641 tests / 7 G2 failures |
| 2026-09-04 | v1.7 | 完成 P4d：已看本地优先写入与四列覆盖层、生产生命周期门禁、三处取消传播、401/403 服务器级 Blocked 与 session-success 解除；记录平台/播放器生命周期候选、列表成员关系与季 `unplayed_item_count` 边界 | P4d 使收藏与已看共享同一队列语义；Blocked 必须服务器级保留意图且只能由成功会话事件解除，不能以时间阈值静默放弃 |
| 2026-09-04 | v1.8 | 完成 P4e：播放进度本地优先、SetProgress 覆盖层与同步重放、方案 C 的 DELETE+INSERT 尾部排序、attempt_count/created_at 继承及 `!started` 伪成功修复 | 合并与重放在 P4a 各自都对，凑到一起才产生顺序失真；`AUTOINCREMENT id` 使搬尾无需 schema 迁移，同时保持覆盖层与 FIFO 重放同一口径 |
| 2026-09-05 | v1.9 | **完成 P4f 并收口 P4**：失败行接入详情红字与显式重试/丢弃，重试在数据层解决同键 Pending 唯一约束冲突；原方案为仅在有 Failed/Blocked 时出现的全局同步指示器与服务器重新登录 CTA；所有新增文案经 AppDisplayLanguage 分支 | 用户裁决选择详情页 + 单一 app-shell 全局入口；空状态零占位、Blocked 不在动作点告警；重试保留 id/attempt_count、清空 next-attempt 且不搬尾，避免过时意图覆盖更新意图 |
| 2026-09-06 | v1.10 | **已废弃 / Superseded：将 P4f 呈现改为 Snackbar + 服务器卡片状态 + 页面内登录；补入 C 组 Blocked 读路径发现** | 呈现形态在真机目视中被用户逐轮否决并重做；真实验证确认 Blocked 期间读路径同样 401、缓存路径继续显示陈旧内容，因此文案从“同步暂停”改为服务器卡片“登录失效”，Snackbar 仅承担即时提醒 |
| 2026-09-08 | v1.11 | 独立修复 CacheMappers 在 SetWatched 后从 legacy 列复活旧进度，明确 effective 播放 null 的所有权；不是成员派生修复 | 重放红证据实际恢复了 legacy 30 秒值；保留未知状态兼容，不改 schema。已核对 ADR-0070 §2/§2.2，P7 删列与接缝验证仍未执行，不以此修复关闭 P5 真机失败 |
| 2026-09-12 | v1.12 | 退避唤醒改为「内存协程 + 重启时按持久化 `next_attempt_at` 重排」（P5o.5b）：`start()` 在 recoverInFlight/restoreBlockedServers 后新增 `rescheduleDeferredRetries`，对未来时刻 distinct 后各排一次 scheduleRetry；已到期行由启动一发 wakeup 排空 | 原 `scheduleRetry` 的内存协程随进程退出即丢，重启落在退避窗口内时 drainBucket 对未到期桶头整桶静默 return，队列躺平到下一次 enqueue/网络翻转（真机「离线收藏未通过」根因，P5n .2g-b 取证）。时长完全来自持久化行、不是新阈值；§3 桶内 FIFO 与 P4e 排序不变量不变。实施与红绿证据见 `docs/fix-reports/local-first-data-layer-p5o.md` 本单 .5b 节（ADR-0069 §4.8.5b） |
| 2026-09-13 | v1.13 | **同步器落库异常不再杀死工作协程（P5p.5a）**：`drainBucket` 对单个操作的处理边界（process 调用 + disposition 落库）catch 非取消异常并包装为 `PendingOperationCommitException`——不写 disposition（DB 可能正是故障源），行保持 InFlight；同步器在桶级捕获后记 `commit_failed` 日志（Warning，含异常原文不截断）、停本桶（与 Retry 停桶同形态，不改 FIFO）、继续其它桶。`drainIfOnline` 开头每次调用 `recoverInFlight()`（单消费者下 InFlight 行只可能是上一轮 commit 失败/进程中断留下的），下一次事件驱动唤醒即重发（请求 HTTP 幂等），不为此加轮询/定时器。消费循环层再包一次兜底：非取消异常记 `drain_failed` 日志后继续消费。`enqueue` 成功后新增 Debug 留证日志（kind/entityId/是否合并/成员准入结果） | HEAD 的消费循环与三条发送路径对 `store.completeX`/`markX` 落库异常零防护——任一 DB 故障即杀死工作协程，队列静默躺平到进程重启；且无入队日志，「离线操作没有变化」类问题无从分诊（本轮真机判据 4 ①④ 复验的用户侧观察，异常类型为代码层推定，标「推测」）。实施与红绿证据见 `docs/fix-reports/local-first-data-layer-p5p.md` 本单 .5a 节 |
| 2026-09-16 | v1.14 | **§11「不新建待同步列表页」与同节「已知可发现性代价…不在本轮擅自改动」被 ADR-0072 Superseded**（原文一字未删，`### 11.` 段前加 v1.14 注；「明确不做的事」中同源的 `- **不新建待同步列表页**（§11）` 一行加同款指针）。队列模型本身不变：`Pending` / `InFlight` / `Failed` 三态、set-to-value 幂等、多端「后同步者赢」、失败行持久化与界面回退确认值全部沿用 | 用户 2026-09-15/16 裁定：§11 自陈的可发现性代价只覆盖 Blocked 一种状态，队列里的 Failed 行与离线积压缺全局入口，需为待同步队列提供可发现界面。新形态 side sheet 覆盖层与其取消语义见 [ADR-0072](0072-sync-center-side-sheet.md) 与 `docs/stages/stage-sync-center-plan.md` |
