# Stage 8 修复记录：媒体库并发加载触发存储失败

## 症状

媒体库首次加载和点击刷新后，大概率出现大量 `Media repository storage failure`。刷新时失败的请求集合会变化，但错误仍然成批出现。

## 根因

媒体库结构化并发让多个不同 `CacheIdentity` 的 `browse` 同时进入 `CachingMediaRepository`。`CacheInFlightCoordinator` 只按 identity 串行，同一 `YanamixCache` 实例却只持有一个 SQLDelight `JdbcSqliteDriver`。因此不同 cache key 的写事务会重叠，JDBC driver 返回：

```text
[SQLITE_ERROR] SQL error or missing database (cannot start a transaction within a transaction)
```

`withStorageErrorMapping` 将该异常映射为 `Media repository storage failure`，原始 cause 只能在 `DomainError.ExternalFailure.cause` 中看到。

## 修复

`CachingMediaRepository` 新增仓储级 `Mutex`，只保护共享 cache 的 SQL 写临界区：

- `commitRefresh` 的 libraries/latest/browse/watchHistory/favorites/person-list/genres 快照写入；
- 收藏状态、详情快照、人物详情快照与条目归属缓存写入。

datasource 网络请求、不同 cache identity 的回源和媒体库 `browse` fan-out 仍保持并发；没有新增 timeout、重试上限或并发数量上限。该锁只解决单个 `CachingMediaRepository` 共享 `YanamixCache` driver 的写写冲突。

## 回归测试

`CachingMediaRepositoryTest.concurrentDifferentBrowseIdentitiesDoNotFailStorageWrites` 使用真实 `JdbcSqliteDriver(IN_MEMORY)`、双线程 `storageContext`、两个不同 browse identity 和同步释放门闩复现事务重叠。修复前稳定失败并显示上述 SQLite cause；修复后通过。

验证：

- `:shared:data:desktopTest --tests me.paxton.yanamix.data.media.CachingMediaRepositoryTest.concurrentDifferentBrowseIdentitiesDoNotFailStorageWrites`
- `:shared:data:desktopTest --tests me.paxton.yanamix.data.media.CachingMediaRepositoryTest.staleHitBackgroundRefreshInheritsParentTrace`

## 残余边界

`SqlCacheLifecycle` 与 `PlaybackTracksCacheStore` 由其它模块持有同一 `YanamixCache` 时，不经过该 repository mutex；若未来出现清理/播放轨道写入与媒体仓储写入并发冲突，应把互斥提升为 `YanamixCache` 所有者级共享协调器，并补跨模块回归测试。本次用户报告的媒体库首次加载/刷新路径已由 repository 级锁覆盖。
