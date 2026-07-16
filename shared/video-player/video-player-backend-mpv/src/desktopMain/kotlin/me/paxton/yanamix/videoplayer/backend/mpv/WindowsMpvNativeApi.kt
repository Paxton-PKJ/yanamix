package me.paxton.yanamix.videoplayer.backend.mpv

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.LongByReference
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolutePathString

internal interface WindowsMpvNativeApi {
    fun create(): Pointer?
    fun initialize(handle: Pointer): Int
    fun terminateDestroy(handle: Pointer)
    fun setOptionString(handle: Pointer, name: String, value: String): Int
    fun setOptionInt64(handle: Pointer, name: String, value: Long): Int
    fun setPropertyString(handle: Pointer, name: String, value: String): Int
    fun getPropertyString(handle: Pointer, name: String): String?
    fun command(handle: Pointer, args: List<String>): Int
    fun commandAsync(handle: Pointer, replyUserdata: Long, args: List<String>): Int
    fun observeProperty(handle: Pointer, replyUserdata: Long, name: String, format: Int): Int
    fun requestLogMessages(handle: Pointer, minLevel: String): Int
    fun setWakeupCallback(handle: Pointer, callback: WindowsMpvWakeupCallback?)
    fun pollEvent(handle: Pointer): WindowsMpvNativeEvent?
    fun errorString(code: Int): String
}

internal interface WindowsMpvWakeupCallback : Callback {
    fun invoke(data: Pointer?)
}

internal data class WindowsMpvNativeEvent(
    val eventId: Int,
    val error: Int,
    val replyUserdata: Long,
    val data: WindowsMpvNativeEventData? = null,
)

internal sealed interface WindowsMpvNativeEventData {
    data class PropertyChange(
        val name: String,
        val format: Int,
        val value: Any?,
    ) : WindowsMpvNativeEventData

    data class EndFile(
        val reason: Int,
        val error: Int,
    ) : WindowsMpvNativeEventData

    data class LogMessage(
        val prefix: String,
        val level: String,
        val text: String,
        val logLevel: Int,
    ) : WindowsMpvNativeEventData
}

internal fun interface WindowsMpvNativeApiProvider {
    fun load(): Result<WindowsMpvNativeApi>
}

internal class JnaWindowsMpvNativeApiProvider(
    private val configuredDllProperty: String = "yanamix.mpv.windows.dll",
    private val userDir: () -> String = { System.getProperty("user.dir") },
    private val nativeLoader: (String) -> WindowsMpvNativeApi = { candidate ->
        JnaWindowsMpvNativeApi(Native.load(candidate, JnaLibMpv::class.java))
    },
) : WindowsMpvNativeApiProvider {
    override fun load(): Result<WindowsMpvNativeApi> {
        val attempts = mutableListOf<String>()
        // Keep runtime discovery explicit: developer override, local worktree runtime, then normal JNA paths.
        // Every failed candidate is reported in the final initialization error.
        val configuredDll = System.getProperty(configuredDllProperty)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (configuredDll != null) {
            for (candidate in configuredDllCandidates(configuredDll)) {
                loadCandidate(
                    candidate = candidate.absolutePathString(),
                    source = "system property $configuredDllProperty",
                    attempts = attempts,
                )?.let {
                    return Result.success(it)
                }
            }
        }

        // 免安装发行版（createDistributable / packageDistributionForCurrentOS）不会经由 run 任务的
        // jvmArgs/PATH 注入 dll 路径，故打包时把整套 Windows libmpv dll 放入 Compose appResources，
        // 运行时经 compose.application.resources.dir 暴露。以绝对路径加载 libmpv-2.dll 时，Windows 的
        // alternate search order 会在该 dll 所在目录解析其依赖 dll（avcodec-60 等），无需改动 PATH。
        for (path in composeResourcesDlls()) {
            loadCandidate(path.absolutePathString(), "Compose application resources", attempts)?.let {
                return Result.success(it)
            }
        }

        for (path in defaultSpikeRuntimeDlls()) {
            loadCandidate(path.absolutePathString(), "Stage 6.1 worktree runtime", attempts)?.let {
                return Result.success(it)
            }
        }

        loadCandidate("libmpv-2", "JNA library path", attempts)?.let {
            return Result.success(it)
        }
        loadCandidate("mpv-2", "JNA library path", attempts)?.let {
            return Result.success(it)
        }

        return Result.failure(
            IllegalStateException(
                "Unable to load Windows libmpv. Attempts: ${attempts.joinToString(" | ")}. " +
                    "Set -D$configuredDllProperty=<absolute path to libmpv-2.dll> if the runtime is outside the worktree.",
            ),
        )
    }

    private fun configuredDllCandidates(configuredDll: String): List<Path> {
        val configuredPath = Path.of(configuredDll)
        val resolved = if (configuredPath.isAbsolute) {
            configuredPath
        } else {
            Path.of(userDir()).resolve(configuredPath)
        }.toAbsolutePath().normalize()
        return if (Files.isDirectory(resolved)) {
            listOf(
                resolved.resolve("libmpv-2.dll"),
                resolved.resolve("mpv-2.dll"),
            )
        } else {
            listOf(resolved)
        }
    }

    private fun composeResourcesDlls(): List<Path> {
        // compose.application.resources.dir 由 Compose Desktop 运行时（含免安装发行版）指向已合并的
        // appResources 目录：构建时 common 与 windows-x64 子目录内容会被平铺进同一目录，运行时不再保留
        // windows-x64 层级。这里优先按平铺后的根目录查找，并保留 windows-x64 子目录作为兜底，兼容两种布局。
        val resourcesDir = System.getProperty("compose.application.resources.dir")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return emptyList()
        val root = Path.of(resourcesDir)
        return listOf(root, root.resolve("windows-x64"))
            .flatMap { base ->
                listOf(base.resolve("libmpv-2.dll"), base.resolve("mpv-2.dll"))
            }
            .filter(Files::isRegularFile)
    }

    private fun defaultSpikeRuntimeDlls(): List<Path> {
        val relativeRuntimePath = Path.of(
            "shared",
            "video-player",
            "video-player-backend-mpv",
            "build",
            "generated",
            "libmpv",
            "windows-x86_64",
            "bin",
            "libmpv-2.dll",
        )
        return userDirAncestors()
            .map { root -> root.resolve(relativeRuntimePath).normalize() }
            .distinct()
            .filter(Files::isRegularFile)
            .toList()
    }

    private fun userDirAncestors(): Sequence<Path> {
        val start = Path.of(userDir()).toAbsolutePath().normalize()
        return generateSequence(start) { path -> path.parent }
    }

    private fun loadCandidate(
        candidate: String,
        source: String,
        attempts: MutableList<String>,
    ): WindowsMpvNativeApi? = try {
        nativeLoader(candidate)
    } catch (error: LinkageError) {
        attempts += "$source candidate=$candidate failed=${error.message ?: error::class.qualifiedName}"
        null
    } catch (error: RuntimeException) {
        attempts += "$source candidate=$candidate failed=${error.message ?: error::class.qualifiedName}"
        null
    }
}

