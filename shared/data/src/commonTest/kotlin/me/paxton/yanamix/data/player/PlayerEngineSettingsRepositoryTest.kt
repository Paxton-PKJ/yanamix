package me.paxton.yanamix.data.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerEngineSettingsRepositoryTest {

    @Test
    fun concurrentUpdateSettingsCallsPreserveBothFields() = runTest {
        val backing = mutableMapOf<String, String>()
        val firstReadEntered = CompletableDeferred<Unit>()
        val releaseFirstRead = CompletableDeferred<Unit>()
        var readCalls = 0
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                val n = ++readCalls
                if (n == 1) {
                    firstReadEntered.complete(Unit)
                    releaseFirstRead.await()
                }
                return backing[key]
            }
            override suspend fun writeString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealPlayerEngineSettingsRepository(store)

        val first = async { repo.updateSettings { it.copy(videoEnhancementMode = VideoEnhancementMode.Quality) } }
        firstReadEntered.await()
        val second = async { repo.updateSettings { it.copy(mpvOptionsText = "deband=yes") } }
        releaseFirstRead.complete(Unit)

        first.await()
        second.await()

        assertEquals(
            PlayerEngineSettings(
                videoEnhancementMode = VideoEnhancementMode.Quality,
                mpvOptionsText = "deband=yes",
            ),
            repo.getSettings(),
        )
    }

    @Test
    fun observeSettingsSerializesReadsSoSlowInitialReadNeverEmitsAfterNewerWrite() = runTest {
        val backing = mutableMapOf<String, String>()
        val firstReadEntered = CompletableDeferred<Unit>()
        val releaseFirstRead = CompletableDeferred<Unit>()
        var readCalls = 0
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                val n = ++readCalls
                val snapshot = backing[key]
                if (n == 1) {
                    firstReadEntered.complete(Unit)
                    releaseFirstRead.await()
                }
                return snapshot
            }
            override suspend fun writeString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealPlayerEngineSettingsRepository(store)
        val emissions = mutableListOf<PlayerEngineSettings>()
        val collector = launch {
            repo.observeSettings().take(2).toList(emissions)
        }
        firstReadEntered.await()
        repo.setSettings(PlayerEngineSettings(videoEnhancementMode = VideoEnhancementMode.Performance, mpvOptionsText = "vf=lavfi"))
        releaseFirstRead.complete(Unit)
        collector.join()
        advanceUntilIdle()

        assertEquals(2, emissions.size)
        assertEquals(VideoEnhancementMode.Off, emissions[0].videoEnhancementMode)
        assertEquals(VideoEnhancementMode.Performance, emissions[1].videoEnhancementMode)
        assertEquals("vf=lavfi", emissions[1].mpvOptionsText)
    }
}
