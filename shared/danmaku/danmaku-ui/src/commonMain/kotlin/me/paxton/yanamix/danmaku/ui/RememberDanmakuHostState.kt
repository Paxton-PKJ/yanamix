package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger

@Composable
fun rememberDanmakuHostState(
    config: DanmakuConfig = DanmakuConfig(),
    diagnosticLogger: DanmakuDiagnosticLogger = LocalDanmakuDiagnosticLogger.current,
): DanmakuHostState {
    val state = remember { DanmakuHostState(diagnosticLogger) }
    // 只在 config 引用真正变化时应用（初始加载 + 外部变更），不在每次重组里无条件 updateConfig。
    // 后者会与滑块的即时 updateConfig 形成双写竞态：持久化 Flow 异步滞后，拖动中的重组会用旧值覆盖
    // 刚设的新值，使显示区域等设置卡在中间值、看似失效（见弹幕设置双写竞态修复）。
    LaunchedEffect(config) {
        state.updateConfig(config)
    }
    return state
}
