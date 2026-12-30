# Yanamix

Yanamix 是一个 Kotlin Multiplatform + Compose Multiplatform 媒体播放应用，优先接入 Emby。本文件只定义核心术语，不维护平台验收、动画参数或第二份当前实现说明；平台目标不等于已经可运行。播放行为见 [播放契约](docs/architecture/playback.md)，主题行为见 [主题规范](docs/development/ui/theme.md)。2026-10-02 按既有专题校准早期实现描述，未改变领域含义。

## Language

### 播放管线

**DatasourcePlayback**:
datasource 层协商出的播放候选，包含 source 列表、可选 track 与 playSessionId。顺序与内容反映 datasource 原始意图（如 Emby 的 direct/transcode 优先级、全局流索引）。
_Avoid_: PlaybackInfo（Emby DTO 名，易与 Emby PlaybackInfo 请求混淆）

**PlayerMedia**:
resolver 加工后给播放器的就绪指令，已选默认 source、已按用户偏好重排 track、已注入播放器能力约束。`PlayerMedia.tracks` 中的 track id 是 datasource 层稳定 id。
_Avoid_: PlaybackInfo

**PlayerMediaSource**:
`PlayerMedia` 内的单个播放源。track id 始终是 datasource id——从 resolver 产出到公共 API（`PlayerTracks`、`SelectedTrackState`）再到 overlay 全程一致。mpv ordinal 仅在 mpv backend 设置 `aid/vid/sid` 的调用点由 `MpvLoadRequest` 的正向映射临时翻译，不进入任何事件或 UI（见 [轨道 ID 统一 ADR-0028](docs/adr/0028-stage-6-track-selection-id-unification.md)）。
_Avoid_: MediaSource（Emby DTO 名）

**SelectedTrackState**:
播放器层"当前选中轨道"的状态快照。`videoTrackId` / `audioTrackId` / `subtitleTrackId` 在所有边界（事件、UI、`select*` 入参、回写 `TrackSelectionRepository`）都是 datasource id；mpv ordinal 不出现在此类型（见 [轨道 ID 统一 ADR-0028](docs/adr/0028-stage-6-track-selection-id-unification.md)）。
_Avoid_: TrackSelection（易与 `UserTrackSelection` 混淆）

### 轨道选择

**UserTrackSelection**:
用户对某 media 的轨道选择偏好（视频/音频/字幕 track id），持久化在 `TrackSelectionRepository`，key 为 `serverId + mediaId`。track id 是 datasource 层稳定 id（如 Emby `MediaStream.Index` 字符串化），不是 mpv ordinal。
_Avoid_: TrackPreference, TrackSettings

**PlaybackTarget**:
给定一个 series，用户应继续播放的 episode。由 `ResolvePlaybackTargetUseCase` 计算：取该 series 所有 episodes 中 `WatchedState.lastPlayedDate` 最大且非 `Watched` 的集；无记录则第 1 季第 1 集。电影返回自身。
_Avoid_: ResumeTarget, NextEpisode

**TrackChangeOrigin**:
`PlayerEvent.TracksChanged` 事件的来源标记。`User` 表示用户主动切轨（点 UI），`System` 表示 resolver 自动选轨或 mpv 运行时变更。只有 `User` 触发 `UserTrackSelection` 回写——避免 resolver 自动选轨被固化为用户选择。

### 演职人员

**PersonRef**:
跨服务器定位一个演职人员的引用，由 `serverId`、Emby 人物 `personId` 和人物 `name` 共同组成，并作为可序列化路由参数进入 `AppRoute.PersonDetails`。`personId` 用于稳定寻址与作品查询，`name` 用于 Emby 人物详情接口，不作为唯一身份。
_Avoid_: ActorRef, CreditRef

**PersonDetail**:
演职人员详情，包含人物简介、图片、外部 provider ID，以及该人物参与的电影和剧集。参与的电影和剧集使用 `MediaItem` 表达；外部 provider ID 复用 `ExternalIdSource`，不建立人物专用 provider 词表。
_Avoid_: ActorDetail, CastDetail

### 主题系统

