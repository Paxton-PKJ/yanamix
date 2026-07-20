# ADR-0035: Stage 8 Library Category Apply-on-Dismiss, Animated Reflow, and Continue-Watching / Recommendation Filtering

## Status

Accepted

Supersedes part of [ADR-0034](0034-stage-8-per-server-library-category-visibility.md)
(specifically its "Latest (recommendation) and watch-history rows are not filtered by
category" clause).

## Context

ADR-0034 introduced per-server library category visibility + ordering. Its `LibraryStateHolder`
applies every checkbox toggle / reorder **immediately**, running a full `load(CachePolicy.Default)`
that re-fetches every visible section over the network and replaces `LibraryUiState.Content`
wholesale. It also explicitly left the recommendation pager (`latest`) and the continue-watching
row (`watchHistory`) **unfiltered** by category.

The requested refinement:

- When the user adjusts order / visibility inside the category management dialog, the library
  page's rails should reflow **once, on dialog dismiss** — not churn on every toggle.
- That single reflow must be **animated** (a transition, not a hard cut).
- When a library is hidden, the related media in the **continue-watching (继续观看) row** must
  also be hidden. This includes episodes, whose owning top-level library is not directly
  available on the item.

This changes the library page's data flow (deferred apply), its visibility semantics for
continue-watching and recommendation rows (superseding ADR-0034's non-filtering clause), and
adds a new datasource capability (item ancestors) plus a persisted attribution cache. It adds
no route, no top-level destination, no module boundary change. It is therefore a Stage Plan
**medium change**.

### The item attribution problem

Hiding a library requires answering: *which top-level library does this continue-watching /
recommendation item belong to?*

- **Movies**: `MediaItem.libraryId` is mapped from the item's `parentId`, but a movie's `parentId`
  is **not reliably** the top-level library — depending on how the library is organized it can be a
  sub-folder / box-set node, or be absent. So a movie is **not** always directly answerable: when
  its `parentId`-derived `libraryId` is not one of the server's known top-level libraries (including
  the `null` case), it must be resolved the same way as an episode (via Ancestors). Movies whose
  `parentId` *does* map to a known top-level library are trusted directly (no request). *(This
  corrects the original claim that movie `parentId` is always the owning library — see Revision
  History v1.1; it is the root cause of the "hiding a library does not hide its movies" bug.)*
- **Episodes**: an episode's `parentId` is its **season**, not the top-level library. The
  continue-watching (`/Users/{id}/Items/Resume`) response carries only `seasonId` / `seriesId`
  for an episode — **no top-level library id**. The Emby hierarchy is
  `library → series → season → episode`; the item three levels down does not know its library.

Two ways to bridge this were considered and rejected as the primary mechanism:

- **Fetch resume per library** (`ParentId` + `Recursive=true` per library): `watchHistory` in
  `CachingMediaRepository` is **uncached** and hits the network on every call. Splitting the
  single resume request into N (N = library count) requests multiplies server load N-fold on
  every page load — an unfounded over-request with no caching. Rejected.
- **Build the map from already-loaded sections**: the library page's per-library section
  `browse` uses `PageRequest(limit = 15)`, so a series whose owning library section did not
  include it in its newest 15 items cannot be attributed — an accuracy gap for episodes of
  older/less-recent series. Rejected as primary; see the chosen layered approach below.

## Decision

### Deferred apply on dialog dismiss

- The category management dialog buffers **all** edits (visibility + order) while open. The
  page behind it is frozen at its pre-edit state: no persistence, no reflow, no network calls
  during editing. The dialog's own list still updates live per edit (as today).
- On dismiss:
  - If there is a net change vs the pre-edit state → persist the preference **once** and reflow
    the page **once**.
  - If there is no net change → skip entirely (no animation, no persistence, no network).
- Rationale: this matches the "edit, then confirm by closing" mental model, yields exactly one
  persist + one reflow, and makes the animated reflow a single deterministic state transition.
  The only property given up vs immediate-persist is crash-during-editing durability, which is
  not a stated requirement.

### Local reflow (no network on dismiss)

- The reflow on dismiss is **purely local**. `LibraryStateHolder` keeps the full loaded data
  (all sections, full continue-watching list, full recommendation list) and, on dismiss, derives
  the visible view by filtering + reordering in memory. No `load()` / network call is triggered
  by visibility or ordering changes, so the animation is continuous (data is never cleared and
  re-fetched).
- Visibility / ordering are static views over already-loaded data; the network is only touched
  by explicit refresh (`retry`) or first load, exactly as before this change.

### Animated reflow

- The library page's rail sections in the `LazyColumn` are given stable `key`s (library id) and
  `Modifier.animateItem()`. Reordering animates via Compose's built-in item placement transition;
  newly visible sections animate in and newly hidden sections animate out (movement + fade).
- The continue-watching block (section header + rail) is a **single keyed** `LazyColumn` item
  carrying `Modifier.animateItem()`, so the whole block fades in / out when hiding a library empties
  or refills continue-watching. Additionally, **each card** inside the continue-watching `LazyRow`
  carries `Modifier.animateItem()`, so when only some items are filtered the affected cards fade /
  shift individually instead of the row hard-cutting. Two levels: block-level and card-level.

### Continue-watching and recommendation filtering (supersedes ADR-0034)

- **Recommendation pager (`latestItems`)**: 本地重组，但重组源在 Stage Change Proposal
  `docs/stages/changes/stage-8-recommendation-local-synthesis-from-watch-history.md`（2026-07-20）
  后由「端点 `latest()` 打底 + 本地补齐」改为「**定稿池 + 过滤剔除**」：真加载
  （`load`/`forceRefresh`/`reloadWatchHistory`）时一次性生成完整定稿池 `recommendationDraft`（有继续观看
  时完全由继续观看所属媒体库分类 + 命中题材按亲和度推算；无继续观看时确定性伪随机精选），此后**不再调用
  `MediaRepository.latest()`**。屏蔽某库时 `buildContentState` 仅从定稿池按当前可见库集合 `isItemVisible`
  过滤（被屏蔽库条目就地剔除）并按定稿序补满 10，**不重算、不重抽**；下次真加载该媒体库时才生成新池。
  归属判定（`resolvedLibraryId` / `isItemVisible` 的可解析-否则保留规则）与 continue-watching 一致不变。
  （端点侧请见 ADR-0036 Superseded 记录。）
- **Continue-watching (`watchHistory`)**: filtered locally by the same rule.
  - Movies whose `libraryId` is a known top-level library → filtered by that `libraryId` directly.
  - Movies whose `libraryId` is absent / not a known top-level library, **and** all episodes →
    filtered by resolving the owning top-level library through the attribution cache below (movies
    by their own id, episodes by `seriesId`).
- Items whose attribution cannot be resolved at all are **preserved** (not hidden), consistent
  with ADR-0034's "preserve unmatched" principle — silently hiding legitimate content on an
  unresolved attribution would be an unfounded defensive truncation.

### Item attribution: browse-time tagging with Ancestors fallback

A layered mechanism, ordered by cost:

1. **Primary — browse-side effect (zero extra request).** When the user opens any library
   detail page (`LibraryBrowser`), its "All" tab already runs
   `browse(libraryId, recursive = true, {Movie, Series})`, returning the library's **complete**
   series list (not limited to 15). Each returned `Series` item satisfies `ref.mediaId == seriesId`
   and `libraryId == that library`. This batch is written into the `itemId → libraryId`
   attribution cache (keyed by seriesId). Browsed libraries thus have full, gap-free attribution
   for their series at no extra request (the browse call happens regardless and is itself cached).
2. **Fallback — `/Items/{Id}/Ancestors` on demand.** If an item's owning library is not in the
   cache and not directly trustable (an episode whose `seriesId` was never browsed, or a movie
   whose `parentId` is absent / not a known top-level library), resolve it once via
   `GET /Items/{Id}/Ancestors` (confirmed by the vendored Emby SDK docs:
   `docs/external/emby-sdk/.../getItemsByIdAncestors.html`, returns `BaseItemDto[]` = the full
   ancestor chain). The item resolved is the **series** for an episode and the **movie itself** for
   a movie. The top-level library node in the chain (a `BaseItemDto` with a non-null
   `CollectionType`, i.e. mappable via `toLibrarySummary`) yields the owning library id, which is
   written into the same cache (keyed by that resolved item's id). Reuses the existing
   `EmbyBaseItemDto` DTO.
3. **Cache hit → zero request.** The attribution cache is persisted (see below), so steady-state
   resolution is 0 requests; only a never-attributed new series / movie triggers one Ancestors call.

### Attribution cache persistence

- The `itemId → libraryId` map is persisted in the existing SQLDelight `YanamixCache` as a table
  (`ItemLibraryAttribution`), keyed by `serverId + itemId`. The key is the `seriesId` for the
  browse-side batch and episodes, and the movie's own id for movie Ancestors resolution. Attribution
  is effectively static (an item's library membership does not change with playback progress), so
  the mapping is long-lived and safe to persist across sessions.
- Writes (both browse-side batch and Ancestors fallback) are deduplicated: an existing row with
  the same `libraryId` is left untouched, so repeatedly browsing a library does not rewrite the
  whole table.

## Consequences

- `LibraryStateHolder` gains: a pre-edit snapshot + buffered dialog edits, an on-dismiss
  apply/skip path, retention of the full loaded dataset for local reflow, and continue-watching /
  recommendation filtering. It gains an attribution-resolution collaborator (cache read + Ancestors
  fallback), injected in the module's existing collaborator style.
- `LibraryBrowserStateHolder` gains a browse-side effect that writes series→library attribution
  from its "All" tab result. This is a side effect on existing data, not a new request.
- A new datasource capability `itemAncestors(itemId)` is added to `MediaDatasource` / the Emby
  datasource, with an `EmbyEndpoint.itemAncestors(itemId)` = `Items/{Id}/Ancestors`.
- A new persisted attribution table (`ItemLibraryAttribution`) is added to `YanamixCache`.
  Its domain surface (`MediaRepository.resolveItemLibraryId` / `cacheItemLibraryAttribution`) is
  **item-generic** rather than series-specific, because the same Ancestors mechanism now also
  resolves movies whose `parentId` is unreliable — not only episodes.
- The recommendation pager exposes enough control for the holder/route to reset to index 0 when
  the current item is filtered out (re-triggering ADR-0031 cover color extraction).
- **Superseded**: ADR-0034's clause that latest/watch-history are not category-filtered. Search
  filtering (ADR-0034) is unchanged.
- No fixed timeouts, size caps, retry caps or silent fallbacks are introduced. The one bounded
  behavior worth calling out: **unresolved attribution preserves the item** (does not hide it),
  matching ADR-0034's preserve-unmatched principle — this is explicit non-hiding, not a silent
  drop. Per-library resume fan-out was rejected specifically to avoid an unfounded N-fold
  over-request.
- All new user-visible text (if any) is provided via `AppLanguageSettings.lockedDisplayLanguage`
  branches, per the i18n rule.

## Verification

- Unit tests cover: on-dismiss apply vs skip (change / no-change), local filter + reorder of
  sections, recommendation filtering incl. current-item-removed reset-to-0, continue-watching
  filtering for movies (own libraryId when it is a known top-level library) and movies with an
  unreliable / absent `parentId` (via Ancestors attribution), episodes (via attribution cache),
  preserve-unmatched on unresolved attribution, browse-side attribution write + dedup, and
  Ancestors fallback resolution + cache write.
- Gradle verification uses Windows `gradlew.bat` with the Android Studio JBR.

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-07-05 | v1.1 | 归属机制由「仅剧集」泛化为「任意条目」：修正原文「电影 `parentId` 即所属库、直接可答」的失实结论——真实 Emby 电影 `parentId` 可能指向子文件夹或缺失，与剧集同属不可靠。据此把归属表 `SeriesLibraryAttribution`→`ItemLibraryAttribution`、领域方法 `resolveSeriesLibraryId`/`cacheSeriesLibraryAttribution`→`resolveItemLibraryId`/`cacheItemLibraryAttribution`，并让推荐/继续观看的电影在 `libraryId` 非已知顶层库（含 null）时经 Ancestors 归属过滤。同时新增继续观看「块级 + 卡片级」两层 `animateItem` 过渡。 | 修复「隐藏媒体库时电影未隐藏」缺陷（根因为电影 `parentId` 不可靠），及「继续观看显隐需过渡动画」诉求。表/方法尚未提交，故就地泛化重命名而非另建。 |
| 2026-07-20 | v1.2 | 推荐侧补述：推荐区重组源由「过滤 + 端点 `latest()` 打底」改为「定稿池 + 过滤剔除」（真加载时生成 `recommendationDraft`，屏蔽只剔除不重算，下次加载才重生），不再调用 `MediaRepository.latest()`。归属判定规则（`resolvedLibraryId` / `isItemVisible`）与继续观看一致不变 | 见 Stage Change Proposal `docs/stages/changes/stage-8-recommendation-local-synthesis-from-watch-history.md`；端点数据源去留见 ADR-0036 Superseded |
