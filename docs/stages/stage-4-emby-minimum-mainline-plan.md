# Yanamix 阶段 4：Emby 最小主链路开发计划

本文基于 `docs/01-initial-project-structure.md`、`docs/02-development-order.md`、`docs/stages/stage-3-platform-capabilities-plan.md`、`docs/stage-follow-ups.md`、`docs/architecture/01-navigation-map.md` 与 `docs/protocols/01-emby.md`，指导 Yanamix 阶段 4「Emby 最小主链路」开发。

## 1. 阶段目标

阶段 4 的目标是把阶段 2/3 的 fake 数据闭环替换为真实 Emby datasource 主链路，先打通：

```text
手动添加服务器 -> 连接测试 -> 登录 -> 保存会话 -> 媒体库 -> 搜索 -> 详情 -> 获取播放信息
```

完成后应满足：

- 可以在 `ServerManagementScreen` 手动添加 Emby 服务器、测试连接并登录真实账号。
- 登录成功后，token / session / last server 等阶段 4 必需信息通过 `shared/platform/api` 的现有存储能力保存。
- `LibraryScreen` 使用当前激活 server 浏览真实 Emby 媒体库与基础分组。
- `SearchScreen` 从阶段 2 空壳升级为当前 server 的真实搜索入口。
- `DetailsScreen` 展示真实 Emby 电影、剧集、季/集基础信息。
- datasource 层可以获取 Emby `PlaybackInfo` 并映射为 `DatasourcePlayback`。
- 播放页仍可继续使用 fake player；阶段 4 不要求真实播放成功。

本阶段的核心心智模型是**替换数据来源，不改变播放器管线**：

```text
阶段 3：真实平台能力 + fake data + fake player
阶段 4：真实平台能力 + Emby datasource + fake player
阶段 5：PlaybackInfo -> PlayerMedia + session/reporting
阶段 6：fake player -> MediaMP backend
```

## 2. 当前基线

阶段 3 收口后已具备：

- Android mobile、Android TV、desktop 均可通过真实 platform module 启动 app-shell。
- `shared/platform/api` 已有 token、settings、secure storage、network monitor、file system、logger、noop crash reporter 等能力。
- `datasource-api` 已定义 `MediaDatasource`、`DatasourceAuthSession`、`DatasourcePlayback`、`DatasourceError`、`DatasourceCapabilities` 等边界类型。
- `datasource/emby` 目前仍是 placeholder，所有能力返回 `Unsupported`。
- `shared/data` 当前只装配 `FakeServerRepository`、`FakeMediaRepository` 与 fake playback use case。
- `ServerManagementScreen` 目前是假数据服务器列表和假登录弹窗。
- `LibraryScreen`、`DetailsScreen` 已按 repository 接口读取数据。
- `SearchScreen` 当前仍是空壳。
- `docs/protocols/01-emby.md` 已作为 Emby 协议索引存在；本地 SDK 参考目录当前以 `docs/external/emby-sdk` 为准。
- `docs/01-initial-project-structure.md` 的依赖图已按 ADR-0008 明确 app-shell 组合层依赖与 app 入口 DI-only datasource 选择边界。

阶段 4 开始前需要注意的现状差异：

- `docs/01-initial-project-structure.md` 中 `shared/platform` 的长期能力清单包含系统代理、通知等，但阶段 3 已明确推迟：系统代理由阶段 4 真实 Emby HTTP 需求触发评估，通知仍推迟到阶段 7。

## 3. 开发边界

### 3.1 本阶段要做

- 为 `datasource/emby` 引入 Ktor client 与 kotlinx.serialization，依赖版本必须先注册到 `gradle/libs.versions.toml`。
- 建立 Emby HTTP 基础设施：base URL 规范化、认证 header、请求封装、响应解析、错误映射、日志接入。
- 建立阶段 4 必需 DTO 与 mapper，DTO 只允许存在于 `datasource/emby` 内部。
- 实现连接测试、登录、session restore、logout 的最小真实能力。
- 实现媒体库、库内浏览、搜索、详情、剧集季/集基础读取。
- 按 ADR-0009 读取列表、搜索、详情中的 Emby UserData，并映射为 domain 可表达的 resume / watched 基础状态。
- 实现 PlaybackInfo 获取与 `DatasourcePlayback` 映射，覆盖播放源、音轨、字幕、容器、编码、时长等阶段 4 需要的信息。
- 在 `shared/data` 增加真实 Emby repository 编排，把 `MediaDatasource` 与 platform storage 接到 domain repository。
- 更新 app-shell DI，使正式 app 可使用真实 Emby data module；保留 fake data module 作为 preview/dev/test 装配。
- 更新 `server-management`、`search` 等 feature 的 state holder / UI state，使最小真实链路可操作。
- 保存脱敏 fixtures，并为 mapper / error mapping / repository 编排补充基础测试。

### 3.2 本阶段不做

- 不接 MediaMP、MPV、VLC、Media3 等真实播放器后端。
- 不把 `DatasourcePlayback` 转为 `PlayerMedia`；这是阶段 5 `playback-resolver` 的职责。
- 不实现播放 session 上报、进度回传、watched/resume 写入；这是阶段 5。
- 不实现 UserData 写接口、播放进度上报、已播/未播标记或收藏写入；阶段 4 只读取 UserData。
- 不实现下载、离线缓存、SQLDelight schema；这是阶段 7。
- 不实现 Android TV 遥控器焦点、TV 首页或 TV 专属布局；这是阶段 8。
- 不实现跨 server 聚合搜索、详情页「其他服务器上的同一部」或去重判同。
- 不把 Emby DTO、Emby endpoint、Ktor client 暴露到 feature、app-shell、playback、video-player 或 domain。
- 不为了“看起来更稳”增加无依据的固定超时、重试上限、文本截断、静默 fallback 或伪成功错误处理。

## 4. Current Plan

阶段 4 按以下顺序推进，后续实现如需调整，必须在本文 `Revision History` 记录原因。

