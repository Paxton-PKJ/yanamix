package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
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

    private val configWrites = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    private val sourcesWrites = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    private val blocklistWrites = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    private val fontsWrites = MutableSharedFlow<Unit>(extraBufferCapacity = 64)

    override suspend fun getConfig(): DanmakuConfig = config

    override suspend fun setConfig(config: DanmakuConfig) {
        this.config = config
        configWrites.tryEmit(Unit)
    }

    override fun observeConfig(): Flow<DanmakuConfig> {
        val current = flow { emit(getConfig()) }
        val onWrite = configWrites.map { getConfig() }
        return merge(current, onWrite)
    }

    override suspend fun getSources(): List<DanmakuSourceEntry> = sources.toList()

    override suspend fun setSources(sources: List<DanmakuSourceEntry>) {
        this.sources = sources.toMutableList()
        sourcesWrites.tryEmit(Unit)
    }

    override fun observeSources(): Flow<List<DanmakuSourceEntry>> {
        val current = flow { emit(getSources()) }
        val onWrite = sourcesWrites.map { getSources() }
        return merge(current, onWrite)
    }

    override suspend fun isProviderEnabled(providerId: String): Boolean {
        if (sources.isEmpty()) return true
        return sources.find { it.providerId == providerId }?.enabled ?: true
    }

    override suspend fun getBlocklist(): List<BlocklistEntry> = blocklist.toList()

    override suspend fun setBlocklist(blocklist: List<BlocklistEntry>) {
        this.blocklist = blocklist.toMutableList()
        blocklistWrites.tryEmit(Unit)
    }

    override fun observeBlocklist(): Flow<List<BlocklistEntry>> {
        val current = flow { emit(getBlocklist()) }
        val onWrite = blocklistWrites.map { getBlocklist() }
        return merge(current, onWrite)
    }

    override suspend fun getFonts(): List<DanmakuFontEntry> = fonts.toList()

    override suspend fun setFonts(fonts: List<DanmakuFontEntry>) {
        this.fonts = fonts.toMutableList()
        fontsWrites.tryEmit(Unit)
    }

    override fun observeFonts(): Flow<List<DanmakuFontEntry>> {
        val current = flow { emit(getFonts()) }
        val onWrite = fontsWrites.map { getFonts() }
        return merge(current, onWrite)
    }

    override suspend fun getBinding(serverId: String, mediaId: String): String? {
        return bindings["$serverId.$mediaId"]
    }

    override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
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
