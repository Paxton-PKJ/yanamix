package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.serialization.DataJson
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore

class RealDanmakuSettingsRepository(
    private val settingsStore: SettingsStore,
    private val logger: AppLogger? = null,
) : DanmakuSettingsRepository {

    private val json = DataJson.preferences

    // 版本信号保留最新写入，不依赖有限事件缓冲。每个观察者串行读取：慢的初始读取不能迟到覆盖新值，
    // 读取期间发生多次写入时，完成当前读取后至少再读一次最新版本。
    private val configWrites = MutableStateFlow(0L)
    private val sourcesWrites = MutableStateFlow(0L)
    private val blocklistWrites = MutableStateFlow(0L)
    private val fontsWrites = MutableStateFlow(0L)
    // 锁在进入 SettingsStore 的 IO 调度之前取得，增量修改的读取与写入共享同一临界区。
    private val writes = Mutex()

    private fun sanitizeAndLogDecodeFailure(
        key: String,
        message: String,
        error: SerializationException,
    ): SerializationException {
        val errorType = error::class.simpleName ?: "SerializationException"
        // 不透传原始 SerializationException（kotlinx.serialization 的 JsonDecodingException.message
        // 会截入原始 JSON 片段，可能泄露自建源地址/屏蔽词/字体名等私有配置）。
        val summary = "$message (key=$key, type=$errorType)"
        val sanitized = SerializationException(summary)
        logger?.log(
            LogLevel.Warning,
            TAG,
            summary,
            cause = sanitized,
            context = LogContext(domain = LogDomain.Danmaku),
        )
        return sanitized
    }

    // 严格读取辅助：缺少初始配置（raw == null）返回初始默认；解码失败记录脱敏 Warning 并显式传播
    // SerializationException；存储失败与 CancellationException 原样传播；任何失败都不改写存储原件。
    private suspend fun readConfig(): DanmakuConfig {
        val raw = settingsStore.readString(KEY_CONFIG) ?: return DanmakuConfig()
        return try {
            json.decodeFromString<DanmakuConfigDto>(raw).toDomain()
        } catch (error: SerializationException) {
            throw sanitizeAndLogDecodeFailure(KEY_CONFIG, "弹幕配置解码失败，存储原值未改动", error)
        }
    }

    override suspend fun getConfig(): DanmakuConfig = readConfig()

    override suspend fun setConfig(config: DanmakuConfig) = writes.withLock { writeConfig(config) }

    override suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig = writes.withLock {
        transform(readConfig()).also { writeConfig(it) }
    }

    private suspend fun writeConfig(config: DanmakuConfig) {
        val dto = config.toDto()
        settingsStore.writeString(KEY_CONFIG, json.encodeToString(DanmakuConfigDto.serializer(), dto))
        configWrites.value += 1L
    }

    override fun observeConfig(): Flow<DanmakuConfig> {
        return configWrites.map { getConfig() }
    }

    private suspend fun readSources(): List<DanmakuSourceEntry> {
        val raw = settingsStore.readString(KEY_SOURCES) ?: return emptyList()
        return try {
            json.decodeFromString<List<DanmakuSourceDto>>(raw).map { it.toDomain() }
        } catch (error: SerializationException) {
            throw sanitizeAndLogDecodeFailure(KEY_SOURCES, "弹幕源设置解码失败，存储原值未改动", error)
        }
    }

    override suspend fun getSources(): List<DanmakuSourceEntry> = writes.withLock {
        val stored = readSources()
        // 保证内置 dandanplay 条目存在（ADR-0032）：仅在缺少初始配置或已成功解码且无该条目时补一条并写回；
        // 解码失败/存储失败/取消时已在 readSources() 传播，绝不写回默认源，原始损坏字节保持原样。
        if (stored.none { it.providerId == DanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID }) {
            val withBuiltin = listOf(BUILTIN_DANDANPLAY_ENTRY) + stored
            writeSources(withBuiltin)
            withBuiltin
        } else {
            stored
        }
    }

    override suspend fun setSources(sources: List<DanmakuSourceEntry>) = writes.withLock { writeSources(sources) }

    override suspend fun updateSources(transform: (List<DanmakuSourceEntry>) -> List<DanmakuSourceEntry>): List<DanmakuSourceEntry> = writes.withLock {
        val stored = readSources()
        val current = if (stored.none { it.providerId == DanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID }) {
            listOf(BUILTIN_DANDANPLAY_ENTRY) + stored
        } else {
            stored
        }
        transform(current).also { writeSources(it) }
    }

    private suspend fun writeSources(sources: List<DanmakuSourceEntry>) {
        val dtos = sources.map { it.toDto() }
        settingsStore.writeString(KEY_SOURCES, json.encodeToString(dtos))
        sourcesWrites.value += 1L
    }

    override fun observeSources(): Flow<List<DanmakuSourceEntry>> {
        return sourcesWrites.map { getSources() }
    }

    override suspend fun isProviderEnabled(providerId: String): Boolean {
        val sources = getSources()
        if (sources.isEmpty()) return true
        return sources.find { it.providerId == providerId }?.enabled ?: true
    }

    private suspend fun readBlocklist(): List<BlocklistEntry> {
        val raw = settingsStore.readString(KEY_BLOCKLIST) ?: return emptyList()
        return try {
            json.decodeFromString<List<BlocklistEntryDto>>(raw).map { it.toDomain() }
        } catch (error: SerializationException) {
            throw sanitizeAndLogDecodeFailure(KEY_BLOCKLIST, "弹幕屏蔽词解码失败，存储原值未改动", error)
        }
    }

    override suspend fun getBlocklist(): List<BlocklistEntry> = readBlocklist()

    override suspend fun setBlocklist(blocklist: List<BlocklistEntry>) = writes.withLock { writeBlocklist(blocklist) }

    override suspend fun updateBlocklist(transform: (List<BlocklistEntry>) -> List<BlocklistEntry>): List<BlocklistEntry> = writes.withLock {
        transform(readBlocklist()).also { writeBlocklist(it) }
    }

    private suspend fun writeBlocklist(blocklist: List<BlocklistEntry>) {
        val dtos = blocklist.map { it.toDto() }
        settingsStore.writeString(KEY_BLOCKLIST, json.encodeToString(dtos))
        blocklistWrites.value += 1L
    }

    override fun observeBlocklist(): Flow<List<BlocklistEntry>> {
        return blocklistWrites.map { getBlocklist() }
    }

    private suspend fun readFonts(): List<DanmakuFontEntry> {
        val raw = settingsStore.readString(KEY_FONTS) ?: return emptyList()
        return try {
            json.decodeFromString<List<DanmakuFontEntryDto>>(raw).map { it.toDomain() }
        } catch (error: SerializationException) {
            throw sanitizeAndLogDecodeFailure(KEY_FONTS, "弹幕字体列表解码失败，存储原值未改动", error)
        }
    }

    override suspend fun getFonts(): List<DanmakuFontEntry> = readFonts()

    override suspend fun setFonts(fonts: List<DanmakuFontEntry>) = writes.withLock { writeFonts(fonts) }

    override suspend fun updateFonts(transform: (List<DanmakuFontEntry>) -> List<DanmakuFontEntry>): List<DanmakuFontEntry> = writes.withLock {
        transform(readFonts()).also { writeFonts(it) }
    }

    private suspend fun writeFonts(fonts: List<DanmakuFontEntry>) {
        val dtos = fonts.map { it.toDto() }
        settingsStore.writeString(KEY_FONTS, json.encodeToString(dtos))
        fontsWrites.value += 1L
    }

    override fun observeFonts(): Flow<List<DanmakuFontEntry>> {
        return fontsWrites.map { getFonts() }
    }

    override suspend fun getBinding(serverId: String, mediaId: String): String? {
        return settingsStore.readString(bindingKey(serverId, mediaId))
    }

    override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) = writes.withLock {
        settingsStore.writeString(bindingKey(serverId, mediaId), episodeId)
    }

    private fun bindingKey(serverId: String, mediaId: String) =
        "$KEY_BINDING_PREFIX$serverId.$mediaId"

    companion object {
        private const val TAG = "RealDanmakuSettingsRepository"
        private const val KEY_CONFIG = "danmaku.config"
        private const val KEY_SOURCES = "danmaku.sources"
        private const val KEY_BLOCKLIST = "danmaku.blocklist"
        private const val KEY_FONTS = "danmaku.fonts"
        private const val KEY_BINDING_PREFIX = "danmaku.binding."

        private val BUILTIN_DANDANPLAY_ENTRY = DanmakuSourceEntry(
            providerId = DanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID,
            name = "弹弹play",
            enabled = true,
            address = null,
        )
    }
}

