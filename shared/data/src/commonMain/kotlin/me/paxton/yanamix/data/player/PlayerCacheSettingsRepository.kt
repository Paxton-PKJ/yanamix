package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.SettingsStoreEntry
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * [PlayerCacheSettingsRepository] 的持久化实现：
 * 每项一个字符串键存于 [SettingsStore]；未知/损坏值回退平台默认（不伪造成功，仅在无效数据下
 * 取默认）；写入后递增版本信号驱动 [observeConfig] 串行重新读取并发射。
 *
 * 存储键随本次缓存模型重建一并更新（`player.cache.forwardSecs` 等）：旧键的值域是"前向字节容量 /
 * 磁盘容量档位"，与新语义不可换算，沿用旧键会让旧值被误读成新档位。旧键不再被读取，等同于
 * 首次使用取平台默认——缓存设置无用户数据价值，不做迁移。
 *
 * @param options 平台默认档位表，由装配层下发。
 */
class RealPlayerCacheSettingsRepository(
    private val settingsStore: SettingsStore,
    private val options: PlayerCacheOptions,
) : PlayerCacheSettingsRepository {

    // 版本信号保留最新写入，每个观察者串行读取：慢的初始读取不能迟到覆盖新值。
    private val configWrites = MutableStateFlow(0L)
    private val writes = Mutex()

    private suspend fun readConfig(): PlayerCacheConfig = PlayerCacheConfig(
        forwardDuration = settingsStore.readString(KEY_FORWARD_DURATION)
            ?.let { name -> ForwardCacheDuration.entries.firstOrNull { it.name == name } }
            ?: options.defaults.forwardDuration,
        forwardCapacity = settingsStore.readString(KEY_FORWARD_CAPACITY)
            ?.let { name -> ForwardCacheCapacity.entries.firstOrNull { it.name == name } }
            ?: options.defaults.forwardCapacity,
        backwardCapacity = settingsStore.readString(KEY_BACKWARD_CAPACITY)
            ?.let { name -> BackwardCacheCapacity.entries.firstOrNull { it.name == name } }
            ?: options.defaults.backwardCapacity,
        storage = settingsStore.readString(KEY_STORAGE)
            ?.let { name -> PlayerCacheStorageChoice.entries.firstOrNull { it.name == name } }
            ?: options.defaults.storage,
        tempFileLimit = settingsStore.readString(KEY_TEMP_FILE_LIMIT)
            ?.let { name -> TempFileCacheLimit.entries.firstOrNull { it.name == name } }
            ?: options.defaults.tempFileLimit,
    )

    override suspend fun getConfig(): PlayerCacheConfig = writes.withLock {
        readConfig()
    }

    override suspend fun setConfig(config: PlayerCacheConfig) = writes.withLock {
        writeConfig(config)
    }

    override suspend fun updateConfig(
        transform: (PlayerCacheConfig) -> PlayerCacheConfig,
    ): PlayerCacheConfig = writes.withLock {
        transform(readConfig()).also { writeConfig(it) }
    }

    private suspend fun writeConfig(config: PlayerCacheConfig) {
        settingsStore.writeBatch(
            listOf(
                SettingsStoreEntry.StringEntry(KEY_FORWARD_DURATION, config.forwardDuration.name),
                SettingsStoreEntry.StringEntry(KEY_FORWARD_CAPACITY, config.forwardCapacity.name),
                SettingsStoreEntry.StringEntry(KEY_BACKWARD_CAPACITY, config.backwardCapacity.name),
                SettingsStoreEntry.StringEntry(KEY_STORAGE, config.storage.name),
                SettingsStoreEntry.StringEntry(KEY_TEMP_FILE_LIMIT, config.tempFileLimit.name),
            ),
        )
        configWrites.value += 1L
    }

    override fun observeConfig(): Flow<PlayerCacheConfig> = configWrites.map { getConfig() }

    private companion object {
        const val KEY_FORWARD_DURATION = "player.cache.forwardSecs"
        const val KEY_FORWARD_CAPACITY = "player.cache.forwardCapacity"
        const val KEY_BACKWARD_CAPACITY = "player.cache.backwardCapacity"
        // v2.1 起存介质选择而非布尔开关：布尔键 `player.cache.diskEnabled` 未曾随版本发布，
        // 直接换键，未知/缺失一律回退平台默认。
        const val KEY_STORAGE = "player.cache.storage"
        const val KEY_TEMP_FILE_LIMIT = "player.cache.tempFileLimit"
    }
}

/**
 * @param options 由应用入口按平台下发（桌面 / 移动端默认值不同）。
 */
fun playerCacheSettingsModule(options: PlayerCacheOptions) = module {
    // 默认档位表本身也注入：设置页要用它渲染「默认值」标注，与仓库回退用的是同一份，避免两处漂移。
    single { options }
    single {
        RealPlayerCacheSettingsRepository(settingsStore = get<SettingsStore>(), options = options)
    } bind PlayerCacheSettingsRepository::class
}
