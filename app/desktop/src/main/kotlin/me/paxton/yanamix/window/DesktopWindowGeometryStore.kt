package me.paxton.yanamix.window

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.platform.desktop.DesktopAppPaths
import java.io.File
import java.util.Properties

/**
 * 桌面端窗口几何持久化：记录上一次浮动窗口的宽高（dp），下次启动时恢复。
 *
 * 使用独立于 `settings.properties` 的文件，避免与 [me.paxton.yanamix.platform.desktop.DesktopSettingsStore]
 * 的内存缓存并发写互相覆盖。
 */
internal object DesktopWindowGeometryStore {
    private const val FileName = "window-geometry.properties"
    private const val KeyWidthDp = "widthDp"
    private const val KeyHeightDp = "heightDp"

    private val storeFile: File
        get() = File(DesktopAppPaths().configDirectory, FileName)

    fun loadSize(minimum: DpSize): DpSize? {
        val file = storeFile
        if (!file.isFile) return null
        return runCatching {
            val properties = Properties()
            file.inputStream().use(properties::load)
            val width = properties.getProperty(KeyWidthDp)?.toFloatOrNull() ?: return null
            val height = properties.getProperty(KeyHeightDp)?.toFloatOrNull() ?: return null
            if (!width.isFinite() || !height.isFinite()) return null
            if (width < minimum.width.value || height < minimum.height.value) return null
            DpSize(width.dp, height.dp)
        }.getOrNull()
    }

    fun saveSize(size: DpSize) {
        val width = size.width.value
        val height = size.height.value
        if (!width.isFinite() || !height.isFinite()) return
        if (width <= 0f || height <= 0f) return
        runCatching {
            val file = storeFile
            file.parentFile?.mkdirs()
            val properties = Properties()
            if (file.isFile) {
                file.inputStream().use(properties::load)
            }
            properties.setProperty(KeyWidthDp, width.toString())
            properties.setProperty(KeyHeightDp, height.toString())
            file.outputStream().use { output ->
                properties.store(output, "Yanamix desktop window geometry")
            }
        }.onFailure { error ->
            System.err.println("保存桌面窗口尺寸失败：${error.message}")
        }
    }
}
