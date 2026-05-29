# Yanamix 阶段 1：核心契约层开发计划

本文基于 `docs/01-initial-project-structure.md`、`docs/02-development-order.md` 与 `docs/task.artifact.md` 整合而成，用于指导 Yanamix 阶段 1「核心契约层」开发。

## 1. 阶段目标

在阶段 0 已完成多模块构建骨架的基础上，先固定上层后续依赖的稳定契约，避免 Emby 实现、播放器后端、平台能力和 UI 提前互相耦合。

本阶段只做接口、领域模型、能力声明、错误模型和最小编译/契约验证，不接入真实 Emby HTTP、不实现真实播放器、不写 UI 页面、不引入数据库缓存。

完成后应满足：

- `shared/domain`、`datasource/datasource-api`、`shared/platform/api`、`shared/video-player/video-player-api` 能独立编译。
- API 层不包含具体协议 DTO、具体平台 API、具体播放器后端类型。
- 上层 feature、data、playback、player backend 后续可以围绕这些接口继续开发。
- 轻量 fake test 或契约测试能证明接口可实现、可调用、可组合。

## 2. 当前项目基线

当前仓库已经完成了部分阶段 0 工作。

已 include 的相关模块：

- `:app:android-mobile`
- `:app:android-tv`
- `:app:desktop`
- `:shared:app-shell`
- `:shared:domain`
- `:shared:data`
- `:shared:platform:api`
- `:shared:platform:android`
- `:shared:platform:desktop`
- `:datasource:datasource-api`
- `:datasource:emby`

当前已存在的占位契约：

- `shared/domain` 已有最小 `ServerId`、`MediaId`、`ServerProfile`、`MediaItem` 占位。
- `datasource/datasource-api` 已有最小 `MediaDatasource` 与 `DatasourceCapabilities` 占位。
- `shared/platform/api` 已有最小 `TokenStore` 与 `NetworkMonitor` 占位。

当前缺口：

- `:shared:video-player:video-player-api` 尚未 include。
- `shared/video-player/video-player-api/` 目录、`build.gradle.kts` 与最小源码尚未建立。
- `shared/domain`、`datasource-api`、`platform-api` 已有占位类型，但还没有形成阶段 1 所需的完整契约面。
- `datasource/emby` 的占位实现后续需要同步到更新后的 `MediaDatasource` 接口。

## 3. 开发边界

### 3.1 本阶段要做

- 补齐 `shared/video-player/video-player-api` 模块骨架。
- 扩展 `shared/domain` 最小业务模型。
- 定义 repository / use case 契约。
- 定义 datasource 抽象契约、能力声明、查询、播放信息和进度上报契约。
- 定义平台能力抽象契约。
- 定义播放器 API 契约。
- 同步 `datasource/emby` 占位实现，使其适配新的 datasource 契约。
- 补充最小契约测试，保证 API 可被调用和组合。
- 做依赖边界人工检查。

### 3.2 本阶段不做

- 不实现真实 Emby HTTP 调用。
- 不引入 Emby / Jellyfin / WebDAV DTO。
- 不实现 MediaMP、MPV、VLC、Media3 等真实播放器后端。
- 不实现 Compose 播放控件或 feature 页面。
- 不引入 SQLDelight、本地缓存、下载执行器。
- 不接入 Ktor、Koin、MediaMP、SQLDelight。
- 不实现 Android / desktop 平台能力。
- 不设计 Jellyfin / WebDAV 专有契约。
- 不在 API 层加入 Android `Context`、`SharedPreferences`、`ConnectivityManager`、Desktop window、MediaMP 类型。

## 4. 总体设计约束

