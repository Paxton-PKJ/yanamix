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
    fun redactsAuthTokenAndPwdInUrlsCredentialPairsAndStructuredExtrasWhilePreservingItemId() {
        val url = "https://host/play?auth_token=sampleA&pwd=sampleB&ItemId=42"
        val redactedUrl = LogRedactor.redactUrl(url)
        assertFalse("sampleA" in redactedUrl, "auth_token leaked in URL: $redactedUrl")
        assertFalse("sampleB" in redactedUrl, "pwd leaked in URL: $redactedUrl")
        assertTrue("auth_token=${LogRedactor.REDACTED}" in redactedUrl, "Expected redacted auth_token: $redactedUrl")
        assertTrue("pwd=${LogRedactor.REDACTED}" in redactedUrl, "Expected redacted pwd: $redactedUrl")
        assertTrue("ItemId=42" in redactedUrl, "ItemId must be preserved: $redactedUrl")

        val pairs = """auth_token=sampleA pwd=sampleB {"auth_token":"sampleC","authToken":"sampleD","pwd":"sampleE","ItemId":"42"}"""
        val redactedPairs = LogRedactor.redact(pairs)
        for (secret in listOf("sampleA", "sampleB", "sampleC", "sampleD", "sampleE")) {
            assertFalse(secret in redactedPairs, "Credential pair secret leaked ($secret): $redactedPairs")
        }
        assertTrue(""""ItemId":"42"""" in redactedPairs, "ItemId must be preserved: $redactedPairs")

        val extras = LogRedactor.redactExtras(
            mapOf(
                "auth_token" to "sampleA",
                "authToken" to "sampleC",
                "pwd" to "sampleB",
                "ItemId" to "42",
            ),
        )!!
        assertEquals(LogRedactor.REDACTED, extras["auth_token"])
        assertEquals(LogRedactor.REDACTED, extras["authToken"])
        assertEquals(LogRedactor.REDACTED, extras["pwd"])
        assertEquals("42", extras["ItemId"])
    }

    @Test
    fun redactThrowableRedactsSharedCauseAndSuppressedInstanceAndPreservesCycleProtection() {
        val shared = RuntimeException("shared failure https://host/play?auth_token=sampleA&pwd=sampleB&ItemId=42")
        val outer = IllegalStateException("outer failure", shared).apply {
            addSuppressed(shared)
        }

        val sanitized = LogRedactor.redactThrowable(outer)
        val sanitizedCause = sanitized.cause
        val sanitizedSuppressed = sanitized.suppressed.single()

        assertSame(sanitizedCause, sanitizedSuppressed)
        for (secret in listOf("sampleA", "sampleB")) {
            assertFalse(secret in sanitizedCause?.message.orEmpty(), "Cause leaked $secret: ${sanitizedCause?.message}")
            assertFalse(secret in sanitizedSuppressed.message.orEmpty(), "Suppressed leaked $secret: ${sanitizedSuppressed.message}")
        }
        assertTrue("ItemId=42" in sanitizedCause?.message.orEmpty())
        assertTrue("ItemId=42" in sanitizedSuppressed.message.orEmpty())

        // Cycle protection: cycleB -> cause cycleA -> suppressed cycleB
        val cycleA = IllegalStateException("cycleA auth_token=cycleSecretA")
        val cycleB = RuntimeException("cycleB pwd=cycleSecretB", cycleA)
        cycleA.addSuppressed(cycleB)

        val sanitizedCycle = LogRedactor.redactThrowable(cycleB)
        assertFalse("cycleSecretB" in sanitizedCycle.message.orEmpty())
        assertFalse("cycleSecretA" in sanitizedCycle.cause?.message.orEmpty())
        val backEdge = sanitizedCycle.cause?.suppressed?.singleOrNull()
        assertFalse("cycleSecretB" in backEdge?.message.orEmpty())
    }

    @Test
    fun maskIdentifierHidesFullUserIdWhileHandlingShortAndNullValues() {
        assertEquals("a1b2***", LogRedactor.maskIdentifier("a1b2c3d4e5f67890"))
        assertEquals("***", LogRedactor.maskIdentifier("u1"))
        assertEquals("null", LogRedactor.maskIdentifier(null))
        assertEquals(LogRedactor.REDACTED, LogRedactor.maskIdentifier("   "))
    }

    @Test
    fun redactsMediaBrowserHeadersInlineTokenKeyAliasesAndContextOperation() {
        val raw = buildString {
            appendLine("X-MediaBrowser-Token: mb-header-secret-1")
            appendLine("X-MediaBrowser-Authorization: MediaBrowser Client=\"Yanamix\", Token=\"mb-auth-secret-2\"")
            appendLine("""MediaBrowser Client="Yanamix", Token="mb-inline-secret-3", DeviceId="dev1"""")
            appendLine("GET https://emby.test/Items?x-mediabrowser-token=mb-query-4&x-mediabrowser-authorization=mb-qauth-5&ItemId=77")
            appendLine("""{"id_token":"id-tok-6","server_secret":"srv-sec-7","private_key":"priv-key-8","session_id":"sess-9","ticket":"tkt-10","credential":"cred-11","credentials":"creds-12","ItemId":"77"}""")
        }

        val redacted = LogRedactor.redact(raw)

        for (secret in listOf(
            "mb-header-secret-1",
            "mb-auth-secret-2",
            "mb-inline-secret-3",
            "mb-query-4",
            "mb-qauth-5",
            "id-tok-6",
            "srv-sec-7",
            "priv-key-8",
            "sess-9",
            "tkt-10",
            "cred-11",
            "creds-12",
        )) {
            assertFalse(secret in redacted, "Secret leaked ($secret): $redacted")
        }
        assertTrue("X-MediaBrowser-Token: ${LogRedactor.REDACTED}" in redacted)
        assertTrue("X-MediaBrowser-Authorization: ${LogRedactor.REDACTED}" in redacted)
        assertTrue("""Token="${LogRedactor.REDACTED}"""" in redacted)
        assertTrue("ItemId=77" in redacted)
        assertTrue(""""ItemId":"77"""" in redacted)

        // Double redaction must be strictly idempotent.
        assertEquals(redacted, LogRedactor.redact(redacted))

        val context = LogContext(
            domain = LogDomain.Server,
            operation = "Play /Users/alice/Movies/ep1.mkv?x-mediabrowser-token=op-tok-13",
            extras = mapOf(
                "x-mediabrowser-token" to "ext-mb-tok",
                "x-mediabrowser-authorization" to "ext-mb-auth",
                "id_token" to "ext-id-tok",
                "server_secret" to "ext-srv-sec",
                "private_key" to "ext-priv-key",
                "session_id" to "ext-sess-id",
                "ticket" to "ext-ticket",
                "credential" to "ext-cred",
                "credentials" to "ext-creds",
                LogContext.EXTRA_PLAYBACK_SESSION_ID to "playback-sess-ok",
            ),
        )
        val redactedCtx = LogRedactor.redactContext(context)!!
        assertFalse("alice" in redactedCtx.operation.orEmpty())
        assertFalse("op-tok-13" in redactedCtx.operation.orEmpty())
        assertTrue("/Users/${LogRedactor.REDACTED}/Movies/ep1.mkv" in redactedCtx.operation.orEmpty())
        for (key in listOf(
            "x-mediabrowser-token",
            "x-mediabrowser-authorization",
            "id_token",
            "server_secret",
            "private_key",
            "session_id",
            "ticket",
            "credential",
            "credentials",
        )) {
            assertEquals(LogRedactor.REDACTED, redactedCtx.extras?.get(key), "Expected $key to be redacted")
        }
        assertEquals("playback-sess-ok", redactedCtx.extras?.get(LogContext.EXTRA_PLAYBACK_SESSION_ID))
    }

    @Test
    fun supportsStrictAllQueryValuesPolicyAndRemainsIdempotentAcrossPoliciesAndHomePaths() {
        val sample = "Opening rtsps://u:p@stream.test:322/live?auth=s1&channel=42#frag " +
            "from C:\\Users\\Alice\\cache C:/Users/Bob/video /home/carol/tmp /Users/dave/Movies " +
            "(Bearer tok-1) [Basic tok-2] Digest tok-3 GET /Users/AuthenticateByName"

        val liveRedacted = LogRedactor.redact(sample, LogRedactor.UrlQueryPolicy.SENSITIVE_ONLY)
        assertTrue("channel=42" in liveRedacted, "Live policy should preserve non-sensitive query param: $liveRedacted")
        assertFalse("s1" in liveRedacted)
        assertEquals(liveRedacted, LogRedactor.redact(liveRedacted, LogRedactor.UrlQueryPolicy.SENSITIVE_ONLY))

        val strictRedacted = LogRedactor.redact(sample, LogRedactor.UrlQueryPolicy.ALL_VALUES)
        assertFalse("channel=42" in strictRedacted)
        assertTrue("channel=${LogRedactor.REDACTED}" in strictRedacted)
        assertTrue("rtsps://${LogRedactor.REDACTED}@stream.test:322/live?auth=${LogRedactor.REDACTED}&channel=${LogRedactor.REDACTED}#frag" in strictRedacted)
        assertTrue("C:\\Users\\${LogRedactor.REDACTED}\\cache" in strictRedacted)
        assertTrue("C:/Users/${LogRedactor.REDACTED}/video" in strictRedacted)
        assertTrue("/home/${LogRedactor.REDACTED}/tmp" in strictRedacted)
        assertTrue("/Users/${LogRedactor.REDACTED}/Movies" in strictRedacted)
        assertTrue("(Bearer ${LogRedactor.REDACTED})" in strictRedacted)
        assertTrue("[Basic ${LogRedactor.REDACTED}]" in strictRedacted)
        assertTrue("Digest ${LogRedactor.REDACTED}" in strictRedacted)
        assertTrue("GET /Users/AuthenticateByName" in strictRedacted)

        // Idempotent when applied twice or after live redaction.
        assertEquals(strictRedacted, LogRedactor.redact(strictRedacted, LogRedactor.UrlQueryPolicy.ALL_VALUES))
        assertEquals(strictRedacted, LogRedactor.redact(liveRedacted, LogRedactor.UrlQueryPolicy.ALL_VALUES))
    }

    @Test
    fun redactsFullUrlQueryValuesContainingRightParenthesisAcrossBothPoliciesIdempotently() {
        val sample = "https://example.invalid/video?password=pass)tail&quality=720"

        val defaultRedacted = LogRedactor.redact(sample)
        assertEquals(
            "https://example.invalid/video?password=${LogRedactor.REDACTED}&quality=720",
            defaultRedacted,
        )
        assertFalse("pass)tail" in defaultRedacted)
        assertFalse("tail" in defaultRedacted)
        assertEquals(defaultRedacted, LogRedactor.redact(defaultRedacted))

        val allValuesRedacted = LogRedactor.redact(sample, LogRedactor.UrlQueryPolicy.ALL_VALUES)
        assertEquals(
            "https://example.invalid/video?password=${LogRedactor.REDACTED}&quality=${LogRedactor.REDACTED}",
            allValuesRedacted,
        )
        assertFalse("pass)tail" in allValuesRedacted)
        assertFalse("tail" in allValuesRedacted)
        assertFalse("720" in allValuesRedacted)
        assertEquals(
            allValuesRedacted,
            LogRedactor.redact(allValuesRedacted, LogRedactor.UrlQueryPolicy.ALL_VALUES),
        )
        assertEquals(
            allValuesRedacted,
            LogRedactor.redact(defaultRedacted, LogRedactor.UrlQueryPolicy.ALL_VALUES),
        )
    }
}
