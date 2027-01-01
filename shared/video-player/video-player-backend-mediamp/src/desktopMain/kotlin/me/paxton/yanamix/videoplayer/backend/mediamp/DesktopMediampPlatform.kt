package me.paxton.yanamix.videoplayer.backend.mediamp

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.DurationUnit
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerCacheStorage
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.PlayerVolumeDefaultPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMaxPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMinPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.MpvOption
import me.paxton.yanamix.videoplayer.api.extractMpvOptionsForBackend
import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger
import me.paxton.yanamix.videoplayer.api.diagnostics.warn
import org.koin.core.scope.Scope
import org.openani.mediamp.mpv.MPVHandle
import org.openani.mediamp.mpv.MPVLog
import org.openani.mediamp.mpv.MpvMediampPlayer

internal actual fun Scope.platformMediampFactory(
    onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)?,
): MediaPlayerFactory = mediampMediaPlayerFactory(
    diagnosticLogger = getOrNull<PlayerDiagnosticLogger>() ?: PlayerDiagnosticLogger.Noop,
    onBackgroundFailure = onBackgroundFailure,
)

/** Desktop-only engine and cache options are sampled on entry to the player route. */
fun mediampMediaPlayerFactory(
    cacheSettings: PlayerCacheSettings? = null,
    engineSettings: PlayerEngineSettings = PlayerEngineSettings(),
    engineSettingsFlow: Flow<PlayerEngineSettings> = kotlinx.coroutines.flow.emptyFlow(),
    logSink: MpvLogSink = MpvLogSink.Noop,
    initialVolumeState: PlayerVolumeState? = null,
    diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
    onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)? = null,
    logRedactor: (String) -> String = ::redactMpvDiagnosticLine,
): MediaPlayerFactory = mediampMediaPlayerFactoryForOs(
    osName = System.getProperty("os.name").orEmpty(),
    cacheSettings = cacheSettings,
    engineSettings = engineSettings,
    engineSettingsFlow = engineSettingsFlow,
    logSink = logSink,
    initialVolumeState = initialVolumeState,
    diagnosticLogger = diagnosticLogger,
    onBackgroundFailure = onBackgroundFailure,
    logRedactor = logRedactor,
)

internal fun mediampMediaPlayerFactoryForOs(
    osName: String,
    cacheSettings: PlayerCacheSettings? = null,
    engineSettings: PlayerEngineSettings = PlayerEngineSettings(),
    engineSettingsFlow: Flow<PlayerEngineSettings> = kotlinx.coroutines.flow.emptyFlow(),
    logSink: MpvLogSink = MpvLogSink.Noop,
    initialVolumeState: PlayerVolumeState? = null,
    diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
    findLinuxLibmpv: () -> File? = ::findSystemLibmpv,
    onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)? = null,
    logRedactor: (String) -> String = ::redactMpvDiagnosticLine,
): MediaPlayerFactory {
    val normalizedOs = osName.lowercase()
    val resolvedCacheSettings = cacheSettings ?: desktopDefaultCacheSettings()
    return when {
        "windows" in normalizedOs -> WindowsMediampMediaPlayerFactory(
            cacheSettings = resolvedCacheSettings,
            engineSettings = engineSettings,
            engineSettingsFlow = engineSettingsFlow,
            logSink = logSink,
            initialVolumeState = initialVolumeState,
            diagnosticLogger = diagnosticLogger,
            onBackgroundFailure = onBackgroundFailure,
            logRedactor = logRedactor,
        )
        "linux" in normalizedOs -> {
            val systemLibmpv = findLinuxLibmpv()
            if (systemLibmpv != null) {
                LinuxMediampMediaPlayerFactory(
                    libmpvFile = systemLibmpv,
                    cacheSettings = resolvedCacheSettings,
                    engineSettings = engineSettings,
                    engineSettingsFlow = engineSettingsFlow,
                    logSink = logSink,
                    initialVolumeState = initialVolumeState,
                    diagnosticLogger = diagnosticLogger,
                    onBackgroundFailure = onBackgroundFailure,
                    logRedactor = logRedactor,
                )
            } else {
                UnavailableMediampMediaPlayerFactory(
                    reason = "System libmpv (libmpv.so.2 or libmpv.so) was not found. " +
                        "Install libmpv on your system (e.g., `sudo apt install libmpv2` on Debian/Ubuntu, " +
                        "`sudo dnf install mpv-libs` on Fedora, or `sudo pacman -S mpv` on Arch Linux) " +
                        "to enable Linux video playback.",
                )
            }
        }
        else -> UnavailableMediampMediaPlayerFactory(
            reason = "MediaMP desktop backend is wired for Windows and Linux only (os.name=$osName).",
        )
    }
}

internal val LINUX_LIBMPV_SONAMES: List<String> = listOf("libmpv.so.2", "libmpv.so")

