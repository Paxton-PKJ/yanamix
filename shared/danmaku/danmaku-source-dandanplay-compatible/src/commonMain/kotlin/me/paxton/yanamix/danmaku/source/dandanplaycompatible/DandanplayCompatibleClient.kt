package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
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

    private val ktorClient = httpClient ?: HttpClient {
        install(ContentNegotiation) { json(json) }
        install(Logging) {
            level = io.ktor.client.plugins.logging.LogLevel.INFO
            logger = object : Logger {
                override fun log(message: String) {
                    this@DandanplayCompatibleClient.logger?.log(
                        AppLogLevel.Verbose,
                        TAG,
                        message,
                        context = LogContext(
                            component = "DandanplayCompatibleClient",
                            operation = "HTTP请求",
                        ),
                    )
                }
            }
        }
        // 弹幕源为自部署服务器（如 danmu_api），可能响应慢或瞬时不可达。配超时让错误可控、快速
        // 暴露，避免单个慢源拖垮弹幕搜索（单源失败由 provider/usecase 隔离，不拖累其他源）。
        // 触发条件：连接超过 connectTimeout 或读取响应超过 socketTimeout。
        // 影响：该源标记失败，UI 在对应 Tab 显示错误，其他源继续。阈值见 companion，可调整。
        install(HttpTimeout) {
            connectTimeoutMillis = DEFAULT_CONNECT_TIMEOUT_MS
            socketTimeoutMillis = DEFAULT_SOCKET_TIMEOUT_MS
        }
        expectSuccess = false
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
        requestConfig: HttpRequestBuilder.() -> Unit = {},
    ): DanmakuProviderResult<T> {
        return try {
            // 仅去尾斜杠规范化（ADR-0032）：不智能剥离用户多填的路径，填错由日志暴露真实原因。
            val normalizedBaseUrl = baseUrl.trimEnd('/')
            val response = ktorClient.get("$normalizedBaseUrl$path") {
                requestConfig()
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
