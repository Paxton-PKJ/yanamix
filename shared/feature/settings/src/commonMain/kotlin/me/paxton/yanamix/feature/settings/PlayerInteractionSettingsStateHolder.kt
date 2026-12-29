package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository

/**
 * 「交互与界面选项」子页状态持有者。镜像 [SettingsStateHolder] 的既有约定：
 * [MutableStateFlow] 为唯一真源，改动即乐观更新 + 异步持久化；init 载入已存配置。
 * 本配置的唯一写入方是本子页，播放器只读，故无需订阅外部写入。
 */
class PlayerInteractionSettingsStateHolder(
    private val repository: PlayerInteractionSettingsRepository,
    private val scope: CoroutineScope,
    private val writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    private val _config = MutableStateFlow(PlayerInteractionConfig())
    val config: StateFlow<PlayerInteractionConfig> = _config.asStateFlow()

    init {
        scope.launch { _config.value = repository.getConfig() }
    }

    /** 乐观更新内存态并异步持久化整份配置（与 SettingsStateHolder 的 read-modify-write 同构）。 */
    fun set(config: PlayerInteractionConfig) {
        _config.value = config
        scope.launchSettingsWrite(writeErrors, "PlayerInteractionSettingsStateHolder", "setConfig") {
            repository.setConfig(config)
        }
    }
}
