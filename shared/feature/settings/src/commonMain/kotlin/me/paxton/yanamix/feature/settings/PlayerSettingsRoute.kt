package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.data.player.PlayerBackendChoice
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository

/**
 * 「播放器」子页装配。两个分组各自按「当前端有没有后端消费它」决定是否渲染，缺席即整组隐藏
 * （镜像既有的「能力缺席即隐藏」口径），不渲染改了不生效的控件。
 *
 * @param backendRepository null＝该平台未装配多后端（Android/TV 后端固定），不显示后端分组。
 * @param cacheRepository null＝该平台的后端不消费播放缓存设置（自构建 mpv 后端沿用其内置行为，
 * 见 ADR-0048 v2.0），不显示缓存分组。待 MediaMP 提供全平台 mpv 内核后两端都传非 null。
 */
@Composable
fun PlayerSettingsRoute(
    backendRepository: PlayerBackendSettingsRepository?,
    cacheRepository: PlayerCacheSettingsRepository?,
    cacheOptions: PlayerCacheOptions,
    engineSettingsRepository: PlayerEngineSettingsRepository? = null,
    showVideoEnhancement: Boolean = true,
    onMpvOptionsClick: () -> Unit = {},
    writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    val scope = rememberCoroutineScope()
    val backendHolder = remember(backendRepository, writeErrors) {
        backendRepository?.let { PlayerBackendSettingsStateHolder(it, scope, writeErrors) }
    }
    val cacheHolder = remember(cacheRepository, cacheOptions, writeErrors) {
        cacheRepository?.let { PlayerCacheSettingsStateHolder(it, cacheOptions, scope, writeErrors) }
    }
    val cacheConfig: PlayerCacheConfig? = cacheHolder?.config?.collectAsState()?.value
    val backend: PlayerBackendChoice? = backendHolder?.backend?.collectAsState()?.value
    val engineHolder = remember(engineSettingsRepository, writeErrors) {
        engineSettingsRepository?.let { PlayerEngineSettingsStateHolder(it, scope, writeErrors) }
    }
    val engineSettings = engineHolder?.settings?.collectAsState()?.value

    PlayerSettingsScreen(
        backend = backend,
        onBackendSelected = { choice -> backendHolder?.select(choice) },
        cacheConfig = cacheConfig,
        cacheOptions = cacheOptions,
        onForwardDurationSelected = { cacheHolder?.selectForwardDuration(it) },
        onForwardCapacitySelected = { cacheHolder?.selectForwardCapacity(it) },
        onBackwardCapacitySelected = { cacheHolder?.selectBackwardCapacity(it) },
        onStorageSelected = { cacheHolder?.selectStorage(it) },
        onTempFileLimitSelected = { cacheHolder?.selectTempFileLimit(it) },
        engineSettings = engineSettings,
        showVideoEnhancement = showVideoEnhancement,
        onEnhancementSelected = { engineHolder?.setEnhancementMode(it) },
        onMpvOptionsClick = onMpvOptionsClick,
    )
}
