package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost

class AppSettingsRoutesBackendGateTest {
    @Test
    fun desktopMediampBackendAvailabilityRequiresSurfaceBindingAndDesktopHost() {
        val availableDesktop = PlayerCapabilities(
            supportsSeek = true,
            supportsSurfaceBinding = true,
            surfaceCapabilities = PlayerSurfaceCapabilities(
                supportedHosts = setOf(PlayerSurfaceHost.DesktopComposeCanvas),
            ),
        )
        assertTrue(isDesktopMediampBackendAvailable(availableDesktop))

        val unavailableBackend = PlayerCapabilities(
            supportsSeek = false,
            supportsSurfaceBinding = false,
        )
        assertFalse(isDesktopMediampBackendAvailable(unavailableBackend))

        val androidOnlyBackend = PlayerCapabilities(
            supportsSeek = true,
            supportsSurfaceBinding = true,
            surfaceCapabilities = PlayerSurfaceCapabilities(
                supportedHosts = setOf(PlayerSurfaceHost.AndroidSurface),
            ),
        )
        assertFalse(isDesktopMediampBackendAvailable(androidOnlyBackend))
    }
}
