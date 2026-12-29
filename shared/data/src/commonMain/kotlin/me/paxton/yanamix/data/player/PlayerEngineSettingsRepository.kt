package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import org.koin.dsl.bind
import org.koin.dsl.module

interface PlayerEngineSettingsRepository {
    suspend fun getSettings(): PlayerEngineSettings
    suspend fun setSettings(settings: PlayerEngineSettings)
    fun observeSettings(): Flow<PlayerEngineSettings>
}

class RealPlayerEngineSettingsRepository(
    private val settingsStore: SettingsStore,
) : PlayerEngineSettingsRepository {
    private val writes = MutableSharedFlow<Unit>(extraBufferCapacity = 64)

    override suspend fun getSettings(): PlayerEngineSettings = PlayerEngineSettings(
        videoEnhancementMode = settingsStore.readString(KEY_ENHANCEMENT)
            ?.let { value -> VideoEnhancementMode.entries.firstOrNull { it.name == value } }
            ?: VideoEnhancementMode.Off,
        mpvOptionsText = settingsStore.readString(KEY_MPV_OPTIONS).orEmpty(),
    )

    override suspend fun setSettings(settings: PlayerEngineSettings) {
        settingsStore.writeString(KEY_ENHANCEMENT, settings.videoEnhancementMode.name)
        settingsStore.writeString(KEY_MPV_OPTIONS, settings.mpvOptionsText)
        writes.tryEmit(Unit)
    }

    override fun observeSettings(): Flow<PlayerEngineSettings> = merge(
        flow { emit(getSettings()) },
        writes.map { getSettings() },
    )

    private companion object {
        const val KEY_ENHANCEMENT = "player.video_enhancement"
        const val KEY_MPV_OPTIONS = "player.mpv_options"
    }
}

val playerEngineSettingsModule get() = module {
    single { RealPlayerEngineSettingsRepository(get<SettingsStore>()) } bind PlayerEngineSettingsRepository::class
}
