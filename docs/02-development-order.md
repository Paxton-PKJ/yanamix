# Yanamix 开发顺序规划

本文基于 `docs/01-initial-project-structure.md` 制定实施顺序。目标不是重复模块边界，而是明确先做什么、后做什么、每一阶段完成到什么程度才进入下一阶段。

当前仓库仍处于模板工程形态：`settings.gradle.kts` 只 include `:androidApp`、`:desktopApp`、`:shared`。因此第一步不是直接开发业务功能，而是先把构建结构迁移到规划中的模块边界。

## 总体原则

- 先稳定构建系统和模块边界，再填充业务实现。
- 先做接口和假实现，再接真实 Emby、真实播放器后端。
- 先打通一条最小主链路，再横向扩展功能。
- 手机、平板、TV、桌面共用 feature 和 UI 逻辑，差异推迟到 app 入口、adaptive 策略和输入模型中处理。
- Jellyfin、WebDAV、TMDB 刮削、完整下载体系都不进入初始主链路。

## 阶段 0：构建骨架与模块迁移

目标：让项目结构从模板工程迁移到规划中的 Gradle 多模块形态，并保证空实现可以稳定编译。

开发顺序：

1. 建立 `build-logic` included build。
2. 注册 version catalog 中的基础插件与依赖版本。
3. 创建规划中的目录树和空模块。
4. 将现有 `androidApp`、`desktopApp`、`shared` 内容迁移到 `app/android-mobile`、`app/desktop`、`shared/app-shell` 或对应 UI 模块。
5. 调整 `settings.gradle.kts` include 列表，初期只 include Emby，不 include Jellyfin/WebDAV。
6. 建立基础 convention plugins：KMP library、Compose MPP、Android application、Android library、desktop JVM、serialization、quality。

完成标准：

- `./gradlew projects` 能看到规划中的初始模块。
- `./gradlew build` 至少能通过空模块或最小实现。
- 业务模块没有硬编码依赖版本。
- app 模块只负责启动入口，不继续承载共享 UI/业务代码。

## 阶段 1：核心契约层

目标：先固定上层依赖的稳定接口，避免后续 Emby、播放器、UI 互相牵连。

开发顺序：

1. `shared/domain`
   - 定义媒体、服务器、用户、播放历史、下载任务等最小 domain model。
   - 定义 repository/use case 接口，不引入 Ktor、SQLDelight、Compose 或具体播放器后端。
2. `datasource/datasource-api`
   - 定义 `MediaDatasource`、认证会话、媒体查询、详情、播放信息、进度上报等接口。
   - 定义 `DatasourceCapabilities`。
   - 类型边界：浏览/搜索/详情返回 domain model、查询入参复用 domain 查询类型；只有播放协商结果、认证会话、能力、进度上报用 datasource-api 自有类型。具体 DTO 在 `datasource/*` 实现内部消化。
3. `shared/platform/api`
   - 定义 token store、secure storage、network monitor、file system、logger、crash reporter noop 等接口。
4. `shared/video-player/video-player-api`
   - 定义 `MediaPlayer`、`PlayerMedia`、`PlayerState`、`PlayerEvent`、`PlayerCapabilities`、`PlayerSurface`。

完成标准：

- domain、datasource-api、platform-api、video-player-api 都能独立编译。
- API 层没有具体后端、具体平台、具体协议 DTO。
- 禁止依赖方向可以通过人工检查或初版 detekt rule 验证。

## 阶段 2：基础 UI、App Shell 与假数据闭环

目标：用假数据打通应用壳、导航和基础页面，为后续真实数据接入提供可运行界面。

开发顺序：

1. `shared/ui/foundation`
   - 建立主题、颜色、排版、基础控件、加载/错误/空状态组件。
2. `shared/ui/adaptive`
   - 建立 `LayoutProfile`、`InputProfile`、窗口尺寸和输入策略基础模型。
3. `shared/video-player/video-player-backend-fake`
   - 实现 commonMain 假播放器，用于页面联调和测试。
4. `shared/video-player/video-player-ui`
   - 建立播放控制层 UI，先接 fake player。
5. `shared/app-shell`
   - 建立启动判定（Splash → 有/无 Server 分流）、根导航、登录态切换、主题注入、feature route 组合。
6. 最小 feature 页面（导航结构见 `docs\architecture\01-navigation-map.md`）
   - `server-management`（登录为本页弹窗，无独立 auth）
   - `library`（兼首页，无独立 home）
   - `search`（阶段二预留）
   - `details`
   - `player`
   - `settings`
   - `diagnostics`
   - 注：`Splash` 启动页归 app-shell；导航栏顶层为 server-management / library / search / settings。

