# ADR-0053: 媒体详情页首屏改为「先画本地条目缓存摘要」，条目级收藏标记入缓存

## Status

Accepted（2026-08-25）

**Supersedes**：ADR-0041 §Context 中「收藏 / 观看历史 / 详情 / 搜索属于实时端点（每次读取都走网络）」
这一句里**关于「详情页进入时无本地内容可显示」这一后果**的部分。`details` 端点本身**仍是实时端点、
仍不进 SQL 缓存**——本 ADR 不缓存 `MediaDetail`，只是让详情页在等它的同时先画一份已经在磁盘上的
条目摘要。收藏 / 搜索的**列表端点**保持不变，仍为实时端点。

Builds on ADR-0052（观看态入缓存 + 「缓存 + 永远重新校验」）、ADR-0045（缓存身份、快照语义与安全迁移）、
ADR-0041（数据变更总线 + SWR）、ADR-0031（详情页封面取色与场景种子生命周期）、
ADR-0033（Nav3 与 holder 生命周期）、ADR-0043（手动刷新契约）。

调查依据：`docs/fix-reports/stage-8-page-entry-loading-state-investigation.md` §5.3、§八之六。
用户主诉（2026-08-24）原文点名三个页面，本 ADR 处理其中最后一个：**媒体详情页**。

## Context

### 1. 详情页首屏必须等一次完整网络往返

`DetailsStateHolder.load()` 的第一个 await 就是 `mediaRepo.details(ref)`，而 `details` 无缓存
（`CachingMediaRepository.kt:260-266` 直连 datasource）。电影 1 个 HTTP、剧集 3 个串行 HTTP
（条目本体 / Seasons / Episodes）。在这之前页面只有 `DetailsUiState.Loading` ⇒ **一进详情页必然转圈**。

这是 cache-first 三页收口里唯一还没动的一处：媒体库页与分区浏览页已在 ADR-0052 收尾。

### 2. 磁盘上其实已经有这个条目的摘要，只是上层没有入口

`CachedMediaItem` 的主键就是 `(server_id, user_id, media_id)`，含 title / type / overview /
runtime_ms / 年份 / episode_count / community_rating / genres / content_rating / tags，
ADR-0052 之后还含观看态四列；配套 `CachedMediaImage` 按 `(…, kind)` 存全部图片种类与 `full_size_url`。

缺的只是**读入口**：`selectByIds` 的唯一生产调用点在 `readCachedItems`，必须先经某个列表查询快照
`CachedQueryResult.selectByKey` 拿 id 列表。没有「给我 mediaId=X 那一行」的路径。

而用户进详情页的前一步，几乎总是在某个**已缓存的列表**里点了一张卡（推荐 / 继续观看 / 分区浏览 /
下钻列表）——那张卡的行就躺在这张表里。

### 3. 关键放行信号：摘要算出的 hero 图与真详情逐字节相同

ADR-0052 Context 2 记过一个陷阱：「先画一部分、后补齐」会让 `coverSeed` 变化并触发 480ms 全色板动画
（缺陷 B-2 一族）。**这个陷阱在详情页不成立**，两条独立理由：

1. 详情页的场景种子来自**图片本身**（`DetailsRoute.kt` 的 `onCoverImageLoaded` → `CoverColorExtractor`），
   不是数据。加载期间 `coverSeed` 为 null 时 app-shell **保留**上一场景色作底（ADR-0031 v1.7），
   取色只在图片加载完成时发生一次。
2. 列表映射与详情映射**共用同一个** `toMediaImages`（`EmbyMediaMapper.kt:361`，调用点 `:104` 列表 /
   `:151` 详情），6 种图同条件、同顺序；`fullSizeUrl` 不带尺寸参数。而 hero 与整窗毛玻璃都走
   `detailsPageBackdropUrl` = `Backdrop.fullSizeUrl ?: Thumbnail ?: Primary`（`DetailsScreen.kt:611-615`）。
   ⇒ 同一条目，摘要算出的 URL 与真详情算出的**逐字节相同**，不换图、不重跑整窗 blur、不二次取色。

### 4. 现存缺口：缓存静默丢弃了 `isFavorite`