private class JnaWindowsMpvNativeApi(
    private val lib: JnaLibMpv,
) : WindowsMpvNativeApi {
    override fun create(): Pointer? = lib.mpv_create()
    override fun initialize(handle: Pointer): Int = lib.mpv_initialize(handle)
    override fun terminateDestroy(handle: Pointer) = lib.mpv_terminate_destroy(handle)
    override fun setOptionString(handle: Pointer, name: String, value: String): Int =
        lib.mpv_set_option_string(handle, name, value)
    override fun setOptionInt64(handle: Pointer, name: String, value: Long): Int =
        lib.mpv_set_option(handle, name, WindowsMpvConstants.FormatInt64, LongByReference(value))
    override fun setPropertyString(handle: Pointer, name: String, value: String): Int =
        lib.mpv_set_property_string(handle, name, value)
    override fun getPropertyString(handle: Pointer, name: String): String? {
        val pointer = lib.mpv_get_property_string(handle, name) ?: return null
        return try {
            pointer.getString(0, Charsets.UTF_8.name())
        } finally {
            lib.mpv_free(pointer)
        }
    }
    override fun command(handle: Pointer, args: List<String>): Int =
        lib.mpv_command(handle, args.toNullTerminatedArray())
    override fun commandAsync(handle: Pointer, replyUserdata: Long, args: List<String>): Int =
        lib.mpv_command_async(handle, replyUserdata, args.toNullTerminatedArray())
    override fun observeProperty(handle: Pointer, replyUserdata: Long, name: String, format: Int): Int =
        lib.mpv_observe_property(handle, replyUserdata, name, format)
    override fun requestLogMessages(handle: Pointer, minLevel: String): Int =
        lib.mpv_request_log_messages(handle, minLevel)
    override fun setWakeupCallback(handle: Pointer, callback: WindowsMpvWakeupCallback?) =
        lib.mpv_set_wakeup_callback(handle, callback, null)

    override fun pollEvent(handle: Pointer): WindowsMpvNativeEvent? {
        // libmpv documents timeout 0.0 as the nonblocking queue-drain mode after a wakeup callback.
        val pointer = lib.mpv_wait_event(handle, 0.0) ?: return null
        val event = JnaMpvEvent(pointer).apply { read() }
        return WindowsMpvNativeEvent(
            eventId = event.eventId,
            error = event.error,
            replyUserdata = event.replyUserdata,
            data = when (event.eventId) {
                WindowsMpvConstants.EventLogMessage -> event.data?.let(::readLogMessage)
                WindowsMpvConstants.EventPropertyChange -> event.data?.let(::readPropertyChange)
                WindowsMpvConstants.EventEndFile -> event.data?.let(::readEndFile)
                else -> null
            },
        )
    }

    override fun errorString(code: Int): String =
        lib.mpv_error_string(code) ?: "mpv error $code"

    private fun readPropertyChange(pointer: Pointer): WindowsMpvNativeEventData.PropertyChange {
        val property = JnaMpvEventProperty(pointer).apply { read() }
        val name = property.name?.getString(0, Charsets.UTF_8.name()).orEmpty()
        val value = when (property.format) {
            WindowsMpvConstants.FormatString -> property.data?.getPointer(0)?.getString(0, Charsets.UTF_8.name())
            WindowsMpvConstants.FormatFlag -> property.data?.getInt(0)?.let { it != 0 }
            WindowsMpvConstants.FormatInt64 -> property.data?.getLong(0)
            WindowsMpvConstants.FormatDouble -> property.data?.getDouble(0)
            else -> null
        }
        return WindowsMpvNativeEventData.PropertyChange(
            name = name,
            format = property.format,
            value = value,
        )
    }

    private fun readEndFile(pointer: Pointer): WindowsMpvNativeEventData.EndFile {
        val endFile = JnaMpvEventEndFile(pointer).apply { read() }
        return WindowsMpvNativeEventData.EndFile(
            reason = endFile.reason,
            error = endFile.error,
        )
    }

    private fun readLogMessage(pointer: Pointer): WindowsMpvNativeEventData.LogMessage {
        val logMessage = JnaMpvEventLogMessage(pointer).apply { read() }
        return WindowsMpvNativeEventData.LogMessage(
            prefix = logMessage.prefix?.getString(0, Charsets.UTF_8.name()).orEmpty(),
            level = logMessage.level?.getString(0, Charsets.UTF_8.name()).orEmpty(),
            text = logMessage.text?.getString(0, Charsets.UTF_8.name()).orEmpty(),
            logLevel = logMessage.logLevel,
        )
    }
}

