package me.paxton.yanamix.danmaku.source.dandanplay

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel as AppLogLevel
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

    private val ktorClient = httpClient ?: HttpClient {
        install(ContentNegotiation) { json(json) }
        install(Logging) {
            level = io.ktor.client.plugins.logging.LogLevel.INFO
            logger = object : Logger {
                override fun log(message: String) {
                    this@DandanplayClient.logger?.log(
                        AppLogLevel.Verbose,
                        TAG,
                        message,
                        context = LogContext(
                            component = "DandanplayClient",
                            operation = "HTTP请求",
                        ),
                    )
                }
            }
        }
        expectSuccess = false
    }

    suspend fun searchAnime(keyword: String): DanmakuProviderResult<DandanplaySearchResponse> {
        return execute("/api/v2/search/anime?keyword=$keyword")
    }

    suspend fun fetchComments(episodeId: String): DanmakuProviderResult<DandanplayCommentResponse> {
        return execute("/api/v2/comment/$episodeId?chConvert=0&withRelated=true")
    }

    private suspend inline fun <reified T> execute(path: String): DanmakuProviderResult<T> {
        return try {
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
