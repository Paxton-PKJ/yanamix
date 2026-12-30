# 统一播放停止上报、本地持久化与自动续播确认契约

<!-- agent-docs {"kind":"decision","status":"accepted","id":"ba067df7-ee21-4dcd-ac41-b4949024a801","scope":["architecture/playback","data/storage","feature/sync-center"],"sources":["docs/architecture/playback.md","docs/architecture/sync-center.md","docs/development/data/local-membership.md","docs/development/data/request-cache-lifecycle.md","docs/adr/928e8f54-e731-40d2-aa91-cd4abc010560-mediamp-episode-auto-next.md","docs/adr/d3cb0e70-606e-4deb-a370-1a83b60f53c8-playback-action-failure-and-session-replacement.md","docs/history/legacy/adr/0068-local-first-write-queue-and-overlay.md","docs/history/legacy/adr/0072-sync-center-side-sheet.md","shared/playback/playback-session/src/commonMain/kotlin/me/paxton/yanamix/playback/session/DefaultPlaybackSessionManager.kt","shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/sync/PendingOperationStore.kt","shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/sync/PendingOperationSynchronizer.kt","shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealPlaybackUseCase.kt","shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerPlaybackEventBridge.kt","shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerRoute.kt"]} -->

## 背景与裁定

此前播放停止上报（`Sessions/Playing/Stopped`）仍直接走同步 HTTP reporter，未纳入本地写队列（`PendingOperation`）：离线或弱网下停止/退出会直接丢弃最终播放进度，且并发/重连场景下缺乏本地权威覆盖、旧会话迟到确认保护及非阻塞退出释放保证。2026-12-30 用户确认三项核心架构裁定与七项补充约束，统一以 PR #35 承载完整契约（同时合入 PR #47 中 `RealPlaybackUseCase.prepare(resume = true)` 优先读取本地有效进度及停止入队 trace 校验）。

本决定替代并更新 [playback.md](../architecture/playback.md) 中「stop 仅直连 reporter」「退出 `finally` 未独立保护 `release()`」以及 [local-membership.md](../development/data/local-membership.md) 中「仅 `SetProgress` 参与本地进度覆盖」的旧表述；历史验收记录保持原貌，不改写过往测试结论。

## 决定

1. **独立的 `PendingOperationKind.ReportStop` 与强类型载荷**：保留独立的 `ReportStop` 操作类型与 `PendingStopPayload`（不复用 `SetProgress.isStop` 标志）。载荷保留原始 `playSessionId`、`mediaSourceId` 及本机生成的 UUID `clientPlaybackSessionId`。`clientPlaybackSessionId` 仅用于本机同会话清理与确认关联，绝不冒充或改写 Emby 协议的 `playSessionId`。
2. **两阶段停止与自动续播服务端确认（Option A，对齐 ADR `928e8f54`）**：
   - `PlaybackStopSink` 拆分为本地持久化阶段（`enqueue`）与可选的远端确认等待阶段（`awaitConfirmation`）。
   - 用户退出、手动切集、手动停止仅要求本地持久入队（`withContext(NonCancellable)` 仅包住本地入队与 trace，不包远端 HTTP），入队即返回，不阻塞退出或切集。
   - 自然播放完成（`reportCompleted`）在本地持久化后，**必须等待服务端确认成功**才向 `PlayerRoute` 返回成功并放行自动续播；离线、认证阻塞（Blocked）、退避等待（retry-backoff）、Failed 或缺失操作行均**立即返回失败**，绝不悬挂等待；手动切集或退出取消等待并作废本会话自动续播资格。
