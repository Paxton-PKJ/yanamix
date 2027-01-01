package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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

/**
 * 卡片内嵌独立控件（如集卡片图上的收藏 / 已看角标按钮）用来「认领」高亮的通道。
 *
 * 指针移到卡片内的子控件上时，卡片自身的 hover 依旧为真——Compose 的 hover 沿命中路径同时给到父与子，
 * 不像 CSS 那样有「最内层胜出」的语义。若不作处理，悬停角标按钮会同时放大整张卡片，
 * 与「仅按钮进入聚焦、其所属卡片保持非高亮」的要求相反。
 *
 * 因此由子控件在自己 hover / focus / press 时把计数 +1，卡片据此让位（[LocalCardHighlighted] 置 false、
 * 不显示高亮底板）。用**计数**而非布尔：一张卡上有两个角标按钮，快速横扫时新按钮的 enter 可能早于
 * 旧按钮的 exit，布尔会被后到的 exit 提前清零而导致卡片闪一下高亮。
 *
 * 默认值为 `null`：未包裹本机制的子树（既有 19 处调用点、弹窗、preview）行为完全不变。
 */
val LocalCardHighlightClaim = compositionLocalOf<CardHighlightClaim?> { null }

/** 见 [LocalCardHighlightClaim]。计数由 `DisposableEffect` 配对增减，组件被移除时自动归还。 */
@Stable
class CardHighlightClaim {
    private var claimCount by mutableIntStateOf(0)

    /** 是否有子控件正在认领高亮；卡片读它来决定自己让位。 */
    val isClaimed: Boolean get() = claimCount > 0

    fun acquire() {
        claimCount++
    }

    fun release() {
        // 不做下限守卫会掩盖配对错误：acquire/release 由 DisposableEffect 严格配对，
        // 出现负值说明调用点有 bug，应当暴露而不是悄悄归零。
        claimCount--
    }
}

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
    /**
     * 为 true 时在内容子树提供 [LocalCardHighlightClaim]，允许内嵌控件（见 [rememberNestedControlScale]）
     * 在自己被悬停 / 聚焦时让本卡片让位。默认 false：既有调用点行为完全不变。
     */
    allowNestedHighlightClaim: Boolean = false,
    content: @Composable () -> Unit,
) {
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isPressed by interactionSource.collectIsPressedAsState()

    // 子控件认领高亮时本卡片让位：底板不显、内容不放大、焦点环不显（见 [LocalCardHighlightClaim]）。
    val claim = remember(allowNestedHighlightClaim) {
        if (allowNestedHighlightClaim) CardHighlightClaim() else null
    }
    val unclaimed = claim?.isClaimed != true
    val isHighlighted = (isHovered || isFocused || isPressed) && unclaimed
    val showFocusRing = isFocused && unclaimed
    val showHoverPlate = (isHovered || isPressed) && unclaimed

    // 半透明阴影底板仅用于悬停 / 按压反馈；键盘 / D-pad 焦点改由双色焦点环表达。
    val plateColor = if (showHoverPlate) {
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
            .yanamixFocusRing(
                focused = showFocusRing,
                shape = shape,
                inset = true,
            )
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
                // claim 为 null（未开启本机制）时一并下发 null，避免嵌套场景下子控件误认领到外层卡片。
                LocalCardHighlightClaim provides claim,
            ) {
                content()
            }
        }
    }
}

/**
 * 卡片内嵌独立控件的「仅自己聚焦放大」范式：控件自身按 hover / focus / press 缩放，同时向外层
 * [YanamixHighlightableCard]（须传 `allowNestedHighlightClaim = true`）认领高亮，使卡片让位为非高亮态。
 *
 * 返回缩放系数，由调用点自行施加到 `graphicsLayer`——多数控件还要同时调 tint / 底衬 alpha，
 * 故不在此代拍修饰符。
 *
 * @param interactionSource 必须与控件自身的 `clickable` / `hoverable` 共用同一个，否则认领与实际交互不同步。
 * @param scaleWhenActive 激活态缩放系数。默认 1.18f 大于卡片整体的 1.06f：角标按钮只有 28dp，
 *   同一比例在小尺寸上远不如大图显眼。
 */
@Composable
fun rememberNestedControlScale(
    interactionSource: MutableInteractionSource,
    scaleWhenActive: Float = 1.18f,
): Float {
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isPressed by interactionSource.collectIsPressedAsState()
    val isActive = isHovered || isFocused || isPressed

    // acquire / release 由 DisposableEffect 严格配对，并以 isActive 为 key：
    // 激活时 +1，失活或控件被移除（列表滚动回收）时 -1，不会把计数漏在高位使卡片永久让位。
    val claim = LocalCardHighlightClaim.current
    if (claim != null && isActive) {
        DisposableEffect(claim) {
            claim.acquire()
            onDispose { claim.release() }
        }
    }

    val scale by animateFloatAsState(
        targetValue = if (isActive) scaleWhenActive else 1f,
        animationSpec = spring(),
        label = "nestedControlScale",
    )
    return scale
}
