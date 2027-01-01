package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageRequestMode
import me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicy
import me.paxton.yanamix.ui.foundation.theme.isNeutralPageForegroundLight

// 推荐区「离屏页」预热并发窗口（§三「合理并发上限」）。
// 依据：§三 明确要求合理并发上限；当前页/入场页由可见渲染路径直接加载，本窗口只约束「离屏页」的离屏预热，
// 避免一次性对全部离屏页发起网络预热造成带宽争抢。触发条件=离屏未终态槽位数 > 窗口；影响范围=仅离屏预热调度顺序，
// 不改变可见页加载与成功路径；可观测=每槽经 AsyncMediaImage Standard 路径自带 FailedImageRegistry 计数；可调。
// internal：供 recommendationPreloadActiveSlots 的并发窗口纯函数单测直接引用同一常量。
internal const val RecommendationPreloadConcurrency: Int = 3

// 离屏预热的资源类型（背景优先于 Logo）。
internal enum class RecommendationPreloadImageRole { Background, Logo }

// 离屏预热队列的一个槽位（页索引 + 资源类型）。
internal data class RecommendationPreloadSlot(
    val index: Int,
    val role: RecommendationPreloadImageRole,
)

// ── 背景优先离屏预热：按 §三 优先级 [当前bg,当前logo,下页bg,下页logo,其余bg…,其余logo…] 预热离屏页 ──
// 已渲染页（当前页恒渲染、过渡期入场页也渲染）走渲染路径加载，这里跳过；仅约束离屏页并发窗口。
@Composable
internal fun RecommendationBackgroundFirstPreloader(
    items: List<MediaItem>,
    currentIndex: Int,
    renderedIndexes: Set<Int>,
    terminalSlots: List<RecommendationPreloadSlot>,
    onSlotTerminal: (RecommendationPreloadSlot) -> Unit,
) {
    if (items.size <= 1) return
    // 预热的 Logo 变体必须与渲染侧同判据（isNeutralPageForegroundLight，ADR-0050），
    // 否则预热的是另一张、渲染时反而不命中缓存；毛玻璃关闭时等价于改动前行为。
    val preferLightLogo = isNeutralPageForegroundLight()
    val queue = remember(items, currentIndex) { recommendationPreloadQueue(items.size, currentIndex) }
    val activeSlots = recommendationPreloadActiveSlots(
        queue = queue,
        renderedIndexes = renderedIndexes,
        terminalSlots = terminalSlots.toSet(),
        concurrency = RecommendationPreloadConcurrency,
    )
    activeSlots.forEach { slot ->
        val media = items.getOrNull(slot.index) ?: return@forEach
        key(slot.index, slot.role, media.ref) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0f),
            ) {
                RecommendationSlotWarmer(
                    url = recommendationSlotUrl(media, slot.role, preferLightLogo),
                    onTerminal = { onSlotTerminal(slot) },
                )
            }
        }
    }
}

// 单资源离屏预热：先 CacheOnlyProbe 探磁盘缓存（命中即复用、零网络）；未命中转 Standard 网络加载，
// 由 AsyncMediaImage 的 FailedImageRegistry 承担重试/退避（§三 失败重试）。成功或彻底失败均标终态释放窗口（§八）。
@Composable
private fun RecommendationSlotWarmer(
    url: String?,
    onTerminal: () -> Unit,
) {
    if (url == null) {
        LaunchedEffect(Unit) { onTerminal() }
        return
    }
    // 三态：null=探测中；true=磁盘命中（复用）；false=未命中→转网络。
    var probeResult by remember(url) { mutableStateOf<Boolean?>(null) }
    var terminal by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url, terminal) { if (terminal) onTerminal() }

    when (probeResult) {
        null -> AsyncMediaImage(
            url = url,
            contentDescription = "",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            placeholderLabel = null,
            transitionPolicy = ImageTransitionPolicy.Preload,
            requestMode = ImageRequestMode.CacheOnlyProbe,
            fullSize = true,
            onSuccess = { probeResult = true; terminal = true },
            onError = { probeResult = false },
        )
        false -> AsyncMediaImage(
            url = url,
            contentDescription = "",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            placeholderLabel = null,
            transitionPolicy = ImageTransitionPolicy.Preload,
            requestMode = ImageRequestMode.Standard,
            fullSize = true,
            onSuccess = { terminal = true },
            onTerminalError = { terminal = true },
        )
        true -> Unit
    }
}

private fun recommendationSlotUrl(
    media: MediaItem,
    role: RecommendationPreloadImageRole,
    preferLightLogo: Boolean,
): String? = when (role) {
    RecommendationPreloadImageRole.Background ->
        // 与 hero 渲染同为 fullSize（原图）消费，用 fullSizeUrl 保证预热与 hero 命中同一缓存键。
        media.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.fullSizeUrl
            ?: media.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.fullSizeUrl
            ?: media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.fullSizeUrl
    RecommendationPreloadImageRole.Logo -> {
        val logo = media.images.firstOrNull { it.kind == MediaImageKind.Logo }?.fullSizeUrl
        val light = media.images.firstOrNull { it.kind == MediaImageKind.LogoLight }?.fullSizeUrl
        if (preferLightLogo) (light ?: logo) else (logo ?: light)
    }
}

// 离屏预热优先级队列（§三）：近端两页（当前、下一页）背景+Logo 交替，远端页先全部背景后全部 Logo。
internal fun recommendationPreloadQueue(
    itemCount: Int,
    currentIndex: Int,
): List<RecommendationPreloadSlot> {
    if (itemCount <= 0) return emptyList()
    val order = (0 until itemCount).map { (currentIndex + it).floorMod(itemCount) }
    val nearCount = minOf(2, order.size)
    val queue = mutableListOf<RecommendationPreloadSlot>()
    for (i in 0 until nearCount) {
        queue += RecommendationPreloadSlot(order[i], RecommendationPreloadImageRole.Background)
        queue += RecommendationPreloadSlot(order[i], RecommendationPreloadImageRole.Logo)
    }
    for (i in nearCount until order.size) {
        queue += RecommendationPreloadSlot(order[i], RecommendationPreloadImageRole.Background)
    }
    for (i in nearCount until order.size) {
        queue += RecommendationPreloadSlot(order[i], RecommendationPreloadImageRole.Logo)
    }
    return queue
}

// 从优先级队列中取当前应活跃的预热槽位：跳过已渲染页与已终态槽位，取前 concurrency 个（§三 并发窗口）。
internal fun recommendationPreloadActiveSlots(
    queue: List<RecommendationPreloadSlot>,
    renderedIndexes: Set<Int>,
    terminalSlots: Set<RecommendationPreloadSlot>,
    concurrency: Int,
): List<RecommendationPreloadSlot> {
    if (concurrency <= 0) return emptyList()
    return queue.asSequence()
        .filter { it.index !in renderedIndexes }
        .filter { it !in terminalSlots }
        .take(concurrency)
        .toList()
}
