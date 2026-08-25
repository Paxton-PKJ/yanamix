# ADR-0052: 观看历史转为「缓存 + 永远重新校验」，缓存条目补齐观看态

## Status

Accepted（2026-08-24）

**Supersedes**：ADR-0041 §Context 中「收藏 / 观看历史 / 详情 / 搜索属于实时端点（每次读取都走网络）」
这一句里**关于观看历史**的部分。收藏 / 详情 / 搜索**保持不变**，仍为实时端点。

Builds on ADR-0045（缓存身份、快照语义与安全迁移）、ADR-0041（数据变更总线 + SWR，含
2026-08-24 的 `CachedContentRefreshed` Amendment）、ADR-0051（仓储读写离开主线程）、
ADR-0040（卡片角标）。

调查依据：`docs/fix-reports/stage-8-page-entry-loading-state-investigation.md` §5.1、§八之四。

## Context

### 1. 媒体库页冷启动仍显加载态

`LibraryStateHolder.load()` 的**第一个 await 就是不缓存的 `watchHistory`**。因此即使 `libraries`
与全部 `browse` 分区都命中本地缓存，整页仍必须等一次网络往返才离开 `Loading`；且任一步失败
直接整页 `Error`，把缓存里已有的分区一起丢掉。这是 cache-first Option 1 落地后
**唯一还会让用户看到整页转圈**的路径（详见调研报告 §八之四「仍未覆盖」表）。

### 2. 「先画缓存」不能只挪继续观看行——它下游挂着主题动画

`watchHistory` 后面是一条链：

```
watchHistory → resolveAttribution → buildRecommendationDraft → 推荐轮播 / hero
             → LibraryRoute 上报 coverSeed → 场景主题种子 → 480ms 全色板动画
```

推荐池的构成**取决于有没有继续观看数据**（`LibraryStateHolder.recommendationDraft` 的字段注释：
「有继续观看时按亲和度推算，无继续观看时按伪随机精选」）。若先用缓存画页面、`watchHistory` 晚到，
推荐池会先按「无继续观看」算一遍再重算 ⇒ 轮播内容跳变 ⇒ hero 换图 ⇒ `coverSeed` 变 ⇒
**480ms 全色板动画起跑**。那正是本分支耗时最久才结案的缺陷 B-2 一族
（ADR-0033 v1.8：每帧写 47 个色板字段 → 整树重组 → 整窗 blur 每帧重跑卷积）。

⇒ 「分片渲染」这条路会把已结案的 B 重新打开。**让整条链的输入同时可得，才是不制造跳变的解法。**

### 3. 已发现的现存缺陷：缓存命中丢失观看态

`CacheMappers.kt` 的 `CachedMediaItem.toDomain()` **无条件写 `watchedState = null`**，
而 `CachedMediaItem` 表 16 列中**一列都不涉及观看态**。两个消费者因此受影响：

| 消费者 | 后果 |
|---|---|
| `MediaBrowseSheets.kt:257-259`「播放状态」筛选（未观看 / 进行中 / 已观看） | **现存缺陷**：第 257 行把 `null` 当「未观看」⇒ 分区浏览页只有首次（走网络）筛选正确，此后 12h 内命中缓存则**所有条目都判为未观看**：筛「已观看」空列表、筛「未观看」全都在。静默错误、不抛异常 |
| `WatchHistoryCardDisplay.kt:39` `watchedState?.position`（继续观看卡进度条） | 若照现有 schema 缓存 `watchHistory`，**进度条会整条消失** |

⇒ 缓存 `watchHistory` 与修复该筛选缺陷**是同一件事**：都需要把观看态存进缓存。

## Decision

### 1. `CachedMediaItem` 补 4 个可空列承载 `WatchedState`

```sql
watched_status        TEXT,     -- WatchStatus.name
playback_position_ms  INTEGER,  -- PlaybackPosition.position
playback_duration_ms  INTEGER,  -- PlaybackPosition.duration（可空）
last_played_epoch_ms  INTEGER   -- WatchedState.lastPlayedDate（可空）
```

