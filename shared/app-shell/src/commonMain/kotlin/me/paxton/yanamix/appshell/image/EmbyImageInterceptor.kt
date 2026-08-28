package me.paxton.yanamix.appshell.image

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.plugin
import kotlin.coroutines.cancellation.CancellationException
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

/**
 * 图片下载专用 Ktor 客户端（供 Coil 的 KtorNetworkFetcher 使用），与 API 客户端
 * [me.paxton.yanamix.datasource.emby.http.EmbyHttpClient] 是两个独立实例。
 *
 * [logger] 非空时记**传输层**日志，作为图片加载的补充细节：完整 URL（含服务端尺寸参数，是核验图片
 * 质量档位是否生效的依据）、HTTP 状态码、传输失败原因。message/extras 沿用 EmbyHttpClient 格式
 * （`METHOD url → status` + extras[EXTRA_HTTP_STATUS]），故状态码 chip 与按状态码筛选均可复用。
 *
 * 归组由 [ImageLoadLoggingInterceptor]（Coil Interceptor）负责：它覆盖全部图片请求（含缓存命中）
 * 并按「页面 + 图片类型」开 trace，本处日志经该 trace 上下文自然成为其操作节点下的请求子节点。
 * 故此处**不再自行开 trace**——只有真正走网络时才会执行到这里（缓存命中根本不触发本拦截器）。
 *
 * 级别用 Verbose（图片请求量大，便于按级别过滤，不淹没业务日志）；传输层失败用 Warning 并附因由。
 */
fun createImageHttpClient(
    tokenResolver: ServerTokenResolver,
    logger: AppLogger? = null,
): HttpClient = HttpClient {
    expectSuccess = false
    // 与 EmbyHttpClient 同一处修复：此前本客户端也没装 HttpTimeout，超时落到 OkHttp 引擎默认的
    // 10s read timeout。图片请求量远大于 API（一屏 rail 数十张），故某服务器 307 跳到慢 CDN 后
    // 成片失败在图片侧更明显。两处必须同时配，只改 API 侧会留下同一根因的另一半。
    //
    // 触发条件 / 影响范围 / 风险与 EmbyHttpClient 的同名配置一致，数值也刻意保持一致——
    // 同一台服务器、同一条 CDN 链路，两个客户端用不同上限只会让故障表现不一致、更难排查。
    // 同样**不设 requestTimeoutMillis**：大图下载耗时长是正常的，不得因此判失败。
    install(HttpTimeout) {
        connectTimeoutMillis = ImageConnectTimeoutMillis
        socketTimeoutMillis = ImageSocketTimeoutMillis
    }
    // 显式装 HttpRedirect，与 EmbyHttpClient 对齐。
    //
    // 图片请求都是 GET，Ktor 默认本就跟随重定向，故本次不改变任何实际行为；显式写出是为消除
    // 对引擎/插件默认值的隐式依赖——上面那个 10s 超时正是「依赖隐式默认值」造成的缺陷，
    // 同一客户端里不该再留第二处同类隐式依赖。checkHttpMethod 保持默认 true：
    // 图片无 POST，不需要 EmbyHttpClient 那条为登录 POST 放开方法校验的例外。
    install(HttpRedirect)
}.also { client ->
    client.plugin(HttpSend).intercept { request ->
        val url = request.url.toString()
        resolveEmbyTokenToAppend(
            existingToken = request.headers["X-Emby-Token"],
            url = url,
            resolveToken = tokenResolver::tokenForUrl,
        )?.let { token ->
            request.headers.append("X-Emby-Token", token)
        }
        if (logger == null) return@intercept execute(request)
        // 传输层不写 domain / operation（ADR-0048）：域由所在图片操作节点（ImageLoadLoggingInterceptor
        // 开的 trace，domain = Image）冒泡得出，层次由 requestId 非空派生为「传输」。
        // 传输层失败（连接被拒/超时/TLS/DNS）在 execute 内即抛异常，此时无状态码可记；补一条
        // Warning 后原样抛出，不吞异常、不改变 Coil 的失败与重试行为（与 EmbyHttpClient 同策略）。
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

/**
 * TCP 连接建立上限。与 `EmbyHttpClient.ConnectTimeoutMillis` 同值：同一台服务器、同一条链路，
 * 两个客户端用不同上限只会让故障表现不一致、更难排查。
 */
private const val ImageConnectTimeoutMillis: Long = 15_000L

/**
 * 单次 socket 读空闲上限，与 `EmbyHttpClient.SocketTimeoutMillis` 同值。
 *
 * 60s 是按「跨域 CDN 回源」量级估的**估计值**，客观依据只到「引擎默认的 10s 不够」为止
 * （实机证据见 [createImageHttpClient] 内说明）。约束的是「空闲多久没有任何字节」，
 * 不是「整张图允许下载多久」——后者刻意不设。
 */
private const val ImageSocketTimeoutMillis: Long = 60_000L


internal suspend fun resolveEmbyTokenToAppend(
    existingToken: String?,
    url: String,
    resolveToken: suspend (String) -> String?,
): String? = if (existingToken == null) resolveToken(url) else null
