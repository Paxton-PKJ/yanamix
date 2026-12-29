package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.spacingS

// 控件自动隐藏节奏：3 秒无操作后进入淡出，300ms 内淡到完全隐藏。
// 从 PlayerOverlayContent 的私有常量提升为共享，供右侧入口列与锁定层的解除按钮复用**同一**节奏
// （两处各自另拍时长会让锁定前后同一次静止得到不同的隐藏时机）。
internal val OverlayAutoHideDelay = 3.seconds
internal val OverlayFadeDuration = 300.milliseconds

// 右侧中部入口（锁定 / 截图 / 解除）单槽边长与槽间距。锁定前后的上槽必须落在**同一**矩形上，
// 故这两处几何只有一份定义，不给第二套常量。
internal val PlayerSideActionSlotSize = 48.dp
internal val PlayerSideActionSlotSpacing = spacingS

/**
 * 右侧中部入口按钮的统一实现：一颗 48dp **圆角矩形**（[cornerRadiusM]），半透明深色底 + 白色图标，
 * 带 Tooltip 与无障碍 `contentDescription`（锁定入口 `strings.lock`，截图入口 `strings.screenshot`，
 * 解除入口的「解除锁定 / Unlock」）。
 *
 * 为什么高亮必须由按钮**自身**的 shape 决定：Material3 默认 [IconButton] 的 `shape` 是圆形，它会在内部先
 * `clip(CircleShape)` 再画 ripple / hover / focus 高亮；外层再套一个圆角矩形 clip 也救不回来——圆角矩形比
 * 内切圆大，裁不动圆，用户看到的就是「圆的高亮盖在方按钮上」。因此这里用本版 Material3 的
 * [IconButton] 显式 `shape` 重载，把底衬、ripple、hover/focus 高亮收在**同一个圆角矩形**里，与按钮轮廓一致。
 *
 * `enabled=false` 时图标降到 `disabledContentColor`（与底栏 `PlayerIconButton` 同一视觉口径）。[modifier]
 * 原样透传给 [IconButton]，调用方据此挂 `focusRequester` / `onFocusChanged` / `testTag`，不改变本组件的
 * 尺寸与高亮形状。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerSideActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(cornerRadiusM)
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = {
            PlainTooltip {
                Text(label)
            }
        },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = onClick,
            modifier = modifier
                .size(PlayerSideActionSlotSize)
                .semantics { contentDescription = label },
            enabled = enabled,
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = Color.Black.copy(alpha = PlaybackSpeedButtonBackgroundAlpha),
                contentColor = Color.White,
                disabledContainerColor = Color.Black.copy(alpha = PlaybackSpeedButtonBackgroundAlpha),
                disabledContentColor = Color.White.copy(alpha = 0.38f),
            ),
            shape = shape,
        ) {
            Icon(imageVector = icon, contentDescription = null)
        }
    }
}

/**
 * 右侧中部入口列的**共享布局**：上下两个等高槽位，整体由调用方以 `CenterEnd` 对齐（窗口 / 全屏 / 窄窗都
 * 相对播放器区域）。任一槽为 `null` 时用等高 [Spacer] 保位，**不删行**——这样无论另一槽是否存在（截图
 * 能力缺席、锁定态下无截图），上槽始终落在同一 y，解除按钮因此精确复用锁定按钮的矩形，而不是两套常量
 * 各排各的导致垂直跳动。[alpha] 用于跟随 overlay 淡入淡出。
 */
@Composable
internal fun PlayerSideActionColumn(
    top: PlayerSideAction?,
    bottom: PlayerSideAction?,
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
) {
    Column(
        modifier = modifier.alpha(alpha),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(PlayerSideActionSlotSpacing),
    ) {
        PlayerSideActionSlot(top)
        PlayerSideActionSlot(bottom)
    }
}

@Composable
private fun PlayerSideActionSlot(action: PlayerSideAction?) {
    if (action == null) {
        Spacer(modifier = Modifier.size(PlayerSideActionSlotSize))
    } else {
        PlayerSideActionButton(
            icon = action.icon,
            label = action.label,
            onClick = action.onClick,
            modifier = action.modifier,
            enabled = action.enabled,
        )
    }
}

/** 右侧入口列一个槽位的配置；`null` 槽位由 [PlayerSideActionColumn] 以等高 Spacer 保位。 */
internal class PlayerSideAction(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val modifier: Modifier = Modifier,
)
