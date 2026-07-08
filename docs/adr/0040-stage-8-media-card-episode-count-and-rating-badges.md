# ADR-0040: Stage 8 媒体卡片集数圆形角标与评分三角角标

## Status

Accepted

## Context

用户要求在媒体库页面剧集卡片上增加两类角标：

- **集数圆形角标**：右上角、圆形、纯数字（如 `62`），仅剧集/季显示（电影不需要集数）。
- **评分三角角标**：左下角填充直角三角形（直角在左下，斜边从左上往右下）、评分文字水平、纯数字一位小数（如 `8.5`），凡有评分的 Movie/Series/Season 都显示。

覆盖卡片：媒体库分类内容行（MediaRow，含顶部推荐轮播 latestItems）、搜索结果四种样式（List / PosterGrid / BackdropCards / BannerCards）、收藏页四种样式（List / PosterGrid / BackdropCards / BannerCards，Movies/Series/Seasons 标签页）、详情页 SeasonCard。

> v1.0 原口径为「搜索 PosterGrid + BackdropCards，横幅 BannerCards 不加」，且未覆盖搜索/收藏的 List 样式；v1.1（见下）补漏：搜索/收藏四种样式统一加角标（含横幅与 List），并修复缓存使媒体库角标真正显示。

### 数据链路缺口（角标能否真正显示的关键）

勘察发现，评分是 Emby `Fields` 门控字段（不请求即不返回），而 browse / search / favorites 三条列表查询的 `Fields` 此前**均未请求 `CommunityRating`**——这与既有集数角标「代码在但实机不显示」是同一类根因（数据未流到卡片）。要让评分角标真正显示，必须给这三条查询补 `CommunityRating`。

此外两处领域/mapper 缺口：

- `toMediaItem` 的 `episodeCount` 守卫只覆盖 `Series`，季类型（收藏页 Seasons 标签页）拿不到集数。
- `SeasonSummary` 无 `communityRating` 字段，`toSeasonSummary` 也未映射，详情页季卡片无法显示评分（数据已由 `seriesChildQueryParameters` 请求，只是没落到领域模型）。

该变更 additive 增加 `SeasonSummary` 领域模型字段、扩展 datasource mapper、补充查询参数，并新增共享 UI 角标组件，属于 Stage 8 范围内的中变更。不新增 route，不改变顶层目的地，不改变媒体点击导航契约。

## Decision

### 领域模型

- `SeasonSummary` additive 增加 `communityRating: Double?`，用于详情页季卡片评分角标。
- `MediaItem` 不变（已有 `episodeCount`、`communityRating`）。

### Datasource mapper（`EmbyMediaMapper`）

- `toMediaItem` 的 `episodeCount` 按类型取字段（v1.2 修正）：`Series` → `recursiveItemCount`（全季总集数）、`Season` → `childCount`（本季集数）、其余 → null。v1.0/v1.1 曾对 Series 错用 `childCount`（那是季数），且两字段此前从未在查询 Fields 请求，恒为 null。
- `toSeasonSummary` 增加 `communityRating = communityRating` 映射（数据已由 `seriesChildQueryParameters` 请求）。

### 查询参数（`EmbyDatasource`）

- browse（`toEmbyItemQueryParameters`）、search（`toEmbySearchQueryParameters`）、favorites（`toEmbyFavoritesQueryParameters`）三条查询的 `Fields` 补 `CommunityRating`，让列表卡片评分角标有数据。
- 不为角标额外请求详情或集列表；`CommunityRating` 是既有门控字段，补在已有 Fields 串尾。

> v1.2 更正（根因）：`ChildCount` / `RecursiveItemCount` 同为 Emby Fields 门控字段，不在 `Fields` 显式请求即返回 `null`。v1.0/v1.1 的三条查询 `Fields` 从未包含它们，故 `childCount` 恒为 `null`、集数角标在所有列表页从不渲染——这才是集数角标「怎么改缓存/接线都不显示」的真正根因。v1.2 给 browse/search/favorites 三条 `Fields` 追加 `ChildCount,RecursiveItemCount`。

