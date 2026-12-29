package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.player.PlayerBackendChoice
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository

/**
 * 「播放器」子页状态持有者。镜像 [PlayerInteractionSettingsStateHolder] 的既有约定：
 * [MutableStateFlow] 为唯一真源，改动即乐观更新 + 异步持久化；init 载入已存选择。
 * 本设置的唯一写入方是本子页；播放器装配层（委托工厂）在每次创建播放器时读取。
 */
class PlayerBackendSettingsStateHolder(
    private val repository: PlayerBackendSettingsRepository,
    private val scope: CoroutineScope,
    private val writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    private val _backend = MutableStateFlow(PlayerBackendChoice.Mediamp)
    val backend: StateFlow<PlayerBackendChoice> = _backend.asStateFlow()

    init {
        scope.launch { _backend.value = repository.getBackend() }
    }

    /** 乐观更新内存态并异步持久化（与 PlayerInteractionSettingsStateHolder 同构）。 */
    fun select(choice: PlayerBackendChoice) {
        _backend.value = choice
        scope.launchSettingsWrite(writeErrors, "PlayerBackendSettingsStateHolder", "setBackend") {
            repository.setBackend(choice)
        }
    }
}
