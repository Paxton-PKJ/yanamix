package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest

class PlayerDiagnosticScenarioTest {
    /** Records commands; seek answers with SeekCompleted, play advances straight past the scenario end. */
    private class ScriptedPlayer(private val end: Duration, private val failPlay: Boolean = false) : MediaPlayer {
        val commands = mutableListOf<String>()
        private val flow = MutableSharedFlow<PlayerEvent>(replay = 32, extraBufferCapacity = 64)
        private val stateFlow = MutableStateFlow(PlayerState.Ready)
        override val state: StateFlow<PlayerState> = stateFlow
        override val events: Flow<PlayerEvent> = flow
        override val capabilities = PlayerCapabilities()
        private var position = Duration.ZERO

        suspend fun autoplayFirstFrame(at: Duration) {
            position = at
            stateFlow.value = PlayerState.Playing
            flow.emit(PlayerEvent.FirstFrameRendered())
            flow.emit(PlayerEvent.PositionChanged(PlayerPosition(at, null)))
        }
        override suspend fun pause(): PlayerResult<Unit> { commands += "pause"; stateFlow.value = PlayerState.Paused; return PlayerResult.Success(Unit) }
        override suspend fun play(): PlayerResult<Unit> {
            commands += "play"
            if (failPlay) {
                flow.emit(PlayerEvent.ErrorOccurred(PlayerError.InvalidState("synthetic")))
                return PlayerResult.Success(Unit)
            }
            stateFlow.value = PlayerState.Playing
            flow.emit(PlayerEvent.PositionChanged(PlayerPosition(position + 1.seconds, null)))
            position = end + 13.milliseconds
            flow.emit(PlayerEvent.PositionChanged(PlayerPosition(position, null)))
            return PlayerResult.Success(Unit)
        }
        override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> {
            commands += "seek:${position.position.inWholeMilliseconds}"
            this.position = position.position
            flow.emit(PlayerEvent.SeekCompleted(position))
            return PlayerResult.Success(Unit)
        }
        override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?) = PlayerResult.Success(Unit)
        override suspend fun stop() = PlayerResult.Success(Unit)
        override suspend fun selectAudioTrack(trackId: String) = PlayerResult.Success(Unit)
        override suspend fun selectSubtitleTrack(trackId: String?) = PlayerResult.Success(Unit)
        override suspend fun selectVideoTrack(trackId: String) = PlayerResult.Success(Unit)
        override suspend fun selectSource(sourceId: String) = PlayerResult.Success(Unit)
        override suspend fun setPlaybackSpeed(speed: PlaybackSpeed) = PlayerResult.Success(Unit)
        override suspend fun toggleStatsOverlay() = PlayerResult.Success(Unit)
        override suspend fun bindSurface(request: PlayerSurfaceRequest) = PlayerResult.Success(PlayerSurfaceHandle("fixture"))
        override suspend fun unbindSurface(handle: PlayerSurfaceHandle) = PlayerResult.Success(Unit)
        override suspend fun release() = PlayerResult.Success(Unit)
    }

    private class RecordingScenario(override val segments: List<PlayerDiagnosticScenario.Segment>) : PlayerDiagnosticScenario {
        override val mediaId = "fixture"
        override val start = 390.seconds
        override val end = 540.seconds
        val marks = mutableListOf<String>()
        override fun mark(step: String, segment: Int, danmakuVisible: Boolean, position: Duration?) { marks += "$step/$segment/$danmakuVisible" }
        override fun finished(failure: String?) = Unit
        override fun playerReleased() = Unit
    }

    private fun segments(vararg visible: Boolean) = visible.mapIndexed { i, v -> PlayerDiagnosticScenario.Segment(i, v) }

    @Test
    fun alternatingSegmentsSeekPlayAndPauseInOrderWithDanmakuVisibility() = runTest {
        val scenario = RecordingScenario(segments(true, false, true, false))
        val player = ScriptedPlayer(scenario.end)
        player.autoplayFirstFrame(scenario.start)
        val visibility = mutableListOf<Boolean>()
        val failure = runPlayerDiagnosticScenario(scenario, player,
            ScenarioDanmakuReadiness(enabled = { true }, loadedCount = { 5000 }, loadFailure = { null }),
            awaitDanmakuReady = {}, setDanmakuVisible = { visibility += it }, awaitFrames = {})
        assertNull(failure)
        assertEquals(listOf("pause") + List(4) { listOf("seek:390000", "play", "pause") }.flatten(), player.commands)
        assertEquals(listOf(true, false, true, false, true), visibility, "Each segment sets visibility; the end restores it")
        assertEquals(listOf("segment_ready/0/true", "segment_play/0/true", "segment_end/0/true"),
            scenario.marks.filter { it.endsWith("/0/true") && it.startsWith("segment") })
        assertTrue(scenario.marks.last() == "scenario_completed/-1/true")
    }

    @Test
    fun perSegmentStrokeConditionIsAppliedBeforeEachSegmentAndMarked() = runTest {
        val scenario = RecordingScenario(listOf(
            PlayerDiagnosticScenario.Segment(0, true, strokeOff = true),
            PlayerDiagnosticScenario.Segment(1, true),
        ))
        val player = ScriptedPlayer(scenario.end)
        player.autoplayFirstFrame(scenario.start)
        val stroke = mutableListOf<Boolean>()
        assertNull(runPlayerDiagnosticScenario(scenario, player,
            ScenarioDanmakuReadiness({ true }, { 10 }, { null }), {}, {}, {}, setStrokeOff = { stroke += it }))
        assertEquals(listOf(true, false, false), stroke, "Each segment applies its stroke condition; the end restores the default")
        assertTrue("segment_play:nostroke/0/true" in scenario.marks)
        assertTrue("segment_play/1/true" in scenario.marks)
    }

    @Test
    fun zeroMatchedDanmakuFailsBeforeAnyPlayback() = runTest {
        val scenario = RecordingScenario(segments(true))
        val player = ScriptedPlayer(scenario.end)
        player.autoplayFirstFrame(scenario.start)
        val failure = runPlayerDiagnosticScenario(scenario, player,
            ScenarioDanmakuReadiness(enabled = { true }, loadedCount = { 0 }, loadFailure = { null }),
            awaitDanmakuReady = {}, setDanmakuVisible = {}, awaitFrames = {})
        assertEquals("danmaku matched with 0 items", failure)
        assertEquals(listOf("pause"), player.commands)
    }

    @Test
    fun loadFailureAndDisabledSettingAreReportedNotSkipped() = runTest {
        for ((readiness, expected) in listOf(
            ScenarioDanmakuReadiness({ true }, { null }, { "no match" }) to "danmaku load failed: no match",
            ScenarioDanmakuReadiness({ false }, { 10 }, { null }) to "danmaku is disabled in the user's settings",
        )) {
            val scenario = RecordingScenario(segments(true))
            val player = ScriptedPlayer(scenario.end)
            player.autoplayFirstFrame(scenario.start)
            assertEquals(expected, runPlayerDiagnosticScenario(scenario, player, readiness, {}, {}, {}))
        }
    }

    @Test
    fun playerErrorDuringASegmentEndsTheScenario() = runTest {
        val scenario = RecordingScenario(segments(true, false))
        val player = ScriptedPlayer(scenario.end, failPlay = true)
        player.autoplayFirstFrame(scenario.start)
        val failure = runPlayerDiagnosticScenario(scenario, player,
            ScenarioDanmakuReadiness({ true }, { 10 }, { null }), {}, {}, {})
        assertTrue(failure!!.startsWith("player error:"), failure)
        assertEquals(listOf("pause", "seek:390000", "play"), player.commands)
    }
}
