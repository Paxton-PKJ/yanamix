package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.data.player.PlayerBackendChoice
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository

/**
 * 「播放器」子页装配。
 *
 * @param backendRepository null＝该平台未装配多后端（Android/TV 后端固定），此时不显示后端分组。
 * @param cacheOptions 平台档位表：Android 的内存档位与默认值低于桌面（移动端堆有硬上限）。
 */
@Composable
fun PlayerSettingsRoute(
    backendRepository: PlayerBackendSettingsRepository?,
    cacheRepository: PlayerCacheSettingsRepository,
    cacheOptions: PlayerCacheOptions,
) {
    val scope = rememberCoroutineScope()
    val backendHolder = remember(backendRepository) {
        backendRepository?.let { PlayerBackendSettingsStateHolder(it, scope) }
    }
    val cacheHolder = remember(cacheRepository, cacheOptions) {
        PlayerCacheSettingsStateHolder(cacheRepository, cacheOptions, scope)
    }
    val cacheConfig by cacheHolder.config.collectAsState()
    val backend: PlayerBackendChoice? = backendHolder?.backend?.collectAsState()?.value

    PlayerSettingsScreen(
        backend = backend,
        onBackendSelected = { choice -> backendHolder?.select(choice) },
        cacheConfig = cacheConfig,
        cacheOptions = cacheOptions,
        onForwardSelected = cacheHolder::selectForward,
        onBackwardSelected = cacheHolder::selectBackward,
        onDiskLimitSelected = cacheHolder::selectDiskLimit,
    )
}
