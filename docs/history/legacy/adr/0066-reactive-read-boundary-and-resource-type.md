# ADR-0066：响应式读边界与 `Resource<T>` 类型

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0066-reactive-read-boundary-and-resource-type.md`，原SHA`79ecb849853736f7b6317d839f6b6c3c225651a2a00d23472b563946481bbcaa`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[request-cache-lifecycle.md](../../../development/data/request-cache-lifecycle.md)、[request-ownership.md](../../../development/ui/request-ownership.md)、[progressive-aggregation.md](../../../development/data/progressive-aggregation.md)。


<!-- migration-source-review:start -->
> 职责校准（2026-10-02，基线 `36d22616`）：当前 Resource 与缓存读取规则归[请求专题](../../../development/data/request-cache-lifecycle.md)，完整度/订阅/刷新归[请求归属](../../../development/ui/request-ownership.md)，两种扇出与一次性折叠归[渐进聚合](../../../development/data/progressive-aggregation.md)。本文保留决定、实施时点和反证，不再作为阶段执行清单；末尾“P2 后续仍须执行”中的 P2d/事件退役条目已有本文后续完成记录，不自动重开。
>
> “全部读路径响应式”限于这次迁移覆盖的缓存读链路，不表示现有 libraries/genres/details/personDetails 等 suspend API 全已删除。单分区结果失败与上游直接抛异常不同；分区刷新也不能套用一次性骨架到达即清的规则。历史计数、首帧性能和真机范围不由本次静态核对重新认证；旧正文完整保留。
<!-- migration-source-review:end -->

- 状态：**Accepted / Implemented（P2a + P2b + P2c + P2d，2026-09-01）—— P2 已收口：全部读路径为响应式，`CachedContentRefreshed` 已删除。**
- 日期：2026-08-30
- 阶段：本地优先数据层重构 **P2**（与 P3 互不依赖，可并行）
- 关联：退役 [ADR-0041](../../../adr/0041-stage-8-data-change-refresh-trigger.md) 的 `CachedContentRefreshed` 重读机制；
  重新打开 [ADR-0045](../../../adr/0045-cache-and-image-loading-identity-lifecycle.md) §2 关于 `CacheRead.Hit(value, freshness)` 的实现取舍；
  收敛 [ADR-0062](../../../adr/0062-library-partial-refresh-failure-keeps-cached-content.md) 的失败保留语义
- 提案：[`local-first-data-layer-redesign.md`（归档索引）](../../archive.md#source-ab29bab775dfc9889c6be50e6129cde8362aeb5f)

> **P2a 实施边界**：已建立 `Resource<T>`、并列 Flow 契约与 SQLDelight 响应式读取范式，并迁移
> `genres → LibraryBrowserStateHolder` 一条列表路径。详情/人物详情、其余 holder 与事件总线全量退役仍未实施。
> 实现提交：`6faa681b`（domain 契约）、`e5990d59`（单 SQL 响应式缓存）、`e76b2770`（holder 迁移）。

> **P2b 实施边界**：已迁移媒体详情、条目摘要与人物详情三条读，并让 `DetailsStateHolder` /
> `PersonDetailsStateHolder` 消费响应式边界。其余列表 holder、两个 Provenance 枚举收敛与事件总线退役仍留在 P2c。
> 实现提交：`7d6fe970`（并列契约）、`ad44fa7d`（两段 SQL Flow）、`da376785`（holder 迁移）。

> **P2c 实施边界**：并列新增 libraries / browse / watchHistory / favorites Flow，迁移四个单服务器
> holder。四处单服 `cacheReloadJob` 已删除；聚合收藏/历史仍消费事件，故事件定义、data 发射点和
> 两处聚合 job 保留到 P2d。

> **P2d 实施边界（P2 收口）**：新增 `ServerResourceUpdate` 与响应式扇出，迁移聚合历史与聚合收藏；
> 删除两处 `cacheReloadJobs`、`CachedContentRefreshed` 事件定义与发射点、`notifyOnCommit` 及全部
> 残留分支/注释；`CacheRead.Hit.lastLoadedAtEpochMs` 收紧为非空并删除随之无用的 metadata 点查重载。
> `CachedContentKind` 与总线其余四个变体保留。实现提交：`44d7e739`（数据层扇出）、
> `5a210cb5`（聚合历史）、`d3bce8b0`（聚合收藏）、`24160782`（事件退役）。

## 背景

### 新鲜度出不了仓储边界

- `DomainResult` 只有两个变体、各一个字段（`DomainResult.kt:3-7`）：`Success(value)` / `Failure(error)`。
  **没有来源，没有新鲜度，没有加载中。**
- `CacheRead`（`CacheRead.kt:15`）是 `internal` 的，`Hit` 只有 `value`。
  它的 KDoc（`:10-14`）记录了一次**明确的取舍**：ADR-0045 §2 原本规定 `Hit(value, freshness)`，
  实现时**故意去掉了 `freshness`**，因为算它要多一次 `CacheMetadata` 查询，
  于是新鲜度留在了 `cachedLoad` 的决策点上。
- 结果：新鲜度只活在 `cachedLoad` 的**局部变量**里。仓储的 19 个方法全部 `suspend`，
  **零个返回 `Flow`**（`MediaRepository.kt:30-117`）。

### 于是 feature 层发明了一套补救机制

`CachedContentRefreshed`（`DataChangeBus.kt:63-68`）的 KDoc 把问题说得很清楚：

> 缓存仓储的后台刷新此前**没有任何回传通道**……于是「先给陈旧数据、后台再刷新」这套
> stale-while-revalidate 只做了前半句。

补救的形状是：**发一条粗粒度事件 → 6 个 holder 各自静默重读一次**。
6 处 `cacheReloadJob` 全部复制同一句 `if (cacheReloadJob?.isActive == true) return`。
`CachedContentRefreshed` 只有**一个**发射点（`CachingMediaRepository.kt:1177-1186`）、**7 个**消费点。

`sqldelight-coroutines`（`asFlow()` / `mapToList()`）**已经在依赖里**
（`libs.versions.toml:89`，`shared/data/build.gradle.kts:26`），**全仓零使用**。

## 决策

### 1. 新增 `Resource<T>`，只承载「一份载荷在本地的状态」这一个轴

```kotlin
data class Resource<out T>(
    /** 本地当前值。null 严格表示「本地没有」，与「有但是空集合」不同。 */
    val value: T?,
    /** 该值的来源。value == null 时恒为 None。 */
    val origin: Origin,
    /** 上一次成功回源的时刻。null 表示「从未成功加载过」。 */
    val lastLoadedAt: Instant?,
    /** 是否有一次回源正在进行。这是数据层事实，不是「用户按了刷新」。 */
    val isRevalidating: Boolean,
    /** 最近一次回源失败。与 value 正交：有值也可能有失败。 */
    val lastFailure: DomainError?,
) {
    enum class Origin { None, Cache, Server }
}
```

四条判据由此**派生**而非各页面各判一遍：

`Resource` 的 `init` 还禁止「无值、从未成功加载、未在回源、无失败」的不可解释空状态，
使上表判据成为类型层面的可执行约束；`CacheRead.Corrupt` 终态由数据层映射为不可重试的
`DomainError.Validation`，不会再折成永久 Loading。

| UI 表现 | 判据 |
|---|---|
| 直出内容、不转圈 | `value != null` |
| 全屏加载态 | `value == null && lastLoadedAt == null` |
| 空态 | `value` 是已加载的空载荷（列表路径即 `emptyList()`），且 `lastFailure == null` |
| 错误 + 重试 | `value == null && lastFailure != null` |
| 内容 + 轻提示（降级） | `value != null && lastFailure != null` |

第 2 行是决策 10 的直接落点：**库中从未加载过时，全屏转圈是正确的**；
加载过但为空则显示空态。`value == null` 继续严格表示「本地没有」，不得同时拿来编码空列表；
区分机制**已经存在**——`CacheMetadata.last_refresh_epoch_ms`
与行内容本就分开存储（`CacheMetadata.sq`，5 列）。

### 2. 明确**不吸收**的三类轴 —— 这是本 ADR 最重要的约束

复核确认 feature 层现有 **9 个**状态类型，只有 2 个属于本 ADR 的轴。
把其余的并进 `Resource` 会**丢掉扇出的 N 元结构**或**破坏既有契约**：

| 类型 | 位置 | 轴 | 处置 |
|---|---|---|---|
| ~~`DetailProvenance`~~ | 原 `DetailsSummaryProjection.kt` | **来源 + 字段完整度（两轴混在一起）** | **P2c 已退役**；来源由 Resource 表达，feature 只保留 `hasFullDetailFields` |
| ~~`PersonProvenance`~~ | 原 `PersonDetailsUiState.kt` | **来源** | **P2c 已退役**；UI 不消费来源，失败保留由 Content 是否存在决定 |
| `SectionStatus` | `LibraryUiState.kt:15` | 每个 rail 一个状态，N 个 rail | **保留** |
| `LibraryUiState.Partial` | `LibraryUiState.kt:70` | 上一条的页面级汇总 | **保留** |
| `LibraryLoadFailureSource` | `LibraryUiState.kt:49` | 哪条独立腿失败了 | **保留** |
| `PartitionStatus` | `ServerPartitioned.kt:47` | 每台服务器一个状态 | **保留**（P2d 复核确认：`Degraded.error` 被自动重试判据消费） |
| `CrossServerMatchState` | `DetailsUiState.kt:218` | 功能开关 + 用户意图 + 扇出 | **保留** |
| `CrossServerCardState` | `DetailsUiState.kt:254` | 扇出 + 失败，**为一处 UI 投影刻意熔合** | **保留**（先例：在 UI 边缘熔合，不在读类型里熔合） |
| `CrossServerEpisodeEvaluationState` | `DetailsUiState.kt:301` | 失败 + 请求身份 | **保留** |

**第三类被点名保护的是 `isRefreshing: Boolean`。** 它出现在 6 个 UI 状态类型上，
语义是**用户按了刷新**，全仓一致地与后台 SWR 区分（`LibraryStateHolder.kt:178-180`
的注释直说「**不进 Loading、不置 isRefreshing**——这不是用户发起的操作」）。
数据层字段实施时命名为 `Resource.isRevalidating`，刻意避开 UI 的 `isRefreshing`；两者**不得合并**。

**依据不是偏好，是仓内既有习惯**：`AggregateContentUseCase.kt:18-24` 用
`Flow<DomainResult<ServerPartitionUpdate<T>>>` 把正交的轴**嵌套**而非压平——
外层答「骨架建不建得起来」，内层答「每台服务器进展如何」。本 ADR 沿用该形状。

### 3. `DetailProvenance` 拆成两件事，不是一件

它今天同时编码「来源」和「字段完整度」：`CachedDetail` 与 `Server` **只差新鲜度**，
而 `CachedSummary` 与 `CachedDetail` **只差完整度**（前者没有季/集/演职/章节）。

拆法：详情页本来就在消费**两个不同的载荷类型**——`Resource<MediaDetail>`（来自 `cachedDetail`）
与 `Resource<MediaItem>`（来自 `cachedSummary`）。来源由各自的 `Resource.origin` 表达；
**完整度是「holder 选了哪一层」的结果**，留在 feature 层作投影关注点，不进数据层类型。

> **P2c 实施裁决**：`DetailsScreen` 只用 provenance 判断字段是否完整，不区分 Cache/Server；人物页
> 完全不读取 provenance。故删除两个枚举：详情状态收窄为 `hasFullDetailFields`，人物状态不再携带来源。
> “Server sticky” 没有 UI 消费，删除后由“已有 Content 不被失败清空”的直接契约保住可见行为。

### 4. `Resource` **不**嵌套在 `DomainResult` 里

不写 `Flow<DomainResult<Resource<T>>>`。理由：本 ADR 的全部要点就是
**内容与失败可以同时存在**（决策 11：有内容 ⇒ 保留 + 轻提示，绝不清空）。
外面再套一层非此即彼的 `DomainResult` 等于把刚拆开的东西重新粘上。
失败以 `lastFailure: DomainError?` 的形式**嵌套在 `Resource` 内部**，
`DomainError` 的五分类（含 `Unauthorized`）原样保留、继续承载失败严重性轴。

### 5. 重新引入新鲜度：为什么 ADR-0045 当时的取舍现在不适用

当时去掉 `freshness` 的理由是「算它要多一次 `CacheMetadata` 查询」，且**当时没有任何消费者**。
现在两个输入都变了：

- **有消费者了**：决策 10 的「从未加载 vs 加载过为空」**只能**由 `last_refresh_epoch_ms` 回答。
- **成本形态变了**：`Flow` 版读路径是一次**订阅式查询**，内容与 metadata 可以在
  **同一条 SQL** 里取（`CacheMetadata` 与内容表在同一个库，PK 均含 `(server_id, user_id)`），
  而不是每次读再点查一次。

> **这条成本论证必须在实施时验证。** 若最终无法把 metadata 并进同一条查询，
> 本节的论证即失效，须回到 ADR 重新裁决，**不得默默退回「每次多一次点查」并继续声称成本不变**。

> **P2a 实测结论：成立。** 选择的 `genres` 路径以 `CacheMetadata` 为驱动表，单条 LEFT JOIN 同时读取
> `last_refresh_epoch_ms`、`CachedGenre` 与 `CachedMediaImage`。0 行表示从未加载；metadata sentinel +
> null genre 表示已加载空列表。`genresFlowReadsContentImagesAndMetadataWithOneSelect` 断言一次快照读取仅
> 1 条 SELECT，且 SQL 同时包含三张表；临时恢复 metadata 点查后该测试按预期变红。

> **P2b 裁决：三条 freshness 成本天然成立；媒体详情用户态按两段查询接受。**
> `CachedMediaDetail`、`CachedPersonDetail`、`CachedMediaItem` 的主行都自带 `cached_at_epoch_ms`，
> `selectById` / `selectByIds` 本来就在读取该列，因此三条路径不需要 `CacheMetadata`、不增加 metadata 点查。
> 媒体详情与人物详情的用户态 id 位于 JSON payload 内，必须先解码外层主行，再以
> `flatMapLatest` 对当前 id 集执行一次 `selectByMediaIds(... IN ?).asFlow()`；这不是 freshness 的额外成本，
> 而是 ADR-0065 §4 已接受的结构组装成本。媒体详情继续固定为 2 条 SQL（blob 一条 + 用户态批量一条），
> 不得把本裁决曲解成 N+1 或“每次额外点查 metadata”。

> **P2c 实测结论：列表 §5 成立。** libraries 使用 metadata + library + image 单条订阅 SQL；
> browse/watchHistory/media favorites 以 metadata 驱动 membership snapshot，让 item/user-state/image
> 参与同一 query listener，随后固定三次批量组装，总计 4 条 SELECT、无 metadata 点查、无 N+1；
> favoritePeople blob 直接使用主行 `cached_at_epoch_ms`。成功提交后的 committed read 不再以 datasource
> 原值与缓存反序列化结果完全相等作为确认条件，避免排序/去重差异导致永久 revalidating。

### 6. 逐个页面迁移，并列新增而非替换签名

`MediaRepository` 的 19 个方法全部 `suspend`，其中 `details` 当前有 **25 处 override**
（3 个生产实现 + 22 个测试替身）。一次性换签名会同时点燃全部替身。

做法：**并列新增 `Flow<Resource<T>>` 方法，旧 `suspend` 方法保持不动**，
接口给默认实现（返回单元素 Flow 或 `Unsupported`），测试替身**可暂不实现**。
10 个 holder 逐个迁移，每迁一个跑一次测试、独立编译、独立提交。
全部迁完后删除旧方法——**清理并入 P7，并以「旧 `suspend` 方法零调用点」作为退出判据**。

> **一条须写进实施纪律的约束**（[ADR-0070](0070-transitional-cleanup-scope-and-exit-criteria.md) §1）：
> 过渡期横跨 P4 与 P5 两个阶段。**本阶段完成后新增的读路径一律只用 `Flow<Resource<T>>`**，
> 旧 `suspend` 方法只允许存量调用点继续用到 P7。否则 P7 的清理面会越滚越大，
> 而「两套读方法并存」本身就是本 ADR 要消除的结构性含糊。

理由很实际：仓内已有 7 个既有失败（G2 基线），一次性大改后无法区分新旧红。

> **【v1.7 注（P7.1b，2026-09-15）】**本节「全部迁完后删除旧方法」已执行完毕：
> `latest`/`browse`（P7.1）与 `watchHistory`/`favorites`（P7.1b）全部删除，判据
> 「旧 `suspend` 方法零调用点」整体达成。聚合分区重试是并列迁移期**最后一处**存量
> suspend 调用点（`RealAggregateContentUseCase` 的 `*Partition` 成员 → 两处聚合 Route
> 的分区重试，均传 `ForceRefresh`），其迁移形态 = **use case 内对单服务器 Flow 折叠一次**
> （`ServerFanOut.awaitOnce`，按 cachePolicy 分流：`Default` 取首个有值发射不等刷新、
> `ForceRefresh` 等首个非刷新中发射且终态带错优先 Failure）。**否决** Route 侧折叠
> （各 Route 自己订阅再折叠）：要改 `retryContentLoad` 接线、`toPartition` 复用与 6 个
> feature 测试替身，影响面数倍，且 Route 侧重试契约（v1.5 `shouldAutoRetry` 显式收敛）
> 无需变——一次性读的语义属 use case（`loadServerPartition` 本就是「初次 fan-out、自动
> 重试和手动重试共同复用」的单服务器实现），不属页面。

### 7. 退役事件总线的重读路径

`DataChangeEvent.CachedContentRefreshed` 与 6 处 `cacheReloadJob` 一并删除。
那句 `if (cacheReloadJob?.isActive == true) return` **不是节流阈值也不是次数上限**
（每处注释都这么写），`Flow` + `distinctUntilChanged` 天然取代它，**没有需要保留的限制**。

`DataChangeBus` 的**其余四个变体保留**——它们表达的是「用户做了一个动作」，
不是「缓存刷新完了」，在 P4 仍有用途。

> **P2d 已执行**：事件类型、唯一发射点、`CacheRefreshContext.notifyOnCommit` 与 6 处 `cacheReloadJob(s)`
> 全部删除。`CachedContentKind` **保留**——它还是 `CacheIdentity` 单飞去重身份的一部分与结构化日志的
> `cache.kind`，与总线无关。总线其余四个变体按本节原意保留。
>
> 一处顺带消失的判定：聚合收藏原先必须比对 `event.kind` 与 `event.userId`，因为事件是全局广播、
> 不带缓存键。订阅按查询建立后缓存身份与 session scope 都由订阅自己承载，
> `FavoritesTab.cachedContentKind()` 因此无调用点，一并删除。

## 明确不做的事

- **不引入新依赖**：`sqldelight-coroutines` 已在编译类路径上。
- **不改 `CachePolicy` 三态**（`Default` / `ForceRefresh` / `CacheOnly`）与 12 小时 TTL 的产品含义（决策 16）。
  本地优先与 TTL 正交；「新鲜命中时完全不发请求」的现状已确认并接受。
- **不动 `CacheOnly ⇒ 零网络` 这条全局不变量**，也不动「未命中返回显式 `NotFound`
  是真实答复而非降级」这条语义（`CachedMediaSummarySource.kt:20-21`）。
- **不给搜索加缓存**（2026-08-26 已由用户裁定）。

## 影响

| 层 | 改动 |
|---|---|
| `shared/domain` | **已完成**：`Resource<T>`；并列新增 genres、四类列表、详情/人物详情与摘要 Flow；`CachedContentRefreshed` 已删除、`CachedContentKind` 保留；旧 suspend 方法留到 P7 |
| `shared/data` | **已完成**：列表 metadata snapshot、详情两段 Flow、摘要组合、按服务器响应式扇出；事件发射点与 `notifyOnCommit` 已删除；`CacheRead.Hit.lastLoadedAtEpochMs` 非空 |
| `shared/feature/*` | **已完成**：Genres、四个单服 holder、媒体/人物详情、两条聚合路径；Provenance 已收敛；6 处 `cacheReloadJob(s)` 全部删除 |
| `shared/app-shell` | 单服与聚合 holder 构造参数均已收敛（移除 bus / `currentUserIdForServer`）|

**这是本计划中改动面最广的一阶段**，但它**不动 schema**，且逐页面迁移使每一步可回滚。

**刷新失败表现**：有内容 ⇒ 保留 + 轻提示（复用既有 `Degraded`）；无内容 ⇒ 真实错误 + 重试，
不显示空列表。**错误展示的最终形态为临时结论，待后续单独设计**（决策 11）。

## 验证

### P2a 已执行（2026-08-31）

- `genresFlowDistinguishesNeverLoadedFromLoadedEmptyAndEmitsAfterCacheWrite`：订阅时无 metadata 发
  `value=null + isRevalidating=true`；同一 Flow 在缓存事务提交后自动发出 `emptyList()` 与回源时间。
- `neverLoadedAndLoadedEmptyGenresProduceDifferentUi`：Genres 页签前者保持 Loading，后者进入真实空态。
- `genresFlowKeepsCachedContentWhenRevalidationFails`：陈旧内容仍在，`lastFailure` 为
  `ExternalFailure`；无关共享表 invalidation 不清失败、不重复发相同 Resource。
- `genresFlowJoiningExistingSuspendRefreshReachesTerminalResource`：Flow 加入同 identity 的既有 suspend
  刷新后仍到达 `isRevalidating=false`，没有等待下一次发射的竞态。
- `backgroundGenreRevalidationUpdatesContentWithoutSettingUserRefreshing`：后台重新校验更新内容但 UI
  `isRefreshing` 保持 false；临时把数据层字段直接写入 UI 后测试变红。
- §5 成本门：一次 joined SELECT；临时增加 metadata 点查后成本测试变红，恢复后通过。
- 受影响模块完整 Desktop 测试与 `compileAndroidMain` 均通过；测试命令带
  `--rerun-tasks --no-build-cache`。
- 全量 Desktop：202 classes / 1528 tests / 8 failures / 0 errors / 0 skipped。稳定七项与 P1/P3 基线
  一致；额外一项为已登记的 `WindowsMediampSmokeTest.anime4kPerformanceModeChangesMpvShaderList` 波动，
  单独重跑通过。

### P2b 已执行（2026-08-31）

- `detailsFlowEmitsNeverLoadedThenCachedDetailAfterWrite` / `personDetailsFlowEmitsNeverLoadedThenCachedPersonAfterWrite`：
  无主行时先发 `value=null + isRevalidating=true`；详情/人物事务落库后同一 Flow 发出完整值与主行时间。
- `cachedSummaryFlowEmitsAfterAListWrite`：摘要无行时为本地无值；browse 写入主体/图片/用户态后同一订阅发出摘要。
- `detailsFlowKeepsCachedContentWhenRealtimeLoadFails` / `personDetailsFlowKeepsCachedContentWhenRealtimeLoadFails`：
  回源失败时缓存内容保留，`lastFailure` 为 `ExternalFailure`。
- `detailsFlowReadsBlobAndAllUserStatesWithTwoSqlQueries` 与 ADR-0065 既有 suspend 断言共同证明媒体详情始终为
  2 条 SQL；id 来自 payload，inner 为一次批量 `IN` 查询。
- `detailsFlowRejectsAResponseAfterTheSessionUserChanges`：请求期间用户身份变化时拒绝旧 scope 缓存提交。
- `summaryArrivingAfterFullDetailNeverDowngradesThePage`：摘要晚于完整详情到达时仍保持完整详情；临时改为
  摘要按到达顺序覆盖后测试按预期变红，恢复显式优先级后转绿。
- 主加载 Flow 取消取代 `loadGeneration`；season watched mutation 的独立 job、跨服 generation/token 保留。
  手动刷新意图只作用到首个终态，后续普通 Cache 发射不置 UI `isRefreshing`、不重复选轨协商。
- 受影响四模块完整 Desktop 测试与 Android `compileAndroidMain` 通过。全量 Desktop：
  202 classes / 1539 tests / 9 failures / 0 errors / 0 skipped；稳定七项与 P2a 基线一致，另两项为已登记的
  stale refresh 与 MediaMP smoke 波动，均单独重跑通过。全部命令带 `--rerun-tasks --no-build-cache`。

### P2c 已执行（2026-09-01）

- libraries、browse、watchHistory、favorites 覆盖写后发射、never-loaded/loaded-empty、内容+失败与
  CacheOnly 初始 miss 后同一订阅恢复。
- 四个单服 holder 覆盖数据库发射、空态区分、失败保留与后台重校验不置 UI `isRefreshing`；
  临时合并两个刷新轴后目标测试均按预期变红，恢复后转绿。
- `LibraryStateHolder` 继续嵌套 `SectionStatus` / `Partial` / failure source；分区（rail）订阅按
  `LibraryId` 增量维护——身份不变则复用既有订阅，库清单再发射不重建；库清单**成员身份**真的变化时，
  消失的库取消订阅、新出现的库新建订阅。rail 发射同步重建推荐定稿池，不把 N 元状态压入 Resource。

  > **本条结论已于 2026-09-01 更正（v1.6），原文保留于此以备查：**
  >
  > > `LibraryStateHolder` 继续嵌套 `SectionStatus` / `Partial` / failure source；**库清单发射会重建 rail 订阅**，
  > > rail 发射同步重建推荐定稿池，不把 N 元状态压入 Resource。
  >
  > 原文错在**把一个缺陷当成正常行为记录下来**。「库清单发射会重建 rail 订阅」当时是实现的真实表现，
  > 但它不是设计意图，而是 `observeLibraries(...).collectLatest { coroutineScope { forEach { launch { collect } } } }`
  > 这个形状的后果：`coroutineScope` 要等全部子协程结束，而 `collect` 是无限循环，故 lambda 永不完成，
  > `collectLatest` 于每次上游发射取消并重跑它，重建全部约 10 个 `observeBrowse` 订阅。
  > 该缺陷已由 `27971ff3` 修复，诊断与证据见下文「重订阅-刷新闭环」一节。
  >
  > **为什么这条错误陈述特别危险**：AGENTS.md 的文档优先级把已接受 ADR 排在 Stage Plan 之上，
  > 而本 ADR 状态为 Accepted / Implemented。读到该句的人会认为重建是刻意设计，从而
  > **不去修它，甚至在别处照此形状复制**。ADR 的验证节记录的是「实现现状」，
  > 因此它必须与代码同步更正——否则一条实测出来的缺陷会被文档追认为决策。
- `DetailProvenance` / `PersonProvenance` 已退役；详情只保留字段完整度布尔，人物页以 Content 存在性
  直接决定失败保留。
- 四处单服 `cacheReloadJob` 归零；聚合收藏/历史的两处 job、事件定义与 data 发射仍存在。
- 受影响 7 个模块 Desktop 测试、app-shell Desktop 编译及 8 个相关 Android `compileAndroidMain` 通过。
  全量 Desktop：203 classes / 1562 tests / 8 failures / 0 errors / 0 skipped；7 项与 G2 稳定基线一致，
  额外一项为 MediaMP smoke 波动、单独重跑通过；stale refresh 波动在目标回归运行中出现一次并单跑通过。
  全部命令带 `--rerun-tasks --no-build-cache`。

### P2d 已执行（2026-09-01，P2 收口）

- 两条聚合路径各自覆盖：某分区写入后经同一订阅发射（不点亮刷新指示、不产生额外点查）、
  **单台服务器失败不牵连其它分区**、「从未加载」与「加载过且为空」产生不同分区状态、
  后台重校验不置 UI `isRefreshing`。聚合收藏另加「演员页签以 `favoritePeople` 建立自己的订阅」。
- `contentWithFailedRevalidationKeepsItemsAndDoesNotRetryOnItsOwn`（两条路径各一）钉住
  **自动重试触发条件不得放宽**：只用 `hasRetryableContentFailure()` 会把「陈旧内容 + 后台校验失败」
  也判成可重试，而迁移前那种情况一次网络重试都不发。`shouldAutoRetry` 收敛为
  `value == null || cachePolicy == ForceRefresh`，再加 `!isRevalidating` 与同分区去重。
- §17.4 第 2 条活缺陷（任意 throwable → `ExternalFailure`，使数据库损坏也被判成可重试）**未修**，
  归 P4；已复核三个新增条件全为收紧，重试只可能比迁移前更少触发。
- **不再发出 `CachedContentRefreshed`** 以数据层原发射点为断言：两条 SWR 路径断言总线为空，
  并用 `CacheOnly` 读回新值证明刷新仍然落库。`staleConsumersShareOneBackgroundRefreshPerCacheKey`
  原以该事件为同步点，改为订阅 `observeLibraries(CacheOnly)` 等新值。
- 反向红：分别临时把两条路由的 `Resource.isRevalidating` 直接写入 UI `isRefreshing`，
  `backgroundRevalidationUpdatesContentWithoutSettingUserRefreshing` 均按预期变红，恢复后转绿。
- `CacheRead.Hit.lastLoadedAtEpochMs` 转非空：11 处活构造点已全部传真值，唯一依赖默认值的
  `emptyListIfSnapshotExists` 无调用点且手中已有 metadata 行。删除 6 处 `requireNotNull`、
  `cachedLoad` 的 `?:` 回退与 `isStale(scope, cacheKey, maxAgeMs)` 重载——**净减一次 metadata 点查**。

### 重订阅-刷新闭环：P2c 记错的那条行为（2026-09-01 修复）

上文 P2c 验证节把「库清单发射会重建 rail 订阅」记成了正常行为。它实际是一个自我维持的缺陷，
横跨 P2a~P2d 五个提交，1593 个测试全绿。完整诊断见
[`p2-reactive-read-resubscription-loop.md`（归档索引）](../../archive.md#source-4138491a954fa84bc56b588440805b9e4a423321)。

- **机制**：内层分区订阅建在外层 `collectLatest` 的 lambda 内，而 `coroutineScope` 等不到无限
  `collect` 结束 ⇒ lambda 永不完成 ⇒ 每次库清单发射都重建全部约 10 个 `observeBrowse` 订阅。
  每次重订阅重跑 `observeCachedResource` 的建立段（无 `shareIn`），**重新发起一次后台刷新** ⇒
  写缓存 ⇒ `CacheMetadata` 表级 listener 让库清单再发射 ⇒ 又一轮。读触发写、写触发读。
- **判据一（重订阅而非重发射）**：`logCacheResult`（`CachingMediaRepository.kt:549-567`）位于
  `channelFlow` 建立段、两个 `collect` 之前，发射路径零日志调用。实测 4021 条「获取媒体库列表」的
  **traceId 各不相同**；trace 在建立段由 `withNewTrace` 生成一次，重发射不会产生新 traceId。
  ⇒ 4021 条 ≈ 4021 次订阅激活。
- **判据二（环已断开而非仅变慢）**：修复后空闲 30 秒**零增长**（总行数与该操作条数均无变化）。
  环是自我维持的，若只是变慢仍会持续增长。
- **前后**：「获取媒体库列表」4021 → 6；日志总行数 13847 → 318；Error 0。
- **修法**：分区订阅提为 `MutableMap<LibraryId, Job>` 增量维护并改挂 `cacheObservationJob`，
  与 §2 的「嵌套而非压平」一致——N 元结构没有被压进 `Resource`，只是订阅生命周期从
  「随上游发射整体重建」改为「按身份复用」。
- **本 ADR 的决策一条未改**：未加 `shareIn`（刷新已由 `inFlightCoordinator.execute(identity, intent)`
  按 `CacheIdentity` 去重，并发订阅者 join 同一次在途刷新，加共享会改变「每订阅者各自触发刷新」的语义）；
  未改 `maxAgeMs`（ADR-0052 的产品决策，「明确不做的事」已写明不改 TTL 产品含义）；
  未加 debounce / 时间阈值 / 条数上限（AGENTS.md 禁止无依据防御性编程）。
- **测试缺口已补**：`LibrarySubscriptionRebuildTest` 断言「一个订阅周期内每库的 `observeBrowse`
  建立次数不增长」。此前全部断言都是「读出来的值对不对」，**没有一条数订阅次数**，
  这正是缺陷能存活五个提交的原因。

> **对其余各节的核对结论**：逐句复查 P2a / P2b / P2c / P2d 四段验证节与「影响」表，
> **除已更正的 `:272` 外没有发现同类「把缺陷记成结论」的句子**。其余陈述或为断言名称、
> 或为可独立复核的成本/语义结论（如「固定 2 条 SQL」「单台失败不牵连其它分区」），
> 未发现把当时的实现瑕疵写成设计意图之处。

### P2 后续仍须执行

- P2d 迁移聚合收藏/历史，同时保留 `PartitionStatus` 等分区轴。
- 聚合消费点迁移后删除 `CachedContentRefreshed`、剩余两处 `cacheReloadJobs` 与 data 发射点，并补“不再发出事件”断言。
- 首帧内容可见时刻前后对比数据。

## 修订记录

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-30 | v1.0 | 建立决策：新增单轴 `Resource<T>`；明确不吸收扇出/失败严重性/用户意图三类轴（附 9 类型对照）；`DetailProvenance` 拆为来源与完整度；不嵌套于 `DomainResult`；重新引入新鲜度并给出与 ADR-0045 取舍不同的成本论证；逐页面并列迁移 | 见提案 v3.4 §P2 与调研第 6 章。9 类型对照与「嵌套而非压平」的先例来自 2026-08-30 的定向复核 |
| 2026-08-30 | v1.1 | §6 补一条实施纪律：本阶段完成后**新增**的读路径一律只用 `Flow<Resource<T>>`，旧 `suspend` 方法只允许存量调用点用到 P7 | 质询 P7 时发现过渡期横跨 P4 与 P5 两个阶段。原文只规定「全部迁完后删除旧方法」，未约束期间**新写**的代码 ⇒ P4/P5 若继续用旧方法，P7 的清理面会越滚越大，而「两套读方法并存」正是本 ADR 要消除的结构性含糊 |
| 2026-08-31 | v1.2 | P2a 部分实施：`Resource` 后台字段定名 `isRevalidating`；澄清空列表不使用 null 编码；并列新增 `observeGenres` 默认 Unsupported；以单条 metadata+genre+image SQL 迁移 `LibraryBrowserStateHolder` 的 Genres 路径；回填红绿与两项反向红；override 统计更正为 25 | 选路要求只有一个 holder 且不参与聚合，7 条 cachedLoad 中仅 genres 满足。实施证明 §5 成本论证成立，同时保留详情、其余 holder 与事件总线后续范围 |
| 2026-08-31 | v1.3 | P2b 部分实施：并列新增媒体/人物详情 Flow 与摘要 Flow；三条 freshness 直接取主行时间；媒体/人物 payload 经 `flatMapLatest` 批量订阅用户态；详情 holder 采用显式完整度优先级并完成反向红；主加载取消取代 generation | 详情路径没有 CacheMetadata，§5 的自废条款须重新裁决；id 藏在 JSON 内使两段查询不可合并，但 freshness 本身零额外点查。P2c 继续负责其余 holder、Provenance 收敛与事件退役 |
| 2026-09-01 | v1.4 | P2c 实施：新增四类列表 Flow 与响应式 snapshot；迁移四个单服 holder 并删除其事件重读；保留 Library 的 N 元状态；退役两个 Provenance 枚举；将总线最终删除拆到 P2d | 聚合收藏/历史仍拥有 `PartitionStatus` 等保留轴，不能与单服迁移混做；UI 复核证明 sticky Server 无消费，而详情完整度仍须单独保留 |
| 2026-09-01 | v1.6 | 更正 P2c 验证节「库清单发射会重建 rail 订阅」一句为修复后的真实行为（按 `LibraryId` 增量维护、身份不变则复用），原结论按 AGENTS.md「不允许静默覆盖」保留并标注错在哪；新增「重订阅-刷新闭环」验证节记录 traceId 证据、零增长判据与 4021→6 前后数据 | **P2c 当时把一个缺陷当成正常行为记录下来**：重建 rail 订阅不是设计意图，而是 `collectLatest` 内嵌无限 `collect` 使 lambda 永不完成的后果，它与无 `shareIn` 的建立段共同构成「读触发写、写触发读」的自我维持闭环。因本 ADR 状态为 Accepted / Implemented，而 AGENTS.md 的文档优先级把已接受 ADR 排在 Stage Plan 之上，该句会让后来者认定重建是刻意设计而不去修、甚至照此形状复制。决策本身未变，变的只是对实现现状的陈述，故按 ADR 更新处理而不另开 Change Proposal |
| 2026-09-01 | v1.5 | P2d 实施、状态转 Implemented：新增 `ServerResourceUpdate` 与按服务器响应式扇出；迁移两条聚合路径；删除 `CachedContentRefreshed` 及全部残留；`CacheRead.Hit.lastLoadedAtEpochMs` 转非空 | §2 要求的嵌套形状在扇出上同样成立——每台服务器一份独立 `Resource`，不压平成页面级状态。实施中发现 `PartitionStatus → Resource` 的天然映射会**放宽自动重试触发条件**（陈旧内容上的后台失败迁移前不重试），故 §2 的「保留」裁定不仅是为了不丢 N 元结构，也是为了不让一条控制网络请求的判据随字段语义漂移；重试门控因此显式写全。`lastLoadedAtEpochMs` 收紧同时删掉了 §5 当年那次回退点查 |
| 2026-09-02 | v1.6 | 收紧 `Resource.init`：禁止无值、从未成功加载、未回源且无失败的不可达组合；items/genres 回源后读回 `Miss/Corrupt` 改为可寻址失败，`Corrupt` 使用不可重试的 `DomainError.Validation` | 真实 corrupt 回读曾被映射为永久 Loading；类型约束与数据层失败映射共同消除该状态，同时不改变 `toRealtimeResource` 的服务器直出语义 |
| 2026-09-15 | v1.7 | **P7.1b：§6 加 v1.6 注（迁移收口）——「全部迁完后删除旧方法」执行完毕，判据「旧 suspend 方法零调用点」整体达成（latest/browse 于 P7.1、watchHistory/favorites 于 P7.1b 删除）。** 聚合分区重试是最后一处存量 suspend 调用点，迁移形态 = use case 内 `awaitOnce` 折叠一次（按 cachePolicy 分流），并记录否决 Route 侧折叠的理由（影响面数倍、Route 重试契约无需变） | 一次性读的语义属 use case（`loadServerPartition` 本就是初次 fan-out / 自动重试 / 手动重试共同复用的单服务器实现）；`awaitOnce` 语义表与 `CachingMediaRepositoryTest.readOnce` 同源（两边各自独立 oracle、不互相引用）。变异红（ForceRefresh 改 `first()` 后护栏 (a)(b) 红）与四模块全绿见 `docs/fix-reports/local-first-data-layer-p7.md` .1b 节 |
