package me.paxton.yanamix.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheClearResult
import me.paxton.yanamix.data.cache.CacheComponent
import me.paxton.yanamix.data.cache.CacheMaintenance
import me.paxton.yanamix.data.cache.CacheSizeMeasurement
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.platform.api.storage.SettingsStore

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsStateHolderTest {
    @Test
    fun clearFailureAlwaysResetsBusyStateAndExposesCause() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = MemorySettingsStore()
        val maintenance = FakeCacheMaintenance(clearFailure = IllegalStateException("disk clear failed"))
        val holder = newHolder(store, maintenance, dispatcher)
        advanceUntilIdle()

        holder.clearCache()
        assertTrue(holder.content().isClearingCache)
        advanceUntilIdle()

        val content = holder.content()
        assertFalse(content.isClearingCache)
        assertNotNull(content.cacheClearError)
        assertTrue(content.cacheClearError.contains("disk clear failed"))
    }

    @Test
    fun sizeFailureAfterSuccessfulClearAlsoResetsBusyAndExposesCause() = runTest {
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
        assertTrue(content.cacheClearError.orEmpty().contains("measure failed"))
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
        assertEquals(30L, content.cacheSizeBytes)
        assertEquals(null, content.cacheClearError)
    }

    private fun newHolder(
        store: MemorySettingsStore,
        maintenance: CacheMaintenance,
        dispatcher: TestDispatcher,
    ): SettingsStateHolder = SettingsStateHolder(
        settingsStore = store,
        settingsRepository = SettingsRepository(store, TestScope(dispatcher)),
        cacheMaintenance = maintenance,
        scope = TestScope(dispatcher),
        ioDispatcher = dispatcher,
    )

    private fun SettingsStateHolder.content(): SettingsUiState.Content = state.value as SettingsUiState.Content

    private class FakeCacheMaintenance(
        private val clearFailure: Throwable? = null,
        private val measurementsBeforeFailure: Int? = null,
    ) : CacheMaintenance {
        var clearCalls = 0
        private var measureCalls = 0

        override fun clearAll(): CacheClearResult {
            clearCalls++
            clearFailure?.let { throw it }
            return CacheClearResult(CacheComponent.entries.toSet())
        }

        override fun measure(): CacheSizeMeasurement {
            measureCalls++
            if (measurementsBeforeFailure != null && measureCalls > measurementsBeforeFailure) {
                error("measure failed")
            }
            return CacheSizeMeasurement(sqlDatabaseBytes = 10L, imageDiskBytes = 20L)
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

