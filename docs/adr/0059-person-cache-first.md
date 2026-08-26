# ADR-0059：人物入缓存——收藏演员页签与人物详情页的首帧

- Status：**Accepted**（用户 2026-08-26 指示「完成存人物的表以实现收藏页和人物详情页的进页面即显缓存，加载后更新需求」）
- 关联：ADR-0045（缓存身份与生命周期）、ADR-0053（条目摘要 cache-first）、ADR-0054（收藏三页 cache-first，本 ADR 补它的「已知未覆盖 1」）、ADR-0056（详情整份入缓存，本 ADR 逐字照搬其 blob 范式）、ADR-0057（同上）、ADR-0024（人物详情页）
- 调查依据：`docs/fix-reports/stage-8-page-entry-loading-state-investigation.md`

## Context

「进页面即显本地缓存、加载后更新」这条线到 ADR-0058 为止覆盖了所有列表页与媒体详情页，
搜索一线已由用户决定不做（见调查报告 §十一）。**剩下唯一没覆盖的是人物路径**，两个入口：

1. **收藏页 / 聚合收藏页的「演员」页签** —— 进页面必转圈。
   ADR-0054 把 `favorites` 的媒体路径接进了 `cachedLoad(maxAgeMs = 0)`，但演员路径原样直连，
   理由写在 `CachingMediaRepository.favorites` 的 KDoc 里：「缓存表只能表达 `MediaItem`
   （没有 CachedPerson 表）」。**本 ADR 就是把那张表建出来。**
2. **人物详情页** —— 进页面必转圈，且比别处更明显：
   `PersonDetailsScreen` 的 `LoadingState` 连 `visibilityDelay` 都没传（取默认 `Duration.ZERO`），
   所以它是全仓少数几个**必然闪一次转圈**的页面；而它内部展开成**两次串行 HTTP**
   （`GET /Persons/{Name}` → `GET /Users/{id}/Items?PersonIds=…`），等待时间也最长。

### 为什么这一项可以完全照搬 ADR-0056

`PersonDetail` 是 `PersonSearchItem` 的**严格超集**——前四个字段
（`ref` / `name` / `overview` / `images`）逐字段同名同型，多出 `externalIds` / `movies` / `series`。
这与 `MediaDetail` ⊃ `MediaItem` 的关系完全同构，所以媒体侧「摘要表 + 详情 blob 表」的两级分工
可以逐字映射到人物侧，不需要新机制。

`PersonRef` 的注释明写 `name`「不作为唯一身份」（它只是 Emby `/Persons/{Name}` 的路径参数），
故主键取 `(server_id, user_id, person_id)`，与 `MediaRef` 侧的 `(server_id, user_id, media_id)` 同构。

## Decision

### 1. 新表 `CachedPersonDetail`，与 `CachedMediaDetail` 同形

`CachedPersonDetail(server_id, user_id, person_id, payload, payload_version, cached_at_epoch_ms)`，
主键 `(server_id, user_id, person_id)`。payload 是整份 `PersonDetail` 的 JSON
（**含 `movies` / `series`**），由 data 层镜像 DTO `CachedPersonDetailPayload` 编码。

**为什么连参演作品一起存进 blob，而不是只存人物本体**：`movies` / `series` 是 `List<MediaItem>`，
关系化的话要么新建一张人物专用的作品快照表，要么把 person 塞进 `CachedQueryResult`（见备选 2）。
而 ADR-0056 §2 的判据在这里逐字成立——本表的**唯一消费者**是人物详情页首屏，
它每次都是「按 person_id 整份取出、整份交给 UI」，**从不按作品做 SQL 查询或聚合**。
既然没有按内部字段查询的需求，关系化只换来 schema 复杂度、不换来任何查询能力。

参演列表会不会陈旧？会，**但陈旧窗口就是一次往返**——见 §3，`personDetails()` 仍每次回源。
这正是用户要的「加载后更新」：先画本地的，回源到了原子替换。

### 2. 新表 `CachedPersonList`，承载演员收藏列表快照

`CachedPersonList(server_id, user_id, cache_key, payload, payload_version, cached_at_epoch_ms)`，
主键 `(server_id, user_id, cache_key)`。payload 是 `List<PersonSearchItem>` 的 JSON。

**键沿用既有的 `favoritesCacheKey`**，无需改造——它本来就把 `favoritePeople` 编进了键，
所以演员页签与各媒体页签天然是不同快照。

**为什么也用 blob 而不是「`CachedPerson` 摘要表 + `CachedQueryResult` 快照」**：
后者是媒体侧的形状，但它的收益（多个查询快照共享同一批条目行、reference-safe cleanup 自动回收）
在人物侧不存在——目前只有一个查询会产出人物列表。为一个查询建两张表加一套清理规则，
是把媒体侧的复杂度搬过来却拿不到它的好处。

