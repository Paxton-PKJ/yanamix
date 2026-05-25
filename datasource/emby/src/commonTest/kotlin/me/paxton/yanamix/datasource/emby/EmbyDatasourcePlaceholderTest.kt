package me.paxton.yanamix.datasource.emby

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DownloadCapability
import me.paxton.yanamix.datasource.api.PlaybackCapability
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchQuery

class EmbyDatasourcePlaceholderTest {
    private val datasource = EmbyDatasource()
    private val serverId = ServerId("test-server")
    private val mediaRef = MediaRef(serverId = serverId, mediaId = MediaId("test-media"))

    private fun fakeSession() = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = serverId,
        user = DatasourceUser(
            id = UserId("user-1"),
            displayName = "Test User",
        ),
        authState = DatasourceAuthState.Authenticated,
    )

    @Test
    fun capabilitiesDeclareNoUnimplementedFeatures() {
        val caps = datasource.capabilities
        assertTrue(!caps.supportsConnectionTest, "should not claim connection test support")
        assertTrue(!caps.supportsSessionRestore, "should not claim session restore support")
        assertTrue(!caps.supportsSearch, "should not claim search support")
        assertTrue(caps.supportsPlayback == PlaybackCapability.None, "should not claim playback support")
        assertTrue(!caps.supportsPlaybackReporting, "should not claim playback reporting support")
        assertTrue(caps.supportsDownload == DownloadCapability.None, "should not claim download support")
    }

    @Test
    fun identityIsEmby() {
        assertTrue(datasource.identity.id == DatasourceId("emby"))
        assertTrue(datasource.identity.kind == DatasourceKind.MediaServer)
        assertTrue(datasource.identity.displayName == "Emby")
    }

    @Test
    fun testConnectionReturnsUnsupported() {
        val result = runSuspend { datasource.testConnection(serverId) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    @Test
    fun authenticateReturnsUnsupported() {
        val request = DatasourceAuthRequest(
            serverId = serverId,
            serverUrl = "https://example.invalid",
            username = "user",
            password = "password",
        )
        val result = runSuspend { datasource.authenticate(request) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    @Test
    fun restoreSessionReturnsUnsupported() {
        val session = fakeSession()
        val result = runSuspend { datasource.restoreSession(session) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    @Test
    fun logoutReturnsUnsupported() {
        val session = fakeSession()
        val result = runSuspend { datasource.logout(session) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    @Test
    fun librariesReturnsUnsupported() {
        val result = runSuspend { datasource.libraries(LibraryQuery(serverId = serverId)) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    @Test
    fun latestReturnsUnsupported() {
        val result = runSuspend { datasource.latest(MediaQuery(serverId = serverId)) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    @Test
    fun browseReturnsUnsupported() {
        val result = runSuspend { datasource.browse(MediaQuery(serverId = serverId)) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    @Test
    fun searchReturnsUnsupported() {
        val result = runSuspend { datasource.search(SearchQuery(serverId = serverId, keyword = "test")) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    @Test
    fun detailsReturnsUnsupported() {
        val result = runSuspend { datasource.details(mediaRef) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    @Test
    fun playbackReturnsUnsupported() {
        val result = runSuspend { datasource.playback(mediaRef) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    @Test
    fun playbackReporterReturnsNull() {
        assertNull(datasource.playbackReporter(fakeSession()))
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<T>) {
                    outcome = result
                }
            },
        )
        return outcome!!.getOrThrow()
    }
}
