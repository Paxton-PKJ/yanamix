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

/**
 * 媒体 packet 数据的存放介质（`cache-on-disk`）。
 *
 * [Memory]＝存内存，此时 [PlayerCacheConfig] 的两个容量档位即"媒体数据最多占多少内存"。
 * [TempFile]＝写临时文件，此时那两个档位**不再表示媒体数据容量**（mpv 转而用它们约束内存中的
 * packet metadata），故设置页在该模式下不展示它们，后端也改用内部常量。见 ADR-0048 v2.1。
 */
enum class PlayerCacheStorageChoice {
    Memory,
    TempFile,
}

/**
 * 临时文件缓存上限档位：1 GB 起逐档翻倍至 8 GB。
 *
 * 语义是「**本次播放**允许临时缓存文件增长到的最大体量」，**不是可循环复用的磁盘缓存池**——
 * mpv 的缓存文件只增不减、媒体关闭即删除，不跨集也不跨启动。
 * 达到上限即停止继续落盘，已写入部分保留到会话结束。见 `DiskCacheCutoff`。
 */
enum class TempFileCacheLimit(val bytes: Long) {
    Gib1(1L * 1024 * 1024 * 1024),
    Gib2(2L * 1024 * 1024 * 1024),
    Gib4(4L * 1024 * 1024 * 1024),
    Gib8(8L * 1024 * 1024 * 1024),
}

/**
 * 播放缓存配置。
 *
 * [forwardCapacity] / [backwardCapacity] **仅在 [storage] 为
 * [PlayerCacheStorageChoice.Memory] 时生效**——它们的语义是"媒体数据最多占多少内存"，
 * 而磁盘模式下媒体数据根本不在内存里。[tempFileLimit] 反之只在
 * [PlayerCacheStorageChoice.TempFile] 时生效。三者仍然平铺保留（而非做成 sealed 分支）：
 * 用户在两种模式间来回切换时，各模式下选过的档位应当被记住，不能因为切走一趟就丢失。
 * 数据层是"用户选过什么"的存档，语义收敛发生在下发给后端的那一步（见 `PlayerCacheSettings`）。
 */
data class PlayerCacheConfig(
    val forwardDuration: ForwardCacheDuration,
    val forwardCapacity: ForwardCacheCapacity,
    val backwardCapacity: BackwardCacheCapacity,
    val storage: PlayerCacheStorageChoice,
    val tempFileLimit: TempFileCacheLimit,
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
                storage = PlayerCacheStorageChoice.Memory,
                tempFileLimit = TempFileCacheLimit.Gib4,
            ),
        )

        val Mobile = PlayerCacheOptions(
            defaults = PlayerCacheConfig(
                forwardDuration = ForwardCacheDuration.Min2,
                forwardCapacity = ForwardCacheCapacity.Mib64,
                backwardCapacity = BackwardCacheCapacity.Mib64,
                storage = PlayerCacheStorageChoice.Memory,
                // 移动端存储通常更紧张，默认给较小的临时文件上限；可选档位与桌面一致。
                tempFileLimit = TempFileCacheLimit.Gib2,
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
        storage = settingsStore.readString(KEY_STORAGE)
            ?.let { name -> PlayerCacheStorageChoice.entries.firstOrNull { it.name == name } }
            ?: options.defaults.storage,
        tempFileLimit = settingsStore.readString(KEY_TEMP_FILE_LIMIT)
            ?.let { name -> TempFileCacheLimit.entries.firstOrNull { it.name == name } }
            ?: options.defaults.tempFileLimit,
    )

    override suspend fun setConfig(config: PlayerCacheConfig) {
        settingsStore.writeString(KEY_FORWARD_DURATION, config.forwardDuration.name)
        settingsStore.writeString(KEY_FORWARD_CAPACITY, config.forwardCapacity.name)
        settingsStore.writeString(KEY_BACKWARD_CAPACITY, config.backwardCapacity.name)
        settingsStore.writeString(KEY_STORAGE, config.storage.name)
        settingsStore.writeString(KEY_TEMP_FILE_LIMIT, config.tempFileLimit.name)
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