> v1.1：阶段 4 的有效装配模型以 ADR-0008 为准：app 入口依赖并调用 `datasource:emby` 的公开 DI module 工厂，然后把 module 传入 app-shell；app-shell 负责组合 Koin，但不 import `datasource:emby`。
>
> v1.1：UserData 归属以 ADR-0009 为准：阶段 4 读取 Emby UserData 并映射到 domain 可表达的 resume / watched 状态；写入、同步、阈值和上报属于阶段 5。
>
> v1.5：4.4 媒体读取的有效认证模型以 ADR-0010 补充决策为准：`shared/data` 从 `SettingsStore` + `TokenStore` 恢复 `DatasourceAuthSession`，显式传给 `MediaDatasource.libraries/latest/browse/search/details/playback`；datasource 不维护隐藏登录态。`MediaItem.watchedState` 承载 Stage 4 列表条目的通用 resume / watched 语义。
>
> v2.0：4.6 详情 UserData 的有效 domain 契约以 ADR-0010 的 2026-06-01 补充决策为准：`MediaDetail.watchedState` 承载单条详情本体的通用 resume / watched 语义；逐集 watched state 暂不扩展 `EpisodeSummary`，如后续需要需另行记录契约变更。

### 4.1 协议参考与前置清理

> v1.2：4.1 已完成协议参考与前置清理。Emby SDK 本地参考目录固定为 `docs/external/emby-sdk`，`docs/protocol/emby-sdk` 不作为有效来源；S4 endpoint、query 参数、request/response 字段核对记录见 `docs/protocols/01-emby.md`。

目标：实现前先固定 Emby 协议依据，避免凭记忆写 endpoint / 字段。

任务：

- 确认本地 Emby SDK 参考目录最终为 `docs/external/emby-sdk` 还是其他路径。
- 若协议文档路径与实际目录不一致，更新 `docs/protocols/01-emby.md` 的权威来源路径。
- 逐项核对 `docs/protocols/01-emby.md` 中 S4 端点：认证 header、登录、系统信息、用户视图、Items、搜索、详情、PlaybackInfo。
- 每个写进代码的 endpoint、query 参数、request/response 字段，都必须能在协议文档或 SDK 参考中追溯。
- 不把 Emby SDK client 作为 runtime 依赖；仅作为离线协议参考。

完成标准：

- `docs/protocols/01-emby.md` 的 S4 条目至少完成本阶段要实现端点的核对记录。
- 协议参考路径在文档、目录与实现计划中一致。

### 4.2 Emby HTTP 基础设施

> v1.3：4.2 已完成 Emby HTTP 基础设施任务留痕。已注册 Ktor / kotlinx.serialization 依赖，新增 `datasource/emby` 内部 HTTP client、认证 header、endpoint、request、error mapper 与 S4 基础 DTO；单元测试覆盖 header、URL 组装、成功 JSON 响应、认证失败、权限不足、服务端错误与响应结构异常；验证 `./gradlew.bat :datasource:emby:build --quiet --console=plain` 输出 `BUILD_OK`。本次未新增业务层固定超时、重试上限、截断或静默 fallback，Emby DTO 仍仅存在于 `datasource/emby` 内部。

目标：让 `datasource/emby` 可以稳定发起真实请求并显式暴露错误。

建议结构：

```text
datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/
├── EmbyDatasource.kt
├── EmbyDatasourceModule.kt
├── http/
│   ├── EmbyHttpClient.kt
│   ├── EmbyRequest.kt
│   ├── EmbyHeaders.kt
│   ├── EmbyEndpoint.kt
│   └── EmbyErrorMapper.kt
├── dto/
│   ├── EmbyAuthDtos.kt
│   ├── EmbySystemDtos.kt
│   ├── EmbyLibraryDtos.kt
│   ├── EmbyItemDtos.kt
│   └── EmbyPlaybackDtos.kt
└── mapper/
    ├── EmbyMediaMapper.kt
    ├── EmbyPlaybackMapper.kt
    └── EmbyTicks.kt
```

任务：

- 在 version catalog 注册 Ktor client、Ktor content negotiation、Ktor logging、Ktor platform engines 与 kotlinx serialization json。
- 为 `datasource/emby` 添加 commonMain / androidMain / desktopMain 所需依赖。
- 建立 `EmbyHttpClient`，负责 baseUrl 合并、path/query 组装、JSON 编解码、HTTP 状态码错误映射。
- 实现匿名与已登录两种认证 header 生成；登录后请求按协议优先使用官方确认的 token 携带方式。
- 将网络异常、非 2xx 状态码、认证失败、无权限、响应结构异常分别映射为 `DatasourceError`。
- 错误处理不吞异常、不伪造空结果；无法表达的错误应转为带上下文的 `DatasourceError.ResponseFailure` 或 `DatasourceError.NetworkFailure`。
- 不新增任意固定超时；如 Ktor engine 或平台默认存在客观超时，只记录来源，不在业务层再叠加无依据限制。

完成标准：

- `:datasource:emby:build` 通过。
- HTTP 基础设施有单元测试覆盖 header、URL 组装、错误映射。
- Emby DTO 仅在 `datasource/emby` 包内出现。

### 4.3 连接测试、登录与 session 持久化

> v1.4：4.3 已完成连接测试、登录与 session 持久化任务留痕。`datasource-api` 已按 ADR-0010 增加 `DatasourceConnectionRequest` 并让 `testConnection` 接收待添加 server URL；`datasource/emby` 已实现 public system info 连接测试、`POST /Users/AuthenticateByName` 登录、鉴权后 `GET /System/Info` session restore 与 `POST /Sessions/Logout`；`shared/data` 已新增 `RealServerRepository`，通过 `SettingsStore` 保存 server profile / session metadata / last active server，通过 `TokenStore` 保存 token；Server management UI 已支持添加 URL、测试连接、登录、选择当前 server 与退出登录；正式 Android mobile / Android TV / desktop 入口已传入 `embyDatasourceModule()`，app-shell 仍不 import `datasource:emby`。本次补齐 `ServerRepository.activeServer()` / `activateServer()`，让 app 重启后按 last active server 与 session restore 进入 Library 或要求重新登录。验证 `./gradlew.bat :datasource:datasource-api:build :shared:domain:build :shared:data:build :datasource:emby:build :shared:feature:server-management:build :shared:app-shell:build --quiet --console=plain` 输出 `BUILD_OK`。本次未新增业务层固定超时、重试上限、截断或静默 fallback；token 仅写入 `TokenStore`，未写入普通 UI state、日志或 settings。
>
> v1.9：4.3 已修复 Android 平台添加服务器联网权限缺失问题。发现 `app/android-mobile` 与 `app/android-tv` 的 manifest 只声明 `ACCESS_NETWORK_STATE`，未声明 Android 发起 Emby HTTP 连接测试与登录请求所必需的 `INTERNET` 权限，导致 Android 平台添加服务器链路无法真正联网。已在 mobile / TV manifest 中补充 `android.permission.INTERNET`，不改 datasource、repository、feature 业务链路。验证 `Select-String` 确认两个 manifest 均包含 `android.permission.INTERNET`，并验证 `./gradlew.bat :app:android-mobile:processDebugMainManifest :app:android-tv:processDebugMainManifest :shared:feature:server-management:build :shared:data:build :datasource:emby:build --quiet --console=plain` 通过。本次未新增业务层固定超时、重试上限、截断、静默 fallback 或伪成功错误处理；若后续真实服务器使用 `http://` 被 Android cleartext policy 拦截，需要另行记录依据后再调整网络安全配置。

