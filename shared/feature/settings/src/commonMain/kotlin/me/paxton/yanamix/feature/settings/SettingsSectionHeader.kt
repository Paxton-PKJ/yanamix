package me.paxton.yanamix.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import me.paxton.yanamix.ui.foundation.component.SectionHeader

/**
 * 设置页专用的分组子标题：在通用 [SectionHeader] 之上强化「存在感」。
 *
 * 相对 [SectionHeader] 的默认样式（titleSmall 14sp / Medium）：设置页把子标题提到
 * 15sp / SemiBold（在主题 `titleMedium` 基础上把字号收到 15sp、字重加到 [FontWeight.SemiBold]，
 * 见 me.paxton.yanamix.ui.foundation.theme 的 rememberYanamixTypography），让「版本信息 / 滑动手势」等
 * 分组标题从下方卡片中更清晰地分离、层级更明确，又不过分抢眼。颜色沿用主题 `primary`。
 *
 * 刻意在设置模块内封装、而非改动 foundation 的 [SectionHeader] 默认值：该默认值同样被
 * person-details 等模块复用，改默认会把设置页的诉求泄漏到阶段外页面。
 */
@Composable
fun SettingsSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    SectionHeader(
        title = title,
        modifier = modifier,
        actionLabel = actionLabel,
        onAction = onAction,
        titleStyle = MaterialTheme.typography.titleMedium.copy(
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        ),
    )
}
