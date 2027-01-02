package me.paxton.yanamix.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheStorageChoice
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogRedactor
import me.paxton.yanamix.platform.api.logging.reportUncaughtCoroutineFailure
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerCacheStorage
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMaxPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMinPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger
import me.paxton.yanamix.videoplayer.backend.mediamp.mediampMediaPlayerFactory
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * 桌面 MediaMP 工厂：每次 [createPlayer]（即每次进入播放页）读取当前缓存、引擎及桌面音频配置。
 * 构造期选项在下次创建播放器时生效，已有播放器保留自己的配置快照；引擎设置流仍交给
 * MediaMP 处理可运行期更新的增强设置。[capabilities] 始终来自同一桌面 MediaMP 平台工厂。
 */
class SettingsDrivenMediaPlayerFactory(
    private val cacheRepository: PlayerCacheSettingsRepository,
    private val engineSettingsRepository: PlayerEngineSettingsRepository,
    private val diskCacheDir: String,
    private val logSink: MpvLogSink,
    private val mediampFactoryFor: (PlayerCacheSettings, PlayerEngineSettings, Flow<PlayerEngineSettings>, MpvLogSink, PlayerVolumeState?) -> MediaPlayerFactory,
    private val interactionSettingsRepository: PlayerInteractionSettingsRepository? = null,
) : MediaPlayerFactory {
    override val capabilities: PlayerCapabilities
        // capabilities 与缓存配置无关（前者是编解码/事件能力），故这里用默认缓存设置构造即可。
        get() = factoryFor(defaultCacheSettings()).capabilities

    override suspend fun createPlayer(): MediaPlayer =
        factoryFor(
            cacheSettings = currentCacheSettings(),
            engineSettings = currentEngineSettings(),
            initialVolumeState = currentInitialVolumeState(),
        ).createPlayer()

    private suspend fun currentCacheSettings(): PlayerCacheSettings =
        cacheSettingsFrom(cacheRepository.getConfig())

    private suspend fun currentEngineSettings(): PlayerEngineSettings = engineSettingsRepository.getSettings()

    private suspend fun currentInitialVolumeState(): PlayerVolumeState? {
        val repository = interactionSettingsRepository ?: return null
        return try {
            val config = repository.getConfig()
            PlayerVolumeState(
                volumePercent = config.desktopVolumePercent.coerceIn(PlayerVolumeMinPercent, PlayerVolumeMaxPercent),
                isMuted = config.desktopMuted,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            null
        }
    }

    private fun defaultCacheSettings(): PlayerCacheSettings =
        cacheSettingsFrom(PlayerCacheOptions.Desktop.defaults)

    /**
     * 设置 → 后端契约的转换点，也是"容量档位只在内存模式下有意义"这条规则的收敛处：
     * 磁盘模式下两个容量档位不参与构造（[PlayerCacheStorage.TempFile] 根本没有这两个字段），
     * 由后端使用内部 metadata 预算常量。见 `PlayerCacheStorage` 的说明。
     */
    private fun cacheSettingsFrom(config: PlayerCacheConfig): PlayerCacheSettings = PlayerCacheSettings(
        forwardDuration = config.forwardDuration.duration,
        storage = when (config.storage) {
            PlayerCacheStorageChoice.Memory -> PlayerCacheStorage.Memory(
                forwardCapacityBytes = config.forwardCapacity.bytes,
                backwardCapacityBytes = config.backwardCapacity.bytes,
            )
            PlayerCacheStorageChoice.TempFile ->
                PlayerCacheStorage.TempFile(fileSizeLimitBytes = config.tempFileLimit.bytes)
        },
        // 显式给目录是项目选择（统一临时文件位置、便于排查），不是 mpv 的必填项。
        diskCacheDir = diskCacheDir,
    )

    private fun factoryFor(
        cacheSettings: PlayerCacheSettings,
        engineSettings: PlayerEngineSettings = PlayerEngineSettings(),
        initialVolumeState: PlayerVolumeState? = null,
    ): MediaPlayerFactory = mediampFactoryFor(
        cacheSettings,
        engineSettings,
        engineSettingsRepository.observeSettings(),
        logSink,
        initialVolumeState,
    )
}

internal fun settingsDrivenMediaPlayerModule(
    diskCacheDir: String,
    logSink: MpvLogSink,
    mediampFactoryFor: ((PlayerCacheSettings, PlayerEngineSettings, Flow<PlayerEngineSettings>, MpvLogSink, PlayerVolumeState?) -> MediaPlayerFactory)? = null,
): Module = module {
    single {
        val diagnosticLogger = getOrNull<PlayerDiagnosticLogger>()
            ?: getOrNull<AppLogger>()?.let(::appLoggerToPlayerDiagnosticLogger)
            ?: PlayerDiagnosticLogger.Noop
        val backgroundFailureHandler: (String, Throwable) -> Unit = { message, cause ->
            reportUncaughtCoroutineFailure(
                logger = getOrNull<AppLogger>(),
                crashReporter = getOrNull<CrashReporter>(),
                tag = "DesktopMediampMediaPlayer",
                source = "desktop_mediamp_background",
                message = message,
                cause = cause,
                domain = LogDomain.Playback,
            )
        }
        val resolvedFactoryFor = mediampFactoryFor ?: { cache, engine, flow, sink, volume ->
            mediampMediaPlayerFactory(
                cacheSettings = cache,
                engineSettings = engine,
                engineSettingsFlow = flow,
                logSink = sink,
                initialVolumeState = volume,
                diagnosticLogger = diagnosticLogger,
                onBackgroundFailure = backgroundFailureHandler,
                logRedactor = LogRedactor::redact,
            )
        }
        SettingsDrivenMediaPlayerFactory(
            cacheRepository = get<PlayerCacheSettingsRepository>(),
            engineSettingsRepository = get<PlayerEngineSettingsRepository>(),
            diskCacheDir = diskCacheDir,
            mediampFactoryFor = resolvedFactoryFor,
            logSink = logSink,
            interactionSettingsRepository = getOrNull<PlayerInteractionSettingsRepository>(),
        )
    } bind MediaPlayerFactory::class
}

internal fun appLoggerToPlayerDiagnosticLogger(appLogger: AppLogger): PlayerDiagnosticLogger =
    PlayerDiagnosticLogger { level, tag, message, cause ->
        val mappedLevel = when (level) {
            PlayerDiagnosticLogLevel.Debug -> LogLevel.Debug
            PlayerDiagnosticLogLevel.Info -> LogLevel.Info
            PlayerDiagnosticLogLevel.Warning -> LogLevel.Warning
            PlayerDiagnosticLogLevel.Error -> LogLevel.Error
        }
        appLogger.log(mappedLevel, tag, message, cause)
    }
