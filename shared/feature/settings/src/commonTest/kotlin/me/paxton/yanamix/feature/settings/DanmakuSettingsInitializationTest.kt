package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.storage.TokenStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DanmakuSettingsInitializationTest {
    @Test
    fun pendingNewSourcesKeepTheirTargetsWhenStoredIdenticalSourcesArrive() = runTest {
        val address = "https://same.example"
        val duplicate = DanmakuSourceEntry("dandanplay-compatible", "Same", address = address)
        val delegate = FakeDanmakuSettingsRepository(initialSources = listOf(duplicate, duplicate.copy(enabled = false)))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun getConfig(): DanmakuConfig {
                entered.complete(Unit)
                release.await()
                return delegate.getConfig()
            }
        }
        val holder = holder(repository, this)
        entered.await()
        holder.addSource(duplicate.name, address)
        holder.addSource(duplicate.name, address)
        holder.toggleSource(0, false)
        holder.deleteSource(0)
        holder.toggleSource(0, false)
        holder.addSource(duplicate.name, address)
        holder.toggleSource(1, false)
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(delegate.getSources(), holder.state.value.sources)
        assertEquals(listOf(true, true, false, false, false), delegate.getSources().map { it.enabled })
        holder.deleteSource(1)
        holder.toggleSource(1, true)
        holder.deleteSource(2)
        advanceUntilIdle()
        assertEquals(delegate.getSources(), holder.state.value.sources)
        assertEquals(listOf(true, true, false), delegate.getSources().map { it.enabled })
    }

    @Test
    fun failedDeletionDoesNotRedirectTheNextToggleToAnIdenticalEarlierSource() = runTest {
        val duplicate = DanmakuSourceEntry("dandanplay-compatible", "Same", address = "https://same.example")
        val delegate = FakeDanmakuSettingsRepository(initialSources = listOf(duplicate, duplicate))
        val failure = IllegalStateException("delete denied")
        var failNext = true
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun updateSources(transform: (List<DanmakuSourceEntry>) -> List<DanmakuSourceEntry>): List<DanmakuSourceEntry> {
                if (failNext) {
                    failNext = false
                    throw failure
                }
                return delegate.updateSources(transform)
            }
        }
        val errors = mutableListOf<Throwable>()
        val holder = holder(repository, this, errors = SettingsWriteErrors { errors += it })
        holder.deleteSource(1)
        holder.toggleSource(1, false)
        advanceUntilIdle()

        assertEquals<List<Throwable>>(listOf(failure), errors)
        assertEquals(listOf(true, true, false), delegate.getSources().map { it.enabled })
    }

    @Test
    fun externalRemovalOfAnIdenticalSourceFailsExplicitlyInsteadOfEditingTheRemainingRow() = runTest {
        val duplicate = DanmakuSourceEntry("dandanplay-compatible", "Same", address = "https://same.example")
        val repository = FakeDanmakuSettingsRepository(initialSources = listOf(duplicate, duplicate))
        val errors = mutableListOf<Throwable>()
        val holder = holder(repository, this, errors = SettingsWriteErrors { errors += it })
        repository.updateSources { sources -> sources.filterIndexed { index, _ -> index != 1 } }

        holder.toggleSource(1, false)
        advanceUntilIdle()

        assertEquals(1, errors.size)
        assertTrue(errors.single() is IllegalStateException)
        assertEquals(listOf(true, true), repository.getSources().map { it.enabled })
    }

    @Test
    fun initialLoadReplaysFontBlocklistAndCredentialEditsOverStoredValues() = runTest {
        val storedOne = DanmakuFontEntry("stored-one", "One", "one.ttf")
        val storedTwo = DanmakuFontEntry("stored-two", "Two", "two.ttf")
        val delegate = FakeDanmakuSettingsRepository(
            initialConfig = DanmakuConfig(fontId = storedOne.id),
            initialFonts = listOf(storedOne, storedTwo),
            initialBlocklist = listOf(BlocklistEntry("stored")),
        )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val tokens = mutableMapOf("dandanplay.appId" to "old-id", "dandanplay.appSecret" to "old-secret")
        val tokenStore = object : TokenStore {
            override suspend fun read(key: String): String? {
                val snapshot = tokens[key]
                if (key == "dandanplay.appSecret") {
                    entered.complete(Unit)
                    release.await()
                }
                return snapshot
            }
            override suspend fun write(key: String, value: String?) {
                if (value == null) tokens.remove(key) else tokens[key] = value
                if (key == "dandanplay.appSecret") finished.complete(Unit)
            }
        }
        val holder = holder(delegate, this, tokenStore)
        entered.await()
        holder.toggleEnabled(false)
        holder.addBlocklistEntry("new", false)
        holder.toggleBlocklistEntry("stored", false)
        holder.importFont("new.ttf", byteArrayOf(0))
        val imported = holder.state.value.fonts.single()
        holder.selectFont(imported.id)
        holder.deleteFont(storedOne.id)
        holder.saveDandanplayCredentials("new-id", "new-secret")
        release.complete(Unit)
        finished.await()
        advanceUntilIdle()

        val ui = holder.state.value
        assertFalse(ui.enabled)
        assertEquals(listOf(storedTwo, imported), ui.fonts)
        assertEquals(delegate.getFonts(), ui.fonts)
        assertEquals(imported.id, ui.fontId)
        assertEquals(delegate.getConfig().fontId, ui.fontId)
        assertEquals(listOf(BlocklistEntry("stored", enabled = false), BlocklistEntry("new")), ui.blocklist)
        assertEquals(delegate.getBlocklist(), ui.blocklist)
        assertEquals("new-id", ui.dandanplayAppId)
        assertEquals("new-secret", ui.dandanplayAppSecret)
        assertEquals(ui.dandanplayAppId, tokens["dandanplay.appId"])
        assertEquals(ui.dandanplayAppSecret, tokens["dandanplay.appSecret"])
        assertTrue(delegate.getFonts().none { it.id == storedOne.id })
    }

    private fun holder(
        repository: DanmakuSettingsRepository,
        scope: CoroutineScope,
        tokens: TokenStore = object : TokenStore {
            override suspend fun read(key: String): String? = null
            override suspend fun write(key: String, value: String?) = Unit
        },
        errors: SettingsWriteErrors = SettingsWriteErrors(),
    ) = DanmakuSettingsStateHolder(repository, object : DanmakuFontStore {
        override suspend fun saveFont(fileName: String, bytes: ByteArray) = Unit
        override suspend fun deleteFont(fileName: String) = Unit
        override fun fontFile(fileName: String) = FileRef(fileName)
    }, tokens, scope, errors)
}