### 共享 UI 角标组件（`shared/ui/foundation`）

- 新增 `MediaPosterBadges(episodeCount, communityRating)`（`BoxScope` 扩展），渲染两个角标：
  - 集数：右上角圆形、纯数字、primary 底 + onPrimary 字。
  - 评分：左下角填充直角三角形（自定义 `BottomLeftRightTriangle` Shape）、文字水平、纯数字一位小数、primary 底 + onPrimary 字。
- 两角标均为纯数字，**无用户可见文本，不涉及 i18n**。
- 配色统一用主题 `primary` / `onPrimary`，随主题切换；**不按评分高低变色**（那会引入无依据阈值，违反 AGENTS.md）。
- `MediaPoster` 增加可选 `episodeCount` / `communityRating` 参数，内部在图像 Box 渲染角标层。

### 卡片接入

- 媒体库分类行（`MediaPoster` 调用处）：传入 `episodeCount = episodeCountIfSeries()`（仅 Series）、`communityRating`。
- 搜索 `SearchPosterCard` / `SearchLandscapeCard`：用 `posterBadges(result)` 取代旧的 `SeriesEpisodeCountBadge`。
- 收藏 `FavoritesPosterCard` / `FavoritesLandscapeCard`：用 `posterBadges(result)` 取代旧的 `FavoritesSeriesEpisodeCountBadge`；季类型走 `episodeCountIfSeriesOrSeason()`。
- 详情页 `SeasonCard`：在海报 Box 内直接调 `MediaPosterBadges(episodeCount, communityRating)`。

> v1.0 原口径：`SearchLandscapeCard` / `FavoritesLandscapeCard` 在 `BannerCards` 样式下不加角标，且搜索/收藏的 List 样式（`SearchResultRow` / `FavoritesResultRow`）未给 `MediaPoster` 传角标数据。v1.1 取消横幅排除、给 List 样式接线（见下）。

### v1.1 补漏：缓存还原 + List 接线 + 横幅纳入

实机反馈：媒体库角标不显示、搜索/收藏默认 List 样式无集数、横幅无角标。根因与修复：

- **缓存还原（媒体库）**：`CachingMediaRepository.writeCachedItems` 此前不写 `episodeCount` / `communityRating`，`CachedMediaItem.toDomain` 也不还原；browse 与 latest（推荐轮播）均走缓存，命中时两字段恒为 null → 角标不渲染。修复：`CachedMediaItem` 表新增 `episode_count INTEGER` / `community_rating REAL` 两列，`insertOrReplace` 同步写入，`toDomain` 还原；`CacheSchemaMaintenance` 对旧库幂等 `ALTER TABLE ... ADD COLUMN`（沿用 `production_end_year` 范式）。
- **缓存键递增**：browse 缓存键加 `browse:v2:` 版本段、`latest:v4` → `latest:v5`。理由：v1.0 已给 browse Fields 补 `CommunityRating`，旧缓存行既无该列数据、表中也无新列，按 ADR-0036「Fields 变更递增缓存键使其失效」既有约定递增，确保升级后首次进媒体库即拉新数据带角标（而非等 12h TTL）。latest 路径 Fields 未变，但表新增列后 v4 行读回两字段为 null，故同步递增。
- **List 样式接线（搜索/收藏）**：`SearchResultRow` / `FavoritesResultRow` 取 `(result as? SearchResult.Media)?.item`，把 `episodeCount` / `communityRating` 传给 `MediaPoster`（MediaPoster 内部在两值非空时渲染角标层）。Person 无 item，两值 null，无角标。
- **横幅纳入**：移除 `SearchLandscapeCard` / `FavoritesLandscapeCard` 中 `if (displayStyle != BannerCards)` 的角标排除，四种样式统一加角标。横幅为 4:1 宽矮图，48dp 三角与 24dp 圆形角标仍可容纳。

