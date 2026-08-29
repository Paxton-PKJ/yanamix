# ADR-0047: 详情页集卡片收藏/已看按钮与悬浮进度区

## Status

Accepted（2026-08-01，用户确认「全做，含领域字段+ADR」，批准新增领域字段与跨层实现）

## Context

详情页剧集 rail 的集卡片（`EpisodeCard`）原先只在图片底部贴边渲染一条进度条（InProgress）或右上角「已播放」文字角标（Watched），无法对单集做收藏 / 已看操作——这两个操作此前仅存在于详情主对象（`toggleFavorite` 作用于 `ref`、`toggleWatched` 作用于播放目标 `playbackTargetRef`）。

本次需求：
1. 集卡片进度条改为不接触左右 / 底部边缘的悬浮进度条；
2. 保留焦点态波浪切换，未观看部分（track）不波浪；
3. 与继续观看卡一致：进度条左上「已观看/总时长」、右上「剩余」纯文本（分:秒）+ 字体阴影；
4. 卡片左上角放集收藏按钮、右上角放集已看按钮。

其中 4 需要对**单集**做收藏 / 已看写操作。`EpisodeSummary` 已有 `watchedState`（可判定已看）但**无 `isFavorite` 字段**，因此需要新增领域字段并贯通 Emby mapper。此属 Stage 8 中变更（影响领域模型与数据映射），不改变导航、页面职责或聚合语义。

## Decision

### 1. 领域与数据映射

- `EpisodeSummary.isFavorite: Boolean = false`，与 `MediaDetail.isFavorite` 同构。默认 false 向后兼容，旧构造点无需改动。
- Emby `toEpisodeSummary` 从既有 `userData?.isFavorite ?: false` 映射（剧集列表查询 `seriesChildQueryParameters` 已带 `EnableUserData=true`，数据已在响应中，无需改查询）。

### 2. 每集收藏 / 已看切换（状态持有者）

- `DetailsStateHolder.toggleEpisodeFavorite(episodeRef)`：调用既有 `mediaRepo.setFavorite(episodeRef, !isFavorite)`（接受任意 `MediaRef`）。成功后乐观本地更新该集 `EpisodeSummary.isFavorite`，经 `updateEpisode` 同步 `detail.episodes` 与 `seasonEpisodes` 两处副本；失败暴露到 `favoriteError`，不伪造成功。
- `DetailsStateHolder.toggleEpisodeWatched(episodeRef)`：调用既有 `mediaUserDataUseCase.markWatched/markUnwatched(episodeRef)`。成功后乐观更新，但**不伪造 `WatchedState`**（构造它需要 `userId`，持有者不持有）——改用 `DetailsUiState.Content.episodeWatchedOverrides: Map<MediaId, Boolean>` 记录覆盖态，与既有 `localTargetWatchedOverride` 同思路；下次重新加载由服务器真实数据驱动。
- `DetailsStateHolder.isEpisodeWatched(episode)` / `Content.episodeWatched(episode)`：先取 override，缺失时以该集 `watchedState.status == Watched` 为准。
- 数据变更总线的 `emit` 仍在 repo / use-case 层（`CachingMediaRepository.setFavorite`、`RealMediaUserDataUseCase`），持有者不重复 emit；自身写操作只置脏、乐观更新，符合 ADR-0041 既有约定。

### 3. 集卡片 UI（`EpisodeCard`）

- 进度区 `EpisodeProgressOverlay` 与继续观看卡 `ContinueWatchingCard` 同观感：外层 `Column` 四周留白（左/右/下 `spacingS`），不贴边；上排 `SpaceBetween` 两个纯白 `labelMedium` 文本（左「位置/总时长」、右「剩余」，分:秒，复用 `WatchHistoryCardDisplay.toMinuteSecondLabel`，均带 `Shadow(α0.85, offset(0,2), blur 6)`）；下方 `LinearWavyProgressIndicator`，`trackColor` 半透明白、`color` 主色。
- 波浪：`amplitude = { if (selected) 0.75f else 0f }`，焦点态起波、非焦点静态；未观看 track 恒为直线（组件天然行为，只有已观看进度段起波），满足「未观看部分不波浪」。
- 角标按钮 `EpisodeCornerButton`：半透明黑圆形底衬 + 图标，保证任意缩略图上可辨识。左上收藏（`Favorite`/`FavoriteBorder`，收藏态红 `0xFFE53935`），右上已看（`CheckCircle` filled/outlined，已看态主色）。
- 原右上角「已播放」文字角标由右上已看按钮取代（按钮的已看态即表达该语义）。
- 角标点击完成后，在下一 Compose 帧把焦点归还所属 EpisodeCard。原因是角标与 nested highlight 共用 interaction source，若按钮保留 focused interaction，会持续阻止父卡片进入高亮态；下一帧用于跨过 Desktop 点击焦点的最终提交，不等待异步网络写入。后续 favorite/watched 成功重组复用稳定卡片节点并保持父焦点，不使用固定延时。

### 4. 国际化

集卡片新增文案（收藏 / 已收藏 / 标记已看 / 已看的无障碍描述）经 `episodeCardLabel(appDisplayLanguage, key)` 走 `AppDisplayLanguage` 分支（当前锁定简中，其余回退英文），为后续多语言解锁预留唯一入口，与 `externalLinksLabel` / `chapterLabel` 同构。时长文本为纯数字（分:秒），语言中立，不分支。

### 5. 不新增无依据限制

不新增超时 / 长度上限 / 条数上限 / 重试上限 / 截断 / 静默降级。收藏 / 已看写失败显式暴露 error，不吞异常、不伪造成功。乐观覆盖仅本地即时反映，服务器真实态由重新加载驱动。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-29 | v1.1 | 集角标点击后于下一 Compose 帧归还 EpisodeCard 焦点，并补 Desktop 鼠标回归 | 修复 favorite/watched 状态重组后子按钮焦点持续认领 nested highlight、卡片无法重新聚焦 |
