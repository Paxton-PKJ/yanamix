package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * [PlayerInteractionSettingsRepository] 的持久化实现。结构镜像 [me.paxton.yanamix.data.danmaku.RealDanmakuSettingsRepository]：
 * 配置以独立 `@Serializable` DTO 存于 [SettingsStore] 的单一字符串键；解码异常回退默认值（不伪造成功，仅在损坏数据下取默认）；
 * 写入后 `configWrites.tryEmit` 驱动 [observeConfig] 重新读取并发射。
 */
class RealPlayerInteractionSettingsRepository(
    private val settingsStore: SettingsStore,
) : PlayerInteractionSettingsRepository {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val configWrites = MutableSharedFlow<Unit>(extraBufferCapacity = 64)

    override suspend fun getConfig(): PlayerInteractionConfig {
        val raw = settingsStore.readString(KEY_CONFIG) ?: return PlayerInteractionConfig()
        return try {
            json.decodeFromString<PlayerInteractionConfigDto>(raw).toDomain()
        } catch (_: Exception) {
            PlayerInteractionConfig()
        }
    }

    override suspend fun setConfig(config: PlayerInteractionConfig) {
        val dto = config.toDto()
        settingsStore.writeString(KEY_CONFIG, json.encodeToString(PlayerInteractionConfigDto.serializer(), dto))
        configWrites.tryEmit(Unit)
    }

    override fun observeConfig(): Flow<PlayerInteractionConfig> {
        val current = flow { emit(getConfig()) }
        val onWrite = configWrites.map { getConfig() }
        return merge(current, onWrite)
    }

    private companion object {
        const val KEY_CONFIG = "player.interaction.config"
    }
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
)
