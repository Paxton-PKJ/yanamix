package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger
import me.paxton.yanamix.danmaku.ui.atlas.DesktopAtlasTextRenderer

internal const val DANMAKU_TEXT_RENDERER_PROPERTY = "yanamix.experiment.danmakuTextRenderer"

internal fun parseDanmakuTextRenderer(value: String?, windowsX64: Boolean): String = when (value) {
    null -> if (windowsX64) "atlas" else "compose"
    "compose" -> "compose"
    "atlas" -> {
        require(windowsX64) { "Danmaku atlas currently requires Windows x64" }
        "atlas"
    }
    else -> error("Invalid danmakuTextRenderer: $value")
}

internal fun createDesktopDanmakuTextRenderer(
    value: String? = System.getProperty(DANMAKU_TEXT_RENDERER_PROPERTY),
    redrawOnReady: () -> Boolean = { true },
    logger: DanmakuDiagnosticLogger = DanmakuDiagnosticLogger.Noop,
): DanmakuTextRenderer {
    val windowsX64 = System.getProperty("os.name").startsWith("Windows") &&
        System.getProperty("os.arch").lowercase() in setOf("amd64", "x86_64")
    return when (parseDanmakuTextRenderer(value, windowsX64)) {
        "atlas" -> DesktopAtlasTextRenderer(redrawOnReady = redrawOnReady, logger = logger)
        else -> ComposeDanmakuTextRenderer
    }
}

@Composable
internal actual fun rememberPlatformDanmakuTextRenderer(generation: Any, needsReadyRedraw: () -> Boolean): DanmakuTextRenderer {
    val currentNeedsRedraw by rememberUpdatedState(needsReadyRedraw)
    val diagnosticLogger = LocalDanmakuDiagnosticLogger.current
    val renderer = remember(generation, diagnosticLogger) {
        createDesktopDanmakuTextRenderer(
            redrawOnReady = { currentNeedsRedraw() },
            logger = diagnosticLogger,
        )
    }
    return renderer
}
