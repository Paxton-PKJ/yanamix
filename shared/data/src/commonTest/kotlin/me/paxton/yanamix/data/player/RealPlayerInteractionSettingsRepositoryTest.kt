package me.paxton.yanamix.data.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore

@OptIn(ExperimentalCoroutinesApi::class)
class RealPlayerInteractionSettingsRepositoryTest {

    private data class LogRecord(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    private fun recordingLogger(entries: MutableList<LogRecord>): AppLogger = object : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += LogRecord(level, tag, message, cause, context)
        }
    }

    private class MemorySettingsStore : SettingsStore {
        val values = mutableMapOf<String, String>()
        val writes = mutableListOf<Pair<String, String?>>()

        override suspend fun readString(key: String): String? = values[key]
        override suspend fun writeString(key: String, value: String?) {
            writes += key to value
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = values[key]?.toBooleanStrictOrNull()
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) values.remove(key) else values[key] = value.toString()
        }
    }

    @Test
    fun unsetStoreReturnsDefaultsAndRoundTripsUpdates() = runTest {
        val store = MemorySettingsStore()
        val repo = RealPlayerInteractionSettingsRepository(store)
        assertEquals(PlayerInteractionConfig(), repo.getConfig())

        val updated = repo.updateConfig { it.copy(showBufferSpeed = true, longPressSpeedMultiplier = 3.0f) }
        assertTrue(updated.showBufferSpeed)
        assertEquals(3.0f, updated.longPressSpeedMultiplier)

        val second = repo.updateConfig { it.copy(showSystemTime = true) }
        assertTrue(second.showBufferSpeed)
        assertTrue(second.showSystemTime)
        assertEquals(3.0f, second.longPressSpeedMultiplier)
        assertEquals(PlayerAutoHideTimeout.Seconds3, second.autoHideTimeout)
        assertEquals(second, RealPlayerInteractionSettingsRepository(store).getConfig())
    }

    @Test
    fun autoHideTimeoutRoundTripsAcrossReloadsAndDefaultsForLegacyJson() = runTest {
        val store = MemorySettingsStore()
        // Legacy persisted payload without autoHideTimeout must default to Seconds3.
        store.writeString("player.interaction.config", """{"showLogo":false}""")
        val repo = RealPlayerInteractionSettingsRepository(store)
        val legacy = repo.getConfig()
        assertFalse(legacy.showLogo)
        assertEquals(PlayerAutoHideTimeout.Seconds3, legacy.autoHideTimeout)

        for (timeout in PlayerAutoHideTimeout.entries) {
            repo.updateConfig { it.copy(autoHideTimeout = timeout) }
            val reloaded = RealPlayerInteractionSettingsRepository(store).getConfig()
            assertEquals(timeout, reloaded.autoHideTimeout)
        }
    }

    @Test
    fun concurrentUpdateConfigCallsAreSerializedAndPreserveBothEdits() = runTest {
        val backing = mutableMapOf<String, String>()
        val firstReadEntered = CompletableDeferred<Unit>()
        val releaseFirstRead = CompletableDeferred<Unit>()
        var readCount = 0
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                val n = ++readCount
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
        val repo = RealPlayerInteractionSettingsRepository(store)

        val first = async { repo.updateConfig { it.copy(showBufferSpeed = true) } }
        firstReadEntered.await()
        val second = async { repo.updateConfig { it.copy(showSystemTime = true) } }
        releaseFirstRead.complete(Unit)

        first.await()
        second.await()

        val finalConfig = repo.getConfig()
        assertTrue(finalConfig.showBufferSpeed)
        assertTrue(finalConfig.showSystemTime)
    }

    @Test
    fun observeConfigSerializesReadsSoSlowInitialReadNeverEmitsAfterNewerWrite() = runTest {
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
        val repo = RealPlayerInteractionSettingsRepository(store)
        val emissions = mutableListOf<PlayerInteractionConfig>()
        val collector = launch {
            repo.observeConfig().take(2).toList(emissions)
        }
        firstReadEntered.await()
        repo.setConfig(PlayerInteractionConfig(showBufferSpeed = true))
        releaseFirstRead.complete(Unit)
        collector.join()
        advanceUntilIdle()

        assertEquals(2, emissions.size)
        assertFalse(emissions[0].showBufferSpeed)
        assertTrue(emissions[1].showBufferSpeed)
    }

    @Test
    fun observeConfigConvergesAfterWriteBurstDuringSlowRead() = runTest {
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
        val repo = RealPlayerInteractionSettingsRepository(store)
        val emissions = mutableListOf<PlayerInteractionConfig>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.observeConfig().toList(emissions)
        }
        firstReadEntered.await()
        runCurrent()
        repeat(70) { index ->
            repo.setConfig(PlayerInteractionConfig(longPressSpeedMultiplier = 1.0f + index * 0.1f))
        }
        releaseFirstRead.complete(Unit)
        runCurrent()

        assertEquals(repo.getConfig(), emissions.last())
        assertEquals(1.0f + 69 * 0.1f, emissions.last().longPressSpeedMultiplier)
    }

    @Test
    fun malformedJsonLogsSanitizedWarningPropagatesAndPreservesOriginalBytes() = runTest {
        val store = MemorySettingsStore()
        val secretSnippet = "secret-interaction-token-9876"
        val raw = """{"showBufferSpeed":true,"secret":"$secretSnippet","broken":"""
        store.writeString("player.interaction.config", raw)
        store.writes.clear()

        val logs = mutableListOf<LogRecord>()
        val repo = RealPlayerInteractionSettingsRepository(store, logger = recordingLogger(logs))

        val getError = assertFailsWith<SerializationException> { repo.getConfig() }
        val observeError = assertFailsWith<SerializationException> { repo.observeConfig().first() }
        val updateError = assertFailsWith<SerializationException> {
            repo.updateConfig { it.copy(showSystemTime = true) }
        }

        assertTrue(store.writes.isEmpty(), "解码失败不得覆写存储原件")
        assertEquals(raw, store.readString("player.interaction.config"))
        assertEquals(3, logs.size)
        logs.zip(listOf(getError, observeError, updateError)).forEach { (log, thrown) ->
            assertEquals(LogLevel.Warning, log.level)
            assertEquals(LogDomain.Playback, log.context?.domain)
            assertTrue(log.cause is SerializationException)
            assertFalse(log.message.contains(secretSnippet))
            assertFalse(log.message.contains(raw))
            assertFalse((log.cause?.message ?: "").contains(secretSnippet))
            assertFalse((thrown.message ?: "").contains(secretSnippet))
        }
    }

    @Test
    fun storageReadErrorAndCancellationPropagateUnchanged() = runTest {
        val ioFailure = IllegalStateException("storage read failed")
        val failingStore = object : SettingsStore {
            override suspend fun readString(key: String): String? = throw ioFailure
            override suspend fun writeString(key: String, value: String?) = Unit
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val logs = mutableListOf<LogRecord>()
        val repo = RealPlayerInteractionSettingsRepository(failingStore, logger = recordingLogger(logs))

        val thrown = assertFailsWith<IllegalStateException> { repo.getConfig() }
        assertSame(ioFailure, thrown)
        assertTrue(logs.isEmpty())

        val cancellation = CancellationException("cancelled read")
        val cancellingStore = object : SettingsStore {
            override suspend fun readString(key: String): String? = throw cancellation
            override suspend fun writeString(key: String, value: String?) = Unit
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val cancelThrown = assertFailsWith<CancellationException> {
            RealPlayerInteractionSettingsRepository(cancellingStore).getConfig()
        }
        assertSame(cancellation, cancelThrown)
    }

    @Test
    fun desktopVolumeAndMuteRoundTripClampAndDefaultForLegacyPayload() = runTest {
        val store = MemorySettingsStore()
        // Legacy JSON without desktopVolumePercent/desktopMuted falls back to defaults.
        store.writeString("player.interaction.config", """{"showBufferSpeed":true}""")
        val repo = RealPlayerInteractionSettingsRepository(store)
        val legacy = repo.getConfig()
        assertTrue(legacy.showBufferSpeed)
        assertEquals(100, legacy.desktopVolumePercent)
        assertFalse(legacy.desktopMuted)

        val updated = repo.updateConfig { it.copy(desktopVolumePercent = 140, desktopMuted = true) }
        assertEquals(100, updated.desktopVolumePercent)
        assertTrue(updated.desktopMuted)

        val lowered = repo.updateConfig { it.copy(desktopVolumePercent = 37, desktopMuted = false) }
        assertEquals(37, lowered.desktopVolumePercent)
        assertFalse(lowered.desktopMuted)
        assertEquals(lowered, RealPlayerInteractionSettingsRepository(store).getConfig())
    }

    @Test
    fun updatingDesktopVolumeAndMutePreservesAutoHideTimeoutAndViceVersa() = runTest {
        val store = MemorySettingsStore()
        val repo = RealPlayerInteractionSettingsRepository(store)

        repo.updateConfig { it.copy(autoHideTimeout = PlayerAutoHideTimeout.Seconds30) }
        val afterVolumeUpdate = repo.updateConfig {
            it.copy(desktopVolumePercent = 42, desktopMuted = true)
        }
        assertEquals(PlayerAutoHideTimeout.Seconds30, afterVolumeUpdate.autoHideTimeout)
        assertEquals(42, afterVolumeUpdate.desktopVolumePercent)
        assertTrue(afterVolumeUpdate.desktopMuted)

        val reloadedAfterVolume = RealPlayerInteractionSettingsRepository(store).getConfig()
        assertEquals(PlayerAutoHideTimeout.Seconds30, reloadedAfterVolume.autoHideTimeout)
        assertEquals(42, reloadedAfterVolume.desktopVolumePercent)
        assertTrue(reloadedAfterVolume.desktopMuted)

        val afterTimeoutUpdate = repo.updateConfig { it.copy(autoHideTimeout = PlayerAutoHideTimeout.Off) }
        assertEquals(PlayerAutoHideTimeout.Off, afterTimeoutUpdate.autoHideTimeout)
        assertEquals(42, afterTimeoutUpdate.desktopVolumePercent)
        assertTrue(afterTimeoutUpdate.desktopMuted)
        assertEquals(afterTimeoutUpdate, RealPlayerInteractionSettingsRepository(store).getConfig())
    }
}
