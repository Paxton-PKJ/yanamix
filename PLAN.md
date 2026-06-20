# 媒体详情页布局重构计划

## Summary

按用户要求重排详情页：删除 hero 海报与右侧简介；用 Logo 艺术字（无则纯文本）作媒体名叠加在 hero 居中偏下；名下一行左对齐展示分级·年份·评分，换行展示标签；再下一行横向排布播放按钮、分割线、视频/音频/字幕轨道选择器；播放按钮按续播记录显示"播放 季1-集1"或"继续 季x-集x"并以背景长度表示进度；集卡片（横向，带海报、时长、播放状态、未播完进度条与剩余时间）排在季卡片（横向带海报）上方；默认展示最新播放记录所在季，切季联动集与简介。

该变更跨 domain / datasource / data / feature / 播放契约，属 Stage Plan 中变更：需新增 ADR-0023、更新 Stage 8 plan Revision History，并同步 stage-follow-ups。导航 route 契约（`AppRoute.Player(ref, resume)`）不变；轨道选择经持久化层在 prepare 时注入，无需改 route 参数。

本计划经 grilling 会话校准，架构决策见 ADR-0023，领域术语见 `CONTEXT.md`。

## 关键决策（grilling 确认）

- 轨道选择持久化 key = `serverId + mediaId`。`mediaId` 来自 Emby `Item.Id`，服务器重扫可能失效；失效时回退 resolver 默认逻辑，不伪造成功。
- 轨道选择在详情页和播放器内都是发生点。播放器内改轨道经 `PlayerEvent.TracksChanged` 回写 `TrackSelectionRepository`。
- `TracksChanged` 新增 `origin: TrackChangeOrigin`（`User` / `System`），只有 `User` 触发回写——避免 resolver 自动选轨被固化为用户选择。见 ADR-0023。
- mpv ordinal → datasource id 反向映射在 `video-player-backend-mpv` 内部完成，`TracksChanged.selected` 出 backend 边界即 datasource id。见 ADR-0023。
- `ResolvePlaybackTargetUseCase` 独立于 `PlaybackUseCase`，依赖 `MediaRepository`，供详情页和未来"继续观看"共用。见 ADR-0023。
- `PlaybackUseCase.resolvePlayback(ref)` 新方法：不开会话、不读 resume，读 `TrackSelectionRepository` + resolver.resolve，供详情页预览轨道。
- resolver 有 `userSelection` 时直接覆盖 `selectedTracks`，不再走语言偏好/isDefault；`userSelection == null` 时走"语言偏好 > isDefault"（详情页首次预览场景）。
- 续播目标 = 该 series 所有 episodes 中 `WatchedState.lastPlayedDate` 最大且非 `Watched` 的集；无记录则第 1 季第 1 集；电影返回自身。
- 一次性完整实现（domain→datasource→data→feature→player 联调），最后统一构建测试。

## 实现变更

**Domain 模型扩展（additive）**
- `MediaDetail`：新增 `contentRating: String?`（分级，Emby OfficialRating）、`communityRating: Double?`（评分，CommunityRating）、`genres: List<String>`（标签）。这三个是 domain 通用字段，非 Emby 特有。Logo 复用现有 `images` 中 `MediaImageKind.Logo`（取自 series 级），不新增字段。
- `SeasonSummary`：新增 `images: List<MediaImage>`（只映射 `Primary` 季海报）、`overview: String?`。
- `EpisodeSummary`：新增 `images: List<MediaImage>`（只映射 `Primary` 集缩略图）、`watchedState: WatchedState?`、`overview: String?`。
- `WatchedState`：新增 `lastPlayedDate: kotlin.time.Instant?`（来自 Emby `UserData.LastPlayedDate`，用于续播目标判定）。
- 新增 `UserTrackSelection(videoTrackId, audioTrackId, subtitleTrackId: String?)` 与 `TrackSelectionRepository` 接口：`suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?>`、`suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit>`（data 层据 session 解析 userId，按 server+user+mediaId 持久化）。track id 是 datasource 层稳定 id，不是 mpv ordinal。

**Emby datasource**
- `EmbyBaseItemDto` 新增 `OfficialRating`、`CommunityRating`、`Genres` 字段。
- mapper：`toMediaDetail` 映射 contentRating/genres/communityRating；`toSeasonSummary`/`toEpisodeSummary` 新增 `images`（各自只映射 `Primary`，不写专用 image mapper，缺失 kind 返回空）与 `overview`；episode 映射 `watchedState`（含 `lastPlayedDate`）；`toWatchedState` 补 `lastPlayedDate` 解析。seasons/episodes 请求已含 `ImageTags`+`EnableUserData`，无需改 query。
- 更新对应 fixture/contract 测试。

