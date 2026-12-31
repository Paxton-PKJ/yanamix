package me.paxton.yanamix

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivitySystemBarsTest {
    @Test
    fun lightSystemBarsFollowThemeOutsideFullscreenAndUseDarkBarsInFullscreen() {
        assertTrue(shouldUseLightSystemBars(isDarkTheme = false, fullscreen = false))
        assertFalse(shouldUseLightSystemBars(isDarkTheme = true, fullscreen = false))
        assertFalse(shouldUseLightSystemBars(isDarkTheme = false, fullscreen = true))
        assertFalse(shouldUseLightSystemBars(isDarkTheme = true, fullscreen = true))
    }

    @Test
    fun fullscreenUsesSensorLandscapeAndRestoresUnspecifiedOnExit() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            fullscreenRequestedOrientation(fullscreen = true),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            fullscreenRequestedOrientation(fullscreen = false),
        )
    }
}
