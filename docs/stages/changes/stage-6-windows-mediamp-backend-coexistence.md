# Stage 6 Change Proposal: Windows MediaMP Backend Coexistence

## Problem

The Stage 6 plan was written when mpv was the only real backend. The implemented Windows path now also
contains a `video-player-backend-mediamp` adapter using MediaMP's mpv Render API and renders into the main
Compose canvas. The existing plan still says that MediaMP is out of scope, which conflicts with the accepted
initial-structure change and the committed implementation.

## Why It Matters

Leaving the plan contradictory makes the backend boundary and acceptance criteria ambiguous. Windows fullscreen
and surface ownership differ between the two paths: MediaMP uses the main Compose canvas, while the existing mpv
backend retains its Win32 child-window and overlay lifecycle. The two paths must remain selectable without
weakening the stable `video-player-api` boundary.

## Options

1. Remove the MediaMP implementation and return Windows to the mpv-only plan.
2. Keep MediaMP as a Windows-only parallel backend, selected through the application setting, while retaining
   mpv for Android and as the Windows fallback.
3. Replace the mpv backend on every platform with MediaMP.

## Decision

Adopt option 2. The existing mpv plan remains the current contract for the mpv backend. Windows may select
MediaMP through the desktop backend setting; the default setting is MediaMP on Windows, and mpv remains
available through the same setting and the debug override. MediaMP imports remain confined to
`video-player-backend-mediamp`, and no MediaMP surface or fullscreen behavior is applied to the mpv path.

## Impact

- `docs/stages/stage-6-mpv-player-backend-plan.md`: mark the old MediaMP exclusion as superseded and record
  the parallel Windows backend and its separate acceptance gate.
- `docs/02-development-order.md`: clarify that Stage 6 keeps mpv as the cross-platform baseline while adding
  the Windows-only MediaMP option.
- `docs/01-initial-project-structure.md`: resolve the internal default-backend wording conflict introduced by
  the v1.6 structure update.
- `shared/video-player/video-player-backend-mediamp`, desktop assembly, and the Compose canvas surface: remain
  isolated from `video-player-backend-mpv` and the shared UI/API layers.

## Follow-up Tasks

- [x] Update the Stage 6 plan and revision history.
- [x] Update the development-order clarification.
- [x] Resolve the initial-structure wording conflict.
- [ ] Complete Windows MediaMP native long-run and multi-display acceptance recorded in `docs/stage-follow-ups.md`.
- [ ] Decide later whether MediaMP should receive Android/Linux implementations.
