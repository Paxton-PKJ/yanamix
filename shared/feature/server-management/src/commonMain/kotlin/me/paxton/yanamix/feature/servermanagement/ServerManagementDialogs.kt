package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManager
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManagerItem
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 服务器管理页「媒体库管理」弹窗（ADR-0034）：使用应用标准居中对话框列出该服务器全部媒体库分类，
 * 复选框控制显隐、长按拖动 / 上下移动按钮调整顺序。分类拉取三态（加载/错误/就绪）由子状态 [manager] 表达；
 * 拉取失败（如未登录、网络异常）直接展示真实错误，不伪造成功。
 *
 * 标准对话框没有底部 sheet 的下拉关闭手势，不会与列表内的长按拖拽排序争抢手势；拖拽与
 * 自动滚动继续由 [LibraryCategoryManager] 自身处理。
 */
@Composable
internal fun ServerCategoryManagerSheet(
    manager: ServerCategoryManagerUiState,
    onVisibleChange: (LibraryId, Boolean) -> Unit,
    onReorder: (List<LibraryId>) -> Unit,
    onRetry: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val strings = serverCategoryManagerStrings()
    YanamixDialog(
        title = strings.title,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = strings.close,
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        when (val phase = manager.phase) {
            is ServerCategoryManagerPhase.Loading -> Text(
                text = strings.loading,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = spacingM),
            )
            is ServerCategoryManagerPhase.Error -> {
                val snackbarManager = LocalAppSnackbarManager.current
                val retryLabel = appStringResource(AppStrings.common_retry)
                val currentOnRetry by rememberUpdatedState(onRetry)
                DisposableEffect(snackbarManager) {
                    onDispose {
                        snackbarManager?.tryDismissCurrent()
                    }
                }
                LaunchedEffect(snackbarManager, manager.serverId, phase.message) {
                    snackbarManager?.show(
                        AppSnackbarMessage(
                            text = phase.message,
                            severity = AppSnackbarSeverity.Error,
                            actionLabel = retryLabel,
                            dedupeKey = "server-category-manager-error:${manager.serverId.value}",
                            onAction = { currentOnRetry() },
                        ),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = spacingM),
                    contentAlignment = Alignment.Center,
                ) {
                    YanamixButton(
                        text = retryLabel,
                        onClick = onRetry,
                    )
                }
            }
            is ServerCategoryManagerPhase.Ready -> {
                if (phase.categories.isEmpty()) {
                    Text(
                        text = strings.empty,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = spacingM),
                    )
                } else {
                    LibraryCategoryManager(
                        items = phase.categories.map {
                            LibraryCategoryManagerItem(library = it.library, visible = it.visible)
                        },
                        onVisibilityChanged = onVisibleChange,
                        onOrderChanged = onReorder,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(
                            top = spacingS,
                            bottom = spacingS,
                        ),
                    )
                }
            }
        }
    }
}

private data class ServerCategoryManagerStrings(
    val title: String,
    val loading: String,
    val empty: String,
    val close: String,
)

@Composable
private fun serverCategoryManagerStrings(): ServerCategoryManagerStrings =
    ServerCategoryManagerStrings(
        title = appStringResource(AppStrings.server_category_manager_title),
        loading = appStringResource(AppStrings.server_category_manager_loading),
        empty = appStringResource(AppStrings.server_category_manager_empty),
        close = appStringResource(AppStrings.common_close),
    )

/**
 * 「聚合服务器管理」弹窗（ADR-0042）：列出全部已登录服务器，每行一个开关，控制该服务器是否参与
 * 聚合模式（搜索 / 收藏 / 聚合历史 / 详情判同）。开关状态绑定 [ServerProfile.participatesInAggregation]，
 * 切换即时通过 [onParticipatesChange] 回调持久化（乐观更新 + 失败回滚由状态层承担）。
 *
 * 与「媒体库管理」弹窗一致，使用 [YanamixDialog] 与底部 [YanamixDialogActions]；服务器行复用
 * [YanamixSwitchRow] 并显式使用对话框容器色，避免浅色纯白块或深色纯黑块。
 */
@Composable
internal fun AggregationServerManagerSheet(
    servers: List<ServerProfile>,
    onParticipatesChange: (ServerId, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = aggregationServerManagerStrings()
    YanamixDialog(
        title = strings.title,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = strings.close,
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        if (servers.isEmpty()) {
            Text(
                text = strings.empty,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = spacingM),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(servers, key = { it.id.value }) { server ->
                    YanamixSwitchRow(
                        title = server.name.ifBlank { server.baseUrl },
                        checked = server.participatesInAggregation,
                        onCheckedChange = { checked -> onParticipatesChange(server.id, checked) },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentPadding = PaddingValues(horizontal = spacingL),
                    )
                }
            }
        }
    }
}

private data class AggregationServerManagerStrings(
    val title: String,
    val empty: String,
    val close: String,
)

@Composable
private fun aggregationServerManagerStrings(): AggregationServerManagerStrings =
    AggregationServerManagerStrings(
        title = appStringResource(AppStrings.server_aggregation_manager_title),
        empty = appStringResource(AppStrings.server_aggregation_manager_empty),
        close = appStringResource(AppStrings.common_close),
    )
