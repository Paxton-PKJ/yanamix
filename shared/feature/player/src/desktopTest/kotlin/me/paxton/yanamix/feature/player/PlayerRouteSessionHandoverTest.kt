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
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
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
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEpisode
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
import me.paxton.yanamix.ui.foundation.i18n.presentPlayerErrorCode
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerErrorCode
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshotSupport
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/**
 * 真实 `PlayerRoute` + `PlayerPlaybackEventQueue` + `PlayerPlaybackEventBridge` 跨会话快照交接与
 * `sessionEpoch` 绑定校验回归测试：
 * - 消费者在 `Playing` 之前及之后暂停，分别执行切集与退出；
 * - 验证正确会话的最终有效位置与用户选轨恰好交接一次；
 * - 验证错误代际快照不生效（不以旧集 A 的位置、已播标记或选轨关闭新集 B）；
 * - 验证新集不会被旧终态激活或触发自动续播导航。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerRouteSessionHandoverTest {

    @Test
    fun consumerPausedBeforePlayingHandsOffFinalPositionAndTracksOnceOnEpisodeSwitchAndIsolatesNewEpisode() =
        runComposeUiTest {
            val fixture = HandoverFixture(seriesMedias(), startRef = ref("ep1"))
            // 在首个 Playing 到达前就挂起事件采集器（SurfaceChanged 之后暂停，确保 autoplay 可启动但 Playing 尚未消费）。
            val pauseGate = CompletableDeferred<Unit>()
            fixture.player.pauseBeforePlaying = pauseGate

            setContent { fixture.Content() }
            waitUntil(timeoutMillis = 5_000) { fixture.player.loadCount == 1 }
            waitUntil(timeoutMillis = 5_000) { fixture.player.consumerPausedOnGate }

            // 采集器一直暂停在 Playing 之前：播放器侧推进 ep1 到 Playing、位置 75s、用户选轨并自然完成。
            fixture.player.emitSessionEvent(PlayerEvent.PositionChanged(PlayerPosition(75.seconds, 120.seconds)))
            fixture.player.emitSessionEvent(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "2", subtitleTrackId = "6"),
                    origin = TrackChangeOrigin.User,
                ),
            )
            fixture.player.emitSessionEvent(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Completed))
            fixture.player.emitSessionEvent(PlayerEvent.PlaybackCompleted())

            // 切到 ep2：旧队列按精确绑定的 ep1 sessionEpoch 吸收快照，恰好交接一次最终位置与选轨。
            fixture.currentRef = ref("ep2")
            waitUntil(timeoutMillis = 5_000) { fixture.player.loadCount == 2 }
            waitForIdle()

            assertEquals(
                listOf(
                    "session-ep1:progress:75s:Checkpoint:paused=false",
                    "session-ep1:stopped:75s",
                ),
                fixture.useCase.callsFor("session-ep1"),
                "消费者在 Playing 之前暂停时，切集必须经匹配代际快照先记录本地进度再恰好上报一次 ep1 最终位置 75s",
            )
            assertEquals(
                listOf(ref("ep1") to UserTrackSelection(audioTrackId = "2", subtitleTrackId = "6")),
                fixture.trackRepo.writes,
                "ep1 未及消费的用户选轨必须恰好持久化一次",
            )

            // 恢复消费者：ep1 积压的终态不得激活 ep2 或触发自动续播导航；ep2 按自身新代际正常起播。
            pauseGate.complete(Unit)
            waitUntil(timeoutMillis = 5_000) {
                fixture.useCase.callsFor("session-ep2").contains("session-ep2:start:0s")
            }
            waitForIdle()

            assertTrue(fixture.autoNextNavigated.isEmpty(), "ep1 的旧 PlaybackCompleted 不得触发 ep2 自动续播导航")
            assertEquals(
                listOf("session-ep2:start:0s"),
                fixture.useCase.callsFor("session-ep2"),
                "ep2 不得被 ep1 的位置或终态污染",
            )
            assertEquals(1, fixture.trackRepo.writes.size, "恢复消费后不得重复写入选轨或写入 ep2")
        }

    @Test
    fun consumerPausedAfterPlayingHandsOffFinalPositionAndTracksOnceOnEpisodeSwitchAndIsolatesNewEpisode() =
        runComposeUiTest {
            val fixture = HandoverFixture(seriesMedias(), startRef = ref("ep1"))
            setContent { fixture.Content() }
            waitUntil(timeoutMillis = 5_000) {
                fixture.useCase.callsFor("session-ep1").contains("session-ep1:start:0s")
            }

            // ep1 已正常进入 Playing 并完成 start 上报后，再暂停消费者。
            val pauseGate = CompletableDeferred<Unit>()
            fixture.player.pauseNextEvents(pauseGate)
            fixture.player.emitSessionEvent(PlayerEvent.PositionChanged(PlayerPosition(88.seconds, 120.seconds)))
            waitUntil(timeoutMillis = 5_000) { fixture.player.consumerPausedOnGate }

            fixture.player.emitSessionEvent(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "3", subtitleTrackId = "7"),
                    origin = TrackChangeOrigin.User,
                ),
            )
            fixture.player.emitSessionEvent(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Completed))
            fixture.player.emitSessionEvent(PlayerEvent.PlaybackCompleted())

            // 切集到 ep2。
            fixture.currentRef = ref("ep2")
            waitUntil(timeoutMillis = 5_000) { fixture.player.loadCount == 2 }
            waitForIdle()

            assertEquals(
                1,
                fixture.useCase.callsFor("session-ep1").count { it == "session-ep1:stopped:88s" },
                "消费者在 Playing 之后暂停时，ep1 最终位置 88s 必须恰好交接一次",
            )
            assertEquals(
                listOf(ref("ep1") to UserTrackSelection(audioTrackId = "3", subtitleTrackId = "7")),
                fixture.trackRepo.writes,
                "ep1 用户选轨必须恰好持久化一次",
            )

            // 恢复消费者：验证 ep2 不受 ep1 旧终态影响且无错误导航。
            pauseGate.complete(Unit)
            waitUntil(timeoutMillis = 5_000) {
                fixture.useCase.callsFor("session-ep2").contains("session-ep2:start:0s")
            }
            waitForIdle()

            assertTrue(fixture.autoNextNavigated.isEmpty(), "旧集终态不得触发新集自动续播")
            assertEquals(
                listOf("session-ep2:start:0s"),
                fixture.useCase.callsFor("session-ep2"),
            )
            assertEquals(1, fixture.trackRepo.writes.size)
        }

    @Test
    fun consumerPausedBeforeAndAfterPlayingHandsOffFinalPositionAndTracksOnceOnRouteExit() = runComposeUiTest {
        // 场景 A：消费者在 Playing 之前暂停，随后直接退出 PlayerRoute。
        val beforeFixture = HandoverFixture(seriesMedias(), startRef = ref("ep1"))
        val beforePauseGate = CompletableDeferred<Unit>()
        beforeFixture.player.pauseBeforePlaying = beforePauseGate

        setContent {
            if (beforeFixture.mounted) {
                beforeFixture.Content()
            }
        }
        waitUntil(timeoutMillis = 5_000) { beforeFixture.player.loadCount == 1 }
        waitUntil(timeoutMillis = 5_000) { beforeFixture.player.consumerPausedOnGate }

        beforeFixture.player.emitSessionEvent(PlayerEvent.PositionChanged(PlayerPosition(42.seconds, 120.seconds)))
        beforeFixture.player.emitSessionEvent(
            PlayerEvent.TracksChanged(
                tracks = PlayerTracks(),
                selected = SelectedTrackState(audioTrackId = "4", subtitleTrackId = "9"),
                origin = TrackChangeOrigin.User,
            ),
        )

        // 卸载 PlayerRoute（退出）：触发 cleanupPlayerRouteOnExit。
        beforeFixture.mounted = false
        waitUntil(timeoutMillis = 5_000) {
            beforeFixture.useCase.callsFor("session-ep1").contains("session-ep1:stopped:42s")
        }
        beforePauseGate.complete(Unit)
        waitForIdle()

        assertEquals(
            listOf(
                "session-ep1:progress:42s:Checkpoint:paused=false",
                "session-ep1:stopped:42s",
            ),
            beforeFixture.useCase.callsFor("session-ep1"),
            "Playing 之前暂停并退出时，必须先记录本地进度再恰好交接一次最终位置 42s",
        )
        assertEquals(
            listOf(ref("ep1") to UserTrackSelection(audioTrackId = "4", subtitleTrackId = "9")),
            beforeFixture.trackRepo.writes,
            "Playing 之前暂停并退出时，用户选轨必须恰好持久化一次",
        )
    }

    @Test
    fun consumerPausedAfterPlayingHandsOffFinalPositionAndTracksOnceOnRouteExit() = runComposeUiTest {
        val fixture = HandoverFixture(seriesMedias(), startRef = ref("ep1"))
        setContent {
            if (fixture.mounted) {
                fixture.Content()
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            fixture.useCase.callsFor("session-ep1").contains("session-ep1:start:0s")
        }

        val pauseGate = CompletableDeferred<Unit>()
        fixture.player.pauseNextEvents(pauseGate)
        fixture.player.emitSessionEvent(PlayerEvent.PositionChanged(PlayerPosition(64.seconds, 120.seconds)))
        waitUntil(timeoutMillis = 5_000) { fixture.player.consumerPausedOnGate }

        fixture.player.emitSessionEvent(
            PlayerEvent.TracksChanged(
                tracks = PlayerTracks(),
                selected = SelectedTrackState(audioTrackId = "5"),
                origin = TrackChangeOrigin.User,
            ),
        )

        fixture.mounted = false
        waitUntil(timeoutMillis = 5_000) {
            fixture.useCase.callsFor("session-ep1").contains("session-ep1:stopped:64s")
        }
        pauseGate.complete(Unit)
        waitForIdle()

        assertEquals(
            1,
            fixture.useCase.callsFor("session-ep1").count { it == "session-ep1:stopped:64s" },
            "Playing 之后暂停并退出时，最终位置 64s 必须恰好交接一次",
        )
        assertEquals(
            listOf(ref("ep1") to UserTrackSelection(audioTrackId = "5")),
            fixture.trackRepo.writes,
        )
    }

    @Test
    fun mismatchedSessionEpochSnapshotNeverClosesIncomingEpisodeWithOutgoingEpisodeState() = runComposeUiTest {
        val fixture = HandoverFixture(seriesMedias(), startRef = ref("ep1"))
        setContent {
            if (fixture.mounted) {
                fixture.Content()
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            fixture.useCase.callsFor("session-ep1").contains("session-ep1:start:0s")
        }

        // ep1 播放至 95s 并有用户选轨。
        fixture.player.emitSessionEvent(PlayerEvent.PositionChanged(PlayerPosition(95.seconds, 120.seconds)))
        fixture.player.emitSessionEvent(
            PlayerEvent.TracksChanged(
                tracks = PlayerTracks(),
                selected = SelectedTrackState(audioTrackId = "8", subtitleTrackId = "10"),
                origin = TrackChangeOrigin.User,
            ),
        )
        waitUntil(timeoutMillis = 5_000) { fixture.trackRepo.writes.size == 1 }

        // 在 ep2 的 load() 推进 sessionEpoch 之前挂起：此时播放器快照仍停留在 ep1 的代际（含 95s/playing/选轨）。
        val holdEp2LoadBeforeBeginSession = CompletableDeferred<Unit>()
        fixture.player.holdNextLoadBeforeBeginSession = holdEp2LoadBeforeBeginSession

        fixture.currentRef = ref("ep2")
        waitUntil(timeoutMillis = 5_000) { fixture.player.loadSuspendedBeforeBeginSession }

        // ep2 尚未开启自身代际时退出 PlayerRoute：cleanupPlayerRouteOnExit 读取到的是仍属 ep1 的快照，
        // ep2 的队列必须按 supersededSessionEpoch 拒绝该旧代际快照，按未起播 close(session-ep2) 收尾，
        // 绝不能用 ep1 的 95s、playingObserved 或选轨关闭 ep2。
        fixture.mounted = false
        waitUntil(timeoutMillis = 5_000) {
            fixture.useCase.callsFor("session-ep2").contains("session-ep2:close")
        }
        holdEp2LoadBeforeBeginSession.complete(Unit)
        waitForIdle()

        assertEquals(
            listOf("session-ep2:close"),
            fixture.useCase.callsFor("session-ep2"),
            "旧代际快照不得激活或以 A 的位置/已播标记关闭 B",
        )
        assertEquals(
            listOf(ref("ep1") to UserTrackSelection(audioTrackId = "8", subtitleTrackId = "10")),
            fixture.trackRepo.writes,
            "A 的选轨不得经错误代际快照写入 B",
        )
    }

    @Test
    fun exitHandoverAfterSameEpisodeSourceSwitchBindsNewSnapshotEpochAndPersistsNewSourceState() = runComposeUiTest {
        val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
        val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
        val fixture = HandoverFixture(medias, startRef = ref("ep1"))
        setContent {
            if (fixture.mounted) {
                fixture.Content()
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            fixture.useCase.callsFor("session-ep1").contains("session-ep1:start:0s")
        }
        val epochBeforeSwitch = fixture.player.currentSessionSnapshot().sessionEpoch

        // 同集换源：后端快照 sessionEpoch 递增，事件仍保持双 null 兼容（currentSessionEpoch == null）。
        onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText("AltVersion").assertExists().performClick()
        waitUntil(timeoutMillis = 5_000) {
            fixture.player.selectSourceSuccessCount == 1 &&
                fixture.player.currentSessionSnapshot().sessionEpoch > epochBeforeSwitch
        }
        waitForIdle()

        // 换源后暂停事件消费者，在新源上推进位置与用户选轨，随后直接退出 PlayerRoute。
        val pauseGate = CompletableDeferred<Unit>()
        fixture.player.pauseNextEvents(pauseGate)
        fixture.player.emitSessionEvent(PlayerEvent.PositionChanged(PlayerPosition(77.seconds, 120.seconds)))
        waitUntil(timeoutMillis = 5_000) { fixture.player.consumerPausedOnGate }
        fixture.player.emitSessionEvent(
            PlayerEvent.TracksChanged(
                tracks = PlayerTracks(),
                selected = SelectedTrackState(audioTrackId = "11", subtitleTrackId = "12"),
                origin = TrackChangeOrigin.User,
            ),
        )

        fixture.mounted = false
        waitUntil(timeoutMillis = 5_000) {
            fixture.useCase.callsFor("session-ep1").contains("session-ep1:stopped:77s")
        }
        pauseGate.complete(Unit)
        waitForIdle()

        assertEquals(
            1,
            fixture.useCase.callsFor("session-ep1").count { it == "session-ep1:stopped:77s" },
            "同集换源成功后队列必须绑定新源快照 epoch，退出时恰好交接新源最终位置 77s",
        )
        assertEquals(
            listOf(ref("ep1") to UserTrackSelection(audioTrackId = "11", subtitleTrackId = "12")),
            fixture.trackRepo.writes,
            "同集换源后未及消费的新源用户选轨必须在退出时恰好持久化一次",
        )
    }

    @Test
    fun sourceSwitchPrecheckFailurePreservesOldSourceSnapshotEpochForExitHandover() = runComposeUiTest {
        val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
        val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
        val fixture = HandoverFixture(medias, startRef = ref("ep1"))
        setContent {
            if (fixture.mounted) {
                fixture.Content()
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            fixture.useCase.callsFor("session-ep1").contains("session-ep1:start:0s")
        }
        val epochBeforeSwitch = fixture.player.currentSessionSnapshot().sessionEpoch

        // 换源前置校验失败：未触发后端重载，快照 epoch 保持原源不变，不进入整页错误恢复边界。
        fixture.player.nextSelectSourcePrecheckFailure = PlayerError.InvalidState("precheck rejected")
        onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText("AltVersion").assertExists().performClick()
        waitForIdle()
        assertEquals(epochBeforeSwitch, fixture.player.currentSessionSnapshot().sessionEpoch)
        onNodeWithText("重试").assertDoesNotExist()

        // 原源继续播放并在消费者暂停后退出：必须沿用原源快照 epoch 交接最终位置与选轨。
        val pauseGate = CompletableDeferred<Unit>()
        fixture.player.pauseNextEvents(pauseGate)
        fixture.player.emitSessionEvent(PlayerEvent.PositionChanged(PlayerPosition(55.seconds, 120.seconds)))
        waitUntil(timeoutMillis = 5_000) { fixture.player.consumerPausedOnGate }
        fixture.player.emitSessionEvent(
            PlayerEvent.TracksChanged(
                tracks = PlayerTracks(),
                selected = SelectedTrackState(audioTrackId = "6"),
                origin = TrackChangeOrigin.User,
            ),
        )

        fixture.mounted = false
        waitUntil(timeoutMillis = 5_000) {
            fixture.useCase.callsFor("session-ep1").contains("session-ep1:stopped:55s")
        }
        pauseGate.complete(Unit)
        waitForIdle()

        assertEquals(
            1,
            fixture.useCase.callsFor("session-ep1").count { it == "session-ep1:stopped:55s" },
        )
        assertEquals(
            listOf(ref("ep1") to UserTrackSelection(audioTrackId = "6")),
            fixture.trackRepo.writes,
        )
    }

    @Test
    fun sourceSwitchReloadFailureOnSnapshotBackendRoutesToRecoveryBoundary() = runComposeUiTest {
        val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
        val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
        val fixture = HandoverFixture(medias, startRef = ref("ep1"))
        setContent {
            if (fixture.mounted) {
                fixture.Content()
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            fixture.useCase.callsFor("session-ep1").contains("session-ep1:start:0s")
        }
        val epochBeforeSwitch = fixture.player.currentSessionSnapshot().sessionEpoch

        // 即使事件层未暴露 currentSessionEpoch（双 null 兼容），只要快照 epoch 已推进且重载失败，
        // 也必须识别为重载失败并路由到错误恢复边界。
        fixture.player.nextSelectSourceReloadFailure = PlayerError.PlaybackFailed("snapshot reload failed")
        onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText("AltVersion").assertExists().performClick()
        waitForIdle()

        assertTrue(fixture.player.currentSessionSnapshot().sessionEpoch > epochBeforeSwitch)
        onNodeWithText(presentPlayerErrorCode(PlayerErrorCode.PlaybackFailed)).assertExists()
        onNodeWithText("snapshot reload failed", substring = true).assertDoesNotExist()
        onNodeWithText("重试").assertExists()
    }

    // ---------------------------------------------------------------- Fixtures

    private class HandoverFixture(
        mediaByRef: Map<MediaRef, PlayerMedia>,
        startRef: MediaRef,
    ) {
        val lockState = PlayerPageLockState()
        val useCase = RecordingPlaybackUseCase(mediaByRef)
        val trackRepo = RecordingTrackSelectionRepository()
        val player = ControllableSnapshotMediaPlayer()
        val factory = object : MediaPlayerFactory {
            override val capabilities: PlayerCapabilities = player.capabilities
            override suspend fun createPlayer(): MediaPlayer = player
        }
        val autoNextNavigated = mutableListOf<MediaRef>()
        var currentRef by mutableStateOf(startRef)
        var mounted by mutableStateOf(true)

        @Composable
        fun Content() {
            PlayerRoute(
                mediaRef = currentRef,
                resume = true,
                playbackUseCase = useCase,
                playerFactory = factory,
                trackSelectionRepository = trackRepo,
                danmakuUseCase = NoopDanmakuUseCase,
                danmakuSettingsRepository = NoopDanmakuSettingsRepository,
                danmakuFontStore = NoopDanmakuFontStore,
                playerInteractionSettingsRepository = NoopInteractionSettingsRepository,
                onExit = { mounted = false },
                pageLock = lockState,
                onPlayEpisode = { target ->
                    autoNextNavigated += target
                    currentRef = target
                },
                videoSurface = { _, _ -> },
            )
        }
    }

    /**
     * 可控暂停事件消费者的测试播放器：实现单一接口 [PlayerSessionSnapshotSupport]，
     * 并在每次 [load] 时单调递增 `sessionEpoch`、清空已有订阅者队列（模拟生产总线 `beginSession()`）。
     */
    private class ControllableSnapshotMediaPlayer : MediaPlayer, PlayerSessionSnapshotSupport {
        override val capabilities = PlayerCapabilities(
            supportsSourceSelection = true,
            supportsSurfaceBinding = true,
            surfaceCapabilities = PlayerSurfaceCapabilities(
                supportedHosts = setOf(PlayerSurfaceHost.DesktopComposeCanvas),
                renderPaths = setOf(PlayerRenderPath.ComposeCanvas),
            ),
        )

        private val lock = Any()
        private val _state = MutableStateFlow(PlayerState.Idle)
        override val state: StateFlow<PlayerState> = _state.asStateFlow()

        private var sessionEpoch: Long = 1L
        private var playingObserved: Boolean = false
        private var latestPosition: Duration? = null
        private var latestUserTracks: PlayerEvent.TracksChanged? = null
        private var terminalEvent: PlayerEvent? = null

        private val replay = ArrayDeque<PlayerEvent>()
        private val subscribers = linkedSetOf<Subscriber>()

        @Volatile
        var loadCount: Int = 0

        @Volatile
        var consumerPausedOnGate: Boolean = false

        @Volatile
        var pauseBeforePlaying: CompletableDeferred<Unit>? = null

        @Volatile
        private var nextEventsGate: CompletableDeferred<Unit>? = null

        @Volatile
        var holdNextLoadBeforeBeginSession: CompletableDeferred<Unit>? = null

        @Volatile
        var loadSuspendedBeforeBeginSession: Boolean = false

        @Volatile
        var selectSourceSuccessCount: Int = 0

        @Volatile
        var nextSelectSourcePrecheckFailure: PlayerError? = null

        @Volatile
        var nextSelectSourceReloadFailure: PlayerError? = null

        fun pauseNextEvents(gate: CompletableDeferred<Unit>) {
            nextEventsGate = gate
        }

        override val events: Flow<PlayerEvent> = flow {
            val sub = Subscriber()
            synchronized(lock) {
                replay.forEach { sub.queue.addLast(it) }
                subscribers.add(sub)
            }
            try {
                while (true) {
                    val next = synchronized(lock) { sub.queue.removeFirstOrNull() }
                    if (next != null) {
                        val beforePlayingGate = pauseBeforePlaying
                        if (
                            beforePlayingGate != null &&
                            !beforePlayingGate.isCompleted &&
                            next is PlayerEvent.StateChanged &&
                            next.to == PlayerState.Playing
                        ) {
                            consumerPausedOnGate = true
                            beforePlayingGate.await()
                            consumerPausedOnGate = false
                            // 若暂停期间已切集，旧队列可能已被 beginSession() 清空；仅投递当前会话未失效的队列项。
                            val stillValid = synchronized(lock) { !sub.droppedCurrentDelivery }
                            if (!stillValid) {
                                synchronized(lock) { sub.droppedCurrentDelivery = false }
                                continue
                            }
                        }
                        val manualGate = nextEventsGate
                        if (manualGate != null && !manualGate.isCompleted) {
                            consumerPausedOnGate = true
                            manualGate.await()
                            consumerPausedOnGate = false
                            val stillValid = synchronized(lock) { !sub.droppedCurrentDelivery }
                            if (!stillValid) {
                                synchronized(lock) { sub.droppedCurrentDelivery = false }
                                continue
                            }
                        }
                        emit(next)
                    } else {
                        sub.wakeup.receive()
                    }
                }
            } finally {
                synchronized(lock) { subscribers.remove(sub) }
                sub.wakeup.close()
            }
        }

        override fun currentSessionSnapshot(): PlayerSessionSnapshot = synchronized(lock) {
            PlayerSessionSnapshot(
                sessionEpoch = sessionEpoch,
                playingObserved = playingObserved,
                latestPosition = latestPosition,
                latestUserTrackSelection = latestUserTracks,
                terminalEvent = terminalEvent,
            )
        }

        fun emitSessionEvent(event: PlayerEvent) {
            synchronized(lock) {
                when (event) {
                    is PlayerEvent.PositionChanged -> latestPosition = event.position.position
                    is PlayerEvent.SeekCompleted -> latestPosition = event.position.position
                    is PlayerEvent.PauseCheckpoint -> latestPosition = event.position.position
                    is PlayerEvent.StateChanged -> {
                        _state.value = event.to
                        if (event.to == PlayerState.Playing) playingObserved = true
                        if (
                            event.to == PlayerState.Stopped ||
                            event.to == PlayerState.Error ||
                            event.to == PlayerState.Released
                        ) {
                            terminalEvent = event
                        }
                    }
                    is PlayerEvent.PlaybackCompleted -> terminalEvent = event
                    is PlayerEvent.ErrorOccurred -> terminalEvent = event
                    is PlayerEvent.TracksChanged -> {
                        if (event.origin == TrackChangeOrigin.User) {
                            latestUserTracks = event
                        }
                    }
                    else -> Unit
                }
                replay.addLast(event)
                for (sub in subscribers) {
                    sub.queue.addLast(event)
                    sub.wakeup.trySend(Unit)
                }
            }
        }

        override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> {
            val holdGate = holdNextLoadBeforeBeginSession
            if (holdGate != null) {
                holdNextLoadBeforeBeginSession = null
                loadSuspendedBeforeBeginSession = true
                holdGate.await()
                loadSuspendedBeforeBeginSession = false
            }
            synchronized(lock) {
                sessionEpoch += 1L
                playingObserved = false
                latestPosition = null
                latestUserTracks = null
                terminalEvent = null
                val latestSurface = replay.lastOrNull { it is PlayerEvent.SurfaceChanged }
                replay.clear()
                if (latestSurface != null) replay.addLast(latestSurface)
                for (sub in subscribers) {
                    val subSurface = sub.queue.lastOrNull { it is PlayerEvent.SurfaceChanged }
                    sub.queue.clear()
                    sub.droppedCurrentDelivery = true
                    if (subSurface != null) {
                        sub.queue.addLast(subSurface)
                        sub.wakeup.trySend(Unit)
                    }
                }
            }
            loadCount++
            val prev = _state.value
            emitSessionEvent(PlayerEvent.StateChanged(prev, PlayerState.Loading))
            emitSessionEvent(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
            return PlayerResult.Success(Unit)
        }

        override suspend fun play(): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun pause(): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun stop(): PlayerResult<Unit> {
            val prev = _state.value
            if (prev != PlayerState.Stopped) {
                emitSessionEvent(PlayerEvent.StateChanged(prev, PlayerState.Stopped))
            }
            return PlayerResult.Success(Unit)
        }
        override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun selectSource(sourceId: String): PlayerResult<Unit> {
            nextSelectSourcePrecheckFailure?.let { failure ->
                nextSelectSourcePrecheckFailure = null
                return PlayerResult.Failure(failure)
            }
            synchronized(lock) {
                sessionEpoch += 1L
                playingObserved = false
                latestPosition = null
                latestUserTracks = null
                terminalEvent = null
                val latestSurface = replay.lastOrNull { it is PlayerEvent.SurfaceChanged }
                replay.clear()
                if (latestSurface != null) replay.addLast(latestSurface)
                for (sub in subscribers) {
                    val subSurface = sub.queue.lastOrNull { it is PlayerEvent.SurfaceChanged }
                    sub.queue.clear()
                    sub.droppedCurrentDelivery = true
                    if (subSurface != null) {
                        sub.queue.addLast(subSurface)
                        sub.wakeup.trySend(Unit)
                    }
                }
            }
            nextSelectSourceReloadFailure?.let { failure ->
                nextSelectSourceReloadFailure = null
                val prev = _state.value
                emitSessionEvent(PlayerEvent.StateChanged(prev, PlayerState.Error))
                return PlayerResult.Failure(failure)
            }
            selectSourceSuccessCount++
            val prev = _state.value
            emitSessionEvent(PlayerEvent.StateChanged(prev, PlayerState.Loading))
            emitSessionEvent(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
            emitSessionEvent(PlayerEvent.SourceChanged(sourceId))
            return PlayerResult.Success(Unit)
        }
        override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun toggleStatsOverlay(): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> {
            val handle = PlayerSurfaceHandle("test-surface")
            emitSessionEvent(PlayerEvent.SurfaceChanged(handle))
            return PlayerResult.Success(handle)
        }
        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> =
            PlayerResult.Success(Unit)
        override suspend fun release(): PlayerResult<Unit> {
            val prev = _state.value
            if (prev != PlayerState.Released) {
                emitSessionEvent(PlayerEvent.StateChanged(prev, PlayerState.Released))
            }
            return PlayerResult.Success(Unit)
        }

        private class Subscriber {
            val queue = ArrayDeque<PlayerEvent>()
            val wakeup = Channel<Unit>(Channel.CONFLATED)
            var droppedCurrentDelivery: Boolean = false
        }
    }

    private class RecordingPlaybackUseCase(
        private val mediaByRef: Map<MediaRef, PlayerMedia>,
    ) : PlaybackUseCase {
        private val lock = Any()
        private val calls = mutableListOf<String>()

        fun callsFor(sessionId: String): List<String> = synchronized(lock) {
            calls.filter { it.startsWith("$sessionId:") }
        }

        private fun record(entry: String) {
            synchronized(lock) { calls += entry }
        }

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> {
            val media = mediaByRef[request.ref]
                ?: return DomainResult.Failure(
                    PlaybackError.ResolverFailure("no media for ${request.ref.mediaId.value}"),
                )
            return DomainResult.Success(
                PreparedPlayback(
                    media = media,
                    session = PlaybackSessionRef(PlaybackSessionId("session-${request.ref.mediaId.value}")),
                ),
            )
        }

        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> =
            mediaByRef[ref]?.let { DomainResult.Success(it) }
                ?: DomainResult.Failure(PlaybackError.ResolverFailure("no media for ${ref.mediaId.value}"))

        override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            record("${session.id.value}:start:${position.inWholeSeconds}s")
            return DomainResult.Success(Unit)
        }

        override suspend fun reportProgress(
            session: PlaybackSessionRef,
            position: Duration,
            reason: PlaybackProgressReason,
            isPaused: Boolean,
        ): DomainResult<Unit> {
            record("${session.id.value}:progress:${position.inWholeSeconds}s:$reason:paused=$isPaused")
            return DomainResult.Success(Unit)
        }

        override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            record("${session.id.value}:completed:${position.inWholeSeconds}s")
            return DomainResult.Success(Unit)
        }

        override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            record("${session.id.value}:stopped:${position.inWholeSeconds}s")
            return DomainResult.Success(Unit)
        }

        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
            record("${session.id.value}:close")
            return DomainResult.Success(Unit)
        }
    }

    private class RecordingTrackSelectionRepository : TrackSelectionRepository {
        private val lock = Any()
        private val _writes = mutableListOf<Pair<MediaRef, UserTrackSelection>>()
        val writes: List<Pair<MediaRef, UserTrackSelection>>
            get() = synchronized(lock) { _writes.toList() }

        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(null)
        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> {
            synchronized(lock) { _writes += ref to selection }
            return DomainResult.Success(Unit)
        }
        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flowOf(null)
    }

    private fun ref(id: String) = MediaRef(ServerId("server-1"), MediaId(id))

    private fun episodeMediaWithTwoSources(id: String): PlayerMedia = seriesMedias().getValue(ref(id)).copy(
        sources = listOf(
            PlayerMediaSource(
                id = "src-$id-primary",
                uri = "https://example.invalid/$id/primary.mkv",
                tracks = PlayerTracks(
                    video = listOf(PlayerVideoTrack(id = "v-a", displayName = "1080p", title = "PrimaryVersion")),
                ),
            ),
            PlayerMediaSource(
                id = "src-$id-alt",
                uri = "https://example.invalid/$id/alt.mkv",
                tracks = PlayerTracks(
                    video = listOf(PlayerVideoTrack(id = "v-b", displayName = "4K", title = "AltVersion")),
                ),
            ),
        ),
    )

    private fun seriesMedias(): Map<MediaRef, PlayerMedia> {
        val all = listOf(
            PlayerEpisode(id = "ep1", title = "第 1 集"),
            PlayerEpisode(id = "ep2", title = "第 2 集"),
            PlayerEpisode(id = "ep3", title = "第 3 集"),
        )
        fun media(id: String) = PlayerMedia(
            id = id,
            title = id,
            sources = listOf(PlayerMediaSource(id = "src-$id", uri = "https://example.invalid/$id.mkv")),
            duration = 120.seconds,
            tracks = PlayerTracks(video = listOf(PlayerVideoTrack(id = "v1", displayName = "1080p"))),
            episodeContext = PlayerEpisodeContext(
                episodes = all,
                currentIndex = all.indexOfFirst { it.id == id },
                seriesTitle = "测试剧",
            ),
        )
        return mapOf(
            ref("ep1") to media("ep1"),
            ref("ep2") to media("ep2"),
            ref("ep3") to media("ep3"),
        )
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
        override suspend fun updateConfig(
            transform: (PlayerInteractionConfig) -> PlayerInteractionConfig,
        ): PlayerInteractionConfig = transform(PlayerInteractionConfig())
        override fun observeConfig(): Flow<PlayerInteractionConfig> = flowOf(PlayerInteractionConfig())
    }
}