@Serializable
private data class DanmakuConfigDto(
    @SerialName("enabled") val enabled: Boolean = true,
    @SerialName("opacity") val opacity: Float = 1.0f,
    @SerialName("speed") val speed: Float = 1.0f,
    @SerialName("fontScale") val fontScale: Float = 1.0f,
    @SerialName("displayAreaRatio") val displayAreaRatio: Float = 1.0f,
    @SerialName("allowTop") val allowTop: Boolean = true,
    @SerialName("allowBottom") val allowBottom: Boolean = true,
    @SerialName("allowRolling") val allowRolling: Boolean = true,
    @SerialName("enableColor") val enableColor: Boolean = true,
    @SerialName("mergeDuplicates") val mergeDuplicates: Boolean = false,
    @SerialName("densityLimit") val densityLimit: Int = 0,
    @SerialName("globalOffsetMs") val globalOffsetMs: Long = 0L,
    @SerialName("strokeWidth") val strokeWidth: Float = 2.0f,
    @SerialName("convertToSimplified") val convertToSimplified: Boolean = false,
    @SerialName("fontId") val fontId: String? = null,
    @SerialName("bold") val bold: Boolean = false,
    @SerialName("highContrastBackdrop") val highContrastBackdrop: Boolean = false,
)

@Serializable
private data class DanmakuSourceDto(
    @SerialName("providerId") val providerId: String,
    @SerialName("name") val name: String,
    @SerialName("enabled") val enabled: Boolean = true,
    @SerialName("address") val address: String? = null,
)

