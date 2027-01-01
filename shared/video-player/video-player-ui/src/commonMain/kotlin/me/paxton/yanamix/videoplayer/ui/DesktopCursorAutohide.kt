package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.paxton.yanamix.videoplayer.api.PlayerState

/**
 * 桌面端自动隐藏鼠标光标的统一判定：仅在播放中（[PlayerState.Playing]）且当前生效的叠加层
 * 处于 [OverlayVisibilityState.Hidden] 时隐藏光标。
 */
internal fun shouldHideDesktopCursor(
    state: PlayerState,
    overlayVisibilityState: OverlayVisibilityState,
): Boolean = state == PlayerState.Playing && overlayVisibilityState == OverlayVisibilityState.Hidden

/**
 * 平台相关的桌面光标隐藏修饰符。
 *
 * - Desktop：在 [hidden] 为 true 时通过 `Modifier.pointerHoverIcon` 切换为透明 1×1 AWT 光标
 *   （headless 环境下安全退化为 `PointerIcon.Default`），在显现、暂停或卸载时恢复 `PointerIcon.Default`。
 * - Android：无桌面指针光标概念，原样返回 [Modifier]。
 */
@Composable
internal expect fun Modifier.desktopCursorHidden(hidden: Boolean): Modifier
