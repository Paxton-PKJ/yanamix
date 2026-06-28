# Yanamix

Yanamix 是一个 Kotlin Multiplatform + Compose Multiplatform 媒体播放应用，优先支持 Emby 媒体服务器，覆盖 Android 手机/平板/TV 与 Windows/Linux 桌面。本上下文定义播放管线与轨道选择相关的核心领域术语。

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
