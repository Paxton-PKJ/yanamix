## ADR 0008: 阶段 4 真实 datasource 由 app 入口选择并传入 app-shell

- 状态: 已接受
- 日期: 2026-05-31
- 相关: `docs/01-initial-project-structure.md`、`docs/stages/stage-4-emby-minimum-mainline-plan.md`

### 背景

阶段 4 要把 fake data 替换为真实 Emby datasource。`datasource:emby` 是具体 datasource implementation；feature、domain、playback、video-player 都不能依赖它。与此同时，`shared/app-shell` 已承担根导航、登录态切换和 app 级 dependency composition 接口，需要能在 preview/dev/test 使用 fake data，在正式 app 使用真实 datasource。

原始依赖图只写了 `app -> app-shell + platform`，没有表达“app 入口为正式构建选择具体 datasource DI module”的情况；Stage 4 plan 早期版本又同时暗示 app-shell 可能直接引用 `embyDatasourceModule()`，导致装配模型不明确。

### 决策

阶段 4 起采用以下装配模型：

- `datasource:emby` 暴露公开 DI module 工厂，例如 `embyDatasourceModule()`。
- Android mobile、Android TV、desktop app 入口可以依赖 `datasource:emby`，但只允许调用其公开 DI module 工厂并传入 app-shell。
- `shared/app-shell` 接收外部传入的 data / datasource / platform modules，负责组合 Koin，但不 import `me.paxton.yanamix.datasource.emby.*`。
- `shared/app-shell` 可以直接依赖 `shared:data`、`shared:platform:api`、feature 模块和 UI 模块，因为它是共享应用壳和组合层。
- `shared:data` 只依赖 `datasource:datasource-api`，通过 DI 获得 `MediaDatasource`，不依赖 `datasource:emby`。
- app 模块不得承载 Emby API 调用、DTO、HTTP client 或业务状态；它只做平台入口和 DI module 选择。

### 否决的替代方案

1. **app-shell 直接依赖 `datasource:emby` 并调用 `embyDatasourceModule()`**：可以让 app 入口更薄，但会把具体 datasource implementation 固定进共享 app-shell，降低后续 Jellyfin/WebDAV 或测试装配的灵活性。否决。
2. **app 完全不依赖 concrete datasource，由 shared:data 内部硬编码 Emby**：会让 data 层依赖具体实现，破坏 datasource-api 边界。否决。
3. **feature 直接选择 datasource**：会把协议实现泄漏到 UI/feature。否决。

### 后果

正面:

- 具体 datasource implementation 只在 app 入口的 DI 选择处出现，上层业务仍只看 domain repository / datasource-api。
- preview/dev/test 可以继续传 fake modules，不需要真实服务器。
- Stage 4 的依赖扫描可以明确允许 `app/* -> datasource:emby` 的 DI-only 边，同时禁止 app 中出现 Emby endpoint、DTO 或 HTTP 调用。

负面/风险:

- app 模块的 Gradle dependency 会多出 `datasource:emby`，需要在文档和 CI 规则里区分“DI module 选择”与“业务实现下沉”。
- `shared/app-shell` 的依赖图需要显式包含其组合层真实依赖，避免再与初始结构文档冲突。

缓解:

- 在 `docs/01-initial-project-structure.md` 和 Stage 4 plan 中同步更新依赖图。
- 在 Stage 4 边界检查中禁止 app 模块出现 Emby endpoint、DTO、Ktor client 调用和 token 日志。
