# ADR-0054: 收藏列表入缓存，聚合链路透传 CachePolicy，缓存补齐集归属四列

## Status

Accepted（2026-08-25）

**Supersedes**：

- **ADR-0037 §2** 中「`RealMediaRepository` 与 `CachingMediaRepository` 都直接转发给 datasource
  （direct passthrough, no caching — same as `searchResults`）」这一句里**关于媒体收藏的部分**。
  演员收藏（`favoritePeople = true`，返回 `SearchResult.Person`）**仍不缓存**；`searchResults` 不变。
- **ADR-0041 §5**（Amendment 2026-07-07 第 5 条）中「收藏 / 聚合收藏 / 聚合历史 / 详情**均不订阅**
  `CachedContentRefreshed`——它们读的是实时端点」。三处现在都订阅：收藏与聚合收藏因本 ADR 让
  `favorites` 成为缓存端点，聚合历史因 ADR-0052 早已让 `watchHistory` 成为缓存端点却漏了接线。
  详情页仍不订阅（`details` 端点确实不缓存，见 ADR-0053）。

**Fixes**：ADR-0052（`42fa108b`）落地时遗留的两处在架缺陷，见下文 Context 1 与 Context 2。

Builds on ADR-0052（观看态入缓存 + 「缓存 + 永远重新校验」）、ADR-0053（收藏态入缓存 + 条目级读）、
ADR-0045（缓存身份、快照语义与安全迁移）、ADR-0041（数据变更总线 + SWR）、ADR-0043（手动刷新契约）、
ADR-0042（聚合内容用例与服务器分区）、ADR-0037（收藏页）。

用户主诉（2026-08-24）原文点名三个页面，已由 ADR-0052 / ADR-0053 收口。本 ADR 处理用户
2026-08-25 追加点名的三个页面：**收藏页 / 聚合收藏页 / 聚合历史页**。

## Context

### 1. 在架缺陷（ADR-0052 引入）：缓存丢掉集归属，继续观看卡说错话、点错页

`CachedMediaItem` 没有 `series_id` / `series_title` / `season_number` / `episode_number` 四列，
`CacheMappers.toDomain()` 因此让这四个字段落回默认 `null`。在 ADR-0052 之前无害——`watchHistory`
是实时端点，Episode 从不经由缓存往返。ADR-0052 把它变成缓存端点后，**命中路径**读回的 Episode
缺集归属，于是：

| 消费点 | 依赖 | 缺列后的表现 |
|---|---|---|
| `watchHistoryTitle()`（`WatchHistoryCardDisplay.kt:93`） | `seriesTitle` | 主标题显示**集标题**而非剧名 |
| `watchHistorySubtitle()`（`:97-98`） | `seasonNumber` / `episodeNumber` | 副标题退化成与主标题相同的一串 |
| `toWatchHistoryNavigation()`（`:76-78`） | `seriesRef` | `detailsRef` 指向**集自身**、`playbackTargetRef` 为 null ⇒ 点卡片进的是「集型详情页」而不是「剧集页 + 续播定位」 |

受影响的三处渲染点：`LibraryScreen.kt:2363`（媒体库页继续观看轨）、
`LibraryBrowserScreen.kt:702`（分区浏览页）、`AggregateHistoryRoute.kt:528`（聚合历史页）。

**为什么上一轮真机验收没抓到**：首次进入是 MISS 走网络，数据正确；缓存在那次写下（丢掉四列），
**第二次进入起**才退化。而「进集型详情页」恰好又是用户明确说「按我的设计本身不存在」的那种页面
（ADR-0053 已知未覆盖 2 的另注）。

### 2. 在架缺陷（ADR-0052 引入）：聚合链路没有 CachePolicy 通道，刷新按钮刷不到东西

`AggregateContentUseCase.continueWatching()` / `continueWatchingPartition(server)` 都不接
`CachePolicy`，内部一律用 `MediaQuery(...)` 的默认 `CachePolicy.Default`。ADR-0052 之后
`watchHistory` 是「缓存 + TTL=0」端点，`Default` 命中即**立刻返回本地快照**，于是：

- 聚合历史页的**页级手动刷新**（下拉 / F5 / 菜单键，ADR-0043）立刻拿回同一份快照、清掉
  `isRefreshing` ⇒ 用户点了刷新看不出任何变化。