完成标准：

- Android mobile 和 desktop 能启动同一个 app-shell。
- 不连接真实服务器也能通过假数据从媒体库进入详情，再进入播放页。
- 播放页使用 fake player，具备播放、暂停、进度推进、错误态展示。

## 阶段 3：平台能力实现

目标：让 app 入口和共享业务可以使用真实平台能力，但平台 API 不泄漏到 feature。

范围校准：阶段 3 只实现当前 `shared/platform/api` 已有契约的真实平台能力，不为尚无调用方的能力提前扩 API。系统代理推迟到阶段 4，由真实 Emby HTTP 网络链路触发；通知推迟到阶段 7，由下载、离线与后台执行触发。`CrashReporter` 因已有契约，阶段 3 继续使用 noop 实现。

开发顺序：

1. `shared/app-shell`
   - 抽出平台 DI 替换点，让 app 入口传入 Android / desktop 平台实现；保留 fake 平台装配用于 preview / dev。
2. `shared/platform/android`
   - Android storage、network monitor、file path、secure storage、logger、noop crash reporter 基础实现。
3. `app/android-mobile`
   - Activity、manifest、权限、window profile 注入，并接入 Android 平台实现。
4. `shared/platform/desktop`
   - Desktop file path、基础 secure storage 或加密文件、settings/token 持久化、logger、noop crash reporter 实现。
5. `app/desktop`
   - Compose Desktop window、desktop profile 注入，并接入 desktop 平台实现；菜单栏/托盘只预留入口，不实现完整通知或托盘系统。
6. `app/android-tv`
   - 先建入口和 manifest，接入 Android 平台实现；TV 焦点/遥控器体验可在阶段 8 深化。

完成标准：

- app 模块仍然只做入口和平台注入。
- feature 不直接读取 Android `Context` 或 desktop window API。
- mobile 和 desktop 的 token/settings 能持久化。
- 系统代理未在阶段 3 提前扩契约，留到阶段 4 Emby HTTP 接入。
- 通知未在阶段 3 提前扩契约，留到阶段 7 下载、离线与后台执行。

## 阶段 4：Emby 最小主链路

目标：接入 Emby，先完成“登录 - 媒体库 - 详情 - 播放信息”的最小真实链路。

开发顺序：

1. `datasource/emby` HTTP 基础设施
   - Ktor client、认证 header、错误模型、基础 DTO、mapper。
2. Server management
   - 手动添加服务器、连接测试、登录、保存 token。
3. Library/search/details
   - 媒体库首页基础分组。
   - 搜索。
   - 详情页基础信息与剧集列表。
4. PlaybackInfo
   - 获取 Emby 播放源、音轨、字幕、容器/编码信息。
   - DTO 只在 datasource 内部存在。

完成标准：

- 可以登录真实 Emby 服务器。
- 可以浏览媒体库、搜索、打开详情。
- 可以拿到 datasource 层的播放信息，但还不要求真实播放器播放成功。

## 阶段 5：播放业务层

目标：把 Emby 播放信息转换为 Yanamix 自己的 `PlayerMedia`，并建立播放会话与进度回传边界。

开发顺序：

1. `shared/playback/playback-resolver`
   - 根据 `DatasourcePlayback`、用户偏好、`PlayerCapabilities` 生成 `PlayerMedia`。
2. `shared/playback/playback-session`
   - 播放 session 生命周期。
   - 播放进度节流上报。
   - resume/watched 同步策略。
3. `shared/playback/playback-testing`
   - resolver fixtures。
   - reporter stub。
   - fake player 工厂。
4. `shared/data`
   - 编排 datasource、resolver、session、platform storage。
   - 向 feature 暴露 `PlaybackUseCase` 等稳定 facade。

完成标准：

- `feature/player` 不直接依赖 datasource、resolver、session 或具体播放器后端。
- 可以用 fake player 完成真实 Emby item 的播放准备流程。
- progress/reporting 有可测试的 stub 和基础单元测试。

## 阶段 6：真实播放器后端

