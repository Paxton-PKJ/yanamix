package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository

/**
 * 「播放器」子页装配。各分组按「当前端有没有后端消费它」决定是否渲染，缺席即整组隐藏
 * （镜像既有的「能力缺席即隐藏」口径），不渲染改了不生效的控件。
 *
 * @param cacheRepository null＝该平台的后端不消费 mpv 播放缓存设置，不显示缓存分组。
 * Android/TV 使用 MediaMP ExoPlayer，不消费桌面的 mpv 缓存和引擎选项。
 */
@Composable
fun PlayerSettingsRoute(
    cacheRepository: PlayerCacheSettingsRepository?,
    cacheOptions: PlayerCacheOptions,
    engineSettingsRepository: PlayerEngineSettingsRepository? = null,
    onMpvOptionsClick: () -> Unit = {},
    writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    val scope = rememberCoroutineScope()
    val cacheHolder = remember(cacheRepository, cacheOptions, writeErrors) {
        cacheRepository?.let { PlayerCacheSettingsStateHolder(it, cacheOptions, scope, writeErrors) }
    }
    val cacheConfig: PlayerCacheConfig? = cacheHolder?.config?.collectAsState()?.value
    val engineHolder = remember(engineSettingsRepository, writeErrors) {
        engineSettingsRepository?.let { PlayerEngineSettingsStateHolder(it, scope, writeErrors) }
    }
    val engineSettings = engineHolder?.settings?.collectAsState()?.value

    PlayerSettingsScreen(
        cacheConfig = cacheConfig,
        cacheOptions = cacheOptions,
        onForwardDurationSelected = { cacheHolder?.selectForwardDuration(it) },
        onForwardCapacitySelected = { cacheHolder?.selectForwardCapacity(it) },
        onBackwardCapacitySelected = { cacheHolder?.selectBackwardCapacity(it) },
        onStorageSelected = { cacheHolder?.selectStorage(it) },
        onTempFileLimitSelected = { cacheHolder?.selectTempFileLimit(it) },
        engineSettings = engineSettings,
        onEnhancementSelected = { engineHolder?.setEnhancementMode(it) },
        onMpvOptionsClick = onMpvOptionsClick,
    )
}
