package me.paxton.yanamix.data.sync

import kotlinx.coroutines.flow.SharedFlow

interface FailedOperationsStore {
    val stateChanges: SharedFlow<Unit>
    suspend fun failedOperations(): List<PendingOperationRecord>
    suspend fun retryFailedOperation(id: Long)
    suspend fun discardFailedOperation(id: Long)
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
