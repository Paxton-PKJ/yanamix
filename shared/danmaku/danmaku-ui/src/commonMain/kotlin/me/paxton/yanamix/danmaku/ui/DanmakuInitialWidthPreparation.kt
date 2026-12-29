package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection

/**
 * Desktop window roots may authorize their standard resolver for independent default-font
 * measurement. The Host requires identity equality with its current LocalFontFamilyResolver;
 * a nested custom resolver therefore keeps the ordinary synchronous measurement path.
 * This is an ownership token only: the resolver is never sent to a worker.
 */
val LocalDanmakuWidthPreparationResolver = staticCompositionLocalOf<FontFamily.Resolver?> { null }

internal fun allowsIndependentInitialWidth(
    fontFamily: FontFamily?, resolver: FontFamily.Resolver, authorizedResolver: FontFamily.Resolver?,
): Boolean = fontFamily == null && authorizedResolver != null && resolver === authorizedResolver

internal data class DanmakuInitialWidthInput(
    val text: String,
    val bold: Boolean,
    val density: Float,
    val fontScale: Float,
    val layoutDirection: LayoutDirection,
)

/** Optional CPU preparation capability; final drawing and emission keep their existing contracts. */
internal interface DanmakuInitialWidthPreparer {
    val initialWidthPreparationEnabled: Boolean
    val continuousWidthPreparationEnabled: Boolean get() = false
    val cohortWidthPreparationEnabled: Boolean get() = false
    val widthPreparationPending: Boolean get() = false
    fun prepareInitialWidth(input: DanmakuInitialWidthInput, isCurrent: () -> Boolean,
        onFinished: () -> Unit = {}, publish: (Float) -> Unit)
}

internal class InitialWidthPreparationAttempt {
    private var attempted = false
    private var pending = false
    private var queriedGeneration = -1L
    private var queriedCursor = -1
    private var queriedVisible = -1
    private var queriedWidth = -1f
    private var queriedHeight = -1f
    private var queriedPreparedRevision = -1L

    /** UI-owned, at most one queued/running request; completion never schedules another. */
    fun prepare(state: DanmakuHostState, owner: Any, preparer: DanmakuInitialWidthPreparer,
        bold: Boolean, density: Float, fontScale: Float, direction: LayoutDirection) {
        if (pending || preparer.widthPreparationPending || !preparer.initialWidthPreparationEnabled || !state.ownsWidthMeasurer(owner)) return
        if (!preparer.continuousWidthPreparationEnabled && attempted) return
        if (preparer.continuousWidthPreparationEnabled) {
            // Do not memoize temporary ineligibility: notice expiry and delayed backfill
            // can restore preparation without changing the timeline cursor or geometry.
            if (!state.widthPreparationEligible) return
            // No rescanning filtered/cached future entries on each display frame. A
            // timeline, eligibility, occupancy or geometry change offers the next try.
            val preparedRevision = if (preparer.cohortWidthPreparationEnabled) state.preparedWidthRevision else -1L
            if (queriedGeneration == state.widthPreparationGeneration && queriedCursor == state.widthPreparationCursor &&
                queriedVisible == state.visibleDanmaku.size && queriedWidth == state.hostWidth && queriedHeight == state.hostHeight &&
                queriedPreparedRevision == preparedRevision) return
            queriedGeneration = state.widthPreparationGeneration
            queriedCursor = state.widthPreparationCursor
            queriedVisible = state.visibleDanmaku.size
            queriedWidth = state.hostWidth
            queriedHeight = state.hostHeight
            queriedPreparedRevision = preparedRevision
        }
        attempted = true
        val ticket = if (preparer.continuousWidthPreparationEnabled) state.nextWidthPreparation(owner, preparer.cohortWidthPreparationEnabled)
            else state.initialWidthPreparation(owner)
        if (ticket == null) return
        pending = true
        try {
            preparer.prepareInitialWidth(
                DanmakuInitialWidthInput(ticket.text, bold, density, fontScale, direction),
                isCurrent = { state.stillNeedsPreparedWidth(ticket) },
                onFinished = { pending = false },
                publish = { width -> state.acceptPreparedWidth(ticket, width) },
            )
        } catch (cause: Throwable) {
            pending = false
            throw cause
        }
    }
}
