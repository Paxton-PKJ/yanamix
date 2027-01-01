package me.paxton.yanamix.appshell.image

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class EmbyImageInterceptorLoggingRedactionTest {

    private data class Record(
        val level: LogLevel,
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
            records += Record(level, message, cause, context)
        }
    }

    @Test
    fun imageInterceptorRedactsQueryTokensUserinfoAndFailureMessagesWhileKeepingSizeParams() = runTest {
        val recorder = RecordingLogger()
        var shouldFail = false
        val engine = MockEngine {
            if (shouldFail) {
                throw IllegalStateException("Failed fetching https://u:p@img.test/Items/1/Images/Primary?api_key=img-secret-1&maxWidth=400")
            }
            respond(
                content = byteArrayOf(1, 2, 3),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Image.PNG.toString()),
            )
        }
        val resolver = ServerTokenResolver(
            settingsStore = object : SettingsStore {
                override suspend fun readString(key: String): String? = null
                override suspend fun writeString(key: String, value: String?) = Unit
                override suspend fun readBoolean(key: String): Boolean? = null
                override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
            },
            tokenStore = object : TokenStore {
                override suspend fun read(key: String): String? = null
                override suspend fun write(key: String, value: String?) = Unit
            },
        )
        val policy = object : ImageRequestPolicy {
            override val accessTokenHeaderName: String = "X-Emby-Token"
            override val connectTimeoutMillis: Long = 10_000L
            override val socketTimeoutMillis: Long = 30_000L
            override fun authenticationHeaders(accessToken: String): Map<String, String> = mapOf("X-Emby-Token" to accessToken)
        }
        val client = createImageHttpClient(
            tokenResolver = resolver,
            requestPolicy = policy,
            logger = recorder,
            engine = engine,
        )

        try {
            val url = "https://u:p@img.test/Items/1/Images/Primary?maxWidth=400&api_key=img-secret-1&X-Emby-Token=img-tok-2&quality=90"
            val response = client.get(url)
            assertEquals(200, response.status.value)

            shouldFail = true
            assertFailsWith<IllegalStateException> {
                client.get(url)
            }

            assertEquals(2, recorder.records.size)
            val okRecord = recorder.records[0]
            val failRecord = recorder.records[1]

            for (secret in listOf("u:p", "img-secret-1", "img-tok-2")) {
                assertFalse(secret in okRecord.message, "Success image log leaked $secret: ${okRecord.message}")
                assertFalse(secret in failRecord.message, "Failure image log leaked $secret: ${failRecord.message}")
                assertFalse(secret in failRecord.cause?.message.orEmpty(), "Failure image cause leaked $secret")
            }
            assertTrue("maxWidth=400" in okRecord.message)
            assertTrue("quality=90" in okRecord.message)
            assertEquals("200", okRecord.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS))
            assertTrue("请求失败" in failRecord.message)
        } finally {
            client.close()
        }
    }
}
