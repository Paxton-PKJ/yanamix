package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.staticCompositionLocalOf

/** Explicit diagnostic control; ordinary playback provides no instance.
 * Only final glyph drawing varies. Measurement, paint layouts and notice backgrounds continue.
 * Access and snapshot on the Host's UI thread; these counters are not Compose state.
 */
class DanmakuTextDrawExperiment(val drawText: Boolean) {
    private var widthMeasures = 0L
    private var layoutMisses = 0L
    private var layoutClears = 0L
    private var fillLayouts = 0L
    private var outlineLayouts = 0L
    private var regularRuns = 0L
    private var noticeRuns = 0L
    private var noticeBackgrounds = 0L
    private var emittedFill = 0L
    private var emittedOutline = 0L
    private var skippedFill = 0L
    private var skippedOutline = 0L

    internal fun widthMeasured() { widthMeasures++ }
    internal fun layoutMissed() { layoutMisses++ }
    internal fun layoutCleared() { layoutClears++ }
    internal fun layoutRequested(outline: Boolean) { if (outline) outlineLayouts++ else fillLayouts++ }
    internal fun regularRun() { regularRuns++ }
    internal fun noticeRun() { noticeRuns++ }
    internal fun noticeBackground() { noticeBackgrounds++ }
    internal fun textPass(outline: Boolean) {
        if (drawText) { if (outline) emittedOutline++ else emittedFill++ }
        else { if (outline) skippedOutline++ else skippedFill++ }
    }

    fun snapshot() = DanmakuTextDrawSnapshot(drawText, widthMeasures, layoutMisses, layoutClears,
        fillLayouts, outlineLayouts, regularRuns, noticeRuns, noticeBackgrounds,
        emittedFill, emittedOutline, skippedFill, skippedOutline)
}

data class DanmakuTextDrawSnapshot(
    val drawText: Boolean,
    val widthMeasures: Long, val layoutMisses: Long, val layoutClears: Long,
    val fillLayouts: Long, val outlineLayouts: Long,
    val regularRuns: Long, val noticeRuns: Long, val noticeBackgrounds: Long,
    val emittedFill: Long, val emittedOutline: Long,
    val skippedFill: Long, val skippedOutline: Long,
)

/** No system property, persisted setting or UI switch; only explicit diagnostic compositions opt in. */
val LocalDanmakuTextDrawExperiment = staticCompositionLocalOf<DanmakuTextDrawExperiment?> { null }
