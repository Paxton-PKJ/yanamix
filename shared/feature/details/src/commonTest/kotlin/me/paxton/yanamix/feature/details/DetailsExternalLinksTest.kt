package me.paxton.yanamix.feature.details

import androidx.compose.ui.platform.UriHandler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError

class DetailsExternalLinksTest {
    @Test
    fun openExternalUriRejectsNonHttpAndMalformedUrlsWithoutInvokingHandler() = runTest {
        val opened = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }
        val rejectedUrls = listOf(
            "file:///tmp/yanamix-scheme-marker.txt",
            "custom-scheme:yanamix-marker",
            "javascript:alert(1)",
            "smb://server/share/video.mkv",
            "//evil.example/path",
            "https:///missing-host",
            "https://example.com/bad url",
            "https://example.com/line\nbreak",
        )

        rejectedUrls.forEach { url ->
            val en = assertNotNull(openExternalUri(handler, url, AppDisplayLanguage.English))
            val zh = assertNotNull(openExternalUri(handler, url, AppDisplayLanguage.SimplifiedChinese))
            assertEquals(
                presentOperationalError(OperationalErrorCode.ExternalLinkInvalidUrl, AppDisplayLanguage.English),
                en,
            )
            assertEquals(
                presentOperationalError(OperationalErrorCode.ExternalLinkInvalidUrl, AppDisplayLanguage.SimplifiedChinese),
                zh,
            )
            assertFalse(en.contains(url))
            assertFalse(zh.contains(url))
        }
        assertTrue(opened.isEmpty(), "UriHandler.openUri must not be called for rejected URLs: $opened")
    }

    @Test
    fun openExternalUriOpensValidHttpAndHttpsUrls() {
        val opened = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }

        assertNull(openExternalUri(handler, "https://www.imdb.com/title/tt1234567/"))
        assertNull(openExternalUri(handler, "  HTTP://thetvdb.com/series/777  "))

        assertEquals(
            listOf(
                "https://www.imdb.com/title/tt1234567/",
                "http://thetvdb.com/series/777",
            ),
            opened,
        )
    }

    @Test
    fun openExternalUriReturnsLocalizedErrorWithoutRawExceptionWhenUriHandlerThrows() = runTest {
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                throw IllegalStateException("no browser installed at /usr/bin/secret")
            }
        }

        val en = assertNotNull(openExternalUri(handler, "https://www.imdb.com/title/tt1234567/", AppDisplayLanguage.English))
        val zh = assertNotNull(openExternalUri(handler, "https://www.imdb.com/title/tt1234567/", AppDisplayLanguage.SimplifiedChinese))
        assertEquals(
            presentOperationalError(OperationalErrorCode.ExternalLinkOpenFailed, AppDisplayLanguage.English),
            en,
        )
        assertEquals(
            presentOperationalError(OperationalErrorCode.ExternalLinkOpenFailed, AppDisplayLanguage.SimplifiedChinese),
            zh,
        )
        assertFalse(en.contains("no browser"))
        assertFalse(zh.contains("no browser"))
    }
}
