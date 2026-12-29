package me.paxton.yanamix.appshell.image

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.plugin
import kotlin.coroutines.cancellation.CancellationException
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

/**
 * 图片下载专用 Ktor 客户端（供 Coil 的 KtorNetworkFetcher 使用），与媒体 API 客户端为两个独立实例。
 * 请求头与超时由数据源注入的 [ImageRequestPolicy] 提供。
 *
 * [logger] 非空时记**传输层**日志，作为图片加载的补充细节：完整 URL（含服务端尺寸参数，是核验图片
 * 质量档位是否生效的依据）、HTTP 状态码、传输失败原因。message/extras 沿用 API 传输日志格式
 * （`METHOD url → status` + extras[EXTRA_HTTP_STATUS]），故状态码 chip 与按状态码筛选均可复用。
 *
 * 归组由 [ImageLoadLoggingInterceptor]（Coil Interceptor）负责：它覆盖进入 Coil 请求链的加载
 * 并按「页面 + 图片类型」开 trace；UI 同步读取 memoryCache 后直接绘制的路径不进入该链。
 * 本处日志经该 trace 上下文自然成为其操作节点下的请求子节点。
 * 故此处**不再自行开 trace**——只有真正走网络时才会执行到这里（缓存命中根本不触发本拦截器）。
 *
 * 级别用 Verbose（图片请求量大，便于按级别过滤，不淹没业务日志）；传输层失败用 Warning 并附因由。
 */
fun createImageHttpClient(
    tokenResolver: ServerTokenResolver,
    requestPolicy: ImageRequestPolicy,
    logger: AppLogger? = null,
): HttpClient = HttpClient {
    expectSuccess = false
    // 与 API 传输读取同一份注入设置，保留连接建立与 socket 读空闲上限。
    // 不设 requestTimeoutMillis：大图下载耗时长本身不构成失败。
    install(HttpTimeout) {
        applyImageRequestPolicy(requestPolicy)
    }
    // 显式装 HttpRedirect。
    //
    // 图片请求都是 GET，Ktor 默认本就跟随重定向，故本次不改变任何实际行为；显式写出是为消除
    // 对引擎/插件默认值的隐式依赖——此前引擎的 10s 超时正是「依赖隐式默认值」造成的缺陷，
    // 同一客户端里不该再留第二处同类隐式依赖。checkHttpMethod 保持默认 true：
    // 图片无 POST，保留图片客户端自身的方法校验默认值。
    install(HttpRedirect)
}.also { client ->
    client.plugin(HttpSend).intercept { request ->
        val url = request.url.toString()
        resolveImageHeadersToAppend(
            existingHeader = { request.headers[it] },
            url = url,
            requestPolicy = requestPolicy,
            resolveToken = tokenResolver::tokenForUrl,
        ).forEach { (name, value) ->
            request.headers.append(name, value)
        }
        if (logger == null) return@intercept execute(request)
        // 传输层不写 domain / operation（ADR-0048）：域由所在图片操作节点（ImageLoadLoggingInterceptor
        // 开的 trace，domain = Image）冒泡得出，层次由 requestId 非空派生为「传输」。
        // 传输层失败（连接被拒/超时/TLS/DNS）在 execute 内即抛异常，此时无状态码可记；补一条
        // Warning 后原样抛出，不吞异常、不改变 Coil 的失败与重试行为。
        val call = try {
            execute(request)
        } catch (cancellation: CancellationException) {
            // 取消**必须与失败分开**：Coil 在关闭选集抽屉 / 切集 / 滚动离屏时会取消在途请求，这是正常
            // 应用行为。此前与失败共用一个 catch(Throwable)，于是取消被记成
            // 「请求失败: rememberCoroutineScope left the composition」——把正常行为报成错误，且违反
            // AGENTS「区分用户取消 / 网络失败」。级别用 Verbose：取消量大（滚动一次数十条），须能按
            // 级别过滤掉而不淹没真实失败；文案明确写「已取消」。原样抛出，不改 Coil 行为。
            logger.log(
                LogLevel.Verbose,
                tag = imageHttpLogTag,
                message = "${request.method.value} $url → 已取消",
                context = LogContext(),
            )
            throw cancellation
        } catch (error: Throwable) {
            logger.log(
                LogLevel.Warning,
                tag = imageHttpLogTag,
                message = "${request.method.value} $url → 请求失败: ${error.message ?: error::class.simpleName}",
                cause = error,
                context = LogContext(),
            )
            throw error
        }
        logger.log(
            LogLevel.Verbose,
            tag = imageHttpLogTag,
            message = "${call.request.method.value} ${call.request.url} → ${call.response.status.value}",
            context = LogContext(
                extras = mapOf(LogContext.EXTRA_HTTP_STATUS to call.response.status.value.toString()),
            ),
        )
        call
    }
}

private const val imageHttpLogTag = "ImageHttpClient"

internal fun HttpTimeoutConfig.applyImageRequestPolicy(requestPolicy: ImageRequestPolicy) {
    connectTimeoutMillis = requestPolicy.connectTimeoutMillis
    socketTimeoutMillis = requestPolicy.socketTimeoutMillis
}

internal suspend fun resolveImageTokenToAppend(
    existingToken: String?,
    url: String,
    resolveToken: suspend (String) -> String?,
): String? = if (existingToken == null) resolveToken(url) else null

internal suspend fun resolveImageHeadersToAppend(
    existingHeader: (String) -> String?,
    url: String,
    requestPolicy: ImageRequestPolicy,
    resolveToken: suspend (String) -> String?,
): Map<String, String> {
    val token = resolveImageTokenToAppend(existingHeader(requestPolicy.accessTokenHeaderName), url, resolveToken)
        ?: return emptyMap()
    return requestPolicy.authenticationHeaders(token).filterKeys { existingHeader(it) == null }
}
