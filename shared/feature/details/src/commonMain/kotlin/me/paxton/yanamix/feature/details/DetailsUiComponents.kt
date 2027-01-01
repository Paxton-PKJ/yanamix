package me.paxton.yanamix.feature.details

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.component.rememberNestedControlScale
import me.paxton.yanamix.ui.foundation.component.yanamixFocusRing
import me.paxton.yanamix.ui.foundation.theme.CardCornerButtonScrimColor
import me.paxton.yanamix.ui.foundation.theme.iconSizeSmall
import me.paxton.yanamix.ui.foundation.theme.neutralPageForegroundColor
import me.paxton.yanamix.ui.foundation.theme.readableNonTextColorOnBackground
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 按当前主题明暗给出的中性前景基色（暗色主题白、亮色主题黑）。
 *
 * 这是**未经对比度校正**的偏好色；毛玻璃下的实际取值由 [readableOnPageBackground] 按真实页面背景决定
 * （ADR-0050）。毛玻璃关闭时二者等价，即本页改动前的行为。
 */
@Composable
internal fun detailsNeutralForeground(): Color = neutralPageForegroundColor()

/**
 * 详情卡片图片角标按钮：半透明圆形底衬 + 图标，供集/季卡片的收藏与已看操作复用。
 *
 * 自带独立的聚焦 / 悬停放大动画，并在激活时向所属卡片认领高亮，使卡片本身退回非高亮态
 * （不显示高亮底板、缩略图不放大）——指针压在角标上时焦点语义归该按钮，见 [rememberNestedControlScale]。
 */
@Composable
internal fun DetailsCardCornerButton(
    onClick: () -> Unit,
    focusReturnRequester: FocusRequester,
    contentDescription: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale = rememberNestedControlScale(interactionSource)
    val loadingState = appStringResource(AppStrings.a11y_state_loading)
    var focusReturnRequest by remember { mutableStateOf(0L) }
    LaunchedEffect(focusReturnRequest) {
        if (focusReturnRequest > 0L) {
            // Desktop 会在点击回调后最终提交指针焦点；跨一帧再归还，避免子按钮重新成为最终焦点。
            withFrameNanos {}
            focusReturnRequester.requestFocus()
        }
    }
    val resolvedTint = readableNonTextColorOnBackground(
        preferred = tint,
        background = CardCornerButtonScrimColor.compositeOver(Color.Black),
    )
    Box(
        modifier = modifier
            .padding(spacingXS)
            .size(28.dp)
            // 缩放挂在定尺之后：以自身中心为原点放大，不挤动同层另一个角标，也不改变布局尺寸。
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .yanamixFocusRing(
                focused = isFocused,
                shape = CircleShape,
                inset = false,
            )
            .clip(CircleShape)
            .background(CardCornerButtonScrimColor)
            // hoverable + clickable 共用同一 interactionSource，保证认领与实际交互同步；
            // indication = null 沿用本项目卡片/角标一律自绘反馈、不用默认涟漪的既有约定。
            .hoverable(interactionSource, enabled = enabled && !loading)
            .clickable(
                enabled = enabled && !loading,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    onClick()
                    focusReturnRequest++
                },
            )
            .semantics {
                this.contentDescription = contentDescription
                if (loading) {
                    this.stateDescription = loadingState
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = resolvedTint,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = resolvedTint,
                modifier = Modifier.size(iconSizeSmall),
            )
        }
    }
}

@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    val textColor = detailsNeutralForeground()
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = textColor,
        modifier = modifier.semantics { heading() },
    )
}
