# ADR-0001: Embedded Overlay Popups Use the Player Viewport Window Origin

## Status

Accepted — 2026-07-22

## Context

The mpv backend renders controls in a dedicated transparent overlay window whose local origin is also the
player viewport origin. The MediaMP backend renders the same controls inside the main Compose window, where
the player viewport is shifted by navigation, title-bar, and content layout. Compose `PopupPositionProvider`
returns positions in the host window coordinate system, so treating `(0, 0)` as the player origin places
MediaMP episode and danmaku panels outside the real viewport.

## Decision

`PlayerOverlayContent` measures its root with `positionInWindow()` and provides that physical-pixel origin to
the popup position providers. Full-viewport drawers start at that origin. Anchored menus keep using the anchor
bounds already expressed in window coordinates, but clamp them to `[origin, origin + viewportSize]` instead of
`[0, viewportSize]`.

When the viewport has not yet produced a positive size, popup positioning uses the whole-window fallback and
an origin of zero. This preserves the existing pre-measure behavior and avoids mixing a partial viewport
origin with a whole-window size.

## Consequences

- MediaMP popups align to the embedded player viewport.
- The mpv overlay path remains unchanged because its measured origin is `(0, 0)`.
- Popup geometry now has an explicit non-zero-origin regression test.
- The shared UI remains backend-neutral; it observes layout geometry and does not import either backend.
