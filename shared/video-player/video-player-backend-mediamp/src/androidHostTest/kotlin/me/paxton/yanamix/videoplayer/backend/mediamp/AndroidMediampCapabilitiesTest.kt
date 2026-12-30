package me.paxton.yanamix.videoplayer.backend.mediamp

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerAudioCodec
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerHardwareAcceleration
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaContainer
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerStreamingProtocol
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleDelivery
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleFormat
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerVideoDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Executes only the production negotiation logic; no Android stubs, codec service or device. */
class AndroidMediampCapabilitiesTest {
    @Test
    fun softwareOnlyDeviceKeepsItsDecodersWithoutClaimingHardwareAcceleration() {
        val profile = createAndroidMediampCapabilities(
            listOf(
                AndroidMediampDecoder(AndroidMediampCodec.H264),
                AndroidMediampDecoder(AndroidMediampCodec.Hevc, supportsHevcMain10 = true),
                AndroidMediampDecoder(AndroidMediampCodec.Av1),
                AndroidMediampDecoder(AndroidMediampCodec.Aac),
            ),
        ).playbackProfile

        assertEquals(
            setOf(PlayerVideoDecoder.H264, PlayerVideoDecoder.Hevc8Bit, PlayerVideoDecoder.Hevc10Bit, PlayerVideoDecoder.Av1),
            profile.video.decoders,
        )
        assertTrue(profile.video.hardwareAcceleration.isEmpty())
        assertEquals(setOf(PlayerAudioCodec.Aac), profile.audio.decoders)
    }

    @Test
    fun hevcMimeAloneDoesNotClaimTenBitDecoding() {
        val video = createAndroidMediampCapabilities(
            listOf(AndroidMediampDecoder(AndroidMediampCodec.Hevc, hardwareAccelerated = true)),
        ).playbackProfile.video

        assertEquals(setOf(PlayerVideoDecoder.Hevc8Bit), video.decoders)
        assertEquals(setOf(PlayerHardwareAcceleration.AndroidMediaCodec), video.hardwareAcceleration)
    }

    @Test
    fun tenBitFlagOnAnotherCodecDoesNotEnableHevc() {
        val video = createAndroidMediampCapabilities(
            listOf(AndroidMediampDecoder(AndroidMediampCodec.Vp9, supportsHevcMain10 = true)),
        ).playbackProfile.video

        assertEquals(setOf(PlayerVideoDecoder.Vp9), video.decoders)
    }

    @Test
    fun mpeg4SimpleProfileDoesNotPromiseAdvancedSimpleProfile() {
        val simpleOnly = createAndroidMediampCapabilities(
            listOf(AndroidMediampDecoder(AndroidMediampCodec.Mpeg4Asp, hardwareAccelerated = true)),
        ).playbackProfile.video
        val advancedSimple = createAndroidMediampCapabilities(
            listOf(
                AndroidMediampDecoder(
                    AndroidMediampCodec.Mpeg4Asp,
                    hardwareAccelerated = true,
                    supportsMpeg4AdvancedSimple = true,
                ),
            ),
        ).playbackProfile.video

        assertTrue(simpleOnly.decoders.isEmpty())
        assertTrue(simpleOnly.hardwareAcceleration.isEmpty())
        assertEquals(setOf(PlayerVideoDecoder.Mpeg4Asp), advancedSimple.decoders)
        assertEquals(setOf(PlayerHardwareAcceleration.AndroidMediaCodec), advancedSimple.hardwareAcceleration)
    }

    @Test
    fun audioDecodingDoesNotPromisePassthroughOrVideoHardwareAcceleration() {
        val profile = createAndroidMediampCapabilities(
            listOf(
                AndroidMediampDecoder(AndroidMediampCodec.Ac3, hardwareAccelerated = true),
                AndroidMediampDecoder(AndroidMediampCodec.Eac3),
                AndroidMediampDecoder(AndroidMediampCodec.Dts),
                AndroidMediampDecoder(AndroidMediampCodec.DtsHd),
                AndroidMediampDecoder(AndroidMediampCodec.TrueHd),
            ),
        ).playbackProfile

        assertEquals(setOf(PlayerAudioCodec.Ac3, PlayerAudioCodec.Eac3, PlayerAudioCodec.Dts, PlayerAudioCodec.TrueHd), profile.audio.decoders)
        assertTrue(profile.audio.passthrough.isEmpty())
        assertTrue(profile.video.hardwareAcceleration.isEmpty())
        assertTrue(profile.video.decoders.isEmpty())
    }

