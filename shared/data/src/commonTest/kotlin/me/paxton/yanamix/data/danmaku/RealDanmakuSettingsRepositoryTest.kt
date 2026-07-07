package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.DanmakuConfig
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
