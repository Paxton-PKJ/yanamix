package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.staticCompositionLocalOf
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger

/**
 * CompositionLocal providing a [DanmakuDiagnosticLogger] for danmaku UI diagnostics.
 * Defaults to [DanmakuDiagnosticLogger.Noop] so standalone previews and tests need no setup.
 */
val LocalDanmakuDiagnosticLogger = staticCompositionLocalOf<DanmakuDiagnosticLogger> {
    DanmakuDiagnosticLogger.Noop
}
