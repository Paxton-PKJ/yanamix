package me.paxton.yanamix.data.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppDisplayLanguageSelection
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsRepositoryDisplayLanguageTest {

    @AfterTest
    fun tearDown() {
        AppLanguageSettings.updateCurrentDisplayLanguage(AppDisplayLanguage.SimplifiedChinese)
    }

    @Test
    fun defaultsToSystemDefaultAndResolvesViaSystemLanguageProvider() = runTest {
        val store = InMemorySettingsStore()
        val provider = MutableSystemLanguageProvider("ja-JP")
        val repository = SettingsRepository(
            store = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            systemLanguageProvider = provider,
        )

        assertEquals(AppDisplayLanguageSelection.SystemDefault, repository.appDisplayLanguageSelection.value)
        assertEquals(AppDisplayLanguage.Japanese, repository.resolvedDisplayLanguage.value)
    }

    @Test
    fun persistsExplicitSelectionAndHydratesAcrossInstances() = runTest {
        val store = InMemorySettingsStore()
        val provider = MutableSystemLanguageProvider("zh-CN")
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val repository = SettingsRepository(
            store = store,
            scope = scope,
            systemLanguageProvider = provider,
        )

        assertEquals(AppDisplayLanguage.SimplifiedChinese, repository.resolvedDisplayLanguage.value)

        repository.setAppDisplayLanguageSelection(AppDisplayLanguageSelection.Explicit(AppDisplayLanguage.English))
        assertEquals(AppDisplayLanguageSelection.Explicit(AppDisplayLanguage.English), repository.appDisplayLanguageSelection.value)
        assertEquals(AppDisplayLanguage.English, repository.resolvedDisplayLanguage.value)
        assertEquals("en", store.readString(SettingsRepository.KeyAppDisplayLanguage))

        val reloaded = SettingsRepository(
            store = store,
            scope = scope,
            systemLanguageProvider = provider,
        )
        assertEquals(AppDisplayLanguageSelection.Explicit(AppDisplayLanguage.English), reloaded.appDisplayLanguageSelection.value)
        assertEquals(AppDisplayLanguage.English, reloaded.resolvedDisplayLanguage.value)
    }

    @Test
    fun switchingBackToSystemDefaultTracksSystemLanguageChanges() = runTest {
        val store = InMemorySettingsStore()
        val provider = MutableSystemLanguageProvider("en-US")
        val repository = SettingsRepository(
            store = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            systemLanguageProvider = provider,
        )

        repository.setAppDisplayLanguageSelection(AppDisplayLanguageSelection.Explicit(AppDisplayLanguage.French))
        assertEquals(AppDisplayLanguage.French, repository.resolvedDisplayLanguage.value)

        repository.setAppDisplayLanguageSelection(AppDisplayLanguageSelection.SystemDefault)
        assertEquals("system", store.readString(SettingsRepository.KeyAppDisplayLanguage))
        assertEquals(AppDisplayLanguage.English, repository.resolvedDisplayLanguage.value)

        provider.tag = "zh-Hant-TW"
        repository.refreshSystemDisplayLanguage()
        assertEquals(AppDisplayLanguage.TraditionalChinese, repository.resolvedDisplayLanguage.value)
    }

    private class MutableSystemLanguageProvider(var tag: String) : SystemLanguageProvider {
        override fun currentLanguageTag(): String = tag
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
}
