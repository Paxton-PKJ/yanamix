package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Level
import java.util.logging.Logger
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

// 最多 4 个可回收的守护线程：避免单个慢速或无响应的 D-Bus 调用阻塞其它租约的申请或释放，空闲 30s 后回收线程。
private val DefaultLinuxScreenAwakeExecutor: Executor = ThreadPoolExecutor(
    4,
    4,
    30L,
    TimeUnit.SECONDS,
    LinkedBlockingQueue(),
) { runnable ->
    Thread(runnable, "yanamix-linux-screen-awake").apply { isDaemon = true }
}.apply {
    allowCoreThreadTimeOut(true)
}

private val DefaultLinuxScreenAwakeController: DesktopScreenAwakeController = LinuxDbusScreenAwakeController()

/**
 * 代表一条存活于播放租约全周期的 Linux D-Bus 会话连接：
 * `org.freedesktop.ScreenSaver` 服务会跟踪调用方连接生命周期，连接断开即自动撤销抑制，
 * 因此必须保持同一连接存活并在释放时通过同一连接发送 `UnInhibit`，最后再关闭连接。
 */
internal interface LinuxScreenSaverSession : AutoCloseable {
    fun inhibit(applicationName: String, reason: String): Long?
    fun uninhibit(cookie: Long)
    override fun close()
}

private val LinuxScreenAwakeLogger: Logger = Logger.getLogger("KeepScreenAwake")

internal fun logLinuxScreenAwakeWarning(message: String, cause: Throwable? = null) {
    LinuxScreenAwakeLogger.log(Level.WARNING, message, cause)
}

