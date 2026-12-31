package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import me.paxton.yanamix.videoplayer.ui.platform.Kernel32Ext

@Composable
internal actual fun KeepScreenAwake(active: Boolean) {
    DisposableEffect(active) {
        val lease = if (active) desktopScreenAwakeController().acquire() else null
        onDispose {
            lease?.release()
        }
    }
}

internal fun interface DesktopScreenAwakeLease {
    fun release()
}

internal interface DesktopScreenAwakeController {
    fun acquire(): DesktopScreenAwakeLease
}

internal fun desktopScreenAwakeController(
    osName: String = System.getProperty("os.name").orEmpty(),
    windowsController: DesktopScreenAwakeController = WindowsScreenAwakeController,
    linuxController: DesktopScreenAwakeController = DefaultLinuxScreenAwakeController,
): DesktopScreenAwakeController {
    val normalized = osName.lowercase()
    return when {
        "windows" in normalized -> windowsController
        "linux" in normalized -> linuxController
        else -> NoopScreenAwakeController
    }
}

private object NoopScreenAwakeLease : DesktopScreenAwakeLease {
    override fun release() = Unit
}

private object NoopScreenAwakeController : DesktopScreenAwakeController {
    override fun acquire(): DesktopScreenAwakeLease = NoopScreenAwakeLease
}

private object WindowsScreenAwakeController : DesktopScreenAwakeController {
    override fun acquire(): DesktopScreenAwakeLease {
        // ES_CONTINUOUS 让本次请求持续生效到显式撤销；DISPLAY/SYSTEM_REQUIRED 同时挡熄屏与休眠。
        Kernel32Ext.INSTANCE.SetThreadExecutionState(
            Kernel32Ext.ES_CONTINUOUS or
                Kernel32Ext.ES_DISPLAY_REQUIRED or
                Kernel32Ext.ES_SYSTEM_REQUIRED,
        )
        return DesktopScreenAwakeLease {
            // 只清持续标记，交还系统正常的空闲计时；不强制唤醒或改动其它电源状态。
            Kernel32Ext.INSTANCE.SetThreadExecutionState(Kernel32Ext.ES_CONTINUOUS)
        }
    }
}

private val DefaultLinuxScreenAwakeExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "yanamix-linux-screen-awake").apply { isDaemon = true }
}

private val DefaultLinuxScreenAwakeController: DesktopScreenAwakeController = LinuxDbusScreenAwakeController()

internal class LinuxDbusScreenAwakeController(
    private val hasSessionBus: () -> Boolean = { !System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank() },
    private val runCommand: (List<String>) -> String? = ::runLinuxDbusCommand,
    private val executor: Executor = DefaultLinuxScreenAwakeExecutor,
) : DesktopScreenAwakeController {
    override fun acquire(): DesktopScreenAwakeLease {
        if (!hasSessionBus()) return NoopScreenAwakeLease
        val lock = Any()
        var released = false
        var cookie: Long? = null

        executor.execute {
            val acquiredCookie = inhibitViaDbus()
            val shouldUninhibitNow = synchronized(lock) {
                if (released) {
                    acquiredCookie != null
                } else {
                    cookie = acquiredCookie
                    false
                }
            }
            if (shouldUninhibitNow && acquiredCookie != null) {
                uninhibitViaDbus(acquiredCookie)
            }
        }

        return DesktopScreenAwakeLease {
            val cookieToRelease = synchronized(lock) {
                if (released) return@DesktopScreenAwakeLease
                released = true
                cookie.also { cookie = null }
            }
            if (cookieToRelease != null) {
                executor.execute { uninhibitViaDbus(cookieToRelease) }
            }
        }
    }

    private fun inhibitViaDbus(): Long? {
        val gdbusOutput = runCommand(
            listOf(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.ScreenSaver",
                "--object-path", "/org/freedesktop/ScreenSaver",
                "--method", "org.freedesktop.ScreenSaver.Inhibit",
                "Yanamix", "Video playback",
            ),
        )
        parseDbusScreenSaverCookie(gdbusOutput)?.let { return it }

        val dbusSendOutput = runCommand(
            listOf(
                "dbus-send", "--session", "--print-reply",
                "--dest=org.freedesktop.ScreenSaver",
                "/org/freedesktop/ScreenSaver",
                "org.freedesktop.ScreenSaver.Inhibit",
                "string:Yanamix", "string:Video playback",
            ),
        )
        return parseDbusScreenSaverCookie(dbusSendOutput)
    }

    private fun uninhibitViaDbus(cookie: Long) {
        val gdbusResult = runCommand(
            listOf(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.ScreenSaver",
                "--object-path", "/org/freedesktop/ScreenSaver",
                "--method", "org.freedesktop.ScreenSaver.UnInhibit",
                cookie.toString(),
            ),
        )
        if (gdbusResult != null) return
        runCommand(
            listOf(
                "dbus-send", "--session", "--print-reply",
                "--dest=org.freedesktop.ScreenSaver",
                "/org/freedesktop/ScreenSaver",
                "org.freedesktop.ScreenSaver.UnInhibit",
                "uint32:$cookie",
            ),
        )
    }
}

private val DBUS_UINT32_REGEX = Regex("""uint32\s+(\d+)""")
private val GDBUS_TUPLE_UINT_REGEX = Regex("""\(\s*(?:uint32\s+)?(\d+)\s*,?\s*\)""")

internal fun parseDbusScreenSaverCookie(output: String?): Long? {
    if (output.isNullOrBlank()) return null
    val uintMatch = DBUS_UINT32_REGEX.find(output)
    if (uintMatch != null) return uintMatch.groupValues[1].toLongOrNull()
    val tupleMatch = GDBUS_TUPLE_UINT_REGEX.find(output)
    return tupleMatch?.groupValues?.get(1)?.toLongOrNull()
}

private fun runLinuxDbusCommand(command: List<String>): String? = runCatching {
    val process = ProcessBuilder(command)
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    val finished = process.waitFor(3, TimeUnit.SECONDS)
    if (!finished) {
        process.destroyForcibly()
        return@runCatching null
    }
    if (process.exitValue() == 0) output else null
}.getOrNull()

