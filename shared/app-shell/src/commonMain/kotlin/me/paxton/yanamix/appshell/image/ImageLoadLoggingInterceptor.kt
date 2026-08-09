package me.paxton.yanamix.appshell.image

import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewRequest
import me.paxton.yanamix.platform.api.logging.withTraceId
import me.paxton.yanamix.ui.foundation.image.imageLogKind
import me.paxton.yanamix.ui.foundation.image.imageLogKindOf
import me.paxton.yanamix.ui.foundation.image.imageLogPage

/**
 * 图片加载日志：以 Coil [Interceptor] 为主体记录**全部**图片请求，并按「页面 + 图片类型」聚成
 * 日志操作节点（同一页同一类型的多张图收在一个节点内，而非每张图各占一个）。
 *
 * 为什么放在 Coil Interceptor 而非只在 Ktor 拦截器：
 * - Ktor 拦截器只在**真正走网络**时执行。实测一轮浏览 500+ 次图片请求全部命中缓存，Ktor 层一次未触发，
 *   日志里一片空白——对「观测图片加载」是致命缺陷。
 * - Coil Interceptor 位于缓存查找之前，能覆盖 MEMORY_CACHE / MEMORY / DISK / NETWORK 全部来源，
 *   且 `chain.request` 可读 extras（页面 + 类型标签，见 ImageLogScope）。
 * - Ktor 拦截器保留为**补充**：只记传输层细节（完整 URL 含尺寸参数、HTTP 状态码、传输失败原因），
 *   作为本操作节点下的请求子节点（经 traceId 关联，已实测透传成立）。
 *
 * trace 归组：用「页面 + 类型」派生稳定 traceId 交给 [withTraceId]，故同页同类型请求落进同一操作节点；
 * 页面变化（离开页面）即产生新 traceId，旧节点自然封口。[withNewRequest] 使每张图在节点内各成一个
 * 请求子节点，便于逐张查看其 URL 与结果。
 */
internal class ImageLoadLoggingInterceptor(
    private val logger: AppLogger,
) : Interceptor {

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val page = request.imageLogPage() ?: UnknownPageScope
        val kind = request.imageLogKind() ?: imageLogKindOf(request.data.toString())

        return withTraceId(groupTraceId(page, kind)) {
            logger.log(
                LogLevel.Verbose,
                tag = imageLoadLogTag,
                message = "加载图片: $kind",
                context = LogContext(
                    component = imageLoadLogComponent,
                    operation = imageLoadLogOperation,
                    extras = mapOf(ExtraImagePage to page, ExtraImageKind to kind),
                ),
            )
            withNewRequest {
                val result = chain.proceed()
                logResult(kind, result)
                result
            }
        }
    }

    private fun logResult(kind: String, result: ImageResult) {
        when (result) {
            is SuccessResult -> logger.log(
                LogLevel.Verbose,
                tag = imageLoadLogTag,
                message = "$kind → ${result.dataSource.name}",
                context = LogContext(
                    component = imageLoadLogComponent,
                    operation = imageLoadLogOperation,
                    // 数据来源（缓存/网络）是判断「是否真的重新下载」的关键，写入 extras 便于筛选。
                    extras = mapOf(ExtraImageDataSource to result.dataSource.name),
                ),
            )
            is ErrorResult -> logger.log(
                LogLevel.Warning,
                tag = imageLoadLogTag,
                message = "$kind → 加载失败: ${result.throwable.message ?: result.throwable::class.simpleName}",
                cause = result.throwable,
                context = LogContext(component = imageLoadLogComponent, operation = imageLoadLogOperation),
            )
        }
    }

    private companion object {
        /**
         * 归组 traceId：同一「页面 + 图片类型」共用一个，使其日志聚为一个操作节点。
         * 用固定前缀 + 稳定内容，不含随机量，故同页同类型的后续请求会持续并入同一节点。
         */
        fun groupTraceId(page: String, kind: String): String = "image-load:$page:$kind"

        const val UnknownPageScope = "未知页面"
    }
}

private const val imageLoadLogTag = "ImageLoader"
private const val imageLoadLogComponent = "ImageLoader"
private const val imageLoadLogOperation = "加载图片"

/** extras 键：发起图片请求的页面标识，供日志查看器按页面筛选。 */
internal const val ExtraImagePage = "image.page"

/** extras 键：图片类型（如 `Images/Primary`）。 */
internal const val ExtraImageKind = "image.kind"

/** extras 键：本次结果的数据来源（MEMORY_CACHE / MEMORY / DISK / NETWORK）。 */
internal const val ExtraImageDataSource = "image.dataSource"
