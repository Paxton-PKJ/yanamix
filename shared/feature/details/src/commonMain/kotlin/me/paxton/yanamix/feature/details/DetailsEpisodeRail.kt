package me.paxton.yanamix.feature.details

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.theme.spacingM

@Composable
internal fun EpisodeRail(
    episodes: List<EpisodeSummary>,
    selectedEpisodeRef: MediaRef?,
    selectionSyncNonce: Int,
    onEpisodeClick: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    episodeWatched: (EpisodeSummary) -> Boolean,
    onToggleEpisodeFavorite: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    onToggleEpisodeWatched: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    appDisplayLanguage: AppDisplayLanguage,
    contentPadding: PaddingValues,
) {
    val listState = rememberLazyListState()
    val episodeIds = remember(episodes) { episodes.map { it.id.value } }
    var previousEpisodeIds by remember { mutableStateOf(episodeIds) }
    LaunchedEffect(selectedEpisodeRef, selectionSyncNonce, episodeIds) {
        val index = episodes.indexOfFirst { episode -> episode.id == selectedEpisodeRef?.mediaId }
        val identityChanged = previousEpisodeIds != episodeIds
        previousEpisodeIds = episodeIds
        if (identityChanged) {
            if (index >= 0) listState.scrollToItem(index) else listState.scrollToItem(0)
        } else if (index >= 0) {
            // 选中已在上面的状态里更新完毕。这里只滚视口；目标一变本协程被取消，旧动画不会排队。
            listState.bringEpisodeCardIntoView(index)
        }
    }
    YanamixMediaRail(
        modifier = Modifier.fillMaxWidth(),
        state = listState,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        items(episodes, key = { it.id.value }) { episode ->
            EpisodeCard(
                episode = episode,
                selected = selectedEpisodeRef?.mediaId == episode.id,
                watched = episodeWatched(episode),
                onClick = { onEpisodeClick(episode.id) },
                onToggleFavorite = { onToggleEpisodeFavorite(episode.id) },
                onToggleWatched = { onToggleEpisodeWatched(episode.id) },
                appDisplayLanguage = appDisplayLanguage,
            )
        }
    }
}

/**
 * 胶囊确认后的横向列表定位。选中态由 [selectedEpisodeRef] 立即更新，本函数只负责滚视口，
 * 不等待动画结束再改选中。
 *
 * [LaunchedEffect] 在目标变化时取消上一轮协程，因此连续快切会丢掉未完成的旧滚动，
 * 不会排队或来回拉锯。
 */
private val EpisodeRailScrollAnimation = tween<Float>(
    durationMillis = 280,
    easing = FastOutSlowInEasing,
)

/** 远距入场：时长与路程都由视口决定，不随相隔集数拉长。LinearOutSlowIn 是减速曲线，无 bounce。 */
private val EpisodeRailFarEntranceAnimation = tween<Float>(
    durationMillis = 360,
    easing = LinearOutSlowInEasing,
)

/** 远距入场路程占视口的比例，落在需求的 0.6～1.0 之间。 */
internal const val EpisodeRailFarEntranceViewportFraction = 0.8f

internal enum class EpisodeRailJumpKind { None, Near, Far }

internal fun episodeRailJumpKind(
    targetIndex: Int,
    lastIndex: Int,
    firstVisibleIndex: Int,
    lastVisibleIndex: Int,
    targetFullyVisible: Boolean,
    alreadyAtStart: Boolean,
    alreadyAtEnd: Boolean,
): EpisodeRailJumpKind {
    val near = episodeRailIsNearJump(targetIndex, firstVisibleIndex, lastVisibleIndex)
    return when {
        targetIndex <= 0 -> if (alreadyAtStart) {
            EpisodeRailJumpKind.None
        } else if (near) {
            EpisodeRailJumpKind.Near
        } else {
            EpisodeRailJumpKind.Far
        }
        targetIndex >= lastIndex -> if (alreadyAtEnd) {
            EpisodeRailJumpKind.None
        } else if (near) {
            EpisodeRailJumpKind.Near
        } else {
            EpisodeRailJumpKind.Far
        }
        targetFullyVisible -> EpisodeRailJumpKind.None
        near -> EpisodeRailJumpKind.Near
        else -> EpisodeRailJumpKind.Far
    }
}

/**
 * 近距：目标落在「当前可见范围再向外扩一屏卡片」内。一屏内平滑滚过是可感知的定位；
 * 再远就会高速穿越大量中间卡，必须改走远距预定位。
 */
internal fun episodeRailIsNearJump(
    targetIndex: Int,
    firstVisibleIndex: Int,
    lastVisibleIndex: Int,
): Boolean {
    val visibleCount = (lastVisibleIndex - firstVisibleIndex + 1).coerceAtLeast(1)
    val nearStart = firstVisibleIndex - visibleCount
    val nearEnd = lastVisibleIndex + visibleCount
    return targetIndex in nearStart..nearEnd
}