**ThemeMode**:
用户选择的全局主题模式，三态枚举 `Light` / `Dark` / `Auto`。`Auto` 表示运行时跟随系统深浅模式（由 `SystemAppearanceProvider.isSystemInDarkTheme` 决定取浅色或深色基础方案）。持久化在 `SettingsRepository`，key 为 `theme_mode`。
_Avoid_: DarkMode（混淆用户模式选择与系统深浅状态）

**SystemAppearanceProvider**:
平台系统外观抽象：`isSystemInDarkTheme: StateFlow<Boolean>` 与 `systemAccentColorArgb: StateFlow<Long?>`；强调色为 packed ARGB，由 UI 转 Color，null 表示能力不可用等真实缺失。旧 `StateFlow<Color?>` 是早期草图，不向 platform-api 引入 Compose 依赖。具体平台实现与可用性见 [平台能力](docs/architecture/platform-capabilities.md)。
_Avoid_: ThemeProvider（混淆系统外观与用户主题偏好）

**ThemePalette**:
用户选择的预设色板及其种子，与系统强调色共同构成全局色源选项，不等于生成后的完整 ColorScheme。具体字段、默认值和互斥/不可用处理只在 [主题规范](docs/development/ui/theme.md) 与实现中维护，本词条不复制数量和平台类型草图。
_Avoid_: ColorScheme（那是生成结果，不是用户选择项）

**resolveColorScheme**:
`ui/foundation` 中的纯函数，把 `(mode, systemInDark, seed: Color?, amoled)` 解析为最终 `ColorScheme`。职责：mode + systemInDark 选 Light/Dark 基础方案 → 种子色经 material-color-utilities 生成 tonal 色板覆盖基础方案 → `amoled` 且最终为 Dark 时把 `background`/`surface` 派生为 `Color.Black`。无副作用、可单测。调用方（app-shell、场景覆盖）负责收集输入流并调用此函数。
_Avoid_: YanamixTheme（那是 Composable 薄壳入口，不是解析逻辑）

**YanamixTheme**:
Compose 主题薄壳，接收已解析的 ColorScheme 并应用 MaterialTheme；解析由调用方经 resolveColorScheme 完成。场景种子作用域及播放器例外见主题规范，不能把早期“只包 Route 子树”解释为当前整棵导航壳的覆盖边界。
_Avoid_: ThemeEntry（无新增信息）

**CoverColorExtractor**:
commonMain 接口，从任一 `ImageBitmap` 提取主色 `Color?`。Android actual 用 `androidx-palette`（androidMain only）；Desktop actual 用 material-color-utilities 的 `Quantizer` 自实现。提取结果作为种子色经 `resolveColorScheme` 生成对应子树 `ColorScheme`。**详情页动态主题**（`detailDynamicThemeEnabled = true`）对封面取色、**媒体库动态主题**（`libraryDynamicThemeEnabled = true`）对 `RecommendationPager` 当前页 primary backdrop 取色，两者共用同一接口。
_Avoid_: Palette（混淆取色器与预设调色板 ThemePalette）

**LibraryDynamicTheme**:
媒体库内容驱动的场景种子，与详情动态主题开关独立。它不是仅覆盖 LibraryRoute 的局部主题；当前作用域、主导图选择、种子保留和全色板过渡统一见 [主题规范](docs/development/ui/theme.md)。旧“吸附稳定后取色 / 300ms / 仅子树”的实现描述不再作为当前契约。
_Avoid_: DynamicLibraryTheme, LibraryPalette（易与 ThemePalette 混淆）

**AppearanceSettings**:
外观设置子页面，`AppearanceSettingsRoute` push 路由，从 `SettingsScreen` 顶部入口 row 进入。子页面顶栏标题「外观」，内部按三段式排布：主题模式（Level 1）/ 主题色（Level 2 双字段互斥：系统强调色开关 + 调色板网格）/ 动态主题（Level 3：媒体库 + 详情页）/ 深色模式（AMOLED）。Settings 入口 row 副标题按当前配置动态拼接摘要。归属 `feature/settings` 模块内部子路由，不新增顶层目的地。
_Avoid_: ThemeSettings（外观范围可能扩展到字体 / 密度 / Shape，不局限于主题）
