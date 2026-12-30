# ADR-0065：用户态在本地收敛为单一权威来源

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0065-user-state-single-local-authority.md`，原SHA`0861866f385112306c744434380c2b3d94e2270e87ee6f378b9b9291ff37d2de`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[local-membership.md](../../../development/data/local-membership.md)。


<!-- migration-b4-review:start -->

## B4来源裁定与当前归属（2026-10-04）

本批以`a49bfae6`审定来源；当前规则见[local-membership](../../../development/data/local-membership.md)。原状态、决定、修订、失败与验收正文保留；部分替代不宣布整份失效。

确认层单一用户态、Pending/InFlight投影有效；FieldPatch/blob态/legacy双NULL被替代，原P1/P7通过不代现运行。

读取范围及旧引用定位见[本批审计（归档索引）](../../archive.md#source-ad288b78c15cf70173226505de16576d099632b6)与[迁移映射（归档索引）](../../archive.md#source-64b57de1f3cdec771aa834ea7a4a8de35bae802b)。原Stage/Trellis/GO/旧执行命令不自动生效；本批不重跑业务、平台、性能或许可验证，不把原“已完成/待验”改成当前全通过。
<!-- migration-b4-review:end -->

- 状态：**Accepted / Implemented（2026-08-31）**
- 日期：2026-08-30
- 阶段：本地优先数据层重构 **P1**（执行顺序上**在 P3 之后**，见 §0）
- 关联：修订 [ADR-0056](../../../adr/0056-media-detail-snapshot-cache.md) §2 与「已知未覆盖 3」；
  修订 [ADR-0059](../../../adr/0059-person-cache-first.md) 的 payload 范围；
  首次真正执行 [ADR-0053](../../../adr/0053-details-page-cache-first-summary-and-favorite-column.md) 的「无权威值写 NULL」；
  沿用 [ADR-0061](../../../adr/0061-cache-media-aggregate-ownership.md) 的 contribution / canonical-root 合并机制（**不推翻**）
- 提案：[`local-first-data-layer-redesign.md`（归档索引）](../../archive.md#source-ab29bab775dfc9889c6be50e6129cde8362aeb5f)
- 调研：[`local-first-data-layer-investigation.md`（归档索引）](../../archive.md#source-d6346fe9e63cbb14f855f5f7c0bb5ad5ae4ae54f)

> **实施状态（2026-08-31）**：P1 已由提交 `da6a6142`、`4a28bada` 完成。
> 实际验证结果见「验证」与「实施记录」。

## 背景

### 用户态在本地有五份拷贝，彼此之间没有一致性链路

| # | 存放点 | 谁写 | 谁读 |
|---|---|---|---|
| 1 | `CachedMediaUserState` 表 | `writeCachedItems`（列表回源）、`setFavorite` | `readCachedItems`、`readCachedMediaSummary`、`reprojectMediaRoot` |
| 2 | `CachedMediaItem` 的 5 个列 | `reprojectMediaRoot` 投影 | `CacheMappers.toDomain` 作 legacy 回退 |
| 3 | `CachedMediaDetailPayload` 的 blob 字段 | `writeCachedDetail` | `readCachedDetail` |
| 4 | `CachedPersonPayload.PersonWorkPayload` 的 blob 字段 | `writeCachedPersonDetail` | `readCachedPersonDetail` |
| 5 | holder 内存里的乐观覆盖（`localTargetWatchedOverride` / `episodeWatchedOverrides` / `favoriteMutationVersions`） | 各页面 toggle | 同页面 |

#1 与 #2 之间**有**明确的优先级契约（`CacheMappers.kt:51-54,71`：独立表优先、legacy 列回退、两处都未知才判损坏），
这一层是健康的。**断链发生在 #3 / #4**：

- `readCachedDetail`（`CachingMediaRepository.kt:857-877`）**全程不访问 `cachedMediaUserStateQueries`**——
  详情页缓存首帧的收藏心形（`DetailsScreen.kt:1240`）、已看态（`DetailsUiState.kt:117-124`）、
  季/集的收藏与已看（`DetailsScreen.kt:1781-1787`、`:2295-2301`）全部读的是 blob。
- `setFavorite`（`:492-518`）写 `CachedMediaUserState`，**不重编 blob**。

⇒ **已复现的缺陷**：收藏一个条目 → 离开详情页 → 再进入，首帧显示**旧值**。
ADR-0056「已知未覆盖 3」当时把它记为可接受，理由是 `details()` 每次进入都回源、陈旧窗口只有一次往返。
**该理由在 P2 引入响应式读边界后不再成立**，而且它本来就是「用一次网络往返掩盖一处本地不一致」。

### 写入侧还在伪造权威值

`CachedMediaUserState.is_favorite` 声明可空，`.sq:9` 的注释写明
「NULL means this source has not established an authoritative favorite value yet」。历史实现曾让
Browse/Latest/WatchHistory 保持 NULL，并在投影时只提升 `favorite_hint == 1`；该偏离已在
2026-09-02 修复：这些带 `EnableUserData=true` 的 MediaItem 来源现在写入服务器明确的 0/1，
投影也按 §6 同时提升 hint=0/1。无权威值的缓存行仍由 `CacheMappers` 判为 Corrupt。

> **一处必须更正的既往判断。** 本重构 v1.0 曾称 `EmbyMediaMapper` 的 `isFavorite ?: false` 是活缺陷。
> 复核后**不成立**：全部 17 个产出 `MediaItem` 的端点都带 `EnableUserData=true`，该分支不显现。
> 真正在写伪造值的是上面这一处投影，与 mapper 无关。

> **证据补充（2026-09-02）**：在真实 Emby 4.8.0.62 响应中，未收藏条目与已收藏条目的
> `UserData` 键集并不相同（分别为 4 键与 6 键），证明服务端确实会省略 UserData 内部字段；
> 但单条 2/2 与浏览列表 20/20 均保留 `IsFavorite`，且值始终为非空布尔。三份原样响应与
> `EmbyUserDataFixtureTest` 已纳入测试资源。因此 `MediaItem.isFavorite` 在当前产出端点上可作为
> 服务器真值，`favorite_hint = 0` 也必须提升为权威 false。

## 决策

### 0. 执行顺序：P1 必须在 P3 之后

`writeCachedDetail`（`:883-906`）**只写 `CachedMediaDetail` 一张表**。
`cachedMediaUserStateQueries.insertOrReplace` 全仓只有两处（`:500` `setFavorite`、`:1424` `writeCachedItems`），
`cachedQueryResultQueries.insertOrReplace` 只有一处（`:1460`），**两处都在列表路径上**。

⇒ 只从详情端点来、从未进过任何列表的季/集，**在这两张表里都没有行**。
把用户态移出 blob 后它们无处可读；即便补上写入，`CachedMediaUserState.deleteUnreferencedByScope`
（`.sq:25-31`）会在下一次列表写入时把它们删掉——因为**引用回收的唯一根是 `CachedQueryResult`**，
而 `CachedMediaDetail` 不提供任何保护（`SqlCacheLifecycle.kt:21-22` 明说它不参与引用清理）。

**⇒ 必须先有 [ADR-0067](0067-storage-foundation-persistent-migrations-gc-roots.md) 的「放宽引用回收根」。**

### 1. 唯一权威点是 `CachedMediaUserState`；两个 blob 只保留结构

从 `CachedMediaDetailPayload` 删除三层共 7 个字段：

| 层 | 字段 | 行 |
|---|---|---|
| 根 | `ws` `watchedState`、`fav` `isFavorite` | `:59`、`:60` |
| 季 | `ws`、`fav`、`uic` `unplayedItemCount` | `:122`、`:123`、`:124` |
| 集 | `ws`、`fav` | `:136`、`:137` |

从 `CachedPersonPayload.PersonWorkPayload` 删除 2 个字段：`ws`（`:90`）、`fav`（`:99`）。

`CachedMediaDetailPayload.VERSION` 由 `2L` 递增为 `3L`，`CachedPersonDetailPayload.VERSION` 由 `1L` 递增为 `2L`。
旧行按 ADR-0056 §3 的既有机制**判 Miss 而非 Corrupt**，自然作废，**不写任何数据搬运逻辑**。

**代价须写明**：用户升级后，每一个曾打开过的详情页 / 人物页**第一次进入会缓存未命中**，
退化为改动前的网络首屏。这是一次性的，不设兜底，也不做预热。

### 2. `unplayedItemCount` 需要一个新列 —— 这是本 ADR 唯一的 schema 改动

> **P3 后事实更正**：`CachedMediaUserState` 已由 P3 加入 `unplayed_item_count`，当前为 10 列。

P1 开工时 `CachedMediaUserState` 已有 `unplayed_item_count` 列。
而季的「未看集数」（ADR-0063）是**按用户计**的，它就是用户态。

三个选项与取舍：

| 选项 | 判断 |
|---|---|
| 把 `uic` 留在 blob 里 | **否决。** 它会成为唯一残留的、仍会陈旧的用户态字段——正是本 ADR 要消灭的那一类，且以后没人记得它还在那儿 |
| P1 自己加列 | **否决。** P1 的定位是「不动 schema 结构」，且手写 `ALTER` 正是 P3 要退役的机制 |
| **由 P3 的 `.sqm` 迁移一并加列，P1 只负责写入与读取** | **采纳** |

⇒ 这条依赖是**双向**的：P1 依赖 P3 放宽 GC 根，也依赖 P3 提供这一列。两者同属「P1 在 P3 之后」。

### 3. 详情写入路径必须补写用户态行

`writeCachedDetail` / `writeCachedPersonDetail` 改为在同一事务内，除写 blob 外，
为**根 + 全部季 + 全部集**（人物页为**全部作品**）各写一行 `CachedMediaUserState`。

两条约束：

- **必须 read-before-write。** `insertOrReplace` 是位置参数、10 列全量覆盖，
  **没有部分列更新语句**。直接写会把该行上由列表路径建立的其它字段抹成 NULL。
  沿用 `setFavorite:497-499` 与 `writeCachedItems:1368-1370` 已有的读-改-写范式。
- **沿用 `writeCachedItems:1371-1392` 的 `replaceWatched` 判据**，不另发明一套：
  `item.watchedState != null || existingUserState == null` 才替换，否则保留既有值。
  详情端点是**稠密**来源（带 `EnableUserData=true`），正常情况下走替换分支。

### 4. 读路径：blob 出结构，表出用户态，仓储内部拼好后再出边界

`readCachedDetail` 的返回类型 **保持 `CacheRead<MediaDetail>` 不变**，
`cachedDetail` 的对外签名 **保持 `DomainResult<MediaDetail>` 不变**。
拼装发生在仓储内部——**不把「结构与用户态是两次读」这件事泄漏给 feature 层**。

理由：feature 层消费的是完整的 `MediaDetail`（`DetailsStateHolder.commitCachedDetail:826-840`
把它整份交给 `projectContent`）。返回 `Pair` 或新建组装类型只会让每个调用点各拼一遍，
而拼装规则（谁优先、缺失怎么办）恰恰是不该分散的东西。

**取用户态用一次批量查询，不是 N 次。** `selectByMediaIds`（`.sq:15-16`）本就是
`media_id IN ?` 的批量形态；id 清单由**反序列化后的 payload 自身**给出
（根 id + `se[].id` + `ep[].id`），不需要额外查询。一部 100 集的剧集因此是
**2 条 SQL**（blob 一条 + 用户态一条），不是 101 条。

> **P3 后事实更正**：P3 已把 `reprojectMediaRoots` 改为批量读取；`setFavorite:497-499`
> 的单条当批量仍保留，本阶段不改。P1 新增的详情与人物详情路径均一次批量读取全部 media id，
> 没有复制该写法。

### 5. 表里没有行时，读出的是「未知」，不是「未收藏」

新装机第一次进详情页时，补写发生在网络返回**之后**，首帧读表必然为空。此时：

- `watchedState` → `null`（domain 侧本就可空，语义是「无观看记录」，与 `Unwatched` 不同——
  `cacheKeepsNoWatchRecordDistinctFromExplicitlyUnwatched` 已钉住这条区分）
- `isFavorite` → **沿用 `CacheMappers.kt:71` 的既有判据**：独立表 NULL 且 legacy 列也 NULL ⇒ **整份判 `Corrupt`**，
  按 ADR-0053 「绝不 default-to-false」处理，回源取真值。

**不新增任何「默认未收藏」兜底。** 这正是 ADR-0053 立的规矩，本 ADR 是第一次真正执行它。

> **【v1.2 注（P7.3，2026-09-15）】** legacy 列已随 8.sqm 删除（ADR-0070 判据 2/3），
> 本节判据退化为**单 NULL**：独立表 `is_favorite` 为 NULL（或整行不在）⇒ 直接判 `Corrupt`
> 回源取真值——比原双 NULL 判据更严格，语义方向不变（绝不 default-to-false）。
> 自愈路径 = 回源时 `writeUserStates` 把 0/1 写回独立表（`corruptFavoriteRowSelfHeals…`
> 改写后仍绿且自愈机制经该路径，非巧合——legacy UPDATE 已从种数中删除）。
> `watchedState == null`（无观看记录）的区分不变：由独立表行的四列全 NULL 表达。

### 6. 在唯一写入点贯彻「无权威值写 NULL」

`reprojectMediaRoot:1505-1506` 的 `?: ... else 0L` 改为保留 NULL：

```kotlin
// 改前：无权威值时落 0，把「不知道」伪造成「未收藏」
val favorite = userState?.is_favorite ?: if (contributions.any { it.favorite_hint == 1L }) 1L else 0L
// 改后：favorite_hint 仍可提升为权威值，但三处都未知时保持 NULL
```

`favorite_hint` 的提升逻辑保留——它是真实响应带回的信号，不是伪造。
只有当**独立表 NULL 且无任何 contribution 带 hint** 时才写 NULL。

### 7. 同批顺带修三条数据保真缺陷

与合并机制无关，但同属「不伪造」，且都在本 ADR 触碰的代码路径上：

1. `EmbyMediaMapper.toWatchedState`（`:465` else 分支）改按 `toSeasonWatchedState:485` 的正确范式。
2. `EmbyQueryResultDto.totalRecordCount: Int = 0` 改为 `Int? = null`。
   **即便用户已抓包确认 nyamedia 会返回该字段**（见调研 §5.1(5)），
   默认值 `0` 仍使 `:1599` 的分页截断守卫恒不触发——**这是与服务器无关的固有缺陷**，
   它让潜在截断永远无法被发现。
3. `CacheMappers` 中 `supported_types` 的静默 `mapNotNull` 丢弃改为判损坏，
   与同文件对图片 `kind` 的处理（`map { ... ?: return null }`）保持一致。

## 明确不做的事

- **不引入 `FieldPatch<T>` 之类的统一字段级 merge 机制。** v1.0 的 P1 是这个方案，**已废弃**：
  ADR-0061 的 contribution / canonical-root 已经是同一思想的正确实现（逐字段选最近成功提交的非空值）。
  再叠一层等于同时维护两套等价机制。
- **不推翻 ADR-0056 的 blob 决策。** §2 的理由（没有按内部字段查询的需求）仍成立。
  本 ADR 只从 payload 移出用户态，季/集/演职/章节的**结构**继续是 blob。
- **不动 domain 签名、不动 feature 层公共类型、不动 `MediaRepository` 的 19 处 override。**
- **不删除 `CachedMediaItem` 的 5 个 legacy 用户态列。** 它们仍是 `CacheMappers.kt:51-54` 的回退路径，
  且删列要走表重建。清理归 P7。
  **注意一道接缝**（[ADR-0070](0070-transitional-cleanup-scope-and-exit-criteria.md) §2.2）：
  P7 删列会拆掉「独立表 NULL 且 legacy 列也 NULL ⇒ 判损坏」这条判据的第二个分支，
  而 §5 明确依赖它 ⇒ **本 ADR 验证一节里那条「详情端点来的季/集在 `CachedMediaUserState` 有行
  且经 GC 后存活」的断言，是 P7 删列的前置条件**，不是本阶段的可选项。

## 影响

**修改**：
- `shared/data/.../cache/CachedMediaDetailPayload.kt` —— 删 7 字段，`VERSION` 2→3
- `shared/data/.../cache/CachedPersonPayload.kt` —— 删 2 字段，`VERSION` 1→2
- `shared/data/.../media/CachingMediaRepository.kt` —— `readCachedDetail` / `writeCachedDetail` /
  `readCachedPersonDetail` / `writeCachedPersonDetail` 四处读写分离；`reprojectMediaRoot` 写 NULL
- `shared/data/.../cache/CacheMappers.kt` —— `supported_types` 判损坏
- `datasource/emby/.../EmbyMediaMapper.kt`、`EmbyItemDtos.kt` —— 保真三条
- `shared/data/.../sqldelight/.../CachedMediaUserState.sq` —— `unplayed_item_count` 已由 P3 提供；P1 不改 schema

**不改动**：`DetailsSummaryProjection.kt`（摘要路径本就经 `CacheMappers.toDomain` 读独立表，
是全仓唯一已经正确的那条链路）、全部 feature 层 UI 代码、全部 domain 类型。

**行为变化**：
- 收藏 / 已看写入后，详情页与人物页缓存首帧显示**新值**（当前显示旧值）。
- 升级后首次进入每个详情页 / 人物页缓存未命中一次。
- 无权威收藏值的条目从「显示未收藏」变为「整份判损坏并回源」——**回源频率会上升**，
  这是 ADR-0053 立的规矩的固有代价，不加兜底。

## 验证（**已执行，2026-08-31**）

- 核心红检验：`favoriteMutationIsVisibleWhenCachedDetailIsReadOnReentry` 在旧实现上失败，
  实现后通过；临时把根收藏值重新写入 blob 并让读路径使用它后，该测试再次失败，恢复后通过。
- `detailPayloadContainsStructureOnlyAtRootSeasonAndEpisodeLevels` 与
  `personDetailPayloadWorksContainStructureOnlyAndReadCurrentUserState` 断言两个 payload 不再含用户态字段，
  并分别使用版本 3 / 2。
- `cachedDetailReadsBlobAndAllUserStatesWithTwoSqlQueries` 严格断言一条详情 blob 查询 + 一条
  `CachedMediaUserState ... media_id IN` 批量查询。
- `nonFavoriteSourcePersistsExplicitFalseAndCachedReadIsAllowed` 以裸 SQL 断言独立表和 legacy 投影
  均为 0，CacheOnly 读取返回明确的 false。
- `corruptFavoriteRowSelfHealsToAReadableHitAfterSuccessfulRefresh` 先制造双 NULL 损坏行，再验证
  成功回源后 hint=0 自愈为可读 Hit，无需迁移或清缓存。
- `detailEndpointUserStatesSurviveUnrelatedListGc` 使用当前 v3 payload，证明只从详情端点来的根 / 季 /
  集均有用户态行，且无关列表写入触发 GC 后仍存活。
- `sparseBrowseAfterWatchHistoryPreservesEstablishedWatchedState` 补齐 `replaceWatched` 保留分支；
  `detailWritePreservesEstablishedWatchedStateWhenTheResponseDoesNotProvideOne` 钉住详情 read-before-write。
- 三条保真修正均先红后绿：缺观看字段保持 null、缺 `TotalRecordCount` 分页至自然空页、
  未知 `supported_types` 使缓存行判损坏。
- `:shared:data:desktopTest`、`:datasource:emby:desktopTest` 全绿；两模块 Android 编译通过。
- 按各模块 JUnit XML 汇总，全量 Desktop 为 **201 classes / 1515 tests**。两次运行分别出现 8 / 9 个
  测试用例失败（不是 Gradle failed-task 数）；除基线七项外，
  `staleHitBackgroundRefreshInheritsParentTrace` 与 MediaMP smoke 各有一次波动，二者单独重跑均通过，
  稳定失败仍与 P3 基线七项一致。

## 实施记录

- `da6a6142`：详情与人物 payload 瘦身；用户态批量读取与同事务 read-before-write；NULL 权威语义；
  P1/P3 GC 接缝、2 SQL、反向红与保留分支测试。
- `4a28bada`：修复观看态、分页总数与 `supported_types` 三条数据保真缺陷。
- 未修改 schema、domain 签名、feature 公共类型或 `MediaRepository` override。

## 修订记录

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-30 | v1.0 | 建立决策：用户态收敛至 `CachedMediaUserState` 单一权威点；两个 blob 瘦身并递增 payload 版本；详情写入路径补写用户态行；无权威值写 NULL；`unplayedItemCount` 需 P3 提供新列 | 见提案 v3.4 与调研 §5.1(1)、§10.1。方案在 2026-08-30 的逐条评审中由 v1.0 的「建 `FieldPatch` 机制」缩小至此 |
| 2026-08-30 | v1.1 | 「明确不做的事」末条补写与 P7 的接缝：本 ADR 验证一节里「详情端点来的季/集在 `CachedMediaUserState` 有行且经 GC 后存活」这条断言，**是 P7 删除 legacy 列的前置条件** | 质询 P7 时发现：删 legacy 列会拆掉 `CacheMappers.kt:71` 判损坏判据的第二个分支，而 §5 明确依赖该判据。若 P1 只把该断言当作本阶段的可选验证项，P7 删列时就没有依据确认独立表一定有行 —— 后果是「读到 NULL 即判损坏」在无回退分支后变成无条件回源 |
| 2026-08-31 | v1.2 | 标记 P1 实施完成；按 P3 后 10 列 schema 与 `reprojectMediaRoots` 现状校正文；回填红绿/反向红、2 SQL、GC 接缝、保真修正与全量验证 | P1 已在 P3 两项硬前置上完成，历史计划文字若不校正会误导后续维护者继续按 9 列或旧 N+1 形态理解实现 |
| 2026-09-02 | v1.3 | 记录真实 Emby fixture 证据，并更正实现偏离：`writeCachedItems` 的 Browse/Latest/WatchHistory 不再丢弃收藏值，`reprojectMediaRoots` 同时提升 hint=0；决策文字不变 | 真实响应证明 UserData 内部虽可稀疏但 `IsFavorite` 在 22 个样本中始终存在；此前实现只提升 hint=1 且非 Favorites 来源不建立权威值，偏离 §6 字面 |
| 2026-09-03 | v1.4 | `setFavorite` 重写为仅写入 `PendingOperation` 并立即返回；其原有单条当批量用户态读取随实现移除，展示读取统一经 `selectEffectiveUserStates` | P4c 将收藏写入移交持久队列，单一权威点仅保留确认层读写；避免新实现复制旧的单条当批量模式 |
| 2026-09-15 | v1.2 | §5 加注：legacy 列随 P7.3 的 8.sqm 删除，判据退化为**单 NULL**（独立表 is_favorite NULL ⇒ Corrupt 回源）——比原双 NULL 更严格、方向不变；自愈路径 = writeUserStates 回源写回；watchedState==null 的区分由独立表行表达 | ADR-0070 判据 2/3 收口（`docs/fix-reports/local-first-data-layer-p7.md` .3 节）；§6 的 favorite_hint 提升载体随删列消失，hint 列与写点保留（响应事实、生产零读点） |
