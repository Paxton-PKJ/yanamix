package me.paxton.yanamix.platform.api.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogEntryLineCodec
import me.paxton.yanamix.platform.api.logging.LogLevel

class LogRedactorTest {
    @Test
    fun redactsHeadersQueryParametersAndUrlCredentials() {
        val raw = buildString {
            appendLine("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secretpayload.sig")
            appendLine("X-Emby-Token: 9f8e7d6c5b4a3210")
            appendLine("X-MediaBrowser-Token=abcdef123456")
            appendLine("GET https://alice:hunter2@media.example.com/Items?api_key=TOPSECRET123&token=TOK999&userId=42")
            appendLine("""MediaBrowser Client="Yanamix", Token="emby-token-xyz", DeviceId="dev1"""")
            appendLine("Cookie: session_id=cookie-secret-99; theme=dark")
        }

        val redacted = LogRedactor.redactText(raw)

        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiJ9"), "Bearer JWT must be redacted")
        assertFalse(redacted.contains("9f8e7d6c5b4a3210"), "X-Emby-Token must be redacted")
        assertFalse(redacted.contains("abcdef123456"), "X-MediaBrowser-Token must be redacted")
        assertFalse(redacted.contains("alice:hunter2"), "URL userinfo must be redacted")
        assertFalse(redacted.contains("TOPSECRET123"), "api_key query param must be redacted")
        assertFalse(redacted.contains("TOK999"), "token query param must be redacted")
        assertFalse(redacted.contains("emby-token-xyz"), "MediaBrowser Token must be redacted")
        assertFalse(redacted.contains("cookie-secret-99"), "Cookie value must be redacted")

        assertTrue(redacted.contains("userId=${LogRedactor.REDACTED}"), "Query parameter names should remain readable with redacted values")
        assertTrue(redacted.contains(LogRedactor.REDACTED))
    }

    @Test
    fun redactsPersistedEscapedLogLinesWithoutMissingEscapedEquals() {
        val original = LogEntry(
            timestamp = 1_700_000_000_000L,
            level = LogLevel.Info,
            tag = "NetworkClient",
            message = "GET https://example.com/stream?api_key=MY_SECRET_KEY&X-Emby-Token=EMBY_TOK",
            context = LogContext(
                extras = mapOf(
                    "Authorization" to "Bearer jwt-token-12345",
                    "status" to "200",
                    "access_token" to "raw-secret-value",
                ),
            ),
        )
        val encodedLine = LogEntryLineCodec.encode(original)
        // LogEntryLineCodec escapes '=' as '\e' on disk.
        assertTrue(encodedLine.contains("\\eMY_SECRET_KEY"))

        val redactedLine = LogRedactor.redactPersistedLogLine(encodedLine)
        assertFalse(redactedLine.contains("MY_SECRET_KEY"))
        assertFalse(redactedLine.contains("EMBY_TOK"))
        assertFalse(redactedLine.contains("jwt-token-12345"))
        assertFalse(redactedLine.contains("raw-secret-value"))

        val decoded = LogEntryLineCodec.decode(redactedLine)
        assertEquals("200", decoded?.context?.extras?.get("status"))
        assertEquals(LogRedactor.REDACTED, decoded?.context?.extras?.get("Authorization"))
        assertEquals(LogRedactor.REDACTED, decoded?.context?.extras?.get("access_token"))
    }
}