目标：接入 mpv 作为跨平台真实后端基线，构建 `video-player-backend-mpv` 统一 Android 与 Windows 的 mpv 调用接口，并验证播放页能播放真实 Emby 直链或转码地址。Windows 额外提供并行的 `video-player-backend-mediamp` Render API 路径；应用设置可在 Windows 的 MediaMP 与 mpv 之间切换，MediaMP 只使用主窗口 Compose 画布，不改变 mpv 的 `--wid` child-window 路径。Windows mpv 使用 `Paxton-PKJ/libmpv` 自构建 LGPL Windows x86_64 产物；Android 使用 `Paxton-PKJ/libmpv` 自构建 LGPL `gpu-next` 产物（当前附件：`libmpv-lgpl-android-arm64-v8a.zip`、`libmpv-lgpl-android-armeabi-v7a.zip`）；Linux 当前阶段暂不提供 native runtime，也不做真实播放测试。

开发顺序：

1. libmpv 原生接入 spike
   - Android 真机和 Windows / Linux 任一 desktop 先验证 libmpv 初始化、首帧渲染、Emby direct、HLS transcode 与 headers。
   - 记录 Compose Desktop 渲染嵌入路径、event/render 线程模型、native dependency 来源、license 影响和 HLS/transcode seek 行为。
   - spike 结论作为 `video-player-api` capability / surface / event 契约定型依据；spike 必须给出 go/no-go 结论，spike 代码默认废弃，生产 backend 基于定型后的公共契约重写。
2. `shared/video-player/video-player-backend-mpv`
   - 实现 `MediaPlayer`。
   - 封装 Android、Windows 的 mpv / libmpv 接入差异，并为 Linux 保留后续 native runtime 与 surface binding 决策记录。
   - 映射 mpv 能力到 `PlayerCapabilities`，并为 Emby `DeviceProfile` 提供后端能力输入。
   - 处理 surface、render thread、event loop、生命周期、错误事件、headers、HLS、轨道切换、seek、pause 与 buffering 事件。
3. DI 后端选择
   - debug/test 可选 fake backend。
   - 默认使用 mpv backend。
4. 播放页联调
   - 播放、暂停、seek、音轨/字幕/清晰度选择。
   - direct / direct stream / transcode URL 与 `requiredHttpHeaders` 真正进入 mpv 播放请求。
   - HLS/transcode seek、外挂字幕 header、PGS subtitle delivery、宽音频 decode 与转码释放顺序按 Stage 6 plan 验证。
   - 返回详情页或退出时正确结束 session。

完成标准：

- 除 `video-player-backend-mpv` 外，没有任何模块直接依赖 mpv / libmpv / mpv IPC / 平台 mpv binding。
- libmpv spike 已完成并用于校准公共 surface / capability / event 契约；若 spike 非 Go，已按 Stage 6 plan 分支处理。
- Android mobile、Windows desktop 都通过同一 Yanamix `MediaPlayer` 接口创建和控制 mpv 后端；Linux 当前阶段不提供不测试，后续恢复需补 native runtime sourcing、surface binding 和真实播放验证记录。
- license 与 native packaging 决策明确；未完成时不能视为 Stage 6 可发布完成。
- 播放退出后 resume position 能回传到 Emby 或本地测试 reporter。

## 阶段 7：缓存、离线与下载

目标：在主链路稳定后补齐本地数据、下载和离线体验。

开发顺序：

1. SQLDelight schema 与 repository 实现。
2. 设置、服务器、用户偏好、播放历史本地缓存。
3. 下载任务模型与 `OfflineRepository`。
4. Emby 下载能力接入。
5. `feature/downloads` 完整化。
6. 离线详情、离线播放、下载状态提示。

完成标准：

- 断网后仍能看到已缓存的基础信息和下载任务。
- 下载任务可暂停、恢复、失败重试。
- 已下载媒体可以通过同一 `feature/player` 播放，不绕过播放业务层。

## 阶段 8：多端体验完善

目标：在主功能可用后优化不同设备形态，而不是提前分叉代码。

开发顺序：

1. Tablet layout policy。
2. Desktop keyboard、菜单栏、窗口状态恢复。
3. Android TV D-pad 焦点、遥控器操作、TV 首页布局。
4. 播放页 touch/keyboard/remote 控制差异。
5. accessibility、国际化、错误诊断信息。

完成标准：

- feature 目录没有按 phone/tablet/tv/desktop 分叉。
- UI 差异集中在 adaptive 策略、app 入口和局部 layout policy。
- TV 可以用遥控器完成登录后的核心浏览和播放流程。

## 阶段 9：质量门禁与发布准备

目标：把早期人工约束转为自动化检查，并形成可发布构建。

开发顺序：