### 旧角标代码清理

- 删除搜索页 `SeriesEpisodeCountBadge` 与 `seriesEpisodeCountText`、收藏页 `FavoritesSeriesEpisodeCountBadge` 与 `seriesEpisodeCountText`。旧角标为右上角圆角矩形、带「集」字后缀，与新需求（圆形纯数字 + 三角评分）口径不一致，且实机因数据缺口本就不显示；以新共享组件统一取代，避免双角标体系。

## Consequences

- 媒体库/搜索/收藏/详情页的剧集与季卡片可显示集数圆形角标；电影/剧集/季卡片在有评分时显示左下角三角评分角标。
- browse/search/favorites 三条查询的响应体增大（多回 `CommunityRating` 字段），无额外请求次数。
- `SeasonSummary.communityRating` 为 additive 可空字段，默认 null，不影响播放链路与既有调用方。
- 搜索/收藏四种样式（含横幅 BannerCards 与 List）统一显示角标；v1.0 的横幅排除已在 v1.1 取消。
- 本次没有新增固定超时、重试上限、文本截断、条数上限或隐藏降级逻辑。字段缺失下角标真实不显示，不伪造。缓存键递增是显式失效旧缓存，不是静默兜底。
- 旧 `SeriesEpisodeCountBadge` / `FavoritesSeriesEpisodeCountBadge` 及其文本 helper 已删除；`SearchStrings` / `FavoritesStrings` 的 `episodeCount` 文本字段保留（未删，避免改动字符串结构），仅不再被角标使用。

## Verification

