package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DanmakuSettingsRepositoryTest {

    private fun createRepository(
        initialConfig: DanmakuConfig = DanmakuConfig(),
        initialBlocklist: List<BlocklistEntry> = emptyList(),
    ): FakeDanmakuSettingsRepository = FakeDanmakuSettingsRepository(
        initialConfig = initialConfig,
        initialBlocklist = initialBlocklist,
    )

    @Test
    fun getConfig_returnsDefaultConfig() = runTest {
        val repo = createRepository()
        val config = repo.getConfig()
        assertEquals(DanmakuConfig(), config)
    }

    @Test
    fun setConfig_persists() = runTest {
        val repo = createRepository()
        val newConfig = DanmakuConfig(opacity = 0.5f, speed = 2.0f, fontScale = 1.5f)

        repo.setConfig(newConfig)
        val result = repo.getConfig()

        assertEquals(0.5f, result.opacity)
        assertEquals(2.0f, result.speed)
        assertEquals(1.5f, result.fontScale)
    }

    @Test
    fun observeConfig_emitsOnChange() = runTest {
        val repo = createRepository()

        val initial = repo.observeConfig().first()
        assertEquals(DanmakuConfig(), initial)

        val newConfig = DanmakuConfig(enabled = false)
        repo.setConfig(newConfig)

        val updated = repo.observeConfig().first()
        assertEquals(false, updated.enabled)
    }

    @Test
    fun getBlocklist_returnsInitialList() = runTest {
        val entries = listOf(
            BlocklistEntry(pattern = "spam"),
            BlocklistEntry(pattern = "ad"),
        )
        val repo = createRepository(initialBlocklist = entries)
        val result = repo.getBlocklist()

        assertEquals(2, result.size)
        assertEquals("spam", result[0].pattern)
        assertEquals("ad", result[1].pattern)
    }

    @Test
    fun setBlocklist_persists() = runTest {
        val repo = createRepository()
        val entries = listOf(
            BlocklistEntry(pattern = "keyword1"),
            BlocklistEntry(pattern = "keyword2", isRegex = true),
        )

        repo.setBlocklist(entries)
        val result = repo.getBlocklist()

        assertEquals(2, result.size)
        assertEquals("keyword1", result[0].pattern)
        assertEquals(true, result[1].isRegex)
    }

    @Test
    fun observeBlocklist_emitsOnChange() = runTest {
        val repo = createRepository()

        val initial = repo.observeBlocklist().first()
        assertTrue(initial.isEmpty())

        repo.setBlocklist(listOf(BlocklistEntry(pattern = "new-block")))

        val updated = repo.observeBlocklist().first()
        assertEquals(1, updated.size)
        assertEquals("new-block", updated[0].pattern)
    }

    @Test
    fun sources_ensuresBuiltinDandanplay() = runTest {
        val repo = createRepository()
        val sources = repo.getSources()
        // 内置 dandanplay 条目始终存在（ADR-0032）。
        assertTrue(sources.any { it.providerId == "dandanplay" })
    }

    @Test
    fun sources_respectsEnabledFlag() = runTest {
        val repo = createRepository()
        repo.setSources(
            listOf(
                DanmakuSourceEntry(providerId = "dandanplay", name = "弹弹play", enabled = false),
                DanmakuSourceEntry(providerId = "dandanplay-compatible", name = "我的源", enabled = true, address = "https://x.com"),
            )
        )

        assertEquals(false, repo.isProviderEnabled("dandanplay"))
        assertEquals(true, repo.isProviderEnabled("dandanplay-compatible"))
    }

    @Test
    fun getBinding_returnsNull_whenNotSet() = runTest {
        val repo = createRepository()
        val result = repo.getBinding(serverId = "server-1", mediaId = "media-1")
        assertNull(result)
    }

    @Test
    fun setBinding_persistsAndRetrieves() = runTest {
        val repo = createRepository()

        repo.setBinding(serverId = "server-1", mediaId = "media-1", episodeId = "ep-42")
        val result = repo.getBinding(serverId = "server-1", mediaId = "media-1")

        assertEquals("ep-42", result)
    }

    @Test
    fun config_roundTrips_fontIdAndBold() = runTest {
        val repo = createRepository()
        repo.setConfig(DanmakuConfig(fontId = "f1", bold = true))
        val cfg = repo.getConfig()
        assertEquals("f1", cfg.fontId)
        assertEquals(true, cfg.bold)
    }

    @Test
    fun fonts_getSetObserve() = runTest {
        val repo = createRepository()
        assertTrue(repo.getFonts().isEmpty())

        repo.setFonts(
            listOf(
                DanmakuFontEntry(id = "a", displayName = "A", fileName = "a.ttf"),
                DanmakuFontEntry(id = "b", displayName = "B", fileName = "b.otf"),
            )
        )
        assertEquals(2, repo.getFonts().size)
        val observed = repo.observeFonts().first()
        assertEquals(2, observed.size)
        assertEquals("a", observed[0].id)
        assertEquals("b.otf", observed[1].fileName)
    }
}
