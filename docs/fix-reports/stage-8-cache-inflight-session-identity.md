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
