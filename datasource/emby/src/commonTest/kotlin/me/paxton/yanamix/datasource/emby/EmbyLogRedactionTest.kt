package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient.Companion.configureEmbyKtorClient
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient.Companion.installEmbyHttpSendInterceptors
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

class EmbyLogRedactionTest {

    private data class Record(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    private class RecordingLogger : AppLogger {
        val records = mutableListOf<Record>()
        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            records += Record(level, tag, message, cause, context)
        }
    }

    @Test
    fun embyHttpClientRedactsQueryTokensUserinfoAndFailureMessages() = runTest {
        val recorder = RecordingLogger()
        var failNext = false
        val client = HttpClient(MockEngine) {
            configureEmbyKtorClient()
            engine {
                addHandler {
                    if (failNext) {
                        throw IllegalStateException("Timeout hitting https://alice:pw123@emby.test/System/Info/Public?api_key=tok-secret")
                    }
                    respond(
                        content = """{"ServerName":"Home"}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            }
        }.also { it.installEmbyHttpSendInterceptors(recorder) }

        try {
            val embyClient = EmbyHttpClient(
                rawBaseUrl = "https://alice:pw123@emby.test",
                clientProfile = EmbyClientProfile(deviceId = "d", version = "0.1.0"),
                ktorClient = client,
            )
            val request = EmbyRequest.get(
                endpoint = EmbyEndpoint.publicSystemInfo,
                queryParameters = listOf(
                    EmbyQueryParameter("api_key", "tok-secret"),
                    EmbyQueryParameter("X-Emby-Token", "emby-tok-2"),
                    EmbyQueryParameter("ItemId", "42"),
                ),
            )

            embyClient.send<Map<String, String>>(request)
            failNext = true
            embyClient.send<Map<String, String>>(request)

            assertEquals(2, recorder.records.size)
            val okLog = recorder.records[0]
            val failLog = recorder.records[1]

            for (secret in listOf("alice:pw123", "pw123", "tok-secret", "emby-tok-2")) {
                assertFalse(secret in okLog.message, "Success log leaked $secret: ${okLog.message}")
                assertFalse(secret in failLog.message, "Failure log leaked $secret: ${failLog.message}")
                assertFalse(secret in failLog.cause?.message.orEmpty(), "Failure cause leaked $secret")
            }
            assertTrue("ItemId=42" in okLog.message)
            assertEquals("200", okLog.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS))
            assertTrue("请求失败" in failLog.message)
        } finally {
            client.close()
        }
    }

    @Test
    fun embyServerResourceMasksUserIdAndRedactsServerUrlWhilePreservingOperations() = runTest {
        val recorder = RecordingLogger()
        val client = HttpClient(MockEngine) {
            configureEmbyKtorClient()
            engine {
                addHandler { request ->
                    val body = when {
                        request.url.encodedPath.endsWith("/Users/AuthenticateByName") ->
                            """{"AccessToken":"acc-tok-9","SessionInfo":{"Id":"sess-1","UserId":"user-secret-987654"},"User":{"Id":"user-secret-987654","Name":"Alice"}}"""
                        request.url.encodedPath.endsWith("/System/Info") ->
                            """{"ServerName":"家庭影院","Version":"4.8.0"}"""
                        request.url.encodedPath.endsWith("/System/Info/Public") ->
                            """{"ServerName":"家庭影院","Version":"4.8.0"}"""
                        else -> "{}"
                    }
                    respond(
                        content = body,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            }
        }

        try {
            val datasource = EmbyDatasource(
                clientProfile = EmbyClientProfile(deviceId = "d", version = "0.1.0"),
                logger = recorder,
                createTransport = { client },
            )
            val sensitiveUrl = "https://alice:pw999@emby.example.test:8096?api_key=url-tok-7"

            datasource.testConnection(
                DatasourceConnectionRequest(serverId = ServerId("srv-1"), serverUrl = sensitiveUrl),
            )
            datasource.authenticate(
                DatasourceAuthRequest(
                    serverId = ServerId("srv-1"),
                    serverUrl = sensitiveUrl,
                    username = "alice_user",
                    password = "super-secret-password",
                ),
            )
            val session = DatasourceAuthSession(
                sessionId = "sess-1",
                serverId = ServerId("srv-1"),
                serverUrl = sensitiveUrl,
                user = DatasourceUser(id = UserId("user-secret-987654"), displayName = "Alice"),
                authState = DatasourceAuthState.Authenticated,
                accessToken = "acc-tok-9",
            )
            datasource.restoreSession(session)
            datasource.logout(session)

            assertTrue(recorder.records.isNotEmpty())
            val forbidden = listOf("alice:pw999", "pw999", "url-tok-7", "user-secret-987654", "super-secret-password", "acc-tok-9")
            recorder.records.forEach { record ->
                for (secret in forbidden) {
                    assertFalse(secret in record.message, "ServerResource log leaked $secret: ${record.message}")
                }
            }

            // Preserve LogDomain.Server and published operation names
            val operations = recorder.records.mapNotNull { it.context?.operation }.toSet()
            assertTrue("测试连接" in operations)
            assertTrue("用户认证" in operations)
            assertTrue("恢复会话" in operations)
            assertTrue("用户登出" in operations)
            assertTrue(recorder.records.all { it.context?.domain == LogDomain.Server })
            assertTrue(recorder.records.any { "userId=user***" in it.message })
        } finally {
            client.close()
        }
    }
}
