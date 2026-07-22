# Yanamix 初始项目结构规划

本文为 Yanamix 的 Kotlin Multiplatform + Compose Multiplatform 初始结构规划。**目标**：定义模块/包边界、依赖方向、命名约定，即"项目分几个包、谁能依赖谁、谁绝不能依赖谁"。

凡涉及 API 字段、数据类设计、UI 实现、播放管线内部机制、协议适配细节、实现顺序，均不在本文范围，请见 `docs/architecture/`、`docs/adr/`、`docs/atages/` 下的对应专题文档。

目标平台：Windows、Linux、Android 手机、Android 平板、Android TV。优先支持 Emby；Jellyfin、WebDAV 等文件挂载协议作为后续扩展，在 Emby 主链路稳定后再实现。

核心结构结论：

- `app` 只作为平台应用入口，不承载业务分层。
- `shared` 单独放在根目录，作为 Yanamix 的 KMP 主体。
- `shared` 内以 `domain / data / platform` 为骨架；UI、feature 各自分组到 `shared/ui/` 与 `shared/feature/`；播放业务与播放器分别独立成层 `shared/playback/` 与 `shared/video-player/`。
- 播放相关结构借鉴 Animeko 的集中式播放器模块思路，但不直接围绕 mpv、MediaMP 或任何具体播放器后端组织业务。
- Yanamix 自己定义 `MediaPlayer` / `PlayerMedia` / `PlayerCapabilities` 等稳定接口；mpv 仍是跨平台真实后端基线，Windows 桌面按 v1.6 可选/默认使用 MediaMP，MediaMP 与 mpv 并存且经应用设置切换。
- 播放 URL 解析、播放会话、进度上报、resume/watched 同步拆入 `shared/playback`，不放入具体播放器后端。
- UI 不按 phone/tablet/tv/desktop 平台拆；按功能模块拆，运行时由 `shared/ui/adaptive` 提供的窗口/输入策略选择布局

## 设计假设

- 项目名：`Yanamix`。
- 根包名：`me.paxton.yanamix`。
- Android `applicationId`：`me.paxton.yanamix`。
- 模块包名采用 `me.paxton.yanamix.<层>.<模块>` 形式，例如 `me.paxton.yanamix.feature.home`、`me.paxton.yanamix.videoplayer.api`、`me.paxton.yanamix.datasource.emby`。
- 构建系统：Gradle 9 + Kotlin DSL，即 `settings.gradle.kts`、`build.gradle.kts`、`libs.versions.toml`。
- UI：Compose Multiplatform。
- 播放器后端：默认 `video-player-backend-mpv`（基于 mpv / libmpv）；`video-player-api` 不依赖任何具体后端，后期可平行加入 `video-player-backend-vlc`、`video-player-backend-media3`、`video-player-backend-mediamp` 等实现而不改 feature 层。
- Desktop：优先使用 JVM desktop target 覆盖 Windows/Linux，即 `jvm("desktop")`。
- Android：手机和平板共用 `app/android-mobile`；Android TV 独立 `app/android-tv`，便于 manifest、TV launcher、焦点/遥控器交互、商店发布策略分离。
- Jellyfin：初期不支持，待 Emby 主链路、播放、缓存、下载等功能完善后再开发，作为 `datasource:jellyfin` 接入。
- WebDAV 等文件挂载协议：最后阶段实现，作为 Yanamix 自构的虚拟媒体源，通过 `datasource:webdav` 等模块以 `MediaDatasource` 接口对外。初期 `settings.gradle.kts` 不 include。

需要人工确认：Gradle、Kotlin、Compose Multiplatform、Android Gradle Plugin、mpv / libmpv、Ktor、Koin、SQLDelight、Coil 的具体版本矩阵。

## 技术选型

固定下来的运行时依赖，便于 build-logic 和 version catalog 直接落地：

- DI：Koin（多平台、无注解、启动快），不引入 KSP-based 方案。
- HTTP：Ktor client（与 KMP 一等公民）。
- JSON：kotlinx.serialization。
- 协程/响应式：kotlinx.coroutines + Flow，不引入 RxJava/RxKotlin。
- 持久化：
  - 结构化数据用 SQLDelight（KMP 友好，编译期校验）。
  - 键值/设置用 multiplatform-settings 或 androidx.datastore（Android）+ 文件实现（desktop）。
