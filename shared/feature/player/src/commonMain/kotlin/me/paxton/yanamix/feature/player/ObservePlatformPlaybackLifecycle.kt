package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable

/**
 * 观察宿主平台的前后台播放生命周期事件：
 * - Android：监听 `LocalLifecycleOwner` 的 `Lifecycle.Event.ON_STOP`，在非配置变更
 *   （`isChangingConfigurations == false`）时触发 [onBackground] 暂停播放；回到前台（`ON_START` /
 *   `ON_RESUME`）不自动恢复。
 * - Desktop：无操作，保持桌面播放行为不变。
 */
@Composable
internal expect fun ObservePlatformPlaybackLifecycle(
    onBackground: () -> Unit,
)

internal fun shouldPauseOnAndroidLifecycleEvent(
    isStopEvent: Boolean,
    isChangingConfigurations: Boolean,
): Boolean = isStopEvent && !isChangingConfigurations