    @Test
    fun emptyDeviceInventoryDoesNotBorrowAnyMpvDecoders() {
        val profile = createAndroidMediampCapabilities(emptyList()).playbackProfile

        assertTrue(profile.video.decoders.isEmpty())
        assertTrue(profile.audio.decoders.isEmpty())
        assertTrue(profile.audio.passthrough.isEmpty())
    }

    @Test
    fun deviceInventoryIsQueriedOnceAcrossCapabilityReads() {
        var queries = 0
        val cache = AndroidMediampCapabilityCache {
            queries++
            listOf(AndroidMediampDecoder(AndroidMediampCodec.H264))
        }

        assertEquals(0, queries)
        val first = cache.capabilities
        assertSame(first, cache.capabilities)
        assertSame(first.playbackProfile, cache.capabilities.playbackProfile)
        assertEquals(1, queries)
    }

    @Test
    fun codecServiceFailureIsExposedInsteadOfNegotiatingAnEmptyProfile() {
        val failure = IllegalStateException("codec query failed")
        val cache = AndroidMediampCapabilityCache { throw failure }

        assertSame(failure, assertFailsWith<IllegalStateException> { cache.capabilities })
    }

    @Test
    fun containersComeFromMedia3ExtractorsRatherThanWindowsFfmpeg() {
        val containers = createAndroidMediampCapabilities(emptyList()).playbackProfile.containers

        assertTrue(PlayerMediaContainer.Mkv in containers)
        assertTrue(PlayerMediaContainer.Mp4 in containers)
        assertTrue(PlayerMediaContainer.MpegTs in containers)
        assertTrue(PlayerMediaContainer.Flv in containers)
        assertFalse(PlayerMediaContainer.Asf in containers)
    }

