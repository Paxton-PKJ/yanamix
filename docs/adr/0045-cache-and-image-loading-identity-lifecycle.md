# ADR-0045: Stage 8 缓存与图片加载的用户作用域身份、快照语义和生命周期所有权

## Status

Accepted（2026-07-11）

Builds on ADR-0030（图片动画、重试与预加载策略）、ADR-0041（数据变更触发与 stale-while-revalidate）、ADR-0043（手动 `ForceRefresh`）。

> 本 ADR 只废弃 ADR-0030 中“图片 URL 不含 token，因此完整 URL 可直接作为所有缓存层唯一 key”的跨用户推论。URL 仍是 source identity，但受保护图片的 cache identity 还必须包含 server/user scope；ADR-0030 的 300ms crossfade、3 次指数退避 retry、可见内容优先和 rail/recommendation preload 策略继续有效。

## Context

当前 SQLDelight cache 以 URL 派生的 `ServerId` 和 endpoint 字符串为主要身份，未纳入 session `userId`；同 URL 重新登录不同用户时，library/latest/browse/genre 等用户可见数据可能复用旧用户 cache。合法空列表无法表示为 hit，损坏 membership 会被 `mapNotNull` 静默变成部分成功，library 与 image-kind refresh 也不是完整快照替换。

当前 Coil 请求由全局 ImageLoader 注入当前 token header，但 memory/disk key 主要使用 raw URL；若不同用户访问相同受保护 URL，缓存命中可绕过带新 token 的网络请求。`FailedImageRegistry` 同样只按 URL 管理，并在任一 consumer mount 时清除，造成 consumer 与 constrained/full 请求之间相互干扰。

现有 clear-all 清 SQL 与 Coil disk，却未清 memory cache 和 failed-image state；数据库大小以部分表行数乘固定 `200L` 估算；clear 异常可能令设置页 busy 状态无法复位。删除服务器也没有接入 SQL cache lifecycle。图标 pack 的 generation 文件和 metadata 更新缺少完整 ownership，失败与删除会遗留 orphan。

完整证据与假设分级见 `.trellis/tasks/07-11-cache-image-loading-audit/research/`。

## Decision

### 1. 鉴权缓存使用统一作用域

内部定义 `CacheScope(serverId, userId)`。所有依赖鉴权的 SQL/query cache 与受保护图片 cache 使用该 namespace。canonical endpoint key 由 endpoint semantic version、scope 和 repository 接受的全部 query/filter/sort/pagination 参数组成，不以当前调用方“恰好只传一种组合”为依据省略维度。

同 URL 新用户通过新 scope 隔离，不要求 destructive global clear。logout 保持当前 cache retention 语义；delete server 清理该 server 的 cache ownership，不影响账号、Token、设置、服务器记录或图标配置等非缓存数据。

### 2. SQL cache 显式区分 miss、empty hit 与 corrupt

内部 read result 区分 `Miss`、`Hit(value, freshness)`、`Corrupt(reason)`。metadata/membership 可以表示合法空快照；membership 引用缺失实体等不完整状态不得返回部分成功。

`CacheOnly` 对 fresh/stale/empty hit 直接返回且不刷新，对 miss/corrupt 返回显式 domain failure，并保证零网络。`ForceRefresh`、12 小时 TTL、默认 stale-while-revalidate 和离线产品语义保持不变。

### 3. 写入采用原子快照替换

library list、entity image kinds、query membership 和 metadata 在 transaction 中形成可读快照；服务端已移除或当前用户不再可见的关系必须删除。跨 query 可复用实体不盲删；只有增长测试证明 orphan 问题后，才增加 reference-safe cleanup，不引入任意时间、条数或周期阈值。

### 4. schema 优先安全迁移

新增 user scope 与 corrected PK/index/key semantic version，并以旧 schema fixture 验证 Android/Desktop 路径。legacy cache rows 无法证明 user 归属时，只定向失效 cache tables，不猜测归属，不清非缓存数据或普通 Coil 图片 cache。只有 cache DB 无法打开或无法安全迁移时才允许显式 rebuild，并必须在 fix report 记录证据。

### 5. 图片三层身份一致

定义 `ImageRequestIdentity(cacheScope, source, decodeClass)`，memory/disk/failure key 从同一 identity 派生。受保护网络图片必须包含 scope；public/local icon 按真实 source generation/content identity；decode class 至少保持现有 constrained/full 区分。

新 consumer mount 不再无条件清除全局失败状态。成功、显式用户 retry、身份变化及明确 lifecycle 事件负责 reset。复用 ADR-0030 的 retry/crossfade/preload 规范，不新增任意超时、次数或像素限制。

`0.dp` preload、constrained 画质复用、`Size.ORIGINAL` hero、512MiB/25% capacity 与 loader dispose 先取得 Android/Desktop 测试或运行证据；只有确认问题后才修改，并优先使用真实 destination/platform API 约束。