`WatchedState` 的 `serverId` / `userId` / `mediaId` 不另存——它们就是本表主键。
**四列全为 null ⇔ `watchedState == null`**，从而保住「无观看记录」与「有记录但 status=Unwatched」
的区分（`MediaBrowseSheets.kt:257` 正依赖这个区分）。

迁移沿用本项目**既有的手写维护机制**（`CacheSchemaMaintenance.ensureCacheSchemaMaintenance()`：
`PRAGMA table_info` 探列 + `ALTER TABLE ADD COLUMN`），与 `production_end_year` /
`episode_count` / `community_rating` / `genres` / `content_rating` / `tags` /
`full_size_url` 七列完全同一范式。**仅 ADD COLUMN，不删表、不迁移业务值。**
（本项目**没有** SQLDelight `.sqm` 迁移文件，`deriveSchemaFromMigrations` 未配置；
ADR-0045 §4 所说的「schema 优先安全迁移」在本仓的落地形态就是这套手写维护。）

### 2. `watched_status` 的损坏按整份快照失效处理

非空但无法解析的 `watched_status` ⇒ `CacheRead.Corrupt`，**不得默认成 `Unwatched`**
（`.trellis/spec/backend/network-retry-cache-governance.md` §3 明确禁止 default-to-false）。
`CacheRead` 三态是 ADR-0051 同批落地的既有设施，此处直接复用。

> **注**：同文件 `type` 与 `kind` 两处仍在用
> `runCatching { X.valueOf(it) }.getOrDefault(默认值)`，即 spec §7 明列的 Wrong 范式。
> 改它们会改变既有降级行为（Unknown / Primary），需独立论证，**不在本 ADR 范围**，已登记 follow-up。

### 3. `browse` / `latest` 缓存键语义版本递增

旧缓存行没有观看态数据，命中会让「播放状态」筛选继续给出错误结果，故 `browse` v7→**v8**、
`latest` v10→**v11**，使旧行失效后重拉。沿用该文件里既有的版本注释约定。
（注意 `latest` 的实际版本段是 v10 而非与 `browse` 同步——两条键各自独立演进。）

### 4. `watchHistory` 接入 `cachedLoad`，但 **TTL = 0（永远重新校验）**

不是 12 小时 TTL。理由：现有 SWR 在**新鲜命中时根本不发起刷新**，若给 watchHistory 配 12h TTL，
用户在别的设备上看了十分钟，这一端可能整整 12 小时显示旧进度且**完全不回源**——那正是
ADR-0041 当初把它列为实时端点所要避免的，也是本 ADR 唯一可能损害用户的地方。

TTL = 0 下 `isStale` 恒为真 ⇒ `cachedLoad` **立刻返回缓存**（首屏不再等网络）+ **无条件启动后台刷新**
⇒ 刷新成功经 `CachedContentRefreshed`（ADR-0041 Amendment 2026-08-24）把新值送回 UI。
即「**先显示本地已有内容，刷新完成后更新页面**」，与用户主诉一字对应。

**0 不是阈值**，是「不设新鲜窗口」——最保守的一档，不引入任何可调时间常数
（AGENTS.md「禁止无依据的时间阈值」）。实现上给 `cachedLoad` / `isStale` 增一个
`maxAgeMs` 参数，默认沿用类级 `cacheMaxAgeMs`，watchHistory 传 0。

### 5. 新增 `CachedContentKind.WatchHistory`

使订阅方能区分「继续观看刷新完了」与「分区/推荐刷新完了」，各自只重读自己那部分。
`CacheOnly` 重读继续观看行**零网络**；而 ADR-0041 §4 既有的 `dirtyWatchHistory` + `onVisible`
路径**保持不变**（它要的是服务器真值，仍走网络），两条路径职责不同、不合并。

## Consequences

- **媒体库页冷启动 / 切服务器不再显示整页转圈**：`libraries` + `browse` + `watchHistory` 全部可从
  磁盘缓存立刻取得，整条依赖链的输入同时可得 ⇒ 推荐池一次算定、**无跳变、不触发主题动画**。
