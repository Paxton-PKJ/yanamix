# Stage 8 UI Navigation History

## v1.272：详情页集/季角标点击后归还卡片焦点（2026-08-29）

状态：实现与自动化验证完成。集卡片与季卡片的收藏、watched 角标点击后，不再让子按钮长期持有 Compose focus；共享角标控件在点击事件完成后的下一 Compose 帧请求所属卡片焦点，不等待服务端 mutation 完成。按钮 hover/focus/press 时原有 nested highlight 独占语义不变，后续同步 loading 或异步 favorite/watched 成功重组继续保持父卡片焦点，卡片可立即重新进入聚焦态。

根因：角标 `clickable` 与 `rememberNestedControlScale` 共用 `MutableInteractionSource`，点击取得的 focused interaction 会持续认领父卡片 highlight；favorite 图标切换与 Season watched 的 disabled/loading 重组都复用同一稳定节点，因此仅靠重组不会释放焦点。直接在点击回调内立即请求父焦点仍可能早于 Desktop 指针系统最终提交点击焦点，故使用下一 Compose 帧这一明确 UI 边界，不引入固定 delay、timeout 或轮询。

验证：新增生产 `DetailsScreen` Desktop 鼠标用例，覆盖 Episode/Season 的 favorite 与 watched 四个调用点；favorite 和 Episode watched 先完成点击焦点归还、再模拟异步服务端成功后的延迟重组，Season watched 同时覆盖即时 loading/disabled。所有路径均断言所属卡片最终获焦，仍可聚焦的子按钮明确失焦。见 ADR-0047 v1.1、ADR-0063 v1.3。

## v1.271：详情页 Season 用户数据、观看级联与未观看数量（2026-08-28）

状态：实现与自动化验证完成。详情页 Season 卡片复用 EpisodeCard 的整卡/角标交互；左上收藏只写 Season item，右上 watched 只读取 `Season.UserData.Played`。原右上总集数圆标已废弃，改为右下圆角矩形展示 `Season.UserData.UnplayedItemCount`，仅未观看且数值大于 0 时显示。

观看切换只对 Season ID 调一次 PlayedItems POST/DELETE，由 Emby Server 级联 Episodes；客户端禁止逐集写入。写成功后复用完整 `details()` 链路重读 Seasons/Episodes、更新 `CachedMediaDetail`，保留仍有效的当前选季/选集/播放目标，以服务端返回的 Season/Episode UserData 为最终真值。任一操作期间全 rail 的季观看按钮禁用、目标季显示 spinner。写成功但重读失败保留旧内容、显式区分刷新失败并置脏，后续只重试读取。

本项为影响 domain/datasource/cache/feature 的中变更，见 ADR-0063 与 Trellis task `08-28-season-card-user-state`。官方公开 API 文档未写明 Season 子项级联保证；用户明确将其作为产品契约，调查事实与产品决策分别保留。全应用“本地数据库优先 + 待同步队列”另记 follow-up，不在本项预建。

验证：Emby/data/details 三模块 `allTests`、三模块 Android `compileAndroidMain` 全部通过；生产 `DetailsScreen` Desktop 截图已保存并人工核验，Season 评分与剩余数分居左右下角，watched/null/0 均不显示剩余数，角标无重叠。

## v1.270：媒体库局部请求 latest-wins 与重复刷新防重（2026-08-28）

状态：实现与自动化验证完成。继续观看脏重读不再持有请求启动时的 `Content/Partial` 快照到提交阶段，而是在 generation 校验后读取最新内容态，仅合并继续观看、推荐与对应错误；因此同代期间先完成的静默 Browse 缓存更新不会被回退。内容态 `isRefreshing=true` 时再次触发 `forceRefresh()` 直接 no-op，保持 request-ownership 对同一可见内容的防重契约。Emby `HttpSend` 同步补齐取消分流，`CancellationException` 直接重新抛出、不记录为网络失败 Warning。

证据：新增继续观看局部重读与 Browse 静默重读交错测试、刷新中重复触发调用次数测试；媒体库修订见 ADR-0062 v1.2，取消日志分流见 fix-report `emby-http-redirect-socket-timeout.md`。该修订不改变缓存策略、页面状态模型或 15s/60s 已授权网络 timeout 数值。

## v1.269：媒体库内容态稳定渲染与失败提示补全（2026-08-28）

状态：实现与自动化验证完成。`LibraryUiState.Content` / `Partial` 先归一为同一内容快照，再由单一 `LibraryContent` 调用点渲染，避免刷新成功或失败时因跨 `when` 分支重建整棵 Compose 子树而丢失滚动、图片与布局状态。分区只要进入 `Degraded` 就在标题旁提供重试入口；静默缓存重读按库独立替换命中快照、保留未命中分区及既有错误，全部加载失败与继续观看重读失败也会保留旧内容并进入可见的 `Partial` 提示。

证据：`LibraryStateHolderTest` 100 个模块用例通过，其中新增静默重读部分命中、错误保留、继续观看失败提示与成功撤销错误等回归；结构性修正见 ADR-0062 v1.1。真机刷新闪烁、胶囊与等高占位观感仍按 ADR-0062 Verification 记录为未验证。

## v1.268：媒体库部分刷新失败保留本地内容（2026-08-28）

状态：实现与自动化验证完成。`LibrarySection` 增加与 `items` 正交的 `SectionStatus`；分区刷新失败时按偏好顺序保留上一轮 items 并标记 `Degraded`，只在所有分区都没有任何可保留内容时进入整页 `Error`。页面顶部错误文本撤除，失败事实收敛到刷新按钮旁的胶囊；分区与继续观看的内容、空态和失败无内容使用与真实卡片构成一致的等高 rail，占位不写死总高度。该版本在媒体库页取代 ADR-0043 的“刷新失败静默”语义，详见 ADR-0062 v1.0。

证据：新增刷新失败保留旧 section 的回归测试，并修正并发失败与部分失败测试以断言失败分区仍存在且状态为 `Degraded`；受影响模块 Desktop 编译与测试通过。三端真机提示和不同字体缩放下占位一致性仍未验证。

## v1.267：媒体库并发缓存写事务互斥（2026-08-27）

状态：实现与自动化验证完成。v1.266 的多个不同 browse identity 会并发进入 `CachingMediaRepository`；它们的网络请求应保持并行，但最终共享同一个 `YanamixCache` / SQLDelight `JdbcSqliteDriver`。真实 JDBC 双线程回归稳定复现 `Media repository storage failure`，底层 cause 为 `[SQLITE_ERROR] cannot start a transaction within a transaction`。

当前在 `CachingMediaRepository` 内增加仓储级 cache 写 mutex：`commitRefresh` 的列表快照事务以及收藏状态、详情、人物详情、归属缓存写入共享同一写临界区；网络回源、不同 identity 的 datasource 调用和 Holder fan-out 仍并发。不新增 timeout、重试或并发数量上限。见 `docs/fix-reports/stage-8-library-storage-concurrency-failure.md`、ADR-0060 修订。

## v1.266：媒体库首次进入结构化并发加载与 attribution 计划校准（2026-08-27）

状态：实现与自动化验证完成。`LibraryStateHolder.load()` 的 `watchHistory` 与完整 `libraries → preference/reconcile → browse` 链已改为同一 `loadJob` 内结构化并发；慢 history 不阻塞 browse 启动。各库 `browse` 同时启动，并按 `reconciled.orderedLibraries` 的输入顺序归约，网络完成顺序不进入 sections、错误或推荐顺序。library 分支在汇合前只返回局部快照；attribution 同样先返回局部映射，generation 校验通过后才合并共享归属 map。测试 fake 增加独立 start signal / gate，并覆盖双入口并发、完整链推进、三库乱序完成、错误顺序、旧 generation fan-out 与 attribution 迟到写入隔离。

原计划 Phase 2“当前无隐藏分类时跳过 attribution”已废弃 / Superseded。变异验证发现分类弹窗允许在同一次加载后纯本地隐藏分类；若首载跳过未知归属解析，电影子文件夹归属和剧集 `seriesId` 归属无法在退出弹窗时过滤。联合测试中快速路径测试通过，但两条既有过滤测试失败，因此 attribution 继续留在最终原子提交前。详见 `docs/stages/changes/stage-8-library-first-entry-loading-optimization.md` v1.2。

## v1.265：继续观看图片缓存往返与横版选图修复（2026-08-27）

状态：实现与定向回归测试完成。WatchHistory 返回非空图片时按条目保存自身图片贡献，缓存读取可在无其他来源时恢复图片；稀疏空图片刷新保留既有贡献。继续观看 16:9 卡片按类型选择：Movie 优先 `Backdrop → Thumbnail → Primary`，避免把 2:3 海报当横图裁切；Episode 保持本集 `Primary` 优先，避免误用整部剧背景。架构修订见 ADR-0061。

证据：`CachingMediaRepositoryTest.watchHistoryCacheRoundTripPreservesItsOwnImagesWhenNoCanonicalSourceExists`、`removingWatchHistoryItemDeletesOnlyItsOwnImageContribution`、`WatchHistoryCardDisplayTest.movieLandscapeCardPrefersBackdropOverPortraitPrimary`、`episodeLandscapeCardKeepsItsOwnPrimaryAheadOfSeriesBackdrop`；相关 `desktopTest` 通过。

## v1.264：缓存生命周期、版本退休与结构化观测收口（2026-08-27）

状态：实现与自动化验证完成。新增 browse endpoint family 旧版本端到端退休测试，覆盖同 scope 旧 metadata/query/image/profile contribution/commit 删除、当前 key 保留与其它用户隔离；`CacheMetadata.family_key` 旧 schema 采用 nullable ADD COLUMN 幂等迁移。`CacheLifecycleTest` 直接验证 server/user 清理仅回收孤儿 contribution commit，global 清理清空 commit 表。

endpoint family retirement 现在记录脱敏 identity、退休 key 数与受影响媒体候选数；reference-safe scope GC 只记录清理动作与脱敏 scope identity，不伪造 SQLite affected rows；session fingerprint 拒绝补齐 refresh intent，并与同 trace 的 generation/coordination 日志关联。

事件总线保持 `replay=0 + extraBufferCapacity=64 + DROP_OLDEST` 和非挂起 `tryEmit`。由于 `MutableSharedFlow` 不暴露被覆盖旧元素，本阶段明确不伪造精确 dropped-count；若未来必须提供，需要独立的显式可计数队列设计。

证据：`successfulBrowseWriteRetiresOlderFamilyVersionWithinTheSameUserScope`、`legacyCacheMetadataAddsNullableFamilyKeyInPlaceAndRemainsIdempotent`、`CacheLifecycleTest` 三类清理及结构化日志断言；`:shared:data:allTests`、Android 编译与 SQLDelight migration aggregate task 通过。见 ADR-0061。

## v1.263：媒体资料 source contribution 与 canonical 聚合根（2026-08-27）

状态：实现与自动化测试完成。新增 `CachedMediaItemContribution` 与数据库 commit sequence：Browse/Latest/Favorites/WatchHistory 各 query 按完整 `cacheKey` 保存自身资料 patch，刷新、空集合和版本退休只删除自身 contribution。`CachedMediaItem` 改为版本化 canonical root，逐字段选择最近成功提交的非空普通来源值，缺口才回退 WatchHistory；来源撤销后从仍存活 contribution 重投影。未引入静态 source-rank，也未让写入时间表达端点权威等级。

旧共享 `CachedMediaItem` 无法证明来源，启动维护发现缺 `aggregate_version/projected_commit_id` 时只重建 canonical root，不猜测迁移；新 root 使用 `INSERT OR IGNORE + UPDATE` 兼容 SQLDelight SQLite 3.18 方言，彻底移除跨端点 `INSERT OR REPLACE`。server/user/global 生命周期、版本退休与引用安全 GC 同步覆盖 contribution/commit 表。

证据：`retiringAProfileContributionReprojectsFromTheRemainingSource`、既有 sparse WatchHistory/Latest/Favorites 交错写入测试、`legacySharedMediaRootIsInvalidatedWithoutGuessingContributionSource`、`staleAggregateProjectionVersionFailsSnapshotInsteadOfReturningUnverifiedRoot`、`CacheLifecycleTest`；定向 repository/schema/lifecycle 测试通过。见 ADR-0061。

## v1.262：缓存媒体类型与图片类型损坏显式失败（2026-08-27）

状态：实现与自动化测试完成。`CachedMediaItem.type` 与 `CachedMediaImage.kind` 非空但不属于当前枚举时，不再分别默认成 `MediaType.Unknown` / `MediaImageKind.Primary`。媒体、媒体库、题材任一图片行损坏都会使对应完整快照判 `CacheRead.Corrupt`；CacheOnly 显式返回 `NotFound` 且零网络，不使用 `mapNotNull` 丢弃坏成员，不返回部分成功。

证据：`CachingMediaRepositoryTest.corruptMediaTypeFailsSnapshotInsteadOfDefaultingToUnknown`、`corruptImageKindFailsSnapshotInsteadOfDefaultingToPrimary` 先在旧实现下复现失败，修复后转绿；`:shared:data:allTests`、Android 编译与 migration aggregate task 通过。见 ADR-0061。

## v1.261：播放轨道 owner 归并规则与 schema 校验加固（2026-08-27）

状态：实现与自动化测试完成。针对同一 `mediaSourceId` 同时返回 direct/transcoded 且两变体资料不一致的情况，缓存写入按 `PlaybackDelivery.Direct` 显式选择文件固有属性，只有没有 direct 时才使用首个变体，不再依赖 PlaybackInfo 返回顺序。`CacheSchemaMaintenance` 现在同时校验 `CachedPlaybackTracks` 的四元主键与生成查询依赖的全部列；缺列或主键不符时仅重建该可丢弃缓存表。

证据：`PlaybackTracksCacheStoreTest.sameFileDirectAndTranscodedVariantsShareOneCacheOwner` 使用 transcoded 先返回且容器不同的 fixture，断言最终保留 direct 的 `mkv`；`CacheSchemaMaintenanceTest.legacyPlaybackTracksTableIsRebuiltWithoutGuessingSourceIdentity` 验证旧三元表定向失效；定向 desktopTest 通过。见 ADR-0057 v1.2。

## v1.260：播放轨道文件 ownership 与并发提交（2026-08-27）

状态：实现与自动化测试完成。`CachedPlaybackTracks` 从每媒体一行整份 sources blob 改为按 `serverId + userId + mediaId + sourceKey` 保存文件 owner；`sourceKey` 取 datasource 已证明的 `mediaSourceId`，不使用 `PlayerMediaSource.id` 的 `:direct/:transcoded` 协商变体。同一 PlaybackInfo 的完整 source set 在单事务内替换并保留响应顺序；旧三元主键表无法证明文件 identity，启动维护时仅定向失效该表，不猜测迁移。

并发方面，`resolvePlayback()` 按 `(server,user,media)` 复用现有 `CacheInFlightCoordinator`：同 identity 并发调用共享一个 PlaybackInfo/resolver 生产者，不同 identity 继续并行；缓存提交前再比较 generation 与 session fingerprint，账号切换或登出后的旧响应只返回给原调用者，不写入磁盘。没有新增 timeout、重试、容量或截断规则。

证据：`PlaybackTracksCacheStoreTest` 覆盖 direct/transcoded 同文件归并、不同文件共存与完整集合退休、未知 source identity 不破坏旧缓存、敏感/会话字段不落盘；`RealPlaybackUseCaseTest` 覆盖同媒体并发 single-flight、账号切换与登出拒绝旧提交；`CacheSchemaMaintenanceTest` 覆盖旧表定向失效和四元主键；相关定向 desktopTest 通过。架构决策见 ADR-0057 v1.1、ADR-0061。

## v1.259：聚合页多服务器用户身份事件隔离（2026-08-27）

状态：实现与自动化测试完成。App-shell 在聚合模式开启时异步读取参与聚合且已登录服务器的当前 `UserId`，形成同步可读的服务器用户映射。聚合收藏与聚合历史 Holder 对 `CachedContentRefreshed` 的非空 `userId` 做服务器级精确匹配；映射缺失时拒绝非空用户事件，`userId=null` 旧事件继续兼容。事件消费不执行 suspend 查询。

证据：`AggregateFavoritesStateTest.cachedRefreshFiltersByServerUserAndAcceptsLegacyNullUserId`、`AggregateHistoryStateTest.cachedRefreshFiltersByServerUserAndAcceptsLegacyNullUserId`；聚合模块定向 desktopTest 与 App-shell Desktop 编译通过。架构决策见 ADR-0061。

## v1.258：单服务器缓存刷新事件用户隔离（2026-08-27）

状态：实现与自动化测试完成。App-shell 在活动服务器登录态变化时异步预热当前 `UserId` 快照，Library、LibraryBrowser、MediaList、Favorites Holder 对非空 `CachedContentRefreshed.userId` 执行精确匹配；旧 `userId=null` 事件继续兼容。事件消费不发起 suspend 查询，活动用户变化会随 Holder `remember` key 重建。聚合收藏/历史的多服务器 user map 尚未接入。

证据：`LibraryStateHolderTest.cachedRefreshIgnoresAnotherUserButAcceptsLegacyNullUserId`、`FavoritesStateTest.cachedRefreshIgnoresAnotherUserButAcceptsLegacyNullUserId`；四模块生产编译与 Library/Favorites allTests 通过。架构决策见 ADR-0061。

## v1.257：WatchHistory 稀疏图片贡献语义修复（2026-08-27）

状态：实现与自动化测试完成。修正图片 contribution 写入：WatchHistory 是稀疏观看态端点，不拥有图片完整集合，因此刷新时不删除或写入 Media sourceKey contribution；已有 Browse/Latest/Favorites 图片贡献保持不变。新增重复稀疏 WatchHistory 刷新测试，验证观看态更新与图片保留同时成立。

证据：`CachingMediaRepositoryTest.repeatedSparseWatchHistoryRefreshKeepsItsExistingImageContribution`、`CachingMediaRepositoryTest.sparseWatchHistoryUpdatePreservesCanonicalMediaFieldsAndImages`、`:shared:data:desktopTest` 定向测试通过。

## v1.256：图片 query contribution ownership 与来源级完整集合替换（2026-08-27）

状态：实现与自动化测试完成。`CachedMediaImage` 新增 `source_key/source_kind/cached_at_epoch_ms`，主键包含精确 cacheKey；Library、Media、Genre 每次刷新只删除并重建自身 sourceKey 的完整图片集合。query CacheOnly 读取绑定精确 sourceKey，同一媒体的 Browse/Latest/Favorites/WatchHistory 图片贡献可并存，清空或退休一个来源不会删除其他来源。`cachedSummary(ref)` 没有 query identity，因此从仍存活贡献中选择一个完整集合：存在非 WatchHistory 来源时不让稀疏 WatchHistory 抢占，否则按成功写入时间与 cacheKey 确定性选择；不按 kind 拼接多个来源，也未引入 source-rank。

证据：`CachingMediaRepositoryTest.differentMediaCacheKeysKeepTheirOwnCompleteImageSets`、`mediaSnapshotRefreshReplacesImageKinds`、`sparseWatchHistoryUpdatePreservesCanonicalMediaFieldsAndImages`；旧 schema 由 v1.255 的 owner/source 列门禁定向失效。完整 data/Android/migration 验证见本次提交。

## v1.255：图片实体类型 ownership 与旧表定向失效（2026-08-27）

状态：实现与自动化测试完成。`CachedMediaImage` 主键从裸 `media_id` 改为 `owner_kind + owner_id`，Media、Library、Genre 即使使用相同字符串 ID 也不会互相覆盖、读取或 GC。三类仓储读写都显式传 owner kind；引用安全清理按 owner kind 查询对应实体表。旧图片行没有实体类型，无法安全推导来源，因此 schema maintenance 触发可丢弃缓存表定向重建，不将旧行猜成任一类型。

证据：`CacheSchemaMaintenanceTest.imageOwnerKindSeparatesSameRawIdAcrossMediaLibraryAndGenre`、legacy rebuild 与 `CacheLifecycleTest`；`:shared:data:allTests` 通过。同一 Media 在不同 cacheKey 下的图片贡献 ownership 与完整集合删除仍未完成。

## v1.254：普通媒体资料空值非破坏性合并（2026-08-27）

状态：实现与自动化测试完成。`CachedMediaItem` 的普通资料合并对 `title`、`overview`、`contentRating`、`seriesTitle` 采用非空白值优先；Latest/Browse/Favorites 的稀疏响应不会以空字符串覆盖已有 canonical 值，后续非空响应仍可更新字段。未引入 source-rank，也未改变图片整集合替换边界；图片/轨道 ownership 仍待后续独立切片。

证据：`CachingMediaRepositoryTest.sparseLatestAndFavoritesPreserveCanonicalFieldsWhileNewValuesStillReplaceThem`、`CachingMediaRepositoryTest.sparseWatchHistoryUpdatePreservesCanonicalMediaFieldsAndImages`；`:shared:data:desktopTest` 定向测试通过。

## v1.253：用户状态收藏未知态与旧表约束迁移（2026-08-27）

状态：实现与自动化测试完成。`CachedMediaUserState.is_favorite` 改为可空：`NULL` 表示该来源尚未建立权威收藏值；Favorites 与显式 `setFavorite` 仍写入明确 0/1，普通资料来源保留既有用户状态，否则写入 NULL。`CacheMappers` 在独立状态未知时回退 legacy `CachedMediaItem.is_favorite`，两处均未知仍判 `CacheRead.Corrupt`。旧版本 `NOT NULL` 表通过事务重建为 nullable，保留既有行和值并保证幂等。

证据：`CacheSchemaMaintenanceTest.userStateFavoriteConstraintIsMigratedToNullableWithoutLosingRows`、`CachingMediaRepositoryTest.nonFavoriteSourceLeavesIndependentFavoriteStateUnknownWhenNoAuthoritativeValueExists`、`CachingMediaRepositoryTest.unknownIndependentFavoriteStateFallsBackToLegacyFavoriteValue`；`:shared:data:allTests`、`:shared:data:verifySqlDelightMigration` 与 Android compile 通过。

## v1.249：缓存用户级生命周期与刷新事件身份隔离（2026-08-27）

状态：实现与自动化测试完成。SQL cache 新增 `invalidateUser(serverId, userId)`，单事务清理 11 张缓存表；`CachedContentRefreshed` 生产事件携带真实 user identity，兼容旧测试事件的 null 默认值。endpoint family/version 退休、GC 指标和运行时观测仍未完成。

证据：`CacheLifecycleTest.invalidateUserRemovesOnlyTargetUserWithinTheServer`；`:shared:data:desktopTest` 相关测试与 Android compile 通过。

## v1.250：媒体用户状态拆分（2026-08-27）

状态：实现与自动化测试完成。新增 `CachedMediaUserState` 独立保存 watched/resume/favorite，媒体资料端点不再覆盖已有用户状态；读取优先新表、旧列仅作兼容回退，显式收藏写入同步更新新表。媒体图片/关系/轨道来源 ownership 与完整迁移仍未完成。

证据：`:shared:data:allTests`、`:shared:data:verifySqlDelightMigration`；`CachingMediaRepositoryTest` 损坏 legacy fallback 用例通过。

## v1.251：题材快照绑定精确缓存身份（2026-08-27）

状态：实现与自动化测试完成。`CachedGenre` 增加 `cache_key`，题材读取、替换、版本退休和 user/server/global 清理均与完整 query identity 对齐，旧 `genres:vN` 不再绕过 metadata 直读。

证据：`CachingMediaRepositoryTest.genreSnapshotsAreBoundToTheirExactCacheKey`；`:shared:data:allTests` 与 migration verification 通过。

## v1.252：缓存协调与提交拒绝结构化观测（2026-08-27）

状态：实现与自动化测试完成。`CacheInFlightCoordinator` 通过 observer 上报 producer/join/superseded、generation 和 commit rejection；日志使用不可逆 identity 摘要、intent、kind 与拒绝原因，不记录完整 cache key、token 或用户原始标识。无法由 `MutableSharedFlow(DROP_OLDEST)` 准确推导 dropped_count，故不伪造该指标。

证据：`CacheInFlightCoordinatorTest` producer/join/generation/rejection 断言；`:shared:data:allTests`、Android compile 与 migration verification 通过。

## v1.248：媒体缓存首个聚合切片——稀疏响应非破坏性合并（2026-08-27）

状态：首个切片实现与自动化测试完成。`WatchHistory` 等稀疏响应不再用空字段清除已有媒体资料；同一查询快照的图片替换语义保持不变。曾尝试的来源 rank 与跨来源图片整集合替换方案因旧行来源不可证明、低 rank 非空冲突和图片 ownership 不完整而撤回。完整媒体聚合根、来源优先级、图片/轨道子资源和迁移另行推进。

证据：`CachingMediaRepositoryTest.sparseWatchHistoryUpdatePreservesCanonicalMediaFieldsAndImages`；`:shared:data:allTests` 通过。

## v1.247：缓存同身份并发协调与会话提交守卫（2026-08-27）

状态：实现与自动化验证完成。MISS、SWR、ForceRefresh 统一按完整 cache identity single-flight；ForceRefresh 取得新 generation 后旧请求不能提交。回源使用单次 SessionSnapshot，账号/服务器变化、登出或删除会撤销旧提交权。被拒绝结果显式失败，不广播 `CachedContentRefreshed`，也不记录“缓存已更新”。媒体聚合根与生命周期观测仍按 change proposal 分两个子任务继续。

证据：ADR-0060、fix report `stage-8-cache-inflight-session-identity.md`；`:shared:data:allTests` 275 项、migration verification 与 Android compile 通过。

## v1.246：首屏失败语义收敛——媒体库 Partial 与聚合分区保留（2026-08-26）

状态：实现与自动化测试完成。媒体库多库加载在部分 `browse` 失败时进入 `LibraryUiState.Partial`，保留已成功 rail 并显式展示错误；全部分区失败仍为整页 `Error`。聚合收藏与聚合历史在分区进入 `Loading` / `Degraded` 且更新结果为空时沿用既有 items，避免缓存命中内容被失败结果清空。详情页和人物详情的无缓存全失败仍保持整页 `Error`；详情的主体成功而季/集子请求失败属于 datasource 全有/全无契约，另行立项。

证据：`LibraryStateHolderTest.failedLibrarySectionKeepsSuccessfulSectionsAndExposesPartialState`、`AggregateFavoritesStateTest.degradedPartitionRetainsCachedItemsWhileExposingFailure`、`AggregateHistoryStateTest.degradedPartitionRetainsCachedItemsWhileExposingFailure`；Windows Desktop 相关模块 `allTests` 全绿。

本文件承载 `docs/stages/stage-8-ui-navigation-plan.md` 中迁移出的稳定执行留痕与详细修订说明。Stage 8 主计划只保留当前计划、版本号和修改日期索引。

## v1.245：修 v1.244/v1.243 引入的在架缺陷——选轨字段归选轨轴所有（2026-08-26）

状态：**实现与自动化测试完成，真机验收待用户人工测试**（`:shared:feature:details` 88 例全绿，
含 4 例新增；desktop 与 `compileAndroidMain` 均通过）。Stage 8 中变更，见 **ADR-0058**。

### 起点：用户报「进详情页时选轨胶囊有时会二次加载，即使内容没更新」

这是我在 v1.243（ADR-0056）/ v1.244（ADR-0057）里自己引入的缺陷，两个症状同源。

`load()` 在真详情到达后调 `projectContent()` **从默认值重建** `Content`，而选轨轴的七个字段
（`tracks` / `sources` / `cachedSources` / `trackPreviewState` / `tracksError` / `selectedTracks` /
`persistedTrackSelection`）也在那份构造里 ⇒ 每次详情提交都把选轨轴已经算出来的结果抹平一次，
**即使详情内容逐字节相同**。

「有时候」取决于 `resolvePlayback()` 与 `details()` 谁先返回：

| 到达顺序 | 症状 | 多余请求 |
|---|---|---|
| 详情先到 | 胶囊从真值退回三段占位，空转到协商回来 | 0（纯视觉倒退） |
| 协商先回 | 同上，且 `shouldResolveTracks` 读到被抹平的 `tracks == null` ⇒ 真的再发一次 | **1** |

### ⚠️ 一道我自己加的门，被放在错误的位置上

ADR-0056 §6.1 的 `shouldResolveTracks` 本来就是为防重复协商而加的，但它被调用在**抹平之后**、
且读 `_state`。于是最后一行 `tracks == null` 恒真，整道门只剩「job 还活着」一条实际有效——
那恰好就是上表两行的分水岭。**加了门却没关上**，因为判据读的是已经被自己污染的状态。

### 一处比首次进入更常被撞到的路径

不止首屏。`onVisible()` 携脏重读（从播放器返回）与 `forceRefresh()` 都跳过 cache-first 首屏块，
但照样走到那次提交 ⇒ 看完一集返回详情页，必然命中「协商先回」那一行，重新协商一次并转圈。
用户更容易察觉，因为此前胶囊已经稳定显示很久。

### 落地：所有权分离 + 手动刷新按用户选定的 A 口径

`projectContent` 增 `inheritTracksFrom`，**目标一致**（`playbackTargetRef` 相等）才继承那七个字段；
目标变了（切季切集、缓存陈旧导致续播集不同、变成 null）照旧清空重解析——继承一份属于别的集的
轨道比多转一圈严重得多。`shouldResolveTracks` 改收即将提交的 `content` 而非读 `_state`。

手动刷新用户明确选了 **A**：`renegotiateTracks = true` 显式重协商，但期间保持当前真值可见可点。
理由是胶囊停在 `Unavailable` 时，B 口径会让刷新按钮对那一栏毫无作用——而那正是用户最想靠刷新
救回来的东西。四个加载意图里只有它为 true。

### 三次红检，一次把我自己的测试判为不合格

- 断继承（`inherited = null`）⇒ 3 例转红，正是三条「不得倒退」断言。
- 撤 `renegotiateTracks` ⇒ 只有手动刷新那一例转红。
- **把继承改成无条件（不校验目标）⇒ 全绿**。我的反向门用例当时只断言 `resolveCount == 2`，
  而目标变更这条路早已被 `activeTargetRef != targetRef` 挡住、两种实现都会重协商 ⇒ 断言分不出。
  改为断言**继承窗口内的字段**（`sources` 不得是前一集那份、`tracks` 必须清空）后才真正钉住。

### 本轮未做

1. **真机验收未做**：本修复改的是可见节奏（胶囊不再倒退、少一次请求），需人工确认。
2. `selectSeason` / `selectEpisode` 仍在自己的 `copy` 里手写那七个字段的清空。它们目标确实变了、
   语义正确，但与 `projectContent` 各写一遍同一套规则，属重复知识点，已登记 follow-up。

## v1.244：选轨胶囊 / 媒体信息栏的文件固有属性入缓存（2026-08-26）

状态：**实现与自动化测试完成，真机验收待用户人工测试**（`:shared:data` 261 例、
`:shared:feature:details` 84 例、`:datasource:emby` 86 例、`:shared:playback:playback-resolver`
8 例全绿；`:shared:data:verifySqlDelightMigration` 通过；六个模块 `compileAndroidMain` 通过）。
Stage 8 中变更，见 **ADR-0057**。

### 起点：v1.243 自己记下的那笔欠账

v1.243 把选轨胶囊 / 媒体信息栏列为「未做」，理由是 `PlaybackInfo` 每次会话协商。同一条里已经
更正过一次口径：页面消费的字段（codec / 语言 / 声道 / 分辨率 / 容器 / 文件大小）全部来自
`MediaSources[].MediaStreams`，是**文件固有属性**，故可缓存。本轮就是把这条落地。

### 用户在设计岔路上定的方向

v1.243 记的落地约束里有一条「缓存键必须带 DeviceProfile 指纹」。摊开两个选项后用户选了 **1**：

- **选项 1（采纳）**：只缓存文件固有字段，`delivery`（直放 / 转码）不入库，读回即为 null = 未知，
  等本次真协商到达后补上。**因此本表不需要 profile 指纹列**——存的东西与 profile 无关。
- 选项 2（否决）：把 DeviceProfile 指纹编进缓存键，连 delivery 一起缓存。profile 随播放器构建变化
  ⇒ 每次构建变更全表失效，且要为「指纹怎么算」再立一套契约。

这一选择把 v1.243 记的那条约束**消解**掉了，而不是实现它。

### 落地

新表 `CachedPlaybackTracks`（blob + `payload_version`，与 `CachedMediaDetail` 同一范式）。
`resolvePlayback()` 成功后写入，语义不变、仍每次真协商。读走新接口 `CachedPlaybackTracksSource`
（放在 **data** 层而非 domain：domain 看不见播放器类型）。

关键的一处类型设计：新增 `MediaSourceInfo` 接口，`PlayerMediaSource`（可播）与
`CachedPlaybackSource`（只可展示、无 uri）都实现它，展示侧统一面向接口。理由是
`PlayerMediaSource.uri` **非空** ⇒ 把缓存塞回那个类型就得编一个空串，造出「看着能播、一播就错」
的对象，正是 AGENTS.md 禁止的埋雷式默认值。

会话字段（`uri` / `requiredHttpHeaders` / `PlaySessionId` / `delivery` / 字幕 `url` /
`selectedTracks`）在**写入侧**就丢掉，让它们在磁盘上根本不存在，而不是靠注释约定。
`neverPersistsSessionBoundFieldsBecauseTheyExpireWithTheSession` 断言的是**磁盘上的原始 JSON**，
故日后有人给 `CachedPlaybackSource` 加回 `uri` 字段这条测试仍然成立。

缓存态的三段文案是**真值但不可点**（`trackSelectionEnabled`）：一次选择会写 `preferredSourceId`
并影响真实播放，而缓存里的 source id 可能已不在服务器上（换过文件 / 转码档变了）。
可点就等于允许用户对陈旧数据下决定。

`sources` 与 `cachedSources` 刻意保持两个字段而不合并：`EvaluateCrossServerEpisodeCopiesUseCase`
读的是真实 `delivery`，而缓存里那一项恒为未知。

### 一次红检

`payloadVersionMismatchReadsAsMissRatherThanCorruption`——删掉 `PlaybackTracksCacheStore.read()`
里的版本闸后，8 例中**恰好**该例转红；闸恢复后确认全文只此一处、无残留标记。

### 本轮**未做**的部分

1. **holder / UI 层无测试**：只有 `PlaybackTracksCacheStoreTest`（8 例）覆盖存储读写。
   `commitCachedTracks` 的提交时机、`CapsulePhase.CachedPreview` 的相位推导、
   「真协商到达后清空 `cachedSources`」这三处靠编译期类型与人工核对，无自动化钉子。
2. **真机验收未做**：本轮改的是详情页可见内容（选轨胶囊与媒体信息栏首帧就有文案）。
3. **v1.243 的另一条 follow-up 仍未做**：详情缓存**未命中**时，电影 / 单集的选轨依然等 `details()`
   ——`commitCachedSummary` 其实已经知道它们的播放目标就是自身。

## v1.243：详情页剩余等待项——跨服判同改手动、详情整份入缓存、剧集季/集并发（2026-08-26）

状态：**实现与自动化测试完成，真机验收待用户人工测试**（`:shared:feature:details` 84 例、
`:datasource:emby` 61 例全绿；`:shared:data` 253 例仅剩既有 flaky
`staleConsumersShareOneBackgroundRefreshPerCacheKey`（隔离跑通过）；
`:shared:data:verifySqlDelightMigration` 通过）。Stage 8 中变更，见 **ADR-0055**、**ADR-0056**。

### 起点：用户追问「详情页还有什么在等」

ADR-0053 让详情页首屏不再必然转圈（摘要垫上半页），但下半页仍在等。逐项核对后**三类**是
「本地真的没有」、两项是「本来就能提前」：

| 还在等什么 | 为什么 | 本轮 |
|---|---|---|
| 季 / 集 rail / 演职人员 / 章节 / 外部链接 | `details` 端点从未入缓存 | ✅ ADR-0056 |
| 选轨胶囊 / 媒体信息栏 | `PlaybackInfo` 每次会话协商 | ⏸ 见下方「未做」 |
| 跨服务器同一部 | 每台服务器各一次搜索 | ✅ ADR-0055 改手动 |
| 图片像素 | URL ≠ 位图，仍需解码 | 用户认可，不动 |

### ⚠️ 一处被我引用后才发现站不住的旧理由

ADR-0053 Alternatives 2 用「**帮不到首次进入**」否决了缓存 `MediaDetail`。用户直接指出这条双标：
cache-first 这一整条线（ADR-0052 / 0053 / 0054）做的都是「后续进入」。该理由本轮作废。

另一半理由「`shared/domain` 全树零 `@Serializable`」也不成立——**不需要**给 domain 加注解，
在 data 层写镜像 DTO 即可，而 `shared/data` 早已挂 `yanamix.serialization` 插件。

### 我说错、被用户当场纠正的一处

我最初把选轨胶囊整体判为「过期即废、不可缓存」。逐字段核对后**不成立**：详情页消费的只有
`media.tracks` 与 `state.sources`，全部来自 `MediaSources[].MediaStreams`，是**文件固有属性**；
会话性的 `PlaySessionId` / `TranscodingUrl` / `RequiredHttpHeaders` 由播放器经 `prepare()` 消费，
details 模块 grep 零命中。故它**可缓存**，只是键要带 DeviceProfile 指纹（`SupportsDirectPlay` /
`TranscodingReasons` 确实取决于请求里带的 profile）。已登记 follow-up，本轮未做。

### 三项落地

**① 跨服判同改手动（ADR-0055）**：新增 `CrossServerMatchState.Idle` + `crossServerLookupRequested`。
新 `Content` 的初始状态统一由 `initialCrossServerState()` 给出——聚合关 ⇒ `Hidden`（唯一隐藏入口不变）、
没点过 ⇒ `Idle`（零请求）、点过 ⇒ `Loading` 并重新扇出。最后一条是关键：不记这一位，
一次 `forceRefresh()` 就会把用户显式要来的结果打回一个按钮。

**② 详情整份入缓存（ADR-0056）**：新表 `CachedMediaDetail`（blob + `payload_version`），
`details()` 成功即写、`cachedDetail()` 零网络读。首屏变两级：详情缓存 → 摘要缓存 → Loading。
详情是摘要的严格超集，故顺序不能反。`DetailProvenance` 加 `CachedDetail`，并把散落的
`== Server` / `== CachedSummary` 判断收敛成 `isFromCache` / `hasFullDetailFields` 两个语义谓词。

**③ 剧集季 / 集并发（ADR-0056 §5）**：`loadDetails` 里两个子请求改 `async` 并发，剧集详情
3 个串行往返 → 2 个。本体请求仍必须先返回（`isSeries` 只有它能回答，否则电影白发两次）。

### 四次红检，两次把我自己的测试判为不合格

- **`manualRefreshKeeps...`（ADR-0055）**：删掉 `crossServerLookupRequested -> Loading` 分支后
  **测试仍全绿**。根因：`FindMatches` 用 `flowOf` 同一轮就提交 `Ready`，中间状态不可观察。
  新增 `GateFindMatches`（每次扇出各自一道闸）后该分支才真正被钉住。
- **`detailPayloadVersionMismatch...`（ADR-0056）**：删掉版本门后**仍全绿**。根因：装置写的
  `payload = "{}"` 两条路径都解不出来，`Miss` 与 `Corrupt` 无从区分。改成「**有效** payload +
  版本号 +1」后才成立。
- 另两次（缓存两级顺序、季/集并发）一次到位：前者反转顺序即红，后者退回串行即红。

并发那一例的装置刻意做成**互相等待**而非计时：串行实现会直接挂死超时，不存在「快慢阈值」。
（首版还踩了 `runTest` 虚拟时钟——测试调度器空闲即把虚拟时间推到超时点，连并发实现也判超时；
改为 `withContext(Dispatchers.Default)` 走真实时间。）

### 本轮**未做**的部分

1. **选轨 / 媒体信息栏仍等一次 `PlaybackInfo`**：文件固有属性可缓存（见上），但缓存键要带
   DeviceProfile 指纹，且 `EpisodeQualitySummary` 里 `delivery` 一项确实随 profile 变。已登记 follow-up。
2. **电影 / 单集的选轨没提前**：详情缓存命中时播放目标首帧即定、选轨随之提前一个往返；
   但**未命中**时仍等 `details()`。`commitCachedSummary` 明明已经知道电影/单集的目标就是自身
   （ADR-0053 的「摘要没有集列表」只对剧集成立）。已登记 follow-up。
3. **真机验收未做**：三项都改了详情页可见行为（尤其 ① 是用户可见的交互变更）。

## v1.242：收藏 / 聚合收藏 / 聚合历史三页 cache-first + 缓存补齐集归属（2026-08-25）

状态：**实现与自动化测试完成，真机验收待用户人工测试**（`:shared:feature:favorites` 32 例、
`:shared:feature:aggregate-history` 12 例、`:shared:feature:search` 20 例、`:shared:feature:library` 85 例、
`:shared:feature:details` 74 例全绿；`:shared:data` 247 例仅剩既有 flaky
`staleConsumersShareOneBackgroundRefreshPerCacheKey`（隔离跑通过）；
`:shared:data:verifySqlDelightMigration` 通过；`:shared:data` / `favorites` /
`aggregate-history` / `app-shell` 四个 `compileAndroidMain` 通过）。Stage 8 中变更，见 **ADR-0054**。

### 起点：三页的缺口各不相同

用户 2026-08-25 追加点名收藏页 / 聚合收藏页 / 聚合历史页。调研先厘清三者起点：

| 页面 | 首屏「先显示本地已有内容」 | 「刷新完成后更新页面」 |
|---|---|---|
| 收藏页 | ❌ 端点无缓存（ADR-0037 §2 直连透传） | ❌ |
| 聚合收藏页 | ❌ 同上 | ❌ |
| 聚合历史页 | ✅ **ADR-0052 已间接给到**（`watchHistory` 已是缓存端点） | ❌ 事件分支被显式忽略，注释还写着「实时端点」 |

### ⚠️ 调研中发现两处 ADR-0052（`42fa108b`）引入的在架缺陷，本轮一并修掉

两处都只在**第二次进入**（缓存已写）才显现——首次进入是 MISS 走网络，数据正确——
所以上一轮真机验收没抓到。

**缺陷 A：缓存丢掉集归属，继续观看卡说错标题、点错页。**
`CachedMediaItem` 缺 `series_id` / `series_title` / `season_number` / `episode_number`，
`CacheMappers.toDomain()` 让这四个字段落回 `null`。ADR-0052 之前无害（Episode 从不经缓存往返），之后：

- `watchHistoryTitle()`（`WatchHistoryCardDisplay.kt:93`）取 `seriesTitle` ⇒ 主标题显示**集标题**而非剧名
- `watchHistorySubtitle()`（`:97-98`）取季/集号 ⇒ 副标题退化成与主标题相同的一串
- `toWatchHistoryNavigation()`（`:76-78`）靠 `seriesRef` 决定跳转 ⇒ 点击目标指向**集自身**、
  `playbackTargetRef` 为 null，进的是「集型详情页」而不是「剧集页 + 续播定位」——正是用户说
  「按我的设计本身不存在」的那种页面

受影响三处渲染点：`LibraryScreen.kt:2363`、`LibraryBrowserScreen.kt:702`、`AggregateHistoryRoute.kt:528`。

**缺陷 B：聚合链路没有 `CachePolicy` 通道，刷新按钮刷不到东西。**
`AggregateContentUseCase` 的 `continueWatching()` / `continueWatchingPartition(server)` 都不接
`CachePolicy`，内部一律用默认 `Default`。`watchHistory` 变成 TTL=0 缓存端点后，`Default` 命中即
**立刻返回本地快照** ⇒ 聚合历史页的页级手动刷新（ADR-0043）、每分区刷新按钮
（`AggregateHistoryRoute.kt:448`，常态即可见）、脏标记重读三条路径全都拿缓存冒充刷新成功，
且脏位被无真值地清掉。`LibraryStateHolder` 当时**做对了**（`reloadWatchHistory` 显式传
`ForceRefresh` 并写明理由），只是聚合链路没有可传参的地方。

### 放行信号：收藏与 browse 的 Emby Fields 逐字相同

`CachedMediaItem` 的行按 `(server_id, user_id, media_id)` 在所有快照间共享，「谁最后写谁说话」。
核对后 `favorites`（`EmbyDatasource.kt:1484`）与 `browse`（`:1455`）的 Fields **逐字相同**
⇒ 收藏快照写行不会把 browse 填好的评分 / 分级 / 集数抹成 null。`isFavorite` 亦安全：它来自
`UserData.IsFavorite`，两端点都走用户作用域的 `/Users/{uid}/Items`，`UserData` 不是 Fields 门控字段。

### 改动

| 层 | 改动 |
|---|---|
| schema | `CachedMediaItem` 补集归属四列。与 `is_favorite`（ADR-0053）**相反**，这里 **NULL 是合法值**（非集条目本就没有），不判损坏；旧行靠 `watchHistory` 键 v1→**v2** 失效后重拉 |
| mapper | `toDomain` 补 `seriesRef` / `seriesTitle` / `seasonNumber` / `episodeNumber`，四者不参与损坏判定 |
| 仓储 | `favorites` 媒体路径接 `cachedLoad(kind = Favorites, maxAgeMs = **0**)`（与 watchHistory 同口径）；**演员路径仍直连**，但**必须尊重 `CacheOnly` 的零网络保证**（返回显式 `NotFound`） |
| domain | 新增 `CachedContentKind.Favorites` |
| use case | `AggregateContentUseCase` 四方法透传 `CachePolicy`，**无默认值**；一路传到 `libraries`（可见分类过滤的输入） |
| feature | 三个 Holder 接**四条路径四种策略**（下表）；`FavoritesStateHolder` 同批补请求归属 |
| UI | 三处进页面 spinner 加 `visibilityDelay = 150ms`（沿用 `LibraryBrowserScreen` 同名常量与同一数值，非新造阈值） |

**四条路径四种策略**：

| 路径 | 策略 | 理由 |
|---|---|---|
| 首屏 / 首次切页签 / 错误重试 | `Default` | cache-first，主诉前半句 |
| 手动刷新 / 分区刷新按钮 / 分区自动重试 | `ForceRefresh` | 否则拿缓存冒充刷新成功（违反 ADR-0043） |
| 脏标记重读（`onVisible` / 切到脏页签） | `ForceRefresh` | 脏位契约是「只有取得服务器真值才清」 |
| `CachedContentRefreshed` 静默重读 | `CacheOnly` | 零网络、不进 Loading、不置 `isRefreshing` |

**静默重读的四条收窄**：① 只重读当前可见页签 / 事件所属那一个分区；② 演员页签整条跳过；
③ 读失败或分区带 `Degraded` 即不提交、保留旧内容（ADR-0041 §4.5）；④ 保留用户当前的筛选选择。
收敛靠每（页签, 服务器）一个在途 job 的「已在重读中就不再启动」，
**不引入时间阈值 / 次数上限 / 节流**（AGENTS.md 禁止）。

### 为什么 TTL 取 0 而不是 12h

收藏集合的成员由用户在任意客户端增删。现有 SWR **在新鲜命中时根本不刷新**，12h TTL 会让
「刚在手机上取消收藏」在这一端最长半天不更正——那正是 ADR-0041 当初把收藏列为实时端点所要避免的。
**0 不是阈值**，是「不设新鲜窗口」，不引入任何可调时间常数。

### 同批补齐的欠账

`FavoritesStateHolder` 此前 5 个加载入口各自裸 `scope.launch { load() }`、**无请求归属**
（`.trellis/spec/frontend/request-ownership.md`）。本轮统一经 `startLoad()` / `startReload()`
自增 `loadGeneration` 并取消上一个 `loadJob`——与 ADR-0052 给 `LibraryStateHolder`、
ADR-0053 给 `DetailsStateHolder` 补的是同一范式。

另修正 `AggregateHistoryStateTest.TestDataChangeBus` 的 `extraBufferCapacity`（原为 0，
`tryEmit` 会在订阅者未就绪时静默丢事件，使任何依赖投递的用例假绿）——与 ADR-0052 轮次在
`LibraryStateHolderTest` 修的是同一处。

### 验证

见 ADR-0054 §Verification。三处红检确认被钉住：`seriesRef` 映射、`loadGeneration` 校验、
`Degraded` 不提交。另有一处**自捉**：`favoritePeoplePathStaysUncachedBecauseThereIsNoPersonTable`
写完先红了一次，暴露出「演员路径原本会无视 `CacheOnly` 照常联网」，随后修掉。

### 已知未覆盖

① 演员页签仍必转圈（`SearchResult.Person` 缓存表无表达）；② 首次进某台聚合服务器仍 MISS；
③ 搜索页 / 聚合搜索页未动；④ `watchHistory` 的 Fields 比 browse 少，会把共享行的评分 / 分级 / 集数
抹成 null（当前不构成假状态）；⑤ 三页的失败语义未动。均已登记 `docs/stage-follow-ups.md`。

⇒ 至此六个内容页都做到了「先显示本地已有内容，再在刷新完成后更新页面」，**未做的只剩搜索一线**。

## v1.241：媒体详情页首屏先画本地缓存摘要 + 条目级收藏标记入缓存（2026-08-25）

状态：**实现、自动化测试与真机验收均完成**（`:shared:data` 与 `:shared:feature:details`
desktop 全绿——详情模块 74 例含新增 11 例；`:shared:data:verifySqlDelightMigration` 通过
（`--rerun-tasks` 确认任务真的执行）；`:shared:data` / `:shared:feature:details` / `:shared:app-shell`
三个 `compileAndroidMain` 通过；**2026-08-25 用户人工测试确认通过**）。Stage 8 中变更，见 **ADR-0053**。

调研台账：`docs/fix-reports/stage-8-page-entry-loading-state-investigation.md` §八之六。

根因（承接用户主诉点名的第三个页面）：`DetailsStateHolder.load()` 的第一个 await 就是
`mediaRepo.details(ref)`，而 `details` 无缓存（`CachingMediaRepository.kt` 直连 datasource），
电影 1 个 HTTP、剧集 3 个串行 HTTP。在这之前页面只有 `DetailsUiState.Loading` ⇒ 一进详情页必然转圈。

**推翻了台账 §4 当初的判断**：「媒体详情页压根没有本地缓存可显示」不成立。`details` 端点确实仍不缓存，
但 `CachedMediaItem`（主键 `(server_id, user_id, media_id)`）里就有这个条目的**摘要行**——用户进详情页
的前一步几乎总是在某个已缓存列表里点了一张卡，那张卡的行就躺在这张表里。缺的只是**读入口**：
`selectByIds` 的唯一生产调用点必须先经查询快照拿 id 列表。

**关键放行信号**：ADR-0052 Context 2 记过「先画一部分、后补齐会让 `coverSeed` 变化并触发 480ms
全色板动画（缺陷 B-2 一族）」。这个陷阱**在详情页不成立**，两条独立理由：
① 详情页的场景种子来自**图片本身**（`DetailsRoute.kt` 的 `onCoverImageLoaded` → `CoverColorExtractor`），
不是数据；加载期间 `coverSeed` 为 null 时 app-shell 保留上一场景色作底（ADR-0031 v1.7），
取色只在图片加载完成时发生一次。
② 列表映射与详情映射**共用同一个** `toMediaImages`（`EmbyMediaMapper.kt:361`，调用点 `:104` / `:151`），
6 种图同条件同顺序，`fullSizeUrl` 不带尺寸参数；而 hero 与整窗毛玻璃都走 `detailsPageBackdropUrl`
= `Backdrop.fullSizeUrl ?: Thumbnail ?: Primary`（`DetailsScreen.kt:611-615`）⇒ 同一条目，摘要算出的
URL 与真详情**逐字节相同**，不换图、不重跑整窗 blur、不二次取色。

**为什么不走「路由带摘要」**（`stage-follow-ups.md` 曾并列登记的候选 (a)）：① App.kt 里 15 处调用点
全是 `onMediaClick = { ref -> … }`，(a) 要改 8 个 feature 模块的公开回调签名；② 摘要一旦进
`AppRoute.Details` 的 data class 就参与 `equals`/`hashCode`，同一条目从不同入口进入会裂成两个回退栈
条目与两个 holder。而两者换来的信息量相同（都只有摘要字段）。

改动：

| 层 | 改动 |
|---|---|
| schema | `CachedMediaItem` 补 `is_favorite INTEGER`（`CacheSchemaMaintenance.ensureCachedMediaItemFavoriteColumn`，探列 + `ALTER TABLE ADD COLUMN`，仅补列不删表） |
| mapper | `is_favorite` 为 NULL ⇒ 判该行损坏。收藏是 Boolean、**没有「无记录」态**，NULL 只能表示「本行早于该列」；且条目级读绕过查询快照，**递增缓存键管不到那种行** ⇒ 防线必须落在映射层 |
| 缓存键 | **不递增**（与 ADR-0052 §3 的做法不同，理由同上）。旧行第一次被读到即判损坏 → 回源 → 同主键改写带上 0/1，一次性自愈 |
| domain | 新增窄接口 `CachedMediaSummarySource.cachedSummary(ref)`：按主键直取、零网络、未命中或损坏返回 `NotFound` |
| 仓储 | `CachingMediaRepository` 实现该接口；Koin 两个 data module 各 `binds arrayOf(MediaRepository::class, CachedMediaSummarySource::class)`；fake 分支恒返回 `NotFound`（fake 背后确实没有 SQL 缓存） |
| feature | `load()` 在 `details()` 之前先 `commitCachedSummary()`；`DetailsUiState.Content` 加 `provenance`（`CachedSummary` / `Server`）；新增纯函数投影 `DetailsSummaryProjection` |
| UI | `PlaybackButtonState.resolving` + `PlayButton` 进行中指示；外部链接栏摘要态不渲染 |

**两处不得说假话的地方，显式建模**：剧集摘要态没有集列表 ⇒ 播放按钮置 `resolving`，
**不得复用 `playbackButtonState(null)`**（它返回「暂无可播放剧集」，对一部有集的剧集是假话）；
外部链接栏在 `links.isEmpty()` 时会显示「暂无外部链接」（`DetailsScreen.kt:2860`），
摘要态那是「已确认没有」的假陈述 ⇒ 整栏不渲染。其余区块（剧集 rail / 章节 / 季 / 演职人员 /
媒体信息）本来就「非空才渲染」或自带 Loading 相位，摘要态自然缺席、后到即补，**零改动零假状态**。

反过来，影片/单集的播放按钮、以及收藏与已看两个按钮在摘要态都能给**真值**（观看态 ADR-0052 已入缓存、
收藏位本轮补上）⇒ 摘要态即可点播、按钮态无弹入。

**顺带修掉一个潜在缺口**：缓存此前静默丢弃 `MediaItem.isFavorite`（表里没有这一位），
命中缓存后恒为 false。当前尚无受害消费者（唯一读点 `SearchRoute.kt:1764` 的 `favoriteOnly` 走不缓存的
搜索），但详情页 hero 的收藏按钮直接读它。

**同批补齐的欠账**：`DetailsStateHolder` 此前 4 个加载入口（init / retry / forceRefresh /
onVisible 携脏重读）各自裸 `scope.launch { load() }`，**零代号零 job 追踪**
（`.trellis/spec/frontend/request-ownership.md` §2）。本轮统一经 `startLoad()` 自增 `loadGeneration`
并取消上一个 `loadJob`，代号透传到每个提交点——与 v1.240 给 `LibraryStateHolder` 补的是同一范式。

测试：数据层 5 例（收藏 round-trip、NULL 判损坏、条目级读命中零网络、未命中 NotFound、损坏 NotFound）
+ 迁移 3 例（v8 fixture 补 `is_favorite` 不丢行、v7 fixture 一次补两批列、幂等）
+ holder 6 例（摘要先画后替换、剧集 resolving、影片即可点播、未命中停在 Loading、
回源失败保留摘要态、superseded 不覆盖新意图）+ 投影纯函数 5 例。
**红检**两处：注释掉 `if (generation != loadGeneration) return` 后只有 superseded 那例转红；
把映射改成 `is_favorite ?: 0L` 后只有 NULL 判损坏那例转红（另一例失败是既有 flaky
`staleConsumersShareOneBackgroundRefreshPerCacheKey`）。

全套 desktop 回归 777 例、4 例失败，**已用 `git stash` 在原始 HEAD 上逐一复现证明全为既有失败**：
`DanmakuHostStateTest.rolling_danmaku_entersOnDifferentTracks`、
`AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh`，
以及既有 flaky 的 `CachingMediaRepositoryTest.staleConsumers…` / `staleHitBackgroundRefreshInheritsParentTraceId`
（另有 `ResolveColorSchemeTest` 4 例为上一轮已证明的既有失败、本轮未重跑）。

已知未覆盖：① 无缓存条目（搜索结果 / 收藏页点进）仍走 Loading——真实情况，不伪造；
② 集型详情页 hero logo 会换一次图（详情请求带 `ParentLogoImageTag`、九处列表请求都不带），
不动取色也不动毛玻璃，按用户判断记为已知项；③ 收藏页 / 搜索页自身的进页面加载态未动；
④ 详情页失败语义只覆盖到「有摘要可保留」的情形。均已登记 `docs/stage-follow-ups.md`。

⇒ 用户主诉点名的三个页面（媒体库页 / 媒体库详情页 / 媒体详情页）至此全部做到
「先显示本地已有内容，再在刷新完成后更新页面」。

## v1.240：进页面加载态治理收尾——观看历史入缓存 + 媒体库页请求归属（2026-08-25）

状态：**实现、自动化测试与真机验收均完成**（`:shared:data` 235 例、`:shared:feature:library` 85 例、
`ui/foundation` 新增 `MediaPlaybackFilterTest` 2 例，desktop 全绿；`:shared:data:verifySqlDelightMigration`
通过；Android / desktop 编译通过；**2026-08-25 用户人工测试确认通过**）。Stage 8 中变更，见 **ADR-0052**。

调研台账：`docs/fix-reports/stage-8-page-entry-loading-state-investigation.md` §八之五。
提案：`docs/stages/changes/stage-8-page-entry-cache-first-first-paint.md`。

根因（承接 ④ Option 1 未覆盖的最后一条）：`LibraryStateHolder.load()` 的**第一个 await 是不缓存的
`watchHistory`**。因此即使 `libraries` 与全部 `browse` 分区都命中本地缓存，整页仍必须等一次网络往返
才离开 `Loading`。这是 cache-first 落地后**唯一还会让用户看到整页转圈**的路径。

为什么不能只挪继续观看行：`watchHistory` 下游挂着
`resolveAttribution → buildRecommendationDraft → 推荐轮播/hero → coverSeed → 场景主题种子`，
而推荐池的构成**取决于有没有继续观看数据**。先按「无继续观看」算一遍再重算 ⇒ 轮播跳变 ⇒ hero 换图 ⇒
`coverSeed` 变 ⇒ **480ms 全色板动画起跑**，正是本分支耗时最久才结案的缺陷 B-2 一族（ADR-0033 v1.8）。
⇒ 放弃「分片渲染」，改为让整条链的输入**同时可得**。

当前计划（已实现）：

- `CachedMediaItem` 补 4 个可空列承载 `WatchedState`（`watched_status` / `playback_position_ms` /
  `playback_duration_ms` / `last_played_epoch_ms`）。迁移沿用本仓既有手写维护
  （`PRAGMA table_info` 探列 + `ALTER TABLE ADD COLUMN`），**仅补列、不删表、不迁移业务值**。
  不变式：**四列全 null ⇔ `watchedState == null`**，保住「无观看记录」与「有记录但 Unwatched」的区分。
- `CacheMappers.toDomain` 改为**可空返回**：`watched_status` 非空但无法解析 ⇒ `CacheRead.Corrupt`，
  **不得默认成 `Unwatched`**（`network-retry-cache-governance.md` §3 明禁 default-to-false）。
- `watchHistory` 接 `cachedLoad`，`maxAgeMs = **0**`（永远重新校验）。0 不是阈值，是「不设新鲜窗口」——
  不引入任何可调时间常数。语义 = 命中即刻返回本地快照 + **无条件**后台刷新 + 成功后经
  `CachedContentRefreshed(WatchHistory)` 回传。
- `browse` cacheKey v7→**v8**、`latest` v10→**v11**（旧行无观看态数据，命中会让筛选继续错判）。
- `LibraryStateHolder` 静默重读改为把**每库 rail 与继续观看当作同一份快照一起读回、一起提交**
  （原「静默路径不碰 watchHistory」的收窄随之作废）；`LibraryBrowserStateHolder` 的「继续播放」页签
  映射到 `CachedContentKind.WatchHistory`。
- `LibraryStateHolder` 补 `loadJob` / `loadGeneration`（`.trellis/spec/frontend/request-ownership.md`）：
  该页此前有 4 个各自 `scope.launch` 的加载入口而**无请求归属**。新意图自增代号并取消上一个主加载 job，
  `load` 把代号透传到每个提交点；静默缓存重读与脏观看历史重读**不自增代号但校验代号**，
  被取代时不提交、且**不清脏**。

顺带修掉一个现存缺陷：`CacheMappers` 此前无条件写 `watchedState = null`，导致分区浏览页
「播放状态」筛选**只有首次（走网络）正确**，此后 12h 内命中缓存则所有条目都判为未观看
（筛「已观看」空列表、筛「未观看」全都在），静默错误、不抛异常。

文档决策：新增 **ADR-0052**（supersedes ADR-0041 §Context 中**仅关于观看历史**的「属实时端点」那一句；
收藏 / 详情 / 搜索不变）。导航 route、参数、目的地与 backstack 均未改动。

遗留：① **缓存未命中的那一步**若网络也失败，仍整页 `Error`、把已从缓存读到的其它分区一起丢掉
（命中缓存时后台刷新失败走 `launchBackgroundRefresh`、不触发 `fail()`，故本项范围已收窄为
「首次安装 / 缓存键升级失效 / 新增库」等无缓存场景；需「部分内容」状态形态，④ Phase 2）；
② 媒体详情页加载态仍未解决（实时端点、本地无缓存）；
③ `CacheMappers` 的 `type` / `kind` 两处仍在用 spec §7 明列为 Wrong 的
`runCatching{...}.getOrDefault(默认值)`，改它们会改变既有降级行为，需独立论证。
以上三条均已登记 `docs/stage-follow-ups.md`。

## v1.235：毛玻璃页面文本按对比度自适应（2026-08-21）

状态：**实现与自动化测试完成（`FrostedPageBackgroundTest` 13 用例，desktop 全绿）；Android / desktop 编译通过。真机 / 真实窗口目视验收未做，见下方遗留。Stage 8 中变更，见 ADR-0050。**

根因：媒体库 / 详情页在毛玻璃开启时不自绘页面底色（`LibraryScreen.kt` / `DetailsScreen.kt` 只在关闭时铺 `background`），
内容区背景由导航壳分层合成 —— 模糊背景图 + `background @ frostedContentScrimAlpha`（用户可调 0.1..0.95，默认 0.52）。
而两页全部可读性判定都写作 `MaterialTheme.colorScheme.background.luminance() < 0.5f`（详情页 11 处）或直接取 `onSurface`，
**从不看真正落在文本下方的那张模糊图**。于是亮色模式 + 暗背景图 + 低遮罩时，判定仍认为背景是亮的、继续用近黑字。
这是判定输入错误，不是缺少兜底。

当前计划：

- `ui/foundation` 新增 `theme/FrostedPageBackground.kt`：`FrostedPageBackground`（导航壳提供的合成上下文）+
  纯函数 `contrastRatio` / `readableColorOnBackground` / `frostedContentBackground` / `frostedOverlayBackground` +
  三个消费入口 `readableOnPageBackground` / `readableOnOverlayBackground` / `isPageBackgroundDark`。
- `ui/foundation` 新增 `image/FrostedBackdropSampler.kt`（expect + android/desktop actual）：背景图 **平均色** 采样，
  缩放到最长边 256px，与 `HeroImageLuminanceAnalyzer` 同口径。取平均色而非平均亮度——合成须逐通道在 sRGB 空间做。
- `YanamixNavigationScaffold` 在 `NavigationFrostedBackdrop` 内经 `onImageLoaded` 上报（url, image），采样后按导航壳
  真实绘制顺序逐层 `compositeOver` 得到内容区 / 浮层实际背景色，经 `LocalFrostedPageBackground` 下发。
- 变色规则：对比度达 WCAG 2.1 AA（4.5:1）不变色；未达则换纯黑 / 纯白中对比更高者，保留原 alpha。
- `YanamixHighlightableCard` 在 `color` 完全透明时对 `contentColor` 做同样校正，一处覆盖所有透明卡的继承色文本；
  底板不透明的卡（跨服务器海报卡等）不校正。`MediaPoster` / `ContinueWatchingCard` 的显式副标题色单独校正。
- 排除项：`surfaceVariant` / `surface` 实底容器内的文本、`primary` 类按钮与角标、弹窗 / 菜单 / BottomSheet、
  侧边栏与底部导航栏（已有自己的分档机制，且用户诉求限定「页面文本」）。

性能约束：`FrostedPageBackground` 以 `State` 持有两个动画量（背景图平均色 480ms、`frostedAlpha` 220ms），
三个消费入口一律经 `derivedStateOf` 求**阶跃**结果，逐帧只重算不通知；CompositionLocal 用 `compositionLocalOf`
（动态）而非 `staticCompositionLocalOf`。目的：不让「换背景图」变成整页逐帧重组——那正是 ADR-0033 v1.6 /
ADR-0031 v1.12 归档调查确认的乘法成本模式。

测试阶段修正：初版给变色规则加了一道「仅当替代色更优才替换」的守卫，依据是「默认 0.52 遮罩 + 纯黑图时主题近黑字
4.41 优于白字 3.90」。新增用例 `flipsEvenWhenNeitherPolarityReachesAaBecauseBlackAndWhiteBracketAnyPreferredColor`
抓出该守卫错误：那种情形的真正对手是**纯黑**（4.58）而非白字，仍优于近黑主题色。纯黑 / 纯白是相对亮度端点，
`max(白, 黑) >= preferred` 是可证不变式，故该守卫是不可达分支且会让「未达 AA 却不改进」成为可能，已删除。

媒体库推荐文本加大 + hero 阴影共享（第四轮追加，ADR-0050 v1.4）：用户要求媒体库顶部推荐的信息行与简介行
加大字号并加文本阴影、阴影实现参考详情页。做法是把详情页私有的 `rememberDetailsOverlayTextShadow`
上提到 `ui/foundation` 为 `pageOverlayTextShadow()`（而非复制一份——offset 0,1 / blurRadius 6 一旦分叉，
两页观感就会漂移），详情页三处调用点改用共享实现、私有副本删除；媒体库信息行与简介行
`bodySmall`(12sp/16sp) → `bodyMedium`(14sp/20sp) 并接入同一 halo。

halo 色继续经 `pageForegroundPairColor` 得出，因此与 `onHeroColor` 共用同一明暗结论与同一 300ms 缓动，
不会出现「白字配白 halo」互相抵消。

版面核算（未加高度守卫的依据）：简介固定三行，lineHeight 16sp→20sp 使该槽位由 48dp 增至 60dp，
内容列合计约 318dp；推荐区高度下限 `LibraryRecommendationAbsoluteMinHeight` 实为 480dp
（= 最小窗 480 − reserve + headroom，headroom = reserve 故相消），余量充足，且内容列在推荐区底部对齐、
向上生长，不会顶到 logo 槽位（logo 上限为 heroHeight 的 38%）。

前景变色缓动（第三轮追加，ADR-0050 v1.3）：用户反馈纯阶跃变色「过于生硬」，要求参考详情页顶部返回 / 刷新
按钮的过渡动画。该按钮 tint 早就是 `animateColorAsState(tween(300, FastOutSlowInEasing))`，说明 v1.0 里
「阶跃以免文字穿过中灰、那一刻对比度最低」的顾虑是未经观感验证的理论推断，其代价小于阶跃的突兀感，故推翻。

落法：新增 `PageForegroundTransitionMillis = 300`，`PageBackTopBar` 的 `buttonTint` 改读该常量——
「按钮与页面文本同一变色节奏」由代码保证而非注释约定。缓动分两类以免引入新滞后：
中性黑白前景与深 / 浅成对色两端都是常量，直接对结果色 `animateColorAsState`
（`neutralPageForegroundColor` / `pageForegroundPairColor`）；而 `readableOnPageBackground` 的 `preferred`
是随场景动态主题 480ms 全色板动画逐帧变化的主题色，整体套一层 300ms 跟随动画会让文本明显滞后于同页其它元素，
故只对「校正引入的差量」用 0→1 进度插值（`animateForegroundCorrection`），稳态返回精确端点、主题动画直通。

刻意不缓动：明 / 暗 logo **素材变体**（换图无法插值）与媒体库推荐图**预热侧**判据（必须与渲染侧逐帧一致，
否则预热的不是渲染要用的那张），二者继续用原始布尔；顶部按钮的 `useLightButtons: Boolean?` 协议同理保持二值，
缓动由其下游 `buttonTint` 承担。

详情页顶部按钮（追加评估两轮，ADR-0050 v1.1 → v1.2）：

第一轮（v1.1）结论「不并入」**只对 hero 原图上的分支成立**，已被第二轮部分推翻 / Superseded。
第二轮（v1.2）由用户指出「hero 滚走后按钮与页面文本同处一个背景，理应同色」——复核确认 v1.1 只统一了
判定**输入**（都看真实背景）、没统一判定**规则**：按钮走 `luminance() < 0.5f`、页面文本走 WCAG 对比度门控。
两套阈值在中间调必然分歧：亮色主题 + 默认 0.52 遮罩 + 暗背景图，合成亮度 ≈0.22 → 亮度阈值判「深背景 → 白按钮」
（白字 3.9），对比度判据正确保持黑字（5.4），于是同背景上按钮白、分区标题黑，且白的更难读。

修法是把规则收敛成一套并删掉另一套：新增 `neutralForegroundIsLight(themePrefersLight, background)`
（与 `readableColorOnBackground` 共用判据的二值版）+ `isNeutralPageForegroundLight()`，
**删除** `isPageBackgroundDark()`（不留着不用——两个语义近似入口只是等下一次挑错那个）。
统一改用该规则的点：顶部按钮滚出 hero 后的分支、明 / 暗 logo 素材变体（含媒体库预热侧，两侧不同判据会导致
预热的不是渲染要用的那张）、推荐区指示器圆点与 `onHeroColor`、文本阴影 halo（取前景反色，若各判一次会出现
「白字配白 halo」互相抵消）、深 / 浅成对错误红。`detailsNeutralForeground` 改为直接由布尔驱动，
不再外套 `readableOnPageBackground`——否则主文本与 0.85 alpha 的次要文本各判一次，可能落到相反极性。

仅保留 hero 原图上的局部采样判据（`HeroImageLuminanceAnalyzer.analyzeTopRegion`）：按钮压在 hero 原图顶部区域，
hero 画在内容区遮罩**之上**、底边淡出只影响底部，故该位置既无遮罩也无模糊，整页合成模型不成立；
hero 与背景层虽同 URL，但顶部 25% 局部采样严格优于整张图平均（整体偏暗而顶部有亮天空的横图，
整页平均会判暗、给白按钮、白图标压亮天空不可读）。

不变式由测试锁定：`FrostedPageBackgroundTest.neutralForegroundIsLightAgreesWithReadableColor` 遍历
遮罩全区间 × 7 种背景图 × 明暗主题，断言二值版与颜色版结论恒等；
`DetailsTopButtonThemeTest.pageForegroundBranchMirrorsPageTextExactly` 断言滚出 hero 后按钮结论 == 页面文本结论。

另修：hero 原图判不出来时（非内容态、图未就绪）原一律回退主题默认 `onSurface`，而此时 hero 区透出的正是
毛玻璃合成背景（app-shell 的 `onPageBackdropChange` 忽略 null，加载中保留上一图源），改为毛玻璃生效时按真实背景、
否则保留 `null`；顺带更正 `DetailsScreen` 一处与该 null 处理不符的旧注释。判据抽为纯函数
`detailsTopButtonUseLightButtons`，`DetailsTopButtonThemeTest` 共 7 用例。

（以下为第一轮原始记录，保留备查）：**不并入**本机制。按钮压在 hero 原图顶部区域，
那里既无内容区遮罩（hero 画在遮罩之上）也无模糊（模糊只在导航壳背景层），本机制的「整页模糊平均色 + 遮罩」
合成模型在该位置不成立；hero 与背景层虽用同一 URL，但「顶部区域局部采样」严格优于「整张图平均」——
整体偏暗而顶部有亮天空的横图，整页平均会判暗、给白按钮、白图标压亮天空不可读。
但评估暴露并修掉两处同属本轮缺陷类的判定输入错误：①按钮滚出 hero 区后原取主题 `background`，改 `isPageBackgroundDark()`；
②hero 原图判不出来时（非内容态、图未加载完）原一律回退主题默认 `onSurface`，而此时 hero 区透出的正是毛玻璃合成背景
（app-shell 的 `onPageBackdropChange` 忽略 null，加载中保留上一图源），改为毛玻璃生效时按真实背景、否则保留 `null`。
顺带更正了 `DetailsScreen` 一处与该 null 处理不符的旧注释。判据抽为纯函数 `detailsTopButtonUseLightButtons`，
新增 `DetailsTopButtonThemeTest` 6 用例。

遗留（未纳入本轮）：侧边栏 / 底部导航栏 / 竖屏抽屉的同类判定、整页单一平均色的分区近似复查，均已记入
`docs/stage-follow-ups.md` 待分配阶段。真机 / 真实窗口目视验收（四种主题 × 遮罩上下限 × 亮暗背景图）未做。

文档决策：新增 ADR-0050；ADR-0031 追加 v1.13 记录可读性判定输入的收窄。导航 route、参数、目的地与 backstack
未改变，故未修改导航地图。

## v1.234：顶层 tab fade 与全色板动画错峰（2026-08-19）

状态：**实现、自动化/真实窗口复测与用户真实 Desktop 体验验收完成；Stage 8 中变更。Android 仅编译通过，不外推性能结论。**

Windows Desktop 归档性能调查通过两轮真实窗口四组合、两轮单变量探针与 JFR 确认：480ms 全 `ColorScheme` 逐帧 CompositionLocal 更新与 300ms 顶层 tab fade 的来源页/目标页双 live 树形成稳定乘法成本；单独把 48dp blur 改为 0 的改善较小且不稳定。

当前计划：

- app-shell 显式持有同一个 `Transition<NavTab?>`，同时驱动顶层 `AnimatedContent` 与主题目标门控。
- transition running 时冻结已提交主题解析目标；真正 idle、来源页退出后，只提交当时最新 scene target，中间目标不补播。
- `animateColorSchemeAsState` 保持无条件调用；300ms fade、480ms 全字段主题动画、毛玻璃和功能开关不变。
- 门控只覆盖平级 tab fade；同 tab 推荐图/详情封面换色、NavDisplay push/pop、sceneSeed 加载态/失败保留规则不变。
- 按 test-first 覆盖离开、切回、快速连续 tab、运行期目标再次变化、同 tab 更新和最终目标不丢失；修复后复建真实窗口四组合，仅用跨独立进程相对排序验收。

文档决策：ADR-0033 §5 旧“过渡期立即采用目标页 seed”规则标记 Superseded，替换为 v1.6 的真实 Transition idle 提交策略；ADR-0031 v1.12 明确 sceneSeed 生命周期不变，仅延迟全色板动画目标提交。导航 route、参数、目的地与 backstack 未改变，故无需修改导航地图。原功能分支使用 v1.228；合并 dev 时因 v1.228-v1.233 已占用而顺延为 v1.234，不改变功能语义。

## v1.233：本地图标类型改由调用点给稳定 key，一批图标归为一棵日志树（2026-08-19）

状态：**实现完成并实机验证；Stage 8 小变更（新增可选参数 + 三处调用点 + 展示层映射）；见 ADR-0048 决策 26。**

用户看截图提问：那几条没有服务器归属的日志是不是 logo 加载，如果是，为什么类型是一串无意义字符。

答：是侧边栏**服务器图标**。图标包落盘文件名就是 `stableHash(remoteUrl)` 的十六进制（`RealIconPackRepository.kt:286`，无扩展名无图标名），而 `imageLogKindOf` 对本地文件回退「取末段路径」，于是类型成了 `773a40051c2639c2`。连带两个问题：类型逐文件不同 → 8 个图标裂成 8 棵各含 1 条的树（决策 9 消灭的「一屏同名节点」的镜像版：不同名但都无意义）；走 `Public` 故无 serverId、没有服务器 chip。

用户裁定：**图标不需要服务器归属，但同一批图标必须归为同一棵树。** 故本轮只解决类型与归组，不给 `Public` 补服务器维度（follow-up 里那条随之取消）。

实现：`AsyncMediaImage` 新增可选 `logKind`（稳定 key），`buildYanamixImageRequest` 用 `logKind ?: imageLogKindOf(url)`——其余 27 处调用点零改动、Emby 图片行为不变。取值 `ImageLogScope.KindServerIcon = "icon.server"`（`ServerLogo` + 服务器管理页卡片背景图）与 `KindIconPack = "icon.pack"`（图标管理页网格），两者分开因用途不同。不在 `imageLogKindOf` 里认路径：那要求它识别 `icon-pack-<hash>/<generation>/<filehash>` 这种内部布局，把类型推断耦合到图标缓存目录结构上，而调用点手里本来就有确切语义。稳定 key 而非直接写文案：文案由新增 `imageLogKindLabel` 在展示侧解析（AGENTS i18n 前提），未知 key 原样返回，`Images/Primary` 不做映射。

实机验证（插桩运行，图标日志 190 条）：`image-load:Library::icon.server::b1` ×8（侧边栏，**8 棵树 → 1 棵**）、`image-load:IconManagement::icon.pack:IconManagement#8:b10` ×180（此前会是 180 棵树）、`image-load:ServerManagement::icon.server:ServerManagement#5:b9` ×2。**含 16 位哈希类型的图片日志归零。** 插桩按备份逐字节还原（`diff` 确认）。

测试：`ImageLogScopeTest` 11 项通过，新增 4 项（URL 派生确实逐文件不同——把被修缺陷本身钉成断言、两个 key 互不相同、有本地化文案、Emby 类型与未知 key 原样透传）。变异确认：删掉 `imageLogKindLabel` 两条映射 → `iconKindKeysAreLocalizedForDisplay` 变红，恢复后 11/11。desktop 与 Android 编译通过。既有失败：`ResolveColorSchemeTest` 4 项、`AppNavigationStateTest` 1 项（均已在原始 HEAD 复现确认）；`CachingMediaRepositoryTest.staleConsumersShareOneBackgroundRefreshPerCacheKey` 全套上下文失败一次、单独复跑通过——正是 ADR-0048「附带修复」小节点名记录的那个时机型 flaky。

**本轮刻意未动**：侧边栏图标的页面归属仍是壳层兜底（`currentRoute`），故上表显示为 `Library`（当时正在媒体库页），切到搜索页会标成 `Search`。侧边栏不属于任何页面，取当前路由本就不准确；用户未要求，已记 follow-ups。

## v1.232：修根因——服务器 URL 归属判定改按归一化 origin 比较（2026-08-19）

状态：**实现完成并实机验证；Stage 8 中变更（修 `ServerTokenResolver` 既有缺陷，连带恢复图片认证与缓存身份）；见 ADR-0048 决策 25。**

用户第二次驳回：「图片加载仍然没有按最开始的需求显示服务器 chip」。

**方法论错误先记下**：前两轮我都在推理链路是否接通、没看真实数据。本轮改为实机插桩（临时给桌面控制台加 extras 与 traceId 输出，并在 `App.kt` 解析器三分支各打探针），一次运行即定性：`PROBE-AUTH: 0` / `PROBE-PUBLIC: 269`，9620 条图片日志含 `server.name` 的为 0。链路没问题，**输入一直是 null**。

根因：服务器记录的 baseUrl 是用户输入原样（`normalizeServerUrl` 只 trim + 去尾斜杠），实测该用户 10 台全部存成 `https://host:443`；而请求 URL 经 Ktor `URLBuilder` 序列化省略默认端口。`belongsTo` 是纯字符串前缀匹配，故每台都匹配失败、一律判为公开内容。

这个既有缺陷远不止影响日志，三处同时静默失效：①图片请求从不带 `X-Emby-Token`（`tokenForUrl` 同一匹配，只因这些 Emby 图片端点不要求认证才没暴露）；②图片缓存身份退化为公开形态，ADR-0045 的按服务器+用户隔离从未生效；③图片日志拿不到服务器名。

修法（用户在三方案中选定「修根因」）：新增 `urlOwnershipPrefix(raw)`，用 Ktor `Url` 解析后取 `scheme://host[:非默认端口][/path]`（小写 scheme/host、去 query/fragment、去尾斜杠），`belongsTo` 比较归一化结果；最长匹配也改按归一化长度比（用原始串长度会让「多写默认端口」的记录凭空胜出，在同主机不同子路径部署时判错归属）。无 scheme 返回 null 不猜——猜错会把 token 交给错误的服务器。非默认端口仍参与区分。

被否决：①只在日志链路另做端口宽容匹配（chip 能出来但认证与缓存缺陷原样保留，且多一套平行匹配逻辑）；②改写入端归一化 baseUrl（需数据迁移，且服务器 id 由 URL 派生，影响面更大）。

**用户已知悉并接受的代价**：图片缓存 key 从公开形态变为认证形态，图片重下一次（实机已观察到修复后首轮 `image.dataSource=NETWORK`）。

实机验证：修复后同样插桩运行，226 条图片日志中 **200 条带 `server.name=nyamedia`**，traceId 为 `image-load:Library:nyamedia:Images/Primary:Library#1:b11`——页面/服务器/类型/访问令牌/批次五项全到位。剩 26 条无服务器名的是本地图标（`Public` 源，决策 23 已记录的不覆盖范围）。两次插桩均按备份逐字节还原（`diff` 确认）。

测试：`ServerTokenResolverTest` 11 项全通过，新增 5 项（存储端带显式默认端口仍认领无端口请求——直接复刻实机缺陷、请求端带端口仍匹配、http 的 80 同样归一、非默认端口仍区分、相似主机名不被认领）。变异确认：`belongsTo` 退回字符串前缀匹配 → 前三项变红（11 tests, 3 failed），恢复后 11/11。desktop 与 Android 编译通过；app-shell 17 项图片日志测试、log-viewer 31 项无回归。既有失败仍为 `ResolveColorSchemeTest` 4 项与 `AppNavigationStateTest` 1 项（均已在原始 HEAD 复现确认）。

## v1.231：图片日志树的新建时机——访问令牌 + 在途计数与空闲间隔（2026-08-19）

状态：**实现完成；Stage 8 中变更（新增 CompositionLocal 契约 + 拦截器新增有状态批次跟踪 + 新增时间阈值）；见 ADR-0048 决策 24。**

用户驳回 v1.230：「你的修改将导致后续所有的同类图片请求全部放到一个日志树中，且仍然没有按照服务器+图片类型增加新日志树，同时还没有考虑到新建日志树的时机」。

复核确认三句话是同一个根因：**分组键是纯身份函数、不含时间成分**。`(页面, 服务器, 类型)` 在整个运行期内是同一字符串，离开页面再回来生成的键完全相同 → 新一批图片追加进上次那个节点。v1.230 只是把一个永久节点切成 N 个永久节点。后果比「混在一起」严重：`buildOperationNode` 用 `entries.minOf { timestamp }` 排序、顶层按时间倒序，故图片节点被永久钉在首次出现的时刻、不断下沉，新请求进了一个沉到列表底部的旧节点——在 v1.228 的实时追加视图里等于看不见。顺带纠正一处从未成立的注释：拦截器与 `LocalImagePageScope` 都写着「离开页面即产生新 traceId，旧节点自然封口」，键里没有任何随离开而变的东西；v1.230 沿用了它却没验证。

实现要点（用户从三方案中选定「两者结合」）：

- **访问令牌 = 硬边界**：新增 `LocalImagePageVisit` + `nextImagePageVisitToken(pageScope)`（如 `Library#7`），由 app-shell 在 `entryProvider` 里按条目 `remember` 一次，随条目重建而变 → 离开后立刻回来也开新树，不必等间隔。与 `LocalImagePageScope` 分开而非合并：后者是展示用值（经 `logPageLabel` 映射）也是 `LogEntry.pageScope` 取值，混入访问序号会让展示层看到 `Library#7` 这种内部标识。用递增序号而非 identity hash，排查时能看出「第几次进这一页」。
- **在途计数 + 空闲间隔 = 软边界**：新增 `ImageLogBatchTracker`。只要该组有请求在途就绝不开新批；全部完成后静默超过间隔则下一个请求开新批。traceId = `image-load:<分组身份>:b<批次号>`。**在途计数是主力**——单看时间戳做不到的是：一张大图可能下载数秒（远超间隔），只按「距上次活动多久」判断会把它完成后紧接着的请求误判为新一波，同一次加载被拦腰切成两棵树。
- **批次号全局单调**，不是每组各自计数：使「清掉已空闲的组」完全安全（每组从 0 计数会在清理后与自己早先的 0 号批次撞键、合回一棵树），也因此 `states` 不需要任何人为条数上限。
- **`endRequest` 放在 `finally`**：取消在图片链路上高频，不释放在途计数会让该组计数永远回不到 0、此后再也不开新批，精确退化回原缺陷。另有 `if (inFlight > 0)` 守卫防止多余释放把计数压成负数。

**新增阈值 `DefaultIdleGapMs = 1_000L`**：触发条件为某分组全部完成后静默超 1 秒。依据一——一波加载是亚秒级并发涌入（ADR-0049 已实测记录「上百条日志在数百毫秒内涌入」）；依据二——本阈值只管「全部完成后再等多久算新一波」，波内切分已由在途计数挡住，故取值不敏感。影响范围仅日志分组粒度：不丢日志、不截断、不让任何请求失败、不改变图片加载行为。做成构造参数（测试注入固定时钟与自定义间隔），非埋在函数体里的字面量。

已知取舍：长驻页面内持续滚动，若中间有超 1 秒的全空闲间隙就会切批——这是所选方案的预期行为，好处是每批排序时间贴近实际发生时刻、新批会浮到顶部看得见；traceId 键形变更使已展开状态复位一次；侧边栏图标与服务器管理页卡片无路由条目、无访问令牌，只靠空闲间隔分批。

验证：app-shell 新增 17 项全部通过（`ImageLogGroupingTest` 9 + `ImageLogBatchTrackerTest` 8）。**四次变异各恰好命中一个用例**：traceId 去掉批次号 → `traceIdSeparatesBatchesOfTheSameGroup` 红；`isIdle` 去掉 `inFlight == 0` → `longRunningRequestDoesNotFalselySplitTheBatch` 红；分组键去掉访问令牌 → `differentVisitsToTheSamePageSplitIntoDifferentGroups` 红；`endRequest` 去掉 `inFlight > 0` 守卫 → `unbalancedReleaseDoesNotDriveInFlightNegative` 红；四处均已恢复复跑通过。desktop 与 Android 目标编译通过；log-viewer 31/31。**既有失败**：`AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh`（已 stash 到原始 HEAD 复跑确认，同样 17 tests / 1 failed）。**新观察到一例 flaky**：`CachingMediaRepositoryTest.staleHitBackgroundRefreshInheritsParentTrace` 在全套上下文中失败一次、单独复跑通过，且本会话早前同一套改动下 `shared:data` 曾 192/0——属 ADR-0048「附带修复」小节已记录的那一族（真实 `refreshScope` + `delay(500)` 赌时机），非本次引入。实机聚合页与「离开再回来是否确实新开一棵树」的目视核对未做。

## v1.230：图片日志按服务器拆分日志树（2026-08-19）

状态：**实现完成；Stage 8 中变更（跨 3 模块的日志归组维度变更 + `ImageSourceResolution.Ready` 契约新增字段）；见 ADR-0048 决策 23。**

用户报告：「目前图片请求是按请求的图片类型拆分日志树显示的，没有办法继续区分服务器拆分日志树吗，调研」。

调研结论：能做，且日志查看器零改动。图片节点 traceId 原为 `"image-load:$page:$kind"`，Coil extras 也只写页面与类型——服务器身份完全没进日志通道。聚合历史/搜索/收藏是单个 `LazyColumn` 内按服务器分段渲染，详情页跨服横幅亦然，故 N 台服务器的同类型海报塌进同一个 `Images/Primary` 节点，其「缓存 N · 网络 M」是混合值，答不了「哪台在重下」。

实现要点（方案 A，用户从三个方案中选定）：

- **服务器进分组键**：`imageLogGroupTraceId(page, serverName, kind)`。**必须与写标签同时做**——`buildOperationNode` 取服务器名用「组内首个非空」，只写 extras 不归组会让混服节点随机挑一台的名字挂上去，那是个看起来精确、实际错误的标签，比不显示更糟。空服务器段保留分隔符，否则「无服务器 + 类型 X」会与「服务器名为 X + 空类型」撞键。
- **显示名零新增 I/O**：名字本就在 `ServerTokenResolver` 每次都要完整解析的 `emby.servers` JSON 里，只是私有 `ServerRecordDto` 未声明 `name`、被 `ignoreUnknownKeys` 丢掉。补字段即可。否决了复用业务日志的 `readStoredSession`（单次 2 次 IO 调度 + 互斥锁 + 全量 JSON 解析 + 一次 OS 凭据库调用，Windows 上是 JNA `CredReadW` 且无记忆化，一屏几百张图不可行），也否决了「只传 serverId、展示层映射」（log-viewer 拿不到服务器仓库）。
- **名字挂 `ImageSourceResolution.Ready` 而非 `ImageSourceIdentity.Authenticated`**：后者是 `remember(identity)` / `key(identity)` 的 key，塞进去会让改名重建全部在途请求——决策 12 记过的坑。`Ready` 本身不进 remember key（只有 `ready.httpHeaders` 进）。该字段不进缓存 key、不发往网络。
- **查看器零改动**：图片日志写业务日志同一个键 `EXTRA_SERVER_NAME`，服务器名自动冒泡，v1.229 刚加的 `secondary` chip 直接对图片节点生效。

改动文件：`ServerTokenResolver.kt`（DTO 补 `name`、`ServerImageAuth` 补 `serverName`）、`ImageRequestIdentity.kt`（`Ready.logServerName`）、`ImageLogScope.kt`（`ServerNameKey` + 读取函数）、`AsyncMediaImage.kt`（`buildYanamixImageRequest` 新参 + 调用点）、`ImagePreloadExecutor.kt`（调用点）、`App.kt`（resolver 填名）、`ImageLoadLoggingInterceptor.kt`（归组 + extras）。

不覆盖的范围（如实记录）：侧边栏服务器图标与服务器管理页卡片走 `ImageSourceIdentity.Public`（本地图标/内置矢量），从来没有 serverId，仍是一个不带服务器的节点；未登录服务器无名字（取名依赖 token 存在）；节点数变为 page × kind × server（非聚合页不变）；traceId 键形变更使已展开状态复位一次。

验证：新增 9 项测试全部通过——`ImageLogGroupingTest`（6）、`ServerTokenResolverTest` 新增 2、`ImageLogScopeTest` 新增 1（三个 `Extras.Key` 实例互不相同：Coil 按 Key 实例身份取值，误用同一实例会让归组静默塌成两维而编译运行都不报错）。**变异确认**：分组键改回不含服务器 → 2 项变红；`displayName()` 恒返回 null → 1 项变红；两处均已恢复复跑通过。`imageLogGroupTraceId` / `imageLogGroupingExtras` 由私有 companion 提升为顶层 `internal` 作测试缝（沿用 `resolveEmbyTokenToAppend` 既有做法）——构造整套 Coil `Interceptor.Chain` 假件才能间接触达，代价与脆性都远高。四个受影响模块 `--rerun-tasks` 编译通过。**既有失败**（已 stash 到原始 HEAD 复跑逐一确认与本次无关）：`ResolveColorSchemeTest` 4 项、`AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh` 1 项。实机聚合页目视核对未做。

附带：ADR-0048 修正上一轮编辑误删的 `## 未纳入本轮` 小节标题（其三条内容曾被并入决策 22 正文）。

## v1.229：日志的服务器名改为 chip 标签，并补给散日志行（2026-08-18）

状态：**实现完成；Stage 8 小变更（仅日志查看器渲染层）；修订 ADR-0048 决策 8，见该 ADR 决策 22。**

用户要求：「将日志对应的服务器作为一个 chip 标签」。

实现要点：

- **操作节点折叠态**：服务器名从无底弱化文字（`SubtleLabel`）升为带底 chip（`TintedChip`），色位取 `secondary`——本行唯一未被占用的主色位（`primary` 归页面/域与缓存回源，`tertiary` 归缓存命中与图片全命中，状态码用自有绿/橙/error）。不与页面 chip 同用 `primary`：两个相邻同色 chip 会糊成一片、看不出是两类信息，那等于没做这次修改。ADR-0048 背景第 3 条记录过一次撞色事故（请求 chip 与服务器名同为 `secondaryContainer`），故色位分配已在 ADR 决策 22 列表明确记下。
- **排列顺序**：调整为「归属类 chip（页面 → 服务器）→ 结果判读类 chip（缓存 → 状态码 → 图片来源）→ 弱化文字（图片类型）→ 条数」，一行读下来即「谁在哪台服务器上做什么、结果如何」。`FlowRow` 不变（非图片节点现最多 5 个标签，窄屏仍需折行）。
- **散日志素行补上服务器名 chip**（本轮唯一的行为新增）：决策 19d 给散日志补回首位归属 chip 时漏了服务器名，它此前只在操作节点渲染。同一契约在两级节点不一致会让「同一条日志在树里有服务器名、平铺时没有」看起来像丢数据。散日志无父节点可冒泡，取本条自身 `extras[EXTRA_SERVER_NAME]`；实际命中率低（带服务器名的业务日志几乎都经 `TracingMediaDatasource` 包裹、有 traceId），但契约一致性不按命中率打折。
- **无服务器名时不显示占位**：连接/认证类操作在会话建立前本就没有服务器名（两处写入点均为 `session.serverInfo?.serverName` 可空取值），编一个「未知服务器」会让用户以为存在这么一台服务器。

数据侧零改动——`serverName` 早已由 `buildOperationNode` 从 `extras[EXTRA_SERVER_NAME]` 冒泡进节点模型，本轮只改渲染。

验证：新增 `LogViewerServerChipDesktopTest`（2 项）通过，只覆盖散日志那一侧——那是唯一在语义树上可观察的新增行为；操作节点侧是「无底文字 → 带底 chip」，文本不变、语义节点无差异，为它写文本断言会是新旧实现都通过的空测，故不写（这一判断本身沿用 v1.228 那轮变异测试的教训）。已变异确认新增测试能判别：注掉散日志的 chip 渲染后 `standaloneRowShowsServerName` 失败（2 tests completed, 1 failed），恢复后 2/2 通过。`:shared:feature:log-viewer:desktopTest` 全套 31/31（`BuildLogTreeTest` 22 + `LogViewerLiveTailTest` 5 + `LogViewerTopStickDesktopTest` 2 + 本轮 2），`--rerun-tasks`。配色对比与窄屏折行观感需人工目视，未核对。

## v1.228：日志查看器弹出独立窗口 + 日志实时追加（2026-08-18）

状态：**实现完成；Stage 8 中变更（新增窗口承载 + 触及 `LogStorage` 契约）；见 ADR-0049。**

用户要求：桌面端日志查看器可弹出独立窗口，使应用运行时能实时查看日志；点击后页面变为新窗口，之后在设置页点日志查看器时若未收回则把焦点转移到该窗口，而不是再开一个；仅桌面支持弹出，移动设备与 TV 不显示该功能。窗口行为：默认置顶（窗口内可开关）、记住尺寸与位置、随主窗口关闭一同关闭、单实例重复点击聚焦已有窗口。

实现要点：

- **数据侧**：`LogStorage` 新增 `changes: Flow<Unit>` 变更信号；`InMemoryLogStorage` 用 `replay=1`（构造时预置一条，使**订阅即得一次**，消除「先读后订阅」的丢信号窗口）+ `DROP_OLDEST` + `tryEmit`（写日志路径永不阻塞、不丢条目）。`LogViewerStateHolder` 的 2 秒轮询（原 `AUTO_REFRESH_INTERVAL_MS`）改为订阅该信号 + 150ms 合并窗口（`REFRESH_COALESCE_WINDOW_MS`）——延迟上限由 2000ms 降到 150ms，并消除「无新日志也每 2 秒重读 2000 条 + 重建整棵树」的常态开销。配套把「读取 + 建树」经新增私有 `readContent()` 统一挪到 `Dispatchers.Default`（可注入以便测试）：重建频率上限被抬高约 13 倍，留在 EDT 会把「置顶看日志 + 操作主窗口」做成主窗口掉帧。非 Content 态改走 `load()`，避免一次早期加载失败把长生命周期 Holder 永久钉在错误页。
- **贴顶跟随**：新日志插入列表**头部**，而 `LazyColumn` 以 key 锚定「当前首个可见项」，插入会把它往下推、视口相对旧项不动 → 列表自己往下滚、新日志被顶到视口上方（实测压根不进入组合、完全看不见），与「实时追加」正相反。改为 `rememberLazyListState()` + 顶端节点 key 变化时按 `followTop` 决定是否 `scrollToItem(0)`。`followTop` **只在用户滚动停下时**判定（`isScrollInProgress` 转 false 的时刻），不能直接读当前 `firstVisibleItemIndex`——插入会先把它从 0 顶到 1，effect 跑到时已读不出「原本贴顶」（这正是第一版实现的失败原因，被测试抓出）。用户向下翻历史时不打断他；列表项 key 提取为顶层 `logNodeKey` 使贴顶判定与列表同口径。
- **契约**：`shared/app-shell/.../DetachedLogWindow.kt` 新增 `DetachedWindowRenderer` / `DetachedWindowSpec`。状态（是否弹出、置顶、聚焦请求计数）留在 app-shell、平台侧为纯渲染器 → 单实例天然成立，平台无需维护窗口注册表。`DetachedWindowSpec` 为 `data class` 且调用点 `remember`，否则渲染器永不可跳过、第二窗口整棵树跟着主题动画每帧重建。
- **平台**：`app/desktop/.../window/DesktopDetachedWindow.kt` 承载第二个 `Window`（用 Compose `alwaysOnTop` 参数，无需 JNA；保留系统标题栏，工具窗口无须接管 WindowProc）。`DesktopWindowGeometryStore` 泛化为按 key 前缀分区（主窗口沿用无前缀历史键名保持配置兼容），日志窗口另存位置；尺寸+位置合并为单次 `saveGeometry`/`loadGeometry`，落盘走独立进程级 `Dispatchers.IO` + `NonCancellable`（不占 EDT、不随关窗被取消），并补 `DisposableEffect.onDispose` 落盘——`exitApplication` 与「收回」都不经过 `onCloseRequest`。
- **页面**：`shared/feature/log-viewer/.../DetachedLogViewerContent.kt` 复用同一 `LogViewerScreen` + `LogViewerTrailingActions`，外壳换为标题行 + 置顶图钉。feature 层不接触任何 desktop window API（ADR-0020）。
- **交互**：主窗口日志页顶栏首位新增「弹出为独立窗口」按钮（`onDetachToWindow` 为 null 时整体隐藏 → 移动/TV 不显示）；弹出时先 `holder.setVisible(false)` 再 `nav.goBack()`（否则那个 `LaunchedEffect(currentRoute)` 随条目出栈被取消、`_visible` 留在 true，与 `disposeEntry` 的 400ms 延迟叠加成两个 Holder 同时订阅刷新）；已弹出时设置页入口自增 `focusRequest` 置前该窗口；关窗即收回。
- **独立 Holder**：弹出后主窗口条目已出栈，故独立窗口自建 Holder，**惰性创建**（仅真正弹出过才建，其 init 即读 2000 条建树 + 起常驻协程）且作用域自带 `SupervisorJob(parent)`（直接复用 appScope 的 Job 会让局部失败取消全部页面 Holder，变成「界面正常但点什么都不加载」的僵尸应用）。可见性由窗口存在与否决定，与主窗口 `currentRoute` 解耦——否则主窗口离开日志页会连带停掉独立窗口的实时刷新，恰好破坏「边操作边看」。
- 独立窗口自补 `YanamixTheme(globalScheme)` 与 `AdaptiveScaffold`（adaptive local 按承载它的窗口宽度算出，不自补会沿用主窗口值）；调用点置于图片 `CompositionLocalProvider` 之内，使后续放入独立窗口的页面不会拿到默认 `LocalImageLoader=null` / 未认证 resolver。

验证：新增 12 项单测全部通过——`InMemoryLogStorageChangesTest`（5）、`LogViewerLiveTailTest`（5）与 `LogViewerTopStickDesktopTest`（2，Compose UI 测试：贴顶时新日志出现在顶端 / 翻历史时不被拽回顶端）。**这批测试是被变异测试逼出来的**：初版存储测试是空测，把 `append`/`clearAllLogs` 两处 `notifyChanged()` 全删掉仍全绿（`replay=1` 让 `changes.first()` 从缓存立即返回、在 append 之前就完成）；clear 用例同样不可判别（注入同一调度器使 `withContext` 走快路径，Loading 窗口内订阅者没机会唤醒）。已分别改为「先消掉 replay 那条再断言增量」与「断言 clearLogs 自身零次读取」，并逐个变异复验确认会红。贴顶跟随的两个用例互为约束，同样经变异确认：去掉 `if (followTop)` 改无条件滚动，第一个仍过、第二个变红。既有单测无回归（`BuildLogTreeTest` 22 + platform:api 18）；desktop + Android 两目标编译通过；`:app:desktop:run` 四轮实机运行均无异常，评审前一轮 `window-geometry.properties` 记录到 `logViewer.*` 尺寸与位置（副屏 x=2830）证明窗口确已开启、被拖动缩放并持久化几何。`ui:foundation` 的 `ResolveColorSchemeTest` 4 项失败为**既有失败**（已 stash 本次改动后复跑确认同样 4 失败，与本次无关）。置顶遮挡表现、与播放全屏的 z-order、解除最小化+取焦稳定性、关主窗口时同步落盘是否赶在 `System.exit` 前、最大化后关窗几何是否未被污染、高频日志观感等需人工目视的细项未核对，已记入 follow-ups。

评审修正（两轮 code review 共 16 项 + 用户报告的贴顶问题，全部已修）：除上述测试空测外，还包括——`remember` 键误用无 `equals` 的 `ColorScheme` 导致记忆永不命中（改用派生它的稳定输入）、几何文件多写入方无锁互相截断（读写共用 `synchronized`）、`onDispose` 异步写盘输给 `System.exit`（改同步，实测异步 6/6 失败）、最大化时存下负坐标污染下次摆位（只记浮动态）、`toFront()` 对最小化窗口无效致日志窗口从 UI 无法找回（先解除最小化）、内容区 `fillMaxSize()` 使列表底部溢出窗口约 65dp（改 `weight(1f)`）、`onCloseRequest` 与 `onDispose` 双写造成每次关窗自造并发（只留 `onDispose`）、`clearLogs` 多余重读并闪 Loading、`filterByLevel` 硬转 `as` 可把 `ClassCastException` 摊成错误页、以及删除零调用方且缺 `isSpecified` 守卫的 `savePosition`/`loadPosition`。

同步更新：`docs/architecture/01-navigation-map.md`（补登记此前漏登的 `LogViewer` 子页 + 弹出交互）、`docs/adr/0049-log-viewer-detached-window-and-live-tail.md`、`docs/stage-follow-ups.md`。
## v1.227：推荐区背景与内容分轨滚动 + 50% 纵向视差（2026-07-22）

状态：**实现完成；Stage 8 小变更。**

用户要求：推荐信息区与翻页指示器与下方全部页面内容处于同一滚动层级；推荐区背景图单独滚动层级；页面滚动时其它区域正常滚动，背景图按其它层级 **50%** 速度错位滚动。

实现（`LibraryScreen`）：
- 拆分 `RecommendationStageBackgroundLayer` / `RecommendationStageContentLayer`。
- LazyColumn 滚动量 `recommendationHeroScrollPx`；背景 `translationY = scroll × 0.5`（内容已随列表 100% 上移，净速度 50%）。
- 指示器 / 箭头 / 左下信息与分类、继续观看、库 rail 同属列表内容层。
- 单测 `LibraryRecommendationParallaxTest`。

## v1.226：媒体库顶停推荐区加高（2026-07-22）

状态：**实现完成；Stage 8 小变更；不新增 route / 数据契约 / 用户可见文案。**

用户要求改造媒体库页面顶停显示结构：加高推荐区，使推荐区 + 媒体库分类行在页面位于最顶端时刚好占满窗口 Y 轴；分类行**不在代码中强制绑定高度**（不 measure CategoryRail、不把推荐高度锁死到该行实际高度），仅用版式估算让高度刚好能显示分类行；存在短窗限制阈值，窗口过矮时允许分类与更下方 rail 随缩放逐渐移出可视区。

当前有效方案（`LibraryScreen` / `LibraryContent`）：

- 废弃视口 **45%** 固定比例。
- 新增纯函数 `libraryTopPinnedRecommendationHeight(viewport, categoryReserve, absoluteMin)`：
  - 常规：`viewport − categoryReserve`（推荐 + 预留 ≈ 视口）。
  - `categoryReserve`：有分类 sections 时用 `LibraryCategoryViewportReserve`（token 量级估算：item 间距 + 标题区 + 分类卡 100dp 图 + 名行 + highlight padding）；无 sections 时传 `0.dp`，推荐铺满视口。
  - 短窗 floor：`absoluteMin = minWindow − reserve + headroom(160.dp)`≈424；触底起始≈640；**最小 480 必触底**；提前量保证到达最小前即可明显观察到推荐粘住与分类/下方 rail 移出。
  - 推荐自身 `coerceAtMost(viewport)`。
- 单测锁定：最小窗/最小内容区必触底、floor 起始=min+headroom、触底区缩窗推荐粘住、大窗 fill。

### Follow-up Fix（2026-07-22）：短窗触底产品语义校正

用户澄清：
1. **到达最小高度时必须已触底**；
2. **在到达最小高度之前**，触底阈值要更明显（缩窗时尽早进入「推荐粘住、分类/下方 rail 移出」）。

现公式（锚定桌面最小窗 480.dp）：
- `headroom = 160.dp`（可调）
- `absoluteMin = minWindow − reserve + headroom`（约 424.dp）
- 触底起始视口 = `minWindow + headroom`（约 640.dp）
- 大窗 fill；640→480 触底区推荐粘住；480 最小窗必触底。

## v1.225：推荐列表本地推算定稿池（2026-07-20）

状态：**实现完成；Stage 8 中变更；见 Stage Change Proposal `docs/stages/changes/stage-8-recommendation-local-synthesis-from-watch-history.md`。**

用户要求重构媒体库推荐列表生成，不再以端点 `latest()` 打底：

1. 无继续观看记录 → 从本地未屏蔽媒体库确定性伪随机精选 10 条。
2. 有继续观看记录 → 完全由继续观看所属库分类与命中 `genres`/`tags` 按亲和度推算，不再包含端点结果。
3. 两种模式均填满 10 页，且不得包含被屏蔽库内容。
4. 加载完成后屏蔽某库时，从定稿池就地剔除并按定稿序补满 10，**不重算、不重抽**；下次真加载（`load` / `forceRefresh` / `reloadWatchHistory`）才生成新池。

实现：`LibraryStateHolder` 移除 `allLatest` 与 `MediaRepository.latest()` 调用；真加载时生成 `recommendationDraft`；`buildContentState` 仅从 draft 按 `isItemVisible` 过滤补满。ADR-0036 标为 Superseded（`MediaDatasource.latest()` 能力保留，推荐侧不再调用）；ADR-0035 v1.2 补述推荐侧「定稿池 + 过滤剔除」。桌面 `LibraryStateHolderTest` 推荐用例已重写并通过。

## v1.224：推荐区 Hero 两段速翻页与背景优先预加载全量重构（2026-07-19）

状态：**实现完成；Stage 8 小变更；保留既有外部契约，不废弃已接受 ADR。**

用户要求对媒体库顶部推荐区 Hero（`RecommendationPager` 及其子组件）做全量重构，复用既有架构/组件/状态/网络/设计，落实十节规格（数据源、详情补全、资源加载背景优先、背景切换、两段速翻页、左下三层内容、Logo/文本降级、竞态处理、性能、验收）。数据源「Suggestions 优先、空回退 Latest、仅 Movie/Series、按 Id 去重」已由 ADR-0036 v1.4 在数据层落地（`EmbyDatasource.latest()` + `EmbyDatasourceAuthTest`），本次为 UI 层重构。

当前有效方案把翻页从「整页平移/交叉淡出/硬切」改为「两段速」：过渡时舞台叠放**离场页 Outgoing**（下层）与**入场页 Incoming**（上层）两层，二者背景图共存并各自做**单侧视差**缓慢平移（图片慢，`recommendationImageShiftFraction(p)=p²(3-2p)` smoothstep）；入场页背景由一条按 `recommendationRevealFraction(p)=1-(1-p)^2.2` 推进的**裁剪边界**从来向缘快速扫过（遮罩快），数学上恒有 `reveal(p) ≥ imageShift(p)`（端点相等、内部严格领先），使「缝」不钉在几何中线、遮罩始终领先图片。左下 **Logo/标题、信息行、简介三层**不被背景裁剪（避免切字），改由 `translationX + alpha` 跟随揭示边界**错峰**（延迟 0/0.08/0.16 进度）滑入、旧层反向滑出并交叉淡出。整套动画由 14 个按进度 p 计算的纯函数驱动，全部可单测。

竞态与最终态：唯一 `Animatable` 进度 + 单驱动协程串行消费按钮 `pendingDelta`（同一时刻至多一个过渡），拖动按下即 `stop()` 打断按钮动画并接管，松手按 `recommendationSettleDurationMillis` 补完或回弹；每次提交经 `Snapshot.withMutableSnapshot` 且带 `animTransition` 归属校验，避免旧过渡误提交；`items` 按可见性过滤重组后用 `currentMediaId` 重定位并重置在途过渡（ADR-0035）。取色沿用 ADR-0031 §4.3：过渡过半即认定目标页为视觉主导页，`onCurrentPagePrimaryLoaded` 对主导页触发、覆盖「先加载后主导」时序。

资源加载背景优先：可见页（当前页、过渡入场页）走渲染路径直接加载；离屏页由 `RecommendationBackgroundFirstPreloader` 按 `[当前bg,当前logo,下页bg,下页logo,其余bg…,其余logo…]` 优先级队列预热，每槽先 `CacheOnlyProbe` 探磁盘缓存（命中零网络复用）、未命中转 `Standard` 网络加载并由既有 `FailedImageRegistry` 承担重试/退避，成功或彻底失败均标终态释放窗口。离屏预热并发受 `RecommendationPreloadConcurrency = 3` 约束（§三「合理并发上限」，见 fix report 限制说明）。Logo/文本降级：Logo 加载中/缺失显示标题文本、预留稳定高度槽位避免信息行跳动，预热命中的 Logo（同 `fullSize=true`→ORIGINAL 键）直接出图；缺 Logo 时标记终态放行「可见资源就绪」门控（primary && logo），门控继续驱动下游竖向 rail 预热。

信息行顺序改为**年份 · 类型 · 类别 · 分级 · 评分**（`recommendationMetaLine`，`joinToString("  ·  ")`），缺失字段不加入、天然不产生空段或双分隔符；新增文案经 `AppLanguageSettings.lockedDisplayLanguage` 的 `AppDisplayLanguage` 分支（i18n）。保留 v1.74 拖拽跟手、v1.94 当前页优先、v1.150/v1.155 settle 原子提交与同 keyed sibling 身份、ADR-0035 过滤重定位、ADR-0036 数据源等外部契约不变；不新增 route、顶层目的地或第三方依赖。删除旧 `RecommendationPage` / `RecommendationPageLayer` / `RecommendationPageImagePreloader` 及对应旧纯函数与旧拖拽单测。

验证：`LibraryRecommendationPagerDragTest` 重写为覆盖新纯函数——舞台落位/主导页、`imageShift`/`reveal` 端点与全程 `reveal≥imageShift` 严格不变量 + 单调性、内容错峰揭示、视差位移、揭示裁剪边界、内容位移/透明交叉、吸附时长（含退化输入 ≥1ms）、背景优先预热队列/并发窗口、可见资源就绪门控、信息行顺序与缺字段拼接。Gradle 经 Windows `gradlew.bat` + Android Studio JBR 执行 `:shared:feature:library:desktopTest`、`compileKotlinDesktop`、`compileAndroidMain`。

## v1.223：List/Grid 同卡片共享边界变形（2026-07-18）

状态：**规划确认；Stage 8 小变更；v1.222 整页 fade-through 已废弃 / Superseded。**

用户复核指出列表与网格的内容量完全相同，因此不应把两种布局当作两张无关页面整页淡出再淡入。当前有效方案以稳定 server id 匹配 List 与 Grid 中的同一张生产卡片，在两个真实 Lazy 布局的起止边界之间插值 x/y/width/height，卡片内容随动画边界重新测量或变形；页面容器自身不做透明度过渡。Leading/Background 的局部图标动画保持 v1.222 已验证方案；两个维度同时变化仍不做专项状态机。

## v1.222：服务器卡片四种展示方式切换动画（2026-07-18）

状态：**实现完成；Stage 8 小变更。**

用户要求服务器管理页的 List + Leading、List + Background、Grid + Leading、Grid + Background 四种卡片展示方式都具备切换过渡，并明确不需要专项处理 List + Leading 直接切至 Grid + Background 等两个维度同时变化的对角交叉场景。当前计划对同一图标呈现下的 List/Grid 双向切换使用页面内容淡入淡出，对同一布局下的 Leading/Background 双向切换使用固定卡片边界内的内容淡入淡出；保持现有固定高度、滚动状态、拖拽排序、菜单操作、偏好持久化与点击行为，不新增用户可见文本、依赖或限制。

实现使用两层局部动画：List/Grid 容器采用先淡出再淡入的短 fade-through，避免 `96.dp` List 卡与 `160.dp` Grid 卡在中间帧几何叠层；卡片内背景图标单独淡入淡出，左侧图标槽在淡入淡出的同时横向展开/收起，因此标题、标签、统计与菜单始终只有一份，不产生整卡文字重影。两个维度同时变化时不增加专项状态机或分支。

验证：`ServerListCountsAlignmentDesktopTest` 以手动时钟覆盖四条相邻边的 8 个有向切换，要求中间帧离场/入场节点共存、最终帧只保留目标节点，并检查目标卡片内容不越出真实 List/Grid 容器；持久化图标切换与布局切换两张非单色生产截图并人工确认无文字重影、尺寸叠层或裁切。定向 Desktop 测试、`:shared:feature:server-management:check`、`:shared:app-shell:compileKotlinDesktop`、Android Mobile/TV Debug Kotlin 编译及 `git diff --check` 全部通过；仅有既存 `ContextualFlowRow` 弃用警告。

## v1.221：并行分支合并编号校准（2026-07-18）

状态：**文档同步完成；Stage 8 小变更。**

`research/server-aggregate-media-ux` 与 `ui-quickfixes` 从同一 Stage Plan v1.209 / ADR-0042 v1.20 基线并行追加修订，分别占用了 Stage Plan v1.210-v1.215 与 v1.210-v1.214、ADR-0042 v1.21-v1.23 与 v1.21-v1.22。合并时保留较早完成且内部引用完整的聚合 UX 编号，UI quickfix 顺延为 Stage Plan v1.216-v1.220，TypeOrder ADR 顺延为 v1.24-v1.25；正文、Superseded 关系、测试证据和功能语义全部保留。本条只记录冲突裁决与关联文档同步，不新增 route、模块、接口、限制或用户可见文本。

## v1.220：播放器弹幕按钮使用实心三态图标（2026-07-18）

状态：**实现完成；Stage 8 小变更。**

用户复核后明确播放器弹幕按钮不再复用设置主页的 `danmaku_line`，改为 MingCute 实心三态：总开关关闭使用 `danmaku_off_fill`；开启但尚未匹配使用 `danmaku_fill`；开启且匹配成功使用 `danmaku_on_fill`。`ui:foundation` 在同一 `MingCuteIcons` 来源内追加三个官方向量，保留固定提交与 Apache-2.0 追溯信息，并按 SVG `fill-rule=evenodd` 使用 `PathFillType.EvenOdd`；设置主页继续使用 `DanmakuLine`。

feature 层从既有 `DanmakuPanelState.config.enabled` 与 `currentDanmakuCount` 投影为 `PlayerDanmakuIconState`，video-player-ui 穷举映射具体向量，再经 common `VideoPlayerUi`、Android actual、Desktop actual 与独立透明 overlay 窗口传递到按钮。关闭状态优先；`currentDanmakuCount == null` 表示未匹配，非 null（包括 0 条）表示匹配流程成功。媒体切换时先清空旧匹配信息，避免新媒体短暂沿用上一集的 on 状态。未新增 repository、domain 字段、用户文案或第三方依赖。

验证：feature-player 单元测试覆盖关闭优先、开启未匹配、匹配 0 条与正数；video-player-ui 单元测试穷举三态到 `DanmakuOffFill` / `DanmakuFill` / `DanmakuOnFill`，并继续锁定音轨 `MusicNote`。四个本地 path 与官方固定 revision 逐字符（忽略空白）一致；off / 普通 / on 官方图形已栅格化人工检查，禁止标记、无标记与勾选标记清晰可辨。`:shared:ui:foundation:check`、`:shared:feature:player:check`、`:shared:feature:settings:check`、`:shared:video-player:video-player-ui:check`、四模块 Android common 编译及 Android Mobile、Android TV、Desktop 集成编译全部 `BUILD SUCCESSFUL`。

## v1.219：设置与播放器统一音轨、弹幕图标（2026-07-18）

状态：**实现完成；Stage 8 小变更。**

用户最终指定默认音轨语言与播放器音轨菜单统一使用 Material `MusicNote`，设置主页弹幕入口与播放器弹幕按钮统一使用 MingCute Icons 的 `danmaku_line`。`ui:foundation` 新增唯一共享 `MingCuteIcons.DanmakuLine` `ImageVector`，直接复用官方 24×24 可见 path，并在定义旁记录官方仓库、固定提交 `490ddfc916056b847d1b3b011de1a8efb7670adf` 与 Apache-2.0 许可证；消费端不复制 SVG path，也不引入完整第三方图标依赖。播放器手势音量 HUD 仍使用 `VolumeUp`，未把音轨语义变更误扩散到真实音量控制。

验证：设置 Desktop 生产测试增加精确图标对象断言，并重新输出顶部/底部真实截图；人工检查确认 `MusicNote` 与 MingCute 弹幕轮廓在 24dp、`onSurfaceVariant` tint 下清晰且不改变行布局。播放器 commonTest 锁定音轨/弹幕映射，设置与播放器复用同一 `DanmakuLine` 对象。`:shared:ui:foundation:check`、`:shared:feature:settings:check`、`:shared:video-player:video-player-ui:check`、三个模块 Android common 编译及 Android Mobile、Android TV、Desktop 集成编译全部 `BUILD SUCCESSFUL`；旧 `Headphones`、`FeaturedVideo` 与播放器弹幕 `Chat` 引用已从目标模块清除。

## v1.218：设置主页滚动与九项入口图标（2026-07-18）

状态：**实现完成；Stage 8 小变更。**

设置主页原根 `Column(fillMaxSize)` 没有页面级滚动，文件内既有 `verticalScroll` 只属于语言选择弹窗；紧凑高度下底部“诊断信息”无法访问。现将标题、假数据提示与全部设置项纳入同一个 `verticalScroll(rememberScrollState())` 页面容器，不改变弹窗、导航回调、状态更新或缓存清理时机。

主页九项统一由本地 `SettingsHomeEntryRow` 承载 24dp 前导图标：外观 / Palette、应用语言 / Language、音轨 / Headphones、字幕 / ClosedCaption、交互 / Tune、弹幕 / FeaturedVideo、聚合 / MergeType、缓存 / DeleteSweep、诊断 / BugReport。用户复核后，初版表示音量控制的 VolumeUp 与聊天气泡 Chat 已在提交前替换；“清理缓存”同时移动到“诊断信息”正上方，其余项目相对顺序不变。图标统一使用 `onSurfaceVariant`，`contentDescription = null`，由原行标题承担无障碍语义；原文字、摘要、分隔线、禁用态与缓存错误颜色保持不变。没有扩展共享行 API 或新增依赖。

验证：新增生产 `SettingsScreen` Desktop 测试，在 `360dp × 320dp` 受限视口中证明“诊断信息”初始不可见、`performScrollTo()` 后可见且点击回调只触发一次；逐项断言九个图标均存在且尺寸为 24dp，并以行 bounds 锁定“聚合与优选 → 清理缓存 → 诊断信息”顺序。测试同时输出顶部/底部真实组合截图并验证非单色，人工检查确认标题、文本、图标与分隔线清晰且无重叠。`:shared:feature:settings:check`、`:shared:feature:settings:compileAndroidMain` 以及 Mobile、TV、Desktop 三端集成编译全部 `BUILD SUCCESSFUL`。

## v1.217：TypeOrder 归位 overlay 与最终真实行零跳变（2026-07-18）

状态：**实现完成；Stage 8 小变更。**

用户实测指出，被拖拽对象向下或保持原序号时，归位动画会落到远低于最终位置的槽位，overlay 退出后再瞬移；向上移动虽基本正常，仍会在退出时细微下移。新增生产 `TypeOrderEditorDialog` 手动时钟红灯，逐帧保存 overlay 消失前最后 Rect 并比较提交后同一真实行 Rect：最小 `[a,b]` 场景稳定得到向下偏低 60px、向上偏高 4px，left/width/height 全部相等。

根因是 release target 混用了两种正确但不同的几何：非活动候选的 center 属于仍保留全高 source 的 `startOrder` 物理槽，索引却使用移除 source 后的 `baseIndex`，向下时因此再次外推一个 64px slot；同时 `LazyListItemInfo.offset` 转 root 坐标漏减 `viewportStartOffset=-4`。修复新增统一 release-center 纯函数：优先从 active source 物理槽按 index delta 推导；source 不可见时先将参考 baseIndex 映射为 physical slot；调用侧应用实时 viewport-start 修正。没有方向分支或固定 px 补偿，insertion resolver 保持不变。

验证：向下、向上、原位三个生产测试要求 overlay endpoint Rect 与 stable row Rect 零容差相等并通过；完整 `TypeOrderDragBehaviorTest` / `TypeOrderViewportDesktopTest` 通过，临时 `[DEBUG-type-order-settle]` 已清理。完整 settings 与三端集成结果见 fix report。

## v1.216：TypeOrder 改用 live Lazy 状态与真实行内让位（2026-07-17）

状态：**实现完成；v1.200-v1.209 的冻结槽位、累计滚动位移与根层全列表副本机制已废弃 / Superseded；Stage 8 中变更增量。**

顺序偏好弹窗已从 `AggregationSettingsScreen.kt` 提取为同包独立 deep module。编辑器根节点统一持有列表 DragHandle 与下方标签的 pointer 生命周期；拖拽期间 Lazy keyed 数据保持 `startOrder`，插入目标只读取当前 `LazyListState.layoutInfo.visibleItemsInfo` 的真实可见槽位中心。非活动行在自身 Lazy item 内以 `Animatable + graphicsLayer.translationY` 让位，活动项由唯一根层 overlay 跟手和归位；边缘滚动后新进入视口的真实行可直接参与目标解析，不再依赖冻结 bounds、累计 `scrollDisplacementPx` 或根层复制行。

交互显式区分 Idle、Dragging、Settling 与 ButtonMoving。取消恢复起始顺序，正常结束等待当前可见受影响行与活动 overlay 收敛后只提交一次弹窗 draft；按钮换位复用真实行 translation，外部 `initialOrder` 仅在空闲且输入真实变化时同步。生产组件回归同时发现并修复三项首版缺陷：浮层 `fillMaxSize()` 参与父测量会把弹窗整体上移，改用 `matchParentSize()`；单项列表缺少非活动槽位时归位目标改取当前活动 Lazy 槽位；列表来源候选直接使用真实行中心，不再人为扣除 source gap。

验证：`TypeOrderDragBehaviorTest` 与 `TypeOrderViewportDesktopTest` 已覆盖可见换位、快速 release、标签↔列表形态、单项归位、上下边缘滚动到初始不可见项、离开 edge 停止、registry 生命周期及 end/cancel reducer，定向 Desktop 测试通过。完整 settings 与三端集成编译结果见 `docs/fix-reports/stage-8-type-order-dialog-drag-reorder.md`。

## v1.209：按钮换位复用单一根层 overlay 动画（2026-07-16）

状态：**实现完成；按钮即时落槽规则已废弃 / Superseded；Stage 8 小变更。**

用户要求上移/下移按钮也必须有换位动画。实现没有恢复 Lazy `animateItem`，而是创建一次按钮 overlay 事务：冻结当前全 draft 的统一轨道，提交最终顺序并保持首项双阶段视口锚定，由与拖拽相同的 `TypeOrderDisplacementOverlay` 将行移动到新 index。全部 overlay Animatable 完成后才清除事务并显示最终真实行。

按钮事务不创建 drag session、活动跟手卡片或自动滚动，因此不会影响拖拽 resolver。手动时钟测试确认第二项从次槽移动到首槽时存在中间位置并最终落在原首槽 top；完整 TypeOrder、settings `allTests/check` 全部通过。

## v1.208：TypeOrder 合并为单一根层让位动画（2026-07-16）

状态：**实现完成；v1.207 的 Lazy placement 回退边界已废弃 / Superseded；Stage 8 小变更。**

用户明确要求两套动画必须合并且只允许保留一种，并授权重构。历史逐帧证据已排除仅使用 Lazy `animateItem`：它在快速释放时会被截断，在快速反向时会追赶旧 target，在自动滚动时会与根层 overlay 形成不同槽位相位。reorderable 库也无法覆盖列表/标签跨区形态、冻结 insertion resolver、首项锚定和自定义 release。

当前根层 overlay 是 TypeOrder 唯一让位动画权威。拖拽开始从一个 committed 可见参考卡片的 bounds/index/slot extent 推导整个 draft 的非活动行轨道；视口外 overlay 从 session 开始即存在但被列表裁剪，滚入后无需创建新轨道或切换动画。LazyColumn 只负责最终布局、滚动、稳定 key、测量和 release target。参考几何缺失时直接布局，不启用第二动画系统。

验证：新增 `oneReferenceSlotCreatesOverlayTracksForEveryNonActiveRow`；完整 `TypeOrderDragBehaviorTest`、`TypeOrderViewportDesktopTest`、settings Desktop tests、`allTests` 与 `check` 全部通过。源码搜索确认 TypeOrder 生产文件不存在 `animateItem` 和 `TypeOrderPlacementAnimation`。

## v1.207：自动滚动与让位动画使用统一槽位坐标（2026-07-16）

状态：**实现完成；Stage 8 小变更。**

用户实机确认非滚动换位正常，但触发可视窗口移动后，其他卡片在拖拽期间定位不准，直到松手才归位。保持 pointer down 并自动滚动的 Compose 红灯显示：初始槽距 64px，但冻结 overlay 与滚动后新进入视口的 Lazy 行出现不同相位。

根因是 consumed scroll 被放入 spring target，导致持续滚动时 overlay 永远追赶视口；新进入视口的未冻结行又使用独立 `animateItem` placement，形成第二条动画坐标。当前 spring 只动画 index 换位距离，滚动量在 placement 阶段即时平移；session 已有冻结轨道时，后续进入视口行直接落入当前 Lazy 槽位。排序 resolver、边缘速度、首项锚点与条目身份均不变。

验证：新增 `autoScrollKeepsDisplacementOverlaysOnTheLazyListSlotGrid` 在旧实现判红、修复后转绿；完整 `TypeOrderViewportDesktopTest`、`TypeOrderDragBehaviorTest`、settings `allTests` 与 `check` 全部 `BUILD SUCCESSFUL`。

## v1.206：位移轨道限定为可见行并裁剪到列表视口（2026-07-16）

状态：**实现完成；v1.205 的“所有已测量行”范围已废弃 / Superseded；Stage 8 小变更。**

用户实机发现拖拽让位异常、卡片重叠与卡片越出有序列表视口仍显示。滚动往返后的真实 Compose 红灯证明：`onGloballyPositioned` Map 保留 LazyColumn 已离屏行的陈旧 bounds，v1.205 在新 session 中仍冻结这些几何；根层 overlay 又脱离 LazyColumn 裁剪，因此幽灵卡片会显示在分隔线或标签区，并与当前可见行使用不同坐标快照。

当前只冻结拖拽开始帧 committed `visibleItemsInfo` 中真实可见的非活动行，全部位移 overlay 放入按 `orderedAreaBounds` 定位、定尺寸并 `clipToBounds()` 的统一宿主。生产逻辑仍不判断任何具体条目或索引；冻结 insertion resolver、活动项跟手、release 归位、按钮即时落槽均不变。

验证：新增 `displacedRowsStayInsideTheOrderedViewportWithoutOverlapping` 在旧实现稳定判红、修复后转绿；完整 `TypeOrderViewportDesktopTest`、`TypeOrderDragBehaviorTest`、settings `allTests` 与 `check` 均 `BUILD SUCCESSFUL`。

## v1.205：让位视觉轨道改为全列表统一机制（2026-07-16）

状态：**实现完成；v1.204 专用分支已废弃 / Superseded；Stage 8 小变更。**

用户明确要求不得针对任何单个列表项做特殊设定。本版删除 `leadingDisplacedItem`、原第二项 bounds 等身份化字段。拖拽开始统一冻结当前 draft 中所有已测量非活动行的 `startIndex + startBounds`；实际行统一透明并清除语义，根层按 item key 为每行渲染相同普通样式 overlay。目标 top 统一由原 index、当前 index、冻结槽距和实际 consumed scroll 推导，每个 overlay 使用独立可中断 `Animatable`。

该实现没有首项/第二项分支；快速反向测试只是覆盖最容易暴露首帧错配的场景。未在拖拽开始时测量到的行仍沿用 Lazy placement，活动项/release 目标仍由拖拽 overlay 承载。排序 resolver、首项视口锚定、按钮即时落槽和持久化均不变。

验证：`rapidFirstSecondReversalKeepsTheSecondItemBetweenItsSlots`、完整 `TypeOrderViewportDesktopTest`、`TypeOrderDragBehaviorTest`、settings `allTests` 与 `check` 均 `BUILD SUCCESSFUL`。

## v1.204：首项相邻让位改用根层独立视觉轨道（2026-07-16）

状态：**实现完成；快速反向逐帧红灯转绿；Stage 8 小变更。**

用户确认快速松手和拖拽缩放均已解决，但按住首项在第一、第二槽之间快速来回拖拽时，第二项仍不走让位动画而闪现；慢速拖拽稳定正常。新增手动 Compose 时钟回归，在不松手的情况下执行 `0→1→0→1` 并逐帧采样第二项。

诊断结果：常驻 `animateItem` 节点仍得到 `positions=[342,342,333]`，说明快速首换位发生在 Lazy placement 动画建立前；临时关闭首项锚点既未修复红灯，又使视口回归失败，已撤销。随后对实际行施加独立 translation 时捕获 `forward=[275.1784,339.1784,...]`，证明反向帧中 Lazy 行已切换槽位，而 translation 仍按上一 target 计算，形成一帧坐标错配。

最终方案：拖拽 absolute 首项时冻结原第二项的完整卡片 bounds。其实际 Lazy 行在拖拽/release 期间透明并清除语义，只保留最终槽位、bounds 上报和列表测量；根 Box 的 zIndex 10 层渲染普通列表行样式副本，直接以冻结 top、槽距与累计滚动位移计算目标 top，并用可中断 `Animatable<Float>` 动画。快速反向只改变 overlay target，当前视觉值连续改向；拖拽项浮层仍位于 zIndex 20。其他让位项继续走 `animateItem`。

验证：新增 `rapidFirstSecondReversalKeepsTheSecondItemBetweenItsSlots`；修复后完整 `TypeOrderDragBehaviorTest`、`TypeOrderViewportDesktopTest`、settings `allTests` 与 `check` 均 `BUILD SUCCESSFUL`。

## v1.203：类型顺序快速释放让位连续性与拖拽缩放提示（2026-07-16）

状态：**实现完成；逐帧红灯转绿；Stage 8 小变更。**

用户实测发现：首项与第二项慢速换位时让位动画正常，快速换位时第二项会闪现；其他项目无此问题。新增 Desktop Compose 手动时钟回归后，旧实现的第二项逐帧 top 始终为最终槽位 `278.0`，没有任何中间位置，证明快速松手将 `activeDrag` 清空后立即移除了 `animateItem()`，在 placement animation 尚未推进时将其截断。该现象只发生在首项/第二项，是因为首项换位同时触发 stable-key 视口锚定且用户能在第一段换位后立刻松手。

本版让 release overlay 存续期间的非目标行继续保留 `animateItem()`；目标卡片/标签仍隐藏并由 overlay 归位，按钮排序仍即时落槽。逐帧回归要求第二项始终位于首、次槽之间，位置单调向上，且至少出现一个中间位置。

同时将列表卡片/标签浮层的拖拽态提示从高阴影改为按抓取锚点 `1.03x` 轻微放大；松手/取消时 scale 与位置一起使用无弹跳 spring 恢复。列表卡片仅保留普通行的基础 elevation，标签不增加 elevation；缩放不参与布局和 resolver。

验证：`fastFirstSwapKeepsTheSecondItemPlacementContinuous` 在旧实现稳定失败；修复后 `TypeOrderDragBehaviorTest`、完整 `TypeOrderViewportDesktopTest`、`:shared:feature:settings:allTests` 与 `check` 均 `BUILD SUCCESSFUL`。

## v1.202：类型顺序让位与释放归位动画（2026-07-16）

状态：**实现完成并通过 TypeOrder 聚焦测试；Stage 8 小变更。**

用户确认当前排序功能已满足需求，追加列表让位动画与列表卡片/标签归位动画。本版仅调整渲染时序，不改变冻结槽位 insertion resolver、首项双阶段视口锚定、按钮排序入口或持久化契约。

真实拖拽期间，非活动列表行使用 `animateItem()` 平滑让位；活动项不参与 placement animation，继续由根级浮动 overlay 跟手。按钮上下移动保持即时落槽，避免把按钮路径重新暴露给 placement animation。

松手或取消时先提交最终/恢复 draft，同时保留 release overlay；列表目标等待具有匹配 `slotIndex` 的真实行 bounds，标签目标等待真实 tag bounds。overlay 使用抓取锚点计算目标 pointer，并以 `Spring.DampingRatioNoBouncy` + `Spring.StiffnessMediumLow` 归位；动画完成后才显示目标节点并清除 release 状态。取消操作恢复拖拽开始时的列表顺序与卡片/标签所属区域。

验证：`:shared:feature:settings:desktopTest --tests '*TypeOrderDragBehaviorTest' --rerun-tasks` `BUILD SUCCESSFUL`，覆盖列表最终槽位等待、标签真实 bounds、列表/标签取消归位纯函数契约。

## v1.201：移除顶部卡片中心越界自动滚动门槛（2026-07-16）

状态：**实现完成并通过 TypeOrder 聚焦回归；Stage 8 小变更。**

用户复测确认冻结槽位让位算法整体已基本稳定，但 v1.200 保留的“浮动卡片中心越过列表顶部、约 50% 移出后才上滚”会产生不符合预期的手感，明确要求去除。

本版移除 `calculateTypeOrderAutoScrollDelta` 的 `draggedCenterY` 参数。顶部与底部重新统一为 pointer edge 触发：pointer 进入列表顶部/底部 48dp 区域后按深入距离线性增加负/正滚动增量，edge 区起点为零，越过列表边缘后达到最大值。卡片中心继续仅服务冻结槽位 insertion resolver；冻结几何、实际 consumed scroll 位移、首项锚点、DragHandle 隔离和快速松手处理均不变。

验证：`TypeOrderDragBehaviorTest` 新断言覆盖顶部 edge 区内部渐进负增量、edge 起点零增量、越过顶部最大负增量，以及底部/非边缘/disabled 既有行为；`--rerun-tasks` 下 28 项全部通过。

## v1.200：类型顺序卡片让位算法冻结槽位重构（2026-07-16）

状态：**实现完成；纯几何与真实 Desktop Compose 回归通过；Stage 8 小变更。**

用户在视口移动问题已解决后继续确认：首项慢拖到只应与第二项让位的位置时正常，快速拖到同一终点却会让第二、第三项同时上移。此前的动态 `visibleItemsInfo` 稳定中心归一化仍把 preview 布局作为几何权威；新增红灯证明，同一卡片中心只因 LazyColumn 整列瞬态偏移即可把 insertionIndex 从 1 改成 2，因此该方案属于反馈回路而非稳定坐标系。

本版在 preview 提交前冻结参考槽位的 absolute index、中心和槽距，并保存移除活动项后的原始候选槽位索引。拖拽期间 resolver 只按浮动卡片中心越过的冻结候选槽数量生成 insertionIndex；自动滚动只累计 `scrollBy` 实际 consumed delta 并整体平移冻结槽位。运行时不再读取 preview key/offset/center，不增加速度阈值、固定延迟或逐帧限槽。根 Box 手势、DragHandle/content bounds、原始 down anchor、首项双阶段锚定、50ms 松手 pending 消费、顶部卡片中心越界后才上滚和底部既有 edge 规则全部保留。

验证：`TypeOrderDragBehaviorTest` 覆盖同 pointer 幂等、整列瞬态偏移无关、任意起始索引 × 任意目标槽的顺序/multiset 不变量和自动滚动位移；`TypeOrderViewportDesktopTest` 覆盖首项慢拖/50ms 快拖同终点只得到 `[b,a,c]` 且顶部槽位不变。两套测试均 `BUILD SUCCESSFUL`。

## v1.199：类型偏好列表按钮换位停用 placement animation（2026-07-16）

状态：**实现完成并通过 settings 全测试及三端编译；按用户要求未启动 Desktop Run、未控制用户电脑；Stage 8 小变更。**

用户在 v1.198 后继续反馈首个偏好项目换位仍导致页面移动。对比用户要求参考的 `LibraryCategoryManager` 后确认：媒体库管理弹窗的 `ReorderableItem` 行没有额外 `Modifier.animateItem()`；类型偏好列表却在 `activeDrag == null` 时启用整行 placement animation，而按钮路径始终属于该分支。首项与第二项交换时，两行及后续布局会参与动画，视觉上仍表现为偏好列表/页面移动，即使滚动锚点已经归位。

本版移除类型偏好列表行的 `animateItem()`。按钮换位直接按新 draft 落入目标槽位；拖拽期间继续由独立 overlay 提供跟手反馈，列表让位直接落槽。锚点、自动滚动、跨区卡片/标签切换和持久化逻辑不变。

验证：`:shared:feature:settings:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks` `BUILD SUCCESSFUL`；未进行 Desktop Run 或电脑界面操作。

## v1.197：详细模式比较项按钮排序补齐视口锚点（2026-07-16）

状态：**实现完成并通过 settings 全测试及三端编译；按用户要求未启动 Desktop Run、未控制用户电脑；Stage 8 小变更。**

用户用按钮复现首项交换后列表仍跳到交换后第二张卡片的顶部。复核发现此前 v1.196 只修复 HDR/音频类型顺序弹窗的 `draft` 路径，详细模式外层 criterion 列表按钮仍直接调用 state holder；`orderedCriteria` 要等外部状态回流才更新，LazyColumn 会在 key 顺序变化期间按旧 key 重映射视口。

本版为上下按钮增加本地顺序即时更新，并在每次换位前记录当前 LazyColumn 的 absolute index 与 scroll offset；状态更新前调用 `requestScrollToItem`，状态更新后调用 `scrollToItem`，让新首项填入旧槽位而不是让 LazyColumn 追随旧 key。这样换位只改变偏好项顺序，设置页面的滚动位置不移动。持久化仍复用既有 `onMoveCriterion`，拖拽路径和弹窗内部类型顺序逻辑不变。新增 headless Compose 回归测试，逐帧检查页面锚点与最终新首项槽位。

## v1.198：类型偏好列表按钮首项锚点补齐（2026-07-16）

状态：**实现完成并通过 settings 全测试及三端编译；按用户要求未启动 Desktop Run、未控制用户电脑；Stage 8 小变更。**

用户继续反馈类型偏好列表首个项目通过上下按钮换位时仍带动列表。复核发现 v1.196 虽将按钮操作统一接入 `applyDragState`，但 `calculateTypeOrderLeadingAnchorRequest` 仍以 `dragActive` 为前提；按钮没有活动拖拽 session，因此首项 key 变化时没有任何锚点请求，LazyColumn 继续按 stable key 调整视口。

本版移除 `dragActive` 前提：只要 draft 顺序变更导致 absolute index 0 的首项 key 改变，并且当前视口位于 index 0，就统一执行 `requestScrollToItem(0, currentOffset)` 与状态更新后的 `scrollToItem(0, currentOffset)`。拖拽与按钮路径共享同一首项归位规则。

验证：`:shared:feature:settings:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks` `BUILD SUCCESSFUL`；未进行 Desktop Run 或电脑界面操作。

验证：`:shared:feature:settings:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks` `BUILD SUCCESSFUL`；未进行 Desktop Run 或电脑界面操作。

## v1.196：类型顺序按钮排序接入首项锚点状态机（2026-07-16）

状态：**实现完成并通过 settings 全测试；按用户要求未启动 Desktop Run、未控制用户电脑；Stage 8 小变更。**

用户用按钮复现后明确指出：1、2 卡片交换时，列表会移动到交换后卡片 2 为顶部的位置。复核发现上下移动按钮仍直接执行 `draft = draft.moved(...)`，绕过了 v1.195 的 `applyDragState` 首项锚点修复；拖拽路径已修复，但按钮路径保留了旧的直接写入。

本版将上移、下移、移除、恢复默认和标签添加全部改为调用 `applyDragState(nextDraft = ...)`。因此按钮交换与拖拽交换统一比较前后首项 key，并共享 `requestScrollToItem` + `scrollToItem` 的 index 0 归位逻辑。

验证：`:shared:feature:settings:allTests --rerun-tasks` `BUILD SUCCESSFUL`；未进行 Desktop Run 或电脑界面操作。

## v1.195：类型顺序首项交换显式滚动归位（2026-07-16）

状态：**实现完成并通过 settings 全测试及三端编译；按用户要求未启动 Desktop Run、未控制用户电脑；Stage 8 小变更。**

用户继续反馈：拖拽首个列表卡片与第二项交换时，向上让位的第二项会带动列表整体移动，连带其他卡片让位。v1.192 的 `requestScrollToItem` 只覆盖下一次重测量前的锚点请求，但状态更新后的 key 维护仍可能在布局阶段移动新晋首项。

本版复用 `LibraryCategoryManager` 的 index 0 修正规则：`applyDragState` 检测首项 key 变化后，先请求 `requestScrollToItem(0, currentOffset)`，写入新 draft/session，再通过 `rememberCoroutineScope` 调用 `scrollToItem(0, currentOffset)`。没有固定延迟；只有拖拽活动、首项 key 变化且视口仍在 absolute index 0 时触发。已滚动到中间位置、非首项交换和边缘自动滚动不受影响。

验证：settings 全测试、Android Mobile/TV、Desktop 编译均 `BUILD SUCCESSFUL`。未进行 Desktop Run 或电脑界面操作。

## v1.194：类型顺序跨区判定改用弹窗分割线（2026-07-16）

状态：**实现完成并通过 settings 全测试及三端编译；按用户要求未启动 Desktop Run、未控制用户电脑；Stage 8 小变更。**

用户明确规则：只要位于弹窗分割线以上，拖拽项就是卡片；位于分割线以下，拖拽项就是标签。此前实现使用排序列表视口 bounds 判定形态，导致列表上方标题/说明区域与排序区域之间存在不一致边界。

本版为分割线内部 `HorizontalDivider` 记录真实 root bounds，拖拽形态只调用 `isTypeOrderDragInUpperRegion(pointerY, dividerTop)`：指针 y 小于分割线顶部为卡片，位于分割线或下方为标签。排序列表视口 bounds 保留给自动滚动和 `visibleItemsInfo` 插入测量，不再参与卡片/标签切换。

验证：新增分割线上方、分割线位置、分割线下方三组纯逻辑断言；`:shared:feature:settings:allTests`、Android Mobile/TV、Desktop 编译均 `BUILD SUCCESSFUL`。未进行 Desktop Run 或电脑界面操作。

## v1.193：类型顺序拖拽浮层尺寸修复（2026-07-16）

状态：**实现完成并通过 settings 全测试及三端编译；按用户要求未启动 Desktop Run、未控制用户电脑；Stage 8 小变更。**

用户反馈拖拽卡片会比列表中的原卡片缩小一圈。根因是浮动层重新绘制了一个紧凑仿制卡片：原列表行的三个操作位使用 Material3 `IconButton` 的 48.dp 触控布局，浮动层却使用裸 `Icon`；同时浮动层使用 small shape，导致高度和外轮廓均小于源卡片。

本版将浮动层外轮廓改为与列表行一致的 medium shape，并新增视觉专用 `TypeOrderDragOverlayIconSlot`：三个上下/移除操作位使用 48.dp 非交互槽位，拖拽手柄保持 24.dp，继续复用列表行的水平/垂直 padding。浮层仍由根节点手势承载，不放入可点击按钮，避免拖拽过程中出现新的手势竞争；颜色、阴影和边框仍可表达拾起态。

验证：`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` `BUILD SUCCESSFUL`。未进行 Desktop Run 或电脑界面操作。

## v1.192：类型顺序首项视口锚点修复（2026-07-16）

状态：**实现完成并通过 settings 全测试；按用户要求未启动 Desktop Run、未控制用户电脑；Stage 8 小变更。**

用户反馈列表中普通位置的拖拽让位正常，但一旦涉及首项就乱跳。根因不是插入索引本身，而是 `LazyColumn` 的 stable-key 位置保持：预览从 `[A, B, ...]` 变为 `[B, A, ...]` 时，旧首项 key `A` 移到 index 1，LazyColumn 会自动滚动以保持 `A` 的像素位置；下一帧 `visibleItemsInfo.offset` 因视口 remap 改变，拖拽算法再以变化后的行中心计算目标，形成首项附近的反复跳动。媒体库 `LibraryCategoryManager` 已对按钮触及 index 0 时使用 `scrollToItem(0)` 处理同类行为。

本版将所有 draft/session 写入收口到 `applyDragState`。写入前比较前后可见顺序的首个 key；若拖拽仍活动、前后首项均存在且 key 变化、当前 `firstVisibleItemIndex == 0`，则调用 `LazyListState.requestScrollToItem(0, firstVisibleItemScrollOffset)`，让下一次重测量保持 absolute index 0 与当前 offset，覆盖 LazyColumn 对旧首项 key 的自动追随。列表已经滚动到中间时不请求回顶，边缘自动滚动与非首项重排路径保持不变。

验证：先新增首项 key 变化、首项不变、视口已滚动三组测试并获得缺少实现的编译红灯；实现后 `:shared:feature:settings:allTests --rerun-tasks` `BUILD SUCCESSFUL`。未进行 Desktop Run 或电脑界面操作。

## v1.191：类型顺序弹窗拖拽状态机重构（2026-07-15）

状态：**实现完成并通过 settings 全测试；按用户要求未启动 Desktop Run、未控制用户电脑；Stage 8 小变更。**

用户明确反馈 v1.190 后列表内拖拽彻底失效，并要求参考媒体库排序全面重构。后续复核确认 v1.190 的实际工作区曾同时保留根节点与行/标签拖拽入口，且 display draft 在列表项移出上方区域后仍保留源卡片；这两点分别造成手势竞争/取消风险和跨区形态与真实布局不一致。v1.190 的 Desktop Run 成功结论已被用户真实复验推翻，不再作为当前验收依据。

本版只保留编辑器根 `Box` 的稳定 `pointerInput(Unit)`：列表卡片和标签只上报 bounds；按下命中时根据当前 draft 判断来源属于列表还是标签，忽略重组遗留的另一类旧 bounds；越过 Compose 触摸阈值后由根节点独占移动、结束与取消。浮动项继续使用独立 overlay，并在每次事件读取最新根节点 bounds，避免跨区重排改变弹窗布局后坐标原点过期。

拖拽草稿与展示草稿统一：指针在排序区域内时，活动项才插入列表并以透明真实高度占位；移出时立即从列表移除，下方标签流出现透明来源槽位，浮动项同步切成标签。列表插入按浮动卡片中心和 `LazyListState.layoutInfo.visibleItemsInfo` 当前行中心直接得到真实槽位；删除 v1.188/v1.189 的相邻槽位限制，避免卡片已进入第 2 项位置却不让位、继续移动后多项集中跳动。上下移动按钮仍直接修改同一个 draft 顺序，首末禁用和移除逻辑不变。

验证：新增红灯测试首先证明旧 `displayDraft` 在列表项移出后仍错误保留源项；重构后 `:shared:feature:settings:allTests --rerun-tasks` `BUILD SUCCESSFUL`。新增测试覆盖当前区域拖拽源命中、旧 bounds 过滤、列表项跨出立即变标签、标签跨入/跨出即时切换、插入索引、抓取锚点和边缘自动滚动。未进行任何桌面运行或电脑界面操作。

## v1.190：拖拽手势承载节点全面重构（2026-07-15）

状态：**实现完成并通过 settings 全测试；Desktop Run 已验证列表项可完成一次向下重排；Stage 8 小变更。**

用户反馈上一轮修改后列表内拖拽再次失效。深度排查发现，即使 `pointerInput(Unit)` 保持稳定，拖拽源仍挂在 `LazyColumn` item 上；跨区重排或边缘滚动时该 item 可能离开视口被回收，Compose 会销毁手势节点并触发取消，造成浮动项消失或顺序回滚。v1.189 中“透明源行禁用拖拽回调”的契约因此标记为 **Superseded**。

本版把唯一的按下即拖指针检测器提升到编辑器根 `Box`。列表行和待排序标签只通过 `onGloballyPositioned` 上报根坐标 bounds，根节点在按下时命中来源项并创建拖拽会话，之后持续接收移动、结束和取消事件；行重排、透明占位、浮动层和 LazyColumn 回收不再影响手势生命周期。跨区状态改为由排序列表视口 bounds 判定，标题/分割线区域不会继续触发重排；当实时可见候选暂时为空时沿用当前插入槽位，不把目标错误重置到首位。帧级单槽位门控、4.dp/帧自动滚动和拖拽期间停用 `animateItem()` 保持不变。

验证：`:shared:feature:settings:allTests --rerun-tasks` `BUILD SUCCESSFUL`；Desktop Run 在 HDR 类型顺序弹窗中将首项拖到第二项位置后，顺序由 `HDR10+ → Dolby Vision` 变为 `Dolby Vision → HDR10+`，证明列表内拖拽可启动、让位并提交结果。新增测试覆盖列表内拖拽双草稿一致、源项初始槽位和标签拖出列表后的临时项移除。

## v1.189：拖拽重排帧门控与占位手势隔离（2026-07-15，部分规则已由 v1.190 Superseded）

状态：**实现完成并通过 settings 全测试、应用层 Desktop 编译；真实设置页拖拽复验受 Desktop Run 既有 classpath 错误阻塞；Stage 8 小变更。**

用户复验 v1.188 仍出现顶部项未及时让位，继续下移后 2、3、4 项同时移动、拖拽项跳到第 4 项。深度排查确认 v1.188 的单槽位约束只限制单次 `onDrag` 回调；`detectDragGestures` 可在同一渲染帧内连续触发多个回调，多个 draft 更新会在下一帧一次性呈现，视觉上仍像跨越多个槽位。与此同时，拖拽源行仍注册自身拖拽回调，透明占位在重排过程中可能继续参与手势竞争。

本版将最新指针跟手与草稿重排拆开：普通指针事件在同一渲染帧最多提交一次重排，后续事件只更新浮动层位置与自动滚动增量；自动滚动帧仅在本帧没有普通重排时推进一个槽位。拖拽期间所有列表行停用 `animateItem()`，避免动画追赶造成编号与卡片槽位错位。**由本版提出的“透明占位行禁用拖拽回调”已由 v1.190 的根节点手势承载方案取代；帧级门控与动画停用仍然有效。**

验证：`:shared:feature:settings:allTests --rerun-tasks` 与 `:app:desktop:compileKotlin --rerun-tasks` 均 `BUILD SUCCESSFUL`。Desktop Run 已启动，但点击设置页时复现既有 `NoClassDefFoundError: me/paxton/yanamix/feature/settings/SettingsRouteKt`，因此未宣称本版动态拖拽视觉已完成运行时验收；该错误与 settings 模块独立编译通过的结果分离记录。

## v1.188：拖拽插入单槽位步进（2026-07-15）

状态：**实现完成并通过设置模块测试与三端编译；Stage 8 小变更。**

用户继续反馈：顶部列表项向下移动时，单次移动会让 2、3、4 项一起让位，拖拽项直接跳到第 4 项。

本版在原始目标索引写回 draft 前增加相邻槽位步进约束：普通指针事件按指针方向最多跨一个插入槽位；自动滚动期间允许每个滚动帧继续跨一个槽位。这样一次大幅鼠标移动不会直接跨越多个项目，用户可以在中间位置停住；向上移动同样适用。新增向下、向上单槽位步进测试。

验证：`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`。

## v1.187：拖拽插入基准点修复（2026-07-15）

状态：**实现完成并通过设置模块测试与三端编译；Stage 8 小变更。**

用户反馈拖拽顶部列表项向下插入时，第二、第三项容易同时让位，难以准确放入中间位置。

根因是插入算法直接使用鼠标指针 y。用户从卡片底部抓取时，指针相对浮动卡片视觉中心已经偏低，会在卡片本身尚未越过下一行中心前提前触发后续插入。

修复为使用浮动列表卡片中心 y：根据拖拽开始时的抓取锚点和列表项高度换算 `pointerY + (0.5 - anchorFractionY) * itemHeight`，再与实时可见行中心比较。鼠标指针 y 仍只用于边缘滚动，拖拽卡片从顶部、中部或底部抓取时共享同一插入阈值。新增回归测试验证底部抓取场景不会越过中间项。

验证：`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`。

## v1.186：拖拽边缘自动滚动速度调优（2026-07-15）

状态：**实现完成并通过设置模块测试与三端编译；Stage 8 小变更。**

用户实测反馈自动滚动触发后的速度过快。原实现最大增量为 `20.dp`/帧，该值会随显示帧率持续累积，导致列表在边缘停留时快速越过多个卡片。

本版将最大每帧步长降为 `4.dp`，继续按指针进入 48.dp 边缘区域的深度线性插值；边缘触发范围、`LazyListState.layoutInfo` 全局插入定位、离开列表/松手/取消停止条件均不变。代码旁保留“每帧步长会快速累积”的原因注释，便于后续调节。

验证：`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`。

## v1.185：自动滚动后的插入让位定位修复（2026-07-15）

状态：**实现完成并通过设置模块测试与三端编译；Stage 8 小变更。**

用户实测反馈 v1.184 加入列表边缘自动滚动后，拖拽插入让位位置不准确。

根因是旧插入算法仍统计 `onGloballyPositioned` 缓存的全部行根坐标。LazyColumn 滚动后只有可见行会更新布局，已离屏行保留旧 center y，却继续参与 `count`，因此目标索引会提前或滞后。

修复移除弹窗级 `rowBounds` 缓存和列表行外部 bounds 回调，改为每次读取 `LazyListState.layoutInfo.visibleItemsInfo` 的实时 offset；通过 stable key 将可见项映射到“移除当前拖拽项后的完整 draft”全局索引，再以当前指针相对列表视口的 y 与可见行中心决定插入位置。新增覆盖滚动视口从全局第 4 项开始时，顶部、行间和底部插入索引的纯函数测试。

验证：`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`。

## v1.184：类型顺序弹窗列表边缘自动滚动（2026-07-15）

状态：**实现完成并通过设置模块测试与三端编译；Stage 8 小变更。**

用户补充：当已排序列表超出可视区域时，拖拽到列表顶部或底部应能够触发滚动。

实现使用编辑器内已有的 `LazyListState`：指针靠近列表视口边缘时按距离计算滚动增量，由拖拽期间的逐帧循环调用 `scrollBy`；每次滚动后继续用当前根坐标指针与更新后的可见行中心重算 draft 插入位置。指针离开列表区域、松手或取消时立即清零增量，帧循环随拖拽项结束而取消。未增加候选数量、列表条数或请求超时限制。

验证：`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`。

## v1.183：类型顺序弹窗跨区占位与空态间距修复（2026-07-15）

状态：**实现完成并通过设置模块测试与三端编译；Stage 8 小变更。**

用户反馈两个运行时问题：空列表提示卡底部到分割线仍有明显空隙；从列表拖出项目变成标签时偶发浮动拖拽态消失，视觉残留在标签流中的非预期位置且无法继续交互。

根因是空态排序区域保留了不必要的最小高度，提示卡内容高度不足时底部留下额外空间；跨区拖出列表项时旧实现把透明源项追加到 `LazyColumn` 末尾，非末尾项目可能因此离开视口并被 Compose 回收，pointer input 随之取消，浮动层被清理。

修复为：空态区域取消最小高度，仅保留内容高度并收紧提示卡底部到分割线的 spacing；拖拽开始时记录列表索引，跨区后在该索引保留透明占位，重新进入列表或松手/取消时再恢复正常 draft 生命周期。该修复不改变保存门、排序算法、标签自然流位置或持久化契约。

验证：`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`。

## v1.182：类型顺序弹窗浮动拖拽项跟手（2026-07-15）

状态：**实现完成并通过 Desktop 运行时落点复验；Stage 8 小变更。**

用户继续反馈 v1.181 在跨区过程中仍会把拖拽视觉留在列表插入位置或标签流位置。实现改为编辑器根 Box 上方的独立浮动拖拽项：列表行和标签只保留透明手势占位，浮动项保存拖拽开始时的抓取锚点，按根坐标指针位置移动；进入列表区立即显示完整列表项样式，移出立即显示标签样式。draft 仍按指针 y 实时插入/重排，其他行继续使用 `animateItem()` 让位，取消和松手语义不变。

Desktop 新构建验证标签拖入列表、列表项拖出标签后的最终落点、完整性禁用提示和上下文列表重排均正常；浮动层不再依赖两个布局节点之间的形态切换。

## v1.181：类型顺序弹窗统一手势与实时位置重排（2026-07-15）

状态：**实现完成并通过 Desktop 运行时交互复验；Stage 8 小变更。**

v1.180 已让标签跨区按下即拖，但列表项的独立 `Reorderable` 手柄仍可能截获指针事件，导致从手柄拖动时没有进入跨区 draft 更新。当前将列表行、拖拽手柄和待排序标签统一到同一行级 `detectDragGestures`：按下立即开始，指针每次移动都用根坐标 y 与其他行中心计算目标位置并更新 draft；进入列表区立即显示临时列表项，移出立即恢复标签，列表位置变化使用 `LazyColumn` item animation 实时让位，取消恢复拖拽起始顺序，松手才结束临时状态。

Desktop 新构建复验：从列表拖拽手柄跨行后顺序即时变化；拖出列表后待排序标签即时恢复且保存按钮按完整性禁用；标签拖入列表中部按目标 y 插入。未改变持久化格式、保存门、上下按钮或无障碍替代路径。

## v1.180：类型顺序弹窗跨区拖拽修订（2026-07-15）

状态：**实现完成并通过 Desktop 运行时交互复验；Stage 8 小变更。**

用户实测指出 v1.179 类型顺序弹窗仍把标签拖动实现为长按，且拖入/拖出列表只有松手后才切换显示。当前交互改为 `detectDragGestures`：按下即可拖动；下半标签进入上半列表区域后立即以临时列表项显示并从标签区隐藏，移出列表区立即恢复为标签；松手才把临时项加入 draft 或把已有列表项从 draft 移除。点击标签仍作为键盘/TV/无障碍替代，列表内上下按钮和既有拖拽手柄排序继续保留。

详细比较顺序行的名称与自定义标签改用 `FlowRow.itemVerticalAlignment = Alignment.CenterVertically`，使标签与名称在同一行垂直居中，宽度不足时仍按行换行。

## v1.179：逐行分辨率、HDR 修复与 Detailed 类型顺序编辑（2026-07-15）

状态：**实现中；Stage 8 中变更增量，见 ADR-0042 v1.7。**

用户要求跨服卡片把 3840×2160/1920×1080 改为 `2160p`/`1080p`，且 Resolution criterion 直接比较该逐行数字；同时反馈卡片显示 `dolbyvision`、HDR criterion 已置顶时仍可能选中 SDR。根因契约包括无空格 Dolby Vision alias 未被旧分类覆盖，以及旧分类只取 `videoRangeType ?: videoRange` 的单字段优先语义。本版改为同时消费两个字段并由任一确认的具体 HDR 类型建立结构化分类。

固定服务器内部音频 codec 等级由“无损/有损/未识别”细分为无损、现代有损（E-AC-3/AAC/Opus）、核心有损（DTS-HD HRA/DTS Core/Vorbis）、传统有损（AC-3/MP3/MPEG Audio）、未识别、缺失。Detailed 服务器间排名另可为 HDR 与全部已识别音频 codec 保存完整自定义顺序；该顺序不进入内部音轨/source 选择，也不进入 Basic。

设置页对应两行增加编辑按钮。编辑弹窗上半展示顺序列表，下半展示尚未加入的拖动标签；支持拖入、列表重排、上下按钮与移除。空列表可保存为“使用默认”，非空时必须排列全部标签后确认按钮才可用。已保存顺序以紧凑标签跟在 criterion 名称后并按可用宽度自动换行。

## v1.178：跨服务器两阶段优选与“聚合与优选”设置子页（2026-07-15）

状态：**实现完成并通过自动化、三端编译与 Desktop 实测；Stage 8 中变更，见 ADR-0042 v1.6。**

用户确认同一服务器媒体可能存在多个版本，必须先在服务器内部固定选出代表版本，再在服务器之间按用户策略比较。服务器内部音轨严格按已保存用户偏好、应用有效默认语言组最佳、默认标记组最佳、第一条音轨分层；内部 source 固定按分辨率、HDR、帧率、视频码率、音频编码、声道、音频码率、播放方式排序。基础与详细模式均不加入视频编码，且详细顺序只控制服务器间比较，不能改变内部选优。

当前服务器由“只作上下文、不参评”修订为复用 Details 已解析的全部 source 参评；Details 等待当前 track preview 到 Ready 或最终 Unavailable 后只启动一次跨服评估，避免先排除当前服务器再重复远端解析。设置变化只对已有候选本地重排，不写回 `playbackTargetRef`、真实选轨、active server 或播放 session。

Settings 新增栈内 `AggregationSettings` 子页，迁入既有 `aggregation_enabled` 总开关，并新增默认开启的自动优选开关、Basic/Detailed 模式、三个完整基础预设、全部八项详细拖拽/上下移动顺序及恢复画质默认。关闭自动优选仍执行服务器内部版本选择并展示三栏信息，只清除星标与推荐理由；两级禁用均保留配置。导航地图先于屏幕实现完成登记，不新增顶层目的地。

最终验证：`playback-resolver/data/settings/details/app-shell` 五组 `allTests` 修复前为 `BUILD SUCCESSFUL in 55s`（185 tasks），质量检查补齐“拖拽保存失败后恢复最后成功顺序”后复跑为 `BUILD SUCCESSFUL in 10s`（181 tasks）；Android Mobile、Android TV、Desktop 编译最终为 `BUILD SUCCESSFUL in 13s`（276 tasks）。`git diff --check` 通过，未发现新增调试日志、旧 `compareNullableWhenBoth` 或代码侧当前服务器排除残留。

Desktop `:app:desktop:run` 验证 Settings 主页入口、push/back、两级禁用、三个预设、Detailed 八项、上下按钮和恢复默认。真实《魔女与使魔》S01E01 详情同时显示三台服务器海报卡：当前 `nyamedia` 以 1920×1080 SDR / h264 8079 kbps / aac stereo 胜出并同时显示主题色勾与星，`mebian` 展示完整三栏，`野草地` 显式展示缺集。完成态没有可用、可直放、自动优选或唯一可用文字标记。Computer Use 通用拖拽未触发 Compose reorder，本轮不宣称动态拖拽已自动验收；实现已复用项目现有 reorderable 范式，人工拖拽与 TV DPAD 继续保留 follow-up。

## 迁移说明

- 2026-06-24 / v1.123（原 try 分支 v1.61）：将 Stage 8 plan 中的详细执行留痕和完整 Revision History 迁移到本文件。
- 2026-07-07 / v1.126：合并 new-ui 与 try-mpv-overlay 分支，new-ui 的执行留痕（§5.5 v1.77-v1.97、§5.6 新增版本）并入本文件；try 分支 overlay 留痕 v1.56-v1.63 顺延为 v1.118-v1.125。
- 本次只调整文档组织方式，不改变 Stage 8 当前有效计划、任务范围、导航契约、模块边界或任何实现行为。

## 执行留痕

##### v1.177（2026-07-15）

状态：**降低跨服务器海报卡信息密度并统一主题化悬停反馈**（小变更）。

用户复验 v1.176 后指出完成态“可用”“可直放”胶囊和底部自动优选文字容器使卡片过于拥挤。当前服务器身份改为右上角主题色实心圆底勾图标，自动优选身份改为同位置主题色实心圆底星图标；Checking 与失败原因仍保留显式文字。当前服务器与其他可用服务器都显示分辨率、视频编码、音频三段真实信息；当前服务器直接从详情页已有 `PlayerMediaSource` 与用户选轨状态投影，不发起额外播放解析，也不制造缺失字段。

v1.176 的完成态胶囊、固定绿色优选图标、底部推荐容器和只缩放背景海报的高亮方式已废弃 / Superseded。三段图标、段间分隔线、勾与星统一使用主题色。悬停/焦点改为整张 `140.dp × 210.dp` 卡片在 rail 预留的稳定阴影空间内轻微放大并抬升阴影，放大不裁切或覆盖自身阴影，文本布局与点击语义不变。

验证：presentation 新增当前源用户选轨优先、源选轨/默认音轨回退、无源不伪造和当前卡三段信息测试；完整 `:shared:feature:details:allTests` 与 Android Mobile/TV、Desktop 编译最终 `BUILD SUCCESSFUL in 18s`，282 actionable tasks（61 executed / 221 up-to-date）。Desktop 以 `:app:desktop:run` 在 800×600 真实窗口复验《剑来》：`野草地` 当前卡显示右上角主题色勾圆标，`nyamedia` 优选卡显示主题色星圆标；两卡均显示分辨率、编码、音频三段，完成态不再出现“可用”“可直放”胶囊或自动优选文字容器。鼠标停留当前卡后整卡在稳定槽位内放大，四周阴影保持可见且旁卡不位移。Android/TV 本轮只完成编译，真机触控与 DPAD 焦点复验继续保留在 `docs/stage-follow-ups.md`。

##### v1.176（2026-07-14）

状态：**按参考图重构跨服务器海报卡的信息层级**（小变更）。

用户复验 v1.175 后指出卡片仍像同字号文本清单，视觉过于单调，并提供三张参考图：整体采用大标题、季集号、短强调线、状态胶囊和定向暗色渐变；分辨率、编码、音频采用图标 + 类别标签 + 值 + 分隔线的三段信息结构；自动优选采用独立深色强调容器与绿色确认图标。同时明确移除“唯一可用”标示。

本次保留 v1.175 的 `140.dp × 210.dp` 外框、Primary-only 海报、缺图主题底色、背景高亮缩放、当前服务器禁用和其他服务器导航边界。presentation 增加展示专用的状态类型、播放方式和三类媒体信息结构，但继续只消费 `EpisodeQualitySummary` 的真实非空字段，不在 UI 重算推荐。`EpisodeRecommendationReason.OnlyAvailable` 的文案收敛为“自动优选”/“Auto pick”，推荐身份与排序逻辑不变。

验证：定向 `:shared:feature:details:desktopTest --rerun-tasks` `BUILD SUCCESSFUL in 32s`，63 actionable tasks；完整 `:shared:feature:details:allTests` 与 Android Mobile/TV、Desktop 编译 `BUILD SUCCESSFUL in 1m 12s`，282 actionable tasks 全部执行。Desktop 800×600 真实复验《剑来》完成态：`野草地` 卡的标题、S01E01/可能是、可用/可直放胶囊、分辨率/编码/音频三段信息与绿色“自动优选”容器全部位于 `140.dp × 210.dp` 边界内；海报右侧主体比 v1.175 清晰，`nyamedia` 当前卡保留更大图片露出；“唯一可用”不再出现。Android/TV 本轮只完成编译，真机触控与 DPAD 焦点复验保留在 `docs/stage-follow-ups.md`。

##### v1.175（2026-07-14）

状态：**将详情页跨服务器同媒体卡片改为文字优先的海报背景卡**（小变更）。

用户确认“其他服务器上的同一部”卡片应使用每个服务器对应媒体自己的主海报，而不是当前媒体海报或季海报；卡片外框统一为项目既有 `140.dp × 210.dp` 海报尺寸。海报仅辅助识别，文字是第一优先内容，允许文字占据卡片大部分区域，不为露出图片而省略既有质量字段。

当前方案只从 `MediaMatch.item.images` 选择 `MediaImageKind.Primary`，不回退 Backdrop、Thumbnail 或其他服务器图片；缺图和加载失败保留主题容器底色。海报上方叠加全卡稳定暗化和下半部渐强遮罩，前景使用稳定浅色，不为每段文字增加独立半透明底板。高亮只轻微缩放背景图，卡片尺寸与文字均不位移。服务器名、SxxExx、状态、现有质量行、推荐原因和“可能是”语义全部保留；当前服务器不可点击、其他服务器导航到原 `match.ref`、自动优选纯展示等交互与播放边界不变。

##### v1.174（2026-07-14）

状态：**调整服务器 List/Grid 卡片标签空间与信息底线**（小变更）。

用户复验 List 后确认：标签列应紧跟信息列，只在标签列右侧剩余空间缩至卡片内小间距时才开始压缩；固定两行会浪费卡片纵向空间。当前规则将 v1.163-v1.166 的卡片固定两行预览标记为 Superseded：List 标签使用保留上下边距后的卡片完整高度，Grid 标签使用元数据与数量行之间的全部剩余高度，溢出仍由既有 `+N` 入口承接。List 的 Movie/Series 数量固定在信息列底部，两种模式的服务器标题统一加粗。

实现保持既有 `280.dp` List 标签首选最大宽度；信息列与标签列间距为 `8.dp`，标签列右侧仅保留 `4.dp` 卡片内视觉留白后才压缩。这些数值只控制卡片布局，不限制标签数量或长度，不截断持久化数据。

验证：新增 `listTagColumnOnlyCompressesAfterTheTrailingSpaceReachesItsReserve`，覆盖宽屏首选宽度、恰好到达右侧保留距离和再缩窄 1px 三个边界；定向 `desktopTest --rerun-tasks` `BUILD SUCCESSFUL in 53s`，51 actionable tasks。完整 `server-management:allTests` 与 Android Mobile/TV、Desktop 编译 `BUILD SUCCESSFUL in 2m 11s`，282 actionable tasks 全部执行。真实 Desktop 800×600 先后复验 List/Grid：List 的 `mebian` 标签使用三行且数量贴信息列底部；Grid 标签止于数量行上方；两种模式标题均为粗体。Android/TV 本轮只完成编译，不声称真机视觉验收。

##### v1.173（2026-07-14）

状态：**修复标签换位目标逐帧反转**（小变更，见 ADR-0046 v1.10）。

根因：旧算法从当前顺序中排除拖拽项，选择“最近的其他标签”，再把该标签映射回当前 `working` 索引。拖拽项首次跨过目标后，两者在 `working` 中交换位置；指针不动时，下一帧同一个目标标签映射出的索引随即反转，于是拖拽项被移回。连续帧在两种顺序间往返，表现为被拖拽标签严重抖动、其他标签无过渡闪现。v1.172 将问题归因于拖拽项自身 `animateBounds`，但用户复验症状完全相同，该根因判断标记为 Superseded。

修复：拖拽开始时冻结用户标签的绝对槽位 bounds；每帧按指针中心选择最近槽位索引，并将拖拽项移到该绝对索引。拖拽项继续由独立 overlay 跟手，FlowRow 内保留同尺寸占位符，其他标签与输入项继续执行 180ms bounds tween。

验证：新增连续帧回归 `frozenDragSlotsDoNotReverseTheReorderOnTheNextPointerFrame`，同一指针位置首次换位后再次计算保持同一顺序；`:shared:feature:server-management:desktopTest --rerun-tasks` `BUILD SUCCESSFUL in 35s`，51 actionable tasks。最新 Desktop 已启动并打开真实 `mebian` 标签弹窗；computer-use 通用 drag 仍无法触发 Compose 长按，因此不声称动态拖拽视觉已自动验收。

##### v1.172（2026-07-14）

状态：**修复被拖拽标签自身抖动**（小变更，见 ADR-0046 v1.9）。

根因：被拖拽标签同时接受 Flow 槽位 `animateBounds` 和 `dragTranslation` 跟手位移；换位时两个位移源同时更新，造成标签严重抖动。

修复：拖拽标签在 `isDragging` 时跳过 `animateBounds`，只由指针跟手 translation 和 1.06 scale 控制；其他用户标签、系统标签和输入项继续使用 180ms bounds tween 避让。由于 pointer input 已提升到 FlowRow 父层，移除拖拽项自身 bounds 动画不会再次取消手势。

验证：`:shared:feature:server-management:desktopTest --rerun-tasks` `BUILD SUCCESSFUL in 1m 4s`，51 actionable tasks。

##### v1.171（2026-07-14）

状态：**扩大标签拖拽范围并稳定重排避让动画**（小变更，见 ADR-0046 v1.8）。

问题：父层 pointer input 之前只挂在包住标签实际高度的 FlowRow 上，拖拽离开标签行后无法覆盖分割线下方的整个剩余弹窗区域；其他标签使用默认 bounds 弹簧，在连续换位时反复重新定向，表现为闪现、抖动而非平滑挤压。

修复：编辑内容 Column 使用剩余高度约束，ReorderableTagFlowRow 的 FlowRow 填充该内容区，父层长按拖拽因此覆盖整个区域；用户标签 bounds 仍只负责识别拖拽起点。系统标签、非拖拽用户标签和输入项的 `animateBounds` 统一使用 `BoundsTransform { _, _ -> tween(180) }`，拖拽标签继续由独立 translation/scale 控制。

验证：定向 `:shared:feature:server-management:desktopTest --rerun-tasks` `BUILD SUCCESSFUL in 29s`，51 actionable tasks；完整 `:shared:feature:server-management:allTests`、Android Mobile/TV、Desktop 编译 `BUILD SUCCESSFUL in 1m 8s`，282 actionable tasks。

##### v1.170（2026-07-14）

状态：**修复标签换位时拖拽手势退出**（小变更，见 ADR-0046 v1.7）。

根因：上一版把 `detectDragGesturesAfterLongPress` 挂在每个用户标签子项上。拖拽过程中 `working` 顺序变化会让 FlowRow 重新布局，正在拖拽的子项命中布局节点随槽位变化，Compose 取消该 pointer input 手势；表现为长按缩放正常，但即将换位时立即退出拖拽态并回到原位。

修复：将长按拖拽监听提升到整个 FlowRow 父层。`onDragStart` 只在起点位于当前用户标签 bounds 时建立拖拽状态；后续 `onDrag`、取消回滚和结束单次保存均由父层持续处理，换位时子项重排不再改变手势承载节点。`rememberUpdatedState` 确保父层协程读取当前拖拽标签与起始顺序。系统标签和输入项仍不会成为拖拽起点，既有 `dragVisualCenter` 跟手平移、1.06 放大、Lookahead 避让和用户标签最近中心目标算法保持不变。

验证：`:shared:feature:server-management:desktopTest --rerun-tasks` `BUILD SUCCESSFUL in 40s`，51 actionable tasks；完整 `:shared:feature:server-management:allTests`、Android Mobile/TV、Desktop 编译 `BUILD SUCCESSFUL in 1m 6s`，282 actionable tasks。由于 computer-use 的 `drag` API 不支持长按时长，仍不虚报真实长按自动化证据。

##### v1.169（2026-07-14）

状态：**服务器卡片标签顺序与编辑器拖拽体验修订**（小变更，见 ADR-0046 v1.6）。

根因与实现：卡片 `serverCardTagItems` 仍按 User → System 构造，导致与已修正的编辑器顺序不一致；编辑内容 Column 缺少 top padding；拖拽逻辑只更新 working list，没有给拖拽标签任何视觉 translation，因此标签看似无法移动，其他 Flow 子项也瞬间跳位。当前实现统一卡片为 System → User；弹窗增加 `spacingL` 顶部间距，并独立使用 `labelMedium + 12dp/8dp`、32dp 删除按钮与 16dp 图标，卡片紧凑尺寸不变。拖拽状态记录指针视觉中心，以“视觉中心 - 当前布局槽位中心”计算 `graphicsLayer` 位移并动画缩放到 1.06；FlowRow 放入 `LookaheadScope`，非拖拽用户标签、系统标签和输入项使用 `animateBounds` 做避让动画。排序目标 helper 只遍历当前用户标签及 bounds，指针移到标签云外时仍按最近用户标签中心选择目标，系统标签和输入项不进入持久化。

测试与真实运行：Red 阶段新增 `tagReorderTargetIndex` 后旧代码编译失败；实现后 server-management Desktop 40 项测试转绿。真实 Yanamix Desktop Grid 确认 `mebian` 卡片按“聚合/钉住 → 用户标签”显示，标签编辑弹窗首行与分割线存在明确间距，系统/用户/输入标签统一放大且顺序正确，打开弹窗无 Lookahead 运行时异常。computer-use 的通用 `drag` 不支持长按持续时间，未能触发 `detectDragGesturesAfterLongPress`，因此不虚报自动化长按排序成功；拖拽算法由纯函数边界测试、运行时组合与三端编译覆盖，保留人工长按体验复验。

验证：定向 `:shared:feature:server-management:desktopTest --rerun-tasks` 为 `BUILD SUCCESSFUL in 48s`（51 actionable tasks）；完整 `:shared:feature:server-management:allTests`、Android Mobile/TV、Desktop 编译为 `BUILD SUCCESSFUL in 1m 26s`（282 actionable tasks 全部执行）。`git diff --check` 通过，无新增 DEBUG/TODO/FIXME、标签长度/数量上限、超时、重试、截断或静默回退。

##### v1.168（2026-07-13）

状态：**标签编辑弹窗流式顺序重构**（小变更，见 ADR-0046 v1.5）。

用户要求编辑弹窗由系统标签、用户标签和标签输入项组成统一 Flow：系统标签固定在列表头部且不可调整；用户标签位于中部，可长按拖动和点击叉叉删除；输入项始终是整个列表最后一项。新建用户标签继续追加到用户标签列表末尾，因此视觉上插入输入项之前。当前计划只重构 server-management 弹窗展示与 Flow 子项顺序，复用现有 `serverCardLabels`、系统/用户 Chip 和用户标签保存事务，不修改卡片预览、领域模型、Repository 或 List/Grid 卡片布局。

实现中新增 `ServerTagEditorFlowItem.System/User/Input` presentation，`ReorderableTagFlowRow` 只为 User 分支注册 bounds、长按手势和删除按钮，系统标签与输入项无法进入用户排序。用户连续实跑指出输入框和输入后的用户标签仍明显大于系统/卡片标签：根因分别是 `BasicTextField` 默认最小测量宽度，以及编辑器用户标签原先使用 `labelLarge + 30.dp` 删除按钮。最终三类标签统一使用服务器卡片的 `labelSmall`、水平 8dp/纵向 3dp 规格；输入 Surface 由 `TextMeasurer` 按文字实宽加 16dp，用户标签删除叉局部关闭 Material 最小布局预留并使用 20dp 布局/12dp 图标。

真实 Desktop 验证：`mebian` 的系统标签“聚合/钉住”固定在头部；创建临时“测试标签”后顺序为“聚合 → 钉住 → 测试标签× → 新标签”，三类胶囊同高同字体，用户标签仅因删除叉更宽；删除成功且已恢复原始数据。最终截图：`C:\Users\52563\.codex\visualizations\2026\07\12\019f5647-ab02-7133-835a-c5a0042e7331\server-tag-editor-v168-unified-chips.png`。定向测试 `BUILD SUCCESSFUL in 17s`（51 actionable tasks），完整 `server-management:allTests` 与 Android Mobile/TV、Desktop 编译 `BUILD SUCCESSFUL in 1m 29s`（282 actionable tasks 全部执行）。

##### v1.167（2026-07-13）

状态：**服务器管理 Grid 卡片密度与标签层级调整**（小变更，见 ADR-0046 v1.4）。

用户明确只处理 Grid，并要求：卡片整体缩小；上次观看时间紧跟用户名并以 ` | ` 分隔；标签从用户名行下方固定间距开始；系统标签更醒目。当前计划将 Grid 从 240dp/176dp 调整为 220dp/160dp，元数据改为连续行，标签前固定 6dp、弹性留白移到标签之后，数量仍贴底；系统标签使用更高对比填充/边框和 SemiBold 字重。List 视图保持现状。

实现与真实验证：Grid 已使用 `GridCells.Adaptive(minSize = 220.dp)` 与 `160.dp` 等高卡片；元数据展示覆盖“用户名 + 时间”“仅用户名”“仅时间”“均无”四种组合，不生成多余分隔符。Desktop 1200×800 背景图标模式截图 `server-tags-grid-v167-1200.png` 与左侧图标模式截图 `server-tags-grid-v167-leading.png` 均确认卡片体量下降、`noxtap | 4天前` 连续显示、标签紧随元数据且数量行仍贴底，系统标签相较用户描边标签更醒目，两种 Grid 图标模式均无挤压。

验证：定向运行 `ServerCardDisplayTest` 与 `ServerUserTagsPreviewDesktopTest`，结果 `BUILD SUCCESSFUL in 43s`（55 actionable tasks）；完整运行 `:shared:feature:server-management:allTests`、Android Mobile/TV 与 Desktop 编译，结果 `BUILD SUCCESSFUL in 1m 12s`（282 actionable tasks 全部执行）。本轮没有修改 List，也没有新增标签长度/数量上限、超时、重试、截断或静默回退。

##### v1.166（2026-07-13）

状态：**服务器管理 Grid 标签垂直节奏修复**（小变更，见 ADR-0046 v1.3）。

真实 Desktop 1200×800 网格截图显示：第一张卡片的用户标签“签到”明显下沉，而同一标签云中的系统标签“聚合/钉住”上浮。根因是普通用户标签即使 `enabled=false` 仍调用 clickable `Surface` overload，Material3 为该交互组件路径保留最小触控布局空间；系统标签使用普通 Surface，二者测量高度不同。当前计划只为 Grid 启用紧凑同高标签测量和 item 垂直居中，List 不变；保持用户标签在前、系统标签在后、同一两行云、3dp 间距、176dp 高度与 240dp 最小列宽。

调研证据：`server-tags-grid-baseline-1200.png`；AndroidX Material3 官方参考 `Modifier.minimumInteractiveComponentSize()` 明确其会至少保留 48dp 布局空间。

实现与验证：Grid 调用 `ServerCardTagsPreview(compactLayout = true)`；普通用户标签改用非交互 Surface，`+N` 仅局部将 `LocalMinimumInteractiveComponentSize` 设为 `0.dp`，Contextual Flow item 改为垂直居中。Desktop 像素回归修复前边界为 `user=13..34`、`system=1..20`（中心线相差 13px），修复后通过；真实 1200×800 截图中“签到/聚合/钉住”由上下错位变为同线排列。`:shared:feature:server-management:allTests` 与 Android Mobile/TV、Desktop 编译 `BUILD SUCCESSFUL in 1m 12s`，286 actionable tasks 全部执行。

##### v1.165（2026-07-13）

状态：**标签编辑器尺寸、服务器版本、合并标签云与删除稳定性**（中变更，见 ADR-0046 v1.2）。

完成 240dp 编辑器最小高度、Emby/Jellyfin 后台版本持久化与副标题展示、用户/系统标签同一 3dp 两行云，以及 keyed immutable snapshot 删除越界修复。

##### v1.164（2026-07-13）

状态：**Desktop 标签新增后 Flow overflow composition 崩溃修复**（小变更，见 ADR-0046 v1.1）。

普通 FlowRowOverflow 已废弃 / Superseded，改用 ContextualFlowRowOverflow，避免 composition 阶段过早读取尚未初始化的 shownItemCount。

##### v1.163（2026-07-12）

状态：**服务器卡片自定义标签与标签云编辑**（中变更，见 ADR-0046）。

计划：`ServerProfile`/服务器记录新增有序 customTags，卡片在系统状态行上方以描边胶囊预览两行，原生 FlowRow overflow 生成 `+N`；Grid 保持 176dp、高度不变并将 Adaptive 最小列宽从 180dp 调整为用户确认的 240dp。卡片选项新增标签云编辑，首项输入、叉叉删除、长按二维拖动均逐项即时保存（拖动结束一次写入），失败显式回滚。编辑服务器表单删除重复钉选入口，卡片选项钉选不变。

##### v1.162（2026-07-12）

状态：**v1.161 服务器卡片实机复验修复**（小变更，见 ADR-0042 v1.5）。

根因与实现：①状态文字虽有低透明 `background`，实机对比不足且与数量仅隔 4dp，改用带 1dp outline 的半透明 `secondaryContainer` 圆形 Surface，内边距增至 8×3dp，数量行间距增至 10dp；②最近观看请求误用 `Fields=UserData` 且 `Filters=IsPlayed` 排除进行中播放，改为合法 `UserDataLastPlayedDate` 并按 DatePlayed 降序覆盖 completed/resumable；③本地自定义 Logo 在多尺寸调用点共用 constrained memory identity，先出现的小图可能被后续放大，改为 Full 原图解码，背景图同时声明 public content identity。

验证：最近观看请求测试和 Logo 解码策略测试均先红后绿；胶囊组件没有现成 Compose screenshot seam，以组件结构断言、代码审查和 Android/Desktop 编译门验证。

##### v1.161（2026-07-12）

状态：**服务器管理卡片内容行与上次观看天数增量**（小变更，见 ADR-0042 v1.4）。

实现：名称与类型保持一体标题块，用户名移至与标题留有间距的卡片内容第一行；同一行可按服务器独立偏好显示距上次观看的整天数。Grid 将半透明状态胶囊固定在倒数第二行、Movie/Series 数量固定在最后一行。上次观看复用 `MediaRepository.lastPlayedDate`，设置使用独立 key 与长度前缀 server-id set 编码；读取/请求/保存失败均保留真实状态，保存失败回滚。

##### v1.160（2026-07-12）

状态：**服务器管理 Grid 固定卡片与当前用户媒体计数增量**（中变更，见 ADR-0042 v1.3）。

实现：Grid 卡片统一固定高度，移除地址、当前使用和登录文字；类型改为副标题，每服务器独立持久化“显示用户名”，并以绿色圆点表达已保存会话而非实时在线。Emby 新增 `/Items/Counts?UserId=` 单请求契约，Movie/Series 数字固定在卡片底部，所有非数字状态显示“—”。钉选改为 Checkbox，Leading 图标缩小 25%，内容边距减半。固定尺寸所需 ellipsis 仅限制视觉呈现，不修改原始数据。 后续生产链路复核补齐 `CachingMediaRepository` 对该能力的显式委托；生产 DI 绑定该缓存仓库，缺少委托正是实际所有服务器数量恒为“—”的根因。


##### v1.155（2026-07-11）

状态：**修复 pending 推荐页 settle 完成时占位背景闪烁**（小变更缺陷修订）。

根因：previous/next/current 虽各自使用相同 `key(media.ref)`，但位于三个不同 positional 调用点。目标页仍 pending 时，settle 原子提交会将它从 next/previous 调用点卸载，再从 current 调用点挂载，正在进行的 loading composable 因此重建并重绘占位背景。

实现：三页 placement 统一由 `recommendationPagerVisiblePagePlacements` 生成，并在同一个 `forEach + key(media.ref)` sibling 集合中渲染；目标 media 从相邻角色切换为 current 时保持 Compose 节点与 pending 加载状态连续。未增加遮罩、延时或动画修改。

验证：红灯因缺少统一 placement seam 编译失败；pager 测试与 Library Android/Desktop 编译转绿：`BUILD SUCCESSFUL in 33s`，77 tasks。最终专项聚合门：`BUILD SUCCESSFUL in 1m 5s`，263 tasks；真实视觉复验待用户完成。

##### v1.154（2026-07-11）

状态：**推荐轮播启动预加载修订为磁盘并行预热、网络顺序加载**（中变更；见 ADR-0030 v1.5）。v1.153 的 `PendingWhenVisible` 动画判定继续有效，其网络/磁盘统一串行预加载调度已废弃 / Superseded。

根因：应用启动后 Coil memory 为空；原实现一次只挂载一个 `Size.ORIGINAL` 预加载，磁盘读取与解码依次推进。用户连续翻页会持续早于后台队列，因此磁盘已有的每页在首次可见时仍进入异步 pending 并播放动画。

实现：所有非当前推荐主视觉同时执行禁用 network 的 `CacheOnlyProbe`，磁盘命中直接按与可见 hero 相同的 scoped full-size key 解码进内存；probe miss 不写失败注册表。全部 probe 完成后，仅 miss 项继续按现有顺序进行标准网络预加载；当前可见页保持独立优先。

验证：调度红灯因缺少 `recommendationDiskProbeIndexes` / `recommendationNetworkPreloadIndex` 编译失败；聚焦调度测试与 Foundation/Library Android/Desktop 编译转绿：`BUILD SUCCESSFUL in 40s`，77 tasks。最终专项聚合门（含 SQLDelight migration、全部受影响测试与双平台编译）：`BUILD SUCCESSFUL in 1m 19s`，263 tasks。真实 Android/Desktop 首次连续翻页待复验。

##### v1.153（2026-07-11）

状态：**推荐轮播动画判定修订为可见时 pending**（中变更行为契约修订；v1.152/ADR-0030 v1.3 NetworkOnly 已废弃 / Superseded，见 ADR-0030 v1.4）。

最终用户契约：推荐图片在页面打开后顺序预加载；若网络/磁盘加载与解码在目标页进入可见范围前完成，翻页过程中直接无缝显示。唯一需要动画的情况是目标页可见时图片仍未完成；之后无论从网络、磁盘或本地完成，都播放一次既有过渡。

实施计划：预加载调用使用无动画 policy；可见推荐图片使用 PendingWhenVisible。同步 Coil memory hit 继续绕过异步分支直显；只有可见调用首帧未命中、实际进入 Subcompose loading 后的 success 才动画。动态取色、顺序持久化、retry/backoff、full-size identity 均不变。

实现：隐形顺序预加载使用 `Preload`（所有来源均无动画）；可见推荐图片使用 `PendingWhenVisible`。同步 memory hit 在进入异步 composable 前直接显示；若目标页可见时仍 pending，之后任一网络、磁盘或本地异步 success 均播放一次既有 300ms alpha 过渡。其他图片调用点继续使用 `Standard`。

验证：红灯因缺少 `PendingWhenVisible`/`Preload` 枚举与策略分支而编译失败；策略测试及 Foundation/Library Android/Desktop 编译聚焦转绿：`BUILD SUCCESSFUL in 35s`，74 tasks。最终专项聚合门（含 SQLDelight schema comparison、数据/图片/推荐/图标测试及双平台编译）：`BUILD SUCCESSFUL in 1m 14s`，263 tasks。真实 Android/Desktop 无缝翻页与 pending 完成过渡仍待用户复验，不报告为已通过。

##### v1.152（2026-07-11）

状态：**推荐轮播数据来源动画与页面打开持久化契约已实施自动化修订**（中变更行为契约修订；见 ADR-0030 v1.3，真实 Android/Desktop 仍待复验）。

用户决策：推荐页面打开后即开始将推荐图片持久化到本地，但保持当前页优先、后续逐张顺序请求，不改为全量 `Size.ORIGINAL` 并发下载。已加载资源翻页时直接显示；仅当用户到达的页面仍在等待网络请求时，网络完成后播放一次既有 300ms 过渡。

实现：

- `AsyncMediaImage` 新增默认 `Standard`、可选 `NetworkOnly` transition policy；默认调用点行为不变。
- `Standard` 继续使用 Coil request crossfade；`NetworkOnly` 取消 request-level 非 memory crossfade，并读取 `SuccessResult.dataSource`。
- 推荐轮播主视觉、Primary 双层、Logo 和隐形预加载统一使用 `NetworkOnly`：NETWORK 完成以 Compose alpha 播放既有 300ms 过渡，MEMORY_CACHE/MEMORY/DISK/local 直接显示。
- 预加载顺序、full-size memory/disk key、失败推进、动态取色和 retry/backoff 不变。

验证：策略红灯因缺少 `ImageTransitionPolicy`/DataSource seam 编译失败；策略测试与 Foundation/Library Android/Desktop 编译转绿：`BUILD SUCCESSFUL in 44s`，74 tasks。最终专项聚合门（含 SQLDelight migration 与全部受影响测试/双平台编译）：`BUILD SUCCESSFUL in 1m 39s`，263 tasks。

##### v1.151（2026-07-11）

状态：**推荐轮播 settle 黑闪重新打开并按 dev 差分修订**（小变更缺陷修订；v1.150“推荐视觉回归已修复”结论已废弃 / Superseded，原子 index/offset 修复与图标并发事务修复继续保留）。

用户证据：本分支修改前的 `dev` 没有该问题；当前分支在 Android 与 Desktop 均表现为当前图片短暂黑闪，随后仍显示同一图片。因此错误页闪现和平台特有 painter 均被排除。

差分根因：`dev` 在 composable remount 首帧直接用 `url + decodeClass` 查询 Coil memory cache；本分支为 server/user 隔离新增 `produceState(initialValue = null)` 异步解析 scoped identity，使已在相邻页显示并进入热缓存的同一图片，转为 current 调用点 remount 时仍先返回空占位、露出推荐区黑底，随后才解析 identity 并重新命中相同图片。

当前计划：保留 server/user memory/disk/failure 隔离与 immutable token header snapshot；缓存同一 identity revision 下已经成功解析的 `ImageSourceResolution.Ready`，让 remount 首帧同步取得 scoped key。revision 变化不得复用旧 server/user/token resolution。若该 dev 差分修复真实复验仍失败，才恢复评估统一 pager keyed call-site；禁止延迟、遮罩、禁用动画或退回 URL-only 受保护缓存键。

实施与自动化证据：

- 新增 app-lifecycle `ImageSourceResolutionCache`；只记录成功的 immutable `Ready`，失败不缓存。
- `AsyncMediaImage` 的 `produceState` 以同 revision 已解析 snapshot 作为 initial value，热 remount 首帧可直接计算 scoped memory key；首次解析路径保持异步和显式失败。
- App 在 `sidebarServersRevision` 变化时同步激活新 revision 并清除旧 snapshot；旧 revision 的迟到 suspend 结果因 revision 不匹配被拒绝写回。
- 红灯：新增测试因缺少 resolution cache/initial seam 编译失败；转绿聚焦测试 `BUILD SUCCESSFUL in 27s`，27 tasks。
- Foundation/App Shell/Library 全量测试与 Android/Desktop 编译：`BUILD SUCCESSFUL in 1m 17s`，236 tasks。
- 最终专项聚合门（含 SQLDelight migration 与全部受影响测试/双平台编译）：`BUILD SUCCESSFUL in 1m 11s`，263 tasks。
- Android/Desktop 真实黑闪复验仍待用户执行；在取得结果前不把 v1.151 报告为 runtime passed。

##### v1.150（2026-07-11）

状态：**缓存/图片审计真实运行视觉回归已完成自动化根因修复**（小变更缺陷修订；推荐页与图标管理页仍需 Android/Desktop 真实界面复验）。

问题与红灯证据：

- 推荐轮播 settle 动画结束后先更新 `currentIndex`、再把旧的整页 `dragOffsetPx` 归零；这两个状态共同决定三层页槽中心内容，分步提交会让新索引短暂继承旧 offset，使“下一张之后”的页面在中心出现一帧。新增测试先因缺少原子完成状态 seam 编译红灯。
- 图标管理页按可视区连续启动多个 `cacheIcons` 批次；仓储每批独立读取 metadata 后下载并整体写回。两个批次交错时，后完成者会用旧快照覆盖先完成者的 `localFilePath`，页面状态随返回结果在 remote/local model 间反复切换。确定性交错测试稳定失败，最终至少一个已完成图标路径重新变空。

实现：

- 新增 `RecommendationPagerPosition` / `recommendationPagerFinishedPosition`，settle 完成时通过 `Snapshot.withMutableSnapshot` 一次提交新索引与 `0f` offset；不禁用动画、不增加延时，保留三层 `key(media.ref)`、300ms crossfade 与取色契约。
- `RealIconPackRepository.cacheIcons` 使用仓储实例级 `Mutex` 串行化完整 metadata read-download-stage-commit 事务；后续批次会读取前一批已提交路径，不再发生 lost update。互斥不设置 timeout/retry，取消继续按协程语义传播。

验证：

- 红灯：推荐测试 unresolved atomic position seam；图标并发测试 `1 test completed, 1 failed`，断言最终两条路径均非空失败。
- 聚焦转绿：Library 推荐回归 + Data 并发缓存回归，`BUILD SUCCESSFUL in 41s`，66 tasks。
- 相关模块全量：Library/Icon Management/Data `allTests` + Android/Desktop compile，`BUILD SUCCESSFUL in 44s`，103 tasks。
- 最终专项聚合门（含 SQLDelight migration、Data/UI Foundation/App Shell/Settings/Library/Icon Management/Platform 测试及 Android/Desktop 编译）：`BUILD SUCCESSFUL in 1m 22s`，263 tasks。

##### v1.149（2026-07-11）

状态：**S-08 SQL 缓存增长假设已验证并修复**（小变更验证修订；真实 Android/Desktop runtime/H-01–H-04 仍未执行）。

红灯证据：同一 user scope 下，browse cache 保留 shared item，latest cache 从 removed item 替换为 current item 后，活动 query 唯一引用集合应为 2 行，但 `CachedMediaItem.countAll()` 实际为 3；测试稳定失败为 `expected:<2> but was:<3>`。这证明旧 reusable entity/image row 会随不重叠 snapshot replacement 永久线性增长，不是推测性优化。

实现：

- `CachedMediaItem.deleteUnreferencedByScope(serverId, userId)` 只删除没有任何 `CachedQueryResult` 引用的媒体实体。
- `CachedMediaImage.deleteUnreferencedByScope(serverId, userId)` 只删除没有任何 `CachedMediaItem`、`CachedLibrary` 或 `CachedGenre` owner 的图片。
- owner ID 均为 `NOT NULL`；cleanup 使用按 scope 物化的 owner ID 集合，避免对每个候选行执行相关全表扫描，不新增索引或容量阈值。
- item snapshot replacement 先完成 membership/entity/image 写入，再按相同 scope 清 entity，随后清 image；library/genre snapshot replacement 只执行通用 image owner cleanup。
- cleanup 与 snapshot write 位于同一个 SQLDelight transaction；不跨 server/user，不删除仍由另一 query 引用的 shared row。
- 未增加定期 sweeper、时间阈值、容量阈值、行数上限或静默降级。

验证：

- S-08 + library/genre image ownership 聚焦测试：`BUILD SUCCESSFUL in 21s`，36 tasks。
- `:shared:data:allTests :shared:data:verifySqlDelightMigration :shared:data:compileAndroidMain :shared:data:compileKotlinDesktop --rerun-tasks --no-configuration-cache`：`BUILD SUCCESSFUL in 31s`，57 tasks。

##### v1.148（2026-07-11）

状态：**SQLDelight migration verification 工具链阻塞已解决**（小变更验证修订；v1.147 中 migration“不可用”状态已废弃 / Superseded，真实 Android/Desktop runtime/H-01–H-04 仍未执行）。

根因：SQLDelight 2.0.2 的 `SqlDelightWorkerTask` 使用 Gradle `processIsolation`，worker JVM 由项目 `gradle/gradle-daemon-jvm.properties` 的 Amazon JDK 21 criteria 启动；worker fork options 不提供 JVM args，并且其 `java.library.path` 被清洗为 JDK/Windows 路径与工作目录 `.`。因此调用 shell 设置的 TEMP、`JAVA_TOOL_OPTIONS`、`_JAVA_OPTIONS` 或临时 PATH 均无法控制 sqlite-jdbc native extraction，xerial 首次尝试向 `C:\WINDOWS` 写入 lock/DLL 时失败，随后又因找不到同版本 `sqlitejdbc.dll` 出现 native symbol mismatch。

解决：从 Gradle 实际解析的 `sqlite-jdbc-3.45.2.0.jar` 精确提取 `org/sqlite/native/Windows/x86_64/sqlitejdbc.dll`，放入 worker 固定工作目录 `%USERPROFILE%\.gradle\workers\sqlitejdbc.dll`。xerial extraction 失败后按既有 `System.loadLibrary("sqlitejdbc")` fallback 从 worker 的 `java.library.path=.` 加载同版本 DLL，不需要管理员权限、不修改 `C:\WINDOWS` 权限、不修改业务 schema 或项目构建文件。

验证：

- `:shared:data:verifyCommonMainYanamixCacheMigration --rerun-tasks --no-configuration-cache --info`：完成 SchemaCrawler schema comparison，SQLite 3.45.2 / JDBC 3.45.2.0，`BUILD SUCCESSFUL in 49s`。
- `:shared:data:verifySqlDelightMigration --rerun-tasks --no-configuration-cache`：正式 aggregate task `BUILD SUCCESSFUL in 17s`。

注意：若清空 `%USERPROFILE%\.gradle\workers` 或升级 sqlite-jdbc，需重新从当前实际解析的 sqlite-jdbc JAR 提取同版本/同架构 DLL；禁止复制来源不明或版本不匹配的 DLL。

##### v1.147（2026-07-11）

状态：**缓存与图片加载身份、快照与生命周期审计已实施并完成可用自动化质量门**（中变更实施记录，当前有效；见 ADR-0045 与 `.trellis/tasks/07-11-cache-image-loading-audit/fix-report.md`）。

实施结果：

- SQLDelight cache 全面纳入 `serverId + userId` scope 和 canonical query identity；修正 CacheOnly、合法空快照、损坏 membership、snapshot replacement 与 stale single-flight；legacy 无法证明用户归属的 cache tables 定向重建。
- delete-server 接入 server-owned SQL cache invalidation，logout retention 保持不变；全局清理覆盖 SQL、Coil memory/disk 与 failed-image state；设置页使用真实物理字节测量并显式呈现失败、复位 busy。
- protected/public 图片统一 request identity；token 作为同次解析的 header snapshot 而不进入 cache key；memory/disk/failure、logo 与 preload 使用一致 identity，取消异常继续传播。
- 图标 pack 使用 staged file → metadata commit → unreferenced generation cleanup；失败回滚 staged files，delete 删除完整 owned pack tree；`AppFileSystem.deleteRecursively(directory, allowedRoot)` 使用 canonical strict-descendant containment 防止越界。

验证状态：affected Desktop tests、Android main compile、Desktop main compile 均通过；旧 schema fixture、缓存/图片/Settings/图标回归测试通过。SQLDelight migration Gradle task 因 isolated worker 在 schema comparison 前向 `C:\WINDOWS` 提取 SQLite JDBC native library失败而不可用，不报告通过；真实 Android/Desktop runtime、H-01–H-04 与快速滚动矩阵未执行。因此 v1.146 明确要求的 `0.dp` preload、constrained/full sizing、hero `Size.ORIGINAL`、512 MiB/25% capacity、300ms crossfade、3 次 retry/backoff 和 rail 每侧 3 项均保持不变。

本次未新增超时、重试上限、容量上限、截断或静默降级。新增的 owned-root/path validation 只约束递归删除安全边界；损坏 metadata 显式失败，正常生成路径不受影响。

##### v1.146（2026-07-11）

状态：**缓存与图片加载身份、快照与生命周期审计中变更**（中变更，当前有效；见 ADR-0045）。

背景：审计确认 SQLDelight cache 的 `CacheOnly`、empty result、user scope、完整 query key、快照替换、删除服务器失效和损坏 membership 处理存在实现偏差；Coil 受保护图片的 raw URL key、全局失败状态、clear-all ownership 与图标 pack orphan 也存在隔离或生命周期风险。

当前有效方案：

- 鉴权 SQL/query/image cache 使用 `CacheScope(serverId, userId)`；canonical query key 覆盖完整契约维度；legacy cache 无法证明 user 归属时只定向失效 cache tables。
- 内部 read result 区分 `Miss`、`Hit(value, freshness)`、`Corrupt(reason)`；`CacheOnly` 命中直接返回且零网络，miss/corrupt 显式失败；TTL、stale、logout retention 保持不变。
- library、image kinds、query membership、metadata 通过 transaction 形成 snapshot replacement；delete server 接入 cache ownership；clear UI 覆盖 SQL、Coil memory/disk 和 failed-image state，错误与 busy 状态显式。
- memory/disk/failure key 从同一 `ImageRequestIdentity(cacheScope, source, decodeClass)` 派生；不因新 consumer mount 清全局 failure。既有 ADR-0030 的 300ms crossfade、3 次 retry、可见性优先和 preload 模型保持不变。
- `0.dp` preload、constrained 画质、hero `Size.ORIGINAL`、cache capacity、loader dispose 与 stale single-flight 先测后改；不得新增无依据 timeout、上限或静默 fallback。图标 pack update/delete/metadata failure 保持旧 current 可恢复并清新 orphan。

影响边界：不新增导航 route、顶层目的地、全局 preload scheduler 或诊断 UI；不修改 12 小时 TTL、离线陈旧、logout retention、账号/Token/设置/图标配置语义。该变更需要 ADR、实现前 schema/identity contract tests、Android/Desktop 编译/测试/真实运行验证和 fix report。

##### v1.145（2026-07-10）

状态：**侧边栏服务器排序态交互与出现/消失动画增量修订**（小变更，当前有效）。

背景：v1.144 首轮实现后，用户补充确认排序态的退出边界和视觉反馈：页面内与侧边栏内空白区域的任意单击都应退出排序态；点击任意服务器也应退出排序态并继续切换；拖动后所有未拖动服务器的抖动进度必须保持一致；无钉服务器区出现首个服务器时直接使用淡入淡出；拖拽项不显示阴影，只保留轻微放大。

当前有效方案：

- 根页面内容区和侧边栏面板只监听未被子控件消费的单击；页面/侧边栏空白区域单击退出排序态，服务器条目点击由导航壳先退出排序态再继续服务器切换。服务器、导航按钮、重试和取消钉选按钮保留自身已消费的操作语义。
- 抖动动画从每个服务器条目提升到服务器区共享的 `rememberInfiniteTransition`；所有未拖拽条目读取同一个旋转值，拖拽条目旋转归零并以 `1.03x` 轻微放大，移除拖拽阴影。拖拽结束后回到同一共享动画当前相位，不为单个条目重新启动动画。
- 服务器区及其分割线在无钉服务器到出现首个钉服务器、以及最后一个钉服务器移除时使用直接 `fadeIn` / `fadeOut`；加载中的空列表切换为首批服务器时，列表本身同样使用淡入。
- 排序态取消钉选按钮仍位于服务器条目右侧，尾部安全间距纳入内容面板 `contentOverlap`，避免展开态或收起态被侧边栏边缘裁切。

历史决策标注：v1.144 修复报告中“普通页面区域的单击不退出排序态”的表述由本版本 **Superseded**；当前有效规则是页面/侧边栏空白单击退出，服务器单击退出并继续切换。

验证记录：Windows Android Studio JBR 下运行 `:shared:ui:foundation:allTests`、`:shared:feature:server-management:allTests`、`:shared:app-shell:allTests`、`:app:android-mobile:compileDebugKotlin` 与 `:app:desktop:compileKotlin --rerun-tasks`，结果 `BUILD SUCCESSFUL in 1m 1s`，288 个 actionable tasks 完成。Compose UI 真实窗口形态下的 Bottom／Rail／Side、长按拖拽、边缘裁切和动画连续性仍属于人工验证范围。

##### v1.144（2026-07-10）

状态：**侧边栏服务器由频率算法改为显式钉选与手动排序**（ADR-0044 v2.0）实施中。

背景：用户明确废弃 v1.142/v1.143 的运行时自动排序方案，要求每台服务器在编辑设置中独立控制是否钉在侧边栏，并对已钉列表提供长按拖拽、排序态快速移除、未登录保留和显式错误处理。用户特别纠正：取消当前服务器钉选只影响侧边栏成员，不能改变当前服务器状态。

当前有效方案（中变更，见 ADR-0044 v2.0；不改变 route / 顶层目的地 / 导航参数 / 模块边界）：

- `ServerRepository` 以有序钉选 ID 列表作为成员与顺序的单一事实源；登录、退出、激活、启动恢复均不改列表，删除服务器才同步剔除。运行期移除频率排序、已登录过滤和 6 台上限。
- 每服务器编辑／登录弹窗增加立即持久化的“钉在侧边栏”开关；开启追加末尾，关闭移除，失败回滚并显式报错。服务器卡片不加钉图标。
- 未登录条目保留并展示辅助状态；点击后进入服务器管理并自动打开该服务器登录弹窗，登录成功再激活。取消当前服务器钉选不清 active server、不清栈、不停播放。
- foundation 侧边栏用长按拖拽进入／继续排序；排序态显示叉快速取消钉选，拖拽松手单次持久化，失败恢复原顺序；其他导航操作退出，返回键仅退出排序态。
- 旧数据只在首次新版读取时按 v1.1 算法迁移当时可见的最多 6 台，随后清理并停止维护 `usageCount` / `lastUsedAt`。6 是旧可见状态的一次性兼容范围，不是新版运行时限制。
- 加载失败原位显示错误与重试；已有成功快照时保留列表并同时报错，禁止伪装空列表或回退旧算法。

约束守恒：所有新增用户可见文案经 `AppDisplayLanguage` 分支；不新增无依据超时、上限、重试次数、截断或静默回退。

##### v1.143（2026-07-10）

状态：**侧边栏「常用服务器」快速切换栏三项增量修订**（ADR-0044 v1.1）已完成。

背景：v1.142 落地后用户提出三项增量诉求——①「快切栏需要按照使用频率排序」（v1.0 为纯最近使用倒序，不满足）；②展开态与收起态均不显示「常用服务器」小标题，改用分割线；③切换服务器时内容区应有过渡动画（现象为「瞬间闪回加载态」）。

方案（中变更，见 ADR-0044 v1.1 §5；不新增 route / 目的地 / 参数 / 跳转，导航契约不变）：

- **排序改频率主键**：`ServerRecordDto` 新增 `usageCount: Int = 0`（`encodeDefaults=false` + 默认 0 ⇒ 旧记录零迁移）。`activateServer` `copy(usageCount+1, lastUsedAt=now)`；`login` 构造记录时 `usageCount = (previousRecord?.usageCount ?: 0) + 1`（`login` 不经 `activateServer`，两处各自 +1 不重复计数，重认证保留累计）。`recentLoggedInServers` 排序键改为 `usageCount` 倒序主键 → `lastUsedAt` 倒序 tie-break（null 最旧）。`ServerProfile` 不暴露 `usageCount`。测试重写两用例：`recentLoggedInServersSortsByFrequencyThenRecencyFiltersLoggedOutAndCaps`（频率与时间戳故意反向排列证明频率为主键 + tie-break 对 + 登出过滤 + 截断）、`activateServerIncrementsUsageCountSoServerLeadsRecentList`（用频率而非时钟断言，规避 runTest 同毫秒）。
- **去小标题改分割线**：移除 `YanamixNavigationScaffold` / `SideNavigation` / `PlacedNavigationItems` / `FrequentServersSection` 的 `frequentServersHeader` 参数与标题渲染节点；删除 `AppShellStrings.frequentServers` i18n 字段（不再有用户可见文本）。`PlacedNavigationItems` 在常用服务器区块前插入 `HorizontalDivider`（仅 `frequentServers` 非空时渲染，避免孤立分割线），展开 / 收起态一致。
- **切服过渡（Option A）**：`entry<AppRoute.Library>` 内容层包一层 `AnimatedContent`，以 `activeServer?.id` 为 `targetState`、`fadeIn(tween()) togetherWith fadeOut(tween())`。根因是 `libraryHolder` 以 `activeServer?.id` 为 `remember` key 被重建回 Loading 态，Option A 柔化闪烁；「保留旧内容直至新数据就绪」（Option B）属 Holder 生命周期改造，记入 `docs/stage-follow-ups.md` Stage 8 单独评估。

约束守恒：`usageCount` 零迁移，无新增无依据超时 / 截断 / 上限 / 重试 / 静默回退；去标题为「移除」用户可见文本、无新增；切服过渡沿用既有 tab 切换的 `AnimatedContent` + `fadeIn/fadeOut(tween())` 范式。

验证：`:shared:data:desktopTest`（`RealServerRepositoryTest` 频率排序 / 自增两用例全绿）；`:shared:ui:foundation`、`:shared:app-shell` `compileKotlinDesktop` BUILD SUCCESSFUL。

##### v1.142（2026-07-10）

状态：**侧边栏「常用服务器」快速切换栏**（ADR-0044）已完成。

背景：用户要求「在侧边栏中部现有按钮下加入新栏，用于按使用频率显示已有服务器，用于快速切换，此区域允许滚动」。既有 `SideNavigation` 中部为 `Spacer(weight=1f)`，服务器记录无「最近使用」维度，`YanamixNavigationItem` 只承载 `ImageVector` 无法表达服务器自定义图标。

方案（中变更，见 ADR-0044；不新增 route / 目的地 / 参数 / 跳转，导航契约不变）：

- **数据字段**：`ServerRecordDto` 新增 `lastUsedAt: Long? = null`（epoch 毫秒）。`encodeDefaults=false` + 默认 null ⇒ 旧记录零迁移向后兼容；排序时 null 视为最旧。写入时机 = 登录 / 显式切换（`activateServer`）/ 启动恢复，时间源复用既有 `currentEpochMs()`。
- **仓库查询**：`ServerRepository.recentLoggedInServers(limit)` 在仓库内完成「仅已登录（`session != null`）过滤 → `lastUsedAt` 倒序 → 取前 limit」，UI 只渲染。`RealServerRepository` / `FakeRepositories` / 测试用 `MemoryServerRepository` 三处实现。
- **UI 三形态单点渲染**：新增 `YanamixNavigationServerItem`（承载 `ServerCardIconSource?`）；`YanamixNavigationScaffold` / `SideNavigation` 新增 `frequentServers` / `frequentServersHeader` / `onFrequentServerSelected` 三参数，Bottom / Rail / Side 在 `SideNavigation` 单点授权（Bottom 分支回调额外关抽屉）。`PlacedNavigationItems` 中部 `Spacer(weight=1f)` 替换为有内容时 `Box(weight=1f)` 承载 `FrequentServersSection`（`verticalScroll`，标题仅展开态渲染），Settings 仍钉底部。`SideNavigationServerItem` 复用 `SideNavigationActionSurface`（`selected` 高亮当前活跃），图标 `ServerLogo`，null 回退 `Icons.Filled.Dns`。
- **接线**：`App.kt` `LaunchedEffect(activeServer)` 拉取列表并映射，`selected = server.id == activeServer?.id`；点击回调 `server → activateServer → setActiveServer → navigateTo(Library)`；启动恢复增加 `activateServer`；新增 `AppShellStrings.frequentServers`（常用服务器 / Frequent servers）两 i18n 分支。

约束守恒：`FrequentServersLimit = 6` 为用户明确要求「取最近使用的前 6 个」的唯一合法硬编码上限（代码注释 + ADR-0044 + 总结均记录）；未新增无依据超时 / 重试 / 静默回退；新增文本走 `AppDisplayLanguage` 分支。

验证：`:shared:app-shell`、`:shared:data`、`:shared:ui:foundation` `compileKotlinDesktop` BUILD SUCCESSFUL；`:shared:data:desktopTest`（新增 `recentLoggedInServers` 过滤 / 排序 / 截断 / 切换刷新 2 用例全绿）、`:shared:feature:server-management:desktopTest` 通过。

##### v1.141（2026-07-09）

状态：**手动刷新按钮按页放置改造**（ADR-0043 v1.1）已完成——取代 v1.140 落地时的「指针 / 遥控态一律右上角浮层按钮」统一放置契约。

背景：用户要求「媒体库页面的刷新按钮移动到 logo 胶囊内部右侧，做成分区胶囊；收藏、聚合历史页面刷新按钮和页面标题同行；搜索页面不需要刷新按钮」。v1.140 落地时刷新按钮为 `YanamixRefreshablePage` 内私有 `RefreshOverlayButton`，指针 / 遥控态统一叠加在页面右上角，与本次的按页放置诉求冲突。

方案（中变更，见 ADR-0043 v1.1 Revision History；不新增 route / 目的地 / 参数 / 跳转，导航契约不变）：

- **`YanamixRefreshablePage` 新增 `showOverlayButton: Boolean = true` 开关**：默认沿用右上角浮层（未自定义放置的页面行为不变）；页面自定义放置时传 `false` 抑制默认叠加。触控端下拉刷新与三平台按键触发（F5 / Menu）不变。
- **私有 `RefreshOverlayButton` 提升为公开可复用 `YanamixRefreshButton(isRefreshing, onRefresh, modifier)`**：进度指示、刷新中禁用、i18n「刷新 / Refresh」标签，供各页在自选位置渲染同一按钮。
- **媒体库**：刷新按钮移入 `ServerBadge` logo 胶囊，做成分区胶囊——原「logo + 服务器名」段保留原有点击（打开分类管理），右侧以 1dp 分隔线分出独立刷新段。`isRefreshing` 经 `(state as? LibraryUiState.Content)?.isRefreshing == true` 取值。
- **收藏 / 聚合收藏**：共享 `FavoritesHeader` 标题包进 Row，标题占 `weight(1f)`、右侧 `YanamixRefreshButton`；一处改动覆盖两页。
- **聚合历史**：标题 Text 改为标题 + 刷新按钮同行 Row。
- **搜索 / 聚合搜索**：拆除 `YanamixRefreshablePage` 包裹与 `onRefresh` 线路（搜索页不需要刷新按钮）；holder 侧 `forceRefresh()` 及其单测保留（独立测试域逻辑，非 UI 耦合，不删）。

约束守恒：未新增无依据超时 / 上限 / 重试 / 截断 / 静默回退；`showOverlayButton` 默认 true 保持既有页面行为不变；新增无障碍文案沿用 `localizedAppText` 分支。

验证：`:shared:ui:foundation`、`:shared:feature:{library,favorites,aggregate-history,search}` `compileKotlinDesktop` / `compileAndroidMain`；search 模块 `desktopTest`（forceRefresh 单测保留全绿）。

证据：`shared/ui/foundation/.../component/YanamixRefreshablePage.kt`、`shared/feature/library/.../LibraryScreen.kt`、`shared/feature/favorites/.../FavoritesRoute.kt`、`AggregateFavoritesRoute.kt`、`shared/feature/aggregate-history/.../AggregateHistoryRoute.kt`、`shared/feature/search/.../SearchRoute.kt`、`AggregateSearchRoute.kt`、`docs/adr/0043-manual-refresh-three-platform.md`。

##### v1.140（2026-07-09）

状态：**三平台手动刷新落地**（ADR-0043）已完成——ADR-0041 §5「手动刷新（触控下拉 / 指针刷新键 / TV 菜单键）走 `ForceRefresh`，绕过脏标记无条件重读」此前只有设计、无实现，本次补齐全部内容页 × 桌面 / 移动 / TV 三平台的接线。

背景：ADR-0041 定稿时手动刷新仅列为「与错误重试保持独立」的设计条目（§5），落地阶段只实现了「数据变更总线 + 可见性重读」主线（v1.136），§5 一直悬空。用户要求「调研如何合理地给本项目当前各页面添加刷新功能，桌面 / 移动 / TV」，并授权按调研自主决策。

方案（中变更，见 ADR-0043；不新增 route / 目的地 / 参数 / 跳转，导航契约不变）：

- **统一入口件 `YanamixRefreshablePage`（`shared/ui/foundation`）**：按 `LocalInputMode` 分发三平台交互——`Touch` → Material3 `PullToRefreshBox` 下拉刷新；`Pointer` → F5 键 + 右上角刷新浮层按钮；`Remote` → 遥控器菜单键 + 右上角刷新浮层按钮。仅接管 Content 态可滚动主体，Loading / Error / Empty 与页头 / 输入框 / 标签栏不包裹。
- **holder 契约 `forceRefresh()`**（区别于 `retry()`）：Content 态先置 `isRefreshing = true` 并以 `preserveOnError = current` 重读（重读期不闪 Loading）；重读失败按 ADR-0041 §4.5 保留旧内容、仅清 `isRefreshing`，不覆盖为 Error、不伪造成功；非 Content 态退化为整页 `load()` / `retry()`。缓存端点（Library / LibraryBrowse / MediaList）刷新走 `ForceRefresh` CachePolicy，实时端点（Favorites / AggregateHistory / Details / PersonDetails / Search / AggregateSearch）无条件 `load()`。
- **页面级 vs 内容级 `isRefreshing`**：收藏 / 聚合收藏为页面级（`FavoritesUiState` / `AggregateFavoritesUiState`，因多标签共享刷新态），其余为 Content 级。
- **接线覆盖 9 个 Screen**：Library、LibraryBrowser、MediaList、Search、AggregateSearch、Details、PersonDetails、Favorites、AggregateFavorites、AggregateHistory，各 Route 透传 `holder::forceRefresh`。

约束守恒：未新增无依据超时 / 上限 / 重试 / 截断 / 静默回退；刷新失败显式保留旧数据（§4.5），不注入 logger、不伪造成功；`YanamixRefreshablePage` 新增用户可见文案（刷新按钮无障碍描述）经 `localizedAppText` / `AppDisplayLanguage` 分支提供。

验证：`:shared:feature:{search,details,person-details,favorites,aggregate-history,library,library-browser}:compileKotlinDesktop` BUILD SUCCESSFUL（26s）；同组 `:compileAndroidMain` BUILD SUCCESSFUL（23s）；`:shared:feature:details:desktopTest --tests DetailsStateHolderTest` 全绿（含新增 forceRefresh 生命周期 / 失败保留旧内容 / 错误态退化整页三项）。

证据：`shared/ui/foundation/.../component/YanamixRefreshablePage.kt`、各 holder `forceRefresh()`、`docs/adr/0043-manual-refresh-three-platform.md`、`docs/fix-reports/manual-refresh-three-platform.md`。

##### v1.139（2026-07-09）

状态：**聚合收藏「集」卡改用媒体库「继续观看」卡样式**（ADR-0042 卡片观感统一续）已完成——取代 v1.138「集卡本体不变」的旧决策。

背景：用户追加要求「收藏的集卡片样式改用媒体库页面继续观看卡片的样式，主副标题内容不变」。v1.138 时聚合收藏「集」卡仅切换到 rail 呈现但保留原 16:9 本体（无进度条 / 剩余时长），与媒体库「继续观看」卡观感仍不一致。

方案（小变更，单文件 `AggregateFavoritesRoute.kt`，ADR-0042 无需改、Stage 8 范围内，不影响其它面）：

- 聚合收藏「集」rail 的卡本体由本地内联实现（16:9 Box + 标题 / 副标题）改为直接复用公共 [ContinueWatchingCard]（16:9 图 + 进度条 + 剩余时长角标 + 高亮缩放 + 视口内优先预加载）。
- **主副标题内容不变**：仍取集卡自身的 `MediaItem.episodeMainTitle()`（剧名回退集名）/ `MediaItem.episodeSubtitle()`（`SxEx · 集标题`），通过对 `toWatchHistoryCardDisplay()` 生成的展示模型 `copy(title=…, subtitle=…)` 覆写实现——即只借用继续观看卡的进度 / 图片逻辑与观感，标题文案保持收藏「集」原义。
- **收藏不显示剩余时间**：`copy(remainingLabel = null)` 置空剩余时长字段，`ContinueWatchingCard` 内部 `remainingLabel?.let { … }` 遂不渲染右下角剩余时长角标；进度条（`progressFraction`）仍保留。
- 图片预加载改用 `MediaItem.watchHistoryImageUrl()`（Primary → Thumbnail → 首个可用），与 [ContinueWatchingCard] 内部取图口径一致。
- 清理随之失效的本地实现残留：删除未再使用的 `episodeCardWidth` token 及 `AsyncMediaImage` / `cornerRadiusM` / `aspectRatio` / `background` / `clip` / `graphicsLayer` / `ContentScale` / `RoundedCornerShape` / `LaunchedEffect` / `width` / `dp` 等仅服务旧集卡本体的导入。

约束守恒：未新增无依据超时 / 上限 / 重试 / 截断 / 静默回退；`ContinueWatchingCard` 沿用 v1.138 已下沉的公共件，无新增尺寸限制；标题覆写不改变任何文案的既有 i18n 分支入口。

验证：`:shared:feature:favorites:compileKotlinDesktop` BUILD SUCCESSFUL。

证据：`shared/feature/favorites/.../AggregateFavoritesRoute.kt`（`EpisodeRail`）、`shared/ui/foundation/.../component/ContinueWatchingCard.kt`、`.../media/WatchHistoryCardDisplay.kt`。

##### v1.138（2026-07-09）

状态：**聚合模式卡片 / 标题统一**（ADR-0042 卡片观感统一）已完成——聚合搜索、聚合收藏的媒体卡与人物卡统一套用媒体库公共媒体卡（`MediaPoster`），聚合历史卡统一套用媒体库「继续观看」卡（`ContinueWatchingCard`），三聚合面（搜索 / 收藏 / 聚合历史）的分区（媒体库）标题统一加大为 `titleLarge`。

背景：用户要求（`/grilling`）「1. 聚合模式搜索结果、收藏页面的媒体卡片样式套用媒体库页面媒体卡片；2. 聚合历史页面卡片，套用媒体库页面的继续观看卡片样式；3. 收藏和聚合历史的媒体库标题加大」。原聚合三面各自维护本地卡片实现（`AggregateSearchResultCard` / `AggregateFavoritePosterCard` / 聚合历史本地 `ContinueWatchingCard`），观感与媒体库不一致，且未接入 ADR-0030 视口内优先预加载与高亮缩放。

方案（中变更，跨 3 个 feature 模块 + 下沉复用件到 `ui/foundation`，ADR-0042 无需改、Stage 8 范围内）：

- **下沉复用件到 `shared/ui/foundation`（零行为变更，测试佐证）**：
  - 图片预加载链（`RailImagePreloadLayers` / `rememberRailImageLoadState` / `RailImageLoadState` / `railPreloadIndexes` / `isRailContentLoaded` / `appendVisibleImageLoadKeys`）从 library 私有搬到 `component/RailImagePreload.kt`，逻辑逐字保留。
  - 「继续观看」卡（`ContinueWatchingCard`）+ 观看历史展示模型（`WatchHistoryCardDisplay` / `WatchHistoryNavigation` / `MediaItem.toWatchHistoryCardDisplay()` / `toWatchHistoryNavigation()` / `watchHistoryImageUrl()` / `watchHistorySectionTitle()`）从 library 私有搬到 `component/ContinueWatchingCard.kt` 与 `media/WatchHistoryCardDisplay.kt`，含完整 11 语 i18n。
  - library 改为消费公共版本、删除私有副本；对应测试从 library 迁到 foundation（`RailImagePreloadTest` / `VisibleImageLoadOrderTest` / `WatchHistoryCardDisplayTest`），全绿。
- **聚合搜索 / 收藏**：分区卡轨由 `LazyHorizontalGrid(rows=Fixed(1))` 改为 `YanamixMediaRail`（LazyRow）+ 逐项 `YanamixHighlightableCard`（高亮缩放 1.06f）包裹 `MediaPoster`（宽度统一 `posterWidth`=140dp）；媒体项带集数（仅剧集 / 季）+ 评分角标，人物项降级为无角标海报；接入视口内优先预加载。
- **聚合收藏「集」标签**：集卡本体（16:9、无进度条 / 剩余时长）**不变**，仅切换到 rail 呈现并接入高亮缩放 + 预加载。
- **聚合历史**：卡片由竖版海报改为横版「继续观看」卡（进度条 + 剩余时长 + 高亮 + 预加载）。
- **三聚合面标题**：`partition.server.name` 由 `titleMedium` 改为 `titleLarge`（22sp）；仅聚合模式，单服务器收藏页不动。

约束守恒：

- 未新增无依据超时 / 上限 / 重试 / 截断 / 静默回退；下沉件逻辑逐字保留（测试佐证零行为变更）；新增文案沿用已有 i18n 分支入口（`AppLanguageSettings.lockedDisplayLanguage`）。
- 新增尺寸 token（`continueWatchingCardWidth`=200dp / `continueWatchingCardImageHeight`=112dp，`ui/foundation` Dimens）仅沿用媒体库继续观看卡既有观感，非拍脑袋限制。

验证：`:shared:feature:search:compileKotlinDesktop`、`:shared:feature:favorites:compileKotlinDesktop`、`:shared:feature:aggregate-history:compileKotlinDesktop`、`:shared:feature:library:compileKotlinDesktop` 均 BUILD SUCCESSFUL；`:shared:ui:foundation:desktopTest` 全绿（含迁入的 3 组测试）。

证据：`shared/ui/foundation/.../component/RailImagePreload.kt`、`.../component/ContinueWatchingCard.kt`、`.../media/WatchHistoryCardDisplay.kt`、`shared/feature/{search,favorites,aggregate-history,library}/...`、`docs/adr/0042-server-aggregation-mode.md`。

##### v1.137（2026-07-09）

状态：登记**服务器聚合模式**（ADR-0042）为本阶段在做的特性，确认其 stage 归属为 Stage 8（stage-1 补充 §4 推迟项的落地）。

背景：`docs/stages/changes/aggregation-mode.md` 变更提案的 Follow-up Tasks 要求「更新 Stage Plan（本特性归属阶段）」。聚合模式改顶层目的地集合（+1 第 6 顶层 `AggregateHistory`），按 Stage 8 plan §3.1「若任何实现任务需要改 route key / route 参数 / 顶层目的地集合…先暂停该实现并按 Stage Plan 变更流程补文档」须走变更流程；变更提案已先行，本次为后续 Stage Plan 登记。

方案（中变更，文档登记，不改实现）：

- Stage 8 plan §3.1「本阶段要做」新增带 `v1.137` 版本标注的条目，说明聚合模式四界面（搜索 / 收藏 / 聚合历史 / 详情判同）、两个正交开关、第 6 顶层目的地窄屏降级、use-case 归 `shared/data`、弱键确定性判同等要点，引用 ADR-0042 与变更提案。
- 不新增 ADR（ADR-0042 已定稿并回填弱键标定结果 v1.1）；导航地图 / `03-adaptive-ui.md` v1.21 / `01-initial-project-structure.md` v1.5 / `stage-1-supplement` §4 落地入口已在本次同步。

约束守恒：

- 不聚合媒体库首页（保留 active server 模型）；不新增无依据超时 / 上限 / 重试 / 截断 / 静默回退；扇出失败显式 `Degraded(reason)`；UI 无 `if (emby)`。
- datasource-api 契约不破（强键复用 Emby 原生 `AnyProviderIdEquals`，弱键客户端判等）。

验证：文档登记不涉及代码；代码侧编译 / 测试见各 feature 模块（search / favorites / aggregate-history / details）与 `shared/data` 聚合用例的实现留痕。

证据：`docs/adr/0042-server-aggregation-mode.md`（含 Revision History v1.1）、`docs/stages/changes/aggregation-mode.md`、`docs/stages/stage-8-ui-navigation-plan.md` §3.1 v1.137。

#### 5.7 播放器进出过渡动画

##### v1.130（2026-07-07）

状态：播放器覆盖层进出过渡动画（进入横向滑入 / 退出「先卸原生窗口再滑走」）已完成，见 ADR-0033 §6 v1.5。

背景：用户观察到进出窗口化播放器页面无过渡动画，要求加横向滑动过渡。经核实桌面端播放器由两块原生 Win32 窗口构成（mpv `--wid` 子窗口经 SwingPanel 嵌入 + `SetWindowPos` 同步的透明 overlay 窗口），二者钉在屏幕坐标、不随 Compose `graphicsLayer` 变换移动，故整屏横向滑动会撕裂。

方案（用户确认「先卸原生窗口再滑走黑块」路子）：

- `App.kt` 播放器兄弟节点由 `if (playerRoute != null) { … }` 改为 `AnimatedVisibility(visible = playerRoute != null)`，`enter = slideInHorizontally`、`exit = slideOutHorizontally`。
- 关键点：`AnimatedVisibility` 内部读**实时** `playerRoute`（非退出瞬间已 null 的快照），一旦 `goBack()` 使 `playerRoute` 转 null，内部 `if (playerRoute != null)` 立即卸载 `PlayerRoute` → 触发 mpv `--wid` / overlay 原生窗口既有 `onDispose` 拆除；`AnimatedVisibility` 容器（铺不透明背景色）保持存活播完滑出动画。退出期屏幕上只剩纯 Compose 容器，无原生窗口，滑动不撕裂。
- 进入方向天然吻合：`DesktopPlayerSurfaceContent` 挂载时序本就是「主题背景 Box 先出 → 加载态 → 原生窗口后挂」，滑入期间只有 Compose 背景层，原生窗口随后才挂上。

约束守恒：

- ADR-0029 换集原地换源：`replaceCurrent` 只换 `playerOverlay` 实例、`playerRoute != null` 恒成立，`visible` 不变，`PlayerRoute` 留原 slot，不触发进出动画、不重建 mpv/surface。
- ADR-0033 v1.4 单一稳定调用点：全屏切换只改 `playerFullscreen`，`playerRoute` 引用不变，`visible` 恒 true，`PlayerRoute` 恒处同一组合位置。

验证：`:shared:app-shell` `compileKotlinDesktop` + `compileAndroidMain` 编译通过；`:shared:app-shell:allTests` 全绿（导航行为无回归）。运行期需实跑确认进出滑动观感与退出无撕裂。

证据：`docs/adr/0033-stage-8-navigation3-adoption.md` §6 v1.5、`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`。

#### 5.1 执行留痕

##### v1.2（2026-06-15）

状态：P0 文档与契约校准已完成。

已完成范围：

- adaptive UI 架构文档已存在，并补齐 `WindowSizeClass`、`LayoutProfile`、`InputMode`、`UiFormFactor`、`LocalIsTv` 与现有 adaptive 代码的迁移关系。
- wrapper 命名决策为继续沿用 `Yanamix*`，不迁移到 `App*`，因此无需新增 ADR。
- 已扫描裸 Material3 交互组件、业务 `.clickable` 与业务 Lazy 使用点，并形成 P1-P5 迁移清单。
- 当前 Stage 8 只调整导航视觉壳和 adaptive 呈现，不修改 route key、route 参数或顶层目的地契约；如后续接入缓存 route，必须先更新导航地图并重新判断 ADR 需求。

证据：

- P0 校准结果记录：`docs/stages/stage-8-p0-document-contract-calibration.md`
- adaptive UI 架构文档：`docs/architecture/03-adaptive-ui.md`
- 导航地图：`docs/architecture/01-navigation-map.md`

#### 5.2 执行留痕

<!-- v1.4: 记录 P1 foundation wrapper 完整化实现结果与验证证据。 -->
##### v1.4（2026-06-15）

状态：P1 Material3 foundation wrapper 完整化已完成。范围限定为 foundation 设计系统 API，不在 P1 直接重构 feature / app-shell / video-player-ui 页面调用点；P0 迁移清单中的业务调用收口继续按 P3 / P4 / P5 执行。

已完成范围：

- 扩展 `YanamixButton` 系列：补齐 primary、tonal、text、icon button 入口。
- 新增 `YanamixActionSurface` 与 `YanamixSurfaceContainer`，集中承载 click、enabled、role、语义描述与后续 focus 入口。
- 新增 `YanamixTextField`、`YanamixDialog`、`YanamixModalSheet` 与 `YanamixDialogActions`。
- 新增 `YanamixListItem`、`YanamixSettingsRow`、`YanamixSwitchRow`、`YanamixSelectionRow`。
- 新增 `YanamixSegmentedControl`。
- 新增 `YanamixList`、`YanamixMediaRail`、`YanamixMediaGrid`，为后续业务 Lazy 列表 / 横排 / 网格迁移提供统一 wrapper。

验证：

- Windows Gradle 命令：`.\gradlew.bat :shared:ui:foundation:allTests`，结果：`BUILD SUCCESSFUL`。
- 边界扫描：`rg -n "me\.paxton\.yanamix\.(feature|data|datasource|playback|platform)" shared\ui\foundation\src\commonMain\kotlin` 无匹配，确认 foundation 未新增 feature、data、datasource、playback 或 platform 依赖。
- 本轮未新增内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

证据：

- foundation wrapper API：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/`

#### 5.3 执行留痕

<!-- v1.5: 记录 P2 adaptive 输入模式与形态模型实现结果与验证证据。 -->
##### v1.5（2026-06-15）

状态：P2 adaptive 输入模式与形态模型已完成。范围限定为 P2 模型、CompositionLocal、入口注入和 Diagnostics 可观测项；导航 shell 视觉重构仍按 P3 执行。

已完成范围：

- 新增 `InputMode.Touch` / `Pointer` / `Remote`，并保留 `InputProfile` 作为兼容别名。
- 新增 `UiFormFactor.Handheld` / `Tablet` / `Desktop` / `Tv`。
- 新增 `AdaptiveLayoutSize`、`OrientationUi` 以及 `LocalInputMode`、`LocalAdaptiveLayoutSize`、`LocalUiFormFactor`、`LocalIsTv`、`LocalOrientationUi`。
- `YanamixApp` 增加 `inputMode` 与 `uiFormFactor` 注入参数；Android mobile 注入 `Touch` / `Handheld`，desktop 注入 `Pointer` / `Desktop`，Android TV 注入 `Remote` / `Tv`。
- Diagnostics 展示当前 window size、layout profile、input mode、layout size、form factor、TV 形态与导航形态。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:adaptive:allTests :shared:feature:diagnostics:allTests :shared:app-shell:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
  结果：均 `BUILD SUCCESSFUL`。
- 边界扫描：`rg -n "InputProfile.Touch\\)|AdaptiveScaffold\\(inputProfile|LocalInputProfile provides" shared\app-shell shared\ui\adaptive app` 无匹配，确认 app-shell 不再固定注入 `InputProfile.Touch`。
- 本轮未新增内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

证据：

- adaptive 模型与 CompositionLocal：`shared/ui/adaptive/src/commonMain/kotlin/me/paxton/yanamix/ui/adaptive/`
- 入口注入：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- Diagnostics 可观测：`shared/feature/diagnostics/src/commonMain/kotlin/me/paxton/yanamix/feature/diagnostics/DiagnosticsScreen.kt`

##### v1.12（2026-06-16）

状态：补充 Android 方向切换布局更新行为。用户要求 Android 端屏幕方向切换时不重新加载内容，只更新布局；该变更属于 Android app 入口与 adaptive 布局契约补充，不改变 route、导航状态模型或 feature 模块边界。

已完成范围：

- Android mobile `MainActivity` 在 manifest 中声明处理 `orientation`、`screenLayout`、`screenSize`、`keyboardHidden` 配置变化。
- Android TV `MainActivity` 同步声明相同配置变化处理，保持 Android 入口行为一致。
- 方向切换后保留当前 Activity 与 Compose 内容树，`AdaptiveScaffold` 继续通过窗口尺寸变化重新计算 `WindowSizeClass` 与 `OrientationUi`，从而只更新布局。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  .\gradlew.bat :app:android-mobile:processDebugMainManifest :app:android-tv:processDebugMainManifest
  ```
  结果：均 `BUILD SUCCESSFUL`。

证据：

- Android mobile manifest：`app/android-mobile/src/main/AndroidManifest.xml`
- Android TV manifest：`app/android-tv/src/main/AndroidManifest.xml`

#### 5.4 执行留痕

<!-- v1.8: 修正横屏侧边栏收起/展开说明：Rail/Side 不再表示两套侧栏组件，而是同一个左侧栏的默认收起/展开状态。 -->
<!-- v1.6: 记录 P3 导航 shell 重构实现结果与验证证据。 -->
##### v1.6（2026-06-15）

状态：P3 导航 shell 重构已完成。范围限定为导航视觉壳、adaptive 导航布局切换、push 页面统一返回入口和无服务器空态；未新增 route，未修改 `ServerManagement` / `Library` / `Search` / `Settings` 顶层 tab 语义，也未替换 ADR-0006 的 app-shell 自有导航状态。

已完成范围：

- 新增 `YanamixNavigationScaffold`、`YanamixNavigationItem`、`YanamixNavigationLayout` 与 `YanamixNavigationPlacement`，将底部导航、横屏左侧栏和竖屏完整抽屉收口到 foundation wrapper。
- `shared/app-shell` 按 `OrientationUi` 与 `AdaptiveLayoutSize` 选择底部导航或横屏左侧栏；`Rail` / `Side` 只决定横屏左侧栏的默认收起 / 展开状态。
- 竖屏底部导航只显示服务器、媒体库、缓存占位；竖屏顶部展开按钮打开完整导航抽屉，包含搜索、服务器、媒体库、缓存占位和设置。
- 横屏侧边栏顶部提供固定展开 / 收起按钮；展开时显示完整侧边栏，收起时保留左侧栏并仅显示图标，不打开抽屉、不覆盖内容区。
- 缓存入口保持显式禁用占位，不新增 `AppRoute.Cache`，点击不触发导航。
- `Details` / `Player` / `Diagnostics` 由 shell 提供统一返回 affordance。
- `Library` / `Search` 在无 active server 时展示明确空态，并提供进入服务器管理的操作。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
  结果：均 `BUILD SUCCESSFUL`。
- 边界扫描：`rg -n "NavigationBar|NavigationBarItem|AppNavigationBar|YanamixNavigationScaffold" shared\app-shell shared\ui\foundation` 显示 app-shell 只引用 `YanamixNavigationScaffold`，裸 Material3 导航组件仅存在于 foundation wrapper。
- 本轮未新增 route key、route 参数、顶层目的地、内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- app-shell 导航：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/navigation/`

##### v1.7（2026-06-15）

状态：补充 P3 横屏侧边栏顶部展开 / 收起按钮实现记录。用户指出 P3 交付遗漏侧边栏展开按钮。

已完成范围：

- 横屏侧边栏顶部增加固定展开 / 收起按钮。
- 点击展开按钮时，侧边栏从收起状态（仅图标）切换为展开状态（完整标签）。
- 点击收起按钮时，侧边栏从展开状态切换为收起状态，仅保留图标，不打开抽屉、不覆盖内容区。
- 该修正补齐 `docs/architecture/03-adaptive-ui.md` 的横屏侧边栏顶部固定展开按钮要求。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests
  ```
  结果：`BUILD SUCCESSFUL`。

证据：

- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- app-shell 导航状态：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/navigation/`

##### v1.8（2026-06-15）

状态：修正 P3 横屏侧边栏收起 / 展开实现记录。用户指出收起侧边栏行为被误实现为错误布局。

已完成范围：

- 修正文档描述：`NavigationRail` / `Side` 不再表示两套独立的侧栏组件。
- 明确横屏左侧栏是同一个组件的两种状态：展开状态显示完整标签，收起状态仅显示图标。
- 收起后左侧栏仍保留在左侧，内容区继续在右侧，不打开抽屉覆盖。
- 本次只修正文档描述和实现理解，不改变代码逻辑（代码已按正确理解实现）。

验证：

- 本次为文档修正，无需重新构建。

证据：

- 修正后的文档描述：本文件 5.4 节 v1.6 记录

##### v1.9（2026-06-16）

状态：补充 desktop 应用内窗口控制。参考 Animeko 的应用内窗口控制方向，改为隐藏系统原生标题栏，并通过 app-shell 可选标题栏槽位嵌入 Compose 标题栏、拖拽区和窗口控制按钮；不新增 route、不改变导航状态模型。

已完成范围：

- desktop 入口隐藏系统原生标题栏。
- app-shell 增加可选标题栏槽位 `windowTitleBar`。
- desktop 入口传入自绘标题栏：包含应用名称、窗口控制按钮（最小化、最大化/还原、关闭）。
- 窗口控制按钮使用 Compose 实现，调用 desktop window API 执行最小化、最大化、关闭操作。
- 标题栏与控制按钮实现限定在 `app/desktop` 与 app-shell 的 `windowTitleBar` 槽位，不把 desktop window API 泄漏到 feature。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  .\gradlew.bat :shared:app-shell:allTests
  ```
  结果：均 `BUILD SUCCESSFUL`。

证据：

- desktop 窗口控制修复记录：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`
- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- app-shell 标题栏槽位：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`

##### v1.10（2026-06-16）

状态：修正 desktop 窗口控制呈现。用户指出顶部显眼类标题栏不需要，侧边栏和页面区域应直接覆盖完整 y 轴，并要求控制组件使用系统风格。

已完成范围：

- 移除顶部整条标题栏与 app-shell 顶部高度占位。
- 改为在应用 UI 右上角叠加 Windows 系统图标字体风格的最小化、最大化/还原、关闭控制。
- 侧边栏与页面内容从 y=0 开始铺满窗口，覆盖完整 y 轴。
- 窗口控制实现继续只落在 `app/desktop` 与 app-shell 的 `windowOverlay` 可选覆盖层槽位，不把 desktop window API 泄漏到 feature。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  .\gradlew.bat :shared:app-shell:allTests
  ```
  结果：均 `BUILD SUCCESSFUL`。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- app-shell 覆盖层槽位：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`

##### v1.11（2026-06-16）

状态：补充 desktop 顶部透明窗口拖拽区。用户确认标题与控制组件效果正确后要求增加窗口可拖拽区域；该变更只影响 desktop 窗口壳。

已完成范围：

- desktop 入口在顶部叠加透明窗口拖拽区，用于无标题栏窗口移动。
- 拖拽区覆盖顶部区域，不遮挡窗口控制按钮和侧边栏展开/收起按钮。
- 拖拽实现调用 desktop window API，限定在 `app/desktop`，不改变 app-shell / feature 的平台边界。
- 保持 v1.10 的右上角控制覆盖层和完整 y 轴布局。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  ```
  结果：`BUILD SUCCESSFUL`。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`

##### v1.13（2026-06-16）

状态：修正竖屏 Android 导航呈现。用户要求竖屏 UI 安卓端侧边栏展开不能覆盖全屏，并取消竖屏 UI 安卓端标题栏；该变更只调整导航 shell 呈现，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- `YanamixNavigationScaffold` 的竖屏 `Bottom` 布局移除 `TopAppBar` 标题栏。
- 竖屏普通页面保留左上角浮层导航按钮；push 页面保留左上角浮层返回按钮。
- 竖屏导航展开改为复用定宽 `SideNavigation` 面板，不再使用 Material3 `ModalNavigationDrawer` 的全屏覆盖式呈现。
- 展开面板内仍保留搜索、服务器、媒体库、缓存占位和设置入口。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  .\gradlew.bat :app:android-tv:compileDebugKotlin
  ```
  结果：均 `BUILD SUCCESSFUL`。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.14（2026-06-16）

状态：补充侧边栏按钮与展开 / 收起动画。用户要求竖屏 UI 侧边栏展开按钮悬浮显示在左上角，展开侧边栏时和侧边栏融合，并为竖屏 UI 与横屏 UI 的侧边栏展开 / 收起添加过渡动画；该变更只调整导航 shell 视觉呈现，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 竖屏导航按钮继续悬浮在左上角；展开定宽侧边栏时，按钮位置由侧边栏顶部的展开 / 收起控制承接，避免视觉上消失。
- 竖屏定宽侧边栏出现 / 退出增加滑入滑出与淡入淡出过渡。
- 横屏侧边栏展开 / 收起增加宽度与内容尺寸过渡。
- 动画使用 Compose 默认动画规格，未新增硬编码动画时长。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.15（2026-06-16）

状态：修正竖屏标题避让与横屏侧边栏展开瞬间文本换行。用户要求任意页面的竖屏 UI 标题不能与侧边栏展开按钮重合，并修复横屏 UI 侧边栏展开时出现一瞬间文本从竖排到横排切换的问题；该变更只调整 navigation scaffold 的内容 padding 与侧边栏标签显示时机，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。横屏标签“宽度过渡完成后再显示”的实现方案已废弃 / Superseded by v1.16。

已完成范围：

- 竖屏 `Bottom` 布局在存在左上角浮层导航 / 返回按钮时，为页面内容追加顶部安全 padding；页面标题统一通过 app-shell 内容容器避让按钮，不要求每个 feature 页面自行加间距。
- 横屏侧边栏展开 / 收起仍使用宽度过渡；展开过程中先保持图标态，待侧边栏达到展开宽度后再渲染完整标签，避免标签在窄宽度下被挤压成竖排。
- 竖屏定宽侧边栏展开、横屏侧边栏宽度动画和既有导航契约保持不变。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.16（2026-06-16）

状态：调整横屏侧边栏展开文字动画。用户要求横屏 UI 侧边栏展开的文本动画效果是保持横排文字，但随着侧边栏宽度扩大逐渐伸出完整文本；该变更替代 v1.15 中“宽度过渡完成后再显示完整标签”的方案，只调整标签渲染方式，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 横屏侧边栏展开时立即渲染完整标签内容，但标签文本设置为单行、不换行，并使用裁剪溢出。
- 侧边栏宽度动画过程中，文本始终保持横排，由当前侧边栏宽度裁剪，随宽度扩大逐步露出完整文本。
- 底部导航标签保持原有多行能力，避免竖屏底部导航受横屏侧边栏动画策略影响。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.17（2026-06-16）

状态：补充横屏侧边栏收起动画与图标稳定性。用户要求横屏 UI 收起动画也要做横排文本的逐渐收入，同时修复收起时图标会弹跳一下的问题；该变更只调整侧边栏收起过渡期间的内容态与收起态图标对齐方式，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。收起态图标“起点对齐”方案已废弃 / Superseded by v1.18。

已完成范围：

- 横屏侧边栏收起宽度动画期间继续使用展开态条目内容，标签保持单行横排并随当前宽度裁剪，从而随侧边栏宽度缩小逐步收入。
- 宽度动画完成后再切回收起态图标条目，避免收起开始时文本立即消失。
- 收起态图标改为与展开态条目的图标起点对齐，不再在收起过程中按侧边栏当前宽度居中移动，避免视觉弹跳。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.18（2026-06-16）

状态：调整侧边栏收起态图标位置。用户要求侧边栏图标位于按钮居中；该变更替代 v1.17 中收起态图标起点对齐方案，只调整收起态按钮内部图标对齐方式，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 收起态 `CollapsedNavigationSurface` 内部图标改为按钮中心对齐。
- 横屏侧边栏展开 / 收起的宽度动画、横排标签裁剪收入，以及竖屏导航行为保持不变。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.19（2026-06-16）

状态：补充横屏侧边栏图标随动画同步移动。用户建议收起侧边栏时图标同步移动到按钮居中位置，打开侧边栏时也同步移动；该变更只调整侧边栏条目内部布局和宽度动画进度映射，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。图标位置由当前侧边栏宽度计算的方案已废弃 / Superseded by v1.20。

已完成范围：

- 横屏侧边栏条目改为统一的内部布局，图标位置由当前侧边栏宽度计算，在展开态图标位置与收起态按钮中心之间插值移动。
- 打开侧边栏时，图标从收起态按钮中心随宽度动画移动到展开态图标位置。
- 收起侧边栏时，图标随宽度动画移动到按钮中心；横排标签继续随宽度缩小逐步收入。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.20（2026-06-16）

状态：修正横屏侧边栏图标同步动画端点。用户明确要求展开时图标从原按钮中心位置同步略微左移到展开后位置，收起时图标从展开后位置同步右移到收起后按钮中心位置；该变更只修正图标插值端点，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 横屏侧边栏图标插值改为固定端点：收起态按钮中心使用收起宽度下的按钮中心，展开态使用展开后图标槽位中心。
- 展开过程中图标从收起态按钮中心连续左移到展开态图标槽位；收起过程中图标从展开态图标槽位连续右移到收起态按钮中心。
- 不再用当前侧边栏宽度重新计算收起态端点，避免图标在动画过程中先右移再左移或结束时弹跳。
- 横排标签逐步露出 / 收入、收起完成后图标按钮居中、竖屏导航行为保持不变。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.21（2026-06-16）

状态：补充侧边栏中段布局与竖屏展开关闭交互。用户要求侧边栏中段图标取消居中，并要求竖屏 UI 侧边栏展开时可以点击非侧边栏覆盖页面部分收起，以及在展开状态下向左滑动关闭；该变更只调整导航 shell 布局与交互，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 侧边栏中段入口不再由上下两个弹性留白垂直居中，改为紧跟顶部入口区排列。
- 底部入口继续由弹性留白推到侧边栏底部，保持设置等底部入口位置稳定。
- 竖屏 UI 侧边栏展开时，在侧边栏外的页面覆盖区增加点击关闭层，点击即可收起侧边栏。
- 竖屏 UI 展开的侧边栏支持向左水平拖动关闭。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.22（2026-06-16）

状态：细化竖屏侧边栏拖动关闭与外部点击层反馈。用户说明拖动关闭应支持长按保持，并按最后一段拖动方向决定关闭还是保持开启；点击非侧边栏区域关闭不应有焦点高亮和点击动画。该变更只调整竖屏侧边栏交互，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 竖屏侧边栏拖动时不再因为任意一次向左拖动立即关闭。
- 拖动过程中可长按或停顿保持展开，只有手势结束时才根据最后一段水平拖动方向判定。
- 最后一段水平拖动向左时关闭侧边栏；最后一段向右或没有水平拖动时保持展开。
- 非侧边栏覆盖页面区域的点击关闭层改为 pointer input 处理，不使用 Material `Surface(onClick)`，避免焦点高亮、ripple 或点击动画。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.23（2026-06-16）

状态：补充竖屏侧边栏拖动过程位置跟随。用户要求拖动过程中侧边栏要跟随；该变更只调整竖屏侧边栏拖动反馈，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 竖屏侧边栏展开后，水平拖动期间侧边栏按当前拖动偏移移动。
- 拖动偏移限制在侧边栏自身宽度范围内，避免拖出自身几何范围或向右超过打开位置。
- 松手时仍按最后一段水平拖动方向判定：最后向左关闭，最后向右或无水平拖动回到打开位置。
- 外部点击关闭层继续保持无焦点高亮、ripple 或点击动画。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.24（2026-06-16）

状态：重构 desktop 窗口控制为“保留系统窗口框架 + JNA 窗口过程接管”，替代 v1.9–v1.11 的 `undecorated` + Compose 透明拖拽方案。用户要求参考 Animeko 隐藏标题栏 / 应用内窗口控制 / 系统窗口动画的实现方法落地；该变更属于 desktop 窗口壳实现契约的中变更，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。实现范围按用户选择的“完整原生 + 几何命中”，见 ADR-0020。

已完成范围：

- desktop 入口改回标准（非 undecorated）窗口，保留 `WS_CAPTION | WS_THICKFRAME`，让 DWM 继续提供最小化 / 最大化 / 还原动画、Aero Snap、阴影与原生边缘缩放。
- 通过 JNA `SetWindowLongPtr(GWL_WNDPROC)` 安装父窗口过程：`WM_NCCALCSIZE` 返回 0 隐藏标题栏（最大化按 frame+padding 内缩），`WM_NCHITTEST` 按几何返回缩放边框 / 标题区命中码，`DwmExtendFrameIntoClientArea` 恢复阴影。
- 给填满客户区的子渲染窗口安装命中测试窗口过程：客户区返回 HTCLIENT 交给 Compose，标题区 / 缩放边框返回 HTTRANSPARENT 透传回父窗口；子窗口用纯 Win32 `EnumChildWindows` 定位，不依赖 Skiko API。
- 标题可拖拽区用几何命中：控制按钮 bounds 经 Compose `boundsInWindow` 上报为客户区保持可点击，左上角导航控件按竖屏 / 横屏固定让位。
- 控制按钮点击仍走 `WindowState` 触发原生最小化 / 最大化动画。
- version catalog 新增 `jna-platform`，`app/desktop` 依赖 `jna` + `jna-platform`；新增 `me.paxton.yanamix.window` 下的 Win32 绑定、命中状态与窗口过程实现。
- 未引入 Compose 内部反射命中、未实现 Win11 最大化按钮 snap 浮层、未做 Win10 背景擦除 workaround；安装失败时显式报错并回退系统标准标题栏，不静默吞异常。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑（窗口过程安装失败的回退已显式打印错误且回退为可见系统标题栏，属可观测行为）。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  ```
  结果：`BUILD SUCCESSFUL`。
- 运行期窗口行为需在 Windows 实跑验证（本次实现环境无 GUI，无法观察窗口动画 / 命中），验证清单见 ADR-0020 与 fix report。

证据：

- ADR：`docs/adr/0020-stage-8-windows-custom-titlebar-windowproc.md`
- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- 窗口过程实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/window/`
- fix report：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`

##### v1.25（2026-06-17）

状态：修复 v1.24 desktop 窗口控制运行期遗留问题。用户在 Windows 实跑后反馈：窗口拖拽区与边缘缩放不可用；窗口控制只有关闭有红色悬停，最小化 / 最大化无悬停反馈；两种 UI 内容与右上角窗口控制组件重合；竖屏侧边栏展开缺少遮罩且未让出底部导航栏。该变更继续落在 `app/desktop`、app-shell `windowOverlay` 与导航 shell 呈现，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界，沿用 ADR-0020 的窗口框架决策。

已完成范围：

- 点 1 / 点 2（窗口拖拽 + 边缘缩放）：v1.24 在窗口创建初期一次性查找并安装渲染子窗口命中过程；当 Compose / Skiko 重量级渲染子窗口在首帧之后才创建时，子窗口以默认过程把标题区 / 缩放边框命中返回 `HTCLIENT` 独吞鼠标，标题拖拽与原生边缘缩放全部失效。改为延迟安装：`WindowsCustomTitleBar` 提供 `ensureChildProc()`，在 `init` 与父窗口稳定收到的 `WM_WINDOWPOSCHANGED` 中重复尝试，直到成功安装一次为止；单一渲染窗口（无子窗口）时父窗口过程独立工作不受影响。
- 点 3（控制按钮悬停）：最小化 / 最大化（还原）按钮悬停背景改用 `MaterialTheme.colorScheme.onSurface` 半透明叠加（跟随浅 / 深色主题），与关闭按钮红色悬停一致提供可见反馈；移除原 10% 固定黑悬停色。
- 点 4（内容与控制组件重合）：新增 `YanamixApp.windowContentTopPadding` → `AppShell` → `YanamixNavigationScaffold.contentTopInset` 注入链；desktop 入口传入与窗口控制按钮等高的顶部 inset，横屏侧栏内容与竖屏内容均为右上角窗口控制组件让出顶部安全区。
- 点 5（竖屏侧边栏遮罩与底部导航让位）：竖屏展开侧边栏与遮罩按底部导航栏高度收底，停在底部导航栏上方；非侧边栏覆盖区域加浅灰色遮罩（半透明黑），遮罩沿用 pointer input 点击收起，不显示焦点高亮、ripple 或点击动画。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；子窗口命中过程的“重复安装直到成功一次”有明确根因（子窗口延迟创建），且为幂等的一次性安装，非无依据重试上限。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin
  ```
- 运行期窗口拖拽 / 边缘缩放 / 悬停 / 让位 / 遮罩需在 Windows 实跑确认（验证清单见 ADR-0020 与 fix report）。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- 窗口过程实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsWindowProcedure.kt`、`WindowsNativeApi.kt`
- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- app-shell 注入：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- fix report：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`

##### v1.26（2026-06-17）

状态：修复 v1.25 引入 / 暴露的两处问题。用户反馈：(1) 窗口控制按钮在横屏 / 竖屏均不可点击；(2) 竖屏侧边栏展开应覆盖底部导航栏，即侧边栏高度覆盖整个应用纵轴（推翻 v1.25 “停在底部导航栏上方”的理解）。该变更继续落在 `app/desktop`、app-shell `windowOverlay` 与导航 shell 呈现，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界，沿用 ADR-0020 窗口框架决策。

已完成范围：

- 点 1（控制按钮不可点击）：v1.25 把渲染子窗口命中过程可靠安装后，子窗口会把标题区 / 边框命中透传回父窗口；此时控制按钮能否点击取决于窗口过程能否正确把按钮区域判为客户区。问题根因为高 DPI 缩放下 Win32 `ScreenToClient` 物理像素坐标与 Compose `boundsInWindow` 上报几何不在同一坐标空间，按钮被误判为标题区而透传给系统（变成拖拽）不可点击。修复：desktop 覆盖层经 `onGloballyPositioned` 上报 Compose 覆盖层根尺寸；窗口过程对标题 / 按钮命中按 `物理客户区尺寸 / Compose 覆盖层尺寸` 实测比例把物理坐标换算回 Compose 像素再比较；缩放边框命中仍用物理坐标。尺寸未上报时按 1:1 处理（等价无缩放）。
- 点 2（竖屏侧边栏覆盖底部导航栏）：`YanamixNavigationScaffold` 竖屏 `Bottom` 布局把展开侧边栏与遮罩从 `Scaffold` 内容槽内移到 `Scaffold` 之上整窗渲染，侧边栏与遮罩铺满整个纵轴、覆盖底部导航栏；移除 v1.25 的底部导航让位 inset。遮罩浅灰色与无 ripple 点击 / 拖动收起保持不变。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；坐标换算在尺寸未上报时按 1:1 处理为明确定义行为，非静默兜底伪装。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin
  ```
- 运行期需在 Windows 实跑确认：窗口控制按钮在横屏 / 竖屏（含高 DPI）可点击且 hover 正常、标题区可拖拽、边缘可缩放；竖屏侧边栏展开覆盖底部导航栏、非侧边栏区域浅灰遮罩、点击 / 左滑收起。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- 窗口过程实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsWindowProcedure.kt`、`WindowsCaptionHitState.kt`
- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- fix report：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`

##### v1.27（2026-06-17）

状态：v1.26 后用户反馈窗口控制按钮仍无法点击、也无法触发悬停高亮（横屏 / 竖屏均如此），并提示排查是否被透明组件覆盖等渲染层级问题。复核后定位为窗口过程命中坐标的**坐标系原点错位**，与渲染层级无关；该变更继续落在 `app/desktop`，沿用 ADR-0020 决策。

已完成范围：

- 排查渲染层级：app-shell 中 `windowOverlay` 在导航 shell 之后调用，为最上层；覆盖层内仅三个控制按钮注册指针输入，空白区域不消费事件、不遮挡，确认 Compose 侧无透明组件覆盖按钮。
- 定位根因：按钮悬停与点击同时失效，说明按钮像素的鼠标事件根本没送达 Compose（被系统判为非客户区标题）。`computeHitResult` 被父窗口过程与子渲染窗口过程共用，却始终用 `ScreenToClient(parentHandle)` 换算；而 Compose `boundsInWindow`（按钮矩形）与覆盖层尺寸都相对**渲染根窗口（Skiko 子渲染窗口）客户区原点**。当子渲染窗口相对父窗口客户区存在偏移（AWT 内容面板内缩 / 下移）时，按钮矩形与命中点整体错位，按钮落到标题区判定，既不可点击也无悬停。
- 修复：`computeHitResult(lParam, target)` 改为按**实际接收 `WM_NCHITTEST` 的窗口**做 `ScreenToClient` 与客户区尺寸读取（父窗口过程传父窗口，子渲染窗口过程传子窗口，各自的 `hwnd`），使命中点与 `boundsInWindow` 原点一致；缩放边框按该窗口客户区尺寸判定；DPI 实测比例换算保留。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin :shared:ui:foundation:allTests :shared:app-shell:allTests
  ```
- 运行期需在 Windows 实跑确认：横屏 / 竖屏（含高 DPI）控制按钮可点击且悬停高亮正常、标题区可拖拽、边缘可缩放。

证据：

- 窗口过程实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsWindowProcedure.kt`
- fix report：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`

##### v1.28（2026-06-17）

状态：v1.27 后用户实测仍无效，窗口控制按钮仍无法点击且无悬停高亮。继续观察当前 Git 修改后，定位为 Compose 覆盖层虽然在最上层，但按钮矩形没有可靠发布到 Win32 命中状态；该变更继续落在 `app/desktop`，沿用 ADR-0020 决策。

已完成范围：

- 定位根因：`DesktopWindowOverlay` 原先用 `mutableStateMapOf` 收集三个按钮的 `boundsInWindow()`，再用 `SideEffect { hitState.buttonRects = buttonRects.values.toList() }` 发布给窗口过程。`onGloballyPositioned` 在布局阶段更新 map，不保证触发该 `SideEffect` 再次运行；若初次 SideEffect 发生在按钮 bounds 写入前，窗口过程会持续读取空 `buttonRects`，于是顶部控制按钮区域被判为 `HTCAPTION`，Compose 收不到鼠标移动和点击。
- 修复：按钮 `onBoundsChanged` 每次收到新矩形时直接更新本地 `mutableMapOf` 并立即写入 `hitState.buttonRects`，取消依赖 `SideEffect` 转发。这样窗口过程的按钮客户区命中数据与实际布局回调同步。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin :shared:ui:foundation:allTests :shared:app-shell:allTests
  ```
- 运行期需在 Windows 实跑确认：横屏 / 竖屏控制按钮可点击且悬停高亮正常；标题区拖拽、边缘缩放继续可用。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- fix report：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`

##### v1.29（2026-06-17）

状态：用户反馈 Android 竖屏 UI 页面内容和展开悬浮栏之间的间隙过大。复核后定位为竖屏 `YanamixNavigationScaffold` 对存在左上角悬浮导航按钮 / 返回按钮的页面内容追加了状态栏、顶部间距、按钮高度和额外底部间距；其中额外底部间距会把所有页面内容整体继续下推，导致视觉间隙偏大。该变更只调整竖屏导航 shell 的内容顶部安全空间，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- `portraitContentPadding` 的顶部预留改为状态栏高度 + 顶部间距 + 悬浮按钮高度，移除按钮下方额外 `spacingS`。
- 页面内容仍从悬浮按钮命中区域之后开始，保留“不与左上角悬浮按钮 / 返回按钮重合”的安全空间；各页面自身标题的垂直 padding 继续提供视觉呼吸感。
- `docs/architecture/03-adaptive-ui.md` 同步补充 v1.17，明确竖屏顶部安全空间应收紧到不重叠所需的最小范围。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。
- 运行期需在 Android 竖屏实跑确认：左上角悬浮按钮 / 返回按钮不遮挡页面标题，展开侧边栏仍覆盖整个应用纵轴并可点击遮罩或左滑收起，页面内容与展开悬浮栏的空白明显缩小。

证据：

- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.30（2026-06-17）

状态：用户提供对比截图后指出 v1.29 没有明显改善，实际问题是 Android 竖屏页面标题与左上角展开按钮之间仍存在过大垂直距离，而桌面端竖屏 UI 无此问题。复核后确认 v1.29 只移除了额外 `spacingS`，保留了“状态栏 + 顶部间距 + 完整 48dp 悬浮按钮高度”的内容避让；在 Android edge-to-edge 状态栏场景下，这仍会把标题下推得过多。该变更继续只调整竖屏导航 shell 的内容顶部安全空间，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- `portraitContentPadding` 改为先读取 `WindowInsets.statusBars`。
- 当状态栏 inset 大于 0dp 时，内容顶部预留改为状态栏高度 + 顶部间距 + 半个悬浮按钮高度，使标题更接近左上角展开按钮，解决 Android 竖屏截图中的大间隙。
- 当状态栏 inset 为 0dp 时，仍使用顶部间距 + 完整悬浮按钮高度，保持桌面端竖屏当前无问题的观感。
- `docs/architecture/03-adaptive-ui.md` 同步补充 v1.18，记录 v1.17 的完整按钮高度避让对 Android 仍偏保守，并标明新的当前有效策略。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。
- 运行期需在 Android 竖屏实跑确认：页面标题明显上移并接近左上角展开按钮，标题与按钮无视觉重合；桌面竖屏 UI 保持原有标题位置。

证据：

- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.38（2026-06-17）

状态：用户要求横屏 UI 下拥有返回按钮的页面不允许把返回按钮加入侧边栏，且之后除非用户指定，任何按钮不准加入侧边栏。复核发现横屏（`Rail` / `Side`）此前把页面 `backLabel` / `onBack` 传入左侧栏 `SideNavigation`、由侧栏顶部渲染返回项，且各页面自身未渲染返回按钮（如 `DetailsContent` 接收 `onBack` 但未使用），侧栏返回项是横屏唯一返回途径。按用户选择，横屏返回入口改为内容区左上角浮层（与竖屏一致）。该变更只调整横屏返回入口的呈现位置与侧边栏内容边界，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界，见 ADR-0022。

已完成范围：

- `YanamixNavigationScaffold` 横屏分支调用 `SideNavigation` 改传 `backLabel = null` / `onBack = null`，侧栏不再渲染返回项；侧栏顶部保留整宽展开 / 收起控件与导航入口。
- 横屏内容区 `BoxWithConstraints` 左上角新增返回浮层（`YanamixIconButton`）；有返回时为内容预留顶部安全空间（`contentTopInset + spacingS + PortraitNavigationActionSize`），避免页面标题与浮层重合。
- 返回浮层 `top` 锚定在 `contentTopInset`（桌面 = 标题栏高度）之下，落在 desktop 标题拖拽带以外，保证浮层可点击（见 ADR-0020）。
- `app/desktop/main.kt` 让位区注释同步更新：侧栏顶部现仅为展开 / 收起控件，`LandscapeNavReservedWidth = 220dp` 因该控件仍有效、数值不变。
- 竖屏抽屉 `SideNavigation` 仍传入 `backLabel` / `onBack`，竖屏返回呈现不变（本规则仅约束横屏）。
- 同步文档：新增 ADR-0022；`docs/architecture/03-adaptive-ui.md` 补充 v1.19；ADR-0020 追加后续修订。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令（Git Bash + Windows JBR）：
  ```bash
  MSYS_NO_PATHCONV=1 JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" ./gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  ```
  结果：`BUILD SUCCESSFUL in 57s`（`:app:desktop:compileKotlin` 执行、`:shared:app-shell:allTests` 通过）。
- 运行期需实跑确认：横屏侧边栏无返回项；横屏 Details / Player / Diagnostics 内容区左上角出现返回浮层并可返回；桌面横屏返回浮层在标题栏之下可点击、不被拖拽带吞没；页面标题不与返回浮层重合。

证据：

- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- desktop 让位区：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- ADR：`docs/adr/0022-stage-8-landscape-back-out-of-sidebar.md`、`docs/adr/0020-stage-8-windows-custom-titlebar-windowproc.md`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.39（2026-06-18）

状态：按 `docs/01-initial-project-structure.md` 的优先边界修正 desktop window chrome 实现。此前 v1.24-v1.38 把 Win32/JNA 窗口过程和窗口控制按钮视觉都放在 `app/desktop`，虽然没有泄漏 desktop window API 到 feature，但仍让 app 承载了非必要 UI 代码。用户要求按“app 只作为应用入口，UI 使用 shared 自适应 UI”拆分代码。本次属于模块边界中变更，已同步修订 ADR-0020。

已完成范围：

- 新增 `shared/ui/foundation` 的窗口控制组件：承载最小化、最大化 / 还原、关闭按钮视觉、hover、语义与 `boundsInWindow` 上报；desktop actual 保留 Segoe Fluent Icons glyph，Android actual 使用通用符号兜底以保证 common 组件可编译。
- 新增 `shared/app-shell` 的 desktop window chrome overlay：承载 `windowOverlay` 可视层组合、窗口控制顶部安全区、竖屏 / 横屏标题命中让位几何。
- `app/desktop` 精简为平台入口：创建 Compose Desktop `Window`、设置 minimum size、安装 Windows JNA / Win32 自定义标题栏、接收 shared 上报的几何并写入 `WindowsCaptionHitState`、把按钮回调适配到 `WindowState` / `exitApplication`。
- 移除 `app/desktop` 对 Compose Material3 / foundation 视觉依赖；保留 `compose.desktop.currentOs` 与 JNA / platform / datasource / backend 入口依赖。
- 删除 Android mobile / TV app 内仅用于预览的 `@Preview` root Composable，并移除 app 预览工具依赖；Android app 仍只通过 `setContent { YanamixApp(...) }` 做入口装配。
- 同步 ADR-0020：明确可视窗口 chrome 在 shared，`app/desktop` 只保留窗口和平台适配。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- 边界扫描：
  ```powershell
  rg -n "androidx\.compose\.(foundation|material3)|@Composable|@Preview|\.clickable\s*\{|Text\(|Button\(|IconButton|compose\.foundation|compose\.material3|uiToolingPreview|uiTooling" app
  ```
  结果：无匹配，确认 app 未残留扫描范围内的非必要 UI 代码 / 预览依赖。
- Windows Gradle 命令：
  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
  $env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL in 14s`；仍输出既有 Coil / Skiko 版本兼容 warning，本轮未处理该既有依赖告警。
- 运行期需在 Windows 实跑确认：窗口控制按钮视觉、hover、点击、标题拖拽、边缘缩放、高 DPI 命中仍与 v1.38 行为一致。

证据：

- shared window controls：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixWindowChrome.kt`
- shared window control glyph actuals：`shared/ui/foundation/src/desktopMain/kotlin/me/paxton/yanamix/ui/foundation/component/WindowChromeGlyphs.desktop.kt`、`shared/ui/foundation/src/androidMain/kotlin/me/paxton/yanamix/ui/foundation/component/WindowChromeGlyphs.android.kt`
- shared chrome overlay：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/DesktopWindowChromeOverlay.kt`
- desktop entry：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- ADR：`docs/adr/0020-stage-8-windows-custom-titlebar-windowproc.md`

<!-- v1.54: 记录 Android 系统返回键崩溃修复与验证证据。 -->
##### v1.54（2026-06-22）

状态：Android 系统返回键接入 app-shell 自有返回栈已完成。该变更修复 Android 端点击系统返回键时绕过 `AppNavigationState` 的问题；范围限定为 Android app 入口注入返回事件与 app-shell 导航状态可观测项，不新增 route、不修改 route 参数、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- `AppNavigationState` 新增 `canGoBack` 状态，随 push / pop / 顶层 tab 切换同步更新。
- `YanamixApp` 新增 `systemBackHandler` 可组合槽位，默认 no-op；app-shell 仅在 `canGoBack == true` 时消费系统返回。
- Android mobile 与 Android TV 入口通过已有 `androidx.activity.compose.BackHandler` 注入系统返回处理；desktop 入口保持默认 no-op。
- 新增 `AppNavigationStateTest` 覆盖 push 后可返回、返回后清空可返回状态、顶层导航清空返回栈。
- 本轮未新增内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

验证：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
```

结果：`BUILD SUCCESSFUL`。当前本机 `adb devices` 未发现连接设备，因此未能抓取真机 logcat；真机复核重点是 Android push 页面点击系统返回键后回到来源页，顶层页系统返回仍按 Android 默认行为退出。

证据：

- app-shell 返回状态：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/navigation/AppNavigationState.kt`
- app-shell 返回处理槽位：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- Android mobile 注入：`app/android-mobile/src/main/kotlin/me/paxton/yanamix/MainActivity.kt`
- Android TV 注入：`app/android-tv/src/main/kotlin/me/paxton/yanamix/MainActivity.kt`
- 回归测试：`shared/app-shell/src/commonTest/kotlin/me/paxton/yanamix/appshell/navigation/AppNavigationStateTest.kt`

<!-- v1.55: 记录 Android 返回栈 removeLast runtime 崩溃修复与字节码验证。 -->
##### v1.55（2026-06-22）

状态：修复 v1.54 后仍崩溃的真实根因。用户提供 logcat 证明页面内返回按钮和系统返回都会崩在 `AppNavigationState.goBack(AppNavigationState.kt:38)`；反汇编 Android class 后确认 `backStack.removeLast()` 被编译为 `java/util/List.removeLast()`，Android 运行时不保证该方法存在，因此主线程抛出未捕获异常并强退。

已完成范围：

- 将 `backStack.removeLast()` 改为 `backStack.removeAt(backStack.lastIndex)`，保留同样的“弹出最后一个 route”语义。
- 保留 v1.54 的 Android 系统返回接入；本次修复同时覆盖系统返回和页面内统一返回按钮，因为二者最终都调用 `AppNavigationState.goBack()`。
- 增加代码注释说明为何不能使用 `removeLast()`，避免后续重构重新引入 Android runtime 不兼容调用。
- 本轮未新增内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

验证：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :shared:app-shell:compileAndroidMain
```

随后反汇编 `AppNavigationState` 并断言输出不包含 `java/util/List.removeLast`，结果：

```text
PASS: AppNavigationState.goBack does not call java/util/List.removeLast
```

完整回归：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
```

结果：`BUILD SUCCESSFUL`。真机仍需复核点击页面内返回按钮与系统返回键均不再崩溃。

#### 5.5 执行留痕

<!-- v1.40: 记录 P4 核心浏览页面 UI 重构实现结果与验证证据。 -->
##### v1.40（2026-06-18）

状态：P4 核心浏览页面 UI 重构已完成。范围包含 Library / Search / Details 三个页面的 wrapper 迁移、布局重整、收藏功能全栈落地；未新增 route、未修改顶层目的地、未改变 ADR-0006 导航状态边界。

已完成范围：

- **收藏功能全栈建模**（Stage 8 follow-up）：
  - domain：`MediaDetail` 新增 `isFavorite: Boolean = false`；`MediaRepository` 新增 `setFavorite(ref, favorite)`。
  - datasource-api：`MediaDatasource` 新增 `setFavorite(session, ref, favorite)`。
  - emby：`EmbyEndpoint` 新增 `userFavoriteItem`；`EmbyDatasource` 实现 `POST` / `DELETE /Users/{UserId}/FavoriteItems/{Id}`；`toMediaDetail` mapper 从 `UserData.IsFavorite` 解析。
  - data：`RealMediaRepository` 实现 `setFavorite`，经 datasource 边界转发；`FakeMediaRepository` 补充空实现。
  - 同步更新所有受影响的测试 fixture（domain contract、emby placeholder/details、data fake datasource、playback use case、server repository test）。
  - 收藏请求不经过 UI 层的 `if (emby)` 判断，状态与写入经 domain/data/datasource-api 边界。

- **Library 页面重构**：
  - `LazyColumn` → `YanamixList`，`LazyRow` → `YanamixMediaRail`。
  - 媒体卡点击 `.clickable { }` → `YanamixActionSurface`，统一承载点击、enabled、语义描述与后续 focus 入口。
  - 内边距改用 foundation theme spacing tokens（`spacingL` / `spacingS`）。

- **Search 页面重构**：
  - `OutlinedTextField` → `YanamixTextField`（搜索输入框）。
  - `LazyColumn` + `.clickable` 搜索结果行 → `YanamixList` + `YanamixActionSurface`。
  - 内边距改用 foundation theme spacing tokens。

- **Details 页面重构**：
  - 布局重组：Hero（poster + 元数据）、操作按钮行（播放 + 收藏）、简介、季/集列表、外部 ID 诊断区。
  - 播放操作与收藏操作并排呈现为 `YanamixButton` + `YanamixTonalButton`。
  - 剧集列表按钮 `YanamixActionSurface` 替代 `YanamixButton`，单集长文本适应。
  - `DetailsStateHolder` 新增 `toggleFavorite()` / `clearFavoriteError()`；`DetailsUiState.Content` 增加 `favoriteError` 字段，错误显式展示不伪装成功。
  - 外部 ID 区使用 `onSurfaceVariant` 淡化处理，不竞争主要观看路径。

验证：

- Windows Gradle 全平台编译 + 测试：
  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
  $env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:library:allTests :shared:feature:search:allTests :shared:feature:details:allTests :shared:app-shell:allTests :shared:domain:allTests :shared:data:allTests :datasource:emby:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
  结果：`BUILD SUCCESSFUL`。

- 边界扫描：Library / Search / Details feature 模块无残留裸 M3 交互组件 (`OutlinedTextField` / `Button` / `Card` 等)、无 `.clickable` 调用、无裸 `LazyColumn` / `LazyRow`。

- 本轮未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

证据：

- domain model：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaDetail.kt`
- repository contract：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/repository/MediaRepository.kt`
- datasource contract：`datasource/datasource-api/src/commonMain/kotlin/me/paxton/yanamix/datasource/api/MediaDatasource.kt`
- emby endpoint：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/http/EmbyEndpoint.kt`
- emby datasource：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`
- emby mapper：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt`
- real repository：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/media/RealMediaRepository.kt`
- Library screen：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- Search screen：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt`
- Details screen：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`
- Details state holder：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsStateHolder.kt`
- Details UI state：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsUiState.kt`

<!-- v1.41: Details hero 布局重排，海报/名称/元数据/简介预览上移叠加到 hero 下边缘。 -->
##### v1.41（2026-06-19）

状态：Details 页面 hero 区域布局重排完成。属于 P4 范围内小变更，未新增 route、未修改顶层目的地、未改变 ADR-0006 导航状态边界、未触及模块边界或数据流，不建 ADR。

已完成范围：

- hero 高度比例由屏幕高度 35% 提高到 55%，为叠加内容留出空间。
- 海报、名称、年份/时长元数据、类型、简介预览从 hero 下方独立区上移，叠加到 hero 下边缘（`align(Alignment.BottomStart)`），带 start/end inset + spacingL 内边距。
- hero 内简介预览限制 3 行并 `TextOverflow.Ellipsis` 截断；完整简介仍保留在 hero 下方独立"简介"区，不截断。
- 渐变遮罩起点由 `size.height * 0.5f` 上移到 `size.height * 0.35f`，改为三段渐变（透明 → background 0.6 alpha → 完全 background），保证 hero 下边缘足够暗以承载叠加文字。
- 叠加层文字颜色显式指定浅色：标题 `Color.White`，元数据/类型 `Color.White.copy(alpha = 0.7f)`，简介预览 `Color.White.copy(alpha = 0.85f)`，避免 `onSurfaceVariant` 在暗背景上不可读。
- hero 内海报改用 `AsyncMediaImage` 直接构建 100×150dp 圆角框（沿用 `cornerRadiusM`），避免 `MediaPoster` 空 title 占位影响贴底对齐；海报图源优先 Primary，回退 Backdrop。
- 播放/收藏按钮行保留在 hero 下方，位置不变；收藏错误提示、季/集列表、外部 ID 区不变。

验证：

- Windows Gradle 编译 + details 模块测试：
  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
  $env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
  .\gradlew.bat :shared:feature:details:allTests :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL in 22s`；仍输出既有 Skiko / Coil 版本兼容 warning，本轮未处理该既有依赖告警。

- 运行期需在 Windows / Android 实跑确认：hero 区域明显加高且海报/名称/元数据/简介预览叠加在下边缘；渐变遮罩在 backdrop 场景与 primary blur 兜底场景下都保证文字可读；简介预览超 3 行显示省略号；播放/收藏按钮行仍在 hero 下方；完整简介区内容完整不截断；竖屏/横屏形态下 hero 比例都合理（横屏 55% 高度若偏高，后续按小变更补 `OrientationUi` 分支）。

- 本轮未新增超时、长度上限（3 行省略号为 UI 呈现约束，非数据截断）、条数上限、重试上限、截断、降级或静默回退逻辑。

证据：

- Details screen：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`

<!-- v1.45: 记录详情页布局重构与轨道选择持久化全栈实现结果与验证证据（对应 commit 24a0add，补 PLAN.md 第 93 行要求的执行留痕）。 -->
##### v1.45（2026-06-20）

状态：详情页布局重构与轨道选择持久化全栈实现已完成（commit `24a0add`）。架构决策见 ADR-0023，领域术语见 `CONTEXT.md`，计划见根 `PLAN.md`。本块为该实现提交补登执行留痕——实现提交本身只新增了 `PLAN.md` 与一行 `stage-follow-ups.md`，未在阶段计划留痕，此处补齐。范围跨 domain / datasource / data / playback-resolver / video-player 公共契约 / feature，未新增 route、未修改顶层目的地、未改变 ADR-0006 导航状态边界、未改变 `AppRoute.Player(ref, resume)` 路由参数契约。

已完成范围：

- **Domain（additive）**：
  - `MediaDetail` 新增 `contentRating` / `communityRating` / `genres`。
  - `SeasonSummary` 新增 `images`(Primary) / `overview`；`EpisodeSummary` 新增 `images`(Primary) / `overview` / `watchedState`。
  - `WatchedState` 新增 `lastPlayedDate`（续播目标判定）。
  - 新增 `UserTrackSelection` 与 `TrackSelectionRepository` 契约。
- **Emby datasource**：
  - DTO 新增 `OfficialRating` / `CommunityRating` / `Genres`。
  - mapper 映射分级 / 评分 / 标签、季集 Primary 图与简介、集 `watchedState` 与 `lastPlayedDate`（ISO-8601 解析失败按缺失处理，不伪造时间）。
- **Playback resolver**：`resolve` 增 `userSelection` 参数——非空直接覆盖选轨，空则走「语言偏好 > isDefault」。
- **video-player 公共契约**：`PlayerEvent.TracksChanged` 新增 `origin: TrackChangeOrigin` 与 `containsUnmappedTracks`；新增 `TrackChangeOrigin` 枚举；backend-fake 同步；backend-mpv 内部完成 ordinal→datasource id 反向映射，查不到则标记 `containsUnmappedTracks`。
- **Data 层**：新增 `RealTrackSelectionRepository`（SettingsStore JSON，key=`serverId + userId`）、`RealResolvePlaybackTargetUseCase`；`DataModule` 注册，Fake 实现供预览 / 测试；`PlaybackUseCase` 新增 `resolvePlayback`（不开会话、读选轨预览）。
- **Feature**：
  - `DetailsScreen` 重排：hero 叠加 Logo / 标题、分级·年份·评分、标签流式排布、播放按钮（进度填充）+ 分割线 + 视频 / 音频 / 字幕选择器、集卡片（缩略图 + 时长 + 播放态 + 进度 + 剩余时间）在季卡片上方、按选中季联动简介。
  - `DetailsStateHolder` 接入续播目标解析、切季联动、轨道预览与持久化、`resolvePlayback` 失败显式报错（不伪造空轨道）。
  - `PlayerPlaybackEventBridge` 仅在 `origin == User` 且无 unmapped 时回写选轨。
  - `App.kt` / `DetailsRoute` / `PlayerRoute` DI 全链路接线。

验证（依据实现提交 `24a0add` 的收尾验证记录）：

- 以下模块 `allTests` 全绿：`:shared:domain`、`:datasource:emby`、`:shared:playback:playback-resolver`、`:shared:data`(playback)、`video-player-api` / `-mpv` / `-fake`、`:shared:feature:details`、`:shared:feature:player`。
- 收尾验证暴露两处陈旧断言并修复（生产代码本身正确）：`EmbyDatasourceDetailsTest` 改为比较 `Instant` 值而非 `toString()` 原始字符串；`MpvMediaLoadingAndControlTest` 改为先 `filterIsInstance` 再 `take(2)`（User 源 `TracksChanged` 为 load 后第 5 个事件，原 `take(4)` 会丢弃）。
- `DataModuleTest` 为计划改动前干净 HEAD 即存在的失败（`CachingMediaRepository` 绑定需 `PlatformServices`，测试未更新），与本实现无关，已登记到 `stage-follow-ups.md` Stage 8。
- 本轮未新增无依据的超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

证据：

- 计划：根 `PLAN.md`；ADR：`docs/adr/0023-stage-8-details-track-selection-and-layout.md`；术语：根 `CONTEXT.md`
- domain：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/playback/UserTrackSelection.kt`、`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/repository/TrackSelectionRepository.kt`、`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaDetail.kt`、`SeasonSummary.kt`、`EpisodeSummary.kt`、`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/playback/WatchedState.kt`
- emby mapper：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt`、DTO：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/dto/EmbyItemDtos.kt`
- resolver：`shared/playback/playback-resolver/src/commonMain/kotlin/me/paxton/yanamix/playback/resolver/DefaultPlaybackResolver.kt`、`PlaybackResolver.kt`
- video-player 契约：`shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/TrackChangeOrigin.kt`、`PlayerEvent.kt`；mpv：`MpvEventAdapter.kt`、`MpvMediaLoader.kt`、`MpvMediaPlayer.kt`
- data：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealTrackSelectionRepository.kt`、`RealResolvePlaybackTargetUseCase.kt`、`ResolvePlaybackTargetUseCase.kt`、`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/DataModule.kt`
- feature：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`、`DetailsStateHolder.kt`、`DetailsPlaybackTarget.kt`、`DetailsUiState.kt`、`shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerPlaybackEventBridge.kt`

<!-- v1.46: 记录详情页四项体验修复的实现结果与验证证据。 -->
##### v1.46（2026-06-20）

状态：详情页四项体验修复已完成。该变更在 P4 Details 范围内调整 UI 呈现，并对 Source（版本）选择补充 additive 契约字段；因涉及 domain / datasource-api / data / playback-resolver / video-player-api / feature 的数据流与接口字段扩展，按中变更处理：已更新 ADR-0023 与本 Stage Plan Revision History，不改变 Stage 8 目标、不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界，也不改变 `AppRoute.Player(ref, resume)` 路由参数契约。

已完成范围：

- **Hero Logo**：`MediaImageKind` 新增 `LogoLight`；Emby `LogoLightColor` 映射到浅色 Logo；`DetailsHeroBackdrop` 按 `colorScheme.background.luminance()` 在普通 Logo / 浅色 Logo 间选择，并用 `heroHeight` / `maxWidth` 约束自适应尺寸，替代固定 320x96。
- **播放按钮**：`PlayButton` 改为单一胶囊 `Box` 自绘，进度填充在同一裁剪容器内显示，避免旧实现中进度层被不透明 Button 遮挡以及胶囊 / 圆角矩形叠加。
- **Source（版本）选择器**：删除实际难以出现的视频轨选择器门控，改为列出 `PlayerMedia.sources`；`UserTrackSelection.preferredSourceId` 持久化所选 Source，`RealPlaybackUseCase` 经 `PlaybackPreference.preferredSourceId` 传给 resolver，resolver 将匹配 source 排到首位；视频流 `title` / `bitRate` / `videoRange` 从 Emby DTO 透传到 datasource-api 与 video-player-api，用于 Source 选项展示。
- **简介位置与全文**：简介移到操作行下方、剧集列表上方；页面内展示为 4 行预览，点击后用 `ModalBottomSheet` 展示完整简介。该 4 行限制是可见 UI 预览约束，不截断数据、不影响播放/持久化路径，完整内容仍可访问。
- **研究文档**：新增 `docs/research/danmaku-engine-integration.md` 记录弹幕引擎集成调研，作为后续讨论材料，不改变本次 Details 交付范围。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:details:allTests :datasource:emby:desktopTest :shared:domain:allTests :shared:playback:playback-resolver:allTests
  ```
- 结果：`BUILD SUCCESSFUL`（验证记录见根 `PLAN.md` 与本次 fix report）。
- 追加文档检查：`git diff --cached --check` 未发现暂存区空白错误。
- 本轮未新增超时、条数上限、重试上限、静默降级或隐藏兜底；UI 预览行数与选择器标签单行省略只影响可视呈现，不改变合法内容的数据链路。

证据：

- 计划：根 `PLAN.md`
- ADR：`docs/adr/0023-stage-8-details-track-selection-and-layout.md`
- fix report：`docs/fix-reports/stage-8-details-four-experience-fixes.md`
- domain：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaImage.kt`、`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/playback/UserTrackSelection.kt`
- datasource：`datasource/datasource-api/src/commonMain/kotlin/me/paxton/yanamix/datasource/api/DatasourcePlayback.kt`、`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/dto/EmbyPlaybackDtos.kt`、`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt`、`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyPlaybackMapper.kt`
- data / resolver：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealPlaybackUseCase.kt`、`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealTrackSelectionRepository.kt`、`shared/playback/playback-resolver/src/commonMain/kotlin/me/paxton/yanamix/playback/resolver/DefaultPlaybackResolver.kt`
- feature / video-player：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`、`DetailsStateHolder.kt`、`DetailsUiState.kt`、`DetailsRoute.kt`、`shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/PlayerTrack.kt`

<!-- v1.47: 记录详情页演职人员卡片与 MediaDetail credits 数据链路。 -->
##### v1.47（2026-06-20）

状态：详情页“季”下方演职人员卡片已完成。该变更在 P4 Details 范围内补充详情信息展示，并新增 `MediaDetail.credits` / `MediaCredit` 通用字段；因涉及 domain / datasource / data fake / feature 的数据流与接口字段扩展，按中变更处理：已更新 ADR-0023、本 Stage Plan Revision History 与 Emby 协议文档，不改变 Stage 8 目标、不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界，也不改变 `AppRoute.Player(ref, resume)` 路由参数契约。

已完成范围：

- **Domain**：`MediaDetail` 新增 `credits: List<MediaCredit>`，`MediaCredit` 承载姓名、职责、类别与可选头像，默认空列表兼容既有调用方。
- **Emby datasource**：`EmbyBaseItemDto` 增加 `People` / `EmbyPersonDto`；详情读取按协议文档使用 `GET /Users/{UserId}/Items?Ids=...&Fields=...,People&EnableUserData=true`，不把 `Fields=People` 猜测性挂到 `/Users/{UserId}/Items/{Id}`；mapper 将 `Name / Role / Type / PrimaryImageTag` 映射为通用 `MediaCredit`。
- **Fake data**：补充 fake `MediaDetail.credits`，无真实服务器时也能查看新卡片行。
- **Details UI**：在“季”横排卡片下方新增“演职人员”横排；电影没有“季”时仍在详情信息流中展示该区块；无头像人物显示“无图”占位，不伪造图片。
- **文档**：ADR-0023 补充“详情演职人员映射”；`docs/protocols/01-emby.md` 记录 Stage 8 People 字段读取路径。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:domain:allTests :datasource:emby:allTests :shared:data:compileKotlinDesktop :shared:feature:details:allTests --console=plain
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --console=plain
  git diff --check
  ```
- 结果：两条 Gradle 命令均 `BUILD SUCCESSFUL`；`git diff --check` 无空白错误，仅提示 Windows 工作区 LF/CRLF 转换 warning。
- 本轮未新增超时、条数上限、重试上限、文本长度截断、静默降级或隐藏兜底。

证据：

- ADR：`docs/adr/0023-stage-8-details-track-selection-and-layout.md`
- Emby 协议：`docs/protocols/01-emby.md`
- domain：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaDetail.kt`、`MediaCredit.kt`
- datasource：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`、`dto/EmbyItemDtos.kt`、`mapper/EmbyMediaMapper.kt`
- data fake：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/fake/FakeRepositories.kt`
- feature：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`

<!-- v1.48: 记录应用展示语言占位与演职人员标签语言来源。 -->
##### v1.48（2026-06-20）

状态：设置页应用语言占位与演职人员标签语言来源已完成。该变更在 P4/P5 范围内补充 Settings 与 Details 的共享应用展示语言入口，并新增 `AppDisplayLanguage` / `AppLanguageSettings`；因涉及 domain / settings feature / details feature 的数据流与接口字段扩展，按中变更处理：已更新 ADR-0023 与本 Stage Plan Revision History，不改变 Stage 8 目标、不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- **Domain**：新增 `AppDisplayLanguage`、`AppDisplayLanguageOption` 与 `AppLanguageSettings`；当前 `lockedDisplayLanguage` 固定为 `SimplifiedChinese (zh-Hans)`，并列出常见应用语言选项。
- **Settings**：设置页新增“应用语言”行；弹窗展示常见语种，但所有应用语言选项禁用，当前选中“简体中文”，点击不会改变状态、不写入 `SettingsStore`。
- **Details**：演职人员 `category` 标签通过当前应用展示语言格式化；简体中文下显示 `演员 / 导演 / 编剧 / 制片 / 客串`，未知 category 保留原值。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:domain:allTests :shared:feature:settings:allTests :shared:feature:details:allTests --console=plain
  ```
- 结果：`BUILD SUCCESSFUL`。
- 本轮未新增超时、条数上限、重试上限、文本长度截断、静默降级或隐藏兜底；“应用语言锁定简体中文”是本次用户明确要求的当前行为。

证据：

- ADR：`docs/adr/0023-stage-8-details-track-selection-and-layout.md`
- domain：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/settings/AppDisplayLanguage.kt`
- settings：`shared/feature/settings/src/commonMain/kotlin/me/paxton/yanamix/feature/settings/SettingsScreen.kt`、`SettingsStateHolder.kt`、`SettingsUiState.kt`
- details：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`

<!-- v1.50: 媒体库卡片缩略图、缓存清理功能、字幕轨道语言摘要。 -->
##### v1.50（2026-06-21）

状态：媒体库分类栏缩略图、设置页缓存清理功能和详情页字幕轨道语言摘要已完成。变更跨 P4（Library / Details）与 P5（Settings），同时涉及 domain / datasource / data / foundation；未新增 route、未修改顶层目的地、未改变 ADR-0006 导航状态边界。

已完成范围：

- **Domain**：`LibrarySummary` 新增 `images: List<MediaImage>` 字段，支持媒体库级图片元数据。
- **Emby datasource**：
  - `EmbyDatasource.getLibraries` 请求新增 `EnableImages`、`EnableImageTypes`、`Fields=PrimaryImageAspectRatio,ImageTags` 参数。
  - `EmbyMediaMapper.toLibrarySummary` 新增 `imageUrlFactory` 参数并映射库图片。
- **Data 层**：
  - `CacheMappers.CachedLibrary.toDomain` 新增 images 参数并读取缓存图片。
  - `CachingMediaRepository.readCachedLibraries` 批量读取库图片缓存；`cacheLibraries` 写入库图片。
  - SQLDelight：`CacheMetadata.sq`、`CachedLibrary.sq`、`CachedMediaImage.sq`、`CachedMediaItem.sq`、`CachedQueryResult.sq` 新增 `deleteAll` 查询；`CachedLibrary`、`CachedMediaImage`、`CachedMediaItem` 新增 `countAll` 查询。
  - 新增 `CacheCleaner`：统一清理 SQL 缓存（事务内清空所有表）与 Coil 磁盘图片缓存，并提供 `totalSizeBytes()` 估算（图片磁盘缓存 + 数据库记录数 × 200B）。
- **App-shell**：
  - `DiskCache` 实例提升为 `remember` 级别，传入 `CacheCleaner` 构造。
  - `SettingsRoute` 注入 `cacheCleaner`。
- **Feature Library**：
  - `CategoryRail` 重构为带缩略图的卡片式布局（180dp × 100dp + 库名）；优先使用 Primary 图，无图时显示 `surfaceVariant` 占位背景。
- **Feature Details**：
  - 字幕轨道选择器使用 `subtitleLanguageCodeSummary` 显示语言代码摘要副标题。
  - `TrackOption` 新增 `subtitle` 字段。
  - 模块新增 `shared:ui:mediaselect` 依赖。
- **Feature Settings**：
  - 设置页新增「清理缓存」入口，显示当前缓存大小（格式化 B/KB/MB/GB）。
  - 点击弹出确认对话框，确认后异步清理并更新缓存大小显示。
  - `SettingsUiState.Content` 新增 `cacheSizeBytes` / `isClearingCache`。
  - `SettingsStateHolder` 新增 `clearCache()` 方法。
- **Foundation**：
  - `YanamixDropdownMenuItem` 新增 `subtitle` 参数，支持菜单项显示副标题（bodySmall / onSurfaceVariant）。
- **UI Mediaselect**：
  - `trackLanguageCodeSummary` / `subtitleLanguageCodeSummary` 由 `internal` 改为 `public`，供 `feature:details` 跨模块使用。

本轮未新增超时、条数上限、重试上限、文本长度截断、静默降级或隐藏兜底。`CacheCleaner.totalSizeBytes()` 使用记录数 × 200B 估算数据库大小，属于轻量近似，不引入硬编码数据限制。

证据：

- domain：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/LibrarySummary.kt`
- emby datasource：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`、`mapper/EmbyMediaMapper.kt`
- data cache：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/cache/CacheCleaner.kt`、`CacheMappers.kt`
- data repository：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/media/CachingMediaRepository.kt`
- SQLDelight：`shared/data/src/commonMain/sqldelight/me/paxton/yanamix/data/cache/*.sq`
- app-shell：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- library：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- details：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`
- settings：`shared/feature/settings/src/commonMain/kotlin/me/paxton/yanamix/feature/settings/SettingsScreen.kt`、`SettingsStateHolder.kt`、`SettingsRoute.kt`、`SettingsUiState.kt`
- foundation：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixMenu.kt`
- mediaselect：`shared/ui/mediaselect/src/commonMain/kotlin/me/paxton/yanamix/ui/mediaselect/TrackLanguageCodeFormatter.kt`

##### v1.51（2026-06-22）

状态：**计划校准（未实现）**。媒体库分类浏览页（全部/类型/文件夹三 tab）与媒体列表页计划经 grilling + 实跑校准定稿，见 ADR-0025 与根 `PLAN.md`。实现完成后在此补执行留痕。

校准要点（grilling 5 项决策 + 实跑反转 1 项）：

- **Q1=A**：文件夹下钻把 folderId 当 `MediaQuery.libraryId` 传（复用 `ParentId` 语义），接受 `MediaId`/`LibraryId` 同为 `value class(String)` 的类型权衡。
- **Q2=B**：`Genre` 不带 `itemCount`（`BaseItemDto` 无 `ItemCounts` 字段，`api.ts:1491-1539` 只有 `RecursiveItemCount`/`ChildCount`）；类型卡片主标题只显类型名。
- **Q3=C**：`MediaListFilter` 定义在 domain，只装引用（`Genre(genreRef)` / `Folder(folderRef: MediaRef)`）；`LibraryBrowse(libraryId, libraryName)`、`MediaList(serverId, libraryId, title, filter)` 不传整个 model（遵守导航地图 line 37）。
- **Q4=A**：新建 `feature:library-browser` 模块（对齐 ADR-0024）；`build.gradle.kts` 砍 `:shared:data` 依赖，`MediaRepository` 从 app-shell 注入。
- **Q5=B（实跑反转 A'）**：`Filters=IsFolder` 经 nyamedia 实跑排除（库级返回 Series/Genre/Studio/Tag 等非子文件夹项），`IncludeItemTypes=Folder` 未验证；folder 列表走 `browse(libraryId, recursive=false)` + StateHolder 客户端过滤 `type==MediaType.Folder`，datasource 零改动。
- 缓存原则（泛化 ADR-0024）：列表/目录读缓存 12h SWR，单条详情不缓存；browse 缓存键扩展修复 `CachingMediaRepository.kt:74` 的键冲突。

<!-- v1.52: 记录媒体库分类浏览页实现、验证结果与缓存表兼容维护。 -->
##### v1.52（2026-06-22）

状态：媒体库分类浏览页与媒体列表页已实现。该实现落地 ADR-0025 与根 `PLAN.md` 的当前计划：点击媒体库卡片进入 `LibraryBrowse`，三 tab 展示全部媒体、类型和直接子文件夹；点击类型或文件夹进入单层 `MediaList`，媒体卡片继续跳转详情页。

已完成范围：

- Domain 增加 `Genre` / `GenreQuery` / `MediaListFilter`，`MediaQuery` 增加 `genreId` 与三态 `recursive`，`MediaRepository` 增加 `genres()`。
- Datasource API 与 Emby 实现增加 `/Genres` 读取，`/Users/{UserId}/Items` 查询支持 `GenreIds` 与三态 `Recursive`；`Recursive=null` 保留既有“由 libraryId 派生”行为。
- Data 层增加 `genres` 12h SWR 缓存、`CachedGenre` SQLDelight 表、browse 缓存键筛选维度扩展，以及旧缓存 DB 的 additive 表创建维护。
- 新增 `shared:feature:library-browser` 模块；模块只依赖 domain、foundation、adaptive 和 Compose，不依赖 `shared:data` 或 datasource 实现。
- App-shell 新增 `LibraryBrowse` 与 `MediaList` push 路由，并将媒体库首页卡片接入点击跳转；两个新路由仍归媒体库导航项选中态。
- 新增用户可见文本集中在 `AppLanguageSettings.lockedDisplayLanguage` 分支中；本次未新增无依据超时、长度上限、条数上限、重试上限、截断或静默回退逻辑。
- 缓存表兼容维护说明见 fix report：`docs/fix-reports/stage-8-library-browser-cache-schema.md`。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :datasource:emby:compileKotlinDesktop :shared:data:compileKotlinDesktop :shared:feature:library-browser:compileKotlinDesktop :shared:feature:library:compileKotlinDesktop :shared:app-shell:compileKotlinDesktop
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  .\gradlew.bat :shared:data:compileKotlinDesktop :shared:data:compileAndroidMain :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：上述命令均 `BUILD SUCCESSFUL`。
- 全量 `:shared:data:allTests` 仍受既有陈旧断言影响失败：`DataModuleTest.realServerModuleUsesRealMediaRepositoryWhenPlatformAndDatasourceAreProvided` 仍按旧 `RealMediaRepository` 绑定断言，且未注入 `PlatformServices`；该问题已登记在 `docs/stage-follow-ups.md`，不属于本次功能实现引入。
- 边界扫描：`rg "if \(emby\)" shared/feature/library-browser`、`rg "projects.shared.data" shared/feature/library-browser/build.gradle.kts`、`rg "datasource|shared\.data" shared/feature/library-browser/src/commonMain/kotlin` 均无匹配。
- `git diff --check` 未发现空白错误，仅输出既有行尾转换 warning。

证据：

- 新页面模块：`shared/feature/library-browser/`
- 路由接线：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- domain 契约：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/`
- Emby 实现：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`
- 缓存实现：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/media/CachingMediaRepository.kt`
- cache schema 维护：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/cache/CacheSchemaMaintenance.kt`

<!-- v1.53: 按用户实跑反馈修正媒体库分类浏览卡片与返回布局。 -->
##### v1.53（2026-06-22）

状态：媒体库分类浏览页体验修正。该变更不新增 route、不改变导航栈语义；在 ADR-0025 范围内补充 `Genre.images` additive 字段，并统一三类浏览卡片与媒体库页面竖向卡片行为。

已完成范围：

- 全部 tab 与类型/文件夹下钻媒体列表的 `MediaQuery.mediaTypes` 调整为 `Movie` / `Series`，与媒体库首页保持一致。
- 全部、类型、文件夹及下钻媒体列表卡片均复用 `YanamixActionSurface` + `MediaPoster`，横向间隙使用媒体库页面同一 `spacingS`。
- 卡片点击和悬停范围限制到 `posterWidth`，避免 LazyGrid 单元格右侧空白区域被一并高亮。
- 类型卡片使用 `Genre.images` 展示服务器返回图片，主标题只显示类型名；文件夹卡片使用 `MediaItem.images`，主标题只显示文件夹名。
- 删除 `feature:library-browser` 内自建文字返回按钮，保留 app-shell 统一左箭头返回入口；页面标题放到返回箭头下方，与诊断信息页面的标题位置关系一致。
- ADR-0025 同步修订：记录 `Genre.images`、服务器类型图片映射、电影/剧集过滤范围和卡片复用要求。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :datasource:emby:compileKotlinDesktop :shared:data:compileKotlinDesktop :shared:feature:library-browser:compileKotlinDesktop :shared:app-shell:compileKotlinDesktop
  .\gradlew.bat :shared:data:compileAndroidMain :shared:feature:library-browser:compileAndroidMain :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  .\gradlew.bat :datasource:emby:allTests
  .\gradlew.bat :shared:feature:library-browser:allTests
  ```
- 结果：均 `BUILD SUCCESSFUL`。
- 复核 `.\gradlew.bat :shared:data:allTests`：仍失败于既有 `DataModuleTest.realServerModuleUsesRealMediaRepositoryWhenPlatformAndDatasourceAreProvided`，原因是陈旧断言与缺少 `PlatformServices` 注入；该问题已登记在 `docs/stage-follow-ups.md`，与本轮卡片/图片/返回布局修正无关。
- 边界扫描：`rg "if \(emby\)" shared\feature\library-browser`、`rg "projects.shared.data" shared\feature\library-browser\build.gradle.kts`、`rg "datasource|shared\.data" shared\feature\library-browser\src\commonMain\kotlin` 均无匹配。
- `git diff --check` 未发现空白错误，仅输出既有 LF/CRLF 行尾转换 warning。

<!-- v1.77: 搜索页结果体验增强实现落地。 -->
##### v1.77（2026-06-26）

状态：搜索页范围选项、人物结果、筛选 / 排序 / 展示样式已完成。该变更按 ADR-0028 作为 Stage 8 中变更落地；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- `SearchQuery` 增加 `includePeople`，`MediaRepository` / `MediaDatasource` 增加兼容旧 `search()` 的 `searchResults()` union 结果接口。
- `MediaItem` 增加 `contentRating` / `tags`，`MediaImageKind` 增加 `Banner`；Emby mapper 映射 `OfficialRating`、`Tags` 与 `ImageTags.Banner`。
- Emby 搜索在媒体范围开启时使用 Items 搜索，在演员范围开启时使用 `/Persons`，人物结果点击进入既有 `PersonDetailsRoute`。
- 搜索页新增电影 / 剧集 / 演员范围勾选、筛选底部弹窗、排序底部弹窗、展示样式底部弹窗；展示样式写入 `SettingsStore`。
- 新增 UI 文案集中通过 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:search:allTests :datasource:emby:allTests
  .\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :shared:data:allTests :datasource:emby:allTests :shared:feature:search:allTests :shared:app-shell:compileKotlinMetadata
  .\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.78: 搜索页输入完成触发搜索。 -->
##### v1.78（2026-06-26）

状态：搜索页移除输入框旁的独立搜索按钮，改为输入框键盘 Search / Done 完成提交时调用既有搜索动作。该变更只调整搜索页交互与 foundation 输入框参数透出，不新增 route、不改变搜索数据契约、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- `YanamixTextField` additive 透出 `KeyboardOptions` 与 `KeyboardActions`，供页面配置输入完成动作。
- `SearchHeader` 使用 `ImeAction.Search`，并在 Search / Done 键盘动作中调用既有 `onSearch`。
- 移除搜索页显式搜索按钮及其已无使用场景的新增文案字段。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:compileKotlinMetadata :shared:feature:search:allTests
  .\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.79: 搜索结果横版/横幅网格与剧集总集数角标。 -->
##### v1.79（2026-06-26）

状态：搜索页背景横版卡片和横幅卡片已从列表改为网格卡片布局；剧集搜索结果卡片右上角显示总集数。该变更按 ADR-0028 修订作为 Stage 8 中变更落地；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- `SearchDisplayStyle.BackdropCards` 与 `SearchDisplayStyle.BannerCards` 改走 `YanamixMediaGrid`，分别用不同最小单元宽度控制卡片大小与每行列数。
- `MediaItem` 增加可选 `episodeCount`，Emby mapper 将剧集 `BaseItemDto.ChildCount` 映射为该字段。
- 搜索页卡片右上角新增剧集总集数角标；新增文案通过 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供。
- Emby datasource 测试覆盖搜索结果中剧集 `ChildCount` 到 `episodeCount` 的映射。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:domain:allTests :datasource:emby:allTests :shared:data:allTests :shared:feature:search:allTests
  .\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`；Android 编译仍输出既有 `kotlinx.io.IOException` deprecation warning。

<!-- v1.80: 搜索结果卡片标题移到卡片下方。 -->
##### v1.80（2026-06-26）

状态：搜索页媒体卡片、背景横版卡片和横幅卡片的主副标题已从卡片内部移到卡片下方，并居中显示。该变更只调整搜索页结果卡片展示，不新增 route、不改变数据契约、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- 媒体卡片不再通过 `MediaPoster` 在卡片内绘制主副标题，改为卡片下方统一标题区。
- 背景横版卡片与横幅卡片移除图片底部标题遮罩，主副标题改为卡片下方居中显示。
- 剧集总集数角标仍保留在卡片右上角。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- `.\gradlew.bat :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.81: 搜索页空输入搜索建议。 -->
##### v1.81（2026-06-26）

状态：搜索页用户未输入搜索词时，结果区域展示由服务器接口获取的只含文本搜索建议；建议以不等大文本气泡网格显示，点击建议后填入搜索词并触发既有搜索。该变更按 ADR-0028 修订作为 Stage 8 中变更落地；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- `MediaRepository` / `MediaDatasource` 增加 `searchSuggestions(SearchSuggestionQuery)`，不支持的数据源显式返回 `Unsupported`。
- `RealMediaRepository` 与 `CachingMediaRepository` 转发当前服务器 session 下的搜索建议请求。
- Emby datasource 使用 `GET /Search/Hints?SearchTerm=&UserId=...`，从 `SearchHints[].MatchedTerm` / `Name` 映射文本建议。
- 搜索页 `Idle` 状态加载并展示建议气泡；建议气泡只展示文本，点击后进入既有搜索结果链路。
- 新增 UI 文案集中通过 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- `.\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :shared:data:allTests :datasource:emby:allTests :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`；Android 编译仍输出既有 `kotlinx.io.IOException` deprecation warning 与 app-shell `ExperimentalCoilApi` opt-in warning。

<!-- v1.82: Emby 搜索建议响应形态修复。 -->
##### v1.82（2026-06-26）

状态：修复进入搜索页时，Emby `/Search/Hints?SearchTerm=&UserId=...` 返回原始数组 `[]` 导致 datasource 按对象包装解码失败的问题。Emby 搜索建议响应现在接受 `SearchHintResult.SearchHints[]` 对象包装和原始 `SearchHint[]` 数组两种成功形态；原始空数组映射为空建议列表，未知 JSON 形态仍显式返回 `ResponseFailure`。

已完成范围：

- `EmbyDatasource.searchSuggestions()` 先解析为 `JsonElement`，再按 `JsonObject` / `JsonArray` 分支解码搜索建议。
- 新增 `searchSuggestionsAcceptsRawArrayResponse` 回归测试覆盖真实服务器返回 `[]` 的场景。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；`[]` 作为已观察到的成功响应形态处理。

验证：

- `.\gradlew.bat :datasource:emby:allTests`
- 结果：`BUILD SUCCESSFUL`；仍输出既有 `kotlinx.io.IOException` deprecation warning。

<!-- v1.83: 空输入搜索建议可见性修复。 -->
##### v1.83（2026-06-26）

状态：修复搜索页未输入状态不显示搜索建议的问题。根因是 Emby `/Search/Hints?SearchTerm=&UserId=...` 对空 `SearchTerm` 可成功返回原始空数组 `[]`，v1.82 仅避免崩溃并把它映射为空建议，导致页面回到“输入关键词”空态。当前实现保留 `/Search/Hints` 作为第一来源；当该端点成功但建议为空时，改从同一服务器的 `/Users/{UserId}/Items/Latest` 读取 Movie / Series 标题作为未输入状态建议文本。

已完成范围：

- `EmbyDatasource.searchSuggestions()` 在 hints 非空时仍直接使用 `MatchedTerm` / `Name`。
- 当 hints 成功但为空时，调用 `/Users/{UserId}/Items/Latest` 并从返回的媒体 `Name` 映射建议文本；该分支只在空 hints 时触发。
- 新增 `searchSuggestionsUsesLatestTitlesWhenHintsAreEmpty` 回归测试覆盖真实 `[]` 后仍展示服务器建议的场景。
- 该修复不改变搜索框输入行为，不新增输入联想弹窗，不改变搜索页路由或顶层导航。

新增受控分支说明：

- 触发条件：`/Search/Hints?SearchTerm=&UserId=...` 请求成功，但返回空建议列表。
- 目的：满足“用户未输入搜索词时，在搜索结果区域显示服务器获取的建议”需求。
- 影响范围：仅 Emby datasource 的 `searchSuggestions()`；失败时仍返回真实 datasource failure，不伪装成功空结果。
- 测试方式：`searchSuggestionsUsesLatestTitlesWhenHintsAreEmpty` 使用 `[]` + `/Users/{UserId}/Items/Latest` fixture 验证建议文本。

验证：

- `.\gradlew.bat :datasource:emby:allTests`
- 结果：`BUILD SUCCESSFUL`；仍输出既有 `kotlinx.io.IOException` deprecation warning。

<!-- v1.84: 搜索建议预取批量与懒网格。 -->
##### v1.84（2026-06-26）

状态：搜索页未输入状态的建议内容偏少，根因是空 `/Search/Hints` 后回退到 `/Users/{UserId}/Items/Latest` 时未显式携带 `Limit`，会落入 Emby 服务端较小默认返回量；同时 UI 使用 `FlowRow` 一次性组合全部建议，不是按屏幕可见范围懒加载。当前实现将 Latest 回退请求改为 `Limit=100` 的预取批量，并将建议气泡展示改为 `LazyVerticalGrid`，由 Compose 按当前窗口可见区域组合和追加建议项。

已完成范围：

- `EmbyDatasource.searchSuggestions()` 的空 hints 回退分支请求 `/Users/{UserId}/Items/Latest` 时显式使用 `PageRequest(limit = 100)`。
- `SearchSuggestionGrid` 从 `FlowRow` + `verticalScroll` 改为 `LazyVerticalGrid(GridCells.Adaptive(minSize = 128.dp))`，保持只含文本的气泡样式和点击触发搜索行为。
- `searchSuggestionsUsesLatestTitlesWhenHintsAreEmpty` 补充断言 Latest 请求包含 `Limit=100`。

新增受控限制说明：

- 触发条件：仅 `/Search/Hints?SearchTerm=&UserId=...` 成功但返回空建议，需要使用 Latest 作为第二来源时触发。
- 目的：避免省略 `Limit` 时 Emby 采用服务端小默认值，无法填充桌面或大屏搜索建议区。
- 影响范围：仅未输入搜索词的建议预取请求；不是对搜索结果或服务器响应后的客户端静默截断。
- 测试方式：Emby datasource 单测验证请求 URL 携带 `Limit=100`。

验证：

- `.\gradlew.bat :datasource:emby:allTests :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`；仍输出既有 `kotlinx.io.IOException` deprecation warning。

<!-- v1.85: 搜索建议紧凑文本气泡。 -->
##### v1.85（2026-06-26）

状态：修复搜索页未输入建议气泡间距过大的视觉问题。v1.84 的 `LazyVerticalGrid(GridCells.Adaptive(minSize = 128.dp))` 会让每个短文本气泡占用固定列宽，并在行列之间留下网格空白；该展示方式已废弃 / Superseded by v1.85。当前实现改回紧凑 `FlowRow`，但明确气泡文本单行展示、不换行，气泡之间 x/y 方向间距为 0，使每个气泡只按文本内容和既有内边距决定宽度与高度。

已完成范围：

- `SearchSuggestionGrid` 从固定单元宽度的 `LazyVerticalGrid` 改为 `FlowRow` + `verticalScroll`。
- 气泡文本设置 `maxLines = 1`、`softWrap = false`，避免长文本换行导致高度变化。
- 气泡之间 `horizontalArrangement` / `verticalArrangement` 使用 `Arrangement.spacedBy(0.dp)`，消除固定网格列空隙。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑；`Limit=100` 预取批量沿用 v1.84 已记录依据。

验证：

- `.\gradlew.bat :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.86: 搜索范围状态按钮。 -->
##### v1.86（2026-06-26）

状态：搜索页顶部电影 / 剧集 / 演员范围选项从勾选框行改为靠左排列的状态按钮。选中项使用主题高亮容器，未选中项使用普通 surface + outline，不显示勾选框，也不再通过 `Modifier.weight(1f)` 三等分占满一整行。该变更只调整搜索范围控件视觉与布局，不改变 `SearchOptions` 状态模型、至少保留一个范围开启的约束、搜索请求参数或搜索页导航边界。

已完成范围：

- `SearchHeader` 使用 `SearchScopeButton` 渲染电影 / 剧集 / 演员三个范围选项。
- `SearchScopeButton` 复用 `YanamixActionSurface`，选中时高亮，未选中时仅普通轮廓。
- 范围选项 `Row` 保持靠左排列，按钮按文本内容自身宽度布局。
- 本次未新增用户可见文本，未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑。

验证：

- `.\gradlew.bat :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.87: 搜索建议气泡云居中与间距。 -->
##### v1.87（2026-06-26）

状态：搜索页未输入建议气泡云从左对齐的零间距紧贴排列调整为每行居中排列，并使用既有 `spacingS` 作为 x/y 方向的轻量间距。v1.85 关于废弃固定列懒网格、保留文本单行和宽度随内容变化的决策继续有效；其中 `Arrangement.spacedBy(0.dp)` 的零间距细节已废弃 / Superseded by v1.87。

已完成范围：

- `SearchSuggestionGrid` 的 `FlowRow.horizontalArrangement` 改为 `Arrangement.spacedBy(spacingS, Alignment.CenterHorizontally)`。
- `SearchSuggestionGrid` 的 `FlowRow.verticalArrangement` 改为 `Arrangement.spacedBy(spacingS)`。
- 气泡仍只显示单行文本，宽度仍由文本内容和既有内边距决定。
- 本次未新增用户可见文本，未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑。

验证：

- `.\gradlew.bat :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.88: 搜索筛选项服务器级读取与二级多选。 -->
##### v1.88（2026-06-26）

状态：搜索页筛选弹窗已按服务器级筛选项和二级多选交互更新。类型、标签、年份、官方分级选项通过当前服务器 datasource 读取；点击对应筛选行后打开多选窗口，选择完成后已选项以标签文本显示在该行下方。该变更按 ADR-0028 修订作为 Stage 8 中变更落地；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- 新增 domain `SearchFilterOptions` / `SearchFilterOptionsQuery`，并在 `MediaRepository`、`MediaDatasource`、`RealMediaRepository`、`CachingMediaRepository` 和 fake repository 中接入。
- 已废弃 / Superseded：Emby datasource 使用 `/ItemTypes` 读取筛选“类型”。当前有效方案见 v1.90。
- Emby datasource 使用 `/Tags`、`/Years`、`/OfficialRatings` 读取服务器级筛选项，携带 `UserId`、`Recursive=true`、`IncludeItemTypes=Movie,Series`。
- Emby mapper 将 `UserData.IsFavorite` 映射到 `MediaItem.isFavorite`，搜索页收藏筛选基于当前结果集执行。
- 搜索筛选弹窗保留播放状态下拉和收藏开关；类型、标签、年份、官方分级行点击进入二级多选窗口，已选内容以标签展示在行下方。
- 新增 UI 文案通过 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑。

验证：

- `.\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :shared:data:allTests :datasource:emby:allTests :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- `git diff --check`
- 结果：Gradle 命令均 `BUILD SUCCESSFUL`；`git diff --check` 无空白错误，仅输出既有 CRLF 替换提示。Gradle 仍输出既有 `kotlinx.io.IOException` deprecation warning 与 app-shell `ExperimentalCoilApi` opt-in warning。

<!-- v1.90: 搜索筛选类型改为服务器全库 Genre。 -->
##### v1.90（2026-06-26）

状态：搜索页筛选“类型”已改为从当前服务器全库 Genre 获取，不再使用 `/ItemTypes` 的 Movie / Series 媒体对象类型。

已完成范围：

- `SearchFilterOptions` 新增 `genres`，`MediaItem` 新增 `genres`，Emby 搜索结果将 `BaseItemDto.Genres` 映射到 `MediaItem.genres`。
- Emby datasource 的 `searchFilterOptions()` 使用 `/Genres`、`/Tags`、`/Years`、`/OfficialRatings` 读取服务器级筛选项，并按 `TotalRecordCount` 分页。
- 搜索结果请求 `Fields` 补充 `Genres,Tags`，筛选弹窗“类型”行展示 `/Genres` 返回的 Genre 文本并按 `MediaItem.genres` 过滤结果。
- `/ItemTypes` 作为筛选“类型”来源已废弃 / Superseded；电影 / 剧集 / 演员仍由搜索范围按钮控制。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑。

验证：

- `.\gradlew.bat :datasource:emby:allTests :shared:feature:search:allTests --rerun-tasks`
- 结果：`BUILD SUCCESSFUL`。

<!-- v1.95: 图片加载与动画策略实现落地。 -->
##### v1.95（2026-06-29）

状态：图片加载与动画策略（方案 C）已完成。该变更按 ADR-0030 作为 Stage 8 中变更落地，延续 v1.76 媒体库图片可见顺序加载与 v1.94 推荐页当前页优先预加载；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界、不改变媒体数据来源或导航契约。grilling 决策树见 `docs/research/image-loading-strategy-grilling.md`。

已完成范围：

- **方案 C 动画判定**：`AsyncMediaImage` 渲染前每次重组实查 `imageLoader.memoryCache.get(MemoryCache.Key(url))`——命中用 `AsyncImagePainter` + `Image(painter)` 同步直接渲染，绕过 `SubcomposeAsyncImage` 的 loading 子组合，无闪烁、无动画（满足「已加载过不反复进加载态」）；未命中走 `SubcomposeAsyncImage` + Coil 原生 crossfade(300ms) + 退避重试。显式设置 `memoryCacheKey(url)`/`diskCacheKey(url)` 使命中预判的 key 与请求执行用的 key 一致确定。`ImageTransitionSpec`（crossfade 300ms 集中常量）。
- **失败退避重试**：`AsyncMediaImage` 新增 `onError` 回调；进程级 `FailedImageRegistry`（`{url: failureCount}`，经 `LocalFailedImageRegistry` 在 `YanamixApp` 顶层 provide）记录失败计数，`ImageRetrySpec` 集中常量（初始 2s × 2 指数、上限 30s、最多 3 次），退避用 `key(retryNonce)` 重发请求，3 次后标记放弃、组件重新挂载时清放弃标记触发自然重新加载，加载成功后清失败计数；`App.kt` 提升 `ImageLoader` 构造并经 `LocalImageLoader` provide 同一实例。
- **推荐页专属策略**：`primaryImageLoadedIndexes` → `primaryImageAttemptedIndexes`（「已尝试结束」语义），`onPagePrimaryImageAttempted` 在 `onSuccess`/`onError` 都推进逐页链式预加载链（失败不阻塞后续页预加载）。
- **横向 per-rail 窗口外预加载**：新增纯函数 `railPreloadIndexes(itemCount, visibleIndexes, attemptedIndexes, maxPerSide=3, preloadable)` 与 `isRailContentLoaded`，`rememberRailImageLoadState` 拆出 `imageLoadKeys`（允许加载，追加不回退）与 `attemptedIndexes`（已尝试结束）；`RailImagePreloadLayers` 仅在可见项全部尝试结束后挂载隐形 `AsyncMediaImage`（alpha=0）预加载视口外两侧各 3 项，「可见项未完成时不挂载」天然实现视口内优先抢占；`MediaPoster` / `WatchHistoryLandscapeCard` / `CategoryRail` 接入 `onImageSuccess`/`onImageError` 标记 attempted，无图项经 `LaunchedEffect` 标记。
- **限制类参数**：crossfade 300ms、退避 2/4/8/30s、3 次重试、预取 `maxPerSide=3` 均做成集中常量（`ImageTransitionSpec`/`ImageRetrySpec`）并注释依据，不暴露为用户设置，不改变正常成功路径。
- **延期项**：纵向 LazyColumn rail 级窗口外预加载登记为 Stage 8 follow-up（需跨异构 rail 类型提取预加载 URL 与状态上提），见 `docs/stage-follow-ups.md`。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :shared:feature:library:allTests
  .\gradlew.bat :shared:feature:library-browser:compileKotlinDesktop :shared:feature:search:compileKotlinDesktop :shared:feature:details:compileKotlinDesktop :shared:feature:person-details:compileKotlinDesktop
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`；新增 `LibraryRailPreloadTest` 覆盖 `railPreloadIndexes`（两侧扩展、跳过 attempted/visible、边界裁剪、空可见、`preloadable` 谓词）与 `isRailContentLoaded`。
- 运行期需在 Windows / Android 实跑确认：首次加载 crossfade、内存命中直接显示无闪烁、来回滑动无色块↔位图硬切、rail 横向滚动一步即命中、推荐页翻页当前页优先且失败不阻塞后续预加载、失败退避重试与重新可见自然重新触发。
- 实跑修复：用户反馈媒体库多个 rail 横向行处上下快速滑动时屏幕闪烁。定位为内存缓存命中分支在 `loadImage` 检查之后——纵向 LazyColumn 回收 rail 后重组，`rememberRailImageLoadState` 首帧 `imageLoadKeys` 为空导致 `loadImage=false`，命中位图被先显占位色块、下一帧才渲染，造成 1 帧闪烁。修正：命中分支移到 `loadImage` 检查之前，命中时无视 `loadImage` 直接渲染（位图已在内存，渲染不发请求无开销）。见 ADR-0030 v1.2。

证据：

- ADR：`docs/adr/0030-stage-8-image-loading-animation-strategy.md`
- grilling 决策树：`docs/research/image-loading-strategy-grilling.md`
- foundation 图片组件：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/image/`
- app-shell 注入：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- library rail 与推荐页：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- 预加载纯函数测试：`shared/feature/library/src/commonTest/kotlin/me/paxton/yanamix/feature/library/LibraryRailPreloadTest.kt`

<!-- v1.96: 含图片卡片悬停/焦点高亮底板与图片放大动画。 -->
##### v1.96（2026-07-01）

状态：含图片卡片新增悬停/焦点/按压高亮底板与图片略微放大动画已完成。该变更属于 Stage 8 P1（foundation wrapper）与 P4（核心浏览页面 UI）范围内小变更；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界、不改变数据流契约。grilling 决策树覆盖 24 项设计决策（触发态、间隙、底板形态/颜色/动画、图片放大参数/动画规格、封装层级、CompositionLocal 透传、焦点/按压接入、迁移范围与顺序等）。

已完成范围：

- **新增 `ColorScheme.focusHighlight` 扩展属性**（`YanamixTheme.kt`）：默认映射到 `primaryContainer`，作为卡片高亮底板主题语义色接入点；后续新增专用 token 时只改这一个 getter，所有 `YanamixHighlightableCard` 全局跟随。
- **新增 `YanamixHighlightableCard` 组件 + `LocalCardHighlighted` CompositionLocal**（`YanamixHighlightableCard.kt`）：基于 `Box + clickable(indication=null)` 绕开 Material3 Surface 默认反馈（hover 颜色变化 / ripple），保留与 `YanamixActionSurface` 一致的全参数签名（onClick/modifier/shape/color/contentColor/border/contentPadding/interactionSource/role/contentDescription/enabled）。内部聚合 `collectIsHoveredAsState` + `collectIsFocusedAsState` + `collectIsPressedAsState` 得 `isHighlighted`，驱动背后高亮底板淡入（`animateFloatAsState(alpha, spring())`）并通过 `CompositionLocalProvider(LocalCardHighlighted provides isHighlighted)` 透传给内容 lambda。
- **底板几何**：外层 `Box` 撑出底板空间，底板 `matchParentSize + clip(shape) + background(focusHighlight.copy(alpha))`，卡片本体 `padding(spacingXS)` 内缩露出底板边缘作间隙；底板圆角继承卡片 `shape`，外扩后圆角自然稍大。
- **`MediaPoster` 加 `imageScale: Float = 1f` 参数**：应用到内部图片 Box 的 `graphicsLayer(scaleX, scaleY)`；`MediaPoster` 不感知高亮语义，只接收数值，推荐轮播等不传即无缩放。
- **5 类卡片迁移**（排除推荐区轮播）：
  - `SearchPosterCard` / `SearchLandscapeCard` / `WatchHistoryLandscapeCard`：内联图片 Box 读取 `LocalCardHighlighted`，`animateFloatAsState(1f→1.08f, spring())` 后 `graphicsLayer` 应用缩放。
  - `SearchResultRow` / `PosterActionCard`（LibraryBrowser）：卡片层做 `animateFloatAsState`，把 animated scale 传给 `MediaPoster(imageScale=)`。
- **图片放大参数**：1.08f（"略微"的常用值），`spring()` 动画规格与项目既有动画一致；文字标题/副标题保持静止不参与缩放。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:library:allTests :shared:feature:search:allTests :shared:feature:library-browser:allTests
  .\gradlew.bat :shared:app-shell:compileKotlinDesktop :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`；foundation / library / search / library-browser 测试全绿。
- 运行期需在 Windows / Android 实跑确认：搜索海报卡 / 搜索横版卡 / 搜索列表行 / 观看历史横版卡 / 媒体库浏览海报卡在鼠标悬停（桌面）、D-pad 焦点（TV）、点按（触屏）时背后出现 `focusHighlight` 色底板（与卡片本体留 `spacingXS` 间隙），同时图片略微放大 1.08f；松开/移出后底板淡出、图片缩回；推荐区轮播卡片无此效果。

证据：

- 主题接入点：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/theme/YanamixTheme.kt`
- 高亮卡片组件：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixHighlightableCard.kt`
- MediaPoster imageScale：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/MediaPoster.kt`
- 搜索卡片迁移：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt`
- 观看历史卡片迁移：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- 媒体库浏览海报卡迁移：`shared/feature/library-browser/src/commonMain/kotlin/me/paxton/yanamix/feature/librarybrowser/LibraryBrowserScreen.kt`

<!-- v1.97: 修正卡片高亮与图片放大实现。 -->
##### v1.97（2026-07-01）

状态：v1.96 卡片高亮与图片放大实现的全面修正。用户实跑后反馈三个核心问题并追加多个遗漏场景，经第二轮 grilling 重新校准设计后落地；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界、不改变数据流契约。

已完成范围：

- **底色层重写**：`YanamixHighlightableCard` 从 v1.96 的外扩底板（`matchParentSize` + `padding` 内缩）改为容器自身 `animateColorAsState(surface → focusHighlight)` 填满整个卡片，`clip(shape)` 圆角。底色层平时为 `surface`，悬停/焦点/按压时过渡到 `focusHighlight`（灰色）。
- **`focusHighlight` 改为灰色**：`ColorScheme.focusHighlight` 默认值从 `primaryContainer` 改为 `surfaceVariant`（深色主题下比 `surface` 亮的灰色调）。
- **间隙加大**：新增 `cardHighlightPadding` = 10dp token（`spacingS` + 1/4，用户明确要求），替代 v1.96 的 `spacingXS`(4dp)。所有卡片 `contentPadding` 统一使用此 token。
- **图片放大幅度降低**：从 1.08f 改为 1.06f（减少 1/5）。
- **修复 `LocalCardHighlighted` 读取位置**：v1.96 在 `YanamixHighlightableCard` 的 content lambda **外面**读取 `LocalCardHighlighted.current`，永远拿到默认值 `false`，导致 `imageScale` 恒为 1f、图片永远不放大。修正：把 `isHighlighted` / `imageScale` 的读取移到 content lambda **里面**（所有 8 处卡片）。
- **修复 `graphicsLayer` modifier 顺序**：v1.96 的 `.clip().background().graphicsLayer()` 中 `clip` 在外层，缩放后被 `clip` 裁回原尺寸，放大不可见。修正：改为 `.graphicsLayer().clip().background()`，`clip` 先在原始尺寸裁剪圆角，然后 `graphicsLayer` 把整个结果含圆角和背景一起放大，溢出到 `contentPadding` 区域由卡片底色层的 `clip(shape)` 裁剪。
- **搜索页三种样式标题移入卡片内部**：`SearchPosterCard` / `SearchLandscapeCard` 的 `SearchResultCaption` 从 `YanamixHighlightableCard` 外面的 `Column` 移到卡片 content lambda 内部（底色层内、图片下方）。
- **新增迁移 MediaRow / CategoryRail**：`LibraryScreen.kt` 中媒体库分类内容行和媒体库分类展示行从 `YanamixActionSurface` 迁移到 `YanamixHighlightableCard` + 图片放大。
- **新增迁移 EpisodeCard / CreditCard / SeasonCard**：`DetailsScreen.kt` 详情页三种卡片迁移到 `YanamixHighlightableCard` + 图片放大。`SeasonCard` 移除选中态图片边框（`drawWithCache` 的 `drawRect` stroke），尺寸对齐 `CreditCard`（`Column(width=120dp)` + `fillMaxWidth` 图片），标题居中。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。`cardHighlightPadding`=10dp 是用户明确要求的视觉间距值。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:compileKotlinDesktop :shared:feature:search:compileKotlinDesktop :shared:feature:library:compileKotlinDesktop :shared:feature:library-browser:compileKotlinDesktop :shared:feature:details:compileKotlinDesktop :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。
- 运行期经用户实跑确认：图片放大可见、底色层灰色高亮填满卡片、间隙加大、媒体库分类行/详情页卡片高亮+放大生效。

证据：

- 主题接入点：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/theme/YanamixTheme.kt`
- 间隙 token：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/theme/Dimens.kt`
- 高亮卡片组件：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixHighlightableCard.kt`
- MediaPoster：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/MediaPoster.kt`
- 搜索卡片：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt`
- 媒体库卡片：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- 媒体库浏览卡片：`shared/feature/library-browser/src/commonMain/kotlin/me/paxton/yanamix/feature/librarybrowser/LibraryBrowserScreen.kt`
- 详情页卡片：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`

#### 5.6 执行留痕

<!-- v1.126: 以下 v1.118-v1.125 为合并自 try-mpv-overlay 分支的 desktop 播放器 overlay 执行留痕（原 v1.56-v1.63）。 -->

<!-- v1.125: 修正 overlay resize flags，移除 SWP_NOREDRAW。 -->
##### v1.125（2026-06-24，合并自 try-mpv-overlay 分支）

状态：修复用户补充反馈的“主窗口右边缘原生 resize 期间 overlay 绝大多数不跟手，只有刚被鼠标唤出时偶现能够重新布局”。该变更属于 v1.124 Win32 同步路径的小修正：不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界、不改变播放器公共 API 或 mpv backend 边界。

已完成范围：

- `SetWindowPos` flags 从 `SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOREDRAW | SWP_NOCOPYBITS` 改为 `SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOCOPYBITS`。
- 保留 `SWP_NOACTIVATE`：overlay resize 不激活透明控件窗口。
- 保留 `SWP_NOZORDER`：overlay 已通过 `GWL_HWNDPARENT` 建立 owned window 关系，z-order 继续交给 Windows 维护。
- 保留 `SWP_NOCOPYBITS`：透明 / layered 风格 overlay 不依赖旧 bits 拷贝，避免旧内容残留。
- 移除 `SWP_NOREDRAW`：用户确认成功样本发生在 overlay 刚被唤出时，说明 hover / 自动隐藏 / alpha animation 产生的额外 invalidation 才偶然驱动 overlay resize relayout；继续抑制 redraw 会让大多数原生边缘拖拽缺少稳定绘制触发。
- 本次未新增 `InvalidateRect`、固定超时、长度上限、条数上限、重试上限、截断或静默 fallback。

验证：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:video-player:video-player-ui:desktopTest :app:desktop:compileKotlin --console=plain
```

结果：`BUILD SUCCESSFUL`，131 actionable tasks（45 executed，86 up-to-date）。

<!-- v1.124: 记录 Windows 原生拖拽 resize 期间 overlay 同步修复。 -->
##### v1.124（2026-06-24，合并自 try-mpv-overlay 分支）

状态：修复用户反馈的 desktop 播放页通过主窗口边缘拖拽调整尺寸时，overlay 控制 UI 不跟随 resize，而 AltSnap 触发的窗口尺寸调整可以跟随的问题。该变更属于 P5 播放器控制 UI 的 Win32 同步路径小修复：不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界、不改变播放器公共 API 或 mpv backend 边界。

已完成范围：

- `DesktopPlayerOverlayWindow` 将 `DisposableEffect(installation, contentBounds)` 移到主窗口 composition 作用域，使非拖拽路径的 `lastBounds` 更新不依赖 overlay `Window` 自身 composition。
- `PlayerOverlayWindowSync` 新增 `WM_ENTERSIZEMOVE` / `WM_EXITSIZEMOVE` 状态机：进入拖拽时保存 `dragStartLeftPx` / `dragStartTopPx` 与 `isDragging`，拖拽中使用起始偏移 + 实时 owner client size，退出拖拽时先按同一路径最终同步，再清空状态。
- `WM_WINDOWPOSCHANGED` 只作为触发信号；几何读取统一使用 `GetClientRect(ownerHwnd)` 与 `ClientToScreen(ownerHwnd, POINT(...))`，不从 `WINDOWPOS` 推导 client area。
- `WM_ENTERSIZEMOVE` 时若 `lastBounds == null`，拖拽起始偏移按 `(0, 0)` 记录；这只影响 overlay 还未拿到 Compose 内容 bounds 时的原生拖拽路径，后续 Compose relayout 会写入真实 `lastBounds`。
- overlay 原生定位改为 `SetWindowPos(overlayHwnd, null, x, y, width, height, SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOREDRAW | SWP_NOCOPYBITS)`；owned window 的 z-order 继续交给 Windows 维护，不使用每帧 `HWND_TOPMOST` 纠正。
- 几何同步入口新增 `IsIconic(ownerHwnd)` guard，最小化期间跳过 `GetClientRect` / `ClientToScreen` / `SetWindowPos`，避免用最小化窗口的无效 client 几何定位 overlay。
- 新增 `playerOverlayBoundsInOwnerClient(...)` 纯函数，并补充 desktop 几何测试覆盖展开侧边栏偏移、收起侧边栏偏移和 owner client 小于偏移时不可用。
- 当前仍保留 `WM_SIZE` 的最小化 / 恢复分支，后续需通过真实桌面冒烟确认 owned window 是否已自动隐藏 / 恢复；若系统自动管理可再删除该分支。
- 本次未新增用户可见文本、超时、长度上限、条数上限、重试上限、截断或静默 fallback。

已知限制：

- Win32 拖拽同步路径假设从 `WM_ENTERSIZEMOVE` 到 `WM_EXITSIZEMOVE` 期间，播放器内容区在 owner client 内的偏移保持为该次拖拽开始时 `lastBounds` 记录的值。侧边栏可在拖拽前后展开或收起；这类布局变化由 Compose relayout 更新 `lastBounds`，不在 Win32 拖拽同步路径中重新推导。
- 拖拽过程中跨响应式布局断点时，overlay 按起始偏移定位，`WM_EXITSIZEMOVE` 后 relayout 纠正，可能视觉跳变。

验证：

- 红色反馈 loop：`.\gradlew.bat :shared:video-player:video-player-ui:desktopTest --console=plain` 曾失败于 `playerOverlayBoundsInOwnerClient` 未实现。
- Windows Gradle 命令：`.\gradlew.bat :shared:video-player:video-player-ui:desktopTest --console=plain`
- 结果：`BUILD SUCCESSFUL in 6s`。
- Windows Gradle 命令：`.\gradlew.bat :shared:video-player:video-player-ui:desktopTest :shared:app-shell:allTests :app:desktop:compileKotlin --console=plain`
- 结果：`BUILD SUCCESSFUL in 24s`。
- Desktop GUI 人工冒烟尚未执行；仍需真实窗口复核：主窗口边缘拖拽时 overlay 跟手、AltSnap resize 不回归、`WM_EXITSIZEMOVE` 后最终状态不回弹 / 不跳到旧尺寸、最小化 / 恢复 / 最大化确认 owned window 自动可见性。

证据：

- desktop overlay sync：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerOverlayWindow.kt`
- overlay geometry：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerOverlayGeometry.kt`
- Win32 proc：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/platform/WindowProc.kt`
- Win32 binding：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/platform/User32Ext.kt`
- geometry tests：`shared/video-player/video-player-ui/src/desktopTest/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerOverlayGeometryTest.kt`
- fix report：`docs/fix-reports/stage-8-player-inline-page-region.md`

<!-- v1.122: 记录 desktop player overlay 改用主窗口客户区坐标定位，替代 v1.121 的 child HWND rect 几何源。 -->
##### v1.122（2026-06-23，合并自 try-mpv-overlay 分支）

状态：补记提交 `b23c83c` 的文档记录。用户反馈播放器 overlay 现有定位准确性和稳定性不足，并提出播放器 UI 层改用主应用窗口定位，同时避免侧边栏展开 / 收起和主窗口 resize 期间由子窗口几何刷新节奏造成错误定位。该变更属于 P5 播放器控制 UI 内部几何源修正：不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界、不改变播放器公共 API 或 mpv backend 边界。

已完成范围：

- 标记 v1.121 中“以 mpv 实际 AWT child window HWND 的 `GetWindowRect` 作为 overlay 单一几何权威”为已废弃方案；该方案减少了 `PlayerSurfaceRequest` resize 重绑问题，但 overlay UI 仍受 child HWND rect 发布 / 刷新节奏影响。
- 新增 `PlayerContentBounds(leftPx, topPx, widthPx, heightPx)`，表示 Compose 播放器内容区在主窗口客户区内的坐标与尺寸；删除 `PlayerOverlayScreenBounds(sourceHwnd, x, y, width, height)` 与 `latestUsableOverlayBounds()`。
- `DesktopPlayerSurfaceContent` 通过 `onGloballyPositioned` / `positionInWindow()` 记录播放器内容区 bounds，并以 `contentBounds` 有效性作为 overlay 创建条件。
- `PlayerOverlayWindowSync` 持有 owner HWND 与 overlay HWND；同步时用 `ClientToScreen(ownerHwnd, POINT(contentBounds.leftPx, contentBounds.topPx))` 将主窗口客户区坐标转换为屏幕坐标，再通过 `DeferWindowPos` 定位 overlay。
- `DesktopPlayerSurfaceHost` 移除 AWT `ComponentListener` bounds 发布和 child HWND `GetWindowRect` 读取，只保留 surface request 出现 / 消失职责；`PlayerSurfaceHost` expect / actual 签名移除 `onDesktopScreenBoundsChanged`。
- `User32Ext` 新增 `ClientToScreen` JNA 绑定；`WM_WINDOWPOSCHANGED` 继续用于主窗口移动 / 缩放后的补充同步触发。
- 本次未新增用户可见文本、超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；overlay 创建条件仅检查内容 bounds 正尺寸，不伪造成功状态。

验证：

- Windows Gradle 命令：`.\gradlew.bat :shared:video-player:video-player-ui:compileKotlinDesktop`
- Windows Gradle 命令：`.\gradlew.bat :shared:video-player:video-player-ui:desktopTest`
- Windows Gradle 命令：`.\gradlew.bat :shared:video-player:video-player-ui:compileAndroidMain`
- 结果：附件聊天记录显示 Desktop 编译、Desktop 测试、Android 编译均通过；`compileAndroidMain` 结果为 `BUILD SUCCESSFUL in 18s`。
- Desktop GUI 人工冒烟尚未在本轮执行，仍需在真实窗口环境复核进入播放器、主窗口缩放和侧边栏展开 / 收起期间 overlay 与播放画面对齐。

证据：

- commit：`b23c83c5266dc3cfafe592ccf3c9072e8dfb0122`
- chat log：`C:\Users\52563\Documents\ee6da4b7-868a-4076-b101-4b4a271bf79c.jsonl`
- content bounds：`shared/video-player/video-player-ui/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/ui/PlayerSurfaceGeometry.kt`
- desktop content bounds publisher：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerSurfaceContent.kt`
- desktop overlay sync：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerOverlayWindow.kt`
- desktop surface host：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerSurfaceHost.kt`
- Win32 binding：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/platform/User32Ext.kt`
- geometry tests：`shared/video-player/video-player-ui/src/desktopTest/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerOverlayGeometryTest.kt`
- fix report：`docs/fix-reports/stage-8-player-inline-page-region.md`

<!-- v1.121: 记录 desktop player overlay 几何刷新重构。 -->
##### v1.121（2026-06-23，合并自 try-mpv-overlay 分支）

状态：用户反馈播放器 UI 定位和尺寸刷新逻辑存在系统性缺陷：初始进入大概率不准确、主窗口尺寸变化时频闪、侧边栏展开/收起导致播放器和 overlay 抖动并留下错误定位。该变更属于 P5 播放器控制 UI 内部几何刷新重构：不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界、不改变播放器公共 API 或 mpv backend 边界。已废弃 / Superseded by v1.122：后续实现改用主窗口客户区内的 `PlayerContentBounds` + `ClientToScreen(ownerHwnd)` 定位 overlay，不再以 child HWND `GetWindowRect` 作为 overlay 几何源。

已完成范围：

- 标记 v1.120 中“Compose scene bounds + owner client physical size 换算”为已废弃方案；该方案修正了部分 DPI 尺度问题，但仍让 overlay 与 mpv surface 使用不同几何来源。
- `PlayerSurfaceHost` 在 desktop 端以 mpv 实际绑定的 AWT Canvas / child HWND 为几何权威，发布 `PlayerOverlayScreenBounds(sourceHwnd, x, y, width, height)`。
- Desktop `PlayerSurfaceRequest` 不再把 resize 期间变化的 `preferredSize` 写入请求；同一 AWT Canvas / HWND 在侧边栏动画或主窗口缩放期间保持同一个 surface request，避免 `BindPlayerSurfaceRequest` 因 request 值变化而反复 unbind/bind mpv `--wid` surface。
- `DesktopPlayerOverlayWindow` 不再从 owner client 推导 overlay 位置；同步时重新读取 source HWND 的 `GetWindowRect`，让 overlay 与播放画面使用同一个 Win32 窗口矩形。
- overlay 安装后先隐藏，首次成功应用有效 surface 几何后再 `SW_SHOWNOACTIVATE` 显示，避免进入播放器瞬间出现默认尺寸/位置的 overlay。
- `PlayerOverlayWindowSync` 通过 AWT EDT 下一轮任务合并同一布局轮中的多次 move/resize 通知，只应用最新完整 surface HWND snapshot；该合并不是固定时间 debounce，不新增超时、重试上限或静默回退。
- 本次未新增用户可见文本、超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：`.\gradlew.bat :shared:video-player:video-player-ui:desktopTest :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin`
- 结果：`BUILD SUCCESSFUL in 10s`。
- Desktop GUI 人工冒烟尚未在本轮执行，仍需在真实窗口环境复核进入播放器、主窗口缩放和侧边栏展开/收起期间 overlay 与播放画面对齐。

证据：

- desktop surface geometry source：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerSurfaceHost.kt`
- desktop overlay sync：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerOverlayWindow.kt`
- geometry tests：`shared/video-player/video-player-ui/src/desktopTest/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerOverlayGeometryTest.kt`
- fix report：`docs/fix-reports/stage-8-player-inline-page-region.md`

<!-- v1.120: 记录 desktop player overlay 跟随主窗口与竖屏进入播放切横屏。 -->
##### v1.120（2026-06-23，合并自 try-mpv-overlay 分支）

状态：用户要求横屏 UI 窗口状态下，播放器 UI 只能跟随应用主窗口移动 / 缩放，不能单独被鼠标拖动或触发自身缩放；同时修复播放器 overlay 偶发尺寸小于播放画面和定位不正确；点击播放时若处于竖屏 UI，必须切换为横屏 UI 且侧边栏处于收起状态。该变更属于 P5 播放器控制 UI 小变更：不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界、不改变播放器公共 API 或 mpv backend 边界。

已完成范围：

- `DesktopPlayerOverlayWindow` 保持透明 overlay 方案，但设为不可 resize，并移除 overlay HWND 的 caption / thick frame style；`WM_NCHITTEST` 只在控制区域返回 `HTCLIENT`，其余区域透传给 owner，不产生 overlay 自身拖动 / 缩放命中。
- `DesktopPlayerSurfaceContent` 记录播放器区域在 Compose scene 中的 bounds 与 scene size；overlay 同步时读取 owner client physical size 并按比例换算到 Win32 physical client 坐标，修复高 DPI / 客户区比例差异造成的 overlay 小于视频或定位偏移。
- `YanamixApp` 增加进入播放器前的竖屏 UI 回调；desktop 入口在竖屏 UI 点击播放时把浮动窗口宽度提升到横屏 UI 断点；`YanamixNavigationScaffold` 在进入 Player route 时将横屏侧边栏初始收起。
- 新增 `DesktopPlayerOverlayGeometryTest` 覆盖 bounds 物理换算与 overlay 命中策略。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:video-player:video-player-ui:desktopTest :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- overlay geometry：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerOverlayGeometry.kt`
- overlay window：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerOverlayWindow.kt`
- player surface bounds：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerSurfaceContent.kt`
- desktop portrait-to-landscape request：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- navigation collapse on Player：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- test：`shared/video-player/video-player-ui/src/desktopTest/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerOverlayGeometryTest.kt`
- fix report：`docs/fix-reports/stage-8-player-inline-page-region.md`

<!-- v1.119: 记录播放器区域不得覆盖横屏侧边栏。 -->
##### v1.119（2026-06-23，合并自 try-mpv-overlay 分支）

状态：用户补充播放器区域不覆盖侧边栏。该变更延续 v1.118 的页面内播放器方案，属于 P5 播放器控制 UI 的小变更：不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界、不改变播放器公共 API 或 mpv backend 边界。

已完成范围：

- `AppRoute.Player` 不再隐藏顶层导航；横屏侧边栏保持由 `YanamixNavigationScaffold` 渲染，播放器页面内容区位于侧边栏右侧。
- `PlatformPlayerSurfaceContent` 继续用页面内容区 `boundsInWindow()` 同步 `DesktopPlayerOverlayWindow`，控制组件仍是透明 overlay 叠加在视频区域内，不扩展到侧边栏。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:video-player:video-player-ui:allTests :shared:app-shell:allTests :app:desktop:compileKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- app-shell player navigation visibility：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- desktop player page area：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerSurfaceContent.kt`
- fix report：`docs/fix-reports/stage-8-player-inline-page-region.md`

<!-- v1.118: 记录 desktop 播放器回到应用页面区域。 -->
##### v1.118（2026-06-23，合并自 try-mpv-overlay 分支）

状态：Desktop 播放器先不做播放器独占整窗，改为只加载到应用页面内容区域；播放器控制组件仍使用透明 overlay 叠加方案，但 overlay bounds 只跟随播放器页面区域。该变更属于 P5 播放器控制 UI 的小变更：不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界、不改变 `AppRoute.Player(ref, resume)` 路由参数契约、不改变播放器公共 API 或 mpv backend 边界。

已完成范围：

- `PlatformPlayerSurfaceContent` 的 desktop actual 继续创建 `DesktopPlayerOverlayWindow` 承载控制 overlay，但 overlay 同步范围从主窗口客户区改为 `VideoPlayerUi` 页面 bounds。
- `AppRoute.Player` 不再跳过 `YanamixNavigationScaffold` 的内容 padding；播放器仍隐藏顶层导航，但保留 app-shell 统一返回浮层与 desktop 窗口控制顶部安全区。（已废弃 / Superseded by v1.119：播放器区域不得覆盖横屏侧边栏，因此 Player 路由保持顶层导航可见。）
- 保留既有透明 overlay 调研和历史记录；当前 v1.118 只收窄 overlay 覆盖范围，不取消控制层 overlay。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:video-player:video-player-ui:allTests :shared:app-shell:allTests :app:desktop:compileKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- desktop player page area：`shared/video-player/video-player-ui/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/ui/DesktopPlayerSurfaceContent.kt`
- app-shell player padding：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- fix report：`docs/fix-reports/stage-8-player-inline-page-region.md`

<!-- v1.93: 修订媒体库与搜索年份字段请求和搜索年份跨度展示。 -->
##### v1.93（2026-06-27）

状态：媒体库分类内容行和搜索结果的年份请求 / 显示策略已修订。该变更在 ADR-0029 基础上补齐 `ProductionYear` 缺失时的开始年份来源，并将搜索结果媒体副标题纳入年份跨度显示；同时明确推荐轮播 Latest 与继续观看 Resume 不为本规则请求 `PremiereDate` 或 `EndDate`。本次仍为中变更，影响 Emby DTO / mapper / Items 字段请求、`feature:search` 副标题规则、ADR-0028 / ADR-0029 与 Emby 协议文档；不新增 route，不改变顶层目的地，不改变媒体点击导航契约。

已完成范围：

- `EmbyBaseItemDto` 增加 `PremiereDate`；`toMediaItem()` 将开始年份映射为 `ProductionYear ?: PremiereDate.year`，结束年份继续使用 `EndDate.year`。
- Browse / Items 请求 `Fields` 包含 `PremiereDate,EndDate`，用于媒体库分类内容行补齐年份与显示跨度。
- Search Items 请求 `Fields` 包含 `PremiereDate,EndDate`，搜索媒体结果副标题显示类型、年份跨度与官方分级。
- Latest 推荐轮播与 Resume 继续观看请求不再携带 `PremiereDate` 或 `EndDate`。
- 搜索 Series 有开始年份但缺少结束年份时显示 `开始年份-至今`；`至今` 通过 `AppDisplayLanguage` 分支提供。
- 本次未新增固定超时、重试上限、文本截断、条数上限、静默回退或隐藏降级。

验证：

- `.\gradlew.bat :datasource:emby:allTests :shared:feature:library:allTests :shared:feature:search:allTests :shared:data:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。
- `git diff --check`：通过；仅提示当前工作区文件下次 Git 写入时 LF 会替换为 CRLF。

证据：

- ADR-0028：`docs/adr/0028-stage-8-search-results-experience.md`
- ADR-0029：`docs/adr/0029-stage-8-library-media-subtitle-year-range.md`
- Emby datasource：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`
- Emby mapper：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt`
- Search screen：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt`

<!-- v1.92: 修订 Series 缺少 EndDate 时的媒体库卡片年份显示。 -->
##### v1.92（2026-06-27）

状态：媒体库分类内容行 Series 卡片在有开始年份但缺少 `EndDate` 时，副标题从单年份修订为 `类型 · 开始年份-至今`。本次为 ADR-0029 的规则修订，仍只影响 `feature:library` 的 `MediaRow` 副标题展示与相关测试 / 文档；不新增 route，不改变顶层目的地，不改变媒体点击导航契约，不影响推荐轮播、媒体库分类卡片或继续观看卡片。

实现要点：

- `libraryMediaCardSubtitle()` 在 Series 缺少 `productionEndYear` 时显示 `开始年份-至今`。
- `至今` 通过 `AppDisplayLanguage` 分支提供，遵守 `AppLanguageSettings.lockedDisplayLanguage`。
- Movie 等非 Series 缺少结束年份时仍显示单年份，不显示 `至今`。
- 更新 ADR-0029 与 Emby 协议文档，补充副标题测试覆盖。

验证（v1.91 + v1.92 当前累计）：

- `.\gradlew.bat :shared:feature:library:allTests :datasource:emby:allTests :shared:data:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。
- 构建只出现既有 Emby `kotlinx.io.IOException` deprecated warning。
- v1.92 补充覆盖：Series 缺少 `productionEndYear` 显示 `开始年份-至今`；Movie 缺少 `productionEndYear` 仍显示单年份。

证据：

- ADR：`docs/adr/0029-stage-8-library-media-subtitle-year-range.md`
- library screen：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- domain media item：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaItem.kt`
- Emby mapper：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt`
- cache schema：`shared/data/src/commonMain/sqldelight/me/paxton/yanamix/data/cache/CachedMediaItem.sq`

<!-- v1.91: 记录媒体库分类内容行媒体卡片副标题年份范围。 -->
##### v1.91（2026-06-26）

状态：媒体库分类内容行媒体卡片副标题已按 `类型 · 年份` / `类型 · 开始年份-结束年份` 展示。本次为中变更，影响 `MediaItem` additive 字段、Emby `BaseItemDto.EndDate` 映射、媒体列表缓存和 `feature:library` 展示规则；已新增 ADR-0029 并同步 Emby 协议文档。不新增 route，不改变顶层目的地，不改变媒体点击导航契约，不影响推荐轮播、媒体库分类卡片或继续观看卡片。

已完成范围：

- `MediaItem` 增加可选 `productionEndYear`；Emby mapper 从 `BaseItemDto.EndDate` 解析结束年份。
- 已废弃 / Superseded by v1.93：Items / Latest / Resume 列表请求 `Fields` 补充 `EndDate`，确保服务器可返回结束日期。当前有效方案为 Browse / Items 与 Search Items 请求 `PremiereDate,EndDate`，Latest / Resume 不为该副标题规则请求日期字段。
- `CachedMediaItem` 增加可空 `production_end_year`，缓存写入和读取同步映射该字段；旧缓存库缺少该列时，启动后的 schema maintenance 会显式补列，影响范围仅为可丢弃媒体列表缓存。
- `MediaRow` 媒体卡片副标题使用 `libraryMediaCardSubtitle()`，类型名称遵守当前应用展示语言；跨年份只在开始和结束年份都存在且不同时时展示范围。
- 推荐轮播、`CategoryRail` 和 `WatchHistoryRow` 保持既有展示路径。
- 本次未新增固定超时、重试上限、文本截断、条数上限、静默回退或隐藏降级。

<!-- v1.76: 记录媒体库横排图片可见顺序加载。 -->
##### v1.76（2026-06-26）

状态：媒体库页面横向媒体行、继续观看行和媒体库分类行已改为按当前窗口可见项顺序触发图片加载。本次为小变更，只调整 `feature:library` 图片请求触发时机和 foundation 媒体卡片的图片加载开关；不新增用户可见文本，不改变媒体数据来源、图片缓存契约、媒体点击导航契约或顶层目的地。

已完成范围：

- `YanamixMediaRail` 暴露 `LazyListState` 参数，允许业务行读取当前横向可见项。
- `WatchHistoryRow`、`MediaRow`、`CategoryRail` 分别持有横向列表 state，并通过 `layoutInfo.visibleItemsInfo` 按当前可见顺序加入图片加载队列。
- 非可见项仍正常渲染卡片尺寸、背景和标题文本，但暂不创建 `AsyncMediaImage`，避免不可见图片抢占当前窗口可见图片加载。
- `MediaPoster` 增加默认开启的 `loadImage` 参数，既有调用保持原行为；媒体库页面按可见加载队列决定是否传入图片加载。
- 新增 commonTest 覆盖可见项按顺序追加、窗口扩大时追加新增可见项、可见顺序变化时不重复加入已加载项。
- 本次未新增固定超时、重试上限、条数上限、文本截断、静默回退或隐藏降级。

验证：

- `.\gradlew.bat :shared:feature:library:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。

证据：

- library screen：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- library test：`shared/feature/library/src/commonTest/kotlin/me/paxton/yanamix/feature/library/LibraryVisibleImageLoadOrderTest.kt`
- foundation lazy rail：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixLazy.kt`
- media poster：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/MediaPoster.kt`

<!-- v1.75: 记录服务器类型默认图标与图标选择重复 key 修正。 -->
##### v1.75（2026-06-26）

状态：服务器管理页未设置自定义图标时已按服务器类型显示应用内置默认图标；当前只覆盖 Emby。图标管理页为服务器选择图标时，同一图标包内完全重复的图标项不再触发 LazyGrid duplicate key 崩溃。本次为小变更，只调整 server-management / icon-management UI 派生展示和列表 key；不新增 route，不改变 `ServerProfile.customIcon` 持久化格式，不改变图标包元数据或缓存目录语义。

已完成范围：

- `ServerCardItem` 将图标来源抽象为自定义图标优先、服务器类型默认图标其次；Emby 默认图标由应用内置绘制，不属于导入图标包，也不写入图标缓存。
- 左侧图标模式和背景图标模式均支持默认图标展示；设置自定义图标后仍显示用户选择的图标。
- `IconManagementScreen` 的图标网格改用 `itemsIndexed`，在 pack id / icon name / remote URL 基础上加入当前图标列表位置作为 UI key，用于区分同包同名同 URL 的重复项。
- 新增 server-management 测试覆盖 Emby 默认图标、自定义图标优先、暂未支持类型不显示默认图标。
- 新增 icon-management 测试覆盖同包同名同 URL 重复项的 key 唯一性。
- 本次未新增固定超时、重试上限、文本截断、静默回退或隐藏降级。

验证：

- `.\gradlew.bat :shared:feature:server-management:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :shared:feature:icon-management:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。

证据：

- server-management：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- server-management test：`shared/feature/server-management/src/commonTest/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementDefaultIconTest.kt`
- icon-management：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreen.kt`
- icon-management test：`shared/feature/icon-management/src/commonTest/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreenTest.kt`
- ADR：`docs/adr/0026-stage-8-server-icon-management.md`

<!-- v1.74: 记录媒体库顶部推荐区域拖拽跟手修正。 -->
##### v1.74（2026-06-26）

状态：媒体库顶部推荐区域拖拽切换已改为实时跟手。本次为小变更，只调整 `feature:library` 推荐区域 UI 交互；不新增用户可见文本，不改变媒体点击进入详情页的导航契约，不改变推荐数据来源或媒体数据契约。

已完成范围：

- `RecommendationPager` 移除释放后才执行的 `AnimatedContent` 切页呈现，改为在拖拽过程中同时渲染当前页与相邻页并按 `dragOffsetPx` 实时位移。
- 拖拽跨过整页宽度时实时推进当前推荐索引，并保留剩余拖拽距离继续跟随指针，避免页面在整页宽度处停住。
- 松手吸附继续沿用既有 60dp 切页阈值；小于阈值回弹，大于阈值吸附到相邻推荐页。
- 新增 commonTest 覆盖轻微左右拖动的即时位移、跨整页拖动后的索引推进与余量保留、既有阈值吸附规则。
- 本次未新增固定超时、重试上限、文本截断、静默回退或隐藏降级。

验证：

- `.\gradlew.bat :shared:feature:library:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。

证据：

- library screen：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- library test：`shared/feature/library/src/commonTest/kotlin/me/paxton/yanamix/feature/library/LibraryRecommendationPagerDragTest.kt`

<!-- v1.73: 记录继续观看详情入口目标集修正。 -->
##### v1.73（2026-06-26）

状态：继续观看 episode 卡片已改为进入同一个剧集 Details 页面，并通过可选 `playbackTargetRef` 指定被点击的 episode 作为播放目标。本次为中变更，影响导航参数、domain episode 所属剧集引用、feature:library 继续观看导航、feature:details 目标集和选轨持久化键；已修订 ADR-0027、ADR-0023、导航地图和 Emby 协议文档。不新增页面，不改变顶层目的地，不改变 Player 路由语义。

已完成范围：

- `MediaItem` 增加可选 `seriesRef`；Emby mapper 从 `BaseItemDto.SeriesId` 映射 episode 所属剧集引用。
- 继续观看 episode 点击进入 `DetailsRoute(mediaRef = seriesRef, playbackTargetRef = episodeRef)`；movie 继续进入自身详情。
- `DetailsRoute` / `AppRoute.Details` 增加可选 `playbackTargetRef`；详情页优先用它决定默认季、播放按钮文案/进度和轨道预览。
- 详情页选轨持久化改为写入当前 `playbackTargetRef`，保证点击播放该集时读取同一集的选择。
- 继续观看卡片剩余时长文本放大，浮层背景改用主题 `inverseSurface` / `inverseOnSurface`，主副标题居中。
- 本次未新增固定超时、重试上限、文本截断、静默回退或隐藏降级。

验证：

- `.\gradlew.bat :shared:feature:library:allTests :shared:feature:details:allTests :datasource:emby:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。
- 过程记录：首次测试编译暴露 `MediaItem.seriesRef` 为跨模块 public 属性无法 smart cast，已改为局部变量后重新验证通过；构建只出现既有 Emby `kotlinx.io.IOException` deprecated warning 与 app-shell Coil experimental warning。

证据：

- library：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- details：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsStateHolder.kt`
- navigation：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/route/AppRoute.kt`
- ADR：`docs/adr/0027-stage-8-library-watch-history-row.md`、`docs/adr/0023-stage-8-details-track-selection-and-layout.md`

<!-- v1.72: 记录继续观看横版卡片展示修正。 -->
##### v1.72（2026-06-26）

状态：继续观看行卡片展示已从竖版海报改为媒体详情页“集”同款横版缩略图卡片，剩余时长已移动到横图右下角。本次为小变更，只调整 `feature:library` 继续观看行的 UI 呈现，并修订 ADR-0027 中的展示描述；不改变 `MediaRepository.watchHistory` / `MediaDatasource.watchHistory` 数据契约，不改变 Emby Resume endpoint，不新增 route，不改变导航契约。

已完成范围：

- `WatchHistoryRow` 改为横版卡片宽度与详情页集卡片一致，图片区域使用 200dp x 112dp 横向缩略图。
- 观看进度条显示在横图底部，剩余时长以右下角浮层显示。
- 标题与副标题显示在横图下方：episode 主标题仍为剧名，副标题仍为 `S01 · E02 集名称`；movie 仍直接显示电影名。
- 移除上一版为 `MediaPoster` 添加的继续观看专用进度/footer 参数，避免污染通用竖版媒体卡片。

验证：

- `.\gradlew.bat :shared:feature:library:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。

证据：

- library screen：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- ADR：`docs/adr/0027-stage-8-library-watch-history-row.md`

<!-- v1.71: 记录媒体库继续观看行。 -->
##### v1.71（2026-06-26）

状态：媒体库页面继续观看行已接入。本次为中变更，影响 domain / datasource-api / data / datasource:emby / ui foundation / feature:library 的数据流与展示契约；已新增 ADR-0027，并同步 Emby 协议文档。不新增 route，不改变顶层目的地，不改变 ADR-0006 导航状态边界。

已完成范围：

- `MediaRepository` / `MediaDatasource` 新增 `watchHistory` 入口；Emby 实现接入 `GET /Users/{UserId}/Items/Resume`。
- `MediaItem` additive 增加 episode 展示元数据：`seriesTitle`、`seasonNumber`、`episodeNumber`，Emby mapper 从 `SeriesName`、`ParentIndexNumber`、`IndexNumber` 映射。
- `LibraryStateHolder` 加载服务器继续观看条目；`LibraryScreen` 在分类行下方、各媒体库内容行上方展示继续观看行。
- `MediaPoster` additive 增加进度条和 footer 文案能力；继续观看卡片展示观看进度和剩余时长。
- 新增 `LibraryWatchHistoryDisplayTest`、`EmbyDatasourceAuthTest.watchHistoryUsesResumeEndpointAndMapsEpisodeDisplayMetadata`，并更新 datasource / repository contract 测试。
- 本次未新增固定超时、重试上限、文本截断、静默回退或隐藏降级；继续观看失败会显示真实错误。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:library:allTests :shared:data:allTests :datasource:datasource-api:allTests :datasource:emby:allTests --rerun-tasks
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。
- 过程记录：构建只出现既有 `kotlinx.io.IOException` deprecated warning 与 app-shell Coil experimental warning，未出现本次继续观看行相关编译或测试失败。

证据：

- ADR：`docs/adr/0027-stage-8-library-watch-history-row.md`
- Emby protocol：`docs/protocols/01-emby.md`
- library feature：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library`
- Emby datasource：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby`

<!-- v1.70: 记录服务器卡片拖拽重排稳定性优化。 -->
##### v1.70（2026-06-26）

状态：服务器卡片拖拽过程中其他卡片反复抖动、以及需要较大偏移才触发换位的问题已修复。本次为小变更，只调整服务器管理页拖拽过程中的本地预览重排算法，不改变拖拽结束提交时机、`ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包语义或导航契约。

已完成范围：

- 拖拽开始时记录当前卡片槽位快照，后续重排目标基于该稳定快照计算，不再使用 `animateItem()` 过程中不断变化的其他卡片 bounds 参与反复判定。
- 每次拖拽更新都从拖拽开始时的原始服务器顺序重新生成预览顺序，拖回起始槽位时可恢复初始预览顺序，避免增量移动带来的来回抖动。
- 重排目标从“跨过目标卡片中心”改为“当前拖拽中心最近的稳定槽位”：列表模式按纵向距离，网格模式按二维距离；相邻槽位中点即为自然换位边界。
- 新增 `ServerManagementDragReorderTest.listDragMovesToNextSlotAfterCrossingSlotMidpoint`，覆盖列表拖拽越过相邻槽位中点即可换位。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；最近槽位判定只使用现有卡片几何位置。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests --rerun-tasks
  ```
- 结果：先以旧判定确认新增测试失败，再修复后同一命令 `BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- regression test：`shared/feature/server-management/src/commonTest/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementDragReorderTest.kt`
- fix report：`docs/fix-reports/stage-8-server-card-drag-reorder-stability.md`

<!-- v1.69: 记录图标管理页同名图标 LazyGrid key 修复。 -->
##### v1.69（2026-06-26）

状态：图标管理页同名图标导致 LazyGrid duplicate key 崩溃的问题已修复。本次为小变更，只调整图标卡片的 UI item key 生成方式，不改变图标包导入/更新、图标缓存、服务器图标选择、服务器 `customIcon` 持久化格式、`IconManagementRoute(mode)` 导航契约或 Stage 8 目标。

已完成范围：

- 图标网格 item key 从只使用 `IconPackIcon.name` 改为结构化 key：图标包 id、图标名和远程图片 URL。
- 新增 `IconManagementScreenTest.iconGridKeyDistinguishesSameIconNameFromDifferentPacks`，覆盖两个图标包中同名 `Emby` 图标不会生成相同 key。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；key 组成只表达已有图标身份字段，不限制图标包数量或图标名称。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:icon-management:allTests --rerun-tasks
  ```
- 结果：先以旧 key 行为确认测试失败，再修复后同一命令 `BUILD SUCCESSFUL`。

证据：

- icon management screen：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreen.kt`
- regression test：`shared/feature/icon-management/src/commonTest/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreenTest.kt`
- fix report：`docs/fix-reports/stage-8-icon-management-duplicate-icon-key.md`

<!-- v1.68: 记录服务器卡片拖拽松手归位动画。 -->
##### v1.68（2026-06-26）

状态：服务器卡片拖拽松手后已改为通过位移动画回到最终卡片槽位。本次为小变更，只调整服务器管理页拖拽释放视觉反馈，不改变拖拽排序算法、拖拽中实时预览排序、`ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包缓存语义或导航契约。

已完成范围：

- 拖拽位移从直接由 `graphicsLayer` 读取当前拖拽中心改为由 `animateOffsetAsState` 管理。
- 拖拽过程中位移动画使用 `snap()`，保持卡片即时跟随指针。
- 松手或取消拖拽后，位移通过 spring 动画回到 `Offset.Zero`，避免立即清空拖拽位移导致卡片闪现归位。
- 缩放提示动画、列表 / 网格实时预览重排和拖拽结束只提交最终顺序的行为保持不变。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；spring 和 snap 仅属于 UI 呈现动画参数。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:data:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。
- 过程记录：首次测试编译暴露 `dragVisualCenter` delegated state 无法 smart cast 的 Kotlin 编译错误，已改为先保存局部 `currentDragVisualCenter` 后重新验证通过。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- Stage Plan：`docs/stages/stage-8-ui-navigation-plan.md`

<!-- v1.67: 记录服务器卡片拖拽进入态提示动画增强。 -->
##### v1.67（2026-06-26）

状态：服务器卡片长按进入拖拽状态的提示动画已增强。本次为小变更，只调整服务器管理页拖拽视觉反馈，不改变拖拽排序算法、实时预览排序、`ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包缓存语义或导航契约。

已完成范围：

- 拖拽态卡片缩放幅度从 `1.03f` 提高到 `1.08f`，长按进入拖拽状态时反馈更明显。
- 列表视图和网格视图的服务器卡片均接入同一缩放动画；两种图标展示方式继续共用 `ServerCardItem`，因此提示动画一致。
- 拖拽中的位移跟随、跨目标中心实时预览重排、拖拽结束只提交最终顺序的行为保持不变。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；缩放幅度和 spring 动画仅属于 UI 呈现参数。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:data:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- Stage Plan：`docs/stages/stage-8-ui-navigation-plan.md`

<!-- v1.66: 记录列表视图拖拽可见范围修复。 -->
##### v1.66（2026-06-26）

状态：列表视图拖拽卡片移出已有卡片覆盖范围后不可见的问题已修复。本次为小变更，只调整服务器管理页列表视图承载区域尺寸，不改变拖拽排序提交时机、`ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包缓存语义或网格视图行为。

已完成范围：

- 列表视图 `LazyColumn` 改为填满服务器管理页剩余内容区域，避免服务器数量较少时列表只包住已有卡片高度。
- 拖拽卡片继续使用既有图层位移和实时预览排序逻辑；移动到当前页面空白区域时不再被列表自身边界裁剪为不可见。
- 网格视图原本已填满承载区域，本次未调整网格分支。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:data:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- Stage Plan：`docs/stages/stage-8-ui-navigation-plan.md`

<!-- v1.65: 记录服务器卡片拖拽视觉反馈与实时预览重排。 -->
##### v1.65（2026-06-26）

状态：服务器卡片进入拖拽态后已增加轻微放大提示，拖拽过程中已改为本地实时预览重排。本次为小变更，只调整服务器管理页拖拽视觉和拖拽中预览排序，不改变 `ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包缓存语义或导航契约。

已完成范围：

- 拖拽态卡片使用图层位移跟随指针，并将卡片轻微放大，提示用户已进入拖拽状态。
- 拖拽中以卡片视觉中心判断是否跨过目标卡片中心；跨过后立即更新本地 `orderedServers`，让列表 / 网格中的其他卡片实时让位。
- 拖拽取消时恢复拖拽前本地顺序；拖拽结束时只提交最终顺序并执行一次 `onServerOrderChanged`，避免拖动过程中反复写设置存储。
- 列表视图按 y 轴中心判断重排；网格视图按 y 轴和同一行 x 轴中心判断重排，继续共享同一服务器顺序。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:data:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- Stage Plan：`docs/stages/stage-8-ui-navigation-plan.md`

<!-- v1.64: 记录服务器卡片长按拖拽排序与顺序持久化。 -->
##### v1.64（2026-06-26）

状态：服务器管理页服务器卡片已支持长按拖拽排序，并将排序结果持久化到服务器列表存储顺序。本次为小变更，只调整服务器管理页排序交互、`ServerRepository` 服务器列表顺序写回能力和相关测试，不改变服务器 profile 字段、图标包缓存语义、`IconManagementRoute(mode)` 或导航契约。

已完成范围：

- 服务器管理页列表布局和网格布局均接入长按拖拽：拖动中的卡片跟随指针偏移，松手后按最近目标卡片调整顺序。
- 左侧图标模式和背景图标模式共用同一个 `ServerCardItem`，因此两种图标展示方式均具备同一拖拽排序能力。
- `ServerRepository` 新增 `reorderServers(serverIds)`；`RealServerRepository` 按给定 server id 顺序重写 `emby.servers` 记录顺序，`servers()` 下一次读取即返回用户排序后的顺序。
- `FakeServerRepository` 与 server-management 测试 stub 同步实现排序契约。
- `ServerManagementStateHolder.reorderServers` 在拖拽提交后立即更新 UI 顺序，并在持久化失败时按 `AppLanguageSettings.lockedDisplayLanguage` 分支显示失败提示、恢复当前持久化顺序对应的 UI 状态。
- 新增 `ServerManagementStateHolderTest.reorderServersUpdatesUiAndPersistsOrder` 和 `RealServerRepositoryTest.reorderServersPersistsListOrder` 覆盖状态更新与真实存储顺序恢复。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:data:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server repository contract：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/repository/ServerRepository.kt`
- real server repository：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/server/RealServerRepository.kt`
- server state holder：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementStateHolder.kt`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- tests：`shared/feature/server-management/src/commonTest/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementStateHolderTest.kt`、`shared/data/src/commonTest/kotlin/me/paxton/yanamix/data/server/RealServerRepositoryTest.kt`

<!-- v1.63: 记录服务器卡片图标展示方式菜单合并与持久化。 -->
##### v1.63（2026-06-26）

状态：服务器管理页图标展示方式菜单已合并为单项反向切换，显示模式已持久化。本次为小变更，只调整服务器管理页 UI 偏好和 app-shell 注入，不改变 `ServerProfile.customIcon`、图标包缓存契约、`IconManagementRoute(mode)` 或导航契约。

已完成范围：

- 服务器管理页右上角菜单移除“左侧 / 背景”两个并列图标展示项，改为单个反向切换项：当前为左侧图标时显示“切换为背景图标”，当前为背景图标时显示“切换为左侧图标”。
- 新增文案继续按 `AppLanguageSettings.lockedDisplayLanguage` 分支提供，避免新增用户可见文本硬编码为单一语言。
- `AppShell` 通过已注入的 `SettingsStore` 保存背景图标布尔状态，并向长期持有的 `ServerManagementStateHolder` 注入图标展示方式读写函数。
- `ServerManagementStateHolder` 初次加载时通过注入函数读取该状态；未保存过时沿用既有左侧图标默认模式，且不新增 `server-management` feature 到 `platform:api` 的直接依赖。
- 新增 `ServerManagementStateHolderTest.iconPresentationIsPersistedAndRestored` 覆盖切换后重建 holder 能恢复背景图标模式。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:app-shell:allTests
  .\gradlew.bat :shared:feature:server-management:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server state holder：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementStateHolder.kt`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- server state holder test：`shared/feature/server-management/src/commonTest/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementStateHolderTest.kt`
- app-shell：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`

<!-- v1.62: 记录服务器卡片背景图标右下角贴边调整。 -->
##### v1.62（2026-06-25）

状态：服务器卡片背景图标模式已改为右下角贴边显示。本次为小变更，只调整服务器管理页卡片视觉，不改变 `ServerProfile.customIcon`、图标包缓存契约、`IconManagementRoute(mode)` 或导航契约。

已完成范围：

- 背景图标模式从卡片左下角改为右下角显示。
- 背景图标区域改为右下方向偏移裁切，使图标紧贴卡片右边缘和下边缘，不在边缘处留下空隙。
- 移除服务器卡片内部内容框的 `clipToBounds()`，避免图标被裁在 `YanamixCard` 默认内容内边距以内；最终裁切交给 Card 外形完成。
- 背景图标使用 `ContentScale.Crop` 填充水印区域，避免非正方形图片在背景区域内留下空白。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；固定水印尺寸、裁切偏移和移除内部裁切只是 UI 呈现约束，不限制图标内容或数量。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`

<!-- v1.61: 记录服务器图标设置刷新修复与左侧图标居中。 -->
##### v1.61（2026-06-25）

状态：服务器自定义图标设置后偶发不显示的问题已修复，左侧图标模式已改为按卡片 y 轴居中。该变更为小修复，不改变 `ServerProfile.customIcon`、`IconPackRepository.setServerIcon`、图标包缓存语义或导航契约。

问题与根因：

- 用户在图标管理页为服务器选择图标后，图标仓储已写入服务器自定义图标，但 app-shell 的 `onDone` 只执行 `nav.goBack()`。
- 服务器管理页的 `ServerManagementStateHolder` 被 app-shell 长期持有，返回时不会自动重新读取服务器列表，因此页面可能继续显示选择前的旧 `servers` 状态，看起来像“设置后无效”。

已完成范围：

- 新增 `handleServerIconSelectionDone(refreshServerManagement, goBack)`，图标选择成功后先刷新 `ServerManagementStateHolder`，再返回上一页。
- 新增 `ServerManagementStateHolder.refreshAfterExternalChange()`，复用既有 `load()` 读取服务器列表，并保留当前列表 / 图标展示 UI 模式。
- 新增 `ServerIconSelectionCompletionTest`，先验证旧行为只触发 `back` 会失败，再验证修复后调用顺序为 `refresh` -> `back`。
- 左侧图标模式下服务器卡片行改为 y 轴居中对齐，并保留 72dp 最小高度，使图标位于卡片视觉中线。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- 红测：`.\gradlew.bat :shared:app-shell:allTests`，`ServerIconSelectionCompletionTest.iconSelectionRefreshesServerManagementBeforeReturning` 失败，实际只执行 `back`。
- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:app-shell:allTests
  .\gradlew.bat :shared:feature:server-management:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：修复后均 `BUILD SUCCESSFUL`。

证据：

- app-shell：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- app-shell test：`shared/app-shell/src/commonTest/kotlin/me/paxton/yanamix/appshell/ServerIconSelectionCompletionTest.kt`
- server state holder：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementStateHolder.kt`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`

<!-- v1.60: 记录服务器卡片图标展示方式切换。 -->
##### v1.60（2026-06-25）

状态：服务器卡片自定义图标展示方式切换已完成。本次为小变更，只调整服务器管理页卡片视觉与页面内 UI 状态，不改变 `ServerProfile.customIcon`、图标包缓存契约、`IconManagementRoute(mode)` 或顶层导航目的地。

已完成范围：

- 服务器管理页右上角选项新增两种图标展示方式：左侧图标、背景图标；新增文案按 `AppLanguageSettings.lockedDisplayLanguage` 分支。
- `ServerManagementUiState.Content` 增加页面内 `ServerIconPresentation`，`ServerManagementStateHolder` 在测试连接、登录、退出、删除、重新加载等状态切换中保留当前展示方式。
- 左侧图标模式沿用服务器卡片左侧展示，改为 `ContentScale.Fit` 等比显示。
- 背景图标模式将服务器自定义图标放在卡片左下角，使用低透明度和白色提亮叠色，并向左下偏移裁切为约五分之四可见的水印式背景。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；固定图标尺寸和裁切偏移只是 UI 尺寸约束，不限制图标内容或数量。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server feature：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/`

<!-- v1.59: 记录图标管理卡片和标签条视觉调整。 -->
##### v1.59（2026-06-25）

状态：图标管理展示视觉调整已完成。本次为小变更，只调整 `IconManagementScreen` 展示样式，不改变 `IconManagementRoute(mode)`、图标包导入 / 缓存契约或服务器自定义图标数据流。

已完成范围：

- 图标卡片改为更紧凑的小型纵向卡片，网格自适应最小宽度收紧为更小卡片密度。
- 每个图标统一在正方形显示区域内渲染，`AsyncMediaImage` 使用 `ContentScale.Fit`，非正方形图标按原比例等比缩放，不裁剪。
- 图标包标签条改为接近附件的横向下划线式标签：标签文字与三点菜单横向排布，选中标签使用主色文字和底部主色指示条，底部保留细分隔线。
- 标签条继续保持横向滚动；标签固定宽度和图标正方形显示区域均为 UI 尺寸约束，不限制图标包数量、图标数量或图片内容。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:icon-management:allTests
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- icon feature：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreen.kt`

<!-- v1.58: 记录图标管理标签页样式与可视区优先缓存修订。 -->
##### v1.58（2026-06-25）

状态：图标管理标签页样式与导入 / 缓存语义修订已完成。该变更修订 ADR-0026 的图标缓存契约：导入 / 更新只等待 JSON 元数据，不再等待全部图标图片下载；图标图片按当前窗口可见顺序优先缓存到本地。

已完成范围：

- 图标包切换器从分段按钮改为类似浏览器标签页的横向标签条；每个标签固定宽度，标签过多时横向滚动，每个标签内保留更新 / 删除选项按钮。
- 图标包链接导入成功后，JSON 元数据落库即展示图标卡片；未缓存图标先使用远程图片 URL 展示，不继续用全屏“正在导入”遮罩等待图片缓存。
- `IconPackRepository.cacheIcons(packId, iconNames)` 支持按调用方传入顺序缓存图标；图标管理页通过 `LazyGridState.layoutInfo.visibleItemsInfo` 按实时可见卡片顺序触发缓存。
- 服务器选择未缓存图标时，`setServerIcon` 会先缓存该单个图标，再保存服务器自定义图标引用和本地路径。
- `RealIconPackRepositoryTest` 改为验证导入阶段只请求 JSON，随后 `cacheIcons` 按 `second`、`first` 的可视顺序请求图片并写入本地缓存。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；固定标签宽度只是 UI 尺寸约束，不限制图标包数量。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:data:allTests :shared:feature:icon-management:allTests
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- ADR：`docs/adr/0026-stage-8-server-icon-management.md`
- icon feature：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreen.kt`
- icon state holder：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementStateHolder.kt`
- icon data：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/icon/RealIconPackRepository.kt`
- icon test：`shared/data/src/commonTest/kotlin/me/paxton/yanamix/data/icon/RealIconPackRepositoryTest.kt`

<!-- v1.57: 记录图标管理页面交互校准与导入修复。 -->
##### v1.57（2026-06-25）

状态：图标管理页面交互校准与导入修复已完成。本次为小变更，不改变路由集合、模块边界或 ADR-0026 决策，仅修正实现与需求 / ADR 之间的偏差。

已完成范围：

- 移除图标管理页面内独立的"导入图标包"按钮，导入入口统一收敛到右上角选项菜单（添加图标包）。
- 搜索框语义从"按图标包名称过滤图标包列表"改为"按图标名称过滤当前选中图标包内的图标"，搜索框标签同步更新为"搜索图标名称"。
- 修复导入功能无效：`RealIconPackRepository.normalizeSourceUrl` 新增 GitHub 文件页链接（`github.com/owner/repo/blob/branch/path`）到 raw 链接（`raw.githubusercontent.com/owner/repo/branch/path`）的规范化，用户粘贴 GitHub 网页链接时不再把 HTML 当 JSON 解析失败。
- 导入成功后自动选中新导入的图标包，避免用户认为"没有变化"。
- 新增 `RealIconPackRepositoryTest` 回归测试，用 Ktor MockEngine 验证 GitHub blob 链接导入后图标包落库且图标字节缓存到本地。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:data:allTests :shared:feature:icon-management:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- icon feature：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreen.kt`
- icon data：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/icon/RealIconPackRepository.kt`
- icon test：`shared/data/src/commonTest/kotlin/me/paxton/yanamix/data/icon/RealIconPackRepositoryTest.kt`

<!-- v1.56: 记录服务器图标管理页面、本地图标包缓存与服务器自定义图标实现结果。 -->
##### v1.56（2026-06-25）

状态：服务器图标管理与服务器自定义图标入口已完成。该变更按 ADR-0026 作为 Stage 8 中变更落地：新增 `IconManagementRoute(mode)` push 页面，不改变 `ServerManagement` / `Library` / `Search` / `Settings` 顶层目的地，不接入 Stage 7 下载 / 离线体系。

已完成范围：

- 新增 `shared:feature:icon-management`，同一页面支持 `ManageOnly` 与 `PickForServer` 两种模式；从服务器管理页右上角进入时，点击图标卡片无动作；从服务器卡片“自定义图标”进入时，点击图标卡片写回目标服务器图标并返回。
- 服务器管理页右上角选项新增“图标管理”，服务器卡片选项新增“自定义图标”；新增 UI 文案按 `AppLanguageSettings.lockedDisplayLanguage` 分支。
- 图标管理页提供搜索框、图标包横向单选标签条、图标包更新 / 删除选项、顶部添加图标包 / 更新所有图标包选项，以及图标卡片网格展示。
- 新增 `IconPackRepository` 与 `RealIconPackRepository`，支持按图标包链接导入、更新单个图标包、更新全部、删除图标包和本地图标缓存；图标包身份按来源 URL 归一化。
- `ServerProfile` 增加可选 `ServerCustomIcon`，`ServerRepository` / `RealServerRepository` 增加服务器自定义图标写回与持久化；删除被服务器使用的图标包时会清理对应服务器图标引用。
- 图标包仓储层新增错误文案按 `AppLanguageSettings.lockedDisplayLanguage` 分支，避免本轮新增的用户可见错误提示硬编码单一语言。
- 修复 `DataModuleTest` 对 `dataRealServerModule` 绑定的陈旧断言，补齐 commonTest 侧 `PlatformServices` fake，并将断言更新为当前真实绑定 `CachingMediaRepository`。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；导入 / 更新失败会暴露真实错误，更新现有图标包失败时不覆盖旧包。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:data:allTests :shared:feature:icon-management:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- ADR：`docs/adr/0026-stage-8-server-icon-management.md`
- 导航地图：`docs/architecture/01-navigation-map.md`
- icon feature：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/`
- icon data：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/icon/RealIconPackRepository.kt`
- server persistence：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/server/RealServerRepository.kt`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`

<!-- v1.37: 修复添加 / 编辑服务器弹窗聚焦时的高度抖动，保持浮动标签并锁定字段高度；弹窗尺寸只随增删备选线路变化。 -->
##### v1.37（2026-06-17）

状态：在 v1.36 宽度稳定基础上修复添加 / 编辑服务器弹窗高度方向的尺寸变化，要求除显式增删备选线路外整个弹窗不应有尺寸变化。本条记录经多轮排查与用户复核，最终定位与方案如下。

排查过程（含已废弃方案）：

1. 必填提示撑高 / 失焦报错：必填输入框无论是否报错都恒定保留一行 supporting text 高度（保留）。
2. 已废弃 / Superseded：曾推断聚焦瞬间弹跳来自可滚动弹窗的 `BringIntoViewRequester` 自动滚动，并用 `LocalBringIntoViewSpec` 在指针 / 遥控输入下关闭“聚焦即滚动”。**用户复核确认抖动并非聚焦自动滚动导致**，且该改动会移除聚焦自动滚动这一有用能力，故本轮已回退该方案、恢复默认 `BringIntoViewRequester` 行为。
3. 当前方案：用户精确观察到——单独点击一个输入框无抖动；切换点击两个输入框时，在两个输入框 label 上浮 / 下沉动画时长内出现一次轻微抖动；若切换发生在两个有“必填”提示的输入框间抖动稍大。据此定位根因为 **Material 浮动标签（label）在空输入框聚焦 / 失焦时的上浮 / 下沉动画，叠加必填提示文本出现 / 消失，使 OutlinedTextField 在动画期间测量高度发生细微变化**，从而让聚焦框以下元素弹跳。按用户决定：**保留浮动标签，锁定字段高度**。

该变更只调整必填输入框 supporting text 高度占位与弹窗内输入框的高度锁定，不新增 route、不改变顶层目的地、不改变 domain/data 持久化契约，也不改变必填判定与提交校验逻辑，且恢复了聚焦自动滚动能力。

已完成范围：

- `RequiredServerTextField` 无论是否报错都恒定保留一行 supporting text 高度：报错时显示“必填”并标红，未报错时使用不可见占位空行。
- 新增 `Modifier.lockGrownHeight()`：记录弹窗内输入框出现过的最大高度，用 `heightIn(min)` 钉住，使字段高度只增不减、不随聚焦 / 失焦 / 报错回缩，label 动画期间布局不再变化；字体放大等更高需求仍可继续增大、不裁剪。已应用到主表单与备选线路的服务器名称 / 线路名称、服务器地址、端口、路径、用户名、密码等输入框。
- 回退“聚焦关闭自动滚动”方案，恢复默认 `BringIntoViewRequester`：聚焦输入框仍会按 Compose 默认滚动进可视区（保留该能力，且在 Android 软键盘下不回归）。
- 弹窗宽度沿用 v1.36 的 `fillMaxWidth` 稳定方案；尺寸变化只来自显式增删备选线路。
- 状态提示文本与端口默认值提示由测试连接 / 登录 / 地址输入触发，不在聚焦路径上，本轮未改动其显示策略。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；高度锁定为“只增不减”的稳定策略、有代码注释说明依据，不裁剪合法内容、不静默降级。

验证：

- Windows Gradle 命令（Git Bash 经 `cmd.exe` 调用 Windows `gradlew.bat`，因 Git Bash 导出 `NoDefaultCurrentDirectoryInExePath` 需用 `.\gradlew.bat` 显式相对路径）：
  ```bash
  MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\try-mpv && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat :shared:feature:server-management:allTests :shared:ui:foundation:allTests'
  MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\try-mpv && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin'
  ```
- 结果：两条命令均 `BUILD SUCCESSFUL`；`server-management` 的 `compileKotlinDesktop` / `compileAndroidMain` 实际执行通过，`app-shell` 的 `desktopTest` / `allTests` 通过。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。`Modifier.lockGrownHeight()` 已编译通过；高度锁定为运行期交互表现，建议在真机 / 真实窗口手动复核聚焦切换不再弹跳。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`（`Modifier.lockGrownHeight()` 及其在必填 / 普通输入框上的应用）
- fix report：`docs/fix-reports/stage-8-server-dialog-connection-lines.md`

<!-- v1.36: 修复添加服务器弹窗输入框聚焦时的细微抖动。 -->
##### v1.36（2026-06-17）

状态：修复添加 / 编辑服务器弹窗中输入框获得焦点时整个弹窗细微抖动的问题。该变更只稳定 Dialog 文本区域与成对输入行的宽度测量，不新增 route、不改变顶层目的地、不改变 domain/data 持久化契约，也不改变表单校验与登录逻辑。

已完成范围：

- `YanamixDialog` 的文本内容容器改为填满 Dialog 可用宽度，避免内容按当前 focus 状态的 intrinsic 宽度反复测量。
- 添加 / 编辑服务器弹窗的可滚动表单容器、地址 / 端口行、用户名 / 密码行显式填满可用宽度，稳定带权重输入框的布局计算。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- dialog wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixForm.kt`
- fix report：`docs/fix-reports/stage-8-server-dialog-connection-lines.md`

<!-- v1.35: 补充服务器弹窗端口默认值、连接成功提示色和列表编辑入口。 -->
##### v1.35（2026-06-17）

状态：按用户要求补充服务器管理细节交互。v1.34 中“移除测试连接按钮”的表述已被本次用户要求对测试连接成功反馈的要求覆盖，当前有效行为以 v1.35 为准。该变更只调整服务器管理页 UI 状态、表单默认值和 foundation 菜单 wrapper；不新增 route、不改变顶层目的地、不改变 domain/data 持久化契约。

已完成范围：

- 测试连接成功时，添加 / 编辑服务器弹窗内提示文本显示为绿色；失败仍显示错误色并保留真实错误文本。
- 服务器地址填写 `http` / `http://...` 时端口提示显示 `80` 并默认填充 `80`；填写 `https` / `https://...` 时端口提示显示 `443` 并默认填充 `443`；用户直接填写端口后保持用户输入。
- 服务器列表中每个服务器增加选项按钮；当前选项列表只提供“编辑”。
- 点击“编辑”后复用添加服务器窗口结构，标题改为“编辑服务器”，确认按钮改为“保存”，并回填服务器名称、主线路和备选线路。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- server state：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementUiState.kt`
- foundation menu：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixMenu.kt`
- success color token：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/theme/Color.kt`
- fix report：`docs/fix-reports/stage-8-server-dialog-connection-lines.md`

<!-- v1.33: 修正添加服务器弹窗必填字段与触发式错误展示。 -->
##### v1.33（2026-06-17）

状态：修正添加 Emby 服务器弹窗表单校验。用户明确只有标注“选填”的服务器名称和路径是选填；其余字段应为必填，且初始不标红，只在字段失焦一次后仍为空，或点击登录后统一展示缺失必填项。

已完成范围：

- 主线路必填字段调整为：服务器地址、端口、用户名、密码。
- 备选线路必填字段调整为：线路名称、服务器地址、端口；路径仍为选填。
- 必填字段初始不显示错误；字段获得过焦点并失焦后若仍为空则标红并显示“必填”。
- 点击“登录”时，如果存在缺失必填项，不提交登录请求，并标红所有缺失必填字段。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- fix report：`docs/fix-reports/stage-8-server-dialog-connection-lines.md`

<!-- v1.32: 记录添加服务器弹窗结构化表单与备选线路契约扩展。 -->
##### v1.32（2026-06-17）

状态：添加 Emby 服务器弹窗已改为结构化表单，并将备选线路从纯 UI 状态提升为 domain/data 可持久化的服务器连接线路契约。该变更影响 `ServerProfile`、`ServerLoginRequest` 与 `RealServerRepository` 的服务器记录结构，属于中变更；见 ADR-0021。不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 主线路表单改为四行：服务器名称（placeholder：选填，自动获取）、服务器地址 + 端口、路径（placeholder：选填，无则留空）、用户名 + 密码。
- 弹窗左下角增加“添加备选线路”按钮；每次点击在下方增加备选线路的名称、地址 + 端口、路径三行表单。
- 每条备选线路分割线上提供“删除备选线路”按钮；线路名称为空时标记为必填并阻止提交。
- 新增 `ServerConnectionLine`，`ServerProfile` 增加 `alternateLines`，`ServerLoginRequest` 增加 `serverName` 与 `alternateLines`。
- `RealServerRepository` 登录成功后持久化服务器名称和备选线路；旧记录按空备选线路读取。
- 本次只完成表单、登录请求和持久化；备选线路的手动切换 / 自动故障切换和诊断展示已记录到 `docs/stage-follow-ups.md`，不伪装为已完成。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:data:desktopTest :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- ADR：`docs/adr/0021-stage-8-server-connection-lines.md`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- server contract：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/server/ServerProfile.kt`
- login request：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/repository/ServerRepository.kt`
- persistence：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/server/RealServerRepository.kt`
- fix report：`docs/fix-reports/stage-8-server-dialog-connection-lines.md`

<!-- v1.31: 记录服务器管理页短加载防闪与竖屏标题高度对齐。 -->
##### v1.31（2026-06-17）

状态：修复服务器管理页在顶层导航切换时的短加载闪屏，并统一竖屏 UI 下服务器管理页与媒体库页的页面标题高度。该变更只调整 app-shell 中服务器管理页状态持有范围、foundation 加载状态的可选显示延迟，以及 ServerManagement 页面标题布局；不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- `ServerManagementStateHolder` 提升为 app-shell 长期持有，避免每次切到服务器管理页都重新创建 holder 并重新进入初始 Loading。
- `LoadingState` 增加可选 `visibilityDelay` 参数，默认保持立即显示；服务器管理页单独设置 150ms 加载指示器显示延迟，用于短加载不显示“正在加载服务器…”。
- 服务器管理页标题栏改为与媒体库页标题相同的标题垂直 padding，右侧“添加”按钮不再撑高标题栏。
- 新增加载显示阈值说明见 fix report：`docs/fix-reports/stage-8-server-management-loading-and-title.md`。
- 本次未新增数据请求超时、失败判定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；150ms 只影响加载指示器何时显示，不影响数据加载、错误暴露或成功路径。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- server route 持有范围：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- loading state：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/state/LoadingState.kt`
- fix report：`docs/fix-reports/stage-8-server-management-loading-and-title.md`

## 详细 Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-19 | v1.234 | 顶层 tab fade 与全色板动画错峰（中变更）：同一个 Transition 驱动 AnimatedContent 与主题门控，running 冻结已提交目标，idle 后只提交最新 scene target；保留同 tab 换色、300ms/480ms、毛玻璃与 seed 生命周期。功能分支原编号 v1.228，合并 dev 时因 v1.228-v1.233 已占用而顺延 | Windows Desktop 四组合、单变量与 JFR 证明全色板逐帧 CompositionLocal 更新和双 live 页面树 fade 形成乘法成本；见 ADR-0031 v1.12、ADR-0033 v1.6 与归档调查 findings |
| 2026-07-22 | v1.227 | 推荐区背景与内容分轨：背景单独层纵向视差 50%；信息区+指示器与下方 rails 同 LazyColumn 正常滚动。`LibraryRecommendationParallaxTest`。 | 用户要求推荐信息/指示器与页面内容同滚动层级，背景图单独层 50% 错位滚动 |
| 2026-07-22 | v1.226 | 媒体库顶停推荐区加高（小变更）：fill=`viewport−reserve`；触底 `absoluteMin=minWindow−reserve+headroom`，自 min+headroom 起粘推荐，桌面最小 480 必触底。单测锁定逐渐触底。 | 用户要求顶停推荐+分类占满 Y；到达最小高度前触底要明显；最小高度时必触底 |
| 2026-07-20 | v1.225 | 重构推荐列表生成（中变更；见 Stage Change Proposal `docs/stages/changes/stage-8-recommendation-local-synthesis-from-watch-history.md`）。`LibraryStateHolder` 移除 `allLatest` 与 `MediaRepository.latest()` 调用，新增真加载时一次性定稿的 `recommendationDraft`：有继续观看时完全由继续观看所属媒体库分类 + 命中 genres/tags 按亲和度推算；无继续观看时确定性伪随机精选；屏蔽库时只从定稿池按 `isItemVisible` 剔除并补满 10，不重算、不重抽。ADR-0036 标 Superseded；ADR-0035 v1.2 补述「定稿池 + 过滤剔除」。 | 用户要求：无观看记录时本地未屏蔽库随机精选、有观看记录时完全由继续观看推算、均填满 10 且不含被屏蔽库内容、加载完成后屏蔽立即从定稿池剔除、下次加载才生成新列表。 |
| 2026-07-18 | v1.223 | 已实现并验证 List/Grid 按稳定 server id 的卡片共享边界位移与尺寸变形：`SharedTransitionLayout` + 无容器透明度过渡的 `AnimatedContent` 匹配两种真实 Lazy 布局，`sharedBounds` 以 `RemeasureToBounds` 让卡片内容随边界变化；Leading/Background 保留局部图标淡入淡出与槽位展开/收起。三服务器生产页面 Desktop 测试逐帧证明同一卡片的 left/top/width/height 中间值严格位于起止值之间，并持久化非单色截图；`server-management:check`、app-shell Desktop、Android mobile/TV 编译及 `git diff --check` 通过。 | 用户指出列表与网格内容量完全相同，要求切换表达同一批卡片的布局变化，而不是两张页面的替换。 |
| 2026-07-18 | v1.222 | 为服务器管理四种卡片展示组合补充相邻切换淡入淡出动画；对角交叉切换不作专项处理。 | 用户要求列表/网格与左侧/背景图标的四种方式切换不再瞬时跳变，同时明确排除两个维度同时变化的专项处理。 |
| 2026-07-18 | v1.221 | 合并并行的聚合 UX 与 UI quickfix 修订；保留聚合线 v1.210-v1.215，将 UI quickfix 顺延为 v1.216-v1.220，并同步 ADR-0042 TypeOrder 为 v1.24-v1.25。 | 两条分支从同一基线独立推进并产生版本号碰撞；本条显式记录重编号与关联文档同步，功能语义不变。 |
| 2026-07-18 | v1.220 | 播放器弹幕按钮改为 MingCute 实心三态图标，关闭 / 开启未匹配 / 开启已匹配分别映射 off / fill / on；媒体切换先清旧匹配态。 | 用户复核要求播放器状态使用三种实心语义图标；不改弹幕匹配、配置或用户文案。 |
| 2026-07-18 | v1.219 | 设置与播放器音轨入口统一为 `MusicNote`，弹幕入口统一复用 `ui:foundation` 的 MingCute 图标源。 | 用户指定最终图标语义；共享单一向量来源避免消费端复制。 |
| 2026-07-18 | v1.218 | 设置主页改为整页可滚动，九个入口补齐语义图标，并将清理缓存移动到诊断信息正上方。 | 紧凑高度下底部入口不可访问；本次保持原文字、摘要、分隔线和点击语义。 |
| 2026-07-18 | v1.217 | TypeOrder release target 改用 startOrder 物理槽映射与实时 viewport 原点，消除 overlay 归位后跳变。 | 生产红灯证明 baseIndex 重复跨 source slot 与 viewport 原点缺失叠加导致偏移。 |
| 2026-07-17 | v1.216 | TypeOrder 重构为 live Lazy 可见槽位、真实行内 translation 与显式 settle/button 事务。 | 旧冻结几何与根层全列表副本形成多重权威，滚动和释放修补会相互转移问题。 |
| 2026-07-17 | v1.215 | 删除 v1.214 自建 `YanamixLoadingRetryAction`；三页直接复用已有 `YanamixRefreshButton`，为其增加可选无障碍描述与内部 fade 过渡；分区标题行改为 `Arrangement.Start`，按钮可见边界到标题实测仅余 4.dp。 | 用户反馈自建组件过大，要求改用已有页面刷新按钮并减小按钮与标题间隙；属共享既有组件兼容扩展 + 三处同构 feature 小变更，不改逐服务器请求、重试回调或其他页面默认文案。 |
| 2026-07-17 | v1.214 | v1.213 的 Degraded 文字重试与 Success 无动作已废弃；三个聚合页改为共享固定 48.dp 前导槽，Loading 显示 24.dp 加载圈，所有请求终态显示同尺寸 Refresh 重试图标，二者使用 fade in/out 过渡且不推动服务器名称。 | 用户要求重试入口统一为图标、加载圈与重试图标等大且切换有动画，并要求不论加载结果均显示重试图标；属共享 UI + 三处同构 feature 的展示/交互小变更，不改逐服务器请求或重试所有权。 |
| 2026-07-17 | v1.213 | 聚合搜索、收藏、历史的分区标题行将 Loading 加载圈和 Degraded 重试按钮移到服务器名称之前；错误文本保留在标题行下方，并以真实生产 Screen 的 Desktop Compose bounds/截图回归覆盖 Loading、Degraded、Success。 | 用户要求将三个聚合页面每个服务器的加载态提示和重载按钮放到服务器名称之前；属三处同构 feature UI 小变更，不改逐服务器请求、退避重试、排序、rail 或导航。 |
| 2026-07-17 | v1.212 | 详情跨服 rail 新增 Missing 组，排序改为 Match → Loading → Missing → Degraded → NotFound；Missing/Degraded/NotFound 使用统一状态图标、提示与底部重试图标按钮；缺集/未收录文案更新并增加真实帧率行。 | 用户明确缺少当前集属于 !Match、位于 Degraded 前，并要求所有 !Match 终态统一布局及重试操作；属单 feature 展示/交互小变更，NotFound/Missing 只扩展显式手动重试，不改变自动 RetrySpec。 |
| 2026-07-17 | v1.211 | 详情跨服卡片按 Match → Loading → Degraded → NotFound 稳定分组；状态内容使用固定尺寸 crossfade、跨组使用 Lazy placement animation；Loading 提示改为上部服务器名 + 中下部加载圈/文本；优选星改为大拇指。 | 用户追加四项详情卡片体验要求并确认非匹配分组顺序、全部 Loading 往返状态动画及跨组位置动画；属单 feature UI 投影与呈现小变更，不改请求、重试、推荐算法、播放或导航。 |
| 2026-07-15 | v1.189 | 将类型顺序拖拽的单槽位限制提升到渲染帧边界，拖拽源行改为无手势透明占位，拖拽期间停用列表 placement animation。 | 用户复验 v1.188 仍出现同一帧内 2、3、4 项同时让位；根因为高频指针回调、占位行手势和 item 动画共同造成视觉/状态不同步。 |
| 2026-07-15 | v1.180 | 类型顺序弹窗改为按下即拖，跨上下区域即时互换临时列表项/标签，列表项可直接拖出恢复标签；详细行标签垂直居中。 | 用户 Desktop 实测反馈长按门槛、拖动中显示滞后和行内标签对齐问题；不改变比较算法与持久化契约。 |
| 2026-07-15 | v1.179 | 分辨率展示/比较统一为短边逐行 `p` 数字；修复 Dolby Vision HDR 分类；内部音频编码增加三档有损；Detailed 增加 HDR/音频类型完整自定义顺序与编辑弹窗。 | 用户实测 HDR 置顶仍误选 SDR，并要求更细内部音频等级和用户可控的服务器间类型顺序；见 ADR-0042 v1.7。 |
| 2026-07-15 | v1.178 | 将跨服务器来源评估升级为固定服务器内部版本选择 + 可配置服务器间排名，当前服务器复用已有 source 参评；新增 Settings 栈内“聚合与优选”子页、自动优选开关、三个基础预设与详细八项顺序。 | 用户明确多版本必须先服务器内选优，详细顺序仅作用于服务器间比较；属于领域、data、Details 时序、settings 持久化与导航共同变化的中变更，见 ADR-0042 v1.6。 |
| 2026-07-14 | v1.169 | 服务器卡片标签统一为系统 → 用户；编辑弹窗增加首行顶部间距与独立放大标签规格；用户标签拖拽改为全弹窗内容范围跟手移动，并为其他标签和输入项加入避让动画。 | 用户实机反馈卡片标签顺序错误、弹窗首行贴线、拖拽无效及移动/TV 标签尺寸不足；见 ADR-0046 v1.6。 |
| 2026-07-13 | v1.168 | 标签编辑弹窗重构为系统标签 → 用户标签 → 末尾输入项；系统标签固定只读，用户标签继续支持删除和拖动。 | 用户明确要求三类标签使用统一流式顺序，且输入项始终保持整个列表末项；见 ADR-0046 v1.5。 |
| 2026-07-13 | v1.165 | 标签编辑器增加 240dp 最小高度；Emby/Jellyfin 显示后台版本；用户/系统标签合并云；修复删除标签 Contextual Flow 越界 | 用户四项实机反馈；版本号新增 Datasource/Domain/JSON 数据流，见 ADR-0046 v1.2 |
| 2026-07-13 | v1.164 | 服务器标签预览由普通 `FlowRowOverflow` 改为 `ContextualFlowRowOverflow`，保留两行和准确 `+N` | Desktop 在标签回车保存后的 LazyGrid 重组中，普通 overflow indicator 于 composition 阶段读取尚未初始化的 `shownItemCount` 并崩溃；Contextual Flow 在 composition 阶段初始化计数 |
| 2026-07-12 | v1.163 | 新增服务器卡片自定义标签与标签云编辑（中变更，见 ADR-0046）：有序持久化、两行+N 预览、240dp Grid 最小列宽、首项输入/删除/长按拖动、即时保存失败回滚，并删除编辑表单重复钉选项。 | 用户逐项确认溢出、输入、保存、视觉和卡片尺寸策略并批准实现；涉及 domain/repository/JSON 契约，需中变更留痕。 |
| 2026-07-12 | v1.162 | 修复 v1.161 实机问题：胶囊改为高对比 Surface+边框并扩大与数量行间距；最近观看使用 `UserDataLastPlayedDate` 且不再用 `IsPlayed` 排除 resumable；自定义 Logo 改为 Full 原图解码。 | 用户实机复验确认三项仍失败；进一步诊断发现视觉对比不足、Emby 查询字段/过滤器错误和跨尺寸图片缓存复用三个独立根因。 |
| 2026-07-12 | v1.161 | 服务器管理卡片内容行与上次观看天数增量（小变更，见 ADR-0042 v1.4）：①名称+类型保持一体标题块，用户名移至有间距的内容第一行；②同行可显示距上次观看的整天数，“显示用户名/显示上次观看时间”为每服务器独立持久化开关；③Grid 半透明状态胶囊位于倒数第二行，Movie/Series 数量始终最后一行；④复用既有 `lastPlayedDate` 契约，缺失/失败不伪造日期。 | 用户明确要求调整服务器卡片信息层级、行序并新增上次观看天数独立开关；不改变页面职责、导航、领域边界或 Stage 范围，按小变更记录。 |
| 2026-07-12 | v1.160 | 服务器管理 Grid 固定卡片、每服务器用户名隐私偏好与 Emby 媒体计数增量（中变更，见 ADR-0042 v1.3）：固定高度、类型副标题、用户名独立开关、Movie/Series 数量与紧凑状态文案。 | 用户要求统一网格卡片尺寸、隐私展示并修复媒体数量长期显示未知；该版本详细执行留痕已记录于本文件顶部。 |
| 2026-07-12 | v1.159 | 服务器管理网格/卡片与聚合详情来源比较增量（中变更，见 ADR-0042 v1.2）：①服务器管理 List 保持紧凑横向卡片，Grid 使用独立纵向管理卡片；卡片新增显式「当前使用」、登录会话、参与聚合、侧边栏固定、备选线路数量、本地化类型，禁止把 loggedIn 表述为实时在线；②聚合详情在既有 series 判同上按当前选中单集（未手选时取 playbackTargetRef）映射其他服务器相同季/集，来源卡展示本次连接/媒体解析状态、Direct/Transcoded、分辨率、真实 HDR/SDR、视频编码/码率、音频编码/声道；③最多一个其他服务器候选按可用性 → delivery → 分辨率 → 码率 → 持久化顺序显示「自动优选」及原因，当前服务器不参评；④不展示检测耗时、不加固定超时，切集用 selectedEpisodeRef identity 拒绝旧结果；⑤标记纯展示，不修改 playbackTargetRef、preferredSourceId、主播放按钮、active server、卡片导航或实际播放来源。 | 用户完整审阅并批准服务器网格、卡片字段、来源比较卡、质量字段、默认比较集、唯一优选、排序及不展示耗时全部决策；需在实现前将原 series 级 surface 增量校准为 episode 级质量展示契约。 |
| 2026-07-12 | v1.158 | 澄清 v1.157 实现状态：整页 Rail planner/executor、可见图片 terminal failure 优先门控、推荐 primary+Logo 完成门控与自动化聚合门已完成；显式 multi-owner handle/promotion 事件及 Android/Desktop 真实全页遍历、无重复网络、磁盘复用证据仍开放 | 质量审查发现首次可见失败会过早释放优先级、当前推荐 Logo 未参与 Rail 启动门控，已修复并回归；同时避免将尚未实现/实测的 ownership 契约虚报为完成 |
| 2026-07-12 | v1.157 | 修订媒体库图片预热 Current Plan：v1.156 单相邻 MediaRow tracer 范围 Superseded，改为当前可见优先后逐 Rail 遍历整页全部实际渲染图片；保留 Rail-local/scoped identity/显式 handle 基础，刷新复用未变成功 identity 并重开失败机会，见 ADR-0030 v1.8 | 用户明确最终加载目标是页面停留后所有实际图片完成后台预热，而非轮到活动窗口才请求；属中变更，不改变 Stage 8 目标、route、repository contract 或跨页面调度边界 |
| 2026-07-10 | v1.144 | 侧边栏服务器废弃频率算法，改为显式钉选、手动排序、未登录保留和一次性旧数据迁移 | 用户重新定义侧边栏显示与排序策略，并明确取消当前服务器钉选不改变当前状态；见 ADR-0044 v2.0 |
| 2026-07-09 | v1.139 | 聚合收藏「集」卡改用继续观看卡样式、主副标题内容不变（小变更，取代 v1.138「集卡本体不变」旧决策）：用户要求「收藏的集卡片样式改用媒体库页面继续观看卡片的样式，主副标题内容不变」。`AggregateFavoritesRoute.EpisodeRail` 由原本地 16:9 图 + 标题（无进度条 / 剩余时长）改为复用公共 `ContinueWatchingCard`（16:9 图 + 进度条 + 高亮缩放 + 视口内优先预加载），但**主副标题内容不变**——以 `item.toWatchHistoryCardDisplay().copy(title = item.episodeMainTitle(), subtitle = item.episodeSubtitle(), remainingLabel = null)` 覆写展示模型的标题字段并置空剩余时长（收藏不显示剩余时间，进度条保留），仍取集卡自身的剧名（回退集名）主标题与 `SxEx · 集标题` 副标题，仅借用继续观看卡的进度 / 图片回落逻辑与观感。删除随之不再使用的 `episodeCardWidth`(240dp) token 与 `AsyncMediaImage`/`cornerRadiusM`/`aspectRatio`/`background`/`clip`/`graphicsLayer`/`ContentScale`/`RoundedCornerShape`/`LaunchedEffect`/`width`/`dp` 等导入。无新增用户可见文本（复用既有集卡文案与 11 语继续观看文案），无新增超时 / 截断 / 上限 / 重试 / 静默回退 | 用户在 v1.138 完成后追加要求收藏「集」卡也套继续观看卡样式；属小变更（单文件卡片呈现调整 + 未用导入清理，不新增 route / 不改顶层目的地 / 不改导航契约 / 不改数据契约），取代 v1.138 §「集卡本体不变」决策，ADR-0042 无需改动。经 `:shared:feature:favorites:compileKotlinDesktop` BUILD SUCCESSFUL 验证 |
| 2026-07-09 | v1.138 | 聚合模式卡片 / 标题统一（中变更，见 ADR-0042）：把媒体库页的媒体卡观感套到聚合模式各分区面。①**聚合搜索 / 聚合收藏媒体卡** 由各自私有卡（搜索 2:3 `AggregateSearchResultCard` / 收藏 2:3 `AggregateFavoritePosterCard`）改为公共 `MediaPoster`（`ui/foundation`），媒体项带集数（仅剧集 / 季 `episodeCountIfSeriesOrSeason`）+ 评分（`communityRating`）角标、演员项两值皆空降级为无角标海报；卡宽由 132dp 统一到 `posterWidth`(140dp)；外层裹 `YanamixHighlightableCard`（高亮缩放 1.06f）；分区容器由 `LazyHorizontalGrid(rows=Fixed(1))` 换为 `YanamixMediaRail`(LazyRow) 并接入视口内优先预加载 `RailImagePreloadLayers`（ADR-0030）。②**聚合收藏「集」标签** 集卡本体（16:9、无进度条 / 剩余时长）不变，仅由网格换 rail 并接入高亮缩放 + 预加载。③**聚合历史卡** 由私有竖版卡换为公共 `ContinueWatchingCard`（自媒体库继续观看卡 `WatchHistoryLandscapeCard` 抽取到 `ui/foundation`，含进度条 + 剩余时长 + 高亮 + 预加载）。④**媒体库标题加大**——聚合搜索 / 收藏 / 历史三面的分区（媒体库）标题由 `titleMedium` 统一为 `titleLarge`（22sp）；仅聚合模式，单服务器收藏不变。为跨面复用，从 `feature/library` 私有搬迁到 `ui/foundation` 公共：预加载链（`rememberRailImageLoadState`/`RailImagePreloadLayers`/`RailImageLoadState`/`railPreloadIndexes`/`isRailContentLoaded`/`appendVisibleImageLoadKeys`，`component/RailImagePreload.kt`）、`ContinueWatchingCard`（`component/ContinueWatchingCard.kt`）、`WatchHistoryCardDisplay`/`WatchHistoryNavigation`/`MediaItem.toWatchHistoryCardDisplay`/`toWatchHistoryNavigation`/`watchHistoryImageUrl`/`watchHistorySectionTitle`（`media/WatchHistoryCardDisplay.kt`），逻辑逐字保持不变，库测随迁至 foundation 并全绿；库侧删私有副本改消费公共版，零行为变化。新增尺寸 token `continueWatchingCardWidth`(200dp)/`continueWatchingCardImageHeight`(112dp)。无新增用户可见文本，无新增超时 / 截断 / 上限 / 重试 / 静默回退 | 用户经 `/grilling` 逐条确认：①聚合搜索 / 收藏媒体卡套用媒体库媒体卡；②聚合历史卡套用媒体库继续观看卡；③聚合收藏 / 历史媒体库标题加大；集卡本体保持不变仅接 rail / 高亮 / 预加载；属中变更（跨模块搬迁公共组件 + 聚合三面卡片 / 标题呈现统一，不新增 route / 不改顶层目的地 / 不改导航契约 / 不改数据契约），ADR-0042 无需改动 |
| 2026-07-08 | v1.136 | 新增页面内容跨页刷新触发机制（中变更，见 ADR-0041）：解决持久化根 tab holder 只在 init 读取一次、跨页写操作（收藏/已观看/播放结束）不回传导致列表陈旧的缺口。采用「事件通知 + 可见时重读」推送模型（对齐既有 `TrackSelectionRepository.observe` 范式，非全量值推送）。①domain 层新增 `DataChangeBus` 接口 + `DataChangeEvent` sealed（`FavoriteChanged(ref, favorite)` / `WatchedChanged(ref, watched)`），`events: SharedFlow`（replay=0、extraBufferCapacity>0、非挂起 `tryEmit`）；②data 层实现 `RealDataChangeBus` + DI `single`；③写通路成功后 emit——`setFavorite` 成功后 emit `FavoriteChanged`、`markWatched`/`markUnwatched` 成功后 emit `WatchedChanged`、`PlaybackRepository.stop` 产出 watched 后 emit `WatchedChanged`；④订阅 + 脏桶 + 可见重读——Library 只订 `WatchedChanged`（dirtyWatched→重读 watchHistory live 端点）、Favorites 订两者（→重读 favorites live）、Details 只订自身 ref/当前播放目标匹配的两者（→重读 details）；缓存端点重读走 `Default`（命中+SWR），live 端点仅 dirty 时重读；重读失败保留旧数据 + 保留 dirty 标记（不伪造成功）；⑤Route 层 `LaunchedEffect(activeTab/currentRoute)` → `holder.onVisible()`，可见边界才触发（栈顶页写自身不触发即时重读，保留乐观态，被覆盖后返回才带 dirty 重读）；⑥手动刷新（下拉/指针键/TV 菜单键）走 `ForceRefresh`，既有 `retry()` 保留用于错误态重试。无新增用户可见文本，无新增超时/截断/上限/静默降级（重读失败显式保留旧数据 + dirty） | 经 `/grilling` 设计问答确认：根 holder 持久化只读一次、无回传通道是陈旧根因；推送模型复用既有 `TrackSelectionRepository` 事件通知+重读范式，feature 层经 domain/data 不碰具体 datasource；属中变更（新增 domain 接口契约 + data 实现 + 多 feature holder 订阅 + Route 可见信号接线，不新增 route/不改顶层目的地/不改导航状态模型），已建 ADR-0041 |
| 2026-07-08 | v1.131 | 修复 v1.130 角标实机不显示（中变更，见 ADR-0040 v1.1）：①缓存还原——`CachedMediaItem` 表新增 `episode_count INTEGER`/`community_rating REAL` 两列，`insertOrReplace` 同步写入，`CachedMediaItem.toDomain` 还原 `episodeCount`/`communityRating`，`CacheSchemaMaintenance` 对旧库幂等 `ALTER TABLE ... ADD COLUMN`（沿用 `production_end_year` 范式）；`writeCachedItems` 写入两字段。browse 与 latest（推荐轮播）均走缓存，此前命中时两字段恒为 null → 媒体库角标不渲染。②缓存键递增——`browseCacheKey` 加 `browse:v2:` 版本段、`latest:v4`→`latest:v5`，按 ADR-0036「Fields 变更递增缓存键使其失效」既有约定，确保升级后首次进媒体库即拉新数据带角标（而非等 12h TTL）。③搜索/收藏 List 样式接线——`SearchResultRow`/`FavoritesResultRow` 取 `(result as? SearchResult.Media)?.item`，把 `episodeCount`/`communityRating` 传给 `MediaPoster`（MediaPoster 内部两值非空时渲染角标层）；Person 无 item 两值 null 无角标。④横幅纳入——移除 `SearchLandscapeCard`/`FavoritesLandscapeCard` 中 `if (displayStyle != BannerCards)` 的角标排除，四种样式统一加角标。无新增用户可见文本（纯数字），无新增超时/截断/上限/降级 | 用户反馈「1.媒体库页面无变化 2.搜索页面结果没有总集数 3.搜索页面给四种卡片样式都加上评分和集数 4.收藏页面也没有集数」；经 `/grilling` 勘察定位根因：媒体库为缓存未还原两字段、搜索/收藏默认 List 样式未给 MediaPoster 传角标数据、横幅被显式排除；属中变更（缓存 schema + mapper + 多页面 UI 接线，仍在 ADR-0040 已定义的 Stage 8 角标范围内补漏），已同步 ADR-0040 v1.1 |
| 2026-07-08 | v1.132 | 修复集数角标根因：查询 Fields 从未请求集数字段（中变更，见 ADR-0040 v1.2，续 v1.131）：v1.130/v1.131 反复修缓存与 UI 接线仍不显示集数——经 `/grilling` 追链定位真正根因：`ChildCount`/`RecursiveItemCount` 同为 Emby Fields 门控字段，不在查询 `Fields` 显式请求即返回 `null`；而 browse/search/favorites 三条查询 `Fields` 从未包含它们，故 `childCount` 恒为 `null`、集数角标在所有列表页从不渲染（搜索/收藏不走缓存却同样失败，正说明问题在数据源查询而非缓存）。本次：①`EmbyBaseItemDto` 新增 `@SerialName("RecursiveItemCount") recursiveItemCount: Int?`；②browse/search/favorites 三条 `Fields` 追加 `ChildCount,RecursiveItemCount`；③`toMediaItem.episodeCount` 按类型取字段——`Series`→`recursiveItemCount`（全季总集数，对齐用户「全季总集数」语义）、`Season`→`childCount`（本季集数）、其余→null，修正 v1.0/v1.1 对 Series 错用 `childCount`（实为季数）；④缓存键递增——`browse:v2`→`v3`、`latest:v5`→`v6`（集数语义变更，旧缓存行 episode_count 为旧值/null，须失效）；⑤测试 `searchMapsSeriesEpisodeCountFromChildCount`→`searchMapsSeriesEpisodeCountFromRecursiveItemCount`，mock 加 `ChildCount:5`+`RecursiveItemCount:62`，断言 Series 取 62（总集数）。无新增用户可见文本（纯数字），无新增超时/截断/上限/降级 | 用户第三次反馈「媒体库剧集集数角标仍不存在、收藏页仍无评分和集数、搜索页也没集数」；`/grilling` 追全链发现前两轮均未触及根因——集数字段从未在任何查询 Fields 请求，属数据源层缺口；属中变更（DTO/mapper/查询 Fields/缓存键，仍在 ADR-0040 Stage 8 角标范围内），已同步 ADR-0040 v1.2。经 `:datasource:emby:allTests` + `:shared:data:desktopTest` 全绿验证 |
| 2026-07-08 | v1.133 | 评分新增 CriticRating fallback（中变更，见 ADR-0040 v1.3，续 v1.132）：用户要求「详情页和收藏页季卡片评分」+「所有用评分处 CommunityRating 优先、CriticRating fallback、均无则不显示」。①DTO `EmbyBaseItemDto` 增 `@SerialName("CriticRating") criticRating: Double?`；②mapper 提取 `resolveDisplayRating(community, critic) = community ?: critic?.let { it / 10.0 }`，在 `toMediaItem`/`toMediaDetail`/`toSeasonSummary` 三处填充 `communityRating`（注释说明该字段持有「已解析的展示用评分」，CommunityRating 优先、CriticRating/10 归一化 fallback）；③所有已请求 CommunityRating 的查询 Fields（detail/browse/favorites/latestDetail×2/search/seriesChild 共 7 条）追加 `CriticRating`；④修正 `formatRatingOneDecimal`（MediaPosterBadges）与 `formatRating`（DetailsScreen）截断 bug——`(value*10).toLong()` 改为 `round(value*10)/10.0`，否则浮点下 8.7 实存 8.6999… 截断得 8.6，CriticRating/10 归一化后同样受影响；⑤缓存键 `browse:v3`→`v4`、`latest:v6`→`v7`（Fields 变更 + 解析值变更，旧缓存行无 critic 数据/未应用 fallback，须失效）；⑥加测试 `searchResolvesDisplayRatingWithCriticRatingFallback`（community=7.5 优先 / community 缺失回退 critic=85→8.5 / 双 null 三场景）。无新增用户可见文本（纯数字），无新增超时/截断/上限/降级 | 网络查证：CriticRating 为 0-100 RT 番茄计尺度（与 CommunityRating 0-10 不同），须 /10 归一化才能填同一角标；Season 两字段通常均 null（评分挂 Series 层），季卡片能否显示取决于数据，符合「均无则不显示」收尾。归一化有查证依据（非 AGENTS.md 禁止的无依据逻辑）。属中变更（DTO/mapper/查询 Fields/缓存键/显示函数，仍在 ADR-0040 Stage 8 角标范围内），已同步 ADR-0040 v1.3 |
| 2026-07-08 | v1.134 | 角标视觉微调（小变更，见 ADR-0040 v1.4）：用户反馈「集数角标数字偏下不在圆圈正中间、评分角标数字大小和三角区域不匹配」。①集数圆形角标：`TextStyle.badgeLine()` 用 `LineHeightStyle(Alignment.Center, Trim.Both)`（包 `androidx.compose.ui.text.style`）裁掉文字行上下多余行距（旧 includeFontPadding 效应使字形居中线框下方显偏下），字形真正居中。②评分三角角标：`labelSmall`(~11sp) 在 48dp 三角偏小，但直接放大字会撞斜边被裁切（48dp 三角最多容 ~12sp 不裁切），故同时放大 `triangleSize` 48→56dp、文字升到 `labelLarge`(~14sp)，两者匹配且不裁切。仅改共享组件 `MediaPosterBadges` 私有样式/尺寸，不改 API/数据链路 | 用户反馈角标视觉问题；属小变更（共享组件私有样式/尺寸微调，不改 route/数据/契约），已 `:shared:ui:foundation:allTests` 全绿验证 |
| 2026-07-08 | v1.135 | 评分三角区域缩到 90%（小变更，见 ADR-0040 v1.5）：用户反馈「评分三角区域缩小到现在的90%」。`triangleSize` 56→50.4dp（v1.4 的 90%）。缩小后 `labelLarge` 文字仍不裁切斜边——「8.5」约 24dp 宽、`badgeLine()` Trim 后约 16dp 高 + padding 4+4，需 H ≥ 48dp，50.4 满足。文字大小不变。仅改共享组件 `MediaPosterBadges` 私有尺寸 | 用户反馈三角区域偏大；属小变更（共享组件私有尺寸微调，不改 route/数据/契约），已 `:shared:ui:foundation:compileKotlinDesktop` 全绿 |
| 2026-07-07 | v1.129 | 播放器改单一稳定调用点消除全屏切换时画面重载 / 全屏错乱（中变更，见 ADR-0033 v1.4，续 v1.128）：v1.128 按 `fullscreenActive` 把 `App.kt` 播放覆盖层写成 `if(全屏){...}else{...}` 两分支，两分支各自用**结构不同的父链**包裹同一 `playerContent` lambda（全屏分支 `Box.padding(padding)`；窗口分支 `Box.background` → `PageBackAction` → `Box.padding(backAwarePadding)`）。虽是同一 lambda，但组合树位置随分支切换而变——点全屏按钮 `fullscreenActive` 翻转时 Compose 从一分支销毁 `PlayerRoute`、在另一分支重建，整条 mpv 播放器 / surface 绑定 / `Win32PlayerFullscreenController` 被拆毁重建：桌面端被销毁的控制器 `unregisterHandles()` 会退出原生全屏，新建控制器 `_isFullscreen=false` 与壳层 `playerFullscreen=true` 失步，表现为画面重载 + 全屏错乱。本次把覆盖层重写为**单一稳定调用点**：外层 `Box`（`fillMaxSize`，仅窗口态经 `.then` 追加 `background`）→ 恒存在的内层包裹 `Box`（`fillMaxSize().padding(padding)`，仅窗口态经 `.then` 追加 `padding(top = avoidanceTop)`）→ 首子节点 `PlayerRoute`（唯一调用点，identity 恒定）；`systemBackHandler` 位置固定；`PageBackButton` 作为**尾部条件兄弟节点**仅窗口态追加 / 移除。foundation 侧从 `PageBackAction` 提取公开 `pageBackAvoidanceTop(layout, contentTopInset)`（避让顶距）与 `PageBackButton(...)`（定位返回箭头），`PageBackAction` 改为内部复用二者、行为零变化；`App.kt` 窗口态用「`padding(padding)` + `padding(top = avoidanceTop)`」两段叠加等价 `PageBackAction` 内部私有的 `TopAddedPaddingValues`。全屏切换只改修饰符取值 + 增删尾部兄弟，`PlayerRoute` 永不重建。仅改壳层 `App.kt` 覆盖层结构与 foundation 提取，`PlayerRoute` / `playerOverlay` 状态 / `AppNavigationState` / 导航测试不动，i18n 无新增文本 | 用户反馈「点击全屏按钮后的行为不符合原 try-mpv-overlay 分支行为且存在严重问题」；经 `/grilling` 逐条确认：症状为画面重载 + 全屏错乱、根因为 v1.128 双调用点、修法为单调用点 + 兄弟节点叠加、提取 `PageBackButton` 复用。try 合并前是单 `when(currentRoute) is Player` 调用点、全屏只切修饰符——本次即对齐该结构。属中变更（改播放覆盖层组合结构与 foundation API，不改 route / 顶层目的地 / 模块边界 / 导航状态契约），已同步 ADR-0033 §6（v1.4）。经 `:shared:app-shell` `compileKotlinDesktop` + `compileAndroidMain` + `:shared:ui:foundation:allTests` + `:shared:app-shell:allTests` 全绿验证 |
| 2026-07-07 | v1.128 | 播放器窗口态覆盖层补页面背景色 + 返回浮层（中变更，见 ADR-0033 v1.3，续 v1.127）：v1.127 把播放器改回内容区内覆盖层后仍残留两处窗口态缺陷——①播放画面按 `padding` 内嵌后，覆盖层四周边距处透出底下标签栈顶页面（如详情页，桌面端 mpv `--wid` 透明洞周围尤为明显）；②覆盖层不是 NavDisplay 条目，未随 v1.114 的 `PageBackAction` 下沉获得返回浮层，窗口态无返回入口。本次按窗口态 / 全屏态分流重写 `App.kt` 播放覆盖层块：窗口态最外层 `Box` 铺不透明**页面背景色** `MaterialTheme.colorScheme.background`（外层应用主题，与用户「页面背景色」措辞一致，非播放页强制深色），盖住底层页面消除透出，再用 `PageBackAction`（`backLabel=退出播放`，既有文本不改）包裹播放主体，返回浮层与其他次级页面同位同式（内容区左上角、横屏避开侧边栏与 ADR-0020 桌面标题拖拽带）；**播放主体必须套用 `PageBackAction` 下发的 `backAwarePadding`（而非原始 `padding`）**——因桌面端播放画面是 mpv `--wid` 原生子窗口，会盖住其边界内一切 Compose 内容（含更高 zIndex 的返回按钮），只有用 `backAwarePadding` 把嵌入区整块下推到返回按钮下缘之外，按钮才落在其上方背景色区、不进原生窗口边界（对齐 try 合并前 v1.118「让 `AppRoute.Player` 遵守 app-shell 返回浮层安全区」）；全屏态维持原样——不铺背景、不加 `PageBackAction`，画面铺满客户区，退出走播放器自身叠加控制条。`PlayerRoute` 调用抽为局部 `playerContent` lambda 供两分支共用避免漂移；`systemBackHandler` 两分支均 `nav.goBack()`（全屏刻意保持合并版直接退出，续 v1.127 有意偏离）。仅改壳层 `App.kt` 渲染包裹，`playerOverlay` 状态 / `AppNavigationState` / 导航测试不动，i18n 无新增文本 | 用户反馈「①播放器窗口态时播放器嵌入窗口外的其他区域应使用页面背景色，当前会透出媒体详情页；②窗口态未在非嵌入区渲染返回按钮，返回按钮应与其他页面位置和方式一致」；经 `/grilling` 逐条确认：覆盖层铺不透明页面背景色、用 `PageBackAction` 包裹、背景与返回仅窗口态加（全屏保持铺满）；属中变更（改播放覆盖层呈现与返回浮层宿主，不改 route / 顶层目的地 / 模块边界 / 导航状态契约），已同步 ADR-0033 §6（v1.3）。经 `:shared:app-shell` `compileKotlinDesktop` + `compileAndroidMain` + `allTests` 全绿验证 |
| 2026-07-07 | v1.127 | 播放器渲染位置回归 try-mpv-overlay 合并前行为（中变更，见 ADR-0033 v1.2）：合并时误取 new-ui 的「根层全屏覆盖层」渲染——播放器作为独立 `Box` 盖在 scaffold 之上、遮住侧边栏与返回入口；本次改回「内容区内覆盖层」——把 `PlayerRoute` 移进 `YanamixNavigationScaffold` 内容 lambda 内、`AnimatedContent`（标签 NavDisplay）之后，盖在当前标签内容之上、侧边栏 / 底部导航之内，窗口态下侧边栏与返回入口仍可见、播放画面只占内容区（与 try `6d64bfd` 的 `when(currentRoute) is Player` 渲染一致）。同时还原两处 try 合并前存在、合并版丢失的播放器外壳行为：①进播放器收起侧边栏（scaffold 调用补 `sideNavigationResetSignal=playerRoute` / `sideNavigationResetExpanded=false`）；②竖屏进播放器回调（Details `onPlay` 补 `if (orientationUi==PortraitUi) onPortraitPlayerNavigationRequested()`）。`AppNavigationState` 的 `playerOverlay` 状态语义与换集原地换源（ADR-0029）完全不变，仅改壳层 `App.kt` 渲染位置，导航状态与 `AppNavigationStateTest` 不动。全屏返回键**保持合并版**「直接退出播放器」，未还原 try 的「非 TV 全屏时先退全屏再退播放器」层——对 try 的**有意偏离**，经用户在 `/grilling` 中明确确认 | 用户反馈「点击播放按钮进入播放器的预期行为不正确，播放器页面和行为以 try-mpv-overlay 分支合并前为准」，并明确「进入播放器时播放器为嵌入页面的窗口状态，侧边栏 / 返回按钮等组件应当存在」；经 `/grilling` 逐条勘察 try `6d64bfd` 与合并版差异并确认还原范围；属中变更（改页面渲染归属与播放入口流程，不改 route / 顶层目的地 / 模块边界 / 导航状态契约），已同步 ADR-0033 §6（v1.2）。经 `:shared:app-shell` `compileCommonMainKotlinMetadata` + `allTests` 全绿验证 |
| 2026-07-07 | v1.126 | 合并 new-ui 与 try-mpv-overlay 两分支（方式A 统一合并点），采用 try 分支的 plan/history 拆分结构，将 try 分支的 desktop 播放器 overlay 执行留痕 v1.56-v1.63 顺延为 v1.118-v1.125 | 两分支各自独立开发后需在同一合并提交上会合；new-ui 的 v1.56-v1.117 版本号保持不变，try 的 overlay 版本号整体顺延 +62 以消解同号冲突，并保留其内部交叉引用一致；本行记录该合并动作本身，避免静默修改 Stage Plan |
| 2026-06-24 | v1.125 | 移除 desktop player overlay `SetWindowPos` 的 `SWP_NOREDRAW`，保留 `SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOCOPYBITS` | 用户补充确认偶现跟手发生在 overlay 刚被鼠标唤出时，说明动画 / 交互 invalidation 偶然补足了被 `SWP_NOREDRAW` 抑制的重绘；透明 Compose overlay resize 需要允许正常 redraw 触发稳定 relayout（合并自 try-mpv-overlay 分支，原 v1.63） |
| 2026-06-24 | v1.124 | 修复 Windows 主窗口原生边缘拖拽 resize 期间 overlay 不跟随：拖拽期间使用起始 `lastBounds` 偏移 + 实时 owner client rect 同步，新增 `IsIconic` guard 与几何纯函数测试 | 模态 resize 循环期间 Compose main / overlay composition 都不运行，旧路径依赖 stale `lastBounds` 和 overlay composition 触发，导致主窗口拖拽 resize 时 overlay 尺寸不跟随；AltSnap 路径不进入同一模态循环所以表现正常（合并自 try-mpv-overlay 分支，原 v1.62） |
| 2026-06-24 | v1.123 | 将详细执行留痕与完整 Revision History 从 Stage 8 plan 迁移到独立历史文件，主计划只保留版本号和修改日期索引 | 用户反馈 Stage 8 计划被修订记录塞满，需要降低主计划噪音，同时保留历史记录可追溯（合并自 try-mpv-overlay 分支，原 v1.61） |
| 2026-06-23 | v1.122 | Desktop 播放器 overlay 改用主窗口客户区内容坐标定位，替代 v1.121 的 child HWND `GetWindowRect` 几何源；`PlayerSurfaceHost` 不再发布 overlay bounds，sync 层持有 owner HWND 并用 `ClientToScreen` 转屏幕坐标 | 用户反馈现有播放器 UI 定位准确性和稳定性不足，并要求评估改用主应用窗口定位；提交 `b23c83c` 已完成代码重构但缺少文档记录，本条补齐执行留痕和 fix report（合并自 try-mpv-overlay 分支，原 v1.60） |
| 2026-06-23 | v1.121 | Desktop 播放器几何刷新重构：废弃 Compose scene bounds + owner client physical size 换算，改为以 mpv AWT child window HWND 的 `GetWindowRect` 作为唯一位置尺寸来源；desktop surface request 不再随 resize preferredSize 变化反复重绑；首次有效几何前隐藏 overlay | 用户反馈初始进入、主窗口缩放和侧边栏展开/收起时播放器 UI 频繁错位、抖动和频闪；排查确认旧方案仍混用 Compose scene、owner client 与 AWT child window 坐标/刷新节奏，且 resize preferredSize 变化会触发 mpv `--wid` surface unbind/bind（合并自 try-mpv-overlay 分支，原 v1.59） |
| 2026-06-23 | v1.120 | Desktop 播放器 overlay 只能跟随主窗口移动 / 缩放，不允许自身拖动 / 缩放；按 owner client physical size 修复 overlay 偶发尺寸和定位偏差；竖屏 UI 点击播放时切到横屏 UI 并让 Player 初始收起侧边栏 | 用户要求横屏 UI 播放器 UI 不能作为独立可拖拽/缩放窗口，并反馈 overlay 偶发小于播放画面且定位不正确，同时要求竖屏 UI 进入播放自动切横屏并收起侧边栏（合并自 try-mpv-overlay 分支，原 v1.58） |
| 2026-06-23 | v1.119 | Desktop 播放器区域不覆盖横屏侧边栏；`AppRoute.Player` 保持顶层导航可见，播放器视频 surface 与透明 overlay 均限制在侧边栏右侧的页面内容区 | 用户补充播放器区域不覆盖侧边栏；该变更延续 v1.118 的页面内播放器与透明 overlay 方案，只修正导航占位边界（合并自 try-mpv-overlay 分支，原 v1.57） |
| 2026-06-23 | v1.118 | Desktop 播放器进入时先不做播放器独占整窗，改为只加载到应用页面区域；控制组件仍使用透明 overlay 叠加，但 overlay bounds 跟随播放器页面区域，并让 `AppRoute.Player` 遵守 app-shell 返回浮层与窗口控制安全区 | 用户要求进入播放器时保持应用边缘缩放、窗口控制组件、窗口拖拽和页面返回按钮均生效，并补充播放器控制组件仍然使用叠加方案；该变更只调整播放器呈现范围，不改变 route、导航状态、模块边界或播放器 API（合并自 try-mpv-overlay 分支，原 v1.56） |
| 2026-07-06 | v1.117 | 收藏页卡片样式对齐搜索页（中变更，见 ADR-0037 _Amendment 2026-07-06_）：除「集」标签外的电影/剧集/演员/季四个标签，卡片样式由原「海报 2:3 ⇄ 背景 16:9 双态工具栏切换、统一 `posterWidth=140.dp`」改为与搜索页完全一致的四种样式（列表 List / 媒体卡片 PosterGrid 2:3 `132.dp` / 背景横版 BackdropCards 16:9 `280.dp` / 横幅 BannerCards 4:1 `360.dp`），切换方式改为工具栏 `ViewAgenda` 图标打开底部弹窗单选列表（`YanamixSelectionRow`，同搜索页 `DisplaySheet`）；演员标签同套四种样式（横版/横幅下头像 Banner 缺失回退 Backdrop→Thumbnail→Primary）。「集」标签仍不显示样式切换入口、固定 16:9 集卡片版式，但集卡宽度由 `140.dp` 放大 70% 至 `238.dp`。持久化保留每标签独立键 `favorites.<tab>.displayStyle`（电影/剧集/演员/季各自独立存储，刻意不采用搜索页单一全局键），存储值改用四态枚举 `poster_grid`/`list`/`backdrop_cards`/`banner_cards`。新增用户可见文本（列表/媒体卡片/背景横版卡片/横幅卡片）经 `AppDisplayLanguage` 分支提供 | 用户要求收藏页媒体卡片样式除集以外均与搜索页选择、尺寸、逻辑相同；经 `/grilling` 逐条确认：采用全套四种样式含列表、底部弹窗单选、完全采用搜索页 132/280/360.dp 尺寸、演员套用全套、集不参与切换但集卡放大 70%、持久化按电影/剧集/演员/季分开存储；属中变更（改页面卡片呈现与样式持久化取值，不改 route/顶层目的地/模块边界/数据契约），已在 ADR-0037 追加 _Amendment 2026-07-06_ 并保留原双态方案为 Superseded |
| 2026-07-06 | v1.116 | 新增收藏页（侧边栏第 5 个顶层目的地，中变更，见 ADR-0037）：`AppRoute.Favorites`（无参，读当前激活 Server）+ `NavTab.Favorites`（`forTopLevelRoute` 登记、`setActiveServer` 换服务器时随 Library/Search `clearToRoot`）+ app-shell `NavId.Favorites`/`appNavigationItems`（Main 段，Library 之下）/`navRouteFor`/`favoritesHolder`（构造同 `searchHolder`）/`entry<AppRoute.Favorites>`（缺服务器回退 `MissingServerContent`）/`backLabel=null`；**不进竖屏底部导航**（不入 `compactNavigationItems`）。数据侧新增可选能力：`MediaDatasource.favorites(session, query)` + `MediaRepository.favorites(query)`（均默认 `Unsupported`），返回 `SearchResult`（承载 Person）；Emby 实现打 `GET /Users/{UserId}/Items?Filters=IsFavorite&Recursive=true`，`IncludeItemTypes` 按标签取自 `mediaTypes`（Movie/Series/Season/Episode），演员标签走 `MediaQuery.favoritePeople=true` 分支发 `IncludeItemTypes=Person` 经 `toPersonSearchItem` 映射；`RealMediaRepository`/`CachingMediaRepository` 均直通不缓存（同 `searchResults`）。新增 `shared/feature/favorites` 模块（注册进 `settings.gradle.kts`）：顶部 `YanamixSegmentedControl` 切电影/剧集/演员/集/季五标签，每标签筛选按钮（演员标签始终保留即使无维度）、除集外每标签卡片样式按钮（无排序按钮），卡片样式按标签持久化（`favorites.<tab>.displayStyle`），筛选选项从已加载结果本地聚合（去「仅收藏」开关），进入只加载当前标签、其余标签按需加载并在本次访问内缓存。卡片：电影/剧集用媒体库海报卡（2:3），季用详情页 `SeasonCard`（图 `fillMaxWidth`），演员用详情页 `CreditCard`（图改 `fillMaxWidth`，点击进 `PersonDetails`），集用详情页 `EpisodeCard`（16:9，主标题=剧名、副标题=季集号+集标题+其他信息，点击进 `Details(mediaRef=seriesRef, playbackTargetRef=episodeRef)`），全部用同一 `YanamixMediaGrid(minCellWidth = posterWidth)` 保证统一卡宽。新增用户可见文本经 `AppDisplayLanguage` 分支提供 | 用户要求为侧边栏加入收藏页顶层目的地（遵守当前激活 Server，顶部五标签选择器，除集外每标签提供与搜索相同的筛选与卡片样式按钮、集只显示筛选按钮，电影/剧集用媒体库卡片、季用详情页季卡、演员用详情页演员卡、集用详情页集卡）；经 `/grilling` 逐条确认（集卡主标题改剧名+副标题、演员标签保留筛选按钮）；属中变更（新增顶层目的地 + 数据源列收藏能力，不改既有 route/模块边界），已新建 ADR-0037 并同步导航地图与自适应 UI 文档 |
| 2026-07-05 | v1.115 | §5.8 推荐页数据源改用个性化推荐端点（中变更，见 ADR-0036）：`EmbyDatasource.latest()` 主路径由旧的「`/Items/Latest` 两步最新入库」改为一步请求 `/Users/{UserId}/Suggestions`（个性化推荐，依用户观看历史返回「因为你看了…/相似」条目，且支持 `Fields` 一步返回完整元数据），新增端点 `EmbyEndpoint.userSuggestions(userId)` 与查询参数 `toEmbySuggestionsQueryParameters()`（字段集对齐 `latestDetailQueryParameters` + `IncludeItemTypes`/`Limit`/`EnableUserData`/`EnableImages`）；仅当 Suggestions「成功但为空」（新用户/无观看历史）时回退到旧两步最新入库流程（抽取为私有 `latestByRecentlyAdded()`，`/Items/Latest` 取 ID → `/Items?Ids=` 拉完整字段），Suggestions 请求失败（网络/鉴权/非 2xx）直接返回失败、不静默回退。`MediaDatasource.latest` 方法名与签名不变，domain/repository/caching/UI 与 ADR-0035 归属过滤链路全部不受影响；补 `EmbyDatasourceAuthTest` 三用例（有结果走 Suggestions 不打 Latest / 空回退两步且轻量步不带日期字段 / 失败不回退） | 用户要求推荐页改用个性化推荐端点；经 AskUserQuestion 确认主端点 `/Users/{UserId}/Suggestions`、空结果回退 `/Items/Latest`；属中变更（datasource 语义与请求形态变更，不新增 route/顶层目的地/模块边界，方法契约不变），已新建 ADR-0036 |
| 2026-07-05 | v1.114 | 返回按钮浮层下沉到 NavDisplay 条目内部消除进场错位（中变更，见 ADR-0022 修订注记）：根因是返回浮层此前作为 `YanamixNavigationScaffold` 的 `content()` 兄弟节点渲染在 NavDisplay 之上，其显隐由 `backLabel` 驱动、`currentRoute` 一变为可返回路由即就地 `fadeIn`，而页面本体经 NavDisplay `transitionSpec` 从右横向滑入——两者不在同一动画子树，按钮瞬间定位淡入、页面还在滑，造成进场突兀。改法：`ui/foundation` 新增页面级 `PageBackAction`（返回浮层 + 自带返回顶部避让，横竖屏统一），在 `App.kt` 里包裹全部 7 个可返回条目（Details/PersonDetails/LibraryBrowse/MediaList/AppearanceSettings/Diagnostics/IconManagement），使返回浮层天然处于 NavDisplay 滑动子树内，随页面 push/pop 横向滑动、Android 预测式返回手势自动跟手；壳层 `PortraitNavigationAction` 收敛为仅在根页（`backLabel==null`）显示汉堡、push 到子页时 `fadeOut` 交接；横屏分支移除旧返回浮层与其顶部避让，`content` 只下发基础 `contentTopInset`。呈现位置与 ADR-0022 约束（不进侧边栏、避开 ADR-0020 桌面标题拖拽带、页面标题不与浮层重合）及既有避让数值全部不变 | 用户经 `/grilling` 反馈「进入存在返回按钮的页面时会先在播放切换动画时立刻出现返回按钮再侧移进入页面，十分突兀」，逐条确认：返回随页面一起横向滑入/滑出、横竖屏行为一致、覆盖所有带返回按钮的页面、根页汉堡 push 时淡出交接；属中变更（返回浮层呈现宿主由壳层下沉到条目内，route/顶层目的地/导航栈/模块边界不变），已就地补 ADR-0022 修订注记 |
| 2026-07-05 | v1.113 | （合并自 `media-info-markbutton` 分支；原分支版本号 v1.108，因与本分支 v1.108(Nav3) 冲突而在合并时顺延为 v1.113）§5.5 P4 Details 剧集选择与选轨加载交互校准：集卡第一次点击只选中并切换简介/播放按钮/选轨器，再次点击已选中集才进入播放器；无继续观看目标时集列表默认无选中态但预览第一季第一集，点击季切回季简介并预览该季继续观看集或第一集；选中集卡增加 primary 边框；简介/播放按钮/选轨器使用快速淡入淡出；选轨/播放信息请求抽取通用 RetrySpec 并退避重试，达到上限后页面不显示错误文案但保留错误状态并显示不可用态 | 用户 grilling 确认详情页集卡防误触播放、季/集层级简介、Material3 加载态、不可用态和媒体库图片退避参数共用需求；变更限于 `shared/ui/foundation` 与 `shared/feature/details`，不改 route / domain / datasource 契约 |
| 2026-07-05 | v1.112 | （合并自 `media-info-markbutton` 分支；原分支版本号 v1.107，因与本分支 v1.107(per-tab 回退栈) 冲突而在合并时顺延为 v1.112）§5.5 P4 Details 操作行 UI 精修（小变更）：(a) logo 下方按钮行（`DetailsHeroBackdrop.logoActions`）新增「标记已看」按钮 `MarkWatchedButton`，接既有 `MediaUserDataUseCase.markWatched`/`markUnwatched`（经 `DetailsRoute`→`DetailsStateHolder` 新增 `mediaUserDataUseCase` 参数注入），作用于 `playbackTargetRef`（影片自身或当前选中集，与播放按钮同集语义），按钮态由 `DetailsUiState.Content.currentTargetWatched` 派生（优先 `localTargetWatchedOverride` 乐观覆盖，否则集级/详情主对象 `watchedState`），写回失败显式 `watchedError` 不伪造成功；换集/换季重置 override。(b) 版本/音轨/字幕三分离选轨器（旧 `SourceSelector`+`TrackSelector`×2）合并为单个三分胶囊 `TrackSegmentedPicker`（圆角胶囊 + `VerticalDivider` 分段，竖屏/横屏堆叠 `fillWidth` 均分、横屏内联按内容宽），任一段无数据（sources 空 / audio 空 / subtitles 空）隐藏该段、全空则整胶囊不渲染；删除旧 `SourceSelector`/`TrackSelector`/`LandscapeTrackSelectors`。新增文本（按钮无障碍描述、watchedError）经 `AppDisplayLanguage` 分支提供（与 `toCreditCategoryLabel` 同构）。补 `DetailsStateHolderTest` 两用例覆盖标记/取消标记作用于目标集 | 用户要求「媒体详情页 logo 下方按钮行加入标记已看按钮」「三个分离的选轨器改为一个三分胶囊按钮，任一轨道无数据则不显示该部分」；AskUserQuestion 确认胶囊为 segmented 单控件、标记已看作用于播放按钮对应显示的集；属小变更（仅 Details feature 内 UI 增量与既有 use case 接线，不新增 route / 不改模块边界 / 不改 `MediaDetail`/`MediaUserDataUseCase` 契约 / 不改 `AppRoute` 导航参数） |
| 2026-07-05 | v1.111 | 归属机制由「仅剧集」泛化为「任意条目」并补继续观看两层过渡动画（中变更，见 ADR-0035 v1.1）：(a) **修复「隐藏媒体库时电影未隐藏」缺陷**——根因是把 `MediaItem.libraryId`(=`parentId`) 当电影所属顶层库直接采信，但真实 Emby 电影 `parentId` 可能指向子文件夹/合集节点或缺失，与剧集同属不可靠；改为统一判定规则：条目自身 `libraryId` ∈ 本服务器已知顶层库集合才直接采信（平库，零请求），否则（含 `null`）与剧集一样经 Ancestors 归属解析，`LibraryStateHolder` 新增 `knownLibraryIds` 与 `itemLibraryById`、`resolveAttribution(latest + watchHistory)` 覆盖推荐与继续观看；(b) 归属表/领域方法由剧集专用改条目通用：`SeriesLibraryAttribution.sq`→`ItemLibraryAttribution.sq`（列 `series_id`→`item_id`、键 `serverId+itemId`）、`MediaRepository.resolveSeriesLibraryId`/`cacheSeriesLibraryAttribution`→`resolveItemLibraryId`/`cacheItemLibraryAttribution`，同步 `CachingMediaRepository`/`CacheCleaner`/`CacheSchemaMaintenance`/`LibraryBrowserStateHolder`；(c) **继续观看显隐补两层 `animateItem` 过渡**——`LazyColumn` 内「标题+行」合并为单个稳定 `key("watch-history")` 的 `Column` 带块级 `animateItem`（整块淡入淡出），内层 `LazyRow` 每张卡片再带卡片级 `animateItem`（部分过滤时逐卡位移/淡变，行不硬切） | 用户报告「管理媒体库弹窗隐藏某媒体库时 1.电影没有隐藏 2.继续观看 rail 内容显隐要有过渡动画」；经 `/grilling` 逐条确认：电影与剧集共用同一 Ancestors 归属机制、仅在 `libraryId` 非已知顶层库（含 null）时解析（稳态零请求）、就地泛化重命名未提交的剧集专用表/方法、继续观看两层动画；属中变更（沿用 ADR-0035 数据流不新增 route/顶层目的地/导航契约），已就地修订 ADR-0035 至 v1.1 |
| 2026-07-03 | v1.106 | §5.8 P-T8 取色时机改「视觉主导页」+ 滑动 / 过渡减速（小变更）：(a) 推荐区取色切换判定从「松手吸附后稳定 `currentIndex`、不在拖拽跟手中插值」改为「视觉主导页」——新增纯函数 `recommendationPagerDominantIndexDelta(dragOffsetPx, pageWidthPx)`（相邻页在推荐区可见宽度过半即主导，阈值 `pageWidthPx/2`，含手动拖动跟手实时判定），`RecommendationPager` 取色链从 `LaunchedEffect(items, currentIndex)` 改订阅 `colorIndex = shiftIndex(currentIndex, dominantDelta)`、`onPrimaryImageLoaded` 门控改按主导页实时快照判定；(b) 推荐区吸附 / 翻页滑动动画 `RecommendationSettleDurationMillis` 180ms→260ms；(c) 整张色板过渡 `SceneThemeTransitionMillis` 300ms→480ms 并与图片 crossfade（`ImageTransitionSpec.crossfadeMillis`=300ms，保持不变）解耦。补 `LibraryRecommendationPagerDragTest` 两用例覆盖半屏阈值离散切换 | 用户要求「将推荐页面切换改色的时机改为图片滑动到过了推荐区域一半时切换，含手动拖动也是；同时减缓一点滑动动画速度和全局主题色切换时的过渡速度」；见 ADR-0031 §4.3 v1.10（旧切换判定标 Superseded）；属小变更（反转 §4.3 一条取色切换判定子决策 + 两个 UI 呈现时长常量，`onSceneSeedChange` 签名 / 模块边界 / 取色契约不变） |
| 2026-07-03 | v1.105 | §5.8 场景种子上报悬置修复（小变更）：`LibraryRoute`/`DetailsRoute` 场景种子上报从 `SideEffect { onSceneSeedChange(...) }` 改为 `LaunchedEffect(coverSeed, dynamicThemeEnabled) { onSceneSeedChange(...) }`。根因（v1.9 补正）：`coverSeed` 在 `onCurrentPagePrimaryLoaded`/`onCoverImageLoaded` 回调内的 `scope.launch{}` 协程里被裸写——这是对 `MutableState` 在 Compose recompose phase 之外的写，仅标记失效、需等下次 Route 重组才同步；`SideEffect` 依赖外层 Route recompose 才执行。首屏 state `Loading→Content` 高频重组时 `SideEffect` 被反复捎带、首张取色顺带上报（故首张生效）；翻页/换媒体后界面稳定、state 不再变、Route 不再重组 → `SideEffect` 不再执行 → 新 `coverSeed` 悬置、上报不到 app-shell、`sceneSeed` 停在旧色 → 翻页不换色。`LaunchedEffect(key)` 在 key 变化时确定性重启并执行，直接订阅 `coverSeed`，不依赖外层是否重组。v1.104 的 `key(media.ref)` 修正的是内存命中分支 `LaunchedEffect(url)` 不重启导致新页不回调取色的下游问题（必要但不足）；v1.105 修正的是协程内裸写 `MutableState` + `SideEffect` 依赖外层重组的上游悬置问题，两者叠加才完整恢复翻页换色。上报用 `Color` 值类型结构相等，不会因 `resolveColorScheme` 每次返回新实例触发重组循环 | 用户经第二轮 `/grilling` 反馈 v1.104 修复 + 重新构建后「媒体库推荐区域翻页仍然没有进行主题色调整」；PaxGRILL 诊断日志证实 `coverSeed` 翻页后已更新到新色但 `SideEffect REPORT`/`onSceneSeedChange UPDATING` 行消失、`sceneSeed` 停在首张色；见 ADR-0031 v1.9；属小变更（仅改场景种子上报机制，签名 / 模块边界 / §4.3 取色契约 / null 语义不变） |
| 2026-07-03 | v1.104 | §5.8 P-T8 翻页取色失效修复（小变更）：`RecommendationPager` 三层 `RecommendationPageLayer`（prev/current/next）调用点从无 `key` 的 positional 调用改为 `key(media.ref)` 显式 rezoned。根因：预加载链把新页图写入内存缓存后，翻页让新页移入 current 槽位走 `AsyncMediaImage` 内存命中分支（`remember(url){ memoryCache.get }` + `LaunchedEffect(url){ onImageLoaded(cached.image) }`），但 Compose positional 复用语义下该槽位未被以新 url 重新挂载，`LaunchedEffect(url)` 不重启，新页不回调取色；`LaunchedEffect(items,currentIndex)` 补救路径取 `loadedPrimaryByIndex[currentIndex]` 为空（预加载 `RecommendationPageImagePreloader` 不写该注册表）。结果仅首张图（首次未命中加载 `onSuccess` 直接触发取色）生效。`key(media.ref)` 让换页=换节点，内存命中分支同步直接渲染无加载闪烁；与 `LazyList key(item.id)` 同属既定 Compose 模式 | 用户经 `/grilling` 反馈「推荐页面翻页时更换动态主题色功能未生效」——开了开关仅首张图生效后续不换；见 ADR-0031 v1.8；属小变更（仅改 `RecommendationPager` 内部组合语义，签名 / 模块边界 / §4.3 取色契约不变） |
| 2026-07-03 | v1.103 | §5.8 场景色生命周期修正（小变更）：修正 v1.6/v1.102 `LaunchedEffect(currentRoute){ sceneSeed=null }`（换路由清空）+ `effectiveScheme = if (sceneSeed != null) animatedScheme else globalScheme`（条件跳变）在场景页间切换 / 新场景页加载期造成的闪回全局调色板与闪切。改为：`sceneSeed` 持有「最近一次成功取色」种子，仅离开场景动态上下文（当前路由非 `Library`/`Details`，或对应动态主题开关关）时由 `LaunchedEffect(currentRoute, currentSceneDynamicEnabled)` 清空；`onSceneSeedChange` 仅非空 seed 更新（场景页回传 null=加载中/取色失败不清空，保留上一成功种子作加载态底色）；`effectiveScheme` 始终取 `animateColorSchemeAsState(sceneTarget)`（离开场景页也由动画从场景色平滑过渡到 globalScheme）。`LibraryRoute`/`DetailsRoute` 文档注释同步更新 null 语义 | 用户反馈三点：动态主题色不随推荐页翻页切换、主题色切换需过渡而非闪切、媒体库进入详情页加载态不应恢复应用主题色两动态主题页间在图片出现后过渡切换；保留逻辑依据为用户显式需求且不改变正常成功路径非隐藏兜底；见 ADR-0031 v1.7；属小变更（在 v1.6 作用域内修正场景色生命周期与缓动语义，`onSceneSeedChange` 签名不变仅 null 语义调整，模块边界不变） |
| 2026-07-03 | v1.102 | §5.8 主题系统 P-T6/P-T8 作用域扩展（中变更）：场景动态主题 `YanamixTheme` 包裹从 `LibraryRoute`/`DetailsRoute` 子树上提到 app-shell 导航壳层级。两 Route 移除 `themeMode`/`systemInDark`/`amoled`/`globalSeed` 参数与自包 `YanamixTheme`/`resolveColorScheme`/`animateColorSchemeAsState`，新增 `onSceneSeedChange: (Color?) -> Unit` 经 `SideEffect` 回传场景种子色（null=未启用/取色未成功）；`AppShell` 新增 `sceneSeed` state + `LaunchedEffect(currentRoute){ sceneSeed = null }`（换路由重置防残留），统一 `resolveColorScheme`+`animateColorSchemeAsState` 派生 `effectiveScheme`，用 `YanamixTheme(effectiveScheme)` 包裹整棵 `YanamixNavigationScaffold`——侧边栏（Rail/Side）/ 底部栏（Bottom）/ 竖屏展开抽屉 + 内容区全部跟随场景动态色，调色板在该页完全不生效；`windowOverlay` 保留在 `YanamixTheme` 外（继承全局主题）。回传用 seed（`Color` 结构相等）而非 ColorScheme 避免 app-shell 无限重组 | 用户要求「动态主题色的应用范围包含该页面所有组件和此时的侧边栏，即调色板完全不在此时生效」；AskUserQuestion 确认「全部导航壳跟随」（代价：竖屏滑推荐页底部栏逐页换色，用户接受）；见 ADR-0031 v1.6；属中变更（主题应用边界从 Route 子树扩到 Route 子树+导航壳，已同步更新 ADR-0031 §4.2/§4.3 原文 v1.6 标注） |
| 2026-07-03 | v1.101 | §5.8 主题系统 P-T3 + P-T7 落地：P-T3 平台强调色读取（Android `WallpaperColors.getPrimaryColor()` 取壁纸主色作种子，API 31+/S 守卫，`addOnColorsChangedListener` 跟随壁纸；Windows JNA 读 `HKCU\Software\Microsoft\Windows\DWM\AccentColor` BGR→RGB 重排为 packed ARGB Long，值 `-1`(0xFFFFFFFF) 视为 DWM「未启用强调色」平台客观标志返回 null、Linux 返回 null），`systemAccentColor == null` 时系统强调色开关直接置灰（`YanamixSwitchRow(enabled=systemAccentAvailable)`），`dynamicColorEnabled=true` 时调色板网格整体置灰但保留选中态显示；外观设置调色板段上方新增「主题色」段标题 + 系统强调色开关（i18n 简中+英文），经 `AppearanceStateHolder`（6 路异构流嵌套 combine Triple 合并）/`AppearanceRoute`(`systemAccentAvailable`)/`SettingsStateHolder`/`SettingsUiState.Content`/`AppearanceStrings` 全链路接 `SettingsRepository.setDynamicColorEnabled`，app-shell `App` 下钻 `systemAccentAvailable = systemAccentArgb != null`。P-T7：新增 `Shapes.kt` 定义 `YanamixShapes: Shapes` 把 Material3 Shapes 各级圆角映射到 `Dimens` corner radius tokens，`YanamixTheme` 的 `MaterialTheme` 加 `shapes = YanamixShapes` | P-T3/P-T7 实现；见 ADR-0031 v1.5；DWM AccentColor `-1` 为 Windows 平台客观标志非拍脑袋截断；属小变更（实现细节落地，契约 / 模块边界 / §2.6 互斥语义不变） |
| 2026-07-02 | v1.100 | §5.8 主题系统 P-T2 落地：预设调色板 12 组依赖由占位 `material-color-utilities` 改为用户确认的 MaterialKolor `com.materialkolor:material-kolor` 2.1.1（material-color-utilities 的 KMP 官方封装）；`resolveColorScheme` 经 `dynamicColorScheme(seedColor, isDark, isAmoled=false)` 真正消费 `seed` 生成 tonal 色板（AMOLED 仍由末步统一置黑）；`AppearanceScreen` 新增「主题色 / 调色板」段 12 色块选中高亮网格接 `SettingsRepository.selectPalette`（§2.6 互斥 setter，选调色板即关系统强调色）；Settings 主页入口摘要按 §2.5「模式与色源始终显示」追加「色源」= 调色板名 | P-T2 实现；见 ADR-0031 v1.2；属小变更（实现细节与依赖坐标澄清，能力 / 契约 / 模块边界不变） |
| 2026-07-02 | v1.99 | 主题系统改造修订到 v1.1：追加媒体库动态主题（`libraryDynamicThemeEnabled`）跟随 `RecommendationPager` 当前页 primary backdrop 取色、作用于 `LibraryRoute` 子树、翻页 300ms `animateColorAsState` 过渡、取色失败保留上次种子；Level 2 色源明确为**双字段互斥**（`dynamicColorEnabled` + `selectedPalette`）语义与 UI 互斥禁用规则；`systemAccentColor == null` 时系统强调色开关直接置灰不可点；AMOLED 优先于场景动态主题（Dark + AMOLED 强制 `background`/`surface = Black`，种子色只影响着色层）；外观设置从内联段落改为独立子页面 `AppearanceSettingsRoute`（push 路由），Settings 主页顶部只放一个入口 row + 动态摘要副标题，子页面按三段式排布（主题模式 / 主题色 / 动态主题 / 深色模式）；`SettingsRepository` 字段表补 `library_dynamic_theme_enabled` 与全部默认值列；i18n 文案清单补齐 | 用户强调"浅色 / 深色是一切主题的大前提"三层认知模型，并要求媒体库动态主题作为独立场景覆盖能力；外观子页面入口便于未来扩展字体 / 密度 / Shape 等外观相关项；见 ADR-0031 v1.1 与导航地图 2026-07-02 修订 |
| 2026-07-01 | v1.98 | 新增 §5.8 P-T 主题系统改造任务段：基础模式切换（浅色 / 深色 / 自动）+ 动态色彩 / 12 组预设调色板 + 播放页强制深色 + 详情页封面取色动态主题 + AMOLED 纯黑；分层落点含 `SystemAppearanceProvider` 平台抽象、`SettingsRepository`（方案 A 内部 StateFlow 缓存不改 SettingsStore 契约）、`YanamixTheme` 多参数重构；新依赖 `material-color-utilities` + `androidx-palette`；桌面强调色只做 Windows，Linux 不实现 | 用户要求引入完整主题系统（四类能力）；属中变更，见 ADR-0031；`SettingsStore` 响应式升级用方案 A（用户确认），桌面强调色范围用户确认只做 Windows |
| 2026-07-01 | v1.97 | 修正 v1.96 卡片高亮与图片放大实现：底色层改为容器自身 `animateColorAsState(surface→focusHighlight)` 填满整个卡片（非外扩底板）；`focusHighlight` 从 `primaryContainer` 改为 `surfaceVariant`（灰色）；间隙从 `spacingXS` 加大到新增 token `cardHighlightPadding`=10dp；图片放大幅度从 1.08f 降为 1.06f；修复 `LocalCardHighlighted` 在 content lambda 外读取导致永远 false 的根因；修复 `graphicsLayer` 在 `clip` 之后导致放大被裁回的 modifier 顺序问题；搜索页海报/横版/横幅三种卡片标题副标题移入卡片内部；新增迁移 MediaRow / CategoryRail / EpisodeCard / CreditCard / SeasonCard；季卡片移除选中态图片边框、尺寸对齐演职人员卡片 | 用户实跑反馈：图片放大被裁切不可见、高亮应为整卡背景灰色非边框、间隙不够大、搜索三种样式标题应为卡片内部标题、媒体库分类行/详情页卡片遗漏；见 v1.97 执行留痕 |
| 2026-07-01 | v1.96 | 含图片卡片新增悬停/焦点/按压高亮底板（与卡片本体留 `spacingXS` 间隙，`focusHighlight` 主题语义色淡入）与图片略微放大（`graphicsLayer` 1.08f `spring()` 动画）；新增 `YanamixHighlightableCard` 组件 + `LocalCardHighlighted` CompositionLocal + `ColorScheme.focusHighlight` 扩展属性接入点 + `MediaPoster.imageScale` 参数；迁移 SearchPosterCard / SearchLandscapeCard / SearchResultRow / WatchHistoryLandscapeCard / PosterActionCard 五类卡片，排除推荐区轮播 | 用户要求所有含图片卡片在悬停/焦点时高亮与卡片本体存在间隙且图片略微放大；该变更新增 foundation 组件与主题接入点，不新增 route、不改变导航流程、不改变数据流契约 |
| 2026-06-28 | v1.94 | 媒体库顶部推荐页图片加载改为当前显示页优先，当前页主视觉图成功后按推荐顺序逐页预加载后续页面；相邻拖拽层未放开前不抢先请求图片 | 用户要求推荐页面优先加载当前显示内容，当前页面加载完成时自动顺序加载后续推荐页面内容 |
| 2026-06-27 | v1.93 | 修订媒体库分类内容行与搜索结果年份字段策略：Browse/Search 请求 `PremiereDate,EndDate`，开始年份按 `ProductionYear ?: PremiereDate.year` 映射，Latest/Resume 不为该副标题规则请求日期字段；搜索媒体副标题显示年份跨度 | 用户反馈部分媒体卡片缺年份、部分跨度不正确，并要求推荐轮播/继续观看不请求年份日期信息、搜索结果也显示年份跨度；见 ADR-0028、ADR-0029 |
| 2026-06-27 | v1.92 | 修订媒体库分类内容行 Series 卡片年份规则：缺少 `EndDate` 时显示 `开始年份-至今`，并同步 ADR-0029 与 Emby 协议文档 | 用户确认 Series 结束年份仍使用 `EndDate`，但 `EndDate` 不存在时应填充“至今” |
| 2026-06-26 | v1.91 | 媒体库分类内容行媒体卡片副标题统一为类型与年份范围，跨年份使用 `ProductionYear-EndDate.year` 展示，并同步 domain / datasource / 缓存字段 | 用户要求 Library 页面除推荐、媒体库分类卡片、继续观看卡片外，剩余分类内媒体卡片副标题改为 `类型 · 年份`，跨年份按跨年份显示；见 ADR-0029 |
| 2026-06-26 | v1.90 | 搜索筛选“类型”改为从 Emby `/Genres` 按服务器全库读取，并让搜索结果携带 `Genres` 供客户端过滤；废弃 `/ItemTypes` 作为筛选类型来源 | 用户再次确认筛选“类型”应从整个服务器所有媒体库的类型获取，当前 `/ItemTypes` 实现导致选框无数据且语义不符 |
| 2026-06-26 | v1.89 | 修正搜索筛选项已选标签容器、年份年代筛选，以及 Emby `/ItemTypes` 映射、标签分页和 `/Years` 非年份值过滤 | 用户反馈筛选选项和已选标签应在同一容器、年份应提供年代筛选，且年份出现 `1`、标签未全量拉取、类型为空不符合服务器内容 |
| 2026-06-26 | v1.88 | 搜索筛选项改为服务器级读取，类型/标签/年份/官方分级行点击后进入二级多选窗口，选择完成后在行下方展示已选标签 | 用户要求年份、标签、类型、分级选项内容直接以服务器为单位获取，并要求点击选项后弹窗多选 |
| 2026-06-26 | v1.87 | 搜索建议气泡云每行改为居中排列，并使用 `spacingS` 稍微拉开 x/y 间距 | 用户反馈气泡云当前左对齐过于规整，x/y 轴间距需要稍微拉大 |
| 2026-06-26 | v1.86 | 搜索范围电影 / 剧集 / 演员从勾选框行改为靠左排列的状态按钮，选中高亮、未选中不高亮，并取消三等分占满整行 | 用户要求范围选项不要做勾选框，不要均分一行宽度 |
| 2026-06-26 | v1.85 | 搜索建议气泡从固定列懒网格改为紧凑流式布局，文本单行显示，气泡宽度随文本变化且 x/y 方向不保留网格列空隙 | 用户反馈气泡应只按文本改变宽度、不换行或改变高度，当前固定网格空隙过大 |
| 2026-06-26 | v1.84 | 搜索页未输入建议的 Latest 回退显式请求 100 条预取批量，并把建议气泡展示改为 `LazyVerticalGrid` 按视口懒组合 | 用户反馈建议内容过少，建议一次获取较多内容后根据屏幕可见数量动态加载；Emby 省略 `Limit` 时会使用服务端较小默认值 |
| 2026-06-26 | v1.83 | 修复搜索页未输入状态不显示搜索建议：当 `/Search/Hints` 成功返回空建议时，使用服务器最近 Movie / Series 标题作为建议文本 | 用户强调需要的是未输入状态搜索结果区域的搜索建议，不是搜索框输入联想；真实 Emby 对空 `SearchTerm` 返回 `[]` 会导致无可展示建议 |
| 2026-06-26 | v1.82 | 修复 Emby `/Search/Hints` 返回原始数组 `[]` 时搜索页进入失败，搜索建议解析兼容对象包装和原始数组响应 | 用户反馈进入搜索页面报错；真实服务器返回数组形态，而既有 datasource 只按 `SearchHintResult` 对象包装解码 |
| 2026-06-26 | v1.81 | 搜索页空输入时展示服务器接口返回的文本搜索建议气泡网格，并点击建议触发既有搜索 | 用户要求未输入搜索词时在搜索结果区域展示服务器获取的只含文本搜索建议；该变更影响搜索数据契约和 Emby `/Search/Hints` 调用，见 ADR-0028 修订 |
| 2026-06-26 | v1.80 | 搜索页媒体卡片、背景横版卡片和横幅卡片的主副标题从卡片内部移到卡片下方，并居中显示 | 用户要求三种卡片都不要在卡片内显示主副标题，而是在卡片下方居中显示；该变更只影响搜索页结果卡片视觉 |
| 2026-06-26 | v1.79 | 搜索页背景横版卡片和横幅卡片改为网格卡片布局，并为剧集搜索结果卡片右上角显示 Emby `ChildCount` 映射得到的总集数 | 用户要求背景图横版卡片和横幅卡片均为网格卡片布局，并要求剧集搜索结果显示包含所有季的集数；该变更影响 domain `MediaItem` additive 字段与 Emby 映射，见 ADR-0028 修订 |
| 2026-06-26 | v1.78 | 搜索页移除显式搜索按钮，输入框通过键盘 Search / Done 完成提交触发既有搜索动作；`YanamixTextField` 透出键盘动作参数 | 用户要求不需要搜索按钮，输入完成直接触发搜索；该变更只影响搜索页交互与 foundation wrapper additive 参数 |
| 2026-06-26 | v1.77 | 搜索页新增电影 / 剧集 / 演员搜索范围、人物结果、客户端筛选/排序、四种结果展示样式和展示样式持久化 | 用户要求搜索页面提供搜索选项、筛选底部弹窗、排序底部弹窗和展示样式底部弹窗；该变更影响搜索数据契约、Emby `/Persons` 协议与页面状态，见 ADR-0028 |
| 2026-06-26 | v1.76 | 媒体库横向媒体行、继续观看行和媒体库分类行的图片加载改为按当前窗口可见项顺序触发，窗口尺寸或可见项变化时继续追加新可见图片 | 用户要求媒体库页面加载图片的顺序逻辑和图标管理页面的图标图片加载逻辑一样，跟随窗口修改加载顺序 |
| 2026-06-26 | v1.75 | 服务器未设置自定义图标时按类型显示应用内置默认图标，当前覆盖 Emby；图标管理网格 key 补充列表位置以区分同包完全重复图标项 | 用户要求未设置图标时按服务器类型显示本地默认图标且与图标包文件/缓存区分；同时反馈为服务器设置图标时同包重复 Emby 图标触发 LazyGrid duplicate key 崩溃 |
| 2026-06-26 | v1.74 | 媒体库顶部推荐区域拖拽切换改为实时跟手，拖拽中同步位移当前页和相邻页，并覆盖拖拽位移计算测试 | 用户要求媒体库页面顶部推荐区域的拖拽切换功能能完全跟手；原实现只累计拖拽距离并在松手超过阈值后用 `AnimatedContent` 切页，拖拽过程中页面不随指针移动 |
| 2026-06-26 | v1.73 | 继续观看 episode 进入同一剧集详情页并指定目标集，详情页播放按钮、进度和选轨跟随该集；同步调整继续观看卡片剩余时长和标题样式 | 用户要求继续观看入口与普通媒体卡片进入同一媒体详情页，播放按钮和选轨对应继续观看集，同时要求剩余时长文本放大、背景跟随主题、主副标题居中；见 ADR-0027 与 ADR-0023 修订 |
| 2026-06-26 | v1.72 | 继续观看卡片改用媒体详情页集的横版卡片形态，并将剩余时长显示到横图右下角 | 用户要求剩余时长在卡片右下角显示，展示卡片改用媒体详情页的集横版卡片；该变更只调整继续观看行 UI 呈现，不改数据契约 |
| 2026-06-26 | v1.71 | 媒体库分类行下方新增服务器继续观看行，卡片展示观看进度、剩余时长和 episode 剧名/季集号信息 | 用户要求媒体库页面在分类展示行下方、媒体库类型展示上方增加从服务器获取的观看记录行；该变更影响 domain / datasource / data / feature 展示契约，见 ADR-0027 |
| 2026-06-26 | v1.70 | 优化服务器卡片拖拽重排判定，减少其他卡片抖动和大偏移需求 | 用户反馈服务器管理页卡片拖拽不顺手，拖拽时其他卡片会反复抖动或需要很大偏移才使其他卡片位移；根因为重排判定依赖动画中的实时 bounds 且需跨过目标卡片中心，本次改为基于拖拽开始时稳定槽位快照选择最近槽位 |
| 2026-06-26 | v1.69 | 修复图标管理页同名图标 LazyGrid key 冲突 | 用户反馈添加图标包后若两个图标包存在同名图标会触发 `Key "Emby" was already used`；根因为图标网格 item key 只使用图标名，本次改为包含图标包 id、图标名和远程图片 URL |
| 2026-06-26 | v1.68 | 修复服务器卡片拖拽松手归位闪现，改为回归动画 | 用户反馈拖拽松手时归位不应闪现，而应有回归动画过程；该变更只调整服务器管理页拖拽释放视觉反馈，不改变排序或持久化契约 |
| 2026-06-26 | v1.67 | 增强服务器卡片长按进入拖拽态的提示动画 | 用户反馈长按进入拖拽状态的提示动画还应更明显；该变更只调整服务器管理页拖拽视觉反馈，不改变排序或持久化契约 |
| 2026-06-26 | v1.66 | 修复列表视图拖拽卡片移出已有卡片覆盖范围后不可见 | 用户反馈列表视图拖动重排时卡片只能在已有卡片覆盖范围内可见；根因为列表容器未填满剩余页面导致拖拽图层被自身边界裁剪 |
| 2026-06-26 | v1.65 | 服务器卡片拖拽态增加轻微放大提示，并在拖拽过程中实时预览重排 | 用户要求进入拖拽时卡片略微放大，拖拽过程中实时调整卡片位置；该变更只影响服务器管理页拖拽视觉和本地预览排序 |
| 2026-06-26 | v1.64 | 服务器管理页服务器卡片在两种图标展示方式下支持长按拖拽排序，并持久化服务器顺序 | 用户要求服务器卡片两种显示模式均可长按拖拽调整顺序；该变更只影响服务器管理页排序交互和服务器列表持久化顺序 |
| 2026-06-26 | v1.63 | 服务器管理页图标展示方式菜单合并为单项反向切换，并要求持久化显示模式 | 用户要求右上角菜单不要同时显示两种图标展示选项，且应用重启后保留上次选择；该变更只影响服务器管理页 UI 偏好 |
| 2026-06-25 | v1.62 | 服务器卡片背景图标模式改为右下角贴边显示 | 用户要求背景模式在右下角显示，且图标紧贴卡片边缘不能留有空隙；本次只调整服务器管理页卡片视觉，见 v1.62 执行留痕 |
| 2026-06-25 | v1.61 | 修复服务器图标选择后服务器管理页未刷新导致图标偶发不显示，并将左侧图标模式改为卡片 y 轴居中 | 用户反馈设置服务器图标后概率无效、左侧图标需垂直居中；根因为 app-shell 选择完成后只返回未刷新长期持有的服务器管理状态；见 v1.61 执行留痕 |
| 2026-06-25 | v1.60 | 服务器管理页右上角选项新增服务器卡片图标展示方式切换：左侧直接显示与左下角水印式背景显示 | 用户要求为已配置自定义图标的服务器卡片提供两种展示方式，并从服务器页面右上角选项切换；见 v1.60 执行留痕 |
| 2026-06-25 | v1.56 | 新增服务器图标管理页面计划：图标包导入/更新/删除、本地图标缓存、服务器卡片自定义图标入口与 `IconManagementRoute(mode)` push 路由 | 用户要求服务器管理页和服务器卡片提供图标管理/选择能力；该能力影响导航契约、服务器 profile 与 data 缓存，见 ADR-0026 与导航地图 2026-06-25 记录 |
| 2026-06-25 | v1.58 | 修订图标管理标签页与图标缓存语义：浏览器式固定宽度横向滚动标签，导入/更新只等待 JSON 元数据，图标按可视区顺序本地缓存 | 用户要求标签页不使用按钮样式、标签过多可横向滚动，并要求 JSON 获取完成后立即布局卡片且图标按实时窗口定位顺序优先加载；见 ADR-0026 修订与 v1.58 执行留痕 |
| 2026-06-25 | v1.57 | 校准图标管理页面交互（导入仅从右上角菜单、搜索过滤图标包内图标）并修复 GitHub 文件页链接导入无效 | 用户反馈导入功能无效且页面内不应有独立导入按钮、搜索应过滤图标而非图标包；见 v1.57 执行留痕 |
| 2026-06-22 | v1.55 | 修复 `AppNavigationState.goBack()` 使用 `removeLast()` 在 Android runtime 触发崩溃的问题 | 用户提供 logcat 证明页面内返回和系统返回均崩在 `goBack()`；Android 字节码中 `removeLast()` 解析为 `java/util/List.removeLast()`，改为 `removeAt(lastIndex)` 并用字节码检查验证 |
| 2026-06-22 | v1.54 | 修复 Android 系统返回键未接入 app-shell 返回栈导致返回崩溃/异常退出的问题 | 用户反馈 Android 端任意页面点击返回按钮应用崩溃；通过 app 入口注入 `BackHandler`，由 `AppNavigationState` 统一消费 push 页面返回，见 `docs/fix-reports/stage-8-android-system-back.md` |
| 2026-06-22 | v1.53 | 修正媒体库分类浏览页卡片与返回布局：全部/下钻仅显示电影和剧集，类型/文件夹卡片复用媒体库竖向卡片并使用服务器图片，删除页面内自建返回按钮 | 用户实跑反馈全部、类型、文件夹及下钻页面需与媒体库页面卡片和返回入口保持一致 |
| 2026-06-22 | v1.52 | 记录媒体库分类浏览页与媒体列表页实现落地、验证结果、feature 依赖边界扫描和 CachedGenre 兼容表创建维护 | v1.51 只完成计划校准；本轮已按 ADR-0025 完成代码实现并补充执行留痕 |
| 2026-06-22 | v1.51 | 新增媒体库分类浏览页（全部/类型/文件夹三 tab）与媒体列表页计划，经 grilling + 实跑校准定稿：`Genre` 无 itemCount、`MediaQuery.recursive` 三态、`MediaListFilter` 在 domain 装引用、新模块 `feature:library-browser` 砍 `:shared:data` 依赖、`Filters=IsFolder`/`IncludeItemTypes=Folder` 实跑排除（folder 列表改客户端 `type==Folder` 过滤） | 见 ADR-0025；点击媒体库卡片进入浏览页，点类型/文件夹卡片进入媒体列表页，单层下钻 |
| 2026-06-20 | v1.48 | 设置页预留应用语言设置并锁定简体中文，演职人员类别标签改为按当前应用展示语言格式化 | 用户要求演职人员内容信息按应用展示语言显示，并要求应用语言选项目前点击无效、锁定简体中文；见 ADR-0023 |
| 2026-06-21 | v1.50 | 媒体库分类栏缩略图卡片、设置页缓存清理功能、详情页字幕轨道语言摘要副标题、`YanamixDropdownMenuItem` subtitle 支持 | Library CategoryRail 改为带库图片的卡片式布局，Settings 新增清理缓存入口与确认弹窗，Details 字幕选择器显示语言代码摘要；涉及 domain / datasource / data / app-shell / foundation / feature 跨层 |
| 2026-06-21 | v1.49 | 新增演职人员详情页：`shared:feature:person-details` 模块、`PersonDetailsRoute`、`AppRoute.PersonDetails`、Emby 人物详情与参演作品读取、详情页 CreditCard 可点击跳转 | 见 ADR-0024、`PLAN.md`；人物页独立路由与状态，不并入 `feature/details` |
| 2026-06-20 | v1.47 | 详情页在“季”下方新增演职人员卡片，并补充 `MediaDetail.credits` / Emby `People` 映射链路 | 用户要求媒体详情页“季”的下方增加演职人员卡片；字段流影响 domain / datasource / data fake / feature，见 ADR-0023 与 `docs/protocols/01-emby.md` |
| 2026-06-20 | v1.46 | 详情页四项体验修复：hero Logo 明暗自动选择 + 尺寸自适应、播放按钮进度可见且消除胶囊/圆角叠加、新增 Source（版本）选择器替代永不显示的视频轨选择器、简介上移至操作行下方并支持 ModalBottomSheet 全文 | 见 §5.5 P4 v1.46、根 `PLAN.md`、ADR-0023 与 `docs/fix-reports/stage-8-details-four-experience-fixes.md` |
| 2026-06-20 | v1.45 | 补登详情页布局重构与轨道选择持久化全栈实现的执行留痕（§5.5 P4 Details 新增 v1.45 实现留痕块） | 实现提交 `24a0add` 落地了 v1.44 计划（domain / datasource / data / resolver / video-player 契约 / feature 全栈），但仅新增了根 `PLAN.md` 与一行 `stage-follow-ups.md`，未按 `PLAN.md` 第 93 行要求在阶段计划补执行留痕；本条补齐实现落地与验证留痕，ADR-0023 / CONTEXT.md 已于 v1.44 建立 |
| 2026-06-20 | v1.44 | 详情页布局重构与轨道选择持久化计划经 grilling 校准，新增 ADR-0023、根 CONTEXT.md，并登记 stage-follow-ups | 见 ADR-0023 与 `PLAN.md`；grilling 澄清了轨道选择回写模型、`TrackChangeOrigin` 公共契约、mpv ordinal 反向映射边界、`ResolvePlaybackTargetUseCase` 独立拆分等 7 项架构决策 |
| 2026-06-19 | v1.43 | Compose Multiplatform plugin 由 1.11.0 升级到 1.11.1，消除"runtime dependencies' versions don't match with plugin version"告警 | JB compose plugin 1.11.0 的 BOM 将运行时库约束到 1.11.1（patch），导致 plugin 1.11.0 与库 1.11.1 不匹配告警；升级 plugin 到 1.11.1 使二者对齐；属小变更 |
| 2026-06-19 | v1.42 | 消除构建期 Skiko 版本兼容告警：material-icons 由 `androidx.compose.material:material-icons-*:1.7.6` 改为 `org.jetbrains.compose.material:material-icons-*:1.7.3`（JB 坐标，由 compose BOM 对齐到 1.11.x，不再传递拉入旧 `androidx.compose.ui:ui-*-desktop:1.6.0` + skiko 0.7.7）；coil 由 3.0.4 升级到 3.5.0（其 skiko 约束由 0.8.4 升至 0.144.6，与 Compose Multiplatform 1.11.0 对齐） | 既有依赖告警长期未处理；属小变更，不改 route/导航契约/模块边界，仅调整 version catalog 坐标与版本 |
| 2026-06-19 | v1.41 | Details hero 布局重排：hero 高度 35%→55%，海报/名称/元数据/简介预览上移叠加到 hero 下边缘，渐变遮罩加强，播放/收藏按钮保留在 hero 下方，完整简介保留在下方独立区 | 用户要求将海报、名称、简介放到顶部媒体展示图片靠下边缘并适当加宽该图片展示部分；属于 P4 范围内小变更，不改 route/导航契约/模块边界 |
| 2026-06-18 | v1.39 | 修正 desktop window chrome 的 app/shared 边界，移出 app 中非必要 UI 代码 | 用户要求 app 只作为应用入口、UI 使用 shared 自适应 UI；此前 v1.24-v1.38 将窗口控制按钮视觉留在 `app/desktop`，现改为 shared 承载可视 UI、app 仅保留窗口创建与 Win32/JNA 适配，见 ADR-0020 修订 |
| 2026-06-17 | v1.38 | 横屏页面返回入口移出左侧栏、改为内容区左上角浮层，并固化“未经指定不向横屏侧边栏新增任何按钮” | 用户要求横屏 UI 拥有返回按钮的页面不得把返回按钮加入侧边栏，且之后除非指定任何按钮不准加入侧边栏；横屏原仅靠侧栏返回项返回，故同时新增内容区左上角返回浮层，见 ADR-0022 |
| 2026-06-17 | v1.37 | 修复添加 / 编辑服务器弹窗聚焦切换时的高度抖动，弹窗尺寸只随增删备选线路变化 | 多轮排查后定位根因为 Material 浮动标签上浮 / 下沉动画（叠加必填提示文本）使输入框测量高度在动画期间变化；按用户决定保留浮动标签并新增 `Modifier.lockGrownHeight()` 锁定字段高度只增不减。曾尝试的“聚焦关闭自动滚动”方案经用户复核确认非根因、已回退恢复默认 `BringIntoViewRequester` |
| 2026-06-17 | v1.36 | 修复添加服务器弹窗输入框聚焦时的细微抖动 | 用户反馈添加服务器窗口每个输入框拿到焦点时整个弹窗会轻微抖动；稳定 Dialog 文本区域与表单输入行宽度测量 |
| 2026-06-17 | v1.35 | 补充服务器弹窗端口默认值、连接成功绿色提示和服务器列表编辑选项 | 用户要求 http/https 地址默认填充端口并可覆盖、测试连接成功提示为绿色、服务器列表通过选项菜单提供编辑入口 |
| 2026-06-17 | v1.34 | 移除服务器管理页独立测试连接按钮，并将登录/连接/账号密码失败反馈收回到添加服务器弹窗内 | 用户要求不需要测试连接按钮，登录时直接判断连接与线路账号密码是否正确，不在服务器管理页面显示连接测试信息 |
| 2026-06-17 | v1.33 | 修正添加服务器弹窗必填字段范围和触发式错误展示 | 用户明确只有写明“选填”的字段才可选；其余字段初始不标红，失焦后或点击登录后才展示缺失必填错误 |
| 2026-06-17 | v1.32 | 添加服务器弹窗改为结构化表单，并扩展服务器连接线路 domain/data 契约 | 用户要求添加 Emby 服务器弹窗支持服务器名称、地址/端口、路径、账号密码和可增删的备选线路；备选线路不能只停留在 UI state，见 ADR-0021 |
| 2026-06-17 | v1.31 | 服务器管理页 state holder 提升到 app-shell 长期持有，短加载延迟显示加载指示器，并将标题高度对齐媒体库页 | 用户要求切换服务器管理页时短加载不显示“加载中”以避免屏闪，并统一竖屏 UI 下服务器管理页和媒体库页页面标题高度 |
| 2026-06-17 | v1.30 | Android edge-to-edge 竖屏内容避让改为状态栏 + 顶部间距 + 半个悬浮按钮高度，桌面竖屏保持完整按钮高度避让 | 用户截图指出 v1.29 后 Android 页面标题与左上角展开按钮间隙仍过大，且桌面端竖屏无此问题；v1.29 的完整按钮高度避让仍过于保守 |
| 2026-06-17 | v1.29 | 收紧 Android 竖屏内容顶部安全空间，减少页面内容与展开悬浮栏之间的间隙 | 用户反馈 Android 竖屏 UI 页面内容和展开悬浮栏之间间隙过大；定位为 `portraitContentPadding` 额外底部间距导致页面内容整体下推 |
| 2026-06-17 | v1.28 | 修复 desktop 控制按钮矩形未可靠发布到 Win32 命中状态，解决按钮继续被判为标题区的问题 | 用户反馈 v1.27 后仍不可点击且无悬停；定位为 `SideEffect` 不保证在 `onGloballyPositioned` 更新按钮 bounds 后重跑，窗口过程可能持续读取空按钮矩形 |
| 2026-06-17 | v1.27 | 修复 desktop 控制按钮命中坐标系原点错位（按接收消息窗口而非固定父窗口换算），解决按钮不可点击 / 无悬停 | 用户反馈 v1.26 后按钮仍不可点击且无悬停高亮，提示排查渲染层级；定位为子渲染窗口偏移导致命中点与 boundsInWindow 原点错位 |
| 2026-06-17 | v1.26 | 修复 desktop 控制按钮在横竖屏不可点击（高 DPI 坐标换算），并将竖屏侧边栏展开改为覆盖整个纵轴（含底部导航栏） | 用户反馈 v1.25 后控制按钮不可点击、竖屏侧边栏应覆盖底部导航栏 |
| 2026-06-17 | v1.25 | 修复 v1.24 desktop 窗口拖拽 / 边缘缩放失效、补齐最小化 / 最大化悬停高亮、为内容预留窗口控制顶部安全区、竖屏侧边栏展开加浅灰遮罩并让出底部导航栏 | 用户 Windows 实跑反馈窗口拖拽 / 缩放不可用、控制按钮悬停缺失、内容与控制组件重合、竖屏侧边栏缺遮罩；沿用 ADR-0020 窗口框架决策修复运行期行为 |
| 2026-06-16 | v1.24 | 重构 desktop 窗口控制为保留系统窗口框架 + JNA 窗口过程接管，替代 v1.9–v1.11 的 undecorated + 透明拖拽方案 | 用户要求参考 Animeko 隐藏标题栏 / 应用内窗口控制 / 系统窗口动画的实现方法落地；恢复系统级窗口动画、Aero Snap、阴影与原生缩放，见 ADR-0020 |
| 2026-06-16 | v1.23 | 补充竖屏侧边栏拖动过程中的位置跟随 | 用户要求拖动过程中侧边栏要跟随 |
| 2026-06-16 | v1.22 | 细化竖屏侧边栏拖动关闭为松手时按最后一段方向判定，并移除外部点击关闭层的点击反馈 | 用户要求拖动关闭可长按保持，按最后一段拖动方向决定关闭或保持开启，且点击非侧边栏区域关闭不要焦点高亮和点击动画 |
| 2026-06-16 | v1.21 | 补充侧边栏中段入口取消垂直居中，并为竖屏展开侧边栏增加点击外部关闭与左滑关闭 | 用户要求侧边栏中段图标取消居中，竖屏 UI 展开侧边栏可点击非侧边栏区域收起并可向左滑动关闭 |
| 2026-06-16 | v1.20 | 修正横屏侧边栏图标同步动画为固定端点插值，替代 v1.19 的当前宽度端点方案 | 用户指出展开 / 收起时图标应只在收起态按钮中心与展开态位置之间略微左右移动，当前写法会导致左右弹跳 |
| 2026-06-16 | v1.19 | 补充横屏侧边栏图标随展开 / 收起宽度动画同步移动 | 用户建议收起侧边栏时图标同步移动到按钮居中位置，打开侧边栏时也同步移动 |
| 2026-06-16 | v1.18 | 将横屏侧边栏收起态图标调整为按钮内居中，替代 v1.17 的起点对齐方案 | 用户要求侧边栏图标位于按钮居中 |
| 2026-06-16 | v1.17 | 补充横屏侧边栏收起时横排标签随宽度缩小逐步收入，并稳定收起态图标对齐 | 用户要求横屏 UI 收起动画也要做横排文本的逐渐收入，同时修复收起时图标会弹跳一下的问题 |
| 2026-06-16 | v1.16 | 将横屏侧边栏展开标签改为横排裁剪式逐步露出，替代 v1.15 的延后显示方案 | 用户要求横屏 UI 侧边栏展开的文本动画保持横排文字，并随着侧边栏宽度扩大逐渐伸出完整文本 |
| 2026-06-16 | v1.15 | 补充竖屏页面标题避让浮层按钮，并延后横屏侧边栏完整标签显示到宽度过渡完成后 | 用户要求任意页面竖屏 UI 标题不能与侧边栏展开按钮重合，并修复横屏侧边栏展开瞬间文本从竖排到横排切换 |
| 2026-06-16 | v1.14 | 补充竖屏悬浮导航按钮与侧边栏融合，并为竖屏 / 横屏侧边栏展开收起添加过渡动画 | 用户要求竖屏 UI 侧边栏展开按钮悬浮显示在左上角，展开侧边栏时和侧边栏融合，并为竖屏 UI 和横屏 UI 侧边栏展开收起添加过渡动画 |
| 2026-06-16 | v1.13 | 修正竖屏 Android 导航呈现：取消顶部标题栏，侧边栏展开改为定宽面板而非全屏覆盖 | 用户要求竖屏 UI 安卓端侧边栏不能展开时覆盖全屏，并取消竖屏 UI 安卓端标题栏 |
| 2026-06-16 | v1.12 | 补充 Android 方向切换时保持 Activity / Compose 内容树，只更新 adaptive 布局 | 用户要求 Android 端屏幕方向切换时不重新加载内容，只更新布局 |
| 2026-06-16 | v1.11 | 补充 desktop 顶部透明窗口拖拽区 | 用户确认标题与控制组件效果正确后要求增加窗口可拖拽区域；该变更只影响 desktop 窗口壳 |
| 2026-06-16 | v1.10 | 修正 desktop 窗口控制呈现：移除顶部标题栏占位，改为右上角系统图标字体控制覆盖层 | 用户指出顶部显眼类标题栏不需要，侧边栏和页面区域应直接覆盖完整 y 轴，并要求控制组件使用系统风格 |
| 2026-06-16 | v1.9 | 补充 desktop 自绘标题栏与应用内窗口控制任务，并记录实现结果 | 用户要求调研 Animeko Windows 端隐藏系统标题栏并将控制组件嵌入应用 UI 的做法后应用到本项目；该变更属于 desktop 导航 shell 视觉壳，不改变导航契约 |
| 2026-06-15 | v1.8 | 修正 P3 横屏侧边栏收起 / 展开实现记录，移除把 `NavigationRail` 作为独立侧栏组件的表述 | 用户指出收起侧边栏行为被误实现为错误布局；P3 要求是同一个左侧栏展开显示标签、收起仅显示图标，内容区保留在右侧 |
| 2026-06-15 | v1.7 | 补充 P3 横屏侧边栏顶部展开 / 收起按钮实现记录 | 用户指出 P3 交付遗漏侧边栏展开按钮；该修正补齐 `03-adaptive-ui.md` 的横屏侧边栏顶部固定展开按钮要求：展开完整侧边栏，收起后侧边栏仅显示图标 |
| 2026-06-15 | v1.6 | 记录 P3 导航 shell 重构实现结果、缓存禁用占位、统一返回入口和验证证据 | P3 已将 app-shell 裸导航组件收口到 foundation wrapper，并保持 ADR-0006 自有导航状态与导航地图 route 契约不变 |
| 2026-06-15 | v1.5 | 记录 P2 adaptive 输入模式与形态模型实现结果、入口注入策略与验证证据 | P2 已补齐 InputMode、UiFormFactor、LocalIsTv 等 adaptive 契约；导航 shell 视觉重构继续按 P3 执行 |
| 2026-06-15 | v1.4 | 记录 P1 Material3 foundation wrapper 完整化实现结果、验证证据与后续调用点迁移边界 | P1 已补齐 foundation wrapper API；业务页面调用收口仍按 P3/P4/P5 迁移清单继续，避免把后续页面重构静默并入 P1 |
| 2026-06-15 | v1.3 | 明确 Stage 8 adaptive UI 调整/重构以现有导航契约为基线，并补充对应阶段范围 | 用户补充当前阶段意图：在现有导航基础上调整/重构自适应 UI，计划需把该约束作为当前有效依据 |
| 2026-06-15 | v1.2 | 记录 P0 文档与契约校准结果，并引用迁移清单文档 | P0 已完成 adaptive UI 文档校准、wrapper 命名决策、裸 UI 使用点扫描与导航契约范围确认 |
| 2026-06-14 | v1.1 | 同步 Stage 8 基线，引用已补齐的 adaptive UI 文档 | `docs/architecture/03-adaptive-ui.md` 已补充竖屏/横屏与输入尺寸策略，避免计划仍描述文档缺失 |
| 2026-06-14 | v1.0 | 新增阶段 8 Material3 UI 与导航体验重构计划 | 用户要求阶段 8 大幅优化 UI 和导航，并在计划中融入组件封装、输入模式开关、TV 后续适配扩展点；同时暂时忽略阶段 6 已忽略任务与阶段 7 功能 |
| 2026-06-29 | v1.95 | 新增图片加载与动画策略：统一 crossfade 动画、窗口外预加载、推荐页专属策略、失败退避重试、Coil 内存缓存命中绕过子组合直接渲染 | 用户要求统一图片加载体验且已加载内容不反复进加载态；延续 v1.76/v1.94，方案 C 查 Coil 内存缓存命中用 `AsyncImagePainter`+`Image(painter)` 绕过 `SubcomposeAsyncImage` 子组合闪烁；见 ADR-0030 与 `docs/research/image-loading-strategy-grilling.md` |
