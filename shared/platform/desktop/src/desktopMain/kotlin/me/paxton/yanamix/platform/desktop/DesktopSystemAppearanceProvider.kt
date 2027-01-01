package me.paxton.yanamix.platform.desktop

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel

// Desktop 端系统外观提供者。
// - Windows：读 HKCU\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize\AppsUseLightTheme
//   （0 = 深色，1 = 浅色）；JDK 无跨平台注册表变更通知，与 DesktopNetworkMonitor 一致采用 2s 轮询。
//   systemAccentColorArgb 读 HKCU\Software\Microsoft\Windows\DWM\AccentColor（REG_DWORD，0xAABBGGRR），
//   BGR→RGB 重排为 0xAARRGGBB packed Long；键不存在 / 异常 / 0xFFFFFFFF 返回 null。
// - Linux：通过 XDG Desktop Portal (`org.freedesktop.portal.Settings`) 读取 `org.freedesktop.appearance`
//   的 `color-scheme` 与 `accent-color`，并监听 `SettingChanged` 信号实时更新，不启动 2s 轮询循环；
//   portal 或 D-Bus 不可用时安全降级为浅色（false）与无强调色（null）。
// 见 ADR-0031 §3.1 / P-T3。
class DesktopSystemAppearanceProvider internal constructor(
    private val logger: AppLogger? = null,
    private val pollIntervalMs: Long = DESKTOP_APPEARANCE_POLL_INTERVAL_MS,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val darkThemeReader: () -> Boolean = ::readSystemIsDarkTheme,
    private val accentColorReader: () -> Long? = ::readSystemAccentColorArgbValue,
    private val enablePolling: Boolean = true,
    private val linuxPortalMonitor: LinuxPortalAppearanceMonitor? = null,
) : SystemAppearanceProvider {
    constructor(logger: AppLogger? = null) : this(
        logger = logger,
        pollIntervalMs = DESKTOP_APPEARANCE_POLL_INTERVAL_MS,
        dispatcher = Dispatchers.IO,
        darkThemeReader = ::readSystemIsDarkTheme,
        accentColorReader = ::readSystemAccentColorArgbValue,
        enablePolling = isWindows(),
        linuxPortalMonitor = if (isLinux()) DefaultLinuxPortalAppearanceMonitor else null,
    )

    private val exceptionHandler = CoroutineExceptionHandler { _, failure ->
        if (failure !is CancellationException) {
            logger?.log(
                level = LogLevel.Error,
                tag = LOG_TAG,
                message = "Uncaught failure in DesktopSystemAppearanceProvider background scope.",
                cause = failure,
            )
        }
    }
    internal val monitorScope = CoroutineScope(SupervisorJob() + dispatcher + exceptionHandler)

    private val _isSystemInDarkTheme = MutableStateFlow(darkThemeReader())
    override val isSystemInDarkTheme: StateFlow<Boolean> = _isSystemInDarkTheme.asStateFlow()

    private val _systemAccentColorArgb = MutableStateFlow(accentColorReader())
    override val systemAccentColorArgb: StateFlow<Long?> = _systemAccentColorArgb.asStateFlow()

    init {
        if (enablePolling) {
            // Windows：JDK 无跨平台的注册表变更事件；2s 轮询保证与系统一致（与 DesktopNetworkMonitor 对齐）。
            monitorScope.launch {
                while (true) {
                    _isSystemInDarkTheme.value = darkThemeReader()
                    _systemAccentColorArgb.value = accentColorReader()
                    delay(pollIntervalMs)
                }
            }
        } else if (linuxPortalMonitor != null) {
            // Linux：通过 XDG Desktop Portal 信号监听外观变化，不跑 2s 轮询循环。
            monitorScope.launch {
                linuxPortalMonitor.observe(
                    onDarkThemeChanged = { isDark -> _isSystemInDarkTheme.value = isDark },
                    onAccentColorChanged = { accentArgb -> _systemAccentColorArgb.value = accentArgb },
                )
            }
        }
    }

    fun close() = monitorScope.cancel()

    private companion object {
        const val DESKTOP_APPEARANCE_POLL_INTERVAL_MS = 2_000L
        const val LOG_TAG = "DesktopSystemAppearanceProvider"
    }
}

