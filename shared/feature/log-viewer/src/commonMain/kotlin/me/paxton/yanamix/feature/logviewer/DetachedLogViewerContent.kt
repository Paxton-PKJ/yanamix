package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

/**
 * 独立日志窗口的页面内容（ADR-0049）。
 *
 * 与主窗口内的 [LogViewerRoute] 共用同一个 [LogViewerScreen] 与 [LogViewerTrailingActions]，差异只在窗口
 * 语义的外壳：这里没有「返回设置」（独立窗口无导航栈），改为自带标题行 + 置顶开关；窗口关闭由平台侧的
 * 原生关闭按钮处理，不在内容里放关闭按钮。
 *
 * 该窗口用的是**独立** Holder（弹出时主窗口的日志页条目已出栈、其 Holder 已释放），故暂停/筛选状态与
 * 主窗口内页面互不影响。
 */
@Composable
fun DetachedLogViewerContent(
    holder: LogViewerStateHolder,
    alwaysOnTop: Boolean,
    onToggleAlwaysOnTop: () -> Unit,
) {
    val state by holder.state.collectAsState()
    val autoRefreshEnabled by holder.autoRefreshEnabled.collectAsState()
    val scope = rememberCoroutineScope()

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = localizedAppText(simplifiedChinese = "日志查看器", english = "Log viewer"),
                    style = MaterialTheme.typography.titleMedium,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onToggleAlwaysOnTop) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = if (alwaysOnTop) {
                                localizedAppText(simplifiedChinese = "取消窗口置顶", english = "Unpin window")
                            } else {
                                localizedAppText(simplifiedChinese = "窗口置顶", english = "Pin window")
                            },
                            tint = if (alwaysOnTop) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    LogViewerTrailingActions(
                        autoRefreshEnabled = autoRefreshEnabled,
                        onToggleAutoRefresh = { holder.toggleAutoRefresh() },
                        onFilterLevelSelected = { level ->
                            scope.launch { holder.filterByLevel(level) }
                        },
                        onClearLogs = {
                            scope.launch { holder.clearLogs() }
                        },
                    )
                }
            }

            HorizontalDivider()

            // weight(1f) 而非 fillMaxSize()：Column 对非加权子项按**传入的**最大高度测量，不是剩余高度。
            // 用 fillMaxSize() 会让这个 Box 索要整窗高度，而它起始于标题行 + 分隔线之下（约 65dp），
            // 于是列表底部被顶到窗口之外——最后几行看不到也滚不出来，窗口越矮（下限 320dp）占比越大。
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                LogViewerScreen(
                    state = state,
                    onFilterLevelSelected = { level ->
                        scope.launch { holder.filterByLevel(level) }
                    },
                    onClearLogs = {
                        scope.launch { holder.clearLogs() }
                    },
                    trailingActions = {},
                )
            }
        }
    }
}