internal data class EpisodeRailPrePosition(
    val index: Int,
    val scrollOffset: Int,
)

/**
 * 远距第二阶段的预定行程：约 0.8 个 viewport，夹在 0.6～1.0 屏之间。
 *
 * 路程只由视口决定，与相隔多少集无关。并保证按该行程预定位后，目标不会完整落在视口内
 * （至少有 1px 在视口外），这样入场是「从边缘滑入」而不是「视口内微调」。
 */
internal fun episodeRailFarRemainingPx(
    viewportSize: Int,
    itemSize: Int,
): Int {
    val safeViewport = viewportSize.coerceAtLeast(1)
    val byFraction = (safeViewport * EpisodeRailFarEntranceViewportFraction).toInt()
    val minToHide = (safeViewport - itemSize.coerceAtLeast(0) + 1).coerceAtLeast(1)
    val low = (safeViewport * 0.6f).toInt().coerceAtLeast(1)
    val high = safeViewport
    return byFraction.coerceAtLeast(minToHide).coerceIn(low, high)
}

/**
 * 远距第一阶段：无动画跳到「动画起点」，让目标从跳转方向对应的视口外（或边缘）准备入场。
 *
 * [scrollOffset] 与 [LazyListState.scrollToItem] 相同：0 贴视口起点，负值在起点右侧，
 * 正值表示已滚过该卡起点。向前跳时目标在右侧外；向后跳时目标在左侧外。
 */
internal fun episodeRailFarPrePosition(
    targetIndex: Int,
    lastIndex: Int,
    goingForward: Boolean,
    itemSize: Int,
    spacing: Int,
    viewportSize: Int,
): EpisodeRailPrePosition {
    val remaining = episodeRailFarRemainingPx(viewportSize, itemSize)
    val stride = (itemSize + spacing).coerceAtLeast(1)
    return when {
        targetIndex <= 0 -> EpisodeRailPrePosition(index = 0, scrollOffset = remaining)
        targetIndex >= lastIndex -> {
            // 末卡最终贴列表终点。预定位让末卡落在终点右侧约一屏处（仍在视口外或只露边），
            // 用更早的 index 贴视口起点。第二段必须按真实 offset 滚完，不能只用预定 remaining。
            val finalLastOffset = (viewportSize - itemSize).coerceAtLeast(0)
            val desiredLastOffset = finalLastOffset + remaining
            val itemsBefore = (desiredLastOffset / stride).coerceAtLeast(1)
            EpisodeRailPrePosition(
                index = (lastIndex - itemsBefore).coerceAtLeast(0),
                scrollOffset = 0,
            )
        }
        goingForward -> EpisodeRailPrePosition(index = targetIndex, scrollOffset = -remaining)
        else -> EpisodeRailPrePosition(index = targetIndex, scrollOffset = remaining)
    }
}

private suspend fun LazyListState.bringEpisodeCardIntoView(index: Int) {
    if (index < 0) return
    val layout = layoutInfo
    val visible = layout.visibleItemsInfo
    if (visible.isEmpty()) {
        scrollToItem(index)
        return
    }
    val firstVis = visible.first().index
    val lastVis = visible.last().index
    val lastIndex = (layout.totalItemsCount - 1).coerceAtLeast(0)
    val targetItem = visible.firstOrNull { it.index == index }
    val fullyVisible = targetItem != null &&
        targetItem.offset >= layout.viewportStartOffset &&
        targetItem.offset + targetItem.size <= layout.viewportEndOffset
    val alreadyAtStart = firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0
    val alreadyAtEnd = !canScrollForward
    when (
        episodeRailJumpKind(
            targetIndex = index,
            lastIndex = lastIndex,
            firstVisibleIndex = firstVis,
            lastVisibleIndex = lastVis,
            targetFullyVisible = fullyVisible,
            alreadyAtStart = alreadyAtStart,
            alreadyAtEnd = alreadyAtEnd,
        )
    ) {
        EpisodeRailJumpKind.None -> return
        EpisodeRailJumpKind.Near -> animateRemainingToFullyVisible(index)
        EpisodeRailJumpKind.Far -> {
            val itemSize = visible.first().size
            val viewportSize = (layout.viewportEndOffset - layout.viewportStartOffset).coerceAtLeast(1)
            val goingForward = index > firstVisibleItemIndex
            val remaining = episodeRailFarRemainingPx(viewportSize, itemSize)
            val pre = episodeRailFarPrePosition(
                targetIndex = index,
                lastIndex = lastIndex,
                goingForward = goingForward,
                itemSize = itemSize,
                spacing = layout.mainAxisItemSpacing,
                viewportSize = viewportSize,
            )
            scrollToItem(pre.index, pre.scrollOffset)
            // 等一帧拿到预定位后的真实 item offset，再算第二阶段入场距离。
            withFrameNanos {}
            animateFarJumpFinish(
                index = index,
                goingForward = goingForward,
                plannedRemainingPx = remaining,
            )
        }
    }
}

