package me.paxton.yanamix.ui.foundation.image

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import coil3.ImageLoader
import coil3.compose.LocalPlatformContext
import coil3.decode.DataSource
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import kotlinx.coroutines.CancellationException

/** The reason a page currently owns a preload request. */
enum class ImagePreloadRole {
    HorizontalSpeculative,
    VerticalSpeculative,
    RecommendationSpeculative,

    /**
     * 场景背景图交接：不是投机预热，而是「换图前必须先就绪」的前置条件
     * （见 [me.paxton.yanamix.ui.foundation.image.rememberSettledImageSource] 的调用点）。
     * 请求本身与其他角色同路径，角色只用于日志归因。
     */
    SceneBackdropHandoff,
}

data class ImagePreloadRequest(
    val url: String,
    val fullSize: Boolean,
    val publicContentKey: String? = null,
    val widthPx: Int? = null,
    val heightPx: Int? = null,
    val role: ImagePreloadRole,
)

sealed interface ImagePreloadResult {
    data class Success(
        val identity: ImageRequestIdentity,
        val dataSource: DataSource,
    ) : ImagePreloadResult

    data class Failure(
        val identity: ImageRequestIdentity?,
        val cause: Throwable?,
    ) : ImagePreloadResult
}

sealed interface ImagePreloadEvent {
    val requestId: String
    val role: ImagePreloadRole

    data class Started(
        override val requestId: String,
        override val role: ImagePreloadRole,
    ) : ImagePreloadEvent

    data class Completed(
        override val requestId: String,
        override val role: ImagePreloadRole,
        val successful: Boolean,
        val dataSource: DataSource?,
    ) : ImagePreloadEvent
}

fun interface ImagePreloadEventSink {
    fun emit(event: ImagePreloadEvent)
}

object NoOpImagePreloadEventSink : ImagePreloadEventSink {
    override fun emit(event: ImagePreloadEvent) = Unit
}

fun interface ImagePreloadExecutor {
    suspend fun execute(request: ImagePreloadRequest): ImagePreloadResult
}

/**
 * Creates the page-local explicit preload capability over the app-owned Coil loader.
 *
 * The executor does not retry speculative failures and never increments [FailedImageRegistry]. It shares the
 * exact resolver, identity revision, request keys and request builder used by [AsyncMediaImage]. Cancelling the
 * caller coroutine cancels Coil execution and propagates [CancellationException].
 */
@Composable
fun rememberImagePreloadExecutor(
    eventSink: ImagePreloadEventSink = NoOpImagePreloadEventSink,
): ImagePreloadExecutor {
    val platformContext = LocalPlatformContext.current
    val imageLoader = LocalImageLoader.current ?: remember(platformContext) { ImageLoader(platformContext) }
    val failedRegistry = LocalFailedImageRegistry.current
    val sourceResolver = LocalImageSourceIdentityResolver.current
    val identityRevision = LocalImageIdentityRevision.current
    val sourceResolutionCache = LocalImageSourceResolutionCache.current
    // 预热请求归属到「发起预热的页面」。
    //
    // 由所在路由条目提供（壳层在 entryProvider 里按条目自身路由注入），故随**组合树位置**固定、
    // 不随导航变化——无需再 remember 捕获来规避「读到当时的全局当前路由」（该值早期由全局
    // currentRoute 派生，捕获只能缩小窗口、不能消除，见 ADR-0048 决策 17）。
    val logPageScope = LocalImagePageScope.current
    // 本次页面访问令牌：与 AsyncMediaImage 同口径，使预热请求与该页正常加载落进同一批日志树。
    val logPageVisit = LocalImagePageVisit.current

    return remember(
        platformContext,
        imageLoader,
        failedRegistry,
        sourceResolver,
        identityRevision,
        sourceResolutionCache,
        eventSink,
    ) {
        ImagePreloadExecutor { preload ->
            val resolution = resolveImageSource(
                url = preload.url,
                publicContentKey = preload.publicContentKey,
                identityRevision = identityRevision,
                cache = sourceResolutionCache,
                resolver = sourceResolver,
            )
            val ready = resolution as? ImageSourceResolution.Ready
                ?: return@ImagePreloadExecutor ImagePreloadResult.Failure(
                    identity = null,
                    cause = (resolution as? ImageSourceResolution.Unavailable)?.cause,
                )
            val identity = ImageRequestIdentity(
                source = ready.source,
                decodeClass = if (preload.fullSize) ImageDecodeClass.Full else ImageDecodeClass.Constrained,
            )
            val requestId = identity.memoryCacheKey.hashCode().toUInt().toString(16)
            eventSink.emit(ImagePreloadEvent.Started(requestId, preload.role))
            when (val result = imageLoader.execute(
                buildYanamixImageRequest(
                    platformContext = platformContext,
                    identity = identity,
                    httpHeaders = ready.httpHeaders,
                    transitionPolicy = ImageTransitionPolicy.Preload,
                    requestMode = ImageRequestMode.Standard,
                    widthPx = preload.widthPx,
                    heightPx = preload.heightPx,
                    logPageScope = logPageScope,
                    logServerName = ready.logServerName,
                    logPageVisit = logPageVisit,
                ),
            )) {
                is SuccessResult -> {
                    failedRegistry.markSuccess(identity.failureKey)
                    eventSink.emit(
                        ImagePreloadEvent.Completed(
                            requestId = requestId,
                            role = preload.role,
                            successful = true,
                            dataSource = result.dataSource,
                        ),
                    )
                    ImagePreloadResult.Success(identity, result.dataSource)
                }
                is ErrorResult -> {
                    eventSink.emit(
                        ImagePreloadEvent.Completed(
                            requestId = requestId,
                            role = preload.role,
                            successful = false,
                            dataSource = null,
                        ),
                    )
                    ImagePreloadResult.Failure(identity, result.throwable)
                }
            }
        }
    }
}

