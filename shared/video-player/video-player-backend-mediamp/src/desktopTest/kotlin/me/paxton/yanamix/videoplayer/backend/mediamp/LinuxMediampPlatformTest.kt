package me.paxton.yanamix.videoplayer.backend.mediamp

import java.io.File
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerHardwareAcceleration
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost

class LinuxMediampPlatformTest {
    private val workDir: File = File(
        System.getProperty("java.io.tmpdir"),
        "yanamix-linux-mediamp-${UUID.randomUUID()}",
    ).apply { mkdirs() }

    @AfterTest
    fun cleanUp() {
        workDir.deleteRecursively()
    }

    @Test
    fun linuxCapabilitiesDeclareLinuxHardwareAccelerationWithoutWindowsD3d11va() {
        val linux = mediampLinuxCapabilities()
        val hw = linux.playbackProfile.video.hardwareAcceleration

        assertTrue(linux.supportsSurfaceBinding)
        assertTrue(linux.supportsSeek)
        assertEquals(setOf(PlayerSurfaceHost.DesktopComposeCanvas), linux.surfaceCapabilities.supportedHosts)
        assertTrue(PlayerHardwareAcceleration.LinuxVaapi in hw)
        assertTrue(PlayerHardwareAcceleration.LinuxVdpau in hw)
        assertTrue(PlayerHardwareAcceleration.NvidiaNvdec in hw)
        assertFalse(PlayerHardwareAcceleration.WindowsD3d11va in hw)
        assertFalse(PlayerHardwareAcceleration.WindowsDxva2 in hw)
    }

    @Test
    fun windowsCapabilitiesRemainUnchangedWithWindowsD3d11va() {
        val windows = mediampWindowsCapabilities()
        assertEquals(
            setOf(PlayerHardwareAcceleration.WindowsD3d11va),
            windows.playbackProfile.video.hardwareAcceleration,
        )
    }

    @Test
    fun factorySelectionUsesWindowsLinuxOrUnavailableAccordingToOsAndLibmpv() = runTest {
        val fakeLibmpv = File(workDir, "libmpv.so.2").apply { writeText("stub") }

        val windowsFactory = mediampMediaPlayerFactoryForOs(
            osName = "Windows 11",
            initialVolumeState = me.paxton.yanamix.videoplayer.api.PlayerVolumeState(volumePercent = 64, isMuted = true),
            findLinuxLibmpv = { error("Linux libmpv lookup must not run on Windows") },
        )
        assertIs<WindowsMediampMediaPlayerFactory>(windowsFactory)
        assertEquals(
            me.paxton.yanamix.videoplayer.api.PlayerVolumeState(volumePercent = 64, isMuted = true),
            windowsFactory.initialVolumeState,
        )

        val linuxFactory = mediampMediaPlayerFactoryForOs(
            osName = "Linux",
            initialVolumeState = me.paxton.yanamix.videoplayer.api.PlayerVolumeState(volumePercent = 37, isMuted = false),
            findLinuxLibmpv = { fakeLibmpv },
        )
        assertIs<LinuxMediampMediaPlayerFactory>(linuxFactory)
        assertEquals(fakeLibmpv, linuxFactory.libmpvFile)
        assertEquals(mediampLinuxCapabilities(), linuxFactory.capabilities)
        assertEquals(
            me.paxton.yanamix.videoplayer.api.PlayerVolumeState(volumePercent = 37, isMuted = false),
            linuxFactory.initialVolumeState,
        )

        val missingLibmpvFactory = mediampMediaPlayerFactoryForOs(
            osName = "Linux",
            findLinuxLibmpv = { null },
        )
        assertIs<UnavailableMediampMediaPlayerFactory>(missingLibmpvFactory)
        assertFalse(missingLibmpvFactory.capabilities.supportsSurfaceBinding)
        val player = missingLibmpvFactory.createPlayer()
        val playResult = player.play()
        assertIs<PlayerResult.Failure>(playResult)
        val error = assertIs<PlayerError.UnsupportedOperation>(playResult.error)
        assertTrue(error.message.contains("libmpv"), "Missing libmpv error must guide installation: ${error.message}")
    }

    @Test
    fun findSystemLibmpvPrefersLibmpvSo2OverLibmpvSo() {
        val dirA = File(workDir, "a").apply { mkdirs() }
        val dirB = File(workDir, "b").apply { mkdirs() }
        val so = File(dirA, "libmpv.so").apply { writeText("so") }
        val so2 = File(dirB, "libmpv.so.2").apply { writeText("so2") }

        val resolved = findSystemLibmpv(
            searchDirectories = listOf(dirA, dirB),
            ldconfigOutputProvider = { null },
        )
        assertEquals(so2, resolved)

        so2.delete()
        val fallback = findSystemLibmpv(
            searchDirectories = listOf(dirA, dirB),
            ldconfigOutputProvider = { null },
        )
        assertEquals(so, fallback)
    }

    @Test
    fun parseLibmpvFromLdconfigResolvesMatchingSonames() {
        val output = """
            123 libs found in cache `/etc/ld.so.cache'
                libmpv.so.2 (libc6,x86-64) => /usr/lib/x86_64-linux-gnu/libmpv.so.2
                libmpv.so (libc6,x86-64) => /usr/lib/x86_64-linux-gnu/libmpv.so
        """.trimIndent()

        val expectedSo2 = File("/usr/lib/x86_64-linux-gnu/libmpv.so.2")
        val resolved = parseLibmpvFromLdconfig(
            ldconfigOutput = output,
            fileExists = { it == expectedSo2 },
        )
        assertEquals(expectedSo2, resolved)

        val missing = parseLibmpvFromLdconfig(
            ldconfigOutput = output,
            fileExists = { false },
        )
        assertNull(missing)
    }
}
