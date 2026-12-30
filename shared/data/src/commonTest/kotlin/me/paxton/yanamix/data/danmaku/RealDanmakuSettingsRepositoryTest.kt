package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
    fun sources_undecodableStoredValueIsNotOverwritten() = runTest {
        // 存储里有用户自建源，但当前版本解不出（格式损坏或字段不兼容）。读取不得把「只含内置源」的列表写回，
        // 否则一次解码失败就永久丢掉用户的源。
        val store = MemorySettingsStore()
        val raw = """[{"providerId":"dandanplay-compatible","name":"我的源","address":"https://x.example""""
        store.writeString("danmaku.sources", raw)

        val sources = createRepo(store).getSources()

        assertEquals(listOf("dandanplay"), sources.map { it.providerId })
        assertEquals(raw, store.readString("danmaku.sources"))
    }

    @Test
    fun sources_decodeFailureIsLoggedAsWarning() = runTest {
        val store = MemorySettingsStore()
        store.writeString("danmaku.sources", "{not json")
        val levels = mutableListOf<LogLevel>()
        val causes = mutableListOf<Throwable?>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                levels += level
                causes += cause
            }
        }

        RealDanmakuSettingsRepository(settingsStore = store, logger = logger).getSources()

        assertEquals(listOf(LogLevel.Warning), levels)
        assertTrue(causes.single() is kotlinx.serialization.SerializationException)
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
    fun corruptConfig_getAndUpdateRecoverWithWarningLog() = runTest {
        val store = MemorySettingsStore()
        store.writeString("danmaku.config", "{corrupt")
        val logs = mutableListOf<Pair<LogLevel, Throwable?>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logs += level to cause
            }
        }
        val repo = RealDanmakuSettingsRepository(settingsStore = store, logger = logger)

        assertEquals(DanmakuConfig(), repo.getConfig())
        assertEquals("{corrupt", store.readString("danmaku.config"))

        val updated = repo.updateConfig { it.copy(opacity = 0.6f, bold = true) }
        assertEquals(0.6f, updated.opacity)
        assertEquals(true, updated.bold)
        assertEquals(updated, repo.getConfig())
        assertEquals(2, logs.size)
        assertTrue(logs.all { (level, cause) -> level == LogLevel.Warning && cause is kotlinx.serialization.SerializationException })
    }

    @Test
    fun corruptSources_updateRecoversFromBuiltinAndLogsWarning() = runTest {
        val store = MemorySettingsStore()
        store.writeString("danmaku.sources", "{corrupt")
        val logs = mutableListOf<Pair<LogLevel, Throwable?>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logs += level to cause
            }
        }
        val repo = RealDanmakuSettingsRepository(settingsStore = store, logger = logger)
        val custom = DanmakuSourceEntry(
            providerId = "custom-1",
            name = "自定义源",
            enabled = true,
            address = "https://custom.example",
        )

        val updated = repo.updateSources { it + custom }

        assertEquals(listOf("dandanplay", "custom-1"), updated.map { it.providerId })
        assertEquals(updated, repo.getSources())
        assertEquals(1, logs.size)
        assertEquals(LogLevel.Warning, logs.single().first)
        assertTrue(logs.single().second is kotlinx.serialization.SerializationException)
    }

    @Test
    fun corruptBlocklist_getAndUpdateRecoverWithWarningLog() = runTest {
        val store = MemorySettingsStore()
        store.writeString("danmaku.blocklist", "[invalid")
        val logs = mutableListOf<Pair<LogLevel, Throwable?>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logs += level to cause
            }
        }
        val repo = RealDanmakuSettingsRepository(settingsStore = store, logger = logger)

        assertTrue(repo.getBlocklist().isEmpty())
        val entry = BlocklistEntry(pattern = "剧透", isRegex = false, enabled = true)
        val updated = repo.updateBlocklist { it + entry }

        assertEquals(listOf(entry), updated)
        assertEquals(listOf(entry), repo.getBlocklist())
        assertEquals(2, logs.size)
        assertTrue(logs.all { (level, cause) -> level == LogLevel.Warning && cause is kotlinx.serialization.SerializationException })
    }

    @Test
    fun corruptFonts_getAndUpdateRecoverWithWarningLog() = runTest {
        val store = MemorySettingsStore()
        store.writeString("danmaku.fonts", "not-json")
        val logs = mutableListOf<Pair<LogLevel, Throwable?>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logs += level to cause
            }
        }
        val repo = RealDanmakuSettingsRepository(settingsStore = store, logger = logger)

        assertTrue(repo.getFonts().isEmpty())
        val font = DanmakuFontEntry(id = "f1", displayName = "思源黑体", fileName = "noto.ttf")
        val updated = repo.updateFonts { it + font }

        assertEquals(listOf(font), updated)
        assertEquals(listOf(font), repo.getFonts())
        assertEquals(2, logs.size)
        assertTrue(logs.all { (level, cause) -> level == LogLevel.Warning && cause is kotlinx.serialization.SerializationException })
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