- 所有契约优先放在 `commonMain`，仅在确实需要平台差异时再拆 source set。
- 命名以 Yanamix 自有语义为准，禁止用第三方库类型做 typealias 作为公共 API。
- domain model 使用 Yanamix 自己的字段名和语义，不使用 Emby DTO 字段直接命名公共模型。
- 时间、时长、进度字段需要统一单位；优先使用 `kotlin.time.Duration` 或明确命名的毫秒字段，不混用秒、tick、百分比。
- 可为空字段只表达真实缺失，不用 null 表达加载中、失败或权限不足。
- 错误应显式返回或抛出，避免伪造成功。
- 不为了“稳妥”增加无需求依据的固定超时、重试次数、数量上限、截断规则、静默兜底或隐藏降级。
- **domain / datasource-api 类型边界（定稿）**：`MediaDatasource` 的浏览、搜索、详情直接返回 `shared/domain` 业务模型（`MediaItem` / `MediaDetail` 等）；查询入参复用 domain 的 `MediaQuery` / `LibraryQuery` / `SearchQuery`；只有播放协商结果（`DatasourcePlayback`）、认证会话、能力声明、进度上报使用 datasource-api 自有类型。各 `datasource/*` 实现在内部把自家 DTO 映射成上述类型，DTO 不出 datasource 边界。本阶段不再保留与 domain 重复的 `DatasourceMediaDetails` / `DatasourceMediaQuery`。
- **错误/结果类型分工（定稿，不再二选一）**：`shared/domain` 用 `DomainError` + `DomainResult<T>`；`datasource-api` 用 `DatasourceError` + `DatasourceResult<T>`（认证、网络、不支持能力等是数据源特有词汇）；`video-player-api` 用 `PlayerError`。跨层映射由后续 `shared/data` 负责。各层只暴露本层的错误词汇，不把下层 result 直接抛给上层。

## 5. 开发顺序

### 5.1 补齐 `shared/video-player/video-player-api` 模块骨架

目标：先补齐阶段 1 缺失模块，保证后续播放器契约有独立边界。

任务：

- 新建目录：`shared/video-player/video-player-api/`。
- 新建 `build.gradle.kts`，使用现有 `yanamix.kotlin.multiplatform` convention。
- 在 `settings.gradle.kts` include：

```kotlin
include(
    ":shared:video-player:video-player-api",
)
```

- 创建包目录：

```text
shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/
```

- 添加最小占位类型，先保证模块能独立编译。

建议最小 `build.gradle.kts`：

```kotlin
plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.videoplayer.api"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
}
```

关于 convention 的前置假设（动手前先确认，否则“独立编译”这条标准可能过不了）：

- 本样例假定 `yanamix.kotlin.multiplatform` convention 已经注册了 common + `android` + `jvm("desktop")` 三个 target，所以 `kotlin { androidLibrary { … } }` 才可用。
- 若该 convention **未**包含 Android library 插件，则需要按 01 的约定再叠加 `id("yanamix.android.library")`（01 把 KMP 与 Android library 列为两个独立 convention）。
- 该模块本阶段只需要 `commonMain` 源码即可承载契约；android/desktop target 的存在是为了让下游 android/desktop 代码能消费，本身不写平台实现。
- 与全仓一致，`build.gradle.kts` 只引用 `libs.versions.toml` 别名，不硬编码版本。

完成标准：

- `./gradlew :shared:video-player:video-player-api:build` 可通过。
- API 模块不依赖 MediaMP、Compose、datasource、platform 实现。

### 5.2 完善 `shared/domain` 核心模型

目标：定义 Yanamix 自己的纯业务语言。

建议文件结构：

```text
shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/
├── id/
│   ├── ServerId.kt
│   ├── UserId.kt
│   ├── MediaId.kt
│   ├── LibraryId.kt
│   ├── PlaybackSessionId.kt
│   └── DownloadTaskId.kt
├── media/
│   ├── MediaItem.kt
│   ├── MediaType.kt
│   ├── MediaImage.kt
│   ├── LibrarySummary.kt
│   ├── MediaDetail.kt
│   ├── SeasonSummary.kt
│   ├── EpisodeSummary.kt
│   ├── MediaQuery.kt
│   ├── MediaSort.kt
│   ├── LibraryQuery.kt
│   ├── SearchQuery.kt
│   └── PageRequest.kt
├── server/
│   ├── ServerProfile.kt
│   ├── ServerType.kt
│   ├── UserProfile.kt
│   ├── AuthenticatedUser.kt
│   └── AuthSessionRef.kt
├── playback/
│   ├── PlaybackHistory.kt
│   ├── PlaybackPosition.kt
│   ├── PlaybackProgress.kt
│   ├── PlaybackSessionRef.kt
│   ├── WatchedState.kt
│   └── WatchStatus.kt
├── download/
│   ├── DownloadTask.kt
│   ├── DownloadStatus.kt
│   └── DownloadProgress.kt
├── error/
│   ├── DomainError.kt
│   └── DomainResult.kt
└── repository/
    ├── ServerRepository.kt
    ├── MediaRepository.kt
    ├── PlaybackHistoryRepository.kt
    ├── PlaybackRepository.kt
    └── OfflineRepository.kt
```

