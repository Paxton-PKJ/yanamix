package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import me.paxton.yanamix.danmaku.api.DanmakuConfig

@Composable
fun rememberDanmakuHostState(
    config: DanmakuConfig = DanmakuConfig(),
): DanmakuHostState {
    val state = remember { DanmakuHostState() }
    state.updateConfig(config)
    return state
}
