package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.ui.foundation.i18n.presentPlayerErrorCode
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerErrorCode
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.VideoEnhancementSupport
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString

/**
 * 完整 [VideoPlayerUi] 装配下的页面锁定验证：
 *
 * 1. Anime4K 入口隐藏在锁定时也生效——它挂在 surface 内容**之外**（不在 overlay 子树里），是最容易被
 *    「只藏了 overlay」漏掉的出口。
 * 2. 锁定**不重绑、不重建视频 surface**：ComposeCanvas 路径的 surface 协议绑定计数据锁态切换保持不变。
 * 3. 弹幕只门控**绘制**：锁定时弹幕像素消失，但 composable 仍挂载（同一 [danmakuContent] lambda 不被卸载）。
 *
 * 全部从生产入口 [VideoPlayerUi] 进入，不直接调用下层组件——中间任何一层漏传都会让这些出口失效。
 */
@OptIn(ExperimentalTestApi::class)
class VideoPlayerUiPageLockTest {
    private val anime4kLabel = "Anime4K画质增强"

    @Test
    fun fakeWithoutInjectedVideoSurfaceKeepsBindingAndControlsInCompose() {
        val player = ComposeCanvasFakePlayer()
        val lock = PlayerPageLockState()
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = media(),
                        onExit = {},
                        pageLock = lock,
                    )
                }
            }
            waitForIdle()

            assertEquals(1, player.bindCount)
            onNodeWithContentDescription(anime4kLabel).assertExists()

            lock.lock()
            waitForIdle()
            assertEquals(1, player.bindCount)
            assertEquals(0, player.unbindCount)
            onNodeWithContentDescription(anime4kLabel).assertDoesNotExist()
        }
    }

    @Test
    fun anime4kEntryIsHiddenWhileLocked() {
        val lock = PlayerPageLockState()
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = ComposeCanvasFakePlayer(),
                        media = media(),
                        onExit = {},
                        pageLock = lock,
                        // 注入不绘制内容的画布，保留生产 surface 标记绑定。
                        videoSurface = { _, _ -> },
                    )
                }
            }

            onNodeWithContentDescription(anime4kLabel).assertExists()

            lock.lock()
            waitForIdle()

            onNodeWithContentDescription(anime4kLabel).assertDoesNotExist()
        }
    }

    @Test
    fun lockingDoesNotRebindOrRecreateTheVideoSurface() {
        val player = ComposeCanvasFakePlayer()
        val lock = PlayerPageLockState()
        runComposeUiTest {
            setContent { Theme { VideoPlayerUi(player = player, media = media(), onExit = {}, pageLock = lock, videoSurface = { _, _ -> }) } }
            waitForIdle()
            assertEquals(1, player.bindCount, "precondition: the surface is bound once on entry")

            lock.lock()
            waitForIdle()
            assertEquals(1, player.bindCount, "锁定不得重新绑定 surface")
            assertEquals(0, player.unbindCount, "锁定不得卸载 surface")

            lock.unlock()
            waitForIdle()
            assertEquals(1, player.bindCount)
            assertEquals(0, player.unbindCount)
        }
    }

    /**
     * 锁定与解除都保留弹幕像素及同一弹幕组合实例，不重建弹幕层。
     */
    @Test
    fun lockingKeepsDanmakuVisibleWithoutUnmountingTheLayer() {
        val lock = PlayerPageLockState()
        val player = ComposeCanvasFakePlayer()
        var mounts = 0
        var unmounts = 0
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = media(),
                        onExit = {},
                        pageLock = lock,
                        videoSurface = { _, _ -> },
                        danmakuContent = {
                            // 锁定不应卸载或重建弹幕层。
                            DisposableEffect(Unit) {
                                mounts++
                                onDispose { unmounts++ }
                            }
                            Box(Modifier.fillMaxSize().background(Color.Red))
                        },
                    )
                }
            }
            waitForIdle()
            val unlockedRed = onRoot().redPixelCount()
            assertTrue(unlockedRed > 1000, "解锁时弹幕层应可见（红），实际 red 像素=$unlockedRed")

            lock.lock()
            waitForIdle()
            val lockedRed = onRoot().redPixelCount()
            assertTrue(lockedRed > 1000, "锁定时弹幕层仍应可见（红），实际 red 像素=$lockedRed")
            assertEquals(0, unmounts, "锁定不应卸载弹幕 composable")
            assertEquals(1, mounts)
            lock.unlock()
            waitForIdle()
            assertTrue(onRoot().redPixelCount() > 1000, "解除锁定后弹幕仍应可见")
            assertEquals(0, unmounts)
            assertEquals(1, mounts, "解除锁定不应重建弹幕层")
        }
    }

    /**
     * VideoPlayerUi 自带的错误页（`playerState == Error`）在锁定时也不得绘制：这是「非视频 UI 锁定时
     * 完全不呈现」里最容易被漏掉的一个出口——它不像 overlay 那样整棵卸载，而是 `when` 的一个分支。
     * 解锁后按最新错误状态重现。
     */
    @Test
    fun internalErrorStateIsHiddenWhileLockedAndRestoredOnUnlock() {
        val player = ComposeCanvasFakePlayer()
        val lock = PlayerPageLockState()
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = media(),
                        onExit = {},
                        pageLock = lock,
                        videoSurface = { _, _ -> },
                    )
                }
            }
            waitForIdle()

            val expectedError = presentPlayerErrorCode(PlayerErrorCode.PlaybackFailed)
            player.triggerFatalError(PlayerError.PlaybackFailed("boom"))
            waitForIdle()
            onNodeWithText(expectedError).assertExists()
            onNodeWithText("boom", substring = true).assertDoesNotExist()

            lock.lock()
            waitForIdle()
            onNodeWithText(expectedError).assertDoesNotExist()

            lock.unlock()
            waitForIdle()
            onNodeWithText(expectedError).assertExists()
        }
    }

    /**
     * 锁定期间播放器内部转入 `Error`：**必须保留 surface 的同一组合调用点**，只隐藏错误呈现。若 `when` 的
     * `playerState == Error` 分支无锁定条件，锁态下它照常返回 ErrorState，视频 surface 被卸载（随后解锁时
     * 重绑）——这违背「锁定不重建、不重绑画面」。注入时机放在锁定**之后**，保证测的是锁态变化而非未锁定
     * 错误页的正常卸载。
     */
    @Test
    fun lockingKeepsTheSurfaceMountedWhenTheInternalPlayerStateBecomesError() {
        val player = ComposeCanvasFakePlayer()
        val lock = PlayerPageLockState()
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = media(),
                        onExit = {},
                        pageLock = lock,
                        videoSurface = { _, _ -> },
                    )
                }
            }
            waitForIdle()
            assertEquals(1, player.bindCount, "precondition: 视频 surface 已绑定一次")

            val expectedError = presentPlayerErrorCode(PlayerErrorCode.PlaybackFailed)
            lock.lock()
            waitForIdle()
            // 锁定后播放器转入内部错误态。
            player.triggerFatalError(PlayerError.PlaybackFailed("boom"))
            waitForIdle()

            assertEquals(1, player.bindCount, "锁态内部错误不得重新绑定 surface")
            assertEquals(0, player.unbindCount, "锁态内部错误不得卸载 surface")
            onNodeWithText(expectedError).assertDoesNotExist()

            lock.unlock()
            waitForIdle()
            onNodeWithText(expectedError).assertExists("解锁后按最新错误状态重现")
            onNodeWithText("boom", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun standaloneErrorStateExposesExitActionEvenWithoutRetry() {
        val player = ComposeCanvasFakePlayer()
        val lock = PlayerPageLockState()
        val exitLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_exit)
        var exitCount = 0
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = media(),
                        onExit = { exitCount++ },
                        pageLock = lock,
                        videoSurface = { _, _ -> },
                    )
                }
            }
            waitForIdle()

            val expectedError = presentPlayerErrorCode(PlayerErrorCode.PlaybackFailed)
            player.triggerFatalError(PlayerError.PlaybackFailed("standalone boom"))
            waitForIdle()

            onNodeWithText(expectedError).assertExists()
            onNodeWithText("standalone boom", substring = true).assertDoesNotExist()
            onNodeWithText("重试").assertDoesNotExist()
            onNodeWithText(exitLabel).assertExists().performClick()
            waitForIdle()
        }
        assertEquals(1, exitCount)
    }

    @Test
    fun standaloneErrorStateExposesBothRetryAndExitWhenRetryProvided() {
        val player = ComposeCanvasFakePlayer()
        val lock = PlayerPageLockState()
        val exitLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_exit)
        var retryCount = 0
        var exitCount = 0
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = media(),
                        onExit = { exitCount++ },
                        onRetry = { retryCount++ },
                        pageLock = lock,
                        videoSurface = { _, _ -> },
                    )
                }
            }
            waitForIdle()

            val expectedError = presentPlayerErrorCode(PlayerErrorCode.PlaybackFailed)
            player.triggerFatalError(PlayerError.PlaybackFailed("standalone retryable"))
            waitForIdle()

            onNodeWithText(expectedError).assertExists()
            onNodeWithText("standalone retryable", substring = true).assertDoesNotExist()
            onNodeWithText("重试").assertExists().performClick()
            onNodeWithText(exitLabel).assertExists().performClick()
            waitForIdle()
        }
        assertEquals(1, retryCount)
        assertEquals(1, exitCount)
    }

    @Test
    fun loadingOverrideSuppressesStaleErrorStateAndKeepsSurfaceMounted() {
        val player = ComposeCanvasFakePlayer()
        val lock = PlayerPageLockState()
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = media(),
                        onExit = {},
                        onRetry = {},
                        loadingOverride = true,
                        pageLock = lock,
                        videoSurface = { _, _ -> },
                    )
                }
            }
            waitForIdle()
            assertEquals(1, player.bindCount)
            assertEquals(0, player.unbindCount)

            player.triggerFatalError(PlayerError.PlaybackFailed("stale switch error"))
            waitForIdle()

            onNodeWithText("stale switch error").assertDoesNotExist()
            onNodeWithText("重试").assertDoesNotExist()
            assertEquals(1, player.bindCount, "换集窗口内迟到错误不得重绑 surface")
            assertEquals(0, player.unbindCount, "换集窗口内迟到错误不得卸载 surface")
        }
    }

    @Test
    fun staleSessionPositionTracksSeekPauseAndLoadingEventsDoNotOverwriteNewEpisodeUi() {
        val player = ComposeCanvasFakePlayer(supportsMultipleAudioTracks = true)
        val lock = PlayerPageLockState()
        val audioTrackLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_audio_track)
        val ep1 = PlayerMedia(
            id = "ep1",
            title = "第一集",
            duration = 30.seconds,
            sources = listOf(PlayerMediaSource(id = "src-ep1", uri = "fake://ep1")),
            tracks = PlayerTracks(
                video = listOf(PlayerVideoTrack(id = "v1", codec = "h264", width = 640, height = 360)),
                audio = listOf(PlayerAudioTrack("a-ep1", "aac", "eng", "EP1 English")),
            ),
        )
        val ep2 = PlayerMedia(
            id = "ep2",
            title = "第二集",
            duration = 30.seconds,
            sources = listOf(PlayerMediaSource(id = "src-ep2", uri = "fake://ep2")),
            tracks = PlayerTracks(
                video = listOf(PlayerVideoTrack(id = "v2", codec = "h264", width = 640, height = 360)),
                audio = listOf(PlayerAudioTrack("a-ep2", "aac", "jpn", "EP2 Japanese")),
            ),
        )
        var currentMedia by mutableStateOf(ep1)
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = currentMedia,
                        onExit = {},
                        pageLock = lock,
                        videoSurface = { _, _ -> },
                    )
                }
            }
            waitForIdle()

            val ep1Epoch = runBlocking {
                player.load(ep1)
                checkNotNull(player.currentSessionEpoch)
            }
            currentMedia = ep2
            val ep2Epoch = runBlocking {
                player.load(ep2, PlayerPosition(12.seconds, 30.seconds))
                player.pause()
                checkNotNull(player.currentSessionEpoch)
            }
            assertTrue(ep2Epoch > ep1Epoch)

            player.injectEvent(
                PlayerEvent.PositionChanged(PlayerPosition(12.seconds, 30.seconds), sessionEpoch = ep2Epoch),
            )
            player.injectEvent(
                PlayerEvent.TracksChanged(
                    tracks = ep2.tracks,
                    selected = SelectedTrackState(sourceId = "src-ep2", audioTrackId = "a-ep2"),
                    origin = TrackChangeOrigin.System,
                    sessionEpoch = ep2Epoch,
                ),
            )
            waitForIdle()
            onNodeWithText("00:12").assertExists()

            // 注入来自旧集 ep1（带 ep1Epoch）与无来源（null）的过期位置、跳转、暂停检查点、选轨与 Loading 重置事件。
            listOf(
                PlayerEvent.PositionChanged(PlayerPosition(29.seconds, 30.seconds), sessionEpoch = ep1Epoch),
                PlayerEvent.SeekCompleted(PlayerPosition(28.seconds, 30.seconds), sessionEpoch = ep1Epoch),
                PlayerEvent.PauseCheckpoint(PlayerPosition(27.seconds, 30.seconds), sessionEpoch = ep1Epoch),
                PlayerEvent.TracksChanged(
                    tracks = ep1.tracks,
                    selected = SelectedTrackState(sourceId = "src-ep1", audioTrackId = "a-ep1"),
                    origin = TrackChangeOrigin.System,
                    sessionEpoch = ep1Epoch,
                ),
                PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading, sessionEpoch = ep1Epoch),
                PlayerEvent.PositionChanged(PlayerPosition(26.seconds, 30.seconds), sessionEpoch = null),
                PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading, sessionEpoch = null),
            ).forEach { player.injectEvent(it) }
            waitForIdle()

            // 过期事件不得改写新集位置，也不得触发 StateChanged→Loading 将位置重置为 00:00。
            onNodeWithText("00:12").assertExists()
            onNodeWithText("00:29").assertDoesNotExist()
            onNodeWithText("00:28").assertDoesNotExist()
            onNodeWithText("00:27").assertDoesNotExist()
            onNodeWithText("00:26").assertDoesNotExist()
            onNodeWithText("00:00").assertDoesNotExist()

            // 当前会话（ep2Epoch）的正常位置更新仍照常生效。
            player.injectEvent(
                PlayerEvent.PositionChanged(PlayerPosition(18.seconds, 30.seconds), sessionEpoch = ep2Epoch),
            )
            waitForIdle()
            onNodeWithText("00:18").assertExists()

            // 打开音轨列表确认旧集 TracksChanged 未改写新集选轨。
            onNodeWithContentDescription(audioTrackLabel).assertExists().performClick()
            waitForIdle()
            onNodeWithText("EP2 Japanese", substring = true).assertExists()
            onNodeWithText("EP1 English", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun staleFirstFrameRenderedAndSessionEventsDoNotDismissNewEpisodeMaskOrMutateUi() {
        val player = ComposeCanvasFakePlayer(supportsMultipleAudioTracks = true)
        val lock = PlayerPageLockState()
        val ep1 = PlayerMedia(
            id = "ep1",
            title = "第一集",
            duration = 30.seconds,
            sources = listOf(PlayerMediaSource(id = "src-ep1", uri = "fake://ep1")),
            tracks = PlayerTracks(video = listOf(PlayerVideoTrack(id = "v1", codec = "h264", width = 640, height = 360))),
        )
        val ep2 = PlayerMedia(
            id = "ep2",
            title = "第二集",
            duration = 30.seconds,
            sources = listOf(PlayerMediaSource(id = "src-ep2", uri = "fake://ep2")),
            tracks = PlayerTracks(video = listOf(PlayerVideoTrack(id = "v2", codec = "h264", width = 640, height = 360))),
        )
        var currentMedia by mutableStateOf(ep1)
        runComposeUiTest {
            // 未出首帧时的无限加载转圈（Indeterminate CircularProgressIndicator）会让默认 autoAdvance=true 的 waitForIdle 永久等待。
            mainClock.autoAdvance = false
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = currentMedia,
                        onExit = {},
                        pageLock = lock,
                        videoSurface = { _, _ -> },
                    )
                }
            }
            repeat(3) { mainClock.advanceTimeByFrame() }

            val ep1Epoch = runBlocking {
                player.load(ep1)
                checkNotNull(player.currentSessionEpoch)
            }
            currentMedia = ep2
            val ep2Epoch = runBlocking {
                player.load(ep2)
                checkNotNull(player.currentSessionEpoch)
            }
            assertTrue(ep2Epoch > ep1Epoch)

            // 模拟 ep2 进入等待首帧阶段（hasRenderedFirstFrame = false，桌面缓冲/首帧遮罩转圈显示）。
            player.injectEvent(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading, sessionEpoch = ep2Epoch))
            repeat(5) { mainClock.advanceTimeByFrame() }
            onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists(
                "前置：ep2 尚未收到自身 FirstFrameRendered 时应维持首帧等待遮罩/转圈",
            )

            // 释放旧集 ep1 的迟到 FirstFrameRendered / ActionFailed / SourceChanged / BufferingChanged 与无标签事件。
            listOf(
                PlayerEvent.FirstFrameRendered(sessionEpoch = ep1Epoch),
                PlayerEvent.FirstFrameRendered(sessionEpoch = null),
                PlayerEvent.ActionFailed(PlayerError.PlaybackFailed("stale ep1 action error"), sessionEpoch = ep1Epoch),
                PlayerEvent.ActionFailed(PlayerError.PlaybackFailed("untagged action error"), sessionEpoch = null),
                PlayerEvent.SourceChanged("src-ep1", sessionEpoch = ep1Epoch),
                PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = false), sessionEpoch = ep1Epoch),
            ).forEach { player.injectEvent(it) }
            repeat(5) { mainClock.advanceTimeByFrame() }

            // 旧集 FirstFrameRendered 不得提前撤掉新集首帧遮罩；旧集 ActionFailed 不得污染新集命令错误。
            onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists(
                "旧会话或无标签 FirstFrameRendered 不得提前撤掉 ep2 首帧遮罩",
            )
            onNodeWithText("stale ep1 action error").assertDoesNotExist()
            onNodeWithText("untagged action error").assertDoesNotExist()

            // 新集 ep2 自身的 FirstFrameRendered 到达后正常撤掉首帧遮罩。
            player.injectEvent(PlayerEvent.FirstFrameRendered(sessionEpoch = ep2Epoch))
            repeat(5) { mainClock.advanceTimeByFrame() }
            onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
        }
    }

    @Test
    fun anime4kMenuSelectsModeAndNotifiesPlayerAndHost() {
        val player = ComposeCanvasFakePlayer()
        val lock = PlayerPageLockState()
        val qualityLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_enhancement_quality)
        val callbackModes = mutableListOf<VideoEnhancementMode>()
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = media(),
                        onExit = {},
                        onVideoEnhancementModeChanged = { callbackModes += it },
                        pageLock = lock,
                        videoSurface = { _, _ -> },
                    )
                }
            }
            waitForIdle()

            onNodeWithContentDescription(anime4kLabel).assertExists().performClick()
            waitForIdle()
            onNodeWithText(qualityLabel).assertExists().performClick()
            waitForIdle()

            onNodeWithText(qualityLabel).assertDoesNotExist()
        }
        assertEquals(listOf(VideoEnhancementMode.Quality), player.selectedEnhancementModes)
        assertEquals(VideoEnhancementMode.Quality, player.videoEnhancementMode)
        assertEquals(listOf(VideoEnhancementMode.Quality), callbackModes)
    }

    @Test
    fun anime4kEntryIsOmittedWhenPlayerDoesNotImplementVideoEnhancementSupport() {
        val player = PlainComposeCanvasFakePlayer()
        val lock = PlayerPageLockState()
        runComposeUiTest {
            setContent {
                Theme {
                    VideoPlayerUi(
                        player = player,
                        media = media(),
                        onExit = {},
                        pageLock = lock,
                        videoSurface = { _, _ -> },
                    )
                }
            }
            waitForIdle()

            onNodeWithContentDescription(anime4kLabel).assertDoesNotExist()
        }
    }

    @Composable
    private fun Theme(content: @Composable () -> Unit) {
        MaterialTheme(content = content)
    }

    private fun media(): PlayerMedia = PlayerMedia(
        id = "locked-media",
        title = "locked-media",
        duration = 30.seconds,
        sources = listOf(PlayerMediaSource(id = "src", uri = "av://lavfi:testsrc2=duration=30:size=640x360:rate=30")),
        tracks = PlayerTracks(video = listOf(PlayerVideoTrack(id = "v1", codec = "h264", width = 640, height = 360))),
    )

    /** ComposeCanvas 能力 + surface 绑定计数 + Anime4K 能力（否则 [anime4kEntryIsHiddenWhileLocked] 无从断言）。 */
    private class ComposeCanvasFakePlayer(
        // 委托 `by` 只暴露 MediaPlayer 接口成员，故保留具体类型引用以拿到 fake 的测试辅助（triggerFatalError）。
        private val delegate: FakeMediaPlayer = FakeMediaPlayer(),
        supportsMultipleAudioTracks: Boolean = false,
    ) : MediaPlayer by delegate, VideoEnhancementSupport {
        private val injectedEvents = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 32)
        override val events: Flow<PlayerEvent> = merge(delegate.events, injectedEvents)

        fun triggerFatalError(error: PlayerError) = delegate.triggerFatalError(error)

        fun injectEvent(event: PlayerEvent) {
            injectedEvents.tryEmit(event)
        }

        override val capabilities = PlayerCapabilities(
            supportsMultipleAudioTracks = supportsMultipleAudioTracks,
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
            return PlayerResult.Success(PlayerSurfaceHandle("compose-canvas-fake"))
        }

        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> {
            unbindCount++
            return PlayerResult.Success(Unit)
        }

        override var videoEnhancementMode: VideoEnhancementMode = VideoEnhancementMode.Off
            private set

        val selectedEnhancementModes = mutableListOf<VideoEnhancementMode>()

        override fun setVideoEnhancementViewport(width: Int, height: Int) = Unit

        override fun setVideoEnhancementVideoSize(width: Int?, height: Int?) = Unit

        override fun setVideoEnhancementMode(mode: VideoEnhancementMode) {
            videoEnhancementMode = mode
            selectedEnhancementModes += mode
        }
    }

    private class PlainComposeCanvasFakePlayer(
        private val delegate: FakeMediaPlayer = FakeMediaPlayer(),
    ) : MediaPlayer by delegate {
        override val capabilities = PlayerCapabilities(
            supportsSurfaceBinding = true,
            surfaceCapabilities = PlayerSurfaceCapabilities(
                supportedHosts = setOf(PlayerSurfaceHost.DesktopComposeCanvas),
                renderPaths = setOf(PlayerRenderPath.ComposeCanvas),
            ),
        )

        override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> =
            PlayerResult.Success(PlayerSurfaceHandle("plain-compose-canvas-fake"))

        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> =
            PlayerResult.Success(Unit)
    }

    private fun SemanticsNodeInteraction.redPixelCount(): Int {
        val image: BufferedImage = captureToImage().toAwtImage()
        var red = 0
        for (x in 0 until image.width) {
            for (y in 0 until image.height) {
                val rgb = image.getRGB(x, y)
                val r = (rgb shr 16) and 0xFF
                val g = (rgb shr 8) and 0xFF
                val b = rgb and 0xFF
                if (r > 150 && g < 60 && b < 60) red++
            }
        }
        return red
    }
}
