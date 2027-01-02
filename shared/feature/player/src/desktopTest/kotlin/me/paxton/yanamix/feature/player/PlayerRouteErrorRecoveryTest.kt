package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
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
import kotlinx.coroutines.runBlocking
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
import me.paxton.yanamix.domain.error.DomainError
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
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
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
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.PlayerFeedbackBannerDismissTag
import me.paxton.yanamix.ui.foundation.component.PlayerFeedbackBannerTag
import me.paxton.yanamix.ui.foundation.component.playerFeedbackSeverityIconTag
import me.paxton.yanamix.ui.foundation.i18n.presentPlayerErrorCode
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.videoplayer.api.PlayerErrorCode

@OptIn(ExperimentalTestApi::class)
class PlayerRouteErrorRecoveryTest {
    private val retryLabel = "重试"
    private val exitLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_exit_action)
    private val unlockLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_unlock)
    private val creationFallbackLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_creation_failed)
    private val playbackFailedLabel = presentPlayerErrorCode(PlayerErrorCode.PlaybackFailed)
    private val mediaLoadFailedLabel = presentPlayerErrorCode(PlayerErrorCode.MediaLoadFailed)
    private val invalidStateLabel = presentPlayerErrorCode(PlayerErrorCode.InvalidState)
    private val dismissNoticeLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_notice_dismiss)
    private val reportingFailedLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_reporting_failed)
    private val reportingNetworkFailedLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_reporting_network_failed)
    private val reportingAuthFailedLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_reporting_auth_failed)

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

        onNodeWithText(playbackFailedLabel).assertExists()
        onNodeWithText("ECONNRESET", substring = true).assertDoesNotExist()
        onNodeWithText("stream dropped", substring = true).assertDoesNotExist()
        onNodeWithText(retryLabel).assertExists()
        onNodeWithText(exitLabel).assertExists()

        onNodeWithText(retryLabel).performClick()
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText(playbackFailedLabel).assertDoesNotExist()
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

        onNodeWithText(resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_loading)).assertDoesNotExist()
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
        onNodeWithText(playbackFailedLabel).assertDoesNotExist()
        onNodeWithText(retryLabel).assertDoesNotExist()
        onNodeWithText(exitLabel).assertDoesNotExist()
        assertEquals(1, f.player.bindCount, "锁态中途错误不得重绑 surface")
        assertEquals(0, f.player.unbindCount, "锁态中途错误不得卸载 surface")

        onNodeWithContentDescription(unlockLabel).performClick()
        waitForIdle()

        assertFalse(f.lockState.isLocked)
        onNodeWithText(playbackFailedLabel).assertExists()
        onNodeWithText(retryLabel).assertExists()
        onNodeWithText(exitLabel).assertExists()

        onNodeWithText(retryLabel).performClick()
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText(playbackFailedLabel).assertDoesNotExist()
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
        onNodeWithText(playbackFailedLabel).assertExists()
        onNodeWithText(retryLabel).assertExists()

        f.currentRef = ref("ep2")
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        onNodeWithText(playbackFailedLabel).assertDoesNotExist()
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
        onNodeWithText(reportingFailedLabel).assertDoesNotExist()
        onNodeWithContentDescription(dismissNoticeLabel).assertDoesNotExist()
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

            onNodeWithText(playbackFailedLabel).assertExists()
            onNodeWithText(retryLabel).assertExists()
            onNodeWithText(exitLabel).assertExists()

            onNodeWithText(retryLabel).performClick()
            waitUntil { f.useCase.prepareCalls == 4 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            onNodeWithText(playbackFailedLabel).assertDoesNotExist()
            onNodeWithText(retryLabel).assertDoesNotExist()

            // 重试恢复后再次真实报错，点击退出可正常退出。
            f.player.triggerFatalError(PlayerError.PlaybackFailed("ep3 second real error"))
            waitForIdle()
            onNodeWithText(playbackFailedLabel).assertExists()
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
                PlayerError.BackendFailure("ep1 stale buffered error"),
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
            onNodeWithText(presentPlayerErrorCode(PlayerErrorCode.BackendFailure)).assertDoesNotExist()
            onNodeWithText(mediaLoadFailedLabel).assertDoesNotExist()

            // 随后真正属于 ep2 的 ErrorOccurred 到达：应展示 ep2 的真实错误，且可重试恢复与退出。
            f.player.emitErrorEventForCurrentSession(PlayerError.MediaLoadFailed("ep2 real fatal error"))
            waitForIdle()

            onNodeWithText(mediaLoadFailedLabel).assertExists()
            onNodeWithText(retryLabel).assertExists()
            onNodeWithText(exitLabel).assertExists()

            onNodeWithText(retryLabel).performClick()
            waitUntil { f.useCase.prepareCalls == 3 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            onNodeWithText(mediaLoadFailedLabel).assertDoesNotExist()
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

    @Test
    fun sameEpisodeSourceSwitchHandsOffEpochAndAcceptsNewSourceProgressAndCompletion() = runComposeUiTest {
        val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
        val ep1WithTwoSources = episodeMedia("ep1").copy(
            sources = listOf(
                PlayerMediaSource(
                    id = "src-ep1-primary",
                    uri = "fake://ep1/primary",
                    tracks = PlayerTracks(
                        video = listOf(PlayerVideoTrack("v-a", "h264", width = 1920, height = 1080, title = "PrimaryVersion")),
                    ),
                ),
                PlayerMediaSource(
                    id = "src-ep1-alt",
                    uri = "fake://ep1/alt",
                    tracks = PlayerTracks(
                        video = listOf(PlayerVideoTrack("v-b", "hevc", width = 3840, height = 2160, title = "AltVersion")),
                    ),
                ),
            ),
        )
        val medias = seriesMedias() + (ref("ep1") to ep1WithTwoSources)
        val f = ErrorRecoveryFixture(medias, startRef = ref("ep1"), locked = false, reloadOnSelectSource = true)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epochA = checkNotNull(f.player.currentSessionEpoch)

        // 通过真实版本菜单切到同一集的第二个播放源（后端按 Android/Desktop 语义整体重载并递增 epoch）。
        onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText("AltVersion").assertExists().performClick()
        waitUntil { (f.player.currentSessionEpoch ?: 0L) > epochA && f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epochB = checkNotNull(f.player.currentSessionEpoch)
        assertTrue(epochB > epochA, "换源必须产生新的单调递增 epoch")

        // 旧源 A 迟到事件（进度、错误、完成）不得污染新源 B。
        f.player.injectBufferedEvent(
            PlayerEvent.PositionChanged(
                me.paxton.yanamix.videoplayer.api.PlayerPosition(29.seconds, 30.seconds),
                sessionEpoch = epochA,
            ),
        )
        f.player.injectBufferedEvent(
            PlayerEvent.ErrorOccurred(PlayerError.PlaybackFailed("stale source A error"), sessionEpoch = epochA),
        )
        f.player.injectBufferedEvent(PlayerEvent.PlaybackCompleted(sessionEpoch = epochA))
        waitForIdle()
        onNodeWithText("stale source A error").assertDoesNotExist()
        assertTrue(f.useCase.completedSessions.isEmpty(), "旧源迟到完成不得上报或跳集")
        assertTrue(f.episodeSwitchTargets.isEmpty())

        // 新源 B 的合法进度与自然播完必须被接受，且不改变同一集服务器上报契约（不重建会话、不误报 stop）。
        f.player.injectBufferedEvent(
            PlayerEvent.PositionChanged(
                me.paxton.yanamix.videoplayer.api.PlayerPosition(18.seconds, 30.seconds),
                sessionEpoch = epochB,
            ),
        )
        waitUntil { f.useCase.progressReports.any { it.second == 18.seconds } }
        assertTrue(f.useCase.stoppedSessions.isEmpty(), "同集换源不得误报旧会话 stop")
        assertEquals(1, f.useCase.prepareCalls, "同集换源不得重新 prepare 新播放会话")

        f.player.completePlayback()
        waitUntil { f.currentRef == ref("ep2") && f.useCase.prepareCalls == 2 }
        waitForIdle()
        assertEquals(listOf(PlaybackSessionId("session-ep1-1")), f.useCase.completedSessions.map { it.id })
        assertEquals(listOf(ref("ep2")), f.episodeSwitchTargets)
    }

    @Test
    fun sameEpisodeSourceSwitchPrecheckFailureKeepsPreviousSourceActiveWithoutFatalBoundary() = runComposeUiTest {
        val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
        val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
        val f = ErrorRecoveryFixture(medias, startRef = ref("ep1"), locked = false, reloadOnSelectSource = true)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epochA = checkNotNull(f.player.currentSessionEpoch)

        // 切源前置校验失败（动作级失败，未进入重载）：不替换视频为 fatal ErrorState，旧源 A 保持有效。
        f.player.nextSelectSourcePrecheckFailure = PlayerError.InvalidState("source unavailable")
        onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText("AltVersion").assertExists().performClick()
        waitForIdle()

        assertEquals(epochA, f.player.currentSessionEpoch, "前置校验失败不得递增会话 epoch")
        onNodeWithText(invalidStateLabel).assertExists()
        onNodeWithText("source unavailable", substring = true).assertDoesNotExist()
        onNodeWithText("重试").assertDoesNotExist()
        assertEquals(PlayerState.Playing, f.player.state.value)

        // 旧源 A 仍继续接受合法进度并正常完成续播。
        f.player.injectBufferedEvent(
            PlayerEvent.PositionChanged(
                me.paxton.yanamix.videoplayer.api.PlayerPosition(15.seconds, 30.seconds),
                sessionEpoch = epochA,
            ),
        )
        waitUntil { f.useCase.progressReports.any { it.second == 15.seconds } }
        f.player.completePlayback()
        waitUntil { f.currentRef == ref("ep2") && f.useCase.prepareCalls == 2 }
        waitForIdle()
        assertEquals(listOf(PlaybackSessionId("session-ep1-1")), f.useCase.completedSessions.map { it.id })
    }

    @Test
    fun sameEpisodeSourceSwitchReloadFailureRoutesToErrorBoundaryAndAllowsRetry() = runComposeUiTest {
        val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
        val exitLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_exit)
        val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
        val f = ErrorRecoveryFixture(medias, startRef = ref("ep1"), locked = false, reloadOnSelectSource = true)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epochA = checkNotNull(f.player.currentSessionEpoch)

        // 切源已进入真实重载后失败（致命失败）：进入恢复边界（重试 + 退出），且旧源迟到完成不会误跳集。
        f.player.nextSelectSourceReloadFailure = PlayerError.MediaLoadFailed("4K stream failed")
        onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText("AltVersion").assertExists().performClick()
        waitUntil { (f.player.currentSessionEpoch ?: 0L) > epochA && f.player.state.value == PlayerState.Error }
        waitForIdle()

        onNodeWithText(mediaLoadFailedLabel).assertExists()
        onNodeWithText("4K stream failed", substring = true).assertDoesNotExist()
        onNodeWithText("重试").assertExists()
        onNodeWithText(exitLabel).assertExists()

        // 失败态下旧源 A 的迟到完成不得误跳集。
        f.player.injectBufferedEvent(PlayerEvent.PlaybackCompleted(sessionEpoch = epochA))
        waitForIdle()
        assertTrue(f.useCase.completedSessions.isEmpty())
        assertTrue(f.episodeSwitchTargets.isEmpty())

        // 点击重试可干净重载并恢复播放。
        onNodeWithText("重试").performClick()
        waitUntil { f.useCase.prepareCalls == 2 && f.player.state.value == PlayerState.Playing }
        waitForIdle()
        onNodeWithText(mediaLoadFailedLabel).assertDoesNotExist()
    }

    @Test
    fun sameEpisodeSourceSwitchMidPlaybackFatalErrorRoutesToErrorBoundary() = runComposeUiTest {
        val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
        val exitLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_exit)
        val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
        val f = ErrorRecoveryFixture(medias, startRef = ref("ep1"), locked = false, reloadOnSelectSource = true)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epochA = checkNotNull(f.player.currentSessionEpoch)

        onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText("AltVersion").assertExists().performClick()
        waitUntil { (f.player.currentSessionEpoch ?: 0L) > epochA && f.player.state.value == PlayerState.Playing }
        waitForIdle()

        // 换源成功后，新源 B 播放中致命错误必须被 PlayerRoute 接管到恢复边界（重试 + 退出）。
        f.player.triggerFatalError(PlayerError.PlaybackFailed("source B fatal"))
        waitForIdle()
        onNodeWithText(playbackFailedLabel).assertExists()
        onNodeWithText("重试").assertExists()
        onNodeWithText(exitLabel).assertExists()

        onNodeWithText("重试").performClick()
        waitUntil { f.useCase.prepareCalls == 2 && f.player.state.value == PlayerState.Playing }
        waitForIdle()
        onNodeWithText(playbackFailedLabel).assertDoesNotExist()
    }

    @Test
    fun unapprovedArbitraryLargerEpochIsRejectedWithoutControlledSourceSwitch() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false, reloadOnSelectSource = true)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epochA = checkNotNull(f.player.currentSessionEpoch)
        val rogueEpoch = epochA + 10L

        // 未经过受控换源/切集交接时，任意更大的 epoch 都必须被严格拒绝，不得自动放行。
        f.player.injectBufferedEvent(
            PlayerEvent.PositionChanged(
                me.paxton.yanamix.videoplayer.api.PlayerPosition(25.seconds, 30.seconds),
                sessionEpoch = rogueEpoch,
            ),
        )
        f.player.injectBufferedEvent(
            PlayerEvent.ErrorOccurred(PlayerError.PlaybackFailed("rogue epoch error"), sessionEpoch = rogueEpoch),
        )
        f.player.injectBufferedEvent(PlayerEvent.PlaybackCompleted(sessionEpoch = rogueEpoch))
        waitForIdle()

        assertTrue(f.useCase.progressReports.none { it.second == 25.seconds }, "未授权更大 epoch 的进度必须被拒绝")
        onNodeWithText("rogue epoch error").assertDoesNotExist()
        assertTrue(f.useCase.completedSessions.isEmpty(), "未授权更大 epoch 的完成不得上报或跳集")
        assertTrue(f.episodeSwitchTargets.isEmpty())
    }

    @Test
    fun staleLoadingEventAfterNewEpisodeActiveDoesNotClearOrRefetchNewEpisodeDanmaku() = runComposeUiTest {
        // DanmakuHost 在开启且播放时会持续逐帧推进动画，因此关闭 autoAdvance 并显式推进帧避免 waitForIdle 永久等待。
        mainClock.autoAdvance = false
        val danmakuUseCase = RecordingDanmakuUseCase()
        val f = ErrorRecoveryFixture(
            mediaByRef = seriesMedias(),
            startRef = ref("ep1"),
            locked = false,
            danmakuUseCase = danmakuUseCase,
            danmakuEnabled = true,
        )
        setContent { f.Content() }
        waitUntil {
            mainClock.advanceTimeByFrame()
            f.factory.player?.state?.value == PlayerState.Playing && danmakuUseCase.resolveCalls == 1
        }
        val ep1Epoch = checkNotNull(f.player.currentSessionEpoch)

        // 切到 ep2 并等待 ep2 播放且弹幕装载完成。
        f.currentRef = ref("ep2")
        waitUntil {
            mainClock.advanceTimeByFrame()
            f.player.state.value == PlayerState.Playing &&
                (f.player.currentSessionEpoch ?: 0L) > ep1Epoch
        }
        repeat(5) { mainClock.advanceTimeByFrame() }
        val ep2Epoch = checkNotNull(f.player.currentSessionEpoch)
        val resolveCallsAfterEp2Active = danmakuUseCase.resolveCalls
        assertTrue(resolveCallsAfterEp2Active >= 2, "前置：ep2 弹幕已装载")

        // ep2 生效后释放 ep1 的迟到 Loading 与 SeekCompleted：弹幕加载器不得被清空并重拉。
        f.player.injectBufferedEvent(
            PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Loading, sessionEpoch = ep1Epoch),
        )
        f.player.injectBufferedEvent(
            PlayerEvent.SeekCompleted(
                me.paxton.yanamix.videoplayer.api.PlayerPosition(25.seconds, 30.seconds),
                sessionEpoch = ep1Epoch,
            ),
        )
        repeat(5) { mainClock.advanceTimeByFrame() }

        assertEquals(
            resolveCallsAfterEp2Active,
            danmakuUseCase.resolveCalls,
            "旧集 ep1 的迟到 Loading 不得清空 ep2 弹幕并触发重拉",
        )

        // 对照：ep2 自身的合法 Loading 仍照常触发重拉。
        f.player.injectBufferedEvent(
            PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Loading, sessionEpoch = ep2Epoch),
        )
        waitUntil {
            mainClock.advanceTimeByFrame()
            danmakuUseCase.resolveCalls == resolveCallsAfterEp2Active + 1
        }
    }

    @Test
    fun delayedOldSourceCompletionSuccessAfterSameEpisodeSourceSwitchDoesNotAutoNextOrAllowNoopAutoNext() =
        runComposeUiTest {
            val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
            val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
            val f = ErrorRecoveryFixture(medias, startRef = ref("ep1"), locked = false, reloadOnSelectSource = true)
            setContent { f.Content() }
            waitUntil { f.player.state.value == PlayerState.Playing }
            waitForIdle()
            val epochA = checkNotNull(f.player.currentSessionEpoch)

            // 1) A 触发自然完成，完成上报在途挂起。
            val reportGate = CompletableDeferred<Unit>()
            f.useCase.completedReportGate = reportGate
            f.player.completePlayback()
            waitUntil { f.useCase.completedReportSuspended }

            // 2) 在途期间通过真实「版本」菜单同集换源到 B，等 epoch 推进、B 起播且未重走 prepare。
            onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
            waitForIdle()
            onNodeWithText("AltVersion").assertExists().performClick()
            waitUntil { (f.player.currentSessionEpoch ?: 0L) > epochA && f.player.state.value == PlayerState.Playing }
            waitForIdle()
            assertEquals(1, f.useCase.prepareCalls, "同集换源不得重新 prepare")
            assertTrue(f.useCase.stoppedSessions.isEmpty(), "同集换源不得伪造 stop")

            // 3) 放行旧源 A 的完成上报成功回执：不得触发自动续播跳到 ep2。
            reportGate.complete(Unit)
            waitUntil { !f.useCase.completedReportSuspended }
            waitForIdle()
            assertTrue(f.episodeSwitchTargets.isEmpty(), "旧源 A 的迟到完成成功回执不得控制新源 B 跳集")
            assertEquals(ref("ep1"), f.currentRef)

            // 4) B 后续即便触发完成，由于同一会话桥已进入终态上报，不得凭 no-op Success 放行续播。
            f.player.completePlayback()
            waitForIdle()
            assertTrue(f.episodeSwitchTargets.isEmpty(), "不得凭 no-op Success 放行自动续播")
            assertEquals(ref("ep1"), f.currentRef)
        }

    @Test
    fun delayedOldSourceCompletionFailureAfterSameEpisodeSourceSwitchDoesNotPolluteNewSourceUi() =
        runComposeUiTest {
            val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
            val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
            val f = ErrorRecoveryFixture(medias, startRef = ref("ep1"), locked = false, reloadOnSelectSource = true)
            setContent { f.Content() }
            waitUntil { f.player.state.value == PlayerState.Playing }
            waitForIdle()
            val epochA = checkNotNull(f.player.currentSessionEpoch)

            // 1) A 触发自然完成，完成上报在途挂起且最终返回 Failure。
            val reportGate = CompletableDeferred<Unit>()
            f.useCase.completedReportGate = reportGate
            f.useCase.failReportCompleted = true
            f.player.completePlayback()
            waitUntil { f.useCase.completedReportSuspended }

            // 2) 通过真实「版本」菜单同集换源到 B。
            onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
            waitForIdle()
            onNodeWithText("AltVersion").assertExists().performClick()
            waitUntil { (f.player.currentSessionEpoch ?: 0L) > epochA && f.player.state.value == PlayerState.Playing }
            waitForIdle()
            assertEquals(1, f.useCase.prepareCalls)
            assertTrue(f.useCase.stoppedSessions.isEmpty())

            // 3) 放行旧源 A 的完成上报失败回执：不得在 B 页面弹出错误覆盖层，也不得触发跳集。
            reportGate.complete(Unit)
            waitUntil { !f.useCase.completedReportSuspended }
            waitForIdle()
            onNodeWithText("ep1 report failed").assertDoesNotExist()
            onNodeWithText(retryLabel).assertDoesNotExist()
            onNodeWithText(reportingFailedLabel).assertDoesNotExist()
            onNodeWithContentDescription(dismissNoticeLabel).assertDoesNotExist()
            assertTrue(f.episodeSwitchTargets.isEmpty())
            assertEquals(ref("ep1"), f.currentRef)
        }

    @Test
    fun delayedOldSourceProgressFailureAfterSameEpisodeSourceSwitchDoesNotPolluteNewSourceAndNewSourceCompletes() =
        runComposeUiTest {
            val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
            val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
            val f = ErrorRecoveryFixture(medias, startRef = ref("ep1"), locked = false, reloadOnSelectSource = true)
            setContent { f.Content() }
            waitUntil { f.player.state.value == PlayerState.Playing }
            waitForIdle()
            val epochA = checkNotNull(f.player.currentSessionEpoch)

            // 1) 仅对 A 的 17s 进度挂起，并返回 Failure。
            val progressGate = CompletableDeferred<Unit>()
            f.useCase.progressReportGatePosition = 17.seconds
            f.useCase.progressReportGate = progressGate
            f.useCase.progressReportFailureMessage = "old source progress failed"
            f.player.injectBufferedEvent(
                PlayerEvent.PositionChanged(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(17.seconds, 30.seconds),
                    sessionEpoch = epochA,
                ),
            )
            waitUntil { f.useCase.progressReportSuspended }

            // 2) 通过真实「版本」菜单同集换源到 B，等 epoch 推进且 B 起播。
            onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
            waitForIdle()
            onNodeWithText("AltVersion").assertExists().performClick()
            waitUntil { (f.player.currentSessionEpoch ?: 0L) > epochA && f.player.state.value == PlayerState.Playing }
            waitForIdle()
            val epochB = checkNotNull(f.player.currentSessionEpoch)
            assertEquals(1, f.useCase.prepareCalls)
            assertTrue(f.useCase.stoppedSessions.isEmpty())

            // 3) 放行旧源 A 的 17s 进度失败回执：不得污染 B 的 UI。
            progressGate.complete(Unit)
            waitUntil { !f.useCase.progressReportSuspended }
            waitForIdle()
            onNodeWithText("old source progress failed").assertDoesNotExist()
            onNodeWithText(retryLabel).assertDoesNotExist()
            onNodeWithText(reportingFailedLabel).assertDoesNotExist()
            onNodeWithContentDescription(dismissNoticeLabel).assertDoesNotExist()

            // 4) B 的后续合法进度及自身自然完成仍完整有效并续播至 ep2。
            f.player.injectBufferedEvent(
                PlayerEvent.PositionChanged(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(21.seconds, 30.seconds),
                    sessionEpoch = epochB,
                ),
            )
            waitUntil { f.useCase.progressReports.any { it.second == 21.seconds } }
            f.player.completePlayback()
            waitUntil { f.currentRef == ref("ep2") && f.useCase.prepareCalls == 2 }
            waitForIdle()
            assertEquals(listOf(ref("ep2")), f.episodeSwitchTargets)
            assertEquals(listOf(PlaybackSessionId("session-ep1-1")), f.useCase.completedSessions.map { it.id })
        }

    @Test
    fun futureEpochDuringLoadIsRejectedForProgressCompletionAndTracksWhileRealLoadStillSucceeds() =
        runComposeUiTest {
            val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
            setContent { f.Content() }
            waitUntil { f.player.state.value == PlayerState.Playing }
            waitForIdle()
            val epochA = checkNotNull(f.player.currentSessionEpoch)

            // 切到 ep2 并在 load() 推进后端 epoch 前挂起。
            val loadGate = CompletableDeferred<Unit>()
            f.player.nextLoadGate = loadGate
            f.currentRef = ref("ep2")
            waitUntil { f.player.loadSuspended }
            assertEquals(epochA, f.player.currentSessionEpoch, "前置：后端尚未推进 epoch")

            val rogueEpoch = epochA + 10L
            f.player.injectBufferedEvent(
                PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing, sessionEpoch = rogueEpoch),
            )
            f.player.injectBufferedEvent(
                PlayerEvent.PositionChanged(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(27.seconds, 30.seconds),
                    sessionEpoch = rogueEpoch,
                ),
            )
            f.player.injectBufferedEvent(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = me.paxton.yanamix.videoplayer.api.SelectedTrackState(audioTrackId = "rogue-a"),
                    origin = me.paxton.yanamix.videoplayer.api.TrackChangeOrigin.User,
                    sessionEpoch = rogueEpoch,
                ),
            )
            f.player.injectBufferedEvent(PlayerEvent.PlaybackCompleted(sessionEpoch = rogueEpoch))
            waitForIdle()

            assertTrue(
                f.useCase.progressReports.none { it.second == 27.seconds },
                "Loading 阶段与实际后端不匹配的未来 epoch 进度必须被拒绝，实际=${f.useCase.progressReports}",
            )
            assertTrue(f.useCase.completedSessions.isEmpty(), "Loading 阶段未来 epoch 的完成必须被拒绝")
            assertTrue(f.episodeSwitchTargets.isEmpty(), "Loading 阶段未来 epoch 不得触发自动续播")
            assertTrue(f.trackRepo.writes.isEmpty(), "Loading 阶段未来 epoch 的用户选轨不得持久化")

            // 放行真实 load：ep2 自身正常推进 epoch 并起播。
            loadGate.complete(Unit)
            waitUntil { (f.player.currentSessionEpoch ?: 0L) > epochA && f.player.state.value == PlayerState.Playing }
            waitForIdle()
            val epochEp2 = checkNotNull(f.player.currentSessionEpoch)
            f.player.injectBufferedEvent(
                PlayerEvent.PositionChanged(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(11.seconds, 30.seconds),
                    sessionEpoch = epochEp2,
                ),
            )
            waitUntil { f.useCase.progressReports.any { it.second == 11.seconds } }
        }

    @Test
    fun dualNullTransitionalBackendRejectsDelayedOldSourceProgressFailureAfterControlledSourceSwitch() =
        runComposeUiTest {
            val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
            val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
            val f = ErrorRecoveryFixture(
                medias,
                startRef = ref("ep1"),
                locked = false,
                exposeSessionEpoch = false,
                reloadOnSelectSource = true,
            )
            setContent { f.Content() }
            waitUntil { f.player.state.value == PlayerState.Playing }
            waitForIdle()
            assertEquals(null, f.player.currentSessionEpoch, "前置：双 null 过渡后端不透出 epoch")

            // 1) 挂起旧源 A 的 17s 进度上报，返回 Failure。
            val progressGate = CompletableDeferred<Unit>()
            f.useCase.progressReportGatePosition = 17.seconds
            f.useCase.progressReportGate = progressGate
            f.useCase.progressReportFailureMessage = "dual-null old source failed"
            f.player.injectBufferedEvent(
                PlayerEvent.PositionChanged(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(17.seconds, 30.seconds),
                    sessionEpoch = null,
                ),
            )
            waitUntil { f.useCase.progressReportSuspended }

            // 2) 通过真实「版本」菜单同集换源到 B。
            onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
            waitForIdle()
            onNodeWithText("AltVersion").assertExists().performClick()
            waitUntil { f.player.selectSourceSuccessCount == 1 && f.player.state.value == PlayerState.Playing }
            waitForIdle()

            // 3) 放行旧源 A 的失败回执：即使在双 null 过渡后端下，也不得污染 B 的 UI。
            progressGate.complete(Unit)
            waitUntil { !f.useCase.progressReportSuspended }
            waitForIdle()
            onNodeWithText("dual-null old source failed").assertDoesNotExist()
            onNodeWithText(retryLabel).assertDoesNotExist()
            onNodeWithText(reportingFailedLabel).assertDoesNotExist()
            onNodeWithContentDescription(dismissNoticeLabel).assertDoesNotExist()

            // 4) B 后续进度与自然完成照常生效。
            f.player.injectBufferedEvent(
                PlayerEvent.PositionChanged(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(22.seconds, 30.seconds),
                    sessionEpoch = null,
                ),
            )
            waitUntil { f.useCase.progressReports.any { it.second == 22.seconds } }
            f.player.completePlaybackAsUnwiredBackend()
            waitUntil { f.currentRef == ref("ep2") && f.useCase.prepareCalls == 2 }
            waitForIdle()
            assertEquals(listOf(ref("ep2")), f.episodeSwitchTargets)
        }

    @Test
    fun sourceSwitchPrecheckFailurePreservesOriginSourceInFlightCompletionQualification() = runComposeUiTest {
        val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
        val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
        val f = ErrorRecoveryFixture(medias, startRef = ref("ep1"), locked = false, reloadOnSelectSource = true)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epochA = checkNotNull(f.player.currentSessionEpoch)

        // 1) A 发起完成上报并挂起。
        val reportGate = CompletableDeferred<Unit>()
        f.useCase.completedReportGate = reportGate
        f.player.completePlayback()
        waitUntil { f.useCase.completedReportSuspended }

        // 2) 尝试换源但在前置校验阶段失败（未触发后端重载，epoch 保持 A）。
        f.player.nextSelectSourcePrecheckFailure = PlayerError.InvalidState("precheck blocked")
        onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText("AltVersion").assertExists().performClick()
        waitForIdle()
        assertEquals(epochA, f.player.currentSessionEpoch)
        onNodeWithText(invalidStateLabel).assertExists()
        onNodeWithText("precheck blocked", substring = true).assertDoesNotExist()

        // 3) 放行原源 A 的完成上报成功回执：前置校验失败保留原源资格，应正常续播至 ep2。
        reportGate.complete(Unit)
        waitUntil { f.currentRef == ref("ep2") && f.useCase.prepareCalls == 2 }
        waitForIdle()
        assertEquals(listOf(ref("ep2")), f.episodeSwitchTargets)
    }

    @Test
    fun legitimateNewSourceEventsBeforeLoadReturnsAreAcceptedDuringLoading() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epochA = checkNotNull(f.player.currentSessionEpoch)

        // 切到 ep2，并在 delegate.load() 已推进后端 epoch 至 B 后、load() 返回前挂起。
        val postDelegateLoadGate = CompletableDeferred<Unit>()
        f.player.nextPostDelegateLoadGate = postDelegateLoadGate
        f.currentRef = ref("ep2")
        waitUntil { f.player.postDelegateLoadSuspended }
        val epochB = checkNotNull(f.player.currentSessionEpoch)
        assertTrue(epochB > epochA, "前置：后端已推进到 ep2 的新 epoch，但 load() 尚未返回")

        // 在 Loading 阶段（load() 返回前）注入合法新源 epochB 的 Playing、进度与首帧事件，均应被接受。
        f.player.injectBufferedEvent(
            PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing, sessionEpoch = epochB),
        )
        f.player.injectBufferedEvent(PlayerEvent.FirstFrameRendered(sessionEpoch = epochB))
        f.player.injectBufferedEvent(
            PlayerEvent.PositionChanged(
                me.paxton.yanamix.videoplayer.api.PlayerPosition(14.seconds, 30.seconds),
                sessionEpoch = epochB,
            ),
        )
        waitUntil { f.useCase.progressReports.any { it.second == 14.seconds } }

        postDelegateLoadGate.complete(Unit)
        waitUntil { !f.player.postDelegateLoadSuspended }
        waitForIdle()
        assertEquals(PlayerState.Playing, f.player.state.value)
    }

    @Test
    fun queuedOldSourceCompletionBehindSlowInFlightEventIsDroppedAfterSameEpisodeSourceSwitch() = runComposeUiTest {
        val sourceMenuLabel = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_source)
        val medias = seriesMedias() + (ref("ep1") to episodeMediaWithTwoSources("ep1"))
        val f = ErrorRecoveryFixture(medias, startRef = ref("ep1"), locked = false, reloadOnSelectSource = true)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epochA = checkNotNull(f.player.currentSessionEpoch)

        // 1) 让旧源 A 的一条进度上报卡在慢网络上，随后在同一队列中入队一条旧源 A 的 PlaybackCompleted。
        val progressGate = CompletableDeferred<Unit>()
        f.useCase.progressReportGatePosition = 12.seconds
        f.useCase.progressReportGate = progressGate
        f.player.injectBufferedEvent(
            PlayerEvent.PositionChanged(
                me.paxton.yanamix.videoplayer.api.PlayerPosition(12.seconds, 30.seconds),
                sessionEpoch = epochA,
            ),
        )
        waitUntil { f.useCase.progressReportSuspended }
        f.player.injectBufferedEvent(PlayerEvent.PlaybackCompleted(sessionEpoch = epochA))
        waitForIdle()

        // 2) 在旧源 A 仍占着 worker 期间完成同集换源 A -> B。
        onNodeWithContentDescription(sourceMenuLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText("AltVersion").assertExists().performClick()
        waitUntil { f.player.selectSourceSuccessCount == 1 && f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epochB = checkNotNull(f.player.currentSessionEpoch)
        assertTrue(epochB > epochA)

        // 3) 放行旧源 A 的慢网络进度：排在后面的旧源 A PlaybackCompleted 必须被丢弃，
        //    不得上报 completed、不得消费 terminalReported，也不得触发自动续播。
        progressGate.complete(Unit)
        waitUntil { !f.useCase.progressReportSuspended }
        waitForIdle()
        assertTrue(f.useCase.completedSessions.isEmpty(), "已入队的旧源 PlaybackCompleted 不得在换源后执行上报")
        assertTrue(f.episodeSwitchTargets.isEmpty(), "已入队的旧源 PlaybackCompleted 不得触发新源自动续播")
        assertEquals(ref("ep1"), f.currentRef)

        // 4) 新源 B 自然播完后仍可正常上报并触发自动续播（证明 terminalReported 未被旧源误消耗）。
        f.player.completePlayback()
        waitUntil { f.currentRef == ref("ep2") && f.useCase.prepareCalls == 2 }
        waitForIdle()
        assertEquals(1, f.useCase.completedSessions.size)
        assertEquals(listOf(ref("ep2")), f.episodeSwitchTargets)
    }

    @Test
    fun reportStartedNetworkFailureKeepsPlayerMountedShowsDismissibleNoticeLogsWarningAndContinuesOfflineReporting() =
        runComposeUiTest {
            val logger = RecordingAppLogger()
            val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false, appLogger = logger)
            f.useCase.startReportFailure = PlaybackError.NetworkFailure("SocketTimeoutException: raw host 10.0.0.1")
            setContent { f.Content() }
            waitUntil { f.player.state.value == PlayerState.Playing }
            waitForIdle()

            // VideoPlayerUi stays mounted; fatal ErrorState is NOT rendered; raw exception details are stripped.
            assertEquals(1, f.player.bindCount)
            assertEquals(0, f.player.unbindCount, "reportStarted 失败不得卸载 VideoPlayerUi")
            assertEquals(PlayerState.Playing, f.player.state.value)
            onNodeWithText(retryLabel).assertDoesNotExist()
            onNodeWithText("SocketTimeoutException: raw host 10.0.0.1").assertDoesNotExist()
            onAllNodesWithText(reportingNetworkFailedLabel).assertCountEquals(1)
            onAllNodesWithTag(PlayerFeedbackBannerTag).assertCountEquals(1)
            onNodeWithTag(
                playerFeedbackSeverityIconTag(AppSnackbarSeverity.Warning),
                useUnmergedTree = true,
            ).assertExists()

            // Structured warning logged through appLogger with Playback domain.
            assertTrue(
                logger.entries.any { entry ->
                    entry.level == LogLevel.Warning &&
                        entry.tag == "PlayerRoute" &&
                        entry.context?.domain == LogDomain.Playback &&
                        entry.message.contains("StateChanged(Playing)") &&
                        entry.message.contains("NetworkFailure")
                },
                "应通过 appLogger 记录结构化 Warning 日志，实际=${logger.entries}",
            )

            // Offline progress and stop reporting continue normally after reportStarted fails.
            val epoch = checkNotNull(f.player.currentSessionEpoch)
            f.player.injectBufferedEvent(
                PlayerEvent.PositionChanged(
                    me.paxton.yanamix.videoplayer.api.PlayerPosition(12.seconds, 30.seconds),
                    sessionEpoch = epoch,
                ),
            )
            waitUntil { f.useCase.progressReports.any { it.second == 12.seconds } }
            runBlocking { f.player.stop() }
            waitUntil { f.useCase.stoppedSessions.isNotEmpty() }
            waitForIdle()

            // Notice is dismissible by the user via the unified PlayerFeedbackBanner dismiss button.
            onNodeWithTag(PlayerFeedbackBannerDismissTag).assertExists()
            onNodeWithContentDescription(dismissNoticeLabel).assertExists().performClick()
            waitForIdle()
            onNodeWithText(reportingNetworkFailedLabel).assertDoesNotExist()
            onNodeWithTag(PlayerFeedbackBannerTag).assertDoesNotExist()
        }

    @Test
    fun reportProgressAndReportStoppedFailuresRouteToNoticeWithoutUnmountingPlayer() = runComposeUiTest {
        val logger = RecordingAppLogger()
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false, appLogger = logger)
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        val epoch = checkNotNull(f.player.currentSessionEpoch)

        // 1) reportProgress failure -> auth notice, no raw details, player stays mounted.
        f.useCase.nextProgressFailure = PlaybackError.AuthenticationExpired("raw token xyz")
        f.player.injectBufferedEvent(
            PlayerEvent.PositionChanged(
                me.paxton.yanamix.videoplayer.api.PlayerPosition(9.seconds, 30.seconds),
                sessionEpoch = epoch,
            ),
        )
        waitForIdle()
        assertEquals(0, f.player.unbindCount)
        onNodeWithText(retryLabel).assertDoesNotExist()
        onNodeWithText("raw token xyz").assertDoesNotExist()
        onNodeWithText(reportingAuthFailedLabel).assertExists()
        assertTrue(
            logger.entries.any { it.level == LogLevel.Warning && it.message.contains("PositionChanged") },
            "进度上报失败应记 Warning 日志",
        )

        onNodeWithContentDescription(dismissNoticeLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText(reportingAuthFailedLabel).assertDoesNotExist()

        // 2) reportStopped failure -> generic reporting notice, no raw details, player stays mounted.
        f.useCase.stopReportFailure = PlaybackError.ResponseFailure("HTTP 500 internal stack")
        runBlocking { f.player.stop() }
        waitForIdle()
        assertEquals(0, f.player.unbindCount)
        onNodeWithText(retryLabel).assertDoesNotExist()
        onNodeWithText("HTTP 500 internal stack").assertDoesNotExist()
        onNodeWithText(reportingFailedLabel).assertExists()
        assertTrue(
            logger.entries.any { it.level == LogLevel.Warning && it.message.contains("StateChanged(Stopped)") },
            "停止上报失败应记 Warning 日志",
        )
    }

    @Test
    fun reportCompletedFailureInvalidatesAutoNextBlocksDuplicateCompletionAndKeepsPlayerMounted() = runComposeUiTest {
        val logger = RecordingAppLogger()
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false, appLogger = logger)
        f.useCase.failReportCompleted = true
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        f.player.completePlayback()
        waitForIdle()

        assertTrue(f.episodeSwitchTargets.isEmpty(), "完成上报失败不得自动续播")
        assertEquals(0, f.player.unbindCount, "完成上报失败不得卸载 VideoPlayerUi")
        onNodeWithText(retryLabel).assertDoesNotExist()
        onNodeWithText("ep1 report failed").assertDoesNotExist()
        onNodeWithText(reportingFailedLabel).assertExists()
        assertTrue(
            logger.entries.any { it.level == LogLevel.Warning && it.message.contains("PlaybackCompleted") },
            "完成上报失败应记 Warning 日志",
        )

        // Duplicate PlaybackCompleted after failed completion must still not advance.
        f.player.completePlayback()
        waitForIdle()
        assertTrue(f.episodeSwitchTargets.isEmpty(), "重复完成事件不得绕过失败作废")
        assertEquals(ref("ep1"), f.currentRef)
    }

    @Test
    fun reportingNoticeIsSuppressedWhileLockedAndClearedOnEpisodeSwitchRetryAndExit() = runComposeUiTest {
        val f = ErrorRecoveryFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.useCase.startReportFailure = PlaybackError.NetworkFailure("transient start drop")
        setContent { f.Content() }
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()
        onNodeWithText(reportingNetworkFailedLabel).assertExists()

        // 1) Page lock hides reporting notice; unlocking reveals it in a single PlayerFeedbackBanner.
        f.lockState.lock()
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertExists()
        onNodeWithText(reportingNetworkFailedLabel).assertDoesNotExist()
        onNodeWithTag(PlayerFeedbackBannerTag).assertDoesNotExist()

        f.lockState.unlock()
        waitForIdle()
        onAllNodesWithText(reportingNetworkFailedLabel).assertCountEquals(1)
        onAllNodesWithTag(PlayerFeedbackBannerTag).assertCountEquals(1)

        // 2) Switching episodes clears the reporting notice.
        f.useCase.startReportFailure = null
        f.currentRef = ref("ep2")
        waitUntil { f.useCase.prepareCalls == 2 && f.player.state.value == PlayerState.Playing }
        waitForIdle()
        onNodeWithText(reportingNetworkFailedLabel).assertDoesNotExist()

        // 3) Retry clears any active reporting notice (and fatal error still shows ErrorState).
        val ep2Epoch = checkNotNull(f.player.currentSessionEpoch)
        f.useCase.nextProgressFailure = PlaybackError.NetworkFailure("ep2 progress drop")
        f.player.injectBufferedEvent(
            PlayerEvent.PositionChanged(
                me.paxton.yanamix.videoplayer.api.PlayerPosition(8.seconds, 30.seconds),
                sessionEpoch = ep2Epoch,
            ),
        )
        waitForIdle()
        onNodeWithText(reportingNetworkFailedLabel).assertExists()

        f.player.triggerFatalError(PlayerError.PlaybackFailed("ep2 fatal"))
        waitForIdle()
        onNodeWithText(playbackFailedLabel).assertExists()
        onNodeWithText("ep2 fatal", substring = true).assertDoesNotExist()
        onNodeWithText(reportingNetworkFailedLabel).assertDoesNotExist()
        onNodeWithTag(PlayerFeedbackBannerTag).assertDoesNotExist()

        onNodeWithText(retryLabel).performClick()
        waitUntil { f.useCase.prepareCalls == 3 && f.player.state.value == PlayerState.Playing }
        waitForIdle()
        onNodeWithText(reportingNetworkFailedLabel).assertDoesNotExist()

        // 4) Exiting clears the reporting notice.
        val ep2RetryEpoch = checkNotNull(f.player.currentSessionEpoch)
        f.useCase.nextProgressFailure = PlaybackError.NetworkFailure("ep2 exit drop")
        f.player.injectBufferedEvent(
            PlayerEvent.PositionChanged(
                me.paxton.yanamix.videoplayer.api.PlayerPosition(10.seconds, 30.seconds),
                sessionEpoch = ep2RetryEpoch,
            ),
        )
        waitForIdle()
        onNodeWithText(reportingNetworkFailedLabel).assertExists()

        f.exiting = true
        waitForIdle()
        onNodeWithText(reportingNetworkFailedLabel).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- Fixtures

    private fun episodeMediaWithTwoSources(id: String): PlayerMedia = episodeMedia(id).copy(
        sources = listOf(
            PlayerMediaSource(
                id = "src-$id-primary",
                uri = "fake://$id/primary",
                tracks = PlayerTracks(
                    video = listOf(PlayerVideoTrack("v-a", "h264", width = 1920, height = 1080, title = "PrimaryVersion")),
                ),
            ),
            PlayerMediaSource(
                id = "src-$id-alt",
                uri = "fake://$id/alt",
                tracks = PlayerTracks(
                    video = listOf(PlayerVideoTrack("v-b", "hevc", width = 3840, height = 2160, title = "AltVersion")),
                ),
            ),
        ),
    )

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
        reloadOnSelectSource: Boolean = false,
        private val danmakuUseCase: DanmakuUseCase = NoopDanmakuUseCase,
        danmakuEnabled: Boolean = false,
        private val appLogger: AppLogger? = null,
    ) {
        val lockState = PlayerPageLockState().also { if (locked) it.lock() }
        val useCase = FakePlaybackUseCase(mediaByRef)
        val trackRepo = RecordingTrackSelectionRepository()
        val factory = FalliblePlayerFactory(
            exposeSessionEpoch = exposeSessionEpoch,
            reloadOnSelectSource = reloadOnSelectSource,
        )
        private val danmakuSettingsRepository: DanmakuSettingsRepository = if (danmakuEnabled) {
            me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository(initialConfig = DanmakuConfig(enabled = true))
        } else {
            NoopDanmakuSettingsRepository
        }
        var currentRef by mutableStateOf(startRef)
        var exiting by mutableStateOf(false)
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
                trackSelectionRepository = trackRepo,
                danmakuUseCase = danmakuUseCase,
                danmakuSettingsRepository = danmakuSettingsRepository,
                danmakuFontStore = NoopDanmakuFontStore,
                playerInteractionSettingsRepository = NoopInteractionSettingsRepository,
                appLogger = appLogger,
                onExit = { exitCount++ },
                isExiting = exiting,
                pageLock = lockState,
                onPlayEpisode = { target ->
                    episodeSwitchTargets += target
                    currentRef = target
                },
                videoSurface = { _, _ -> },
            )
        }
    }

    private data class RecordedLog(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    private class RecordingAppLogger : AppLogger {
        val entries = mutableListOf<RecordedLog>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries += RecordedLog(level, tag, message, cause, context)
        }
    }

    private class FalliblePlayerFactory(
        private val exposeSessionEpoch: Boolean = true,
        private val reloadOnSelectSource: Boolean = false,
    ) : MediaPlayerFactory {
        var created = 0
        var creationFailure: Throwable? = null
        var player: ComposeCanvasFakePlayer? = null

        override val capabilities = PlayerCapabilities(supportsSourceSelection = reloadOnSelectSource)

        override suspend fun createPlayer(): MediaPlayer {
            created++
            creationFailure?.let { throw it }
            val instance = ComposeCanvasFakePlayer(
                exposeSessionEpoch = exposeSessionEpoch,
                reloadOnSelectSource = reloadOnSelectSource,
            )
            player = instance
            return instance
        }
    }

    private class ComposeCanvasFakePlayer(
        private val delegate: FakeMediaPlayer = FakeMediaPlayer(),
        private val exposeSessionEpoch: Boolean = true,
        private val reloadOnSelectSource: Boolean = false,
    ) : MediaPlayer by delegate {
        override val currentSessionEpoch: Long?
            get() = if (exposeSessionEpoch) delegate.currentSessionEpoch else null

        override val capabilities = PlayerCapabilities(
            supportsSourceSelection = reloadOnSelectSource,
            supportsSurfaceBinding = true,
            surfaceCapabilities = PlayerSurfaceCapabilities(
                supportedHosts = setOf(PlayerSurfaceHost.DesktopComposeCanvas),
                renderPaths = setOf(PlayerRenderPath.ComposeCanvas),
            ),
        )

        private var loadedMedia: PlayerMedia? = null
        var nextSelectSourcePrecheckFailure: PlayerError? = null
        var nextSelectSourceReloadFailure: PlayerError? = null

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
        var selectSourceSuccessCount = 0
        var nextLoadGate: CompletableDeferred<Unit>? = null
        var loadSuspended = false
        var nextPostDelegateLoadGate: CompletableDeferred<Unit>? = null
        var postDelegateLoadSuspended = false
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
            loadedMedia = media
            val result = delegate.load(media, startPosition)
            nextPostDelegateLoadGate?.let { gate ->
                nextPostDelegateLoadGate = null
                postDelegateLoadSuspended = true
                try {
                    gate.await()
                } finally {
                    postDelegateLoadSuspended = false
                }
            }
            return result
        }

        override suspend fun selectSource(sourceId: String): PlayerResult<Unit> {
            if (!reloadOnSelectSource) return delegate.selectSource(sourceId)
            nextSelectSourcePrecheckFailure?.let { error ->
                nextSelectSourcePrecheckFailure = null
                return PlayerResult.Failure(error)
            }
            val media = loadedMedia ?: return PlayerResult.Failure(
                PlayerError.InvalidState("Cannot select a source before media is loaded."),
            )
            val source = media.sources.firstOrNull { it.id == sourceId }
                ?: return PlayerResult.Failure(
                    PlayerError.InvalidState("Source $sourceId is not available in the current media."),
                )
            nextSelectSourceReloadFailure?.let { error ->
                nextSelectSourceReloadFailure = null
                delegate.triggerErrorOnNextLoad(error)
                return delegate.load(media, startPosition = null)
            }
            val result = delegate.load(media, startPosition = null)
            if (result is PlayerResult.Success) {
                selectSourceSuccessCount++
                injectedEvents.tryEmit(
                    PlayerEvent.SourceChanged(
                        source.id,
                        sessionEpoch = if (exposeSessionEpoch) delegate.currentSessionEpoch else null,
                    ),
                )
            }
            return result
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
            is PlayerEvent.BufferingChanged -> copy(sessionEpoch = null)
            is PlayerEvent.SourceChanged -> copy(sessionEpoch = null)
            is PlayerEvent.FirstFrameRendered -> copy(sessionEpoch = null)
            is PlayerEvent.ActionFailed -> copy(sessionEpoch = null)
            is PlayerEvent.SurfaceChanged,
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
        var startReportFailure: DomainError? = null
        var nextProgressFailure: DomainError? = null
        var stopReportFailure: DomainError? = null
        var progressReportGatePosition: kotlin.time.Duration? = null
        var progressReportGate: CompletableDeferred<Unit>? = null
        var progressReportSuspended = false
        var progressReportFailureMessage: String? = null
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
            startReportFailure?.let { DomainResult.Failure(it) } ?: DomainResult.Success(Unit)

        override suspend fun reportProgress(
            session: PlaybackSessionRef,
            position: kotlin.time.Duration,
            reason: PlaybackProgressReason,
            isPaused: Boolean,
        ): DomainResult<Unit> {
            progressReports += session to position
            if (progressReportGatePosition == position) {
                progressReportGate?.let { gate ->
                    progressReportGate = null
                    progressReportGatePosition = null
                    progressReportSuspended = true
                    try {
                        gate.await()
                    } finally {
                        progressReportSuspended = false
                    }
                }
                progressReportFailureMessage?.let { message ->
                    progressReportFailureMessage = null
                    return DomainResult.Failure(PlaybackError.ResolverFailure(message))
                }
            }
            nextProgressFailure?.let { failure ->
                nextProgressFailure = null
                return DomainResult.Failure(failure)
            }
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
            return stopReportFailure?.let { DomainResult.Failure(it) } ?: DomainResult.Success(Unit)
        }

        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
            nextCloseException?.let { ex ->
                nextCloseException = null
                throw ex
            }
            return DomainResult.Success(Unit)
        }
    }

    private class RecordingTrackSelectionRepository : TrackSelectionRepository {
        val writes = mutableListOf<Pair<MediaRef, UserTrackSelection>>()

        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(null)

        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> {
            writes += ref to selection
            return DomainResult.Success(Unit)
        }

        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flowOf(null)
    }

    private class RecordingDanmakuUseCase : DanmakuUseCase {
        var resolveCalls = 0

        override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome> {
            resolveCalls++
            return DomainResult.Success(
                DanmakuResolveOutcome(
                    danmaku = listOf(
                        me.paxton.yanamix.danmaku.api.Danmaku(
                            id = "d-$resolveCalls",
                            providerId = "test",
                            playTimeMs = 5_000L,
                            color = 0xFFFFFF,
                            text = "弹幕 $resolveCalls",
                            location = me.paxton.yanamix.danmaku.api.DanmakuLocation.ROLLING,
                        ),
                    ),
                    sourceName = "TestSource",
                    animeTitle = query.title,
                ),
            )
        }

        override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome> =
            DomainResult.Success(DanmakuResolveOutcome.Empty)

        override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> =
            DomainResult.Success(emptyList())

        override suspend fun countDanmaku(providerId: String, episodeId: String): DomainResult<Int> =
            DomainResult.Success(0)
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
