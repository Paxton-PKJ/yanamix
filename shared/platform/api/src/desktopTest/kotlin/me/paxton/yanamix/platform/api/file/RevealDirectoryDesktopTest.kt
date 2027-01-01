package me.paxton.yanamix.platform.api.file

import java.awt.Desktop
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RevealDirectoryDesktopTest {
    @Test
    fun canRevealDirectoryMatchesDesktopOrLinuxXdgOpen() {
        val desktopSupported = Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)
        val expected = resolveCanRevealDirectory(
            desktopOpenSupported = desktopSupported,
            osName = System.getProperty("os.name").orEmpty(),
            pathEnv = System.getenv("PATH"),
        )
        assertEquals(expected, canRevealDirectory)
    }

    @Test
    fun linuxWithExecutableXdgOpenOnPathCanRevealWithoutDesktopOpen() {
        val emptyDir = Files.createTempDirectory("reveal-dir-empty-prefix").toFile()
        val tempDir = Files.createTempDirectory("reveal-dir-xdg-test").toFile()
        try {
            val xdgOpen = File(tempDir, "xdg-open").apply {
                writeText("#!/bin/sh\nexit 0\n")
                setExecutable(true)
            }
            assertTrue(xdgOpen.canExecute())

            val multiEntryPath = "${emptyDir.absolutePath}${File.pathSeparator}${tempDir.absolutePath}"
            assertTrue(
                resolveCanRevealDirectory(
                    desktopOpenSupported = false,
                    osName = "Linux",
                    pathEnv = tempDir.absolutePath,
                ),
            )
            assertTrue(
                resolveCanRevealDirectory(
                    desktopOpenSupported = false,
                    osName = "Linux",
                    pathEnv = multiEntryPath,
                ),
            )
            // Non-Linux platforms must not rely on xdg-open fallback.
            assertFalse(
                resolveCanRevealDirectory(
                    desktopOpenSupported = false,
                    osName = "Windows 11",
                    pathEnv = tempDir.absolutePath,
                ),
            )
            assertFalse(
                resolveCanRevealDirectory(
                    desktopOpenSupported = false,
                    osName = "Mac OS X",
                    pathEnv = tempDir.absolutePath,
                ),
            )
        } finally {
            emptyDir.deleteRecursively()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun headlessLinuxWithoutXdgOpenCannotReveal() {
        val emptyDir = Files.createTempDirectory("reveal-dir-empty-test").toFile()
        try {
            assertFalse(
                resolveCanRevealDirectory(
                    desktopOpenSupported = false,
                    osName = "Linux",
                    pathEnv = emptyDir.absolutePath,
                ),
            )
            assertFalse(
                resolveCanRevealDirectory(
                    desktopOpenSupported = false,
                    osName = "Linux",
                    pathEnv = "",
                ),
            )
            assertFalse(
                resolveCanRevealDirectory(
                    desktopOpenSupported = false,
                    osName = "Linux",
                    pathEnv = null,
                ),
            )
        } finally {
            emptyDir.deleteRecursively()
        }
    }

    @Test
    fun desktopOpenSupportEnablesRevealRegardlessOfXdgOpen() {
        assertTrue(
            resolveCanRevealDirectory(
                desktopOpenSupported = true,
                osName = "Linux",
                pathEnv = null,
            ),
        )
    }
}
