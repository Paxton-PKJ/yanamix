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

### 后果

正面:

- Server management feature 可以完成 4.3 主链路操作，同时保持 feature 与 Emby/Ktor/platform 实现解耦。
- token 不写入普通 UI state、日志或 settings；持久化只进入 `TokenStore`。
- 后续 4.4+ 可以复用已保存的 server/session 信息继续实现媒体库、搜索和详情。

负面/风险:

- domain repository 与 datasource-api 都发生最小契约增量，需要同步 fake 实现与测试。
- 当前 server/session 持久化使用 JSON 写入 `SettingsStore`，后续如接 SQLDelight 或多 datasource 账户体系，可能需要迁移存储结构。

### 验证

- `:datasource:datasource-api:build`
- `:shared:domain:build`
- `:shared:data:build`
- `:datasource:emby:build`
- `:shared:feature:server-management:build`