package me.paxton.yanamix.platform.desktop

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider

// Desktop 端系统外观提供者。
// - Windows：读 HKCU\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize\AppsUseLightTheme
//   （0 = 深色，1 = 浅色）；JDK 无跨平台注册表变更通知，与 DesktopNetworkMonitor 一致采用轮询。
// - Linux：不实现，isSystemInDarkTheme 固定 false（浅色回退）。
// - systemAccentColorArgb：P-T3 引入 Windows DWM\AccentColor 时补齐；P-T1 固定 null。
// 见 ADR-0031 §3.1。
object DesktopSystemAppearanceProvider : SystemAppearanceProvider {
    private val monitorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isSystemInDarkTheme = MutableStateFlow(readIsSystemInDarkTheme())
    override val isSystemInDarkTheme: StateFlow<Boolean> = _isSystemInDarkTheme.asStateFlow()

    private val _systemAccentColorArgb = MutableStateFlow<Long?>(null)
    override val systemAccentColorArgb: StateFlow<Long?> = _systemAccentColorArgb.asStateFlow()

    init {
        // JDK 无跨平台的系统外观变化事件；轮询保证与系统一致，2s 与 DesktopNetworkMonitor 对齐。
        monitorScope.launch {
            while (true) {
                _isSystemInDarkTheme.value = readIsSystemInDarkTheme()
                delay(DESKTOP_APPEARANCE_POLL_INTERVAL_MS)
            }
        }
    }

    private fun readIsSystemInDarkTheme(): Boolean {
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

    private const val DESKTOP_APPEARANCE_POLL_INTERVAL_MS = 2_000L
}

private fun isWindows(): Boolean = System.getProperty("os.name").lowercase().contains("win")
