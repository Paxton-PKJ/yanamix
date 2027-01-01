package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.serialization.DataJson
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * [PlayerInteractionSettingsRepository] 的持久化实现。结构镜像 [me.paxton.yanamix.data.danmaku.RealDanmakuSettingsRepository]：
 * 配置以独立 `@Serializable` DTO 存于 [SettingsStore] 的单一字符串键；缺少初始配置返回默认值，
 * 解码失败记录脱敏 Warning 并显式传播 [SerializationException]，绝不覆写存储原件；
 * 写入后递增版本信号驱动 [observeConfig] 串行重新读取并发射。
 */
class RealPlayerInteractionSettingsRepository(
    private val settingsStore: SettingsStore,
    private val logger: AppLogger? = null,
) : PlayerInteractionSettingsRepository {

    private val json = DataJson.preferences

    // 版本信号保留最新写入，每个观察者串行读取：慢的初始读取不能迟到覆盖新值。
    private val configWrites = MutableStateFlow(0L)
    private val writes = Mutex()

    private fun sanitizeAndLogDecodeFailure(
        key: String,
        message: String,
        error: SerializationException,
    ): SerializationException {
        val errorType = error::class.simpleName ?: "SerializationException"
        // 不透传原始 SerializationException（JsonDecodingException.message 会截入原始 JSON 片段）。
        val summary = "$message (key=$key, type=$errorType)"
        val sanitized = SerializationException(summary)
        logger?.log(
            LogLevel.Warning,
            TAG,
            summary,
            cause = sanitized,
            context = LogContext(domain = LogDomain.Playback),
        )
        return sanitized
    }

    private suspend fun readConfig(): PlayerInteractionConfig {
        val raw = settingsStore.readString(KEY_CONFIG) ?: return PlayerInteractionConfig()
        return try {
            json.decodeFromString<PlayerInteractionConfigDto>(raw).toDomain()
        } catch (error: SerializationException) {
            throw sanitizeAndLogDecodeFailure(KEY_CONFIG, "播放器交互设置解码失败，存储原值未改动", error)
        }
    }

    override suspend fun getConfig(): PlayerInteractionConfig = readConfig()

    override suspend fun setConfig(config: PlayerInteractionConfig) = writes.withLock {
        writeConfig(config)
    }

    override suspend fun updateConfig(
        transform: (PlayerInteractionConfig) -> PlayerInteractionConfig,
    ): PlayerInteractionConfig = writes.withLock {
        val normalized = transform(readConfig()).toDto().toDomain()
        writeConfig(normalized)
        normalized
    }

    private suspend fun writeConfig(config: PlayerInteractionConfig) {
        val dto = config.toDto()
        settingsStore.writeString(KEY_CONFIG, json.encodeToString(PlayerInteractionConfigDto.serializer(), dto))
        configWrites.value += 1L
    }

    override fun observeConfig(): Flow<PlayerInteractionConfig> = configWrites.map { getConfig() }

    private companion object {
        const val TAG = "RealPlayerInteractionSettingsRepository"
        const val KEY_CONFIG = "player.interaction.config"
    }
}

@Serializable
private enum class PlayerAutoHideTimeoutDto {
    @SerialName("off")
    Off,

    @SerialName("3s")
    Seconds3,

    @SerialName("10s")
    Seconds10,

    @SerialName("30s")
    Seconds30,
}

private fun PlayerAutoHideTimeoutDto.toDomain(): PlayerAutoHideTimeout = when (this) {
    PlayerAutoHideTimeoutDto.Off -> PlayerAutoHideTimeout.Off
    PlayerAutoHideTimeoutDto.Seconds3 -> PlayerAutoHideTimeout.Seconds3
    PlayerAutoHideTimeoutDto.Seconds10 -> PlayerAutoHideTimeout.Seconds10
    PlayerAutoHideTimeoutDto.Seconds30 -> PlayerAutoHideTimeout.Seconds30
}

private fun PlayerAutoHideTimeout.toDto(): PlayerAutoHideTimeoutDto = when (this) {
    PlayerAutoHideTimeout.Off -> PlayerAutoHideTimeoutDto.Off
    PlayerAutoHideTimeout.Seconds3 -> PlayerAutoHideTimeoutDto.Seconds3
    PlayerAutoHideTimeout.Seconds10 -> PlayerAutoHideTimeoutDto.Seconds10
    PlayerAutoHideTimeout.Seconds30 -> PlayerAutoHideTimeoutDto.Seconds30
}

@Serializable
private data class PlayerInteractionConfigDto(
    @SerialName("brightnessGestureEnabled") val brightnessGestureEnabled: Boolean = true,
    @SerialName("volumeGestureEnabled") val volumeGestureEnabled: Boolean = true,
    @SerialName("seekGestureEnabled") val seekGestureEnabled: Boolean = true,
    @SerialName("showBufferSpeed") val showBufferSpeed: Boolean = false,
    @SerialName("showSystemTime") val showSystemTime: Boolean = false,
    @SerialName("showBattery") val showBattery: Boolean = false,
    @SerialName("showLogo") val showLogo: Boolean = true,
    @SerialName("showSeekPreviewThumbnails") val showSeekPreviewThumbnails: Boolean = true,
    @SerialName("longPressSpeedEnabled") val longPressSpeedEnabled: Boolean = true,
    @SerialName("longPressSpeedMultiplier") val longPressSpeedMultiplier: Float = 2.0f,
    @SerialName("longPressSlideAdjustEnabled") val longPressSlideAdjustEnabled: Boolean = false,
    @SerialName("autoHideTimeout") val autoHideTimeout: PlayerAutoHideTimeoutDto = PlayerAutoHideTimeoutDto.Seconds3,
    @SerialName("desktopVolumePercent") val desktopVolumePercent: Int = 100,
    @SerialName("desktopMuted") val desktopMuted: Boolean = false,
)

private fun PlayerInteractionConfigDto.toDomain() = PlayerInteractionConfig(
    brightnessGestureEnabled = brightnessGestureEnabled,
    volumeGestureEnabled = volumeGestureEnabled,
    seekGestureEnabled = seekGestureEnabled,
    showBufferSpeed = showBufferSpeed,
    showSystemTime = showSystemTime,
    showBattery = showBattery,
    showLogo = showLogo,
    showSeekPreviewThumbnails = showSeekPreviewThumbnails,
    longPressSpeedEnabled = longPressSpeedEnabled,
    longPressSpeedMultiplier = longPressSpeedMultiplier,
    longPressSlideAdjustEnabled = longPressSlideAdjustEnabled,
    autoHideTimeout = autoHideTimeout.toDomain(),
    desktopVolumePercent = desktopVolumePercent.coerceIn(0, 100),
    desktopMuted = desktopMuted,
)

private fun PlayerInteractionConfig.toDto() = PlayerInteractionConfigDto(
    brightnessGestureEnabled = brightnessGestureEnabled,
    volumeGestureEnabled = volumeGestureEnabled,
    seekGestureEnabled = seekGestureEnabled,
    showBufferSpeed = showBufferSpeed,
    showSystemTime = showSystemTime,
    showBattery = showBattery,
    showLogo = showLogo,
    showSeekPreviewThumbnails = showSeekPreviewThumbnails,
    longPressSpeedEnabled = longPressSpeedEnabled,
    longPressSpeedMultiplier = longPressSpeedMultiplier,
    longPressSlideAdjustEnabled = longPressSlideAdjustEnabled,
    autoHideTimeout = autoHideTimeout.toDto(),
    desktopVolumePercent = desktopVolumePercent.coerceIn(0, 100),
    desktopMuted = desktopMuted,
)