- 每个服务器分区标题旁的**刷新按钮**（`AggregateHistoryRoute.kt:448`，常态即可见）同理。
- **脏标记重读**（`onVisible`，脏位由已看 / 进度变更置起）也拿缓存，于是脏位被清掉却没取得服务器真值——
  「只有成功取得真值才清脏」这条契约破了。

这三条正是 `LibraryStateHolder` 当时**做对了**的（`reloadWatchHistory` 显式传
`CachePolicy.ForceRefresh` 并写明理由），聚合链路只是没有传参的地方。

### 3. 收藏页与聚合收藏页：端点无缓存，进页面必转圈

`favorites` 直连 datasource（ADR-0037 §2），`FavoritesStateHolder.load()` 的第一个 await 就是它。
收藏页 5 个页签各自一次网络往返；聚合收藏页每个参与服务器各一次。**磁盘上没有任何可先画的东西**——
与详情页不同（ADR-0053 发现摘要行一直在），收藏是一份**成员集合**，没有列表快照就无从复现。

### 4. 放行信号：收藏与 browse 的 Fields 完全一致，共享缓存行不会互相降级

`CachedMediaItem` 的行按 `(server_id, user_id, media_id)` 主键在所有快照间共享，所以「谁最后写谁说话」。
核对 `EmbyDatasource`：

| 端点 | Fields |
|---|---|
| `browse`（`:1455`） | `Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,ChildCount,RecursiveItemCount` |
| `favorites`（`:1484`） | **逐字相同** |

⇒ 收藏快照写行不会把 browse 填好的评分 / 分级 / 集数抹成 null。`isFavorite` 亦安全：它来自
`UserData.IsFavorite`（`EmbyMediaMapper.kt:120`），而两个端点都走用户作用域的 `/Users/{uid}/Items`，
`UserData` 不是 Fields 门控字段。

（`watchHistory` 的 Fields 更少——`toEmbyResumeQueryParameters`（`:1530`）不含 CommunityRating /
OfficialRating / ChildCount。它确实会把这几个值抹成 null，但那三个字段在继续观看卡上都不显示，
详情页摘要态缺了也只是少显示一行、随后被真详情补上，不构成假状态。记入「已知未覆盖」4。）

## Decision

### 1. `CachedMediaItem` 补集归属四列；**NULL 是合法值**

```sql
series_id TEXT,        -- 仅 Episode 行有值
series_title TEXT,
season_number INTEGER,
episode_number INTEGER,
```

与 ADR-0053 的 `is_favorite` **相反**：这里 NULL 是合法业务值（电影 / 剧集 / 季本来就没有集归属），
故**不判该行损坏**。旧行（写于本列存在之前）靠 `watchHistory` 缓存键从 `v1` 递增到 `v2` 失效后重拉——
这条路对本批列是够的，因为 `watchHistory` 是唯一靠这四列渲染 UI 的既有快照。

> 为什么这里可以递增缓存键、而 ADR-0053 的 `is_favorite` 不行：那一位是**条目级读**
> （`cachedSummary` 按 media_id 直取、绕过查询快照）唯一能拿到的收藏来源，键递增管不到那种行；
> 集归属虽然也被条目级读取到，但它在摘要态只影响 `MediaDetail.seriesId`（缺了就是空，
> 详情到达后补上），**不产生假状态**，所以不需要拒收整行这么重的手段。

迁移沿用既有手写维护机制（`CacheSchemaMaintenance.ensureCachedMediaItemEpisodeColumns()`：
`PRAGMA table_info` 探列 + `ALTER TABLE ADD COLUMN`），与前三批列同一范式。**仅 ADD COLUMN，
不删表、不迁移业务值。**

### 2. `favorites` 的媒体路径成为「缓存 + 永远重新校验」端点

```kotlin
override suspend fun favorites(query: MediaQuery): DomainResult<List<SearchResult>> = … {
    if (query.favoritePeople) return favoritePeopleFromDatasource(query)
    cachedLoad(kind = CachedContentKind.Favorites, …, maxAgeMs = 0L)
        .map { items -> items.map { SearchResult.Media(it) } }
}
```

- `maxAgeMs = 0`（与 `watchHistory` 同口径，ADR-0052 §4）：命中即返回本地快照 + **无条件**后台刷新，
  刷新成功经 `CachedContentRefreshed(serverId, Favorites)` 回传。**不用 12h TTL**——收藏集合的成员
  由用户在任意客户端增删，半天不更正是不可接受的；TTL=0 把陈旧窗口压到一次网络往返，
  且**不引入任何可调时间常数**。