目标：完成 Server management 的真实接入。

任务：

- 实现 `MediaDatasource.testConnection(serverId)` 对应的连接测试路径。若现有接口只有 `serverId` 无法表达待添加服务器 URL，需要先调整 data 层编排或做最小 API 增量，并按本文记录变更。
- 实现 `authenticate(request: DatasourceAuthRequest)`：调用 Emby 登录端点，返回 `DatasourceAuthSession`。
- 实现 `restoreSession(session)`：用已保存 token 验证会话仍可用，并返回最新用户/状态。
- 实现 `logout(session)`：调用 Emby logout 端点并清理本地 session。
- 在 `shared/data` 增加真实 `ServerRepository`，保存服务器 profile、当前用户、auth session、last active server。
- 明确 token 存储位置：token 使用 `TokenStore` 或 `SecureStorage`；普通 server profile / last server 可用 `SettingsStore`。不得把 token 存入普通 UI state 或日志。
- 更新 `ServerManagementStateHolder`：支持添加服务器 URL、测试连接、登录、选择当前服务器、错误展示。
- 更新 `ServerManagementScreen`：去掉“当前为假数据”语义，登录对话框需要输入服务器地址、用户名、密码，显示连接/登录状态。

完成标准：

- 可以手动输入真实 Emby 服务器地址并登录。
- app 重启后可以恢复服务器列表、当前 server 与登录状态，失效 session 要显式展示错误或要求重新登录。
- feature 不直接依赖 `datasource/emby`、Ktor 或平台实现。

### 4.4 媒体库与首页基础分组

> v1.5：4.4 已完成媒体库与首页基础分组任务留痕。`datasource/emby` 已实现 `GET /Users/{UserId}/Views` 到 `LibrarySummary` 的映射，以及 `GET /Users/{UserId}/Items` 到 `MediaItem` 的映射；图片 URL 通过 `/Items/{Id}/Images/{Type}` 生成，不把 token 放入 UI 文本；`RunTimeTicks` / `PlaybackPositionTicks` 已转换为 `Duration`；`Played` / `PlayCount` / resume position 映射到 `MediaItem.watchedState`。`shared/data` 新增 `RealMediaRepository`，从已保存 session metadata 与 `TokenStore` 恢复 `DatasourceAuthSession` 后调用 datasource；真实 data module 改为使用该 repository。`LibraryStateHolder.retry()` 已改为重新发起加载，库内 browse 失败会显示错误而不是伪装为空列表；Library 页面移除“当前为假数据”提示。`latest(query)` 当前按 4.4 计划不扩展首页范围，继续复用 `browse` 提供库分组内容。`IsFavorite` 因当前 domain 暂无收藏承载字段，已记录到 `docs/stage-follow-ups.md` 留待后续补充。验证 `./gradlew.bat :datasource:datasource-api:build :shared:domain:build :shared:data:build :datasource:emby:build :shared:feature:library:build :shared:app-shell:build --quiet --console=plain` 输出 `BUILD_OK`。本次未新增业务层固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。
>
> v1.6：4.4 媒体库空态缺陷已修复。发现 `shared/data` 的 fake / real data module 中 `MediaRepository` 绑定反转：`dataFakeModule` 误用 `RealMediaRepository`，`dataRealServerModule` 误用 `FakeMediaRepository`，导致正式 Emby 登录后 Library 未稳定走真实 datasource。已将 fake module 恢复为 `FakeMediaRepository`，real module 改为 `RealMediaRepository`，并新增 data module 装配测试覆盖 fake/real repository 绑定。此修复不改变阶段目标，不新增业务层固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。
>
> v1.7：4.4 已修复媒体库顶层页面切换后的重复加载问题。`LibraryStateHolder` 由 `LibraryRoute` 内部创建调整为 `AppShell` 按 `activeServer.id` 持有并传入 route；切换到 Search / Settings / ServerManagement 等顶层页面再返回 Library 时复用已加载 state，不重新请求媒体库数据。切换当前 server 或用户点击 retry 仍会重新加载。本次未新增缓存时长、过期阈值、固定超时、重试上限或静默 fallback。
>
> v2.2：4.4 已按产品需求将媒体库每个分类的预览请求限制为最新 15 个电影 / 剧集根条目。`LibraryStateHolder` 对每个 library browse 请求传入 `IncludeItemTypes=Movie,Series`、`SortBy=DateCreated`、`SortOrder=Descending` 与 `Limit=15`，该条数与类型限制只作用于 Library 顶层分类预览，用于避免分类预览一次加载全部条目并避免 Episode 集名进入预览；不改变搜索、详情、后续完整库浏览或分页能力。本次新增的条数限制依据为本次需求“媒体库页面每个分类的预览应当限制数量，加速加载，默认显示最新15个而不是全部”，类型限制依据为本次补充需求“媒体库显示的15条内容里面和搜索一样只允许电影和剧集根条目”，未新增固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。

目标：让 Library 使用真实 Emby 数据展示基础媒体库内容。

任务：

