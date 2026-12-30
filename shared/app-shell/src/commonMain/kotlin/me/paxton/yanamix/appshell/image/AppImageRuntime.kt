package me.paxton.yanamix.appshell.image

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import me.paxton.yanamix.appshell.diagnostics.LibraryStartupImageInterceptor
import me.paxton.yanamix.appshell.diagnostics.LibraryStartupProbe
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import kotlin.time.TimeSource
import okio.FileSystem
import okio.Path.Companion.toPath

internal interface AppImageRuntime {
    val imageLoader: ImageLoader
    val diskCache: DiskCache
    fun close()
}

internal data class AppImageRuntimeInput(
    val platformContext: PlatformContext,
    val cacheDirectory: String,
    val tokenResolver: ServerTokenResolver,
    val logger: AppLogger?,
    val startupProbe: LibraryStartupProbe?,
    val requestPolicy: ImageRequestPolicy,
)

internal fun interface AppImageRuntimeFactory {
    suspend fun create(input: AppImageRuntimeInput): AppImageRuntime
}

internal val LocalAppImageRuntimeFactory = staticCompositionLocalOf<AppImageRuntimeFactory> {
    AppImageRuntimeFactory(::createAppImageRuntime)
}

/**
 * All allocations run on the owner's dispatcher. Building the DiskCache does not read its journal,
 * so [buildAppImageRuntime] parses it there explicitly (see [preloadDiskJournal]).
 */
@OptIn(coil3.annotation.ExperimentalCoilApi::class)
internal fun createAppImageRuntime(input: AppImageRuntimeInput): AppImageRuntime =
    buildAppImageRuntime(
        logger = input.logger,
        createClient = { createImageHttpClient(input.tokenResolver, input.requestPolicy, input.logger) },
        createDiskCache = {
            DiskCache.Builder()
                .directory("${input.cacheDirectory}/images".toPath())
                .fileSystem(FileSystem.SYSTEM)
                .maxSizeBytes(512L * 1024 * 1024)
                .build()
        },
        createLoader = { client, diskCache ->
            ImageLoader.Builder(input.platformContext)
                .components {
                    if (input.logger != null) add(ImageLoadLoggingInterceptor(input.logger))
                    if (input.startupProbe != null) add(LibraryStartupImageInterceptor(input.startupProbe))
                    add(KtorNetworkFetcherFactory(httpClient = client))
                }
                .memoryCache {
                    MemoryCache.Builder().maxSizePercent(input.platformContext, 0.25).build()
                }
                .diskCache { diskCache }
                .build()
        },
    )

internal fun buildAppImageRuntime(
    createClient: () -> HttpClient,
    createDiskCache: () -> DiskCache,
    closeClient: (HttpClient) -> Unit = { it.close() },
    logger: AppLogger? = null,
    createLoader: (HttpClient, DiskCache) -> ImageLoader,
): AppImageRuntime {
    val client = createClient()
    val diskCache = try {
        createDiskCache()
    } catch (failure: Throwable) {
        closeImageResources(failure, { closeClient(client) })
        throw failure
    }
    val loader = try {
        preloadDiskJournal(diskCache, logger)
        createLoader(client, diskCache)
    } catch (failure: Throwable) {
        closeImageResources(failure, { diskCache.shutdown() }, { closeClient(client) })
        throw failure
    }
    return object : AppImageRuntime {
        override val imageLoader = loader
        override val diskCache = diskCache
        override fun close() {
            // Coil 3.5 shutdown cancels requests and clears memory, but owns neither an injected
            // DiskCache nor the supplied Ktor client. The app closes both after the loader.
            closeImageResources(null, { loader.shutdown() }, { diskCache.shutdown() }, { closeClient(client) })
        }
    }
}

/**
 * Coil 3.5's DiskLruCache parses its journal lazily, inside its single cache lock, on the first
 * get/edit/size. Without this the parse ran when the first Library images opened their snapshots,
 * while every other image worker waited on that lock. Reading `size` once here moves the parse
 * into runtime construction, which the owner runs on its background dispatcher while the Splash
 * is shown.
 *
 * A failure must not fail runtime construction: before this preload the same failure only failed
 * the image request that triggered it. DiskLruCache marks itself initialized only after a
 * successful parse, so the first real access retries and reports through Coil's normal error path.
 */