- 内部按 `MediaItem` 缓存、对外包回 `SearchResult.Media`：媒体路径的 datasource 映射本就是
  `toMediaItem(…).map { SearchResult.Media(it) }`（`EmbyDatasource.kt:838-844`），包装无损。
  回源时若拆不出 `MediaItem`，说明 datasource 在媒体路径上返回了非媒体条目——那是协议违背，
  显式失败，**不静默丢弃**（AGENTS.md 错误处理原则）。
- 新增 `CachedContentKind.Favorites`；`favoritesCacheKey` 维度取
  `toEmbyFavoritesQueryParameters` 实际发出的全部参数（mediaTypes 派生的 IncludeItemTypes + 分页）
  再加 `favoritePeople`。后者虽然决定「走不走缓存」而非「哪一份快照」，仍编进键——
  「一个键唯一对应一次查询身份」这条不变量不该依赖调用点的分流仍然成立（spec §2）。

**演员路径（`favoritePeople = true`）不缓存**：它返回 `SearchResult.Person`，缓存表只能表达
`MediaItem`（没有 CachedPerson 表）。但它**仍必须尊重 `CacheOnly` 的零网络保证**——该策略的契约是
「命中即返回、保证不联网」，一个不缓存的端点唯一诚实的答复就是显式 `NotFound`（本地确实没有人物快照）。
若在那里照常联网，「零网络」就变成了「取决于调用方知不知道这条路不缓存」，那是留给后来人的雷。

### 3. `AggregateContentUseCase` 的四个方法透传 `CachePolicy`

```kotlin
fun favorites(mediaTypes, favoritePeople, cachePolicy): Flow<…>
suspend fun favoritesPartition(server, mediaTypes, favoritePeople, cachePolicy): ServerPartition<…>
fun continueWatching(cachePolicy): Flow<…>
suspend fun continueWatchingPartition(server, cachePolicy): ServerPartition<…>
```

`search` / `searchPartition` 不变（搜索不缓存）。参数**无默认值**：默认值会让「这里该传哪个策略」
变成一个可以不想的问题，而本 ADR 的整个 Context 2 就是那个问题没被想过的后果。

`RealAggregateContentUseCase` 把它一路透传到 `MediaRepository.favorites` / `watchHistory`
**以及 `libraries`**（可见分类过滤的输入）：静默重读要求零网络，若那里仍按 `Default` 读库列表，
一次陈旧命中就会偷偷发起后台刷新。`resolveItemLibraryId` 仍可能走祖先链联网——那只发生在
「有隐藏分类且条目自身 libraryId 不指向已知顶层库」时，与
`LibraryStateHolder.reloadFromCacheSilently` 接受的是同一处权衡：为过滤正确性付这一小部分网络。

### 4. 三个 Holder 的四条路径，四种策略

| 路径 | 策略 | 理由 |
|---|---|---|
| 首屏 / 首次切页签 / 错误重试 | `Default` | cache-first：命中即刻画本地快照，这就是主诉前半句 |
| 手动刷新（下拉 / F5 / 菜单键 / 分区刷新按钮 / 分区自动重试） | `ForceRefresh` | 否则立刻回填同一份快照 ⇒ 拿缓存冒充刷新成功（违反 ADR-0043） |
| 脏标记重读（`onVisible` / 切到脏页签） | `ForceRefresh` | 脏位的契约是「只有取得服务器真值才清」 |
| `CachedContentRefreshed` 静默重读 | `CacheOnly` | 零网络、不进 Loading、不置 `isRefreshing`（ADR-0041 Amendment §4.2 例外） |

静默重读的收敛与失败语义：

- **收敛**：单服务器收藏页一个 `cacheReloadJob`；两个聚合页各按（页签, 服务器）/ 服务器一个 job。
  「已在重读中就不再启动」是自然收敛，**不引入时间阈值、次数上限或节流**（AGENTS.md 禁止）。
- **只重读当前可见页签 / 事件所属那一个分区**：其它页签用户看不到，下次被选中时自然会加载。
- **失败即放弃提交**：`CacheOnly` 未命中或分区回来带 `Degraded` 时不提交，保留旧内容——
  这不是用户发起的操作，用户什么都没做却看到一行红字是错的（ADR-0041 §4.5）。