> **更新（2026-08-02，见 ADR-0030 v1.10）**：其中 **constrained 画质复用** 一项已取得真实 Desktop 运行证据并据此修改——约束图请求原图后 Coil 解码期低质量降采样导致常态发糊。现改为「服务端缩略图 URL（`MaxWidth/MaxHeight/Quality`，按图片类型固定 2× 显示框）+ 绘制期 `Size.ORIGINAL` 解码 + `FilterQuality.Medium` 高质量缩小」，并让约束/预热路径统一 ORIGINAL 解码以产出同尺寸位图（配合本 ADR 第 5 条的 decodeClass，缓解「尺寸无关 memory key + 先解码者定尺寸」的跨尺寸复用问题）。`MediaImage` 新增 `fullSizeUrl` 供 hero 取原图，`CachedMediaImage` 新增 `full_size_url` 列（`ALTER TABLE` 迁移，符合本 ADR 第 4 条安全迁移）。详见 ADR-0030 v1.10。`0.dp` preload、`Size.ORIGINAL` hero residency、512MiB/25% capacity 仍维持原门禁。

### 6. app composition 统一拥有 image cache operations

现有 app-owned ImageLoader 边界统一提供 memory clear、disk clear、failure reset、必要的 scoped invalidation、可解释 size components，以及 Coil API 明确要求时的 dispose。无生产引用且名不副实的 `PerServerDiskCacheManager`/`ImageCacheManager` 在最小方案中删除、重命名或替换，不新增全局 scheduler。

clear-all 组合 SQL 与 image operations，返回显式结果；设置页用 `try/finally` 复位 busy 状态并暴露真实错误。删除固定每行字节估算，改用可靠 measured components 或明确不可用语义。

### 7. 图标 pack 文件与 metadata 共同提交 ownership

新 generation 在 metadata replace 成功前不取代旧 current；失败时保留旧 current 并删除本次新文件；成功后清不再引用 generation；delete pack 删除其 owned generation tree。文件系统错误不得吞掉或伪造成功。

## Consequences

- 缓存身份更完整，切用户与不同 query 不再错误复用，但 cache key/schema 需要迁移和更多 contract tests。
- 无 user identity 的 legacy SQL cache 会定向失效一次；账号、设置和普通图片 cache 不受影响。
- empty、corrupt 与 error 路径更显式，部分旧的“有数据就返回”行为会被正确拒绝并按 policy 修复。
- 图片 key 可能降低跨用户命中率，这是隔离正确性的必要代价；同 scope 内仍可复用。
- sizing/capacity/single-flight/GC 仅在证据成立时落地，避免推测性保护逻辑和新埋雷。

## Implementation Status

Implemented on `refactor/cache-image-loading-audit`（2026-07-11）。SQL cache scope/query/snapshot、delete/logout/global-clear 生命周期、Settings 错误状态、图片 request identity/token snapshot/failure state、图标 staged ownership 与 owned-root 递归删除均已落地；实现细节与根因见任务 fix report。 S-08 增长测试进一步证明：同一 query 用不重叠结果连续替换时，旧 `CachedMediaItem`/`CachedMediaImage` 会永久线性残留；已在 snapshot transaction 内增加 scope-local、reference-safe cleanup，只删除不再被任何 query/library/genre 引用的实体和图片。

## Verification

- **Passed — SQL/data contract tests**：CachePolicy matrix、empty/corrupt、同服务器两用户、完整 query key、snapshot replacement、stale single-flight、delete-server invalidation/rollback、旧 schema fixture、取消传播，以及 S-08 orphan 增长/reference-safe shared-row 保留。
- **Passed — image tests**：同 URL 多用户隔离、token snapshot、public/authenticated boundary、constrained/full identity、多 consumer failure、memory/disk/failure clear。
- **Passed — icon tests**：metadata failure rollback、完整 pack tree 删除、unreferenced/mixed generation cleanup、路径越界拒绝、HTTP cancellation。
- **Passed — automated platform gate**：affected Desktop tests、Android main compile、Desktop main compile。
- **Passed — SQLDelight Gradle migration verification**：Gradle process-isolation worker 的 `java.library.path` 不继承调用 shell 的 PATH/JVM temp options，sqlite-jdbc 首次向 `C:\WINDOWS` 提取 native DLL 会记录 `AccessDeniedException`。从实际 `sqlite-jdbc-3.45.2.0.jar` 提取同版本 `Windows/x86_64/sqlitejdbc.dll` 到 worker 工作目录 `%USERPROFILE%\.gradle\workers` 后，xerial 的 `System.loadLibrary` fallback 加载同版本 DLL，`:shared:data:verifySqlDelightMigration --rerun-tasks --no-configuration-cache` 完成 schema comparison 并 `BUILD SUCCESSFUL`。
- **Unavailable — real runtime matrix / H-01–H-04**：本会话没有真实 Android/Desktop app runtime，因此 cold/memory/disk hit、滚动、hero、切用户、断网恢复、clear/reload、`0.dp` preload、`Size.ORIGINAL` residency 与 512 MiB/25% 实际行为均未执行。**（2026-08-02 更新：`constrained quality` 一项此后已在真实 Desktop 运行验证——发糊复现、服务端缩略图 + 绘制期高质量缩小修复有效、hero 未回退；见 ADR-0030 v1.10。其余项仍未执行。）**
- 文档：Stage 8 v1.147、fix report、Stage 8 follow-up 与 backend code-spec 已同步。