3. **`hasLocalPlaybackActivity` 边界**：`shouldReportStop = state.started || state.progressed`。仅 `prepare` 未播放不产生 `ReportStop`；`reportStarted` 失败且无实际播放证据（`progressed == false`）时保留原始 `startFailure` 语义且不入队 `ReportStop`；`reportStarted` 失败但随后产生了实际本地播放进度（`progressed == true`）时，停止仍需入队 `ReportStop` 以保存用户真实进度。
4. **同会话进度清理与迟到进度抑制**：在写入 `ReportStop` 的同一数据库事务中，删除同 `clientPlaybackSessionId` 下尚未发送的 `Pending` `SetProgress`（不动 `InFlight` 及其他会话的意图）；若同会话的 `SetProgress` 在该会话已存在待发/在飞 `ReportStop` 后迟到，事务内直接抑制不入队。
5. **精确确认关联与早完成竞态**：`PendingOperationSynchronizer.awaitStopConfirmation` 按 `(operationId, serverId, userId, clientPlaybackSessionId)` 精确关联结果。若操作在调用 `awaitStopConfirmation` 之前已由后台同步器完成，通过确认结果缓存立即返回最终结果，消除早完成竞态。
6. **停止确认后的状态对账与旧会话保护**：
   - `ReportStop` 远端成功后，由同步器按确认位置更新 `CachedMediaUserState`（不伪造 `watched_status` 或 `unplayed_item_count`），并安全发射 `DataChangeEvent.PlaybackProgressChanged` 通知订阅方按需向服务端对账已看态；事件总线抛错不得反向导致已成功的停止失败。
   - 确认层记录已确认的播放/已看单调序号边界（`maxConfirmedPlaybackOrWatchedId`），并在存在更新的活动播放/已看意图或已确认更新操作时拒绝旧会话的迟到确认覆盖——既阻止旧会话覆盖新会话，又完整支持用户主动回拉（seek-back）、重看（rewatch）及手动切换已看/未看（不采用朴素的 `max(position)`）。
7. **恢复播放读取本地有效进度（迁自 PR #47）**：`RealPlaybackUseCase.prepare(resume = true)` 优先经 `CachedMediaUserState.selectEffectiveByMediaIds` 读取本地有效进度（含 `Pending`/`InFlight` 的 `SetProgress` 与 `ReportStop`），覆盖较旧的远端 `resumePosition`；若存在更新的待发 `SetWatched`，则不回退到旧远端位置。
8. **同步中心取消与清空规则（延续 ADR-0072）**：`Pending` `ReportStop` 可被取消，`InFlight` `ReportStop` 不可取消；`clearQueue` 仅清理 `Pending` + `Failed`，不动 `InFlight`；取消后有效用户态由 SQL 从剩余有效意图重新派生（不引入影子表），取消 `ReportStop` 不影响同媒体的其他待发操作。
9. **播放器释放与终态持久化解耦**：`PlayerPlaybackEventBridge` 将远端等待锁与本地终态锁分离，`reportCompleted` 等待远端确认期间绝不阻塞 `close()`/`reportStopped()`；`PlayerRoute` 退出 `finally` 使用独立 `try/catch/finally` 保护 `eventBridge.close()`，确保 `activePlayer.release()` 与诊断回调始终执行。
10. **至少一次（At-Least-Once）投递边界**：网络响应丢失时 `ReportStop` 按退避重试重发；历史未携带 `playSessionId`/`clientPlaybackSessionId` 的队列载荷继续兼容发送，不伪造会话标识。

## 验证与代价

- 覆盖 11 项核心场景及 PR #47 迁移用例：UUID 进程重启唯一性、连续两次离线播放进度覆盖、旧会话迟到确认拦截与主动回拉/重看、丢失响应重发、早完成竞态与离线即时失败、`reportCompleted` 等待期间 `close()` 不阻塞、同步中心取消/清空与 `InFlight` 保护、历史无 `playSessionId` 载荷兼容、双向 `SetWatched`/`ReportStop` 顺序、停止后无订阅者/总线抛错安全，以及 `RealPlaybackUseCase.prepare(resume = true)` 本地有效进度覆盖与停止入队 trace。
- 代价：自然播放完成时的自动续播在离线或服务不可达时会按 Option A 明确失败且不自动跳下一集，以维持 ADR `928e8f54`「完成上报成功后才续播」的既定用户契约；队列中可能短暂并存来自不同播放会话的 `InFlight` 与 `Pending` 停止/进度行，由单调确认序号与同会话清理共同收敛。
