package me.paxton.yanamix

import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.nio.charset.StandardCharsets
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.w3c.dom.Element

class MainActivityFullscreenTest {
    private class RecordingSystemBarsController : SystemBarsController {
        override var systemBarsBehavior: Int = -1
        val events = mutableListOf<String>()

        override fun hide(types: Int) {
            events += "hide:$types"
        }

        override fun show(types: Int) {
            events += "show:$types"
        }
    }

    @Test
    fun enteringFullscreenConfiguresTransientBarsAndHidesSystemBars() {
        val controller = RecordingSystemBarsController()

        applyMobileFullscreen(fullscreen = true, systemBarsController = controller)

        assertEquals(
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            controller.systemBarsBehavior,
        )
        assertEquals(
            listOf("hide:${WindowInsetsCompat.Type.systemBars()}"),
            controller.events,
        )
    }

    @Test
    fun exitingFullscreenShowsSystemBarsWithoutChangingBehavior() {
        val controller = RecordingSystemBarsController()

        applyMobileFullscreen(fullscreen = false, systemBarsController = controller)

        assertEquals(-1, controller.systemBarsBehavior)
        assertEquals(
            listOf("show:${WindowInsetsCompat.Type.systemBars()}"),
            controller.events,
        )
    }

    @Test
    fun fullscreenRoundTripTogglesSystemBarsCleanly() {
        val controller = RecordingSystemBarsController()

        applyMobileFullscreen(fullscreen = true, systemBarsController = controller)
        applyMobileFullscreen(fullscreen = false, systemBarsController = controller)
        applyMobileFullscreen(fullscreen = true, systemBarsController = controller)

        val systemBars = WindowInsetsCompat.Type.systemBars()
        assertEquals(
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            controller.systemBarsBehavior,
        )
        assertEquals(
            listOf("hide:$systemBars", "show:$systemBars", "hide:$systemBars"),
            controller.events,
        )
    }

    @Test
    fun mainActivityDoesNotLockRequestedOrientation() {
        val classBytes = MainActivity::class.java
            .getResourceAsStream("MainActivity.class")
            ?.use { it.readBytes() }
        assertNotNull(classBytes, "Expected compiled MainActivity.class on test classpath")
        val constantPoolText = String(classBytes, StandardCharsets.ISO_8859_1)

        assertFalse(
            constantPoolText.contains("setRequestedOrientation"),
            "MainActivity must not mutate requestedOrientation when toggling fullscreen",
        )
        assertFalse(
            constantPoolText.contains("android/content/pm/ActivityInfo"),
            "MainActivity must not reference ActivityInfo orientation lock constants",
        )
    }

    @Test
    fun manifestOmitsScreenOrientationLockAndRetainsOrientationConfigChanges() {
        val manifestFile = File(locateRepoRoot(), "app/android-mobile/src/main/AndroidManifest.xml")
        assertTrue(manifestFile.isFile, "Missing AndroidManifest.xml at ${manifestFile.absolutePath}")

        val root = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
        }.newDocumentBuilder().parse(manifestFile).documentElement

        val application = directChildElements(root).firstOrNull { it.tagName == "application" }
        assertNotNull(application, "AndroidManifest.xml must declare <application>")

        val mainActivity = directChildElements(application)
            .firstOrNull { it.tagName == "activity" && it.getAttribute("android:name") == ".MainActivity" }
        assertNotNull(mainActivity, "AndroidManifest.xml must declare .MainActivity")

        assertEquals(
            "",
            mainActivity.getAttribute("android:screenOrientation"),
            "MainActivity must not declare android:screenOrientation in AndroidManifest.xml",
        )

        val configChanges = mainActivity.getAttribute("android:configChanges")
            .split('|')
            .filter { it.isNotBlank() }
            .toSet()
        for (required in listOf("orientation", "screenLayout", "screenSize")) {
            assertTrue(
                required in configChanges,
                "MainActivity android:configChanges must include '$required'; actual=$configChanges",
            )
        }
    }

    private fun locateRepoRoot(): File {
        val userDir = requireNotNull(System.getProperty("user.dir")) {
            "System property 'user.dir' must be defined"
        }
        var current: File? = File(userDir).canonicalFile
        while (current != null) {
            if (File(current, "settings.gradle.kts").isFile && File(current, "app/android-mobile").isDirectory) {
                return current
            }
            current = current.parentFile
        }
        error("Could not locate repository root from user.dir=$userDir")
    }

    private fun directChildElements(parent: Element): List<Element> {
        val children = parent.childNodes
        val result = ArrayList<Element>()
        for (index in 0 until children.length) {
            val node = children.item(index)
            if (node is Element) {
                result.add(node)
            }
        }
        return result
    }
}
