package me.paxton.yanamix.playback.testing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStartReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.videoplayer.api.MediaPlayer

class PlaybackTestingFixturesTest {
    @Test
    fun datasourcePlaybackBuilderCreatesDirectAndTranscodeSources() {
        val playback = DatasourcePlaybackFixtureBuilder()
            .sources(
                listOf(
                    directPlaybackSourceFixture(requiredHttpHeaders = mapOf("Authorization" to "MediaBrowser Token=fixture")),
                    transcodePlaybackSourceFixture(),
                )
            )
            .build()

        assertEquals(MediaId("media-1"), playback.mediaId)
        assertEquals(2, playback.sources.size)
        assertEquals("direct-1", playback.sources.first().id)
        assertEquals("transcode-1", playback.sources.last().id)
        assertEquals("MediaBrowser Token=fixture", playback.sources.first().requiredHttpHeaders["Authorization"])
    }

    @Test
    fun fakeReporterRecordsAllReportTypes() = runTest {
        val reporter = FakePlaybackReporter()
        val serverId = ServerId("server-1")
        val userId = UserId("user-1")
        val mediaId = MediaId("media-1")

        reporter.reportStart(PlaybackStartReport(serverId, userId, mediaId, 1.seconds))
        reporter.reportProgress(PlaybackProgressReport(serverId, userId, mediaId, 2.seconds))
        reporter.reportStop(PlaybackStopReport(serverId, userId, mediaId, 3.seconds))
        reporter.reportWatchState(WatchStateReport(serverId, userId, mediaId, WatchStatus.Watched))

        assertEquals(1.seconds, reporter.starts.single().position)
        assertEquals(2.seconds, reporter.progresses.single().position)
        assertEquals(3.seconds, reporter.stops.single().position)
        assertEquals(WatchStatus.Watched, reporter.watchStates.single().status)
    }

    @Test
    fun fakeSessionFactoryProducesStableIncrementingIds() {
        val factory = FakePlaybackSessionIdFactory()

        assertEquals("session-1", factory.nextId().value)
        assertEquals("session-2", factory.nextId().value)
    }

    @Test
    fun fakePlayerFactoryExposesCapabilitiesAndCreatesFakePlayer() = runTest {
        val factory = PlaybackTestMediaPlayerFactory(capabilities = fakePlayerCapabilities(supportsExternalSubtitles = false))

        val player = factory.createPlayer()

        assertEquals(false, factory.capabilities.supportsExternalSubtitles)
        assertIs<MediaPlayer>(player)
        assertEquals(1, factory.createdPlayers.size)
        player.release()
    }
}