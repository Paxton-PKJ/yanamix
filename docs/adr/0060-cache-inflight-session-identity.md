# ADR-0060：缓存同身份并发协调与会话提交权

## Status

Accepted（2026-08-27）

## Context

`CachingMediaRepository` 此前仅用 `backgroundRefreshKeys` 合流 stale 后台刷新。冷 MISS、ForceRefresh 和 SWR 可以同时访问同一 cache key；所有成功响应均立即写库，较早发起但较晚完成的请求可能覆盖更新结果。`cachedLoad` 与 `refresh*` 分别读取 session，账号切换时请求、key 与写入 scope 也可能不一致。

## Decision

- 以 `CacheIdentity(serverId, userId, kind, cacheKey)` 为并发单位，不同 identity 保持并行。
- `CacheInFlightCoordinator` 统一协调 MISS、SWR 和 ForceRefresh；普通请求共享 producer，ForceRefresh 只取代非 ForceRefresh producer，同一前台刷新合流。
- 每次回源捕获一个不可变 `SessionSnapshot`，datasource 请求、cache key、写入 scope 均使用它。
- generation 与同 identity Mutex 共同提供原子 `commitIfCurrent`；取消仅用于唤醒等待者，正确性不依赖底层请求响应取消。
- 提交前重读 session fingerprint；fingerprint 包含 session id、user id、token、server URL 和 auth state。发生切换时结果显式失败，不写库、不广播、不记录“缓存已更新”。
- logout/delete server 主动 invalidate 该 server 的 in-flight generation。logout 保留磁盘缓存；delete 继续执行 SQL cache invalidation。
- registry 只在无 producer 且无参与调用者时确定性移除，不引入时间、容量或条数阈值。
- `SqlCacheLifecycle.invalidateUser(serverId, userId)` 提供用户级全表清理，和 server/global 清理一样使用单事务；logout 是否调用它仍由产品 retention 策略决定。
- `CachedContentRefreshed` 增加可选 `userId`。生产缓存仓储始终填写真实用户，旧测试/兼容事件可为 null；消费者可在具备用户上下文时执行精确过滤。
- `CacheInFlightCoordinator` 的 identity 并行不等于 SQL driver 可并行写入。`CachingMediaRepository` 另以仓储级 `Mutex` 串行共享 `YanamixCache` 的写事务，网络回源与不同 identity 的计算仍保持并发。

## Consequences

- 同一冷 MISS 不再重复回源，用户主动刷新不会被旧 SWR 回滚。
- 服务器/账号切换会拒绝旧结果；旧调用方得到显式 `ExternalFailure`，而不是带未提交数据的伪成功。
- 同 identity 的短 SQL transaction 在 identity Mutex 内提交，不同 identity 不互相串行。
- 本 ADR 只解决请求/提交所有权；共享媒体整行覆盖由后续媒体聚合根子任务处理。

## 后续媒体合并边界

媒体聚合根首个切片只采用可证明的非破坏性合并：缺失的普通资料沿用已有值，`WatchHistory` 不清除已缓存的普通资料和图片；同一查询快照的图片替换语义保持不变。来源优先级、图片来源隔离和完整集合删除需要独立 schema/ownership 设计，不能用未经验证的 rank 默认值代替。

后续切片已将 watched/resume/favorite 移入 `CachedMediaUserState`（按 server/user/media 主键），媒体资料行只作为 legacy fallback。资料读取优先独立用户状态，资料端点不会再覆盖用户状态；旧列暂保留以兼容历史行，首次写入新表后逐步自愈。

题材快照随后补齐 `cache_key` 归属，读取、替换和版本退休均按精确 query identity 执行，避免仅按 library_id 读取旧版本题材。

## Verification

- 协调器覆盖并发 MISS、ForceRefresh supersede、producer 取消后 waiter 接管、全部调用取消不重启、不同 identity 并行、server invalidate。
- 仓储覆盖冷 MISS 合流、session 变化拒绝提交、ForceRefresh 压过旧 SWR、旧 SWR 不记录成功。
- `:shared:data:allTests` 275 项通过。
- `:shared:data:verifySqlDelightMigration --no-configuration-cache` 通过。
- `:shared:data:compileAndroidMain` 通过。

## 修订记录

- 2026-08-27：补充共享 SQLDelight/JDBC driver 的跨 identity 写事务约束。媒体库 fan-out 实测触发 `cannot start a transaction within a transaction`；修复为 `CachingMediaRepository` 写临界区互斥，不改变网络并发或 identity 协调粒度。
