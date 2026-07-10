package me.paxton.yanamix.ui.foundation.image

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import coil3.Image
import coil3.ImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import kotlinx.coroutines.delay
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusS

/**
 * 异步媒体图片。统一承载方案 C 的加载与动画策略：
 *
 * - 内存缓存命中（本进程内已加载过且未被 LRU 淘汰）：用 [Image] + [asPainter] 同步直接渲染，
 *   绕过 [SubcomposeAsyncImage] 的 loading 子组合，无闪烁、无动画——满足「已加载过不反复进加载态」。
 * - 内存未命中（首次加载或被 LRU 淘汰后需磁盘解码）：[SubcomposeAsyncImage] + Coil 原生 crossfade
 *   + 失败退避重试；Coil 在内存命中时自动跳过 crossfade，故磁盘解码与首次加载都播 crossfade。
 * - 失败不伪造成功：[onError] 回调推进调用方链路；按 [ImageRetrySpec] 退避重试，达到上限后显示错误占位，
 *   组件重新挂载（= 用户重新可见）时清放弃标记，触发自然重新加载。
 *
 * 调用方只需传 [url] + [loadImage]（是否允许发起加载）+ [onSuccess]/[onError]，不感知策略细节。
 * 显式设置 memoryCacheKey/diskCacheKey = url，使内存命中预判的 key 与请求执行用的 key 一致确定。
 *
 * [onImageLoaded] 在图片成功加载（内存命中或新加载完成）后回调一次，携带已解码的 [coil3.Image]，
 * 供场景动态主题（ADR-0031 §4.2 / §4.3）经 `CoverColorExtractor` 取色——取色与渲染同源、不重复发起请求。
 * 默认空，对现有调用方非破坏。失败、占位、未加载完成均不回调（取色失败由调用方按「保留上次种子」处理）。
 *
 * @param loadImage 为 false 时仅显示占位、不发请求；沿用「追加不回退」语义——一旦 true 不应翻回 false，
 *   否则来回滑动会出现已渲染/未渲染硬切闪烁。
 *
 * @param fullSize 为 true 时按源图原始分辨率解码（[Size.ORIGINAL]）并使用独立内存缓存键（`"$url@full"`）。
 *   供全屏 hero 图（推荐页 / 详情页顶部大图）使用：默认按布局约束解码的位图在窗口放大后会被 upscale 而模糊，
 *   且同一 URL 被小卡片（search/favorites/watch-history）按约束先解码占坑后，hero 命中分支会拿到小图同样糊。
 *   独立内存键让 hero 全分辨率位图与小卡片按约束位图各存各的，互不污染；hero 从全图缩放永不糊。
 *   磁盘缓存键仍用 [url]（磁盘存原始下载字节，与解码尺寸无关，避免同图重复落盘）。
 *   默认 false，对现有调用方（卡片 / logo / 头像等小图）非破坏，维持其低内存的按约束解码。
 */
