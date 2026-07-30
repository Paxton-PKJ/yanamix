package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.DatasourceServerNameRequest
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.platform.api.logging.LogLevel

class EmbyDatasourceServerInfoTest {
    @Test
    fun publicSystemInfoMapsNameAndVersionInOneRequest() = runTest {
        val requestedUrls = mutableListOf<String>()
        val recorder = RecordingAppLogger()
        val datasource = EmbyDatasource(
            clientProfile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0"),
            logger = recorder,
            clientFactory = { baseUrl, profile, _ ->
                EmbyHttpClient(
                    rawBaseUrl = baseUrl,
                    clientProfile = profile,
                    ktorClient = HttpClient(MockEngine) {
                        install(ContentNegotiation) { json(embyJson) }
                        engine {
                            addHandler { request ->
                                requestedUrls += request.url.toString()
                                respond(
                                    content = """{"ServerName":"家庭影院","Version":"4.8.11.0"}""",
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }
                        }
                    },
                )
            },
        )

        val result = datasource.resolveServerInfo(DatasourceServerNameRequest("https://example.test"))

        assertEquals(
            DatasourceServerInfo(serverName = "家庭影院", version = "4.8.11.0"),
            assertIs<DatasourceResult.Success<DatasourceServerInfo?>>(result).value,
        )
        assertEquals(1, requestedUrls.size)
        assertEquals("/System/Info/Public", java.net.URI(requestedUrls.single()).path)
        // 应用层日志：resolveServerInfo 进入时记一条 Debug「解析服务器信息」，使查看器能看到业务上下文。
        assertTrue(
            recorder.records.any { it.level == LogLevel.Debug && it.operation == "解析服务器信息" },
            "应记录一条 Debug「解析服务器信息」，实际：${recorder.records}",
        )
    }
}