- 实现 `libraries(query)`：映射 Emby 用户 views 到 `LibrarySummary`。
- 实现 `browse(query)`：按 library parent id 读取电影 / 剧集等基础条目，映射到 `MediaItem`。
- 实现 `latest(query)`：如阶段 4 首页需要最近添加行，则接入最新条目；否则在 data 层继续由 `browse` 提供库分组内容，不扩大首页范围。
- 映射 `MediaRef(serverId, mediaId)`，确保裸 Emby item id 不在导航里单独使用。
- 映射图片 URL，优先按协议确认的 `/Items/{Id}/Images/{Type}` 规则生成，不把 token 暴露到 UI 文本。
- 映射 runtime ticks 到 `Duration`，ticks 不得泄漏到 domain 或 feature。
- 读取条目 UserData，至少覆盖 `PlaybackPositionTicks`、`Played`、`PlayCount`。映射目标必须是 domain 通用 watched/resume 语义，不得把 Emby UserData DTO 或字段名泄漏到 feature。
- `IsFavorite` 如阶段 4 暂无 domain 承载字段，需要在完成记录或 `docs/stage-follow-ups.md` 说明延期原因；不得静默丢弃。
- 调整 `LibraryStateHolder.retry()`，确保用户点击重试会重新发起加载，而不是只改回 Loading。

完成标准：

- 登录后进入 Library 能看到真实 Emby 媒体库分组与条目。
- 空库、无权限、网络失败、响应失败都有明确错误或空状态。
- `MediaItem` 中不包含 Emby DTO 或 Emby 专有字段名。
- 列表条目的 resume / watched 基础状态来自 UserData 读取，并已用 fixture / mapper 测试覆盖。

### 4.5 搜索

> v1.8：4.5 已完成真实搜索入口。`datasource/emby` 已实现 `GET /Users/{UserId}/Items?SearchTerm=...&Recursive=true`，并复用列表 mapper 映射 `MediaItem`、图片 URL、runtime ticks 与 UserData watched/resume 状态；`shared/data` 的 `RealMediaRepository.search` 已从已保存 session 调用 datasource；`SearchRoute` 已增加 state holder、关键词输入、加载、空、错误、结果列表与点击进入详情；app-shell 已将当前 active server 与 `MediaRepository` 传入 Search。搜索范围仅限当前激活 server，未实现跨 server 聚合。本次未新增最小输入长度、结果截断、固定分页上限、固定超时、重试上限或静默 fallback。验证 `./gradlew.bat :datasource:emby:build :shared:data:build :shared:feature:search:build :shared:app-shell:build --quiet --console=plain` 输出 `BUILD_OK`。
>
> v2.2：4.5 已修复搜索结果范围与搜索页状态保留。`SearchStateHolder` 查询时显式传入 `mediaTypes = Movie, Series`，使 Emby 搜索请求包含 `IncludeItemTypes=Movie,Series`，搜索页只展示电影和剧集根条目，不展示 Episode 集名；`SearchStateHolder` 生命周期提升到 `AppShell` 并按 `activeServer.id` 复用，搜索页进入详情后返回、切换到导航栏其他页面再切回搜索时保留上次 query 与结果，切换服务器后随 active server key 重建并清空旧服务器结果。本次未新增搜索关键字长度限制、结果截断、缓存过期阈值、固定超时、重试上限或静默 fallback。

目标：把 Search 从空壳升级为当前 server 的真实搜索。

任务：

- 确认搜索使用 `GET /Users/{UserId}/Items?SearchTerm=...&Recursive=true` 还是其他官方路径。
- 实现 `MediaDatasource.search(query)` 与 data 层 `MediaRepository.search(query)`。
- 为 `SearchRoute` 增加 state holder、输入框、加载、空、错误、结果列表与点击进入详情。
- 搜索范围仅限当前激活 server；聚合搜索和跨 server 分区展示不进入阶段 4。
- 不增加无依据的最小输入长度、结果截断或固定分页上限；若 API 客观需要分页参数，按协议使用并在 UI 中表达“当前页/加载更多”或在阶段 4 记录明确范围。

完成标准：

- 可以在当前 server 搜索并打开真实详情。
- 搜索失败显式展示错误，不能把失败伪装成空结果。

### 4.6 详情、季与集

> v2.1：4.6 已完成详情、季与集任务留痕。`datasource/emby` 已实现 `GET /Users/{UserId}/Items/{Id}` 到 `MediaDetail` 的映射，并按协议路径为 series 读取 `GET /Shows/{Id}/Seasons` 与 `GET /Shows/{Id}/Episodes`；`ProviderIds` 已映射到通用 `ExternalIdSource`，`RunTimeTicks` / `PlaybackPositionTicks` 已转换为 `Duration`，详情本体 `UserData` 已映射到 `MediaDetail.watchedState`。`shared/data` 的 `RealMediaRepository.details` 已复用已保存 session metadata 与 `TokenStore` 调用 datasource；详情页移除假数据提示，修复 retry 重新加载，并展示剧集的季/集基础列表。验证 `./gradlew.bat :shared:domain:build :datasource:emby:build :shared:data:build :shared:feature:details:build --quiet --console=plain` 通过，`./gradlew.bat :datasource:emby:allTests :shared:data:allTests --quiet --console=plain` 通过。本次未新增业务层固定超时、重试上限、截断、静默 fallback 或伪成功错误处理；季/集逐条 watched state 暂不扩展 `EpisodeSummary`，如后续需要需另行记录契约变更。
>
> v2.2：4.6 已修复剧集详情季/集查询类型不明确以及部分 Emby 响应缺少季 `ChildCount` 导致季后集数显示问号的问题。`GET /Shows/{Id}/Seasons` 请求显式增加 `IncludeItemTypes=Season`，`GET /Shows/{Id}/Episodes` 请求显式增加 `IncludeItemTypes=Episode`，避免非目标类型混入影响 `SeasonSummary.episodeCount` 与基础剧集列表映射；当 `ChildCount` 缺失但 episodes 列表已按 `ParentIndexNumber` 归属到季时，使用同一详情响应链路中的真实 episode 列表按季号计算集数，若缺少 season number 或无法归属则继续保留未知。本次未新增默认数量兜底、固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。

目标：真实详情页达到电影和剧集基础可用。

任务：

