package me.paxton.yanamix.ui.foundation.shortcut

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode

/**
 * Strict priority scopes for desktop keyboard shortcut dispatch, ordered from highest to lowest.
 */
enum class ShortcutScope {
    /** Priority 1 (highest): Active text-input focus guard. */
    TextInputGuard,

    /** Priority 2: Open player menus, dropdowns, speed wheel, or side sheets. */
    PlayerMenuOrSheet,

    /** Priority 3: Player overlay playback controls and fullscreen Escape. */
    PlayerOverlay,

    /** Priority 4: LIFO back stack (overlay dismissal, player exit, nav.goBack fallback). */
    BackStack,

    /** Priority 5 (lowest): Global desktop navigation shortcuts (Ctrl+K, Ctrl+F, Alt+Left). */
    GlobalNavigation,
}

/**
 * Platform-independent key event snapshot consumed by [DesktopShortcutRegistry].
 */
data class ShortcutKeyEvent(
    val key: Key,
    val type: KeyEventType,
    val isCtrlPressed: Boolean = false,
    val isMetaPressed: Boolean = false,
    val isAltPressed: Boolean = false,
    val isShiftPressed: Boolean = false,
    val isRepeat: Boolean = false,
) {
    val hasPrimaryModifier: Boolean
        get() = isCtrlPressed || isMetaPressed

    val isUnmodified: Boolean
        get() = !isCtrlPressed && !isMetaPressed && !isAltPressed && !isShiftPressed
}

fun KeyEvent.toShortcutKeyEvent(isRepeat: Boolean = false): ShortcutKeyEvent =
    ShortcutKeyEvent(
        key = key,
        type = type,
        isCtrlPressed = isCtrlPressed,
        isMetaPressed = isMetaPressed,
        isAltPressed = isAltPressed,
        isShiftPressed = isShiftPressed,
        isRepeat = isRepeat,
    )

/**
 * Registration handle for a back handler in [DesktopBackDispatcher].
 */
class BackHandlerRegistration internal constructor(
    internal var enabled: Boolean,
    internal var onBack: () -> Unit,
    private val onUnregister: (BackHandlerRegistration) -> Unit,
) {
    fun unregister() {
        onUnregister(this)
    }
}

/**
 * LIFO desktop back dispatcher mirroring AndroidX `OnBackPressedDispatcher` semantics.
 *
 * The last registered enabled handler consumes the back event first.
 */
class DesktopBackDispatcher {
    private val entries = mutableListOf<BackHandlerRegistration>()

    fun register(
        enabled: Boolean,
        onBack: () -> Unit,
    ): BackHandlerRegistration {
        lateinit var registration: BackHandlerRegistration
        registration = BackHandlerRegistration(
            enabled = enabled,
            onBack = onBack,
            onUnregister = { entries.remove(it) },
        )
        entries.add(registration)
        return registration
    }

    /**
     * Dispatches back to the topmost enabled handler in LIFO order.
     *
     * @return `true` if a handler consumed the event, `false` otherwise.
     */
    fun dispatchBack(): Boolean {
        val snapshot = entries.toList()
        for (index in snapshot.lastIndex downTo 0) {
            val entry = snapshot[index]
            if (entry.enabled) {
                entry.onBack()
                return true
            }
        }
        return false
    }
}

/**
 * Registration handle for a scoped shortcut handler in [DesktopShortcutRegistry].
 */
class ShortcutHandlerRegistration internal constructor(
    internal val scope: ShortcutScope,
    internal var enabled: Boolean,
    internal var handler: (ShortcutKeyEvent) -> Boolean,
    private val onUnregister: (ShortcutHandlerRegistration) -> Unit,
) {
    fun unregister() {
        onUnregister(this)
    }
}

/**
 * Shared desktop shortcut registry and hierarchical dispatcher.
 *
 * Dispatches keyboard events in strict priority order:
 * 1. [ShortcutScope.TextInputGuard] (suppresses unmodified and Shift-only text keys while a text field is focused)
 * 2. [ShortcutScope.PlayerMenuOrSheet]
 * 3. [ShortcutScope.PlayerOverlay]
 * 4. [ShortcutScope.BackStack]
 * 5. [ShortcutScope.GlobalNavigation]
 *
 * While [isPageLocked] is `true`, all shortcuts are suppressed so the root page-lock key gate
 * remains the sole arbiter of keyboard input.
 */
