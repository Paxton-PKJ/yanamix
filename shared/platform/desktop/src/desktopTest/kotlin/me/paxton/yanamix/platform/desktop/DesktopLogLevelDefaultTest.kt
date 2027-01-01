package me.paxton.yanamix.platform.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.platform.api.logging.LogLevel

class DesktopLogLevelDefaultTest {
    @Test
    fun packagedReleaseBuildDefaultsToInfo() {
        assertEquals(
            LogLevel.Info,
            resolveDesktopDefaultLogLevel(
                explicitLevel = null,
                buildMode = null,
                jpackageAppPath = "C:\\Program Files\\Yanamix\\Yanamix.exe",
            ),
        )
    }

    @Test
    fun releaseBuildModeFlagDefaultsToInfo() {
        assertEquals(
            LogLevel.Info,
            resolveDesktopDefaultLogLevel(
                explicitLevel = null,
                buildMode = "release",
                jpackageAppPath = null,
            ),
        )
    }

    @Test
    fun debugRunDefaultsToVerbose() {
        assertEquals(
            LogLevel.Verbose,
            resolveDesktopDefaultLogLevel(
                explicitLevel = null,
                buildMode = null,
                jpackageAppPath = null,
            ),
        )
        assertEquals(
            LogLevel.Verbose,
            resolveDesktopDefaultLogLevel(
                explicitLevel = null,
                buildMode = "debug",
                jpackageAppPath = "C:\\Program Files\\Yanamix\\Yanamix.exe",
            ),
        )
    }

    @Test
    fun explicitLogLevelPropertyOverridesBuildMode() {
        assertEquals(
            LogLevel.Warning,
            resolveDesktopDefaultLogLevel(
                explicitLevel = "warning",
                buildMode = "debug",
                jpackageAppPath = null,
            ),
        )
        assertEquals(
            LogLevel.Verbose,
            resolveDesktopDefaultLogLevel(
                explicitLevel = "VERBOSE",
                buildMode = "release",
                jpackageAppPath = "/opt/yanamix/bin/yanamix",
            ),
        )
    }
}
