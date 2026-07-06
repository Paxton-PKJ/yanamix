# ADR-0036: Stage 8 Recommendation Page Uses Emby Personalized Suggestions Endpoint with Recently-Added Fallback

## Status

Accepted

Refines the recommendation data source (`latest`) introduced by earlier Stage 8 work and
consumed by the recommendation pager described in [ADR-0031](0031-stage-8-theme-system.md) /
[ADR-0035](0035-stage-8-library-category-apply-on-dismiss-and-continue-watching-filter.md).

## Context

The library page's recommendation carousel (`RecommendationPager`) is fed by the datasource
capability `MediaDatasource.latest(session, query)`. Until this change, `latest()` on the Emby
datasource implemented a **two-step recently-added** flow:

1. `GET /Users/{UserId}/Items/Latest` — lightweight, returns a bare `BaseItemDto[]` array with
   only ids/names (no full metadata), used purely to obtain the id list.
2. `GET /Users/{UserId}/Items?Ids=...` — hydrates those ids into full metadata.

That flow surfaces the **newest-added** items, not **personalized recommendations**. Emby exposes
a dedicated personalized endpoint, `GET /Users/{UserId}/Suggestions`, which returns items derived
from the user's watch history ("because you watched…", similar, etc.) as a flat
`QueryResult<BaseItemDto>` (object-shaped, `{ "Items": [...] }`), and — unlike `/Items/Latest` —
supports `Fields`, so it returns full metadata in a single request.

The user asked to switch the recommendation page's data source to the personalized recommendation
endpoint. Via AskUserQuestion the following was confirmed:

- **Primary endpoint**: `/Users/{UserId}/Suggestions`.
- **Empty-result behavior**: when personalized suggestions come back empty (typical for a new user
  with no watch history), **fall back to `/Items/Latest`** (recently-added) so the home
  recommendation area is never blank.

This changes the **semantics** of `latest()` (personalized-first instead of recently-added) and its
request shape (a new primary endpoint + object-shaped response), but adds no route, no top-level
destination, no module-boundary change, and keeps the `MediaDatasource.latest` method name and
signature unchanged (the domain / repository / caching / UI layers just forward it, so no contract
above the datasource moves). It is therefore a Stage Plan **medium change**.

### Endpoint choice

- `/Users/{UserId}/Suggestions` (chosen): flat `QueryResult<BaseItemDto>`, supports
  `IncludeItemTypes` / `Limit` / `Fields`. Its flat shape matches the hero-carousel data model
  (`PagedResult<MediaItem>`) with no restructuring, verified against the vendored Emby SDK docs.
- `/Movies/Recommendations` (rejected): returns a **grouped** `RecommendationDto[]` and is
  **movies-only**. It would force a shape conversion and exclude series, mismatching the mixed
  Movie/Series carousel. Rejected.

## Decision

### `latest()` becomes personalized-first with a recently-added fallback

`EmbyDatasource.latest()` is rewritten to:

1. **Primary path.** `GET /Users/{UserId}/Suggestions` in a single request with full metadata
   (`toEmbySuggestionsQueryParameters()` — `IncludeItemTypes` / `Limit` / `EnableUserData` /
   `EnableImages` / `EnableImageTypes` and the same `Fields` set as `latestDetailQueryParameters`,
   so the carousel receives complete data). Its object-shaped `EmbyQueryResultDto<EmbyBaseItemDto>`
   is mapped to `MediaItem`s. If non-empty → return them directly (no second request, no fallback).
2. **Fallback path — success-but-empty only.** When Suggestions **succeeds but returns zero items**
   (typical: new user / no watch history), fall back to the existing two-step recently-added flow,
   extracted verbatim into `latestByRecentlyAdded()` (`/Items/Latest` ids → `/Items?Ids=` detail).
3. **Failure → no fallback.** When the Suggestions request **fails** (network / auth / non-2xx
   status), the failure is returned directly. The fallback is **not** triggered on failure —
   silently retrying a different endpoint on error would mask the real problem, violating the
   AGENTS.md error-handling principle (do not disguise a real error as "normal, no data").

### Fallback trigger is strictly "success且空"

The single bounded behavior introduced here is the fallback. Its trigger condition is **exactly**
`Suggestions succeeded AND returned an empty item list` — nothing else. This is justified by the
user's explicit requirement (empty personalized suggestions must be backfilled with recently-added
so the recommendation area is never blank), it does not alter the normal success path (non-empty
suggestions return as-is), and it does not swallow any error (failures propagate). Per AGENTS.md,
this rationale is recorded in code comments (`EmbyDatasource.latest()`), here, and in the task's
fix report.

## Consequences

- `EmbyDatasource.latest()` now issues 1 request in the common (personalized, non-empty) case, and
  1 + 2 requests only in the new-user empty case (Suggestions, then Latest ids, then detail).
- New endpoint helper `EmbyEndpoint.userSuggestions(userId)` = `Users/{UserId}/Suggestions`.
- New query-parameter helper `MediaQuery.toEmbySuggestionsQueryParameters()`, mirroring the detail
  field set plus `IncludeItemTypes` / `Limit`.
- The recently-added two-step logic is preserved intact, moved into a private
  `latestByRecentlyAdded()` used only as the empty fallback.
- No change above the datasource: `MediaDatasource.latest` / `MediaRepository` /
  `CachingMediaRepository` / `LibraryStateHolder` / `RecommendationPager` are untouched; the
  category-attribution filtering from ADR-0035 continues to apply to whatever `latest()` returns.
- No fixed timeout, size cap, retry cap, or silent downgrade is introduced. The one bounded
  behavior — the empty-only fallback — is documented above and does not truncate or fail legitimate
  content.
- No new user-visible text is added by this change (data source only); the i18n rule is
  unaffected.

## Verification

- `EmbyDatasourceAuthTest` covers: (1) Suggestions with results → uses Suggestions, does not hit
  `/Items/Latest`; (2) Suggestions empty → falls back to the two-step recently-added flow, and its
  lightweight ids step still omits date fields; (3) Suggestions request failure (500) → returns
  failure without hitting `/Items/Latest`.
- Gradle verification uses Windows `gradlew.bat` with the Android Studio JBR.

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-07-05 | v1.0 | 初版：推荐页数据源 `latest()` 主路径改用 `/Users/{UserId}/Suggestions` 个性化推荐端点（一步返回完整元数据），仅在「成功但为空」时回退到旧的 `/Items/Latest` 两步最新入库流程，请求失败直接返回失败不回退 | 用户要求推荐页改用个性化推荐端点；经 AskUserQuestion 确认主端点 `/Users/{UserId}/Suggestions`、空结果回退 `/Items/Latest` |
