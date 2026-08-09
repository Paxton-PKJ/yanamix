package me.paxton.yanamix.ui.foundation.image

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import coil3.Image
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import coil3.compose.AsyncImagePainter
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import coil3.compose.SubcomposeAsyncImageScope
import coil3.compose.asPainter
import coil3.decode.DataSource
import coil3.memory.MemoryCache
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusS

/**
 * 异步媒体图片。所有 memory/disk/failure key 都从同一个 [ImageRequestIdentity] 派生：
 * authenticated source 按 server/user 隔离，公开或本地图标按 [publicContentKey] 标识内容版本；
 * constrained/full 解码分别持有内存与失败状态，磁盘仍共享同一 source 的原始下载字节。
 *
 * consumer 挂载/卸载不会清除共享失败状态。只有当前 identity 加载成功、用户显式重试
 * （[FailedImageRegistry.retry]）或全局清理才会 reset 对应状态。
 *
 * 既有加载策略保持不变：内存命中同步渲染；未命中时使用 Coil crossfade；失败按 [ImageRetrySpec]
 * 退避重试；[fullSize] 仍使用 [Size.ORIGINAL]；[preload] 命中时不绘制 0 尺寸内容。
 *
 * @param publicContentKey 非空时明确声明该 source 是公开/本地内容，键由内容或 generation 标识；
 *   null 时由 App 注入的 [ImageSourceIdentityResolver] 根据当前服务器 session 解析认证 scope。
 */