internal val LINUX_DEFAULT_LIB_DIRS: List<String> = listOf(
    "/usr/lib/x86_64-linux-gnu",
    "/usr/lib/aarch64-linux-gnu",
    "/usr/lib64",
    "/usr/lib",
    "/usr/local/lib",
    "/lib/x86_64-linux-gnu",
    "/lib/aarch64-linux-gnu",
    "/lib64",
    "/lib",
)

internal fun findSystemLibmpv(
    ldLibraryPath: String? = System.getenv("LD_LIBRARY_PATH"),
    searchDirectories: List<File> = defaultLinuxLibrarySearchDirectories(ldLibraryPath),
    ldconfigOutputProvider: () -> String? = ::readLdconfigCache,
): File? {
    for (soname in LINUX_LIBMPV_SONAMES) {
        for (dir in searchDirectories) {
            val candidate = File(dir, soname)
            if (candidate.isFile && candidate.canRead()) {
                return candidate
            }
        }
    }
    return parseLibmpvFromLdconfig(ldconfigOutputProvider())
}

internal fun defaultLinuxLibrarySearchDirectories(ldLibraryPath: String?): List<File> {
    val paths = LinkedHashSet<String>()
    ldLibraryPath
        ?.split(File.pathSeparatorChar)
        ?.map(String::trim)
        ?.filter(String::isNotEmpty)
        ?.forEach { paths += it }
    paths.addAll(LINUX_DEFAULT_LIB_DIRS)
    return paths.map(::File)
}

internal fun parseLibmpvFromLdconfig(
    ldconfigOutput: String?,
    fileExists: (File) -> Boolean = { it.isFile && it.canRead() },
): File? {
    if (ldconfigOutput.isNullOrBlank()) return null
    val candidatesBySoname = linkedMapOf<String, MutableList<File>>()
    LINUX_LIBMPV_SONAMES.forEach { candidatesBySoname[it] = mutableListOf() }
    ldconfigOutput.lineSequence().forEach { rawLine ->
        val line = rawLine.trim()
        val arrowIndex = line.indexOf("=>")
        if (arrowIndex <= 0) return@forEach
        val soname = line.substringBefore(' ').trim()
        val bucket = candidatesBySoname[soname] ?: return@forEach
        val resolvedPath = line.substring(arrowIndex + 2).trim()
        if (resolvedPath.isNotEmpty()) {
            bucket += File(resolvedPath)
        }
    }
    for (soname in LINUX_LIBMPV_SONAMES) {
        val match = candidatesBySoname[soname].orEmpty().firstOrNull(fileExists)
        if (match != null) return match
    }
    return null
}

private fun readLdconfigCache(): String? = runCatching {
    val process = ProcessBuilder("ldconfig", "-p")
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

/**
 * @param mainDispatcher MediaMP 状态机的确认线程（v2 起命令必须在其线程上调用）。生产默认
 * [Dispatchers.Main]（桌面 JVM 为 Swing EDT，与 MediaMP 上游默认一致；应用存活期间 Compose 窗口
 * 常驻，EDT 身份稳定）。无窗口的测试环境必须显式传入独占单线程调度器：AWT 在无可显示窗口且事件
 * 队列空闲时会终止 EventDispatchThread 并在下次派发时新建一个，线程身份随之改变，MediaMP 的
 * 线程校验会失败。MediaMP 明确支持该构造参数覆盖（spec §4「Constructor-overridable（headless/tests）」）。
 */
internal class WindowsMediampMediaPlayerFactory(
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val cacheSettings: PlayerCacheSettings = desktopDefaultCacheSettings(),
    private val engineSettings: PlayerEngineSettings = PlayerEngineSettings(),
    private val engineSettingsFlow: Flow<PlayerEngineSettings> = kotlinx.coroutines.flow.emptyFlow(),
    private val logSink: MpvLogSink = MpvLogSink.Noop,
    internal val initialVolumeState: PlayerVolumeState? = null,
    private val diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
    private val onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)? = null,
    private val logRedactor: (String) -> String = ::redactMpvDiagnosticLine,
) : MediaPlayerFactory {
    override val capabilities = mediampWindowsCapabilities()

    override suspend fun createPlayer(): MediaPlayer = createDesktopMediampPlayer(
        capabilities = capabilities,
        mainDispatcher = mainDispatcher,
        cacheSettings = cacheSettings,
        engineSettings = engineSettings,
        engineSettingsFlow = engineSettingsFlow,
        logSink = logSink,
        initialVolumeState = initialVolumeState,
        diagnosticLogger = diagnosticLogger,
        onBackgroundFailure = onBackgroundFailure,
        logRedactor = logRedactor,
    )
}

/**
 * Linux MediaMP 工厂：使用系统已安装的 `libmpv.so.2` / `libmpv.so`，不捆绑 GPL-3.0 的聚合
 * `mediamp-mpv-runtime` 制品。
 */