任务：

- 建立稳定 ID / value object：
  - `ServerId`
  - `UserId`
  - `MediaId`
  - `LibraryId`
  - `PlaybackSessionId`
  - `DownloadTaskId`
- 定义服务器与用户模型：
  - `ServerProfile`
  - `ServerType`
  - `UserProfile`
  - `AuthenticatedUser`
  - `AuthSessionRef`
- 定义媒体最小模型（刻意保持最小，丰富元数据待阶段 4 拿到真实 Emby 形状后再补）：
  - `MediaItem`
  - `MediaType`
  - `MediaImage`
  - `LibrarySummary`
  - `MediaDetail`
  - `SeasonSummary`
  - `EpisodeSummary`
- 定义查询与分页模型（必须放 domain，因为 `MediaRepository` 接口要用，且 domain 不能依赖 datasource-api）：
  - `MediaQuery`
  - `MediaSort`
  - `LibraryQuery`
  - `SearchQuery`
  - `PageRequest`
- 定义播放历史与观看状态：
  - `PlaybackHistory`
  - `PlaybackPosition`
  - `PlaybackProgress`
  - `WatchedState`
  - `WatchStatus`
- 定义下载任务领域模型：
  - `DownloadTask`
  - `DownloadStatus`
  - `DownloadProgress`
- 定义 repository 接口最小集合（只描述业务能力，不描述实现来源）：
  - `ServerRepository`
  - `MediaRepository`
  - `PlaybackHistoryRepository`
  - `PlaybackRepository`
  - `OfflineRepository`
  - 注：`PlaybackUseCase` 这类需要组合 `playback-resolver`、datasource、用户偏好与当前后端能力的 facade，本身依赖非 domain 概念，**不**放 domain；按 01 的定位，它在阶段 5 由 `shared/data` 定义并实现。本阶段 domain 只提供上述 repository 业务契约。
- 统一领域错误表达：
  - `DomainError`
  - `DomainResult<T>`（错误/结果类型分工见第 4 节定稿）。

核心设计要求：

- domain 只表达 Yanamix 内部业务含义。
- ID 使用 value class 包装，避免不同 ID 类型误用。
- repository 接口只描述业务能力，不描述实现来源。
- 不依赖 datasource、data、feature、Compose、Ktor、SQLDelight、Android、Desktop、MediaMP。

完成标准：

- `./gradlew :shared:domain:build` 可通过。
- `shared/domain/src/commonMain` 中没有 `io.ktor`、`android.`、`androidx.compose`、`app.cash.sqldelight`、`org.openani.mediamp` import。

### 5.3 完善 `datasource/datasource-api` 契约

目标：定义外部媒体源接入 Yanamix 的统一边界。

建议文件结构：

```text
datasource/datasource-api/src/commonMain/kotlin/me/paxton/yanamix/datasource/api/
├── MediaDatasource.kt
├── DatasourceIdentity.kt
├── DatasourceCapabilities.kt
├── DatasourceAuth.kt
├── DatasourceSession.kt
├── DatasourcePlayback.kt
├── DatasourcePlaybackReporter.kt
├── DatasourceError.kt
└── DatasourceResult.kt
```

任务：

- 定义 datasource 身份和能力：
  - `DatasourceId`
  - `DatasourceKind`
  - `DatasourceIdentity`
  - `DatasourceCapabilities`
  - `PlaybackCapability`
  - `DownloadCapability`
- 定义认证与会话契约：
  - `DatasourceAuthRequest`
  - `DatasourceAuthSession`
  - `DatasourceUser`
  - `DatasourceAuthState`
