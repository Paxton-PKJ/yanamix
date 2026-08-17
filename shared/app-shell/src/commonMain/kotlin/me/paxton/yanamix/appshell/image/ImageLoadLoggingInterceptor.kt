package me.paxton.yanamix.appshell.image

import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import kotlin.coroutines.cancellation.CancellationException
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewRequest
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.platform.api.logging.withTraceId
import me.paxton.yanamix.ui.foundation.image.ImageLogScope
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
 *
 * **每张图只记一条日志**，记在 [withNewRequest] 内，故与其传输层日志共享 requestId、同属一个请求子节点。
 * 早期实现在 `chain.proceed()` **之前**另记一条「加载图片: kind」意图日志；它落在 withNewRequest 之外
 * 因而无 requestId，被日志查看器归为操作节点的自身日志——于是同一张图的「意图」与「结果」被拆到树的
 * 两个层级。一屏几十张图并发时，所有意图日志先扎堆写完、结果再扎第二堆，两批按时间戳交织后配对关系
 * 彻底不可恢复（只见一堆「加载图片」再一堆「→ MEMORY_CACHE」，无从知道哪条对哪条）。合并为一条后，
 * 请求子节点折叠态摘要即 `Images/Primary → MEMORY_CACHE`，一行就是完整故事。
 *
 * 取消也记录（每张图仍只一条）：Coil 在滚动离屏 / 关闭选集抽屉 / 切集时取消在途请求，属正常应用行为，
 * 不因「是噪声」而丢弃——丢弃会让「发起 N 次、完成 M 次」的 churn 量彻底不可见。级别用 Verbose 以便按
 * 级别过滤；不写 [LogContext.EXTRA_IMAGE_SOURCE]（取消无数据来源，计入来源汇总会虚增分母）。
 * 此处修正 ADR-0048 决策 9 原先「取消不记录」的取舍。
 *
 * 标签（ADR-0048）：域为 [LogDomain.Image]；层由日志查看器派生——成功日志带
 * [LogContext.EXTRA_IMAGE_SOURCE] 故判为缓存层（它回答「数据从哪来」），失败日志无来源可言、按
 * requestId 判为传输层（失败通常正是传输失败）。页面与类型写入 extras，供查看器区分同名的「加载图片」
 * 节点；来源则被聚合成「缓存 N · 网络 M」汇总标签。
 */
internal class ImageLoadLoggingInterceptor(
    private val logger: AppLogger,
) : Interceptor {

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val page = request.imageLogPage() ?: ImageLogScope.UnknownPage
        val kind = request.imageLogKind() ?: imageLogKindOf(request.data.toString())

        // 页面归属走统一通道（[withPageScope]），与业务日志一致——而非只依赖 extras[EXTRA_IMAGE_PAGE]。
        // 收益不只是「统一」：本作用域内**下游**日志也自动带上页面，包括 Ktor 传输层那条
        // `GET url → 200`（它在另一个模块的拦截器里发出，读不到 Coil 的 extras）。extras 通道保留，
        // 因为图片节点的 traceId 与来源汇总仍按「页面 + 类型」归组、需要在数据里能直接取到这两项。
        return withPageScope(page) {
            withTraceId(groupTraceId(page, kind)) {
                withNewRequest {
                    // 取消照常记录（用户明确要求）：Coil 在滚动离屏 / 关闭选集抽屉 / 切集时取消在途请求，
                    // 属正常应用行为，不应因「是噪声」而丢弃——丢弃会让「发起 N 次、完成 M 次」的 churn
                    // 量彻底不可见。此处修正 ADR-0048 决策 9「取消不记录」的取舍。
                    //
                    // 级别用 Verbose 且不写 EXTRA_IMAGE_SOURCE：取消没有数据来源，故不计入「缓存 N ·
                    // 网络 M」汇总（计入会虚增分母）。取消量大，须能按级别过滤而不淹没业务日志。
                    val result = try {
                        chain.proceed()
                    } catch (cancellation: CancellationException) {
                        logCancelled(page, kind)
                        throw cancellation
                    }
                    logResult(page, kind, result)
                    result
                }
            }
        }
    }

    // 取消日志：与结果日志同为「每张图一条」，携带页面/类型以落进正确的图片节点。
    private fun logCancelled(page: String, kind: String) {
        logger.log(
            LogLevel.Verbose,
            tag = imageLoadLogTag,
            message = "$kind → 已取消",
            context = LogContext(
                domain = LogDomain.Image,
                operation = imageLoadLogOperation,
                extras = mapOf(
                    LogContext.EXTRA_IMAGE_PAGE to page,
                    LogContext.EXTRA_IMAGE_KIND to kind,
                ),
            ),
        )
    }

    // 页面与类型写在**结果**日志上：合并为单条后它是这张图唯一的日志，归组所需的 extras 必须由它携带
    // （操作节点的 imagePage / imageKind 取组内首个非空，故经此仍能冒泡上去）。
    private fun logResult(page: String, kind: String, result: ImageResult) {
        when (result) {
            is SuccessResult -> logger.log(
                LogLevel.Verbose,
                tag = imageLoadLogTag,
                message = "$kind → ${result.dataSource.name}",
                context = LogContext(
                    domain = LogDomain.Image,
                    operation = imageLoadLogOperation,
                    // 数据来源（缓存/网络）是判断「是否真的重新下载」的关键：日志查看器据此把本条判为
                    // 「缓存」层，并在图片操作节点折叠态聚合成「缓存 N · 网络 M」汇总标签。
                    extras = mapOf(
                        LogContext.EXTRA_IMAGE_PAGE to page,
                        LogContext.EXTRA_IMAGE_KIND to kind,
                        LogContext.EXTRA_IMAGE_SOURCE to result.dataSource.name,
                    ),
                ),
            )
            is ErrorResult -> logger.log(
                LogLevel.Warning,
                tag = imageLoadLogTag,
                message = "$kind → 加载失败: ${result.throwable.message ?: result.throwable::class.simpleName}",
                cause = result.throwable,
                context = LogContext(
                    domain = LogDomain.Image,
                    operation = imageLoadLogOperation,
                    // 失败无数据来源可言，故不写 EXTRA_IMAGE_SOURCE（不计入来源汇总，符合事实）；
                    // 页面与类型仍写，使失败也能落进正确的图片节点并在折叠态可区分。
                    extras = mapOf(
                        LogContext.EXTRA_IMAGE_PAGE to page,
                        LogContext.EXTRA_IMAGE_KIND to kind,
                    ),
                ),
            )
        }
    }

    private companion object {
        /**
         * 归组 traceId：同一「页面 + 图片类型」共用一个，使其日志聚为一个操作节点。
         * 用固定前缀 + 稳定内容，不含随机量，故同页同类型的后续请求会持续并入同一节点。
         */
        fun groupTraceId(page: String, kind: String): String = "image-load:$page:$kind"
    }
}

private const val imageLoadLogTag = "ImageLoader"
private const val imageLoadLogOperation = "加载图片"