- **演员页签整条跳过**：它不进缓存，`CacheOnly` 读必然失败，读一次纯属噪音。
- **请求归属**：静默重读不自增代号，只记下启动时的 `loadGeneration`；提交前校验它仍是当前代号，
  否则说明期间已被手动刷新 / 切页签接管，那条路径拿的是网络新值，本次结果就是旧的
  （`.trellis/spec/frontend/request-ownership.md` §3）。

### 5. 同轮补齐 `FavoritesStateHolder` 的请求归属

该类原有四个加载入口（`init` / `selectTab` / `onVisible` / `retry` / `forceRefresh`）各自裸
`scope.launch { load() }`，**零代号 / 零 job 追踪**——既有欠账。本轮新增的静默提交点让它变危险，
故统一经 `startLoad()` / `startReload()` 自增 `loadGeneration` 并取消上一个 `loadJob`。
与 ADR-0052 给 `LibraryStateHolder`、ADR-0053 给 `DetailsStateHolder` 补的是同一范式。

### 6. 三处进页面 spinner 加 150ms `visibilityDelay`

Holder `_state` 初值是 Loading 且加载是协程，于是即便全部命中本地缓存（零网络），首帧仍会渲染
一次转圈。沿用 `LibraryBrowserScreen` / `ServerManagementScreen` 已有的同名常量与**同一数值**
（`PageEntryLoadingIndicatorDelay = 150.milliseconds`），**不是新造阈值**。
**只延迟视觉指示器**：数据加载与错误语义完全不变，慢加载照常显示转圈。

## Consequences

- **进收藏页 / 聚合收藏页 / 聚合历史页不再必然转圈**（演员页签除外）：命中缓存时第一帧即有内容，
  后台刷新完成后就地更新、不闪不转圈。⇒ 主诉那句「先显示本地已有内容，再在刷新完成后更新页面」
  在这三页上成立。
- **修掉继续观看卡的错标题与错跳转**（Context 1）：媒体库页 / 分区浏览页 / 聚合历史页三处受益。
  这是本轮最大的正确性收益，且它本来是个已上线的回归。
- **修掉聚合历史页「刷新刷不到东西」**（Context 2）：页级刷新、分区刷新按钮、脏标记重读三条路径。
- 收藏列表可能短暂显示**陈旧的成员集合**（刚在别处取消收藏的条目还在），随后被一次网络往返更正。
  与 ADR-0052 同一权衡：「先给旧值再更正」优于「等这次往返完成才显示」。这是用户明确要求的形状。
- `CachedMediaItem` 每行多 4 列；收藏快照引用的行使缓存条目数上升（仍由
  `deleteUnreferencedByScope` 兜住）。
- `watchHistory` 缓存键递增到 v2 ⇒ 升级后首次进媒体库 / 聚合历史会 MISS 一次并重拉。

### 已知未覆盖

1. **演员页签仍必转圈**（收藏页 + 聚合收藏页）：`SearchResult.Person` 在缓存表里无表达，
   要缓存它得新建 `CachedPerson` 表 + 迁移 + 映射。人物收藏通常数量极少、进入频率低，
   代价与收益不成比例。这是真实情况，不做伪造。
2. **首次进某台聚合服务器仍 MISS + 真联网**：非活动服务器的收藏 / 继续观看只有本页会读，
   第一次必然未命中。这是正常缓存行为，不是缺陷。
3. **搜索页仍未动**：`searchResults` 的键含任意关键词，缓存命中率低、且用户对搜索的新鲜度预期更强。
   本轮不含。
4. **`watchHistory` 的 Fields 比 browse 少，会把共享行的评分 / 分级 / 集数抹成 null**（见 Context 4）。
   这三个字段在继续观看卡上不显示；详情页摘要态缺了只是少一行、随后被真详情补上，不构成假状态。
   要根治得对齐两处 Fields 并再递增一次缓存键，已登记 follow-up。
5. **收藏页 / 聚合页的失败语义未动**：任一步失败仍整页 / 整分区 `Error`，不做「部分内容」。
   与媒体库页、详情页的同类欠账同源，已登记 follow-up。

## Alternatives Considered

1. **从 `CachedMediaItem WHERE is_favorite = 1` 派生收藏页**（ADR-0053 刚把这一位入缓存，看起来顺手）。
   放弃：那张表只含**被某份列表快照引用过**的条目，`deleteUnreferencedByScope` 还会清掉不再被引用的行
   ⇒ 派生出来的「收藏列表」是残缺的，且残缺程度取决于用户浏览过什么。用它冒充收藏集合是伪造。
