package me.paxton.yanamix.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.player.PlayerBackendChoice
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities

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
 */
class SettingsDrivenMediaPlayerFactory(
    private val repository: PlayerBackendSettingsRepository,
    private val mediampFactory: MediaPlayerFactory,
    private val mpvFactory: MediaPlayerFactory,
    private val overrideChoice: PlayerBackendChoice?,
    private val onBackendActivated: (PlayerBackendChoice) -> Unit,
    observeScope: CoroutineScope,
) : MediaPlayerFactory {
    @Volatile
    private var choiceForCapabilities: PlayerBackendChoice = overrideChoice ?: PlayerBackendChoice.Mediamp

    @Volatile
    private var playerCreated = false

    init {
        if (overrideChoice == null) {
            observeScope.launch {
                repository.observeBackend().collect { choice ->
                    // 见类注释：创建过播放器后 capabilities 固定跟随活跃后端，设置变更只影响下次创建。
                    if (!playerCreated) choiceForCapabilities = choice
                }
            }
        }
    }

    override val capabilities: PlayerCapabilities
        get() = factoryFor(choiceForCapabilities).capabilities

    override suspend fun createPlayer(): MediaPlayer {
        val choice = overrideChoice ?: repository.getBackend()
        playerCreated = true
        choiceForCapabilities = choice
        onBackendActivated(choice)
        return factoryFor(choice).createPlayer()
    }

    private fun factoryFor(choice: PlayerBackendChoice): MediaPlayerFactory = when (choice) {
        PlayerBackendChoice.Mediamp -> mediampFactory
        PlayerBackendChoice.Mpv -> mpvFactory
    }
}
