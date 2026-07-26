package me.paxton.yanamix.feature.persondetails

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef

@Composable
fun PersonDetailsRoute(
    holder: PersonDetailsStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    /**
     * 顶部按钮主题回传：根据 hero 图片亮度与滚动位置动态决定悬浮按钮（返回/刷新）应使用亮色还是暗色。
     * true = 使用亮色按钮（暗色背景），false = 使用暗色按钮（亮色背景），null = 使用主题默认色。
     */
    onTopButtonThemeChange: (Boolean?) -> Unit = {},
) {
    val state by holder.state.collectAsState()

    PersonDetailsScreen(
        state = state,
        onRetry = { holder.retry() },
        onRefresh = { holder.forceRefresh() },
        onMediaClick = onMediaClick,
        onBack = onBack,
        contentPadding = contentPadding,
        onTopButtonThemeChange = onTopButtonThemeChange,
    )
}