**Playback resolver 与 UseCase**
- `PlaybackResolver.resolve` 增参 `userSelection: UserTrackSelection?`；`userSelection != null` 时 `selectedTracks` 直接用 `userSelection` 的 id 构造，不走语言偏好/isDefault；`userSelection == null` 时走"语言偏好 > isDefault"。
- `RealPlaybackUseCase.prepare` 读取 `TrackSelectionRepository.get(ref)` 并传入 resolver；`PlayerRoute` 契约不变。
- 新增 `PlaybackUseCase.resolvePlayback(ref): DomainResult<PlayerMedia>`（不开会话，不读 resume）：datasource.playback → 读 `TrackSelectionRepository.get(ref)` → resolver.resolve(playback, preference, capabilities, userSelection) → 返回 `PlayerMedia`。方法名用 `resolvePlayback` 以区别于 `PlaybackResolver.resolve`。
- 新增 `ResolvePlaybackTargetUseCase`（`shared/data`），依赖 `MediaRepository`，签名 `suspend fun resolve(ref: MediaRef): DomainResult<MediaRef>`：输入 series ref，遍历 `MediaDetail.episodes` 取 `lastPlayedDate` 最大且非 `Watched` 的 episode ref；无记录返回第 1 季第 1 集；电影返回自身。
- `PlayerPlaybackEventBridge` 构造函数增加 `media: PlayerMedia` 参数；监听 `PlayerEvent.TracksChanged`，只在 `origin == User` 且 `containsUnmappedTracks == false` 时回写 `TrackSelectionRepository.set(ref, ...)`，`selected` 直接用（已是 datasource id）。

**Data 层**
- 新增 `RealTrackSelectionRepository`（SettingsStore JSON，key=`trackSelection.<serverId>.<userId>`，value=Map<mediaId, UserTrackSelection>）。
- 新增 `RealResolvePlaybackTargetUseCase`。
- `DataModule` 注册两者；Fake 实现供预览/测试。
- `CachingMediaRepository`/`RealMediaRepository` 透传新字段。

**video-player-api 公共契约变更**
- `PlayerEvent.TracksChanged` 新增 `origin: TrackChangeOrigin` 与 `containsUnmappedTracks: Boolean`。
- 新增 `enum class TrackChangeOrigin { User, System }`。
- `video-player-backend-fake` 同步实现：fake 不规范化 id，直接用 datasource id；`origin` 按调用来源区分（`selectAudioTrack` 等 → `User`，load → `System`）；`containsUnmappedTracks` 恒为 `false`。

**video-player-backend-mpv 内部变更**
- `MpvMediaLoader` 保留 `ordinalToOriginalId: Map<String, String>`（mpv ordinal → datasource id），传给 `MpvMediaPlayer`。
- `MpvEventAdapter` 发 `TracksChanged` 前用 map 反查 `selected` 的 track id；查不到的保留 mpv ordinal 并设 `containsUnmappedTracks = true`。
- `MpvMediaPlayer` 响应 `selectAudioTrack`/`selectSubtitleTrack`/`selectVideoTrack` 时发 `TracksChanged(origin = User)`；响应 mpv property 观察（load 时自动设置）时发 `TracksChanged(origin = System)`。

**Details feature（主要改动 `DetailsScreen` / `DetailsStateHolder` / `DetailsPlaybackTarget`）**
- `DetailsStateHolder` 新增依赖 `ResolvePlaybackTargetUseCase`、`PlaybackUseCase`、`TrackSelectionRepository`；持有：`selectedSeasonNumber`、当前播放目标 `MediaRef`、解析出的 `PlayerMedia`（含轨道）、`UserTrackSelection`（当前选中轨道）。
- 初始化：调 `ResolvePlaybackTargetUseCase.resolve(ref)` 拿续播目标 episode ref → 选季 = 续播目标所在季 → 调 `PlaybackUseCase.resolvePlayback(targetRef)` 预览轨道。电影无季逻辑，直接 `resolvePlayback(ref)`。
- 播放目标：续播目标即 `ResolvePlaybackTargetUseCase` 返回的 ref。
- 轨道选择器初始值取自 `resolvePlayback` 输出的 `selectedTracks`；用户切换 → 更新本地状态 + `TrackSelectionRepository.set`。
- 切季：重算集列表、简介、播放目标（选中季内续播集或第 1 集），重新 `resolvePlayback`（取消上一次未完成的 Job）。
- `resolvePlayback` 失败时：轨道区显式报错（`tracksError: String?`，不伪造空轨道列表），播放按钮仍可用（点击播放时 `prepare` 重新请求）。
- `DetailsScreen` 重排：
  - `DetailsHeroBackdrop`：移除海报与右侧简介叠加；保留 backdrop + 渐变；媒体名居中偏下——有 Logo 图片（取自 series 级 `MediaDetail.images` 中 `MediaImageKind.Logo`）则显示 Logo（`ContentScale.Fit`，限宽），否则纯文本 `title`。季/集级 `images` 不参与 Logo 渲染。
  - 名下一行：`contentRating · productionYear · communityRating`（缺失项省略），左对齐。
  - 换行：genres 标签横排（复用 wrapper），左对齐。
  - 下一行：`YanamixButton`(播放) + `HorizontalDivider`(竖向) + 视频轨选择器(>1 条才显示) + 音轨选择器 + 字幕轨选择器(含"关闭")。轨道选择器用 foundation wrapper（如 `YanamixSegmentedControl` 或菜单），过壳。
  - 播放按钮文案：无记录→`播放 季1 - 集1`（剧集）/`播放`（电影）；有续播→`继续 季x - 集x`/`继续`，按钮背景按 `position/duration` 百分比填充（duration 缺失则不填）。
  - 集卡片横排（`YanamixMediaRail`）：集缩略图（`EpisodeSummary.images` Primary） + 标题 + 时长 + 播放状态（已播/未播完）；InProgress 卡片叠加进度条 + 剩余时间（duration-position）。点击播放该集。
  - 季卡片横排：季海报（`SeasonSummary.images` Primary） + 季标题；选中态高亮；点击切季。
  - 简介：显示选中季 overview，无则 series overview。
  - 收藏按钮保留（移到合适位置，如轨道行旁或名下行末）。