@Composable
fun AsyncMediaImage(
    url: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    placeholderLabel: String? = contentDescription,
    loadingContent: (@Composable () -> Unit)? = null,
    errorContent: (@Composable () -> Unit)? = null,
    onSuccess: () -> Unit = {},
    onError: () -> Unit = {},
    onTerminalError: () -> Unit = {},
    loadImage: Boolean = true,
    preload: Boolean = false,
    fullSize: Boolean = false,
    publicContentKey: String? = null,
    transitionPolicy: ImageTransitionPolicy = ImageTransitionPolicy.Standard,
    requestMode: ImageRequestMode = ImageRequestMode.Standard,
    onImageLoaded: (Image) -> Unit = {},
) {
    val platformContext = LocalPlatformContext.current
    val imageLoader = LocalImageLoader.current ?: remember(platformContext) { ImageLoader(platformContext) }
    val failedRegistry = LocalFailedImageRegistry.current
    val sourceResolver = LocalImageSourceIdentityResolver.current
    val identityRevision = LocalImageIdentityRevision.current
    val sourceResolutionCache = LocalImageSourceResolutionCache.current
    val initialResolution = initialImageSourceResolution(
        url = url,
        publicContentKey = publicContentKey,
        identityRevision = identityRevision,
        cache = sourceResolutionCache,
    )
    val sourceResolution by produceState<ImageSourceResolution?>(
        initialResolution,
        url,
        publicContentKey,
        identityRevision,
        sourceResolutionCache,
    ) {
        if (value != null) return@produceState
        value = resolveImageSource(
            url = url,
            publicContentKey = publicContentKey,
            identityRevision = identityRevision,
            cache = sourceResolutionCache,
            resolver = sourceResolver,
        )
    }

    val ready = when (val resolution = sourceResolution) {
        null -> {
            loadingContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
            return
        }
        is ImageSourceResolution.Unavailable -> {
            errorContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
            LaunchedEffect(url, identityRevision, resolution) {
                onError()
                onTerminalError()
            }
            return
        }
        is ImageSourceResolution.Ready -> resolution
    }
    val identity = ImageRequestIdentity(
        source = ready.source,
        decodeClass = if (fullSize) ImageDecodeClass.Full else ImageDecodeClass.Constrained,
    )
    val memoryCacheKey = identity.memoryCacheKey
    val failureKey = identity.failureKey
    var terminalErrorReported by remember(identity) { mutableStateOf(false) }

    fun reportTerminalError() {
        if (!terminalErrorReported) {
            terminalErrorReported = true
            onTerminalError()
        }
    }

    val cached = remember(imageLoader, memoryCacheKey) {
        imageLoader.memoryCache?.get(MemoryCache.Key(memoryCacheKey))
    }
    if (cached != null) {
        if (!preload) {
            val painter = remember(cached.image, platformContext) {
                // 服务端缩略图/原图统一按 Size.ORIGINAL 解码，绘制期由 Skia 以 Medium 滤波高质量缩小到
                // 显示框（复刻 hero 锐利配方，避免解码期低质量降采样发糊）。见 ADR-0030/0045。
                cached.image.asPainter(platformContext, filterQuality = FilterQuality.Medium)
            }
            Image(
                painter = painter,
                contentDescription = contentDescription,
                modifier = modifier,
                alignment = alignment,
                contentScale = contentScale,
                alpha = DefaultAlpha,
                colorFilter = null,
            )
        }
        LaunchedEffect(identity) {
            failedRegistry.markSuccess(failureKey)
            onSuccess()
            onImageLoaded(cached.image)
        }
        return
    }

    if (!loadImage) {
        loadingContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
        return
    }

    if (requestMode == ImageRequestMode.Standard && failedRegistry.isGivenUp(failureKey)) {
        errorContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
        LaunchedEffect(identity) {
            onError()
            reportTerminalError()
        }
        return
    }

    var retryNonce by remember(identity) { mutableIntStateOf(0) }
    var errorTick by remember(identity) { mutableIntStateOf(0) }

    val request = remember(identity, ready.httpHeaders, transitionPolicy, requestMode) {
        buildYanamixImageRequest(
            platformContext = platformContext,
            identity = identity,
            httpHeaders = ready.httpHeaders,
            transitionPolicy = transitionPolicy,
            requestMode = requestMode,
        )
    }

    LaunchedEffect(identity, errorTick) {
        if (requestMode == ImageRequestMode.CacheOnlyProbe || errorTick == 0) return@LaunchedEffect
        val count = failedRegistry.count(failureKey)
        if (count >= ImageRetrySpec.maxRetries) return@LaunchedEffect
        delay(ImageRetrySpec.delayFor(count))
        retryNonce++
    }

    key(identity, retryNonce) {
        SubcomposeAsyncImage(
            model = request,
            contentDescription = contentDescription,
            imageLoader = imageLoader,
            modifier = modifier,
            contentScale = contentScale,
            alignment = alignment,
            // 高质量绘制期缩放：约束图源现为服务端 ~2× 缩略图，按 ORIGINAL 解码后由 Skia 在绘制期缩小到
            // 显示框。Medium（三线性/mipmap）在真实 2×→1× 缩小时比默认 Low 更平滑锐利（见 ADR-0030/0045）。
            filterQuality = FilterQuality.Medium,
            onSuccess = {
                failedRegistry.markSuccess(failureKey)
                onSuccess()
                val loaded = imageLoader.memoryCache?.get(MemoryCache.Key(memoryCacheKey))?.image
                if (loaded != null) onImageLoaded(loaded)
            },
            onError = {
                val failureCount = if (requestMode == ImageRequestMode.Standard) {
                    failedRegistry.increment(failureKey).also { errorTick++ }
                } else {
                    0
                }
                if (imageFailureIsTerminal(requestMode, failureCount)) reportTerminalError()
                onError()
            },
            success = { state ->
                DataSourceAwareImageContent(
                    state = state,
                    transitionPolicy = transitionPolicy,
                )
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

internal suspend fun resolveImageSource(
    url: String,
    publicContentKey: String?,
    identityRevision: Int,
    cache: ImageSourceResolutionCache,
    resolver: ImageSourceIdentityResolver,
): ImageSourceResolution {
    initialImageSourceResolution(url, publicContentKey, identityRevision, cache)?.let { return it }
    val resolution = try {
        resolver.resolve(url)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        ImageSourceResolution.Unavailable(error)
    }
    cache.record(identityRevision = identityRevision, url = url, resolution = resolution)
    return resolution
}

internal fun buildYanamixImageRequest(
    platformContext: PlatformContext,
    identity: ImageRequestIdentity,
    httpHeaders: Map<String, String>,
    transitionPolicy: ImageTransitionPolicy,
    requestMode: ImageRequestMode,
    widthPx: Int? = null,
    heightPx: Int? = null,
): ImageRequest = ImageRequest.Builder(platformContext)
    .data(identity.url)
    .apply {
        if (httpHeaders.isNotEmpty()) {
            httpHeaders(
                NetworkHeaders.Builder().apply {
                    httpHeaders.forEach { (name, value) -> set(name, value) }
                }.build(),
            )
        }
    }
    .memoryCacheKey(identity.memoryCacheKey)
    .diskCacheKey(identity.diskCacheKey)
    .apply {
        if (requestMode == ImageRequestMode.CacheOnlyProbe) {
            networkCachePolicy(CachePolicy.DISABLED)
        }
    }
    .apply {
        // 统一按 Size.ORIGINAL 解码：约束图的 url 已是服务端按类型限尺寸的缩略图（~2× 显示框，见
        // EmbyMediaMapper.imageUrl），体积小；按原生尺寸解码后交给绘制期 GPU 高质量缩小（FilterQuality.Medium），
        // 复刻 hero 的锐利路径，避免 Coil 解码期低质量降采样导致发糊。这也让预热与在屏路径产出同尺寸位图，
        // 消除「尺寸无关缓存 key + 先解码者定尺寸」的旧污染问题（见 ADR-0030/0045）。widthPx/heightPx 保留
        // 兼容签名，但不再驱动解码尺寸。
        size(Size.ORIGINAL)
    }
    .apply {
        if (transitionPolicy == ImageTransitionPolicy.Standard) {
            crossfade(ImageTransitionSpec.crossfadeMillis)
        }
    }
    .build()

internal fun imageFailureIsTerminal(
    requestMode: ImageRequestMode,
    failureCount: Int,
): Boolean = requestMode != ImageRequestMode.Standard || failureCount >= ImageRetrySpec.maxRetries

@Composable
private fun SubcomposeAsyncImageScope.DataSourceAwareImageContent(
    state: AsyncImagePainter.State.Success,
    transitionPolicy: ImageTransitionPolicy,
) {
    val animatePendingResult = shouldAnimateImageTransition(
        policy = transitionPolicy,
        dataSource = state.result.dataSource,
    ) && transitionPolicy == ImageTransitionPolicy.PendingWhenVisible
    val alpha = remember(state.result, transitionPolicy) {
        Animatable(if (animatePendingResult) 0f else 1f)
    }
    LaunchedEffect(state.result, transitionPolicy) {
        if (animatePendingResult) {
            alpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(ImageTransitionSpec.crossfadeMillis),
            )
        }
    }
    SubcomposeAsyncImageContent(alpha = alpha.value)
}

/**
 * Optional title/logo image. It shares the same authenticated request identity, cache keys and failure/retry
 * ownership as [AsyncMediaImage], but renders no placeholder while resolving, loading or failing.
 */
@Composable
fun AsyncLogoImage(
    url: String?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.CenterStart,
) {
    if (url == null) return
    AsyncMediaImage(
        url = url,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = ContentScale.Fit,
        alignment = alignment,
        placeholderLabel = null,
        loadingContent = {},
        errorContent = {},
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
