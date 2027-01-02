package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

/**
 * 聚合页单服务器回退提示条（ADR-0042 §3）：参与聚合服务器仅剩 1 台时显式提示，不静默假装聚合。
 */
@Composable
fun FallbackNotice(
    message: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacingL, vertical = spacingXS)
            .statusLiveRegion(StatusLiveRegionRole.Status),
    )
}

/**
 * 聚合页通用服务器分区块（ADR-0042 / ADR-0066）：
 *
 * 统一渲染分区标题行（前置固定槽位 [YanamixRefreshButton] + 服务器名称）及
 * [PartitionStatus.Loading] / [PartitionStatus.Degraded] / [PartitionStatus.Success] 三态布局；
 * 具体内容轨或网格由各聚合页通过 [content] slot 提供。
 */
@Composable
fun <T> ServerPartitionSection(
    partition: ServerPartition<T>,
    retryContentDescription: String,
    emptyMessage: String,
    degradedMessage: (DomainError) -> String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (List<T>) -> Unit,
) {
    val snackbarManager = LocalAppSnackbarManager.current
    val serverLabel = partition.server.name.ifBlank { partition.server.baseUrl }
    val degradedStatus = partition.status as? PartitionStatus.Degraded
    val resolvedDegradedMessage = degradedStatus?.let { "$serverLabel: ${degradedMessage(it.error)}" }
    LaunchedEffect(snackbarManager, partition.server.id, resolvedDegradedMessage) {
        if (resolvedDegradedMessage != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = resolvedDegradedMessage,
                    severity = AppSnackbarSeverity.Error,
                    actionLabel = retryContentDescription,
                    dedupeKey = "aggregate-partition-degraded:${partition.server.id.value}",
                    onAction = onRetry,
                ),
            )
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacingL),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            YanamixRefreshButton(
                isRefreshing = partition.status == PartitionStatus.Loading,
                onRefresh = onRetry,
                contentDescription = retryContentDescription,
            )
            Text(
                text = serverLabel,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        when (partition.status) {
            is PartitionStatus.Degraded -> {
                if (partition.items.isNotEmpty()) {
                    content(partition.items)
                }
            }
            PartitionStatus.Loading -> if (partition.items.isNotEmpty()) {
                content(partition.items)
            }
            PartitionStatus.Success -> if (partition.items.isEmpty()) {
                Text(
                    text = emptyMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = spacingL)
                        .statusLiveRegion(StatusLiveRegionRole.Status),
                )
            } else {
                content(partition.items)
            }
        }
    }
}