private fun preloadDiskJournal(diskCache: DiskCache, logger: AppLogger?) {
    val started = TimeSource.Monotonic.markNow()
    try {
        val size = diskCache.size
        val elapsedMs = started.elapsedNow().inWholeMilliseconds
        logger?.log(
            LogLevel.Debug,
            tag = imageRuntimeLogTag,
            message = when (AppLanguageSettings.currentDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> "磁盘缓存 journal 已预读：${elapsedMs}ms，记账 $size 字节"
                else -> "Disk cache journal preloaded: ${elapsedMs}ms, $size bytes accounted"
            },
            context = LogContext(domain = LogDomain.Image),
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        val reason = failure.message ?: failure::class.simpleName
        logger?.log(
            LogLevel.Warning,
            tag = imageRuntimeLogTag,
            message = when (AppLanguageSettings.currentDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> "磁盘缓存 journal 预读失败，改由首次访问时初始化：$reason"
                else -> "Disk cache journal preload failed; it will initialize on first access: $reason"
            },
            cause = failure,
            context = LogContext(domain = LogDomain.Image),
        )
    }
}

private const val imageRuntimeLogTag = "AppImageRuntime"

/** Keep the construction/first cleanup cause, while still attempting every owned release. */
private fun closeImageResources(primaryFailure: Throwable?, vararg releases: () -> Unit) {
    var failure = primaryFailure
    for (release in releases) {
        try {
            release()
        } catch (cleanupFailure: Throwable) {
            val firstFailure = failure
            if (firstFailure == null) failure = cleanupFailure
            else if (firstFailure !== cleanupFailure) firstFailure.addSuppressed(cleanupFailure)
        }
    }
    if (primaryFailure == null) failure?.let { throw it }
}

internal sealed interface AppImageRuntimeState {
    data object Loading : AppImageRuntimeState
    data class Ready(val runtime: AppImageRuntime) : AppImageRuntimeState
    data class Failed(val failure: Throwable) : AppImageRuntimeState
    data object Closed : AppImageRuntimeState
}

/** A single publication slot also arbitrates disposal racing a non-cooperative factory. */
internal class AppImageRuntimeOwner(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val create: suspend () -> AppImageRuntime,
) {
    val state = MutableStateFlow<AppImageRuntimeState>(AppImageRuntimeState.Loading)
    private var job: Job? = null

    fun start() {
        check(job == null)
        job = scope.launch(dispatcher) {
            val runtime = try {
                create()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                state.compareAndSet(AppImageRuntimeState.Loading, AppImageRuntimeState.Failed(failure))
                return@launch
            }
            if (!currentCoroutineContext().isActive ||
                !state.compareAndSet(AppImageRuntimeState.Loading, AppImageRuntimeState.Ready(runtime))) {
                runtime.close()
            }
        }
    }

    suspend fun await(): AppImageRuntime = when (val result = state.first { it != AppImageRuntimeState.Loading }) {
        is AppImageRuntimeState.Ready -> result.runtime
        is AppImageRuntimeState.Failed -> throw result.failure
        AppImageRuntimeState.Closed -> throw CancellationException("Image runtime owner closed")
        AppImageRuntimeState.Loading -> error("Unreachable loading state")
    }

    fun close() {
        val previous = state.getAndUpdate { AppImageRuntimeState.Closed }
        job?.cancel()
        if (previous is AppImageRuntimeState.Ready) previous.runtime.close()
    }
}

@Composable
internal fun rememberAppImageRuntimeOwner(input: AppImageRuntimeInput): AppImageRuntimeOwner {
    val factory = LocalAppImageRuntimeFactory.current
    val scope = rememberCoroutineScope()
    val owner = remember(input, factory, scope) { AppImageRuntimeOwner(scope) { factory.create(input) } }
    DisposableEffect(owner) {
        owner.start()
        onDispose { owner.close() }
    }
    return owner
}

@Composable
internal fun appImageRuntimeOrSplash(
    owner: AppImageRuntimeOwner,
    splash: @Composable () -> Unit,
): AppImageRuntime? {
    val state by owner.state.collectAsState()
    return when (val current = state) {
        is AppImageRuntimeState.Ready -> {
            remember(current.runtime) { AppImageSingletonRegistration(current.runtime.imageLoader) }
            current.runtime
        }
        is AppImageRuntimeState.Failed -> throw current.failure
        AppImageRuntimeState.Loading, AppImageRuntimeState.Closed -> { splash(); null }
    }
}
