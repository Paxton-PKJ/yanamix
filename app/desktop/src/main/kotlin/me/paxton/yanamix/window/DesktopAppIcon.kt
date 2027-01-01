package me.paxton.yanamix.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import javax.imageio.ImageIO

internal const val DesktopAppIconResourcePath = "icons/yanamix.png"

private object DesktopAppIconResourceAnchor

/**
 * 从 `app/desktop` 类路径资源加载桌面窗口图标（供主窗口与独立日志窗口共享）。
 */
internal fun loadDesktopAppIconPainter(
    resourcePath: String = DesktopAppIconResourcePath,
    classLoader: ClassLoader = DesktopAppIconResourceAnchor::class.java.classLoader,
): Painter? {
    val stream = classLoader.getResourceAsStream(resourcePath)
    if (stream == null) {
        System.err.println("未能找到桌面应用图标资源：$resourcePath")
        return null
    }
    return try {
        val bufferedImage = stream.use(ImageIO::read)
        if (bufferedImage == null) {
            System.err.println("未能解码桌面应用图标资源：$resourcePath")
            null
        } else {
            BitmapPainter(bufferedImage.toComposeImageBitmap())
        }
    } catch (t: Throwable) {
        System.err.println("加载桌面应用图标失败（$resourcePath）：${t.message}")
        t.printStackTrace(System.err)
        null
    }
}

@Composable
internal fun rememberDesktopAppIconPainter(): Painter? = remember {
    loadDesktopAppIconPainter()
}
