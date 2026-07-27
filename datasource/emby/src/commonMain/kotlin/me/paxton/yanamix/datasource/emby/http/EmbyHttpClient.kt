package me.paxton.yanamix.datasource.emby.http

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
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
import io.ktor.client.plugins.logging.LogLevel as KtorLogLevel

internal class EmbyHttpClient(
    rawBaseUrl: String,
    private val clientProfile: EmbyClientProfile,
    private val ktorClient: HttpClient = createDefaultKtorClient(),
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
    ): DatasourceResult<Response> {
        var responseStatus: HttpStatusCode? = null
        return try {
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
            install(Logging) {
                level = KtorLogLevel.INFO
                this.logger = object : Logger {
                    override fun log(message: String) {
                        logger?.log(
                            LogLevel.Verbose,
                            "EmbyHttpClient",
                            message,
                            context = LogContext(
                                component = "EmbyHttpClient",
                                operation = "HTTP请求",
                            ),
                        )
                    }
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