internal interface LinuxPortalAppearanceMonitor {
    suspend fun observe(
        onDarkThemeChanged: (Boolean) -> Unit,
        onAccentColorChanged: (Long?) -> Unit,
    )
}

internal sealed interface PortalSettingChange {
    data class ColorScheme(val isDark: Boolean) : PortalSettingChange
    data class AccentColor(val argb: Long?) : PortalSettingChange
}

private const val PORTAL_BUS_NAME = "org.freedesktop.portal.Desktop"
private const val PORTAL_OBJECT_PATH = "/org/freedesktop/portal/desktop"
private const val PORTAL_SETTINGS_INTERFACE = "org.freedesktop.portal.Settings"
private const val PORTAL_APPEARANCE_NAMESPACE = "org.freedesktop.appearance"
private const val PORTAL_COLOR_SCHEME_KEY = "color-scheme"
private const val PORTAL_ACCENT_COLOR_KEY = "accent-color"

private object DefaultLinuxPortalAppearanceMonitor : LinuxPortalAppearanceMonitor {
    override suspend fun observe(
        onDarkThemeChanged: (Boolean) -> Unit,
        onAccentColorChanged: (Long?) -> Unit,
    ) {
        if (!hasLinuxSessionBus()) return
        val process = runCatching {
            ProcessBuilder(
                "gdbus", "monitor", "--session",
                "--dest", PORTAL_BUS_NAME,
                "--object-path", PORTAL_OBJECT_PATH,
            ).redirectErrorStream(true).start()
        }.getOrNull() ?: return

        try {
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    when (val change = parsePortalSettingChangedLine(line)) {
                        is PortalSettingChange.ColorScheme -> onDarkThemeChanged(change.isDark)
                        is PortalSettingChange.AccentColor -> onAccentColorChanged(change.argb)
                        null -> Unit
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Portal monitor exited or unavailable; degrade gracefully without polling.
        } finally {
            process.destroy()
            if (process.isAlive) {
                process.destroyForcibly()
            }
        }
    }
}

private fun readSystemIsDarkTheme(): Boolean = when {
    isWindows() -> readWindowsAppsUseLightTheme() == 0
    isLinux() -> readLinuxPortalColorScheme() ?: false
    else -> false
}

// JNA Advapi32Util 直接读 HKCU 注册表；key 不存在 / 权限拒绝时返回 null，上层按浅色回退。
private fun readWindowsAppsUseLightTheme(): Int? = runCatching {
    Advapi32Util.registryGetIntValue(
        WinReg.HKEY_CURRENT_USER,
        "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
        "AppsUseLightTheme",
    )
}.getOrNull()

// Windows DWM AccentColor：REG_DWORD 0xAABBGGRR（alpha + BGR）。
// 平台客观语义：值为 0xFFFFFFFF（-1）是 DWM "未启用强调色 / 系统默认"标志值，非有效色，
// 此时返回 null（开关置灰回退调色板）——属 AGENTS.md 允许的"真实平台环境客观限制"第 2 条，
// 非拍脑袋截断；键不存在 / 读取异常亦返回 null。
private fun readSystemAccentColorArgbValue(): Long? = when {
    isWindows() -> readWindowsAccentColorArgb()
    isLinux() -> readLinuxPortalAccentColor()
    else -> null
}

private fun readWindowsAccentColorArgb(): Long? {
    val raw = runCatching {
        Advapi32Util.registryGetIntValue(
            WinReg.HKEY_CURRENT_USER,
            "Software\\Microsoft\\Windows\\DWM",
            "AccentColor",
        )
    }.getOrNull() ?: return null
    if (raw == -1) return null
    val a = (raw shr 24) and 0xFF
    val b = (raw shr 16) and 0xFF
    val g = (raw shr 8) and 0xFF
    val r = raw and 0xFF
    // BGR→RGB 重排为 0xAARRGGBB，转 Long packed ARGB 供 UI 层 Color(argb) 消费。
    return (a.toLong() shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
}

private fun readLinuxPortalColorScheme(): Boolean? {
    if (!hasLinuxSessionBus()) return null
    val output = runGdbusPortalRead(PORTAL_COLOR_SCHEME_KEY) ?: return null
    return parsePortalColorScheme(output)
}

private fun readLinuxPortalAccentColor(): Long? {
    if (!hasLinuxSessionBus()) return null
    val output = runGdbusPortalRead(PORTAL_ACCENT_COLOR_KEY) ?: return null
    return parsePortalAccentColor(output)
}

private fun runGdbusPortalRead(key: String): String? = runCatching {
    val process = ProcessBuilder(
        "gdbus", "call", "--session",
        "--dest", PORTAL_BUS_NAME,
        "--object-path", PORTAL_OBJECT_PATH,
        "--method", "$PORTAL_SETTINGS_INTERFACE.Read",
        PORTAL_APPEARANCE_NAMESPACE,
        key,
    ).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    val finished = process.waitFor(3, TimeUnit.SECONDS)
    if (!finished) {
        process.destroyForcibly()
        return@runCatching null
    }
    if (process.exitValue() == 0) output else null
}.getOrNull()

private val PORTAL_UINT32_REGEX = Regex("""uint32\s+(\d+)""")
private val PORTAL_RGB_TUPLE_REGEX = Regex(
    """\(\s*([+-]?\d+(?:\.\d+)?)\s*,\s*([+-]?\d+(?:\.\d+)?)\s*,\s*([+-]?\d+(?:\.\d+)?)\s*\)""",
)

/**
 * 解析 XDG Desktop Portal `org.freedesktop.appearance` / `color-scheme` 返回值：
 * `uint32 1` = prefer dark (`true`)，`uint32 0` / `uint32 2` = no preference / prefer light (`false`)。
 */
internal fun parsePortalColorScheme(output: String?): Boolean? {
    if (output.isNullOrBlank()) return null
    val value = PORTAL_UINT32_REGEX.find(output)?.groupValues?.get(1)?.toIntOrNull() ?: return null
    return when (value) {
        1 -> true
        0, 2 -> false
        else -> null
    }
}

/**
 * 解析 XDG Desktop Portal `org.freedesktop.appearance` / `accent-color` 返回值：
 * `(r, g, b)` 三元组，各分量范围 `[0.0, 1.0]`；越界或格式无效返回 null。
 */
internal fun parsePortalAccentColor(output: String?): Long? {
    if (output.isNullOrBlank()) return null
    val match = PORTAL_RGB_TUPLE_REGEX.find(output) ?: return null
    val r = match.groupValues[1].toDoubleOrNull() ?: return null
    val g = match.groupValues[2].toDoubleOrNull() ?: return null
    val b = match.groupValues[3].toDoubleOrNull() ?: return null
    if (r !in 0.0..1.0 || g !in 0.0..1.0 || b !in 0.0..1.0) return null
    val rByte = (r * 255.0).roundToInt().coerceIn(0, 255)
    val gByte = (g * 255.0).roundToInt().coerceIn(0, 255)
    val bByte = (b * 255.0).roundToInt().coerceIn(0, 255)
    return (0xFFL shl 24) or (rByte.toLong() shl 16) or (gByte.toLong() shl 8) or bByte.toLong()
}

/**
 * 解析 `gdbus monitor` 输出的 `org.freedesktop.portal.Settings.SettingChanged` 信号行，例如：
 * `/org/freedesktop/portal/desktop: org.freedesktop.portal.Settings.SettingChanged ('org.freedesktop.appearance', 'color-scheme', <uint32 1>)`
 */
internal fun parsePortalSettingChangedLine(line: String): PortalSettingChange? {
    if ("$PORTAL_SETTINGS_INTERFACE.SettingChanged" !in line) return null
    if (PORTAL_APPEARANCE_NAMESPACE !in line) return null
    return when {
        "'$PORTAL_COLOR_SCHEME_KEY'" in line || "\"$PORTAL_COLOR_SCHEME_KEY\"" in line -> {
            val isDark = parsePortalColorScheme(line) ?: return null
            PortalSettingChange.ColorScheme(isDark)
        }
        "'$PORTAL_ACCENT_COLOR_KEY'" in line || "\"$PORTAL_ACCENT_COLOR_KEY\"" in line -> {
            PortalSettingChange.AccentColor(parsePortalAccentColor(line))
        }
        else -> null
    }
}

private fun hasLinuxSessionBus(): Boolean = !System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank()

private fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("win")

private fun isLinux(): Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("linux")

