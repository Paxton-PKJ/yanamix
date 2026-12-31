package me.paxton.yanamix.feature.details

import androidx.compose.ui.platform.UriHandler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.resolve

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
            val error = openExternalUri(handler, url)
            val resource = assertIs<UiText.Resource>(error)
            val expected = UiText.Resource(AppStrings.details_external_links_open_failed, url)
            assertEquals(
                expected.resolve(AppDisplayLanguage.English),
                resource.resolve(AppDisplayLanguage.English),
            )
            assertEquals(
                expected.resolve(AppDisplayLanguage.SimplifiedChinese),
                resource.resolve(AppDisplayLanguage.SimplifiedChinese),
            )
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
    fun openExternalUriReturnsLocalizedErrorWhenUriHandlerThrows() = runTest {
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                throw IllegalStateException("no browser")
            }
        }

        val error = assertNotNull(openExternalUri(handler, "https://www.imdb.com/title/tt1234567/"))
        val resource = assertIs<UiText.Resource>(error)
        val expected = UiText.Resource(AppStrings.details_external_links_open_failed, "no browser")
        assertEquals(
            expected.resolve(AppDisplayLanguage.English),
            resource.resolve(AppDisplayLanguage.English),
        )
    }
}
