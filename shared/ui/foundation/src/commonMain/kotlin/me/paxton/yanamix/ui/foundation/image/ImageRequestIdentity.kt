package me.paxton.yanamix.ui.foundation.image

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class ImageDecodeClass {
    Constrained,
    Full,
}

@ConsistentCopyVisibility
data class ImageFailureKey internal constructor(
    internal val value: String,
)

sealed interface ImageSourceIdentity {
    val url: String

    data class Authenticated(
        override val url: String,
        val serverId: String,
        val userId: String,
    ) : ImageSourceIdentity

    data class Public(
        override val url: String,
        val contentKey: String,
    ) : ImageSourceIdentity
}

sealed interface ImageSourceResolution {
    data class Ready(
        val source: ImageSourceIdentity,
        val httpHeaders: Map<String, String> = emptyMap(),
        /**
         * 服务器显示名，**仅供图片日志归组与展示**（ADR-0048 决策 23）。
         *
         * 刻意放在解析结果上而非 [ImageSourceIdentity.Authenticated] 里：后者是
         * `remember(identity)` 与 `key(identity)` 的 key，把显示名塞进去会让「改个服务器名」
         * 重建全部在途请求——那正是 ADR-0048 决策 12 记录过的坑（无关字段进 remember key
         * 导致白跑一轮图片请求）。本字段不进任何 remember key、不进缓存 key、不发往网络。
         *
         * 公共图片（本地图标包等）与未登录服务器为 null，此时不显示服务器标签、也不按服务器分组。
         */
        val logServerName: String? = null,
    ) : ImageSourceResolution

    data class Unavailable(val cause: Throwable? = null) : ImageSourceResolution
}

data class ImageRequestIdentity(
    val source: ImageSourceIdentity,
    val decodeClass: ImageDecodeClass,
) {
    val url: String
        get() = source.url

    val memoryCacheKey: String
        get() = "yanamix:image:memory:v1:${source.cacheKey()}:${decodeClass.keyPart()}"

    val diskCacheKey: String
        get() = "yanamix:image:disk:v1:${source.cacheKey()}"

    val failureKey: ImageFailureKey
        get() = ImageFailureKey("yanamix:image:failure:v1:${source.cacheKey()}:${decodeClass.keyPart()}")

    fun withDecodeClass(decodeClass: ImageDecodeClass): ImageRequestIdentity = copy(decodeClass = decodeClass)

    companion object {
        fun authenticated(
            url: String,
            serverId: String,
            userId: String,
            decodeClass: ImageDecodeClass,
        ): ImageRequestIdentity = ImageRequestIdentity(
            source = ImageSourceIdentity.Authenticated(
                url = url,
                serverId = serverId,
                userId = userId,
            ),
            decodeClass = decodeClass,
        )

        fun public(
            url: String,
            contentKey: String,
            decodeClass: ImageDecodeClass,
        ): ImageRequestIdentity = ImageRequestIdentity(
            source = ImageSourceIdentity.Public(
                url = url,
                contentKey = contentKey,
            ),
            decodeClass = decodeClass,
        )
    }
}

fun interface ImageSourceIdentityResolver {
    suspend fun resolve(url: String): ImageSourceResolution
}

/**
 * Remount bridge and shared in-flight resolution for image sources.
 *
 * The cache is scoped by the caller-provided identity revision. Looking up a new revision synchronously
 * clears prior server/user/token snapshots; a suspended result from an older revision is ignored when it
 * completes later. Only successful immutable [ImageSourceResolution.Ready] values are retained.
 *
 * All access (including preload consumers) must stay on the same Compose UI dispatcher. Source work
 * inherits that dispatcher, so map access never moves to a resolver's internal background dispatcher.
 * Each operation has an explicit job owned by its current waiters, independent of any single waiter.
 */
class ImageSourceResolutionCache {
    private var activeRevision: Int? = null
    private val readyByUrl = mutableMapOf<String, ImageSourceResolution.Ready>()
    private val inFlightByUrl = mutableMapOf<String, InFlightResolution>()

    private class InFlightResolution {
        val job = Job()
        lateinit var result: Deferred<ImageSourceResolution>
        val waiters = mutableListOf<Job?>()
    }

    fun ready(identityRevision: Int, url: String): ImageSourceResolution.Ready? {
        activateRevision(identityRevision)
        return readyByUrl[url]
    }

    fun record(identityRevision: Int, url: String, resolution: ImageSourceResolution) {
        if (resolution !is ImageSourceResolution.Ready) return
        if (activeRevision != identityRevision) return
        readyByUrl[url] = resolution
    }

    internal suspend fun resolve(
        identityRevision: Int,
        url: String,
        resolver: suspend () -> ImageSourceResolution,
    ): ImageSourceResolution {
        val context = currentCoroutineContext()
        context.ensureActive()
        ready(identityRevision, url)?.let { return it }
        val entry = inFlightByUrl[url] ?: InFlightResolution().also { created ->
            // The operation belongs to the waiter set, not the first caller's Job. It is completed
            // even if its lazy child is cancelled before dispatch and never enters the source body.
            created.result = CoroutineScope(context.minusKey(Job) + created.job).async(start = CoroutineStart.LAZY) {
                try {
                    // Cancelled waiters may still have their finally blocks queued behind this
                    // source. Do not enter the resolver when every consumer already cancelled.
                    if (created.waiters.none { it?.isActive != false }) {
                        throw CancellationException("Image source has no active consumers")
                    }
                    val resolution = resolver()
                    currentCoroutineContext().ensureActive()
                    if (inFlightByUrl[url] === created) {
                        record(identityRevision, url, resolution)
                    }
                    resolution
                } finally {
                    // An uncooperative old resolver may finish after a replacement was registered.
                    if (inFlightByUrl[url] === created) inFlightByUrl.remove(url)
                }
            }
            created.result.invokeOnCompletion { created.job.complete() }
            inFlightByUrl[url] = created
        }
        val waiter = context[Job]
        entry.waiters.add(waiter)
        try {
            return entry.result.await()
        } finally {
            entry.waiters.remove(waiter)
            if (entry.waiters.isEmpty()) {
                if (inFlightByUrl[url] === entry) inFlightByUrl.remove(url)
                entry.job.cancel()
            }
        }
    }

    fun activateRevision(identityRevision: Int) {
        if (activeRevision == identityRevision) return
        activeRevision = identityRevision
        readyByUrl.clear()
        val obsolete = inFlightByUrl.values.toList()
        inFlightByUrl.clear()
        obsolete.forEach { it.job.cancel() }
    }
}

internal fun initialImageSourceResolution(
    url: String,
    publicContentKey: String?,
    identityRevision: Int,
    cache: ImageSourceResolutionCache,
): ImageSourceResolution.Ready? = if (publicContentKey != null) {
    ImageSourceResolution.Ready(
        ImageSourceIdentity.Public(
            url = url,
            contentKey = publicContentKey,
        ),
    )
} else {
    cache.ready(identityRevision = identityRevision, url = url)
}

internal fun ImageSourceIdentity.cacheKey(): String = when (this) {
    is ImageSourceIdentity.Authenticated -> listOf("authenticated", serverId, userId, url).lengthPrefixedKey()
    is ImageSourceIdentity.Public -> listOf("public", contentKey).lengthPrefixedKey()
}

private fun ImageDecodeClass.keyPart(): String = when (this) {
    ImageDecodeClass.Constrained -> "constrained"
    ImageDecodeClass.Full -> "full"
}

private fun List<String>.lengthPrefixedKey(): String = joinToString(separator = "") { value ->
    "${value.length}:$value"
}

