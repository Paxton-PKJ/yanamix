package me.paxton.yanamix.feature.synccenter

import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.SyncErrorKind

/**
 * 同步中心 sheet 的内容状态：`SyncQueueObserver` 快照的 UI 投影（ADR-0072 决策 C）。
 *
 * [Loading]、[Error] 与 [Content] 的 `groups` 为空是**三个不同的状态**，不是同一个状态的写法：
 * 状态源 `SyncQueueObserver.observation` 显式区分「还没读到」「读失败」与「读到了、队列确实是空的」，
 * 界面不得把前两者合并进空队列——那会把「读失败 / 未就绪」显示成「没有待同步的更改」。
 */
sealed interface SyncCenterUiState {
    /** 订阅尚未发射（首次发射之前没有值，或手动重试读取进行中）。 */
    data object Loading : SyncCenterUiState

    /** 本地队列读取失败（与 [Loading] 及空队列分开，ADR-0072 决策 C）。 */
    data class Error(
        val error: DomainError.StorageFailure,
    ) : SyncCenterUiState

    data class Content(
        /** 按服务器分组，**顺序 = 该服务器在队列中首次出现的行序**（队列本身按 id 排序）。 */
        val groups: List<ServerGroup>,
        /** 清空不影响的行数（`InFlight`），用于确认框如实报数。 */
        val inFlightCount: Int,
        /** 网络门控当前状态，随快照更新（本模块不据此改变动作可用性——动作由队列状态决定）。 */
        val isOnline: Boolean,
        val clearConfirm: ClearConfirm,
        /** 最近一次恢复动作（取消/重试/丢弃/清空）的本地存储错误；非空时展示本地化提示且不改列表。 */
        val actionError: DomainError? = null,
    ) : SyncCenterUiState
}

/**
 * 一个服务器（或其队列行所属的服务器身份）下的行。
 *
 * [serverName] 在该服务器已被删除、或名字查询失败时**回落为 [serverId] 原文**——那是真实身份，
 * 不编造占位名（同 .1 对摘要缺失行的处置口径）。
 */
data class ServerGroup(
    val serverId: String,
    val serverName: String,
    /** 该服务器被 401/403 暂停（`SyncQueueSnapshot.blockedServerIds` 命中）。 */
    val blocked: Boolean,
    val rows: List<RowUi>,
)

data class RowUi(
    val id: Long,
    val kind: PendingOperationKind,
    val state: PendingOperationState,
    val summary: RowSummary,
    /** 最后一次失败的错误分类（类型化枚举，UI 层经 [presentSyncFailure] 本地化展示）。 */
    val lastErrorKind: SyncErrorKind?,
    val attemptCount: Long,
    /** 退避截止时刻（`next_attempt_at_epoch_ms`）；非空表示该行被退避推迟过。 */
    val backoffUntilEpochMs: Long?,
)

/**
 * 条目摘要。LEFT JOIN 未命中（`title == null`）时是 [Missing]，
 * **不得**用 `entityId` 冒充标题（stage plan §4 `.3`）。
 */
sealed interface RowSummary {
    data class Known(
        val title: String,
        /** `CachedMediaItem.type` 原文（`MediaType.name`），仅用于判定形态与给出类型标签。 */
        val type: String?,
        val seriesTitle: String?,
        val seasonNumber: Long?,
        val episodeNumber: Long?,
    ) : RowSummary

    data object Missing : RowSummary
}

/** 清空确认框的显隐（与队列列表分开：它不受上游重发射影响）。 */
sealed interface ClearConfirm {
    data object Hidden : ClearConfirm

    /** [inFlightCount] 是**点击清空那一刻**的在途计数，不随后续快照变化而变化。 */
    data class Visible(val inFlightCount: Int) : ClearConfirm
}