private suspend fun LazyListState.animateRemainingToFullyVisible(index: Int) {
    val layout = layoutInfo
    val visible = layout.visibleItemsInfo
    if (visible.isEmpty()) {
        scrollToItem(index)
        return
    }
    val item = visible.firstOrNull { it.index == index }
    val lastIndex = layout.totalItemsCount - 1
    val lastVisible = visible.last()
    val isBoundary = index <= 0 || index >= lastIndex
    val delta = when {
        index >= lastIndex -> episodeRailRemainingToEndPx(
            lastVisibleIndex = lastVisible.index,
            lastVisibleOffset = lastVisible.offset,
            lastVisibleSize = lastVisible.size,
            lastIndex = lastIndex,
            spacing = layout.mainAxisItemSpacing,
            viewportEndOffset = layout.viewportEndOffset,
            afterContentPadding = layout.afterContentPadding,
        )
        item != null && isBoundary -> episodeRailFinalAlignDeltaPx(
            index = index,
            lastIndex = lastIndex,
            itemOffset = item.offset,
            itemSize = item.size,
            viewportStart = layout.viewportStartOffset,
            viewportEnd = layout.viewportEndOffset,
            afterContentPadding = layout.afterContentPadding,
        )
        item != null -> episodeRailScrollDeltaPx(
            index = index,
            lastIndex = lastIndex,
            itemOffset = item.offset,
            itemSize = item.size,
            viewportStart = layout.viewportStartOffset,
            viewportEnd = layout.viewportEndOffset,
        )
        else -> episodeRailEstimatedScrollDeltaPx(
            targetIndex = index,
            lastIndex = lastIndex,
            firstVisibleIndex = firstVisibleItemIndex,
            firstVisibleScrollOffset = firstVisibleItemScrollOffset,
            visible = visible,
            viewportStart = layout.viewportStartOffset,
            viewportEnd = layout.viewportEndOffset,
        )
    }
    if (delta != 0f) {
        animateScrollBy(delta, EpisodeRailScrollAnimation)
    }
}

/**
 * 远距第二阶段：用预定位后的真实布局把目标从视口外/边缘送到最终对齐位置。
 * 末卡预定位后往往还在 visibleItemsInfo 之外，必须按可见项推算它的 offset，
 * 不能退回预定 remaining（那会少滚一截，末卡停在窗外）。
 */
private suspend fun LazyListState.animateFarJumpFinish(
    index: Int,
    goingForward: Boolean,
    plannedRemainingPx: Int,
) {
    val layout = layoutInfo
    val visible = layout.visibleItemsInfo
    val lastIndex = layout.totalItemsCount - 1
    val lastVisible = visible.lastOrNull()
    if (index >= lastIndex && lastVisible != null) {
        val delta = episodeRailRemainingToEndPx(
            lastVisibleIndex = lastVisible.index,
            lastVisibleOffset = lastVisible.offset,
            lastVisibleSize = lastVisible.size,
            lastIndex = lastIndex,
            spacing = layout.mainAxisItemSpacing,
            viewportEndOffset = layout.viewportEndOffset,
            afterContentPadding = layout.afterContentPadding,
        )
        if (delta != 0f) {
            animateScrollBy(delta, EpisodeRailFarEntranceAnimation)
        }
        return
    }
    val item = visible.firstOrNull { it.index == index }
    val itemSize = item?.size ?: visible.firstOrNull()?.size
    val itemOffset = when {
        item != null -> item.offset
        itemSize != null && visible.isNotEmpty() -> {
            val ref = if (goingForward) visible.last() else visible.first()
            episodeRailEstimateItemOffsetPx(
                targetIndex = index,
                referenceIndex = ref.index,
                referenceOffset = ref.offset,
                itemSize = itemSize,
                spacing = layout.mainAxisItemSpacing,
            )
        }
        else -> null
    }
    val measured = if (itemOffset != null && itemSize != null) {
        episodeRailFinalAlignDeltaPx(
            index = index,
            lastIndex = lastIndex,
            itemOffset = itemOffset,
            itemSize = itemSize,
            viewportStart = layout.viewportStartOffset,
            viewportEnd = layout.viewportEndOffset,
            afterContentPadding = layout.afterContentPadding,
        )
    } else {
        null
    }
    val planned = if (goingForward) plannedRemainingPx.toFloat() else -plannedRemainingPx.toFloat()
    val delta = when {
        measured != null && measured != 0f -> measured
        else -> planned
    }
    if (delta != 0f) {
        animateScrollBy(delta, EpisodeRailFarEntranceAnimation)
    }
}

