# ADR-0027: Stage 8 媒体库继续观看行

## Status

Accepted

## Context

用户要求媒体库页面在媒体库分类展示行下方、媒体库类型/内容展示行上方新增一行从服务器获取的观看记录。卡片复用现有媒体展示卡片；剧集条目主标题显示剧名而不是集名，副标题显示 `S0x · E0x 集名称`；电影直接显示电影名称；卡片需要展示观看进度条和剩余时长。

2026-06-26 修订：继续观看卡片展示改为复用媒体详情页“集”的横版缩略图卡片形态，剩余时长显示在横版图片右下角。

2026-06-26 二次修订：继续观看 episode 卡片进入与普通剧集媒体卡片相同的 Details 页面，以 `seriesRef` 作为详情页 `mediaRef`，并通过可选 `playbackTargetRef=episodeRef` 指定播放按钮、进度和选轨目标。

该能力影响 `domain`、`datasource-api`、`shared:data`、`datasource:emby` 与 `feature:library` 的数据流和展示契约，属于 Stage 8 中变更。不新增 route，不改变顶层目的地，不改变 ADR-0006 导航状态边界，不接入 Stage 7 离线/下载缓存。

## Decision

- `MediaRepository` 新增 `watchHistory(query: MediaQuery)`，`MediaDatasource` 新增 `watchHistory(session, query)`；默认实现返回显式 `Unsupported`，不伪造空列表。
- Emby 实现使用 `GET /Users/{UserId}/Items/Resume`，返回 `QueryResult<BaseItemDto>`；查询请求 `Movie` 与 `Episode`、`EnableUserData=true` 和图片字段，不新增本地指定的条数上限。
- `MediaItem` additive 增加 `seriesTitle`、`seriesRef`、`seasonNumber`、`episodeNumber`，用于 episode 继续观看卡片展示和同页详情导航。Emby mapper 从 `BaseItemDto.SeriesName`、`SeriesId`、`ParentIndexNumber`、`IndexNumber` 映射这些字段。
- `CachingMediaRepository.watchHistory()` 直接读取 datasource，不写入本地缓存。继续观看是用户状态强相关数据，页面要求来自服务器；缓存会让进度和剩余时长陈旧。
- `LibraryStateHolder` 在加载媒体库分类和内容前读取 `watchHistory`；失败时显示真实错误，不静默隐藏继续观看行。
- 继续观看行使用与媒体详情页“集”卡片一致的横版缩略图形态：横图底部显示进度条，剩余时长叠放在横图右下角；标题与副标题显示在图片下方。
- 新增 `LibraryWatchHistoryDisplay` 作为纯展示规则：episode 主标题优先 `seriesTitle`，副标题为 `S01 · E02 Pilot` 格式；movie 只显示电影名；剩余时长文案通过 `AppDisplayLanguage` 分支提供。
- 新增继续观看导航规则：episode 且存在 `seriesRef` 时进入 `DetailsRoute(mediaRef = seriesRef, playbackTargetRef = episodeRef)`；movie 或缺少 `seriesRef` 时仍进入自身详情。

## Consequences

- 媒体库首页在有服务器 resume 数据时展示横版“继续观看”行，位置在分类行之后、各媒体库内容行之前。
- Episode 卡片点击仍进入同一个 Details 页面，不新增页面；只使用 `DetailsRoute` 的可选 `playbackTargetRef` 指定目标集。
- 本地列表缓存 schema 不需要迁移；新增 episode 展示字段只用于从服务器实时返回的 watch history 条目。
- 若某 datasource 尚未实现 watch history，会显式返回 Unsupported，由上层错误态暴露问题。