- 媒体查询：**复用 domain 类型，不在此重复定义。** 入参用 domain 的 `MediaQuery` / `LibraryQuery` / `SearchQuery` / `PageRequest`；分页结果用 `PagedResult<T>`，其中 `T` 为 domain model（不引入 `DatasourceMediaQuery`）。
- 详情：**直接返回 domain `MediaDetail`，不引入 `DatasourceMediaDetails`。** 各 datasource 实现内部把自家详情 DTO 映射成 domain `MediaDetail`。
- 定义播放协商（这部分是 datasource-api 自有类型，因为它是传输/技术层、会直接喂给 `playback-resolver`；字段保持最小，编码/容器/转码细节待阶段 4 拿到真实 PlaybackInfo 再补）：
  - `DatasourcePlayback`
  - `DatasourcePlaybackSource`
  - `DatasourceMediaStream`
  - `DatasourceSubtitleTrack`
  - `DatasourceAudioTrack`
  - `DatasourceVideoTrack`
- 定义播放进度上报契约：
  - `PlaybackStartReport`
  - `PlaybackProgressReport`
  - `PlaybackStopReport`
  - `WatchStateReport`
  - `DatasourcePlaybackReporter`，可作为 `MediaDatasource` 的能力之一或独立协作者接口。
- 扩展 `MediaDatasource` 接口，并明确每个方法的返回类型边界：
  - 连接测试
  - 登录 / 恢复会话 / 注销 → 返回 `DatasourceAuthSession`
  - 获取媒体库、首页或最近项目、搜索、详情 → 返回 domain model（`MediaItem` / `MediaDetail` / `PagedResult<MediaItem>` 等）
  - 播放信息 → 返回 `DatasourcePlayback`
  - 进度上报 → 接收上述 report 类型
- 定义 datasource 错误模型：
  - `DatasourceError`
  - `DatasourceResult<T>`（与 domain result 的分工见第 4 节定稿，不再二选一）。

设计要求：

- `datasource-api` 允许依赖 `shared/domain`，用于返回稳定业务模型或 ID。
- `shared/domain` 不得反向知道 datasource。
- 不暴露 Emby / Jellyfin / WebDAV 的原始 DTO、endpoint、header、URL 拼接规则。
- 播放信息只能描述抽象播放源、流、轨道、容器、编码、转码/直链能力，不出现 Emby 专有 DTO 名称。
- 错误模型要显式表达认证失败、网络失败、权限失败、数据源响应异常、不支持能力等情况。
- `DatasourceCapabilities` 表达数据源能力差异，避免 UI 层写 `if (emby)`。

完成标准：

- `./gradlew :datasource:datasource-api:build` 可通过。
- `datasource-api` 中没有 `emby`、`jellyfin`、`webdav` 专有包名或 DTO 类型泄漏。

### 5.4 完善 `shared/platform/api` 契约

目标：定义共享业务需要的平台能力，不泄漏具体平台实现。

建议文件结构：

```text
shared/platform/api/src/commonMain/kotlin/me/paxton/yanamix/platform/api/
├── storage/
│   ├── TokenStore.kt
│   ├── SecureStorage.kt
│   ├── SecureStorageKey.kt
│   └── SettingsStore.kt
├── network/
│   ├── NetworkMonitor.kt
│   ├── NetworkState.kt
│   └── NetworkType.kt
├── file/
│   ├── AppFileSystem.kt
│   ├── AppDirectories.kt
│   └── FileRef.kt
├── logging/
│   ├── AppLogger.kt
│   ├── LogLevel.kt
│   └── CrashReporter.kt
└── PlatformServices.kt
```

任务：

- 扩展 token 和安全存储：
  - `TokenStore`
  - `SecureStorage`
  - `SecureStorageKey`
  - `SettingsStore`
- 定义网络状态：
  - `NetworkMonitor`
  - `NetworkState`
  - `NetworkType`
- 定义文件系统抽象：
  - `AppFileSystem`
  - `AppDirectories`
  - `FileRef`
- 定义日志与诊断：
  - `AppLogger`
  - `LogLevel`
  - `CrashReporter`
  - noop crash reporter contract。