- 实现 `details(ref)`：读取单条详情并映射 `MediaDetail`。
- 映射 `ProviderIds` 到 domain 的 `ExternalIdSource`，保持通用 external id，不引入 Emby 专有字段名。
- 映射 overview、production year、runtime、images、library id、media type。
- 读取详情 UserData，映射 resume position、played / play count 等基础状态；ticks 必须转换为 domain `Duration`。
- 对 series 读取 seasons / episodes。优先按协议确认路径实现；如阶段 4 只完成基础剧集列表，需要在本文完成记录中标明范围。
- 详情页继续以 `MediaRef` 作为唯一导航参数。

完成标准：

- 电影详情能展示基础信息并可点击播放入口。
- 剧集详情能展示基础信息与季/集列表；阶段 4 不要求完整复杂筛选。
- DTO 不出 `datasource/emby`。
- 详情的 resume / watched 基础状态来自 UserData 读取；UserData 写入仍不进入阶段 4。

### 4.7 PlaybackInfo

> v2.3：4.7 的实现边界限定为 Emby PlaybackInfo datasource 契约验证：确认真实 Emby item 可以返回可映射的 `DatasourcePlayback`，并用 fixture 覆盖 direct stream / transcode 响应。4.7 不验证 `DatasourcePlayback -> PlayerMedia` 转换、`PlayerCapabilities` 能力适配、真实播放器播放、播放 session、进度上报或 resume/watched 写入；这些分别归属阶段 5 播放业务层与阶段 6 真实播放器后端，并记录到 `docs/stage-follow-ups.md`。
>
> v2.4：4.7 已完成 PlaybackInfo datasource 契约实现。`datasource-api` 已为 `DatasourcePlayback` 增加 `playSessionId`，为 `DatasourcePlaybackSource` 增加 `mediaSourceId` 与 `requiredHttpHeaders`，原因见 ADR-0010 Stage 4.7 补充决策；`datasource/emby` 已实现 `POST /Items/{Id}/PlaybackInfo`，请求体只携带协议确认的 `Id` 与 `UserId`，不提前硬编码 `DeviceProfile` 或真实播放器能力；PlaybackInfo 响应映射覆盖 `MediaSources`、`DirectStreamUrl`、`TranscodingUrl`、相对 URL 基于 server baseUrl 解析、duration、video/audio/subtitle tracks、playSessionId、mediaSourceId 与 required headers；新增脱敏 `playbackinfo_directplay` / `playbackinfo_transcode` fixtures 与 mapper 测试。本次未新增固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。

目标：拿到 datasource 层播放信息，为阶段 5 播放业务层做准备。

任务：

- 实现 `playback(ref)`：调用 Emby PlaybackInfo 端点。
- 阶段 4 优先实现 `POST /Items/{Id}/PlaybackInfo`，DeviceProfile 的真实能力映射留给阶段 5/6；本阶段只能使用协议允许且有依据的最小请求体。
- 本阶段只验证 Emby PlaybackInfo 协议读取、错误映射、URL 处理与 `DatasourcePlayback` 契约是否足够承载阶段 5 的输入。
- 映射 `MediaSources`、`MediaStreams` 为 `DatasourcePlaybackSource`、video/audio/subtitle tracks。
- 优先使用 PlaybackInfo 返回的 stream URL 字段，不凭记忆手拼播放流地址。
- 如果 PlaybackInfo 返回相对 URL，在 datasource 内部基于 server baseUrl 转为可用 uri。
- 保留 playSessionId / mediaSourceId 等后续阶段必需信息的传递方式；如现有 `DatasourcePlayback` 无法表达，需要先做最小契约增量，并记录原因。
- 不把 `DatasourcePlayback` 转换为 `PlayerMedia`，不根据真实播放器能力选择播放源，不提前实现阶段 5/6 的 resolver、session 或真实播放器逻辑。

完成标准：

- 对真实 Emby item 可以获得 `DatasourcePlayback`。
- 可以通过测试 fixture 验证 direct stream 与 transcode 两类响应映射。
- 播放页仍使用 fake player；真实播放、音轨/字幕/清晰度选择效果、surface 生命周期、后端能力映射与播放进度回传不是阶段 4 验收条件。

### 4.8 Data / App Shell 装配

> v2.5：4.8 已完成 Data / App Shell 装配收口。`shared/data` 已同时保留 `dataFakeModule` 与 `dataRealServerModule`，fake 装配绑定 `FakeServerRepository` / `FakeMediaRepository`，真实装配绑定 `RealServerRepository` / `RealMediaRepository` 并通过 DI 消费 `MediaDatasource`、`SettingsStore` 与 `TokenStore`；`datasource/emby` 已公开 `embyDatasourceModule()`；`YanamixApp` 根据外部是否传入 datasource module 选择真实或 fake data module。Android mobile、Android TV 与 desktop 正式入口均依赖 `datasource:emby`，调用 `embyDatasourceModule()` 并传入 app-shell；Compose preview 继续调用默认 `YanamixApp()` 使用 fake data。验证 `./gradlew.bat :shared:data:allTests :shared:app-shell:build :app:android-mobile:assembleDebug :app:android-tv:assembleDebug :app:desktop:build --quiet --console=plain` 通过；边界搜索确认 `shared/app-shell`、`shared/feature`、`shared/domain`、`shared/video-player` 无 `datasource.emby` / `embyDatasourceModule` / Emby DTO / Ktor 泄漏，app 入口无 Emby endpoint、DTO、Ktor 或 header 业务调用。本次未新增业务层固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。

目标：正式 app 使用真实 Emby data，preview/dev/test 仍可使用 fake data。

任务：

- 在 `shared/data` 增加真实 data module，组合 `MediaDatasource`、platform storage、domain repositories。
- 在 `datasource/emby` 暴露 `embyDatasourceModule` 或等价 DI 工厂。
- 调整 `shared/app-shell` 的 data 装配边界，让 app 入口可以选择 fake / real data module，并把 concrete datasource module 作为参数传入。
- Android mobile、Android TV、desktop 正式入口依赖 `datasource:emby`，调用 `embyDatasourceModule()`，并把该 module 传给 `YanamixApp(...)` 或等价 app-shell composition API。
- Compose preview 保持 fake data，避免 preview 需要真实服务器。
- 不让 feature 直接调用 Koin 获取 datasource；feature 只接收 repository / use case。
- 不让 `shared/app-shell` import `me.paxton.yanamix.datasource.emby.*`；app-shell 只组合外部传入 module 与 shared/data module。

