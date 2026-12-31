package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository

/**
 * 「交互与界面选项」子页状态持有者：
 * [StateFlow] 为唯一真源，改动即乐观更新 + 串行增量持久化；init 载入已存配置并重放早期编辑。
 * 本配置的唯一写入方是本子页，播放器只读，故无需订阅外部写入。
 */
class PlayerInteractionSettingsStateHolder(
    private val repository: PlayerInteractionSettingsRepository,
    scope: CoroutineScope,
    writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    private val holder = SerializedSettingsStateHolder(
        initialValue = PlayerInteractionConfig(),
        scope = scope,
        writeErrors = writeErrors,
        tag = "PlayerInteractionSettingsStateHolder",
        readOperation = "getConfig",
        load = repository::getConfig,
        persist = repository::updateConfig,
    )
    val config: StateFlow<PlayerInteractionConfig> get() = holder.state

    /** 乐观更新内存态并以字段变换原子持久化到仓储。 */
    fun update(transform: (PlayerInteractionConfig) -> PlayerInteractionConfig) {
        holder.update("setConfig", transform)
    }
}
