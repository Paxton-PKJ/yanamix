package me.paxton.yanamix.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheClearResult
import me.paxton.yanamix.data.cache.CacheComponent
import me.paxton.yanamix.data.cache.CacheMaintenance
import me.paxton.yanamix.data.cache.CacheSizeMeasurement
import me.paxton.yanamix.data.cache.ClearableCacheSizeMeasurement
import me.paxton.yanamix.data.cache.UserContentSizeMeasurement
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.data.player.FakePlayerInteractionSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheStorageChoice
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.settings.FakeSettingsRepository
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.feature.settings.appearance.AppearanceStateHolder
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsInfoLoggingTest {

    private data class RecordedLog(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val context: LogContext?,
    )

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<RecordedLog>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries += RecordedLog(level, tag, message, context)
        }

        fun infoEntries(): List<RecordedLog> = entries.filter { it.level == LogLevel.Info }
    }

    @Test
    fun settingsStateHolderLogsInfoOnPersistedChangesAndCacheClear() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = RecordingLogger()
        val settingsRepo = FakeSettingsRepository()
        val store = InMemorySettingsStore()
        val maintenance = object : CacheMaintenance {
            override suspend fun clearAll(): CacheClearResult = CacheClearResult(CacheComponent.entries.toSet())
            override suspend fun measure(): CacheSizeMeasurement = CacheSizeMeasurement(
                clearable = ClearableCacheSizeMeasurement(10L, 20L, 0L, 0L),
                userContent = UserContentSizeMeasurement(5L, 4L),
            )
        }
        val holder = SettingsStateHolder(
            settingsRepository = settingsRepo,
            settingsStore = store,
            cacheMaintenance = maintenance,
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
            writeErrors = SettingsWriteErrors(logger = logger) {},
        )
        advanceUntilIdle()

        holder.setAggregationEnabled(true)
        holder.selectPreferredAudioLanguage("ja")
        holder.selectPreferredSubtitleLanguage("zh-CN")
        holder.clearCache()
        advanceUntilIdle()

        val infos = logger.infoEntries()
        assertTrue(
            infos.any {
                it.context?.operation == "settings_updated" &&
                    it.context.extras?.get(LogContext.EXTRA_SETTING_KEY) == "aggregation_enabled" &&
                    it.context.extras?.get(LogContext.EXTRA_SETTING_VALUE) == "true"
            },
        )
        assertTrue(
            infos.any {
                it.context?.operation == "settings_updated" &&
                    it.context.domain == LogDomain.Playback &&
                    it.context.extras?.get(LogContext.EXTRA_SETTING_KEY) == "preferred_audio_language" &&
                    it.context.extras?.get(LogContext.EXTRA_SETTING_VALUE) == "ja"
            },
        )
        assertTrue(
            infos.any {
                it.context?.operation == "settings_updated" &&
                    it.context.extras?.get(LogContext.EXTRA_SETTING_KEY) == "preferred_subtitle_language" &&
                    it.context.extras?.get(LogContext.EXTRA_SETTING_VALUE) == "zh-CN"
            },
        )
        assertTrue(infos.any { it.context?.operation == "cache_cleared" })
    }

    @Test
    fun aggregationAndMediaLibrarySettingsLogInfo() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = RecordingLogger()
        val settingsRepo = FakeSettingsRepository()
        val scope = TestScope(dispatcher)

        val aggHolder = AggregationSettingsStateHolder(settingsRepo, scope, logger = logger)
        val mediaHolder = MediaLibrarySettingsStateHolder(settingsRepo, scope, logger = logger)
        advanceUntilIdle()

        aggHolder.setAggregationEnabled(true)
        aggHolder.setAutomaticRecommendationEnabled(true)
        mediaHolder.setMediaImageQuality(MediaImageQuality.High)
        advanceUntilIdle()

        val keys = logger.infoEntries().mapNotNull { it.context?.extras?.get(LogContext.EXTRA_SETTING_KEY) }
        assertTrue("aggregation_enabled" in keys)
        assertTrue("cross_server_auto_recommendation_enabled" in keys)
        assertTrue("media_image_quality" in keys)
    }

    @Test
    fun appearanceLogsPersistedUpdatesButNotSliderPreviews() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = RecordingLogger()
        val settingsRepo = FakeSettingsRepository()
        val holder = AppearanceStateHolder(
            repository = settingsRepo,
            scope = TestScope(dispatcher),
            writeErrors = SettingsWriteErrors(logger = logger) {},
        )
        advanceUntilIdle()

        holder.previewFrostedContentScrimAlpha(0.55f)
        holder.previewFrostedSidebarScrimAlpha(0.75f)
        holder.previewFrostedBackdropBlurDp(24f)
        advanceUntilIdle()
        assertTrue(logger.infoEntries().isEmpty(), "Slider preview drags must not emit info logs")

        holder.selectThemeMode(ThemeMode.Dark)
        holder.commitFrostedPreviews()
        advanceUntilIdle()

        val keys = logger.infoEntries().mapNotNull { it.context?.extras?.get(LogContext.EXTRA_SETTING_KEY) }
        assertTrue("theme_mode" in keys)
        assertTrue("frosted_content_scrim_alpha" in keys)
        assertTrue("frosted_sidebar_scrim_alpha" in keys)
        assertTrue("frosted_backdrop_blur_dp" in keys)
    }

    @Test
    fun danmakuSettingsLogsInfoWithoutLeakingCredentialsOrPaths() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = RecordingLogger()
        val repo = FakeDanmakuSettingsRepository()
        val allWritesDone = kotlinx.coroutines.CompletableDeferred<Unit>()
        val tokenStore = object : TokenStore {
            private val values = mutableMapOf<String, String>()
            override suspend fun read(key: String): String? = values[key]
            override suspend fun write(key: String, value: String?) {
                if (value == null) values.remove(key) else values[key] = value
                if (key == "dandanplay.appSecret") allWritesDone.complete(Unit)
            }
            override suspend fun invalidate(key: String) {
                values.remove(key)
            }
        }
        val holder = DanmakuSettingsStateHolder(
            danmakuSettingsRepository = repo,
            danmakuFontStore = object : DanmakuFontStore {
                override suspend fun saveFont(fileName: String, bytes: ByteArray) = Unit
                override suspend fun deleteFont(fileName: String) = Unit
                override fun fontFile(fileName: String): FileRef = FileRef("/private/users/alice/$fileName")
            },
            tokenStore = tokenStore,
            scope = TestScope(dispatcher),
            writeErrors = SettingsWriteErrors(logger = logger) {},
        )
        advanceUntilIdle()

        holder.toggleEnabled(false)
        holder.addSource(
            name = "Custom",
            address = "https://user:pass@danmaku.example.com:8443/api/v2?token=secret-token",
        )
        holder.importFont(
            fileName = "/Users/alice/Documents/MySecretFont.ttf",
            bytes = byteArrayOf(1, 2, 3),
        )
        // Queued after importFont so awaiting it guarantees the Dispatchers.IO font write finished.
        holder.saveDandanplayCredentials(appId = "secret-app-id-123", appSecret = "super-secret-value-456")
        advanceUntilIdle()
        allWritesDone.await()
        advanceUntilIdle()

        val infos = logger.infoEntries()
        val keys = infos.mapNotNull { it.context?.extras?.get(LogContext.EXTRA_SETTING_KEY) }
        assertTrue("danmaku_enabled" in keys)
        assertTrue("danmaku_credentials" in keys)
        assertTrue("danmaku_source_added" in keys)
        assertTrue("danmaku_font_imported" in keys)

        val allLoggedText = infos.joinToString("\n") { entry ->
            entry.message + " " + entry.context?.extras.orEmpty().entries.joinToString(" ") { "${it.key}=${it.value}" }
        }
        assertFalse(allLoggedText.contains("secret-app-id-123"), "Must not log Danmaku appId")
        assertFalse(allLoggedText.contains("super-secret-value-456"), "Must not log Danmaku appSecret")
        assertFalse(allLoggedText.contains("secret-token"), "Must not log Danmaku source query token")
        assertFalse(allLoggedText.contains("user:pass"), "Must not log Danmaku source userinfo")
        assertFalse(allLoggedText.contains("/Users/alice"), "Must not log local font file path")
        assertTrue(allLoggedText.contains("https://danmaku.example.com:8443"))
    }

    @Test
    fun playerSettingsLogInfoWithoutLeakingRawMpvOptions() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = RecordingLogger()
        val writeErrors = SettingsWriteErrors(logger = logger) {}
        val engineRepo = InMemoryEngineRepository(PlayerEngineSettings())
        val cacheRepo = InMemoryCacheRepository(PlayerCacheOptions.Desktop.defaults)
        val interactionRepo = FakePlayerInteractionSettingsRepository()

        val scope = TestScope(dispatcher)
        val engineHolder = PlayerEngineSettingsStateHolder(engineRepo, scope, writeErrors)
        val cacheHolder = PlayerCacheSettingsStateHolder(cacheRepo, PlayerCacheOptions.Desktop, scope, writeErrors)
        val interactionHolder = PlayerInteractionSettingsStateHolder(interactionRepo, scope, writeErrors)
        advanceUntilIdle()

        val mpvOptionsText = "http-header-fields=X-Api-Key: very-secret-key\nhwdec=auto"
        engineHolder.setEnhancementMode(VideoEnhancementMode.entries.last())
        engineHolder.setMpvOptionsText(mpvOptionsText)
        cacheHolder.selectStorage(PlayerCacheStorageChoice.entries.last())
        interactionHolder.update { it }
        advanceUntilIdle()

        val infos = logger.infoEntries()
        val keys = infos.mapNotNull { it.context?.extras?.get(LogContext.EXTRA_SETTING_KEY) }
        assertTrue("video_enhancement_mode" in keys)
        assertTrue("mpv_options" in keys)
        assertTrue("player_cache_storage" in keys)
        assertTrue("player_interaction_config" in keys)

        val mpvEntry = infos.first { it.context?.extras?.get(LogContext.EXTRA_SETTING_KEY) == "mpv_options" }
        assertEquals(
            "lines=2,chars=${mpvOptionsText.length}",
            mpvEntry.context?.extras?.get(LogContext.EXTRA_SETTING_VALUE),
        )
        assertFalse(mpvEntry.message.contains("very-secret-key"), "Must not log raw mpv options text")
    }

    @Test
    fun failedReadsAndWritesDoNotEmitSettingsUpdatedInfoLogs() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = RecordingLogger()
        val failure = IllegalStateException("disk full")
        val reported = mutableListOf<Throwable>()
        val writeErrors = SettingsWriteErrors(logger = logger) { reported += it }
        val scope = TestScope(dispatcher)

        val failingSettingsStore = object : SettingsStore {
            override suspend fun readString(key: String): String? = "ja"
            override suspend fun writeString(key: String, value: String?) = throw failure
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = throw failure
        }
        val failingRepo = FakeSettingsRepository(
            initialAggregationEnabled = false,
            initialFrostedBackdropBlurDp = 32f,
            writeFailure = failure,
        )
        val settingsHolder = SettingsStateHolder(
            settingsStore = failingSettingsStore,
            settingsRepository = failingRepo,
            cacheMaintenance = object : CacheMaintenance {
                override suspend fun clearAll(): CacheClearResult = CacheClearResult(CacheComponent.entries.toSet())
                override suspend fun measure(): CacheSizeMeasurement = CacheSizeMeasurement(
                    clearable = ClearableCacheSizeMeasurement(0L, 0L, 0L, 0L),
                    userContent = UserContentSizeMeasurement(0L, 0L),
                )
            },
            scope = scope,
            ioDispatcher = dispatcher,
            writeErrors = writeErrors,
        )
        val appearanceHolder = AppearanceStateHolder(
            repository = failingRepo,
            scope = scope,
            writeErrors = writeErrors,
        )
        val failingWriteEngineRepo = object : PlayerEngineSettingsRepository {
            private val initial = PlayerEngineSettings(mpvOptionsText = "initial=yes")
            override suspend fun getSettings(): PlayerEngineSettings = initial
            override suspend fun setSettings(settings: PlayerEngineSettings) = throw failure
            override suspend fun updateSettings(
                transform: (PlayerEngineSettings) -> PlayerEngineSettings,
            ): PlayerEngineSettings = throw failure
            override fun observeSettings(): Flow<PlayerEngineSettings> = MutableStateFlow(initial)
        }
        val failingLoadEngineRepo = object : PlayerEngineSettingsRepository {
            override suspend fun getSettings(): PlayerEngineSettings = throw failure
            override suspend fun setSettings(settings: PlayerEngineSettings) = throw failure
            override suspend fun updateSettings(
                transform: (PlayerEngineSettings) -> PlayerEngineSettings,
            ): PlayerEngineSettings = throw failure
            override fun observeSettings(): Flow<PlayerEngineSettings> = MutableStateFlow(PlayerEngineSettings())
        }
        val writeFailEngineHolder = PlayerEngineSettingsStateHolder(failingWriteEngineRepo, scope, writeErrors)
        val loadFailEngineHolder = PlayerEngineSettingsStateHolder(failingLoadEngineRepo, scope, writeErrors)
        advanceUntilIdle()

        settingsHolder.setAggregationEnabled(true)
        settingsHolder.selectPreferredAudioLanguage("en")
        settingsHolder.selectPreferredSubtitleLanguage("fr")
        appearanceHolder.setAmoledBlack(true)
        appearanceHolder.previewFrostedBackdropBlurDp(64f)
        appearanceHolder.commitFrostedPreviews()
        writeFailEngineHolder.setMpvOptionsText("updated=yes")
        loadFailEngineHolder.setMpvOptionsText("blocked=yes")
        advanceUntilIdle()

        assertTrue(
            logger.infoEntries().isEmpty(),
            "Failed settings reads/writes must not emit Info logs, got: ${logger.infoEntries()}",
        )
        assertEquals(7, reported.size)
        val settingsContent = settingsHolder.state.value as SettingsUiState.Content
        assertFalse(settingsContent.aggregationEnabled)
        assertEquals("ja", settingsContent.preferredAudioLanguage)
        assertEquals("ja", settingsContent.preferredSubtitleLanguage)
        assertEquals(32f, appearanceHolder.state.value.frostedBackdropBlurDp)
        assertEquals("initial=yes", writeFailEngineHolder.settings.value.mpvOptionsText)
    }

    private class InMemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }

    private class InMemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun invalidate(key: String) {
            values.remove(key)
        }
    }

    private class InMemoryEngineRepository(initial: PlayerEngineSettings) : PlayerEngineSettingsRepository {
        private var current = initial
        private val version = MutableStateFlow(0L)
        override suspend fun getSettings(): PlayerEngineSettings = current
        override suspend fun setSettings(settings: PlayerEngineSettings) {
            current = settings
            version.value += 1
        }
        override suspend fun updateSettings(transform: (PlayerEngineSettings) -> PlayerEngineSettings): PlayerEngineSettings {
            current = transform(current)
            version.value += 1
            return current
        }
        override fun observeSettings(): Flow<PlayerEngineSettings> = version.map { current }
    }

    private class InMemoryCacheRepository(initial: PlayerCacheConfig) : PlayerCacheSettingsRepository {
        private var current = initial
        private val version = MutableStateFlow(0L)
        override suspend fun getConfig(): PlayerCacheConfig = current
        override suspend fun setConfig(config: PlayerCacheConfig) {
            current = config
            version.value += 1
        }
        override suspend fun updateConfig(transform: (PlayerCacheConfig) -> PlayerCacheConfig): PlayerCacheConfig {
            current = transform(current)
            version.value += 1
            return current
        }
        override fun observeConfig(): Flow<PlayerCacheConfig> = version.map { current }
    }
}
