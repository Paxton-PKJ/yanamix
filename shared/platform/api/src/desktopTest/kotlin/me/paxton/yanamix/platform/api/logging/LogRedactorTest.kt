package me.paxton.yanamix.platform.api.logging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LogRedactorTest {

    @Test
    fun redactsUrlUserinfoAndSensitiveSignedQueryParamsWhilePreservingBenignQueryParams() {
        val input = "GET https://alice:hunter2@emby.example.test:8096/Items/42/Images/Primary" +
            "?maxWidth=400&api_key=emby-api-secret&X-Emby-Token=emby-tok-123" +
            "&X-Amz-Signature=amz-sig-999&X-Amz-Credential=AKIAIOSFODNN7EXAMPLE" +
            "&X-Amz-Security-Token=sec-tok-777&X-Goog-Signature=goog-sig-555" +
            "&quality=90&tag=imgtag123"

        val result = LogRedactor.redact(input)

        for (secret in listOf(
            "alice:hunter2",
            "hunter2",
            "emby-api-secret",
            "emby-tok-123",
            "amz-sig-999",
            "AKIAIOSFODNN7EXAMPLE",
            "sec-tok-777",
            "goog-sig-555",
        )) {
            assertFalse(secret in result, "Secret must not remain in output: $secret -> $result")
        }
        assertTrue("https://${LogRedactor.REDACTED}@emby.example.test:8096/Items/42/Images/Primary" in result)
        assertTrue("maxWidth=400" in result)
        assertTrue("quality=90" in result)
        assertTrue("tag=imgtag123" in result)
    }

    @Test
    fun redactsSensitiveHeadersAndAuthSchemeValues() {
        val input = """
            Authorization: Bearer jwt-secret-token-1
            Proxy-Authorization: Basic dXNlcjpwYXNz
            X-Emby-Authorization: Emby Client="Yanamix", Device="PC", Token="emby-auth-tok"
            Cookie: session_id=cookie-secret-1; theme=dark
            Set-Cookie: sid=set-cookie-secret-2; HttpOnly; Path=/
            X-Signature: sig-secret-3
            X-AppId: appid-secret-4
            X-Emby-Token: header-token-5
            Fallback Bearer standalone-bearer Basic standalone-basic Digest standalone-digest
        """.trimIndent()

        val result = LogRedactor.redact(input)

        for (secret in listOf(
            "jwt-secret-token-1",
            "dXNlcjpwYXNz",
            "emby-auth-tok",
            "cookie-secret-1",
            "set-cookie-secret-2",
            "sig-secret-3",
            "appid-secret-4",
            "header-token-5",
            "standalone-bearer",
            "standalone-basic",
            "standalone-digest",
        )) {
            assertFalse(secret in result, "Header/scheme secret leaked ($secret): $result")
        }
        assertTrue("Authorization: ${LogRedactor.REDACTED}" in result)
        assertTrue("Proxy-Authorization: ${LogRedactor.REDACTED}" in result)
        assertTrue("X-Emby-Authorization: ${LogRedactor.REDACTED}" in result)
        assertTrue("Cookie: ${LogRedactor.REDACTED}" in result)
        assertTrue("Set-Cookie: ${LogRedactor.REDACTED}" in result)
        assertTrue("X-Signature: ${LogRedactor.REDACTED}" in result)
        assertTrue("X-AppId: ${LogRedactor.REDACTED}" in result)
        assertTrue("Bearer ${LogRedactor.REDACTED}" in result)
        assertTrue("Basic ${LogRedactor.REDACTED}" in result)
        assertTrue("Digest ${LogRedactor.REDACTED}" in result)
    }

    @Test
    fun redactsCredentialKeyValuePairsAndPreservesNonSensitiveJsonFields() {
        val input = """{"AccessToken":"acc-1","RefreshToken":"ref-2","Password":"pw-3","pw":"pw-4","client_secret":"cs-5","Message":"Missing MediaSourceId"}"""
        val result = LogRedactor.redact(input)

        for (secret in listOf("acc-1", "ref-2", "pw-3", "pw-4", "cs-5")) {
            assertFalse(secret in result, "Credential pair secret leaked ($secret): $result")
        }
        assertTrue(""""Message":"Missing MediaSourceId"""" in result)
    }

    @Test
    fun redactsOsHomeDirectoryPrefixesAcrossWindowsLinuxAndMacosWithoutManglingEmbyUsersUrls() {
        val input = "win=C:\\Users\\Alice\\AppData\\Local\\Yanamix\\logs " +
            "winSlash=C:/Users/张三/Videos/ep1.mkv " +
            "linux=/home/bob/.config/yanamix/cache " +
            "mac=/Users/charlie/Movies/clip.mp4 " +
            "embyUrl=https://emby.example.test/Users/AuthenticateByName " +
            "embyRel=GET /Users/AuthenticateByName"

        val result = LogRedactor.redact(input)

        for (user in listOf("Alice", "张三", "bob", "charlie")) {
            assertFalse(user in result, "OS username leaked ($user): $result")
        }
        assertTrue("C:\\Users\\${LogRedactor.REDACTED}\\AppData\\Local\\Yanamix\\logs" in result)
        assertTrue("C:/Users/${LogRedactor.REDACTED}/Videos/ep1.mkv" in result)
        assertTrue("/home/${LogRedactor.REDACTED}/.config/yanamix/cache" in result)
        assertTrue("/Users/${LogRedactor.REDACTED}/Movies/clip.mp4" in result)
        assertTrue("https://emby.example.test/Users/AuthenticateByName" in result)
        assertTrue("GET /Users/AuthenticateByName" in result)
    }

    @Test
    fun preservesBilingualDiagnosticsAndStructuredContextFields() {
        val message = "获取继续观看成功: serverName=家庭影院, count=12, HTTP 200 (ItemId=267876)"
        assertEquals(message, LogRedactor.redact(message))

        val context = LogContext(
            domain = LogDomain.Library,
            operation = "获取继续观看",
            extras = mapOf(
                LogContext.EXTRA_HTTP_STATUS to "200",
                LogContext.EXTRA_REQUEST_KIND to LogContext.REQUEST_KIND_DANMAKU_SEARCH,
                LogContext.EXTRA_SERVER_NAME to "家庭影院",
                LogContext.EXTRA_REFRESH_ERROR to "GET https://u:p@host.test/x?api_key=k123 failed",
                "token" to "raw-extra-token",
            ),
        )
        val redacted = LogRedactor.redactContext(context)!!
        assertEquals(LogDomain.Library, redacted.domain)
        assertEquals("获取继续观看", redacted.operation)
        assertEquals("200", redacted.extras?.get(LogContext.EXTRA_HTTP_STATUS))
        assertEquals(LogContext.REQUEST_KIND_DANMAKU_SEARCH, redacted.extras?.get(LogContext.EXTRA_REQUEST_KIND))
        assertEquals("家庭影院", redacted.extras?.get(LogContext.EXTRA_SERVER_NAME))
        assertEquals(LogRedactor.REDACTED, redacted.extras?.get("token"))
        val refreshErr = redacted.extras?.get(LogContext.EXTRA_REFRESH_ERROR).orEmpty()
        assertFalse("u:p" in refreshErr)
        assertFalse("k123" in refreshErr)
        assertTrue("host.test/x" in refreshErr)
    }

    @Test
    fun redactThrowableScrubsChainedCausesAndReturnsOriginalWhenUnchanged() {
        val benign = IllegalStateException("plain network timeout")
        assertSame(benign, LogRedactor.redactThrowable(benign))

        val rootCause = RuntimeException("Authorization: Bearer inner-secret-1 at /home/alice/file.mkv")
        val outer = IllegalStateException("Request failed with api_key=outer-secret-2", rootCause)
        val sanitized = LogRedactor.redactThrowable(outer)

        assertFalse("outer-secret-2" in sanitized.message.orEmpty())
        assertFalse("inner-secret-1" in sanitized.cause?.message.orEmpty())
        assertFalse("alice" in sanitized.cause?.message.orEmpty())
        assertTrue(sanitized.toString().contains("IllegalStateException"))
        assertTrue(sanitized.cause.toString().contains("RuntimeException"))
    }

    @Test
    fun maskIdentifierHidesFullUserIdWhileHandlingShortAndNullValues() {
        assertEquals("a1b2***", LogRedactor.maskIdentifier("a1b2c3d4e5f67890"))
        assertEquals("***", LogRedactor.maskIdentifier("u1"))
        assertEquals("null", LogRedactor.maskIdentifier(null))
        assertEquals(LogRedactor.REDACTED, LogRedactor.maskIdentifier("   "))
    }
}
