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
import me.paxton.yanamix.ui.foundation.image.imageLogPageVisit
import me.paxton.yanamix.ui.foundation.image.imageLogServerName

/**
 * 图片加载日志：记录进入 Coil [Interceptor] 链的图片请求，并按「页面 + 服务器 + 图片类型」聚成
 * 日志操作节点（同一页、同一台服务器、同一类型的多张图收在一个节点内，而非每张图各占一个）。
 *
 * 为什么放在 Coil Interceptor 而非只在 Ktor 拦截器：
 * - Ktor 拦截器只在**真正走网络**时执行。实测一轮浏览 500+ 次图片请求全部命中缓存，Ktor 层一次未触发，
 *   日志里一片空白——对「观测图片加载」是致命缺陷。
 * - 对进入 Coil 请求链的加载，Interceptor 位于该链缓存查找之前，能记录 MEMORY_CACHE / MEMORY /
 *   DISK / NETWORK 来源，且 `chain.request` 可读 extras（页面 + 类型标签，见 ImageLogScope）。
 *   AsyncMediaImage 同步读取 memoryCache 后直接绘制的路径不会进入 Coil 请求链，也不经过此处。
 * - Ktor 拦截器保留为**补充**：只记传输层细节（完整 URL 含尺寸参数、HTTP 状态码、传输失败原因），
 *   作为本操作节点下的请求子节点（经 traceId 关联，已实测透传成立）。
 *
 * trace 归组：用「页面 + 服务器 + 类型 + 本次访问」派生分组身份，再加上由 [ImageLogBatchTracker] 给出的
 * **批次号**交给 [withTraceId]，故「同页同服同类型的这一波」落进同一个操作节点，而下一波另起一棵树。
 * [withNewRequest] 使每张图在节点内各成一个请求子节点，便于逐张查看其 URL 与结果。
 *
 * 批次号不可省（ADR-0048 决策 24）：分组身份是纯身份函数、不含时间成分，只用它会让整个运行期内该组合
 * 只有一个节点——离开页面再回来生成的键完全相同，新一批图片被追加进上次那个节点；而那个节点的排序时间
 * 被钉在首次出现的时刻、早已沉到列表底部，于是新请求在实时追加视图里等于看不见。
 *
 * **每次进入此链的请求只记一条日志**，记在 [withNewRequest] 内，故与其传输层日志共享 requestId、同属一个请求子节点。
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
    private val batchTracker: ImageLogBatchTracker = ImageLogBatchTracker(),
) : Interceptor {

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val page = request.imageLogPage() ?: ImageLogScope.UnknownPage
        val kind = request.imageLogKind() ?: imageLogKindOf(request.data.toString())
        // 服务器显示名由请求构建处经 extras 传入（ADR-0048 决策 23）。公共图片（本地图标包）与未登录
        // 服务器为 null，此时归组与标签均退回该决策之前的行为。
        val serverName = request.imageLogServerName()
        // 本次页面访问令牌（ADR-0048 决策 24 的硬边界）：离开页面再进来即换新令牌 → 新一批图片另开一棵树。
        val pageVisit = request.imageLogPageVisit()

        val groupKey = imageLogGroupKey(page, serverName, kind, pageVisit)
        // 批次号决定「这一波」是否另开一棵树。必须在 withTraceId 之前取到。
        val batchId = batchTracker.beginRequest(groupKey)

        // 页面归属走统一通道（[withPageScope]），与业务日志一致——而非只依赖 extras[EXTRA_IMAGE_PAGE]。
        // 收益不只是「统一」：本作用域内**下游**日志也自动带上页面，包括 Ktor 传输层那条
        // `GET url → 200`（它在另一个模块的拦截器里发出，读不到 Coil 的 extras）。extras 通道保留，
        // 因为图片节点的服务器名与来源汇总仍要在数据里直接取到。
        try {
            return withPageScope(page) {
                withTraceId(imageLogGroupTraceId(groupKey, batchId)) {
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
                            logCancelled(page, serverName, kind)
                            throw cancellation
                        }
                        logResult(page, serverName, kind, result)
                        result
                    }
                }
            }
        } finally {
            // 必须无条件释放在途计数：取消（图片链路上高频）或异常若漏掉这一步，该组计数永远回不到 0，
            // 此后再也不会开新批，退化成决策 24 要修的那个「一个节点吃掉全部后续请求」的原始缺陷。
            batchTracker.endRequest(groupKey)
        }
    }

    // 取消日志：与结果日志同为「每张图一条」，携带页面/服务器/类型以落进正确的图片节点。
    private fun logCancelled(page: String, serverName: String?, kind: String) {
        logger.log(
            LogLevel.Verbose,
            tag = imageLoadLogTag,
            message = "$kind → 已取消",
            context = LogContext(
                domain = LogDomain.Image,
                operation = imageLoadLogOperation,
                extras = imageLogExtras(page, serverName, kind),
            ),
        )
    }

    // 页面与类型写在**结果**日志上：合并为单条后它是这张图唯一的日志，归组所需的 extras 必须由它携带
    // （操作节点的 imagePage / imageKind / serverName 取组内首个非空，故经此仍能冒泡上去）。
    private fun logResult(page: String, serverName: String?, kind: String, result: ImageResult) {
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
                    extras = imageLogExtras(page, serverName, kind) +
                        (LogContext.EXTRA_IMAGE_SOURCE to result.dataSource.name),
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
                    // 页面/服务器/类型仍写，使失败也能落进正确的图片节点并在折叠态可区分。
                    extras = imageLogExtras(page, serverName, kind),
                ),
            )
        }
    }

    private companion object {
        fun imageLogExtras(page: String, serverName: String?, kind: String): Map<String, String> =
            imageLogGroupingExtras(page, serverName, kind)
    }
}

/**
 * 分组身份键：一棵图片日志树的「是谁」部分——页面 + 服务器 + 类型 + 本次访问。
 * 与批次号（「第几波」）分开：批次跟踪器按本键维护在途计数与空闲判定。
 *
 * 服务器必须参与归组、不能只当标签（ADR-0048 决策 23）：聚合历史/搜索/收藏与详情页跨服横幅会在同一页
 * 渲染多台服务器的海报，而查看器取服务器名用的是「组内首个非空」——只写标签不归组，混服节点会随机挑
 * 一台的名字挂上去，那是个看起来精确、实际错误的标签，比不显示更糟。
 *
 * 各段即便为空也**必须保留分隔符**：省略会让「无服务器 + 类型 X」与「服务器名为 X + 空类型」等键形塌到一起。
 */
