package me.paxton.yanamix.videoplayer.backend.mediamp

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.matchesSessionEpoch

/**
 * Host JVM contract tests verifying that Android's MediaMP backend exposes thread-safe
 * `currentSessionEpoch` and aligns with [MediampEventHub] + [MediampSessionEventMapper].
 */
class AndroidMediampSessionEpochContractTest {

    @Test
    fun androidMediampMediaPlayerOverridesCurrentSessionEpoch() {
        val getter = AndroidMediampMediaPlayer::class.java.getDeclaredMethod("getCurrentSessionEpoch")
        assertNotNull(getter, "AndroidMediampMediaPlayer must override MediaPlayer.currentSessionEpoch")
        assertEquals(Long::class.javaObjectType, getter.returnType)
    }

    @Test
    fun androidMediampMediaPlayerEpochFieldsAreVolatileForLockFreeReads() {
        val currentField = AndroidMediampMediaPlayerEpoch::class.java.getDeclaredField("current")
        val loadingField = AndroidMediampMediaPlayerEpoch::class.java.getDeclaredField("loading")
        val releasedField = AndroidMediampMediaPlayerEpoch::class.java.getDeclaredField("released")

        assertTrue(Modifier.isVolatile(currentField.modifiers), "current must be @Volatile")
        assertTrue(Modifier.isVolatile(loadingField.modifiers), "loading must be @Volatile")
        assertTrue(Modifier.isVolatile(releasedField.modifiers), "released must be @Volatile")
    }

    @Test
    fun androidEpochLifecycleUpdatesCurrentSessionEpochAcrossBeginInvalidateAndRelease() {
        val epoch = AndroidMediampMediaPlayerEpoch()
        assertNull(epoch.current)

        val e1 = epoch.begin()
        assertEquals(1L, e1)
        assertEquals(1L, epoch.current)

        val e2 = epoch.begin()
        assertEquals(2L, e2)
        assertEquals(2L, epoch.current)

        epoch.invalidate()
        assertNull(epoch.current)

        val e3 = epoch.begin()
        assertEquals(3L, e3)
        assertEquals(3L, epoch.current)

        epoch.release()
        assertNull(epoch.current)
        assertTrue(epoch.released)
    }

    @Test
    fun androidSessionEventsAreTaggedWhileGlobalSpeedAndSurfaceRemainUntagged() {
        val epoch = 5L
        val stateEvent = MediampSessionEventMapper.stateChanged(epoch, PlayerState.Loading, PlayerState.Playing)
        val posEvent = MediampSessionEventMapper.positionChanged(epoch, PlayerPosition(12.seconds))
        val speedEvent = PlayerEvent.SpeedChanged(PlaybackSpeed(1.25f))
        val surfaceEvent = PlayerEvent.SurfaceChanged(PlayerSurfaceHandle("android-surface"))

        assertEquals(epoch, stateEvent.sessionEpoch)
        assertEquals(epoch, posEvent.sessionEpoch)
        assertNull(speedEvent.sessionEpoch)
        assertNull(surfaceEvent.sessionEpoch)

        assertTrue(stateEvent.matchesSessionEpoch(epoch))
        assertFalse(stateEvent.matchesSessionEpoch(epoch + 1L))
        assertTrue(speedEvent.matchesSessionEpoch(epoch))
        assertTrue(speedEvent.matchesSessionEpoch(epoch + 1L))
        assertTrue(surfaceEvent.matchesSessionEpoch(epoch))
        assertTrue(surfaceEvent.matchesSessionEpoch(epoch + 1L))
    }
}
