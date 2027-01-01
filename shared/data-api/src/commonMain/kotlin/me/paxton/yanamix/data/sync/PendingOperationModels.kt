package me.paxton.yanamix.data.sync

import kotlinx.coroutines.flow.SharedFlow
import me.paxton.yanamix.domain.error.DomainResult

interface FailedOperationsStore {
    val stateChanges: SharedFlow<Unit>
    suspend fun failedOperations(): DomainResult<List<PendingOperationRecord>>
    suspend fun retryFailedOperation(id: Long): DomainResult<Unit>
    suspend fun discardFailedOperation(id: Long): DomainResult<Unit>
}

enum class PendingOperationKind {
    SetFavorite,
    SetWatched,
    SetProgress,
    ReportStop,
}

enum class PendingOperationState {
    Pending,
    InFlight,
    Failed,
}

data class PendingOperationRecord(
    val id: Long,
    val serverId: String,
    val userId: String,
    val entityId: String,
    val kind: PendingOperationKind,
    val payload: String,
    val coalesceKey: String,
    val state: PendingOperationState,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val attemptCount: Long,
    val nextAttemptAtEpochMs: Long?,
    val responseReceivedAtEpochMs: Long?,
    val lastErrorKind: String?,
    val lastErrorDetail: String?,
)
