package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberPlatformDanmakuTextRenderer(generation: Any, needsReadyRedraw: () -> Boolean): DanmakuTextRenderer =
    ComposeDanmakuTextRenderer
