package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * RealDanmakuSettingsRepository 的 JSON 持久化往返单测（ADR-0035）。用内存 SettingsStore 模拟“进程重启后重新读取”，
 * 覆盖 fontId/bold 的 DTO 序列化、fonts 列表序列化，以及设置页只改字体字段时 read-merge-write 不丢失其它字段。
 */
class RealDanmakuSettingsRepositoryTest {

    private fun createRepo(store: MemorySettingsStore = MemorySettingsStore()): RealDanmakuSettingsRepository =
        RealDanmakuSettingsRepository(settingsStore = store)

    @Test
    fun config_defaults_whenUnset() = runTest {
        val cfg = createRepo().getConfig()
        // 未写入时回退默认（fontId=null, bold=false），不伪造数据。
        assertNull(cfg.fontId)
        assertEquals(false, cfg.bold)
    }

    @Test
    fun config_roundTrips_fontIdAndBold() = runTest {
        val store = MemorySettingsStore()
        val repo = createRepo(store)
        repo.setConfig(DanmakuConfig(fontId = "font-1", bold = true))

        // 新实例仅依赖 store 中的 JSON，模拟进程重启后读取。
        val reloaded = createRepo(store)
        val cfg = reloaded.getConfig()
        assertEquals("font-1", cfg.fontId)
        assertEquals(true, cfg.bold)
    }

    @Test
    fun config_preservesOtherFields_whenUpdatingFontOnly() = runTest {
        // 设置页 selectFont/toggleBold 走 read-merge-write：先读完整 config 再 copy 目标字段写回。
        // 若误用 DanmakuConfig(fontId=...) 直接写，会用默认值覆盖用户在播放器面板设的 opacity/speed。
        val store = MemorySettingsStore()
        val repo = createRepo(store)
        repo.setConfig(DanmakuConfig(opacity = 0.5f, speed = 2.0f))

        val current = repo.getConfig()
        repo.setConfig(current.copy(fontId = "font-2"))

        val reloaded = createRepo(store)
        val cfg = reloaded.getConfig()
        assertEquals("font-2", cfg.fontId)
        assertEquals(0.5f, cfg.opacity)
        assertEquals(2.0f, cfg.speed)
    }

    @Test
    fun fonts_empty_whenUnset() = runTest {
        assertTrue(createRepo().getFonts().isEmpty())
    }

    @Test
    fun fonts_roundTrips_list() = runTest {
        val store = MemorySettingsStore()
        val repo = createRepo(store)
        val fonts = listOf(
            DanmakuFontEntry(id = "a", displayName = "字体A", fileName = "a.ttf"),
            DanmakuFontEntry(id = "b", displayName = "FontB", fileName = "b.otf"),
        )
        repo.setFonts(fonts)

        val reloaded = createRepo(store)
        val result = reloaded.getFonts()
        assertEquals(2, result.size)
        assertEquals("a", result[0].id)
        assertEquals("字体A", result[0].displayName)
        assertEquals("a.ttf", result[0].fileName)
        assertEquals("b", result[1].id)
        assertEquals("FontB", result[1].displayName)
        assertEquals("b.otf", result[1].fileName)
    }

    @Test
    fun observeFonts_emitsOnChange() = runTest {
        val repo = createRepo()
        assertTrue(repo.observeFonts().first().isEmpty())

        repo.setFonts(listOf(DanmakuFontEntry(id = "x", displayName = "X", fileName = "x.ttf")))
        val updated = repo.observeFonts().first()
        assertEquals(1, updated.size)
        assertEquals("x", updated[0].id)
    }

    @Test
    fun sources_undecodableStoredValuePropagatesAndIsNotOverwritten() = runTest {
        // 存储里有用户自建源，但当前版本解不出（格式损坏或字段不兼容）。
        // 公开读取必须显式传播 SerializationException，不得冒充有效默认源，更不得补写内置源覆盖原件。
        val store = MemorySettingsStore()
        val raw = """[{"providerId":"dandanplay-compatible","name":"我的源","address":"https://private.danmaku.example/secret-token""""
        store.writeString("danmaku.sources", raw)
        store.writes.clear()

        val repo = createRepo(store)
        assertFailsWith<SerializationException> { repo.getSources() }
        assertFailsWith<SerializationException> { repo.observeSources().first() }
        assertFailsWith<SerializationException> { repo.isProviderEnabled("dandanplay") }

        assertTrue(store.writes.isEmpty(), "解码失败不得补写默认源或改写存储")
        assertEquals(raw, store.readString("danmaku.sources"))
    }