1. detekt/ktlint 全模块启用。
2. 禁止依赖扫描：
   - mpv / libmpv / mpv IPC / 平台 mpv binding 只允许出现在 `video-player-backend-mpv`。
   - feature 不允许依赖 datasource implementation。
   - video-player-api/ui 不允许依赖 backend。
   - domain 不允许依赖 data、feature、Compose、Ktor、SQLDelight。
3. 单元测试：
   - mapper。
   - playback resolver。
   - playback session reporting。
   - repository 编排。
4. UI smoke test 或 screenshot test。
5. Android、desktop 打包任务。
6. CI workflow。

完成标准：

- CI 能执行 build、lint、test。
- 依赖方向错误会在 CI 中失败。
- mobile 和 desktop 能产出可安装/可运行包。

## 阶段 10：后续 datasource 扩展

目标：在 Emby 主链路稳定后再扩展协议，不影响上层 feature 和播放器。

开发顺序：

1. Jellyfin
   - 复用 Emby 阶段的 HTTP、mapper、playback policy 经验。
   - 差异通过 `DatasourceCapabilities` 和 datasource policy 处理。
2. WebDAV
   - 文件协议接入。
   - 路径约定解析。
   - TMDB 刮削。
   - 本地 DB 作为媒体库。
   - watched/resume 使用 local history reporter。
3. 其他 datasource
   - 只通过 `datasource-api` 暴露，不改 feature 和 player。

完成标准：

- UI 层没有 `if (emby)`、`if (jellyfin)`、`if (webdav)`。
- 新 datasource 不要求修改 `video-player-api`、`video-player-ui`、`feature/player`。

## 推荐第一批任务拆分

第一批任务应控制在“结构迁移 + 空模块可编译”，不要同时引入真实业务。

1. 新建 `build-logic` 和 convention plugins。
2. 调整 `settings.gradle.kts` 到规划模块列表。
3. 创建所有初期 include 的模块目录和最小 `build.gradle.kts`。
4. 迁移模板 app/shared 代码到 `app/android-mobile`、`app/desktop`、`shared/app-shell`。
5. 创建 `domain`、`platform-api`、`datasource-api`、`video-player-api` 的最小接口占位。
6. 跑通 `./gradlew build`。

第一批完成后，再开始阶段 1 的真实 API 设计和阶段 2 的假数据 UI 闭环。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-09 | v1.1 | 阶段 6 默认真实播放器后端从 MediaMP 改为 mpv，并同步阶段 9 依赖扫描约束 | 阶段六已决定通过 `video-player-backend-mpv` 统一 Android、Windows、Linux 三端 mpv 调用；见 ADR-0014、ADR-0015 与 `docs/stages/stage-6-mpv-player-backend-plan.md` |
| 2026-06-09 | v1.2 | 将 Stage 6 libmpv 原生接入 spike 前置到契约定型前，并补充线程、HLS seek、license 与 native packaging gate | 见 ADR-0016；libmpv 渲染嵌入和平台分发风险需要先验证，否则公共 surface / event / capability 契约容易返工 |
| 2026-06-09 | v1.3 | 补充 Stage 6 spike go/no-go 与 spike 代码处置要求 | 见 ADR-0016；spike 需要能触发转向，且一次性探路代码不得直接演化为生产 backend |
| 2026-06-10 | v1.4 | 已废弃 / Superseded：调整 Stage 6 native 产物与平台范围为 desktop render API 方向 | 见 ADR-0018 旧版；该 render API 决策已被 2026-06-11 Stage 6.1 重新验证取代 |
| 2026-06-11 | v1.5 | 调整 Stage 6 native 产物与平台范围：Windows 与 Android 均使用 `Paxton-PKJ/libmpv` 自构建 LGPL 产物，Windows 使用 `--wid`，Linux 当前阶段暂不提供不测试 | 见 ADR-0017、ADR-0018 与 Stage 6.1 spike report；Android `Paxton-PKJ/libmpv` 可渲染 PGS 且提供 `gpu-next`，当前 Windows/Android `gpu-next` 结论以 `Paxton-PKJ/libmpv` 自构建 LGPL 产物为准 |
| 2026-07-21 | v1.6 | 新增 Windows MediaMP Render API 并存路径，保留 mpv 基线与切换入口 | 见 `docs/stages/changes/stage-6-windows-mediamp-backend-coexistence.md` 与 `docs/initial-changes/2026-07-21-video-player-backend-mediamp.md`；MediaMP 仅接入 Windows 主窗口 Compose 画布，mpv `--wid` 路径保持独立 |