@Serializable
private data class BlocklistEntryDto(
    @SerialName("pattern") val pattern: String,
    @SerialName("isRegex") val isRegex: Boolean = false,
    @SerialName("enabled") val enabled: Boolean = true,
)

@Serializable
private data class DanmakuFontEntryDto(
    @SerialName("id") val id: String,
    @SerialName("displayName") val displayName: String,
    @SerialName("fileName") val fileName: String,
)

private fun DanmakuConfigDto.toDomain() = DanmakuConfig(
    enabled = enabled,
    opacity = opacity,
    speed = speed,
    fontScale = fontScale,
    displayAreaRatio = displayAreaRatio,
    allowTop = allowTop,
    allowBottom = allowBottom,
    allowRolling = allowRolling,
    enableColor = enableColor,
    mergeDuplicates = mergeDuplicates,
    densityLimit = densityLimit,
    globalOffsetMs = globalOffsetMs,
    strokeWidth = strokeWidth,
    convertToSimplified = convertToSimplified,
    fontId = fontId,
    bold = bold,
    highContrastBackdrop = highContrastBackdrop,
)

private fun DanmakuConfig.toDto() = DanmakuConfigDto(
    enabled = enabled,
    opacity = opacity,
    speed = speed,
    fontScale = fontScale,
    displayAreaRatio = displayAreaRatio,
    allowTop = allowTop,
    allowBottom = allowBottom,
    allowRolling = allowRolling,
    enableColor = enableColor,
    mergeDuplicates = mergeDuplicates,
    densityLimit = densityLimit,
    globalOffsetMs = globalOffsetMs,
    strokeWidth = strokeWidth,
    convertToSimplified = convertToSimplified,
    fontId = fontId,
    bold = bold,
    highContrastBackdrop = highContrastBackdrop,
)

private fun DanmakuSourceDto.toDomain() = DanmakuSourceEntry(
    providerId = providerId,
    name = name,
    enabled = enabled,
    address = address,
)

private fun DanmakuSourceEntry.toDto() = DanmakuSourceDto(
    providerId = providerId,
    name = name,
    enabled = enabled,
    address = address,
)

private fun BlocklistEntryDto.toDomain() = BlocklistEntry(
    pattern = pattern,
    isRegex = isRegex,
    enabled = enabled,
)

private fun BlocklistEntry.toDto() = BlocklistEntryDto(
    pattern = pattern,
    isRegex = isRegex,
    enabled = enabled,
)

private fun DanmakuFontEntryDto.toDomain() = DanmakuFontEntry(
    id = id,
    displayName = displayName,
    fileName = fileName,
)

private fun DanmakuFontEntry.toDto() = DanmakuFontEntryDto(
    id = id,
    displayName = displayName,
    fileName = fileName,
)
