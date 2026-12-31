package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import java.awt.Cursor
import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage

/**
 * 可由测试注入的隐藏光标 [PointerIcon] 覆盖点；生产默认 null，走 [createHeadlessSafeHiddenPointerIcon]。
 */
internal val LocalDesktopHiddenPointerIcon = compositionLocalOf<PointerIcon?> { null }

/**
 * 可由测试挂接的当前激活 [PointerIcon] 观察器（含卸载恢复 `PointerIcon.Default`）。生产默认 null。
 */
internal val LocalDesktopPointerIconObserver = compositionLocalOf<((PointerIcon) -> Unit)?> { null }

/**
 * 创建透明 1×1 AWT 光标并包装为 Compose Desktop [PointerIcon]。
 *
 * 在 headless 环境（如 CI 或无显示器的单测）下安全回退为 [PointerIcon.Default]，绝不抛出 [HeadlessException]。
 */
internal fun createHeadlessSafeHiddenPointerIcon(
    isHeadless: () -> Boolean = { GraphicsEnvironment.isHeadless() },
    createBlankCursor: () -> Cursor = {
        val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
        Toolkit.getDefaultToolkit().createCustomCursor(image, Point(0, 0), "yanamix_blank_cursor")
    },
): PointerIcon {
    if (isHeadless()) return PointerIcon.Default
    return try {
        PointerIcon(createBlankCursor())
    } catch (_: HeadlessException) {
        PointerIcon.Default
    }
}

@Composable
internal actual fun Modifier.desktopCursorHidden(hidden: Boolean): Modifier {
    val overrideIcon = LocalDesktopHiddenPointerIcon.current
    val observer = LocalDesktopPointerIconObserver.current
    val hiddenPointerIcon = overrideIcon ?: remember { createHeadlessSafeHiddenPointerIcon() }
    val activePointerIcon = if (hidden) hiddenPointerIcon else PointerIcon.Default

    LaunchedEffect(observer, activePointerIcon) {
        observer?.invoke(activePointerIcon)
    }
    DisposableEffect(observer) {
        onDispose {
            observer?.invoke(PointerIcon.Default)
        }
    }

    return this.pointerHoverIcon(
        icon = activePointerIcon,
        overrideDescendants = hidden,
    )
}
