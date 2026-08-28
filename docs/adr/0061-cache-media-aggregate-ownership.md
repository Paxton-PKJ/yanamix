# ADR-0061：缓存媒体聚合根与子资源所有权

## 状态

Accepted（2026-08-27）

## 背景

`CachedMediaItem` 被 Latest、Browse、WatchHistory 和 Favorites 共享，部分字段会因稀疏响应被清空；`CachedMediaImage` 还曾仅按裸 `media_id` 定位，无法区分媒体、媒体库、题材以及不同查询快照的贡献。并发刷新完成顺序不应决定另一个查询的图片集合。

## 决策

- 普通媒体资料按 `source_key` 保存 `CachedMediaItemContribution`；每个 query 刷新只替换自身完整 contribution 集合。canonical `CachedMediaItem` 逐字段选择最近成功提交的非空普通来源值，缺口才回退 WatchHistory；来源退休后从仍存活 contribution 重投影。commit 序号表达真实数据库提交顺序，不是静态 source-rank。
- watched/resume/favorite 使用 `CachedMediaUserState` 独立保存；收藏未知由 `NULL` 表示，独立状态未知时兼容回退 legacy 收藏列，两处均未知才判损坏。
- 图片身份由 `owner_kind + owner_id + source_key + kind` 构成。`owner_kind` 隔离 Media、Library、Genre 命名空间；`source_key` 是完整 query cache key，不表示优先级。
- 普通来源的完整图片集合替换只删除当前 owner/source 的贡献，并与成员、metadata、清理处于同一事务。WatchHistory 默认仍按稀疏端点处理：空图片响应不建立或删除贡献；当响应明确携带非空图片集合时，允许为该条目保存自身 WatchHistory 图片贡献，以保证唯一来源的 cache-first 往返不丢图。该贡献不参与 canonical 图片优先级。
- query 读取使用精确 source key；没有 query identity 的 `cachedSummary` 从仍存活贡献中选择一个完整集合，不跨来源按 kind 拼接。
- 旧图片表缺少 owner/source 身份，不能猜测迁移；缺列时按可丢弃缓存重建并等待真实回源。
- 旧 `CachedMediaItem` 共享行没有 source identity，新增 aggregate/version 列缺失时只定向重建 canonical root，不把历史值猜成任一 contribution；查询快照在 Default 路径显式回源自愈，CacheOnly 返回 `NotFound`。
- `CachedContentRefreshed.userId` 的消费按 Server→User 身份快照过滤：单服务器 Holder 使用活动用户快照，聚合 Holder 使用每服务器映射；事件回调只做同步比较，不发起 suspend 查询。旧 `userId=null` 事件保持兼容。
- 播放轨道以 datasource 提供的 `mediaSourceId` 作为文件 `source_key`，而不是 `PlayerMediaSource.id` 的 direct/transcoded 协商变体。完整 PlaybackInfo 响应原子替换该 media 的 source set；同一文件的多个播放变体只保留一份固有轨道。旧表无法证明 source identity，定向失效，不解析历史后缀。
- `resolvePlayback()` 的 PlaybackInfo + resolver 生产按 `(server,user,media)` 共用 `CacheInFlightCoordinator`；同 identity 并发调用共享一个生产者，缓存提交前同时通过 generation 与 session fingerprint 守卫。不同媒体、服务器和用户仍可并行。
- 同一文件存在多个播放协商变体时，缓存归并显式优先 direct 的固有属性，不能依赖响应顺序；schema maintenance 校验 source 表的完整列集合，避免生成查询对中间损坏结构延迟失败。
- 网络与 resolver 在协调锁外运行；最终 generation/session 检查和短 SQL 事务处于该 identity 的提交临界区，保证 invalidate 不会穿插在检查与写入之间。该约束只串行同 identity，不影响不同媒体/用户/服务器的并行吞吐。
- `CachedMediaItem.type`、媒体/媒体库/题材图片 `kind` 非空但无法解析时，完整快照判 `Corrupt`；禁止默认成 `Unknown` / `Primary`，也禁止只丢坏图片返回部分成功。
- endpoint family 退休记录脱敏 identity、退休 key 数与受影响媒体候选数；reference-safe scope GC 只记录清理动作与脱敏 scope identity，不把刷新输入条数伪装成实际删除量。session fingerprint 拒绝日志补齐 refresh intent，与协调器同 trace 下的 generation/coordination 日志关联。
- `RealDataChangeBus` 继续使用 `replay=0 + extraBufferCapacity=64 + DROP_OLDEST` 和非挂起 `tryEmit`。该 API 不暴露被覆盖旧元素，禁止将 `tryEmit` 返回值伪造为精确 dropped-count；若未来必须观测，需另立显式可计数队列设计。
- `CachingMediaRepository` 内部以仓储级写 mutex 保护共享 `YanamixCache` 的 SQL transaction。该锁只覆盖写入临界区；不同 cache identity 的 datasource 回源仍并发，避免把请求协调错误地扩大为网络全局串行。

## 后果

- 不同查询、实体类型和用户作用域的图片贡献不会互相删除或读取串扰。
- 普通资料 provenance 已落在 source contribution；来源冲突延续既有“最近成功非空值更新”语义，WatchHistory 仅作缺口 fallback，不设端点静态 rank。
- 季集/演员/章节关系当前继续由 `CachedMediaDetail` 整体详情快照拥有；若未来需要独立查询或生命周期，再另立关系 ownership 设计。播放轨道文件 ownership 已完成。
- 聚合页用户身份快照由 app-shell 异步预热；若某服务器没有已确认用户身份，则拒绝该服务器的非空用户事件，避免跨账号唤醒。

## 验证

- `CachedMediaUserState` nullable 迁移、unknown fallback 和优先级测试通过。
- `CachedMediaImage` Media/Library/Genre 同 ID 隔离、不同 cacheKey 完整集合及 WatchHistory 稀疏刷新测试通过。
- 播放轨道 direct/transcoded 同文件归并、不同文件共存、完整集合删除、旧 schema 定向失效、同 identity 并发合流、切换账号/登出拒绝旧提交测试通过。
- 损坏媒体 type 与图片 kind 的 CacheOnly 测试通过：显式 `NotFound`、零网络，不返回伪造枚举值。
- 普通资料 Browse/Latest/Favorites/WatchHistory 交错写入、来源清空后回退、旧共享根定向失效、aggregate version 拒绝及 contribution 生命周期测试通过。
- browse family 旧版本端到端退休、`CacheMetadata.family_key` 旧 schema 幂等补列、contribution commit 的 server/user/global 清理及 retirement/GC/session rejection 日志维度测试通过。
- `:shared:data:allTests`、`:shared:data:compileAndroidMain`、`:shared:data:verifySqlDelightMigration` 通过；migration 期间保留已知 SQLite worker DLL lock 日志。

## 修订记录

- 2026-08-27：修订 WatchHistory 图片 ownership。原“WatchHistory 永不拥有图片完整集合”过度收窄，导致仅由 WatchHistory 首次返回的图片在缓存往返中丢失；现改为“空响应保留既有贡献，非空响应替换该条目自身贡献”，并明确该来源不参与 canonical 图片优先级。
- 2026-08-27：补充共享 driver 写入约束。不同 source/query identity 的网络与计算继续并发，但 `CachingMediaRepository` 写入同一 `YanamixCache` 时必须通过仓储级 mutex 串行 transaction，避免 JDBC `cannot start a transaction within a transaction`。