`CachedMediaItem` 16 列（ADR-0052 后 20 列）里**没有收藏位**，`CacheMappers.toDomain()` 因此让
`MediaItem.isFavorite` 落回默认值 `false`。当前尚无消费者受害（`MediaItem.isFavorite` 的唯一读点是
`SearchRoute.kt:1764` 的 `favoriteOnly` 筛选，而搜索不缓存），但详情页 hero 的收藏按钮直接读它——
不补这一列，摘要态就会给一部已收藏的片显示空心心形，即在一个可点击的写控件上显示错值。

## Decision

### 1. `CachedMediaItem` 补 `is_favorite INTEGER`；**NULL 即该行损坏**

```sql
is_favorite INTEGER   -- 0/1；写入侧永远写 0 或 1，从不写 NULL
```

`is_favorite IS NULL` ⇒ `CacheMappers.toDomain()` 返回 `null` ⇒ 调用方判 `CacheRead.Corrupt`
（列表读整份快照作废并回源重建，`CacheOnly` 与条目级读返回 `NotFound`）。

**为什么是「NULL 即损坏」而不是像 ADR-0052 §3 那样递增缓存键**：

- 收藏是 Boolean，**没有「无记录」这一态**（这正与 `watched_status` 相反——那里 NULL 是合法业务值）。
  所以 NULL 唯一可能的含义就是「本行写于该列存在之前」，判损坏是唯一诚实的解释，
  且明禁 default-to-false（`.trellis/spec/backend/network-retry-cache-governance.md` §3）。
- **递增缓存键管不到这种行**：本 ADR 新增的条目级读按 `media_id` 直取、绕过查询快照，
  一个只被旧快照引用、从未被重新拉取过的行照样会被读到。防线必须落在映射层。
- 附带好处：不需要再让所有列表缓存失效一次（ADR-0052 刚做过一次）。旧行第一次被读到时判损坏 →
  回源 → `insertOrReplace` 用同一主键改写并带上 0/1，**一次性自愈**。

迁移沿用既有手写维护机制（`CacheSchemaMaintenance.ensureCachedMediaItemFavoriteColumn()`：
`PRAGMA table_info` 探列 + `ALTER TABLE ADD COLUMN`），与前八列同一范式。**仅 ADD COLUMN，
不删表、不迁移业务值。**

### 2. 新增窄接口 `CachedMediaSummarySource`，条目级零网络读

```kotlin
interface CachedMediaSummarySource {
    suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem>
}
```

由 `CachingMediaRepository` 实现（它已拥有 cache、作用域解析、缓存日志与 `cacheOnlyMiss()` 契约），
Koin 两个 data module 各以 `binds arrayOf(MediaRepository::class, CachedMediaSummarySource::class)` 同时绑定；
fake 分支的 `FakeMediaRepository` 恒返回 `NotFound`（fake 背后确实没有 SQL 缓存，这是真实答复）。

**不加进 `MediaRepository`**：只有带 SQL 缓存的实现才有可返回的东西，逼三个生产实现 + 十余个测试替身
各写一个 `NotFound` 只会制造噪音。**不复用 `cachedLoad`**：那条编排的 `kind` 与 `refresh` 两个参数
在本端点下都是死参数（不后台刷新、不回源），传进去只会让「这里有一条刷新路径」这个错误印象留在代码里。

行为：
- 命中 ⇒ `Success(MediaItem)` + 一条 `CACHE_RESULT_HIT_FRESH` 日志（operation =「读取条目摘要缓存」）。
- 未命中 / 行损坏 ⇒ `DomainError.NotFound`，**零网络**（spec §4 的 CacheOnly 行）。
- **不回源、不后台刷新**：刷新由调用方自己的 `details()` 承担，不需要第二条网络路径。

`CachedMediaItem` 行的生命周期仍由列表快照拥有——**ADR-0045 §3 的 reference-safe cleanup 不改**。
不再被任何查询快照引用的行会被清掉，此时本接口返回 `NotFound`，详情页退回自己的加载态。
这不是兜底降级，而是「本地确实没有」。

### 3. 详情页首屏：摘要态 → 服务器详情原子替换

`DetailsStateHolder.load()` 在 `details()` 之前先 `commitCachedSummary()`：命中就立刻提交一个
`DetailsUiState.Content(provenance = CachedSummary)`，随后被服务器详情整份替换为 `provenance = Server`。

投影（`DetailsSummaryProjection.toSummaryDetail()`）逐字对应摘要字段，缺的留空、**不猜不造**；
`seriesId` 取摘要的 `seriesRef.mediaId`。空着的是 seasons / episodes / credits / chapters /
externalIds / externalLinks / dateCreated。

