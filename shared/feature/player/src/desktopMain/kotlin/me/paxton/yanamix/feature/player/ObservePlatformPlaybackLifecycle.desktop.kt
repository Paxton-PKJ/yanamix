package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable

@Composable
internal actual fun ObservePlatformPlaybackLifecycle(
    onBackground: () -> Unit,
) {
    // 桌面端不监听 Android Activity 生命周期，保持既有播放行为。
}
