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
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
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
import me.paxton.yanamix.videoplayer.api.PlayerEvent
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

    @Test
    fun lateErrorDuringEpisodeSwitchPrepareDoesNotOverwriteNewSession() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        val prepareGate = CompletableDeferred<Unit>()
        f.useCase.nextPrepareGate = prepareGate
        f.currentRef = ref("ep2")
        waitUntil { f.useCase.prepareSuspended }

        // 旧会话在 ep2 prepare 挂起窗口内发出的迟到 ErrorOccurred 不得覆盖新会话或清掉切换状态。
        f.player.triggerFatalError(PlayerError.PlaybackFailed("ep1 late prepare-window error"))
        waitForIdle()

        onNodeWithText("ep1 late prepare-window error").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()

        prepareGate.complete(Unit)
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText("ep1 late prepare-window error").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        assertEquals(2, f.useCase.prepareCalls)
        assertEquals(1, f.factory.created)
    }

    @Test
    fun lateErrorDuringEpisodeSwitchLoadDoesNotOverwriteNewSession() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        val loadGate = CompletableDeferred<Unit>()
        f.player.nextLoadGate = loadGate
        f.currentRef = ref("ep2")
        waitUntil { f.player.loadSuspended }

        // 新会话 load 在途期间到达的旧会话迟到 ErrorOccurred 不得污染新会话。
        f.player.triggerFatalError(PlayerError.PlaybackFailed("ep1 late load-window error"))
        waitForIdle()

        onNodeWithText("ep1 late load-window error").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()

        loadGate.complete(Unit)
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText("ep1 late load-window error").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        assertEquals(2, f.useCase.prepareCalls)
    }

    @Test
    fun bufferedOldSessionErrorAndReportingFailureAfterSwitchDoNotOverwriteNewSession() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        val completedReportGate = CompletableDeferred<Unit>()
        f.useCase.completedReportGate = completedReportGate
        f.useCase.failReportCompleted = true
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        // 让采集器挂起在 ep1 的 reportCompleted 上报调用中。
        f.player.completePlayback()
        waitUntil { f.useCase.completedReportSuspended }

        // 采集器挂起期间，ep1 发出错误（在 SharedFlow 中排队），随后用户切到 ep2 且 ep2 成功起播。
        f.player.triggerFatalError(PlayerError.PlaybackFailed("ep1 buffered fatal error"))
        f.currentRef = ref("ep2")
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        // 放行旧会话挂起的上报（返回 Failure），随后采集器继续消费排队的旧 ErrorOccurred。
        completedReportGate.complete(Unit)
        waitForIdle()

        onNodeWithText("ep1 report failed").assertDoesNotExist()
        onNodeWithText("ep1 buffered fatal error").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        assertEquals(PlayerState.Playing, f.player.state.value)
        assertEquals(2, f.useCase.prepareCalls)
    }

    @Test
    fun outgoingSessionStopAndCloseExceptionsDuringSwitchDoNotBlockNewEpisode() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        f.player.nextStopException = IllegalStateException("old stop exploded")
        f.useCase.nextCloseException = IllegalStateException("old close exploded")

        f.currentRef = ref("ep2")
        waitUntil { f.useCase.prepareCalls == 2 && f.player.state.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText("old stop exploded").assertDoesNotExist()
        onNodeWithText("old close exploded").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        assertEquals(PlayerState.Playing, f.player.state.value)
    }

    @Test
    fun activeSessionPrepareAndLoadExceptionsRouteToRecoveryBoundaryAndRetryRecovers() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.useCase.nextPrepareException = IllegalStateException("prepare exploded")
        setContent { f.Content() }
        waitForIdle()

        onNodeWithText("prepare exploded").assertExists()
        onNodeWithText(retryLabel).assertExists()
        onNodeWithText(exitLabel).assertExists()

        f.player.nextLoadException = IllegalStateException("load exploded")
        onNodeWithText(retryLabel).performClick()
        waitForIdle()

        onNodeWithText("prepare exploded").assertDoesNotExist()
        onNodeWithText("load exploded").assertExists()
        onNodeWithText(retryLabel).assertExists()
        onNodeWithText(exitLabel).assertExists()

        onNodeWithText(retryLabel).performClick()
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText("load exploded").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        assertEquals(3, f.useCase.prepareCalls)
        assertEquals(1, f.factory.created)
    }

    @Test
    fun supersededEpisodePrepareExceptionDoesNotOverwriteNewerEpisode() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        val ep2PrepareGate = CompletableDeferred<Unit>()
        f.useCase.nextPrepareGate = ep2PrepareGate
        f.useCase.nextPrepareNonCancellableException = IllegalStateException("ep2 late prepare boom")
        f.currentRef = ref("ep2")
        waitUntil { f.useCase.prepareSuspended }

        // 在 ep2 prepare 挂起时快速切到 ep3：ep3 正常起播，随后放行 ep2 抛出的非取消异常不得覆盖 ep3。
        f.currentRef = ref("ep3")
        waitUntil { f.useCase.prepareCalls == 3 && f.player.state.value == PlayerState.Playing }
        ep2PrepareGate.complete(Unit)
        waitForIdle()

        onNodeWithText("ep2 late prepare boom").assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        assertEquals(PlayerState.Playing, f.player.state.value)
    }

    @Test
    fun bufferedOldSessionErrorAfterNewSessionActiveDoesNotInvalidateAutoNextAndNewErrorRecoversAndExits() =
        runComposeUiTest {
            val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
            setContent { f.Content() }
            waitUntil { f.player.state.value == PlayerState.Playing }
            waitForIdle()

            // 旧会话 (ep1) 的错误事件已携带 ep1 的 sessionEpoch 进入可控缓冲区，尚未被采集器读取。
            val ep1Epoch = f.player.currentSessionEpoch
            val bufferedOldEvents = listOf(
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error, sessionEpoch = ep1Epoch),
                PlayerEvent.ErrorOccurred(
                    PlayerError.PlaybackFailed("ep1 buffered stale error"),
                    sessionEpoch = ep1Epoch,
                ),
            )

            // 切到 ep2 并等待新会话完全激活且进入播放。
            f.currentRef = ref("ep2")
            waitUntil { f.useCase.prepareCalls == 2 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            // 在 ep2 已激活播放后，释放缓冲区中迟到的 ep1 错误事件。
            bufferedOldEvents.forEach { f.player.injectBufferedEvent(it) }
            waitForIdle()

            // 旧错误不得污染 ep2 界面。
            onNodeWithText("ep1 buffered stale error").assertDoesNotExist()
            onNodeWithText(retryLabel).assertDoesNotExist()
            assertEquals(PlayerState.Playing, f.player.state.value)

            // 验证 ep2 会话未被旧错误作废：先让 ep2 自然播完，自动续播仍应切到 ep3。
            f.player.completePlayback()
            waitUntil { f.currentRef == ref("ep3") && f.useCase.prepareCalls == 3 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            // 再让新会话 (ep3) 自身真实报错：应正常进入恢复边界，且可重试与退出。
            f.player.triggerFatalError(PlayerError.PlaybackFailed("ep3 real playback error"))
            waitForIdle()

            onNodeWithText("ep3 real playback error").assertExists()
            onNodeWithText(retryLabel).assertExists()
            onNodeWithText(exitLabel).assertExists()

            onNodeWithText(retryLabel).performClick()
            waitUntil { f.useCase.prepareCalls == 4 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            onNodeWithText("ep3 real playback error").assertDoesNotExist()
            onNodeWithText(retryLabel).assertDoesNotExist()

            // 重试恢复后再次真实报错，点击退出可正常退出。
            f.player.triggerFatalError(PlayerError.PlaybackFailed("ep3 second real error"))
            waitForIdle()
            onNodeWithText("ep3 second real error").assertExists()
            onNodeWithText(exitLabel).assertExists().performClick()
            waitForIdle()
            assertEquals(1, f.exitCount)
        }

    @Test
    fun bufferedOldSessionErrorDrainedWhileNewSessionIsInErrorStateIsStillRejectedBeforeNewError() =
        runComposeUiTest {
            val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
            setContent { f.Content() }
            waitUntil { f.player.state.value == PlayerState.Playing }
            waitForIdle()

            // ep1 报错并携带 ep1 的 sessionEpoch 进入缓冲区（尚未被采集器消费）。
            val ep1Epoch = f.player.currentSessionEpoch
            val bufferedOldError = PlayerEvent.ErrorOccurred(
                PlayerError.PlaybackFailed("ep1 stale buffered error"),
                sessionEpoch = ep1Epoch,
            )

            // 切到 ep2 并等待新会话激活起播。
            f.currentRef = ref("ep2")
            waitUntil { f.useCase.prepareCalls == 2 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            // ep2 自身进入 Error 态（模拟后端状态已切 Error，但采集器先读到缓冲区中排在前面的 ep1 旧 ErrorOccurred）。
            f.player.enterErrorStateWithoutEmittingErrorEvent()
            f.player.injectBufferedEvent(bufferedOldError)
            waitForIdle()

            // 即使当前 player.state.value 已经是 PlayerState.Error，旧会话的 ErrorOccurred 仍不得冒充新会话错误展示。
            onNodeWithText("ep1 stale buffered error").assertDoesNotExist()
            onNodeWithText("ep2 real fatal error").assertDoesNotExist()

            // 随后真正属于 ep2 的 ErrorOccurred 到达：应展示 ep2 的真实错误，且可重试恢复与退出。
            f.player.emitErrorEventForCurrentSession(PlayerError.PlaybackFailed("ep2 real fatal error"))
            waitForIdle()

            onNodeWithText("ep2 real fatal error").assertExists()
            onNodeWithText(retryLabel).assertExists()
            onNodeWithText(exitLabel).assertExists()

            onNodeWithText(retryLabel).performClick()
            waitUntil { f.useCase.prepareCalls == 3 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            onNodeWithText("ep2 real fatal error").assertDoesNotExist()
            onNodeWithText(retryLabel).assertDoesNotExist()
        }

    @Test
    fun bufferedOldSessionPlaybackCompletedAfterNewSessionActiveDoesNotReportOrAutoNextAndNewCompletionRunsOnce() =
        runComposeUiTest {
            val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
            setContent { f.Content() }
            waitUntil { f.player.state.value == PlayerState.Playing }
            waitForIdle()

            // A (ep1) 的完成事件已进入可控缓冲区，滞留至 B (ep2) Active 后才被消费。
            // 同时覆盖携带旧 sessionEpoch 的事件与未打标（sessionEpoch == null）的旧完成事件。
            val ep1Epoch = f.player.currentSessionEpoch
            val bufferedOldCompletionEvents = listOf(
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Completed, sessionEpoch = ep1Epoch),
                PlayerEvent.PlaybackCompleted(sessionEpoch = ep1Epoch),
                PlayerEvent.PlaybackCompleted(sessionEpoch = null),
            )

            // 切到 B (ep2) 并等待新会话完全激活且进入播放。
            f.currentRef = ref("ep2")
            waitUntil { f.useCase.prepareCalls == 2 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            // 释放滞留在缓冲区中的 A 完成事件：B 不得收到错误的终态上报，也不得跳集。
            bufferedOldCompletionEvents.forEach { f.player.injectBufferedEvent(it) }
            waitForIdle()

            assertEquals(emptyList(), f.useCase.completedSessions)
            assertEquals(ref("ep2"), f.currentRef)
            assertEquals(emptyList(), f.episodeSwitchTargets)

            // 随后 B 自身自然播完：只上报完成一次、只切集到 ep3 一次。
            f.player.completePlayback()
            waitUntil { f.currentRef == ref("ep3") && f.useCase.prepareCalls == 3 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            assertEquals(listOf(PlaybackSessionId("session-ep2-2")), f.useCase.completedSessions.map { it.id })
            assertEquals(listOf(ref("ep3")), f.episodeSwitchTargets)
        }

    @Test
    fun bufferedOldSessionErrorStopLoadFailureAndProgressAfterNewSessionActiveDoNotPolluteNewSession() =
        runComposeUiTest {
            val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
            setContent { f.Content() }
            waitUntil { f.player.state.value == PlayerState.Playing }
            waitForIdle()

            val ep1Epoch = f.player.currentSessionEpoch

            // 切到 B (ep2) 并等待新会话完全激活且进入播放。
            f.currentRef = ref("ep2")
            waitUntil { f.useCase.prepareCalls == 2 && f.player.state.value == PlayerState.Playing }
            waitForIdle()
            val ep2Epoch = f.player.currentSessionEpoch

            val stoppedBefore = f.useCase.stoppedSessions.size
            val progressBefore = f.useCase.progressReports.size

            // 释放覆盖旧错误、stop、装载失败、进度/seek/暂停检查点/轨切换与未打标事件的滞留旧会话事件。
            listOf(
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped, sessionEpoch = ep1Epoch),
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Error, sessionEpoch = ep1Epoch),
                PlayerEvent.ErrorOccurred(
                    PlayerError.MediaLoadFailed("ep1 buffered load failure"),
                    sessionEpoch = ep1Epoch,
                ),
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error, sessionEpoch = ep1Epoch),
                PlayerEvent.ErrorOccurred(
                    PlayerError.PlaybackFailed("ep1 buffered playback error"),
                    sessionEpoch = ep1Epoch,
                ),
                PlayerEvent.PositionChanged(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(29.seconds, 30.seconds),
                    sessionEpoch = ep1Epoch,
                ),
                PlayerEvent.SeekCompleted(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(28.seconds, 30.seconds),
                    sessionEpoch = ep1Epoch,
                ),
                PlayerEvent.PauseCheckpoint(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(27.seconds, 30.seconds),
                    sessionEpoch = ep1Epoch,
                ),
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped, sessionEpoch = null),
                PlayerEvent.PositionChanged(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(26.seconds, 30.seconds),
                    sessionEpoch = null,
                ),
            ).forEach { f.player.injectBufferedEvent(it) }
            waitForIdle()

            // 旧会话的错误、stop、装载失败、进度事件均不得污染 B 的 UI、上报或自动续播资格。
            onNodeWithText("ep1 buffered load failure").assertDoesNotExist()
            onNodeWithText("ep1 buffered playback error").assertDoesNotExist()
            onNodeWithText(retryLabel).assertDoesNotExist()
            assertEquals(stoppedBefore, f.useCase.stoppedSessions.size)
            assertEquals(progressBefore, f.useCase.progressReports.size)
            assertEquals(emptyList(), f.useCase.completedSessions)
            assertEquals(ref("ep2"), f.currentRef)

            // B 自身的正常进度与自然播完事件应正常上报并触发一次续播到 ep3。
            f.player.injectBufferedEvent(
                PlayerEvent.SeekCompleted(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(15.seconds, 30.seconds),
                    sessionEpoch = ep2Epoch,
                ),
            )
            waitForIdle()
            assertTrue(
                f.useCase.progressReports.any { it.first.id == PlaybackSessionId("session-ep2-2") && it.second == 15.seconds },
                "B 自身的 SeekCompleted 进度应正常落盘上报",
            )

            f.player.completePlayback()
            waitUntil { f.currentRef == ref("ep3") && f.useCase.prepareCalls == 3 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            assertEquals(listOf(PlaybackSessionId("session-ep2-2")), f.useCase.completedSessions.map { it.id })
            assertEquals(listOf(ref("ep3")), f.episodeSwitchTargets)
        }

    /**
     * 生产等价路径复现与防回归：模拟尚未由 PR #19 统一接线的 Android 过渡态后端
     * （`currentSessionEpoch == null`，其余事件均携带 `sessionEpoch = null`）：
     * 1. 半接线状态（`currentSessionEpoch == null` 但 `PlaybackCompleted` 带非空 `sessionEpoch`）会被
     *    `PlayerSessionErrorGuard` 严格拒绝，既复现 `013e05fc` 在 `AndroidMediampMediaPlayer.kt:414` 引入的回归，
     *    也证明我们没有放宽守卫的严格校验；
     * 2. 修复为一致过渡态（`PlaybackCompleted(sessionEpoch = null)`）后，正常 `load → Playing → 自然播完`
     *    恰好上报一次完成并自动续播到下一集一次。
     */
    @Test
    fun unwiredTransitionalAndroidLikeBackendRejectsHalfWiredCompletionAndCompletesOnceWhenConsistent() =
        runComposeUiTest {
            val f = ErrorRecoveryFixture(
                mediaByRef = seriesMedias(),
                startRef = ref("ep1"),
                locked = false,
                exposeSessionEpoch = false,
            )
            setContent { f.Content() }
            waitUntil { f.useCase.prepareCalls == 1 && f.player.state.value == PlayerState.Playing }
            waitForIdle()
            assertEquals(null, f.player.currentSessionEpoch)

            // 1) 半接线回归复现：currentSessionEpoch == null 时，带非空 epoch 的 PlaybackCompleted 被严格拒绝。
            f.player.injectBufferedEvent(PlayerEvent.PlaybackCompleted(sessionEpoch = 1L))
            waitForIdle()
            assertEquals(emptyList(), f.useCase.completedSessions)
            assertEquals(ref("ep1"), f.currentRef)

            // 2) 一致过渡态（对应 AndroidMediampMediaPlayer.kt:414 改为 PlaybackCompleted()）：
            //    自然播完后恰好一次完成上报、一次自动续播至 ep2。
            f.player.completePlaybackAsUnwiredBackend()
            waitUntil { f.currentRef == ref("ep2") && f.useCase.prepareCalls == 2 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            assertEquals(listOf(PlaybackSessionId("session-ep1-1")), f.useCase.completedSessions.map { it.id })
            assertEquals(listOf(ref("ep2")), f.episodeSwitchTargets)
        }

    // ---------------------------------------------------------------- Fixtures

    private fun ref(id: String): MediaRef = MediaRef(ServerId("srv"), MediaId(id))

    private val seriesEpisodes = listOf(
        PlayerEpisode("ep1", "第一集"),
        PlayerEpisode("ep2", "第二集"),
        PlayerEpisode("ep3", "第三集"),
    )

    private fun seriesMedias(): Map<MediaRef, PlayerMedia> = mapOf(
        ref("ep1") to episodeMedia("ep1"),
        ref("ep2") to episodeMedia("ep2"),
        ref("ep3") to episodeMedia("ep3"),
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
        exposeSessionEpoch: Boolean = true,
    ) {
        val lockState = PlayerPageLockState().also { if (locked) it.lock() }
        val useCase = FakePlaybackUseCase(mediaByRef)
        val factory = FalliblePlayerFactory(exposeSessionEpoch = exposeSessionEpoch)
        var currentRef by mutableStateOf(startRef)
        var exitCount = 0
        val episodeSwitchTargets = mutableListOf<MediaRef>()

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
                onPlayEpisode = { target ->
                    episodeSwitchTargets += target
                    currentRef = target
                },
                videoSurface = { _, _ -> },
            )
        }
    }

    private class FalliblePlayerFactory(
        private val exposeSessionEpoch: Boolean = true,
    ) : MediaPlayerFactory {
        var created = 0
        var creationFailure: Throwable? = null
        var player: ComposeCanvasFakePlayer? = null

        override val capabilities = PlayerCapabilities()

        override suspend fun createPlayer(): MediaPlayer {
            created++
            creationFailure?.let { throw it }
            val instance = ComposeCanvasFakePlayer(exposeSessionEpoch = exposeSessionEpoch)
            player = instance
            return instance
        }
    }

    private class ComposeCanvasFakePlayer(
        private val delegate: FakeMediaPlayer = FakeMediaPlayer(),
        private val exposeSessionEpoch: Boolean = true,
    ) : MediaPlayer by delegate {
        override val currentSessionEpoch: Long?
            get() = if (exposeSessionEpoch) delegate.currentSessionEpoch else null

        override val capabilities = PlayerCapabilities(
            supportsSurfaceBinding = true,
            surfaceCapabilities = PlayerSurfaceCapabilities(
                supportedHosts = setOf(PlayerSurfaceHost.DesktopComposeCanvas),
                renderPaths = setOf(PlayerRenderPath.ComposeCanvas),
            ),
        )

        private val injectedEvents = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 32)
        private var suppressNextDelegateErrorEvent = false
        override val events: Flow<PlayerEvent> = merge(
            delegate.events.filter { event ->
                if (suppressNextDelegateErrorEvent && event is PlayerEvent.ErrorOccurred) {
                    suppressNextDelegateErrorEvent = false
                    false
                } else {
                    true
                }
            }.let { flow ->
                if (exposeSessionEpoch) {
                    flow
                } else {
                    flow.map { event -> event.withoutSessionEpoch() }
                }
            },
            injectedEvents,
        )

        var bindCount = 0
        var unbindCount = 0
        var nextLoadGate: CompletableDeferred<Unit>? = null
        var loadSuspended = false
        var nextLoadException: Throwable? = null
        var nextStopException: Throwable? = null

        override suspend fun load(
            media: PlayerMedia,
            startPosition: me.paxton.yanamix.videoplayer.api.PlayerPosition?,
        ): PlayerResult<Unit> {
            nextLoadException?.let { ex ->
                nextLoadException = null
                throw ex
            }
            nextLoadGate?.let { gate ->
                nextLoadGate = null
                loadSuspended = true
                try {
                    gate.await()
                } finally {
                    loadSuspended = false
                }
            }
            return delegate.load(media, startPosition)
        }

        override suspend fun stop(): PlayerResult<Unit> {
            nextStopException?.let { ex ->
                nextStopException = null
                throw ex
            }
            return delegate.stop()
        }

        override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> {
            bindCount++
            return delegate.bindSurface(request)
        }

        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> {
            unbindCount++
            return delegate.unbindSurface(handle)
        }

        fun triggerFatalError(error: PlayerError) = delegate.triggerFatalError(error)

        fun completePlayback() = delegate.completePlayback()

        fun completePlaybackAsUnwiredBackend() {
            delegate.completePlayback()
        }

        private fun PlayerEvent.withoutSessionEpoch(): PlayerEvent = when (this) {
            is PlayerEvent.StateChanged -> copy(sessionEpoch = null)
            is PlayerEvent.PlaybackCompleted -> copy(sessionEpoch = null)
            is PlayerEvent.ErrorOccurred -> copy(sessionEpoch = null)
            is PlayerEvent.PositionChanged -> copy(sessionEpoch = null)
            is PlayerEvent.SeekCompleted -> copy(sessionEpoch = null)
            is PlayerEvent.PauseCheckpoint -> copy(sessionEpoch = null)
            is PlayerEvent.TracksChanged -> copy(sessionEpoch = null)
            is PlayerEvent.BufferingChanged,
            is PlayerEvent.SourceChanged,
            is PlayerEvent.SurfaceChanged,
            PlayerEvent.FirstFrameRendered,
            is PlayerEvent.ActionFailed,
            is PlayerEvent.SpeedChanged,
            -> this
        }

        fun injectBufferedEvent(event: PlayerEvent) {
            injectedEvents.tryEmit(event)
        }

        fun enterErrorStateWithoutEmittingErrorEvent() {
            // 仅把底层状态推入 Error（抑制本次 delegate ErrorOccurred 发射），用于验证当新会话已处于 Error 状态时，
            // 先于新错误到达的旧会话缓冲 ErrorOccurred 不会仅凭 player.state == Error 被误认领。
            suppressNextDelegateErrorEvent = true
            delegate.triggerFatalError(PlayerError.PlaybackFailed("suppressed placeholder error"))
        }

        fun emitErrorEventForCurrentSession(error: PlayerError) {
            injectedEvents.tryEmit(
                PlayerEvent.ErrorOccurred(error, sessionEpoch = delegate.currentSessionEpoch),
            )
        }
    }

    private class FakePlaybackUseCase(
        private val mediaByRef: Map<MediaRef, PlayerMedia>,
    ) : PlaybackUseCase {
        var prepareCalls = 0
        var nextPrepareGate: CompletableDeferred<Unit>? = null
        var prepareSuspended = false
        var nextPrepareException: Throwable? = null
        var nextPrepareNonCancellableException: Throwable? = null
        var nextCloseException: Throwable? = null
        var completedReportGate: CompletableDeferred<Unit>? = null
        var completedReportSuspended = false
        var failReportCompleted = false
        val completedSessions = mutableListOf<PlaybackSessionRef>()
        val stoppedSessions = mutableListOf<PlaybackSessionRef>()
        val progressReports = mutableListOf<Pair<PlaybackSessionRef, kotlin.time.Duration>>()

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> {
            prepareCalls++
            nextPrepareException?.let { ex ->
                nextPrepareException = null
                throw ex
            }
            val gate = nextPrepareGate
            val nonCancellableEx = nextPrepareNonCancellableException
            if (gate != null) {
                nextPrepareGate = null
                nextPrepareNonCancellableException = null
                prepareSuspended = true
                try {
                    if (nonCancellableEx != null) {
                        withContext(NonCancellable) {
                            gate.await()
                        }
                        throw nonCancellableEx
                    } else {
                        gate.await()
                    }
                } finally {
                    prepareSuspended = false
                }
            }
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
        ): DomainResult<Unit> {
            progressReports += session to position
            return DomainResult.Success(Unit)
        }

        override suspend fun reportCompleted(
            session: PlaybackSessionRef,
            position: kotlin.time.Duration,
        ): DomainResult<Unit> {
            completedSessions += session
            completedReportGate?.let { gate ->
                completedReportGate = null
                completedReportSuspended = true
                try {
                    gate.await()
                } finally {
                    completedReportSuspended = false
                }
            }
            return if (failReportCompleted) {
                DomainResult.Failure(PlaybackError.ResolverFailure("ep1 report failed"))
            } else {
                DomainResult.Success(Unit)
            }
        }

        override suspend fun reportStopped(
            session: PlaybackSessionRef,
            position: kotlin.time.Duration,
        ): DomainResult<Unit> {
            stoppedSessions += session
            return DomainResult.Success(Unit)
        }

        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
            nextCloseException?.let { ex ->
                nextCloseException = null
                throw ex
            }
            return DomainResult.Success(Unit)
        }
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