完成标准：

- 正式 app 默认进入真实 Emby 主链路。
- fake data 仍能用于 preview/dev/test。
- app-shell 不依赖 `datasource/emby` 的内部实现类，也不依赖 `embyDatasourceModule()`；公开装配函数由 app 入口调用并传入 app-shell。

### 4.9 Fixtures 与测试

> v2.6：4.9 已完成 Fixtures 与测试收口。`datasource/emby/src/commonTest/resources/fixtures/emby/` 已补齐脱敏 `system_info_public`、`auth_success`、`views`、`items_movies`、`search_movie`、`item_detail_movie`、`item_detail_series`、`seasons_series`、`episodes_series`、`playbackinfo_directplay`、`playbackinfo_transcode` JSON 与同名说明文件；说明文件记录 Emby 4.9.5.0、2026-06-01 与脱敏范围。新增 `EmbyFixtureMappingTest` 读取 fixture 验证 DTO decode、views/items/search/details/seasons/episodes/playbackinfo mapper、ticks 换算、UserData resume / watched、ProviderIds、image URL 与 direct/transcode PlaybackInfo 映射；`RealMediaRepositoryTest` 补充认证失效、网络失败、响应失败的 data repository 编排测试。验证 `./gradlew.bat :datasource:emby:allTests :shared:data:allTests --quiet --console=plain` 通过；fixture 脱敏搜索只命中占位 token 与说明文本。本次未新增业务层固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。
>
> v2.7：Stage 4 follow-ups 已完成，见 ADR-0011。desktop token / secure storage 已从本地 properties 文件改为系统级安全存储：Windows 使用 Credential Manager，Linux 使用 Secret Service `secret-tool`；不支持的平台或缺少系统能力时显式失败，不静默回退到文件存储。`NetworkMonitor` 已增加 `StateFlow<NetworkState>`，Android 使用系统网络回调更新，desktop 因 JDK 无跨 Windows/Linux 网络变更回调，使用 2 秒轮询刷新 diagnostics 状态；该固定间隔只影响 desktop Diagnostics 网络状态展示，不影响 Emby HTTP 超时、重试或业务链路。

> v2.8：已修复 desktop 登录保存时 Windows Credential Manager/JNA 后端因私有 Kotlin structure 类型不可反射访问导致的 `Server repository storage failure`。`RealServerRepository.login` 现在按 token -> server session -> last active 顺序持久化，并在后续写入失败时恢复先前 token/server/last active 状态；Server management 会展示 `ExternalFailure.cause` 中的底层存储错误，避免只显示泛化仓库错误。本次不新增文件存储 fallback，不改变 ADR-0011 的系统级安全存储目标。

目标：把真实协议响应沉淀为后续 mapper、播放 resolver、session 上报测试资产。

任务：

- 在 `datasource/emby/src/commonTest/resources/fixtures/emby/` 保存脱敏 fixture。
- 至少覆盖：`system_info_public`、`auth_success`、`views`、`items_movies`、`search_*`、`item_detail_movie`、`item_detail_series`、`playbackinfo_directplay`、`playbackinfo_transcode`。
- 每份 fixture 或同名 `.md` 记录 Emby 版本、抓取日期、脱敏说明。
- 为 DTO decode、mapper、ticks 换算、error mapping 写单元测试。
- 为 data repository 编排写基础测试，覆盖成功、认证失效、网络失败、响应失败。

完成标准：

- mapper 测试不依赖真实服务器即可运行。
- fixtures 不包含真实 token、密码、用户名、公网域名、内网 IP 或敏感路径。

## 5. 模块依赖方向

阶段 4 目标依赖方向与 `docs/01-initial-project-structure.md` 保持一致。ADR-0008 对 app-shell 组合层与 app 入口 DI-only datasource 选择边界作出约束。

```text
app/android-mobile, app/android-tv
  -> shared:app-shell
  -> shared:platform:android
  -> datasource:emby          # 仅 app 入口调用公开 DI module 工厂并传入 app-shell

app/desktop
  -> shared:app-shell
  -> shared:platform:desktop
  -> datasource:emby          # 仅 app 入口调用公开 DI module 工厂并传入 app-shell

shared:app-shell
  -> shared:data
  -> shared:feature:*
  -> shared:platform:api
  -> datasource:datasource-api

shared:data
  -> shared:domain
  -> shared:platform:api
  -> datasource:datasource-api

datasource:emby
  -> datasource:datasource-api
  -> shared:domain
  -> shared:platform:api
  -> Ktor / kotlinx.serialization
```

装配规则：

- app 入口负责调用 `embyDatasourceModule()` 并把 module 传入 app-shell。
- app-shell 负责组合 Koin modules，但不 import `datasource:emby`。
- shared:data 只消费 `datasource-api` 的 `MediaDatasource`，不依赖具体 datasource implementation。

禁止：

- `shared/feature:*` 依赖 `datasource/emby`、Ktor、Emby DTO 或平台实现。
- `shared/domain` 依赖 datasource、Ktor、serialization DTO、Compose、SQLDelight、MediaMP。
- `shared/video-player:*` 依赖 Emby datasource 或 Emby DTO。
- `shared/playback:*` 在阶段 4 直接读取 Emby DTO；阶段 5 只读取 datasource-api 的 `DatasourcePlayback`。
- Emby DTO 出现在 `shared/data`、`shared/domain`、`shared/feature`、`shared/app-shell`、`shared/playback` 或 `shared/video-player`。
- app 模块承载 Emby API 调用或业务状态；app 只做入口和 DI 选择。
- `shared/app-shell` 直接依赖 `datasource:emby` 或 import `me.paxton.yanamix.datasource.emby.*`。

## 6. 错误处理与保护逻辑规则