private interface JnaLibMpv : Library {
    fun mpv_create(): Pointer?
    fun mpv_initialize(ctx: Pointer): Int
    fun mpv_terminate_destroy(ctx: Pointer)
    fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_set_option(ctx: Pointer, name: String, format: Int, data: LongByReference): Int
    fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_get_property_string(ctx: Pointer, name: String): Pointer?
    fun mpv_free(data: Pointer?)
    fun mpv_command(ctx: Pointer, args: Array<String?>): Int
    fun mpv_command_async(ctx: Pointer, replyUserdata: Long, args: Array<String?>): Int
    fun mpv_observe_property(ctx: Pointer, replyUserdata: Long, name: String, format: Int): Int
    fun mpv_request_log_messages(ctx: Pointer, minLevel: String): Int
    fun mpv_set_wakeup_callback(ctx: Pointer, callback: WindowsMpvWakeupCallback?, data: Pointer?)
    fun mpv_wait_event(ctx: Pointer, timeout: Double): Pointer?
    fun mpv_error_string(code: Int): String?
}

internal class JnaMpvEvent(pointer: Pointer) : Structure(pointer) {
    @JvmField
    var eventId: Int = 0

    @JvmField
    var error: Int = 0

    @JvmField
    var replyUserdata: Long = 0

    @JvmField
    var data: Pointer? = null

    override fun getFieldOrder(): List<String> = listOf("eventId", "error", "replyUserdata", "data")
}

internal class JnaMpvEventProperty(pointer: Pointer) : Structure(pointer) {
    @JvmField
    var name: Pointer? = null

    @JvmField
    var format: Int = 0

    @JvmField
    var data: Pointer? = null

    override fun getFieldOrder(): List<String> = listOf("name", "format", "data")
}

internal class JnaMpvEventEndFile(pointer: Pointer) : Structure(pointer) {
    @JvmField
    var reason: Int = 0

    @JvmField
    var error: Int = 0

    @JvmField
    var playlistEntryId: Long = 0

    @JvmField
    var playlistInsertId: Long = 0

    @JvmField
    var playlistInsertNumEntries: Int = 0

    override fun getFieldOrder(): List<String> = listOf(
        "reason",
        "error",
        "playlistEntryId",
        "playlistInsertId",
        "playlistInsertNumEntries",
    )
}

internal class JnaMpvEventLogMessage(pointer: Pointer) : Structure(pointer) {
    @JvmField
    var prefix: Pointer? = null

    @JvmField
    var level: Pointer? = null

    @JvmField
    var text: Pointer? = null

    @JvmField
    var logLevel: Int = 0

    override fun getFieldOrder(): List<String> = listOf("prefix", "level", "text", "logLevel")
}

private fun List<String>.toNullTerminatedArray(): Array<String?> =
    arrayOfNulls<String>(size + 1).also { args ->
        forEachIndexed { index, value -> args[index] = value }
    }

internal object WindowsMpvConstants {
    const val FormatNone = 0
    const val FormatString = 1
    const val FormatFlag = 3
    const val FormatInt64 = 4
    const val FormatDouble = 5

    const val EventNone = 0
    const val EventShutdown = 1
    const val EventLogMessage = 2
    const val EventCommandReply = 5
    const val EventStartFile = 6
    const val EventEndFile = 7
    const val EventFileLoaded = 8
    const val EventVideoReconfig = 17
    const val EventSeek = 20
    const val EventPlaybackRestart = 21
    const val EventPropertyChange = 22
    const val EventQueueOverflow = 24

    const val EndFileReasonEof = 0
    const val EndFileReasonStop = 2
    const val EndFileReasonQuit = 3
    const val EndFileReasonError = 4
}
