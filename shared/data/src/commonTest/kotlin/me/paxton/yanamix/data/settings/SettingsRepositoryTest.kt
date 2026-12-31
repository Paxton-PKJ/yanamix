package me.paxton.yanamix.data.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerAudioCodec
import me.paxton.yanamix.domain.settings.CrossServerHdrType
import me.paxton.yanamix.domain.settings.CrossServerRecommendationMode
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreset
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsRepositoryTest {
    @Test
    fun closeCancelsSuspendedInitializationButKeepsTheInjectedScopeActive() = runTest {
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val store = object : SettingsStore by MemorySettingsStore() {
            override suspend fun readString(key: String): String? {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
        }
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + UnconfinedTestDispatcher(testScheduler))
        try {
            val repository = SettingsRepository(store, scope)
            assertTrue(entered.isCompleted, "Initialization must actually enter the suspended read")
            repository.close()
            runCurrent()
            assertTrue(cancelled.isCompleted, "Closing the repository must cancel initialization")
            assertTrue(parent.isActive, "The injected scope belongs to the caller")
        } finally {
            scope.cancel()
        }
    }

    // 用 UnconfinedTestDispatcher 让 SettingsRepository init 的 loadFromStore 在构造时立即跑完
    // （MemorySettingsStore 不真正挂起），断言无需依赖调度时机。

    @Test
    fun legacyDarkThemeTrueMigratesToDarkMode() = runTest {
        val store = MemorySettingsStore()
        store.writeBoolean(SettingsRepository.LegacyKeyDarkTheme, true)

        val repository = SettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(ThemeMode.Dark, repository.themeMode.value)
        assertEquals("dark", store.readString(SettingsRepository.KeyThemeMode))
        // 迁移后保留旧键以便回滚，见 ADR-0031 §6。
        assertEquals(true, store.readBoolean(SettingsRepository.LegacyKeyDarkTheme))
    }

    @Test
    fun legacyDarkThemeFalseMigratesToLightMode() = runTest {
        val store = MemorySettingsStore()
        store.writeBoolean(SettingsRepository.LegacyKeyDarkTheme, false)

        val repository = SettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(ThemeMode.Light, repository.themeMode.value)
    }

    @Test
    fun firstLaunchWithoutAnyKeyDefaultsToAuto() = runTest {
        val store = MemorySettingsStore()

        val repository = SettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(ThemeMode.Auto, repository.themeMode.value)
        assertNull(store.readString(SettingsRepository.KeyThemeMode))
    }

    @Test
    fun existingThemeModeKeyIsNotOverwrittenByLegacyMigration() = runTest {
        val store = MemorySettingsStore()
        store.writeString(SettingsRepository.KeyThemeMode, "light")
        store.writeBoolean(SettingsRepository.LegacyKeyDarkTheme, true)

        val repository = SettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(ThemeMode.Light, repository.themeMode.value)
    }

    @Test
    fun setThemeModePersistsAndUpdatesFlow() = runTest {
        val store = MemorySettingsStore()
        val repository = SettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        repository.setThemeMode(ThemeMode.Dark)

        assertEquals(ThemeMode.Dark, repository.themeMode.value)
        assertEquals("dark", store.readString(SettingsRepository.KeyThemeMode))
    }

    @Test
    fun selectPaletteDisablesDynamicColorAndPersistsBoth() = runTest {
        val store = MemorySettingsStore()
        store.writeBoolean(SettingsRepository.KeyDynamicColorEnabled, true)
        val repository = SettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        repository.selectPalette(ThemePalette.Green)

        assertEquals(ThemePalette.Green, repository.selectedPalette.value)
        assertEquals(false, repository.dynamicColorEnabled.value)
        assertEquals(false, store.readBoolean(SettingsRepository.KeyDynamicColorEnabled))
        assertEquals("Green", store.readString(SettingsRepository.KeySelectedPalette))
    }

    @Test
    fun setAmoledBlackPersistsAndUpdatesFlow() = runTest {
        val store = MemorySettingsStore()
        val repository = SettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        repository.setAmoledBlack(true)

        assertEquals(true, repository.amoledBlack.value)
        assertEquals(true, store.readBoolean(SettingsRepository.KeyAmoledBlack))
    }

    @Test
    fun mediaImageQualityDefaultsToMediumWhenNoKey() = runTest {
        val store = MemorySettingsStore()
        val repository = SettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(MediaImageQuality.Medium, repository.mediaImageQuality.value)
        assertNull(store.readString(SettingsRepository.KeyMediaImageQuality))
    }

    @Test
    fun setMediaImageQualityPersistsAndUpdatesFlow() = runTest {
        val store = MemorySettingsStore()
        val repository = SettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        repository.setMediaImageQuality(MediaImageQuality.High)

        assertEquals(MediaImageQuality.High, repository.mediaImageQuality.value)
        assertEquals("High", store.readString(SettingsRepository.KeyMediaImageQuality))
    }

    @Test
    fun recommendationPreferencesDefaultIndependentlyFromAggregationMasterSwitch() = runTest {
        val store = MemorySettingsStore()
        store.writeBoolean(SettingsRepository.KeyAggregationEnabled, false)

        val repository = SettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(false, repository.aggregationEnabled.value)
        assertEquals(CrossServerRecommendationPreferences(), repository.crossServerRecommendationPreferences.value)
        assertNull(store.readString(SettingsRepository.KeyCrossServerRecommendationPreferences))
    }

    @Test
    fun recommendationPreferenceSnapshotSurvivesRepositoryRecreation() = runTest {
        val store = MemorySettingsStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val repository = SettingsRepository(store, scope)
        val detailedOrder = listOf(
            CrossServerComparisonCriterion.AudioCodec,
            CrossServerComparisonCriterion.AudioChannels,
            CrossServerComparisonCriterion.AudioBitrate,
            CrossServerComparisonCriterion.Resolution,
            CrossServerComparisonCriterion.Hdr,
            CrossServerComparisonCriterion.FrameRate,
            CrossServerComparisonCriterion.VideoBitrate,
            CrossServerComparisonCriterion.Delivery,
        )
        val preferences = CrossServerRecommendationPreferences(
            automaticServerRecommendationEnabled = false,
            mode = CrossServerRecommendationMode.Detailed,
            basicPreset = CrossServerRecommendationPreset.AudioQuality,
            detailedOrder = detailedOrder,
            hdrOrder = CrossServerHdrType.entries.reversed(),
            audioCodecOrder = CrossServerAudioCodec.entries.reversed(),
        )

        repository.setCrossServerRecommendationPreferences(preferences)
        val recreated = SettingsRepository(store, scope)

        assertEquals(preferences, recreated.crossServerRecommendationPreferences.value)
        assertEquals(false, recreated.aggregationEnabled.value)
    }

    @Test
    fun corruptRecommendationPreferencesFallsBackToDefaultAndContinuesLoadingMediaImageQuality() = runTest {
        val store = MemorySettingsStore()
        val raw = "{corrupt json"
        store.writeString(SettingsRepository.KeyCrossServerRecommendationPreferences, raw)
        store.writeString(SettingsRepository.KeyMediaImageQuality, MediaImageQuality.High.name)
        val logs = mutableListOf<Triple<LogLevel, String, Throwable?>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logs += Triple(level, tag, cause)
            }
        }

        val repository = SettingsRepository(
            store = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            logger = logger,
        )

        assertEquals(CrossServerRecommendationPreferences(), repository.crossServerRecommendationPreferences.value)
        assertEquals(MediaImageQuality.High, repository.mediaImageQuality.value)
        assertEquals(raw, store.readString(SettingsRepository.KeyCrossServerRecommendationPreferences))
        assertEquals(1, logs.size)
        assertEquals(LogLevel.Warning, logs.single().first)
        assertEquals("SettingsRepository", logs.single().second)
        assertTrue(logs.single().third is SerializationException)
    }

    @Test
    fun invalidEnumInRecommendationPreferencesFallsBackToDefaultWithoutOverwritingStoredValue() = runTest {
        val store = MemorySettingsStore()
        val raw = """{"mode":"UNKNOWN_MODE"}"""
        store.writeString(SettingsRepository.KeyCrossServerRecommendationPreferences, raw)
        store.writeString(SettingsRepository.KeyMediaImageQuality, MediaImageQuality.High.name)
        val logs = mutableListOf<Triple<LogLevel, String, Throwable?>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logs += Triple(level, tag, cause)
            }
        }

        val repository = SettingsRepository(
            store = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            logger = logger,
        )

        assertEquals(CrossServerRecommendationPreferences(), repository.crossServerRecommendationPreferences.value)
        assertEquals(MediaImageQuality.High, repository.mediaImageQuality.value)
        assertEquals(raw, store.readString(SettingsRepository.KeyCrossServerRecommendationPreferences))
        assertEquals(1, logs.size)
        assertEquals(LogLevel.Warning, logs.single().first)
        assertEquals("SettingsRepository", logs.single().second)
        assertTrue(logs.single().third is IllegalArgumentException)
    }

    private class MemorySettingsStore : SettingsStore {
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
}
