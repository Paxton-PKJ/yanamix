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
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.DatasourceServerNameRequest
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson

class EmbyDatasourceServerInfoTest {
    @Test
    fun publicSystemInfoMapsNameAndVersionInOneRequest() = runTest {
        val requestedUrls = mutableListOf<String>()
        val datasource = EmbyDatasource(
            clientProfile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0"),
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
    }
}
