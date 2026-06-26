# ADR-0027: Stage 8 媒体库继续观看行

## Status

Accepted

## Context

用户要求媒体库页面在媒体库分类展示行下方、媒体库类型/内容展示行上方新增一行从服务器获取的观看记录。卡片复用现有媒体展示卡片；剧集条目主标题显示剧名而不是集名，副标题显示 `S0x · E0x 集名称`；电影直接显示电影名称；卡片需要展示观看进度条和剩余时长。

该能力影响 `domain`、`datasource-api`、`shared:data`、`datasource:emby` 与 `feature:library` 的数据流和展示契约，属于 Stage 8 中变更。不新增 route，不改变顶层目的地，不改变 ADR-0006 导航状态边界，不接入 Stage 7 离线/下载缓存。

## Decision

- `MediaRepository` 新增 `watchHistory(query: MediaQuery)`，`MediaDatasource` 新增 `watchHistory(session, query)`；默认实现返回显式 `Unsupported`，不伪造空列表。
- Emby 实现使用 `GET /Users/{UserId}/Items/Resume`，返回 `QueryResult<BaseItemDto>`；查询请求 `Movie` 与 `Episode`、`EnableUserData=true` 和图片字段，不新增本地指定的条数上限。
- `MediaItem` additive 增加 `seriesTitle`、`seasonNumber`、`episodeNumber`，用于 episode 继续观看卡片展示。Emby mapper 从 `BaseItemDto.SeriesName`、`ParentIndexNumber`、`IndexNumber` 映射这些字段。
- `CachingMediaRepository.watchHistory()` 直接读取 datasource，不写入本地缓存。继续观看是用户状态强相关数据，页面要求来自服务器；缓存会让进度和剩余时长陈旧。
- `LibraryStateHolder` 在加载媒体库分类和内容前读取 `watchHistory`；失败时显示真实错误，不静默隐藏继续观看行。
- `MediaPoster` additive 增加 `progressFraction` 与 `footer`，现有调用默认不变。继续观看行用进度条显示播放进度，用 footer 显示剩余时长。
- 新增 `LibraryWatchHistoryDisplay` 作为纯展示规则：episode 主标题优先 `seriesTitle`，副标题为 `S01 · E02 Pilot` 格式；movie 只显示电影名；剩余时长文案通过 `AppDisplayLanguage` 分支提供。

## Consequences

- 媒体库首页在有服务器 resume 数据时展示“继续观看”行，位置在分类行之后、各媒体库内容行之前。
- Episode 卡片点击仍沿用现有 `onMediaClick(media.ref)`，不新增播放或详情路由。
- 本地列表缓存 schema 不需要迁移；新增 episode 展示字段只用于从服务器实时返回的 watch history 条目。
- 若某 datasource 尚未实现 watch history，会显式返回 Unsupported，由上层错误态暴露问题。
