package me.paxton.yanamix

import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivitySystemBarsTest {
    private class FakeSystemBarsController : SystemBarsController {
        override var systemBarsBehavior: Int = 0
        override var isAppearanceLightStatusBars: Boolean = false
        override var isAppearanceLightNavigationBars: Boolean = false
        val actions = mutableListOf<String>()

        override fun hide(types: Int) {
            assertEquals(WindowInsetsCompat.Type.systemBars(), types)
            actions += "hide"
        }

        override fun show(types: Int) {
            assertEquals(WindowInsetsCompat.Type.systemBars(), types)
            actions += "show"
        }
    }

    @Test
    fun lightSystemBarsFollowThemeOutsideFullscreenAndUseDarkBarsInFullscreen() {
        assertTrue(shouldUseLightSystemBars(isDarkTheme = false, fullscreen = false))
        assertFalse(shouldUseLightSystemBars(isDarkTheme = true, fullscreen = false))
        assertFalse(shouldUseLightSystemBars(isDarkTheme = false, fullscreen = true))
        assertFalse(shouldUseLightSystemBars(isDarkTheme = true, fullscreen = true))
    }

    @Test
    fun enteringAndExitingFullscreenOnlyToggleSystemBarsAndContrast() {
        val controller = FakeSystemBarsController()

        // Light theme: entering fullscreen hides system bars and switches to light icons on dark video.
        applyFullscreenSystemBars(controller, isDarkTheme = false, fullscreen = true)
        assertEquals(
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            controller.systemBarsBehavior,
        )
        assertEquals(listOf("hide"), controller.actions)
        assertFalse(controller.isAppearanceLightStatusBars)
        assertFalse(controller.isAppearanceLightNavigationBars)

        // Exiting fullscreen under light theme restores system bars and light-bar contrast.
        applyFullscreenSystemBars(controller, isDarkTheme = false, fullscreen = false)
        assertEquals(listOf("hide", "show"), controller.actions)
        assertTrue(controller.isAppearanceLightStatusBars)
        assertTrue(controller.isAppearanceLightNavigationBars)

        // Exiting fullscreen under dark theme restores system bars while keeping dark-bar contrast.
        applyFullscreenSystemBars(controller, isDarkTheme = true, fullscreen = true)
        applyFullscreenSystemBars(controller, isDarkTheme = true, fullscreen = false)
        assertEquals(listOf("hide", "show", "hide", "show"), controller.actions)
        assertFalse(controller.isAppearanceLightStatusBars)
        assertFalse(controller.isAppearanceLightNavigationBars)
    }

    @Test
    fun mainActivityDoesNotForceRequestedOrientation() {
        val classNames = listOf("MainActivity.class", "MainActivityKt.class")
        for (className in classNames) {
            val stream = MainActivity::class.java.getResourceAsStream(className)
            assertTrue("Expected compiled $className on test classpath", stream != null)
            val bytecodeText = stream!!.use { String(it.readBytes(), Charsets.ISO_8859_1) }
            assertFalse(
                "$className must not call setRequestedOrientation",
                bytecodeText.contains("setRequestedOrientation"),
            )
            assertFalse(
                "$className must not reference ActivityInfo orientation constants",
                bytecodeText.contains("android/content/pm/ActivityInfo"),
            )
        }
    }

    @Test
    fun manifestDoesNotForceScreenOrientationAndPreservesSmallestScreenSize() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/android-mobile/src/main/AndroidManifest.xml"),
        ).first(File::exists)
        val manifestText = manifestFile.readText()
        assertFalse(
            "AndroidManifest.xml must not force android:screenOrientation",
            manifestText.contains("android:screenOrientation"),
        )
        assertTrue(
            "AndroidManifest.xml must include smallestScreenSize in android:configChanges",
            manifestText.contains("smallestScreenSize"),
        )
    }
}
