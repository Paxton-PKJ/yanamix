package me.paxton.yanamix.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.FakeDanmakuUseCase
import me.paxton.yanamix.data.fake.FakeTrackSelectionRepository
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.data.player.FakePlayerInteractionSettingsRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.feature.player.PlayerRoute
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.backend.mediamp.mediampMediaPlayerFactory
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * B3a：**真实生产 PlayerRoute 的两个 LaunchedEffect 并发取消**的运行验证。
 *
 * ## 为什么必须有本测试（不能只用 backend 的 native 取消用例）
 *
 * [me.paxton.yanamix.videoplayer.backend.mediamp.MediampOpeningCancellationTest] 直接对一个裸
 * `DesktopMediampMediaPlayer` 先 `cancelAndJoin` load 再 `release`——这是**顺序**取消。生产里
 * PlayerRoute 的两个 `LaunchedEffect` 在退出/移除路由时是**并发**取消的：
 * - `LaunchedEffect(Unit)`（player 生命周期）：`finally` 里在 `NonCancellable` 中
 *   `eventBridge.close()` + `activePlayer.release()`；
 * - `LaunchedEffect(mediaRef, …)`（媒体生命周期）：`finally` 由组合作用域取消，取消的是正在挂起的
 *   `activePlayer.load(...)`。
 * 二者都可能在同一时刻触及适配器的 `commandMutex`：load 在 `mediamp.setMediaData` 挂起期间持锁，
 * release 同锁。因此「load 的取消必须真正释放锁，release 才能完成」这条性质，只有**真跑生产 PlayerRoute**
 * 才被验证；本测试即补上这一段。
 *
 * ## 本测试怎么构造「真实」
 *
 * - **真实** [PlayerRoute]（import 生产 Composable，不复制其 effect 逻辑）；
 * - **真实** [mediampMediaPlayerFactory]（公开入口 → Windows 工厂 → 真实 libmpv 实例）；
 * - 只在外层包一层 [RecordingMediaPlayerFactory]/[RecordingMediaPlayer]（Kotlin 接口委托，除
 *   load/release 外全部原样转发）记录 load 开始/完成/取消与 release 的**真实结果/异常**，**不引入测试
 *   专用生产 hook、不删锁、不加产品超时**；
 * - 业务依赖全部是**纯 fixture**：[FixturePlaybackUseCase]（只把本地样片包成 [PlayerMedia]）、
 *   [FakeTrackSelectionRepository]、[FakeDanmakuUseCase]、[FakeDanmakuSettingsRepository]、
 *   [FakePlayerInteractionSettingsRepository]、内存字体 store。**不接任何正式账号 / DB / 网络**。
 *
 * ## 为什么 load 会停在 Opening
 *
 * MediaMP 0.5 的 Windows 首次 `setMediaData` 是 **surface-dependent**：无渲染环境时上游停在 Opening
 * （见 [me.paxton.yanamix.videoplayer.backend.mediamp.MediampTestSurface] 与上游
 * `docs/playback-state-v2.md` §6）。本测试刻意给一个**惰性 videoSurface**（只画空 Box、不挂
 * `MediampVideoSurface`）——保持 PlayerRoute 走 Compose 画布分支（真实 surface 协议、autoplay 链都在），
 * 但**不提供真实 SkiaLayer redrawer**，于是首帧 load 一直挂在 Opening。
 *
 * ## 观察口径（不用固定等待当同步）
 *
 * 用 [CompletableDeferred] 记录 load/release 的真实调用点与 **release 的真实返回/异常**，用上游 `state`
 * 变化（Loading）证明 load 确已开始，用 [PlayerState.Idle] 证明新实例可创建。两次路由移除都**等待该实例的
 * load 取消与 release 真实完成**，避免任一实例的 native 窗口/播放器跨到后续测试。`withTimeout` 只是**测试
 * 终止预算**，不是产品等待限制。
 *
 * 缺 Windows / 无图形会话 / 缺样片时用 JUnit `Assume` 显式跳过，不把「未验」记成通过。
 */
class MediampPlayerRouteLifecycleTest {

