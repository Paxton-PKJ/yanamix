package me.paxton.yanamix.datasource.emby.http

import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import me.paxton.yanamix.datasource.api.DatasourceError

class EmbyResponseDiagnosticsTest {
    private val request = EmbyRequest.post(EmbyEndpoint.sessionsPlayingProgress)

    @Test
    fun bodyReadFailurePreservesHttpStatusAndSanitizesItsCause() = runTest {
        val error = assertIs<DatasourceError.ResponseFailure>(
            readEmbyResponseError(HttpStatusCode.BadRequest, request, "known-secret") {
                throw IOException("body read failed; known-secret")
            },
        )
        assertEquals(400, error.statusCode)
        assertTrue(error.message.contains("responseBodyReadFailure="))
        assertTrue(error.message.contains("IOException"))
        assertFalse(error.message.contains("known-secret"))
    }

    @Test
    fun bodyReadCancellationPropagatesUnchanged() = runTest {
        val cancellation = CancellationException("cancel diagnostic read")
        assertSame(cancellation, assertFailsWith<CancellationException> {
            readEmbyResponseError(HttpStatusCode.BadRequest, request, null) { throw cancellation }
        })
    }

    @Test
    fun authenticationClassificationDoesNotDependOnReadingErrorBody() = runTest {
        val error = readEmbyResponseError(HttpStatusCode.Unauthorized, request, null) {
            error("Authentication errors must retain their existing handling")
        }
        assertIs<DatasourceError.InvalidSession>(error)
    }

    @Test
    fun emptyBodyRemainsAnExplicitDiagnostic() = runTest {
        val error = readEmbyResponseError(HttpStatusCode.BadRequest, request, null) { "" }
        assertTrue(error.message.endsWith("\nresponseBody="))
    }

    @Test
    fun plainTextHtmlAndEncodedCredentialEchoesAreRedacted() {
        val token = "secret+/=value"
        val text = "<html>invalid session; ${token.encodeURLParameter()}\n" +
            "X-Emby-Token: another-secret\nAuthorization: Bearer bearer-secret\n" +
            "/Progress?api_key=url-secret&ItemId=267876</html>"
        val result = redactEmbyResponseText(text, token)
        for (secret in listOf(token, token.encodeURLParameter(), "another-secret", "bearer-secret", "url-secret")) {
            assertFalse(result.contains(secret))
        }
        assertTrue(result.contains("invalid session"))
        assertTrue(result.contains("ItemId=267876"))
    }

    @Test
    fun malformedJsonStillRedactsQuotedCredentialAssignments() {
        val result = redactEmbyResponseText(
            """{"AccessToken":"stale-token","Authorization":"Bearer stale-header","Message":"Missing MediaSourceId", broken}""",
            null,
        )
        assertFalse(result.contains("stale-token"))
        assertFalse(result.contains("stale-header"))
        assertTrue(result.contains("Missing MediaSourceId"))
    }

    @Test
    fun nestedJsonCredentialsIncludingEscapedNamesAreRedacted() {
        val result = redactEmbyResponseText(
            """{"ResponseStatus":{"Message":"Missing PlaySessionId"},"items":[{"Access\u0054oken":"hidden-token","Password":"hidden-password","Authorization":{"secret":"hidden-header"}}]}""",
            null,
        )
        assertTrue(result.contains("Missing PlaySessionId"))
        listOf("hidden-token", "hidden-password", "hidden-header").forEach { assertFalse(result.contains(it)) }
    }
}
