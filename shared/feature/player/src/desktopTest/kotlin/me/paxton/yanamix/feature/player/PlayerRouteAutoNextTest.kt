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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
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
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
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
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState

/**
 * 「自然播完自动续到同剧下一集」在**真实 `PlayerRoute` 接线**下的行为（不是纯控制器单测）。
 *
 * 为什么必须从生产 route 进入：判定散落在「事件采集协程（[PlayerRoute] 的 `LaunchedEffect(Unit)`）→ 上报
 * → 会话资格控制器 → `onPlayEpisode` 回调」这条链上。任何一环漏接（例如把回调写进 overlay、或让锁定 UI
 * 门控业务事件）都只有渲染整个 route 才看得见。这里用 Compose-desktop 的 ComposeCanvas 渲染路径
 * （`renderPaths = { ComposeCanvas }` + 注入测试 `videoSurface`），故**不创建原生窗口**；`playerFactory`
 * 返回 [FakeMediaPlayer] 的委托包装，`onPlayEpisode` 忠实模拟 `App.kt` 的 `nav.replaceCurrent`（改写
 * 「当前媒体」seam），从而能验证「切到第二集后重复完成准确到第三集」这类反初次闭包行为。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerRouteAutoNextTest {
    private val unlockLabel = "解除锁定"
    private val dismissNoticeLabel = resolveAppString(
        AppLanguageSettings.lockedDisplayLanguage,
        AppStrings.player_notice_dismiss,
    )
    private val reportingNetworkFailedLabel = resolveAppString(
        AppLanguageSettings.lockedDisplayLanguage,
        AppStrings.player_reporting_network_failed,
    )

    // ---------------------------------------------------------------- 用例

    @Test
    fun lockedCompletionAdvancesToTheNextEpisodeExactlyOnce() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = true)
        setContent { f.Content() }
        waitForIdle()
        assertEquals(1, f.factory.created, "precondition: 播放器创建一次")
        assertEquals(1, f.player.bindCount, "precondition: surface 绑定一次")

        f.player.completePlayback()
        waitUntil { f.played.isNotEmpty() }
        waitForIdle()

        assertEquals(listOf(ref("ep2")), f.played, "锁定态自然播完应进入下一集一次")
        assertEquals(ref("ep2"), f.currentRef, "当前媒体应切到第二集")
        assertEquals(1, f.factory.created, "换集不得重建播放器")
        assertEquals(1, f.player.bindCount, "换集不得重绑 surface")
        assertTrue(f.lockState.isLocked, "换集后锁态应保留")
        onNodeWithContentDescription(unlockLabel).assertExists("换集后仍应有解锁按钮")
    }

    /**
     * 反初次闭包：第一次续播后当前媒体已是第二集，第二次续播必须基于**实时** ref/回调落到第三集，
     * 而不是把 `LaunchedEffect(Unit)` 捕获的初次值（始终指向第二集）再算一遍。
     */
    @Test
    fun secondCompletionTargetsTheLiveCurrentEpisodeNotTheInitialClosure() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitForIdle()

        f.player.completePlayback()
        waitUntil { f.played.size == 1 }
        waitForIdle()
        assertEquals(ref("ep2"), f.currentRef, "precondition: 已切到第二集")

        f.player.completePlayback()
        waitUntil { f.played.size == 2 }
        waitForIdle()

        assertEquals(listOf(ref("ep2"), ref("ep3")), f.played, "第二次续播必须基于实时 ref 到第三集")
        assertEquals(ref("ep3"), f.currentRef)
    }

    /** 同一集重复完成（同一会话连发两次 `PlaybackCompleted`）不得连跳到第三集。 */
    @Test
    fun duplicateCompletionForTheSameEpisodeDoesNotSkipAhead() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitForIdle()

        f.player.completePlayback()
        f.player.completePlayback()
        waitUntil { f.played.isNotEmpty() }
        waitForIdle()

        assertEquals(listOf(ref("ep2")), f.played, "同一集重复完成只导航一次")
    }

    @Test
    fun lastEpisodeCompletionDoesNotAdvance() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep3"), locked = false)
        setContent { f.Content() }
        waitForIdle()

        f.player.completePlayback()
        waitForIdle()

        assertTrue(f.played.isEmpty(), "最后一集自然播完不得续播")
    }

    @Test
    fun movieCompletionDoesNotAdvance() = runComposeUiTest {
        val f = AutoNextFixture(
            mediaByRef = mapOf(ref("movie") to movieMedia("movie")),
            startRef = ref("movie"),
            locked = false,
        )
        setContent { f.Content() }
        waitForIdle()

        f.player.completePlayback()
        waitForIdle()

        assertTrue(f.played.isEmpty(), "电影（无 episodeContext）不得续播")
    }

    @Test
    fun stoppedStateDoesNotTriggerAutoNext() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitForIdle()

        // stop() 只发 StateChanged→Stopped，不产生 PlaybackCompleted，故不得被当成自然播完。
        runBlocking { f.player.stop() }
        waitForIdle()

        assertTrue(f.played.isEmpty(), "stop 不得触发自动续播")
    }

    @Test
    fun errorDoesNotTriggerAutoNext() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitForIdle()

        f.player.triggerFatalError(PlayerError.PlaybackFailed("boom"))
        waitForIdle()

        assertTrue(f.played.isEmpty(), "错误不得触发自动续播")
    }

    /**
     * 旧会话的上报挂起期间用户手动切到别集：旧上报迟到返回后，**不得**导航——否则会把用户手动选的集覆盖成
     * 旧集的下一集。
     */
    @Test
    fun completionStrandedByAManualSwitchDoesNotNavigate() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.useCase.completedReportGate = CompletableDeferred()
        setContent { f.Content() }
        waitForIdle()

        f.player.completePlayback()
        waitForIdle() // 采集器停在上报 await；此时没有可观察的导航

        // 用户手动跳到第三集（模拟 App.kt 改「当前媒体」seam）。
        f.currentRef = ref("ep3")
        waitForIdle() // media 生命周期重启 → 作废旧会话资格

        f.useCase.completedReportGate!!.complete(Unit)
        waitForIdle()

        assertEquals(ref("ep3"), f.currentRef, "旧集上报迟到不得把用户选的集覆盖成旧集 next")
        assertTrue(f.played.isEmpty(), "手动切集后旧完成不得再导航")
    }

    /** 旧会话的上报挂起期间页面开始退出：旧上报迟到返回后不得导航。 */
    @Test
    fun completionStrandedByExitDoesNotNavigate() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.useCase.completedReportGate = CompletableDeferred()
        setContent { f.Content() }
        waitForIdle()

        f.player.completePlayback()
        waitForIdle()

        f.exiting = true
        waitForIdle() // isExiting 是 media 生命周期的 key → 作废旧会话资格

        f.useCase.completedReportGate!!.complete(Unit)
        waitForIdle()

        assertEquals(ref("ep1"), f.currentRef, "退出后旧完成不得导航")
        assertTrue(f.played.isEmpty())
    }

    /** 旧会话完成上报挂起并最终失败，期间用户已手动切到新集：旧失败不得导航也不得把新集覆写成错误页。 */
    @Test
    fun failedCompletionStrandedByManualSwitchDoesNotNavigateOrClobberNewEpisodeErrorState() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.useCase.completedReportGate = CompletableDeferred()
        f.useCase.failReportCompleted = true
        setContent { f.Content() }
        waitForIdle()

        f.player.completePlayback()
        waitForIdle()

        // 等待旧集确认期间用户手动切到第二集。
        f.useCase.failReportCompleted = false
        f.currentRef = ref("ep2")
        waitForIdle()

        // 放行旧集的失败结果。
        f.useCase.completedReportGate!!.complete(Unit)
        waitForIdle()

        assertEquals(ref("ep2"), f.currentRef, "旧集迟到失败不得触发或破坏导航")
        assertTrue(f.played.isEmpty(), "旧集不得自动续播")
        onNodeWithText("重试").assertDoesNotExist()
        onNodeWithText(reportingNetworkFailedLabel).assertDoesNotExist()
        onNodeWithContentDescription(dismissNoticeLabel).assertDoesNotExist()
    }

    /** 完成上报失败：不导航，保留视频画面并通过可关闭局部提示反馈（不卸载播放器、不假成功）。 */
    @Test
    fun failedCompletionReportDoesNotNavigateAndSurfacesTheError() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.useCase.failReportCompleted = true
        setContent { f.Content() }
        waitForIdle()

        f.player.completePlayback()
        waitForIdle()

        assertTrue(f.played.isEmpty(), "上报失败不得续播")
        assertEquals(0, f.player.unbindCount, "上报失败不得卸载 VideoPlayerUi")
        onNodeWithText("重试").assertDoesNotExist()
        onNodeWithText("report completed failed").assertDoesNotExist()
        onNodeWithText(reportingNetworkFailedLabel).assertExists("上报失败应呈现非破坏性局部提示")
        onNodeWithContentDescription(dismissNoticeLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText(reportingNetworkFailedLabel).assertDoesNotExist()
    }

    /**
     * 错误页「重试」重新走 prepare + load，而不是退出（work 2676d3de 第 6 项）。修复前 `onRetry = { exitPlayer() }`：
     * 点「重试」直接调用 onExit，prepare 只发生一次。
     */
    @Test
    fun errorPageRetryPreparesAgainInsteadOfExiting() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.useCase.failPrepare = true
        setContent { f.Content() }
        waitForIdle()
        onNodeWithText("重试").assertExists("precondition: prepare 失败应呈现错误页")
        assertEquals(1, f.useCase.prepareCalls, "precondition")

        f.useCase.failPrepare = false
        onNodeWithText("重试").performClick()
        waitForIdle()

        assertEquals(0, f.exitCount, "重试不得退出播放器")
        assertEquals(2, f.useCase.prepareCalls, "重试应重新 prepare 一次")
        onNodeWithText("重试").assertDoesNotExist()
        assertEquals(1, f.factory.created, "重试复用同一播放器实例")
    }

    /** 错误页另有显式退出入口：桌面全屏时错误页没有其他返回路径，重试不再兼任退出。 */
    @Test
    fun errorPageOffersAnExplicitExit() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        f.useCase.failPrepare = true
        setContent { f.Content() }
        waitForIdle()

        onNodeWithText("退出播放").performClick()
        waitForIdle()

        assertEquals(1, f.exitCount, "退出入口应调用 onExit 一次")
        assertEquals(1, f.useCase.prepareCalls, "退出不得重新 prepare")
    }

    /** 下一集 load 失败：业务失败可观察，且**锁定页面仍能解锁**（解除入口不被下集失败夺走）。 */
    @Test
    fun failedNextEpisodeLoadStillAllowsUnlock() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = true)
        setContent { f.Content() }
        waitForIdle()

        // 让下集 load 失败：完成 ep1 → 导航 ep2 → prepare 成功、load 失败。
        f.player.triggerErrorOnNextLoad(PlayerError.MediaLoadFailed("next load failed"))
        f.player.completePlayback()
        waitUntil { f.played.isNotEmpty() }
        waitForIdle()

        onNodeWithContentDescription(unlockLabel).assertExists().performClick()
        waitForIdle()
        assertFalse(f.lockState.isLocked, "下集 load 失败后仍应能解锁")
    }

    /**
     * 上报失败后**再次**收到 `PlaybackCompleted`（同一会话重复完成）不得导航。
     *
     * 关键在 bridge 的 `terminalReported`：第一次完成时它已置位，即使上报**失败**，第二次到达的
     * `PlaybackCompleted` 也会被 bridge 直接当作 no-op 返回 `Success`——于是「失败」不再被上报层拦下，
     * 若不额外作废本会话资格，第二次就会 claim 成功并续播，把「失败不导航」变成「失败后重复事件导航」。
     * 用锁定态保留 video 组合：错误页会卸载 surface，不得让它偶然帮助通过。
     */
    @Test
    fun failedCompletionReportDoesNotLetADuplicateCompletionAdvance() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = true)
        f.useCase.failReportCompleted = true
        setContent { f.Content() }
        waitForIdle()

        f.player.completePlayback()
        waitForIdle()
        // 第二次完成：bridge 已把上报变 no-op Success，绝不能被 controller 放行。
        f.player.completePlayback()
        waitForIdle()

        assertTrue(f.played.isEmpty(), "上报失败后重复的自然完成仍不得导航")
    }

    /**
     * `stop()` 之后的**迟到** `PlaybackCompleted` 不得续播：stop 是切集/退出的清场，不是自然播完。
     * 用锁定态保留 video 组合（错误/停态页会卸载 surface）。
     */
    @Test
    fun completionAfterStopDoesNotAdvance() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = true)
        setContent { f.Content() }
        waitForIdle()

        runBlocking { f.player.stop() }
        waitForIdle()
        // stop 之后即使本会话又有一个迟到的「自然完成」，也不得重启自动续播。
        f.player.completePlayback()
        waitForIdle()

        assertTrue(f.played.isEmpty(), "stop 后迟到的自然完成不得导航")
    }

    /**
     * 错误（真实 `StateChanged→Error` + `ErrorOccurred`）之后的**迟到** `PlaybackCompleted` 不得续播。
     * 用锁定态保留 video 组合（错误页会卸载 surface）。
     */
    @Test
    fun completionAfterErrorDoesNotAdvance() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = true)
        setContent { f.Content() }
        waitForIdle()

        f.player.triggerFatalError(PlayerError.PlaybackFailed("boom"))
        waitForIdle()
        // 错误之后即使本会话又有一个迟到的「自然完成」，也不得重启自动续播。
        f.player.completePlayback()
        waitForIdle()

        assertTrue(f.played.isEmpty(), "错误后迟到的自然完成不得导航")
    }

    /**
     * 换集 `prepare` **真正挂起**（由可控 `CompletableDeferred` 驱动，非毫秒延迟）时自动续播仍成立。
     *
     * 这是生产「旧集已停、旧 bridge 已 close、`eventBridge==null`、新 bridge 未建」的**真实 null 窗口**：
     * 本用例用它覆盖「停旧集 → 挂起期间装载新集 → 新集自己的 Playing 激活会话 → 新集再续播」整条链，
     * 不依赖任何人工挂起/延迟；窗口是否已进入由夹具的**明确信号** `prepareSuspended` 判定，不靠等待时长。
     */
    @Test
    fun completionAcrossAGenuinelySuspendedPrepareStillAdvances() = runComposeUiTest {
        val f = AutoNextFixture(seriesMedias(), startRef = ref("ep1"), locked = false)
        setContent { f.Content() }
        waitForIdle()

        // 让**下一次**（换集）prepare 挂起，直到测试显式放行。
        f.useCase.prepareGate = CompletableDeferred()
        f.player.completePlayback()

        // 明确进入信号：prepare 已停在挂起窗口（无毫秒延迟）。
        waitUntil { f.useCase.prepareSuspended }
        // 认领与导航先于 media 生命周期发生：此刻已切到第二集，但新集尚未装载完成。
        assertEquals(ref("ep2"), f.currentRef, "prepare 挂起窗口内应已切到第二集")
        assertEquals(listOf(ref("ep2")), f.played)

        // 放行：新集装载 → 本集自己的 Playing 激活会话。
        f.useCase.prepareGate!!.complete(Unit)
        waitUntil { f.player.state.value == PlayerState.Playing }
        waitForIdle()

        // 第二集再自然播完 → 第三集（证明跨真实挂起窗口后续播资格未丢）。
        f.player.completePlayback()
        waitUntil { f.played.size == 2 }
        waitForIdle()

        assertEquals(listOf(ref("ep2"), ref("ep3")), f.played, "真实挂起 prepare 后仍应可继续自动续播")
        assertEquals(1, f.factory.created, "全程不得重建播放器")
        assertEquals(1, f.player.bindCount, "全程不得重绑 surface")
    }

    // ---------------------------------------------------------------- 夹具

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

    private fun movieMedia(id: String): PlayerMedia = PlayerMedia(
        id = id,
        title = "电影 $id",
        duration = 30.seconds,
        sources = listOf(PlayerMediaSource("src-$id", "fake://$id")),
        tracks = PlayerTracks(video = listOf(PlayerVideoTrack("v1", "h264", width = 640, height = 360))),
        episodeContext = null,
    )

    private class AutoNextFixture(
        private val mediaByRef: Map<MediaRef, PlayerMedia>,
        startRef: MediaRef,
        locked: Boolean,
    ) {
        val lockState = PlayerPageLockState().also { if (locked) it.lock() }
        val useCase = FakePlaybackUseCase(mediaByRef)
        val factory = RecordingPlayerFactory()
        val played = mutableListOf<MediaRef>()
        var currentRef by mutableStateOf(startRef)
        var exiting by mutableStateOf(false)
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
                isExiting = exiting,
                pageLock = lockState,
                onPlayEpisode = { target ->
                    played += target
                    currentRef = target
                },
                videoSurface = { _, _ -> },
            )
        }
    }

    private class RecordingPlayerFactory : MediaPlayerFactory {
        var created = 0
        var player: ComposeCanvasFakePlayer? = null

        override val capabilities = PlayerCapabilities()

        override suspend fun createPlayer(): MediaPlayer {
            created++
            // 同步返回：与真实后端「挂起创建」等价地从生产路径进入，不再用人工挂起凑时序。若生产侧
            // media 生命周期 effect 会因 null key 启动后又被非 null key 重启而重复 prepare/load，那必须
            // 由该 effect 自身修正，不能靠夹具挂起把它藏起来。
            val created2 = ComposeCanvasFakePlayer()
            player = created2
            return created2
        }
    }

    /** ComposeCanvas 能力 + surface 绑定计数；完成/错误经委托的 [FakeMediaPlayer] 钩子注入。 */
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
            // 委托给 fake：它会发出 SurfaceChanged，从而驱动 UI 的「首个 surface → 自动 play()」。真实后端
            // 绑定 surface 同样会发 SurfaceChanged；不发就永远到不了 Playing，与本抽屉要守的自动续播路径不符。
            return delegate.bindSurface(request)
        }

        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> {
            unbindCount++
            return delegate.unbindSurface(handle)
        }

        fun completePlayback() = delegate.completePlayback()

        fun triggerFatalError(error: PlayerError) = delegate.triggerFatalError(error)

        fun triggerErrorOnNextLoad(error: PlayerError) = delegate.triggerErrorOnNextLoad(error)
    }

    private class FakePlaybackUseCase(
        private val mediaByRef: Map<MediaRef, PlayerMedia>,
    ) : PlaybackUseCase {
        var failReportCompleted = false

        /** 非空时 [reportCompleted] 先 await 该 gate，用于制造「上报挂起期间发生切集/退出」的时序。 */
        var completedReportGate: CompletableDeferred<Unit>? = null

        /** 非空时 [prepare] 先 await 该 gate，用于**真实挂起的 prepare**（可控 Deferred，非毫秒延迟）。 */
        var prepareGate: CompletableDeferred<Unit>? = null

        /** [prepare] 已停在挂起窗口（await 中的明确进入信号），供测试「等信号」而不是「等时长」。 */
        var prepareSuspended = false

        /** 为真时 [prepare] 返回网络失败；用于错误页重试/退出用例。 */
        var failPrepare = false

        /** [prepare] 的调用次数（含失败）。 */
        var prepareCalls = 0

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> {
            prepareCalls++
            if (failPrepare) return DomainResult.Failure(PlaybackError.NetworkFailure("prepare failed"))
            // 默认同步返回：不再用人工挂起去造「eventBridge==null 的消费窗口」。生产里 prepare 可能命中缓存、
            // 立即失败或被 dispatcher 排在采集器消费旧事件之前而根本没有该窗口；届时换集的 stop 会被采集器
            // 归属到新 bridge——这必须由生产按「会话是否已激活」判定来吸收，不能靠夹具挂起回避。
            // 需要复现真实挂起窗口时，测试显式装 prepareGate（可控 Deferred），并用 prepareSuspended 作进入信号。
            prepareGate?.let { gate ->
                prepareSuspended = true
                gate.await()
            }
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

        override suspend fun reportStarted(session: PlaybackSessionRef, position: kotlin.time.Duration) =
            DomainResult.Success(Unit)

        override suspend fun reportProgress(
            session: PlaybackSessionRef,
            position: kotlin.time.Duration,
            reason: PlaybackProgressReason,
            isPaused: Boolean,
        ) = DomainResult.Success(Unit)

        override suspend fun reportCompleted(
            session: PlaybackSessionRef,
            position: kotlin.time.Duration,
        ): DomainResult<Unit> {
            completedReportGate?.await()
            return if (failReportCompleted) {
                DomainResult.Failure(PlaybackError.NetworkFailure("report completed failed"))
            } else {
                DomainResult.Success(Unit)
            }
        }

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
        // 弹幕关闭：DanmakuHost 内有一个 `while (true) { withFrameNanos { … } }` 的常驻帧循环，会让 Compose
        // 测试永不 idle（waitForIdle 超时）。本测试只关心自动续播，故按 enabled=false 让弹幕内容为 null，
        // 不组合该 host（这是生产开关本就支持的状态，不是绕过被测行为）。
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
