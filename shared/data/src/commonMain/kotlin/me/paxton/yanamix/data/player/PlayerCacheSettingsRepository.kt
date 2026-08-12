package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import me.paxton.yanamix.platform.api.storage.SettingsStore
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * 播放缓存设置。
 *
 * 三个量的语义按 mpv 官方口径，不要按直觉理解：
 * - **前向**（`demuxer-max-bytes`）＝尚未播放的预读缓冲，mpv 文档「how much the demuxer is
 *   allowed to buffer **ahead**」。
 * - **后向**（`demuxer-max-back-bytes`）＝已播放过、仍保留在内存里的数据，mpv 文档「how much
 *   **past data** the demuxer is allowed to preserve」；决定"往回拖多远还能秒开"。
 * - **磁盘缓存上限**＝`cache-on-disk` 写入的临时文件的容量上界。
 *
 * 关于磁盘上限：mpv **没有任何**限制该文件大小的选项（已穷举其全部 14 个 cache 相关选项），
 * 缓存文件 append-only、只增不减，唯一回收时机是媒体关闭。因此上限只能由应用侧监控
 * `demuxer-cache-state/file-cache-bytes` 并在触达时关闭 `cache-on-disk` 来实现。
 * 实测确认：运行时关闭后已落盘部分**仍可 seek**（ranges 不变、回退零重新下载），
 * 即"停止继续落盘，已缓存内容不失效"。
 */
enum class MemoryCacheSize(val bytes: Long) {
    /** 档位值本身即字节数，避免展示层与写入层各算一次导致漂移。 */
    Mib32(32L * 1024 * 1024),
    Mib64(64L * 1024 * 1024),
    Mib128(128L * 1024 * 1024),
    Mib256(256L * 1024 * 1024),
    Mib512(512L * 1024 * 1024),
    Mib1024(1024L * 1024 * 1024),
}

/** 磁盘缓存上限档位。[Off] 表示不启用磁盘缓存（仅用内存缓存）。 */
enum class DiskCacheLimit(val bytes: Long?) {
    Off(null),
    Gib1(1L * 1024 * 1024 * 1024),
    Gib2(2L * 1024 * 1024 * 1024),
    Gib4(4L * 1024 * 1024 * 1024),
    Gib8(8L * 1024 * 1024 * 1024),
}

data class PlayerCacheConfig(
    val forward: MemoryCacheSize,
    val backward: MemoryCacheSize,
    val diskLimit: DiskCacheLimit,
)

/**
 * 各平台的默认档位与可选档位。
 *
 * 分平台不是无依据的特殊处理：Android 应用堆有硬上限，桌面没有——同一个 512 MiB 在桌面无感，
 * 在移动端可能直接 OOM。桌面默认沿用既有的 512/256 MiB（见 DesktopMediampPlatform 的说明），
 * Android 默认沿用 MediaMP 上游的移动端口径 128/64 MiB。
 */
data class PlayerCacheOptions(
    val forwardChoices: List<MemoryCacheSize>,
    val backwardChoices: List<MemoryCacheSize>,
    val defaults: PlayerCacheConfig,
) {
    companion object {
        val Desktop = PlayerCacheOptions(
            forwardChoices = listOf(MemoryCacheSize.Mib256, MemoryCacheSize.Mib512, MemoryCacheSize.Mib1024),
            backwardChoices = listOf(MemoryCacheSize.Mib128, MemoryCacheSize.Mib256, MemoryCacheSize.Mib512),
            defaults = PlayerCacheConfig(
                forward = MemoryCacheSize.Mib512,
                backward = MemoryCacheSize.Mib256,
                diskLimit = DiskCacheLimit.Gib4,
            ),
        )

        val Mobile = PlayerCacheOptions(
            forwardChoices = listOf(MemoryCacheSize.Mib64, MemoryCacheSize.Mib128, MemoryCacheSize.Mib256),
            backwardChoices = listOf(MemoryCacheSize.Mib32, MemoryCacheSize.Mib64, MemoryCacheSize.Mib128),
            defaults = PlayerCacheConfig(
                forward = MemoryCacheSize.Mib128,
                backward = MemoryCacheSize.Mib64,
                diskLimit = DiskCacheLimit.Gib4,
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
 * @param options 平台档位表。默认档位随平台不同（Android 内存约束更紧），由装配层下发。
 */
class RealPlayerCacheSettingsRepository(
    private val settingsStore: SettingsStore,
    private val options: PlayerCacheOptions,
) : PlayerCacheSettingsRepository {

    private val writes = MutableSharedFlow<Unit>(extraBufferCapacity = 64)

    override suspend fun getConfig(): PlayerCacheConfig = PlayerCacheConfig(
        forward = settingsStore.readString(KEY_FORWARD)
            ?.let { name -> options.forwardChoices.firstOrNull { it.name == name } }
            ?: options.defaults.forward,
        backward = settingsStore.readString(KEY_BACKWARD)
            ?.let { name -> options.backwardChoices.firstOrNull { it.name == name } }
            ?: options.defaults.backward,
        diskLimit = settingsStore.readString(KEY_DISK_LIMIT)
            ?.let { name -> DiskCacheLimit.entries.firstOrNull { it.name == name } }
            ?: options.defaults.diskLimit,
    )

    override suspend fun setConfig(config: PlayerCacheConfig) {
        settingsStore.writeString(KEY_FORWARD, config.forward.name)
        settingsStore.writeString(KEY_BACKWARD, config.backward.name)
        settingsStore.writeString(KEY_DISK_LIMIT, config.diskLimit.name)
        writes.tryEmit(Unit)
    }

    override fun observeConfig(): Flow<PlayerCacheConfig> {
        val current = flow { emit(getConfig()) }
        val onWrite = writes.map { getConfig() }
        return merge(current, onWrite)
    }

    private companion object {
        const val KEY_FORWARD = "player.cache.forward"
        const val KEY_BACKWARD = "player.cache.backward"
        const val KEY_DISK_LIMIT = "player.cache.diskLimit"
    }
}

/**
 * @param options 由应用入口按平台下发（桌面 / 移动端档位与默认值不同）。
 */
fun playerCacheSettingsModule(options: PlayerCacheOptions) = module {
    // 档位表本身也注入：设置页要用它渲染可选项，与仓库读写用的是同一份，避免两处各写一份而漂移。
    single { options }
    single {
        RealPlayerCacheSettingsRepository(settingsStore = get<SettingsStore>(), options = options)
    } bind PlayerCacheSettingsRepository::class
}
