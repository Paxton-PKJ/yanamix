package me.paxton.yanamix.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import me.paxton.yanamix.data.cache.CacheClearResult
import me.paxton.yanamix.data.cache.CacheComponent
import me.paxton.yanamix.data.cache.CacheMaintenance
import me.paxton.yanamix.data.cache.CacheSizeMeasurement
import me.paxton.yanamix.data.cache.ClearableCacheSizeMeasurement
import me.paxton.yanamix.data.cache.UserContentSizeMeasurement
import me.paxton.yanamix.data.playback.PlaybackLanguageSettings
import me.paxton.yanamix.data.settings.FakeSettingsRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsStateHolderTest {
    @Test
    fun clearFailureAlwaysResetsBusyStateAndLogsSanitizedError() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = MemorySettingsStore()
        val logged = mutableListOf<Triple<LogLevel, String, String>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logged += Triple(level, tag, message)
            }
        }
        val maintenance = FakeCacheMaintenance(clearFailure = IllegalStateException("disk clear failed /secret/cache"))
        val holder = newHolder(store, maintenance, dispatcher, SettingsWriteErrors(logger))
        advanceUntilIdle()

        holder.clearCache()
        assertTrue(holder.content().isClearingCache)
        advanceUntilIdle()

        val content = holder.content()
        assertFalse(content.isClearingCache)
        assertEquals(presentOperationalError(OperationalErrorCode.CacheClearFailed), content.cacheClearError)
        assertFalse(content.cacheClearError.orEmpty().contains("disk clear failed"))
        assertFalse(content.cacheClearError.orEmpty().contains("/secret/cache"))

        val (level, tag, message) = logged.single()
        assertEquals(LogLevel.Error, level)
        assertEquals("SettingsStateHolder", tag)
        assertFalse("/secret/cache" in message)
    }

    @Test
    fun sizeFailureAfterSuccessfulClearAlsoResetsBusyAndExposesLocalizedError() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = MemorySettingsStore()
        val maintenance = FakeCacheMaintenance(measurementsBeforeFailure = 1)
        val holder = newHolder(store, maintenance, dispatcher)
        advanceUntilIdle()

        holder.clearCache()
        advanceUntilIdle()

        val content = holder.content()
        assertFalse(content.isClearingCache)
        assertEquals(1, maintenance.clearCalls)
        assertEquals(presentOperationalError(OperationalErrorCode.CacheClearFailed), content.cacheClearError)
        assertFalse(content.cacheClearError.orEmpty().contains("measure failed"))
    }

    @Test
    fun successfulClearRefreshesMeasuredSizeAndClearsPreviousError() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = MemorySettingsStore()
        val maintenance = FakeCacheMaintenance()
        val holder = newHolder(store, maintenance, dispatcher)
        advanceUntilIdle()

        holder.clearCache()
        advanceUntilIdle()

        val content = holder.content()
        assertFalse(content.isClearingCache)
        assertEquals(30L, content.cacheSize.clearable.totalBytes)
        assertEquals(9L, content.cacheSize.userContent.totalBytes)
        assertEquals(39L, content.cacheSize.totalBytes)
        assertEquals(null, content.cacheClearError)
    }

    @Test
    fun initialMeasurementCannotOverwritePostClearMeasurement() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val initialStarted = CompletableDeferred<Unit>()
        val releaseInitial = CompletableDeferred<Unit>()
        val initialMeasurement = measurement(clearableBytes = 100L, userContentBytes = 10L)
        val postClearMeasurement = measurement(clearableBytes = 20L, userContentBytes = 10L)
        val store = MemorySettingsStore()
        store.writeString(PlaybackLanguageSettings.preferredAudioLanguageKey, "ja")
        store.writeString(PlaybackLanguageSettings.preferredSubtitleLanguageKey, "zh-CN")
        val maintenance = object : CacheMaintenance {
            private var measureCalls = 0

            override suspend fun clearAll(): CacheClearResult = CacheClearResult(CacheComponent.entries.toSet())

            override suspend fun measure(): CacheSizeMeasurement {
                measureCalls++
                return if (measureCalls == 1) {
                    initialStarted.complete(Unit)
                    releaseInitial.await()
                    initialMeasurement
                } else {
                    postClearMeasurement
                }
            }
        }
        val holder = newHolder(store, maintenance, dispatcher)
        runCurrent()
        initialStarted.await()

        holder.clearCache()
        runCurrent()
        releaseInitial.complete(Unit)
        advanceUntilIdle()

        val content = holder.content()
        assertEquals(postClearMeasurement, content.cacheSize)
        assertEquals("ja", content.preferredAudioLanguage)
        assertEquals("zh-CN", content.preferredSubtitleLanguage)
    }

    @Test
    fun earlyLanguageSelectionIsNotOverwrittenByLateInitialRead() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val audioReadStarted = CompletableDeferred<Unit>()
        val releaseAudioRead = CompletableDeferred<Unit>()
        val backing = mutableMapOf(
            PlaybackLanguageSettings.preferredAudioLanguageKey to "ja",
            PlaybackLanguageSettings.preferredSubtitleLanguageKey to "zh-CN",
        )
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                val snapshot = backing[key]
                if (key == PlaybackLanguageSettings.preferredAudioLanguageKey) {
                    audioReadStarted.complete(Unit)
                    releaseAudioRead.await()
                }
                return snapshot
            }
            override suspend fun writeString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val holder = SettingsStateHolder(
            settingsStore = store,
            settingsRepository = FakeSettingsRepository(),
            cacheMaintenance = FakeCacheMaintenance(),
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
        )
        runCurrent()
        audioReadStarted.await()

        holder.selectPreferredAudioLanguage("en")
        releaseAudioRead.complete(Unit)
        advanceUntilIdle()

        val content = holder.content()
        assertEquals("en", content.preferredAudioLanguage)
        assertEquals("zh-CN", content.preferredSubtitleLanguage)
        assertEquals("en", backing[PlaybackLanguageSettings.preferredAudioLanguageKey])
    }

    @Test
    fun playbackLanguageReadFailureReportsReadErrorWithoutCrashing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                if (key == PlaybackLanguageSettings.preferredAudioLanguageKey) {
                    throw IllegalStateException("storage unavailable /secret/settings.db")
                }
                return null
            }
            override suspend fun writeString(key: String, value: String?) = Unit
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val logged = mutableListOf<Triple<LogLevel, String, String>>()
        val writeFailures = mutableListOf<Throwable>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logged += Triple(level, tag, message)
            }
        }
        val holder = SettingsStateHolder(
            settingsStore = store,
            settingsRepository = FakeSettingsRepository(),
            cacheMaintenance = FakeCacheMaintenance(),
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
            writeErrors = SettingsWriteErrors(logger) { writeFailures += it },
        )
        advanceUntilIdle()

        assertEquals(null, holder.content().preferredAudioLanguage)
        assertTrue(writeFailures.isEmpty())
        val (level, tag, message) = logged.single()
        assertEquals(LogLevel.Error, level)
        assertEquals("SettingsStateHolder", tag)
        assertTrue("设置读取失败" in message)
        assertFalse("/secret/settings.db" in message)
    }

    @Test
    fun initialMeasurementFailureWritesCacheMeasureErrorNotCacheClearError() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = MemorySettingsStore()
        val logged = mutableListOf<Triple<LogLevel, String, String>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logged += Triple(level, tag, message)
            }
        }
        val maintenance = FakeCacheMaintenance(measurementsBeforeFailure = 0)
        val holder = newHolder(store, maintenance, dispatcher, SettingsWriteErrors(logger))
        advanceUntilIdle()

        val content = holder.content()
        assertEquals(presentOperationalError(OperationalErrorCode.CacheMeasureFailed), content.cacheMeasureError)
        assertFalse(content.cacheMeasureError.orEmpty().contains("measure failed"))
        assertEquals(null, content.cacheClearError)
        assertEquals(1, logged.size)
        assertEquals(LogLevel.Error, logged.single().first)
    }

    @Test
    fun retryMeasureCacheRecoversAndGuardsAgainstStaleFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = MemorySettingsStore()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val recoveredMeasurement = measurement(clearableBytes = 64L, userContentBytes = 16L)
        var calls = 0
        val maintenance = object : CacheMaintenance {
            override suspend fun clearAll(): CacheClearResult = CacheClearResult(CacheComponent.entries.toSet())
            override suspend fun measure(): CacheSizeMeasurement {
                calls++
                return when (calls) {
                    1 -> error("initial disk error")
                    2 -> {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                        error("stale retry error")
                    }
                    else -> recoveredMeasurement
                }
            }
        }
        val holder = newHolder(store, maintenance, dispatcher)
        advanceUntilIdle()
        assertEquals(
            presentOperationalError(OperationalErrorCode.CacheMeasureFailed),
            holder.content().cacheMeasureError,
        )
        assertFalse(holder.content().cacheMeasureError.orEmpty().contains("initial disk error"))

        // Start a slow retry that will fail, then supersede it with a newer retry that succeeds.
        holder.retryMeasureCache()
        runCurrent()
        firstStarted.await()

        holder.retryMeasureCache()
        runCurrent()
        releaseFirst.complete(Unit)
        advanceUntilIdle()

        val content = holder.content()
        assertEquals(recoveredMeasurement, content.cacheSize)
        assertEquals(null, content.cacheMeasureError)
        assertEquals(null, content.cacheClearError)
    }

    @Test
    fun dismissCacheMeasureErrorAndDismissCacheClearErrorClearOnlyTargetField() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = MemorySettingsStore()
        val maintenance = FakeCacheMaintenance(
            clearFailure = IllegalStateException("clear error"),
            measurementsBeforeFailure = 0,
        )
        val holder = newHolder(store, maintenance, dispatcher)
        advanceUntilIdle()
        holder.clearCache()
        advanceUntilIdle()

        assertNotNull(holder.content().cacheMeasureError)
        assertNotNull(holder.content().cacheClearError)

        holder.dismissCacheMeasureError()
        assertEquals(null, holder.content().cacheMeasureError)
        assertNotNull(holder.content().cacheClearError)

        holder.dismissCacheClearError()
        assertEquals(null, holder.content().cacheMeasureError)
        assertEquals(null, holder.content().cacheClearError)
    }

    private fun newHolder(
        store: MemorySettingsStore,
        maintenance: CacheMaintenance,
        dispatcher: TestDispatcher,
        writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
    ): SettingsStateHolder = SettingsStateHolder(
        settingsStore = store,
        settingsRepository = FakeSettingsRepository(),
        cacheMaintenance = maintenance,
        scope = TestScope(dispatcher),
        ioDispatcher = dispatcher,
        writeErrors = writeErrors,
    )

    private fun SettingsStateHolder.content(): SettingsUiState.Content = state.value as SettingsUiState.Content

    private fun measurement(clearableBytes: Long, userContentBytes: Long): CacheSizeMeasurement = CacheSizeMeasurement(
        clearable = ClearableCacheSizeMeasurement(
            sqlDatabaseBytes = clearableBytes,
            imageDiskBytes = 0L,
            playerDiskBytes = 0L,
            serverCardDetailsBytes = 0L,
        ),
        userContent = UserContentSizeMeasurement(
            danmakuFontBytes = userContentBytes,
            iconPackBytes = 0L,
        ),
    )

    private class FakeCacheMaintenance(
        private val clearFailure: Throwable? = null,
        private val measurementsBeforeFailure: Int? = null,
    ) : CacheMaintenance {
        var clearCalls = 0
        private var measureCalls = 0

        override suspend fun clearAll(): CacheClearResult {
            clearCalls++
            clearFailure?.let { throw it }
            return CacheClearResult(CacheComponent.entries.toSet())
        }

        override suspend fun measure(): CacheSizeMeasurement {
            measureCalls++
            if (measurementsBeforeFailure != null && measureCalls > measurementsBeforeFailure) {
                error("measure failed")
            }
            return CacheSizeMeasurement(
                clearable = ClearableCacheSizeMeasurement(
                    sqlDatabaseBytes = 10L,
                    imageDiskBytes = 20L,
                    playerDiskBytes = 0L,
                    serverCardDetailsBytes = 0L,
                ),
                userContent = UserContentSizeMeasurement(
                    danmakuFontBytes = 4L,
                    iconPackBytes = 5L,
                ),
            )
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
    }
}