2. **收藏用 12h TTL + SWR**（与 libraries/latest/browse/genres 一致）。放弃：现有 SWR
   **在新鲜命中时根本不刷新**，收藏成员最长半天不更正。这正是 ADR-0041 当初把收藏列为实时端点
   要避免的。TTL=0 保留了那个顾虑的解法，同时拿到 cache-first。
3. **给 `AggregateContentUseCase` 的 partition 方法加 `cachePolicy` 默认值**，少改测试替身。
   放弃：默认值会让「这里该传哪个」变成可以不想的问题，而 Context 2 就是那个问题没被想过的后果。
   6 个测试替身各加一个参数是一次性成本，换来编译器强制每个调用点表态。
4. **静默重读整页而不是单分区**（聚合页）。放弃：一个服务器的刷新事件不该触发其余服务器的重读，
   那会放大 DB 读并让不相关分区无谓换内容。
5. **给集归属四列也判「NULL 即损坏」**（与 ADR-0053 的 `is_favorite` 对齐）。放弃：NULL 在这里是
   合法业务值（非集条目本就没有），判损坏会让所有电影行的读取全部作废。
6. **给九处列表请求都补齐同一套 Fields**，消除 `watchHistory` 抹字段的问题。所有列表响应变大，
   且缓存行内容变化还要再递增一次缓存键；本轮换来的只是三个当前不显示的字段。放弃（见已知未覆盖 4）。

## Verification

落地后已验证（desktop 路径，Windows `gradlew.bat`）：

- **集归属经缓存 round-trip 一致**：`CachingMediaRepositoryTest.episodeAttributionSurvivesTheCacheRoundTrip`——
  `watchHistory` 写入带 seriesRef / seriesTitle / season 2 / episode 7 的 Episode，`CacheOnly`
  读回四项全对；同一行经**条目级读**（`cachedSummary`，另一条代码路径）也带回集归属。
  **红检**：把映射的 `seriesRef` 改回 `null` 后本例转红，且只有本例转红。
- **非集条目的 NULL 集归属不判损坏**：`...nonEpisodeRowsKeepNullAttributionWithoutBeingTreatedAsCorrupt`——
  电影行四列为 NULL，`CacheOnly` 读正常返回、`browseCalls` 不增长（与 `is_favorite` 的 NULL 语义相反）。
- **旧 schema fixture 就地补列不丢行**：`CacheSchemaMaintenanceTest.userScopedCacheMissingEpisodeColumnsIsMigratedInPlaceWithoutLosingRows`——
  「有观看态四列 + is_favorite、缺集归属四列」的 v9 fixture 经 `ALTER TABLE ADD COLUMN` 补列，
  旧行原样保留、`is_favorite` 值不变、补出的列为 NULL；v7 fixture 一次维护把三批列都补齐；
  `schemaMaintenanceIsIdempotent` 覆盖重复执行。
- **收藏经缓存 round-trip + 零网络**：`...favoritesMediaTabRoundTripsThroughTheCacheWithZeroNetwork`——
  首读回源写缓存，`CacheOnly` 再读得同一条目（含 `isFavorite = true`）且 `favoritesCalls` 不增长。
- **收藏永远重新校验 + 广播自己的 kind**：`...favoritesAlwaysRevalidatesAndAnnouncesItsOwnKindOnTheBus`——
  时钟钉死不动，第二次读**立刻**拿到旧快照（证明 0 不是时间阈值）、同时回源；总线上恰好一条
  `CachedContentRefreshed(kind = Favorites)`；此后 `CacheOnly` 读到新值。
- **演员路径不缓存、但仍守零网络**：`...favoritePeoplePathStaysUncachedBecauseThereIsNoPersonTable`——
  两次 `Default` 读各联网一次；`CacheOnly` 读是显式 `NotFound` 且 `favoritesCalls` 不增长。
  （本例在写完时先红了一次，暴露出「演员路径原本会无视 `CacheOnly` 照常联网」，随后修掉。）
- **收藏页静默重读**：`FavoritesStateTest.cachedContentRefreshedSilentlyReplacesResultsWithoutLoadingOrNetwork`——
  事件到达后结果换成新快照、状态**始终停在 Content**、`isRefreshing` 仍为 false、
  **用户筛选被保留**、重读走的是 `CacheOnly`。