- 图片：Coil 3(KMP）。
- 日志：Kermit（多平台 facade，可在 desktop/Android 接不同后端）。
- 崩溃上报：暂不接入，留 `shared/platform/api` 中的 `CrashReporter` 接口为 noop 实现。
- 国际化：Compose Multiplatform Resources（`composeResources/`）。
- 静态检查：detekt + ktlint，通过 `yanamix.quality` convention 启用。
- TMDB：仅在非 Emby/Jellyfin 源（WebDAV 等自构源）的 datasource 内部使用，不出 datasource 边界。

每个依赖只在 `gradle/libs.versions.toml` 注册一次，禁止散落到各模块 `build.gradle.kts`。

## Gradle 9 结构原则

- 根目录保留 `settings.gradle.kts`，所有子项目必须显式 `include(...)`。
- 从 Gradle 9 起，被 include 的项目目录缺失或不可写会导致构建失败；目录树和 `settings.gradle.kts` 要同步维护。
- 使用 `build-logic` included build 承载 convention plugins，避免在根 `build.gradle.kts` 中堆叠 `subprojects {}`。
- 使用 `gradle/libs.versions.toml` 管理版本，app/module build files 只声明依赖别名。
- 顶层目录应控制数量，避免根目录被大量业务模块污染。

## 推荐根目录

```text
Yanamix/
├── app/
├── shared/
├── datasource/
├── build-logic/
├── docs/
├── gradle/
├── tools/
├── .github/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── README.md
├── LICENSE
└── CONTRIBUTING.md
```

根目录分工：

- `app`：只放平台入口。Android Activity、Desktop window、manifest、平台权限、平台初始化。
- `shared`：KMP 主体。业务模型、数据编排、平台抽象、UI、feature、playback、播放器聚合模块。
- `datasource`：外部媒体源接入。初期只实现 Emby；Jellyfin 和 WebDAV 等文件挂载协议后期再启用。
- `build-logic`：Gradle convention plugins。
- `docs`：架构说明、协议笔记、ADR、roadmap。
- `tools`：脚本、样例配置、本地开发工具。

## 推荐目录树

```text
Yanamix/
├── app/
│   ├── android-mobile/
│   ├── android-tv/
│   └── desktop/
├── shared/
│   ├── app-shell/
│   ├── domain/
│   ├── data/
│   ├── platform/
│   │   ├── api/
│   │   ├── android/
│   │   └── desktop/
│   ├── ui/
│   │   ├── foundation/
│   │   ├── adaptive/
│   │   └── mediaselect/
│   ├── feature/
│   │   ├── auth/
│   │   ├── server-management/
│   │   ├── home/
│   │   ├── library/
│   │   ├── search/
│   │   ├── details/
│   │   ├── player/
│   │   ├── downloads/
│   │   ├── settings/
│   │   └── diagnostics/
│   ├── playback/
│   │   ├── playback-resolver/
│   │   ├── playback-session/
│   │   └── playback-testing/
│   ├── danmaku/
│   │   ├── danmaku-api/                # 模型+抽象：Danmaku/DanmakuProvider/DanmakuSession/
│   │   │                               # DanmakuMatcher/DanmakuConfig/DanmakuRichText。禁 HTTP/Compose/具体源
│   │   ├── danmaku-ui/                 # 纯 Compose 渲染：DanmakuHost + DanmakuHostState + 轨道
│   │   ├── danmaku-source-dandanplay/  # 弹弹play 官方 provider（Ktor+签名，固定 baseUrl）
│   │   ├── danmaku-source-dandanplay-compatible/  # 兼容弹弹play协议的自部署源 provider
│   │   │                               # （无需签名、baseUrl 可配，如 danmu_api）
│   │   └── danmaku-testing/            # fake provider、fixtures
│   └── video-player/
│       ├── video-player-api/
│       ├── video-player-ui/
│       ├── video-player-backend-mpv/
│       ├── video-player-backend-mediamp/   # v1.6：MediaMP mpv Render API 后端（Windows 桌面默认）
│       └── video-player-backend-fake/
├── datasource/
│   ├── datasource-api/
│   ├── emby/
│   ├── jellyfin/       # 后期启用，初期不 include
│   └── webdav/         # 后期启用，初期不 include
├── build-logic/
│   ├── settings.gradle.kts
│   ├── build.gradle.kts
│   └── convention/src/main/kotlin/
│       ├── yanamix.android.application.gradle.kts
│       ├── yanamix.android.library.gradle.kts
│       ├── yanamix.kotlin.multiplatform.gradle.kts
│       ├── yanamix.compose.multiplatform.gradle.kts
│       ├── yanamix.jvm.desktop.gradle.kts
│       ├── yanamix.serialization.gradle.kts
│       └── yanamix.quality.gradle.kts
├── docs/
│   ├── architecture/
│   ├── protocols/
│   ├── adr/
│   └── roadmap.md
├── gradle/
│   ├── libs.versions.toml
│   └── wrapper/
├── tools/
│   ├── scripts/
│   └── sample-configs/
└── .github/
    └── workflows/
```

### 聚合模块（aggregator）与分组目录约定

`shared/` 下所有有多个子模块的父目录都做了分组，分两种风格，差异是**有意**的：

- **聚合 module**：`shared/playback` 与 `shared/video-player` 本身是 Gradle module（在 `settings.gradle.kts` 中以 `:shared:playback` / `:shared:video-player` include），允许初期把子模块内容合并进父模块，等边界稳定后再拆出子模块。子模块边界仍在演进的层适用此风格。
- **分组目录**：`shared/platform`、`shared/ui`、`shared/feature`、`shared/danmaku` 与 `datasource/` 只是分组目录，**不**是 Gradle module，`settings.gradle.kts` 中只 include 各子模块。子模块边界从一开始就稳定的层适用此风格。

子模块命名规则：**子模块名要能脱离父目录独立讲清自己是什么**。

- `shared/feature/player`、`shared/ui/foundation` → 业务/角色名词独立成立，子模块用裸名（`player`、`foundation`）。
- `shared/playback/playback-resolver`、`shared/video-player/video-player-api` → 子模块名是技术角色（resolver / api / backend），脱离上下文会丢含义，子模块保留父前缀。

## 各层职责

### `app/*` 只作为应用入口

`app/*` 应尽量薄：

- 创建平台窗口或 Activity。
- 初始化平台依赖（Android permission、desktop window、系统代理、文件路径）。
- 注入平台 actual/adapter。
- 调用 `shared:app-shell` 暴露的根 Composable。

`app/*` 不应包含：Emby/Jellyfin/WebDAV API 实现、播放 URL 决策、首页/详情/搜索业务状态、跨平台 UI 组件、mpv / MediaMP 等具体播放器直接业务调用。

入口职责按平台拆分：

- `app/android-mobile`：Android 手机和平板共用入口。Activity、manifest、权限、deep link、window size 收集。
- `app/android-tv`：Android TV 入口。TV launcher、Leanback/TV 特性声明、D-pad 输入、焦点初始化。
- `app/desktop`：Windows/Linux 入口。Compose Desktop window、菜单栏、系统托盘、桌面打包。

### `shared/domain`

纯业务模型和业务接口，不依赖 Ktor、数据库、Android、Desktop、Compose 或任何具体播放器后端。承载 `MediaItem` / `ServerProfile` / `PlaybackHistory` / `DownloadTask` 等业务实体，以及 `MediaRepository` / `PlaybackRepository` / `OfflineRepository` 等 repository / use case 接口。

跨服务器内容身份用 `MediaRef(serverId, mediaId)` 表达（裸 `mediaId` 在多 server 下会撞号、且不含 server 信息），列表项与详情都以它定位、导航；server 上下文本身是 app 级状态，不进入路由（详见 `docs/architecture/01-navigation-map.md`）。`MediaDetail` 携带通用外部 id `externalIds`（如 `Map<ExternalIdSource, String>`，覆盖 TMDB / TVDB / IMDb 等，**非任何具体 datasource 专有字段名**），作为跨 server「同一部」判同的比较键；`MediaItem` 不强制携带 `externalIds`。判同行为本身不在 domain，见 `shared/data`。

Emby/Jellyfin DTO 不放入 domain，属于 `datasource` 或 `shared/data` 的 mapper 边界。

### `shared/data`

跨 datasource 的 repository 实现和 use case 编排：

- 登录态、多服务器、多 source 账户切换。
- 首页、媒体库、搜索、详情、收藏、播放历史聚合。
- 从 `datasource-api` 获取已是 domain model 的浏览/详情数据并做跨 source 聚合（DTO→domain 映射在各 `datasource/*` 实现内部完成，不在 data 重复映射）。
- 本地缓存、离线元数据、设置读取。
- 跨服务器聚合能力（ADR-0042，已落地）：由**两个正交开关**共同决定——全局总开关 `SettingsRepository.aggregationEnabled` + 每服务器 `ServerProfile.participatesInAggregation` 标记；「参与聚合的服务器集合」= `servers().filter { it.participatesInAggregation }`。开启后仅影响四个界面（**不聚合媒体库首页**）：**聚合搜索 = 向多 server 扇出同一查询并按 server 分区展示（不判同、不去重）**；**聚合收藏 = 外层类型 tab、内层 server 分区**；**聚合历史 = 第 6 顶层目的地、仅继续观看、按 server 分区**；**详情页「其他服务器上的同一部」= 用源 `MediaDetail.externalIds` 去其他 server 判同**（强键 provider id，弱键为「归一化标题 + 类型 + 年份」确定性判等、带置信度，见 ADR-0042 §7）。扇出与判同的 use-case 都属于本层，不下沉 `datasource`、不上浮 `feature`；三内容界面共用 `ServerPartitioned<T>` 骨架。
- 通过 `playback-resolver` 生成 `PlayerMedia`，通过 `playback-session` 管理进度回传、resume/watched 同步。
- 为 feature 层提供稳定 facade，例如 `PlaybackUseCase`：`feature/player` 通过它拿到已就绪的 `PlayerMedia`，内部组合 resolver、datasource、用户偏好和当前后端能力。

`shared:data` 通过 DI 获得 `datasource:emby` 等具体实现，feature 层不应直接依赖具体 datasource。

### `shared/platform`

平台能力抽象与实现：

- `shared/platform/api`：token store、network monitor、file system、clipboard、window info、notification、download service、secure storage 等接口。
- `shared/platform/android`：Android 实现（DataStore/Encrypted storage、ConnectivityManager、foreground service、通知、Android 文件目录）。
- `shared/platform/desktop`：Windows/Linux 实现（桌面文件路径、系统代理、keychain 或加密文件、桌面通知）。

允许使用 Android/desktop API，但不放业务流程。

### `shared/app-shell`

根应用壳，让 `app/*` 更薄：

- 根导航。
- 登录态切换。
- app 级 dependency composition 接口。
- 主题、语言、窗口 profile、输入 profile 的统一注入。
- 调用各 feature route。

### `shared/ui`

- `ui/foundation`：跨 feature 的 Compose 原子组件、设计 token、主题。不依赖 feature 或 data。
- `ui/adaptive`：窗口与输入策略模型（`LayoutProfile` / `InputProfile` 等）以及自适应布局规则。**具体策略与数据类设计见 `docs/architecture/03-adaptive-ui.md`。**
- `ui/mediaselect`：媒体选择（音轨、字幕、清晰度）的复用 UI 块，被 `feature/player` 和 `video-player-ui` 共用。

### `shared/feature`

按功能模块拆分，每个 feature 自带 route、state holder、UI state 和 Composable。feature 内部按窗口/输入策略选择不同布局，**不**按 phone/tablet/tv 拆目录。

`feature/player` 是"播放页业务功能"，不是播放器底层，也不是播放源解析层。职责：

- 播放页路由与生命周期。
- 从详情页或继续观看入口接收播放请求。
- 调用 `shared:data` 准备 item、resume position、首选音轨字幕。
- 通过 `shared:data` 间接获得已经解析好的 `PlayerMedia`。
- 组合 `video-player-ui`。
- 处理退出、下一集、错误弹窗、下载状态提示。

### `shared/playback`

播放业务层，与具体播放器后端解耦：

- `playback-resolver`：把 datasource 返回的 `DatasourcePlayback`、用户偏好、当前后端 `PlayerCapabilities` 转换为 `PlayerMedia`。
- `playback-session`：播放生命周期、进度上报、resume/watched 同步。Emby 走 server reporter，WebDAV 和本地文件走 local history reporter。**不**依赖具体播放器后端。
- `playback-testing`：resolver fixtures、test player 工厂、reporter stub。

具体管线设计见 `docs/architecture/04-playback-pipeline.md`。

### `shared/video-player`

播放器聚合模块，集中 API、UI、后端适配：

- `video-player-api`：Yanamix 自己的 `MediaPlayer` / `PlayerState` / `PlayerEvent` / `PlayerMedia` / `PlayerCapabilities` / `PlayerSurface`。所有 feature 只依赖这一层。**禁止任何后端依赖。**
- `video-player-ui`：播放控件、进度条、音轨/字幕/清晰度面板、touch/remote/keyboard 控制 UI。依赖 `video-player-api`、`ui/foundation`、`ui/adaptive`；**禁止依赖任何具体 backend artifact、datasource 或 playback 模块**。
- `video-player-backend-mpv`：mpv 的 `MediaPlayer` 实现。**是唯一允许直接依赖 mpv / libmpv / mpv IPC 或平台 mpv binding 的模块。** 负责把 mpv 能力映射成 Yanamix 的 `PlayerCapabilities`。
- `video-player-backend-mediamp`（v1.6）：MediaMP（`org.openani.mediamp` mpv Render API）的 `MediaPlayer` 适配实现。**是唯一允许 import `org.openani.mediamp.*` 的模块。** Windows 桌面默认后端（视频渲染于主窗口 Compose 画布内）；与 backend-mpv 并存，经应用入口 `-Dyanamix.player.backend` 切换。依赖 Maven Central 官方发布物，版本集中在 `gradle/libs.versions.toml`。详见 `docs/mediamp-mpv/mediamp-integration.md`。
- `video-player-backend-fake`：纯 commonMain 的内存实现，用协程模拟 position 推进，供测试与 Compose Preview。

新增播放器后端的步骤只有一条：在 `shared/video-player/` 下新建 `video-player-backend-<name>/` 实现 `MediaPlayer`，并在 DI 中替换工厂注入。`video-player-api`、`video-player-ui`、`playback-resolver`、`playback-session` 和所有 feature 不动。

`video-player` 不应承载的内容：

- Emby/Jellyfin/WebDAV DTO 和 API client → 属于 `datasource/*`。
- 播放 URL 决策、播放源协商、server session reporting → 属于 `shared/playback/*` 或 `shared/data`。
- 详情页、首页、媒体库业务 → 属于 `shared/feature/*`。
- Android Activity 或 Desktop window → 属于 `app/*`。

### `datasource/*`

外部媒体源接入层，处理外部协议、DTO、认证和 endpoint 差异。不属于 `shared/domain`。

- `datasource-api`：定义统一 `MediaDatasource` 接口和 `DatasourceCapabilities` 能力声明。所有上层只依赖此模块。**类型边界规则**：浏览、搜索、详情直接返回 `shared/domain` 的业务模型（`MediaItem` / `MediaDetail` 等）；查询入参复用 domain 的 `MediaQuery` / `LibraryQuery` / `SearchQuery`（因为 domain 的 repository 接口也要用它，且 domain 不能反向依赖 datasource-api）；只有播放协商结果（`DatasourcePlayback` 及其 source/stream/track）、认证会话、能力声明、进度上报使用 datasource-api 自有类型，因为它们是传输/技术层概念、会直接喂给 `playback-resolver`。具体协议 DTO 在各 `datasource/*` 实现内部消化，不出此边界。将来若要为详情判同提供高效路径，可按需在此增加「按外部 id 查询」能力（具体 datasource 内部映射到自家 provider-id 过滤，如 Emby 的 ProviderIds 查询）；该能力**非初期必须**，缺省时上层用「按名搜索 + 打分」回退。
- `emby`：第一优先级实现。覆盖 server discovery、登录、媒体库、搜索、详情、PlaybackInfo、session reporting、下载。Emby DTO 与 endpoint 不得泄漏到 feature、video-player、playback。
- `jellyfin`：后期实现，初期不 include。
- `webdav` 及其他文件挂载协议：最后阶段实现，初期不 include。是 Yanamix 自构的虚拟媒体源（协议传输 + 路径约定解析 + TMDB 刮削 + 本地 DB），对外仍以 `MediaDatasource` 接口暴露。

**能力差异统一通过 `DatasourceCapabilities` 暴露**：feature/UI 层禁止出现 `if (emby)` / `if (jellyfin)` / `if (webdav)`，所有差异通过 capability 字段或 datasource-specific policy 处理。

## 依赖方向

```text
app/android-mobile, app/android-tv
  -> shared:app-shell
  -> shared:platform:android
  -> datasource:emby                  # 仅 app 入口 DI 选择；不得承载 Emby API/DTO/HTTP 业务

app/desktop
  -> shared:app-shell
  -> shared:platform:desktop
  -> datasource:emby                  # 仅 app 入口 DI 选择；不得承载 Emby API/DTO/HTTP 业务

shared:app-shell
  -> shared:feature:*
  -> shared:ui:adaptive
  -> shared:data
  -> shared:platform:api
  -> datasource:datasource-api

shared:feature:*
  -> shared:data
  -> shared:domain
  -> shared:ui:foundation
  -> shared:ui:adaptive

shared:feature:player
  -> shared:data
  -> shared:video-player:video-player-api
  -> shared:video-player:video-player-ui
  -> shared:danmaku:danmaku-ui             # 渲染 DanmakuHost（D4 新增）
  -> shared:danmaku:danmaku-api            # 读取 DanmakuConfig 类型（D4 新增）

shared:data
  -> shared:domain
  -> shared:platform:api
  -> datasource:datasource-api
  -> shared:playback:playback-resolver
  -> shared:playback:playback-session
  -> shared:danmaku:danmaku-api            # 用抽象编排（D2 新增）
  -> (DI) shared:danmaku:danmaku-source-dandanplay
  -> (DI) shared:danmaku:danmaku-source-dandanplay-compatible  # ADR-0032 新增

shared:playback:playback-resolver,
shared:playback:playback-session
  -> shared:video-player:video-player-api
  -> datasource:datasource-api
  -> shared:domain

shared:video-player:video-player-ui
  -> shared:video-player:video-player-api
  -> shared:ui:foundation
  -> shared:ui:adaptive

shared:video-player:video-player-backend-mpv
  -> shared:video-player:video-player-api
  -> mpv / libmpv

shared:video-player:video-player-backend-mediamp
  -> shared:video-player:video-player-api
  -> org.openani.mediamp (mediamp-api / mediamp-mpv, Maven Central)

shared:danmaku:danmaku-ui
  -> shared:danmaku:danmaku-api
  -> shared:ui:foundation
  -> shared:ui:adaptive

shared:danmaku:danmaku-source-dandanplay
  -> shared:danmaku:danmaku-api
  -> shared:platform:api                   # HTTP/安全存储抽象

shared:danmaku:danmaku-source-dandanplay-compatible
  -> shared:danmaku:danmaku-api
  -> shared:platform:api                   # HTTP 抽象（无需安全存储，不签名）

shared:danmaku:danmaku-testing
  -> shared:danmaku:danmaku-api

datasource:*
  -> datasource:datasource-api
  -> shared:domain
  -> shared:platform:api
```

依赖图补充说明（见 `docs/adr/0008-stage-4-di-composition-boundary.md`）：

- `shared:app-shell` 是共享应用壳与组合层，允许依赖 `shared:data`、`shared:platform:api`、`datasource:datasource-api`、feature 与 UI 模块来组合根 DI 和路由，但不得依赖 `datasource:emby` 等具体 datasource implementation。
- `app/* -> datasource:emby` 只用于正式入口选择并传入公开 DI module，例如 `embyDatasourceModule()`；app 模块仍禁止承载 Emby endpoint、DTO、HTTP client、播放 URL 决策或业务状态。
- `shared:data` 通过 `datasource:datasource-api` 与 DI 获得 `MediaDatasource`，不得直接依赖 `datasource:emby`。

### 禁止条款

禁止以下依赖（CI / detekt rule 应能扫描）：

- `shared:domain` 依赖 `shared:data`、`shared:feature:*`、app、任何具体播放器后端、Ktor、SQLDelight。
- `datasource:*` 依赖 UI、feature、video-player backend。
- `shared:feature:*` 直接依赖 Emby/Jellyfin DTO；UI 只使用 domain model 或 feature ui state。
- `shared:video-player:video-player-api`、`shared:video-player:video-player-ui` 依赖 mpv、MediaMP 或任何具体 backend artifact。
- `shared:feature:player` 直接依赖 `shared:playback:playback-resolver`、`shared:playback:playback-session`、`datasource:*` 或任何具体播放器 backend；统一走 `shared:data`。
- `shared:danmaku:danmaku-api` 依赖 Ktor、Compose、具体弹幕源、shared:data。
- `shared:danmaku:danmaku-ui` 依赖 shared:data、具体弹幕源、HTTP。
- `shared:danmaku:danmaku-source-dandanplay` 依赖 Compose、其他弹幕源模块。
- `shared:danmaku:danmaku-source-dandanplay-compatible` 依赖 Compose、其他弹幕源模块；不签名、不依赖安全存储（TokenStore）。
- 除 `shared:danmaku:danmaku-source-dandanplay` 和 `shared:danmaku:danmaku-source-dandanplay-compatible` 外，任何模块包含弹弹play 协议 DTO 或签名逻辑。
- `shared:platform:*` 依赖 feature、ui、video-player、datasource 实现。
- `shared:ui:foundation` 依赖 `shared:feature:*` 或 `shared:data`。
- `app/*` 之外的普通业务模块直接读取 Android `Context` 或 desktop window API（除非该模块就是 `shared:platform:*`）。
- 任何模块在 `build.gradle.kts` 中硬编码版本号——全部走 `libs.versions.toml`。
- 除 `shared:video-player:video-player-backend-mpv` 外，任何模块直接依赖 mpv / libmpv / mpv IPC / 平台 mpv binding。若后续新增 MediaMP 后端，则 MediaMP import 也只能出现在对应 `video-player-backend-mediamp` 模块内。

## Emby / Jellyfin / WebDAV 接入策略

- **Emby**：第一优先级。优先完成完整登录、server discovery、媒体库、搜索、PlaybackInfo、session reporting、下载。开发 Emby 时保留 datasource 抽象边界，不把 Emby-only 的 DTO、endpoint、URL 拼接规则、reporting 行为泄漏到上层。Emby 协议细节见 `docs/protocols/01-emby.md`。
- **Jellyfin**：初期不支持。待 Emby 主链路稳定、播放器适配层稳定、播放进度回传和下载能力完善后再开发 `datasource:jellyfin`，复用 Emby 阶段沉淀的 HTTP 基础设施、mapper 结构、播放策略接口。差异通过 `DatasourceCapabilities` 和 datasource-specific policy 处理，不在 UI/feature 写 `if (jellyfin)`。
- **WebDAV 等文件挂载协议**：最后阶段实现，初期 `settings.gradle.kts` 不 include。其语义是"由 Yanamix 自己拼出来的媒体源"——按 Emby 路径约定解析剧集与电影、TMDB 刮削补全 metadata、结果落本地 DB，对外以 `MediaDatasource` 接口暴露。watched/resume 走 `playback-session` 的 local history reporter 写本地 DB。

## KMP source set 约定

KMP library module 统一布局：

```text
some-module/
├── build.gradle.kts
└── src/
    ├── commonMain/
    │   ├── kotlin/
    │   └── composeResources/       # 仅 Compose module 使用
    ├── commonTest/kotlin/
    ├── androidMain/kotlin/
    ├── androidUnitTest/kotlin/
    ├── desktopMain/kotlin/         # 若 target 命名为 jvm("desktop")
    └── desktopTest/kotlin/
```

- 使用 `jvm("desktop")` target，source set 命名为 `desktopMain`。
- Windows/Linux 先共享 `desktopMain`。只有确实存在 OS 差异时，在 `shared/platform/desktop` 内按策略类区分 Windows/Linux。
- Android 手机/平板/TV 都是 `androidMain`。设备形态差异**不进 source set**，通过 app module、`LayoutProfile`、`InputProfile` 与 feature layout policy 处理（详见 `docs/architecture/03-adaptive-ui.md`）。

## `settings.gradle.kts` include 草案

```kotlin
pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Yanamix"

include(
    ":app:android-mobile",
    ":app:android-tv",
    ":app:desktop",

    ":shared:app-shell",
    ":shared:domain",
    ":shared:data",
    ":shared:platform:api",
    ":shared:platform:android",
    ":shared:platform:desktop",

    ":shared:ui:foundation",
    ":shared:ui:adaptive",
    ":shared:ui:mediaselect",

    ":shared:feature:server-management",
    ":shared:feature:library",
    ":shared:feature:search",
    ":shared:feature:details",
    ":shared:feature:player",
    ":shared:feature:downloads",
    ":shared:feature:settings",
    ":shared:feature:diagnostics",
    // 无独立 auth 模块：登录为 server-management 内弹窗。
    // 无独立 home 模块：首页并入 library。Splash 启动页归 app-shell。

    ":shared:playback",
    ":shared:playback:playback-resolver",
    ":shared:playback:playback-session",
    ":shared:playback:playback-testing",

    ":shared:danmaku:danmaku-api",
    ":shared:danmaku:danmaku-ui",
    ":shared:danmaku:danmaku-source-dandanplay",
    ":shared:danmaku:danmaku-source-dandanplay-compatible",
    ":shared:danmaku:danmaku-testing",

    ":shared:video-player",
    ":shared:video-player:video-player-api",
    ":shared:video-player:video-player-ui",
    ":shared:video-player:video-player-backend-mpv",
    ":shared:video-player:video-player-backend-mediamp",
    ":shared:video-player:video-player-backend-fake",

    ":datasource:datasource-api",
    ":datasource:emby",

    // 初期不支持，待 Emby 主链路完善后再打开：
    // ":datasource:jellyfin",

    // 最后阶段再 include：
    // ":datasource:webdav",
)
```

## 与 Animeko / 播放器后端的对齐底线

只保留本文范围内的硬约束（具体讨论与决策记录见 `docs/adr/0004-video-player-abstraction.md`、`0005-mediamp-as-default-backend.md`、`0014-mpv-as-default-backend.md`、`0015-stage-6-player-profile-and-device-profile-boundary.md`、`0016-stage-6-libmpv-spike-render-thread-license-gates.md`）：

- 保留 `video-player` 聚合模块，集中播放器 API、UI、后端适配。
- Yanamix 以自己的 `MediaPlayer` / `PlayerMedia` / `PlayerCapabilities` 作为稳定边界，不向上暴露 mpv、MediaMP 或其他具体后端类型。
- mpv 只出现在 `video-player-backend-mpv`。`video-player-api` 必须独立设计，不向 mpv 类型、命令、property、event 或 native handle 暴露 typealias / inline 继承。
- Stage 6 在公共 surface / capability / event 契约定型前必须先完成 libmpv 原生接入 spike，见 ADR-0016。
- 外部媒体源放在独立 datasource 层，不放进播放器模块。
- 播放 URL 解析、server reporting、resume/watched 同步属于 `shared/playback/*` 或 `shared/data`，不属于具体播放器后端。

## 官方与参考链接

- Gradle multi-project builds: https://docs.gradle.org/current/userguide/multi_project_builds.html
- Gradle settings file basics: https://docs.gradle.org/current/userguide/settings_file_basics.html
- Kotlin Multiplatform project structure basics: https://kotlinlang.org/docs/multiplatform/multiplatform-discover-project.html
- Kotlin Multiplatform hierarchy: https://kotlinlang.org/docs/multiplatform/multiplatform-hierarchy.html
- Compose Multiplatform first app/project structure: https://kotlinlang.org/docs/multiplatform/compose-multiplatform-create-first-app.html
- Animeko settings.gradle.kts: https://github.com/open-ani/animeko/blob/main/settings.gradle.kts
- mpv repository: https://github.com/mpv-player/mpv

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-09 | v1.1 | 默认真实播放器后端从 MediaMP 改为 mpv，并同步模块目录、依赖图、禁止依赖规则、settings include 草案与参考链接 | 阶段六已决定不使用 MediaMP，改由 `video-player-backend-mpv` 统一 Android、Windows、Linux 三端 mpv 调用；见 `docs/initial-changes/2026-06-09-default-player-backend-mpv.md`、ADR-0014、ADR-0015 |
| 2026-06-09 | v1.2 | 补充 Stage 6 libmpv 原生接入 spike 作为播放器公共契约定型前置门禁 | 原生渲染、线程模型、native packaging 和 license 会影响 `video-player-api` 的 surface / capability / event 契约，见 ADR-0016 |
| 2026-06-29 | v1.3 | 新增 `shared/danmaku/` 聚合模块组（danmaku-api、danmaku-ui、danmaku-source-dandanplay、danmaku-testing）；更新目录树、依赖方向图、禁止条款、settings include 草案 | 弹幕系统作为新增子系统，见 `docs/initial-changes/2026-06-29-danmaku-module-group.md`、ADR-0030、ADR-0031 |
| 2026-06-30 | v1.4 | 新增 `danmaku-source-dandanplay-compatible` 子模块；更新目录树、依赖方向图、禁止条款、settings include 草案 | 支持兼容弹弹play协议、无需签名、baseUrl 可配的自部署弹幕源（如 danmu_api），见 `docs/initial-changes/2026-06-30-danmaku-compatible-provider.md`、ADR-0032 |
| 2026-07-09 | v1.5 | 校准 `shared/data` 跨服务器能力描述为 ADR-0042 定稿的四界面（聚合搜索 / 聚合收藏 / 聚合历史 / 详情判同）+ 两个正交开关（全局 `aggregationEnabled` + 每服务器 `participatesInAggregation`），并明确不聚合媒体库首页 | 聚合模式已由 ADR-0042 定稿并进入实现期，原描述仅覆盖搜索与详情判同、未含收藏/历史与开关模型，见 ADR-0042、`docs/stages/changes/aggregation-mode.md` |
| 2026-07-21 | v1.6 | 新增 `video-player-backend-mediamp` 模块（MediaMP mpv Render API 后端，Windows 桌面默认，与 backend-mpv 并存可切换）；更新目录树、模块职责、依赖方向图、settings include 草案 | 按既有预留条款（「MediaMP import 只能出现在 video-player-backend-mediamp」）落地 MediaMP 后端，视频渲染迁入主窗口 Compose 画布、去除独立 Overlay 窗口依赖；见 `docs/mediamp-mpv/mediamp-integration.md` |
