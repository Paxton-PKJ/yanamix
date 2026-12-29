package me.paxton.yanamix.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.data.player.PlayerBackendChoice
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheStorageChoice
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerCacheStorage
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.dsl.onClose

/**
 * 桌面播放器后端的运行期委托工厂：每次 [createPlayer]（即每次进入播放页）从
 * [PlayerBackendSettingsRepository] 读取用户在「设置 → 播放器」选择的后端并委托对应工厂。
 *
 * 生效语义：设置切换后**下次进入播放页生效**——播放器实例本就在进入播放页时创建
 * （PlayerRoute LaunchedEffect(Unit)），无需重启应用，也不热替换正在播放的实例。
 *
 * [capabilities]（Emby 协商 profile 的来源）的口径：
 * - 尚未创建过播放器：跟随持久化设置（经 observeBackend 持续同步，含启动首读）。
 * - 已创建过播放器：固定为**最近一次创建**所用后端，直到下次 createPlayer 重读设置。
 *   原因：换集走同一播放器实例的 prepare()+load()，协商 profile 必须与正在使用的后端一致
 *   （否则中途改设置会让换集按新后端能力协商、旧后端解码，如 eac3 direct play 无声）。
 *   代价是「播放过之后、再次进播放页之前」的详情页版本解析可能用到上一会话后端的 profile；
 *   权威协商始终发生在 createPlayer 之后的 prepare()，最终播放不受影响。
 *
 * [overrideChoice] 为 `-Dyanamix.player.backend` 调试逃生口：显式设置时优先于应用内设置。
 *
 * [mediampFactoryFor] 每次创建时按当前缓存设置构造 MediaMP 工厂：缓存容量在 mpv 实例创建时写入，
 * 因此与后端切换同为「下次进入播放页生效」。若在此处固定一个工厂实例，设置将永远停留在启动时的值。
 */
class SettingsDrivenMediaPlayerFactory(
    private val repository: PlayerBackendSettingsRepository,
    private val cacheRepository: PlayerCacheSettingsRepository,
    private val engineSettingsRepository: PlayerEngineSettingsRepository,
    private val diskCacheDir: String,
    private val mediampFactoryFor: (PlayerCacheSettings, PlayerEngineSettings, Flow<PlayerEngineSettings>) -> MediaPlayerFactory,
    private val mpvFactory: (PlayerEngineSettings) -> MediaPlayerFactory,
    private val overrideChoice: PlayerBackendChoice?,
    private val onBackendActivated: (PlayerBackendChoice) -> Unit,
    observeScope: CoroutineScope,
) : MediaPlayerFactory {
    private val observeScope = CoroutineScope(
        observeScope.coroutineContext + SupervisorJob(observeScope.coroutineContext[Job]),
    )

    fun close() = observeScope.cancel()

    @Volatile
    private var choiceForCapabilities: PlayerBackendChoice = overrideChoice ?: PlayerBackendChoice.Mediamp

    @Volatile
    private var playerCreated = false

    init {
        if (overrideChoice == null) {
            this.observeScope.launch {
                repository.observeBackend().collect { choice ->
                    // 见类注释：创建过播放器后 capabilities 固定跟随活跃后端，设置变更只影响下次创建。
                    if (!playerCreated) choiceForCapabilities = choice
                }
            }
        }
    }

    override val capabilities: PlayerCapabilities
        // capabilities 与缓存配置无关（前者是编解码/事件能力），故这里用默认缓存设置构造即可。
        get() = factoryFor(choiceForCapabilities, defaultCacheSettings()).capabilities

    override suspend fun createPlayer(): MediaPlayer {
        val choice = overrideChoice ?: repository.getBackend()
        playerCreated = true
        choiceForCapabilities = choice
        onBackendActivated(choice)
        return factoryFor(choice, currentCacheSettings(), currentEngineSettings()).createPlayer()
    }

    private suspend fun currentCacheSettings(): PlayerCacheSettings =
        cacheSettingsFrom(cacheRepository.getConfig())

    private suspend fun currentEngineSettings(): PlayerEngineSettings = engineSettingsRepository.getSettings()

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
        choice: PlayerBackendChoice,
        cacheSettings: PlayerCacheSettings,
        engineSettings: PlayerEngineSettings = PlayerEngineSettings(),
    ): MediaPlayerFactory = when (choice) {
        PlayerBackendChoice.Mediamp -> mediampFactoryFor(cacheSettings, engineSettings, engineSettingsRepository.observeSettings())
        // mpv（经典）后端与播放缓存设置脱钩，沿用其内置行为（ADR-0048 v2.0）。
        PlayerBackendChoice.Mpv -> mpvFactory(engineSettings)
    }
}

internal fun settingsDrivenMediaPlayerModule(
    diskCacheDir: String,
    mediampFactoryFor: (PlayerCacheSettings, PlayerEngineSettings, Flow<PlayerEngineSettings>) -> MediaPlayerFactory,
    mpvFactory: (PlayerEngineSettings) -> MediaPlayerFactory,
    overrideChoice: PlayerBackendChoice?,
    onBackendActivated: (PlayerBackendChoice) -> Unit,
    observeScope: CoroutineScope,
): Module = module {
    // The factory subscribes to observeBackend() from init so capabilities follow the persisted
    // choice before the first player is created. Keep that production subscription an eager root.
    single<MediaPlayerFactory>(createdAtStart = true) {
        SettingsDrivenMediaPlayerFactory(
            repository = get<PlayerBackendSettingsRepository>(),
            cacheRepository = get<PlayerCacheSettingsRepository>(),
            engineSettingsRepository = get<PlayerEngineSettingsRepository>(),
            diskCacheDir = diskCacheDir,
            mediampFactoryFor = mediampFactoryFor,
            mpvFactory = mpvFactory,
            overrideChoice = overrideChoice,
            onBackendActivated = onBackendActivated,
            observeScope = observeScope,
        )
    }.onClose { (it as? SettingsDrivenMediaPlayerFactory)?.close() } bind MediaPlayerFactory::class
}
