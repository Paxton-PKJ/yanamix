package me.paxton.yanamix.datasource.emby.http

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.plugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.headers
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.errors.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewRequest
import me.paxton.yanamix.domain.settings.ImageSizeTierProvider

internal class EmbyHttpClient(
    rawBaseUrl: String,
    private val clientProfile: EmbyClientProfile,
    private val ktorClient: HttpClient = createDefaultKtorClient(),
    // 当前媒体图片质量档位提供者：约束图 URL 生成时按档位派生服务端缩略图尺寸（见 EmbyMediaMapper.imageUrl）。
    // 默认档位，供未注入的测试/preview 使用。
    val sizeTierProvider: ImageSizeTierProvider = ImageSizeTierProvider.Default,
) {
    private val baseUrl: Url = normalizeBaseUrl(rawBaseUrl)
    private val baseUrlString: String = baseUrl.toString().trimEnd('/')
    private val originUrlString: String = buildString {
        append(baseUrl.protocol.name)
        append("://")
        append(baseUrl.host)
        if (baseUrl.port != baseUrl.protocol.defaultPort) append(":").append(baseUrl.port)
    }

    internal fun buildUrl(request: EmbyRequest): Url = URLBuilder(baseUrl).apply {
        appendPathSegments(request.endpoint.pathSegments, encodeSlash = true)
        request.queryParameters.forEach { parameter -> parameters.append(parameter.name, parameter.value) }
    }.build()

    internal fun resolveUrl(rawUrl: String): String {
        val trimmedUrl = rawUrl.trim()
        return when {
            trimmedUrl.startsWith("http://") || trimmedUrl.startsWith("https://") -> trimmedUrl
            trimmedUrl.startsWith("/") -> originUrlString + trimmedUrl
            else -> "$baseUrlString/$trimmedUrl"
        }
    }

    internal suspend inline fun <reified Response : Any> send(
        request: EmbyRequest,
        authContext: EmbyAuthContext = EmbyAuthContext(),
    ): DatasourceResult<Response> = execute(request, authContext) { response -> response.body<Response>() }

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
        // 整个逻辑请求（含 Ktor 自动跟随的 307/308 重定向）包在一个 requestId 内：重定向是在同一次
        // execute 调用内跟随的，故这条链上所有 Ktor 日志回调天然共享同一 requestId，展示层据此把
        // 重定向跳转与最终响应聚成同一个「请求」子节点。
        var responseStatus: HttpStatusCode? = null
        try {
            val response = ktorClient.request {
                method = request.method
                url(buildUrl(request))
                headers {
                    EmbyHeaders.build(clientProfile, authContext).forEach { (name, value) -> append(name, value) }
                }
                configure()
            }
            responseStatus = response.status
            if (!response.status.isSuccess()) {
                DatasourceResult.Failure(EmbyErrorMapper.fromStatus(response.status, request))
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

    companion object {
        fun createDefaultKtorClient(logger: AppLogger? = null): HttpClient = HttpClient {
            expectSuccess = false
            install(ContentNegotiation) {
                json(embyJson)
            }
            // 许多 Emby 部署会把入口地址（如 http→https、裸域名→/emby 子路径、反向代理统一入口）
            // 通过 307/308 重定向到真实服务地址。Ktor 的 HttpRedirect 默认 checkHttpMethod=true，
            // 只对 GET/HEAD 跟随重定向，导致 POST /Users/AuthenticateByName 等登录请求直接以 307 失败。
            // 307/308 在协议语义上要求保持原方法与请求体，这里关闭方法校验以让登录/上报等 POST 也能跟随重定向。
            install(HttpRedirect) {
                checkHttpMethod = false
            }
        }.also { client ->
            // 用 HttpSend 拦截器替代 Ktor Logging 插件：Logging 把一次请求拆成不透明的
            // "REQUEST:" / "RESPONSE:" 两条字符串，展示层无法结构化取用状态码。HttpSend 拦截器对
            // HttpRedirect 跟随的「每一跳」都会各触发一次，execute(request) 返回后即可同步拿到该跳的
            // call.response.status，故能为每一跳（含 307 重定向、最终 200）各输出一条
            // 「METHOD url → status」结构化日志：状态码写入 message 便于展示层「HTTP请求」后直接显示，
            // 同一逻辑请求的多跳共享同一 requestId（execute 已包 withNewRequest），在日志查看器聚成一个
            // 请求子节点，重定向跳转可见。logger 为空时不装拦截器（测试/无日志场景）。
            if (logger != null) {
                client.plugin(HttpSend).intercept { requestBuilder ->
                    // 传输层失败（连接超时/被拒、DNS 解析失败、TLS 握手失败、socket 超时等）会在 execute()
                    // 内即抛异常。原实现把日志写在 execute() 之后，这类「请求已发起但未拿到响应」的失败便完全
                    // 不写 HTTP 日志——外层 EmbyHttpClient.execute 又把异常 catch 成 Failure，操作照常走完，
                    // 于是日志查看器里该操作节点看不到任何网络请求子节点（本次修复的根因）。这里在异常向上抛出
                    // 前补记一条失败 HTTP 日志，使失败请求也能挂到操作节点下、失败原因显式可见（AGENTS：错误应
                    // 显式暴露、区分网络失败/超时/状态码错误）。不吞异常、不改重定向/重试/超时逻辑；成功路径不变。
                    // 失败无 HTTP 状态码，故不写 extras[EXTRA_HTTP_STATUS]（展示层不渲染状态码 chip，符合事实）。
                    val call = try {
                        execute(requestBuilder)
                    } catch (error: Throwable) {
                        logger.log(
                            LogLevel.Warning,
                            tag = "EmbyHttpClient",
                            message = "${requestBuilder.method.value} ${requestBuilder.url.buildString()} → 请求失败: ${error.message ?: error::class.simpleName}",
                            cause = error,
                            context = LogContext(
                                component = "EmbyHttpClient",
                                operation = "HTTP请求",
                            ),
                        )
                        throw error
                    }
                    val method = call.request.method.value
                    val url = call.request.url.toString()
                    val status = call.response.status.value
                    logger.log(
                        LogLevel.Verbose,
                        tag = "EmbyHttpClient",
                        message = "$method $url → $status",
                        context = LogContext(
                            component = "EmbyHttpClient",
                            operation = "HTTP请求",
                            // 状态码同时写入 extras，供日志查看器渲染成独立标签（chip），
                            // 无需从 message 文本解析。key 见 LogContext.EXTRA_HTTP_STATUS。
                            extras = mapOf(LogContext.EXTRA_HTTP_STATUS to status.toString()),
                        ),
                    )
                    call
                }
            }
        }
    }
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