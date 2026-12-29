package me.paxton.yanamix.danmaku.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

internal const val INITIAL_WIDTH_PREPARATION_PROPERTY = "yanamix.experiment.danmakuInitialWidthPrefetch"
internal const val CONTINUOUS_WIDTH_PREPARATION_PROPERTY = "yanamix.experiment.danmakuContinuousWidthPrefetch"
internal const val COHORT_WIDTH_PREPARATION_PROPERTY = "yanamix.experiment.danmakuCohortWidthPrefetch"

internal fun resolveInitialWidthPreparation(raw: String?): Boolean = when (raw?.trim()?.lowercase()) {
    null, "true" -> true
    "false" -> false
    else -> throw IllegalArgumentException("$INITIAL_WIDTH_PREPARATION_PROPERTY requires true or false")
}

internal fun resolveContinuousWidthPreparation(raw: String?): Boolean = when (raw?.trim()?.lowercase()) {
    null, "true" -> true
    "false" -> false
    else -> throw IllegalArgumentException("$CONTINUOUS_WIDTH_PREPARATION_PROPERTY requires true or false")
}

/** Explicit diagnostic control; the accepted nearest-candidate default is retained. */
internal fun resolveCohortWidthPreparation(raw: String?): Boolean = when (raw?.trim()?.lowercase()) {
    null, "false" -> false
    "true" -> true
    else -> throw IllegalArgumentException("$COHORT_WIDTH_PREPARATION_PROPERTY requires true or false")
}

/** One renderer worker owns its resolver; no paragraph or resolver crosses into UI. */
internal class IndependentWidthMeasurer {
    private var owner: Thread? = null
    private var environment: Pair<Density, LayoutDirection>? = null
    private var measurer: TextMeasurer? = null

    fun measure(input: DanmakuInitialWidthInput): Float {
        val thread = Thread.currentThread()
        check(owner == null || owner === thread) { "Independent width measurement belongs to one worker" }
        owner = thread
        val next = Density(input.density, input.fontScale) to input.layoutDirection
        if (environment != next) {
            // Keep no paragraph LRU. Reusing this environment avoids recreating font
            // resolution resources for every successive real text request.
            measurer = TextMeasurer(createFontFamilyResolver(), next.first, next.second, cacheSize = 0)
            environment = next
        }
        return measureSingleLine(checkNotNull(measurer), input.text, DanmakuHostState.BASE_FONT_SIZE,
            fontFamily = null, bold = input.bold, skipCache = true).size.width.toFloat()
    }
}

internal fun measureIndependentInitialWidth(input: DanmakuInitialWidthInput): Float = IndependentWidthMeasurer().measure(input)
