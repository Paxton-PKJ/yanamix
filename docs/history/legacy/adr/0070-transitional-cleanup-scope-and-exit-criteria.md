# ADR-0070：过渡期清理的范围与退出判据（原 P7）

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0070-transitional-cleanup-scope-and-exit-criteria.md`，原SHA`d93a01ac8ccf222b745572b52e67e30ef397888b189ad4535cafafbf0fda0d4f`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[local-membership.md](../../../development/data/local-membership.md)、[quality.md](../../../development/quality.md)。


<!-- migration-b4-review:start -->

## B4来源裁定与当前归属（2026-10-04）

本批以`a49bfae6`审定来源；当前规则见[local-membership](../../../development/data/local-membership.md)、[quality](../../../development/quality.md)。原状态、决定、修订、失败与验收正文保留；部分替代不宣布整份失效。

P7删除legacy用户列与搬22结构列分开，整表清空旧说撤回；RealMediaRepository/CacheCleaner/favorite_hint等独立欠账不由六判据自动完成。

读取范围及旧引用定位见[本批审计（归档索引）](../../archive.md#source-ad288b78c15cf70173226505de16576d099632b6)与[迁移映射（归档索引）](../../archive.md#source-64b57de1f3cdec771aa834ea7a4a8de35bae802b)。原Stage/Trellis/GO/旧执行命令不自动生效；本批不重跑业务、平台、性能或许可验证，不把原“已完成/待验”改成当前全通过。
<!-- migration-b4-review:end -->

- 状态：**Implemented（2026-09-15）—— 六条退出判据全部达成，见 §6 表「达成」列；决策原文保留**
- 日期：2026-08-30
- 阶段：本地优先数据层重构 **P7**（在 P4 之后；与 P5 无依赖关系）
- 关联：收尾 [ADR-0066](0066-reactive-read-boundary-and-resource-type.md) §6 的并列迁移过渡期；
  收尾 [ADR-0065](0065-user-state-single-local-authority.md)「明确不做的事」末条留下的 legacy 列；
  **收窄 [ADR-0067](0067-storage-foundation-persistent-migrations-gc-roots.md) §2 关于 `DROP` 窗口的表述**（见 §2）
- 提案：[`local-first-data-layer-redesign.md`（归档索引）](../../archive.md#source-ab29bab775dfc9889c6be50e6129cde8362aeb5f)

> 决策 2026-08-30 记录；实施 2026-09-14～15 完成，实施细节见
> `docs/fix-reports/local-first-data-layer-p7.md`。

## 背景

### P7 在提案 v3.7 里是一个杂物筐

提案 `:410-416` 与 §16 表 `:430` 一共往 P7 里放了七项。逐条判定归属后，它们属于**三类不同的东西**：

| 类 | 内容 | 性质 |
|---|---|---|
| **A. 本重构自己造的债** | P2 过渡期并存的旧 `suspend` 方法；`CachedMediaItem` 的 5 个 legacy 用户态列 | **只能由本重构收尾** |
| **B. 本重构会打坏、必须顺手修的** | 缓存大小显示；`database-guidelines.md` | **不能等到最后** |
| **C. 与本重构无关的既有欠账** | `RealMediaRepository`；实验装置；`CacheCleaner` 的清除覆盖缺口 | 搭车而已 |

**把三类混在一个阶段有两处具体危害，不是整洁问题**：

1. **B 类里有一条是「上线当天就出错」。** `App.kt:905-913` 把库文件路径硬编码为
   `$cacheDir/yanamix_cache.db`（含 `-wal` / `-shm`），并用 `?: 0L` 兜底。
   P3 把库迁出 `cacheDir` 之后 `metadataOrNull` 返回 null ⇒ **SQL 缓存那一栏恒为 0**。
   这不是「统计不全」，是统计对象消失后被 `?: 0L` 伪装成空——正撞 AGENTS.md 禁止的默认 0 式兜底。
2. **C 类会绑架 A 类。** 只要 C 里任何一条卡住（而它们本来就各有各的前置），P7 就整体卡住，
   A 类的债一直挂着。而 A 类正是「两套读方法并存」「用户态有两处可写」这类**结构性含糊**。

## 决策

### 1. P7 范围收窄为三项，改名「过渡期清理」

| # | 项 | 为什么必须由本重构做 |
|---|---|---|
| 1 | 删除 P2 过渡期并列新增的旧 `suspend` 方法 | 债由 ADR-0066 §6 的并列迁移策略产生。【v1.5 注（P7.1，2026-09-14）：本行当初按「并列新增」列出全部并列方法时，未核出 `watchHistory`/`favorites` 还有一条 ADR-0066 §6 之外的传递调用链——`RealAggregateContentUseCase` 的 `favoritesPartition`/`continueWatchingPartition`（`:156/:177`）→ 聚合收藏页 / 聚合历史页的分区重试。该链不删，两方法就删不干净；判据 1 的收口因此拆为 .1（`latest`/`browse`，已完成）与 .1b（先把四个 suspend 成员与 Route 重试迁 Flow，中变更）两步。事实纠正，原文保留】 |
| 2 | 删除 `CachedMediaItem` 的 5 个 legacy 用户态列 | 债由 ADR-0065 的用户态收敛产生 |
| 3 | 删除 `StorageDispatcherExperiment` 开关 | **它对 P4 的时序测试是干扰变量**，见 §4 |

其余四项的归属见 §5。

> **一条须写进实施纪律的约束**：过渡期横跨 P4 与 P5 两个阶段。
> 期间新写的代码若继续调用旧 `suspend` 方法，P7 的清理面会越滚越大。
> **P2 完成后新增的读路径一律只用 `Flow<Resource<T>>`**，旧方法只允许存量调用点继续用到 P7。

### 2. legacy 列用真 `.sqm` 删除 —— 同时收窄 ADR-0067 §2 的「窗口永久关闭」

要删的 5 列在 `CachedMediaItem.sq:20-28`：
`watched_status`、`playback_position_ms`、`playback_duration_ms`、`last_played_epoch_ms`、`is_favorite`。

**机制冲突**：ADR-0067 §2 写的是「本次迁移允许 `DROP + CREATE` 全部缓存表……
这个窗口只有一次——P4 建队列表之后就**永久关闭**」。而 P7 在 P4 之后。

**裁决：那句话过宽，须收窄。** 真正不能碰的是**队列表**，不是全部表：

- 队列表里是用户的操作意图，**不可重建** ⇒ 禁止 `DROP`，这条永久有效。
- 缓存表里始终**零不可重建数据**（这是 ADR-0067 §2 自己的前提，且 P4 不改变它——
  队列行存在队列表里，不在缓存表里）⇒ 缓存表在 P4 之后**仍然可以重建**。

⇒ ADR-0067 §2 那句应表述为「**队列表禁止 `DROP`**」，而不是「窗口关闭」。
P7 因此可以写一个真 `.sqm`（机制由 P3 建好），重建 `CachedMediaItem`，**不写数据搬运逻辑**。

> **【v1.8 注（P7.3，2026-09-15）——本节「不写数据搬运逻辑」按以下口径 Superseded**：
> 该句的本意是「不把 legacy 用户态列的值搬到独立表」（那种搬运要判来源与新旧，复杂且
> ADR-0065 的权威模型不需要）。实际实施的 8.sqm 搬运的是 **22 个非用户态结构列**
> （同表列投影，无跨表语义、无来源判定），五列不搬。若连结构列也不搬（整表清空），
> 每个列表页升级后都要回源一次，而搬结构列则零可见变化——P7.2 已证明缺行判 Corrupt
> 逐个回源自愈，但那是降级路径，不是升级该主动追求的。同理，§影响「`CachedMediaItem`
> 清空一次，用户表现为各列表页首次进入回源」的表述一并 Superseded：**升级零可见变化**。
> 原文保留。】

#### 2.1 但有一道接缝必须先确认，不得假设

重建 `CachedMediaItem` 而**保留** `CachedQueryResult`，会产生一个此前不存在的状态：
**快照在、快照点名的行不在**。

`readCachedItems` 的形状是「查询快照 → `media_ids` → `selectByIds`」。若读路径把「取回的行比快照少」
当成「这个列表就是这么短」，用户会看到一个**静默变短的列表**，而不是一次回源。

⇒ **P7 实施第一步是确认该读路径的判定**：
- 若判 `Miss` 或 `Corrupt` ⇒ 只重建 `CachedMediaItem` 即可；
- 若判不出（当成正常结果）⇒ **同批一并清 `CachedQueryResult`**，用户表现为各列表页首次进入回源一次。

**这条不允许用推断关闭**——它决定的是「用户会不会看到一个短一截的列表」。

> **【v1.3 注（P5o.2，ADR-0069 §4.8.2）】** Browse/Latest 读路径自 P5o.2 起永久以
> `CachedQueryResult` 快照为读源，该表不再是过渡期产物、不得列入删除对象；本节「同批一并清」
> 若触发只能是清空行、不是删表。当前代码 `readCachedItems`（`CachingMediaRepository.kt:1704-1705`）
> 对「快照点名的行不在」判 `Corrupt("Query snapshot references … but only … rows exist.")`，
> 但 desktopTest 中尚无断言该判定的测试，§6 判据 4 仍按「非推断」要求由 P7 补测。
> P5p.2（ADR-0069 §4.10）后另有一组 P7 清理候选：`CacheMetadata` 中
> `membership:*:metadata-baseline:v1`/`user-episode-baseline:v1` 旧行（写入已停，无害）、
> `MediaQuery.minDateLastSaved*` 字段与 Emby 端参数拼装（仓储自 P5p.2 起不再传，保留为
> datasource-api 契约）、`CachedMediaSyncWatermark` 双列冗余（两轴同源）。
> **【v1.10 注（P7.5，2026-09-15）：上述三项已全部清理**（9.sqm 水位单列 + 基线行删除
> `25ca1130`；minDateLastSaved* 删除 `9dc5ed1d`），详见 ADR-0069 v1.37 与
> fix report .5 节。原文保留。】
>
> 【v1.7 补测结论（P7.2，2026-09-15）】判据 4 已由三条测试非推断关闭
> （`partiallyMissingSnapshotRowsAreCorruptNotAShorterList` 主判据 + CacheOnly 护栏 +
> 存活订阅护栏；红侧「短列表」变异三条全红、`corruptQuerySnapshotFails…` 亦红）。
> **判定 = Corrupt，用户表现 = 该列表回源一次（不是清空整表）⇒ .3 的 `.sqm` 只重建
> `CachedMediaItem`，不清 `CachedQueryResult` 行**——升级后受影响的只是恰在重建窗口
> 引用被重建行的快照，且它们按本判定逐个回源自愈。

#### 2.2 与 P1 的接缝：删列 = 拆掉一条判损坏的分支

`CacheMappers.kt:51` 与 `:55-58、:69-71` 的判据是「独立表优先、legacy 列回退、**两处都未知才判损坏**」。
删掉 legacy 列，这个判据就只剩一个分支——而 ADR-0065 §5 明确依赖它
（「独立表 NULL 且 legacy 列也 NULL ⇒ 整份判 `Corrupt`，回源取真值」）。

⇒ **删列前必须先确认 P1 落地后独立表一定有行。** 具体是复用 ADR-0065 验证里那条断言：
「只从详情端点来的季 / 集在 `CachedMediaUserState` 中有行，且经一次无关列表写入触发 GC 后仍存活」。
**该断言通过是删列的前置条件**，写进 §6 的退出判据，不靠「反正 P1 做过了」。

### 3. 明确移出的四项及其去处

| 项 | 去处 | 前置条件 / 理由 |
|---|---|---|
| 缓存大小显示 | **上移 P3** | ADR-0067 §3 本就写明「必须同批修复」；且 P3 会让它显示 0（见背景 1） |
| `database-guidelines.md` 填写 | **上移 P3（前三条）+ P4（队列表硬边界）** | 「队列表禁止 `DROP`」这条规范必须在 P4 建表**之前**存在，之后写等于没写 |
| `CacheSchemaMaintenance` 退役 | **本来就在 P3** | ADR-0067 §2 明确 P3 退役全部 17 步；提案 §16 表把它写成 P7 属笔误 |
| `RealMediaRepository` + 其测试 | **独立欠账** | 前置见 §5 |

`CacheCleaner` 的**清除侧**覆盖缺口（`ServerCardDetailsCache`、mpv 磁盘缓存）同为独立欠账。
注意与上表第一行的分工：**P3 修「统计」，不扩「清除」**——理由见 ADR-0067 §3。

### 4. 实验装置只删一个开关，探针不动

提案原文是「删除 `StorageDispatcherExperiment` **等**临时实验装置」，并指向
`stage-follow-ups.md:117`——那一条把 `BlurExperiment` / `ContentExperiment` / `CardRenderExperiment` /
`PageTransitionFrameProbe` / 7 条 `-P` 透传 / `App.kt` 纯色分支打成**一包**，
暂留理由是「C1 仍未开工、C2 剩余项仍可能重开」。

**照原文执行会撞三处**：

1. `stage-follow-ups.md:135` 还有一条**未完成**项：要给 `PageTransitionFrameProbe` 加 `库=` / `条目数=` 两栏。
2. **ADR-0066 的验证要求「首帧内容可见时刻，须有前后对比数据」**——那正是要用这个探针测的。
   本重构一边要删它，一边自己要用它。
3. C1 / C2 是掉帧治理的账，不是本重构的账。本重构无权裁定它。

⇒ **只删 `StorageDispatcherExperiment` 一个开关。** 单独删它有本重构自己的理由，不是搭车：

- **结论已出**：ADR-0051 的 A/B 已由 run9 定论（台账 `stage-8-page-transition-jank-ledger.md:561`
  已判「已用完，可随本批一并删」）。
- **留着有主动危害**：它让「仓储读写跑在哪个线程」有两种可能（`DataModule.kt:217-219`），
  而 P4 的同步器测试本就不许赌时序（ADR-0068「测试纪律」）。多一个能改变调度器的进程级开关，
  等于给那批测试留一个非受控变量。

其余装置的去留**仍归掉帧台账**，本 ADR 不裁定。

### 5. 删 `RealMediaRepository` 的顺序必须反过来

提案称它「未 DI 绑定的生产实现，仅测试与一处诊断字符串引用」。**DI 部分核对成立**——
`DataModuleTest.kt:106` 断言的是 `CachingMediaRepository`。但「仅测试」低估了后果：

`RealMediaRepositoryTest.kt`（316 行）是 `shared/data` 里
`InvalidSession → Unauthorized`（`:146`）、`NetworkFailure`（`:165`）、`ResponseFailure(500)`（`:179`）
在**浏览路径上的唯一断言点**（全仓其余命中都在 playback / userdata / seekpreview）。

**而 P4 要做的正是扩展错误分类**（ADR-0068 §8）。先删掉唯一的映射断言、再去改分类，顺序是反的。

⇒ **前置条件：`CachingMediaRepository` 上先有等价的三类错误映射断言**——
这本来就是 P4 需要写的东西，不是为删除而新增的工作。前置满足后，删除动作本身归独立欠账。

**P4b 已满足该前置**：`CachingMediaRepositoryTest` 现在覆盖 `InvalidSession → Unauthorized`、
`NetworkFailure` 与 `ResponseFailure(500/404)`，并断言浏览读路径请求次数为一次。`RealMediaRepository` 及其测试仍保留，
待后续独立清理；P7 的删除顺序约束继续有效。

### 6. 退出判据（每条可机械检查，逐条独立提交）

| # | 判据 | 检查方式 | 达成单号 / 证据 |
|---|---|---|---|
| 1 | 旧 `suspend` 读方法零调用点 | grep（ADR-0066 §6 已定此判据）。【v1.5 注（P7.1，2026-09-14）：`latest`/`browse` 已删（提交 B），判据对这两个方法已达成；`watchHistory`/`favorites` 因 `RealAggregateContentUseCase.kt:156/:177` → 两处聚合 Route 分区重试（`AggregateHistoryRoute.retryPartition` 等）的传递调用留 **.1b**（先把 `AggregateContentUseCase` 四个 suspend 成员与 Route 重试迁 Flow，属中变更）】【v1.6 注（P7.1b，2026-09-15）：.1b 已删——聚合分区重试迁 use case 内 `awaitOnce` 折叠（`*Partition` 签名保留）后，`watchHistory`/`favorites` 一并删除；`grep -rnE "\.(watchHistory|favorites)\("` 对仓储零命中、接口零 override。**判据 1 整体达成**（latest/browse + watchHistory/favorites 全部零调用零方法）】 | **.1** `6562a426` + **.1b** `670a135f`（`build/p7-gates/p7-1/`、`p7-1b/`） |
| 2 | legacy 五列在 `.sq` 中不存在 | grep `.sq`。【v1.8 已达成（P7.3，2026-09-15）：`grep -nE "watched_status\|playback_position_ms\|playback_duration_ms\|last_played_epoch_ms\|is_favorite"` 对 CachedMediaItem.sq 零命中——8.sqm 搬 22 结构列不搬五列，schema 8→9】 | **.3** `5fd20d3c`（`p7-3/a/mechanical-grep.txt`） |
| 3 | `CacheMappers` 无 legacy 回退分支 | 读代码 + §2.2 的前置断言通过。【v1.8 已达成（P7.3）：toDomain 删三列 Elvis 回退与 is_favorite 回退；判损坏 = 独立表 NULL ⇒ Corrupt 单判据（ADR-0065 §5 v1.x）；§2.2 前置 detailEndpointUserStatesSurviveUnrelatedListGc 改前改后均绿；主判据 independentFavoriteNullIsCorruptWithoutAnyLegacyFallback 红（变异 `?: 0L` 默认 false）绿（HEAD 形态）双证】 | **.3** `5fd20d3c`（同上，`p7-3/red/`） |
| 4 | §2.1 的读路径判定已确认（非推断） | 测试：快照在而行不在时判 Miss/Corrupt（v1.3：现状见 §2.1 注，测试仍缺）。【v1.7 已补测（P7.2，2026-09-15）：`partiallyMissingSnapshotRowsAreCorruptNotAShorterList`（主判据：Default 首发 value==null 且 isRevalidating、MISS 日志含 Corrupt 原文、终态回源重建）、`partiallyMissingSnapshotRowsUnderCacheOnlyIsNotFoundWithoutNetwork`（CacheOnly 护栏）、`liveSnapshotSubscriptionGoesCorruptWhenARowDisappears`（存活订阅护栏）。红侧「短列表」变异三条全红——判据达成】 | **.2** `ca559428`（`p7-2/red/`） |
| 5 | `StorageDispatcherExperiment` 零引用 | grep（含 `DataModule.kt` 与探针注记两处）。【v1.9 已达成（P7.4，2026-09-15）：`grep -rnE "StorageDispatcherExperiment\|storageMainThread" --include=*.kt --include=*.kts` 全仓零命中（排 build）；开关文件删除（`experiment/` 目录随之清空移除）、`DataModule.kt` 的 import×2（含仅剩一处的 `EmptyCoroutineContext`）与 `:248-254` 条件块、探针 `:10`/`:91-94`、`app/desktop/build.gradle.kts:75-76` `-P` 透传全部移除；`storageContext` 固定 `Dispatchers.IO`（ADR-0051 v1.1 同步加注）】 | **.4** `ce0b76f6`（`p7-4/a/zero-ref-grep.txt`） |
| 6 | `PageTransitionFrameProbe` **仍然存在** | 反向判据：防止 §4 被顺手扩大。【v1.9 已验证（P7.4，2026-09-15）：文件仍在，`git diff` 恰好 5 行删 0 行增（1 import + 3 注释 + 1 「存储调度器」注记）；`:86` 三实验引用（`BlurExperiment`/`ContentExperiment`/`CardRenderExperiment`）与 `:87-90` 四条 reportNote、文件其余部分零改动；`stage-follow-ups.md` 的「`库=`/`条目数=`」未完成项未动】 | **.4** `ce0b76f6`（`p7-4/a/probe-diff.txt`） |

**每条独立提交**，便于单独回滚。P7 全是删除，没有独立验收——验收就是「测试仍全绿 + 应用能跑」。

## 明确不做的事

- **不删 `PageTransitionFrameProbe` 及其余实验装置**（§4）。
- **不扩 `CacheCleaner` 的清除覆盖**（那是独立欠账；P3 只修统计）。
- **不为 legacy 列写数据搬运或回填逻辑**（§2）。
- **不在 P7 删 `RealMediaRepository`**（§5，移出且有前置）。
- **不给 P7 设独立验收**（§6）。

## 影响

| 位置 | 改动 |
|---|---|
| `shared/domain/.../MediaRepository.kt` | 删除旧 `suspend` 读方法（19 处 override 随之收敛） |
| `shared/data/.../sqldelight/.../CachedMediaItem.sq` | 删 5 个 legacy 用户态列 |
| 新增 `.sqm` | 重建 `CachedMediaItem`（视 §2.1 结论决定是否连带清 `CachedQueryResult`） |
| `shared/data/.../cache/CacheMappers.kt` | 删 legacy 回退分支 |
| `shared/data/.../experiment/StorageDispatcherExperiment.kt` | 整个删除 |
| `shared/data/.../DataModule.kt:217-219` | `storageContext` 直接用 `Dispatchers.IO` |
| `shared/app-shell/.../PageTransitionFrameProbe.kt:94` | 删「存储调度器」注记一行（**其余不动**） |
| `app/desktop/build.gradle.kts:75` | 删该开关的 `-P` 透传与注释 |

**行为变化**：~~`CachedMediaItem` 清空一次，用户表现为各列表页首次进入回源~~
（**v1.8 已 Superseded**：P7.3 的 8.sqm 搬运 22 个结构列、只删五列，升级零可见变化——
见 §2 的 v1.8 注）。其余全部为纯删除，无行为变化。

## 验证（已执行，2026-09-14 ～ 09-15）

- **§2.1 的读路径判定**：构造「`CachedQueryResult` 有快照、`CachedMediaItem` 无对应行」，
  断言读路径返回 Miss/Corrupt 而**不是**一个变短的列表。**这一条决定 `.sqm` 要不要连带清快照，
  必须先跑，不得后补。** → 见 fix report .2 节。**结论：判 Corrupt（`Query snapshot references
  N items but only M rows exist.`）、用户表现为该列表回源一次——.3 只重建 `CachedMediaItem`、
  不清 `CachedQueryResult` 行。**
- **§2.2 的前置断言**：ADR-0065 那条「详情端点来的季/集在 `CachedMediaUserState` 有行且经 GC 后存活」通过。
  → 见 fix report .3 节。**结论：`detailEndpointUserStatesSurviveUnrelatedListGc` 改前改后均绿，
  删列前置满足。**
- 删列后，用户态读路径的全部既有测试仍通过（钉住「回退分支的消失没有改变净行为」）。
  → 见 fix report .3 节（7 条既有测试处置表）。
- 六条退出判据各自的 grep / 测试。→ 见 §6 表「达成单号 / 证据」列与 fix report「P7 收口」节。

## 修订记录

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-30 | v1.0 | 建立决策：P7 由七项杂物收窄为三项并改名「过渡期清理」；**收窄 ADR-0067 §2 的 `DROP` 窗口表述为「队列表禁止 `DROP`」**，使 legacy 列可用真 `.sqm` 删除；补 §2.1（快照在而行不在的读路径判定，不得推断）与 §2.2（P1↔P7 接缝）两道接缝；实验装置只删 `StorageDispatcherExperiment` 一个开关并写明单独删它的两条理由；`RealMediaRepository` 删除顺序反转（前置为 P4 的错误映射断言）；缓存大小显示与 spec 填写上移 P3/P4；给出六条可机械检查的退出判据 | P7 是本轮唯一未经质询的阶段。质询查出：（a）提案与已 Accepted 的 ADR 在三项归属上冲突，按文档优先级以 ADR 为准；（b）`App.kt:905-913` 硬编码 `$cacheDir/yanamix_cache.db` + `?: 0L` ⇒ P3 上线后该栏恒为 0，属默认 0 式兜底；（c）「删除实验装置」与 `stage-follow-ups.md:135` 未完成项及 ADR-0066 的首帧测量互斥；（d）`RealMediaRepositoryTest` 是浏览路径错误映射的唯一断言点，而 P4 正要改错误分类 |
| 2026-09-03 | v1.1 | P4b 已在 `CachingMediaRepository` 建立三类错误映射断言，满足删除 `RealMediaRepository` 的前置条件 | ADR-0068 v1.1 要求断言必须先落在生产绑定仓储，避免 P7 先删掉浏览路径唯一证据 |
| 2026-09-09 | v1.2 | 将 §2.2 的 `CacheMappers` 行号锚点修正为 `:51`、`:55-58`、`:69-71` | P5h mapper 兼容分支补测后源码行号发生漂移；只澄清引用位置，不改变 P7 删列判据 |
| 2026-09-12 | v1.3 | §2.1 加注：`CachedQueryResult` 自 P5o.2 起为 Browse/Latest 永久读源，不是过渡期产物、不得列入删除对象，「同批一并清」若触发只能是清空行；现状代码 `:1704-1705` 对「快照点名的行不在」判 Corrupt 但无测试断言，§6 判据 4 行尾同步标注「测试仍缺」 | P5o.2（ADR-0069 §4.8.2）改变了本节 §2.1 的前提：该表从「过渡期产物」变为永久读源；读路径判定现状只能登记、不得以推断关闭，补测仍归 P7 |
| 2026-09-13 | v1.4 | §2.1 注补一句：P5p.2（ADR-0069 §4.10）后新增 P7 清理候选——`CacheMetadata` 中 `membership:*:metadata-baseline:v1`/`user-episode-baseline:v1` 旧行、`MediaQuery.minDateLastSaved*` 字段与 Emby 参数拼装（保留为 datasource-api 契约）、`CachedMediaSyncWatermark` 双列冗余（两轴同源） | P5p.2 删除两轴增量与基线标记写入后，这组结构成为无写入方/无读取方的遗留；均无行为影响，登记为 P7 候选而非立即清理（本单不改 schema 与契约） |
| 2026-09-14 | v1.5 | **P7.1 完成：删除 `MediaRepository.latest`/`browse` 旧 suspend 读（提交 A 测试迁移 + 提交 B 生产删除）。** §6 判据 1 行尾加注（latest/browse 已零调用；watchHistory/favorites 因 `RealAggregateContentUseCase.kt:156/:177` → 聚合 Route 分区重试的传递调用留 .1b）；§1 表第 1 行加注——本 ADR 当初未核出该传递链，属事实纠正（原文保留）。随删：`refreshLatest`/`latestCacheKey`、`ItemCacheSource.Latest`（活库已存 'Latest' 行按普通贡献行处理，source_kind 只字符串比较、全仓无反射）、`CachedContentKind.Latest`（唯一生产引用是已删的 latest 缓存读）；`RealMediaRepository`/`FakeMediaRepository` 的 `browse` 下沉 private（observeBrowse 单发射仍用），`RealMediaRepository` 及其测试按「明确不做的事」保留 | ADR-0066 §6 判据 1 的前半；datasource 层 `MediaDatasource.latest/browse`（契约层，含 Emby Suggestions 两步补全）自本单起生产零调用，登记 `stage-follow-ups` 待分配。实施与判定树全表见 `docs/fix-reports/local-first-data-layer-p7.md` 本单 .1 节 |
| 2026-09-15 | v1.6 | **P7.1b 完成：判据 1 整体达成。** 聚合分区重试（并列迁移期最后一处存量 suspend 调用点）迁 use case 内 `ServerFanOut.awaitOnce` 折叠（`favoritesPartition`/`continueWatchingPartition` 签名保留、实现改 observe + 过滤 + 按策略折叠；use case 的 `favorites()`/`continueWatching()` 扇出 Flow 与 `favoritesOnServer`/`continueWatchingOnServer` 删除——生产零调用）；随后删 `MediaRepository.watchHistory`/`favorites`（默认体）与 Caching 实现、`favoritePeople` 私有路径；Real/Fake 两者下沉 private（observe 包装仍用），Fake 的 `observeFavorites` 显式返回同款 Unsupported（原调接口默认体，行为不变） | .1 拆分的后一半按 v1.5 注执行。五段提交 A0/A1/B1/B2/C；`awaitOnce` 四护栏 + 变异红（ForceRefresh 改 `first()` 后 (a)(b) 红）；全量 223 suite/1817 test/7 failed 与基线逐字同（@Test 1813+4）；基准三份数字稳定（favorites 6/9/39/72、watchHistory 5/8/38/71、斜率 0.0033）。datasource 层 `watchHistory`/`favorites` 仍被刷新路径使用、非死代码，不登记。实施全表见 `docs/fix-reports/local-first-data-layer-p7.md` 本单 .1b 节 |
| 2026-09-15 | v1.7 | **P7.2：判据 4 补测达成（生产零改动）。** §2.1 v1.3 注后加 v1.7 补测结论——判定 = Corrupt、用户表现 = 回源一次，**⇒ .3 的 .sqm 只重建 `CachedMediaItem`、不清 `CachedQueryResult` 行**（直接决定 .3 范围）；§6 判据 4 行尾加三条测试名。红侧变异（删 Corrupt 块 + getValue→null 过滤 =「短列表」实现）三条新测试全红且红落被测断言行（:7860 `expected:<null> but was:<[Movie 1…]>` 等）；既有 `corruptQuerySnapshotFails…` 在变异态**也红**（`Expected Failure, actual Success`，:7822）——它靠 `assertFailure` 包装，删全部行 + CacheOnly 时短列表实现返回 `Hit(empty)` 折叠出的恰好也是可失败形态之外的 Success，证实其不足以单独当判据（工单 §3 预判成立） | 订阅路径 Corrupt+Idle 的映射实测为 `Validation(reason)`（`toCachedResource` Corrupt 分支携带原文），比工单预判的 NotFound 更强——照实登记为工单偏差。@Test 1817+3=1820。实施与红绿证据见 `docs/fix-reports/local-first-data-layer-p7.md` 本单 .2 节 |
| 2026-09-15 | v1.8 | **P7.3：判据 2 + 判据 3 达成。** 8.sqm（schema 8→9）删除 CachedMediaItem 五个 legacy 用户态列——**搬 22 结构列、不搬五列**（§2「不写数据搬运」按「不搬用户态值到独立表」口径 Superseded + 说明；§影响「清空一次回源」一并 Superseded：升级零可见变化）；CacheMappers.toDomain 删全部 legacy 回退，判损坏 = 独立表 NULL ⇒ Corrupt 单判据（ADR-0065 §5 v1.x 同步）；reprojectMediaRoots 不再写用户态列，favorite_hint 兜底载体消失（列与写点保留，生产零读点，登记候选清理）。§2.2 前置（detailEndpointUserStatesSurviveUnrelatedListGc）改前改后均绿 | 红侧双形态：迁移测试对 HEAD 六条 `expected:<9> but was:<8>`；mapper 变异（`?: return null` → `?: 0L`）主判据红 `Expected Failure, actual Success`（:6216 CacheOnly assertFailure 步）。A/B 两段合为一（删列即改生成类型，mapper 引用立即编译失败，「A 态全绿」不可构造——工单偏差照实登记）。@Test 1820+1=1821；实施与判定表见 `docs/fix-reports/local-first-data-layer-p7.md` .3 节 |
| 2026-09-15 | v1.9 | **P7.4：判据 5 达成、判据 6 反向核验通过（纯删除，生产提交含本 ADR 与 ADR-0051 v1.1 加注）。** 删除 `StorageDispatcherExperiment`（文件 + `DataModule` import×2/条件块 + 探针注记 + `-P` 透传），`storageContext` 固定 `Dispatchers.IO`；探针与其余 7 条 `-P` 透传零改动（diff 恰 5 行删） | ADR-0051 A/B 已由 run9 定论，开关留着对 P4 时序测试是干扰变量（§4）；`EmptyCoroutineContext` import 经 grep 确认仅该条件块一处用点，随之删除。验证：Android 双模块编译 EXIT=0、全量回归与 @Test 台账见 fix report .4 节 |
| 2026-09-15 | v1.10 | **P7.5：P5p 遗留三项清理完成（stage-follow-ups 对应项勾选）。** ① `MediaQuery.minDateLastSaved*` + Emby 参数拼装删除（`9dc5ed1d`，@Test −1 守卫测试）；② 9.sqm（schema 9→10）水位双列合并单列 `watermark_epoch_ms`——**只搬 metadata 列不 COALESCE**（就绪集合逐字不变；user 列值零读点）+ 同迁移删两条基线标记后缀行（活键 `membership:{s}:{u}` 存活）（`25ca1130`）。§2.1 v1.4 注的三项候选全部标已处理；ADR-0069 v1.37 同步 | 三项均为 P5p.2 后的无读者结构（ADR-0069 v1.33 水位只作就绪标记）。变异红两次：COALESCE ⇒ B 行非 NULL；删 DELETE ⇒ 基线行仍在。@Test 1821−1+1=1821；升级 canary 见 fix report .5 节。**注意：本单三项不属 §6 六条判据，是同性质（并存的第二份东西）的顺带收口** |
| 2026-09-15 | v1.11 | **P7 收口（.6）：状态行改 Implemented；§6 表加「达成单号 / 证据」列（1→.1+.1b、2/3→.3、4→.2、5/6→.4）；验证节改「已执行」并补 §2.1/§2.2 接缝结论与四条出处；页首引言改为实施完成表述。** 另：.3 留下的候选补测「迁移后既有快照点名行仍可 JOIN」已由 .6 补进 migrationEight 用例（no-carry 变异红 `expected:<1> but was:<0>`）；遗留欠账（`RealMediaRepository` 删除、`CacheCleaner` 清除覆盖、决策 21 三项技术债、favorite_hint 等）落 `stage-follow-ups.md` 待分配 | P7 六条判据全部达成且各有独立提交与证据目录；收口后本 ADR 不再有未完成事项，后续清理全部为独立欠账、不再按 P 编号 |
