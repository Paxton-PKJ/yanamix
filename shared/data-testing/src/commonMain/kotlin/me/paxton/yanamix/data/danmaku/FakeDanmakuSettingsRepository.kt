package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.danmaku.api.DanmakuConfig

class FakeDanmakuSettingsRepository(
    initialConfig: DanmakuConfig = DanmakuConfig(),
    initialSources: List<DanmakuSourceEntry> = emptyList(),
    initialBlocklist: List<BlocklistEntry> = emptyList(),
    initialFonts: List<DanmakuFontEntry> = emptyList(),
) : DanmakuSettingsRepository {

    private var config = initialConfig
    // 与 RealDanmakuSettingsRepository 行为一致：保证内置 dandanplay 条目存在。
    private var sources = ensureBuiltinDandanplay(initialSources).toMutableList()
    private var blocklist = initialBlocklist.toMutableList()
    private var fonts = initialFonts.toMutableList()
    private val bindings = mutableMapOf<String, String>()

    private val configWrites = MutableStateFlow(0L)
    private val sourcesWrites = MutableStateFlow(0L)
    private val blocklistWrites = MutableStateFlow(0L)
    private val fontsWrites = MutableStateFlow(0L)
    private val writes = Mutex()

    override suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig = writes.withLock {
        transform(config).also { writeConfig(it) }
    }

    override suspend fun updateSources(transform: (List<DanmakuSourceEntry>) -> List<DanmakuSourceEntry>): List<DanmakuSourceEntry> = writes.withLock {
        transform(sources.toList()).also { writeSources(it) }
    }

    override suspend fun updateBlocklist(transform: (List<BlocklistEntry>) -> List<BlocklistEntry>): List<BlocklistEntry> = writes.withLock {
        transform(blocklist.toList()).also { writeBlocklist(it) }
    }

    override suspend fun updateFonts(transform: (List<DanmakuFontEntry>) -> List<DanmakuFontEntry>): List<DanmakuFontEntry> = writes.withLock {
        transform(fonts.toList()).also { writeFonts(it) }
    }

    override suspend fun getConfig(): DanmakuConfig = config

    override suspend fun setConfig(config: DanmakuConfig) = writes.withLock { writeConfig(config) }

    private fun writeConfig(config: DanmakuConfig) {
        this.config = config
        configWrites.value += 1L
    }

    override fun observeConfig(): Flow<DanmakuConfig> {
        return configWrites.map { getConfig() }
    }

    override suspend fun getSources(): List<DanmakuSourceEntry> = sources.toList()

    override suspend fun setSources(sources: List<DanmakuSourceEntry>) = writes.withLock { writeSources(sources) }

    private fun writeSources(sources: List<DanmakuSourceEntry>) {
        this.sources = sources.toMutableList()
        sourcesWrites.value += 1L
    }

    override fun observeSources(): Flow<List<DanmakuSourceEntry>> {
        return sourcesWrites.map { getSources() }
    }

    override suspend fun isProviderEnabled(providerId: String): Boolean {
        if (sources.isEmpty()) return true
        return sources.find { it.providerId == providerId }?.enabled ?: true
    }

    override suspend fun getBlocklist(): List<BlocklistEntry> = blocklist.toList()

    override suspend fun setBlocklist(blocklist: List<BlocklistEntry>) = writes.withLock { writeBlocklist(blocklist) }

    private fun writeBlocklist(blocklist: List<BlocklistEntry>) {
        this.blocklist = blocklist.toMutableList()
        blocklistWrites.value += 1L
    }

    override fun observeBlocklist(): Flow<List<BlocklistEntry>> {
        return blocklistWrites.map { getBlocklist() }
    }

    override suspend fun getFonts(): List<DanmakuFontEntry> = fonts.toList()

    override suspend fun setFonts(fonts: List<DanmakuFontEntry>) = writes.withLock { writeFonts(fonts) }

    private fun writeFonts(fonts: List<DanmakuFontEntry>) {
        this.fonts = fonts.toMutableList()
        fontsWrites.value += 1L
    }

    override fun observeFonts(): Flow<List<DanmakuFontEntry>> {
        return fontsWrites.map { getFonts() }
    }

    override suspend fun getBinding(serverId: String, mediaId: String): String? {
        return bindings["$serverId.$mediaId"]
    }

    override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) = writes.withLock {
        bindings["$serverId.$mediaId"] = episodeId
    }
}

private fun ensureBuiltinDandanplay(sources: List<DanmakuSourceEntry>): List<DanmakuSourceEntry> {
    return if (sources.none { it.providerId == RealDanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID }) {
        listOf(
            DanmakuSourceEntry(
                providerId = RealDanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID,
                name = "弹弹play",
                enabled = true,
                address = null,
            )
        ) + sources
    } else {
        sources
    }
}
