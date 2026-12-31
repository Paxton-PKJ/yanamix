package me.paxton.yanamix.domain.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExternalUrlSanitizerTest {
    @Test
    fun acceptsValidHttpAndHttpsUrlsAndNormalizesSchemeAndWhitespace() {
        assertEquals(
            "https://www.imdb.com/title/tt1234567/",
            sanitizeExternalHttpUrl("https://www.imdb.com/title/tt1234567/"),
        )
        assertEquals(
            "http://example.com/path?tab=episode&id=3000001#top",
            sanitizeExternalHttpUrl("http://example.com/path?tab=episode&id=3000001#top"),
        )
        assertEquals(
            "https://www.themoviedb.org/movie/12345",
            sanitizeExternalHttpUrl("  HTTPS://www.themoviedb.org/movie/12345  "),
        )
        assertEquals(
            "http://example.com:8080/watch",
            sanitizeExternalHttpUrl("\tHTTP://example.com:8080/watch\t"),
        )
        assertEquals(
            "http://[::1]:8080/path",
            sanitizeExternalHttpUrl("http://[::1]:8080/path"),
        )
    }

    @Test
    fun rejectsNonHttpSchemesAndMalformedUrls() {
        val rejected = listOf(
            "",
            "   ",
            "file:///tmp/yanamix-scheme-marker.txt",
            "custom-scheme:yanamix-marker",
            "custom-scheme://yanamix-marker",
            "javascript:alert(1)",
            "JAVASCRIPT:alert(1)",
            "smb://fileserver/share/movie.mkv",
            "ftp://example.com/file",
            "data:text/html,<h1>hi</h1>",
            "//evil.example/path",
            "https:///path",
            "http://",
            "https://",
            "https://:8080/path",
            "https://example.com:abc/path",
            "https://example.com:99999/path",
            "https://example.com:/path",
            "https://user@/path",
            "https://evil.example\\@trusted.example/path",
            "https://example.com/a b",
            "https://example.com/a\nb",
            "https://example.com/a\rb",
            "https://example.com/path\r\n",
            "https://example.com/\u0000bad",
            "https://example.com/<script>",
            "http:example.com/path",
            "https://..example.com/path",
        )
        rejected.forEach { raw ->
            assertNull(sanitizeExternalHttpUrl(raw), "Expected URL to be rejected: $raw")
        }
    }
}