⇒ 本表**走完整的 `cachedLoad`**（`CacheMetadata` 的 SWR、`isStale`、`launchBackgroundRefresh`、
`CachedContentRefreshed` 回传全部复用），只是 `readCached` / `refresh` 两个回调读写 blob 而非行集。
**没有引入任何新的缓存机制。**

### 3. `personDetails()` 语义不变：仍然每次进入都回源

与 ADR-0056 §4 逐字同口径。`personDetails` **不接** `cachedLoad`、不设新鲜窗口、不做 SWR、
不发 `CachedContentRefreshed`——它的实时语义（ADR-0041）保持原样。
本轮新增的只是「成功后把整份人物详情写进缓存」这一步。

写缓存失败**不改变本次返回**（详情已经拿到了），但**不静默吞掉**——记一条 Warning，
否则「缓存一直没生效」将无从排查（AGENTS.md 错误处理原则）。

### 4. 演员收藏改走缓存，并删掉 `CacheOnly` 特例

`favoritePeopleFromDatasource` 里那句
`if (query.cachePolicy == CachePolicy.CacheOnly) return cacheOnlyMiss()` **删除**。

它当初存在的理由是「一个不缓存的端点唯一诚实的答复就是显式 `NotFound`」——
现在这条路有缓存了，那个理由随之消失。留着它会让 `CacheOnly` 在有缓存的情况下也返回 NotFound，
即把「零网络保证」变成「零结果」，那才是新的雷。

演员路径改为 `cachedLoad(kind = FavoritePeople, maxAgeMs = 0)`，与媒体收藏同口径
（`maxAgeMs = 0` 不是阈值，是「不设新鲜窗口」⇒ 立刻返回缓存 + 无条件后台刷新 + 刷新成功回传）。

### 5. `CachedContentKind` 新增 `FavoritePeople`

否则演员页签收不到 `CachedContentRefreshed`、拿不到「加载后更新」的后半句。
两个收藏 Holder 里那三处 `if (tab.favoritePeople) return` 的排除**全部摘除**
（`FavoritesStateHolder.reloadCurrentTabFromCacheSilently`、
`AggregateFavoritesStateHolder.reloadPartitionFromCacheSilently`，及配套注释）。

**不复用 `Favorites`**：两者是不同的缓存身份（键不同、表不同），共用一个 kind 会让
一次媒体收藏刷新去触发演员页签的静默重读，读的还是另一张表——白读一次。

### 6. 人物详情页首屏 cache-first + 请求归属

- `PersonDetailsUiState.Content` 新增 `provenance: PersonProvenance`（`Server` / `CachedDetail`），
  与详情页的 `DetailProvenance` 同构。它决定**回源失败时保不保留缓存内容**：
  缓存态下 `personDetails()` 失败应保留已画出的内容（用户看着有内容却被换成整页红字是错的），
  而首次进入（无缓存）失败仍进 `Error`。
- 首屏改为：先 `cachedPersonDetail(ref)` 零网络读，命中即进 `Content(provenance = CachedDetail)`；
  随后 `personDetails(ref)` 到达后原子替换为 `Content(provenance = Server)`。
- **同批补请求归属**（`.trellis/spec/frontend/request-ownership.md`）：
  `PersonDetailsStateHolder` 此前 `init` / `retry` / `forceRefresh` 三处都是裸
  `scope.launch { load() }`，**无 `loadJob`、无 `loadGeneration`**。本轮加了缓存读，
  提交点从一个变成两个，不补世代号就会出现 ADR-0058 那类「两条轴互相覆盖」的缺陷。
  这与 ADR-0052 给 `LibraryStateHolder`、ADR-0053 给 `DetailsStateHolder`、
  ADR-0054 给 `FavoritesStateHolder` 补的是同一笔账。

### 7. `PersonDetailsScreen` 的加载指示器补 150ms 抑制

沿用 `LibraryBrowserScreen` / `FavoritesRoute` 的既有常量与同一数值，非新造阈值。
**只延迟视觉指示器**，数据加载与错误语义完全不变。

### 8. 人物详情的两个 HTTP 改并发

`EmbyDatasource.loadPersonDetails` 现在串行发 `GET /Persons/{Name}` 与
`GET /Users/{id}/Items?PersonIds=…`，而**第二个请求不依赖第一个的结果**
（它只用 `ref.personId`，那是入参）。改并发后冷路径由 2 个往返压到 1 个。

与 ADR-0056 §5 对剧集季/集子请求做的是同一件事。**本项独立于 §1–§7，可单独回退。**