- 定义平台能力聚合入口：
  - `PlatformServices`，后续 app 入口注入 Android / desktop 实现时只依赖该聚合接口。

设计要求：

- API 只表达能力，不表达 Android `Context`、`SharedPreferences`、`ConnectivityManager`、desktop window、具体 keychain、具体文件路径实现。
- `CrashReporter` 本阶段只定义 noop 可实现的接口，不接第三方服务。
- 文件系统接口只覆盖后续阶段马上需要的 token / settings / cache / download 基础路径，不提前设计完整虚拟文件系统。
- 错误显式返回或抛出，不伪造成功。

完成标准：

- `./gradlew :shared:platform:api:build` 可通过。
- `platform-api` 中没有 Android framework、Compose Desktop window、Ktor、SQLDelight import。

### 5.5 定义 `shared/video-player/video-player-api` 契约

目标：定义 Yanamix 自己的播放器抽象，让业务层不依赖 MediaMP。

建议文件结构：

```text
shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/
├── MediaPlayer.kt
├── MediaPlayerFactory.kt
├── PlayerMedia.kt
├── PlayerMediaSource.kt
├── PlayerState.kt
├── PlayerEvent.kt
├── PlayerCommand.kt
├── PlayerTimeline.kt
├── PlayerPosition.kt
├── PlayerTrack.kt
├── PlayerCapabilities.kt
├── PlayerSurface.kt
└── PlayerError.kt
```

任务：

- 定义播放器核心：
  - `MediaPlayer`
  - `MediaPlayerFactory`
  - `PlayerMedia`
  - `PlayerMediaSource`
  - `PlayerState`
  - `PlayerEvent`
  - `PlayerCommand`
- 定义播放时间轴与状态（统一用 `Player*` 前缀，避免与 domain 的 `PlaybackPosition` 撞名）：
  - `PlayerPosition`（player 模块自己的播放位置，与 domain `PlaybackPosition` 是不同概念）
  - `PlayerTimeline`
  - `PlayerBufferingState`（置于 `PlayerState.kt`）
  - `PlaybackSpeed`（置于 `PlayerState.kt`）
- 定义轨道和播放源选择（集中在 `PlayerTrack.kt`）：
  - `PlayerAudioTrack`
  - `PlayerSubtitleTrack`
  - `PlayerVideoTrack`
  - `SelectedTrackState`
- 定义能力声明：
  - `PlayerCapabilities`：本阶段只给最小骨架（如是否支持外挂字幕、是否支持多音轨、是否支持 seek 等布尔/枚举字段）。**详细的视频/音频编码、容器、转码能力矩阵不在本阶段定型**——这些要到阶段 6 接入 MediaMP backend、知道真实后端能力后再补，过早定型必然返工。
- 定义 surface 抽象：
  - `PlayerSurface`
  - `PlayerSurfaceHandle`
  - `PlayerSurfaceRequest`
  - 本阶段 `PlayerSurface` 只表达“播放器与某个抽象渲染目标的绑定关系”的最小占位契约，**不**出现任何平台/后端类型；真正的绑定语义待阶段 6 接 MediaMP 时确认，允许届时小幅调整。
- 定义错误模型：
  - `PlayerError`
  - `PlayerErrorCode`

建议接口能力：

- 设置播放媒体。
- 播放、暂停、停止、seek。
- 观察播放器状态。
- 观察播放器事件。
- 查询播放器能力。
- 切换音轨、字幕轨、清晰度或播放源变体。
- 绑定播放 surface。

设计要求：

- `MediaPlayer` 的状态输出建议使用 `StateFlow` / `Flow`，命令方法使用 `suspend` 或普通方法需统一。
- `PlayerSurface` 只表达抽象绑定关系，不出现 MediaMP、Android View、SurfaceView、Compose node、AWT / Swing / Desktop Canvas 类型。
- 轨道、字幕、清晰度选择使用 Yanamix 自有模型，后续由 backend adapter 映射。
- 除 Kotlin stdlib / coroutines 外，不引入具体播放器、UI、平台实现依赖。

完成标准：

