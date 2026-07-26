# Fix Report: Overlay Popup Origin and Playback-Speed Highlight

## Reported Problems

1. With the MediaMP backend, the episode and danmaku side panels left a visible side gap and extended above
   the player while stopping short of its bottom edge. The mpv backend displayed them correctly.
2. The expanded playback-speed wheel drew its selected highlight on the first row instead of the center row.

## Root Causes

- MediaMP embeds the overlay in the main Compose window, but the popup providers assumed that the player
  viewport started at window coordinate `(0, 0)`. The measured viewport origin had been added to state but was
  not provided to or read by any popup provider, leaving the attempted fix incomplete.
- `PlaybackSpeedWheel` deliberately aligns its lazy list to `TopStart` during the capsule height transition.
  The independent highlight box inherited that same alignment even though the selected tick is padded and
  snapped to the wheel center.

## Fix

- Measure the overlay root with `positionInWindow()` and pass the origin through a composition local scoped to
  the overlay controls.
- Position full-viewport drawers at the measured origin and clamp anchored menus inside the origin-offset
  viewport bounds.
- Keep the whole-window/zero-origin behavior until a positive viewport size exists.
- Explicitly align the playback-speed highlight box to `Alignment.Center` while leaving the lazy list's
  transition alignment unchanged.

## Cross-Backend Impact

The mpv backend's overlay window origin is zero, so the new offset is a no-op. The speed-wheel change is shared
and corrects the same visual geometry for both backends. No backend type or native API enters common UI code.

## Verification

- `DesktopPlayerOverlayGeometryTest` covers a non-zero embedded viewport origin for horizontal and vertical
  menu placement while preserving existing zero-origin cases.
- The video-player UI desktop tests and common/desktop compilation are run after the change.
- Native visual acceptance still needs the production player route: open episode and danmaku panels with both
  backends, then expand the speed wheel and confirm its highlight remains on the center row.

## Limits Added

None. The change adds no timeout, retry count, truncation, fallback success, or content limit.
