package me.paxton.yanamix.data.sync

import me.paxton.yanamix.domain.error.DomainError

/**
 * ADR-0072 决策 D 的三档判据，**声明顺序即优先级升序**（`None` 最低、`Blocked` 最高），
 * 故调用方可用 `maxByOrNull { it.ordinal }` 取聚合档位。
 *
 * 判据里**没有任何定时器、没有新增阈值，也不读时钟**（v1.5 / .6-A）。Backlog 只看行自身的
 * 持久化痕迹：「失败过一次」（`last_error_kind` 非空）且尚未成功。退避时长仍来自既有的
 * `RetryBackoffSpec`，但那门只决定同步器什么时候重发，**不是**角标熄灭的条件——
 * 熄灭只有一条路径：`markSucceeded` 删行。
 */
enum class SyncAttention {
    None,
    Backlog,
    Failed,
    Blocked,
}

/** 队列行 + 其条目摘要（摘要缺失时各字段为 null，**不得**用 entityId 冒充标题）。 */
data class SyncQueueRow(
    val id: Long,
    val serverId: String,
    val userId: String,
    val entityId: String,
    val kind: PendingOperationKind,
    val state: PendingOperationState,
    val attemptCount: Long,
    val nextAttemptAtEpochMs: Long?,
    val lastErrorKind: String?,
    val createdAtEpochMs: Long,
    val title: String?,
    val type: String?,
    val seriesTitle: String?,
    val seasonNumber: Long?,
    val episodeNumber: Long?,
)

data class SyncQueueSnapshot(
    val rows: List<SyncQueueRow>,
    val pendingCount: Int,
    val inFlightCount: Int,
    val failedCount: Int,
    val blockedServerIds: Set<String>,
    val isOnline: Boolean,
    val attention: SyncAttention,
    /** 该档对应的计数：Blocked 档 = 被暂停的服务器数，Failed 档 = 失败行数，Backlog 档 = 积压行数。 */
    val attentionCount: Int,
)

/**
 * Typed observation state for `SyncQueueObserver`, preserving ADR-0072 Decision C:
 * [Loading] (not yet read), [Ready] (read succeeded, possibly empty), and [Error]
 * (storage read failed after bounded retries) are distinct states.
 */
sealed interface SyncQueueObservation {
    data object Loading : SyncQueueObservation

    data class Ready(val snapshot: SyncQueueSnapshot) : SyncQueueObservation

    data class Error(val error: DomainError.StorageFailure) : SyncQueueObservation
}
