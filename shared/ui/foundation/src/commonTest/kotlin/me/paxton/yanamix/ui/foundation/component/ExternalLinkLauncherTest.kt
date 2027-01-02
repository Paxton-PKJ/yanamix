package me.paxton.yanamix.ui.foundation.component

import androidx.compose.ui.platform.UriHandler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError

class ExternalLinkLauncherTest {
    @Test
    fun openSanitizedExternalUriOpensValidHttpAndHttpsUrls() {
        val opened = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }

        assertNull(openSanitizedExternalUri(handler, "https://example.com/project", AppDisplayLanguage.English))
        assertNull(openSanitizedExternalUri(handler, "  HTTP://example.com/path  ", AppDisplayLanguage.SimplifiedChinese))
        assertEquals(
            listOf("https://example.com/project", "http://example.com/path"),
            opened,
        )
    }

    @Test
    fun openSanitizedExternalUriRejectsInvalidUrlsWithLocalizedMessageWithoutEchoingUrl() {
        val opened = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }
        val badUrl = "file:///tmp/secret-local-path.txt"

        val zh = assertNotNull(openSanitizedExternalUri(handler, badUrl, AppDisplayLanguage.SimplifiedChinese))
        val en = assertNotNull(openSanitizedExternalUri(handler, badUrl, AppDisplayLanguage.English))

        assertEquals(
            presentOperationalError(OperationalErrorCode.ExternalLinkInvalidUrl, AppDisplayLanguage.SimplifiedChinese),
            zh,
        )
        assertEquals(
            presentOperationalError(OperationalErrorCode.ExternalLinkInvalidUrl, AppDisplayLanguage.English),
            en,
        )
        assertFalse(zh.contains(badUrl))
        assertFalse(en.contains(badUrl))
        assertTrue(opened.isEmpty())
    }

    @Test
    fun openSanitizedExternalUriOmitsRawExceptionMessageWhenHandlerThrows() {
        val rawReason = "ActivityNotFoundException: /usr/bin/xdg-open missing secret-arg"
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                throw IllegalStateException(rawReason)
            }
        }

        val zh = assertNotNull(
            openSanitizedExternalUri(handler, "https://example.com", AppDisplayLanguage.SimplifiedChinese),
        )
        val en = assertNotNull(
            openSanitizedExternalUri(handler, "https://example.com", AppDisplayLanguage.English),
        )

        assertEquals(
            presentOperationalError(OperationalErrorCode.ExternalLinkOpenFailed, AppDisplayLanguage.SimplifiedChinese),
            zh,
        )
        assertEquals(
            presentOperationalError(OperationalErrorCode.ExternalLinkOpenFailed, AppDisplayLanguage.English),
            en,
        )
        assertFalse(zh.contains(rawReason))
        assertFalse(en.contains(rawReason))
        assertFalse(zh.contains("xdg-open"))
        assertFalse(en.contains("xdg-open"))
    }

    @Test
    fun openSanitizedExternalUriRethrowsCancellationException() {
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                throw CancellationException("cancelled")
            }
        }

        assertFailsWith<CancellationException> {
            openSanitizedExternalUri(handler, "https://example.com", AppDisplayLanguage.English)
        }
    }
}
