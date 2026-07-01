package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import me.paxton.yanamix.ui.foundation.theme.focusHighlight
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
    color: Color = MaterialTheme.colorScheme.surface,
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

    // 底色层：卡片容器自身的背景色，悬停时从 color 过渡到 focusHighlight，填满整个卡片。
    val backgroundColor by animateColorAsState(
        targetValue = if (isHighlighted) MaterialTheme.colorScheme.focusHighlight else color,
        animationSpec = spring(),
        label = "highlightBackground",
    )

    Column(
        modifier = modifier
            .clip(shape)
            .background(backgroundColor)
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
            }
            .padding(contentPadding),
    ) {
        CompositionLocalProvider(
            LocalContentColor provides contentColor,
            LocalCardHighlighted provides isHighlighted,
        ) {
            content()
        }
    }
}
