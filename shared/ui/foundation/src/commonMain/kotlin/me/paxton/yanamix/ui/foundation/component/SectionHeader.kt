package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    /** 默认保持历史外观（titleSmall + primary）；媒体库等场景可传入更大字号与 onSurface。 */
    titleStyle: TextStyle = MaterialTheme.typography.titleSmall,
    titleColor: Color = MaterialTheme.colorScheme.primary,
    /**
     * 非空时标题可点；不带 ripple / 选中态 / 悬浮动画，仅触发回调。
     * 用于媒体库分区标题进入对应库全览等「可点但不强调」场景。
     */
    onTitleClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = spacingM, end = spacingM, top = spacingM, bottom = spacingXS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 可点时 weight(fill=false)：占位上限仍是剩余行宽（长标题可 ellipsis），
        // 实测宽度贴合文字，不把行内空白一并点进详情。
        Text(
            text = title,
            style = titleStyle,
            color = titleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (onTitleClick != null) {
                Modifier
                    .weight(weight = 1f, fill = false)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onTitleClick,
                    )
            } else {
                Modifier.weight(1f)
            },
        )
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.width(spacingS))
            TextButton(onClick = onAction) {
                Text(text = actionLabel)
            }
        }
    }
}
