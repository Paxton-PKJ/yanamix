# ADR-0034: Stage 8 Per-Server Library Category Visibility and Ordering

## Status

Accepted

## Context

The library page shows a floating server badge (胶囊 `ServerBadge`) plus recommendation
pager, "媒体库" category rail and per-library media rows. Users want to control, per server,
which library categories (Emby libraries, `LibrarySummary`) are visible and in what order.
The requested feature:

- The library-page badge background color must differ from the page background color.
- The badge becomes clickable; clicking opens a category management surface listing all of
  the server's library categories, each with a checkbox.
- List items support long-press drag reordering.
- Only checked categories are shown on the library page and in search results.
- The order affects the library-page display order (category rail + per-library rows).
- The same category visibility/ordering management is also reachable from the
  server-management page's per-server options menu (so a non-active but logged-in server can
  be configured too).

This affects two page responsibilities (library and search), server-management options, and
introduces a new per-server preference persisted through `SettingsStore`. It adds no route,
no top-level destination and no module boundary change. It is therefore a Stage Plan medium
change.

## Decision

### Preference model and persistence

- A new domain model `LibraryCategoryPreference` holds an ordered list of
  `LibraryCategoryPreferenceEntry(libraryId, visible)`. List order is the display order;
  `visible` is the checkbox state.
- Persistence is per server, keyed by `serverId`, stored as a JSON string in `SettingsStore`
  under key `"library.categoryPreference.<serverId>"`. Serialization lives in `shared:data`
  (the only shared module with kotlinx.serialization) as `LibraryCategoryPreferenceStore`,
  which exposes `read(serverId)` / `write(serverId, preference)` over the injected
  `SettingsStore`. Domain stays serialization-free.
- Merge semantics against the live library list from the server:
  - New categories not present in the stored preference default to **visible** and are
    appended at the end, preserving the stored order for known categories.
  - Categories in the stored preference that no longer exist on the server are dropped.
  - Whenever a merge drops or adds entries, the cleaned/merged preference is written back so
    stored state converges to the live library set.
- Zero visible categories is a legitimate user choice. On the library page it yields an
  Empty state (no sections). Search then returns no library-scoped media results (people are
  never filtered — see below).

### Library page

- `ServerBadge` background changes from `surface` to `surfaceContainerHigh`, guaranteeing a
  tonal step above the page background (works under both the global scheme and the scene
  dynamic theme of ADR-0031).
- The whole badge becomes clickable; clicking opens the category management surface.
- `LibraryStateHolder` reads the merged preference, filters sections to visible categories
  and orders them by the preference order. The category rail and the per-library media rows
  both follow this filtered/ordered list. Latest (recommendation) and watch-history rows are
  not filtered by category (they are cross-library summaries, not per-category sections).

### Search page

- `SearchStateHolder` filters `rawResults` client-side by `MediaItem.libraryId` against the
  set of visible category ids. Emby maps `MediaItem.libraryId` from `parentId`; top-level
  Movie/Series results (what search returns) carry the owning library id.
- Media whose `libraryId` is null or does not match any known category id are **preserved**
  (not hidden). Rationale: search never guarantees a top-level parent for every item, and
  silently hiding unmatched legitimate content would be an unfounded defensive truncation.
- People results are never filtered by category (they have no library membership).

### Server-management page

- The per-server options menu (`ServerCardOptionsButton`) gains a "管理分类" entry.
- Opening it fetches that server's libraries by `serverId` (works for any logged-in server
  regardless of active status, per `RealMediaRepository.libraries()`), merges with the stored
  preference, and shows the same checkbox + long-press-drag reorder surface used on the
  library page. If the server is not logged in / libraries cannot be fetched, the real error
  is surfaced (no fake success).
- Reorder reuses the existing self-implemented long-press drag pattern already established in
  `ServerManagementScreen` (`detectDragGesturesAfterLongPress` + bounds-based target index).

## Consequences

- `LibraryStateHolder` and `SearchStateHolder` gain preference read/merge/write collaborators
  (injected as suspend lambdas, matching the existing `readSetting`/`writeSetting` and
  `readIconPresentation`/`writeIconPresentation` patterns). App-shell wires them to
  `LibraryCategoryPreferenceStore`.
- The library page and server-management page both host a shared category-management UI. It
  lives in `shared:ui:foundation` (or is duplicated minimally per feature) so both callers
  reuse it without a new cross-feature dependency.
- No fixed timeouts, size caps, retry caps or silent fallbacks are introduced. "Zero visible
  → empty" is a user choice, not a defensive limit. "Preserve unmatched search items" avoids
  hiding legitimate content.
- All new user-visible text is provided via `AppLanguageSettings.lockedDisplayLanguage`
  (Simplified Chinese + English branches), per the i18n rule.

## Verification

- Unit tests cover the merge logic (new default-visible-at-end, dropped-stale, write-back),
  library section filtering/ordering, and search client-side library filtering
  (visible-only, preserve-unmatched, never-filter-people).
- Gradle verification uses Windows `gradlew.bat` with the Android Studio JBR.
