package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import kotlin.time.Duration
import kotlinx.coroutines.delay

/**
 * Shared focus-aware overlay visibility controller reused by [PlayerOverlayContent] and
 * [PlayerPageLockOverlay].
 *
 * Coordinates:
 * - Visibility state machine (`Visible -> FadingOut -> Hidden`)
 * - Interaction version counter to reset idle countdowns
 * - Descendant focus tracking so keyboard/D-pad focus can pause auto-hide
 * - Wake-and-refocus (`pendingFocus`) so keyboard wake moves focus onto the target control
 *   after recomposition brings unmounted controls back into the composition tree
 */
@Stable
internal class OverlayVisibilityController(
    initialVisibility: OverlayVisibilityState = OverlayVisibilityState.Visible,
) {
    var visibilityState: OverlayVisibilityState by mutableStateOf(initialVisibility)
        internal set

    var interactionVersion: Int by mutableIntStateOf(0)
        private set

    var hasDescendantFocus: Boolean by mutableStateOf(false)
        private set

    var isKeyboardFocusActive: Boolean by mutableStateOf(false)
        private set

    val shouldPauseAutoHideForFocus: Boolean
        get() = hasDescendantFocus && isKeyboardFocusActive

    var pendingFocus: Boolean by mutableStateOf(false)
        private set

    fun onInteraction() {
        interactionVersion += 1
        if (visibilityState == OverlayVisibilityState.Hidden ||
            visibilityState == OverlayVisibilityState.FadingOut
        ) {
            visibilityState = OverlayVisibilityState.Visible
        }
    }

    fun onPointerInteraction() {
        isKeyboardFocusActive = false
        onInteraction()
    }

    fun onKeyboardInteraction() {
        isKeyboardFocusActive = true
        onInteraction()
    }

    fun wakeAndRequestFocus() {
        isKeyboardFocusActive = true
        pendingFocus = true
        onInteraction()
    }

    fun hideNow() {
        pendingFocus = false
        isKeyboardFocusActive = false
        visibilityState = OverlayVisibilityState.Hidden
    }

    fun onFocusChanged(hasDescendantFocus: Boolean) {
        this.hasDescendantFocus = hasDescendantFocus
    }

    fun consumePendingFocus(): Boolean {
        if (!pendingFocus || visibilityState == OverlayVisibilityState.Hidden) {
            return false
        }
        pendingFocus = false
        return true
    }
}

@Composable
internal fun rememberOverlayVisibilityController(
    initialVisibility: OverlayVisibilityState = OverlayVisibilityState.Visible,
): OverlayVisibilityController = remember {
    OverlayVisibilityController(initialVisibility = initialVisibility)
}

/**
 * Drives the auto-hide countdown for [controller].
 *
 * When [shouldAutoHide] is true and [autoHideDelay] is non-null, transitions
 * `Visible -> FadingOut -> Hidden` after [autoHideDelay] + [fadeDuration].
 * When [shouldAutoHide] is false or [autoHideDelay] is null, keeps the overlay [OverlayVisibilityState.Visible]
 * unless it was explicitly hidden via [OverlayVisibilityController.hideNow] while [keepHiddenWhenAlreadyHidden]
 * is true.
 */
@Composable
internal fun OverlayAutoHideEffect(
    controller: OverlayVisibilityController,
    shouldAutoHide: Boolean,
    autoHideDelay: Duration?,
    forceVisible: Boolean = false,
    fadeDuration: Duration = OverlayFadeDuration,
) {
    LaunchedEffect(controller, controller.interactionVersion, shouldAutoHide, autoHideDelay, forceVisible) {
        if (controller.visibilityState == OverlayVisibilityState.Hidden) {
            if (forceVisible) {
                controller.visibilityState = OverlayVisibilityState.Visible
            }
            return@LaunchedEffect
        }
        if (shouldAutoHide && autoHideDelay != null) {
            controller.visibilityState = OverlayVisibilityState.Visible
            delay(autoHideDelay)
            controller.visibilityState = OverlayVisibilityState.FadingOut
            delay(fadeDuration)
            if (controller.visibilityState == OverlayVisibilityState.FadingOut) {
                controller.visibilityState = OverlayVisibilityState.Hidden
            }
        } else {
            controller.visibilityState = OverlayVisibilityState.Visible
        }
    }
}

/**
 * Keys that wake a hidden/fading overlay and move focus onto its primary control.
 */
internal fun isOverlayWakeKey(key: Key): Boolean =
    key == Key.Tab ||
        key == Key.DirectionUp ||
        key == Key.DirectionDown ||
        key == Key.DirectionLeft ||
        key == Key.DirectionRight ||
        key == Key.DirectionCenter ||
        key == Key.Enter ||
        key == Key.NumPadEnter ||
        key == Key.Spacebar ||
        key == Key.Menu

/**
 * Keys that dismiss an open speed wheel or hide the overlay back to its root wake target.
 */
internal fun isOverlayDismissKey(key: Key): Boolean =
    key == Key.Escape || key == Key.Back
