package me.paxton.yanamix.data.media

import me.paxton.yanamix.data.mapStorageErrors
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class RealMediaUserDataUseCase(
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val dataChangeBus: DataChangeBus,
    private val pendingOperationStore: PendingOperationStore,
) : MediaUserDataUseCase {
    override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> = writeWatchState(ref, WatchStatus.Watched)

    override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> = writeWatchState(ref, WatchStatus.Unwatched)

    private suspend fun writeWatchState(
        ref: MediaRef,
        status: WatchStatus,
    ): DomainResult<Unit> = withStorageErrorMapping {
        // 本地已看状态写入的唯一实现（markWatched / markUnwatched 共用），是用户状态的第二处写入口。
        // 与 CachingMediaRepository.setFavorite 同口径：自建 trace，使入队留证日志与来源变更广播聚成
        // 一个操作节点，而不是散成素行。此前漏包，真机实测两处写入口合计贡献剩余 10 条素行中的 3 条。
        withNewTrace {
            val deletionEpoch = pendingOperationStore.currentDeletionEpoch(ref.serverId.value)
            val session = readStoredSession(ref.serverId, settingsStore, tokenStore)
                ?: return@withNewTrace unauthorized(ref.serverId)
            // The queue is the local commit point. The server reporter is deliberately not touched here;
            // the production synchronizer owns all network replay and may run later when the device is online.
            val enqueued = pendingOperationStore.enqueueIfCurrent(
                PendingOperationInput(
                    serverId = session.serverId.value,
                    userId = session.user.id.value,
                    entityId = ref.mediaId.value,
                    kind = PendingOperationKind.SetWatched,
                    payload = status.name,
                ),
                expectedDeletionEpoch = deletionEpoch,
            ) {
                // Notify off-screen pages after the durable local intent is committed so they re-read the
                // effective projection. Only the concrete ref/value is published; no server success is implied.
                // 回调在存储块内、事务提交之后执行（ADR-0051 v1.2 §3.2 手段 1）：调用方此刻被取消
                // 也丢不掉这条通知，而它拿不到返回值、不会用旧结果覆盖新状态。
                dataChangeBus.emit(
                    DataChangeEvent.WatchedChanged(ref = ref, watched = status == WatchStatus.Watched),
                )
            }
            if (enqueued == null) return@withNewTrace unauthorized(ref.serverId)
            DomainResult.Success(Unit)
        }
    }

    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> =
        mapStorageErrors({ error ->
            DomainResult.Failure(DomainError.ExternalFailure("Media user data storage failure.", error.message))
        }) { block() }

    private fun <T> unauthorized(serverId: ServerId): DomainResult<T> = DomainResult.Failure(
        DomainError.Unauthorized("No active Emby session for server: ${serverId.value}"),
    )
}
