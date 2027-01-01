package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@OptIn(ExperimentalTestApi::class, InternalComposeTracingApi::class)
class PlayerOverlayKeyboardWakeTest {
    private val pauseLabel = "暂停"
    private val speedLabel = "播放速度"

    @AfterTest
    fun resetTracer() {
        Composer.setTracer(IdleTracer)
    }

    @Test
    fun wakeKeysRevealHiddenOverlayAndFocusPrimaryPlayPauseWithoutTriggeringPlaybackToggle() {
        val wakeKeys = listOf(
            Key.Tab,
            Key.DirectionRight,
            Key.DirectionCenter,
            Key.Enter,
            Key.Spacebar,
            Key.Menu,
        )
        for (wakeKey in wakeKeys) {
            var playPauseClicks = 0
            runComposeUiTest {
                setContent {
                    Harness(
                        state = PlayerState.Playing,
                        onPlayPause = { playPauseClicks++ },
                    )
                }

                advancePastAutoHide()
                onNodeWithContentDescription(pauseLabel).assertDoesNotExist()

                onNodeWithTag(OverlayRootTag).performKeyInput { pressKey(wakeKey) }
                waitForIdle()

                onNodeWithContentDescription(pauseLabel)
                    .assertExists("Wake key $wakeKey must reveal overlay controls")
                    .assertIsFocused()
                assertEquals(
                    0,
                    playPauseClicks,
                    "Wake key $wakeKey must only reveal and focus Play/Pause, not toggle playback on wake",
                )
            }
        }
    }

    @Test
    fun focusedDescendantPausesAutoHideIndefinitelyUntilEscapeDismissesOverlay() = runComposeUiTest {
        setContent { Harness(state = PlayerState.Playing) }

        advancePastAutoHide()
        onNodeWithContentDescription(pauseLabel).assertDoesNotExist()

        onNodeWithTag(OverlayRootTag).performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNodeWithContentDescription(pauseLabel).assertExists().assertIsFocused()

        // Advance well past the 3-second default auto-hide timeout while Play/Pause holds focus.
        mainClock.advanceTimeBy(15_000)
        waitForIdle()
        onNodeWithContentDescription(pauseLabel)
            .assertExists("Focused descendant must pause auto-hide indefinitely")
            .assertIsFocused()

        // Escape hides overlay and returns focus to root wake target.
        onNodeWithContentDescription(pauseLabel).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithContentDescription(pauseLabel).assertDoesNotExist()
        onNodeWithTag(OverlayRootTag).assertIsFocused()

        // Pressing a wake key from root wake target reveals and refocuses Play/Pause again.
        onNodeWithTag(OverlayRootTag).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithContentDescription(pauseLabel).assertExists().assertIsFocused()
    }

    @Test
    fun escapeAndBackCollapseExpandedSpeedWheelFirstAndReturnFocusToSpeedButton() {
        for (dismissKey in listOf(Key.Escape, Key.Back)) {
            runComposeUiTest {
                setContent {
                    Harness(
                        state = PlayerState.Playing,
                        onSpeedSelected = {},
                    )
                }

                // Expand the speed wheel via its value trigger.
                onNodeWithText("1.00×").assertExists().performClick()
                waitForIdle()
                // Wheel exposes neighboring 0.25x ticks such as 1.25×.
                onNodeWithText("1.25×").assertExists()

                // Press Escape or Back: should collapse the wheel without hiding the overlay.
                onNodeWithTag(OverlayRootTag).performKeyInput { pressKey(dismissKey) }
                waitForIdle()

                val wheelTickCount = onAllNodesWithText("1.25×").fetchSemanticsNodes().size
                assertEquals(0, wheelTickCount, "Expected $dismissKey to collapse speed wheel")
                onNodeWithContentDescription(pauseLabel)
                    .assertExists("$dismissKey must collapse speed wheel without hiding the overlay")
                onNodeWithText("1.00×").assertExists().assertIsFocused()
            }
        }
    }

    @Test
    fun autoHideTimeoutOffKeepsControlsVisibleAndThirtySecondsDelaysAutoHide() {
        runComposeUiTest {
            setContent {
                Harness(
                    state = PlayerState.Playing,
                    interactionOptions = PlayerOverlayInteractionOptions(autoHideTimeout = null),
                )
            }

            mainClock.advanceTimeBy(60_000)
            waitForIdle()
            onNodeWithContentDescription(pauseLabel)
                .assertExists("autoHideTimeout = null (Off) must keep controls visible throughout playback")
        }

        runComposeUiTest {
            setContent {
                Harness(
                    state = PlayerState.Playing,
                    interactionOptions = PlayerOverlayInteractionOptions(autoHideTimeout = 30.seconds),
                )
            }

            mainClock.advanceTimeBy(25_000)
            waitForIdle()
            onNodeWithContentDescription(pauseLabel)
                .assertExists("Controls must remain visible before 30s timeout elapses")

            mainClock.advanceTimeBy(6_000)
            waitForIdle()
            onNodeWithContentDescription(pauseLabel).assertDoesNotExist()
        }
    }

