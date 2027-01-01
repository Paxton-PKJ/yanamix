package me.paxton.yanamix.feature.synccenter

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.domain.error.SyncErrorKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.ui.foundation.i18n.presentSyncFailure
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.appPluralStringResource

internal const val SyncCenterLoadingTestTag = "sync-empty-loading"
internal const val SyncCenterEmptyTestTag = "sync-empty-none"
internal const val SyncCenterErrorTestTag = "sync-empty-error"
internal const val SyncCenterRetryLoadTestTag = "sync-retry-load"
internal const val SyncCenterActionErrorTestTag = "sync-action-error"
internal const val SyncClearTestTag = "sync-clear"
internal const val SyncClearConfirmTestTag = "sync-clear-confirm"

internal fun syncRowCancelTestTag(id: Long): String = "sync-row-cancel-$id"

internal fun syncRowRetryTestTag(id: Long): String = "sync-row-retry-$id"

internal fun syncRowDiscardTestTag(id: Long): String = "sync-row-discard-$id"

internal fun syncGroupReLoginTestTag(serverId: String): String = "sync-group-relogin-$serverId"

/**
 * 同步中心 sheet 的**内容**（不含容器与触发：容器是 foundation 的 `YanamixSideSheet`，
 * 触发与开合状态在 app-shell）。
 *
 * 状态与文案的对应关系：
 * - [SyncCenterUiState.Loading] 与 `Content(groups = 空)` 渲染**不同的**文案——「未读到」不是「队列为空」。
 * - 行的可用动作由行状态决定：`Pending` → 取消；`Failed` → 重试 / 丢弃；`InFlight` → 只读（无按钮）。
 *   `InFlight` 的状态词与清空确认框正文复用同一份文案来源（[inFlightStatusText]）。
 * - 摘要缺失（[RowSummary.Missing]）只显示「摘要不可用」状态词，**不显示**任何条目 id 冒充标题。
 *
 * **布局前提**：本组件要求宿主给出有界高度（生产侧是 `YanamixSideSheet` 的 `fillMaxHeight()` 面板）。
 * 标题行固定在顶部，列表区按剩余高度滚动——离线积压时队列可以很长，不能要求用户先清空一部分
 * 才能看到底下那张失败行。
 */
@Composable
fun SyncCenterContent(
    state: SyncCenterUiState,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDiscard: (Long) -> Unit,
    onClearAll: () -> Unit,
    onConfirmClear: () -> Unit,
    onDismissClear: () -> Unit,
    onReLogin: (serverId: String) -> Unit,
    onRetryLoad: () -> Unit = {},
    onDismissActionError: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val displayLanguage = LocalAppDisplayLanguage.current
    Column(modifier = modifier.fillMaxSize()) {
        HeaderRow(state = state, onClearAll = onClearAll)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacingM, vertical = spacingS),
        ) {
            when (state) {
                SyncCenterUiState.Loading -> StatusText(tag = SyncCenterLoadingTestTag, text = loadingText)

                is SyncCenterUiState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = spacingS)
                            .testTag(SyncCenterErrorTestTag),
                    ) {
                        Text(
                            text = presentDomainError(state.error, displayLanguage),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.statusLiveRegion(StatusLiveRegionRole.Status),
                        )
                        TextButton(
                            onClick = onRetryLoad,
                            modifier = Modifier
                                .padding(top = spacingXS)
                                .testTag(SyncCenterRetryLoadTestTag),
                        ) {
                            Text(retryText)
                        }
                    }
                }

                is SyncCenterUiState.Content -> {
                    state.actionError?.let { actionError ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = spacingS)
                                .testTag(SyncCenterActionErrorTestTag),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = presentDomainError(actionError, displayLanguage),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .weight(1f)
                                    .statusLiveRegion(StatusLiveRegionRole.Status),
                            )
                            TextButton(onClick = onDismissActionError) {
                                Text(closeText)
                            }
                        }
                    }
                    if (state.groups.isEmpty()) {
                        StatusText(tag = SyncCenterEmptyTestTag, text = emptyQueueText)
                    } else {
                        state.groups.forEach { group ->
                            ServerGroupSection(
                                group = group,
                                onCancel = onCancel,
                                onRetry = onRetry,
                                onDiscard = onDiscard,
                                onReLogin = onReLogin,
                            )
                        }
                    }
                }
            }
        }
    }

    val clearConfirm = (state as? SyncCenterUiState.Content)?.clearConfirm
    if (clearConfirm is ClearConfirm.Visible) {
        ClearQueueDialog(
            inFlightCount = clearConfirm.inFlightCount,
            onConfirm = onConfirmClear,
            onDismiss = onDismissClear,
        )
    }
}

