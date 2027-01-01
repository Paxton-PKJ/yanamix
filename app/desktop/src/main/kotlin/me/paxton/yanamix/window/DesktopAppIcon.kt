package me.paxton.yanamix.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import javax.imageio.ImageIO
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel

internal const val DesktopAppIconResourcePath = "icons/yanamix.png"

private object DesktopAppIconResourceAnchor

/**
 * 从 `app/desktop` 类路径资源加载桌面窗口图标（供主窗口与独立日志窗口共享）。
 */
internal fun loadDesktopAppIconPainter(
    resourcePath: String = DesktopAppIconResourcePath,
    classLoader: ClassLoader = DesktopAppIconResourceAnchor::class.java.classLoader,
    logger: AppLogger? = null,
): Painter? {
    val stream = classLoader.getResourceAsStream(resourcePath)
    if (stream == null) {
        logger?.log(LogLevel.Warning, "DesktopAppIcon", "未能找到桌面应用图标资源：$resourcePath")
        return null
    }
    return try {
        val bufferedImage = stream.use(ImageIO::read)
        if (bufferedImage == null) {
            logger?.log(LogLevel.Warning, "DesktopAppIcon", "未能解码桌面应用图标资源：$resourcePath")
            null
        } else {
            BitmapPainter(bufferedImage.toComposeImageBitmap())
        }
    } catch (t: Throwable) {
        logger?.log(LogLevel.Warning, "DesktopAppIcon", "加载桌面应用图标失败（$resourcePath）：${t.message}", cause = t)
        null
    }
}

@Composable
internal fun rememberDesktopAppIconPainter(logger: AppLogger? = null): Painter? = remember(logger) {
    loadDesktopAppIconPainter(logger = logger)
}