### 9. 生命周期：两张新表都必须在 `SqlCacheLifecycle` 显式清

两表都**不被任何查询快照引用**（`CachedPersonList` 的成员在 blob 里，不进 `CachedQueryResult`），
故**不参与** ADR-0045 §3 的 reference-safe cleanup，与 `CachedMediaDetail` / `CachedPlaybackTracks` 同类。
`invalidateServer` 与 `clearAll` 各加两行，漏了就是退出服务器后人物简介 / 头像 URL 留在磁盘上。

**顺手补既有缺口**：`CacheLifecycleTest` 的 `cacheTables` 清单与 `seedEveryTable`
**漏了 ADR-0056 / 0057 的两张表**，所以那两张表「退出服务器要清」这条至今没被测试钉住。
本轮一并补上，否则人物表也会长成同样的样子。

## Consequences

- **第二次及以后进入人物详情页，整页首帧可见**：头像 / 姓名 / 简介 / 外链 / 参演电影 rail /
  参演剧集 rail 全部由本地画出，随后被一次回源整份替换。
- **收藏页 / 聚合收藏页的演员页签不再进页面转圈**（缓存命中时），且后台刷新完成后就地更新。
- **人物详情页冷路径少一个往返**（§8）。
- **首次进入无收益**：本地没有任何一行。cache-first 这条线一贯如此。

### 已知未覆盖

1. **图片像素仍要解码**：缓存存 URL 不存位图（沿用 ADR-0056 已知未覆盖 2）。
2. **人物详情页的失败语义只覆盖到「有缓存可保留」**：缓存未命中 + 网络失败仍整页 `Error`。
   与媒体库页 / 详情页 / 收藏页的同类欠账**同源**，需要「部分内容」状态形态，一并处理。
3. **演员收藏的失败语义未动**：仍整页 / 整分区 `Error`。同上。
4. **搜索结果里的人物不缓存**：搜索一线已由用户决定整体不做（调查报告 §十一）。
   所以从搜索点进人物详情页仍是首次进入的成本——除非该人物此前被打开过。
5. **`PersonSearchItem.name` 与 `ref.name` 冗余**（映射时两处填同一个 `displayName`）。
   payload 里两者都存，因为 `PersonRef` 的构造要求 `name`。收敛它属 domain 层重构，本轮不做。
6. **`personWorksQueryParameters` 无 `Limit`**（既有设计，注释明写「不设上限或静默截断」）。
   参演作品极多的人物，blob 会相应变大。未观测到问题，不预设上限（AGENTS.md）。

## Alternatives

1. **只缓存人物本体、参演列表照旧联网。** 首屏只出上半部分，两个 rail 仍转圈。
   否决理由：用户要的是「进页面即显缓存」，而参演 rail 占人物详情页的绝大部分版面；
   且 §3 保证了陈旧窗口只有一次往返，分开存换不来正确性、只换来一个半空的首屏。
2. **把 person id 塞进 `CachedQueryResult`，新建 `CachedPerson` 摘要表。**
   这是媒体侧的形状。否决理由见 §2：为一个查询建两张表加一套清理规则，
   拿不到 reference-safe cleanup 的任何好处。另有一处语义污染——`CachedQueryResult` 的成员列名
   就叫 `media_id`，往里写 person id 会让 `CachedMediaItem.deleteUnreferencedByScope` 的
   owner set 混入非媒体 id。
3. **给 `personDetails` 接 `cachedLoad`（真正的 serve-from-cache + SWR）。**
   否决理由与 ADR-0056 §4 相同：详情类端点的实时语义是 ADR-0041 的既有决策，
   本 ADR 不改它，只补「写入 + 首帧读」。
4. **给 `MediaRepository.personDetails` 加缓存参数 / 新增 `cachedPersonDetails` 方法。**
   否决理由沿用 `CachedMediaSummarySource` 的 KDoc：只有带 SQL 缓存的实现才有可返回的东西，
   逼非缓存实现各写一个 NotFound 只会制造噪音。故 `cachedPersonDetail` 加进那个既有窄接口。

## Verification

**自动化（全绿，2026-08-26）**：

| 范围 | 结果 |
|---|---|
| `:shared:data:desktopTest` | **267 tests / 0 failures**（原 261，新增 6 例人物缓存） |
| `:shared:feature:person-details:desktopTest` | **13 tests / 0 failures**（原 8，新增 5 例 cache-first） |
| `:shared:feature:favorites:desktopTest` | **34 tests / 0 failures**（两例旧契约改写为四例新契约） |
| `:shared:feature:details:desktopTest` | **88 tests / 0 failures**（无回归） |
| `:datasource:emby:desktopTest` | **86 tests / 0 failures**（§8 改并发后无回归） |
| `:shared:app-shell:desktopTest` | 65 tests / **1 failure —— 既有失败，非本轮引入** |
| `:shared:data:verifySqlDelightMigration` | BUILD SUCCESSFUL |
| 编译 | `:shared:data` / `:shared:feature:person-details` 的 desktop **与 Android** 均通过；`:shared:app-shell:compileKotlinDesktop`、`:datasource:emby:compileKotlinDesktop` 通过 |