- `./gradlew :shared:video-player:video-player-api:build` 可通过。
- `video-player-api` 中没有 MediaMP、Compose、Android View、desktop UI 类型或任何播放器后端依赖。

### 5.6 同步 `datasource/emby` 空实现到新契约

目标：保证更新 `datasource-api` 后现有 `datasource/emby` 占位模块不破坏全局构建。

任务：

- 调整 `datasource/emby` 的占位 `EmbyDatasource`，实现更新后的 `MediaDatasource` 接口。
- 浏览/详情类方法在占位阶段返回空的 domain model 集合或最小占位 domain model；播放信息返回占位 `DatasourcePlayback`。
- 未实现的真实能力返回明确的 `DatasourceResult` 失败（unsupported / not implemented），而不是抛裸异常，也不伪造成功。
- 保留 Emby 模块只作为占位实现，不接 Ktor、不新增 Emby DTO、不做真实 endpoint。

完成标准：

- `./gradlew :datasource:emby:build` 可通过。
- Emby 占位实现不会把 Emby 专有类型暴露到 `datasource-api`。

## 6. 模块依赖方向

阶段 1 完成后建议依赖方向如下：

```text
shared/domain
  ↑
  └── datasource/datasource-api

shared/platform/api   独立
shared/video-player/video-player-api   独立

datasource/emby
  └── datasource/datasource-api
      └── shared/domain
```

允许：

- `datasource-api` 依赖 `shared/domain`。
- `datasource/emby` 依赖 `datasource-api` 与必要的 `shared/domain` 类型。
- 后续 `shared/data` 依赖 `shared/domain`、`datasource-api`、`shared/platform/api`。
- 后续 `playback-resolver` 依赖 `datasource-api`、`video-player-api`、`shared/domain`。

禁止：

- `shared/domain` 依赖任何 datasource、data、feature、Compose、Ktor、SQLDelight、MediaMP。
- `datasource-api` 依赖 `datasource/emby` 或任何具体协议实现。
- `platform-api` 依赖 Android 或 Desktop 实现模块。
- `video-player-api` 依赖任何播放器后端。
- feature 直接依赖 `datasource/emby`。
- API 层出现第三方播放器、协议 DTO、平台 UI 类型。

## 7. 建议提交拆分

建议分 7 个小提交完成，便于 review：

1. `settings`: include `video-player-api` and add module skeleton。
2. `domain`: add core domain models and repository contracts。
3. `datasource-api`: add datasource contracts and capabilities。
4. `platform-api`: add platform service contracts。
5. `video-player-api`: add player contracts and capability model。
6. `emby`: align placeholder implementation with datasource-api。
7. `verification`: compile and dependency-boundary checks。

如果希望更少提交，也可以把第 1 与第 5 合并为 `video-player-api` 提交，但建议先让新模块空编译通过，再逐步加契约。

## 8. 验证计划

### 8.1 构建验证

在项目根目录执行：

```bash
./gradlew :shared:domain:build
./gradlew :datasource:datasource-api:build
./gradlew :shared:platform:api:build
./gradlew :shared:video-player:video-player-api:build
./gradlew :datasource:emby:build
./gradlew build
```

如果新增 `video-player-api` 后 `settings.gradle.kts` 未 include 或目录不完整，Gradle 9 会直接失败。

### 8.2 测试验证

为契约层补充轻量 common tests。重点不是测试业务算法，而是验证 API 能被跨模块组合使用。

建议测试：

- `shared/domain`：
  - value class ID 类型可区分。
  - `MediaItem` / `MediaDetail` / `PlaybackPosition` 可构造。
  - repository 接口可被 fake 实现。
- `datasource-api`：
  - 可实现一个内存 fake datasource。
  - 浏览/详情/搜索方法能返回 domain model（`MediaItem` / `MediaDetail` / `PagedResult<MediaItem>`）。
  - 播放信息方法能返回 `DatasourcePlayback`。
  - 不支持的能力能返回明确的 `DatasourceResult` 失败（unsupported / failure），而不是抛裸异常。
- `platform-api`：
  - 可实现一个内存 fake token store / secure storage / settings store。
  - fake logger / crash reporter 可被调用。
