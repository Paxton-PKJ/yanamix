## ADR 0010: 阶段 4 通过 ServerRepository 编排 Emby 登录与 session 持久化

- 状态: 已接受
- 日期: 2026-05-31
- 相关: `docs/stages/stage-4-emby-minimum-mainline-plan.md`、`docs/adr/0008-stage-4-di-composition-boundary.md`

### 背景

阶段 4.3 要支持手动输入 Emby server URL、连接测试、登录、保存 token、恢复 session 与登出。原有 `MediaDatasource.testConnection(serverId)` 只能表达已存在 server，无法表达待添加服务器 URL；原有 `ServerRepository` 也只有读取能力，无法作为 feature 与 datasource/platform storage 之间的编排边界。

### 决策

- `datasource-api` 增加 `DatasourceConnectionRequest(serverId, serverUrl)`，`MediaDatasource.testConnection` 改为接收该 request。
- `DatasourceAuthSession` 增加 `serverUrl` 与内存态 `accessToken`，token 的持久化仍由 `shared/data` 通过 `TokenStore` 完成。
- `ServerRepository` 增加 `testConnection(serverUrl)`、`login(request)`、`logout(serverId)`，feature 只调用 domain repository，不直接依赖 `datasource/emby`、Ktor 或 platform storage。
- `shared/data` 新增真实 `RealServerRepository`，负责组合 `MediaDatasource`、`SettingsStore`、`TokenStore`，保存 server profile、session metadata、last active server 与 token。
- 正式 app 入口按 ADR-0008 传入 `embyDatasourceModule()`；app-shell 根据是否传入 datasource module 选择真实 data module 或 fake data module。

补充决策（2026-05-31）:

- `MediaDatasource.libraries/latest/browse/search/details/playback` 增加显式 `DatasourceAuthSession` 参数。原因：Emby 媒体读取端点需要 `UserId` 与 token，`MediaQuery` / `MediaRef` 只表达 domain 读取条件，不承载认证上下文；session 由 `shared/data` 从 `SettingsStore` + `TokenStore` 恢复后传入 datasource。
- `MediaItem` 增加通用 `watchedState: WatchedState?` 字段，用于承载 Stage 4 从 Emby `UserData` 读取到的 resume / watched 语义。字段类型来自 domain playback 模型，不暴露 Emby DTO 或字段名。

补充决策（2026-06-01）:

- `MediaDetail` 增加通用 `watchedState: WatchedState?` 字段，用于承载 Stage 4.6 从 Emby 单条详情 `UserData` 读取到的 resume / watched 语义。字段类型继续来自 domain playback 模型，不暴露 Emby DTO 或字段名；UserData 写入、进度上报、已播阈值与收藏建模仍归后续阶段。

补充决策（2026-06-01，Stage 4.7）:

- `DatasourcePlayback` 增加 `playSessionId: String?`，`DatasourcePlaybackSource` 增加 `mediaSourceId: String?` 与 `requiredHttpHeaders: Map<String, String>`。原因：Emby `PlaybackInfoResponse` 的 `PlaySessionId`、`MediaSourceInfo.Id` 与 `RequiredHttpHeaders` 是阶段 5 播放会话、resolver 与阶段 6 真实播放器请求播放 URL 所需的 datasource 契约输入；若不在 Stage 4.7 保留，后续只能回头重新读取 Emby 专有 DTO 或丢失服务端要求的 header。该增量只扩展 datasource-api 的通用播放协商结果，不把 Emby DTO 暴露到 domain、feature、playback 或 video-player。

### 后果

正面:

- Server management feature 可以完成 4.3 主链路操作，同时保持 feature 与 Emby/Ktor/platform 实现解耦。
- token 不写入普通 UI state、日志或 settings；持久化只进入 `TokenStore`。
- 后续 4.4+ 可以复用已保存的 server/session 信息继续实现媒体库、搜索和详情。
- 媒体读取能力获得显式认证上下文，避免 datasource 内部维护隐藏登录态或通过 serverId 反查平台存储。
- 详情页可以和列表项使用同一套通用 resume / watched 语义，避免 feature 为 Emby `UserData` 建立专有状态。

负面/风险:

- domain repository 与 datasource-api 都发生最小契约增量，需要同步 fake 实现与测试。
- 当前 server/session 持久化使用 JSON 写入 `SettingsStore`，后续如接 SQLDelight 或多 datasource 账户体系，可能需要迁移存储结构。
- `RealMediaRepository` 需要读取与 `RealServerRepository` 相同的 session metadata JSON；若后续存储结构迁移，应把 server/session record 读取收敛成共享 data 内部组件。
- `EpisodeSummary` 当前仍不承载逐集 watched state；Stage 4.6 只保证单条详情本体读取 UserData，逐集状态如需进入 UI，需要后续单独扩展 domain 契约。
- `DatasourcePlayback` 现在携带播放会话和媒体源标识，但 Stage 4.7 不消费这些字段；字段正确性需要由 Stage 5 resolver/session 与 Stage 6 真实播放器继续验证。

### 验证

- `:datasource:datasource-api:build`
- `:shared:domain:build`
- `:shared:data:build`
- `:datasource:emby:build`
- `:shared:feature:server-management:build`
- `:shared:feature:library:build`
- `:shared:feature:details:build`