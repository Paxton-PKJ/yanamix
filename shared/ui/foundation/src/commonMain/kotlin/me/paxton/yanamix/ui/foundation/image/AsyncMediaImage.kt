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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import coil3.Image
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import coil3.compose.AsyncImagePainter
import coil3.compose.asPainter
import coil3.compose.rememberAsyncImagePainter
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
import androidx.compose.runtime.collectAsState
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
    contentDescription: String?,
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
    /**
     * 日志类型标识（稳定 key）。本地图标类调用点必须给出，否则其内容哈希文件名会被当成类型，
     * 使同一批图标裂成一图一棵日志树（见 [ImageLogScope.KindServerIcon]）。
     */
    logKind: String? = null,
) {
    val platformContext = LocalPlatformContext.current
    val imageLoader = LocalImageLoader.current ?: remember(platformContext) { ImageLoader(platformContext) }
    val failedRegistry = LocalFailedImageRegistry.current
    val sourceResolver = LocalImageSourceIdentityResolver.current
    val identityRevision = LocalImageIdentityRevision.current
    val sourceResolutionCache = LocalImageSourceResolutionCache.current
    // 日志归组用的页面标识：就地读取，故所有调用点无需传参（见 LocalImagePageScope）。
    val logPageScope = LocalImagePageScope.current
    // 本次页面访问令牌：图片日志树的硬边界，同样就地读取（见 LocalImagePageVisit）。
    val logPageVisit = LocalImagePageVisit.current
    val initialResolution = initialImageSourceResolution(
        url = url,
        publicContentKey = publicContentKey,
        identityRevision = identityRevision,
        cache = sourceResolutionCache,
    )
    // 来源状态按输入键持有：url / publicContentKey / identityRevision / cache 任一原位变化都换一份新状态，
    // 以同步可得的初值（公开内容或缓存命中）起步，否则回到占位并重新解析。
    // 不能用 produceState(initial, keys) { if (value != null) return }：它的状态对象只在首次组合时创建，
    // key 只重启生产协程，首次得到 Ready 后换 url 或换用户，协程看到旧值即返回，请求继续打向旧来源。
    val sourceResolutionState = remember(url, publicContentKey, identityRevision, sourceResolutionCache) {
        mutableStateOf<ImageSourceResolution?>(initialResolution)
    }
    LaunchedEffect(sourceResolutionState) {
        if (sourceResolutionState.value != null) return@LaunchedEffect
        sourceResolutionState.value = resolveImageSource(
            url = url,
            publicContentKey = publicContentKey,
            identityRevision = identityRevision,
            cache = sourceResolutionCache,
            resolver = sourceResolver,
        )
    }
    val sourceResolution by sourceResolutionState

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

    val isGivenUp = requestMode == ImageRequestMode.Standard && failedRegistry.isGivenUp(failureKey)
    LaunchedEffect(identity, isGivenUp) {
        if (!isGivenUp) {
            terminalErrorReported = false
        }
    }
    if (isGivenUp) {
        errorContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
        LaunchedEffect(identity) {
            onError()
            reportTerminalError()
        }
        return
    }

    var retryNonce by remember(identity) { mutableIntStateOf(0) }
    var errorTick by remember(identity) { mutableIntStateOf(0) }

    // 页面归属：由所在路由条目提供（壳层在 entryProvider 里按条目自身路由注入 LocalImagePageScope），
    // 故它随**组合树位置**固定、不随导航变化，读到的恒是「这段 UI 属于哪个页面」。
    //
    // 历史坑（两次）：该值曾由全局 currentRoute 派生。
    // 1. 放进 remember key → 导航即重建请求、Coil 重跑一轮，且日志错标成新页面。
    // 2. 改为 remember(identity) 捕获后仍不够：identity 因滚动复用 / 服务器切换 / identityRevision
    //    变化而刷新时会**重新捕获**，那一刻读到的仍是当时的全局路由。播放覆盖层盖在标签内容之上、
    //    底层页面并未卸载，于是进播放器后底层卡片刷新 identity 就会被记成「播放器」——日志出现
    //    「播放器 · Images/Primary」（播放器只有一张 logo，那些 URL 来自多台服务器的列表卡片）。
    // 根因是「全局单值 + 按时间捕获」，改为按组合树位置提供后彻底消失（ADR-0048 决策 17）。
    //
    // 该字段只进 Coil extras 供日志归组、不参与缓存 key，故不列入下面 request 的 remember key——
    // 否则页面标识变化会白白重建请求（坑 1）。logPageScope 在本函数顶部就地读取。
    // 服务器显示名（logServerName）与本次访问令牌（logPageVisit）同理不列入 key：都只进 extras 供日志
    // 归组，改名或换访问令牌都不应重建请求。
    val request = remember(identity, ready.httpHeaders, transitionPolicy, requestMode) {
        buildYanamixImageRequest(
            platformContext = platformContext,
            identity = identity,
            httpHeaders = ready.httpHeaders,
            transitionPolicy = transitionPolicy,
            requestMode = requestMode,
            logPageScope = logPageScope,
            logServerName = ready.logServerName,
            logPageVisit = logPageVisit,
            logKind = logKind,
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
        // 不用 `SubcomposeAsyncImage`：它为了「按布局约束解析请求尺寸」而引入一层 `SubcomposeLayout`，
        // 而本项目所有请求都固定 `size(Size.ORIGINAL)`（见 buildYanamixImageRequest 的说明），
        // 那层子组合的唯一理由并不成立——却让每张图都多一次子组合 + 独立的测量/布局通道。
        // 改为 `rememberAsyncImagePainter` + 就地按状态分支，语义等价、少一层子组合。
        //
        // loading/error 分支仍包一层带 [modifier] 的 Box：`SubcomposeAsyncImage` 的占位内容原本落在
        // 承载 modifier 的外层盒子里，若直接裸调占位，靠 modifier 定尺寸的调用点会塌成 0 尺寸。
        val painter = rememberAsyncImagePainter(
            model = request,
            imageLoader = imageLoader,
            contentScale = contentScale,
            // 高质量绘制期缩放：约束图源现为服务端 ~2× 缩略图，按 ORIGINAL 解码后由 Skia 在绘制期缩小到
            // 显示框。Medium（三线性/mipmap）在真实 2×→1× 缩小时比默认 Low 更平滑锐利（见 ADR-0030/0045）。
            filterQuality = FilterQuality.Medium,
        )
        val state by painter.state.collectAsState()
        // 成功 / 失败回调改由状态驱动。用 LaunchedEffect 而非 onState 回调：onState 在绘制/加载线程语义下
        // 会在组合期外触发，而这些回调会写快照状态（failedRegistry / errorTick / onImageLoaded）。
        LaunchedEffect(state) {
            when (val current = state) {
                is AsyncImagePainter.State.Success -> {
                    failedRegistry.markSuccess(failureKey)
                    onSuccess()
                    val loaded = imageLoader.memoryCache?.get(MemoryCache.Key(memoryCacheKey))?.image
                        ?: (current.result.image)
                    onImageLoaded(loaded)
                }
                is AsyncImagePainter.State.Error -> {
                    val failureCount = if (requestMode == ImageRequestMode.Standard) {
                        failedRegistry.increment(failureKey).also { errorTick++ }
                    } else {
                        0
                    }
                    if (imageFailureIsTerminal(requestMode, failureCount)) reportTerminalError()
                    onError()
                }
                else -> Unit
            }
        }
        when (val current = state) {
            is AsyncImagePainter.State.Success -> DataSourceAwareImageContent(
                painter = painter,
                state = current,
                contentDescription = contentDescription,
                modifier = modifier,
                alignment = alignment,
                contentScale = contentScale,
                transitionPolicy = transitionPolicy,
            )
            is AsyncImagePainter.State.Error -> Box(modifier) {
                errorContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
            }
            else -> Box(modifier) {
                loadingContent?.invoke() ?: ImagePlaceholder(placeholderLabel)
            }
        }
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
    return cache.resolve(identityRevision, url) {
        try {
            resolver.resolve(url)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            ImageSourceResolution.Unavailable(error)
        }
    }
}

internal fun buildYanamixImageRequest(
    platformContext: PlatformContext,
    identity: ImageRequestIdentity,
    httpHeaders: Map<String, String>,
    transitionPolicy: ImageTransitionPolicy,
    requestMode: ImageRequestMode,
    widthPx: Int? = null,
    heightPx: Int? = null,
    // 日志归组标签（页面 + 服务器 + 图片类型 + 本次访问）：仅进程内经 Coil extras 传给 app-shell 的
    // Coil Interceptor，不参与缓存 key、不发往服务器（extras 在 ktor3 桥接处被丢弃）。见 ImageLogScope。
    logPageScope: String? = null,
    logServerName: String? = null,
    logPageVisit: String? = null,
    /**
     * 显式图片类型（稳定 key，见 [ImageLogScope.KindServerIcon]）。为 null 时由 URL 派生。
     *
     * 本地图标必须显式给出：其文件名是内容哈希，URL 派生会得到每张图各不相同的无意义标识，日志遂裂成
     * 一图一树（见 [ImageLogScope.KindServerIcon] 的说明）。
     */
    logKind: String? = null,
): ImageRequest = ImageRequest.Builder(platformContext)
    .data(identity.url)
    .apply {
        extras[ImageLogScope.PageKey] = logPageScope
        extras[ImageLogScope.KindKey] = logKind ?: imageLogKindOf(identity.url)
        extras[ImageLogScope.ServerNameKey] = logServerName
        extras[ImageLogScope.PageVisitKey] = logPageVisit
    }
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

/**
 * 图片成功态内容：按数据来源决定是否播放淡入。
 *
 * 迁出 `SubcomposeAsyncImage` 后不再有 `SubcomposeAsyncImageScope`，改为直接 [Image]。
 * `SubcomposeAsyncImageContent` 的语义就是「用同一个 painter + 同一套 alignment/contentScale 绘制」，
 * 此处等价复现，同时把 [modifier] 挂到 [Image] 上（原先挂在被移除的外层子组合盒子上）。
 */
@Composable
private fun DataSourceAwareImageContent(
    painter: AsyncImagePainter,
    state: AsyncImagePainter.State.Success,
    contentDescription: String?,
    modifier: Modifier,
    alignment: Alignment,
    contentScale: ContentScale,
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
    // 淡入的 alpha 在绘制阶段读：组合期读 alpha.value 会让本函数在淡入的每一帧都重组。
    // 不用 graphicsLayer(alpha)：它会给全屏 Hero 多一层离屏缓冲；包装 painter 沿用 Image 原本的画笔 alpha 路径。
    // 不淡入时直接用原 painter，与此前完全相同。
    val drawnPainter = if (animatePendingResult) {
        remember(painter, alpha) { DrawTimeAlphaPainter(painter) { alpha.value } }
    } else {
        painter
    }
    Image(
        painter = drawnPainter,
        contentDescription = contentDescription,
        modifier = modifier,
        alignment = alignment,
        contentScale = contentScale,
        alpha = DefaultAlpha,
        colorFilter = null,
    )
}

/**
 * 把 alpha 的读取推迟到绘制阶段：自身不透明地绘制，把 [currentAlpha] 交给被包装的 painter，
 * 与 [Image] 的 `alpha` 参数是同一条路径。动画只让所在图层重绘，不触发重组。
 */
private class DrawTimeAlphaPainter(
    private val painter: Painter,
    private val currentAlpha: () -> Float,
) : Painter() {
    override val intrinsicSize get() = painter.intrinsicSize

    override fun DrawScope.onDraw() {
        with(painter) { draw(size = size, alpha = currentAlpha()) }
    }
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
