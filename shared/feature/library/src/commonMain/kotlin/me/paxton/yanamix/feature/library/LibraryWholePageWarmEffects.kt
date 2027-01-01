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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import me.paxton.yanamix.ui.foundation.image.ImagePreloadExecutor
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRequest
import me.paxton.yanamix.ui.foundation.image.ImagePreloadResult
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRole

internal const val DEFAULT_MAX_CONCURRENT_LIBRARY_PRELOADS = 4

/**
 * Own the observable warm-plan reads in a restartable effect scope. The page keeps the state
 * objects for its callbacks, but image completions and viewport reports must not recompose
 * LibraryContent. Unit ordering and effect keys remain unchanged, while per-unit speculative
 * preloads are bounded by [maxConcurrentPreloads] and committed to [ledger] in batches.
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
    maxConcurrentPreloads: Int = DEFAULT_MAX_CONCURRENT_LIBRARY_PRELOADS,
) {
    require(maxConcurrentPreloads > 0) {
        "maxConcurrentPreloads must be positive, was $maxConcurrentPreloads"
    }
    var visibleRailUnitKeys by remember { mutableStateOf(emptySet<String>()) }
    val epochState = remember { WarmEffectEpochState() }
    var reopenedUnitRetryGeneration by remember { mutableStateOf(0) }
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
        if (isRefreshing) {
            epochState.failureReopenEpoch += 1
            val previousLedger = ledger.value
            val reconciledLedger = previousLedger.reconcile(warmRequestKeys, reopenFailures = true)
            ledger.value = reconciledLedger
            if (reconciledLedger.failedRequestKeys != previousLedger.failedRequestKeys && !epochState.activeUnitRunning) {
                reopenedUnitRetryGeneration += 1
            }
        }
    }
    LaunchedEffect(activeBackgroundUnit?.key, identityRevision, warmGenerationSignature, reopenedUnitRetryGeneration) {
        val unit = activeBackgroundUnit ?: return@LaunchedEffect
        val semaphore = Semaphore(maxConcurrentPreloads)
        val succeededKeys = mutableSetOf<String>()
        val failedKeyEpochs = mutableMapOf<String, Int>()
        epochState.activeUnitRunning = true
        try {
            coroutineScope {
                unit.requests.map { request ->
                    async {
                        val result = semaphore.withPermit {
                            preloadExecutor.execute(
                                ImagePreloadRequest(
                                    request.url,
                                    request.fullSize,
                                    widthPx = request.widthPx,
                                    heightPx = request.heightPx,
                                    role = ImagePreloadRole.VerticalSpeculative,
                                ),
                            )
                        }
                        when (result) {
                            is ImagePreloadResult.Success -> succeededKeys += request.key
                            is ImagePreloadResult.Failure -> failedKeyEpochs[request.key] = epochState.failureReopenEpoch
                        }
                    }
                }.awaitAll()
            }
        } finally {
            epochState.activeUnitRunning = false
            val currentFailureReopenEpoch = epochState.failureReopenEpoch
            val activeFailedKeys = failedKeyEpochs.mapNotNullTo(mutableSetOf()) { (key, epoch) ->
                key.takeIf { epoch >= currentFailureReopenEpoch }
            }
            val updatedLedger = if (succeededKeys.isNotEmpty() || activeFailedKeys.isNotEmpty()) {
                ledger.value.markBatch(
                    succeededRequestKeys = succeededKeys,
                    failedRequestKeys = activeFailedKeys,
                ).also { ledger.value = it }
            } else {
                null
            }
            val hasReopenedFailures = failedKeyEpochs.any { (key, epoch) ->
                epoch < currentFailureReopenEpoch &&
                    key !in succeededKeys &&
                    (updatedLedger == null || key !in updatedLedger.successfulRequestKeys)
            }
            if (hasReopenedFailures) {
                reopenedUnitRetryGeneration += 1
            }
        }
    }
}

private class WarmEffectEpochState {
    var failureReopenEpoch: Int = 0
    var activeUnitRunning: Boolean = false
}
