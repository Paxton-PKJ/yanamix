# ADR-0026: Stage 8 Server Icon Management

## Status

Accepted

## Context

Server management currently supports adding, editing, deleting and activating Emby servers, but server cards have no user-defined icon. The requested feature adds a server-management entry to an icon management page, lets users import remote icon-pack JSON by URL, and lets each server card choose an icon from the imported icon-pack metadata. The original ADR version cached every icon during import/update; the 2026-06-25 v1.58 revision supersedes that behavior because large icon packs should show their JSON-defined cards as soon as metadata is fetched, while image bytes are cached locally by viewport priority.

This affects navigation, server profile persistence, icon-pack metadata/cache persistence, and server-management UI behavior. It is therefore a Stage Plan medium change: it adds a route and cross-layer data flow, but does not change Stage 8 goals, top-level destinations, or module boundaries.

## Decision

- Add `IconManagementRoute` as a push route in app-shell, not a top-level destination.
- Use one screen in two modes:
  - manage-only mode, opened from the server-management page header menu.
  - pick-for-server mode, opened from a server card option with the target `serverId`.
- Import/update icon packs by source URL. The normalized source URL is the unique identity; importing the same URL updates the existing pack, while different URLs with the same pack name can coexist.
- Superseded 2026-06-25 v1.58: import/update no longer downloads every icon before the pack becomes visible. Import/update fetches and persists JSON metadata first; icon cards render from that metadata immediately. Uncached icons use their remote URL for display and are cached locally later by the current viewport order. Updating an existing pack still keeps the previous pack available if JSON fetch or parse fails.
- Server custom icons store a pack/icon reference and the current local cached image path. If the user picks an icon that has not been cached yet, `setServerIcon` first caches that single icon and then persists the server reference. Updating a pack can update the server card icon when the referenced icon name still exists.
- 2026-06-26 revision: when a server has no custom icon, server-management may display an app-owned built-in default icon by `ServerType`. The built-in default icon is not part of any imported icon pack, is not written to the icon cache, and does not populate `ServerProfile.customIcon`. The current built-in default set only covers Emby.
- Deleting an unused pack removes its metadata and local cached files. Deleting a pack used by servers requires explicit confirmation and clears those servers' custom icon references before deletion.
- Searching filters icons only within the selected pack by icon name.
- In manage-only mode, clicking an icon card has no behavior and no clickable affordance. In pick-for-server mode, clicking an icon assigns it and returns to server management.
- Icon grid item identity must remain unique even if an imported pack contains duplicate entries with the same pack id, icon name and remote URL; when no stronger icon identity exists, the item's position in the visible pack list is included only in the UI LazyGrid key. This does not change icon-pack metadata or server custom icon persistence.

## Consequences

- `docs/architecture/01-navigation-map.md` must list the new push route and server-management jump edges.
- `ServerProfile` gains an optional custom icon reference, and `ServerRepository` gains a small persistence method for updating that reference.
- A new icon-pack repository belongs in `shared:data` because it coordinates platform file cache, settings persistence, HTTP retrieval and server icon cleanup.
- The feature intentionally does not implement size limits, retry caps, fixed request timeouts, pagination caps or silent fallbacks. Failures are surfaced as real errors in UI state.
- Large icon packs no longer block the import success path on every image download. The tradeoff is that some icons may initially render from remote URLs and then switch to local cache after viewport-priority caching completes.

## Verification

- Unit tests should cover icon-pack import/update/delete server-reference behavior, viewport-ordered icon caching, and server icon persistence.
- App-shell tests should cover navigation push/back semantics for the new route where practical.
- Gradle verification should use Windows `gradlew.bat` with the Android Studio JBR.


