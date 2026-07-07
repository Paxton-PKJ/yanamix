# ADR-0029：Stage 6 播放器内集导航与集名标签

- 状态：Accepted
- 日期：2026-06-28
- 关联：[[0027-stage-6-player-fullscreen]]、[[0028-stage-6-track-selection-id-unification]]

## Context

播放器 overlay 此前只有播放/暂停、轨道与清晰度选择、全屏与退出。用户希望在 overlay 上：

1. 提供「上一集 / 下一集」按钮，直接在播放器内切换同剧集的相邻集。
2. 在进度条左上方展示当前集的 `SxxExx · 集名`（电影只展示标题、不含 SE 前缀）。

播放器层（`PlayerRoute` → `VideoPlayerUi` → `PlatformPlayerSurfaceContent` → `PlayerOverlayContent`）此前只接收单个 `mediaRef` 与 `PlayerMedia`，`PlayerMedia` 不携带任何剧集上下文，overlay 无从得知相邻集或集号。

## Decision

### 1. 换集方式：同播放器实例原地重载（不重建播放器）

> v2（2026-06-28，本节取代 v1 的「替换路由触发整套 PlayerRoute 重建」）。v1 实测有两个问题：
> (1) 替换路由后 `PlayerRoute` 把 `player/prepared` 置空，`VideoPlayerUi` 连同已绑定的 surface 与
> 桌面原生全屏控制器 (`Win32PlayerFullscreenController`) 一起卸载重建 —— 原生 canvas 退出全屏，但
> app-shell 的 `playerFullscreen` 仍为 true，表现为「全屏退出、变成无侧边栏的窗口态」；
> (2) 整机重建播放器有可见的反复加载闪烁，连看观感差。

切换相邻集时**保持同一个 `MediaPlayer` 实例存活**，只对它再次 `load(新集 media)`（mpv `loadfile ...
replace` 原地换源），不重建播放器、不重绑 surface、不重置全屏。

- `PlayerRoute` 重构为两段生命周期：
  - 播放器生命周期 `LaunchedEffect(Unit)`：`createPlayer()` 一次，进入时创建、退出 dispose 时
    `release()`；单条长驻 event 收集器把事件转发给「当前」session bridge。
  - 媒体生命周期 `LaunchedEffect(mediaRef, resume, player)`：首次进入与每次换集都先 `close()` 旧
    session bridge（上报旧集 stop、清理 session，避免重复上报），再 `prepare()` 新集；**在 `load()`
    之前**先发布新 `media` 与新 session bridge，然后在既有 player 上 `load()` + resume seek。
- 切集后 UI 每集状态的所有权（v2.2，2026-06-28，取代 v2.1 的「靠发布顺序避免 re-key 抹除」）：
  `VideoPlayerUi` 的每集状态（`position` / `tracks` / `selected` / `buffering` /
  `hasRenderedFirstFrame`）**不再用 `remember(media)` 重键**，改为稳定 `remember{}`，由长驻事件收集器
  `LaunchedEffect(player)` 独占所有权。根因：收集器只在 `player` 变化时重启，而原地切集复用同一
  player，收集器持续向**首次组合时捕获的旧 `MutableState`** 写入；若状态用 `remember(media)` 重键，
  切集会把组合侧换成新的 `MutableState`，收集器仍写旧的 —— 表现为切集后进度条、选轨器、已播时长、
  全屏遮黑门控全部冻结在复位值（集名因直接读 `media` prop 而正常）。修复：收集器在
  `StateChanged→Loading`（mpv 每次 loadfile 都发，含原地）时把全部每集状态复位到新集基线
  （`rememberUpdatedState(media)` 提供基线），随后的 `TracksChanged` / `PositionChanged` /
  `FirstFrameRendered` 在**同一收集器协程**内按序细化，复位与更新严格有序、无双真相源竞态。进度上报
  为另一收集器（bridge），本就随切集重建、读 `eventBridge` 实时值，属同一「过期 vs 实时」根因，修后
  进度条恢复即正常。
- 导航仍用 `AppNavigationState.replaceCurrent(Player(episodeRef, resume=true))`：它只替换当前路由
  的 `mediaRef`、**不压栈**。新旧路由同为 `AppRoute.Player`，`PlayerRoute` 在 `when` 中保持同一
  composable 身份，故 `remember` 的 player/surface/全屏状态全部存活；仅 `mediaRef` 变化触发媒体
  生命周期 effect 原地换源。连看多集后按返回直接回详情页。
