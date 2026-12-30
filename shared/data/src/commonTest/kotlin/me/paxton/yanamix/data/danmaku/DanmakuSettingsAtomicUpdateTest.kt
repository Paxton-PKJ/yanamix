package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.platform.api.storage.SettingsStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DanmakuSettingsAtomicUpdateTest {
    @Test
    fun suspendedConfigWriteSerializesLaterUpdatesAndPreservesTheirFields() = runTest {
        val store = ControlledStore()
        val repository = RealDanmakuSettingsRepository(store)
        repository.setConfig(DanmakuConfig(speed = 2f))
        store.writes.clear()
        val release = CompletableDeferred<Unit>()
        store.beforeWrite = { if (store.writes.size == 1) release.await() }

        val first = launch(start = CoroutineStart.UNDISPATCHED) { repository.updateConfig { it.copy(opacity = 0.3f) } }
        val second = launch(start = CoroutineStart.UNDISPATCHED) { repository.updateConfig { it.copy(bold = true) } }
        val third = launch(start = CoroutineStart.UNDISPATCHED) { repository.updateConfig { it.copy(enabled = false) } }

        assertEquals(1, store.writes.size, "第一笔 IO 挂起时，后发操作不能抢先写盘")
        assertFalse(second.isCompleted)
        release.complete(Unit)
        first.join()
        second.join()
        third.join()
        val persisted = RealDanmakuSettingsRepository(store).getConfig()
        assertEquals(0.3f, persisted.opacity)
        assertEquals(2f, persisted.speed)
        assertTrue(persisted.bold)
        assertFalse(persisted.enabled)
    }

    @Test
    fun continuousBlocklistOperationsReadTheLatestCommittedList() = runTest {
        val store = ControlledStore()
        val repository = RealDanmakuSettingsRepository(store)
        val release = CompletableDeferred<Unit>()
        store.beforeWrite = { if (store.writes.size == 1) release.await() }
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            repository.updateBlocklist { it + BlocklistEntry("first") }
        }
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            repository.updateBlocklist { it + BlocklistEntry("second") }
        }
        val toggle = launch(start = CoroutineStart.UNDISPATCHED) {
            repository.updateBlocklist { entries -> entries.map { if (it.pattern == "first") it.copy(enabled = false) else it } }
        }
        assertEquals(1, store.writes.size)
        release.complete(Unit)
        first.join()
        second.join()
        toggle.join()
        assertEquals(listOf(BlocklistEntry("first", enabled = false), BlocklistEntry("second")), repository.getBlocklist())
    }

    @Test
    fun undecodableStoredValuesArePreservedOnReadsAndRecoveredOnExplicitUpdates() = runTest {
        val store = ControlledStore()
        val raw = "{damaged original"
        listOf("config", "sources", "blocklist", "fonts").forEach { store.values["danmaku.$it"] = raw }
        val repository = RealDanmakuSettingsRepository(store)

        // Reads return defaults without overwriting the stored raw values.
        assertEquals(DanmakuConfig(), repository.getConfig())
        assertEquals(listOf(RealDanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID), repository.getSources().map { it.providerId })
        assertTrue(repository.getBlocklist().isEmpty())
        assertTrue(repository.getFonts().isEmpty())
        assertTrue(store.writes.isEmpty())
        assertTrue(store.values.values.all { it == raw })

        // Explicit updates recover from defaults and persist the user's edit.
        assertEquals(DanmakuConfig(enabled = false), repository.updateConfig { it.copy(enabled = false) })
        assertEquals(
            listOf(RealDanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID, "custom"),
            repository.updateSources { it + DanmakuSourceEntry("custom", "Custom") }.map { it.providerId },
        )
        assertEquals(listOf(BlocklistEntry("new")), repository.updateBlocklist { it + BlocklistEntry("new") })
        assertEquals(
            listOf(DanmakuFontEntry("id", "Font", "font.ttf")),
            repository.updateFonts { it + DanmakuFontEntry("id", "Font", "font.ttf") },
        )
        assertEquals(4, store.writes.size)
    }

    @Test
    fun failedWritePropagatesTheOriginalErrorAndReleasesTheLockForTheNextOperation() = runTest {
        val store = ControlledStore()
        val repository = RealDanmakuSettingsRepository(store)
        repository.setConfig(DanmakuConfig(opacity = 0.2f))
        val original = store.values["danmaku.config"]
        val failure = IllegalStateException("write denied")
        store.beforeWrite = { throw failure }
        assertSame(failure, assertFailsWith<IllegalStateException> { repository.updateConfig { it.copy(bold = true) } })
        assertEquals(original, store.values["danmaku.config"])
        store.beforeWrite = {}
        repository.updateConfig { it.copy(speed = 2f) }
        assertEquals(DanmakuConfig(opacity = 0.2f, speed = 2f), repository.getConfig())
    }

    @Test
    fun readFailurePropagatesWithoutAnyWriteAndCancellationIsNotAConfigDefault() = runTest {
        val store = ControlledStore()
        val original = """{"opacity":0.25}"""
        store.values["danmaku.config"] = original
        val repository = RealDanmakuSettingsRepository(store)
        val failure = IllegalStateException("read denied")
        store.readFailure = failure
        assertSame(failure, assertFailsWith<IllegalStateException> { repository.updateConfig { it.copy(bold = true) } })
        assertEquals(original, store.values["danmaku.config"])
        assertTrue(store.writes.isEmpty())

        val cancellation = CancellationException("cancelled read")
        store.readFailure = cancellation
        assertSame(cancellation, assertFailsWith<CancellationException> { repository.getConfig() })
        assertSame(cancellation, assertFailsWith<CancellationException> { repository.getFonts() })
        assertSame(cancellation, assertFailsWith<CancellationException> { repository.getBlocklist() })
    }

    private class ControlledStore : SettingsStore {
        val values = mutableMapOf<String, String>()
        val writes = mutableListOf<Pair<String, String?>>()
        var beforeWrite: suspend () -> Unit = {}
        var readFailure: Throwable? = null
        override suspend fun readString(key: String): String? {
            readFailure?.let { throw it }
            return values[key]
        }
        override suspend fun writeString(key: String, value: String?) {
            writes += key to value
            beforeWrite()
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }
}
