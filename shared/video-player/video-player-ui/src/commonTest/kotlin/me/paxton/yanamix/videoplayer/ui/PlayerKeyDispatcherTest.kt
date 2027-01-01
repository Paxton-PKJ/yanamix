package me.paxton.yanamix.videoplayer.ui

import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.PlayerPosition

class PlayerKeyDispatcherTest {

    @Test
    fun mapsMediaTransportKeysRegardlessOfOverlayVisibility() {
        val expected = listOf(
            Key.MediaPlayPause to PlayerKeyAction.TogglePlayPause,
            Key.HeadsetHook to PlayerKeyAction.TogglePlayPause,
            Key.MediaPlay to PlayerKeyAction.Play,
            Key.MediaPause to PlayerKeyAction.Pause,
            Key.MediaStop to PlayerKeyAction.Stop,
            Key.MediaRewind to PlayerKeyAction.StepSeek(-PlayerKeySeekStep),
            Key.MediaStepBackward to PlayerKeyAction.StepSeek(-PlayerKeySeekStep),
            Key.MediaSkipBackward to PlayerKeyAction.StepSeek(-PlayerKeySeekStep),
            Key.MediaFastForward to PlayerKeyAction.StepSeek(PlayerKeySeekStep),
            Key.MediaStepForward to PlayerKeyAction.StepSeek(PlayerKeySeekStep),
            Key.MediaSkipForward to PlayerKeyAction.StepSeek(PlayerKeySeekStep),
            Key.MediaNext to PlayerKeyAction.NextEpisode,
            Key.MediaPrevious to PlayerKeyAction.PreviousEpisode,
        )

        expected.forEach { (key, action) ->
            assertEquals(action, mapPlayerKeyToAction(key, overlayVisible = false, hasOpenModal = false), "hidden $key")
            assertEquals(action, mapPlayerKeyToAction(key, overlayVisible = true, hasOpenModal = false), "visible $key")
        }
    }

    @Test
    fun dpadKeysWakeOverlayOnlyWhenHidden() {
        val dpadKeys = listOf(
            Key.DirectionCenter,
            Key.DirectionUp,
            Key.DirectionDown,
            Key.DirectionLeft,
            Key.DirectionRight,
            Key.Enter,
            Key.NumPadEnter,
        )

        dpadKeys.forEach { key ->
            assertEquals(
                PlayerKeyAction.WakeOverlay,
                mapPlayerKeyToAction(key, overlayVisible = false, hasOpenModal = false),
                "hidden $key should wake overlay",
            )
            assertNull(
                mapPlayerKeyToAction(key, overlayVisible = true, hasOpenModal = false),
                "visible $key should pass through for focus navigation/activation",
            )
        }
    }

    @Test
    fun menuKeyAlwaysWakesOrKeepsOverlayAlive() {
        assertEquals(PlayerKeyAction.WakeOverlay, mapPlayerKeyToAction(Key.Menu, overlayVisible = false, hasOpenModal = false))
        assertEquals(PlayerKeyAction.WakeOverlay, mapPlayerKeyToAction(Key.Menu, overlayVisible = true, hasOpenModal = false))
    }

    @Test
    fun backAndEscapeDismissModalOnlyWhenModalIsOpen() {
        assertEquals(
            PlayerKeyAction.DismissModal,
            mapPlayerKeyToAction(Key.Back, overlayVisible = true, hasOpenModal = true),
        )
        assertEquals(
            PlayerKeyAction.DismissModal,
            mapPlayerKeyToAction(Key.Escape, overlayVisible = true, hasOpenModal = true),
        )
        assertNull(mapPlayerKeyToAction(Key.Back, overlayVisible = true, hasOpenModal = false))
        assertNull(mapPlayerKeyToAction(Key.Escape, overlayVisible = true, hasOpenModal = false))
        assertNull(mapPlayerKeyToAction(Key.Back, overlayVisible = false, hasOpenModal = false))
    }

    @Test
    fun overlayNavigationKeyClassification() {
        assertTrue(isOverlayNavigationKey(Key.DirectionLeft))
        assertTrue(isOverlayNavigationKey(Key.DirectionRight))
        assertTrue(isOverlayNavigationKey(Key.DirectionUp))
        assertTrue(isOverlayNavigationKey(Key.DirectionDown))
        assertTrue(isOverlayNavigationKey(Key.DirectionCenter))
        assertTrue(isOverlayNavigationKey(Key.Tab))
        assertFalse(isOverlayNavigationKey(Key.Back))
        assertFalse(isOverlayNavigationKey(Key.A))
    }

    @Test
    fun computeStepSeekTargetClampsWithinMediaBounds() {
        val mid = PlayerPosition(position = 30.seconds, duration = 100.seconds)
        assertEquals(40.seconds, computeStepSeekTarget(mid, 10.seconds))
        assertEquals(20.seconds, computeStepSeekTarget(mid, (-10).seconds))

        val nearStart = PlayerPosition(position = 4.seconds, duration = 100.seconds)
        assertEquals(Duration.ZERO, computeStepSeekTarget(nearStart, (-10).seconds))

        val nearEnd = PlayerPosition(position = 95.seconds, duration = 100.seconds)
        assertEquals(100.seconds, computeStepSeekTarget(nearEnd, 10.seconds))

        val unknownDuration = PlayerPosition(position = 5.seconds, duration = null)
        assertEquals(Duration.ZERO, computeStepSeekTarget(unknownDuration, (-10).seconds))
        assertEquals(15.seconds, computeStepSeekTarget(unknownDuration, 10.seconds))
    }
}