- 新集按 `resume = true` 进入，直接从历史位置开始。autoplay 不依赖再次 `SurfaceChanged`（surface
  已绑定）：mpv `desiredPaused` 在首次 play 后保持 false，原地 `load` 后自动续播。
- 切集即时停止 + 缓冲态 + 无起点闪帧（v2.3，2026-06-28）：
  - **旧集立即停**：媒体生命周期 effect 一进入（`prepare()` 网络往返之前）若已有在播集就先
    `MediaPlayer.stop()`，避免旧集在 prepare 期间继续播放。
  - **切集中缓冲态**：`PlayerRoute` 持一个 `switching` 标志，从停旧集起到新集 `load()` 返回止为
    true，经 `VideoPlayerUi(loadingOverride=)` OR 进 `buffering`，让 overlay 在整个 prepare 窗口显
    缓冲转圈（此时播放器自身状态为 Stopped、不会自发显示）。
  - **无起点闪帧**：`MediaPlayer.load(media, startPosition)` 新增可选起播位置，一路透传到
    `MpvLoadRequest.startPosition`，引擎 `executeLoadLocked` 用它设 mpv `start=` 选项。首播与切集都
    走 `load(startPosition=resume)`、删除独立的 `seek()`，彻底消除 post-load seek 的「先放帧0再跳」
    闪帧。旧的 `pendingSeek→start=` 路径保留为「load 在 surface 绑定前被延迟、seek 先入队」场景的回
    退。`start` 每次 load 都设确定值（resume 秒数，否则 `none`），陈旧 resume 不会泄漏到后续换源。

### 2. 集上下文数据：后端一次性接入整个兄弟集列表

`prepare()` 已为 resume/logo 抓取一次 `detail`。对 Episode，额外用其 `seriesId` 拉一次 series detail，取 `episodes` 列表，算出当前集下标，组装成 `PlayerEpisodeContext` 随 `PreparedPlayback.media` 返回。

- `MediaDetail` 新增 `seriesId: MediaId?`（Emby `SeriesId`，经 DTO/mapper 透传）。
- 播放器 API 新增 `PlayerEpisodeContext(episodes, currentIndex)` 与 `PlayerEpisode(id, title, seasonNumber, episodeNumber)`；`PlayerMedia.episodeContext` 承载。
- 播放器层不引入 domain id：`PlayerEpisode.id` 是不透明字符串，`PlayerRoute` 在用户换集时用它 + 当前 server 还原成 `MediaRef`。

理由：考虑到后续要在 overlay 增加「选集列表」，一次性把整个列表接入，prev/next 即 `currentIndex ± 1`，未来选集列表零新管道复用。失败（无 seriesId、series 拉取失败、列表为空、当前集不在列表）一律降级为 `episodeContext = null`，不阻塞播放。

### 3. UI 行为

- 集名标签：Episode 为 `SxxExx · 集名`（集号缺失时退化为仅集名 / 仅 SE 可用部分）；电影为标题（无 SE 前缀）；都缺时不显示。位于进度条上方左侧。
- prev/next 按钮：仅在 `episodeContext != null`（剧集）时显示这对按钮；电影完全隐藏。首集「上一集」、末集「下一集」置灰禁用、不循环（对应的 command 传 null）。

## Consequences

- Episode 进入播放器会多一次 series detail 请求（仅 Episode；Movie 不变）。
- 详情页→播放器导航参数不变（仍只传 `mediaRef`），集上下文在 data 层装配，符合现有边界。
- `video-player-api` 新增的剧集模型为后续 overlay 选集列表、跨集连播策略预留唯一数据入口。
- v2：换集不再重建播放器，桌面原生全屏在切集后保持；切集无整机重载闪烁。代价是 `PlayerRoute`
  生命周期拆成 player（长驻）+ media（随 `mediaRef` 重跑）两段，session bridge 在每次换集时显式
  `close()` 再新建，确保旧集 stop 上报且不重复。

## Follow-ups

见 `docs/stage-follow-ups.md` Stage 6：真机验证 prev/next 换集、集名标签、首/末集置灰、返回回详情页、连播 resume。