/** 标题行：「同步」+ 清空。清空只在真的有待同步 / 失败行（`Pending` + `Failed`）时可用。 */
@Composable
private fun HeaderRow(state: SyncCenterUiState, onClearAll: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = spacingM, end = spacingS, top = spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = syncTitleText,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = onClearAll,
            enabled = clearableCount(state) > 0,
            modifier = Modifier.testTag(SyncClearTestTag),
        ) {
            Text(clearText)
        }
    }
    HorizontalDivider()
}

/** 可被清空动作删掉的行数（`Pending` + `Failed`）；`InFlight` 不动，故不计入。 */
private fun clearableCount(state: SyncCenterUiState): Int =
    (state as? SyncCenterUiState.Content)?.groups?.sumOf { group ->
        group.rows.count {
            it.state == PendingOperationState.Pending || it.state == PendingOperationState.Failed
        }
    } ?: 0

@Composable
private fun StatusText(tag: String, text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = spacingS).testTag(tag),
    )
}

/** 分组头：服务器名（被暂停时附「登录失效」与「重新登录」入口），随后是该服务器的行。 */
@Composable
private fun ServerGroupSection(
    group: ServerGroup,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDiscard: (Long) -> Unit,
    onReLogin: (serverId: String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = spacingM)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = group.serverName,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (group.blocked) {
                Text(
                    text = blockedServerText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(
                    onClick = { onReLogin(group.serverId) },
                    modifier = Modifier.testTag(syncGroupReLoginTestTag(group.serverId)),
                ) {
                    Text(reLoginText)
                }
            }
        }
        group.rows.forEach { row ->
            RowItem(row = row, onCancel = onCancel, onRetry = onRetry, onDiscard = onDiscard)
        }
    }
}

@Composable
private fun RowItem(
    row: RowUi,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDiscard: (Long) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = spacingS)) {
        Text(text = row.summary.primaryText(), style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                rowStatusText(row)?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            RowActions(row = row, onCancel = onCancel, onRetry = onRetry, onDiscard = onDiscard)
        }
    }
}

/**
 * 行的状态词。`InFlight` 用的就是清空确认框正文里的那一份文案（[inFlightStatusText]），
 * 两处不各写一份——否则「正在发送」与「N 项正在发送」会各自漂移。
 */
@Composable
private fun rowStatusText(row: RowUi): String? = when (row.state) {
    PendingOperationState.Pending -> if (row.backoffUntilEpochMs != null) waitingRetryText else null
    PendingOperationState.InFlight -> inFlightStatusText
    PendingOperationState.Failed -> presentSyncFailure(row.lastErrorKind ?: SyncErrorKind.Unknown)
}

/** 行内动作：用户能做什么**只由行状态决定**（Pending 可取消 / Failed 可重试丢弃 / InFlight 只读）。 */
@Composable
private fun RowActions(
    row: RowUi,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDiscard: (Long) -> Unit,
) {
    when (row.state) {
        PendingOperationState.Pending -> TextButton(
            onClick = { onCancel(row.id) },
            modifier = Modifier.testTag(syncRowCancelTestTag(row.id)),
        ) {
            Text(cancelText)
        }

        PendingOperationState.Failed -> {
            TextButton(
                onClick = { onRetry(row.id) },
                modifier = Modifier.testTag(syncRowRetryTestTag(row.id)),
            ) {
                Text(retryText)
            }
            TextButton(
                onClick = { onDiscard(row.id) },
                modifier = Modifier.testTag(syncRowDiscardTestTag(row.id)),
            ) {
                Text(discardText)
            }
        }

        // 请求已在发送中：没有可执行的动作，只有状态词。
        PendingOperationState.InFlight -> Unit
    }
}