    @Test
    fun sources_decodeFailureIsLoggedAsWarningWithoutRawPrivateConfig() = runTest {
        val store = MemorySettingsStore()
        val secretAddress = "https://private.danmaku.example/secret-token"
        val raw = """[{"providerId":"dandanplay-compatible","name":"私密源","address":"$secretAddress""""
        store.writeString("danmaku.sources", raw)
        store.writes.clear()
        val entries = mutableListOf<LogRecord>()
        val logger = recordingLogger(entries)

        val thrown = assertFailsWith<SerializationException> {
            RealDanmakuSettingsRepository(settingsStore = store, logger = logger).getSources()
        }

        assertEquals(1, entries.size)
        val log = entries.single()
        assertEquals(LogLevel.Warning, log.level)
        assertEquals(LogDomain.Danmaku, log.context?.domain)
        assertTrue(log.cause is SerializationException)
        assertDoesNotLeakPrivateConfig(secretAddress, raw, log, thrown)
        assertTrue(store.writes.isEmpty())
        assertEquals(raw, store.readString("danmaku.sources"))
    }

    @Test
    fun sources_decodedListMissingBuiltinIsBackfilledOnce() = runTest {
        val store = MemorySettingsStore()
        store.writeString(
            "danmaku.sources",
            """[{"providerId":"dandanplay-compatible","name":"我的源","address":"https://x.example"}]""",
        )

        val sources = createRepo(store).getSources()

        assertEquals(listOf("dandanplay", "dandanplay-compatible"), sources.map { it.providerId })
        val reloaded = createRepo(store).getSources()
        assertEquals(sources, reloaded)
    }

    @Test
    fun corruptConfig_getObserveAndUpdatePropagateAndPreserveOriginalWithoutLeakingRawConfig() = runTest {
        val store = MemorySettingsStore()
        val secretFont = "private-font-id-secret"
        val raw = """{"fontId":"$secretFont","opacity":"""
        store.writeString("danmaku.config", raw)
        store.writes.clear()
        val entries = mutableListOf<LogRecord>()
        val repo = RealDanmakuSettingsRepository(settingsStore = store, logger = recordingLogger(entries))

        val getError = assertFailsWith<SerializationException> { repo.getConfig() }
        val observeError = assertFailsWith<SerializationException> { repo.observeConfig().first() }
        val updateError = assertFailsWith<SerializationException> {
            repo.updateConfig { it.copy(opacity = 0.6f, bold = true) }
        }

        assertTrue(store.writes.isEmpty())
        assertEquals(raw, store.readString("danmaku.config"))
        assertEquals(3, entries.size)
        entries.zip(listOf(getError, observeError, updateError)).forEach { (log, thrown) ->
            assertEquals(LogLevel.Warning, log.level)
            assertEquals(LogDomain.Danmaku, log.context?.domain)
            assertTrue(log.cause is SerializationException)
            assertDoesNotLeakPrivateConfig(secretFont, raw, log, thrown)
        }
    }

    @Test
    fun corruptSources_getObserveAndUpdatePropagateAndPreserveOriginalWithoutBackfillingBuiltin() = runTest {
        val store = MemorySettingsStore()
        val secretAddress = "https://internal.example/api?key=top-secret"
        val raw = """[{"providerId":"dandanplay-compatible","name":"私有源","address":"$secretAddress"""
        store.writeString("danmaku.sources", raw)
        store.writes.clear()
        val entries = mutableListOf<LogRecord>()
        val repo = RealDanmakuSettingsRepository(settingsStore = store, logger = recordingLogger(entries))
        val custom = DanmakuSourceEntry(
            providerId = "custom-1",
            name = "自定义源",
            enabled = true,
            address = "https://custom.example",
        )

        val getError = assertFailsWith<SerializationException> { repo.getSources() }
        val observeError = assertFailsWith<SerializationException> { repo.observeSources().first() }
        val updateError = assertFailsWith<SerializationException> { repo.updateSources { it + custom } }

        assertTrue(store.writes.isEmpty(), "损坏的 danmaku.sources 不得被默认内置源回写覆盖")
        assertEquals(raw, store.readString("danmaku.sources"))
        assertEquals(3, entries.size)
        entries.zip(listOf(getError, observeError, updateError)).forEach { (log, thrown) ->
            assertEquals(LogLevel.Warning, log.level)
            assertEquals(LogDomain.Danmaku, log.context?.domain)
            assertTrue(log.cause is SerializationException)
            assertDoesNotLeakPrivateConfig(secretAddress, raw, log, thrown)
        }
    }

