# Yanamix

Yanamix 是一个 Kotlin Multiplatform + Compose Multiplatform 媒体播放应用，优先支持 Emby 媒体服务器，覆盖 Android 手机/平板/TV 与 Windows/Linux 桌面。本上下文定义播放管线、轨道选择与主题系统相关的核心领域术语。

## Language

### 播放管线

**DatasourcePlayback**:
datasource 层协商出的播放候选，包含 source 列表、可选 track 与 playSessionId。顺序与内容反映 datasource 原始意图（如 Emby 的 direct/transcode 优先级、全局流索引）。
_Avoid_: PlaybackInfo（Emby DTO 名，易与 Emby PlaybackInfo 请求混淆）

**PlayerMedia**:
resolver 加工后给播放器的就绪指令，已选默认 source、已按用户偏好重排 track、已注入播放器能力约束。`PlayerMedia.tracks` 中的 track id 是 datasource 层稳定 id。
_Avoid_: PlaybackInfo

**PlayerMediaSource**:
`PlayerMedia` 内的单个播放源。track id 始终是 datasource id——从 resolver 产出到公共 API（`PlayerTracks`、`SelectedTrackState`）再到 overlay 全程一致。mpv ordinal 仅在 mpv backend 设置 `aid/vid/sid` 的调用点由 `MpvLoadRequest` 的正向映射临时翻译，不进入任何事件或 UI（见 ADR-0028）。
_Avoid_: MediaSource（Emby DTO 名）

**SelectedTrackState**:
播放器层"当前选中轨道"的状态快照。`videoTrackId` / `audioTrackId` / `subtitleTrackId` 在所有边界（事件、UI、`select*` 入参、回写 `TrackSelectionRepository`）都是 datasource id；mpv ordinal 不出现在此类型（见 ADR-0028）。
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
平台抽象，暴露系统级外观状态：`isSystemInDarkTheme: StateFlow<Boolean>`（系统当前深浅模式，总有确切值）与 `systemAccentColor: StateFlow<Color?>`（系统强调色，`null` 表示不支持 / 读取失败）。Android 用 `UiModeManager` + `dynamicColorScheme`；Windows 读注册表 `DWM\AccentColor`；Linux 不实现，返回默认浅色与 `null`。`feature` 不直接依赖，由 `app-shell` 组合注入。
_Avoid_: ThemeProvider（混淆系统外观与用户主题偏好）

**ThemePalette**:
预设调色板枚举，12 组，每组携带一个种子色 `seed: Color`。Level 2 色源之一，与 `dynamicColorEnabled`（系统强调色开关）**双字段互斥**：同一时刻只有一个生效。用户点某个调色板 → 自动 `dynamicColorEnabled = false`；开系统强调色开关 → 保留 `selectedPalette` 不清空。当 `dynamicColorEnabled = false` 或 `SystemAppearanceProvider.systemAccentColor == null` 时生效。种子色经 `resolveColorScheme` 纯函数生成完整 `ColorScheme`。持久化 key 为 `selected_palette`，默认 `Blue`。
_Avoid_: ColorScheme（那是生成结果，不是用户选择项）

**resolveColorScheme**:
`ui/foundation` 中的纯函数，把 `(mode, systemInDark, seed: Color?, amoled)` 解析为最终 `ColorScheme`。职责：mode + systemInDark 选 Light/Dark 基础方案 → 种子色经 material-color-utilities 生成 tonal 色板覆盖基础方案 → `amoled` 且最终为 Dark 时把 `background`/`surface` 派生为 `Color.Black`。无副作用、可单测。调用方（app-shell、场景覆盖）负责收集输入流并调用此函数。
_Avoid_: YanamixTheme（那是 Composable 薄壳入口，不是解析逻辑）

**YanamixTheme**:
Compose 主题薄壳，只接收一个已解析好的 `ColorScheme` 并应用 `MaterialTheme`。不内聚优先级链、不内聚 light/dark 判定、不内聚 AMOLED 派生——所有解析由调用方经 `resolveColorScheme` 完成。场景覆盖（播放页强制深色、详情页封面取色）通过在子树再包一层 `YanamixTheme` 传不同 `ColorScheme` 实现，退出子树自然恢复全局。
_Avoid_: ThemeEntry（无新增信息）

**CoverColorExtractor**:
commonMain 接口，从任一 `ImageBitmap` 提取主色 `Color?`。Android actual 用 `androidx-palette`（androidMain only）；Desktop actual 用 material-color-utilities 的 `Quantizer` 自实现。提取结果作为种子色经 `resolveColorScheme` 生成对应子树 `ColorScheme`。**详情页动态主题**（`detailDynamicThemeEnabled = true`）对封面取色、**媒体库动态主题**（`libraryDynamicThemeEnabled = true`）对 `RecommendationPager` 当前页 primary backdrop 取色，两者共用同一接口。
_Avoid_: Palette（混淆取色器与预设调色板 ThemePalette）

**LibraryDynamicTheme**:
媒体库动态主题，作用于 `LibraryRoute` 子树的场景动态主题覆盖。开启后种子色跟随 `RecommendationPager` 当前页 primary backdrop 变化（非 logo）；翻页吸附稳定后触发取色，`animateColorAsState` 300ms 缓动过渡；取色失败 / 图未加载完成时保留上一次成功种子色，不回退全局主题。与 `DetailDynamicTheme` 平级独立，与 Level 2 色源（`dynamicColorEnabled` / `selectedPalette`）独立并存。持久化 key `library_dynamic_theme_enabled`，默认 `false`（opt-in 增强）。
_Avoid_: DynamicLibraryTheme, LibraryPalette（易与 ThemePalette 混淆）

**AppearanceSettings**:
外观设置子页面，`AppearanceSettingsRoute` push 路由，从 `SettingsScreen` 顶部入口 row 进入。子页面顶栏标题「外观」，内部按三段式排布：主题模式（Level 1）/ 主题色（Level 2 双字段互斥：系统强调色开关 + 调色板网格）/ 动态主题（Level 3：媒体库 + 详情页）/ 深色模式（AMOLED）。Settings 入口 row 副标题按当前配置动态拼接摘要。归属 `feature/settings` 模块内部子路由，不新增顶层目的地。
_Avoid_: ThemeSettings（外观范围可能扩展到字体 / 密度 / Shape，不局限于主题）
