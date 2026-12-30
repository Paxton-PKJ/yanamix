package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.RealDanmakuSettingsRepository
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DanmakuSettingsWriteFailureTest {
    @Test
    fun delayedInitialReadPreservesEditsAndStoredEntries() = runTest {
        val delegate = FakeDanmakuSettingsRepository(
            initialConfig = DanmakuConfig(enabled = true, fontId = "stored-font"),
            initialBlocklist = listOf(BlocklistEntry("stored", false)),
        )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun getConfig(): DanmakuConfig {
                val snapshot = delegate.getConfig()
                entered.complete(Unit)
                release.await()
                return snapshot
            }
        }
        val holder = holder(repository, this)
        entered.await()
        holder.toggleEnabled(false)
        holder.selectFont(null)
        holder.addBlocklistEntry("new", false)
        holder.addSource("New", "https://new.example.test")
        holder.toggleSource(0, false)
        release.complete(Unit)
        advanceUntilIdle()

        val ui = holder.state.value
        assertFalse(ui.enabled)
        assertEquals(null, ui.fontId)
        assertEquals(listOf("stored", "new"), ui.blocklist.map { it.pattern })
        assertEquals(delegate.getBlocklist(), ui.blocklist)
        assertEquals(delegate.getSources(), ui.sources)
        assertTrue(ui.sources.first().enabled)
        assertFalse(ui.sources.last().enabled)
        assertEquals(delegate.getConfig().enabled, ui.enabled)
        assertEquals(delegate.getConfig().fontId, ui.fontId)
    }

    @Test
    fun everySettingsWriteFailureReachesTheSharedLoggerAndPresentationCallback() = runTest {
        val failure = IllegalStateException("disk denied")
        val font = DanmakuFontEntry("font", "Font", "font.ttf")
        val delegate = FakeDanmakuSettingsRepository(initialFonts = listOf(font))
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig = throw failure
            override suspend fun updateSources(transform: (List<DanmakuSourceEntry>) -> List<DanmakuSourceEntry>): List<DanmakuSourceEntry> = throw failure
            override suspend fun updateBlocklist(transform: (List<BlocklistEntry>) -> List<BlocklistEntry>): List<BlocklistEntry> = throw failure
            override suspend fun updateFonts(transform: (List<DanmakuFontEntry>) -> List<DanmakuFontEntry>): List<DanmakuFontEntry> = throw failure
        }
        val reported = mutableListOf<Throwable>()
        val logged = mutableListOf<Throwable?>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                assertEquals(LogLevel.Error, level)
                assertEquals("DanmakuSettingsStateHolder", tag)
                logged += cause
            }
        }
        val tokenStore = object : TokenStore {
            override suspend fun read(key: String): String? = null
            override suspend fun write(key: String, value: String?) { throw failure }
        }
        val holder = holder(repository, this, SettingsWriteErrors(logger) { reported += it }, tokenStore)

        holder.toggleEnabled(false)
        holder.selectFont("font")
        holder.addSource("Custom", "https://example.invalid")
        holder.toggleSource(0, false)
        holder.deleteSource(1)
        holder.addBlocklistEntry("one", false)
        holder.toggleBlocklistEntry("one", false)
        holder.removeBlocklistEntry("one")
        holder.deleteFont("font")
        holder.saveDandanplayCredentials("app", "secret")
        advanceUntilIdle()

        assertEquals<List<Throwable>>(List(10) { failure }, reported)
        assertEquals<List<Throwable?>>(reported, logged)
        assertFalse(holder.state.value.enabled, "失败后保留更新的乐观状态，并经统一出口提示")
    }

    @Test
    fun queuedHolderOperationsPersistInOrderAndKeepNewPlayerFields() = runTest {
        val delegate = FakeDanmakuSettingsRepository()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var updates = 0
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig {
                updates++
                if (updates == 1) {
                    entered.complete(Unit)
                    release.await()
                }
                return delegate.updateConfig(transform)
            }
        }
        val holder = holder(repository, this)
        holder.toggleEnabled(false)
        entered.await()
        holder.selectFont("new-font")
        holder.toggleEnabled(true)
        holder.toggleEnabled(false)
        assertEquals(1, updates)
        delegate.updateConfig { it.copy(opacity = 0.25f, speed = 2f) }
        release.complete(Unit)
        advanceUntilIdle()

        val persisted = delegate.getConfig()
        assertFalse(persisted.enabled)
        assertEquals("new-font", persisted.fontId)
        assertEquals(0.25f, persisted.opacity)
        assertEquals(2f, persisted.speed)
    }

    @Test
    fun cancellationIsNotReportedAndDoesNotPreventLaterWrites() = runTest {
        val delegate = FakeDanmakuSettingsRepository()
        var cancelNext = true
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig {
                if (cancelNext) {
                    cancelNext = false
                    throw CancellationException("cancelled")
                }
                return delegate.updateConfig(transform)
            }
        }
        val reported = mutableListOf<Throwable>()
        val holder = holder(repository, this, SettingsWriteErrors { reported += it })
        holder.toggleEnabled(false)
        holder.selectFont("later")
        advanceUntilIdle()
        assertTrue(reported.isEmpty())
        assertEquals("later", delegate.getConfig().fontId)
    }

    @Test
    fun corruptStoredSettingsExposeLoadErrorWithoutWritingPlaceholdersBack() = runTest {
        val secretAddress = "https://private.danmaku.example/secret-token"
        val rawSources = """[{"providerId":"dandanplay-compatible","name":"私有源","address":"$secretAddress"""
        val rawConfig = "{damaged-config"
        val store = object : SettingsStore {
            val values = mutableMapOf(
                "danmaku.sources" to rawSources,
                "danmaku.config" to rawConfig,
            )
            val writes = mutableListOf<Pair<String, String?>>()
            override suspend fun readString(key: String): String? = values[key]
            override suspend fun writeString(key: String, value: String?) {
                writes += key to value
                if (value == null) values.remove(key) else values[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val logMessages = mutableListOf<String>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logMessages += "$message | ${cause?.message.orEmpty()}"
            }
        }
        val reported = mutableListOf<Throwable>()
        val repository = RealDanmakuSettingsRepository(settingsStore = store, logger = logger)
        val holder = holder(repository, this, SettingsWriteErrors(logger) { reported += it })
        advanceUntilIdle()

        assertNotNull(holder.state.value.loadError, "读取失败时 UI 状态应显式展示失败提示")
        assertTrue(holder.state.value.sources.isEmpty(), "失败时仅保留占位，不伪造已加载源")
        assertTrue(reported.isEmpty(), "初始读取失败不应走设置写入失败回调")
        assertTrue(logMessages.any { it.contains("设置读取失败") }, "初始读取失败应记录设置读取失败日志")
        assertTrue(logMessages.none { it.contains("设置写入失败") }, "初始读取失败不得被标成设置写入失败")
        assertTrue(store.writes.isEmpty(), "UI 占位不得写回，也不得补写默认源")
        assertEquals(rawSources, store.values["danmaku.sources"])
        assertEquals(rawConfig, store.values["danmaku.config"])
        assertTrue(logMessages.none { it.contains(secretAddress) }, "错误日志不得泄露原始私有配置")

        // 后续在失败状态下触发修改，同样不得覆盖损坏原件，且写入失败仍经统一写入错误出口上报。
        holder.toggleEnabled(false)
        advanceUntilIdle()
        assertEquals(1, reported.size)
        assertTrue(reported.last() is SerializationException)
        assertTrue(store.writes.isEmpty())
        assertEquals(rawConfig, store.values["danmaku.config"])
    }

    @Test
    fun initialLoadCancellationDoesNotSetLoadErrorOrReportFailure() = runTest {
        val delegate = FakeDanmakuSettingsRepository()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun getSources(): List<DanmakuSourceEntry> = throw CancellationException("cancelled load")
        }
        val reported = mutableListOf<Throwable>()
        val holder = holder(repository, this, SettingsWriteErrors { reported += it })
        advanceUntilIdle()

        assertNull(holder.state.value.loadError)
        assertTrue(reported.isEmpty())
    }

    @Test
    fun storageReadExceptionWithPath_doesNotLeakIntoStorageBackedLoggerThrowableMessage() = runTest {
        val secretPath = "/Users/alice/private/yanamix/settings.json"
        val secretQuery = "token=storage-secret-77"
        val delegate = FakeDanmakuSettingsRepository()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun getConfig(): DanmakuConfig =
                throw IllegalStateException("Cannot read $secretPath?$secretQuery")
        }
        val entries = mutableListOf<me.paxton.yanamix.platform.api.logging.LogEntry>()
        val sink = object : me.paxton.yanamix.platform.api.logging.LogSink {
            override suspend fun append(entry: me.paxton.yanamix.platform.api.logging.LogEntry) {
                synchronized(entries) { entries += entry }
            }
        }
        val noopDelegate = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
        }
        val storageLogger = me.paxton.yanamix.platform.api.logging.StorageBackedLogger(noopDelegate, sink, this)
        val reported = mutableListOf<Throwable>()
        val holder = holder(repository, this, SettingsWriteErrors(storageLogger) { reported += it })
        advanceUntilIdle()
        storageLogger.close()

        val loadError = assertNotNull(holder.state.value.loadError)
        assertTrue(secretPath !in loadError, "面板错误不得暴露路径")
        assertTrue(secretQuery !in loadError, "面板错误不得暴露查询参数")
        assertTrue(reported.isEmpty(), "读取失败不得走写入失败回调")
        assertTrue(entries.any { "设置读取失败" in it.message && "IllegalStateException" in it.message })
        entries.forEach { entry ->
            assertTrue(secretPath !in entry.message, "message 不得暴露路径: ${entry.message}")
            assertTrue(secretQuery !in entry.message, "message 不得暴露查询参数: ${entry.message}")
            val throwable = entry.throwableMessage.orEmpty()
            assertTrue(secretPath !in throwable, "throwableMessage 不得暴露路径: $throwable")
            assertTrue(secretQuery !in throwable, "throwableMessage 不得暴露查询参数: $throwable")
            val extrasText = entry.context?.extras?.entries?.joinToString { "${it.key}=${it.value}" }.orEmpty()
            assertTrue(secretPath !in extrasText, "extras 不得暴露路径: $extrasText")
            assertTrue(secretQuery !in extrasText, "extras 不得暴露查询参数: $extrasText")
        }
    }

    private fun holder(
        repository: DanmakuSettingsRepository,
        scope: CoroutineScope,
        errors: SettingsWriteErrors = SettingsWriteErrors(),
        tokens: TokenStore = object : TokenStore {
            override suspend fun read(key: String): String? = null
            override suspend fun write(key: String, value: String?) = Unit
        },
    ) = DanmakuSettingsStateHolder(repository, object : DanmakuFontStore {
        override suspend fun saveFont(fileName: String, bytes: ByteArray) = Unit
        override suspend fun deleteFont(fileName: String) = Unit
        override fun fontFile(fileName: String) = FileRef(fileName)
    }, tokens, scope, errors)
}