/**
 * 清空确认框。正文显式写出「N 项正在发送，不会被清除」（N = 点击清空那一刻的在途计数）——
 * 清空按钮容易被读成「把队列清干净」，而在途行**故意留在队列里**（ADR-0072 决策 A）。
 *
 * **N = 0 时这句不显示**：没有在途行时它是纯噪音，只会让用户以为有东西没被清掉。
 */
@Composable
private fun ClearQueueDialog(inFlightCount: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    YanamixDialog(
        title = clearConfirmTitleText,
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag(SyncClearConfirmTestTag)) {
                Text(clearText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(cancelText)
            }
        },
    ) {
        Text(text = clearConfirmBodyText)
        if (inFlightCount > 0) {
            Text(
                text = retainedInFlightText(inFlightCount),
                modifier = Modifier.padding(top = spacingXS),
            )
        }
    }
}

// ── 文案（全部来自共享 Compose 字符串资源） ──

private val syncTitleText: String @Composable get() = appStringResource(AppStrings.sync_center_title)
private val clearText: String @Composable get() = appStringResource(AppStrings.sync_center_clear)
private val cancelText: String @Composable get() = appStringResource(AppStrings.common_cancel)
private val closeText: String @Composable get() = appStringResource(AppStrings.common_close)
private val retryText: String @Composable get() = appStringResource(AppStrings.sync_center_retry)
private val discardText: String @Composable get() = appStringResource(AppStrings.sync_center_discard)
private val reLoginText: String @Composable get() = appStringResource(AppStrings.sync_center_relogin)
private val blockedServerText: String @Composable get() = appStringResource(AppStrings.sync_center_blocked)
private val loadingText: String @Composable get() = appStringResource(AppStrings.sync_center_loading)
private val emptyQueueText: String @Composable get() = appStringResource(AppStrings.sync_center_empty)
private val missingSummaryText: String @Composable get() = appStringResource(AppStrings.sync_center_missing_summary)
private val waitingRetryText: String @Composable get() = appStringResource(AppStrings.sync_center_waiting_retry)
private val clearConfirmTitleText: String @Composable get() = appStringResource(AppStrings.sync_center_clear_confirm_title)
private val clearConfirmBodyText: String @Composable get() = appStringResource(AppStrings.sync_center_clear_confirm_body)

/** `InFlight` 的状态词。**清空确认框正文复用同一份**（见 [retainedInFlightText]），不写第二份。 */
private val inFlightStatusText: String @Composable get() = appStringResource(AppStrings.sync_center_in_flight)

/** 确认框正文第二句：「N 项正在发送，不会被清除」。 */
@Composable
private fun retainedInFlightText(count: Int): String =
    appPluralStringResource(AppPlurals.sync_center_retained_in_flight, count, count, inFlightStatusText)

/** 集数标记：`S2E3`（季集齐全）/ `E3`（只有集号）/ 无（构不成标记）。 */
private fun episodeMarker(seasonNumber: Long?, episodeNumber: Long?): String? = when {
    seasonNumber != null && episodeNumber != null -> "S${seasonNumber}E${episodeNumber}"
    episodeNumber != null -> "E$episodeNumber"
    else -> null
}

/**
 * 行的主文本：集 →「剧名 · S2E3」；其余 → 标题；摘要缺失 → 「摘要不可用」。
 *
 * 摘要缺失时**不显示类型**：LEFT JOIN 未命中意味着 `CachedMediaItem` 那一行整条不在，
 * 而 `title` 与 `type` 同属该行且都是 `NOT NULL`（`CachedMediaItem.sq`），
 * 故 `title == null` 时 `type` 必然也是 null——没有类型可显示，也没有 id 可以冒充标题。
 */
@Composable
private fun RowSummary.primaryText(): String = when (this) {
    is RowSummary.Known -> {
        val marker = episodeMarker(seasonNumber, episodeNumber)
        if (type == MediaType.Episode.name && marker != null) "${seriesTitle ?: title} · $marker" else title
    }

    RowSummary.Missing -> missingSummaryText
}