摘要态**不启动**任何下游异步任务：
- 选轨要的 `resolvePlayback` 是网络请求 ⇒ 等真详情，摘要态只把选轨胶囊置 `Loading`（原位显示加载相位，
  不做凭空弹入）。
- 跨服判同要 `externalIds` ⇒ 摘要没有，提前跑只会得出更差的匹配，置 `Loading` 等真详情。

`details()` 失败时若当前是摘要态，**保留摘要态**（只清 `isRefreshing`）而非覆盖成整页 `Error`——
把已经画出来的 hero 换成错误页会让用户看到的内容变少。错误经 `retry()` 重来。

### 4. 两处不得说假话的地方，显式建模

| 位置 | 摘要态的事实 | 处理 |
|---|---|---|
| 播放按钮（剧集） | 续播目标要从 `episodes` 里挑，摘要没有集列表 | `PlaybackButtonState.resolving = true`，`PlayButton` 渲染进行中指示。**不得复用 `playbackButtonState(null)`**——它返回「暂无可播放剧集」，对一部有集的剧集是假话 |
| 外部链接栏 | 摘要里没有外部链接 | 摘要态整栏不渲染。该栏在 `links.isEmpty()` 时会显示「暂无外部链接」空态文字（`DetailsScreen.kt:2860`），那在摘要态是「已确认没有」的假陈述。本栏位于页面下部，晚一拍出现不顶动上方内容 |

播放按钮（影片 / 单集）反而能给**真值**：目标就是条目自身，文案与进度只需要 `watchedState`（已入缓存）
⇒ 摘要态即可点播。收藏与已看按钮同理，两位都在缓存里。

其余区块（剧集 rail / 章节 / 季 / 演职人员 / 媒体信息）本来就是「非空才渲染」或自带 Loading 相位，
摘要态自然缺席、后到即补，**无需改动、也不产生任何假状态**。

### 5. 同轮补齐详情页的请求归属

`DetailsStateHolder` 原有四个加载入口（`init` / `retry` / `forceRefresh` / `onVisible` 携脏重读）
各自裸 `scope.launch { load() }`，**零代号 / 零 job 追踪**——这是 `request-ownership.md` 的既有欠账。
本轮新增的摘要提交又多一个提交点：没有归属的话，一次慢的旧加载能在新意图已经画好之后把页面推回旧内容。

故统一经 `startLoad()` 自增 `loadGeneration` 并取消上一个 `loadJob`；`load()` 把代号透传到每个提交点。
与 ADR-0052 v1.1 给 `LibraryStateHolder` 补的是同一范式。

## Consequences

- **进媒体详情页不再必然转圈**：从任何已缓存列表点进去，hero 背景图 / logo / 标题 / 元信息行 /
  流派链 / 简介 / 收藏 / 已看 / （影片的）播放按钮在第一帧即可见，且 hero 图与真详情同 URL ⇒
  **不换图、不重跑整窗 blur、不二次取色**。
- 摘要态可能短暂显示**陈旧的观看进度 / 收藏态**，随后被一次网络往返更正。与 ADR-0052 同一权衡：
  「先给旧值再更正」优于「等这次往返完成才显示」。
- **顺带修掉缓存静默丢弃 `isFavorite`**（当前无受害消费者，属潜在缺口）。
- 旧缓存行第一次被读到时判损坏、回源重建一次，**自愈**；不需要递增缓存键。
- `CachedMediaItem` 每行多 1 列。

### 已知未覆盖

1. **无缓存条目仍走 Loading**：搜索结果 / 收藏页（两者都是实时端点，条目不入缓存）点进详情页时，
   若该条目不在任何已缓存列表里则读不到摘要 ⇒ 与本轮改动前一致。这是真实情况，不做伪造。
2. **集（`MediaType.Episode`）型详情页的 hero logo 会换一次图**：详情请求带 `ParentLogoImageTag`
   （`EmbyDatasource.kt:1363`）、九处列表请求都不带，故父级（剧集）logo 只在详情路径可得 ⇒
   摘要态 hero 显示标题文字、详情到达后换成 logo 图。**不动取色也不动毛玻璃**（那两个都取 backdrop）。
   按用户判断记为已知项、不处理：修它要给所有列表请求加字段，代价是每个列表响应都变大。
   另注：本应用设计上不存在专门的「集详情页」——所有会出现集的入口都经 `onEpisodeClick` /
   `onWatchHistoryClick` 映射到 `Details(seriesRef, episodeRef)` 即剧集页；唯一例外是**搜索结果**
   （`SearchRoute.kt:1878-1881` 的 `SearchResult.open` 无类型分支），已登记为导航一致性 follow-up。
