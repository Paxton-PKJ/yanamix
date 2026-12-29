package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.player.BackwardCacheCapacity
import me.paxton.yanamix.data.player.ForwardCacheCapacity
import me.paxton.yanamix.data.player.ForwardCacheDuration
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheStorageChoice
import me.paxton.yanamix.data.player.TempFileCacheLimit

/**
 * 「播放缓存」分组的状态持有者。镜像 [PlayerBackendSettingsStateHolder] 的既有约定：
 * [MutableStateFlow] 为唯一真源，改动即乐观更新 + 异步持久化；init 载入已存配置。
 *
 * 生效时机与后端切换一致——**下次进入播放页生效**：这些值在创建播放器时写入 mpv，运行时热改
 * 会让"当前实例用的是哪个值"变得不可预期。页面文案明示该语义。
 */
class PlayerCacheSettingsStateHolder(
    private val repository: PlayerCacheSettingsRepository,
    val options: PlayerCacheOptions,
    private val scope: CoroutineScope,
    private val writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    private val _config = MutableStateFlow(options.defaults)
    val config: StateFlow<PlayerCacheConfig> = _config.asStateFlow()

    init {
        scope.launch { _config.value = repository.getConfig() }
    }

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
        val next = transform(_config.value)
        _config.value = next
        scope.launchSettingsWrite(writeErrors, "PlayerCacheSettingsStateHolder", "setConfig") {
            repository.setConfig(next)
        }
    }
}
