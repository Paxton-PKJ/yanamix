package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.SettingsStoreEntry
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import org.koin.dsl.bind
import org.koin.dsl.module

class RealPlayerEngineSettingsRepository(
    private val settingsStore: SettingsStore,
) : PlayerEngineSettingsRepository {
    // 版本信号保留最新写入，每个观察者串行读取：慢的初始读取不能迟到覆盖新值。
    private val settingsWrites = MutableStateFlow(0L)
    private val writes = Mutex()

    private suspend fun readSettings(): PlayerEngineSettings = PlayerEngineSettings(
        videoEnhancementMode = settingsStore.readString(KEY_ENHANCEMENT)
            ?.let { value -> VideoEnhancementMode.entries.firstOrNull { it.name == value } }
            ?: VideoEnhancementMode.Off,
        mpvOptionsText = settingsStore.readString(KEY_MPV_OPTIONS).orEmpty(),
    )

    override suspend fun getSettings(): PlayerEngineSettings = writes.withLock {
        readSettings()
    }

    override suspend fun setSettings(settings: PlayerEngineSettings) = writes.withLock {
        writeSettings(settings)
    }

    override suspend fun updateSettings(
        transform: (PlayerEngineSettings) -> PlayerEngineSettings,
    ): PlayerEngineSettings = writes.withLock {
        transform(readSettings()).also { writeSettings(it) }
    }

    private suspend fun writeSettings(settings: PlayerEngineSettings) {
        settingsStore.writeBatch(
            listOf(
                SettingsStoreEntry.StringEntry(KEY_ENHANCEMENT, settings.videoEnhancementMode.name),
                SettingsStoreEntry.StringEntry(KEY_MPV_OPTIONS, settings.mpvOptionsText),
            ),
        )
        settingsWrites.value += 1L
    }

    override fun observeSettings(): Flow<PlayerEngineSettings> = settingsWrites.map { getSettings() }

    private companion object {
        const val KEY_ENHANCEMENT = "player.video_enhancement"
        const val KEY_MPV_OPTIONS = "player.mpv_options"
    }
}

val playerEngineSettingsModule get() = module {
    single { RealPlayerEngineSettingsRepository(get<SettingsStore>()) } bind PlayerEngineSettingsRepository::class
}
