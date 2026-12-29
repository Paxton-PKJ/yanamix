package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerState

class AndroidMpvEventTest {
    private fun event(
        id: Int,
        name: String? = null,
        format: Int = AndroidMpvConstants.FormatNone,
        value: Double = 0.0,
    ) = AndroidMpvNativeEvent(
        id, 0, 0L, if (name == null) AndroidMpvConstants.DataNone else AndroidMpvConstants.DataProperty,
        name, format, null, value, value.toLong(), value != 0.0, 0, null, null, null, 0,
    )

    private suspend fun AndroidMpvEngine.property(
        name: String, format: Int = AndroidMpvConstants.FormatNone, value: Double = 0.0,
    ) = processEvent(event(AndroidMpvConstants.EventPropertyChange, name, format, value))

    @Test
    fun firstFrameFollowsFileLoadedOnceEvenWhenStartingPaused() = runTest {
        val engine = AndroidMpvEngine(scope = backgroundScope)
        val first = MpvEngineEvent.Player(PlayerEvent.FirstFrameRendered)
        val restart = event(AndroidMpvConstants.EventPlaybackRestart)
        repeat(2) {
            engine.processEvent(event(AndroidMpvConstants.EventStartFile))
            assertTrue(first !in engine.processEvent(restart))
            engine.processEvent(event(AndroidMpvConstants.EventFileLoaded))
            assertTrue(first !in engine.processEvent(event(AndroidMpvConstants.EventVideoReconfig)))
            assertEquals(listOf(first, MpvEngineEvent.State(PlayerState.Paused)), engine.processEvent(restart))
            engine.processEvent(event(AndroidMpvConstants.EventSeek))
            assertTrue(first !in engine.processEvent(restart))
            engine.processEvent(event(AndroidMpvConstants.EventEndFile))
            assertTrue(first !in engine.processEvent(restart))
        }
    }

    @Test
    fun unavailablePropertiesDoNotSeekToZeroOrStartPlayback() = runTest {
        val engine = AndroidMpvEngine(scope = backgroundScope)
        engine.processEvent(event(AndroidMpvConstants.EventFileLoaded))
        for (name in listOf("time-pos", "pause", "paused-for-cache", "speed")) {
            assertTrue(engine.property(name).isEmpty(), name)
        }
        assertTrue(engine.property("time-pos", AndroidMpvConstants.FormatFlag).isEmpty())
        assertEquals(listOf(MpvEngineEvent.State(PlayerState.Playing)), engine.property("pause", AndroidMpvConstants.FormatFlag))
        engine.property("duration", AndroidMpvConstants.FormatDouble, 12.0)
        val start = assertIs<MpvEngineEvent.Position>(engine.property("time-pos", AndroidMpvConstants.FormatDouble).single())
        assertEquals(0.seconds, start.position.position)
        assertEquals(12.seconds, start.position.duration)
        engine.property("duration")
        val next = assertIs<MpvEngineEvent.Position>(engine.property("time-pos", AndroidMpvConstants.FormatDouble, 1.0).single())
        assertNull(next.position.duration)
    }

    @Test
    fun cacheSpeedCanBecomeUnavailableWithoutEndingBuffering() = runTest {
        val engine = AndroidMpvEngine(scope = backgroundScope)
        engine.property("paused-for-cache", AndroidMpvConstants.FormatFlag, 1.0)
        val zero = assertIs<MpvEngineEvent.Buffering>(engine.property("cache-speed", AndroidMpvConstants.FormatInt64).single())
        assertEquals(0L, zero.buffering.downloadRateBytesPerSec)
        val unavailable = assertIs<MpvEngineEvent.Buffering>(engine.property("cache-speed").single())
        assertTrue(unavailable.buffering.isBuffering)
        assertNull(unavailable.buffering.downloadRateBytesPerSec)
    }
}
