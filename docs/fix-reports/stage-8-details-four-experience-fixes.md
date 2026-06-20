# Stage 8 Details Four Experience Fixes

## Background

Stage 8 Details had four visible issues after the broader details layout and track-selection work:

- Hero Logo used fixed 320x96 bounds, making wide Logos render too small.
- Playback progress was drawn behind an opaque button and was not visible.
- The old video-track selector was gated by `tracks.video.size > 1`, so it usually never appeared; the real user choice is the Emby MediaSource / Source version.
- Overview text was below seasons and episodes, making it hard to scan.

This fix stays inside Stage 8 Details and related additive data fields. It does not change route keys, top-level destinations, `AppRoute.Player(ref, resume)`, or ADR-0006 navigation state.

## Changes

- Added `MediaImageKind.LogoLight` and mapped Emby `LogoLightColor` to it.
- Made `DetailsHeroBackdrop` choose normal / light Logo by theme background luminance and size the Logo from hero and viewport constraints.
- Rebuilt the play button as one clipped capsule so progress is visible inside the same shape.
- Replaced the ineffective video-track selector with a Source selector backed by `UserTrackSelection.preferredSourceId`.
- Added `title`, `bitRate`, and `videoRange` propagation for video stream metadata used by Source options.
- Moved overview below the action row and above episodes; collapsed view shows a short preview and opens full text in `ModalBottomSheet`.
- Added `docs/research/danmaku-engine-integration.md` as research material for later review.

## Limits And Risk

- The overview preview uses `maxLines = 4`, but this is only a visible preview state; full text remains available through the sheet and no data is truncated or discarded.
- Source option labels and chips use single-line presentation to keep the action row stable. This affects display only; selected source ids and playback preparation use the full stored ids.
- The Source selector changes playback preference ordering through the existing `PlaybackPreference.preferredSourceId` path; it does not introduce a new resolver path.

## Verification

- `.\gradlew.bat :shared:feature:details:allTests`
- `.\gradlew.bat :datasource:emby:desktopTest`
- `.\gradlew.bat :shared:domain:allTests`
- `.\gradlew.bat :shared:playback:playback-resolver:allTests`
- `git diff --cached --check`

## Evidence

- Plan: `PLAN.md`
- Stage plan: `docs/stages/stage-8-ui-navigation-plan.md`
- ADR: `docs/adr/0023-stage-8-details-track-selection-and-layout.md`
- Main UI: `shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`
- Source selection data path: `shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/playback/UserTrackSelection.kt`, `shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealPlaybackUseCase.kt`, `shared/playback/playback-resolver/src/commonMain/kotlin/me/paxton/yanamix/playback/resolver/DefaultPlaybackResolver.kt`
