package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * [PlayerInteractionSettingsRepository] 的内存测试替身，镜像 [me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository]
 * 的 config 部分：[observeConfig] 首次发射当前值，[setConfig] 后重新发射。
 */
class FakePlayerInteractionSettingsRepository(
    initialConfig: PlayerInteractionConfig = PlayerInteractionConfig(),
) : PlayerInteractionSettingsRepository {

    private var config = initialConfig
    private val configWrites = MutableSharedFlow<Unit>(extraBufferCapacity = 64)

    override suspend fun getConfig(): PlayerInteractionConfig = config

    override suspend fun setConfig(config: PlayerInteractionConfig) {
        this.config = config
        configWrites.tryEmit(Unit)
    }

    override fun observeConfig(): Flow<PlayerInteractionConfig> {
        val current = flow { emit(getConfig()) }
        val onWrite = configWrites.map { getConfig() }
        return merge(current, onWrite)
    }
}
