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
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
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
        val appLogger = logger
        if (appLogger != null) {
            client.plugin(HttpSend).intercept { requestBuilder ->
                // 传输层失败（连接超时/被拒、DNS/TLS 失败、socket 超时——自部署源尤易命中）会在 execute()
                // 内即抛异常。原实现把日志写在 execute() 之后，这类失败便完全不写 HTTP 日志，日志查看器里对应
                // 操作节点看不到网络请求子节点（本次修复的根因）。这里在异常向上抛出前补记一条失败 HTTP 日志，
                // 使失败请求也能挂到操作节点下、失败原因显式可见。不吞异常、不改超时逻辑；成功路径不变。
                // 失败无状态码，故不写 extras[EXTRA_HTTP_STATUS]。
                val call = try {
                    execute(requestBuilder)
                } catch (error: Throwable) {
                    appLogger.log(
                        AppLogLevel.Warning,
                        TAG,
                        message = "${requestBuilder.method.value} ${requestBuilder.url.buildString()} → 请求失败: ${error.message ?: error::class.simpleName}",
                        cause = error,
                        context = LogContext(
                            component = "DandanplayCompatibleClient",
                            operation = "HTTP请求",
                        ),
                    )
                    throw error
                }
                val status = call.response.status.value
                appLogger.log(
                    AppLogLevel.Verbose,
                    TAG,
                    message = "${call.request.method.value} ${call.request.url} → $status",
                    context = LogContext(
                        component = "DandanplayCompatibleClient",
                        operation = "HTTP请求",
                        extras = mapOf(LogContext.EXTRA_HTTP_STATUS to status.toString()),
                    ),
                )
                call
            }
        }
    }

    suspend fun searchAnime(baseUrl: String, keyword: String): DanmakuProviderResult<DandanplayCompatibleSearchResponse> {
        // 用 parameter() 让 Ktor 自动 URL 编码 keyword（中文等非 ASCII），避免拼字符串导致非法 URL。
        return execute(baseUrl, "/api/v2/search/anime") {
            parameter("keyword", keyword)
        }
    }

    // danmu_api 的 search/anime 不返回 episodes，需对每个 animeId 调 bangumi 端点拿 episode 列表。
    suspend fun fetchBangumi(baseUrl: String, animeId: Int): DanmakuProviderResult<DandanplayCompatibleBangumiResponse> {
        return execute(baseUrl, "/api/v2/bangumi/$animeId")
    }

    // danmu_api 用 format=json（非官方的 chConvert/withRelated）；响应兼容 {count, comments:[{cid,p,m}]}。
    suspend fun fetchComments(baseUrl: String, episodeId: String): DanmakuProviderResult<DandanplayCompatibleCommentResponse> {
        return execute(baseUrl, "/api/v2/comment/$episodeId") {
            parameter("format", "json")
        }
    }

    private suspend inline fun <reified T> execute(
        baseUrl: String,
        path: String,
        crossinline requestConfig: HttpRequestBuilder.() -> Unit = {},
    ): DanmakuProviderResult<T> {
        return try {
            // 仅去尾斜杠规范化（ADR-0032）：不智能剥离用户多填的路径，填错由日志暴露真实原因。
            val normalizedBaseUrl = baseUrl.trimEnd('/')
            // 仅把网络调用包进 withNewRequest：HttpSend 拦截器在 get() 内触发，其 HTTP 日志据此拿到
            // requestId 聚成一个请求子节点。body<T>() 用到 reified T，不能放进 withNewRequest 的非 inline
            // lambda（会报 "Cannot use 'T' as reified type parameter"），故解析与业务日志留在外层——它们
            // 仍带 traceId 归到操作节点，与 Emby 业务日志为操作级 ownLogs 的处理一致。
            val response = withNewRequest {
                ktorClient.get("$normalizedBaseUrl$path") {
                    requestConfig()
                }
            }
            if (!response.status.isSuccess()) {
                logger?.log(
                    AppLogLevel.Warning,
                    TAG,
                    "请求失败: $normalizedBaseUrl$path -> HTTP ${response.status.value}",
                    context = LogContext(
                        component = "DandanplayCompatibleClient",
                        operation = "获取弹幕",
                    ),
                )
                DanmakuProviderResult.Error("HTTP ${response.status.value}")
            } else {
                val result = response.body<T>()
                logger?.log(
                    AppLogLevel.Debug,
                    TAG,
                    "获取弹幕成功: $normalizedBaseUrl$path",
                    context = LogContext(
                        component = "DandanplayCompatibleClient",
                        operation = "获取弹幕",
                    ),
                )
                DanmakuProviderResult.Success(result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.log(
                AppLogLevel.Error,
                TAG,
                "请求异常: $baseUrl$path",
                e,
                LogContext(
                    component = "DandanplayCompatibleClient",
                    operation = "获取弹幕",
                ),
            )
            DanmakuProviderResult.Error(e.message ?: "Unknown error", e)
        }
    }

    companion object {
        @PublishedApi
        internal const val TAG = "DandanplayCompatibleClient"
        // 自部署弹幕源 HTTP 超时默认值（毫秒）。自部署源可能部署在低配机器/弱网络，比官方源
        // 容易慢；阈值偏宽松。如需调整改这里即可（后续可按需做成可配置项）。
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000L
        private const val DEFAULT_SOCKET_TIMEOUT_MS = 30_000L
    }
}