    @Test
    fun remoteInputProfileWakesOverlayOnDpadKeys() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalInputProfile provides InputProfile.Remote) {
                Harness(state = PlayerState.Playing)
            }
        }

        advancePastAutoHide()
        onNodeWithContentDescription(pauseLabel).assertDoesNotExist()

        onNodeWithTag(OverlayRootTag).performKeyInput { pressKey(Key.DirectionCenter) }
        waitForIdle()
        onNodeWithContentDescription(pauseLabel).assertExists().assertIsFocused()
    }

    @Test
    fun escapeDismissalKeepsPositionReadScopeUnsubscribedWhileHidden() {
        val position = mutableStateOf(PlayerPosition(10.seconds, 100.seconds))
        val overlayBodies = BodyCounter("me.paxton.yanamix.videoplayer.ui.PlayerOverlayContent (")
        val controlsBodies = BodyCounter("me.paxton.yanamix.videoplayer.ui.PlayerOverlayControls (")

        runComposeUiTest {
            mainClock.autoAdvance = false
            Composer.setTracer(object : CompositionTracer {
                override fun isTraceInProgress(): Boolean = true
                override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                    overlayBodies.accept(info)
                    controlsBodies.accept(info)
                }
                override fun traceEventEnd() = Unit
            })
            setContent { Harness(state = PlayerState.Playing, position = position) }
            mainClock.advanceTimeByFrame()
            waitForIdle()

            onNodeWithTag(OverlayRootTag).performKeyInput { pressKey(Key.Escape) }
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onNodeWithText("00:10").assertDoesNotExist()
            assertTrue(overlayBodies.count > 0)

            val overlayBaseline = overlayBodies.count
            val controlsBaseline = controlsBodies.count
            for (second in 11..15) {
                position.value = PlayerPosition(second.seconds, 100.seconds)
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }

            assertEquals(overlayBaseline, overlayBodies.count)
            assertEquals(controlsBaseline, controlsBodies.count)
        }
    }

    private fun ComposeUiTest.advancePastAutoHide(delay: Duration = OverlayAutoHideDelay) {
        mainClock.advanceTimeBy((delay + OverlayFadeDuration + 1.seconds).inWholeMilliseconds)
        waitForIdle()
    }

    @Composable
    private fun Harness(
        state: PlayerState,
        position: MutableState<PlayerPosition> = remember {
            mutableStateOf(PlayerPosition(10.seconds, 100.seconds))
        },
        interactionOptions: PlayerOverlayInteractionOptions = PlayerOverlayInteractionOptions(),
        onPlayPause: () -> Unit = {},
        onSpeedSelected: ((Float) -> Unit)? = null,
    ) {
        val provider: () -> PlayerPosition = remember(position) { { position.value } }
        Box(Modifier.background(Color.Black).size(width = 900.dp, height = 600.dp)) {
            PlayerOverlayContent(
                state = state,
                positionProvider = provider,
                buffering = PlayerBufferingState(isBuffering = false),
                tracks = PlayerTracks(),
                selected = SelectedTrackState(),
                sources = emptyList(),
                commandError = null,
                onPlayPause = onPlayPause,
                onSeek = {},
                onStop = {},
                onExit = {},
                onVideoSelected = {},
                onAudioSelected = {},
                onSubtitleSelected = {},
                onSourceSelected = {},
                interactionOptions = interactionOptions,
                currentSpeed = PlaybackSpeed.Normal,
                onSpeedSelected = onSpeedSelected,
                pageLock = PlayerPageLockState(),
                modifier = Modifier.testTag(OverlayRootTag),
            )
        }
    }

    private class BodyCounter(private val prefix: String) {
        var count = 0
            private set

        fun accept(info: String) {
            if (info.startsWith(prefix)) count++
        }
    }

    private object IdleTracer : CompositionTracer {
        override fun isTraceInProgress(): Boolean = false
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) = Unit
        override fun traceEventEnd() = Unit
    }

    private companion object {
        const val OverlayRootTag = "player-overlay-root"
    }
}
