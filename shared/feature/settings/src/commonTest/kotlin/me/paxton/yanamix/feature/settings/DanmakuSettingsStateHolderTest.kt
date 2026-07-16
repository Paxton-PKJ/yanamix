package me.paxton.yanamix.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.RealDanmakuSettingsRepository
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.storage.TokenStore

@OptIn(ExperimentalCoroutinesApi::class)
class DanmakuSettingsStateHolderTest {
    @Test
    fun toggleEnabledPreservesPlayerOwnedConfigFields() = runTest {
        val repository = FakeDanmakuSettingsRepository(
            initialConfig = DanmakuConfig(
                enabled = true,
                opacity = 0.42f,
                speed = 1.5f,
                bold = true,
            ),
        )
        val holder = newHolder(repository)
        advanceUntilIdle()

        holder.toggleEnabled(false)
        advanceUntilIdle()

        val persisted = repository.getConfig()
        assertFalse(persisted.enabled)
        assertEquals(0.42f, persisted.opacity)
        assertEquals(1.5f, persisted.speed)
        assertTrue(persisted.bold)
    }

    @Test
    fun compatibleSourcesWithSameProviderIdAreUpdatedIndividually() = runTest {
        val first = compatibleSource(name = "重复源", address = "https://same.example")
        val second = first.copy()
        val repository = FakeDanmakuSettingsRepository(initialSources = listOf(first, second))
        val holder = newHolder(repository)
        advanceUntilIdle()

        holder.toggleSource(index = 1, enabled = false)
        advanceUntilIdle()

        val afterToggle = repository.getSources()
        assertFalse(afterToggle[1].enabled)
        assertTrue(afterToggle[2].enabled)

        holder.deleteSource(index = 2)
        advanceUntilIdle()

        val afterDelete = repository.getSources()
        assertEquals(2, afterDelete.size)
        assertFalse(afterDelete[1].enabled)

        holder.deleteSource(index = 0)
        advanceUntilIdle()
        assertTrue(
            repository.getSources().any {
                it.providerId == RealDanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID
            },
        )
    }

    private fun TestScope.newHolder(
        repository: FakeDanmakuSettingsRepository,
    ): DanmakuSettingsStateHolder {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return DanmakuSettingsStateHolder(
            danmakuSettingsRepository = repository,
            danmakuFontStore = FakeFontStore,
            tokenStore = MemoryTokenStore(),
            scope = TestScope(dispatcher),
        )
    }

    private fun compatibleSource(name: String, address: String) = DanmakuSourceEntry(
        providerId = "dandanplay-compatible",
        name = name,
        enabled = true,
        address = address,
    )

    private object FakeFontStore : DanmakuFontStore {
        override suspend fun saveFont(fileName: String, bytes: ByteArray) = Unit
        override suspend fun deleteFont(fileName: String) = Unit
        override fun fontFile(fileName: String): FileRef = FileRef(fileName)
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()

        override suspend fun read(key: String): String? = values[key]

        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