@Composable
fun AsyncMediaImage(
    url: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderLabel: String? = contentDescription,
    loadingContent: (@Composable () -> Unit)? = null,
    errorContent: (@Composable () -> Unit)? = null,
    onSuccess: () -> Unit = {},
    onError: () -> Unit = {},
    loadImage: Boolean = true,
    preload: Boolean = false,
    fullSize: Boolean = false,
    onImageLoaded: (Image) -> Unit = {},
) {
    // 全尺寸 hero 用独立内存缓存键，与小卡片的按约束解码分槽存储（见 fullSize 参数说明）。
    val memoryCacheKey = mediaImageMemoryCacheKey(url, fullSize)
    val platformContext = LocalPlatformContext.current
    val imageLoader = LocalImageLoader.current ?: remember(platformContext) { ImageLoader(platformContext) }
    val failedRegistry = LocalFailedImageRegistry.current

    // 组件重新挂载（= 用户重新可见）时清除放弃标记，触发自然重新加载。
    LaunchedEffect(url) {
        failedRegistry.clear(url)
    }

    // 挂载时查一次内存缓存决定走哪个分支，结果用 remember 锁定本次挂载的分支——加载过程中
    // 即使 Coil 把位图写入内存缓存也不切换分支，避免「SubcomposeAsyncImage 的 crossfade 播到一半
    // 被命中分支替换」造成整页闪烁。只在重新挂载（LazyList 回收后重新进入组合）时重查。
    // 命中时无视 loadImage——位图已在内存，渲染不发请求、无开销；loadImage 仅在「内存未命中」时
    // 阻止发起新加载。这同时避免纵向快速滚动时回收 rail 后重组首帧 loadImage 暂为 false 的 1 帧闪烁。
    val cached = remember(memoryCacheKey) { imageLoader.memoryCache?.get(MemoryCache.Key(memoryCacheKey)) }
    if (cached != null) {
        // 预加载模式下命中即达目的（位图已在内存），不绘制——预加载层尺寸为 0，绘制会因
        // ContentScale.Crop 在 0 尺寸上算出负 inset 而崩溃，且预加载无需可见输出。
        if (!preload) {
            val painter = remember(cached.image, platformContext) {
                cached.image.asPainter(platformContext)
            }
            Image(
                painter = painter,
                contentDescription = contentDescription,
                modifier = modifier,
                alignment = Alignment.Center,
                contentScale = contentScale,
                alpha = DefaultAlpha,
                colorFilter = null,
            )
        }
        // 命中即视为「已尝试结束且成功」，推进调用方链路；LaunchedEffect 保证每次挂载只触发一次。
        // 内存命中分支的取色回调用同源 cached.image，与渲染像素一致；preload 模式下也回调（位图已在内存，
        // 取色不依赖可见输出）。
        LaunchedEffect(url) {
            onSuccess()
            onImageLoaded(cached.image)
        }
        return
    }

    // 内存未命中：以下分支才受 loadImage 约束（阻止发起新的网络/磁盘加载）。
    if (!loadImage) {
        loadingContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
        return
    }

    if (failedRegistry.isGivenUp(url)) {
        errorContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
        // 失败也推进调用方链路（失败不阻塞预加载链），与未命中分支 onError 对齐。
        LaunchedEffect(url) { onError() }
        return
    }

    // 未命中：SubcomposeAsyncImage + crossfade + 退避重试。
    var retryNonce by remember(url) { mutableIntStateOf(0) }
    var errorTick by remember(url) { mutableIntStateOf(0) }

    val request = remember(url, memoryCacheKey, fullSize) {
        ImageRequest.Builder(platformContext)
            .data(url)
            // 内存键随 fullSize 切换（url@full / url）；磁盘键恒为 url（原始字节与解码尺寸无关）。
            .memoryCacheKey(memoryCacheKey)
            .diskCacheKey(url)
            .apply { if (fullSize) size(Size.ORIGINAL) }
            .crossfade(ImageTransitionSpec.crossfadeMillis)
            .build()
    }

    // 退避：onError 触发 errorTick++，本效应按退避延时后 bump retryNonce 重发请求；达到上限则停止。
    LaunchedEffect(url, errorTick) {
        if (errorTick == 0) return@LaunchedEffect
        val count = failedRegistry.count(url)
        if (count >= ImageRetrySpec.maxRetries) return@LaunchedEffect
        delay(ImageRetrySpec.delayFor(count))
        retryNonce++
    }

    key(retryNonce) {
        SubcomposeAsyncImage(
            model = request,
            contentDescription = contentDescription,
            imageLoader = imageLoader,
            modifier = modifier,
            contentScale = contentScale,
            onSuccess = {
                failedRegistry.clear(url)
                onSuccess()
                // SubcomposeAsyncImage 的 onSuccess 是零参回调，不直接暴露已加载 Image。
                // Coil 在 onSuccess 触发前已把解码结果写入内存缓存（key=url），故此处查内存缓存取 Image
                // 交给 onImageLoaded，与内存命中分支同源。onSuccess 与缓存写入是 Coil 内部顺序保证的。
                val loaded = imageLoader.memoryCache?.get(MemoryCache.Key(memoryCacheKey))?.image
                if (loaded != null) onImageLoaded(loaded)
            },
            onError = {
                failedRegistry.increment(url)
                onError()
                errorTick++
            },
            loading = {
                loadingContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
            },
            error = {
                errorContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
            },
        )
    }
}

/**
 * 计算 [AsyncMediaImage] 的内存缓存键。
 *
 * [fullSize]=false（卡片 / logo / 头像等小图）：键为 [url] 本身，沿用「同 URL 共用一张按约束解码位图」。
 * [fullSize]=true（全屏 hero）：键为 `"$url@full"`，与按约束解码分槽存储，使 hero 的全分辨率位图不被
 * 小卡片先占坑的小图污染，也不会反过来把全图压给小卡片。仅作用于内存键；磁盘键恒为 [url]。
 */
internal fun mediaImageMemoryCacheKey(url: String, fullSize: Boolean): String =
    if (fullSize) "$url@full" else url

/**
 * Logo image that renders nothing while loading, on error, or when [url] is null. Unlike
 * [AsyncMediaImage] there is no placeholder box, so a missing or still-loading logo leaves the layout
 * empty rather than showing a labelled rectangle — suited to the player overlay's optional title logo.
 */
@Composable
fun AsyncLogoImage(
    url: String?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.CenterStart,
) {
    if (url == null) return
    SubcomposeAsyncImage(
        model = url,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = ContentScale.Fit,
        alignment = alignment,
        loading = {},
        error = {},
    )
}

@Composable
private fun ImagePlaceholder(label: String?) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(cornerRadiusS))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (label != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
