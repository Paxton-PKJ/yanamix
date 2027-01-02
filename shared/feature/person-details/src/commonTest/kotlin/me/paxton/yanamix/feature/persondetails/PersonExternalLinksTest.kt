package me.paxton.yanamix.feature.persondetails

import androidx.compose.ui.platform.UriHandler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.PersonDetail

class PersonExternalLinksTest {
    private val ref = PersonRef(ServerId("server-1"), PersonId("p-1"), "Bryan Cranston")

    @Test
    fun acceptsValidTrimmedTmdbAndImdbIds() {
        val detail = PersonDetail(
            ref = ref,
            name = "Bryan Cranston",
            externalIds = mapOf(
                ExternalIdSource.TMDB to "  17419  ",
                ExternalIdSource.IMDB to "  nm0186505  ",
            ),
        )

        assertEquals("https://www.themoviedb.org/person/17419", detail.tmdbUrl())
        assertEquals("https://www.imdb.com/name/nm0186505/", detail.imdbUrl())
    }

    @Test
    fun rejectsTraversalQueryInjectionAndMalformedProviderIds() {
        val badTmdbIds = listOf(
            "",
            "   ",
            "17419/../../marker?x=1",
            "17419?redirect=https://evil.example",
            "17419#frag",
            "abc123",
            "nm17419",
            "17419\n123",
        )
        badTmdbIds.forEach { badId ->
            val detail = PersonDetail(
                ref = ref,
                name = "Bryan Cranston",
                externalIds = mapOf(ExternalIdSource.TMDB to badId),
            )
            assertNull(detail.tmdbUrl(), "Expected TMDB ID to be rejected: $badId")
        }

        val badImdbIds = listOf(
            "",
            "   ",
            "nm0186505/../marker",
            "nm0186505?x=1",
            "tt0186505",
            "0186505",
            "NM0186505",
            "nm",
            "nm0186505\n123",
        )
        badImdbIds.forEach { badId ->
            val detail = PersonDetail(
                ref = ref,
                name = "Bryan Cranston",
                externalIds = mapOf(ExternalIdSource.IMDB to badId),
            )
            assertNull(detail.imdbUrl(), "Expected IMDb ID to be rejected: $badId")
        }
    }

    @Test
    fun openUriRejectsNonHttpSchemesAndAllowsValidHttpUrls() {
        val opened = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }

        val rejected = listOf(
            "file:///tmp/yanamix-scheme-marker.txt",
            "custom-scheme:yanamix-marker",
            "javascript:alert(1)",
            "smb://server/share",
            "//evil.example/path",
            "https:///missing-host",
        )
        rejected.forEach { url ->
            val error = assertNotNull(openUri(handler, url, me.paxton.yanamix.domain.settings.AppDisplayLanguage.English))
            assertEquals(
                me.paxton.yanamix.ui.foundation.i18n.presentOperationalError(
                    me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode.ExternalLinkInvalidUrl,
                    me.paxton.yanamix.domain.settings.AppDisplayLanguage.English,
                ),
                error,
            )
            kotlin.test.assertFalse(error.contains(url))
        }
        assertTrue(opened.isEmpty(), "UriHandler.openUri must not be called for rejected URLs: $opened")

        assertNull(openUri(handler, "https://www.themoviedb.org/person/17419"))
        assertNull(openUri(handler, "  HTTP://www.imdb.com/name/nm0186505/  "))
        assertEquals(
            listOf(
                "https://www.themoviedb.org/person/17419",
                "http://www.imdb.com/name/nm0186505/",
            ),
            opened,
        )
    }

    @Test
    fun openUriOmitsRawExceptionMessageWhenHandlerThrows() {
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                throw IllegalStateException("desktop browser launch failed")
            }
        }

        val error = assertNotNull(
            openUri(
                handler,
                "https://www.themoviedb.org/person/17419",
                me.paxton.yanamix.domain.settings.AppDisplayLanguage.SimplifiedChinese,
            ),
        )
        assertEquals(
            me.paxton.yanamix.ui.foundation.i18n.presentOperationalError(
                me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode.ExternalLinkOpenFailed,
                me.paxton.yanamix.domain.settings.AppDisplayLanguage.SimplifiedChinese,
            ),
            error,
        )
        kotlin.test.assertFalse(error.contains("desktop browser launch failed"))
    }
}
