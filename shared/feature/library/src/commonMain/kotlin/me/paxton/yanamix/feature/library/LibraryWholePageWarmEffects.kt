package me.paxton.yanamix.feature.library

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import me.paxton.yanamix.ui.foundation.image.ImagePreloadExecutor
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRequest
import me.paxton.yanamix.ui.foundation.image.ImagePreloadResult
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRole

/**
 * Own the observable warm-plan reads in a restartable effect scope. The page keeps the state
 * objects for its callbacks, but image completions and viewport reports must not recompose
 * LibraryContent. Unit ordering, effect keys and per-unit request concurrency remain unchanged.
 */
@Composable
internal fun LibraryWholePageWarmEffects(
    verticalListState: LazyListState,
    warmUnits: List<LibraryWarmUnit>,
    visibleRequestsByUnit: SnapshotStateMap<String, Set<String>>,
    recommendationVisibleReady: State<Boolean>,
    ledger: MutableState<LibraryWarmLedger>,
    identityRevision: Int,
    isRefreshing: Boolean,
    preloadExecutor: ImagePreloadExecutor,
) {
    var visibleRailUnitKeys by remember { mutableStateOf(emptySet<String>()) }
    val warmRequestKeys = remember(warmUnits) {
        warmUnits.flatMapTo(mutableSetOf()) { it.requests.map { request -> request.key } }
    }
    val warmGenerationSignature = remember(warmUnits) {
        warmUnits.map { unit -> unit.key to unit.requests.map { it.key } }
    }
    val visibleRequestKeys = visibleRailUnitKeys.flatMapTo(mutableSetOf()) { visibleRequestsByUnit[it].orEmpty() }
    val anchorUnitKey = warmUnits.lastOrNull { it.key in visibleRailUnitKeys }?.key ?: warmUnits.firstOrNull()?.key
    val visibleReportsReady = visibleRailUnitKeys.all { it in visibleRequestsByUnit }
    val warmPlan = libraryWholePageWarmPlan(warmUnits, anchorUnitKey, visibleRequestKeys, ledger.value)
    val activeBackgroundUnit = warmPlan.backgroundUnits.firstOrNull()
        .takeIf { recommendationVisibleReady.value && visibleReportsReady }

    LaunchedEffect(verticalListState, warmUnits) {
        val unitKeys = warmUnits.mapTo(mutableSetOf()) { it.key }
        snapshotFlow {
            verticalListState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
                .filterTo(mutableSetOf()) { it in unitKeys }
        }.distinctUntilChanged().collect { visibleRailUnitKeys = it }
    }
    LaunchedEffect(warmRequestKeys) {
        ledger.value = ledger.value.reconcile(warmRequestKeys, reopenFailures = false)
        visibleRequestsByUnit.keys.retainAll(warmUnits.mapTo(mutableSetOf()) { it.key })
    }
    LaunchedEffect(isRefreshing) {
        if (isRefreshing) ledger.value = ledger.value.reconcile(warmRequestKeys, reopenFailures = true)
    }
    LaunchedEffect(activeBackgroundUnit?.key, identityRevision, warmGenerationSignature) {
        val unit = activeBackgroundUnit ?: return@LaunchedEffect
        coroutineScope {
            unit.requests.map { request -> async {
                when (preloadExecutor.execute(ImagePreloadRequest(
                    request.url, request.fullSize, widthPx = request.widthPx, heightPx = request.heightPx,
                    role = ImagePreloadRole.VerticalSpeculative,
                ))) {
                    is ImagePreloadResult.Success -> ledger.value = ledger.value.markSuccess(request.key)
                    is ImagePreloadResult.Failure -> ledger.value = ledger.value.markFailure(request.key)
                }
            } }.awaitAll()
        }
    }
}