那一例既有失败是 `AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh`——
它编码的是 `db313377` 之前的旧契约（ADR-0054 / cache-first 提案都已记为既有失败）。
本轮**未触碰** `AppNavigationState.kt`（`git diff` 对该文件为空），故与本 ADR 无关。

**新增的数据层用例（6）**——照 ADR-0056 那一组逐条对位：
`personDetailRoundTripsThroughTheCacheWithWorksIntact`（参演电影/剧集逐字段回环）、
`personDetailsStillHitsTheNetworkEveryTimeBecauseItIsNotAServeFromCacheEndpoint`（钉住 §3）、
`personCacheMissIsAnExplicitNotFoundWithZeroNetwork`、
`personPayloadVersionMismatchIsTreatedAsMissRatherThanCorruption`（只改版本号、payload 保持合法——
换成非法 JSON 会被解码失败那条路挡住，测不到版本这一关）、
`personPayloadThatFailsToDecodeIsNotFoundInsteadOfHalfAPerson`、
`personCacheIsClearedWithTheServerBecauseItIsNotReferenceCounted`。

**新增的 holder 级用例（5）——本轮刻意补上 ADR-0057 留下的那个缺口**：
`cachedDetailIsPaintedOnTheFirstFrameSoThePageNeverShowsLoading`（收集整条状态序列，断言
**全程无 `Loading`**）、`cacheMissStillGoesThroughLoadingBecauseThereIsGenuinelyNothingToShow`、
`networkFailureKeepsTheCachedContentInsteadOfBlankingThePage`、
`cacheMissAndNetworkFailureStillProducesErrorBecauseNothingCanBeShown`、
`forceRefreshDoesNotLetTheCacheOverwriteContentItAlreadyHas`。

**红检（确认不是假绿）**：把 `commitCachedDetail` 改成无条件 `return null`（等价于「没做 cache-first」），
`:shared:feature:person-details:desktopTest` 由 13/0 变成 **13/2 failures**，
失败的正是 `cachedDetailIsPaintedOnTheFirstFrameSoThePageNeverShowsLoading` 与
`networkFailureKeepsTheCachedContentInsteadOfBlankingThePage`（两者都断言 `Content`，实际拿到
`Loading` / `Error`）。验证后已还原。

**改写的既有用例（契约反转，不是修测试迁就实现）**：

- `CachingMediaRepositoryTest.favoritePeoplePathStaysUncachedBecauseThereIsNoPersonTable`
  → `favoritePeopleRoundTripsThroughTheCacheAndCacheOnlyStaysOffTheNetwork`。
  旧例钉的是 ADR-0054「已知未覆盖」1，本轮把那张表建出来了，故它的契约整个反过来。
- `FavoritesStateTest` / `AggregateFavoritesStateTest` 的
  `actorsTabIgnoresCacheRefreshEventsBecauseItIsNotCached`
  → 各拆成两例：`actorsTabIgnoresMediaFavoritesEventsBecauseTheyAreADifferentCacheIdentity`
  （行为不变、**理由已变**：不再是「没有缓存」，而是「那是另一个缓存身份」）
  + `actorsTabSilentlyRereadsOnFavoritePeopleRefreshBecauseItIsNowCached`（新增的正向用例）。

**顺手补的既有缺口**：`CacheLifecycleTest` 的 `cacheTables` 与 `seedEveryTable` 此前**漏了
`CachedMediaDetail` / `CachedPlaybackTracks`**（ADR-0056/0057 落地时漏的），
于是那两张表「退出服务器 / 清空缓存要清它」这条从未被测试钉住。本轮把四张表一并补进去。

**真机验收：已通过**（2026-08-26，用户确认）。验证点：
① 第二次进入同一个人物详情页**整页首帧可见**（头像 / 姓名 / 简介 / 外链 / 参演电影 rail /
参演剧集 rail），不闪转圈；② 收藏页与聚合收藏页的「演员」页签第二次进入不转圈；
③ 停在演员页签上时，后台刷新完成后列表就地更新（不闪、不转圈）；
④ 退出该服务器再重新登录，人物详情页回到「首次进入」的表现（缓存已清）；
⑤ 首次进入某个人物仍会转圈，这是预期（本地没有任何一行）。