internal class LinuxMediampMediaPlayerFactory(
    internal val libmpvFile: File,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val cacheSettings: PlayerCacheSettings = desktopDefaultCacheSettings(),
    private val engineSettings: PlayerEngineSettings = PlayerEngineSettings(),
    private val engineSettingsFlow: Flow<PlayerEngineSettings> = kotlinx.coroutines.flow.emptyFlow(),
    private val logSink: MpvLogSink = MpvLogSink.Noop,
    internal val initialVolumeState: PlayerVolumeState? = null,
    private val diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
    private val prepareSystemLibmpv: (File) -> Unit = ::loadLinuxSystemLibmpv,
    private val onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)? = null,
    private val logRedactor: (String) -> String = ::redactMpvDiagnosticLine,
) : MediaPlayerFactory {
    override val capabilities = mediampLinuxCapabilities()

    override suspend fun createPlayer(): MediaPlayer = createDesktopMediampPlayer(
        capabilities = capabilities,
        mainDispatcher = mainDispatcher,
        cacheSettings = cacheSettings,
        engineSettings = engineSettings,
        engineSettingsFlow = engineSettingsFlow,
        logSink = logSink,
        initialVolumeState = initialVolumeState,
        diagnosticLogger = diagnosticLogger,
        beforeCreateNativePlayer = { prepareSystemLibmpv(libmpvFile) },
        onBackgroundFailure = onBackgroundFailure,
        logRedactor = logRedactor,
    )
}

private fun loadLinuxSystemLibmpv(libmpvFile: File) {
    val parentDir = libmpvFile.parentFile?.absolutePath
    if (!parentDir.isNullOrBlank()) {
        // 指向系统 libmpv 所在目录且不从 classpath 解包，避免查找未捆绑的 GPL-3.0 runtime manifest。
        MPVHandle.setRuntimeLibraryDirectory(parentDir, false)
    }
    System.load(libmpvFile.absolutePath)
}

private suspend fun createDesktopMediampPlayer(
    capabilities: PlayerCapabilities,
    mainDispatcher: CoroutineDispatcher,
    cacheSettings: PlayerCacheSettings,
    engineSettings: PlayerEngineSettings,
    engineSettingsFlow: Flow<PlayerEngineSettings>,
    logSink: MpvLogSink,
    initialVolumeState: PlayerVolumeState? = null,
    diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
    beforeCreateNativePlayer: () -> Unit = {},
    onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)? = null,
    logRedactor: (String) -> String = ::redactMpvDiagnosticLine,
): MediaPlayer {
    installMediampLogBridge(logSink, logRedactor)
    val customOptions = extractMpvOptionsForBackend(engineSettings.mpvOptionsText)
    val effectiveInitialVolumeState = resolvedInitialVolumeState(initialVolumeState, customOptions)
    // MpvMediampPlayer 构造会加载 native runtime（Windows 零配置从 classpath 解包 DLL；Linux 走系统
    // libmpv）并执行 mpv_create/initialize，属阻塞型初始化工作，切到 IO 线程避免卡住 Compose 主线程。
    val mediampPlayer = withContext(Dispatchers.IO) {
        beforeCreateNativePlayer()
        // hook 内只记录必需配置的 false 返回，不直接抛出：false 不会中止构造，需等构造返回、
        // 拿到 player 引用后再 close 并报错（见下方 requiredFailure 分支）。
        // 若 hook 自身抛 Throwable，则由上游 JvmMpvMediampPlayer 构造的 try/catch 关闭该实例句柄
        // 后原样重抛（已核 0.5.1 发布实现）；本处不承诺 factory 取消或其它清理失败路径同样零泄漏。
        var requiredFailure: String? = null
        // context 参数仅 Android 使用（native 层只对其做 global ref），桌面端传占位对象。
        val player = MpvMediampPlayer(
            context = Any(),
            parentCoroutineContext = EmptyCoroutineContext,
            mainDispatcher = mainDispatcher,
            // 上游在自身默认 options 之后、mpv_initialize 之前调用本 hook，这是写入初始化专用
            // 选项的唯一时机：这类选项（例如 config-dir 决定去哪个目录读配置文件）只在
            // initialize 阶段生效，构造后再写为时已晚——本轮实测运行期写 config/config-dir 会被
            // mpv 接受并如实回读，但配置文件不会再被加载。
            configureOptions = { handle ->
                mediampRequiredColorOptions().forEach { (name, value) ->
                    if (!handle.option(name, value) && requiredFailure == null) {
                        requiredFailure = "MediaMP runtime rejected $name=$value."
                    }
                }
                // MediaMP 其余 PGS profile 已与已验证的 Windows mpv 路径一致，只有
                // blend-subtitles 默认为 no；video 会在视频坐标/色彩路径中合成图形字幕。
                if (!handle.option("blend-subtitles", "video") && requiredFailure == null) {
                    requiredFailure = "MediaMP runtime rejected blend-subtitles=video."
                }
                applyCacheSettings(handle, cacheSettings, handle::option, diagnosticLogger, logRedactor)
                applyNetworkSettings(handle, diagnosticLogger = diagnosticLogger, writeOption = handle::option)
                // 持久化音量与静音：仅在用户自定义 mpv 参数未显式设置 volume/mute 时应用。
                applyInitialVolumeOptions(handle, initialVolumeState, customOptions, diagnosticLogger)
                // 用户有效项最后写入，覆盖上游默认与上面的项目必需项（含重复键原顺序）。
                applyCustomMpvOptions(handle, customOptions, diagnosticLogger, logRedactor)
            },
        )
        requiredFailure?.let { message ->
            player.close()
            error(message)
        }
        // 上游在 initialize 之后又固定写了四个键，会覆盖 hook 内已生效的用户值；
        // 按用户原顺序只重放这四个（见 [mediampPostInitializeOverrideKeys]）。
        applyCustomMpvOptions(
            player.impl as MPVHandle,
            mpvOptionsReappliedAfterInitialize(customOptions),
            diagnosticLogger,
            logRedactor,
        )
        player
    }
    return DesktopMediampMediaPlayer(
        mediamp = mediampPlayer,
        capabilities = capabilities,
        enhancementMode = engineSettings.videoEnhancementMode,
        enhancementSettings = engineSettingsFlow,
        // 上限判定只在磁盘模式下存在；内存模式传 null 即整条判定短路。
        diskCacheFileSizeLimitBytes =
            (cacheSettings.storage as? PlayerCacheStorage.TempFile)?.fileSizeLimitBytes,
        diskCacheDir = cacheSettings.diskCacheDir,
        logSink = logSink,
        initialVolumeState = effectiveInitialVolumeState,
        diagnosticLogger = diagnosticLogger,
        onBackgroundFailure = onBackgroundFailure,
    )
}

