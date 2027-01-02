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

    @Test
    fun redactsMediaUrlQueriesAuthAndTicketKeysIdempotently() {
        val raw = buildString {
            appendLine("Opening rtsp://host/stream?auth=sampleA&ticket=sampleB")
            appendLine("Opening rtsps://user:pass@stream.example.com:322/live?auth=sampleA&ticket=sampleB#frag")
            appendLine("Opening rtmp://cdn.example.com/app/live?sig=sigVal&token=tokVal")
            appendLine("Opening srt://ingest.example.com:9000?streamid=secretStream&passphrase=srtPass")
            appendLine("""{"auth":"jsonAuthVal","ticket":"jsonTicketVal","author":"keepMe"}""")
            appendLine("auth=kvAuthVal ticket=kvTicketVal author=keepAuthor")
        }

        val redacted = LogRedactor.redactText(raw)

        assertFalse(redacted.contains("sampleA"), "RTSP auth query value must be redacted")
        assertFalse(redacted.contains("sampleB"), "RTSP ticket query value must be redacted")
        assertFalse(redacted.contains("user:pass"), "RTSPS credentials must be redacted")
        assertFalse(redacted.contains("sigVal"), "RTMP sig query value must be redacted")
        assertFalse(redacted.contains("tokVal"), "RTMP token query value must be redacted")
        assertFalse(redacted.contains("secretStream"), "SRT streamid query value must be redacted")
        assertFalse(redacted.contains("srtPass"), "SRT passphrase query value must be redacted")
        assertFalse(redacted.contains("jsonAuthVal"), "JSON auth value must be redacted")
        assertFalse(redacted.contains("jsonTicketVal"), "JSON ticket value must be redacted")
        assertFalse(redacted.contains("kvAuthVal"), "KV auth value must be redacted")
        assertFalse(redacted.contains("kvTicketVal"), "KV ticket value must be redacted")

        assertTrue(redacted.contains("rtsp://host/stream?auth=${LogRedactor.REDACTED}&ticket=${LogRedactor.REDACTED}"))
        assertTrue(redacted.contains("rtsps://${LogRedactor.REDACTED}@stream.example.com:322/live?auth=${LogRedactor.REDACTED}&ticket=${LogRedactor.REDACTED}#frag"))
        assertTrue(redacted.contains("keepMe"), "Non-secret author field must remain intact")
        assertTrue(redacted.contains("author=keepAuthor"), "Non-secret author KV must remain intact")

        // Repeated redaction (e.g. mpv snapshot redaction followed by diagnostic ZIP redaction) must be idempotent.
        assertEquals(redacted, LogRedactor.redactText(redacted))

        val entry = LogEntry(
            timestamp = 1_700_000_000_000L,
            level = LogLevel.Info,
            tag = "Player",
            message = "Playing rtsp://host/stream?auth=sampleA&ticket=sampleB",
            context = LogContext(
                extras = mapOf(
                    "auth" to "extraAuthVal",
                    "ticket" to "extraTicketVal",
                    "author" to "safeAuthor",
                ),
            ),
        )
        val redactedEntry = LogRedactor.redactLogEntry(entry)
        assertEquals(LogRedactor.REDACTED, redactedEntry.context?.extras?.get("auth"))
        assertEquals(LogRedactor.REDACTED, redactedEntry.context?.extras?.get("ticket"))
        assertEquals("safeAuthor", redactedEntry.context?.extras?.get("author"))
    }

    @Test
    fun redactsStackTraceQueryValuesWhilePreservingStackFrames() {
        val rawStackTrace = buildString {
            appendLine("java.io.IOException: Failed to fetch https://media.example.com/items?api_key=SYNTH_STACK_API_KEY&token=SYNTH_STACK_TOKEN")
            appendLine("\tat me.paxton.yanamix.datasource.EmbyClient.fetch(EmbyClient.kt:88)")
            appendLine("\tat me.paxton.yanamix.player.PlaybackLoader.load(PlaybackLoader.kt:42)")
            appendLine("Caused by: java.lang.IllegalStateException: rtsp://stream.local/live?auth=SYNTH_STACK_AUTH&ticket=SYNTH_STACK_TICKET")
            append("\tat me.paxton.yanamix.player.MpvBridge.open(MpvBridge.kt:19)")
        }
        val entry = LogEntry(
            timestamp = 1_700_000_000_000L,
            level = LogLevel.Error,
            tag = "PlaybackLoader",
            message = "Load failed",
            throwableMessage = "IOException: Failed to fetch https://media.example.com/items?api_key=SYNTH_STACK_API_KEY",
            stackTrace = rawStackTrace,
        )

        val redactedEntry = LogRedactor.redactLogEntry(entry)
        val redactedStack = requireNotNull(redactedEntry.stackTrace)

        assertFalse(redactedStack.contains("SYNTH_STACK_API_KEY"), "Stack trace api_key value must be redacted")
        assertFalse(redactedStack.contains("SYNTH_STACK_TOKEN"), "Stack trace token value must be redacted")
        assertFalse(redactedStack.contains("SYNTH_STACK_AUTH"), "Stack trace auth value must be redacted")
        assertFalse(redactedStack.contains("SYNTH_STACK_TICKET"), "Stack trace ticket value must be redacted")
        assertTrue(
            redactedStack.contains("https://media.example.com/items?api_key=${LogRedactor.REDACTED}&token=${LogRedactor.REDACTED}"),
        )
        assertTrue(
            redactedStack.contains("rtsp://stream.local/live?auth=${LogRedactor.REDACTED}&ticket=${LogRedactor.REDACTED}"),
        )
        assertTrue(redactedStack.contains("at me.paxton.yanamix.datasource.EmbyClient.fetch(EmbyClient.kt:88)"))
        assertTrue(redactedStack.contains("at me.paxton.yanamix.player.PlaybackLoader.load(PlaybackLoader.kt:42)"))
        assertTrue(redactedStack.contains("at me.paxton.yanamix.player.MpvBridge.open(MpvBridge.kt:19)"))

        val encodedLine = LogEntryLineCodec.encode(entry)
        val redactedLine = LogRedactor.redactPersistedLogLine(encodedLine)
        assertFalse(redactedLine.contains("SYNTH_STACK_API_KEY"))
        assertFalse(redactedLine.contains("SYNTH_STACK_TOKEN"))
        assertFalse(redactedLine.contains("SYNTH_STACK_AUTH"))
        assertFalse(redactedLine.contains("SYNTH_STACK_TICKET"))

        val decoded = requireNotNull(LogEntryLineCodec.decode(redactedLine))
        assertEquals(redactedStack, decoded.stackTrace)
    }

    @Test
    fun usesCanonicalPlaceholderAndRedactsOsHomePathsIdempotentlyWithoutCorruptingHttpRoutes() {
        assertEquals("[REDACTED]", LogRedactor.REDACTED)
        val raw = buildString {
            appendLine("win=C:\\Users\\Alice\\AppData\\Local\\Yanamix\\logs")
            appendLine("winSlash=C:/Users/Bob/Videos/ep1.mkv")
            appendLine("linux=/home/carol/.config/yanamix")
            appendLine("mac=/Users/dave/Movies/clip.mp4")
            appendLine("http=GET /Users/AuthenticateByName")
            appendLine("X-MediaBrowser-Authorization: MediaBrowser Client=\"Yanamix\", Token=\"mb-tok\"")
        }

        val redacted = LogRedactor.redactText(raw)
        for (secret in listOf("Alice", "Bob", "carol", "dave", "mb-tok")) {
            assertFalse(secret in redacted, "Secret/username leaked ($secret): $redacted")
        }
        assertTrue("C:\\Users\\[REDACTED]\\AppData\\Local\\Yanamix\\logs" in redacted)
        assertTrue("C:/Users/[REDACTED]/Videos/ep1.mkv" in redacted)
        assertTrue("/home/[REDACTED]/.config/yanamix" in redacted)
        assertTrue("/Users/[REDACTED]/Movies/clip.mp4" in redacted)
        assertTrue("GET /Users/AuthenticateByName" in redacted)
        assertTrue("X-MediaBrowser-Authorization: [REDACTED]" in redacted)
        assertEquals(redacted, LogRedactor.redactText(redacted))

        val entry = LogEntry(
            timestamp = 1_700_000_000_000L,
            level = LogLevel.Info,
            tag = "FileLoader",
            message = "Loaded /Users/dave/Movies/clip.mp4",
            context = LogContext(
                operation = "Open C:\\Users\\Alice\\video.mkv",
                extras = mapOf("path" to "/home/carol/sub.ass"),
            ),
        )
        val redactedEntry = LogRedactor.redactLogEntry(entry)
        assertFalse("dave" in redactedEntry.message)
        assertFalse("Alice" in redactedEntry.context?.operation.orEmpty())
        assertFalse("carol" in redactedEntry.context?.extras?.get("path").orEmpty())
        assertEquals(redactedEntry, LogRedactor.redactLogEntry(redactedEntry))
    }
}
