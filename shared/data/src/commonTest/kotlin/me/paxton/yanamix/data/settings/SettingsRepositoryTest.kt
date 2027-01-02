package me.paxton.yanamix.data.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
import me.paxton.yanamix.platform.api.storage.SettingsStoreEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
            val repository = RealSettingsRepository(store, scope)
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

        val repository = RealSettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(ThemeMode.Dark, repository.themeMode.value)
        assertEquals("dark", store.readString(SettingsRepository.KeyThemeMode))
        // 迁移后保留旧键以便回滚，见 ADR-0031 §6。
        assertEquals(true, store.readBoolean(SettingsRepository.LegacyKeyDarkTheme))
    }

    @Test
    fun legacyDarkThemeFalseMigratesToLightMode() = runTest {
        val store = MemorySettingsStore()
        store.writeBoolean(SettingsRepository.LegacyKeyDarkTheme, false)

        val repository = RealSettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(ThemeMode.Light, repository.themeMode.value)
    }

    @Test
    fun firstLaunchWithoutAnyKeyDefaultsToAuto() = runTest {
        val store = MemorySettingsStore()

        val repository = RealSettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(ThemeMode.Auto, repository.themeMode.value)
        assertNull(store.readString(SettingsRepository.KeyThemeMode))
    }

    @Test
    fun existingThemeModeKeyIsNotOverwrittenByLegacyMigration() = runTest {
        val store = MemorySettingsStore()
        store.writeString(SettingsRepository.KeyThemeMode, "light")
        store.writeBoolean(SettingsRepository.LegacyKeyDarkTheme, true)

        val repository = RealSettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(ThemeMode.Light, repository.themeMode.value)
    }

    @Test
    fun setThemeModePersistsAndUpdatesFlow() = runTest {
        val store = MemorySettingsStore()
        val repository = RealSettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        repository.setThemeMode(ThemeMode.Dark)

        assertEquals(ThemeMode.Dark, repository.themeMode.value)
        assertEquals("dark", store.readString(SettingsRepository.KeyThemeMode))
    }

    @Test
    fun selectPaletteDisablesDynamicColorAndPersistsBoth() = runTest {
        val store = MemorySettingsStore()
        store.writeBoolean(SettingsRepository.KeyDynamicColorEnabled, true)
        val repository = RealSettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        repository.selectPalette(ThemePalette.Green)

        assertEquals(ThemePalette.Green, repository.selectedPalette.value)
        assertEquals(false, repository.dynamicColorEnabled.value)
        assertEquals(false, store.readBoolean(SettingsRepository.KeyDynamicColorEnabled))
        assertEquals("Green", store.readString(SettingsRepository.KeySelectedPalette))
    }

    @Test
    fun setAmoledBlackPersistsAndUpdatesFlow() = runTest {
        val store = MemorySettingsStore()
        val repository = RealSettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        repository.setAmoledBlack(true)

        assertEquals(true, repository.amoledBlack.value)
        assertEquals(true, store.readBoolean(SettingsRepository.KeyAmoledBlack))
    }

    @Test
    fun mediaImageQualityDefaultsToMediumWhenNoKey() = runTest {
        val store = MemorySettingsStore()
        val repository = RealSettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(MediaImageQuality.Medium, repository.mediaImageQuality.value)
        assertNull(store.readString(SettingsRepository.KeyMediaImageQuality))
    }

    @Test
    fun setMediaImageQualityPersistsAndUpdatesFlow() = runTest {
        val store = MemorySettingsStore()
        val repository = RealSettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        repository.setMediaImageQuality(MediaImageQuality.High)

        assertEquals(MediaImageQuality.High, repository.mediaImageQuality.value)
        assertEquals("High", store.readString(SettingsRepository.KeyMediaImageQuality))
    }

    @Test
    fun recommendationPreferencesDefaultIndependentlyFromAggregationMasterSwitch() = runTest {
        val store = MemorySettingsStore()
        store.writeBoolean(SettingsRepository.KeyAggregationEnabled, false)

        val repository = RealSettingsRepository(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(false, repository.aggregationEnabled.value)
        assertEquals(CrossServerRecommendationPreferences(), repository.crossServerRecommendationPreferences.value)
        assertNull(store.readString(SettingsRepository.KeyCrossServerRecommendationPreferences))
    }

    @Test
    fun recommendationPreferenceSnapshotSurvivesRepositoryRecreation() = runTest {
        val store = MemorySettingsStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val repository = RealSettingsRepository(store, scope)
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
        val recreated = RealSettingsRepository(store, scope)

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

        val repository = RealSettingsRepository(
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

        val repository = RealSettingsRepository(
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

    @Test
    fun suspendedLoadFromStoreHoldsWriteMutexAndPreservesConcurrentWritesAndLegacyMigration() = runTest {
        val backing = MemorySettingsStore()
        backing.writeBoolean(SettingsRepository.LegacyKeyDarkTheme, true)
        backing.writeString(SettingsRepository.KeyMediaImageQuality, MediaImageQuality.Low.name)

        val enteredRead = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        var gatedOnce = false
        val gatedStore = object : SettingsStore by backing {
            override suspend fun readString(key: String): String? {
                if (key == SettingsRepository.KeyThemeMode && !gatedOnce) {
                    gatedOnce = true
                    enteredRead.complete(Unit)
                    releaseRead.await()
                }
                return backing.readString(key)
            }
        }

        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val repository = RealSettingsRepository(gatedStore, scope)
            assertTrue(enteredRead.isCompleted, "Startup load must enter suspended readString")

            val themeWrite = launch { repository.setThemeMode(ThemeMode.Light) }
            val qualityWrite = launch { repository.setMediaImageQuality(MediaImageQuality.High) }
            runCurrent()

            assertFalse(themeWrite.isCompleted, "setThemeMode must wait for writeMutex held by loadFromStore")
            assertFalse(qualityWrite.isCompleted, "setMediaImageQuality must wait for writeMutex held by loadFromStore")

            releaseRead.complete(Unit)
            runCurrent()

            assertTrue(themeWrite.isCompleted)
            assertTrue(qualityWrite.isCompleted)
            repository.awaitLoaded()

            assertEquals(ThemeMode.Light, repository.themeMode.value)
            assertEquals("light", backing.readString(SettingsRepository.KeyThemeMode))
            assertEquals(MediaImageQuality.High, repository.mediaImageQuality.value)
            assertEquals(MediaImageQuality.High.name, backing.readString(SettingsRepository.KeyMediaImageQuality))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun awaitLoadedSuspendsUntilHydrationCompletes() = runTest {
        val backing = MemorySettingsStore()
        backing.writeString(SettingsRepository.KeyMediaImageQuality, MediaImageQuality.High.name)
        backing.writeString(SettingsRepository.KeyThemeMode, "dark")

        val enteredRead = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val gatedStore = object : SettingsStore by backing {
            override suspend fun readString(key: String): String? {
                if (key == SettingsRepository.KeyMediaImageQuality) {
                    enteredRead.complete(Unit)
                    releaseRead.await()
                }
                return backing.readString(key)
            }
        }

        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val repository = RealSettingsRepository(gatedStore, scope)
            assertTrue(enteredRead.isCompleted)
            assertEquals(MediaImageQuality.Default, repository.mediaImageQuality.value)

            val awaited = async { repository.awaitLoaded() }
            runCurrent()
            assertFalse(awaited.isCompleted, "awaitLoaded must suspend while SettingsStore reads are in flight")

            releaseRead.complete(Unit)
            runCurrent()

            assertTrue(awaited.isCompleted, "awaitLoaded must resume once hydration finishes")
            awaited.await()
            assertEquals(MediaImageQuality.High, repository.mediaImageQuality.value)
            assertEquals(ThemeMode.Dark, repository.themeMode.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun awaitLoadedCancelsWhenClosedBeforeCompletion() = runTest {
        val enteredRead = CompletableDeferred<Unit>()
        val store = object : SettingsStore by MemorySettingsStore() {
            override suspend fun readString(key: String): String? {
                enteredRead.complete(Unit)
                awaitCancellation()
            }
        }

        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val repository = RealSettingsRepository(store, scope)
            assertTrue(enteredRead.isCompleted)

            val awaited = async { repository.awaitLoaded() }
            runCurrent()
            assertFalse(awaited.isCompleted)

            repository.close()
            runCurrent()

            assertFailsWith<CancellationException> {
                awaited.await()
            }
            assertFailsWith<CancellationException> {
                repository.awaitLoaded()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun recoverableReadErrorOnIndividualSettingCompletesAwaitLoadedAndContinuesLoadingRemainingKeys() = runTest {
        val backing = MemorySettingsStore()
        backing.writeString(SettingsRepository.KeyMediaImageQuality, MediaImageQuality.High.name)
        backing.writeString(SettingsRepository.KeyThemeMode, "dark")
        val logs = mutableListOf<Triple<LogLevel, String, Throwable?>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logs += Triple(level, tag, cause)
            }
        }
        val failingStore = object : SettingsStore by backing {
            override suspend fun readBoolean(key: String): Boolean? {
                if (key == SettingsRepository.KeyDynamicColorEnabled) {
                    throw IllegalArgumentException("Corrupted boolean for $key")
                }
                return backing.readBoolean(key)
            }
        }

        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val repository = RealSettingsRepository(failingStore, scope, logger = logger)
            repository.awaitLoaded()

            assertEquals(false, repository.dynamicColorEnabled.value)
            assertEquals(ThemeMode.Dark, repository.themeMode.value)
            assertEquals(MediaImageQuality.High, repository.mediaImageQuality.value)
            assertEquals(1, logs.size)
            assertEquals(LogLevel.Warning, logs.single().first)
            assertEquals("SettingsRepository", logs.single().second)
            assertTrue(logs.single().third is IllegalArgumentException)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun selectPaletteWritesAtomicallyAndLeavesStorageAndFlowsUnchangedOnBatchFailure() = runTest {
        val backing = MemorySettingsStore()
        backing.writeString(SettingsRepository.KeySelectedPalette, ThemePalette.Blue.name)
        backing.writeBoolean(SettingsRepository.KeyDynamicColorEnabled, true)

        var batchCalls = 0
        var singleWrites = 0
        var failNextBatch = true
        val atomicStore = object : SettingsStore {
            override suspend fun readString(key: String): String? = backing.readString(key)
            override suspend fun writeString(key: String, value: String?) {
                singleWrites++
                backing.writeString(key, value)
            }
            override suspend fun readBoolean(key: String): Boolean? = backing.readBoolean(key)
            override suspend fun writeBoolean(key: String, value: Boolean?) {
                singleWrites++
                backing.writeBoolean(key, value)
            }
            override suspend fun writeBatch(entries: List<SettingsStoreEntry>) {
                batchCalls++
                if (failNextBatch) {
                    throw IllegalStateException("batch commit failed")
                }
                backing.writeBatch(entries)
            }
        }

        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val repository = RealSettingsRepository(atomicStore, scope)
            repository.awaitLoaded()

            assertFailsWith<IllegalStateException> {
                repository.selectPalette(ThemePalette.Green)
            }

            assertEquals(1, batchCalls)
            assertEquals(0, singleWrites, "selectPalette must commit both keys via writeBatch")
            assertEquals(ThemePalette.Blue, repository.selectedPalette.value)
            assertEquals(true, repository.dynamicColorEnabled.value)
            assertEquals(ThemePalette.Blue.name, backing.readString(SettingsRepository.KeySelectedPalette))
            assertEquals(true, backing.readBoolean(SettingsRepository.KeyDynamicColorEnabled))

            failNextBatch = false
            repository.selectPalette(ThemePalette.Green)
            assertEquals(2, batchCalls)
            assertEquals(0, singleWrites)
            assertEquals(ThemePalette.Green, repository.selectedPalette.value)
            assertEquals(false, repository.dynamicColorEnabled.value)
            assertEquals(ThemePalette.Green.name, backing.readString(SettingsRepository.KeySelectedPalette))
            assertEquals(false, backing.readBoolean(SettingsRepository.KeyDynamicColorEnabled))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun revertFrostedPreviewsRestoresLastPersistedValues() = runTest {
        val store = MemorySettingsStore()
        store.writeString(SettingsRepository.KeyFrostedContentScrimAlpha, "0.4")
        store.writeString(SettingsRepository.KeyFrostedSidebarScrimAlpha, "0.6")
        store.writeString(SettingsRepository.KeyFrostedBackdropBlurDp, "32.0")

        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val repository = RealSettingsRepository(store, scope)
            repository.awaitLoaded()

            repository.previewFrostedContentScrimAlpha(0.8f)
            repository.previewFrostedSidebarScrimAlpha(0.9f)
            repository.previewFrostedBackdropBlurDp(80f)
            assertEquals(0.8f, repository.frostedContentScrimAlpha.value)
            assertEquals(0.9f, repository.frostedSidebarScrimAlpha.value)
            assertEquals(80f, repository.frostedBackdropBlurDp.value)

            repository.revertFrostedContentScrimAlphaPreview()
            repository.revertFrostedSidebarScrimAlphaPreview()
            repository.revertFrostedBackdropBlurDpPreview()

            assertEquals(0.4f, repository.frostedContentScrimAlpha.value)
            assertEquals(0.6f, repository.frostedSidebarScrimAlpha.value)
            assertEquals(32f, repository.frostedBackdropBlurDp.value)
        } finally {
            scope.cancel()
        }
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

        override suspend fun writeBatch(entries: List<SettingsStoreEntry>) {
            entries.forEach { entry ->
                when (entry) {
                    is SettingsStoreEntry.StringEntry -> {
                        val value = entry.value
                        if (value == null) strings.remove(entry.key) else strings[entry.key] = value
                    }
                    is SettingsStoreEntry.BooleanEntry -> {
                        val value = entry.value
                        if (value == null) booleans.remove(entry.key) else booleans[entry.key] = value
                    }
                }
            }
        }
    }
}
