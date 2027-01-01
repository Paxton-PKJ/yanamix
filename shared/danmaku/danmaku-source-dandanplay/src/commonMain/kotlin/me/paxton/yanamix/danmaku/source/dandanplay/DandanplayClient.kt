package me.paxton.yanamix.danmaku.source.dandanplay

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.plugin
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.AttributeKey
import kotlinx.serialization.json.Json
import me.paxton.yanamix.danmaku.api.DanmakuProviderErrorCode
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel as AppLogLevel
import me.paxton.yanamix.platform.api.logging.LogRedactor
import me.paxton.yanamix.platform.api.logging.withNewRequest
import me.paxton.yanamix.platform.api.storage.TokenStore
import kotlin.coroutines.cancellation.CancellationException

internal class DandanplayClient(
    private val tokenStore: TokenStore,
    @PublishedApi internal val logger: AppLogger? = null,
    httpClient: HttpClient? = null,
    defaultHttpClientFactory: (HttpClientConfig<*>.() -> Unit) -> HttpClient = { block -> HttpClient(block) },
) {
    private val baseUrl = "https://api.dandanplay.net"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = false
    }

    // 用 HttpSend 拦截器替代 Ktor Logging 插件（对齐 EmbyHttpClient）：Logging 把一次请求拆成不透明的
    // REQUEST/RESPONSE 两条文本，展示层无法结构化取状态码。HttpSend 在请求返回后同步拿到 status，输出
    // 单行「METHOD url → status」+ extras[EXTRA_HTTP_STATUS]，供日志查看器渲染状态码标签。logger 为空
    // 时不装拦截器（测试/无日志场景）。requestId 由 execute 的 withNewRequest 提供，聚成一个请求子节点。
    // 同一 HttpClient 只安装一次，logger 随请求传递，避免共享客户端时重复记录或串到其他实例。
    // 禁用自动重定向（followRedirects = false）：请求携带 X-AppId / X-Timestamp / X-Signature，
    // 禁止 Ktor 跟随 3xx 将签名头转发到第三方目标；外部传入的 HttpClient 也派生非重定向配置，
    // 若调用方显式安装了 HttpRedirect，则退回复用同一 engine（manageEngine = false）的非重定向包装，
    // 同时保持 close() 不关闭外部 HttpClient 及其底层 engine。
    private val closesKtorClient: Boolean
    private val ktorClient: HttpClient

    init {
        val (client, shouldClose) = if (httpClient == null) {
            defaultHttpClientFactory {
                configureDefaultHttpClient(json)
            } to true
        } else {
            val derived = httpClient.config {
                followRedirects = false
                expectSuccess = false
            }
            if (derived.pluginOrNull(HttpRedirect) != null) {
                HttpClient(httpClient.engine) {
                    configureDefaultHttpClient(json)
                } to true
            } else {
                derived to false
            }
        }
        closesKtorClient = shouldClose
        ktorClient = client.also { configuredClient ->
            if (logger != null) configuredClient.attributes.computeIfAbsent(HTTP_LOGGING_INSTALLED) {
                configuredClient.plugin(HttpSend).intercept { requestBuilder ->
                    val appLogger = requestBuilder.attributes.getOrNull(REQUEST_LOGGER)
                        ?: return@intercept execute(requestBuilder)
                    // 传输层失败（连接超时/被拒、DNS/TLS 失败、socket 超时等）会在 execute() 内即抛异常。
                    // 原实现把日志写在 execute() 之后，这类失败便完全不写 HTTP 日志，日志查看器里对应操作节点
                    // 看不到网络请求子节点（本次修复的根因）。这里在异常向上抛出前补记一条失败 HTTP 日志，使失败
                    // 请求也能挂到操作节点下、失败原因显式可见。不吞异常、不改超时逻辑；成功路径不变。
                    // 失败无状态码，故不写 extras[EXTRA_HTTP_STATUS]。
                    val call = try {
                        execute(requestBuilder)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        val safeUrl = LogRedactor.redactUrl(requestBuilder.url.buildString())
                        val safeError = LogRedactor.redact(error.message ?: error::class.simpleName ?: "Unknown error")
                        appLogger.log(
                            AppLogLevel.Warning,
                            TAG,
                            message = "${requestBuilder.method.value} $safeUrl → 请求失败: $safeError",
                            cause = LogRedactor.redactThrowable(error),
                            context = LogContext(),
                        )
                        throw error
                    }
                    val status = call.response.status.value
                    val safeUrl = LogRedactor.redactUrl(call.request.url.toString())
                    appLogger.log(
                        AppLogLevel.Verbose,
                        TAG,
                        message = "${call.request.method.value} $safeUrl → $status",
                        context = LogContext(
                            extras = mapOf(LogContext.EXTRA_HTTP_STATUS to status.toString()),
                        ),
                    )
                    call
                }
                Unit
            }
        }
    }

    fun close() {
        if (closesKtorClient) ktorClient.close()
    }

    suspend fun searchAnime(keyword: String): DanmakuProviderResult<DandanplaySearchResponse> {
        return execute("/api/v2/search/anime", LogContext.REQUEST_KIND_DANMAKU_SEARCH) {
            parameter("keyword", keyword)
        }
    }

    suspend fun fetchComments(episodeId: String): DanmakuProviderResult<DandanplayCommentResponse> {
        return execute("/api/v2/comment/$episodeId?chConvert=0&withRelated=true", LogContext.REQUEST_KIND_DANMAKU_COMMENT)
    }

    // 本类的业务日志一律 operation = null，由调用链上层（RealDanmakuUseCase 的自动匹配 / 手动搜索 /
    // 加载弹幕 / 查询弹幕数量）提供操作名。理由：execute 是通用取数入口，服务搜索/拉取多种目的，它
    // 无从知道本次的业务意图；此前统一写「获取弹幕」，与上层的操作名在同一 trace 内并存，而节点标题
    // 取组内首个非空 operation，导致标题在两者之间漂移（同 ADR-0048 决策 4 对传输层的处理）。
    //
    // 拆成 inline 壳 + 非 inline 实体（沿用 EmbyHttpClient.send/execute 的既有范式）：body<T>() 需要
    // reified T，而 withNewRequest 的 lambda 非 inline，直接在其内调用会报「Cannot use 'T' as reified
    // type parameter」。把解析动作作为 parse lambda 传入即可绕开。
    private suspend inline fun <reified T> execute(
        path: String,
        requestKind: String,
        crossinline configure: HttpRequestBuilder.() -> Unit = {},
    ): DanmakuProviderResult<T> =
        executeLogged(path, requestKind, { configure() }) { response -> response.body<T>() }

    // 整体包在 withNewRequest 内（含业务日志与解析）：使「HTTP 收发 + 本次取数结果」同属一个请求子节点，
    // 折叠态一行即完整故事。此前只包 ktorClient.get()，业务日志落在操作节点层、HTTP 落在子节点层，并发时
    // 两批各自扎堆、按时间戳交织后无从配对（用户实测「网络请求和应用操作日志对不上」）。业务日志带
    // domain 故不会被 deriveLayer 误判为传输层（见 LogViewerStateHolder.deriveLayer）。
    @PublishedApi
    internal suspend fun <T> executeLogged(
        path: String,
        requestKind: String,
        configure: HttpRequestBuilder.() -> Unit = {},
        parse: suspend (HttpResponse) -> T,
    ): DanmakuProviderResult<T> = withNewRequest {
        // requestKind 写进业务日志的 extras：查看器据此把折叠态摘要渲染成「搜索番剧 · host → 状态码」
        // 而非一整条裸 URL（决策 21）。
        val kindExtras = mapOf(LogContext.EXTRA_REQUEST_KIND to requestKind)
        try {
            val appId = tokenStore.read(TOKEN_KEY_APP_ID) ?: ""
            val appSecret = tokenStore.read(TOKEN_KEY_APP_SECRET) ?: ""
            val timestamp = currentTimeSeconds()

            if (appId.isEmpty()) {
                logger?.log(
                    AppLogLevel.Warning,
                    TAG,
                    "弹弹play AppId 未配置，请求将不带签名；弹弹play API 通常需要签名才能搜索/拉取弹幕。",
                    context = LogContext(domain = LogDomain.Danmaku, extras = kindExtras),
                )
            }

            val response = ktorClient.get("$baseUrl$path") {
                configure()
                logger?.let { attributes.put(REQUEST_LOGGER, it) }
                headers {
                    if (appId.isNotEmpty()) {
                        append("X-AppId", appId)
                        append("X-Timestamp", timestamp.toString())
                        append("X-Signature", DandanplaySignature.sign(appId, appSecret, timestamp, path.substringBefore("?")))
                    }
                }
            }

            val safePath = LogRedactor.redactUrl(path)
            if (!response.status.isSuccess()) {
                if (response.status.value == 401 || response.status.value == 403) {
                    tokenStore.invalidate(TOKEN_KEY_APP_ID)
                    tokenStore.invalidate(TOKEN_KEY_APP_SECRET)
                }
                logger?.log(
                    AppLogLevel.Warning,
                    TAG,
                    "请求失败: $safePath -> HTTP ${response.status.value}",
                    context = LogContext(domain = LogDomain.Danmaku, extras = kindExtras),
                )
                DanmakuProviderResult.Error(
                    message = "HTTP ${response.status.value}",
                    code = DanmakuProviderErrorCode.HttpFailure,
                    httpStatusCode = response.status.value,
                )
            } else {
                val result = parse(response)
                val businessError = (result as? DandanplayResponse)?.businessError()
                if (businessError != null) {
                    val safeBusinessError = LogRedactor.redact(businessError)
                    logger?.log(
                        AppLogLevel.Warning,
                        TAG,
                        safeBusinessError,
                        context = LogContext(domain = LogDomain.Danmaku, extras = kindExtras),
                    )
                    return@withNewRequest DanmakuProviderResult.Error(
                        message = safeBusinessError,
                        code = DanmakuProviderErrorCode.ProviderError,
                    )
                }
                logger?.log(
                    AppLogLevel.Debug,
                    TAG,
                    "获取弹幕成功: $safePath",
                    context = LogContext(domain = LogDomain.Danmaku, extras = kindExtras),
                )
                DanmakuProviderResult.Success(result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.log(
                AppLogLevel.Error,
                TAG,
                "请求异常: ${LogRedactor.redactUrl(path)}",
                LogRedactor.redactThrowable(e),
                LogContext(domain = LogDomain.Danmaku, extras = kindExtras),
            )
            DanmakuProviderResult.Error(
                message = LogRedactor.redact(e.message ?: "Unknown error"),
                cause = e,
                code = DanmakuProviderErrorCode.NetworkOrRequestFailure,
            )
        }
    }

    companion object {
        private val HTTP_LOGGING_INSTALLED = AttributeKey<Unit>("dandanplay.httpLoggingInstalled")
        private val REQUEST_LOGGER = AttributeKey<AppLogger>("dandanplay.requestLogger")
        @PublishedApi
        internal const val TAG = "DandanplayClient"
        const val TOKEN_KEY_APP_ID = "dandanplay.appId"
        const val TOKEN_KEY_APP_SECRET = "dandanplay.appSecret"
        // 官方弹弹play API 默认 HTTP 超时（毫秒），与 DandanplayCompatibleClient 保持一致，避免回退到
        // OkHttp 隐式 10s 默认值；不设 requestTimeoutMillis，避免活跃响应因总耗时较长被误杀。
        internal const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000L
        internal const val DEFAULT_SOCKET_TIMEOUT_MS = 30_000L

        internal fun HttpClientConfig<*>.configureDefaultHttpClient(json: Json) {
            install(ContentNegotiation) { json(json) }
            install(HttpTimeout) {
                connectTimeoutMillis = DEFAULT_CONNECT_TIMEOUT_MS
                socketTimeoutMillis = DEFAULT_SOCKET_TIMEOUT_MS
            }
            followRedirects = false
            expectSuccess = false
        }
    }
}
