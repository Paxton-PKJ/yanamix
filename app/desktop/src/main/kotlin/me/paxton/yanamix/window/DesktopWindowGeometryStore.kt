package me.paxton.yanamix.window

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import me.paxton.yanamix.platform.api.file.AtomicFileWriter
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.desktop.DesktopAppPaths
import java.io.File
import java.util.Properties
import java.util.concurrent.atomic.AtomicReference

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

    private val loggerRef = AtomicReference<AppLogger?>(null)

    private val delegate = DesktopWindowGeometryFileStore(
        storeFileProvider = { File(DesktopAppPaths().configDirectory, FileName) },
        loggerProvider = loggerRef::get,
    )

    fun bindLogger(logger: AppLogger?) {
        loggerRef.set(logger)
    }

    fun loadSize(minimum: DpSize, key: String = MainWindowKey): DpSize? =
        delegate.loadSize(minimum, key)

    fun saveSize(size: DpSize, key: String = MainWindowKey) =
        delegate.saveSize(size, key)

    /**
     * 一次写入尺寸 + 位置。
     *
     * 合并成单次读改写而非分别调 [saveSize] / [savePosition]：每次 [writeProperties] 都要整文件 load + store，
     * 分两次调用就是两轮完整磁盘 I/O。独立窗口的位置随拖动逐像素变化，触发远比主窗口的「仅尺寸」频繁。
     */
    fun saveGeometry(size: DpSize, position: WindowPosition, key: String) =
        delegate.saveGeometry(size, position, key)

    /**
     * 一次读出尺寸与位置，避免开窗时两次整文件读取。
     *
     * 不校验位置是否落在当前显示器范围内：显示器拓扑可能在两次运行之间变化，但把「记住的位置」在拓扑变化后
     * 静默改掉会让用户以为设置没生效。越界的窗口由用户自行拖回，与系统对其它应用的行为一致。
     */
    fun loadGeometry(minimum: DpSize, key: String): Pair<DpSize?, Pair<Float, Float>?> =
        delegate.loadGeometry(minimum, key)
}

internal class DesktopWindowGeometryFileStore(
    private val storeFileProvider: () -> File,
    private val atomicFileWriter: AtomicFileWriter = AtomicFileWriter.Default,
    private val loggerProvider: () -> AppLogger? = { null },
) {
    fun loadSize(minimum: DpSize, key: String = DesktopWindowGeometryStore.MainWindowKey): DpSize? {
        val properties = readProperties()
        val width = properties["${key}widthDp"]?.toFloatOrNull() ?: return null
        val height = properties["${key}heightDp"]?.toFloatOrNull() ?: return null
        if (!width.isFinite() || !height.isFinite()) return null
        if (width < minimum.width.value || height < minimum.height.value) return null
        return DpSize(width.dp, height.dp)
    }

    fun saveSize(size: DpSize, key: String = DesktopWindowGeometryStore.MainWindowKey) {
        val width = size.width.value
        val height = size.height.value
        if (!width.isFinite() || !height.isFinite()) return
        if (width <= 0f || height <= 0f) return
        writeProperties(key) { properties ->
            properties["${key}widthDp"] = width.toString()
            properties["${key}heightDp"] = height.toString()
        }
    }

    fun saveGeometry(size: DpSize, position: WindowPosition, key: String) {
        val width = size.width.value
        val height = size.height.value
        val hasSize = width.isFinite() && height.isFinite() && width > 0f && height > 0f
        val x = position.takeIf { it.isSpecified }?.x?.value?.takeIf { it.isFinite() }
        val y = position.takeIf { it.isSpecified }?.y?.value?.takeIf { it.isFinite() }
        if (!hasSize && (x == null || y == null)) return
        writeProperties(key) { properties ->
            if (hasSize) {
                properties["${key}widthDp"] = width.toString()
                properties["${key}heightDp"] = height.toString()
            }
            if (x != null && y != null) {
                properties["${key}xDp"] = x.toString()
                properties["${key}yDp"] = y.toString()
            }
        }
    }

    fun loadGeometry(minimum: DpSize, key: String): Pair<DpSize?, Pair<Float, Float>?> {
        val properties = readProperties()
        val width = properties["${key}widthDp"]?.toFloatOrNull()
        val height = properties["${key}heightDp"]?.toFloatOrNull()
        val size = if (
            width != null && height != null &&
            width.isFinite() && height.isFinite() &&
            width >= minimum.width.value && height >= minimum.height.value
        ) {
            DpSize(width.dp, height.dp)
        } else {
            null
        }
        val x = properties["${key}xDp"]?.toFloatOrNull()?.takeIf { it.isFinite() }
        val y = properties["${key}yDp"]?.toFloatOrNull()?.takeIf { it.isFinite() }
        val position = if (x != null && y != null) x to y else null
        return size to position
    }

    private fun readProperties(): Map<String, String> {
        cachedSnapshot.get()?.let { return it }
        return synchronized(writeLock) {
            cachedSnapshot.get()?.let { return@synchronized it }
            val file = storeFileProvider()
            val loaded = if (!file.isFile) {
                emptyMap()
            } else {
                runCatching { loadSnapshotFromFile(file) }.getOrNull() ?: return@synchronized emptyMap()
            }
            cachedSnapshot.set(loaded)
            loaded
        }
    }

    private fun writeProperties(key: String, mutate: (MutableMap<String, String>) -> Unit) {
        // 整个「读 → 改 → 写」必须串行：本文件有多个写入方（主窗口与独立日志窗口各自的防抖与关窗落盘）。
        // 写入通过 AtomicFileWriter 先落同目录临时文件、flush + sync 后原子替换目标，避免崩溃或 I/O 异常
        // 截断已有配置；仅在磁盘原子替换成功后才发布新的不可变内存快照，读路径因此无需抢写锁或重复读盘。
        synchronized(writeLock) {
            runCatching {
                val file = storeFileProvider()
                file.parentFile?.mkdirs()
                val base = cachedSnapshot.get() ?: run {
                    val loaded = if (file.isFile) loadSnapshotFromFile(file) else emptyMap()
                    cachedSnapshot.compareAndSet(null, loaded)
                    loaded
                }
                val updated = base.toMutableMap()
                mutate(updated)
                val properties = Properties().apply {
                    updated.forEach { (propertyKey, propertyValue) ->
                        setProperty(propertyKey, propertyValue)
                    }
                }
                atomicFileWriter.write(file) { output ->
                    properties.store(output, "Yanamix desktop window geometry")
                }
                cachedSnapshot.set(updated.toMap())
            }.onFailure { error ->
                val logger = loggerProvider()
                logger?.log(
                    LogLevel.Warning,
                    "DesktopWindowGeometryStore",
                    "保存桌面窗口几何失败（key=${key.ifEmpty { "main" }}）：${error.message}",
                    cause = error,
                )
            }
        }
    }

    private fun loadSnapshotFromFile(file: File): Map<String, String> {
        val properties = Properties()
        file.inputStream().use(properties::load)
        return properties.stringPropertyNames().associateWith { name -> properties.getProperty(name) }
    }

    private val cachedSnapshot = AtomicReference<Map<String, String>?>(null)
    private val writeLock = Any()
}