- `video-player-api`：
  - 可实现一个 fake media player。
  - fake player 能暴露状态与基础事件。
  - fake player 能接收 play / pause / stop / seek 等命令。

执行：

```bash
./gradlew :shared:domain:allTests
./gradlew :datasource:datasource-api:allTests
./gradlew :shared:platform:api:allTests
./gradlew :shared:video-player:video-player-api:allTests
```

### 8.3 依赖边界人工检查

阶段 1 暂未要求完整 detekt rule，可以先用人工检查或临时命令检查。

检查 `shared/domain/src/commonMain`、`datasource/datasource-api`、`shared/platform/api`、`shared/video-player/video-player-api` 是否出现：

- `io.ktor`
- `android.`
- `androidx.compose`
- `app.cash.sqldelight`
- `org.openani.mediamp`
- `mediamp`

检查 `datasource-api`、`shared/domain`、`video-player-api` 是否出现不应泄漏的协议实现命名：

- `emby`
- `jellyfin`
- `webdav`

可执行辅助命令：

```bash
./gradlew projects
./gradlew build
```

如本地可用 `rg`，可执行：

```bash
rg -n "io\.ktor|app\.cash\.sqldelight|androidx\.compose|org\.openani\.mediamp|android\." shared/domain datasource/datasource-api shared/platform/api shared/video-player/video-player-api
rg -n "emby|jellyfin|webdav" datasource/datasource-api shared/domain shared/video-player/video-player-api
```

## 9. 阶段完成标准

阶段 1 可完成的判断标准：

- `shared/domain`、`datasource/datasource-api`、`shared/platform/api`、`shared/video-player/video-player-api` 四个核心契约模块都能独立编译。
- `shared/video-player/video-player-api` 已加入 Gradle include。
- `datasource/emby` 占位实现已同步新契约，且仍不接真实 HTTP / DTO。
- API 层没有具体协议 DTO、具体平台 API、具体播放器后端类型。
- downstream 模块可以只依赖契约继续开发。
- 轻量 fake test 能证明接口可实现、可调用、可组合。
- `./gradlew build` 通过，或仅存在与阶段 1 无关且已记录的既有问题。
- 未引入无依据的固定超时、截断、重试上限、静默兜底。

## 10. 进入阶段 2 前检查清单

进入“基础 UI、App Shell 与假数据闭环”前，确认：

- [ ] `shared/video-player/video-player-api` 模块目录、`build.gradle.kts`、`commonMain` 包已建立。
- [ ] `settings.gradle.kts` 已 include `:shared:video-player:video-player-api`。
- [ ] `shared/domain` 已有最小媒体、服务器、用户、播放历史、下载任务模型，以及查询/分页类型。
- [ ] `shared/domain` 已有 repository 契约（`PlaybackUseCase` facade 推迟到阶段 5 由 `shared/data` 定义）。
- [ ] `datasource-api` 已定义身份、能力、认证、播放协商、进度上报契约；浏览/详情/搜索返回 domain model、查询入参复用 domain 类型，未重复定义 `DatasourceMediaDetails` / `DatasourceMediaQuery`。
- [ ] `platform-api` 已定义 token、secure storage、settings、network、file、logger、crash reporter 契约。
- [ ] `video-player-api` 已定义播放器、媒体、状态、事件、命令、最小能力、surface、错误模型契约（编码能力矩阵与 surface 绑定细节明确推迟到阶段 6）。
- [ ] `datasource/emby` 占位实现已适配新的 `MediaDatasource` 接口。
- [ ] `./gradlew :shared:domain:build` 通过。
- [ ] `./gradlew :datasource:datasource-api:build` 通过。
- [ ] `./gradlew :shared:platform:api:build` 通过。
- [ ] `./gradlew :shared:video-player:video-player-api:build` 通过。
- [ ] `./gradlew :datasource:emby:build` 通过。
- [ ] `./gradlew build` 通过，或已记录与阶段 1 无关的既有问题。
- [ ] 依赖边界人工检查无明显违规。
- [ ] 未引入无依据的固定超时、截断、条数上限、重试上限、静默兜底。