- **修掉「播放状态」筛选在缓存命中时全判未观看的现存缺陷**，并让卡片观看态在缓存命中时也正确。
- 首次进入时可能短暂显示**陈旧的继续观看进度**（随后被后台刷新更正）。这是本 ADR 最主要的行为
  变化；TTL=0 把该窗口压到「一次网络往返」，与旧行为（等这次往返完成才显示）相比是
  「先给旧值再更正」而非「一直不更正」。
- 旧缓存行定向失效一次（cacheKey v8），升级后首次进媒体库会回源重拉。
- `CachedMediaItem` 每行多 4 列；`watchHistory` 快照开始占用 `CachedQueryResult` 与实体表，
  reference-safe cleanup（ADR-0045 §3）照旧覆盖。

## Alternatives Considered

1. **分片渲染：先画 rail、推荐区自己 loading**。会让推荐池先按「无继续观看」算一遍再重算 ⇒
   轮播跳变 + `coverSeed` 变化触发 480ms 全色板动画（缺陷 B-2 一族）；放弃。见 Context 2。
2. **只修失败语义（任一步失败保留已命中缓存的分区），不动首屏时机**。不解决冷启动转圈，
   收益小；但**无跳变风险、改动面小**，曾作为备选提供给用户，用户选择本 ADR 方案。
3. **给 watchHistory 配 12h TTL**。见 Decision 4：新鲜命中不刷新 ⇒ 可能 12 小时显示错误进度；放弃。
4. **给继续观看单独建一张表**。`CachedMediaItem` 已按 `(server_id, user_id, media_id)` 唯一，
   观看态天然属于该行；另建表会引入两处真相与一次 join；放弃。
5. **把 `watchedState` 只存进 watchHistory 的快照、不影响 browse/latest**。做不到——观看态挂在
   `CachedMediaItem` 行上，而该表按 media_id 全局唯一、被所有 query 快照共享（这也正是它能顺带
   修掉筛选缺陷的原因）。

## Verification

落地后已验证（desktop 路径，Windows `gradlew.bat`）：

- **缓存 round-trip 含观看态**：`CachingMediaRepositoryTest.browseCacheRoundTripKeepsWatchedState`——
  `WatchedState`（status / position.position / position.duration / lastPlayedDate）经缓存写读一致，
  且三个身份字段由 `CacheScope` 主键正确还原。
- **无记录 vs 显式 Unwatched 可区分**：`...cacheKeepsNoWatchRecordDistinctFromExplicitlyUnwatched`——
  钉住 Decision 1 的核心不变式「四列全 null ⇔ watchedState == null」，null 不折叠成 `Unwatched`。
- **损坏 status 落 Corrupt、不 default-to-false**：`...corruptWatchedStatusFailsSnapshotInsteadOfDefaultingToUnwatched`——
  把 `watched_status` 改成非法枚举值后 `CacheOnly` 读返回 `NotFound`（零网络），而非静默降级成 `Unwatched`。
- **「播放状态」筛选在缓存命中时正确**：`MediaPlaybackFilterTest`（ui-foundation）——三档筛选各自只放行
  对应状态，且「已观看」不因观看态存在而被误读为未观看。与上面的缓存 round-trip 合起来覆盖整条链。
- **TTL=0 即永远重新校验**：`...watchHistoryReturnsCachedSnapshotImmediatelyAndAlwaysRevalidates`——
  时钟钉死不动，第二次读仍无条件回源（证明 0 不是时间阈值），命中即刻返回旧快照、后台刷新落库后
  `CacheOnly` 读到新值。
- **后台刷新经总线回传**：`...watchHistoryBackgroundRefreshAnnouncesItsKindOnTheBus`——刷新成功广播
  `CachedContentRefreshed(WatchHistory)`；未命中的同步回源不广播。