    @Test(timeout = 240_000)
    fun concurrentLaunchedEffectCancellationOnRouteRemovalCancelsLoadReleasesAndAllowsReentry() {
        assumeTrue(
            "MediaMP Windows runtime is required",
            "windows" in System.getProperty("os.name").orEmpty().lowercase(),
        )
        assumeTrue(
            "a real graphics session is required to create a ComposeWindow",
            !GraphicsEnvironment.isHeadless(),
        )
        val fixtureUri = fixtureUri()
        assumeTrue("$FIXTURES_ENV must contain standard-16x9.mp4", fixtureUri != null)

        runBlocking {
            val mediaRef = MediaRef(ServerId("fixture-server"), MediaId("route-lifecycle"))
            val media = PlayerMedia(
                id = "route-lifecycle",
                title = "route-lifecycle",
                sources = listOf(PlayerMediaSource(id = "s1", uri = fixtureUri!!)),
            )
            val recording = RecordingMediaPlayerFactory(mediampMediaPlayerFactory())
            val showRoute = mutableStateOf(true)

            // 在 EDT 内保存句柄：若 setContent/isVisible 或后续 create 失败，已创建的窗口仍能被 finally 关掉。
            val windowHolder = arrayOfNulls<ComposeWindow>(1)
            try {
                withContext(Dispatchers.Swing) {
                    val created = ComposeWindow()
                    windowHolder[0] = created
                    created.setSize(960, 540)
                    created.setContent {
                        if (showRoute.value) {
                            PlayerRouteUnderTest(mediaRef, media, recording)
                        }
                    }
                    created.isVisible = true
                }

                // 1) 第一个真实播放器实例创建，媒体生命周期开始 load。
                val first = withTimeout(120_000) { recording.firstPlayer.await() }
                withTimeout(120_000) { first.loadStarted.await() }
                // load 已开始且未完成：先看到适配器进入 Loading（命令路径在 setMediaData 之前发出）。
                withTimeout(60_000) { first.state.first { it == PlayerState.Loading } }
                assertTrue(
                    !first.loadCompleted.isCompleted,
                    "the first Opening load must still be suspended (inert surface provides no redrawer)",
                )
                assertTrue(
                    !first.loadCancelled.isCompleted,
                    "the first Opening load must still be running, not already cancelled",
                )

                // 2) 移除路由——生产里等价于导航离开播放页：两个 LaunchedEffect 并发取消。
                //    先给第二次进入订阅「新实例」，避免竞态丢失。
                val nextPlayerFuture = async { recording.created.first { it !== first } }
                withContext(Dispatchers.Swing) { showRoute.value = false }

                // 3) 并发的 media LaunchedEffect 取消必须真正结束挂起的 load（释放 commandMutex）。
                withTimeout(120_000) { first.loadCancelled.await() }
                // 4) player LaunchedEffect 的 finally（NonCancellable）必须完成 release，且 release 必须**真实
                //    返回成功**（不是 finally 里的无条件完成）。
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(120_000) { first.releaseCompleted.await().getOrThrow() },
                    "the first player's release must really return Success",
                )
                assertEquals(
                    PlayerState.Released,
                    first.state.value,
                    "release must drive the adapter to Released after the cancelled load released the lock",
                )

                // 5) 退出后再进入播放页 → 新 PlayerRoute → 新实例可创建（锁 / native 未卡住工厂）。
                withContext(Dispatchers.Swing) { showRoute.value = true }
                val second = withTimeout(120_000) { nextPlayerFuture.await() }
                assertTrue(second !== first, "re-entry must create a brand-new player instance")
                assertEquals(
                    PlayerState.Idle,
                    second.state.value,
                    "the freshly created player must be a clean Idle instance, not the released one",
                )

                // 6) 第二次离开：同样等待第二个实例的 load 取消与 release 真实完成，避免把它的 native
                //    播放器/窗口留给后续测试。先等它的 load 真正开始，才可能观察到取消。
                withTimeout(120_000) { second.loadStarted.await() }
                withContext(Dispatchers.Swing) { showRoute.value = false }
                withTimeout(120_000) { second.loadCancelled.await() }
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(120_000) { second.releaseCompleted.await().getOrThrow() },
                    "the second player's release must really return Success",
                )
                assertEquals(
                    PlayerState.Released,
                    second.state.value,
                    "the second instance must also reach Released",
                )
            } finally {
                windowHolder[0]?.let { window ->
                    withContext(NonCancellable + Dispatchers.Swing) { window.dispose() }
                }
            }
        }
    }

    // ---------------------------------------------------------------- composable under test

    /** 真实 [PlayerRoute]，仅注入纯 fixture 依赖与惰性 videoSurface（不含任何生产 hook）。 */
    @Composable
    private fun PlayerRouteUnderTest(
        mediaRef: MediaRef,
        media: PlayerMedia,
        playerFactory: MediaPlayerFactory,
    ) {
        PlayerRoute(
            mediaRef = mediaRef,
            resume = false,
            playbackUseCase = FixturePlaybackUseCase(media),
            playerFactory = playerFactory,
            trackSelectionRepository = FakeTrackSelectionRepository(),
            danmakuUseCase = FakeDanmakuUseCase(),
            danmakuSettingsRepository = FakeDanmakuSettingsRepository(),
            danmakuFontStore = InMemoryFontStore,
            playerInteractionSettingsRepository = FakePlayerInteractionSettingsRepository(),
            onExit = {},
            // 惰性 surface：保留 Compose 画布分支（走真实 surface 协议与 autoplay 链），但不挂真实
            // SkiaLayer redrawer，故首帧 load 停在 Opening（本测试的前提）。
            videoSurface = { _, _ -> Box(Modifier.fillMaxSize()) },
        )
    }

    // ---------------------------------------------------------------- fixtures

    /** 只把本地样片包成 [PlayerMedia] 的受控 PlaybackUseCase；不接正式账号 / 服务端。 */
    private class FixturePlaybackUseCase(private val media: PlayerMedia) : PlaybackUseCase {
        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> =
            DomainResult.Success(
                PreparedPlayback(
                    media = media,
                    session = PlaybackSessionRef(PlaybackSessionId("route-lifecycle-session")),
                ),
            )

        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> =
            DomainResult.Success(media)

        override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
            DomainResult.Success(Unit)

        override suspend fun reportProgress(
            session: PlaybackSessionRef,
            position: Duration,
            reason: PlaybackProgressReason,
            isPaused: Boolean,
        ): DomainResult<Unit> = DomainResult.Success(Unit)

        override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
            DomainResult.Success(Unit)

        override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
            DomainResult.Success(Unit)

        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> = DomainResult.Success(Unit)
    }

    private object InMemoryFontStore : DanmakuFontStore {
        override suspend fun saveFont(fileName: String, bytes: ByteArray) = Unit
        override suspend fun deleteFont(fileName: String) = Unit
        override fun fontFile(fileName: String): FileRef = FileRef(fileName)
    }

    // ---------------------------------------------------------------- recording delegate

    /**
     * 只记录 [MediaPlayer.load]/[MediaPlayer.release] 的真实调用点与**真实结果/异常**，其余成员经 Kotlin
     * 接口委托原样转发。这是**观察**包装，不是行为替身：不改变任何返回、不吞异常、不加锁。
     *
     * [releaseCompleted] 携带 `Result`——release 真实返回时完成 `Result.success(返回值)`，抛异常时完成
     * `Result.failure(异常)` 并把异常继续抛出。这样「release 完成」与「release 成功」是两件事：调用方必须
     * `getOrThrow()` 才能拿到真实返回值，不能把「finally 里无条件完成」当成释放成功。
     */
    private class RecordingMediaPlayer(private val delegate: MediaPlayer) : MediaPlayer by delegate {
        val loadStarted = CompletableDeferred<Unit>()
        val loadCompleted = CompletableDeferred<Unit>()
        val loadCancelled = CompletableDeferred<Unit>()
        val releaseCompleted = CompletableDeferred<Result<PlayerResult<Unit>>>()

        override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> {
            loadStarted.complete(Unit)
            try {
                val result = delegate.load(media, startPosition)
                loadCompleted.complete(Unit)
                return result
            } catch (cancellation: CancellationException) {
                loadCancelled.complete(Unit)
                throw cancellation
            }
        }

        override suspend fun release(): PlayerResult<Unit> {
            try {
                val result = delegate.release()
                releaseCompleted.complete(Result.success(result))
                return result
            } catch (failure: Throwable) {
                releaseCompleted.complete(Result.failure(failure))
                throw failure
            }
        }
    }

    /** 记录每次 [createPlayer] 的真实返回实例；capabilities 委托真实工厂。 */
    private class RecordingMediaPlayerFactory(
        private val delegate: MediaPlayerFactory,
    ) : MediaPlayerFactory by delegate {
        val created = MutableSharedFlow<RecordingMediaPlayer>(extraBufferCapacity = 16)
        val firstPlayer = CompletableDeferred<RecordingMediaPlayer>()

        override suspend fun createPlayer(): MediaPlayer {
            val recording = RecordingMediaPlayer(delegate.createPlayer())
            firstPlayer.complete(recording)
            created.tryEmit(recording)
            return recording
        }
    }

    private fun fixtureUri(): String? {
        val raw = System.getenv(FIXTURES_ENV) ?: return null
        val file = Path.of(raw).resolve("standard-16x9.mp4")
        return if (Files.isRegularFile(file)) file.toUri().toString() else null
    }

    private companion object {
        const val FIXTURES_ENV = "YANAMIX_MEDIAMP_DISPLAY_SIZE_FIXTURES"
    }
}