    @Test
    fun corruptBlocklist_getObserveAndUpdatePropagateAndPreserveOriginalWithoutLeakingRawConfig() = runTest {
        val store = MemorySettingsStore()
        val secretPattern = "private-spoiler-keyword-42"
        val raw = """[{"pattern":"$secretPattern","isRegex":"""
        store.writeString("danmaku.blocklist", raw)
        store.writes.clear()
        val entries = mutableListOf<LogRecord>()
        val repo = RealDanmakuSettingsRepository(settingsStore = store, logger = recordingLogger(entries))

        val getError = assertFailsWith<SerializationException> { repo.getBlocklist() }
        val observeError = assertFailsWith<SerializationException> { repo.observeBlocklist().first() }
        val entry = BlocklistEntry(pattern = "剧透", isRegex = false, enabled = true)
        val updateError = assertFailsWith<SerializationException> { repo.updateBlocklist { it + entry } }

        assertTrue(store.writes.isEmpty())
        assertEquals(raw, store.readString("danmaku.blocklist"))
        assertEquals(3, entries.size)
        entries.zip(listOf(getError, observeError, updateError)).forEach { (log, thrown) ->
            assertEquals(LogLevel.Warning, log.level)
            assertEquals(LogDomain.Danmaku, log.context?.domain)
            assertTrue(log.cause is SerializationException)
            assertDoesNotLeakPrivateConfig(secretPattern, raw, log, thrown)
        }
    }

    @Test
    fun corruptFonts_getObserveAndUpdatePropagateAndPreserveOriginalWithoutLeakingRawConfig() = runTest {
        val store = MemorySettingsStore()
        val secretFile = "private-family-font.ttf"
        val raw = """[{"id":"f1","displayName":"私密字体","fileName":"$secretFile"""
        store.writeString("danmaku.fonts", raw)
        store.writes.clear()
        val entries = mutableListOf<LogRecord>()
        val repo = RealDanmakuSettingsRepository(settingsStore = store, logger = recordingLogger(entries))

        val getError = assertFailsWith<SerializationException> { repo.getFonts() }
        val observeError = assertFailsWith<SerializationException> { repo.observeFonts().first() }
        val font = DanmakuFontEntry(id = "f2", displayName = "思源黑体", fileName = "noto.ttf")
        val updateError = assertFailsWith<SerializationException> { repo.updateFonts { it + font } }

        assertTrue(store.writes.isEmpty())
        assertEquals(raw, store.readString("danmaku.fonts"))
        assertEquals(3, entries.size)
        entries.zip(listOf(getError, observeError, updateError)).forEach { (log, thrown) ->
            assertEquals(LogLevel.Warning, log.level)
            assertEquals(LogDomain.Danmaku, log.context?.domain)
            assertTrue(log.cause is SerializationException)
            assertDoesNotLeakPrivateConfig(secretFile, raw, log, thrown)
        }
    }

    @Test
    fun storageFailureAndCancellationPropagateAcrossGetObserveAndUpdateWithoutWritesOrDecodeWarnings() = runTest {
        val store = MemorySettingsStore()
        val entries = mutableListOf<LogRecord>()
        val repo = RealDanmakuSettingsRepository(settingsStore = store, logger = recordingLogger(entries))

        val storageFailure = IllegalStateException("storage read failed")
        store.readFailure = storageFailure
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.getConfig() })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.getSources() })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.getBlocklist() })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.getFonts() })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.observeConfig().first() })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.observeSources().first() })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.observeBlocklist().first() })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.observeFonts().first() })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.updateConfig { it } })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.updateSources { it } })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.updateBlocklist { it } })
        assertSame(storageFailure, assertFailsWith<IllegalStateException> { repo.updateFonts { it } })

        val cancellation = CancellationException("cancelled")
        store.readFailure = cancellation
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.getConfig() })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.getSources() })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.getBlocklist() })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.getFonts() })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.observeConfig().first() })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.observeSources().first() })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.observeBlocklist().first() })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.observeFonts().first() })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.updateConfig { it } })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.updateSources { it } })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.updateBlocklist { it } })
        assertSame(cancellation, assertFailsWith<CancellationException> { repo.updateFonts { it } })

        assertTrue(store.writes.isEmpty(), "存储失败与取消均不得写入或补写默认源")
        assertTrue(entries.isEmpty(), "存储失败与取消不应误记为 JSON 解码告警")
    }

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

    private fun assertDoesNotLeakPrivateConfig(
        secret: String,
        raw: String,
        log: LogRecord,
        thrown: Throwable,
    ) {
        val causeMessage = log.cause?.message.orEmpty()
        val causeStack = log.cause?.stackTraceToString().orEmpty()
        val thrownMessage = thrown.message.orEmpty()
        assertFalse(log.message.contains(secret), "日志 message 不得包含原始私有配置")
        assertFalse(log.message.contains(raw), "日志 message 不得包含原始 JSON")
        assertFalse(causeMessage.contains(secret), "日志 cause.message 不得包含原始私有配置")
        assertFalse(causeMessage.contains(raw), "日志 cause.message 不得包含原始 JSON")
        assertFalse(causeStack.contains(secret), "日志 cause 堆栈不得包含原始私有配置")
        assertFalse(thrownMessage.contains(secret), "传播给调用方的异常消息不得包含原始私有配置")
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        val writes = mutableListOf<Pair<String, String?>>()
        var readFailure: Throwable? = null
        override suspend fun readString(key: String): String? {
            readFailure?.let { throw it }
            return strings[key]
        }
        override suspend fun writeString(key: String, value: String?) {
            writes += key to value
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }
}
