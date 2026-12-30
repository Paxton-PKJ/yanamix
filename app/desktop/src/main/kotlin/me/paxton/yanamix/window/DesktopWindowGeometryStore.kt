package me.paxton.yanamix.window

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import me.paxton.yanamix.platform.desktop.DesktopAppPaths
import java.io.File
import java.util.Properties

/**
 * 桌面端窗口几何持久化：记录窗口上一次的浮动几何（尺寸，以及按需记录的位置），下次启动时恢复。
 *
 * 使用独立于 `settings.properties` 的文件，避免与 [me.paxton.yanamix.platform.desktop.DesktopSettingsStore]
 * 的内存缓存并发写互相覆盖。
 *
 * 多窗口按 key 前缀分区（主窗口沿用无前缀的历史键名，保持既有配置文件可读）。
 */
internal object DesktopWindowGeometryStore {
    private const val FileName = "window-geometry.properties"

    /** 主窗口：沿用最初的无前缀键名，避免升级后丢失用户已保存的尺寸。 */
    const val MainWindowKey = ""

    /** 独立日志窗口（ADR-0049）。 */
    const val LogViewerWindowKey = "logViewer."

    private val storeFile: File
        get() = File(DesktopAppPaths().configDirectory, FileName)

    fun loadSize(minimum: DpSize, key: String = MainWindowKey): DpSize? {
        val properties = readProperties() ?: return null
        val width = properties.getProperty("${key}widthDp")?.toFloatOrNull() ?: return null
        val height = properties.getProperty("${key}heightDp")?.toFloatOrNull() ?: return null
        if (!width.isFinite() || !height.isFinite()) return null
        if (width < minimum.width.value || height < minimum.height.value) return null
        return DpSize(width.dp, height.dp)
    }

    fun saveSize(size: DpSize, key: String = MainWindowKey) {
        val width = size.width.value
        val height = size.height.value
        if (!width.isFinite() || !height.isFinite()) return
        if (width <= 0f || height <= 0f) return
        writeProperties(key) { properties ->
            properties.setProperty("${key}widthDp", width.toString())
            properties.setProperty("${key}heightDp", height.toString())
        }
    }

    /**
     * 一次写入尺寸 + 位置。
     *
     * 合并成单次读改写而非分别调 [saveSize] / [savePosition]：每次 [writeProperties] 都要整文件 load + store，
     * 分两次调用就是两轮完整磁盘 I/O。独立窗口的位置随拖动逐像素变化，触发远比主窗口的「仅尺寸」频繁。
     */
    fun saveGeometry(size: DpSize, position: WindowPosition, key: String) {
        val width = size.width.value
        val height = size.height.value
        val hasSize = width.isFinite() && height.isFinite() && width > 0f && height > 0f
        val x = position.takeIf { it.isSpecified }?.x?.value?.takeIf { it.isFinite() }
        val y = position.takeIf { it.isSpecified }?.y?.value?.takeIf { it.isFinite() }
        if (!hasSize && (x == null || y == null)) return
        writeProperties(key) { properties ->
            if (hasSize) {
                properties.setProperty("${key}widthDp", width.toString())
                properties.setProperty("${key}heightDp", height.toString())
            }
            if (x != null && y != null) {
                properties.setProperty("${key}xDp", x.toString())
                properties.setProperty("${key}yDp", y.toString())
            }
        }
    }

    /**
     * 一次读出尺寸与位置，避免开窗时两次整文件读取。
     *
     * 不校验位置是否落在当前显示器范围内：显示器拓扑可能在两次运行之间变化，但把「记住的位置」在拓扑变化后
     * 静默改掉会让用户以为设置没生效。越界的窗口由用户自行拖回，与系统对其它应用的行为一致。
     */
    fun loadGeometry(minimum: DpSize, key: String): Pair<DpSize?, Pair<Float, Float>?> {
        val properties = readProperties() ?: return null to null
        val width = properties.getProperty("${key}widthDp")?.toFloatOrNull()
        val height = properties.getProperty("${key}heightDp")?.toFloatOrNull()
        val size = if (
            width != null && height != null &&
            width.isFinite() && height.isFinite() &&
            width >= minimum.width.value && height >= minimum.height.value
        ) {
            DpSize(width.dp, height.dp)
        } else {
            null
        }
        val x = properties.getProperty("${key}xDp")?.toFloatOrNull()?.takeIf { it.isFinite() }
        val y = properties.getProperty("${key}yDp")?.toFloatOrNull()?.takeIf { it.isFinite() }
        val position = if (x != null && y != null) x to y else null
        return size to position
    }

    private fun readProperties(): Properties? = synchronized(writeLock) {
        // 与写入同锁：否则读取可能撞上另一方 outputStream() 的截断瞬间，读到空/残缺文件。
        val file = storeFile
        if (!file.isFile) return@synchronized null
        runCatching {
            Properties().also { properties ->
                file.inputStream().use(properties::load)
            }
        }.getOrNull()
    }

    private fun writeProperties(key: String, mutate: (Properties) -> Unit) {
        // 整个「读 → 改 → 写」必须串行：本文件现在有多个写入方（主窗口在 EDT 上写、独立日志窗口在
        // Dispatchers.IO 上写，且后者有防抖、关窗、离开组合三个触发点）。file.outputStream() 会先截断，
        // 若另一个写入方此刻正在 load，它会读到空/残缺文件、Properties.load 照样成功但少了键，随后把
        // 自己那份写回——结果是另一个窗口的几何被静默抹掉（不抛异常，故 onFailure 也不会有任何提示）。
        synchronized(writeLock) {
            runCatching {
                val file = storeFile
                file.parentFile?.mkdirs()
                val properties = Properties()
                if (file.isFile) {
                    file.inputStream().use(properties::load)
                }
                mutate(properties)
                file.outputStream().use { output ->
                    properties.store(output, "Yanamix desktop window geometry")
                }
            }.onFailure { error ->
                System.err.println("Failed to save desktop window geometry (key=${key.ifEmpty { "main" }}): ${error.message}")
            }
        }
    }

    private val writeLock = Any()
}
