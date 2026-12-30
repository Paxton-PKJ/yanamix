package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEpisode
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState

@OptIn(ExperimentalTestApi::class)
class PlayerRouteErrorRecoveryTest {
    private val retryLabel = "重试"
    private val exitLabel = playerExitActionText()
    private val unlockLabel = localizedAppText(simplifiedChinese = "解除锁定", english = "Unlock")
    private val creationFallbackLabel = localizedAppText(
        simplifiedChinese = "播放器初始化失败",
        english = "Failed to initialize player",
    )

    @Test
    fun midPlaybackErrorShowsRetryAndExitAndRetryReloadsEpisode() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        assertEquals(1, f.factory.created)
        assertEquals(1, f.useCase.prepareCalls)

        f.player.triggerFatalError(PlayerError.PlaybackFailed("stream dropped", cause = "ECONNRESET"))
        waitForIdle()

        onNodeWithText("stream dropped\nECONNRESET").assertExists()
        onNodeWithText(retryLabel).assertExists()
        onNodeWithText(exitLabel).assertExists()

        onNodeWithText(retryLabel).performClick()
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText("stream dropped\nECONNRESET").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        assertEquals(0, f.exitCount, "重试不得退出播放器")
        assertEquals(1, f.factory.created, "已有实例时重试应复用同一播放器实例")
        assertEquals(2, f.useCase.prepareCalls, "重试应重新 prepare + load")
    }

    @Test
    fun midPlaybackErrorExitButtonCallsOnExitWithoutRetrying() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        f.player.triggerFatalError(PlayerError.PlaybackFailed("network lost"))
        waitForIdle()

        onNodeWithText(exitLabel).assertExists().performClick()
        waitForIdle()

        assertEquals(1, f.exitCount)
        assertEquals(1, f.useCase.prepareCalls)
    }

    @Test
    fun playerCreationExceptionShowsRecoveryScreenAndRetryRecreatesPlayer() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.factory.creationFailure = IllegalStateException("native backend init failed")
        setContent { f.Content() }
        waitForIdle()

        onNodeWithText(playerLoadingMessage()).assertDoesNotExist()
        onNodeWithText("native backend init failed").assertExists()
        onNodeWithText(retryLabel).assertExists()
        onNodeWithText(exitLabel).assertExists()
        assertEquals(1, f.factory.created)
        assertEquals(0, f.useCase.prepareCalls)

        f.factory.creationFailure = null
        onNodeWithText(retryLabel).performClick()
        waitUntil { f.factory.player?.state?.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText("native backend init failed").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        assertEquals(0, f.exitCount)
        assertEquals(2, f.factory.created, "无实例时重试应重新调用 createPlayer()")
        assertEquals(1, f.useCase.prepareCalls)
    }

    @Test
    fun playerCreationExceptionWithBlankMessageUsesReadableFallbackAndAllowsExit() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.factory.creationFailure = IllegalStateException("   ")
        setContent { f.Content() }
        waitForIdle()

        onNodeWithText(creationFallbackLabel).assertExists()
        onNodeWithText(retryLabel).assertExists()
        onNodeWithText(exitLabel).assertExists().performClick()
        waitForIdle()

        assertEquals(1, f.exitCount)
    }

    @Test
    fun playerCreationCancellationIsNotSwallowedIntoErrorState() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.factory.creationFailure = CancellationException("route cancelled")
        setContent { f.Content() }
        waitForIdle()

        onNodeWithText("route cancelled").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        onNodeWithText(creationFallbackLabel).assertDoesNotExist()
    }

    @Test
    fun midPlaybackErrorWhileLockedKeepsSurfaceMountedAndRevealsRecoveryOnUnlock() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = true)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        assertEquals(1, f.player.bindCount)
        assertEquals(0, f.player.unbindCount)

        f.player.triggerFatalError(PlayerError.PlaybackFailed("mid-stream failure"))
        waitForIdle()

        onNodeWithContentDescription(unlockLabel).assertExists()
        onNodeWithText("mid-stream failure").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        onNodeWithText(exitLabel).assertDoesNotExist()
        assertEquals(1, f.player.bindCount, "锁态中途错误不得重绑 surface")
        assertEquals(0, f.player.unbindCount, "锁态中途错误不得卸载 surface")

        onNodeWithContentDescription(unlockLabel).performClick()
        waitForIdle()

        assertFalse(f.lockState.isLocked)
        onNodeWithText("mid-stream failure").assertExists()
        onNodeWithText(retryLabel).assertExists()
        onNodeWithText(exitLabel).assertExists()

        onNodeWithText(retryLabel).performClick()
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText("mid-stream failure").assertDoesNotExist()
        assertEquals(2, f.useCase.prepareCalls)
    }

    @Test
    fun episodeSwitchAfterMidPlaybackErrorClearsStaleErrorAndLoadsNewEpisode() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        f.player.triggerFatalError(PlayerError.PlaybackFailed("ep1 broken"))
        waitForIdle()
        onNodeWithText("ep1 broken").assertExists()
        onNodeWithText(retryLabel).assertExists()

        f.currentRef = ref("ep2")
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText("ep1 broken").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        assertEquals(2, f.useCase.prepareCalls)
        assertEquals(1, f.factory.created)
    }

    // ---------------------------------------------------------------- Fixtures

    private fun ref(id: String): MediaRef = MediaRef(ServerId("srv"), MediaId(id))

    private val seriesEpisodes = listOf(
        PlayerEpisode("ep1", "第一集"),
        PlayerEpisode("ep2", "第二集"),
    )

    private fun seriesMedias(): Map<MediaRef, PlayerMedia> = mapOf(
        ref("ep1") to episodeMedia("ep1"),
        ref("ep2") to episodeMedia("ep2"),
    )

    private fun episodeMedia(id: String): PlayerMedia = PlayerMedia(
        id = id,
        title = "剧集 $id",
        duration = 30.seconds,
        sources = listOf(PlayerMediaSource("src-$id", "fake://$id")),
        tracks = PlayerTracks(video = listOf(PlayerVideoTrack("v1", "h264", width = 640, height = 360))),
        episodeContext = PlayerEpisodeContext(
            episodes = seriesEpisodes,
            currentIndex = seriesEpisodes.indexOfFirst { it.id == id },
            seriesTitle = "测试剧",
        ),
    )

    private class ErrorRecoveryFixture(
        mediaByRef: Map<MediaRef, PlayerMedia>,
        startRef: MediaRef,
        locked: Boolean,
    ) {
        val lockState = PlayerPageLockState().also { if (locked) it.lock() }
        val useCase = FakePlaybackUseCase(mediaByRef)
        val factory = FalliblePlayerFactory()
        var currentRef by mutableStateOf(startRef)
        var exitCount = 0

        val player: ComposeCanvasFakePlayer get() = factory.player!!

        @Composable
        fun Content() {
            PlayerRoute(
                mediaRef = currentRef,
                resume = true,
                playbackUseCase = useCase,
                playerFactory = factory,
                trackSelectionRepository = NoopTrackSelectionRepository,
                danmakuUseCase = NoopDanmakuUseCase,
                danmakuSettingsRepository = NoopDanmakuSettingsRepository,
                danmakuFontStore = NoopDanmakuFontStore,
                playerInteractionSettingsRepository = NoopInteractionSettingsRepository,
                onExit = { exitCount++ },
                pageLock = lockState,
                onPlayEpisode = { target -> currentRef = target },
                videoSurface = { _, _ -> },
            )
        }
    }

    private class FalliblePlayerFactory : MediaPlayerFactory {
        var created = 0
        var creationFailure: Throwable? = null
        var player: ComposeCanvasFakePlayer? = null

        override val capabilities = PlayerCapabilities()

        override suspend fun createPlayer(): MediaPlayer {
            created++
            creationFailure?.let { throw it }
            val instance = ComposeCanvasFakePlayer()
            player = instance
            return instance
        }
    }

    private class ComposeCanvasFakePlayer(
        private val delegate: FakeMediaPlayer = FakeMediaPlayer(),
    ) : MediaPlayer by delegate {
        override val capabilities = PlayerCapabilities(
            supportsSurfaceBinding = true,
            surfaceCapabilities = PlayerSurfaceCapabilities(
                supportedHosts = setOf(PlayerSurfaceHost.DesktopComposeCanvas),
                renderPaths = setOf(PlayerRenderPath.ComposeCanvas),
            ),
        )

        var bindCount = 0
        var unbindCount = 0

        override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> {
            bindCount++
            return delegate.bindSurface(request)
        }

        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> {
            unbindCount++
            return delegate.unbindSurface(handle)
        }

        fun triggerFatalError(error: PlayerError) = delegate.triggerFatalError(error)
    }

    private class FakePlaybackUseCase(
        private val mediaByRef: Map<MediaRef, PlayerMedia>,
    ) : PlaybackUseCase {
        var prepareCalls = 0

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> {
            prepareCalls++
            val media = mediaByRef[request.ref]
                ?: return DomainResult.Failure(
                    PlaybackError.ResolverFailure("no media for ${request.ref.mediaId.value}"),
                )
            return DomainResult.Success(
                PreparedPlayback(
                    media = media,
                    session = PlaybackSessionRef(PlaybackSessionId("session-${request.ref.mediaId.value}-$prepareCalls")),
                ),
            )
        }

        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> =
            mediaByRef[ref]?.let { DomainResult.Success(it) }
                ?: DomainResult.Failure(PlaybackError.ResolverFailure("no media for ${ref.mediaId.value}"))

        override suspend fun reportStarted(session: PlaybackSessionRef, position: kotlin.time.Duration) =
            DomainResult.Success(Unit)

        override suspend fun reportProgress(
            session: PlaybackSessionRef,
            position: kotlin.time.Duration,
            reason: PlaybackProgressReason,
            isPaused: Boolean,
        ) = DomainResult.Success(Unit)

        override suspend fun reportCompleted(session: PlaybackSessionRef, position: kotlin.time.Duration) =
            DomainResult.Success(Unit)

        override suspend fun reportStopped(session: PlaybackSessionRef, position: kotlin.time.Duration) =
            DomainResult.Success(Unit)

        override suspend fun close(session: PlaybackSessionRef) = DomainResult.Success(Unit)
    }

    private object NoopTrackSelectionRepository : TrackSelectionRepository {
        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(null)

        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> =
            DomainResult.Success(Unit)

        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flowOf(null)
    }

    private object NoopDanmakuUseCase : DanmakuUseCase {
        override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome> =
            DomainResult.Success(DanmakuResolveOutcome.Empty)

        override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome> =
            DomainResult.Success(DanmakuResolveOutcome.Empty)

        override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> =
            DomainResult.Success(emptyList())

        override suspend fun countDanmaku(providerId: String, episodeId: String): DomainResult<Int> =
            DomainResult.Success(0)
    }

    private object NoopDanmakuSettingsRepository : DanmakuSettingsRepository by
        me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository(initialConfig = DanmakuConfig(enabled = false)) {
        private val disabledConfig = DanmakuConfig(enabled = false)

        override suspend fun getConfig(): DanmakuConfig = disabledConfig

        override suspend fun setConfig(config: DanmakuConfig) = Unit

        override fun observeConfig(): Flow<DanmakuConfig> = flowOf(disabledConfig)

        override suspend fun getSources(): List<DanmakuSourceEntry> = emptyList()

        override suspend fun setSources(sources: List<DanmakuSourceEntry>) = Unit

        override fun observeSources(): Flow<List<DanmakuSourceEntry>> = flowOf(emptyList())

        override suspend fun isProviderEnabled(providerId: String): Boolean = true

        override suspend fun getBlocklist(): List<BlocklistEntry> = emptyList()

        override suspend fun setBlocklist(blocklist: List<BlocklistEntry>) = Unit

        override fun observeBlocklist(): Flow<List<BlocklistEntry>> = flowOf(emptyList())

        override suspend fun getFonts(): List<DanmakuFontEntry> = emptyList()

        override suspend fun setFonts(fonts: List<DanmakuFontEntry>) = Unit

        override fun observeFonts(): Flow<List<DanmakuFontEntry>> = flowOf(emptyList())

        override suspend fun getBinding(serverId: String, mediaId: String): String? = null

        override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) = Unit
    }

    private object NoopDanmakuFontStore : DanmakuFontStore {
        override suspend fun saveFont(fileName: String, bytes: ByteArray) = Unit

        override suspend fun deleteFont(fileName: String) = Unit

        override fun fontFile(fileName: String): FileRef = FileRef(fileName)
    }

    private object NoopInteractionSettingsRepository : PlayerInteractionSettingsRepository {
        override suspend fun getConfig(): PlayerInteractionConfig = PlayerInteractionConfig()

        override suspend fun setConfig(config: PlayerInteractionConfig) = Unit

        override fun observeConfig(): Flow<PlayerInteractionConfig> = flowOf(PlayerInteractionConfig())
    }
}
