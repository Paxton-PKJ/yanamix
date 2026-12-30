package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.plugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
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
import me.paxton.yanamix.platform.api.logging.withNewRequest
import kotlin.coroutines.cancellation.CancellationException

internal class DandanplayCompatibleClient(
    @PublishedApi internal val logger: AppLogger? = null,
    httpClient: HttpClient? = null,
) {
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
    private val ownsHttpClient = httpClient == null
    private val ktorClient = (httpClient ?: HttpClient {
        install(ContentNegotiation) { json(json) }
        // 弹幕源为自部署服务器（如 danmu_api），可能响应慢或瞬时不可达。配超时让错误可控、快速
        // 暴露，避免单个慢源拖垮弹幕搜索（单源失败由 provider/usecase 隔离，不拖累其他源）。
        install(HttpTimeout) {
            connectTimeoutMillis = DEFAULT_CONNECT_TIMEOUT_MS
            socketTimeoutMillis = DEFAULT_SOCKET_TIMEOUT_MS
        }
        expectSuccess = false
    }).also { client ->
        if (logger != null) client.attributes.computeIfAbsent(HTTP_LOGGING_INSTALLED) {
            client.plugin(HttpSend).intercept { requestBuilder ->
                val appLogger = requestBuilder.attributes.getOrNull(REQUEST_LOGGER)
                    ?: return@intercept execute(requestBuilder)
                // 传输层失败（连接超时/被拒、DNS/TLS 失败、socket 超时——自部署源尤易命中）会在 execute()
                // 内即抛异常。原实现把日志写在 execute() 之后，这类失败便完全不写 HTTP 日志，日志查看器里对应
                // 操作节点看不到网络请求子节点（本次修复的根因）。这里在异常向上抛出前补记一条失败 HTTP 日志，
                // 使失败请求也能挂到操作节点下、失败原因显式可见。不吞异常、不改超时逻辑；成功路径不变。
                // 失败无状态码，故不写 extras[EXTRA_HTTP_STATUS]。
                val call = try {
                    execute(requestBuilder)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    val safeUrl = requestBuilder.attributes.getOrNull(REQUEST_LOG_URL) ?: REDACTED_SOURCE_LABEL
                    val baseUrl = requestBuilder.attributes.getOrNull(REQUEST_BASE_URL)
                    val safeReason = redactFailureReason(error, baseUrl)
                    appLogger.log(
                        AppLogLevel.Warning,
                        TAG,
                        message = "${requestBuilder.method.value} $safeUrl → 请求失败: $safeReason",
                        cause = null,
                        context = LogContext(),
                    )
                    throw error
                }
                val status = call.response.status.value
                val safeUrl = call.request.attributes.getOrNull(REQUEST_LOG_URL) ?: REDACTED_SOURCE_LABEL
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

    fun close() {
        if (ownsHttpClient) ktorClient.close()
    }

    suspend fun searchAnime(baseUrl: String, keyword: String): DanmakuProviderResult<DandanplayCompatibleSearchResponse> {
        // 用 parameter() 让 Ktor 自动 URL 编码 keyword（中文等非 ASCII），避免拼字符串导致非法 URL。
        return execute(baseUrl, "/api/v2/search/anime", LogContext.REQUEST_KIND_DANMAKU_SEARCH) {
            parameter("keyword", keyword)
        }
    }

    // danmu_api 的 search/anime 不返回 episodes，需对每个 animeId 调 bangumi 端点拿 episode 列表。
    suspend fun fetchBangumi(baseUrl: String, animeId: Int): DanmakuProviderResult<DandanplayCompatibleBangumiResponse> {
        return execute(baseUrl, "/api/v2/bangumi/$animeId", LogContext.REQUEST_KIND_DANMAKU_BANGUMI)
    }

    // danmu_api 用 format=json（非官方的 chConvert/withRelated）；响应兼容 {count, comments:[{cid,p,m}]}。
    suspend fun fetchComments(baseUrl: String, episodeId: String): DanmakuProviderResult<DandanplayCompatibleCommentResponse> {
        return execute(baseUrl, "/api/v2/comment/$episodeId", LogContext.REQUEST_KIND_DANMAKU_COMMENT) {
            parameter("format", "json")
        }
    }

    // 本类的业务日志一律 operation = null，由调用链上层（RealDanmakuUseCase）提供操作名——execute 是
    // 通用取数入口，服务 search/bangumi/comment 多种目的，无从知道本次业务意图；此前统一写「获取弹幕」，
    // 与上层操作名在同一 trace 内并存，而节点标题取组内首个非空 operation，标题遂在两者间漂移
    // （同 ADR-0048 决策 4 对传输层的处理）。
    //
    // 拆成 inline 壳 + 非 inline 实体（沿用 EmbyHttpClient.send/execute 的既有范式）：body<T>() 需要
    // reified T，而 withNewRequest 的 lambda 非 inline，直接在其内调用会报「Cannot use 'T' as reified
    // type parameter」。把解析动作作为 parse lambda 传入即可绕开——lambda 在调用点被 inline，T 此时是具体类型。
    private suspend inline fun <reified T> execute(
        baseUrl: String,
        path: String,
        requestKind: String,
        crossinline requestConfig: HttpRequestBuilder.() -> Unit = {},
    ): DanmakuProviderResult<T> = executeLogged(
        baseUrl = baseUrl,
        path = path,
        requestKind = requestKind,
        configure = { requestConfig() },
        parse = { response -> response.body<T>() },
    )

    // 整体包在 withNewRequest 内（含业务日志与解析）：使「HTTP 收发 + 本次取数结果」同属一个请求子节点，
    // 折叠态一行即完整故事。此前只包 ktorClient.get()，业务日志落在操作节点层、HTTP 落在子节点层，多源
    // fan-out 并发时两批各自扎堆、按时间戳交织后无从配对（用户实测「网络请求和应用操作日志对不上」）。
    // 这与 ADR-0048 决策 9 合并图片双条日志是同一取向：让单个子节点自解释。
    //
    // requestKind 写进两条日志的 extras：查看器据此把折叠态摘要渲染成「搜索番剧 · host → 401」而非一整条
    // 裸 URL——配对成立后仍需「一眼看出这条在做什么」，否则十余条并发请求观感上依然像对不上（决策 21）。
    @PublishedApi
    internal suspend fun <T> executeLogged(
        baseUrl: String,
        path: String,
        requestKind: String,
        configure: HttpRequestBuilder.() -> Unit,
        parse: suspend (HttpResponse) -> T,
    ): DanmakuProviderResult<T> = withNewRequest {
        // 仅去尾斜杠规范化（ADR-0032）：不智能剥离用户多填的路径，填错由日志暴露真实原因。
        val normalizedBaseUrl = baseUrl.trimEnd('/')
        val safeEndpointLabel = "$REDACTED_SOURCE_LABEL${redactPathForLog(path)}"
        try {
            val response = ktorClient.get("$normalizedBaseUrl$path") {
                configure()
                logger?.let {
                    attributes.put(REQUEST_LOGGER, it)
                    attributes.put(REQUEST_LOG_URL, safeEndpointLabel)
                    attributes.put(REQUEST_BASE_URL, normalizedBaseUrl)
                }
            }
            if (!response.status.isSuccess()) {
                logger?.log(
                    AppLogLevel.Warning,
                    TAG,
                    "请求失败: $safeEndpointLabel -> HTTP ${response.status.value}",
                    context = LogContext(
                        domain = LogDomain.Danmaku,
                        extras = mapOf(LogContext.EXTRA_REQUEST_KIND to requestKind),
                    ),
                )
                DanmakuProviderResult.Error(
                    message = "HTTP ${response.status.value}",
                    code = DanmakuProviderErrorCode.HttpFailure,
                    httpStatusCode = response.status.value,
                )
            } else {
                val result = try {
                    parse(response)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val safeReason = formatParseFailureReason(e)
                    logger?.log(
                        AppLogLevel.Error,
                        TAG,
                        "请求异常: $safeEndpointLabel: $safeReason",
                        cause = null,
                        context = LogContext(
                            domain = LogDomain.Danmaku,
                            extras = mapOf(LogContext.EXTRA_REQUEST_KIND to requestKind),
                        ),
                    )
                    return@withNewRequest DanmakuProviderResult.Error(
                        message = safeReason,
                        cause = null,
                        code = DanmakuProviderErrorCode.NetworkOrRequestFailure,
                    )
                }
                val businessError = (result as? DandanplayCompatibleResponse)?.businessError()
                if (businessError != null) {
                    val safeBusinessError = redactSensitiveText(businessError, normalizedBaseUrl)
                    logger?.log(
                        AppLogLevel.Warning,
                        TAG,
                        safeBusinessError,
                        context = LogContext(
                            domain = LogDomain.Danmaku,
                            extras = mapOf(LogContext.EXTRA_REQUEST_KIND to requestKind),
                        ),
                    )
                    return@withNewRequest DanmakuProviderResult.Error(
                        message = safeBusinessError,
                        code = DanmakuProviderErrorCode.ProviderError,
                    )
                }
                logger?.log(
                    AppLogLevel.Debug,
                    TAG,
                    "获取弹幕成功: $safeEndpointLabel",
                    context = LogContext(
                        domain = LogDomain.Danmaku,
                        extras = mapOf(LogContext.EXTRA_REQUEST_KIND to requestKind),
                    ),
                )
                DanmakuProviderResult.Success(result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val safeReason = redactFailureReason(e, normalizedBaseUrl)
            logger?.log(
                AppLogLevel.Error,
                TAG,
                "请求异常: $safeEndpointLabel: $safeReason",
                cause = null,
                context = LogContext(
                    domain = LogDomain.Danmaku,
                    extras = mapOf(LogContext.EXTRA_REQUEST_KIND to requestKind),
                ),
            )
            DanmakuProviderResult.Error(
                message = safeReason,
                cause = null,
                code = DanmakuProviderErrorCode.NetworkOrRequestFailure,
            )
        }
    }

    companion object {
        private val HTTP_LOGGING_INSTALLED = AttributeKey<Unit>("dandanplay-compatible.httpLoggingInstalled")
        private val REQUEST_LOGGER = AttributeKey<AppLogger>("dandanplay-compatible.requestLogger")
        private val REQUEST_LOG_URL = AttributeKey<String>("dandanplay-compatible.requestLogUrl")
        private val REQUEST_BASE_URL = AttributeKey<String>("dandanplay-compatible.requestBaseUrl")
        private const val REDACTED_SOURCE_LABEL = "<compatible-source>"
        private val URL_REGEX = Regex("""[a-zA-Z][a-zA-Z0-9+.-]*://[^\s"'<>]+""")
        private val AUTH_HEADER_REGEX = Regex(
            """(?i)\b(authorization|proxy-authorization)\s*([:=])\s*[^;,\r\n]+""",
        )
        private val AUTH_SCHEME_VALUE_REGEX = Regex(
            """(?i)\b(Bearer|Basic|Digest)\s+[^\s,;'"&}]+""",
        )
        private val SENSITIVE_PAIR_REGEX = Regex(
            """(?i)\b(token|api[_-]?key|secret|password|passwd|auth|authorization|signature|x-signature|x-appid|sign|cookie)\s*([:=])\s*(?:(?:bearer|basic|digest|token)\s+)?[^\s,;'"&}]+""",
        )
        private val INLINE_QUERY_REGEX = Regex("""\?[^\s"'<>]+""")

        private fun formatParseFailureReason(error: Throwable): String {
            val errorType = error::class.simpleName ?: "Exception"
            return "响应解析失败 ($errorType)"
        }

        private fun redactPathForLog(path: String): String {
            if ("://" in path) return "/<redacted>"
            val withoutQuery = path.substringBefore('?').substringBefore('#')
            return if (withoutQuery.startsWith('/')) withoutQuery else "/$withoutQuery"
        }

        private fun redactFailureReason(error: Throwable, baseUrl: String?): String {
            val rawMessage = error.message?.trim().orEmpty()
            if (rawMessage.isEmpty()) return error::class.simpleName ?: "Unknown error"
            val sanitized = redactSensitiveText(rawMessage, baseUrl).trim()
            return sanitized.ifEmpty { error::class.simpleName ?: "Unknown error" }
        }

        private fun redactSensitiveText(text: String, baseUrl: String?): String {
            var redacted = URL_REGEX.replace(text, "<redacted-url>")
            if (!baseUrl.isNullOrBlank()) {
                redacted = redacted.replace(baseUrl, "<redacted-url>", ignoreCase = true)
                val withoutScheme = baseUrl.substringAfter("://", baseUrl)
                val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
                val userInfo = authority.substringBefore('@', "").takeIf { '@' in authority }
                if (!userInfo.isNullOrBlank()) {
                    redacted = redacted.replace(userInfo, "<redacted>", ignoreCase = true)
                }
                val host = authority.substringAfter('@').substringBefore(':')
                if (host.isNotBlank()) {
                    redacted = redacted.replace(host, "<redacted-host>", ignoreCase = true)
                }
                val queryPart = baseUrl.substringAfter('?', "").substringBefore('#')
                if (queryPart.isNotBlank()) {
                    redacted = redacted.replace(queryPart, "<redacted>", ignoreCase = true)
                    queryPart.split('&').forEach { pair ->
                        val value = pair.substringAfter('=', "").trim()
                        if (value.length >= 3) {
                            redacted = redacted.replace(value, "<redacted>", ignoreCase = true)
                        }
                    }
                }
            }
            redacted = AUTH_HEADER_REGEX.replace(redacted) { match ->
                "${match.groupValues[1]}${match.groupValues[2]}<redacted>"
            }
            redacted = AUTH_SCHEME_VALUE_REGEX.replace(redacted) { match ->
                "${match.groupValues[1]} <redacted>"
            }
            redacted = SENSITIVE_PAIR_REGEX.replace(redacted) { match ->
                "${match.groupValues[1]}${match.groupValues[2]}<redacted>"
            }
            redacted = INLINE_QUERY_REGEX.replace(redacted, "?<redacted>")
            return redacted
        }

        @PublishedApi
        internal const val TAG = "DandanplayCompatibleClient"
        // 自部署弹幕源 HTTP 超时默认值（毫秒）。自部署源可能部署在低配机器/弱网络，比官方源
        // 容易慢；阈值偏宽松。如需调整改这里即可（后续可按需做成可配置项）。
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000L
        private const val DEFAULT_SOCKET_TIMEOUT_MS = 30_000L
    }
}
