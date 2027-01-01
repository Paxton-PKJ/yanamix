package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.foundation.shortcut.DesktopShortcutRegistry
import me.paxton.yanamix.ui.foundation.shortcut.LocalDesktopShortcutRegistry
import me.paxton.yanamix.ui.foundation.shortcut.ShortcutKeyEvent
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

@OptIn(ExperimentalTestApi::class)
class PlayerOverlayKeyboardShortcutsTest {

    private fun pressAndRelease(
        registry: DesktopShortcutRegistry,
        key: Key,
        isShiftPressed: Boolean = false,
    ): Boolean {
        val down = registry.dispatch(
            ShortcutKeyEvent(
                key = key,
                type = KeyEventType.KeyDown,
                isShiftPressed = isShiftPressed,
            ),
        )
        registry.dispatch(
            ShortcutKeyEvent(
                key = key,
                type = KeyEventType.KeyUp,
                isShiftPressed = isShiftPressed,
            ),
        )
        return down
    }

    @Test
    fun playbackShortcutsTriggerCallbacksIgnoreToggleRepeatsAndClampSeeks() = runComposeUiTest {
        val registry = DesktopShortcutRegistry()
        var playPauseCount = 0
        var fullscreenCount = 0
        var statsCount = 0
        var prevCount = 0
        var nextCount = 0
        val seeks = mutableListOf<Duration>()
        var currentPosition = PlayerPosition(position = 30.seconds, duration = 100.seconds)

        setContent {
            CompositionLocalProvider(
                LocalInputMode provides InputMode.Pointer,
                LocalDesktopShortcutRegistry provides registry,
            ) {
                Box(Modifier.background(Color.Black).size(900.dp, 600.dp)) {
                    PlayerOverlayContent(
                        state = PlayerState.Paused,
                        positionProvider = { currentPosition },
                        buffering = PlayerBufferingState(isBuffering = false),
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(),
                        sources = emptyList(),
                        commandError = null,
                        onPlayPause = { playPauseCount++ },
                        onSeek = { seeks += it },
                        onStop = {},
                        onExit = {},
                        onVideoSelected = {},
                        onAudioSelected = {},
                        onSubtitleSelected = {},
                        onSourceSelected = {},
                        onToggleStats = { statsCount++ },
                        isFullscreen = false,
                        onToggleFullscreen = { fullscreenCount++ },
                        showEpisodeNavigation = true,
                        onPlayPrevious = { prevCount++ },
                        onPlayNext = { nextCount++ },
                        pageLock = PlayerPageLockState(),
                    )
                }
            }
        }
        waitForIdle()

        // Space and K toggle play/pause; held repeat KeyDown is ignored but consumed.
        assertTrue(registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyDown)))
        assertTrue(registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyDown)))
        registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyUp))
        assertTrue(pressAndRelease(registry, Key.K))
        assertEquals(2, playPauseCount)

        // Left/Right seek 5s, J/L seek 10s, clamped to [0, duration].
        assertTrue(pressAndRelease(registry, Key.DirectionLeft))
        assertTrue(pressAndRelease(registry, Key.DirectionRight))
        assertTrue(pressAndRelease(registry, Key.J))
        assertTrue(pressAndRelease(registry, Key.L))
        currentPosition = PlayerPosition(position = 3.seconds, duration = 100.seconds)
        assertTrue(pressAndRelease(registry, Key.DirectionLeft))
        currentPosition = PlayerPosition(position = 95.seconds, duration = 100.seconds)
        assertTrue(pressAndRelease(registry, Key.L))
        assertEquals(
            listOf(25.seconds, 35.seconds, 20.seconds, 40.seconds, 0.seconds, 100.seconds),
            seeks,
        )

        // F toggles fullscreen, I toggles stats, Shift+P/N switch episodes.
        assertTrue(pressAndRelease(registry, Key.F))
        assertTrue(pressAndRelease(registry, Key.I))
        assertTrue(pressAndRelease(registry, Key.P, isShiftPressed = true))
        assertTrue(pressAndRelease(registry, Key.N, isShiftPressed = true))
        assertEquals(1, fullscreenCount)
        assertEquals(1, statsCount)
        assertEquals(1, prevCount)
        assertEquals(1, nextCount)
    }

    @Test
    fun escapeExitsFullscreenBeforeFallingThroughToBackStackAndClosesMenuFirst() = runComposeUiTest {
        val registry = DesktopShortcutRegistry()
        var isFullscreen by mutableStateOf(true)
        var exitCount = 0
        var backStackHandled = 0

        registry.registerHandler(me.paxton.yanamix.ui.foundation.shortcut.ShortcutScope.BackStack) { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                backStackHandled++
                true
            } else {
                false
            }
        }

        setContent {
            CompositionLocalProvider(
                LocalInputMode provides InputMode.Pointer,
                LocalDesktopShortcutRegistry provides registry,
            ) {
                Box(Modifier.background(Color.Black).size(900.dp, 600.dp)) {
                    PlayerOverlayContent(
                        state = PlayerState.Paused,
                        positionProvider = { PlayerPosition(position = 10.seconds, duration = 100.seconds) },
                        buffering = PlayerBufferingState(isBuffering = false),
                        tracks = PlayerTracks(
                            audio = listOf(PlayerAudioTrack(id = "a1", displayName = "Japanese", language = "ja")),
                        ),
                        selected = SelectedTrackState(),
                        sources = emptyList(),
                        commandError = null,
                        onPlayPause = {},
                        onSeek = {},
                        onStop = {},
                        onExit = { exitCount++ },
                        onVideoSelected = {},
                        onAudioSelected = {},
                        onSubtitleSelected = {},
                        onSourceSelected = {},
                        isFullscreen = isFullscreen,
                        onToggleFullscreen = { isFullscreen = !isFullscreen },
                        pageLock = PlayerPageLockState(),
                    )
                }
            }
        }
        waitForIdle()

        // Open audio track menu first; first Escape closes the menu without exiting fullscreen.
        onNodeWithContentDescription("音轨").performClick()
        waitForIdle()
        assertTrue(pressAndRelease(registry, Key.Escape))
        waitForIdle()
        assertTrue(isFullscreen, "Escape should close open player menu before exiting fullscreen")
        assertEquals(0, backStackHandled)

        // Second Escape exits fullscreen while keeping player open.
        assertTrue(pressAndRelease(registry, Key.Escape))
        waitForIdle()
        assertFalse(isFullscreen, "Escape in fullscreen should exit fullscreen first")
        assertEquals(0, backStackHandled)
        assertEquals(0, exitCount)

        // Third Escape (now windowed) falls through to BackStack.
        assertTrue(pressAndRelease(registry, Key.Escape))
        waitForIdle()
        assertEquals(1, backStackHandled)
    }

    @Test
    fun pageLockAndFocusedTextInputSuppressPlayerShortcuts() = runComposeUiTest {
        val registry = DesktopShortcutRegistry()
        val lockState = PlayerPageLockState()
        var playPauseCount = 0
        var fullscreenCount = 0
        var seekCount = 0

        setContent {
            CompositionLocalProvider(
                LocalInputMode provides InputMode.Pointer,
                LocalDesktopShortcutRegistry provides registry,
            ) {
                Box(Modifier.background(Color.Black).size(900.dp, 600.dp)) {
                    PlayerOverlayContent(
                        state = PlayerState.Paused,
                        positionProvider = { PlayerPosition(position = 20.seconds, duration = 100.seconds) },
                        buffering = PlayerBufferingState(isBuffering = false),
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(),
                        sources = emptyList(),
                        commandError = null,
                        onPlayPause = { playPauseCount++ },
                        onSeek = { seekCount++ },
                        onStop = {},
                        onExit = {},
                        onVideoSelected = {},
                        onAudioSelected = {},
                        onSubtitleSelected = {},
                        onSourceSelected = {},
                        isFullscreen = true,
                        onToggleFullscreen = { fullscreenCount++ },
                        pageLock = lockState,
                    )
                }
            }
        }
        waitForIdle()

        // Focused text input suppresses playback shortcuts.
        val token = Any()
        registry.setTextInputFocused(token, focused = true)
        assertFalse(pressAndRelease(registry, Key.Spacebar))
        assertFalse(pressAndRelease(registry, Key.F))
        assertFalse(pressAndRelease(registry, Key.J))
        assertEquals(0, playPauseCount)
        assertEquals(0, fullscreenCount)
        assertEquals(0, seekCount)
        registry.setTextInputFocused(token, focused = false)

        // Page lock suppresses all player shortcuts and Escape.
        lockState.lock()
        waitForIdle()
        assertFalse(pressAndRelease(registry, Key.Spacebar))
        assertFalse(pressAndRelease(registry, Key.F))
        assertFalse(pressAndRelease(registry, Key.DirectionRight))
        assertFalse(pressAndRelease(registry, Key.Escape))
        assertEquals(0, playPauseCount)
        assertEquals(0, fullscreenCount)
        assertEquals(0, seekCount)
    }

    @Test
    fun pointerModeDismissesVideoEnhancementMenuFirstAndDispatchesMediaKeysOnce() = runComposeUiTest {
        val registry = DesktopShortcutRegistry()
        var isFullscreen by mutableStateOf(true)
        var playPauseCount = 0
        var stopCount = 0
        var prevCount = 0
        var nextCount = 0
        var exitCount = 0
        var backStackHandled = 0
        val seeks = mutableListOf<Duration>()
        val selectedModes = mutableListOf<VideoEnhancementMode>()
        val windowKeyDownConsumed = mutableListOf<Pair<Key, Boolean>>()
        val language = AppLanguageSettings.lockedDisplayLanguage
        val anime4kLabel = resolveAppString(language, AppStrings.player_anime4k_enhancement)
        val qualityLabel = resolveAppString(language, AppStrings.player_enhancement_quality)

        registry.registerHandler(me.paxton.yanamix.ui.foundation.shortcut.ShortcutScope.BackStack) { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                backStackHandled++
                true
            } else {
                false
            }
        }

        setContent {
            CompositionLocalProvider(
                LocalInputMode provides InputMode.Pointer,
                LocalDesktopShortcutRegistry provides registry,
            ) {
                // Mirror desktop Window(onPreviewKeyEvent = { registry.dispatch(it) }) wrapping PlayerOverlayContent.
                Box(
                    Modifier
                        .background(Color.Black)
                        .size(900.dp, 600.dp)
                        .onPreviewKeyEvent { keyEvent ->
                            val consumed = registry.dispatch(keyEvent)
                            if (keyEvent.type == KeyEventType.KeyDown) {
                                windowKeyDownConsumed += keyEvent.key to consumed
                            }
                            consumed
                        },
                ) {
                    PlayerOverlayContent(
                        state = PlayerState.Paused,
                        positionProvider = { PlayerPosition(position = 20.seconds, duration = 100.seconds) },
                        buffering = PlayerBufferingState(isBuffering = false),
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(),
                        sources = emptyList(),
                        commandError = null,
                        onPlayPause = { playPauseCount++ },
                        onSeek = { seeks += it },
                        onStop = { stopCount++ },
                        onExit = { exitCount++ },
                        onVideoSelected = {},
                        onAudioSelected = {},
                        onSubtitleSelected = {},
                        onSourceSelected = {},
                        isFullscreen = isFullscreen,
                        onToggleFullscreen = { isFullscreen = !isFullscreen },
                        showEpisodeNavigation = true,
                        onPlayPrevious = { prevCount++ },
                        onPlayNext = { nextCount++ },
                        videoEnhancementMode = VideoEnhancementMode.Off,
                        onVideoEnhancementModeSelected = { selectedModes += it },
                        pageLock = PlayerPageLockState(),
                    )
                }
            }
        }
        waitForIdle()

        // Opening the Anime4K quality menu and pressing Escape via registry closes only the menu.
        onNodeWithContentDescription(anime4kLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText(qualityLabel).assertExists()

        assertTrue(pressAndRelease(registry, Key.Escape))
        waitForIdle()

        onNodeWithText(qualityLabel).assertDoesNotExist()
        assertTrue(isFullscreen, "Escape should close video enhancement menu before exiting fullscreen")
        assertEquals(0, backStackHandled)
        assertEquals(0, exitCount)
        assertEquals(emptyList(), selectedModes)

        // Single MediaPlayPause press through window dispatch -> unconsumed by registry -> handled once by overlay.
        onNodeWithTag(PlayerOverlayRootTestTag).requestFocus()
        waitForIdle()
        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput { pressKey(Key.MediaPlayPause) }
        waitForIdle()
        assertEquals(listOf(Key.MediaPlayPause to false), windowKeyDownConsumed)
        assertEquals(1, playPauseCount)

        // Single Space press through the same two-layer chain: consumed by registry, not double-handled by overlay.
        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals(Key.Spacebar to true, windowKeyDownConsumed.last())
        assertEquals(2, playPauseCount)

        // Single DirectionRight press through the same two-layer chain: consumed by registry (5s seek once).
        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(Key.DirectionRight to true, windowKeyDownConsumed.last())
        assertEquals(listOf(25.seconds), seeks)

        // Remaining #121 media transport keys still work once each under Pointer mode.
        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput {
            pressKey(Key.MediaStop)
            pressKey(Key.MediaRewind)
            pressKey(Key.MediaFastForward)
            pressKey(Key.MediaNext)
            pressKey(Key.MediaPrevious)
        }
        waitForIdle()
        assertEquals(1, stopCount)
        assertEquals(listOf(25.seconds, 10.seconds, 30.seconds), seeks)
        assertEquals(1, nextCount)
        assertEquals(1, prevCount)
    }

    @Test
    fun pointerModeRetainsHiddenWakeAndMediaKeysAndRespectsPageLock() = runComposeUiTest {
        mainClock.autoAdvance = false
        val registry = DesktopShortcutRegistry()
        val lockState = PlayerPageLockState()
        var playPauseCount = 0
        var exitCount = 0
        val windowKeyDownConsumed = mutableListOf<Pair<Key, Boolean>>()

        setContent {
            CompositionLocalProvider(
                LocalInputMode provides InputMode.Pointer,
                LocalDesktopShortcutRegistry provides registry,
            ) {
                Box(
                    Modifier
                        .background(Color.Black)
                        .size(900.dp, 600.dp)
                        .onPreviewKeyEvent { keyEvent ->
                            val consumed = registry.dispatch(keyEvent)
                            if (keyEvent.type == KeyEventType.KeyDown) {
                                windowKeyDownConsumed += keyEvent.key to consumed
                            }
                            consumed
                        },
                ) {
                    PlayerOverlayContent(
                        state = PlayerState.Playing,
                        positionProvider = { PlayerPosition(position = 30.seconds, duration = 100.seconds) },
                        buffering = PlayerBufferingState(isBuffering = false),
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(),
                        sources = emptyList(),
                        commandError = null,
                        onPlayPause = { playPauseCount++ },
                        onSeek = {},
                        onStop = {},
                        onExit = { exitCount++ },
                        onVideoSelected = {},
                        onAudioSelected = {},
                        onSubtitleSelected = {},
                        onSourceSelected = {},
                        pageLock = lockState,
                    )
                }
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        // Focus overlay in Pointer mode, then let controls auto-hide.
        onNodeWithTag(PlayerOverlayRootTestTag).requestFocus()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        mainClock.advanceTimeBy((OverlayAutoHideDelay + OverlayFadeDuration + 1.seconds).inWholeMilliseconds)
        waitForIdle()
        onNodeWithContentDescription("暂停").assertDoesNotExist()

        // Hidden-state wake key (DirectionCenter): unconsumed by window registry, wakes overlay without toggling playback.
        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput { pressKey(Key.DirectionCenter) }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(Key.DirectionCenter to false, windowKeyDownConsumed.last())
        onNodeWithContentDescription("暂停").assertExists()
        assertEquals(0, playPauseCount)

        // Keyboard wake focused Play/Pause (pausing auto-hide per #133). Return focus to root so auto-hide resumes,
        // then press MediaPlayPause once: unconsumed by window registry, wakes overlay and triggers once.
        onNodeWithTag(PlayerOverlayRootTestTag).requestFocus()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        mainClock.advanceTimeBy((OverlayAutoHideDelay + OverlayFadeDuration + 1.seconds).inWholeMilliseconds)
        waitForIdle()
        onNodeWithContentDescription("暂停").assertDoesNotExist()

        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput { pressKey(Key.MediaPlayPause) }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(Key.MediaPlayPause to false, windowKeyDownConsumed.last())
        onNodeWithContentDescription("暂停").assertExists()
        assertEquals(1, playPauseCount)

        // Page lock suppresses both window shortcuts and overlay media keys.
        lockState.lock()
        registry.isPageLocked = true
        mainClock.advanceTimeByFrame()
        waitForIdle()
        onNodeWithTag(PlayerOverlayRootTestTag).assertDoesNotExist()
        onRoot().performKeyInput {
            pressKey(Key.MediaPlayPause)
            pressKey(Key.Spacebar)
            pressKey(Key.Escape)
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(1, playPauseCount)
        assertEquals(0, exitCount)
    }

    @Test
    fun pointerModeDispatchesUnhandledVolumeAndSpeedKeysOnceWhileRegistryOwnsSeekKeys() = runComposeUiTest {
        val registry = DesktopShortcutRegistry()
        val seeks = mutableListOf<Duration>()
        var volume by mutableFloatStateOf(0.5f)
        val volumeHistory = mutableListOf<Float>()
        var currentSpeed by mutableStateOf(PlaybackSpeed(1.0f))
        val speedHistory = mutableListOf<Float>()
        val boostEvents = mutableListOf<String>()
        val windowKeyDownConsumed = mutableListOf<Pair<Key, Boolean>>()

        setContent {
            CompositionLocalProvider(
                LocalInputMode provides InputMode.Pointer,
                LocalDesktopShortcutRegistry provides registry,
            ) {
                Box(
                    Modifier
                        .background(Color.Black)
                        .size(900.dp, 600.dp)
                        .onPreviewKeyEvent { keyEvent ->
                            val consumed = registry.dispatch(keyEvent)
                            if (keyEvent.type == KeyEventType.KeyDown) {
                                windowKeyDownConsumed += keyEvent.key to consumed
                            }
                            consumed
                        },
                ) {
                    PlayerOverlayContent(
                        state = PlayerState.Paused,
                        positionProvider = { PlayerPosition(position = 30.seconds, duration = 100.seconds) },
                        buffering = PlayerBufferingState(isBuffering = false),
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(),
                        sources = emptyList(),
                        commandError = null,
                        onPlayPause = {},
                        onSeek = { seeks += it },
                        onStop = {},
                        onExit = {},
                        onVideoSelected = {},
                        onAudioSelected = {},
                        onSubtitleSelected = {},
                        onSourceSelected = {},
                        volumeFraction = volume,
                        onVolumeChange = { next ->
                            volume = next
                            volumeHistory += next
                        },
                        currentSpeed = currentSpeed,
                        onSpeedSelected = { next ->
                            currentSpeed = PlaybackSpeed(next)
                            speedHistory += next
                        },
                        speedBoost = PlayerSpeedBoostController(
                            onStart = { boostEvents += "start:$it" },
                            onAdjust = { boostEvents += "adjust:$it" },
                            onEnd = { boostEvents += "end" },
                        ),
                        pageLock = PlayerPageLockState(),
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(PlayerOverlayRootTestTag).requestFocus()
        waitForIdle()

        // Registry-owned seek keys execute once via DesktopShortcutRegistry (not double-handled by handlePlayerOverlayKeyEvent).
        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionLeft)
        }
        waitForIdle()
        assertEquals(listOf(Key.DirectionRight to true, Key.DirectionLeft to true), windowKeyDownConsumed)
        assertEquals(listOf(35.seconds, 25.seconds), seeks)

        // Unhandled volume & speed keys fall through DesktopShortcutRegistry to handlePlayerOverlayKeyEvent once each.
        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput {
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionDown)
            pressKey(Key.RightBracket)
            pressKey(Key.LeftBracket)
            pressKey(Key.B)
            pressKey(Key.B)
        }
        waitForIdle()
        assertEquals(
            listOf(
                Key.DirectionRight to true,
                Key.DirectionLeft to true,
                Key.DirectionUp to false,
                Key.DirectionDown to false,
                Key.RightBracket to false,
                Key.LeftBracket to false,
                Key.B to false,
                Key.B to false,
            ),
            windowKeyDownConsumed,
        )
        assertEquals(listOf(0.6f, 0.5f), volumeHistory)
        assertEquals(2, speedHistory.size)
        assertTrue(speedHistory[0] > 1.0f, "RightBracket should step playback speed up")
        assertEquals(1.0f, speedHistory[1], "LeftBracket should step playback speed back to 1.0x")
        assertEquals(2, boostEvents.size)
        assertTrue(boostEvents[0].startsWith("start:"))
        assertEquals("end", boostEvents[1])
    }
}
