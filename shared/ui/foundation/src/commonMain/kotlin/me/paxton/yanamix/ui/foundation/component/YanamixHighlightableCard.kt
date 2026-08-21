package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import me.paxton.yanamix.ui.foundation.theme.cardHighlightShadow
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingS

// 透传当前卡片是否处于高亮态（悬停/焦点/按压），供内容里的图片读取后驱动缩放动画。
val LocalCardHighlighted = compositionLocalOf { false }

@Composable
fun YanamixHighlightableCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.Button,
    contentDescription: String? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    /**
     * 未高亮时的底板色。默认 [Color.Transparent]：常态不显示底板。
     * 高亮时改用半透明阴影 [cardHighlightShadow]（按明暗主题切换），不再在两色间动画以免闪烁。
     */
    color: Color = Color.Transparent,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(spacingS),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable () -> Unit,
) {
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isPressed by interactionSource.collectIsPressedAsState()
    val isHighlighted = isHovered || isFocused || isPressed

    // 半透明阴影底板：显色随明暗主题（浅色黑影 / 深色浅影）；无 animateColorAsState，避免两色闪烁。
    val plateColor = if (isHighlighted) {
        MaterialTheme.colorScheme.cardHighlightShadow
    } else {
        color
    }

    // 透明底板卡（常态无底板）的内容直接坐在页面背景上；开启毛玻璃后那层背景是「模糊图 + 用户可调遮罩」
    // 的合成结果，可与主题极性相反，故 [contentColor] 按真实背景对比度自适应（ADR-0050）。
    // 仅在 [color] 完全透明时生效：底板不透明的卡（如跨服务器海报卡的 surfaceVariant 实底）由底板自身
    // 保证对比度，反色只会把文字压进底板同色。毛玻璃未开启时 readableOnPageBackground 原样返回。
    // 高亮态的 cardHighlightShadow（alpha 0.14~0.16）不参与判定——该幅度不足以改变极性。
    val resolvedContentColor = if (color.alpha == 0f) {
        readableOnPageBackground(contentColor)
    } else {
        contentColor
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(plateColor)
            .then(
                Modifier.clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    role = role,
                    onClick = onClick,
                ),
            )
            .then(if (border != null) Modifier.border(border, shape) else Modifier)
            .semantics {
                this.role = role
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            },
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
        ) {
            CompositionLocalProvider(
                LocalContentColor provides resolvedContentColor,
                LocalCardHighlighted provides isHighlighted,
            ) {
                content()
            }
        }
    }
}
