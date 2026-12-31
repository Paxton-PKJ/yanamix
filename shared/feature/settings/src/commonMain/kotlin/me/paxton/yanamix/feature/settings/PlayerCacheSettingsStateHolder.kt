package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import me.paxton.yanamix.data.player.BackwardCacheCapacity
import me.paxton.yanamix.data.player.ForwardCacheCapacity
import me.paxton.yanamix.data.player.ForwardCacheDuration
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheStorageChoice
import me.paxton.yanamix.data.player.TempFileCacheLimit

/**
 * 「播放缓存」分组的状态持有者：
 * [StateFlow] 为唯一真源，改动即乐观更新 + 串行增量持久化；init 载入已存配置并重放早期编辑。
 *
 * **下次进入播放页生效**：这些值在创建播放器时写入 mpv，运行时热改
 * 会让"当前实例用的是哪个值"变得不可预期。页面文案明示该语义。
 */
class PlayerCacheSettingsStateHolder(
    private val repository: PlayerCacheSettingsRepository,
    val options: PlayerCacheOptions,
    scope: CoroutineScope,
    writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    private val holder = SerializedSettingsStateHolder(
        initialValue = options.defaults,
        scope = scope,
        writeErrors = writeErrors,
        tag = "PlayerCacheSettingsStateHolder",
        readOperation = "getConfig",
        load = repository::getConfig,
        persist = repository::updateConfig,
    )
    val config: StateFlow<PlayerCacheConfig> get() = holder.state

    fun selectForwardDuration(duration: ForwardCacheDuration) = update { it.copy(forwardDuration = duration) }

    fun selectForwardCapacity(capacity: ForwardCacheCapacity) = update { it.copy(forwardCapacity = capacity) }

    fun selectBackwardCapacity(capacity: BackwardCacheCapacity) = update { it.copy(backwardCapacity = capacity) }

    /**
     * 切换存储介质。各模式下的档位**不清空**：另一模式的档位只是不生效（也不展示），
     * 切回来时用户此前选过的值应当还在。
     */
    fun selectStorage(storage: PlayerCacheStorageChoice) = update { it.copy(storage = storage) }

    fun selectTempFileLimit(limit: TempFileCacheLimit) = update { it.copy(tempFileLimit = limit) }

    private fun update(transform: (PlayerCacheConfig) -> PlayerCacheConfig) {
        holder.update("setConfig", transform)
    }
}
