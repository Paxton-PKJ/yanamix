package me.paxton.yanamix.datasource.emby

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DownloadCapability
import me.paxton.yanamix.datasource.api.PlaybackCapability
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchQuery

class EmbyDatasourcePlaceholderTest {
    private val datasource = EmbyDatasource(clientProfile = EmbyClientProfile(deviceId = "device-1", version = "test"))
    private val serverId = ServerId("test-server")
    private val mediaRef = MediaRef(serverId = serverId, mediaId = MediaId("test-media"))

    private fun fakeSession() = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = serverId,
        serverUrl = "https://example.test",
        user = DatasourceUser(
            id = UserId("user-1"),
            displayName = "Test User",
        ),
        authState = DatasourceAuthState.Authenticated,
    )

    @Test
    fun capabilitiesDeclareImplementedAuthFeaturesOnly() {
        val caps = datasource.capabilities
        assertTrue(caps.supportsConnectionTest, "should claim connection test support")
        assertTrue(caps.supportsSessionRestore, "should claim session restore support")
        assertTrue(caps.supportsSearch, "should claim search support")
        assertTrue(caps.supportsPlayback == PlaybackCapability.DirectStreamAndTranscoding, "should claim PlaybackInfo support")
        assertTrue(caps.supportsPlaybackReporting, "should claim playback reporting support")
        assertTrue(caps.supportsDownload == DownloadCapability.None, "should not claim download support")
    }

    @Test
    fun identityIsEmby() {
        assertTrue(datasource.identity.id == DatasourceId("emby"))
        assertTrue(datasource.identity.kind == DatasourceKind.MediaServer)
        assertTrue(datasource.identity.displayName == "Emby")
    }

    @Test
    fun restoreSessionWithoutTokenReturnsInvalidSession() {
        val session = fakeSession()
        val result = runSuspend { datasource.restoreSession(session) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(result.error)
    }

    @Test
    fun librariesReturnsUnsupported() {
        val result = runSuspend { datasource.libraries(fakeSession(), LibraryQuery(serverId = serverId)) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(result.error)
    }

    @Test
    fun latestReturnsUnsupported() {
        val result = runSuspend { datasource.latest(fakeSession(), MediaQuery(serverId = serverId)) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(result.error)
    }

    @Test
    fun browseReturnsUnsupported() {
        val result = runSuspend { datasource.browse(fakeSession(), MediaQuery(serverId = serverId)) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(result.error)
    }

    @Test
    fun searchReturnsUnsupported() {
        val result = runSuspend { datasource.search(fakeSession(), SearchQuery(serverId = serverId, keyword = "test")) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(result.error)
    }

    @Test
    fun detailsWithoutTokenReturnsInvalidSession() {
        val result = runSuspend { datasource.details(fakeSession(), mediaRef) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(result.error)
    }

    @Test
    fun setFavoriteWithoutTokenReturnsInvalidSession() {
        val result = runSuspend { datasource.setFavorite(fakeSession(), mediaRef, favorite = true) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(result.error)
    }

    @Test
    fun playbackWithoutTokenReturnsInvalidSession() {
        val result = runSuspend { datasource.playback(fakeSession(), DatasourcePlaybackRequest(mediaRef)) }
        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(result.error)
    }

    @Test
    fun playbackReporterReturnsReporter() {
        assertNotNull(datasource.playbackReporter(fakeSession()))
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