- **CacheOnly 未命中零网络**：`...watchHistoryCacheOnlyMissNeverCallsDatasource`。
- **旧 schema fixture 就地补列不丢行**：`CacheSchemaMaintenanceTest.userScopedCacheMissingWatchedColumnsIsMigratedInPlaceWithoutLosingRows`
  + `schemaMaintenanceIsIdempotent`——缺四列的已用户作用域表经 `ALTER TABLE ADD COLUMN` 补列，
  旧行原样保留、补出的列对旧行为 null；重复执行不抛错。
- **`:shared:data:verifySqlDelightMigration`**：`BUILD SUCCESSFUL`（本仓无 `.sqm`，migration/CREATE 一致性校验通过）。
- **请求归属（同批 task #10）**：`LibraryStateHolderTest` 的 `superseded*` 四例——旧代加载 / 静默缓存重读 /
  脏观看历史重读被新意图取代时均不提交、脏位不被静默清除；红检确认每处 generation 校验都被钉住。
- **Android 编译路径**：`:shared:data:compileAndroidMain` + `:shared:feature:library:compileAndroidMain`
  `BUILD SUCCESSFUL`（ADR-0045 §4 双路径要求的 Android 侧）。

真机验收：**已通过（2026-08-25，用户人工测试确认）**——媒体库页冷启动不再整页转圈，
继续观看进度先显示本地旧值、后台刷新完成后就地更正。⇒ 主诉那句「先显示本地已有内容，
再在刷新完成后更新页面」在**媒体库页 / 分区浏览页 / 下钻列表页**三处均已成立。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-24 | v1.0 | 初始决策：`CachedMediaItem` 补 4 列观看态；`watchHistory` 接 `cachedLoad` 且 TTL=0；`browse` cacheKey v7→v8 / `latest` v10→v11；新增 `CachedContentKind.WatchHistory` | 媒体库页冷启动仍整页转圈，而分片渲染会因推荐池重算触发 480ms 全色板动画；同时修掉缓存命中丢失观看态导致的「播放状态」筛选缺陷 |
| 2026-08-25 | v1.1 | 落地并补齐 Verification：8 项数据/迁移测试 + 筛选回归 + 请求归属四例全绿；`LibraryStateHolder` 同批补 `loadGeneration`/`loadJob`（request-ownership.md）；`verifySqlDelightMigration` 与 Android/Desktop 编译通过 | 完成 Decision 全部落地并按 ADR-0045 §4 双路径验证；请求归属是本页多入口加载的既有欠账，与首屏 cache-first 同轮补齐避免旧请求覆盖新意图 |
| 2026-08-25 | v1.2 | **补记两处本 ADR 引入的在架缺陷，均已由 ADR-0054 修复**：① 缓存表缺集归属四列（`series_id` / `series_title` / `season_number` / `episode_number`）。本 ADR 让 `watchHistory` 变成缓存端点后，命中路径读回的 Episode 缺这四项 ⇒ 继续观看卡把**集标题当主标题**、副标题退化成同一串，且 `toWatchHistoryNavigation()` 因 `seriesRef` 为 null 把点击目标指向集自身而非「剧集页 + 续播定位」（受影响：媒体库页 `LibraryScreen.kt:2363` / 分区浏览页 `LibraryBrowserScreen.kt:702` / 聚合历史页 `AggregateHistoryRoute.kt:528`）。② `AggregateContentUseCase` 没有 `CachePolicy` 通道，本 ADR 之后聚合历史页的页级手动刷新、分区刷新按钮与脏标记重读都会立刻拿回同一份本地快照 ⇒ 拿缓存冒充刷新成功，且脏位被无真值地清掉 | 两处都只在**第二次进入**（缓存已写）才显现，首次进入是 MISS 走网络，所以当时的真机验收没抓到。① 的根因是本 ADR 只补了观看态四列、没核对「继续观看卡渲染还依赖哪些字段」；② 的根因是本 ADR 在 `LibraryStateHolder` 里正确传了 `ForceRefresh`，但没检查聚合链路有没有可传参的地方 |
