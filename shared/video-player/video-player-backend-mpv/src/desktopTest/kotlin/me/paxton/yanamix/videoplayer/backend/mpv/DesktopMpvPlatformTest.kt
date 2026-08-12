package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class DesktopMpvPlatformTest {
    @Test
    fun desktopRuntimeProfileDetectsWindowsAndLinuxSeparately() {
        assertEquals(MpvRuntimePlatform.Windows, desktopMpvRuntimeProfile("Windows 11").platform)
        assertEquals(MpvRuntimePlatform.Linux, desktopMpvRuntimeProfile("Linux").platform)
        assertEquals(MpvRuntimePlatform.UnsupportedDesktop, desktopMpvRuntimeProfile("Mac OS X").platform)
    }

    @Test
    fun platformFactoryUsesWindowsNativeEngineOnWindows() {
        if (!System.getProperty("os.name").contains("windows", ignoreCase = true)) return

        assertIs<WindowsMpvEngineFactory>(platformMpvEngineFactory(null))
    }
}
