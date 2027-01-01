package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    /**
     * 为 true 且 [onTitleClick] 非空时，在标题右侧展示一个可点击进入的 `>`（chevron）提示，
     * 与标题同属点击区。用于「标题即入口」的可点 rail 标题（如媒体库分类 rail）。
     */
    showChevron: Boolean = false,
    /**
     * 紧跟标题（及 [showChevron] 的 `>`）之后的插槽，**不并入标题点击区**（ADR-0062）。
     *
     * 与 [actionLabel] / [onAction] 的区别：后者渲染在行尾最右端（标题 `weight` 之后），
     * 用于「查看全部」这类行级操作；本插槽紧贴标题左对齐，用于挂该分区自己的重试按钮——
     * 位置需与标题相邻才能表达「是这个分区失败了」。
     */
    afterTitle: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = spacingM, end = spacingM, top = spacingM, bottom = spacingXS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 可点时 weight(fill=false)：占位上限仍是剩余行宽（长标题可 ellipsis），
        // 实测宽度贴合文字，不把行内空白一并点进详情。标题 + chevron 同属一个点击区：
        // chevron 存在时把二者包进同一 Row，一起触发 onTitleClick。
        if (onTitleClick != null && showChevron) {
            val titleInteractionSource = remember { MutableInteractionSource() }
            val isTitleFocused by titleInteractionSource.collectIsFocusedAsState()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(weight = 1f, fill = false)
                    .yanamixFocusRing(
                        focused = isTitleFocused,
                        shape = MaterialTheme.shapes.small,
                    )
                    .clickable(
                        interactionSource = titleInteractionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = onTitleClick,
                    )
                    .semantics { heading() },
            ) {
                Text(
                    text = title,
                    style = titleStyle,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = null,
                    tint = titleColor,
                    modifier = Modifier
                        .padding(start = spacingXS)
                        .size(20.dp),
                )
            }
        } else {
            val titleModifier = if (onTitleClick != null) {
                val titleInteractionSource = remember { MutableInteractionSource() }
                val isTitleFocused by titleInteractionSource.collectIsFocusedAsState()
                Modifier
                    .weight(weight = 1f, fill = false)
                    .yanamixFocusRing(
                        focused = isTitleFocused,
                        shape = MaterialTheme.shapes.small,
                    )
                    .clickable(
                        interactionSource = titleInteractionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = onTitleClick,
                    )
            } else if (afterTitle != null) {
                // 有紧邻插槽时不吃满剩余行宽，否则插槽会被推到行尾、失去「紧贴标题」的语义。
                Modifier.weight(weight = 1f, fill = false)
            } else {
                Modifier.weight(1f)
            }
            Text(
                text = title,
                style = titleStyle,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = titleModifier.semantics { heading() },
            )
        }
        if (afterTitle != null) {
            Spacer(modifier = Modifier.width(spacingXS))
            afterTitle()
        }
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.width(spacingS))
            TextButton(onClick = onAction) {
                Text(text = actionLabel)
            }
        }
    }
}
