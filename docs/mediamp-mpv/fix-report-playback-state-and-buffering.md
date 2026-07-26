# Fix Report: MediaMP Episode Switch, Seek Buffering, and Buffer-Speed State

## Reported Problems

- Switching to the next episode left the previous episode's last frame visible until playback resumed.
- Seeking from the timeline did not consistently show the buffering indicator.
- The play/pause button could present the wrong action while buffering.
- The enabled buffer-speed indicator disappeared whenever the centered buffering banner was absent.
- The MediaMP statistics overlay was requested to use a MediaMP-native feature if one existed.

## Root Causes

- MediaMP's shared-texture surface ring intentionally retains the last drawable frame while the next source is
  loading. The Compose-canvas branch did not consume Yanamix's existing per-media `FirstFrameRendered` gate,
  although the mpv child-window branch already did.
- MediaMP exposes cache-paused buffering but not its internal `seeking` flag as a public feature Flow. A seek can
  perform I/O without entering `PAUSED_BUFFERING`, so the adapter needs to map mpv's public `seeking` property to
  Yanamix's backend-neutral buffering event.
- The adapter sampled `cache-speed` only inside the `isBuffering == true` collector branch. That branch also
  delayed collection of the matching false edge while its polling loop was active.
- MediaMP 0.2.0 exposes neither a statistics feature nor a cache-speed observer. Its Windows runtime is built
  with Lua disabled, so the existing Lua-free mpv OSD template remains the only available statistics path.

## Fix

- Pass the current-media first-frame state into the Compose-canvas surface and draw a black mask above the
  retained video texture until the new epoch reports its first frame. Danmaku and controls remain above the mask.
- Emit buffering at native seek start and monitor mpv's `seeking` property until completion. A generation token
  invalidates monitors from an older seek, load, or released player; there is no fixed failure timeout.
- Separate MediaMP's buffering state collector from the cache-speed sampler. Sample every second for the player
  lifetime while media is loaded, and include zero so an enabled speed indicator remains present outside active
  buffering.
- Centralize the play/pause action projection: only `PlayerState.Playing` shows and invokes pause; Buffering and
  Loading show/invoke play.
- Keep the existing `osd-msg1` statistics implementation because the MediaMP runtime has no native alternative.

## Verification

- `WindowsMediampPlaybackLoopTest` verifies a non-buffering cache-speed snapshot plus the seek buffering
  `true -> false` event sequence against the real Windows MediaMP runtime.
- `PlayerPlaybackActionTest` locks the play action for Buffering/Loading/Paused and pause only for Playing.
- `DesktopPlayerOverlayGeometryTest` locks the Compose-canvas first-frame mask gate.
- Run the MediaMP backend desktop tests, video-player UI tests, Android UI compilation, and desktop app
  compilation after the change.

## Limits Added

- A 1-second `cache-speed` sampling cadence is retained from the existing implementation and matches mpv's
  cache-speed statistics granularity. It is a UI refresh cadence, not a timeout, retry count, or failure limit.
- A 16-millisecond first seek-property sample gives mpv one display-frame cadence to process the queued command.
  It does not terminate a seek; active seeks continue to be observed without a time limit until completion or
  invalidation by a newer seek/load/release.
