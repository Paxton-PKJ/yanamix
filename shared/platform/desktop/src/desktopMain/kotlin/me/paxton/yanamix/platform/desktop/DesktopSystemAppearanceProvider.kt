package me.paxton.yanamix.platform.desktop

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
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
import kotlinx.coroutines.launch
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel

// Desktop 端系统外观提供者。
// - Windows：读 HKCU\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize\AppsUseLightTheme
//   （0 = 深色，1 = 浅色）；JDK 无跨平台注册表变更通知，与 DesktopNetworkMonitor 一致采用轮询。
// - Linux：不实现，isSystemInDarkTheme 固定 false（浅色回退），systemAccentColorArgb 固定 null。
// - systemAccentColorArgb：Windows 读 HKCU\Software\Microsoft\Windows\DWM\AccentColor（REG_DWORD，
//   0xAABBGGRR 格式），BGR→RGB 重排为 0xAARRGGBB packed Long（与 ThemePalette.seedArgb 对齐）；
//   键不存在 / 读取异常 / 值为 0xFFFFFFFF（DWM "未启用强调色"标志值）返回 null（开关置灰，回退调色板）；
//   并入 2s 轮询循环跟随用户切换强调色。Linux 返回 null。
// 见 ADR-0031 §3.1 / P-T3。
class DesktopSystemAppearanceProvider internal constructor(
    private val logger: AppLogger? = null,
    private val pollIntervalMs: Long = DESKTOP_APPEARANCE_POLL_INTERVAL_MS,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val darkThemeReader: () -> Boolean = ::readSystemIsDarkTheme,
    private val accentColorReader: () -> Long? = ::readSystemAccentColorArgbValue,
) : SystemAppearanceProvider {
    constructor(logger: AppLogger? = null) : this(
        logger = logger,
        pollIntervalMs = DESKTOP_APPEARANCE_POLL_INTERVAL_MS,
        dispatcher = Dispatchers.IO,
        darkThemeReader = ::readSystemIsDarkTheme,
        accentColorReader = ::readSystemAccentColorArgbValue,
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
        // JDK 无跨平台的系统外观变化事件；轮询保证与系统一致，2s 与 DesktopNetworkMonitor 对齐。
        monitorScope.launch {
            while (true) {
                _isSystemInDarkTheme.value = darkThemeReader()
                _systemAccentColorArgb.value = accentColorReader()
                delay(pollIntervalMs)
            }
        }
    }

    fun close() = monitorScope.cancel()

    private companion object {
        const val DESKTOP_APPEARANCE_POLL_INTERVAL_MS = 2_000L
        const val LOG_TAG = "DesktopSystemAppearanceProvider"
    }
}

private fun readSystemIsDarkTheme(): Boolean {
    if (!isWindows()) return false
    return readWindowsAppsUseLightTheme() == 0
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
private fun readSystemAccentColorArgbValue(): Long? {
    if (!isWindows()) return null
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

private fun isWindows(): Boolean = System.getProperty("os.name").lowercase().contains("win")