    @Test
    fun textSubtitlesSupportExternalUrlsWhileBitmapSubtitlesRemainEmbedded() {
        val profiles = createAndroidMediampCapabilities(emptyList()).playbackProfile.subtitles.profiles
            .associate { it.format to it.deliveries }

        for (format in listOf(PlayerSubtitleFormat.Srt, PlayerSubtitleFormat.Ass, PlayerSubtitleFormat.Ssa)) {
            assertEquals(setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl), profiles[format])
        }
        assertEquals(
            setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl, PlayerSubtitleDelivery.HlsSegment),
            profiles[PlayerSubtitleFormat.WebVtt],
        )
        for (format in listOf(PlayerSubtitleFormat.Pgs, PlayerSubtitleFormat.VobSub, PlayerSubtitleFormat.DvbSub)) {
            assertEquals(setOf(PlayerSubtitleDelivery.Embedded), profiles[format])
        }
        assertFalse(PlayerSubtitleFormat.DvdSub in profiles)
        assertTrue(profiles.values.none { PlayerSubtitleDelivery.BurnInRequired in it })
    }

    @Test
    fun hlsAuthenticatedRangeRequestsAndPlaybackControlsAreNegotiated() {
        val capabilities = createAndroidMediampCapabilities(emptyList())

        assertEquals(
            setOf(PlayerStreamingProtocol.Http, PlayerStreamingProtocol.Https, PlayerStreamingProtocol.Hls),
            capabilities.playbackProfile.network.protocols,
        )
        assertTrue(capabilities.playbackProfile.network.supportsCustomHttpHeaders)
        assertTrue(capabilities.playbackProfile.network.supportsRangeSeek)
        assertTrue(capabilities.supportsSeek)
        assertTrue(capabilities.supportsPlaybackSpeedChange)
        assertTrue(capabilities.supportsMultipleAudioTracks)
        assertTrue(capabilities.supportsMultipleSubtitleTracks)
        assertTrue(capabilities.supportsVideoTrackSelection)
        assertTrue(capabilities.supportsSourceSelection)
        assertTrue(capabilities.supportsExternalSubtitles)
        assertFalse(capabilities.supportsStatsOverlay)
    }

    @Test
    fun androidViewSurfaceDoesNotRequireNativeBindOrInventSurfaceEvents() {
        val capabilities = createAndroidMediampCapabilities(emptyList())

        assertFalse(capabilities.supportsSurfaceBinding)
        assertEquals(setOf(PlayerSurfaceHost.AndroidSurface), capabilities.surfaceCapabilities.supportedHosts)
        assertEquals(setOf(PlayerRenderPath.PlatformSurface), capabilities.surfaceCapabilities.renderPaths)
        assertFalse(capabilities.eventCapabilities.supportsSurfaceChanged)
        assertTrue(capabilities.eventCapabilities.supportsSeekCompleted)
        assertFalse(capabilities.eventCapabilities.supportsPauseCheckpoint)
    }

    @Test
    fun resolveCapabilitiesRunsProbeOffCallerDispatcherAndSharesCacheWithSyncProperty() = runBlocking {
        val callerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-caller-main")
        }
        val callerDispatcher = callerExecutor.asCoroutineDispatcher()
        try {
            val queries = AtomicInteger(0)
            val probeThread = AtomicReference<Thread?>(null)
            val cache = AndroidMediampCapabilityCache {
                queries.incrementAndGet()
                probeThread.set(Thread.currentThread())
                listOf(AndroidMediampDecoder(AndroidMediampCodec.H264, hardwareAccelerated = true))
            }

            val callerThread = AtomicReference<Thread?>(null)
            val first = withContext(callerDispatcher) {
                callerThread.set(Thread.currentThread())
                cache.resolveCapabilities()
            }
            val second = withContext(callerDispatcher) {
                cache.resolveCapabilities()
            }

            assertTrue(callerThread.get()!!.name.startsWith("test-caller-main"))
            assertNotEquals(callerThread.get(), probeThread.get())
            assertEquals(1, queries.get())
            assertSame(first, second)
            assertSame(first, cache.capabilities)
            assertEquals(1, queries.get())
            assertEquals(setOf(PlayerVideoDecoder.H264), first.playbackProfile.video.decoders)
        } finally {
            callerDispatcher.close()
            callerExecutor.shutdownNow()
        }
    }

    @Test
    fun concurrentResolveCapabilitiesDeduplicatesSingleCodecProbe() = runBlocking {
        val callerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-concurrent-main")
        }
        val callerDispatcher = callerExecutor.asCoroutineDispatcher()
        try {
            val queries = AtomicInteger(0)
            val probeStarted = CompletableDeferred<Unit>()
            val allowProbeToFinish = CountDownLatch(1)
            val cache = AndroidMediampCapabilityCache {
                queries.incrementAndGet()
                probeStarted.complete(Unit)
                assertTrue(allowProbeToFinish.await(5, TimeUnit.SECONDS))
                listOf(AndroidMediampDecoder(AndroidMediampCodec.Hevc, supportsHevcMain10 = true))
            }

            val results = withContext(callerDispatcher) {
                // Simulates DetailsStateHolder and PlayerRoute racing on cold start from Main.
                val detailsCall = async { cache.resolveCapabilities() }
                val playerCall = async { cache.resolveCapabilities() }
                val extraCalls = List(6) { async { cache.resolveCapabilities() } }

                probeStarted.await()
                allowProbeToFinish.countDown()

                (listOf(detailsCall, playerCall) + extraCalls).awaitAll()
            }

            assertEquals(1, queries.get())
            val expected = results.first()
            results.forEach { assertSame(expected, it) }
            assertSame(expected, cache.capabilities)
        } finally {
            callerDispatcher.close()
            callerExecutor.shutdownNow()
        }
    }

    @Test
    fun resolveCapabilitiesPropagatesCodecServiceFailureWithoutCachingEmptyProfile() = runBlocking {
        val failure = IllegalStateException("codec query failed")
        val attempts = AtomicInteger(0)
        val cache = AndroidMediampCapabilityCache {
            if (attempts.incrementAndGet() == 1) {
                throw failure
            }
            listOf(AndroidMediampDecoder(AndroidMediampCodec.H264))
        }

        val thrown = assertFailsWith<IllegalStateException> { cache.resolveCapabilities() }
        assertEquals(failure.message, thrown.message)

        // A subsequent call succeeds rather than observing a cached empty profile.
        val recovered = cache.resolveCapabilities()
        assertEquals(2, attempts.get())
        assertEquals(setOf(PlayerVideoDecoder.H264), recovered.playbackProfile.video.decoders)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun factoryResolveCapabilitiesAndCreatePlayerOffloadProbeFromMainToIoWithZeroMainThreadProbeTime() = runBlocking {
        val mainExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-android-main")
        }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val mainThread = withContext(Dispatchers.Main) { Thread.currentThread() }
            assertTrue(mainThread.name.startsWith("test-android-main"))

            val probeStarted = CompletableDeferred<Unit>()
            val releaseProbe = CountDownLatch(1)
            val probeCalls = AtomicInteger(0)
            val probeThread = AtomicReference<Thread?>(null)
            val mainThreadProbeNanos = AtomicLong(0L)
            val playerCreatorThread = AtomicReference<Thread?>(null)

            val cache = AndroidMediampCapabilityCache {
                val startNanos = System.nanoTime()
                val currentThread = Thread.currentThread()
                probeCalls.incrementAndGet()
                probeThread.set(currentThread)
                probeStarted.complete(Unit)
                assertTrue(releaseProbe.await(5, TimeUnit.SECONDS))
                if (currentThread === mainThread) {
                    mainThreadProbeNanos.addAndGet(System.nanoTime() - startNanos)
                }
                listOf(
                    AndroidMediampDecoder(AndroidMediampCodec.H264, hardwareAccelerated = true),
                    AndroidMediampDecoder(AndroidMediampCodec.Aac),
                )
            }
            val factory = AndroidMediampMediaPlayerFactory(
                capabilityCache = cache,
                playerCreator = { resolved ->
                    playerCreatorThread.set(Thread.currentThread())
                    StubMediaPlayer(resolved)
                },
            )

            val mainThreadRespondedWhileProbing = CompletableDeferred<Boolean>()
            val (player, resolvedCapabilities) = withContext(Dispatchers.Main) {
                val createDeferred = async { factory.createPlayer() }
                val resolveDeferred = async { factory.resolveCapabilities() }

                // Wait until the probe is actively executing on Dispatchers.IO, then verify the
                // Main thread stays responsive (unblocked) before releasing the probe.
                probeStarted.await()
                mainThreadRespondedWhileProbing.complete(Thread.currentThread() === mainThread)
                releaseProbe.countDown()

                createDeferred.await() to resolveDeferred.await()
            }

            assertTrue(mainThreadRespondedWhileProbing.await())
            assertEquals(1, probeCalls.get())
            assertNotEquals(mainThread, probeThread.get())
            assertEquals(0L, mainThreadProbeNanos.get())
            assertSame(mainThread, playerCreatorThread.get())
            assertSame(resolvedCapabilities, player.capabilities)
            assertSame(resolvedCapabilities, factory.capabilities)
        } finally {
            Dispatchers.resetMain()
            mainDispatcher.close()
            mainExecutor.shutdownNow()
        }
    }

    private class StubMediaPlayer(
        override val capabilities: PlayerCapabilities,
    ) : MediaPlayer {
        override val state: StateFlow<PlayerState> = MutableStateFlow(PlayerState.Idle)
        override val events: Flow<PlayerEvent> = emptyFlow()
        override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> =
            PlayerResult.Success(Unit)
        override suspend fun play(): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun pause(): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun stop(): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun selectSource(sourceId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun toggleStatsOverlay(): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> =
            error("Not used")
        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> = PlayerResult.Success(Unit)
        override suspend fun release(): PlayerResult<Unit> = PlayerResult.Success(Unit)
    }
}