internal fun imageLogGroupKey(
    page: String,
    serverName: String?,
    kind: String,
    pageVisit: String?,
): String = "$page:${serverName ?: ""}:$kind:${pageVisit ?: ""}"

/**
 * 归组 traceId = 分组身份 + 批次号，故「同一页同一服同一类型的这一波」聚成一个操作节点。
 *
 * 批次号是本决策的要点（ADR-0048 决策 24）。原实现的键是 `(页面, 类型)` 的纯身份函数、不含任何时间成分，
 * 于是整个运行期内该组合只有一个节点：离开页面再回来生成的键完全相同，新一批图片被追加进上次那个节点；
 * 而该节点的排序时间是 `entries.minOf { timestamp }`、顶层又按时间倒序，故它被永久钉在首次出现的时刻、
 * 不断下沉——新请求进了一个沉到列表底部的旧节点，在实时追加视图里等于看不见。
 *
 * `internal` 顶层而非私有 companion：分组键是本轮改动的核心契约（不同服务器必须分开、不同批次必须分开、
 * 空段不得撞键），只有直接断言它才测得到；构造一整套 Coil `Interceptor.Chain` 假件才能间接触达同一逻辑，
 * 代价与脆性都远高于开一个测试缝（沿用同目录 `resolveImageTokenToAppend` 的既有做法）。
 */
internal fun imageLogGroupTraceId(groupKey: String, batchId: Long): String =
    "image-load:$groupKey:b$batchId"

/** 三项归组 extras 的唯一构造处：取消 / 成功 / 失败三条日志必须写同一组，否则冒泡取值会不一致。 */
internal fun imageLogGroupingExtras(
    page: String,
    serverName: String?,
    kind: String,
): Map<String, String> = buildMap {
    put(LogContext.EXTRA_IMAGE_PAGE, page)
    put(LogContext.EXTRA_IMAGE_KIND, kind)
    // 与业务日志同一个键：日志查看器的服务器名 chip 因而对图片节点直接生效，查看器零改动
    // （ADR-0048 决策 22 加的那个 chip）。
    serverName?.let { put(LogContext.EXTRA_SERVER_NAME, it) }
}

private const val imageLoadLogTag = "ImageLoader"
private const val imageLoadLogOperation = "加载图片"