- **收藏页三条路径的策略**：`...firstLoadReadsCacheFirstWhileManualRefreshAndDirtyRereadDemandServerTruth`——
  首屏 `Default`、手动刷新 `ForceRefresh`、脏标记重读 `ForceRefresh`。
- **收藏页演员页签与无关 kind 不触发重读**：`...actorsTabIgnoresCacheRefreshEventsBecauseItIsNotCached`、
  `...otherCachedKindsDoNotTriggerAFavoritesReread`（含跨服务器事件）。
- **收藏页请求归属**：`...supersededSilentRereadDoesNotOverwriteANewerIntent`——静默重读挂在闸门上，
  期间 `forceRefresh` 提交网络新值，放闸后页面**仍是**网络值。替身用 `withContext(NonCancellable)`
  抗取消，使旧请求真能在新请求之后完成。**红检**：删掉 `if (generation != loadGeneration) return`
  后本例转红，且只有本例转红。
- **聚合历史页**：`AggregateHistoryStateTest` 新增 5 例——首屏 `Default` / 手动刷新与分区刷新
  `ForceRefresh` / 脏标记重读 `ForceRefresh` / `CachedContentRefreshed(WatchHistory)` 只换事件所属
  分区且零网络 / `CacheOnly` 未命中保留旧分区不降级 / `Favorites` 事件不触碰本页。
  **红检**：删掉 `if (partition.status is Degraded) return@launch` 后
  `silentRereadThatMissesTheCacheKeepsTheOldPartitionInsteadOfDegradingIt` 转红。
- **聚合收藏页**：`AggregateFavoritesStateTest` 新增 5 例，与聚合历史一一对应。
- **一并修正 `AggregateHistoryStateTest.TestDataChangeBus`** 的 `extraBufferCapacity`（原为 0，
  `tryEmit` 会在订阅者未就绪时静默丢事件，使任何依赖投递的用例假绿）——与 ADR-0052 轮次在
  `LibraryStateHolderTest` 修的是同一处。
- **测试总量**：`:shared:data` 247（1 失败 = 既有 flaky `staleConsumersShareOneBackgroundRefreshPerCacheKey`，
  隔离跑通过，见 `docs/stage-follow-ups.md`）、`:shared:feature:favorites` 32、
  `:shared:feature:aggregate-history` 12、`:shared:feature:search` 20、`:shared:feature:library` 85、
  `:shared:feature:details` 74，除既有 flaky 外全绿。
- **`:shared:data:verifySqlDelightMigration`**：`BUILD SUCCESSFUL`。
- **Android 编译路径**：`:shared:data` / `:shared:feature:favorites` /
  `:shared:feature:aggregate-history` / `:shared:app-shell` 的 `compileAndroidMain` 全部
  `BUILD SUCCESSFUL`（ADR-0045 §4 双路径要求的 Android 侧）。
- **既有失败（与本轮无关）**：`:shared:ui:foundation` 的 `ResolveColorSchemeTest`（4 例，色值断言，
  该模块本轮零改动）。

真机验收：**待用户人工测试**——三页进入不再转圈、后台刷新完成后就地更新；以及继续观看卡
（媒体库页 / 分区浏览页 / 聚合历史页）**第二次进入**时主标题为剧名、副标题为 `SxxExx · 集标题`、
点击进入的是剧集页并定位到该集。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-25 | v1.0 | `CachedMediaItem` 补集归属四列（NULL 合法，靠 watchHistory 键递增 v2 失效旧行）；`favorites` 媒体路径转为「缓存 + 永远重新校验」并新增 `CachedContentKind.Favorites`，演员路径保持直连但尊重 `CacheOnly` 零网络；`AggregateContentUseCase` 四方法透传 `CachePolicy`（无默认值）；三个 Holder 接四条路径四种策略 + 静默重读；`FavoritesStateHolder` 补请求归属；三处 spinner 加 150ms | 用户点名的三页里，收藏与聚合收藏是端点无缓存、聚合历史是 ADR-0052 已给了缓存但漏了接线。调研中另发现 ADR-0052 引入的两处在架缺陷：缓存丢集归属使继续观看卡说错标题并跳错页；聚合链路无 CachePolicy 通道使手动刷新拿缓存冒充成功 |
