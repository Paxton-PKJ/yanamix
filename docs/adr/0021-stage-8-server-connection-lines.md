## ADR 0021: Stage 8 Server Connection Lines

- 状态: 已接受
- 日期: 2026-06-17
- 相关: `docs/stages/stage-8-ui-navigation-plan.md`、ADR-0010

### 背景

服务器管理页的添加 Emby 服务器弹窗需要从单个 URL 输入升级为结构化表单：服务器名称、服务器地址、端口、路径、用户名、密码，以及可增删的备选线路。备选线路如果只停留在 UI state，会在登录成功后丢失，后续也无法实现线路切换或诊断。

### 决策

- domain 增加通用 `ServerConnectionLine(name, baseUrl)`，用于表达服务器的备选访问线路。
- `ServerProfile` 增加 `alternateLines: List<ServerConnectionLine>`，主线路继续由既有 `baseUrl` 表达。
- `ServerLoginRequest` 增加 `serverName: String?` 与 `alternateLines: List<ServerConnectionLine>`，feature 不直接接触 datasource 或平台存储。
- `RealServerRepository` 在登录成功后把 `serverName` 与 `alternateLines` 写入现有 server record JSON；旧记录缺少 `alternateLines` 时按空列表读取。
- 添加服务器弹窗负责把“地址 + 端口 + 路径”组合成主线路与备选线路 URL。
- 服务器管理页不再提供独立测试连接按钮；登录是唯一的连接与账号校验动作。主线路通过 `authenticate` 校验连接和账号密码，备选线路在保存前用本次登录得到的 session 校验线路可用性和认证有效性。
- 备选线路仍只完成表单录入、登录前校验和持久化，不在本轮实现手动切换或自动故障切换。

### 后果

正面:

- UI 中新增的备选线路不会在登录后静默丢失。
- 服务器线路信息进入 domain/data 边界，后续可在同一模型上实现手动切换、自动故障切换或诊断展示。
- 旧持久化记录保持可读，`alternateLines` 默认空列表。

风险:

- 当前媒体读取、播放信息、图片加载等网络路径仍使用 `ServerProfile.baseUrl` 和恢复出的 session `serverUrl`，不会自动尝试备选线路；备选线路只在登录保存前做可用性与认证有效性校验。
- 自动线路切换需要额外定义 data/datasource 网络策略、错误分类、观测和用户控制，不应混入本次弹窗 UI 变更。

### 验证

- `:shared:data:desktopTest`
- `:shared:feature:server-management:allTests`
- `:shared:app-shell:allTests`
- `:app:android-mobile:compileDebugKotlin`

### 修订记录

| 日期 | 变更 | 原因 |
| --- | --- | --- |
| 2026-06-17 | 将“连接测试与登录仍只使用主线路”修订为“无独立测试连接按钮，登录时校验主线路并在保存前校验备选线路” | 用户要求不需要测试连接按钮，登录时判断连接、线路和账号密码是否正确，并在添加服务器窗口内提示 |
