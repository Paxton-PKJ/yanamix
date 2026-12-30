package me.paxton.yanamix.feature.settings

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppDisplayLanguageSelection
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsDisplayLanguageStateHolderTest {

    @AfterTest
    fun tearDown() {
        AppLanguageSettings.updateCurrentDisplayLanguage(AppDisplayLanguage.SimplifiedChinese)
    }

    @Test
    fun observesRepositoryLanguageAndPersistsExplicitAndSystemSelections() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = MemorySettingsStore()
        val provider = object : SystemLanguageProvider {
            override fun currentLanguageTag(): String = "zh-CN"
        }
        val repository = SettingsRepository(
            store = store,
            scope = TestScope(dispatcher),
            systemLanguageProvider = provider,
        )
        val holder = SettingsStateHolder(
            settingsStore = store,
            settingsRepository = repository,
            cacheMaintenance = EmptyCacheMaintenance,
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
            writeErrors = SettingsWriteErrors(onFailure = { throw it }),
        )
        advanceUntilIdle()

        val initial = assertIs<SettingsUiState.Content>(holder.state.value)
        assertEquals(AppDisplayLanguageSelection.SystemDefault, initial.appDisplayLanguageSelection)
        assertEquals(AppDisplayLanguage.SimplifiedChinese, initial.appDisplayLanguage)

        holder.selectAppDisplayLanguage(AppDisplayLanguageSelection.Explicit(AppDisplayLanguage.English))
        advanceUntilIdle()

        val switched = assertIs<SettingsUiState.Content>(holder.state.value)
        assertEquals(AppDisplayLanguageSelection.Explicit(AppDisplayLanguage.English), switched.appDisplayLanguageSelection)
        assertEquals(AppDisplayLanguage.English, switched.appDisplayLanguage)
        assertEquals("en", store.readString(SettingsRepository.KeyAppDisplayLanguage))

        holder.selectAppDisplayLanguage(AppDisplayLanguageSelection.SystemDefault)
        advanceUntilIdle()

        val restored = assertIs<SettingsUiState.Content>(holder.state.value)
        assertEquals(AppDisplayLanguageSelection.SystemDefault, restored.appDisplayLanguageSelection)
        assertEquals(AppDisplayLanguage.SimplifiedChinese, restored.appDisplayLanguage)
        assertEquals("system", store.readString(SettingsRepository.KeyAppDisplayLanguage))
    }

    private object EmptyCacheMaintenance : CacheMaintenance {
        override suspend fun measure(): CacheSizeMeasurement = CacheSizeMeasurement(
            clearable = ClearableCacheSizeMeasurement(0L, 0L, 0L, 0L),
            userContent = UserContentSizeMeasurement(0L, 0L),
        )

        override suspend fun clearAll(): CacheClearResult = CacheClearResult(CacheComponent.entries.toSet())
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
