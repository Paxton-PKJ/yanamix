# Stage 8 缓存并发协调与会话身份修复

## 问题

缓存 MISS、SWR 和 ForceRefresh 原本不共享统一生产者；旧后台响应可以在前台刷新之后覆盖缓存。请求期间切换账号时，缓存 key 与 refresh 再次读取的 session 可能分属不同用户。

## 修复

新增按完整 cache identity 协调的 `CacheInFlightCoordinator`，把 generation、producer/waiter 和提交令牌收敛在 data 层。七个缓存端点改为一次捕获 session，成功响应只有在 generation 与 session fingerprint 仍有效时才执行 SQL transaction 和刷新事件。

ForceRefresh 优先于旧 MISS/SWR，但同一前台 ForceRefresh 会合流；旧 producer 即使忽略取消也只能返回显式失败，不能写库或记录刷新成功。logout/delete server 会主动撤销对应 server 的提交权。

## 并发与性能

- 网络工作不在 Mutex 内执行。
- 不同 cache identity 并行。
- 同 identity 的提交 transaction 作为线性化点。
- registry 确定性清理；未引入超时、节流、容量或重试限制。

## 验证

- `:shared:data:allTests`：275 tests，0 failure。
- `:shared:data:verifySqlDelightMigration --no-configuration-cache`：通过。
- `:shared:data:compileAndroidMain`：通过。
- `git diff --check`：通过。

## 生命周期切片

新增 `SqlCacheLifecycle.invalidateUser`，覆盖当前 11 张缓存表且不触碰服务器、账号、token、设置数据；`CacheLifecycleTest` 验证同一服务器的 sibling user 与其他服务器数据保持不变。刷新事件增加 user identity，生产事件始终携带真实 `UserId`，旧兼容构造保留 null 默认值。

## 后续切片校准

媒体资料合并的首版来源 rank 方案经审计发现会把低权威响应的非空字段继续覆盖高权威资料，且旧行默认 rank 无法证明来源；该方案已撤回。当前后续切片仅保留“缺失字段不清空、WatchHistory 不清除普通资料/图片、同查询图片替换不回退”的可验证行为，完整来源 ownership 留待独立 schema 变更。

用户状态拆分：新增 `CachedMediaUserState`，观看/收藏读取优先该表，资料端点只在缺少独立状态时兼容回退 legacy 列；显式 `setFavorite` 同步写入新表。server/user/global 清理覆盖新表，旧 schema migration 与 278 项 data tests 通过。

题材缓存修复：`CachedGenre` 增加 `cache_key`，`genres` 读取与写入按精确快照 key，旧版本退休可删除题材 membership；新增 exact-key round-trip 测试。

结构化观测：`CacheInFlightCoordinator` observer 记录不可逆 identity 摘要、intent、generation、producer/join/supersede 与 generation rejection；session rejection 由 repository 单独记录。`MutableSharedFlow(DROP_OLDEST)` 无法准确报告丢弃数量，因此未添加伪指标。
