package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage

/**
 * Rail 图片加载状态（ADR-0030）：跟踪可见项、已尝试项与应加载的图片键。
 *
 * 视口内优先：仅可见项进入 [imageLoadKeys]，滚动带来新可见项时逐步追加；
 * [RailImagePreloadLayers] 在可见项全部尝试结束后才预加载窗口外项。
 */
class RailImageLoadState(
    val imageLoadKeys: List<String>,
    val visibleIndexes: List<Int>,
    val attemptedIndexes: List<Int>,
    val markAttempted: (Int) -> Unit,
)

/**
 * 为一条横向 rail 记忆图片加载状态：随可见区间变化增量追加可见项的图片键，
 * 供各卡片以 `key in imageLoadKeys` 决定是否真正发起网络加载。
 */
@Composable
fun <T> rememberRailImageLoadState(
    items: List<T>,
    state: LazyListState,
    keyOf: (T) -> String,
): RailImageLoadState {
    val imageLoadKeys = remember(items) { mutableStateListOf<String>() }
    val visibleIndexes = remember(items) { mutableStateListOf<Int>() }
    val attemptedIndexes = remember(items) { mutableStateListOf<Int>() }

    LaunchedEffect(items, state) {
        snapshotFlow {
            state.layoutInfo.visibleItemsInfo.map { it.index }
        }
            .distinctUntilChanged()
            .collect { indexes ->
                val visibleKeys = indexes.mapNotNull { index ->
                    items.getOrNull(index)?.let(keyOf)
                }
                val nextKeys = appendVisibleImageLoadKeys(
                    loadedKeys = imageLoadKeys,
                    visibleKeys = visibleKeys,
                )
                if (nextKeys.size != imageLoadKeys.size) {
                    imageLoadKeys.clear()
                    imageLoadKeys.addAll(nextKeys)
                }
                if (indexes != visibleIndexes.toList()) {
                    visibleIndexes.clear()
                    visibleIndexes.addAll(indexes)
                }
            }
    }

    return RailImageLoadState(
        imageLoadKeys = imageLoadKeys,
        visibleIndexes = visibleIndexes,
        attemptedIndexes = attemptedIndexes,
        markAttempted = { index ->
            if (index in 0 until items.size && index !in attemptedIndexes) {
                attemptedIndexes += index
            }
        },
    )
}

/**
 * 计算当前应预加载的视口外索引：在可见区间两侧各向外扩展最多 [maxPerSide] 个
 * 「未尝试结束且不在可见区间内」的索引。
 *
 * 依据（写入 ADR-0030）：覆盖 2 次滚动步进，让用户滚动一步即命中内存缓存。
 */
fun railPreloadIndexes(
    itemCount: Int,
    visibleIndexes: List<Int>,
    attemptedIndexes: List<Int>,
    maxPerSide: Int = 3,
    preloadable: (Int) -> Boolean = { true },
): List<Int> {
    if (itemCount == 0 || visibleIndexes.isEmpty()) return emptyList()
    val visible = visibleIndexes.toSet()
    val attempted = attemptedIndexes.toSet()
    val minVisible = visibleIndexes.min()
    val maxVisible = visibleIndexes.max()
    val result = mutableListOf<Int>()

    var left = minVisible - 1
    var added = 0
    while (left >= 0 && added < maxPerSide) {
        if (left !in visible && left !in attempted && preloadable(left)) {
            result += left
            added++
        }
        left--
    }

    var right = maxVisible + 1
    added = 0
    while (right < itemCount && added < maxPerSide) {
        if (right !in visible && right !in attempted && preloadable(right)) {
            result += right
            added++
        }
        right++
    }
    return result
}

/**
 * 当前可见项是否全部「已尝试结束」（成功或失败）。只有可见项全部完成后才预加载窗口外，
 * 以此天然实现「视口内优先」——滚动带来新可见项时本判定变为 false，预加载层自动停止。
 */
fun isRailContentLoaded(
    visibleIndexes: List<Int>,
    attemptedIndexes: List<Int>,
): Boolean {
    if (visibleIndexes.isEmpty()) return false
    val attempted = attemptedIndexes.toSet()
    return visibleIndexes.all { it in attempted }
}

fun <T> appendVisibleImageLoadKeys(
    loadedKeys: List<T>,
    visibleKeys: List<T>,
): List<T> {
    val nextKeys = loadedKeys.toMutableList()
    visibleKeys.forEach { key ->
        if (key !in nextKeys) {
            nextKeys += key
        }
    }
    return nextKeys
}

/**
 * 隐形预加载层：仅在当前可见项全部加载尝试结束后挂载，按 [railPreloadIndexes] 渲染视口外项的
 * 隐形 [AsyncMediaImage]（alpha=0），把位图喂入内存缓存，使后续滚动一步即命中、直接显示无动画。
 *
 * 「可见项未完成时不挂载」天然实现视口内优先：滚动带来新可见项时 [isRailContentLoaded] 变 false，
 * 本层自动卸载，让出带宽给视口内项（对应 grilling 5b/13c 的抢占语义）。
 */
@Composable
fun RailImagePreloadLayers(
    itemCount: Int,
    visibleIndexes: List<Int>,
    attemptedIndexes: List<Int>,
    preloadImageUrl: (Int) -> String?,
    onPreloadAttempted: (Int) -> Unit,
) {
    if (!isRailContentLoaded(visibleIndexes, attemptedIndexes)) return
    val preloadable: (Int) -> Boolean = { idx -> preloadImageUrl(idx) != null }
    val preloadIndexes = railPreloadIndexes(itemCount, visibleIndexes, attemptedIndexes, 3, preloadable)
    for (index in preloadIndexes) {
        val url = preloadImageUrl(index) ?: continue
        key(url) {
            // 0 尺寸隐形层：预加载只需把位图喂入内存缓存，不参与布局测量，
            // 避免 fillMaxSize 与 rail 内容争夺空间导致滚动时整页 reflow 白屏/黑屏闪。
            // preload=true 时命中分支不绘制（0 尺寸下 Crop 会算出负 inset 崩溃），只触发 onSuccess。
            Box(
                modifier = Modifier
                    .size(0.dp)
                    .alpha(0f),
            ) {
                AsyncMediaImage(
                    url = url,
                    contentDescription = "",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    placeholderLabel = null,
                    loadImage = true,
                    preload = true,
                    onSuccess = { onPreloadAttempted(index) },
                    onError = { onPreloadAttempted(index) },
                )
            }
        }
    }
}