internal fun episodeRailEstimateItemOffsetPx(
    targetIndex: Int,
    referenceIndex: Int,
    referenceOffset: Int,
    itemSize: Int,
    spacing: Int,
): Int {
    val stride = (itemSize + spacing).coerceAtLeast(1)
    return referenceOffset + (targetIndex - referenceIndex) * stride
}

internal fun episodeRailScrollDeltaPx(
    index: Int,
    lastIndex: Int,
    itemOffset: Int,
    itemSize: Int,
    viewportStart: Int,
    viewportEnd: Int,
): Float {
    val fullyVisible = itemOffset >= viewportStart && itemOffset + itemSize <= viewportEnd
    if (fullyVisible) return 0f
    return when (index) {
        0 -> (itemOffset - viewportStart).toFloat()
        lastIndex -> (itemOffset + itemSize - viewportEnd).toFloat()
        else -> when {
            itemOffset < viewportStart -> (itemOffset - viewportStart).toFloat()
            itemOffset + itemSize > viewportEnd -> (itemOffset + itemSize - viewportEnd).toFloat()
            else -> 0f
        }
    }
}

/**
 * 远距收尾对齐：第一集贴列表起点，最后一集贴列表终点，其余贴视口起点。
 * 不因「当前已完整可见」归零，专门给两阶段跳转的第二段用。
 *
 * 末集剩余距离必须用 [episodeRailRemainingToEndPx] 同一套比较，不能拿
 * `layout.viewportSize.width` 当 mainAxis：Compose 1.11 的可用主轴是
 * 视口宽减去 before+after content padding。
 */
internal fun episodeRailFinalAlignDeltaPx(
    index: Int,
    lastIndex: Int,
    itemOffset: Int,
    itemSize: Int,
    viewportStart: Int,
    viewportEnd: Int,
    afterContentPadding: Int = 0,
): Float = when {
    index <= 0 -> (itemOffset - viewportStart).toFloat()
    index >= lastIndex -> episodeRailRemainingToEndPx(
        lastVisibleIndex = index,
        lastVisibleOffset = itemOffset,
        lastVisibleSize = itemSize,
        lastIndex = lastIndex,
        spacing = 0,
        viewportEndOffset = viewportEnd,
        afterContentPadding = afterContentPadding,
    )
    else -> (itemOffset - viewportStart).toFloat()
}

/**
 * 滚到列表真正终点还差多少像素。
 *
 * 与 Compose 1.11 `LazyListMeasure.measureLazyList` 的 `canScrollForward` 同一比较：
 * `last.offset + last.size > mainAxisAvailableSize`，其中
 * `mainAxisAvailableSize = viewportEndOffset - afterContentPadding`。
 * `viewportEndOffset` 本身是「视口宽 − beforePadding」，不是视口宽 + afterPadding。
 *
 * 末卡还没进 `visibleItemsInfo` 时，用当前最后一张可见卡按 stride 外推。
 */
internal fun episodeRailRemainingToEndPx(
    lastVisibleIndex: Int,
    lastVisibleOffset: Int,
    lastVisibleSize: Int,
    lastIndex: Int,
    spacing: Int,
    viewportEndOffset: Int,
    afterContentPadding: Int,
): Float {
    val mainAxisAvailable = viewportEndOffset - afterContentPadding
    val lastOffset = if (lastVisibleIndex >= lastIndex) {
        lastVisibleOffset
    } else {
        val stride = (lastVisibleSize + spacing).coerceAtLeast(1)
        lastVisibleOffset + (lastIndex - lastVisibleIndex) * stride
    }
    return (lastOffset + lastVisibleSize - mainAxisAvailable).toFloat()
}

internal fun episodeRailEstimatedScrollDeltaPx(
    targetIndex: Int,
    lastIndex: Int,
    firstVisibleIndex: Int,
    firstVisibleScrollOffset: Int,
    visible: List<LazyListItemInfo>,
    viewportStart: Int,
    viewportEnd: Int,
): Float {
    val template = visible.first()
    val stride = if (visible.size >= 2) {
        kotlin.math.abs(visible[1].offset - visible[0].offset)
    } else {
        template.size
    }
    if (stride <= 0) return 0f
    val currentPx = firstVisibleIndex * stride + firstVisibleScrollOffset
    val viewportSize = viewportEnd - viewportStart
    val targetPx = when (targetIndex) {
        lastIndex -> (targetIndex * stride - (viewportSize - template.size)).coerceAtLeast(0)
        else -> targetIndex * stride
    }
    return (targetPx - currentPx).toFloat()
}
