# ADR-0037: Stage 8 Favorites Page as a Sidebar Top-Level Destination with Five-Tab Segmented Browse

## Status

Accepted

Builds on the per-tab backstack model of [ADR-0032](0032-stage-8-per-tab-backstack-and-page-transitions.md)
/ [ADR-0033](0033-stage-8-navigation3-adoption.md), reuses the search filter/display UI patterns from the
search page, and reuses the details-page card layouts (`SeasonCard` / `CreditCard` / `EpisodeCard`)
and the library-browser poster card.

## Context

Stage 8 already modeled per-item favorite state end-to-end (`MediaItem.isFavorite`,
`MediaRepository.setFavorite`, Emby `POST/DELETE /Users/{UserId}/FavoriteItems/{ItemId}`), but there
is no page that lists a user's favorites. The user asked for a dedicated **Favorites page** reachable
from the sidebar as a new root navigation destination, respecting the currently-active server, with a
top segmented control switching five content tabs: 电影(Movies) / 剧集(Series) / 演员(Actors) /
集(Episodes) / 季(Seasons).

The favorites *write* plumbing exists, but there is no favorites *list* capability. Listing favorites
requires a new datasource capability layered domain → datasource-api → emby, plus a new sidebar
top-level destination with its own per-tab backstack.

Confirmed via `/grilling` design questions:

- **Placement**: new 6th top-level destination `AppRoute.Favorites`, in the sidebar **Main section**
  (below Library). NOT shown in portrait bottom navigation (sidebar-only, like Search/Settings).
- **Server dependency**: depends on the active server; included in the server-switch stack-clear scope
  (`clearToRoot(NavTab.Favorites)` alongside Library/Search).
- **Tabs & toolbars**: top `YanamixSegmentedControl` switches five tabs. Per tab toolbar buttons:
  Movies/Series/Actors/Seasons = filter button + card-style button; Episodes = filter button only.
  **No sort button anywhere.**
  > **Superseded 2026-07-06** — the card-style button now opens a bottom-sheet single-select picker
  > (not a two-state toggle). See _Amendment 2026-07-06_ below.
- **Cards** (all rendered in a single `YanamixMediaGrid(minCellWidth = posterWidth)` so every tab has
  uniform card width, `posterWidth = 140.dp`):
  - Movies / Series → library poster card (2:3), mirroring `LibraryBrowserScreen.PosterActionCard`.
  - Seasons → details-page `SeasonCard` layout, image already `fillMaxWidth` (2:3).
  - Actors → details-page `CreditCard` layout, image changed to `fillMaxWidth` (2:3); click →
    `PersonDetailsScreen`.
  - Episodes → details-page `EpisodeCard` layout (16:9); **main title = series name (剧名), subtitle =
    S×E× + episode title + other info**; click → `Details(mediaRef=seriesRef,
    playbackTargetRef=episodeRef)`.
  - Season click → `Details(mediaRef=seasonRef)`.
  > **Superseded 2026-07-06** — every tab except Episodes now offers the search page's full four-style
  > set with the search page's per-style cell widths, instead of a single fixed style at uniform 140.dp.
  > See _Amendment 2026-07-06_ below.
- **Card-style persistence**: persisted per tab under separate setting keys
  (`favorites.movies.displayStyle`, etc.); default = the fixed style listed above.
  > **Retained 2026-07-06** — per-tab keys are kept (each of 电影/剧集/演员/季 stores its own style
  > independently); this diverges from the search page's single global key by explicit user decision.