- `datasource:emby`、`shared:domain`、`shared:feature:library`、`shared:feature:search`、`shared:feature:favorites`、`shared:feature:details` 的 `desktopTest` 全部 BUILD SUCCESSFUL。
- Gradle 验证使用 Windows `gradlew.bat` 与 Android Studio JBR。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-07-08 | v1.0 | 新增媒体卡片集数圆形角标与评分三角角标：`SeasonSummary` 增 `communityRating`，`toMediaItem` 的 `episodeCount` 守卫扩展到 Season，browse/search/favorites 查询补 `CommunityRating`，新增共享 `MediaPosterBadges` 组件并接入 4 类卡片，删除旧圆角矩形集数角标 | 用户要求剧集卡片加集数圆形角标 + 左下角三角评分角标；勘察发现评分数据在列表路径未请求、季类型集数/评分未映射，需一并补齐才能显示 |
| 2026-07-08 | v1.1 | 补漏实机不显示：`CachedMediaItem` 表加 `episode_count`/`community_rating` 列 + schema 维护 + writeCachedItems 写入 + toDomain 还原；browse 缓存键加 `v2` 段、`latest:v4`→`v5` 使旧缓存失效；搜索/收藏 List 样式（`SearchResultRow`/`FavoritesResultRow`）给 MediaPoster 传角标数据；移除搜索/收藏横幅 BannerCards 角标排除，四种样式统一加角标 | 实机反馈：媒体库角标不显示（缓存未还原两字段）、搜索/收藏默认 List 样式无集数（未接线）、横幅无角标（被排除）；用户要求搜索四种样式都加 |
| 2026-07-08 | v1.2 | 修复集数角标第三次仍不显示的真正根因：DTO 增 `RecursiveItemCount`；browse/search/favorites 三条查询 `Fields` 补 `ChildCount,RecursiveItemCount`（此前从未请求，恒返回 null）；`toMediaItem` 集数语义按类型修正——Series 用 `RecursiveItemCount`（全季总集数）、Season 用 `ChildCount`（本季集数）；测试 `searchMapsSeriesEpisodeCountFromChildCount`→`searchMapsSeriesEpisodeCountFromRecursiveItemCount`，mock 区分 ChildCount(季数) 与 RecursiveItemCount(总集数)；browse 缓存键 `v2`→`v3`、`latest:v5`→`v6` 使旧缓存失效 | 逐环勘察 + 网络查证确认：`ChildCount`/`RecursiveItemCount` 均为 Emby Fields 门控字段，不在任一查询 Fields 中请求即恒为 null，故集数在所有页恒不渲染——非缓存/接线问题，而是数据源从未取回；且 Series 的 ChildCount 是季数，「全季总集数」须用 RecursiveItemCount |
| 2026-07-08 | v1.3 | 评分新增 CriticRating fallback：DTO 增 `@SerialName("CriticRating") criticRating: Double?`；mapper 提取 `resolveDisplayRating(community, critic) = community ?: critic?.let { it / 10.0 }`，在 `toMediaItem`/`toMediaDetail`/`toSeasonSummary` 三处填充 `communityRating`（注释说明该字段持有「已解析的展示用评分」）；所有已请求 CommunityRating 的查询 Fields（detail/browse/favorites/latestDetail×2/search/seriesChild 共 7 条）追加 `CriticRating`；修正 `formatRatingOneDecimal`（MediaPosterBadges）与 `formatRating`（DetailsScreen）的截断 bug——`(value*10).toLong()` 改为 `round(value*10)/10.0`，否则浮点下 8.7 实存 8.6999… 截断得 8.6，CriticRating/10 归一化后同样受影响；browse 缓存键 `v3`→`v4`、`latest:v6`→`v7` 使旧缓存失效；加测试 `searchResolvesDisplayRatingWithCriticRatingFallback`（community 优先 / fallback 归一化 / 双 null 三场景） | 用户要求「详情页和收藏页季卡片评分」+「所有用评分处 CommunityRating 优先、CriticRating fallback、均无则不显示」；网络查证：CriticRating 为 0-100 RT 番茄计尺度（与 CommunityRating 0-10 不同），须 /10 归一化才能填同一角标；Season 两字段通常均 null（评分挂 Series 层），季卡片能否显示取决于数据，符合「均无则不显示」收尾。归一化有查证依据，非无依据逻辑 |
| 2026-07-08 | v1.4 | 角标视觉微调：①集数圆形角标数字偏下——根因为文字行上下多余行距（旧 includeFontPadding 效应）使字形居中线框下方；修法为 `TextStyle.badgeLine()` 用 `LineHeightStyle(Alignment.Center, Trim.Both)`（包 `androidx.compose.ui.text.style`）裁掉行距、字形真正居中。②评分三角角标数字与三角区域不匹配——`labelSmall`(~11sp) 在 48dp 三角里偏小；但直接放大字会撞斜边被裁切（48dp 三角最多容 ~12sp 不裁切），故同时放大三角 `triangleSize` 48→56dp、文字升到 `labelLarge`(~14sp)，两者匹配且不裁切（H ≥ 8 + 字宽 + 字高 ≈ 52dp） | 用户反馈「集数角标数字偏下不在圆圈正中间，评分角标数字大小和三角区域大小不匹配」；属小变更（仅共享组件私有样式/尺寸，不改 API/数据链路），已 `:shared:ui:foundation:allTests` 全绿验证 |
| 2026-07-08 | v1.5 | 评分三角区域按用户要求缩到 v1.4 的 90%：`triangleSize` 56→50.4dp。缩小后 `labelLarge` 文字仍不裁切斜边——「8.5」约 24dp 宽、`badgeLine()` Trim 后约 16dp 高 + padding 4+4，需 H ≥ 48dp，50.4 满足（约 2dp 余量）。文字大小不变 | 用户反馈「评分三角区域缩小到现在的90%」；属小变更（仅共享组件私有尺寸，不改 API/数据链路），已 `:shared:ui:foundation:compileKotlinDesktop` 全绿 |
