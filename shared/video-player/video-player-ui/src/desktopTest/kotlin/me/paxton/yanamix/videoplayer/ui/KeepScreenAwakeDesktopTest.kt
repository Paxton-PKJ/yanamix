package me.paxton.yanamix.videoplayer.ui

import java.util.concurrent.Executor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeepScreenAwakeDesktopTest {
    @Test
    fun controllerSelectionGuardsWindowsAndRoutesLinuxWithoutTouchingKernel32() {
        var windowsCalled = false
        var linuxCalled = false
        val windows = object : DesktopScreenAwakeController {
            override fun acquire(): DesktopScreenAwakeLease {
                windowsCalled = true
                return DesktopScreenAwakeLease {}
            }
        }
        val linux = object : DesktopScreenAwakeController {
            override fun acquire(): DesktopScreenAwakeLease {
                linuxCalled = true
                return DesktopScreenAwakeLease {}
            }
        }

        val linuxSelected = desktopScreenAwakeController(
            osName = "Linux",
            windowsController = windows,
            linuxController = linux,
        )
        linuxSelected.acquire().release()
        assertTrue(linuxCalled)
        assertEquals(false, windowsCalled)

        val macSelected = desktopScreenAwakeController(
            osName = "Mac OS X",
            windowsController = windows,
            linuxController = linux,
        )
        macSelected.acquire().release()
        assertEquals(false, windowsCalled)
    }

    @Test
    fun linuxDbusControllerInhibitsAndUninhibitsWithParsedCookie() {
        val commands = mutableListOf<List<String>>()
        val directExecutor = Executor { it.run() }
        val controller = LinuxDbusScreenAwakeController(
            hasSessionBus = { true },
            runCommand = { cmd ->
                commands += cmd
                when {
                    cmd.contains("org.freedesktop.ScreenSaver.Inhibit") -> "(uint32 4242,)"
                    cmd.contains("org.freedesktop.ScreenSaver.UnInhibit") -> "()"
                    else -> null
                }
            },
            executor = directExecutor,
        )

        val lease = controller.acquire()
        assertEquals(1, commands.size)
        assertTrue(commands[0].contains("org.freedesktop.ScreenSaver.Inhibit"))

        lease.release()
        assertEquals(2, commands.size)
        assertTrue(commands[1].contains("org.freedesktop.ScreenSaver.UnInhibit"))
        assertTrue(commands[1].contains("4242"))

        // Idempotent second release must not send duplicate UnInhibit.
        lease.release()
        assertEquals(2, commands.size)
    }

    @Test
    fun linuxDbusControllerDegradesToNoopWhenSessionBusOrToolsAreAbsent() {
        val directExecutor = Executor { it.run() }
        var invoked = false
        val noBus = LinuxDbusScreenAwakeController(
            hasSessionBus = { false },
            runCommand = {
                invoked = true
                null
            },
            executor = directExecutor,
        )
        noBus.acquire().release()
        assertEquals(false, invoked)

        val failingTools = LinuxDbusScreenAwakeController(
            hasSessionBus = { true },
            runCommand = { null },
            executor = directExecutor,
        )
        failingTools.acquire().release()
    }

    @Test
    fun parsesGdbusAndDbusSendCookies() {
        assertEquals(12345L, parseDbusScreenSaverCookie("(uint32 12345,)"))
        assertEquals(77L, parseDbusScreenSaverCookie("method return time=1.0\n   uint32 77\n"))
        assertNull(parseDbusScreenSaverCookie("Error: org.freedesktop.DBus.Error.ServiceUnknown"))
        assertNull(parseDbusScreenSaverCookie(null))
    }
}
