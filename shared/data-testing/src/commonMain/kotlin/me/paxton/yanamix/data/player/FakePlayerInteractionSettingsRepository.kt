package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * [PlayerInteractionSettingsRepository] 的内存测试替身，镜像 [me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository]
 * 的 config 部分：[observeConfig] 首次发射当前值，[setConfig] / [updateConfig] 后重新发射。
 */
class FakePlayerInteractionSettingsRepository(
    initialConfig: PlayerInteractionConfig = PlayerInteractionConfig(),
) : PlayerInteractionSettingsRepository {

    private var config = initialConfig
    private val configWrites = MutableStateFlow(0L)
    private val writes = Mutex()

    override suspend fun getConfig(): PlayerInteractionConfig = config

    override suspend fun setConfig(config: PlayerInteractionConfig) = writes.withLock {
        writeConfig(config)
    }

    override suspend fun updateConfig(
        transform: (PlayerInteractionConfig) -> PlayerInteractionConfig,
    ): PlayerInteractionConfig = writes.withLock {
        transform(config).also { writeConfig(it) }
    }

    private fun writeConfig(config: PlayerInteractionConfig) {
        this.config = config
        configWrites.value += 1L
    }

    override fun observeConfig(): Flow<PlayerInteractionConfig> = configWrites.map { getConfig() }
}
