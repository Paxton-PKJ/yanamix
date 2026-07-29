package me.paxton.yanamix.danmaku.source.dandanplay

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.plugin
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel as AppLogLevel
import me.paxton.yanamix.platform.api.logging.withNewRequest
import me.paxton.yanamix.platform.api.storage.TokenStore
import kotlin.coroutines.cancellation.CancellationException

internal class DandanplayClient(
    private val tokenStore: TokenStore,
    @PublishedApi internal val logger: AppLogger? = null,
    httpClient: HttpClient? = null,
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
    private val ktorClient = httpClient ?: HttpClient {
        install(ContentNegotiation) { json(json) }
        expectSuccess = false
    }.also { client ->
        val appLogger = logger
        if (appLogger != null) {
            client.plugin(HttpSend).intercept { requestBuilder ->
                // 传输层失败（连接超时/被拒、DNS/TLS 失败、socket 超时等）会在 execute() 内即抛异常。
                // 原实现把日志写在 execute() 之后，这类失败便完全不写 HTTP 日志，日志查看器里对应操作节点
                // 看不到网络请求子节点（本次修复的根因）。这里在异常向上抛出前补记一条失败 HTTP 日志，使失败
                // 请求也能挂到操作节点下、失败原因显式可见。不吞异常、不改超时逻辑；成功路径不变。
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
                            component = "DandanplayClient",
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
                        component = "DandanplayClient",
                        operation = "HTTP请求",
                        extras = mapOf(LogContext.EXTRA_HTTP_STATUS to status.toString()),
                    ),
                )
                call
            }
        }
    }

    suspend fun searchAnime(keyword: String): DanmakuProviderResult<DandanplaySearchResponse> {
        return execute("/api/v2/search/anime?keyword=$keyword")
    }

    suspend fun fetchComments(episodeId: String): DanmakuProviderResult<DandanplayCommentResponse> {
        return execute("/api/v2/comment/$episodeId?chConvert=0&withRelated=true")
    }

    // withNewRequest：为这次逻辑请求生成 requestId，使 HttpSend 拦截器输出的 HTTP 日志与本方法的业务
    // 日志（获取弹幕成功/失败）聚到日志查看器同一「请求」子节点下，与 EmbyHttpClient.execute 一致。
    private suspend inline fun <reified T> execute(path: String): DanmakuProviderResult<T> = withNewRequest {
        try {
            val appId = tokenStore.read(TOKEN_KEY_APP_ID) ?: ""
            val appSecret = tokenStore.read(TOKEN_KEY_APP_SECRET) ?: ""
            val timestamp = currentTimeSeconds()

            if (appId.isEmpty()) {
                logger?.log(
                    AppLogLevel.Warning,
                    TAG,
                    "弹弹play AppId 未配置，请求将不带签名；弹弹play API 通常需要签名才能搜索/拉取弹幕。",
                    context = LogContext(
                        component = "DandanplayClient",
                        operation = "获取弹幕",
                    ),
                )
            }

            val response = ktorClient.get("$baseUrl$path") {
                headers {
                    if (appId.isNotEmpty()) {
                        append("X-AppId", appId)
                        append("X-Timestamp", timestamp.toString())
                        append("X-Signature", DandanplaySignature.sign(appId, appSecret, timestamp, path.substringBefore("?")))
                    }
                }
            }

            if (!response.status.isSuccess()) {
                logger?.log(
                    AppLogLevel.Warning,
                    TAG,
                    "请求失败: $path -> HTTP ${response.status.value}",
                    context = LogContext(
                        component = "DandanplayClient",
                        operation = "获取弹幕",
                    ),
                )
                DanmakuProviderResult.Error("HTTP ${response.status.value}")
            } else {
                val result = response.body<T>()
                logger?.log(
                    AppLogLevel.Debug,
                    TAG,
                    "获取弹幕成功: $path",
                    context = LogContext(
                        component = "DandanplayClient",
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
                "请求异常: $path",
                e,
                LogContext(
                    component = "DandanplayClient",
                    operation = "获取弹幕",
                ),
            )
            DanmakuProviderResult.Error(e.message ?: "Unknown error", e)
        }
    }

    companion object {
        @PublishedApi
        internal const val TAG = "DandanplayClient"
        const val TOKEN_KEY_APP_ID = "dandanplay.appId"
        const val TOKEN_KEY_APP_SECRET = "dandanplay.appSecret"
    }
}