3. **收藏页 / 搜索页自身的进页面加载态未动**：`FavoritesRoute.kt:483` 进页面仍必转圈。
   把 `favorites()` 接进 `cachedLoad` 要推翻 ADR-0037 的不缓存决策、且四个页签各自建键，
   本轮不含，已登记 follow-up。
4. **详情页失败语义只覆盖到摘要态**：无摘要可保留时（缓存未命中 + 网络失败）仍整页 `Error`。

## Alternatives Considered

1. **路由多带一个可空 `MediaItem` 摘要**（`stage-follow-ups.md` 登记的候选 (a)）。放弃，两条硬理由：
   ① App.kt 里 15 处调用点全是 `onMediaClick = { ref -> … }`，要把 8 个 feature 模块的公开回调签名
   从 `(MediaRef) -> Unit` 改成 `(MediaItem) -> Unit`，改动面远大于本方案；
   ② 摘要一旦进 `AppRoute.Details` 的 data class 就会参与 `equals`/`hashCode`，同一条目从不同入口
   进入会裂成两个回退栈条目与两个 holder。而它换来的信息量与 (b) 相同（都只有摘要字段）。
2. **把 `MediaDetail` 整份缓存**（新表或 JSON blob）。`shared/domain` 全树**零 `@Serializable`**，
   blob 路要新引一套序列化契约与版本迁移；关系化路要为 seasons / episodes（各自还带 watchedState /
   chapters / externalLinks）/ credits / chapters 建四五张表。而且它**帮不到首次进入**——
   只有访问过一次的条目才有详情缓存，恰恰不是主诉场景。放弃。
3. **给 `details` 配单条快照 + TTL=0**（复用 `CachedQueryResult` 造 `details:v1|mediaId` 键）。
   同上：只在第二次进入才命中，首次进入仍转圈。且它缓存的仍是 `MediaItem` 投影，能力不比 (b) 强。放弃。
4. **摘要态不画收藏 / 已看整行按钮**，等详情到达再出现。改动最小，但把本来已知的已看态也一起藏了，
   信息比现方案少；且两个按钮在 hero 上有固定位置，晚到就是弹入。放弃。
5. **收藏心形留占位、晚一拍淡入**（即不补 `is_favorite` 列）。零 schema 改动，但摘要态那一格是空的，
   且缓存静默丢弃真实字段这个缺口继续留着。曾作为备选提供给用户，**用户选择补列**。
6. **给九处列表请求都加 `ParentLogoImageTag`**，消除集型详情页的 logo 换图。所有列表响应变大，
   且缓存行内容变化还要再递增一次缓存键；换来的只是一处窄路径上的一次文字→图淡入。放弃（见已知未覆盖 2）。

## Verification

落地后已验证（desktop 路径，Windows `gradlew.bat`）：

- **收藏态经缓存 round-trip 一致**：`CachingMediaRepositoryTest.browseCacheRoundTripKeepsFavoriteFlag`——
  已收藏与未收藏两条并存，`CacheOnly` 读回各自为 true / false 且零网络。
- **NULL `is_favorite` 判损坏、不 default-to-false**：`...nullIsFavoriteFailsSnapshotInsteadOfDefaultingToNotFavorited`——
  把该列改成 NULL 后 `CacheOnly` 读返回 `NotFound`（零网络），而非静默给出「未收藏」。
  **红检**：把映射改成 `is_favorite ?: 0L` 后本例转红。
- **条目级读命中、零网络**：`...cachedSummaryReturnsListWrittenRowWithoutAnyNetworkCall`——
  行由 `browse` 快照写入，随后按 `MediaRef` 直取即得，标题 / 简介 / 收藏 / 观看进度全对，
  Backdrop 的 `fullSizeUrl` 原样还原（这正是 hero 不二次换图的前提），且 `browseCalls` 与
  新增的 `detailsCalls` 计数都不增长。
- **未命中 / 损坏都是显式 NotFound + 零网络**：`...cachedSummaryMissIsAnExplicitNotFoundWithZeroNetwork`、
  `...cachedSummaryTreatsCorruptRowAsNotFoundInsteadOfReturningPartialFields`。