- 网络失败、HTTP 状态码异常、认证失败、权限不足、响应结构变化必须显式映射并暴露。
- 不允许 catch 后返回空列表冒充成功。
- 不允许登录失败后静默切回 fake data。
- 不允许因为响应较慢就用业务层固定超时直接失败。
- 不允许无依据截断搜索关键字、媒体标题、overview、错误信息或 fixture 内容。
- 若协议分页必须使用 `Limit`，该限制必须来自 Emby API 客观分页机制，并在代码注释与本文完成记录中说明触发条件、目的和影响范围。
- 真实 token、密码、认证 header 不得写入普通日志、UI 文案、fixture 或错误消息。

## 7. 后续事项纳入

来自 `docs/stage-follow-ups.md` 的 Stage 4 事项：

- 评估 desktop 端系统级安全存储接入。阶段 4 需要先判断真实 Emby token 存储是否必须升级平台契约；如果不在本阶段实施，必须在完成记录中说明原因和风险。
- 扩展 `NetworkMonitor` 对真实网络链路的诊断能力，并评估是否需要 Flow 动态网络状态契约。阶段 4 有真实 HTTP 调用方，应在 diagnostics 或 data error mapping 中至少保留可排查的网络状态信息。

处理原则：

- 若只是诊断展示和错误映射增强，属于阶段 4 小变更，可直接记录到本文 Revision History。
- 若需要修改 `shared/platform/api` 契约，属于中变更，需同步更新相关 ADR 或补充架构文档。
- 若会改变阶段 4 目标或推翻阶段 3 平台边界，先创建 Stage Change Proposal，不直接实现。

## 8. 建议提交拆分

建议分 8 个提交完成：

1. `docs`: 核对 Emby 协议来源与阶段 4 S4 端点清单。
2. `build`: 注册 Ktor / serialization 依赖并接入 datasource/emby。
3. `emby-http`: 建立 Emby HTTP client、headers、error mapping 与基础测试。
4. `emby-auth`: 实现连接测试、登录、session restore、logout。
5. `data-server`: 接入真实 ServerRepository 与 session 持久化。
6. `emby-library-search`: 实现 libraries / browse / search 及 UI 接线。
7. `emby-details`: 实现详情、ProviderIds、图片、季/集映射。
8. `emby-playbackinfo`: 实现 PlaybackInfo、fixtures、mapper 测试与阶段 4 验证记录。

## 9. 验证计划

### 9.1 构建验证

```powershell
.\gradlew.bat :datasource:emby:build
.\gradlew.bat :shared:data:build
.\gradlew.bat :shared:app-shell:build
.\gradlew.bat :app:android-mobile:assembleDebug
.\gradlew.bat :app:android-tv:assembleDebug
.\gradlew.bat :app:desktop:build
.\gradlew.bat build
```

### 9.2 单元测试

```powershell
.\gradlew.bat :datasource:emby:allTests
.\gradlew.bat :shared:data:allTests
```

重点覆盖：

- Emby auth DTO decode。
- System info / views / items / details / playbackinfo DTO decode。
- ticks 与 `Duration` 换算。
- UserData 的 `PlaybackPositionTicks`、`Played`、`PlayCount` 到 domain watched / resume 状态映射。
- `ProviderIds` 到 `ExternalIdSource` 映射。
- image URL 生成。
- `DatasourceError` 映射。
- repository 成功与失败分支。

### 9.3 运行冒烟

- Android mobile：添加真实 Emby server -> 测试连接 -> 登录 -> 进入 Library -> 打开详情 -> 获取播放信息。
- Desktop：同一主链路至少跑通一次。
- Android TV：至少验证可启动并进入同一 app-shell；真实登录可暂不作为 TV 体验验收，但不能因阶段 4 接线导致启动失败。
- 重启 app 后，服务器列表、last server、登录状态应按设计恢复。

### 9.4 依赖边界检查

```powershell
Select-String -Path shared\feature\**\*.kt,shared\ui\**\*.kt,shared\domain\**\*.kt -Pattern "datasource\.emby|io\.ktor|Emby"
Select-String -Path shared\**\*.kt -Pattern "me\.paxton\.yanamix\.datasource\.emby\.dto|Emby.*Dto|org\.openani\.mediamp|app\.cash\.sqldelight"
Select-String -Path app\**\*.kt -Pattern "Users/AuthenticateByName|PlaybackInfo|X-Emby|Emby.*Dto"
Select-String -Path shared\app-shell\**\*.kt -Pattern "datasource\.emby|embyDatasourceModule"
Select-String -Path datasource\emby\src\**\*.kt -Pattern "println\(|password|AccessToken|X-Emby-Token"
Select-String -Path datasource\emby\src\**\*.kt,shared\data\src\**\*.kt -Pattern "timeout|Timeout|retry|Retry|truncate|Truncate|fallback|Fallback|catch\s*\("
```

检查原则：命中不等于失败；逐一确认是否符合边界、是否有明确依据、是否显式暴露错误。

## 10. 阶段完成标准

- 可以登录真实 Emby 服务器。
- 可以保存并恢复服务器、当前用户、auth session 和 last active server。
- 可以浏览媒体库、搜索、打开详情。
- 可以在列表、搜索和详情中读取 Emby UserData，并映射出 domain 的 resume / watched 基础状态。
- 电影和剧集详情基础信息可用，剧集至少有季/集基础展示。
- 可以获取 datasource 层的 `DatasourcePlayback`。
- Emby DTO 仅存在于 `datasource/emby` 内部，不泄漏到上层。
- `shared/feature:*` 不依赖 Emby datasource、Ktor 或平台实现。
- app 模块仍只负责入口和 DI 装配，不承载 Emby API 调用。
- 真实播放器、播放 session 上报、下载、SQLDelight、跨 server 聚合搜索均未进入阶段 4。
- fixtures 已脱敏，mapper 与错误映射有基础测试。
- 未新增无依据固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。
- `./gradlew.bat build` 通过，或仅存在与阶段 4 无关且已记录的既有问题。

## 11. 进入阶段 5 前检查清单

进入「播放业务层」前，确认：

