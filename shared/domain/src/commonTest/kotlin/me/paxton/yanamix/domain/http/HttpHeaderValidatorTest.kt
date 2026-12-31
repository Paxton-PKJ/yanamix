package me.paxton.yanamix.domain.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HttpHeaderValidatorTest {
    @Test
    fun acceptsValidStandardAndCustomRfc9110Headers() {
        val headers = mapOf(
            "Authorization" to "MediaBrowser Token=\"abc123\", Client=\"Yanamix\"",
            "X-Emby-Token" to "token_value-1.2~3",
            "X-Custom!#$%&'*+-.^_`|~Name" to "value\twith tabs and spaces",
            "X-Empty" to "",
        )

        val result = validateHttpHeaders(headers)

        val valid = assertIs<HttpHeaderValidationResult.Valid>(result)
        assertEquals(headers, valid.headers)
    }

    @Test
    fun rejectsEmptyAndInvalidHeaderNames() {
        val invalidNames = listOf(
            "",
            "Bad:Name",
            "Bad Name",
            "Bad\tName",
            "Bad\rName",
            "Bad\nName",
            "Bad\u0000Name",
            "Bad(Name)",
            "Bad,Name",
            "Bad/Name",
            "Bad\u007FName",
            "Bad\u0080Name",
        )

        for (name in invalidNames) {
            assertFalse(isValidHttpHeaderName(name), "Expected name to be rejected: ${name.encodeToByteArray().contentToString()}")
            val secret = "secret-header-value"
            val result = validateHttpHeaders(mapOf(name to secret))
            val invalid = assertIs<HttpHeaderValidationResult.Invalid>(result)
            if (name.isEmpty()) {
                assertIs<HttpHeaderValidationFailure.EmptyName>(invalid.failure)
            } else {
                assertIs<HttpHeaderValidationFailure.InvalidName>(invalid.failure)
            }
            assertFalse(invalid.failure.safeReason.contains(secret))
            assertFalse(invalid.failure.safeReason.contains('\r'))
            assertFalse(invalid.failure.safeReason.contains('\n'))
            assertFalse(invalid.failure.safeReason.contains('\u0000'))
        }
    }

    @Test
    fun rejectsControlAndNonAsciiBytesInHeaderValuesWithoutLeakingSecretValues() {
        val secret = "super-secret-emby-token-987654"
        val invalidValues = listOf(
            "$secret\r\nX-Injected: marker",
            "$secret\rX-Injected: marker",
            "$secret\nX-Injected: marker",
            "$secret\u0000after",
            "$secret\u0001control",
            "$secret\u0008backspace",
            "$secret\u000Bvtab",
            "$secret\u000Cff",
            "$secret\u001Fus",
            "$secret\u007Fdel",
            "$secret\u0080nonascii",
        )

        for (value in invalidValues) {
            assertFalse(isValidHttpHeaderValue(value))
            val result = validateHttpHeaders(mapOf("X-Emby-Token" to value))
            val invalid = assertIs<HttpHeaderValidationResult.Invalid>(result)
            val failure = assertIs<HttpHeaderValidationFailure.InvalidValue>(invalid.failure)
            assertEquals("X-Emby-Token", failure.headerName)
            assertFalse(failure.safeReason.contains(secret), "Raw header value must never appear in error message")
            assertFalse(failure.safeReason.contains("X-Injected"))
        }
    }

    @Test
    fun desktopLibmpvModeRejectsCommasExceptExactUserAgentAndReferer() {
        val allowed = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64), Yanamix/1.0",
            "Referer" to "https://example.test/watch?tags=a,b",
            "X-Emby-Token" to "clean-token",
        )
        val allowedResult = validateHttpHeaders(allowed, rejectCommasExceptUserAgentAndReferer = true)
        assertEquals(allowed, assertIs<HttpHeaderValidationResult.Valid>(allowedResult).headers)

        val secret = "Bearer secret-token-xyz"
        val rejectedHeaders = listOf(
            "X-Comma" to "a,X-Comma-Injected: marker",
            "Authorization" to "$secret, Client=\"Yanamix\"",
            // MediaMP 0.5.1 removes exact-case "User-Agent" and "Referer" only; lowercase goes to http-header-fields.
            "user-agent" to "Agent,X-Injected: 1",
            "referer" to "https://example.test/a,X-Injected: 1",
        )
        for ((name, value) in rejectedHeaders) {
            val result = validateHttpHeaders(
                headers = mapOf(name to value),
                rejectCommasExceptUserAgentAndReferer = true,
            )
            val invalid = assertIs<HttpHeaderValidationResult.Invalid>(result)
            val failure = assertIs<HttpHeaderValidationFailure.DisallowedCommaInValue>(invalid.failure)
            assertEquals(name, failure.headerName)
            assertFalse(failure.safeReason.contains(secret))
            assertFalse(failure.safeReason.contains("X-Comma-Injected"))
        }
    }

    @Test
    fun validResultReturnsDefensiveCopy() {
        val mutable = mutableMapOf("X-Test" to "initial")
        val valid = assertIs<HttpHeaderValidationResult.Valid>(validateHttpHeaders(mutable))
        mutable["X-Test"] = "mutated\r\nX-Injected: 1"
        assertEquals("initial", valid.headers["X-Test"])
        assertTrue(isValidHttpHeaderValue(valid.headers.getValue("X-Test")))
    }
}