- **旧 schema fixture 就地补列不丢行**：`CacheSchemaMaintenanceTest.userScopedCacheMissingFavoriteColumnIsMigratedInPlaceWithoutLosingRows`——
  「有观看态四列、缺 is_favorite」的 v8 fixture 经 `ALTER TABLE ADD COLUMN` 补列，
  旧行原样保留、既有列值不变、补出的列为 NULL；v7 fixture 一次维护把两批列都补齐；
  `schemaMaintenanceIsIdempotent` 覆盖重复执行。
- **首屏先画摘要、随后被真详情替换**：`DetailsStateHolderTest.cachedSummaryPaintsFirstFrameBeforeDetailsReturnsAndIsThenReplaced`——
  `details()` 被闸门卡住期间页面已是 `Content(CachedSummary)`（不是 Loading），收藏态为真值、
  集/季为空；放闸后变为 `Content(Server)` 且集列表就位。
- **剧集摘要态的播放按钮不说假话**：`...seriesSummaryPlayButtonReportsResolvingInsteadOfClaimingNoPlayableEpisode`
  + `DetailsSummaryProjectionTest.seriesSummaryPlaybackButtonIsResolvingRatherThanClaimingNoEpisodes`——
  断言 `resolving = true`、`enabled = false`，并同时断言「同一份摘要走既有判定会说『暂无可播放剧集』」，
  把这句要避开的假话钉在测试里。
- **影片摘要态即可点播**：`...movieSummaryPlayButtonIsImmediatelyPlayableFromCachedWatchedState`——
  文案「继续」、进度 0.5、`playbackTargetRef` 为条目自身。
- **未命中不伪造内容**：`...cacheMissLeavesTheLoadingStateExactlyAsBefore` 停在 `Loading`。
- **摘要态不被回源失败换成整页错误**：`...cachedSummarySurvivesADetailsFailureInsteadOfBeingReplacedByAFullPageError`。
- **请求归属**：`...supersededSummaryDoesNotOverwriteANewerLoadIntent`——装置刻意让第二次读未命中
  使页面仍停在 `Loading`，从而「代号校验」是唯一挡得住旧代提交的东西（否则
  `commitCachedSummary` 里那道「state 不是 Loading 就不提交」会替它挡住、测试变成假绿）；
  替身用 `withContext(NonCancellable)` 抗取消，使旧请求真的能在新请求之后完成。
  **红检**：注释掉 `if (generation != loadGeneration) return` 后本例转红，且只有本例转红。
- **投影纯函数**：`DetailsSummaryProjectionTest` 5 例——摘要字段逐项对应（含 `images` 原样传递）、
  详情独有字段一律留空不猜、集的 `seriesId` 取自 `seriesRef`。
- **`:shared:data:verifySqlDelightMigration`**：`BUILD SUCCESSFUL`（`--rerun-tasks` 确认任务真的执行）。
- **Android 编译路径**：`:shared:data:compileAndroidMain` + `:shared:feature:details:compileAndroidMain`
  + `:shared:app-shell:compileAndroidMain` `BUILD SUCCESSFUL`（ADR-0045 §4 双路径要求的 Android 侧）。

真机验收：**已通过（2026-08-25，用户人工测试确认）**——进媒体详情页不再整页转圈，
hero 与元信息由本地缓存摘要即时画出、服务器详情到达后就地替换。⇒ 用户主诉那句
「先显示本地已有内容，再在刷新完成后更新页面」在**媒体库页 / 媒体库详情页 / 媒体详情页**
三处（即主诉点名的全部页面）均已成立。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-25 | v1.0 | 初始决策：`CachedMediaItem` 补 `is_favorite`（NULL 即损坏，不递增缓存键）；新增窄接口 `CachedMediaSummarySource` 做条目级零网络读；详情页首屏先画摘要态、`details()` 到达后原子替换；`PlaybackButtonState.resolving` 与外部链接栏门控两处显式建模避免假状态；同轮补 `DetailsStateHolder` 的 `loadJob`/`loadGeneration` | 详情页是主诉三页里唯一还必然转圈的一处；而磁盘上其实已有该条目的摘要行，缺的只是读入口。列表与详情共用同一图片映射，故摘要算出的 hero 图与真详情逐字节相同，ADR-0052 Context 2 那个「分片渲染触发 480ms 全色板动画」的陷阱在此不成立 |