- [x] Emby 协议 S4 端点已在 `docs/protocols/01-emby.md` 核对并记录来源。
- [x] `datasource/emby` 已实现真实 HTTP 基础设施。
- [x] `datasource/emby` 已实现连接测试、登录、session restore、logout。
- [x] `shared/data` 已接入真实 Emby repository 编排。
- [x] 正式 app 入口默认使用真实 Emby data module。
- [x] fake data module 仍可用于 preview/dev/test。
- [x] app 入口调用 `embyDatasourceModule()` 并传入 app-shell；app-shell 没有直接依赖 `datasource:emby`。
- [x] 可以登录真实 Emby 服务器。
- [x] 可以浏览媒体库、搜索、打开详情。
- [x] 列表、搜索和详情已读取 UserData 并映射 resume / watched 基础状态。
- [x] 可以获取 `DatasourcePlayback`。
- [x] fixture 已脱敏并纳入 mapper 测试。
- [x] feature、domain、video-player、playback 没有 Emby DTO / Ktor 泄漏。
- [x] Stage 4 follow-ups 已处理或记录延期原因。
- [x] 保护逻辑清单已人工过一遍。
- [x] `./gradlew.bat build` 通过。

## 12. Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-05-30 | v1.0 | 创建阶段 4 Emby 最小主链路开发计划 | 阶段 3 已收口，进入真实 Emby 数据链路前需要明确目标、边界、顺序与验收标准 |
| 2026-05-31 | v1.1 | 对齐 DI 装配边界并补充 UserData 读取范围，见 ADR-0008、ADR-0009 | 消除计划与 `docs/01-initial-project-structure.md` 的依赖图冲突，明确 S4 读取 UserData、S5 写入同步的阶段归属 |
| 2026-05-31 | v1.2 | 完成 4.1 协议参考与前置清理记录 | 固定 Emby SDK 本地参考路径，并把 S4 端点、参数和字段核对结果沉淀到 `docs/protocols/01-emby.md` |
| 2026-05-31 | v1.3 | 完成 4.2 Emby HTTP 基础设施任务留痕 | 记录 Ktor / kotlinx.serialization 依赖、Emby HTTP client、认证 header、endpoint、错误映射、基础 DTO 与测试验证已落地，补齐阶段计划可追溯性 |
| 2026-05-31 | v1.4 | 完成 4.3 连接测试、登录与 session 持久化任务留痕 | 记录 Emby auth、真实 ServerRepository、token/session/last active server 持久化、Server management 接线与验证结果已落地 |
| 2026-05-31 | v1.5 | 完成 4.4 媒体库与首页基础分组，并补充媒体读取显式 session 契约，见 ADR-0010 | Emby 媒体读取需要 userId/token；同时记录 Library 真实数据接线、UserData 读取映射、retry 修复与验证结果 |
| 2026-05-31 | v1.6 | 修复 4.4 fake / real `MediaRepository` DI 绑定反转 | 真实 Emby 登录后 Library 应走 `RealMediaRepository`，fake/dev/test 链路应继续使用 `FakeMediaRepository` |
| 2026-05-31 | v1.7 | 修复 Library 顶层页面切换返回时重复请求媒体库数据 | `LibraryStateHolder` 生命周期提升到 app-shell，按 active server 复用已加载 state，保留 retry 与切换 server 重新加载行为 |
| 2026-05-31 | v1.8 | 完成 4.5 当前 server 真实搜索入口 | 接入 Emby Items 搜索、data repository 编排、Search state holder/UI 与 app-shell 详情跳转 |
| 2026-06-01 | v1.9 | 修复 Android 添加服务器联网权限缺失 | Android mobile / TV 的 Emby 连接测试与登录需要 `INTERNET` 权限；补齐 manifest 权限并验证相关 manifest 与 server-management/data/emby 构建通过 |
| 2026-06-01 | v2.0 | 补充 4.6 详情 UserData 的 domain 契约，见 ADR-0010 | 详情读取需要表达 Emby UserData 的 resume / watched 语义，`MediaDetail` 需与 `MediaItem` 使用同一通用状态模型 |
| 2026-06-01 | v2.1 | 完成 4.6 详情、季与集真实读取与展示 | 接入 Emby 单条详情、series seasons/episodes、data repository 编排、Details retry/UI 与 mapper 测试 |
| 2026-06-01 | v2.2 | 修复 Library 分类预览数量与根条目范围、Search 结果范围与状态保留、Details 季/集类型过滤和季集数补齐 | 根据本次产品反馈收敛 Stage 4 真实主链路体验；15 条预览上限与 Movie/Series 根条目范围有明确需求依据，搜索和详情修复不改变模块边界或阶段目标 |
| 2026-06-01 | v2.3 | 在 4.7 任务与完成标准中补充 PlaybackInfo 实现边界限制 | 当前尚未实现阶段 5 播放业务层与阶段 6 真实播放器后端，4.7 只能验证 datasource PlaybackInfo 契约，不能验证真实播放或播放器设计完整正确性；后续阶段边界提醒记录到 `docs/stage-follow-ups.md` |
| 2026-06-01 | v2.4 | 完成 4.7 PlaybackInfo datasource 契约实现，并补充 `DatasourcePlayback` 最小字段增量 | Emby PlaybackInfo 返回的 `PlaySessionId`、`MediaSourceInfo.Id` 与 `RequiredHttpHeaders` 是后续 resolver/session/真实播放器所需输入，需在 datasource-api 通用契约中保留且避免 Emby DTO 泄漏 |
| 2026-06-01 | v2.5 | 完成 4.8 Data / App Shell 装配收口 | 正式 app 入口已选择真实 Emby datasource module 并传入 app-shell，preview/dev/test 仍保留 fake data；同步记录构建验证与依赖边界检查结果 |
| 2026-06-01 | v2.6 | 完成 4.9 Fixtures 与测试收口 | 补齐阶段 4 所需脱敏 fixture 与说明文件，新增 fixture mapper 测试和 data repository 错误编排测试，并记录验证与脱敏检查结果 |
| 2026-06-01 | v2.7 | 完成 Stage 4 平台安全存储与网络诊断补充，见 ADR-0011 | desktop token/secure storage 需要系统级安全存储；真实 Emby 网络链路需要 Diagnostics 可观察网络状态变化 |
| 2026-06-02 | v2.8 | 修复 desktop 登录保存失败的系统安全存储回归，并增强登录持久化补偿与错误展示 | Windows Credential Manager JNA 私有 structure 可见性导致 token 保存失败；Repository 需要避免半成功状态并暴露底层错误 |