internal fun applyCustomMpvOptions(
    handle: MPVHandle,
    options: List<MpvOption>,
    diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
    logRedactor: (String) -> String = ::redactMpvDiagnosticLine,
) {
    options.forEach { option ->
        if (!handle.option(option.name, option.value)) {
            val formatted = formatCustomMpvOptionForLog(option, logRedactor)
            diagnosticLogger.warn(
                tag = "DesktopMediamp",
                message = "mpv rejected custom option $formatted; the option may require initialization-time configuration",
            )
        }
    }
}

private const val MPV_REDACTED = "[REDACTED]"

private val SENSITIVE_MPV_OPTION_NAMES = setOf(
    "http-header-fields",
    "http-proxy",
    "cookies-file",
    "tls-key-file",
    "ytdl-raw-options",
    "referrer",
)

private val SENSITIVE_MPV_OPTION_TOKENS = listOf(
    "header",
    "proxy",
    "cookie",
    "token",
    "secret",
    "password",
    "passwd",
    "auth",
    "credential",
)

private val MPV_OPTION_LIST_MODIFIER_SUFFIXES = listOf(
    "-append",
    "-pre",
    "-add",
    "-set",
    "-del",
    "-remove",
    "-toggle",
    "-clr",
)

internal fun isSensitiveMpvOptionName(name: String): Boolean {
    var normalized = name.trim().lowercase().removePrefix("--")
    for (suffix in MPV_OPTION_LIST_MODIFIER_SUFFIXES) {
        if (normalized.endsWith(suffix)) {
            normalized = normalized.removeSuffix(suffix)
            break
        }
    }
    if (normalized in SENSITIVE_MPV_OPTION_NAMES) return true
    return SENSITIVE_MPV_OPTION_TOKENS.any { token -> token in normalized }
}

internal fun formatCustomMpvOptionForLog(
    option: MpvOption,
    logRedactor: (String) -> String = ::redactMpvDiagnosticLine,
): String {
    val safeValue = if (isSensitiveMpvOptionName(option.name)) {
        MPV_REDACTED
    } else {
        logRedactor(option.value)
    }
    return "${option.name}=$safeValue"
}

