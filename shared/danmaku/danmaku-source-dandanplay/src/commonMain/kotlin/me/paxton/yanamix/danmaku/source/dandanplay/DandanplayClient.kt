package me.paxton.yanamix.danmaku.source.dandanplay

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.platform.api.storage.TokenStore
import kotlin.coroutines.cancellation.CancellationException

internal class DandanplayClient(
    private val tokenStore: TokenStore,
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
        install(Logging) { level = LogLevel.INFO }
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
                DanmakuProviderResult.Error("HTTP ${response.status.value}")
            } else {
                DanmakuProviderResult.Success(response.body<T>())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DanmakuProviderResult.Error(e.message ?: "Unknown error", e)
        }
    }

    companion object {
        const val TOKEN_KEY_APP_ID = "dandanplay.appId"
        const val TOKEN_KEY_APP_SECRET = "dandanplay.appSecret"
    }
}
