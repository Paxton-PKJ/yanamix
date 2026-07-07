# Stage 6 Playback Report Idempotency

Date: 2026-06-28

## Problem

播放器触发任意播放回传时，日志中可观察到多条 Emby `POST` 响应记录，例如同一时间连续出现多条 `Debug/EmbyHttpClient: RESPONSE: 200`。这会让真实账号存在重复播放 start / progress / stop 回传风险，也会干扰判断是重复请求还是重复日志。

## Root Cause

`PlayerPlaybackEventBridge` 对单个 bridge 实例已经做了 started / terminal 防重，但中央边界 `DefaultPlaybackSessionManager` 没有对同一 `PlaybackSessionRef` 的重复生命周期事件做幂等处理。

当 UI 重组、播放器后端重复发出 `StateChanged(Playing)` / pause checkpoint / stop，或短时间内存在旧 collector 仍转发事件时，同一个 session 可能再次进入 `PlaybackSessionManager`，并再次调用 `DatasourcePlaybackReporter`。

## Fix

- `DefaultPlaybackSessionManager.reportStarted`：如果 session 已 started，直接成功返回，不再调用 `reportStart`。
- `DefaultPlaybackSessionManager.reportProgress`：对同一 position + reason + pause 状态的重复 checkpoint progress 直接成功返回，不再调用 `reportProgress`。
- `DefaultPlaybackSessionManager.reportStopped` / `reportCompleted` / `close`：session 已成功关闭后，相同 session 的重复终止/关闭调用直接成功返回，不再产生第二次 stop，也不把已经关闭的 session 当成错误传播到 UI。
- 保留原有 periodic progress 最小间隔策略；本次未新增任何超时、重试、长度截断或新的时间阈值。

## Tests

Red-capable regression added in `PlaybackSessionManagerTest`:

- `repeatedStartedEventsReportStartOnce`
- `repeatedCheckpointProgressAtSamePositionReportsOnce`
- `stoppedStopsStartedSession` now verifies repeated stop is still a single reporter stop

Commands run:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:playback:playback-session:desktopTest --tests "me.paxton.yanamix.playback.session.PlaybackSessionManagerTest"
.\gradlew.bat :shared:feature:player:desktopTest --tests "me.paxton.yanamix.feature.player.PlayerPlaybackEventBridgeTest"
.\gradlew.bat :shared:data:desktopTest --tests "me.paxton.yanamix.data.playback.RealPlaybackUseCaseTest"
.\gradlew.bat :datasource:emby:desktopTest --tests "me.paxton.yanamix.datasource.emby.http.EmbyHttpClientTest"
```

## Risk

- Repeated `StateChanged(Playing)` no longer refreshes `lastKnownPosition`. This is intentional because position updates should arrive through `PositionChanged` / checkpoint events; a duplicate start can carry stale resume position and should not overwrite newer progress.
- Repeated close/stop for an already closed session now returns success. This avoids false UI errors during duplicate lifecycle cleanup while still preserving `MissingSession` for unknown sessions that were never active.
- If future player backends need repeated checkpoint writes at the exact same position for a new semantic reason, they should express that as a distinct event reason instead of reusing the same checkpoint tuple.