private val MPV_URL_USERINFO_REGEX = Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)([^\s/@"'<>?#]+)@""")
private val MPV_SENSITIVE_QUERY_PARAM_REGEX = Regex(
    """(?i)([?&](?:api[_-]?key|x[-_]emby[-_]token|access[_-]?token|refresh[_-]?token|token|auth|x[-_]amz[-_]signature|x[-_]amz[-_]credential|x[-_]amz[-_]security[-_]token|x[-_]goog[-_]signature|x[-_]goog[-_]credential|signature|sig|sign|policy|key[-_]pair[-_]id|secret|password|passwd|pw|client[_-]?secret|x[-_]signature|x[-_]appid|x[-_]api[-_]key|session[_-]?token)=)([^&\s"'<>#]+)""",
)
private val MPV_MULTI_TOKEN_HEADER_REGEX = Regex(
    """(?im)(\b(?:proxy[-_]|x[-_]emby[-_])?authorization["']?\s*[:=]\s*|\b(?:set[-_])?cookie["']?\s*[:=]\s*)("[^"]*"|'[^']*'|[^\r\n<}\])]+)""",
)
private val MPV_AUTH_SCHEME_REGEX = Regex("""(?i)\b(Bearer|Basic|Digest)\s+([^\s,;'"&<>}\])]+)""")
private val MPV_CREDENTIAL_PAIR_REGEX = Regex(
    """(?i)(\b(?:x[-_]emby[-_]token|x[-_]signature|x[-_]appid|x[-_]api[-_]key|access[-_]?token|refresh[-_]?token|api[-_]?key|client[-_]?secret|app[-_]?secret|app[-_]?id|session[-_]?token|token|password|passwd|pw|secret|signature|sign)["']?\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s&,;'"<>}\])]+)""",
)
private val MPV_WINDOWS_HOME_REGEX = Regex("""(?i)\b([A-Za-z]:[\\/]+Users[\\/]+)([^\\/\s"'<>|,;)\]}]+)""")
private val MPV_LINUX_HOME_REGEX = Regex("""(?<![A-Za-z0-9_.:/-])(/home/)([^/\s"'<>|,;)\]}]+)""")
private val MPV_MACOS_HOME_REGEX = Regex(
    """(?<![A-Za-z0-9_.:/-])(?<!\b(?:GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\s)(/Users/)([^/\s"'<>|,;)\]}]+)""",
)

internal fun redactMpvDiagnosticLine(input: String): String {
    if (input.isEmpty()) return input
    var result = MPV_URL_USERINFO_REGEX.replace(input) { "${it.groupValues[1]}$MPV_REDACTED@" }
    result = MPV_SENSITIVE_QUERY_PARAM_REGEX.replace(result) { "${it.groupValues[1]}$MPV_REDACTED" }
    result = MPV_MULTI_TOKEN_HEADER_REGEX.replace(result) { "${it.groupValues[1]}$MPV_REDACTED" }
    result = MPV_AUTH_SCHEME_REGEX.replace(result) { "${it.groupValues[1]} $MPV_REDACTED" }
    result = MPV_CREDENTIAL_PAIR_REGEX.replace(result) { "${it.groupValues[1]}$MPV_REDACTED" }
    result = MPV_WINDOWS_HOME_REGEX.replace(result) { "${it.groupValues[1]}$MPV_REDACTED" }
    result = MPV_LINUX_HOME_REGEX.replace(result) { "${it.groupValues[1]}$MPV_REDACTED" }
    result = MPV_MACOS_HOME_REGEX.replace(result) { "${it.groupValues[1]}$MPV_REDACTED" }
    return result
}

/**
 * 计算创建播放器时应写入的初始音量/静音 mpv 选项。
 *
 * 若用户在自定义 `mpvOptionsText` 中已显式设置 `volume` 或 `mute`，则跳过对应持久化项，
 * 保留用户的自定义 mpv 覆盖。
 */
internal fun initialVolumeMpvOptions(
    initialVolumeState: PlayerVolumeState?,
    customOptions: List<MpvOption>,
): List<MpvOption> {
    if (initialVolumeState == null) return emptyList()
    val customKeys = customOptions.mapTo(HashSet()) { it.name }
    return buildList {
        if ("volume" !in customKeys) {
            val clamped = initialVolumeState.volumePercent.coerceIn(PlayerVolumeMinPercent, PlayerVolumeMaxPercent)
            add(MpvOption("volume", clamped.toString()))
        }
        if ("mute" !in customKeys) {
            add(MpvOption("mute", if (initialVolumeState.isMuted) "yes" else "no"))
        }
    }
}

internal fun applyInitialVolumeOptions(
    handle: MPVHandle,
    initialVolumeState: PlayerVolumeState?,
    customOptions: List<MpvOption>,
    diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
) {
    initialVolumeMpvOptions(initialVolumeState, customOptions).forEach { option ->
        if (!handle.option(option.name, option.value)) {
            diagnosticLogger.warn(
                tag = "DesktopMediamp",
                message = "mpv rejected initial audio option ${option.name}=${option.value}",
            )
        }
    }
}

/**
 * 解析播放器创建时的有效初始音量与静音状态：以持久化值为基础，若自定义 `mpvOptionsText`
 * 覆盖了 `volume` 或 `mute` 则采用最后一条有效自定义值，避免在构造期读取 native handle 属性。
 */
internal fun resolvedInitialVolumeState(
    initialVolumeState: PlayerVolumeState?,
    customOptions: List<MpvOption>,
): PlayerVolumeState {
    var volume = (initialVolumeState?.volumePercent ?: PlayerVolumeDefaultPercent)
        .coerceIn(PlayerVolumeMinPercent, PlayerVolumeMaxPercent)
    var muted = initialVolumeState?.isMuted ?: false
    customOptions.forEach { option ->
        when (option.name) {
            "volume" -> option.value.trim().toDoubleOrNull()?.let { parsed ->
                volume = kotlin.math.round(parsed).toInt()
                    .coerceIn(PlayerVolumeMinPercent, PlayerVolumeMaxPercent)
            }
            "mute" -> when (option.value.trim().lowercase()) {
                "yes", "true", "1" -> muted = true
                "no", "false", "0" -> muted = false
            }
        }
    }
    return PlayerVolumeState(volumePercent = volume, isMuted = muted)
}

/**
 * 上游 `JvmMpvMediampPlayer.configureNativeHandle` 在 `mpv_initialize()` **之后**固定写这四个键
 * （`save-position-on-quit=no`、`force-window=no`、`idle=yes`、`keep-open=always`）。
 *
 * 项目把用户选项移到 initialize 之前的 hook 后，这四个键的用户值会被上述写入覆盖，因此构造返回后
 * 必须按用户原顺序重放它们。**只重放这四个**：其余用户键在 hook 内已经生效，也避免对 list/append
 * 类选项重复追加。
 */
internal val mediampPostInitializeOverrideKeys: Set<String> = setOf(
    "save-position-on-quit",
    "force-window",
    "idle",
    "keep-open",
)

/**
 * 从用户有效项中挑出 [mediampPostInitializeOverrideKeys]，保持原声明顺序与重复项
 * （末次写入在 mpv 侧生效）。
 */
internal fun mpvOptionsReappliedAfterInitialize(options: List<MpvOption>): List<MpvOption> =
    options.filter { it.name in mediampPostInitializeOverrideKeys }

internal fun mediampRequiredColorOptions(): List<Pair<String, String>> = listOf(
    "gpu-dumb-mode" to "no",
)

/**
 * 桌面端缓存配置的默认值。仅在未经装配层下发设置时使用（测试、直接构造工厂）。
 *
 * 为何要显式声明而不是沿用 MediaMP 内置值：MediaMP 对所有平台统一把前后向 demuxer 缓存压到
 * 64 MiB，其源码注释写明动机是「defaults are too high for mobile devices」——该取舍面向移动端
 * 内存约束。这里与「设置 → 播放器 → 播放缓存」的平台默认档位保持同一口径。
 */
internal fun desktopDefaultCacheSettings(): PlayerCacheSettings = PlayerCacheSettings(
    forwardDuration = 2.minutes,
    storage = PlayerCacheStorage.Memory(
        forwardCapacityBytes = 128L * 1024 * 1024,
        backwardCapacityBytes = 64L * 1024 * 1024,
    ),
    diskCacheDir = null,
)

/**
 * `cache-on-disk=yes` 时 `demuxer-max-bytes` / `demuxer-max-back-bytes` 的内部取值。
 *
 * **该模式下这两个参数主要限制 packet metadata，不能解释为磁盘媒体 payload 的容量上限**
 * （mpv 文档：packet data 写入临时文件、metadata 仍在内存）。因此它们不取用户设置的媒体容量档位
 * ——那个数字在此模式下并不表示用户以为的含义，见 [PlayerCacheStorage]。
 *
 * 取值依据：metadata 的体量远小于 payload（每个 packet 只是索引与时间戳等），故给一个宽松到
 * 不会成为瓶颈、又不至于无界增长的保守常量即可。这里沿用内存模式的同一数量级
 * （前向 128 MiB / 后向 64 MiB），理由是它已被本项目实测验证过不影响正常播放，无需另造一套
 * 数量级。**不做动态计算**：metadata 体量与片源码率、packet 密度相关，按当前证据无法可靠估算，
 * 拍一个公式属无依据的自造抽象。
 *
 * 若未来观察到 `packet queue overflow` 告警（mpv 在 metadata 触顶时会记录），再据实调高。
 */
private const val DISK_MODE_FORWARD_METADATA_BYTES = 128L * 1024 * 1024
private const val DISK_MODE_BACKWARD_METADATA_BYTES = 64L * 1024 * 1024

/**
 * 把缓存配置写进 mpv。应用侧不做任何折算、淘汰或容量判定——区间的创建 / 合并 / 淘汰全部交给 mpv。
 *
 * ## 内存模式（`storage = Memory`）
 *
 * | 设置项 | mpv 属性 |
 * |---|---|
 * | 前向预读时长 | `cache-secs` |
 * | 前向缓存容量上限 | `demuxer-max-bytes` |
 * | 回退缓存容量 | `demuxer-max-back-bytes` |
 *
 * `demuxer-max-bytes` 是**前向**预读的容量上限，与 `cache-secs` 并列约束、取先触达者
 * （mpv 文档：demuxer「stop reading additional packets as soon as one of the limits is
 * reached」）。它不是"整个 packet cache 的总预算"，也不按码率折算以保证缓存满指定时长。
 *
 * ## 磁盘模式（`storage = TempFile`）
 *
 * 只有 `cache-secs` 仍来自用户设置。写 `cache-on-disk=yes` 后 packet payload 落临时文件，
 * **`demuxer-max-bytes` / `demuxer-max-back-bytes` 主要限制 packet metadata，不能解释为磁盘
 * 媒体 payload 的容量上限**，故改用内部常量（见 [DISK_MODE_FORWARD_METADATA_BYTES]）而非用户
 * 设置的媒体容量档位。
 *
 * 临时文件本身的体量由**运行期**判定控制（用户设的「临时文件缓存上限」+ 最低剩余磁盘空间保护），
 * 不是初始化选项——mpv 没有该能力。见 `DesktopMediampMediaPlayer.enforceDiskCacheCutoff`
 * 与 `DiskCacheCutoff`。此处仍不实现任何缓存**淘汰**算法。
 *
 * ## 两种模式共同
 *
 * `demuxer-donate-buffer=no`：该选项默认 `yes`，此时后向可借用前向暂时空闲的预算（mpv 文档：
 * 「the back buffer may use memory up to the **sum** of the forward and back buffer options」），
 * 用户设定的"回退缓存 64 MB"实际会占到 64 + 128 MB，两个设置项互相串味。置 `no` 后严格独立。
 *
 * `demuxer-cache-dir` 按需下发：**这是项目选择而非 mpv 的必填项**（mpv 文档标注为 Optional，
 * 留空时它自行选择系统临时目录）。显式给目录是为了统一管理临时文件位置、便于排查。
 *
 * @param writeOption 写入单个属性的入口。默认 [MPVHandle.setPropertyString]（运行期属性写入）；
 * 工厂在上游 `configureOptions` hook 内改传 [MPVHandle.option]，使同一组配置在 `mpv_initialize`
 * 之前以选项形式生效。只替换写入入口，配置计算、常量、目录与告警语义不变。
 */
internal fun applyCacheSettings(
    handle: MPVHandle,
    settings: PlayerCacheSettings,
    writeOption: (String, String) -> Boolean = handle::setPropertyString,
    diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
    logRedactor: (String) -> String = ::redactMpvDiagnosticLine,
) {
    // 写失败不阻断播放（只是回退体验退回上游默认），但显式记录，不静默吞掉。
    val properties = buildList {
        add("cache-secs" to settings.forwardDuration.toDouble(DurationUnit.SECONDS).toString())
        when (val storage = settings.storage) {
            is PlayerCacheStorage.Memory -> {
                add("demuxer-max-bytes" to storage.forwardCapacityBytes.toString())
                add("demuxer-max-back-bytes" to storage.backwardCapacityBytes.toString())
            }
            is PlayerCacheStorage.TempFile -> {
                // cache-on-disk=yes 时，这两个参数主要限制 packet metadata，
                // 不能解释为磁盘媒体 payload 的容量上限。故用内部常量，不取用户的媒体容量档位。
                // 临时文件本身的体量由运行期 DiskCacheCutoff 判定控制（mpv 无对应选项）。
                add("demuxer-max-bytes" to DISK_MODE_FORWARD_METADATA_BYTES.toString())
                add("demuxer-max-back-bytes" to DISK_MODE_BACKWARD_METADATA_BYTES.toString())
                settings.diskCacheDir?.let { add("demuxer-cache-dir" to it) }
                add("cache-on-disk" to "yes")
            }
        }
        add("demuxer-donate-buffer" to "no")
    }
    properties.forEach { (name, value) ->
        if (!writeOption(name, value)) {
            diagnosticLogger.warn(
                tag = "DesktopMediamp",
                message = "mpv rejected $name=${logRedactor(value)}; cache behaviour falls back to upstream defaults",
            )
        }
    }
}

/**
 * 桌面端 mpv 默认网络超时与 HTTP 自动重连选项。
 *
 * - `network-timeout=15`：为底层网络读写设置 15 秒超时，避免卡死或半开连接长期挂起；
 *   起播较慢的转码流或直播流仍可通过 `PlayerEngineSettings.mpvOptionsText` 调高或置 `0` 覆盖。
 * - `stream-lavf-o=reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5`：
 *   向 FFmpeg/libavformat HTTP 协议层启用常规流、不可 seek 流及网络错误时的自动重连，并将
 *   指数退避上限控制在 5 秒内，使瞬时断流能自动恢复；用户同样可在 `mpvOptionsText` 中以
 *   `stream-lavf-o` 覆盖或以 `stream-lavf-o-append` 扩展。
 */
internal fun mediampDefaultNetworkOptions(): List<Pair<String, String>> = listOf(
    "network-timeout" to "15",
    "stream-lavf-o" to "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5",
)

/**
 * 在 `mpv_initialize` 之前写入默认网络超时与重连选项，调用顺序位于 [applyCacheSettings] 之后、
 * [applyCustomMpvOptions] 之前，以便用户自定义选项覆盖或扩展默认值。
 *
 * 写失败不阻断播放（回退为上游默认行为），但显式通过 [diagnosticLogger] 记录告警。
 */
internal fun applyNetworkSettings(
    handle: MPVHandle,
    diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
    writeOption: (String, String) -> Boolean = handle::option,
) {
    applyNetworkSettings(diagnosticLogger = diagnosticLogger, writeOption = writeOption)
}

internal fun applyNetworkSettings(
    diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
    writeOption: (String, String) -> Boolean,
) {
    mediampDefaultNetworkOptions().forEach { (name, value) ->
        if (!writeOption(name, value)) {
            diagnosticLogger.warn(
                tag = "DesktopMediamp",
                message = "mpv rejected network option $name=$value; network behaviour falls back to upstream defaults",
            )
        }
    }
}

private val logBridgeInstalled = java.util.concurrent.atomic.AtomicBoolean(false)

/**
 * 当前的 mpv 日志采集去向。
 *
 * 用可重定向的引用而不是让 handler 闭包捕获 sink：`MPVLog` 的 handler 是**进程级单槽**且本桥只安装一次
 * （CAS 保护），若闭包捕获，则只有**第一个**被创建的工厂所带的 sink 永久生效，此后宿主换了 sink（或先用
 * 无 sink 的默认工厂创建过一次播放器）都会静默失效——典型的"看起来接上了、实际没数据"。
 */
private val activeLogSink = java.util.concurrent.atomic.AtomicReference(MpvLogSink.Noop)
private val activeLogRedactor = java.util.concurrent.atomic.AtomicReference<(String) -> String>(::redactMpvDiagnosticLine)

/**
 * 把 MediaMP 后端（mpv 本体 / JNI 层 / mediamp Kotlin 层）的日志送往应用内的 [MpvLogSink]
 * （驱动日志查看器的「mpv 日志」源），不再在 mpv 事件循环线程上同步写控制台，避免阻塞与重复输出。
 *
 * 仅安装一次（MPVLog 为全局单槽 handler），但采集去向可经 [activeLogSink] 重定向。
 *
 * ## 级别口径
 *
 * - **sink 收全部到达的级别**（含 `V`）：查看器自带等级筛选与环形缓冲，而 `V` 恰是排查解码/VO/demux 问题
 *   最有价值的一档；在采集端就丢掉它，等于让查看器永远看不到。MediaMP 的 native 层固定执行
 *   `mpv_request_log_messages(ctx, "terminal-default")` + `msg-level=all=v`，故实际到达的最细一档就是 `V`，
 *   `DEBUG`/`TRACE` 根本不会来——收全并不会引入无界的量级。
 *
 * ## 线程约束（必须遵守）
 *
 * 本回调运行在 **mpv 的事件循环线程**上，就在 `mpv_wait_event` 的同一轮迭代内（另有 Compose 绘制线程与
 * 渲染线程的少量调用点，故实现还必须线程安全）。阻塞它会停止排空 libmpv 的客户端事件队列，导致
 * `MPV_EVENT_QUEUE_OVERFLOW` 并**静默丢弃排队事件**——其中包括 MediaMP 状态机赖以工作的 property-change
 * 通知，表现为播放状态/进度失准。故此处只允许做廉价、非阻塞的动作；[MpvLogSink] 的契约与
 * `MpvLogStore` 的实现（单次无锁入队）正是为此而定。
 */
private fun installMediampLogBridge(
    logSink: MpvLogSink,
    logRedactor: (String) -> String = ::redactMpvDiagnosticLine,
) {
    activeLogSink.set(logSink)
    activeLogRedactor.set(logRedactor)
    if (!logBridgeInstalled.compareAndSet(false, true)) return
    MPVHandle.setLogHandler { message ->
        dispatchMediampLogMessage(
            level = message.level,
            prefix = message.prefix,
            line = message.line,
            instanceHandle = message.instanceHandle,
            logSink = activeLogSink.get(),
            logRedactor = activeLogRedactor.get(),
            traceEnabled = me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace.isEnabled,
            emitTrace = { prefix, level, line ->
                me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace.engineLog(
                    "mediamp", prefix, level, line,
                )
            },
        )
    }
}

internal fun dispatchMediampLogMessage(
    level: Int,
    prefix: String,
    line: String,
    instanceHandle: Long,
    logSink: MpvLogSink,
    logRedactor: (String) -> String,
    traceEnabled: Boolean,
    emitTrace: (prefix: String, level: String, line: String) -> Unit,
    emitStderr: ((String) -> Unit)? = null,
) {
    val logToStderr = emitStderr != null && level <= MPVLog.INFO
    val redactedLine = if (traceEnabled || logToStderr) {
        logRedactor(line)
    } else {
        null
    }
    if (traceEnabled) {
        emitTrace(prefix, level.toString(), redactedLine!!)
    }
    if (logToStderr) {
        val severity = when {
            level <= MPVLog.ERROR -> "error"
            level <= MPVLog.WARN -> "warn"
            else -> "info"
        }
        emitStderr.invoke("[Yanamix mediamp][$severity][$prefix] $redactedLine")
    }
    logSink.write(
        rawLevel = level,
        prefix = prefix,
        line = line,
        instanceHandle = instanceHandle,
    )
}
