package me.paxton.yanamix.datasource.emby.http

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.call.HttpClientCall
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.plugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.headers
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.fromHttpToGmtDate
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.AttributeKey
import io.ktor.utils.io.errors.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogRedactor
import me.paxton.yanamix.platform.api.logging.withNewRequest
import me.paxton.yanamix.platform.api.network.HttpOrigin
import me.paxton.yanamix.domain.settings.ImageSizeTierProvider

internal data class ServerDatedResponse<out T>(
    val value: T,
    val serverDate: kotlin.time.Instant?,
)

internal class EmbyHttpClient(
    rawBaseUrl: String,
    private val clientProfile: EmbyClientProfile,
    ktorClient: HttpClient? = null,
    // 当前媒体图片质量档位提供者：约束图 URL 生成时按档位派生服务端缩略图尺寸（见 EmbyMediaMapper.imageUrl）。
    // 默认档位，供未注入的测试/preview 使用。
    val sizeTierProvider: ImageSizeTierProvider = ImageSizeTierProvider.Default,
    private val initializationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    defaultKtorClient: () -> HttpClient = { createDefaultKtorClient() },
) {
    private val suppliedKtorClient = ktorClient
    private val defaultClient = lazy(defaultKtorClient)

    private suspend fun requestClient(): HttpClient = suppliedKtorClient ?: if (defaultClient.isInitialized()) {
        defaultClient.value
    } else {
        // URL helpers and reporter creation are synchronous. Initialize only for a real send,
        // off the caller's UI thread; Lazy also serializes concurrent first sends on this wrapper.
        withContext(initializationDispatcher) { defaultClient.value }
    }
    private val baseUrl: Url = normalizeBaseUrl(rawBaseUrl)
    private val baseUrlString: String = baseUrl.toString().trimEnd('/')
    private val originUrlString: String = buildString {
        append(baseUrl.protocol.name)
        append("://")
        append(baseUrl.host)
        if (baseUrl.port != baseUrl.protocol.defaultPort) append(":").append(baseUrl.port)
    }
    private val baseOrigin: EmbyHttpOrigin? = parseStrictHttpOrigin(originUrlString)

    internal val originUrl: String get() = originUrlString

    internal fun buildUrl(request: EmbyRequest): Url = URLBuilder(baseUrl).apply {
        appendPathSegments(request.endpoint.pathSegments, encodeSlash = true)
        request.queryParameters.forEach { parameter -> parameters.append(parameter.name, parameter.value) }
    }.build()

    internal fun resolveUrl(rawUrl: String): String? {
        val expectedOrigin = baseOrigin ?: return null
        val trimmedUrl = rawUrl.trim()
        if (trimmedUrl.isEmpty()) return null
        if (trimmedUrl.startsWith("//") || trimmedUrl.startsWith("/\\") || trimmedUrl.startsWith("\\")) {
            return null
        }
        val candidate = when {
            hasUriScheme(trimmedUrl) -> trimmedUrl
            trimmedUrl.startsWith("/") -> originUrlString + trimmedUrl
            else -> "$baseUrlString/$trimmedUrl"
        }
        val parsedOrigin = parseStrictHttpOrigin(candidate) ?: return null
        if (parsedOrigin != expectedOrigin) return null
        return candidate
    }

    internal suspend inline fun <reified Response : Any> send(
        request: EmbyRequest,
        authContext: EmbyAuthContext = EmbyAuthContext(),
    ): DatasourceResult<Response> = execute(request, authContext) { response -> response.body<Response>() }

    /**
     * Explicit opt-in for the response Date used by the membership watermark protocol.
     * Ordinary requests deliberately use [send] so an unrelated 2xx response cannot become
     * a global server-clock update.
     */
    internal suspend inline fun <reified Response : Any> sendWithServerDate(
        request: EmbyRequest,
        authContext: EmbyAuthContext = EmbyAuthContext(),
    ): DatasourceResult<ServerDatedResponse<Response>> = executeWithServerDate(request, authContext) { response -> response.body<Response>() }

    internal suspend inline fun <reified Body : Any, reified Response : Any> send(
        request: EmbyRequest,
        body: Body,
        authContext: EmbyAuthContext = EmbyAuthContext(),
    ): DatasourceResult<Response> = execute(
        request = request,
        authContext = authContext,
        configure = {
            contentType(ContentType.Application.Json)
            setBody(body)
        },
    ) { response -> response.body<Response>() }

    internal suspend fun sendUnit(
        request: EmbyRequest,
        authContext: EmbyAuthContext = EmbyAuthContext(),
    ): DatasourceResult<Unit> = execute(request, authContext) { Unit }

    internal suspend inline fun <reified Body : Any> sendUnit(
        request: EmbyRequest,
        body: Body,
        authContext: EmbyAuthContext = EmbyAuthContext(),
    ): DatasourceResult<Unit> = execute(
        request = request,
        authContext = authContext,
        configure = {
            contentType(ContentType.Application.Json)
            setBody(body)
        },
    ) { Unit }

    @PublishedApi
    internal suspend fun <Response> execute(
        request: EmbyRequest,
        authContext: EmbyAuthContext,
        configure: HttpRequestBuilder.() -> Unit = {},
        parse: suspend (HttpResponse) -> Response,
    ): DatasourceResult<Response> = withNewRequest {
        // Factory failures previously escaped before execute's HTTP error mapping. Keep that
        // boundary while moving initialization to the first send; cancellation also propagates.
        val ktorClient = requestClient()
        // 与 requestClient 同在 HTTP 错误映射之外：DeviceId 首次解析要读写本地设置，那里的失败是存储问题，
        // 不能被下方 catch 包成「Emby 响应失败」。
        val requestHeaders = EmbyHeaders.build(clientProfile, authContext)
        // 整个逻辑请求（含 Ktor 自动跟随的 307/308 重定向）包在一个 requestId 内：重定向是在同一次
        // execute 调用内跟随的，故这条链上所有 Ktor 日志回调天然共享同一 requestId，展示层据此把
        // 重定向跳转与最终响应聚成同一个「请求」子节点。
        var responseStatus: HttpStatusCode? = null
        try {
            val requestUrl = buildUrl(request)
            val initialOrigin = requestUrl.toHttpOrigin()
            val response = ktorClient.request {
                method = request.method
                url(requestUrl)
                if (initialOrigin != null) {
                    attributes.put(EmbyInitialOriginKey, initialOrigin)
                }
                headers {
                    requestHeaders.forEach { (name, value) -> append(name, value) }
                }
                configure()
            }
            responseStatus = response.status
            if (!response.status.isSuccess()) {
                DatasourceResult.Failure(
                    readEmbyResponseError(response.status, request, authContext.accessToken) { response.bodyAsText() },
                )
            } else {
                DatasourceResult.Success(parse(response))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: IOException) {
            DatasourceResult.Failure(EmbyErrorMapper.fromNetworkFailure(error))
        } catch (error: SerializationException) {
            DatasourceResult.Failure(EmbyErrorMapper.fromSerializationFailure(responseStatus, error))
        } catch (error: Throwable) {
            DatasourceResult.Failure(EmbyErrorMapper.fromUnexpectedFailure(responseStatus, error))
        }
    }

    private suspend fun <Response> executeWithServerDate(
        request: EmbyRequest,
        authContext: EmbyAuthContext,
        parse: suspend (HttpResponse) -> Response,
    ): DatasourceResult<ServerDatedResponse<Response>> = withNewRequest {
        val ktorClient = requestClient()
        val requestHeaders = EmbyHeaders.build(clientProfile, authContext)
        var responseStatus: HttpStatusCode? = null
        try {
            val requestUrl = buildUrl(request)
            val initialOrigin = requestUrl.toHttpOrigin()
            val response = ktorClient.request {
                method = request.method
                url(requestUrl)
                if (initialOrigin != null) {
                    attributes.put(EmbyInitialOriginKey, initialOrigin)
                }
                headers {
                    requestHeaders.forEach { (name, value) -> append(name, value) }
                }
            }
            responseStatus = response.status
            if (!response.status.isSuccess()) {
                DatasourceResult.Failure(
                    readEmbyResponseError(response.status, request, authContext.accessToken) { response.bodyAsText() },
                    serverDate = response.serverDateOrNull(),
                )
            } else {
                val value = parse(response)
                DatasourceResult.Success(ServerDatedResponse(value, response.serverDateOrNull()))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: IOException) {
            DatasourceResult.Failure(EmbyErrorMapper.fromNetworkFailure(error))
        } catch (error: SerializationException) {
            DatasourceResult.Failure(EmbyErrorMapper.fromSerializationFailure(responseStatus, error))
        } catch (error: Throwable) {
            DatasourceResult.Failure(EmbyErrorMapper.fromUnexpectedFailure(responseStatus, error))
        }
    }

    private fun HttpResponse.serverDateOrNull(): kotlin.time.Instant? =
        headers[HttpHeaders.Date]
            ?.let { header -> runCatching { header.fromHttpToGmtDate() }.getOrNull() }
            ?.let { date -> kotlin.time.Instant.fromEpochMilliseconds(date.timestamp) }

    companion object {
        /**
         * TCP 连接建立上限。取代引擎默认值，使「服务器地址填错 / 端口不通」这类真正连不上的情形
         * 快速暴露，而不是与「已连上但响应慢」混在同一个上限里。
         */
        private val ConnectTimeoutMillis: Long get() = EmbyImageRequestPolicy.connectTimeoutMillis

        /**
         * 单次 socket 读空闲上限。**这是本次修复的核心数值**：此前无配置、落到 OkHttp 默认 10s，
         * 使跨域 CDN 的慢首字节被误判为故障（见 [createDefaultKtorClient] 内的实机证据）。
         *
         * 60s 是按「跨域 CDN 回源」量级估的**估计值**，客观依据只到「10s 不够」为止；
         * 提为单点常量即为便于后续按实测调整。它约束的是「空闲多久没有任何字节」，
         * 不是「整个请求允许多久」——后者刻意不设，见调用处说明。
         */
        private val SocketTimeoutMillis: Long get() = EmbyImageRequestPolicy.socketTimeoutMillis

        // 引擎与并发上限由 createEmbyKtorClient 决定：EmbyDatasource 的全部请求共用这一个客户端。
        fun createDefaultKtorClient(logger: AppLogger? = null): HttpClient = createEmbyKtorClient {
            configureEmbyKtorClient()
        }.also { client ->
            client.installEmbyHttpSendInterceptors(logger)
        }

        internal fun HttpClientConfig<*>.configureEmbyKtorClient() {
            expectSuccess = false
            install(ContentNegotiation) {
                json(embyJson)
            }
            // 显式接管超时，取代引擎默认值。
            //
            // 为什么必须有这层配置（不是「看起来更稳」的兜底，而是纠正一个隐式默认值）：此前本客户端
            // 完全没装 HttpTimeout，超时落到 OkHttp 引擎默认的 **10s read timeout**——那个值不是任何
            // 人的决策，是引擎默认。实机证据：某服务器入口 `media.nijigem.by` 秒回 307 跳到 CDN
            // `ct.cdn.bgp.yt` 后，CDN 首字节超过 10s，请求稳定失败（日志 15:19:07.256 收到 307 →
            // 15:19:17.270 SocketTimeoutException，间隔正好 10.0s）。异常消息里的
            // `socket_timeout=unknown` 正是「插件未装」的指纹——Ktor 要打印配置值，没装就渲染成 unknown。
            // 一次媒体库加载会并发发 N 条 browse，全部撞同一上限，故表现为成片失败而非偶发。
            //
            // 触发条件：单次 socket 读空闲超过 60s，或 TCP 连接建立超过 15s。
            // 影响范围：仅 Emby API 请求；成功路径不变（正常首字节为秒级，触不到该上限）。
            // 风险：CDN 冷启动回源若超过 60s 仍会失败——60s 是按「跨域 CDN 回源」量级估的，
            // 客观依据只到「10s 不够」为止，故留作单点常量便于后续调整。
            install(HttpTimeout) {
                connectTimeoutMillis = ConnectTimeoutMillis
                // **刻意不设 requestTimeoutMillis**：那是「整个请求的总时长上限」，会让长响应本身
                // 变成故障。AGENTS 明令禁止因「等待较久」擅自中断——要处理的是真正无响应
                // （socket 空闲，由 socketTimeoutMillis 覆盖），不是耗时长本身。
                socketTimeoutMillis = SocketTimeoutMillis
            }
            // 许多 Emby 部署会把入口地址（如 http→https、裸域名→/emby 子路径、反向代理统一入口）
            // 通过 307/308 重定向到真实服务地址。Ktor 的 HttpRedirect 默认 checkHttpMethod=true，
            // 只对 GET/HEAD 跟随重定向，导致 POST /Users/AuthenticateByName 等登录请求直接以 307 失败。
            // 307/308 在协议语义上要求保持原方法与请求体，这里关闭方法校验以让登录/上报等 POST 也能跟随重定向；
            // 跨域凭据保护与非安全方法阻断由下方 HttpSend 拦截器逐跳执行，且禁止 HTTPS 降级到 HTTP。
            install(HttpRedirect) {
                checkHttpMethod = false
                allowHttpsDowngrade = false
            }
        }

        internal fun HttpClient.installEmbyHttpSendInterceptors(logger: AppLogger? = null) {
            // HttpSend 拦截器对 HttpRedirect 跟随的「每一跳」都会各触发一次：
            // 1. 跨域跳转保护：相对首跳 origin 发生跨域（非同主机 http→https 升级）时，安全方法剥离
            //    X-Emby-Token / X-Emby-Authorization / Authorization；POST 等非安全方法在发送请求体前阻断。
            // 2. 结构化逐跳日志（logger 非空时）：记录每一跳（含 307/308 与最终状态码或阻断/失败原因），
            //    共享同一 requestId 便于在日志查看器聚成同一请求子节点。
            plugin(HttpSend).intercept { requestBuilder ->
                val hopOrigin = requestBuilder.url.build().toHttpOrigin()
                val initialOrigin = requestBuilder.attributes.getOrNull(EmbyInitialOriginKey)
                    ?: hopOrigin?.also { requestBuilder.attributes.put(EmbyInitialOriginKey, it) }

                suspend fun executeGuarded(): HttpClientCall {
                    val sameOrUpgradedOrigin = initialOrigin != null &&
                        hopOrigin != null &&
                        initialOrigin.isSameOriginOrHttpsUpgrade(hopOrigin)
                    if (!sameOrUpgradedOrigin) {
                        if (requestBuilder.method in safeRedirectMethods) {
                            requestBuilder.headers.remove(EmbyHeaders.token)
                            requestBuilder.headers.remove(EmbyHeaders.authorization)
                            requestBuilder.headers.remove(HttpHeaders.Authorization)
                        } else {
                            throw CrossOriginRedirectBlockedException(
                                method = requestBuilder.method,
                                targetOrigin = hopOrigin?.normalized ?: "unknown-origin",
                            )
                        }
                    }
                    return execute(requestBuilder)
                }

                if (logger == null) {
                    return@intercept executeGuarded()
                }
                // 传输层失败（连接超时/被拒、DNS 解析失败、TLS 握手失败、socket 超时或跨域重定向阻断等）
                // 会在 executeGuarded() 内即抛异常。这里在异常向上抛出前补记一条失败 HTTP 日志，
                // 使失败请求也能挂到操作节点下、失败原因显式可见。不吞异常、不泄露凭据。
                val call = try {
                    executeGuarded()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    val safeUrl = LogRedactor.redactUrl(requestBuilder.url.buildString())
                    val safeError = LogRedactor.redact(error.message ?: error::class.simpleName ?: "Unknown error")
                    logger.log(
                        LogLevel.Warning,
                        tag = "EmbyHttpClient",
                        message = "${requestBuilder.method.value} $safeUrl → 请求失败: $safeError",
                        cause = LogRedactor.redactThrowable(error),
                        // 传输层不写 domain / operation（ADR-0048）：同一 client 实例同时服务连接、
                        // 媒体库、搜索、播放上报，无从判断本次请求属于哪个域。日志查看器按所在操作
                        // 节点冒泡得出域，并按 requestId 非空派生「传输」层标签。
                        context = LogContext(),
                    )
                    throw error
                }
                val method = call.request.method.value
                val url = LogRedactor.redactUrl(call.request.url.toString())
                val status = call.response.status.value
                logger.log(
                    LogLevel.Verbose,
                    tag = "EmbyHttpClient",
                    message = "$method $url → $status",
                    context = LogContext(
                        // 同上：传输层不写 domain / operation。状态码写入 extras，供日志查看器
                        // 渲染成独立标签（chip），无需从 message 文本解析。
                        extras = mapOf(LogContext.EXTRA_HTTP_STATUS to status.toString()),
                    ),
                )
                call
            }
        }
    }
}

internal class CrossOriginRedirectBlockedException(
    method: HttpMethod,
    targetOrigin: String,
) : IllegalStateException("Blocked cross-origin redirect for ${method.value} request to $targetOrigin.")

private val EmbyInitialOriginKey = AttributeKey<HttpOrigin>("EmbyInitialRequestOrigin")

private val safeRedirectMethods = setOf(
    HttpMethod.Get,
    HttpMethod.Head,
    HttpMethod.Options,
)

internal fun Url.toHttpOrigin(): HttpOrigin? = protocolOrNull?.let { protocol ->
    HttpOrigin.from(
        scheme = protocol.name,
        host = host,
        port = port,
        defaultPort = protocol.defaultPort,
    )
}

internal val embyJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = false
}

internal fun normalizeBaseUrl(rawBaseUrl: String): Url {
    val trimmedBaseUrl = rawBaseUrl.trim().trimEnd('/')
    return Url(trimmedBaseUrl)
}

internal fun EmbyRequest.Companion.get(
    endpoint: EmbyEndpoint,
    queryParameters: List<EmbyQueryParameter> = emptyList(),
    unauthorizedStrategy: EmbyUnauthorizedStrategy = EmbyUnauthorizedStrategy.InvalidSession,
): EmbyRequest = EmbyRequest(
    method = HttpMethod.Get,
    endpoint = endpoint,
    queryParameters = queryParameters,
    unauthorizedStrategy = unauthorizedStrategy,
)

internal fun EmbyRequest.Companion.post(
    endpoint: EmbyEndpoint,
    queryParameters: List<EmbyQueryParameter> = emptyList(),
    unauthorizedStrategy: EmbyUnauthorizedStrategy = EmbyUnauthorizedStrategy.InvalidSession,
): EmbyRequest = EmbyRequest(
    method = HttpMethod.Post,
    endpoint = endpoint,
    queryParameters = queryParameters,
    unauthorizedStrategy = unauthorizedStrategy,
)

internal fun EmbyRequest.Companion.delete(
    endpoint: EmbyEndpoint,
    queryParameters: List<EmbyQueryParameter> = emptyList(),
    unauthorizedStrategy: EmbyUnauthorizedStrategy = EmbyUnauthorizedStrategy.InvalidSession,
): EmbyRequest = EmbyRequest(
    method = HttpMethod.Delete,
    endpoint = endpoint,
    queryParameters = queryParameters,
    unauthorizedStrategy = unauthorizedStrategy,
)