internal class LinuxDbusScreenAwakeController(
    private val hasSessionBus: () -> Boolean = ::hasLinuxSessionBus,
    private val openSession: () -> LinuxScreenSaverSession? = ::openLibDbusScreenSaverSession,
    private val executor: Executor = DefaultLinuxScreenAwakeExecutor,
    private val onWarning: (message: String, cause: Throwable?) -> Unit = ::logLinuxScreenAwakeWarning,
) : DesktopScreenAwakeController {
    private sealed interface LeaseState {
        data object Acquiring : LeaseState
        data object ReleaseRequested : LeaseState
        data class Active(val session: LinuxScreenSaverSession, val cookie: Long) : LeaseState
        data object Released : LeaseState
    }

    override fun acquire(): DesktopScreenAwakeLease {
        if (!hasSessionBus()) return NoopScreenAwakeLease

        val lock = Any()
        var state: LeaseState = LeaseState.Acquiring

        executor.execute {
            val releasedBeforeOpen = synchronized(lock) {
                if (state == LeaseState.ReleaseRequested) {
                    state = LeaseState.Released
                    true
                } else {
                    false
                }
            }
            if (releasedBeforeOpen) return@execute

            val session = try {
                openSession()
            } catch (error: Exception) {
                onWarning("Linux D-Bus screen-awake session open failed (type=${error::class.simpleName})", error)
                null
            } catch (error: LinkageError) {
                onWarning("Linux D-Bus screen-awake session open failed (type=${error::class.simpleName})", error)
                null
            }
            if (session == null) {
                synchronized(lock) { state = LeaseState.Released }
                return@execute
            }

            var keepSessionOpen = false
            try {
                val releasedBeforeInhibit = synchronized(lock) {
                    if (state == LeaseState.ReleaseRequested) {
                        state = LeaseState.Released
                        true
                    } else {
                        false
                    }
                }
                if (releasedBeforeInhibit) return@execute

                val cookie = try {
                    session.inhibit(SCREEN_SAVER_APP_NAME, SCREEN_SAVER_INHIBIT_REASON)
                } catch (error: Exception) {
                    onWarning("Linux D-Bus screen-awake inhibit failed (type=${error::class.simpleName})", error)
                    null
                } catch (error: LinkageError) {
                    onWarning("Linux D-Bus screen-awake inhibit failed (type=${error::class.simpleName})", error)
                    null
                }
                if (cookie == null) {
                    synchronized(lock) { state = LeaseState.Released }
                    return@execute
                }

                val releasedDuringInhibit = synchronized(lock) {
                    if (state == LeaseState.ReleaseRequested) {
                        state = LeaseState.Released
                        true
                    } else {
                        state = LeaseState.Active(session, cookie)
                        keepSessionOpen = true
                        false
                    }
                }
                if (releasedDuringInhibit) {
                    // 申请过程中已触发释放：立即在同一连接上撤销抑制，再由 finally 关闭连接。
                    try {
                        session.uninhibit(cookie)
                    } catch (error: Exception) {
                        onWarning("Linux D-Bus screen-awake uninhibit failed during acquire release (type=${error::class.simpleName})", error)
                    } catch (error: LinkageError) {
                        onWarning("Linux D-Bus screen-awake uninhibit failed during acquire release (type=${error::class.simpleName})", error)
                    }
                }
            } finally {
                if (!keepSessionOpen) {
                    try {
                        session.close()
                    } catch (error: Exception) {
                        onWarning("Linux D-Bus screen-awake session close failed (type=${error::class.simpleName})", error)
                    } catch (error: LinkageError) {
                        onWarning("Linux D-Bus screen-awake session close failed (type=${error::class.simpleName})", error)
                    }
                }
            }
        }

        return DesktopScreenAwakeLease {
            val activeToRelease = synchronized(lock) {
                when (val current = state) {
                    LeaseState.Acquiring -> {
                        state = LeaseState.ReleaseRequested
                        null
                    }
                    is LeaseState.Active -> {
                        state = LeaseState.Released
                        current
                    }
                    LeaseState.ReleaseRequested,
                    LeaseState.Released,
                    -> null
                }
            }
            if (activeToRelease != null) {
                executor.execute {
                    try {
                        try {
                            activeToRelease.session.uninhibit(activeToRelease.cookie)
                        } catch (error: Exception) {
                            onWarning("Linux D-Bus screen-awake uninhibit failed (type=${error::class.simpleName})", error)
                        } catch (error: LinkageError) {
                            onWarning("Linux D-Bus screen-awake uninhibit failed (type=${error::class.simpleName})", error)
                        }
                    } finally {
                        try {
                            activeToRelease.session.close()
                        } catch (error: Exception) {
                            onWarning("Linux D-Bus screen-awake session close failed on release (type=${error::class.simpleName})", error)
                        } catch (error: LinkageError) {
                            onWarning("Linux D-Bus screen-awake session close failed on release (type=${error::class.simpleName})", error)
                        }
                    }
                }
            }
        }
    }
}

private const val SCREEN_SAVER_BUS_NAME = "org.freedesktop.ScreenSaver"
private const val SCREEN_SAVER_OBJECT_PATH = "/org/freedesktop/ScreenSaver"
private const val SCREEN_SAVER_INTERFACE = "org.freedesktop.ScreenSaver"
private const val SCREEN_SAVER_APP_NAME = "Yanamix"
private const val SCREEN_SAVER_INHIBIT_REASON = "Video playback"

private const val DBUS_BUS_SESSION = 0
private const val DBUS_TYPE_STRING = 's'.code
private const val DBUS_TYPE_UINT32 = 'u'.code
private const val DBUS_ERROR_BUFFER_SIZE = 128L
private const val DBUS_MESSAGE_ITER_BUFFER_SIZE = 128L

// 3s RPC 超时直接交由 libdbus-1 底层轮询执行，防止 ScreenSaver 服务无响应时无限期挂起后台线程。
internal const val LINUX_DBUS_CALL_TIMEOUT_MS = 3_000

private fun hasLinuxSessionBus(): Boolean {
    if (!System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank()) return true
    val runtimeDir = System.getenv("XDG_RUNTIME_DIR").orEmpty()
    return runtimeDir.isNotBlank() && File(runtimeDir, "bus").exists()
}

