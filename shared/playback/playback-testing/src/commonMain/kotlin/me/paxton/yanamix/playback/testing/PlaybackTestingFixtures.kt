package me.paxton.yanamix.playback.testing

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.datasource.api.DatasourceAudioTrack
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceSubtitleTrack
import me.paxton.yanamix.datasource.api.DatasourceVideoTrack
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStartReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer

class DatasourcePlaybackFixtureBuilder {
    var serverId: ServerId = ServerId("server-1")
    var mediaId: MediaId = MediaId("media-1")
    var duration: Duration? = 120.minutes
    var playSessionId: String? = "play-session-1"

    private val sources = mutableListOf(directPlaybackSourceFixture())

    fun sources(value: List<DatasourcePlaybackSource>): DatasourcePlaybackFixtureBuilder = apply {
        sources.clear()
        sources += value
    }

    fun addSource(source: DatasourcePlaybackSource): DatasourcePlaybackFixtureBuilder = apply {
        sources += source
    }

    fun build(): DatasourcePlayback = DatasourcePlayback(
        serverId = serverId,
        mediaId = mediaId,
        sources = sources.toList(),
        duration = duration,
        playSessionId = playSessionId,
    )
}

fun datasourcePlaybackFixture(
    sources: List<DatasourcePlaybackSource> = listOf(directPlaybackSourceFixture()),
    serverId: ServerId = ServerId("server-1"),
    mediaId: MediaId = MediaId("media-1"),
    duration: Duration? = 120.minutes,
    playSessionId: String? = "play-session-1",
): DatasourcePlayback = DatasourcePlayback(
    serverId = serverId,
    mediaId = mediaId,
    sources = sources,
    duration = duration,
    playSessionId = playSessionId,
)

fun directPlaybackSourceFixture(
    id: String = "direct-1",
    uri: String = "https://media.example.invalid/direct.mp4",
    container: String? = "mp4",
    mediaSourceId: String? = "media-source-direct",
    requiredHttpHeaders: Map<String, String> = emptyMap(),
    videoTracks: List<DatasourceVideoTrack> = listOf(
        DatasourceVideoTrack("video-1", "h264", "und", width = 1920, height = 1080),
    ),
    audioTracks: List<DatasourceAudioTrack> = listOf(
        DatasourceAudioTrack("audio-1", "aac", "jpn", "Japanese"),
        DatasourceAudioTrack("audio-2", "aac", "eng", "English"),
    ),
    subtitleTracks: List<DatasourceSubtitleTrack> = listOf(
        DatasourceSubtitleTrack("subtitle-1", "srt", "zho", "Chinese", external = false),
    ),
): DatasourcePlaybackSource = DatasourcePlaybackSource(
    id = id,
    uri = uri,
    delivery = PlaybackDelivery.Direct,
    container = container,
    mediaSourceId = mediaSourceId,
    requiredHttpHeaders = requiredHttpHeaders,
    videoTracks = videoTracks,
    audioTracks = audioTracks,
    subtitleTracks = subtitleTracks,
)

fun transcodePlaybackSourceFixture(
    id: String = "transcode-1",
    uri: String = "https://media.example.invalid/transcode.m3u8",
    container: String? = "m3u8",
    mediaSourceId: String? = "media-source-transcode",
    videoTracks: List<DatasourceVideoTrack> = listOf(
        DatasourceVideoTrack("video-transcode", "h264", width = 1280, height = 720),
    ),
    audioTracks: List<DatasourceAudioTrack> = listOf(
        DatasourceAudioTrack("audio-transcode-1", "aac", "eng", "English"),
        DatasourceAudioTrack("audio-transcode-2", "aac", "jpn", "Japanese"),
    ),
    subtitleTracks: List<DatasourceSubtitleTrack> = listOf(
        DatasourceSubtitleTrack("subtitle-transcode", "webvtt", "eng", "English"),
    ),
): DatasourcePlaybackSource = DatasourcePlaybackSource(
    id = id,
    uri = uri,
    delivery = PlaybackDelivery.Transcoded,
    container = container,
    mediaSourceId = mediaSourceId,
    videoTracks = videoTracks,
    audioTracks = audioTracks,
    subtitleTracks = subtitleTracks,
)

class FakePlaybackReporter(
    var startResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
    var progressResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
    var stopResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
    var watchStateResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
) : DatasourcePlaybackReporter {
    val starts = mutableListOf<PlaybackStartReport>()
    val progresses = mutableListOf<PlaybackProgressReport>()
    val stops = mutableListOf<PlaybackStopReport>()
    val watchStates = mutableListOf<WatchStateReport>()

    override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
        starts += report
        return startResult
    }

    override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> {
        progresses += report
        return progressResult
    }

    override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> {
        stops += report
        return stopResult
    }

    override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> {
        watchStates += report
        return watchStateResult
    }
}

fun fakePlayerCapabilities(
    supportsSeek: Boolean = true,
    supportsMultipleAudioTracks: Boolean = true,
    supportsMultipleSubtitleTracks: Boolean = true,
    supportsExternalSubtitles: Boolean = true,
    supportsVideoTrackSelection: Boolean = true,
    supportsSourceSelection: Boolean = true,
    supportsPlaybackSpeedChange: Boolean = true,
    supportsSurfaceBinding: Boolean = true,
): PlayerCapabilities = PlayerCapabilities(
    supportsSeek = supportsSeek,
    supportsMultipleAudioTracks = supportsMultipleAudioTracks,
    supportsMultipleSubtitleTracks = supportsMultipleSubtitleTracks,
    supportsExternalSubtitles = supportsExternalSubtitles,
    supportsVideoTrackSelection = supportsVideoTrackSelection,
    supportsSourceSelection = supportsSourceSelection,
    supportsPlaybackSpeedChange = supportsPlaybackSpeedChange,
    supportsSurfaceBinding = supportsSurfaceBinding,
)

class FakePlaybackSessionIdFactory(
    private val prefix: String = "session",
) {
    private var nextNumber = 0

    fun nextId(): PlaybackSessionId {
        nextNumber += 1
        return PlaybackSessionId("$prefix-$nextNumber")
    }
}

class PlaybackTestMediaPlayerFactory(
    override val capabilities: PlayerCapabilities = fakePlayerCapabilities(),
    private val duration: Duration = 10.minutes,
) : MediaPlayerFactory {
    val createdPlayers = mutableListOf<FakeMediaPlayer>()

    override suspend fun createPlayer(): MediaPlayer {
        val player = FakeMediaPlayer(duration)
        createdPlayers += player
        return player
    }
}