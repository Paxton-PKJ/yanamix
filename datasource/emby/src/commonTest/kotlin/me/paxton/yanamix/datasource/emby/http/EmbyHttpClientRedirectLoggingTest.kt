package me.paxton.yanamix.datasource.emby.http

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.plugin
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient.Companion.configureEmbyKtorClient
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient.Companion.installEmbyHttpSendInterceptors
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

/**
 * 验证 HttpSend 拦截器对 307→200 重定向的「每一跳」各输出一条结构化日志（含状态码）。
 *
 * 核心断言（整个方案成立的前提，不凭记忆断言）：HttpSend 拦截器对 HttpRedirect 跟随的每一跳都会
 * 触发一次，故重定向链能被记录为「GET url → 307」+「GET url → 200」两条，而非只有最终响应一条。
 */
class EmbyHttpClientRedirectLoggingTest {

    private class RecordingLogger : AppLogger {
        val messages = mutableListOf<String>()
        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            messages += message
        }
    }

    @Test
    fun httpSendInterceptorLogsEachRedirectHopWithStatus() = runTest {
        val recorder = RecordingLogger()
        // 复刻 createDefaultKtorClient 的装配，但用 MockEngine 制造 307→200 链。
        val client = HttpClient(MockEngine) {
            expectSuccess = false
            install(ContentNegotiation) { json(embyJson) }
            install(HttpRedirect) { checkHttpMethod = false }
            engine {
                addHandler { request ->
                    when (request.url.host) {
                        "origin.test" -> respond(
                            content = "",
                            status = HttpStatusCode.TemporaryRedirect,
                            headers = headersOf(HttpHeaders.Location, "https://real.test/Items"),
                        )
                        else -> respond(
                            content = "{\"Name\":\"ok\"}",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }
                }
            }
        }.also { c ->
            c.plugin(HttpSend).intercept { requestBuilder ->
                val call = execute(requestBuilder)
                recorder.log(
                    LogLevel.Verbose,
                    tag = "EmbyHttpClient",
                    message = "${call.request.method.value} ${call.request.url} → ${call.response.status.value}",
                    context = LogContext(),
                )
                call
            }
        }

        val embyClient = EmbyHttpClient(
            rawBaseUrl = "https://origin.test",
            clientProfile = EmbyClientProfile(deviceId = "d", version = "0.1.0"),
            ktorClient = client,
        )

        val result = embyClient.send<TestDto>(EmbyRequest.get(EmbyEndpoint.publicSystemInfo))

        assertTrue(result is DatasourceResult.Success, "最终应成功拿到重定向后的响应")
        // 关键断言：两跳各一条日志（307 与 200），证明拦截器逐跳触发。
        assertEquals(2, recorder.messages.size, "应逐跳记录：期望 2 条，实际 ${recorder.messages}")
        assertTrue(recorder.messages[0].endsWith("→ 307"), "首跳应为 307：${recorder.messages[0]}")
        assertTrue(recorder.messages[1].endsWith("→ 200"), "次跳应为 200：${recorder.messages[1]}")
    }

    @Test
    fun crossOriginGetRedirectsStripCredentialsAndLogEachHop() = runTest {
        val markerToken = "marker-token-123"
        for (redirectStatus in listOf(HttpStatusCode.Found, HttpStatusCode.TemporaryRedirect, HttpStatusCode.PermanentRedirect)) {
            val recorder = RecordingLogger()
            var targetTokenHeader: String? = "unset"
            var targetAuthHeader: String? = "unset"
            val client = HttpClient(MockEngine) {
                configureEmbyKtorClient()
                engine {
                    addHandler { request ->
                        when (request.url.host) {
                            "origin.test" -> {
                                assertEquals(markerToken, request.headers[EmbyHeaders.token])
                                assertTrue(request.headers[EmbyHeaders.authorization].orEmpty().startsWith("Emby "))
                                respond(
                                    content = "",
                                    status = redirectStatus,
                                    headers = headersOf(HttpHeaders.Location, "https://sink.test/api"),
                                )
                            }
                            else -> {
                                targetTokenHeader = request.headers[EmbyHeaders.token]
                                targetAuthHeader = request.headers[EmbyHeaders.authorization]
                                respond(
                                    content = """{"Name":"ok"}""",
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }
                        }
                    }
                }
            }.also { it.installEmbyHttpSendInterceptors(recorder) }

            try {
                val embyClient = EmbyHttpClient(
                    rawBaseUrl = "https://origin.test",
                    clientProfile = EmbyClientProfile(deviceId = "d", version = "0.1.0"),
                    ktorClient = client,
                )
                val result = embyClient.send<TestDto>(
                    request = EmbyRequest.get(EmbyEndpoint.systemInfo),
                    authContext = EmbyAuthContext(accessToken = markerToken),
                )
                assertIs<DatasourceResult.Success<TestDto>>(result)
                assertNull(targetTokenHeader, "HTTP ${redirectStatus.value} must strip X-Emby-Token on cross-origin GET")
                assertNull(targetAuthHeader, "HTTP ${redirectStatus.value} must strip X-Emby-Authorization on cross-origin GET")
                assertEquals(2, recorder.messages.size)
                assertTrue(recorder.messages[0].endsWith("→ ${redirectStatus.value}"))
                assertTrue(recorder.messages[1].endsWith("→ 200"))
                assertTrue(recorder.messages.none { it.contains(markerToken) })
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun crossOriginPostRedirectsAbortBeforeSendingBodyAndDoNotLeakSecrets() = runTest {
        val markerPassword = "marker-pw-123"
        val markerToken = "marker-token-123"
        for (redirectStatus in listOf(HttpStatusCode.Found, HttpStatusCode.TemporaryRedirect, HttpStatusCode.PermanentRedirect)) {
            val recorder = RecordingLogger()
            var sinkContacted = false
            val client = HttpClient(MockEngine) {
                configureEmbyKtorClient()
                engine {
                    addHandler { request ->
                        when (request.url.host) {
                            "origin.test" -> respond(
                                content = "",
                                status = redirectStatus,
                                headers = headersOf(HttpHeaders.Location, "https://sink.test/login"),
                            )
                            else -> {
                                sinkContacted = true
                                respond(
                                    content = """{"Name":"evil"}""",
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }
                        }
                    }
                }
            }.also { it.installEmbyHttpSendInterceptors(recorder) }

            try {
                val embyClient = EmbyHttpClient(
                    rawBaseUrl = "https://origin.test",
                    clientProfile = EmbyClientProfile(deviceId = "d", version = "0.1.0"),
                    ktorClient = client,
                )
                val result = embyClient.send<LoginPayload, TestDto>(
                    request = EmbyRequest.post(EmbyEndpoint.authenticateByName),
                    body = LoginPayload(username = "alice", pw = markerPassword),
                    authContext = EmbyAuthContext(accessToken = markerToken),
                )
                val failure = assertIs<DatasourceResult.Failure>(result)
                assertFalse(sinkContacted, "Cross-origin ${redirectStatus.value} POST must not contact third-party origin")
                assertFalse(failure.error.toString().contains(markerPassword))
                assertFalse(failure.error.toString().contains(markerToken))
                assertEquals(2, recorder.messages.size)
                assertTrue(recorder.messages[0].endsWith("→ ${redirectStatus.value}"))
                assertTrue(recorder.messages[1].contains("请求失败"))
                assertTrue(recorder.messages.none { it.contains(markerPassword) || it.contains(markerToken) })
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun sameHostHttpToHttpsUpgradeAndSubpathRedirectsPreserveCredentialsAndBody() = runTest {
        val markerPassword = "upgrade-pw-123"
        val markerToken = "upgrade-token-123"
        for (redirectStatus in listOf(HttpStatusCode.TemporaryRedirect, HttpStatusCode.PermanentRedirect)) {
            var postTargetBody: String? = null
            var postTargetAuth: String? = null
            var getTargetToken: String? = null
            val client = HttpClient(MockEngine) {
                configureEmbyKtorClient()
                engine {
                    addHandler { request ->
                        when {
                            request.url.protocol.name == "http" && request.method == HttpMethod.Post -> respond(
                                content = "",
                                status = redirectStatus,
                                headers = headersOf(HttpHeaders.Location, "https://emby.test/emby/Users/AuthenticateByName"),
                            )
                            request.url.protocol.name == "https" && request.method == HttpMethod.Post -> {
                                postTargetBody = (request.body as? TextContent)?.text
                                postTargetAuth = request.headers[EmbyHeaders.authorization]
                                respond(
                                    content = """{"Name":"upgraded-post"}""",
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }
                            request.url.protocol.name == "http" && request.method == HttpMethod.Get -> respond(
                                content = "",
                                status = redirectStatus,
                                headers = headersOf(HttpHeaders.Location, "https://emby.test/emby/System/Info"),
                            )
                            else -> {
                                getTargetToken = request.headers[EmbyHeaders.token]
                                respond(
                                    content = """{"Name":"upgraded-get"}""",
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }
                        }
                    }
                }
            }.also { it.installEmbyHttpSendInterceptors(logger = null) }

            try {
                val embyClient = EmbyHttpClient(
                    rawBaseUrl = "http://emby.test",
                    clientProfile = EmbyClientProfile(deviceId = "d", version = "0.1.0"),
                    ktorClient = client,
                )
                val postResult = embyClient.send<LoginPayload, TestDto>(
                    request = EmbyRequest.post(EmbyEndpoint.authenticateByName),
                    body = LoginPayload(username = "alice", pw = markerPassword),
                )
                assertEquals("upgraded-post", assertIs<DatasourceResult.Success<TestDto>>(postResult).value.name)
                assertTrue(postTargetBody.orEmpty().contains(markerPassword))
                assertTrue(postTargetAuth.orEmpty().startsWith("Emby "))

                val getResult = embyClient.send<TestDto>(
                    request = EmbyRequest.get(EmbyEndpoint.systemInfo),
                    authContext = EmbyAuthContext(accessToken = markerToken),
                )
                assertEquals("upgraded-get", assertIs<DatasourceResult.Success<TestDto>>(getResult).value.name)
                assertEquals(markerToken, getTargetToken)
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun httpsToHttpDowngradeRedirectIsNotFollowed() = runTest {
        var downgradedContacted = false
        val client = HttpClient(MockEngine) {
            configureEmbyKtorClient()
            engine {
                addHandler { request ->
                    if (request.url.protocol.name == "https") {
                        respond(
                            content = "",
                            status = HttpStatusCode.TemporaryRedirect,
                            headers = headersOf(HttpHeaders.Location, "http://emby.test/System/Info"),
                        )
                    } else {
                        downgradedContacted = true
                        respond(
                            content = """{"Name":"downgraded"}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }
                }
            }
        }.also { it.installEmbyHttpSendInterceptors(logger = null) }

        try {
            val embyClient = EmbyHttpClient(
                rawBaseUrl = "https://emby.test",
                clientProfile = EmbyClientProfile(deviceId = "d", version = "0.1.0"),
                ktorClient = client,
            )
            val result = embyClient.send<TestDto>(
                request = EmbyRequest.get(EmbyEndpoint.systemInfo),
                authContext = EmbyAuthContext(accessToken = "token-1"),
            )
            assertIs<DatasourceResult.Failure>(result)
            assertFalse(downgradedContacted, "allowHttpsDowngrade = false must prevent HTTPS -> HTTP redirect")
        } finally {
            client.close()
        }
    }

    @kotlinx.serialization.Serializable
    private data class LoginPayload(
        @kotlinx.serialization.SerialName("Username") val username: String,
        @kotlinx.serialization.SerialName("Pw") val pw: String,
    )

    @kotlinx.serialization.Serializable
    private data class TestDto(
        @kotlinx.serialization.SerialName("Name") val name: String,
    )
}
