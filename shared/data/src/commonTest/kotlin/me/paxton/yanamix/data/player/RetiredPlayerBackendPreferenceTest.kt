package me.paxton.yanamix.data.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

class RetiredPlayerBackendPreferenceTest {
    @Test
    fun legacyMpvPreferenceIsNotReadOrChangedByPlayerSettings() = runTest {
        val store = RetainedLegacySettingsStore()
        val cache = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)
        val engine = RealPlayerEngineSettingsRepository(store)

        assertEquals(PlayerCacheOptions.Desktop.defaults, cache.getConfig())
        assertEquals(PlayerEngineSettings(), engine.getSettings())

        val cacheConfig = PlayerCacheOptions.Desktop.defaults.copy(forwardDuration = ForwardCacheDuration.Min4)
        val engineSettings = PlayerEngineSettings(
            videoEnhancementMode = VideoEnhancementMode.Quality,
            mpvOptionsText = "deband=yes",
        )
        cache.setConfig(cacheConfig)
        engine.setSettings(engineSettings)

        // 新实例模拟设置重新载入；旧后端键保留原值，不参与读取或写入。
        assertEquals(cacheConfig, RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop).getConfig())
        assertEquals(engineSettings, RealPlayerEngineSettingsRepository(store).getSettings())
        assertEquals("mpv", store.strings[LEGACY_BACKEND_KEY])
    }

    private class RetainedLegacySettingsStore : SettingsStore {
        val strings = mutableMapOf(LEGACY_BACKEND_KEY to "mpv")

        override suspend fun readString(key: String): String? {
            check(key != LEGACY_BACKEND_KEY) { "Retired backend preference must not be read" }
            return strings[key]
        }

        override suspend fun writeString(key: String, value: String?) {
            check(key != LEGACY_BACKEND_KEY) { "Retired backend preference must be retained" }
            if (value == null) strings.remove(key) else strings[key] = value
        }

        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            error("Player settings use string values")
        }
    }

    private companion object {
        const val LEGACY_BACKEND_KEY = "player.backend"
    }
}
