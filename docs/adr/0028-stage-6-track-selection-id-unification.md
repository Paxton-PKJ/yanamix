# ADR-0028 Stage 6 Player Track Selection ID Unification and Details Reverse-Sync

播放器轨道选择的 id 空间统一与详情页反向同步。取代 ADR-0023 的"mpv ordinal → datasource id 反向映射"决策。

## Status

Accepted（2026-06-28）。Supersedes ADR-0023 §"mpv ordinal → datasource id 反向映射在 backend 内部"。

## Context

ADR-0023 让 mpv backend 把 `PlayerTracks` 的 track id 改写成 mpv ordinal（`"1"/"2"/...`、外挂字幕 `"external:<id>"`），发 `PlayerEvent.TracksChanged` 时再把 `selected` 反查回 datasource id。这导致同一事件里：

- `tracks` 列表是 **mpv ordinal**；
- `selected` 是 **datasource id**。

overlay 选轨器高亮判定是 `selected.subtitleTrackId == track.id`，两个 id 空间必然错位——“正在播放的轨是对的，但选轨器高亮对不上”。详情页全程用 datasource id（resolver 产出 → 存 `TrackSelectionRepository`），与播放器内的 ordinal tracks 也对不齐。

此外 `toMpvOrdinalIdMap` 仅当一组 id 全为纯数字时才建立映射，否则返回空表、直接旁路原 id。datasource id 一旦非纯数字（部分 Emby id 形态），`vid/aid/sid` 就被塞入非 ordinal 值，mpv 选轨失败——即“选轨失效”。

## Decision

**datasource id 在所有 `PlayerEvent` / overlay / `MediaPlayer.select*()` 边界保持规范 id。** mpv ordinal 仅存在于引擎设置 `aid/vid/sid` 属性的调用点。

- `MpvMediaLoader` 不再改写 `tracks` / `selectedTracks` 的 id；它们携带 datasource id 原样下传。改为构建三张正向映射 `datasource id → mpv ordinal`（视频 / 音频 / 内封字幕各一），放在 `MpvLoadRequest.{video,audio,subtitle}DatasourceToMpvId`。映射仅在该组 id 全为纯数字时建立（mpv 按容器内顺序编号，Emby 数字 stream index 排序即复现该编号）；否则为空，datasource id 原样传给 mpv。
- 外挂字幕没有 ordinal：选择走 `sub-add ... select`，`MpvSubtitleSelection.trackId` 为 null。`mpvSubtitleId(datasourceId)` 对外挂返回 null，正好驱动 sub-add 分支。
- `MpvMediaPlayer.select{Audio,Video}Track` / `selectSubtitleTrack` 接收 datasource id，向引擎传翻译后的 ordinal，但 `selectedTracks` 与 `TracksChanged.selected` 仍存 datasource id。
- 引擎 `applyInitialTrackSelectionLocked` 用同样的正向映射设置初始 `vid/aid/sid`。
- `MpvEventAdapter` 不再反查；引擎发的 `Tracks` 事件本就由 load request 构造，tracks 与 selected 都已是 datasource id，直接透传。
- `PlayerEvent.TracksChanged.containsUnmappedTracks` 删除：selected 永远是经校验的 datasource id，不存在“查不到”的情况。`PlayerPlaybackEventBridge` 在 `origin == User` 时直接回写。

**Why:** 单一 id 空间是双向同步与高亮正确的根。正向映射收在引擎调用点，public API 只表达 datasource 语义（符合 ADR-0015），mpv ordinal 不外泄；非数字 id 时退化为透传，不再静默失效。

**Rejected alternative:** 全部用 ordinal、仅在持久化边界（bridge → repository）反查回 datasource id。被否决：bridge 不持有 load 期的映射表，需额外跨层传递；且 overlay/详情页仍要处理 ordinal，无法与详情页 datasource id 对齐。

## 详情页反向同步

`TrackSelectionRepository` 新增 `observe(ref): Flow<UserTrackSelection?>`：订阅时发当前值，之后每次对同一 ref 的 `set` 再发一次。`RealTrackSelectionRepository` 与 `FakeTrackSelectionRepository` 用一个 `MutableSharedFlow<MediaRef>` 写信号驱动重读。`DetailsStateHolder` 订阅它，在 tracks 已解析后把外部（播放器内）写入的选择并入 `selectedTracks`，无需重新进入详情页。

**Why:** 播放器内选轨经 bridge 写 repository（正向已通），但详情页只在进入/换季时读一次。订阅让“播放器内改轨 → 详情页同步高亮”闭环。`observe` 放 domain 接口（`shared/domain` 因此引入 `kotlinx-coroutines-core`，与 `platform:api` 暴露 `StateFlow` 同例）。

**Rejected alternative:** 从播放器返回详情页时重新 `resolveTracks()` 读一次。被否决：依赖返回时机能触发重读，且详情页 state holder 若存活不会重读，体验不可靠。

## Impact

- `video-player-api`：`PlayerEvent.TracksChanged` 删除 `containsUnmappedTracks`。
- `video-player-backend-mpv`：`MpvLoadRequest` 字段由 `*OrdinalToOriginalId`（反向）改为 `*DatasourceToMpvId`（正向）；`MpvMediaLoader` 重写（不再改写 track id，新增 `mpvAudioId/mpvVideoId/mpvSubtitleId` 翻译扩展）；`MpvMediaPlayer` / `MpvEventAdapter` / `WindowsMpvEngine` / `AndroidMpvEngine` 在 `aid/vid/sid` 调用点翻译；删除 `toDatasourceSelection` / `MpvReverseMappedSelection`。
- `domain`：`TrackSelectionRepository` 新增 `observe`；模块引入 `kotlinx-coroutines-core`。
- `data`：`RealTrackSelectionRepository` / `FakeTrackSelectionRepository` 实现 `observe`。
- `feature/details`：`DetailsStateHolder` 订阅 `observe` 做反向同步。
- ADR-0023 对应段落标记 Superseded。

## Verification

- `video-player-backend-mpv` 单测：load 保持 datasource id 并派生正向映射；select 把 datasource id 翻译成 ordinal 传引擎、事件 selected 仍是 datasource id；外挂字幕走 sub-add（trackId=null）。
- `RealTrackSelectionRepositoryTest`：`observe` 初始发值 + 同 ref 写后重发、忽略他 ref 写。
- 真机 mpv：进入播放器外部选轨优先加载且高亮一致、播放器内切轨后详情页同步、切轨高亮正确、选轨生效（含非数字 id）——按 stage-follow-ups 留待真机验证。