private interface LibDbus : Library {
    fun dbus_threads_init_default(): Int
    fun dbus_error_init(error: Pointer)
    fun dbus_error_free(error: Pointer)
    fun dbus_error_is_set(error: Pointer): Int
    fun dbus_bus_get_private(type: Int, error: Pointer): Pointer?
    fun dbus_connection_open_private(address: String, error: Pointer): Pointer?
    fun dbus_bus_register(connection: Pointer, error: Pointer): Int
    fun dbus_connection_set_exit_on_disconnect(connection: Pointer, exitOnDisconnect: Int)
    fun dbus_connection_close(connection: Pointer)
    fun dbus_connection_unref(connection: Pointer)
    fun dbus_message_new_method_call(
        destination: String,
        path: String,
        iface: String,
        method: String,
    ): Pointer?
    fun dbus_message_unref(message: Pointer)
    fun dbus_message_iter_init_append(message: Pointer, iter: Pointer)
    fun dbus_message_iter_append_basic(iter: Pointer, type: Int, value: Pointer): Int
    fun dbus_connection_send_with_reply_and_block(
        connection: Pointer,
        message: Pointer,
        timeoutMilliseconds: Int,
        error: Pointer,
    ): Pointer?
    fun dbus_message_iter_init(message: Pointer, iter: Pointer): Int
    fun dbus_message_iter_get_arg_type(iter: Pointer): Int
    fun dbus_message_iter_get_basic(iter: Pointer, value: Pointer)
}

internal fun <T> loadNativeDbusLibrary(
    libraryNames: List<String> = listOf("dbus-1", "libdbus-1.so.3"),
    loader: (String) -> T,
    onWarning: (message: String, cause: Throwable?) -> Unit = ::logLinuxScreenAwakeWarning,
): T? {
    for (libraryName in libraryNames) {
        try {
            return loader(libraryName)
        } catch (error: UnsatisfiedLinkError) {
            onWarning("Failed to load Linux D-Bus library '$libraryName' (type=${error::class.simpleName})", error)
        } catch (error: Exception) {
            onWarning("Failed to initialize Linux D-Bus library '$libraryName' (type=${error::class.simpleName})", error)
        }
    }
    return null
}

private val LoadedLibDbus: LibDbus? by lazy {
    // 优先按标准库名加载，在未安装 -dev 无版本软链的 Linux 桌面环境回退到 libdbus-1.so.3。
    loadNativeDbusLibrary(
        loader = { libraryName ->
            Native.load(libraryName, LibDbus::class.java).also { lib ->
                lib.dbus_threads_init_default()
            }
        },
    )
}

internal fun openLibDbusScreenSaverSession(
    busAddress: String? = System.getenv("DBUS_SESSION_BUS_ADDRESS"),
    timeoutMs: Int = LINUX_DBUS_CALL_TIMEOUT_MS,
): LinuxScreenSaverSession? {
    val lib = LoadedLibDbus ?: return null
    val error = Memory(DBUS_ERROR_BUFFER_SIZE)
    lib.dbus_error_init(error)
    var connection: Pointer? = null
    var registered = false
    try {
        connection = if (!busAddress.isNullOrBlank()) {
            lib.dbus_connection_open_private(busAddress, error)
        } else {
            lib.dbus_bus_get_private(DBUS_BUS_SESSION, error)
        }
        val opened = connection ?: return null
        // 禁止 libdbus 在会话总线断开时调用 _exit(1) 终止整个桌面进程。
        lib.dbus_connection_set_exit_on_disconnect(opened, 0)
        if (lib.dbus_error_is_set(error) != 0) return null
        if (!busAddress.isNullOrBlank()) {
            if (lib.dbus_bus_register(opened, error) == 0 || lib.dbus_error_is_set(error) != 0) {
                return null
            }
        }
        registered = true
        return LibDbusScreenSaverSession(
            lib = lib,
            connection = opened,
            timeoutMs = timeoutMs,
        )
    } finally {
        if (!registered && connection != null) {
            lib.dbus_connection_close(connection)
            lib.dbus_connection_unref(connection)
        }
        lib.dbus_error_free(error)
    }
}

