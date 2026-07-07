# ADR-0024: Stage 8 演职人员详情页

## Status

Accepted

## Context

用户希望从媒体详情页的演职人员卡片跳转到独立的演职人员详情页，展示人物简介、参与电影/剧集、以及 TMDB / IMDb 外部链接。数据来源为 Emby 优先，不新增 TMDB API 或密钥。

## Decision

1. **Domain**：新增 `PersonId`、`PersonRef(serverId, personId, name)`、`PersonDetail`；`MediaCredit` 增加可空 `personRef`。
2. **Datasource**：`MediaDatasource.personDetails(session, personRef)` 新增；Emby 实现使用 `GET /Persons/{Name}?UserId=...` + `GET /Users/{UserId}/Items?PersonIds=...&IncludeItemTypes=Movie,Series`。
3. **Data**：`MediaRepository.personDetails(ref)` 新增；`RealMediaRepository`、`CachingMediaRepository` 直接读 datasource（本阶段不缓存人物详情）。
4. **Feature**：新增 `shared:feature:person-details` 模块（`PersonDetailsRoute`、`PersonDetailsStateHolder`、`PersonDetailsScreen`），独立于 `feature/details`。
5. **Navigation**：新增 `AppRoute.PersonDetails(personRef)`；详情页 `CreditCard` 使用 `YanamixCard(onClick)` 跳转。
6. **外部链接**：TMDB `https://www.themoviedb.org/person/{id}`，IMDb `https://www.imdb.com/name/{id}/`；使用 `LocalUriHandler.openUri`，打开失败显式展示错误。

## Consequences

- 人物页路由进入导航栈，支持返回恢复原位置。
- 人物页复用现有 `MediaItem` / `MediaPoster` 组件展示作品。
- 无 `personRef` 的演职人员卡片只展示、不可跳转。
- 本阶段不为 `PersonDetail` 新增 SQLDelight 缓存。