**测试**
- domain contract test：新字段默认值。
- Emby mapper/fixture 测试：contentRating/genres/communityRating、episode/season images+watchedState+lastPlayedDate。
- resolver 测试：`userSelection != null` 直接覆盖；`userSelection == null` 走"语言偏好 > isDefault"。
- `RealTrackSelectionRepository` 持久化读写测试。
- `RealResolvePlaybackTargetUseCase` 测试：续播目标判定（有记录/无记录/电影）。
- `PlayerPlaybackEventBridge` 测试：`origin == User` 回写、`origin == System` 不回写、`containsUnmappedTracks == true` 跳过回写。
- `MpvEventAdapter` 测试：`ordinalToOriginalId` 反查、查不到设 `containsUnmappedTracks`。
- `DetailsStateHolder` 测试：默认季判定、切季联动、播放目标与文案、轨道选择持久化、`resolvePlayback` 失败显式报错。
- 构建命令（Windows gradlew.bat）：`:shared:domain:allTests :datasource:emby:allTests :shared:playback:playback-resolver:allTests :shared:data:allTests :shared:video-player:video-player-api:allTests :shared:video-player:video-player-backend-mpv:allTests :shared:video-player:video-player-backend-fake:allTests :shared:feature:details:allTests :shared:feature:player:allTests`。

## 文档（AGENTS.md 中变更流程）

- 新建 `docs/adr/0023-stage-8-details-track-selection-and-layout.md`：记录轨道选择持久化契约、回写模型、`TrackChangeOrigin`、mpv ordinal 反向映射、`ResolvePlaybackTargetUseCase` 独立决策。
- 新建根 `CONTEXT.md`：记录 `DatasourcePlayback` / `PlayerMedia` / `PlayerMediaSource` / `SelectedTrackState` / `UserTrackSelection` / `PlaybackTarget` / `TrackChangeOrigin` 七个领域术语。
- 更新 `docs/stages/stage-8-ui-navigation-plan.md` Revision History（v1.44，引用 ADR-0023），在 P4 Details 段补"详情页布局与轨道选择"执行留痕。
- 更新 `docs/stage-follow-ups.md`：若有未阻塞本阶段但延后的项（如轨道选择的 TV 焦点体验）登记。

## Assumptions

- `mediaId` 来自 Emby `Item.Id`，服务器重扫可能失效；失效时轨道选择回退到 resolver 默认逻辑，不伪造成功。
- `lastPlayedDate` 来自 Emby `UserData.LastPlayedDate`，服务器未返回时为 null，续播目标回退到第 1 季第 1 集。
- 详情页 `resolvePlayback` 和点播放 `prepare` 各发一次 PlaybackInfo 请求——依据是用户在详情页可能改轨道选择，`prepare` 必须拿最新状态。
- `InProgress` 判定沿用 Emby `UserData.PlaybackPositionTicks > 0` 且 `Played=false`，不加本地阈值。
- mpv 运行时动态发现的新轨道（`ordinalToOriginalId` map 查不到）不回写 `TrackSelectionRepository`，`TracksChanged.containsUnmappedTracks=true` 时 bridge 跳过回写。
- 续播进度百分比 = `position/duration`；`duration` 缺失时不绘制进度填充。
- 集卡片"已播放"= `Watched`；"未播放完成"= `InProgress`（有 position 且未 Watched）显示进度条+剩余时间；"未播"= `Unwatched`。
- 视频轨选择器仅当视频轨 >1 时显示；字幕轨选择器始终显示（含"关闭"选项）；音轨选择器始终显示。
- 导航 route 契约不变；轨道选择不进入 `AppRoute.Player` 参数，经持久化层传递。
- 未引入任何无依据的超时/截断/上限/降级。
