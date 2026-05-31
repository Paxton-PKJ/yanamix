package me.paxton.yanamix.datasource.emby.http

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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult

class EmbyHttpClientTest {
    private val clientProfile = EmbyClientProfile(
        deviceId = "device-1",
        version = "0.1.0",
    )

    @Test
    fun buildUrlPreservesBasePathAndEncodesSegmentsAndQuery() {
        val client = EmbyHttpClient(
            rawBaseUrl = "https://example.test/emby/",
            clientProfile = clientProfile,
            ktorClient = mockClient(HttpStatusCode.OK, "{}"),
        )
        val request = EmbyRequest.get(
            endpoint = EmbyEndpoint.userItem("user 1", "item/2"),
            queryParameters = listOf(
                EmbyQueryParameter("SearchTerm", "a b"),
                EmbyQueryParameter("Recursive", "true"),
            ),
        )

        assertEquals(
            "https://example.test/emby/Users/user%201/Items/item%2F2?SearchTerm=a+b&Recursive=true",
            client.buildUrl(request).toString(),
        )
    }

    @Test
    fun sendMapsSuccessfulJsonResponse() = runTest {
        val client = EmbyHttpClient(
            rawBaseUrl = "https://example.test",
            clientProfile = clientProfile,
            ktorClient = mockClient(HttpStatusCode.OK, "{\"Name\":\"Demo\"}"),
        )

        val result = client.send<TestDto>(EmbyRequest.get(EmbyEndpoint.publicSystemInfo))

        val success = assertIs<DatasourceResult.Success<TestDto>>(result)
        assertEquals("Demo", success.value.name)
    }

    @Test
    fun sendMapsUnauthorizedForAuthenticationRequests() = runTest {
        val client = EmbyHttpClient(
            rawBaseUrl = "https://example.test",
            clientProfile = clientProfile,
            ktorClient = mockClient(HttpStatusCode.Unauthorized, "{}"),
        )

        val result = client.send<TestDto>(
            EmbyRequest.post(
                endpoint = EmbyEndpoint.authenticateByName,
                unauthorizedStrategy = EmbyUnauthorizedStrategy.AuthenticationFailed,
            ),
        )

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.AuthenticationFailed>(failure.error)
    }

    @Test
    fun sendMapsMalformedJsonToResponseFailure() = runTest {
        val client = EmbyHttpClient(
            rawBaseUrl = "https://example.test",
            clientProfile = clientProfile,
            ktorClient = mockClient(HttpStatusCode.OK, "{not-json"),
        )

        val result = client.send<TestDto>(EmbyRequest.get(EmbyEndpoint.publicSystemInfo))

        val failure = assertIs<DatasourceResult.Failure>(result)
        val error = assertIs<DatasourceError.ResponseFailure>(failure.error)
        assertEquals(HttpStatusCode.OK.value, error.statusCode)
    }

    private fun mockClient(statusCode: HttpStatusCode, content: String): HttpClient = HttpClient(MockEngine) {
        install(ContentNegotiation) {
            json(embyJson)
        }
        engine {
            addHandler { request ->
                assertTrue(request.headers.contains(EmbyHeaders.authorization))
                respond(
                    content = content,
                    status = statusCode,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }
        }
    }

    @Serializable
    private data class TestDto(
        @SerialName("Name") val name: String,
    )
}