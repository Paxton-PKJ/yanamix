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
 * 播放器后端选择（桌面端）。值为不透明偏好标识：具体后端实现由应用入口的装配层解析，
 * data 层不依赖任何 backend 模块。当前仅桌面端消费（Android/TV 固定 mpv 后端，不展示切换入口）。
 */
enum class PlayerBackendChoice {
    /** MediaMP mpv Render API 后端：视频渲染于主窗口 Compose 画布内（桌面默认）。 */
    Mediamp,

    /** 既有 mpv `--wid` child window 后端 + 独立控制层窗口。 */
    Mpv,
}

interface PlayerBackendSettingsRepository {
    suspend fun getBackend(): PlayerBackendChoice

    suspend fun setBackend(choice: PlayerBackendChoice)

    fun observeBackend(): Flow<PlayerBackendChoice>
}

/**
 * [PlayerBackendSettingsRepository] 的持久化实现。结构镜像 [RealPlayerInteractionSettingsRepository]：
 * 单一字符串键存于 [SettingsStore]；未知/损坏值回退默认（不伪造成功，仅在无效数据下取默认）；
 * 写入后经 SharedFlow 驱动 [observeBackend] 重新读取并发射。
 */
class RealPlayerBackendSettingsRepository(
    private val settingsStore: SettingsStore,
) : PlayerBackendSettingsRepository {

    private val writes = MutableSharedFlow<Unit>(extraBufferCapacity = 64)

    override suspend fun getBackend(): PlayerBackendChoice =
        when (settingsStore.readString(KEY_BACKEND)) {
            VALUE_MPV -> PlayerBackendChoice.Mpv
            // 未设置或未知值 → 默认 MediaMP（与桌面入口既有默认一致）。
            else -> PlayerBackendChoice.Mediamp
        }

    override suspend fun setBackend(choice: PlayerBackendChoice) {
        settingsStore.writeString(
            KEY_BACKEND,
            when (choice) {
                PlayerBackendChoice.Mediamp -> VALUE_MEDIAMP
                PlayerBackendChoice.Mpv -> VALUE_MPV
            },
        )
        writes.tryEmit(Unit)
    }

    override fun observeBackend(): Flow<PlayerBackendChoice> {
        val current = flow { emit(getBackend()) }
        val onWrite = writes.map { getBackend() }
        return merge(current, onWrite)
    }

    private companion object {
        const val KEY_BACKEND = "player.backend"
        const val VALUE_MEDIAMP = "mediamp"
        const val VALUE_MPV = "mpv"
    }
}

val playerBackendSettingsModule get() = module {
    single {
        RealPlayerBackendSettingsRepository(settingsStore = get<SettingsStore>())
    } bind PlayerBackendSettingsRepository::class
}
