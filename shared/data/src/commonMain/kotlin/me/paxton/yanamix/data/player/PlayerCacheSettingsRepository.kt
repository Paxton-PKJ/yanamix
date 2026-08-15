package me.paxton.yanamix.data.player

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import me.paxton.yanamix.platform.api.storage.SettingsStore
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * 播放缓存设置。四项严格对应 mpv 原生 demuxer cache 的四个参数，**不是四个独立缓存池**：
 *
 * | 设置项 | mpv 参数 | 含义 |
 * |---|---|---|
 * | [ForwardCacheDuration] | `cache-secs` | 播放位置之后最多预读多久 |
 * | [ForwardCacheCapacity] | `demuxer-max-bytes` | 前向预读最多占用多少 packet cache |
 * | [BackwardCacheCapacity] | `demuxer-max-back-bytes` | 已播放的历史数据保留多少 |
 * | `diskCacheEnabled` | `cache-on-disk` | packet payload 写临时文件而非内存 |
 *
 * 前向的**时长与容量是并列约束**，取先触达者（mpv 文档：demuxer「stop reading additional packets
 * as soon as one of the limits is reached」）——容量不是"为了保证缓存满指定时长"而按码率折算的
 * 派生值，而是独立的内存资源保护上限。磁盘缓存只是换存储介质，无独立容量语义。
 */

/**
 * 前向预读时长档位（`cache-secs`）。
 *
 * 30 秒起逐档翻倍到 8 分钟，另给 2 分钟这一档作为默认值（产品要求的默认前向预读时长）。
 * 档位值即秒数，避免展示层与写入层各算一次导致漂移。
 */
enum class ForwardCacheDuration(val duration: Duration) {
    Sec30(30.seconds),
    Min1(1.minutes),
    Min2(2.minutes),
    Min4(4.minutes),
    Min8(8.minutes),
}

/**
 * 前向缓存容量上限档位（`demuxer-max-bytes`）：64 MiB 起逐档翻倍至 1 GiB。
 * 档位值本身即字节数。
 */
enum class ForwardCacheCapacity(val bytes: Long) {
    Mib64(64L * 1024 * 1024),
    Mib128(128L * 1024 * 1024),
    Mib256(256L * 1024 * 1024),
    Mib512(512L * 1024 * 1024),
    Mib1024(1024L * 1024 * 1024),
}

/**
 * 回退缓存容量档位（`demuxer-max-back-bytes`）：64 MiB 起逐档翻倍至 512 MiB。
 * 档位值本身即字节数。
 */
enum class BackwardCacheCapacity(val bytes: Long) {
    Mib64(64L * 1024 * 1024),
    Mib128(128L * 1024 * 1024),
    Mib256(256L * 1024 * 1024),
    Mib512(512L * 1024 * 1024),
}

data class PlayerCacheConfig(
    val forwardDuration: ForwardCacheDuration,
    val forwardCapacity: ForwardCacheCapacity,
    val backwardCapacity: BackwardCacheCapacity,
    /** `cache-on-disk` 开关。mpv 无任何限制该临时文件大小的选项，故这里只有开 / 关，无容量语义。 */
    val diskCacheEnabled: Boolean,
)

/**
 * 各平台的默认档位。
 *
 * 可选档位两端一致，平台差异只落在**默认值**上：Android 应用堆有硬上限、桌面没有，同一个
 * 512 MiB 前向容量在桌面无感、在移动端可能直接 OOM，故移动端给更保守的容量默认值，但不限制
 * 用户上调（收窄可选范围会挡住高配设备的合理需求）。
 * 前向**时长**两端同为 2 分钟：时长本身不决定内存占用，占用由容量上限兜住。
 */
data class PlayerCacheOptions(
    val defaults: PlayerCacheConfig,
) {
    companion object {
        val Desktop = PlayerCacheOptions(
            defaults = PlayerCacheConfig(
                forwardDuration = ForwardCacheDuration.Min2,
                forwardCapacity = ForwardCacheCapacity.Mib128,
                backwardCapacity = BackwardCacheCapacity.Mib64,
                diskCacheEnabled = false,
            ),
        )

        val Mobile = PlayerCacheOptions(
            defaults = PlayerCacheConfig(
                forwardDuration = ForwardCacheDuration.Min2,
                forwardCapacity = ForwardCacheCapacity.Mib64,
                backwardCapacity = BackwardCacheCapacity.Mib64,
                diskCacheEnabled = false,
            ),
        )
    }
}

interface PlayerCacheSettingsRepository {
    suspend fun getConfig(): PlayerCacheConfig

    suspend fun setConfig(config: PlayerCacheConfig)

    fun observeConfig(): Flow<PlayerCacheConfig>
}

/**
 * [PlayerCacheSettingsRepository] 的持久化实现。结构镜像 [RealPlayerBackendSettingsRepository]：
 * 每项一个字符串键存于 [SettingsStore]；未知/损坏值回退平台默认（不伪造成功，仅在无效数据下
 * 取默认）；写入后经 SharedFlow 驱动 [observeConfig] 重新读取并发射。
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

    private val writes = MutableSharedFlow<Unit>(extraBufferCapacity = 64)

    override suspend fun getConfig(): PlayerCacheConfig = PlayerCacheConfig(
        forwardDuration = settingsStore.readString(KEY_FORWARD_DURATION)
            ?.let { name -> ForwardCacheDuration.entries.firstOrNull { it.name == name } }
            ?: options.defaults.forwardDuration,
        forwardCapacity = settingsStore.readString(KEY_FORWARD_CAPACITY)
            ?.let { name -> ForwardCacheCapacity.entries.firstOrNull { it.name == name } }
            ?: options.defaults.forwardCapacity,
        backwardCapacity = settingsStore.readString(KEY_BACKWARD_CAPACITY)
            ?.let { name -> BackwardCacheCapacity.entries.firstOrNull { it.name == name } }
            ?: options.defaults.backwardCapacity,
        diskCacheEnabled = settingsStore.readBoolean(KEY_DISK_CACHE_ENABLED)
            ?: options.defaults.diskCacheEnabled,
    )

    override suspend fun setConfig(config: PlayerCacheConfig) {
        settingsStore.writeString(KEY_FORWARD_DURATION, config.forwardDuration.name)
        settingsStore.writeString(KEY_FORWARD_CAPACITY, config.forwardCapacity.name)
        settingsStore.writeString(KEY_BACKWARD_CAPACITY, config.backwardCapacity.name)
        settingsStore.writeBoolean(KEY_DISK_CACHE_ENABLED, config.diskCacheEnabled)
        writes.tryEmit(Unit)
    }

    override fun observeConfig(): Flow<PlayerCacheConfig> {
        val current = flow { emit(getConfig()) }
        val onWrite = writes.map { getConfig() }
        return merge(current, onWrite)
    }

    private companion object {
        const val KEY_FORWARD_DURATION = "player.cache.forwardSecs"
        const val KEY_FORWARD_CAPACITY = "player.cache.forwardCapacity"
        const val KEY_BACKWARD_CAPACITY = "player.cache.backwardCapacity"
        const val KEY_DISK_CACHE_ENABLED = "player.cache.diskEnabled"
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