class DesktopShortcutRegistry(
    val backDispatcher: DesktopBackDispatcher = DesktopBackDispatcher(),
) {
    var isPageLocked: Boolean = false

    private val pressedKeys = mutableSetOf<Key>()
    private val focusedTextInputs = LinkedHashMap<Any, (() -> Unit)?>()
    private val scopedHandlers: Map<ShortcutScope, MutableList<ShortcutHandlerRegistration>> =
        ShortcutScope.entries.associateWith { mutableListOf() }

    val hasFocusedTextInput: Boolean
        get() = focusedTextInputs.isNotEmpty()

    fun setTextInputFocused(
        token: Any,
        focused: Boolean,
        onClearFocus: (() -> Unit)? = null,
    ) {
        if (focused) {
            focusedTextInputs[token] = onClearFocus
        } else {
            focusedTextInputs.remove(token)
        }
    }

    fun registerHandler(
        scope: ShortcutScope,
        enabled: Boolean = true,
        handler: (ShortcutKeyEvent) -> Boolean,
    ): ShortcutHandlerRegistration {
        val list = scopedHandlers.getValue(scope)
        lateinit var registration: ShortcutHandlerRegistration
        registration = ShortcutHandlerRegistration(
            scope = scope,
            enabled = enabled,
            handler = handler,
            onUnregister = { list.remove(it) },
        )
        list.add(registration)
        return registration
    }

    /** Clears held-key repeat state (e.g. when the desktop window loses focus). */
    fun resetPressedKeys() {
        pressedKeys.clear()
    }

    fun dispatch(event: KeyEvent): Boolean = dispatch(event.toShortcutKeyEvent())

    fun dispatch(event: ShortcutKeyEvent): Boolean {
        val effectiveEvent = trackRepeat(event)

        // When player page lock is active, suppress all shortcuts so playerPageLockKeyGate
        // controls all key input (Alt+F4, Tab refocus, unlock-focused Enter/Space).
        if (isPageLocked) {
            return false
        }

        // Priority 1: Active text-input guard.
        if (dispatchScope(ShortcutScope.TextInputGuard, effectiveEvent)) {
            return true
        }
        if (hasFocusedTextInput) {
            val isTextTypingKey = !effectiveEvent.isCtrlPressed &&
                !effectiveEvent.isMetaPressed &&
                !effectiveEvent.isAltPressed &&
                effectiveEvent.key != Key.Escape
            if (isTextTypingKey) {
                return false
            }
            // Escape while a text field is focused: if a player menu/sheet (e.g. DanmakuControlPanel)
            // is open, let Priority 2 dismiss that panel immediately; otherwise clear text focus.
            if (effectiveEvent.key == Key.Escape &&
                effectiveEvent.type == KeyEventType.KeyDown &&
                effectiveEvent.isUnmodified &&
                !hasEnabledHandlers(ShortcutScope.PlayerMenuOrSheet)
            ) {
                if (effectiveEvent.isRepeat) return true
                val clearFocus = focusedTextInputs.values.lastOrNull()
                if (clearFocus != null) {
                    clearFocus()
                    return true
                }
            }
        }

        // Priority 2..5 in strict descending order.
        if (dispatchScope(ShortcutScope.PlayerMenuOrSheet, effectiveEvent)) return true
        if (dispatchScope(ShortcutScope.PlayerOverlay, effectiveEvent)) return true
        if (dispatchScope(ShortcutScope.BackStack, effectiveEvent)) return true
        if (dispatchScope(ShortcutScope.GlobalNavigation, effectiveEvent)) return true

        return false
    }

    private fun trackRepeat(event: ShortcutKeyEvent): ShortcutKeyEvent {
        return when (event.type) {
            KeyEventType.KeyDown -> {
                val repeated = event.isRepeat || !pressedKeys.add(event.key)
                if (repeated != event.isRepeat) event.copy(isRepeat = repeated) else event
            }

            KeyEventType.KeyUp -> {
                pressedKeys.remove(event.key)
                event
            }

            else -> event
        }
    }

    private fun hasEnabledHandlers(scope: ShortcutScope): Boolean =
        scopedHandlers.getValue(scope).any { it.enabled }

    private fun dispatchScope(
        scope: ShortcutScope,
        event: ShortcutKeyEvent,
    ): Boolean {
        val snapshot = scopedHandlers.getValue(scope).toList()
        for (index in snapshot.lastIndex downTo 0) {
            val registration = snapshot[index]
            if (registration.enabled && registration.handler(event)) {
                return true
            }
        }
        return false
    }
}

/**
 * CompositionLocal providing the active [DesktopShortcutRegistry] in desktop pointer mode.
 * `null` on Android mobile / Android TV and in tests that do not install desktop shortcuts.
 */
val LocalDesktopShortcutRegistry = staticCompositionLocalOf<DesktopShortcutRegistry?> { null }

/**
 * Registers a LIFO back handler with [dispatcher], mirroring AndroidX `BackHandler`.
 */
@Composable
fun DesktopBackHandler(
    dispatcher: DesktopBackDispatcher,
    enabled: Boolean,
    onBack: () -> Unit,
) {
    val currentOnBack by rememberUpdatedState(onBack)
    val registration = remember(dispatcher) {
        dispatcher.register(enabled = enabled, onBack = { currentOnBack() })
    }
    SideEffect {
        registration.enabled = enabled
    }
    DisposableEffect(dispatcher, registration) {
        onDispose {
            registration.unregister()
        }
    }
}

/**
 * Registers a scoped keyboard shortcut handler in [LocalDesktopShortcutRegistry] when running
 * in desktop [InputMode.Pointer].
 */
@Composable
fun DesktopShortcutHandler(
    scope: ShortcutScope,
    enabled: Boolean = true,
    handler: (ShortcutKeyEvent) -> Boolean,
) {
    val registry = LocalDesktopShortcutRegistry.current ?: return
    val inputMode = LocalInputMode.current
    val effectiveEnabled = enabled && inputMode == InputMode.Pointer
    val currentHandler by rememberUpdatedState(handler)
    val registration = remember(registry, scope) {
        registry.registerHandler(
            scope = scope,
            enabled = effectiveEnabled,
            handler = { event -> currentHandler(event) },
        )
    }
    SideEffect {
        registration.enabled = effectiveEnabled
    }
    DisposableEffect(registry, registration) {
        onDispose {
            registration.unregister()
        }
    }
}

/**
 * Tracks focus on a text input composable so unmodified and Shift-only single-key shortcuts
 * are suppressed while the user is typing on desktop.
 */
fun Modifier.desktopTextInputShortcutGuard(): Modifier = composed {
    val registry = LocalDesktopShortcutRegistry.current ?: return@composed this
    val focusManager = LocalFocusManager.current
    val token = remember { Any() }
    DisposableEffect(registry, token) {
        onDispose {
            registry.setTextInputFocused(token, focused = false)
        }
    }
    this.onFocusChanged { focusState ->
        registry.setTextInputFocused(
            token = token,
            focused = focusState.hasFocus,
            onClearFocus = { focusManager.clearFocus() },
        )
    }
}