- **Filter options**: aggregated locally from the currently-loaded favorites results (reuse the search
  page's `availableFilters()` approach), NOT the full-library filter endpoint. The search page's
  "仅收藏"(favoriteOnly) toggle is removed here (everything is already a favorite). The Actors tab keeps
  its filter button even when it may have no applicable dimensions (per the user's hard requirement
  that every tab except Episodes shows a filter button).
- **Loading**: on entry only the current tab loads; other tabs load on demand and are cached within the
  visit.

## Decision

### 1. Datasource capability: `favorites(session, query)`

Add `MediaDatasource.favorites(session, query): DatasourceResult<PagedResult<SearchResult>>` with a
default `Unsupported` implementation (optional-capability pattern). It returns `SearchResult` (not
`MediaItem`) so the Actors tab can carry `SearchResult.Person`, mirroring `searchResults`.

The Emby implementation sends `GET /Users/{UserId}/Items?Filters=IsFavorite&Recursive=true` with:

- `IncludeItemTypes` derived per tab from `MediaQuery.mediaTypes` (`Movie` / `Series` / `Season` /
  `Episode`).
- Actors tab: `IncludeItemTypes=Person`. Emby returns favorited people as `BaseItemDto` with
  `Type=Person`; these are mapped via `toPersonSearchItem` into `SearchResult.Person`. Because
  `MediaType` has no `Person` member and `toIncludeItemTypes` cannot emit `Person`, the Actors branch
  is a distinct code path keyed by an explicit query flag rather than by `mediaTypes`.

A new domain query flag distinguishes favorites requests. We add `favoritePeople: Boolean = false` to
`MediaQuery` (default false preserves all existing callers) to select the Person path; combined with
`Filters=IsFavorite`, the media path uses `mediaTypes` as usual.

### 2. Repository: `MediaRepository.favorites(query)`

Add `favorites(query: MediaQuery): DomainResult<List<SearchResult>>` with a default `Unsupported`
implementation. Both `RealMediaRepository` and `CachingMediaRepository` forward to the datasource
(direct passthrough, no caching — same as `searchResults`), unwrapping `PagedResult.items`.

> **Superseded 2026-08-25（ADR-0054）for the media path only** — `CachingMediaRepository.favorites`
> now routes 电影/剧集/集/季 through `cachedLoad(kind = Favorites, maxAgeMs = 0)`（「缓存 + 永远
> 重新校验」，与 `watchHistory` 同口径）so the favorites page can paint its first frame from the local
> snapshot instead of waiting a full round trip. **The 演员 path (`favoritePeople = true`) is still a
> direct passthrough** — it returns `SearchResult.Person`, which the cache tables cannot express.
> `RealMediaRepository` and `searchResults` are unchanged. See ADR-0054 Decision 2.

### 3. Navigation registration

- `AppRoute.Favorites` marker route (no params; reads active server like Library/Search).
- `NavTab.Favorites` with `Favorites` as its root route, mapped in `forTopLevelRoute`.
- `setActiveServer` adds `clearToRoot(NavTab.Favorites)`.
- App shell: `NavId.Favorites`, an `appNavigationItems` entry (Main placement, after Library),
  `navRouteFor`, a `favoritesHolder` constructed like `searchHolder`, an `entry<AppRoute.Favorites>`
  wrapped with the missing-server fallback, and `backLabel(Favorites) = null` (top-level).
- Favorites is **excluded** from `compactNavigationItems` (portrait bottom nav).

### 4. Feature module

New `shared/feature/favorites` module (registered in `settings.gradle.kts`) hosting the screen, state
holder, five-tab model, per-tab filter/style state, per-tab persistence, and the card renderers. Card
layouts are re-implemented locally (favorites-specific title/subtitle mapping for Episodes; image
sizing for Actors) rather than importing details-internal composables.

## Consequences

- The favorites list uses the same local filter/aggregate strategy as search: filter options reflect
  only what is currently loaded, which is acceptable because the full favorites set for the selected
  tab is loaded up front (no server-side favorites pagination is introduced).
- Adding `favoritePeople` to `MediaQuery` keeps a single query type across media and person favorites
  without a parallel `FavoritesQuery`. The flag is inert for every existing caller (default false).
- The Actors filter button may present an empty filter panel; this is intentional per the user's
  requirement and matches the "button always present except Episodes" rule.

## Alternatives Considered

- **Return `MediaItem` from `favorites` and model people as a synthetic `MediaType`**: rejected —
  people are not media items; `SearchResult` already unifies media + person and is the established
  pattern (`searchResults`).
- **A dedicated `FavoritesQuery` type**: rejected — `MediaQuery` already carries `serverId` +
  `mediaTypes` + paging; a boolean flag is the minimal addition and avoids a parallel query type.
- **Full-library filter endpoint for filter options**: rejected per the user's decision to aggregate
  from loaded results (consistent with the search page).

## Amendment 2026-07-06 — Align card styles with the search page (except Episodes)

The original decision gave the Favorites page a bespoke two-style card system (海报 2:3 ⇄ 背景 16:9)
toggled by a single toolbar button, with a uniform `posterWidth = 140.dp` grid. The user asked for the
card **style selection, sizing, and logic** to match the search page for every tab **except 集
(Episodes)**. This amendment supersedes the "Tabs & toolbars" card-style button, the "Cards" uniform
sizing, and the two-style model; it retains the per-tab persistence key scheme.

Confirmed via `/grilling` design questions (2026-07-06):

- **Style set**: every tab except Episodes offers the search page's full four styles —
  列表 List / 媒体卡片 PosterGrid / 背景横版卡片 BackdropCards / 横幅卡片 BannerCards. The two-style
  `FavoritesDisplayStyle(Poster, Backdrop)` enum is replaced by `FavoritesDisplayStyle(List, PosterGrid,
  BackdropCards, BannerCards)` mirroring `SearchDisplayStyle` (same `storageValue`s).
- **Selection mechanism**: the two-state toggle button is replaced by a bottom-sheet single-select
  picker (`YanamixModalSheet` + `YanamixSelectionRow`), mirroring the search page's `DisplaySheet`.
- **Sizing**: adopt the search page's per-style cell widths — PosterGrid `132.dp`, BackdropCards
  `280.dp`, BannerCards `360.dp`; List uses `YanamixList`. Replaces the uniform `140.dp` grid.
- **Rendering logic**: mirror the search page — List → horizontal row (poster + title/subtitle);
  PosterGrid → 2:3 Primary card; BackdropCards → 16:9 (Backdrop→Thumbnail→Primary); BannerCards → 4:1
  (Banner image). The 演员 (Person) tab uses the same renderers; in landscape/banner styles a person's
  avatar falls back to Primary (persons have no Backdrop/Banner), consistent with search.
- **Episodes tab (excluded)**: keeps its fixed 16:9 episode card and shows **no** display-style entry
  in the toolbar and no style switching. Its card is enlarged **+70%** relative to the other tabs' grid
  cell width (`238.dp` vs the base `140.dp`) per the user's request that the episode card is too small.
- **Persistence (retained)**: per-tab keys `favorites.<tab>.displayStyle` are kept (电影/剧集/演员/季
  each store their own style independently). This intentionally diverges from the search page's single
  global key `search.results.displayStyle`, by explicit user decision.

Default style per tab after this amendment: `PosterGrid` (the search-equivalent of the previous default
poster card) for all style-bearing tabs.