private class LibDbusScreenSaverSession(
    private val lib: LibDbus,
    private val connection: Pointer,
    private val timeoutMs: Int,
) : LinuxScreenSaverSession {
    private val closed = AtomicBoolean(false)

    override fun inhibit(applicationName: String, reason: String): Long? {
        if (closed.get()) return null
        val message = lib.dbus_message_new_method_call(
            SCREEN_SAVER_BUS_NAME,
            SCREEN_SAVER_OBJECT_PATH,
            SCREEN_SAVER_INTERFACE,
            "Inhibit",
        ) ?: return null
        val error = Memory(DBUS_ERROR_BUFFER_SIZE)
        lib.dbus_error_init(error)
        var reply: Pointer? = null
        try {
            val iter = Memory(DBUS_MESSAGE_ITER_BUFFER_SIZE)
            lib.dbus_message_iter_init_append(message, iter)
            if (!appendUtf8String(iter, applicationName) || !appendUtf8String(iter, reason)) {
                return null
            }
            reply = lib.dbus_connection_send_with_reply_and_block(connection, message, timeoutMs, error)
            if (reply == null || lib.dbus_error_is_set(error) != 0) {
                return null
            }
            val replyIter = Memory(DBUS_MESSAGE_ITER_BUFFER_SIZE)
            if (lib.dbus_message_iter_init(reply, replyIter) == 0) return null
            if (lib.dbus_message_iter_get_arg_type(replyIter) != DBUS_TYPE_UINT32) return null
            val cookieRef = IntByReference()
            lib.dbus_message_iter_get_basic(replyIter, cookieRef.pointer)
            return cookieRef.value.toUInt().toLong()
        } finally {
            if (reply != null) lib.dbus_message_unref(reply)
            lib.dbus_message_unref(message)
            lib.dbus_error_free(error)
        }
    }

    override fun uninhibit(cookie: Long) {
        if (closed.get()) return
        val message = lib.dbus_message_new_method_call(
            SCREEN_SAVER_BUS_NAME,
            SCREEN_SAVER_OBJECT_PATH,
            SCREEN_SAVER_INTERFACE,
            "UnInhibit",
        ) ?: return
        val error = Memory(DBUS_ERROR_BUFFER_SIZE)
        lib.dbus_error_init(error)
        var reply: Pointer? = null
        try {
            val iter = Memory(DBUS_MESSAGE_ITER_BUFFER_SIZE)
            lib.dbus_message_iter_init_append(message, iter)
            val cookieRef = IntByReference(cookie.toInt())
            if (lib.dbus_message_iter_append_basic(iter, DBUS_TYPE_UINT32, cookieRef.pointer) == 0) {
                return
            }
            reply = lib.dbus_connection_send_with_reply_and_block(connection, message, timeoutMs, error)
        } finally {
            if (reply != null) lib.dbus_message_unref(reply)
            lib.dbus_message_unref(message)
            lib.dbus_error_free(error)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        lib.dbus_connection_close(connection)
        lib.dbus_connection_unref(connection)
    }

    private fun appendUtf8String(iter: Pointer, value: String): Boolean {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val stringMemory = Memory(bytes.size.toLong() + 1L)
        stringMemory.write(0L, bytes, 0, bytes.size)
        stringMemory.setByte(bytes.size.toLong(), 0)
        val pointerRef = PointerByReference(stringMemory)
        return lib.dbus_message_iter_append_basic(iter, DBUS_TYPE_STRING, pointerRef.pointer) != 0
    }
}


