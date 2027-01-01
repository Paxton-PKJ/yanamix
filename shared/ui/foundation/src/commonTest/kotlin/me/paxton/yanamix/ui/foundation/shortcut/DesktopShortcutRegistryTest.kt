package me.paxton.yanamix.ui.foundation.shortcut

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopShortcutRegistryTest {

    @Test
    fun dispatchesScopesInStrictPriorityOrder() {
        val registry = DesktopShortcutRegistry()
        val trace = mutableListOf<String>()

        registry.registerHandler(ShortcutScope.GlobalNavigation) {
            trace += "global"
            false
        }
        registry.registerHandler(ShortcutScope.BackStack) {
            trace += "back"
            false
        }
        registry.registerHandler(ShortcutScope.PlayerOverlay) {
            trace += "player"
            false
        }
        registry.registerHandler(ShortcutScope.PlayerMenuOrSheet) {
            trace += "menu"
            false
        }
        registry.registerHandler(ShortcutScope.TextInputGuard) {
            trace += "text"
            false
        }

        val consumed = registry.dispatch(ShortcutKeyEvent(key = Key.F, type = KeyEventType.KeyDown))
        assertFalse(consumed)
        assertEquals(listOf("text", "menu", "player", "back", "global"), trace)
    }

    @Test
    fun higherPriorityScopeStopsLowerPriorityScopesWhenConsumed() {
        val registry = DesktopShortcutRegistry()
        val trace = mutableListOf<String>()

        registry.registerHandler(ShortcutScope.GlobalNavigation) {
            trace += "global"
            true
        }
        registry.registerHandler(ShortcutScope.BackStack) {
            trace += "back"
            true
        }
        registry.registerHandler(ShortcutScope.PlayerOverlay) {
            trace += "player"
            true
        }
        registry.registerHandler(ShortcutScope.PlayerMenuOrSheet) {
            trace += "menu"
            true
        }

        val consumed = registry.dispatch(ShortcutKeyEvent(key = Key.Escape, type = KeyEventType.KeyDown))
        assertTrue(consumed)
        assertEquals(listOf("menu"), trace)
    }

    @Test
    fun focusedTextInputSuppressesUnmodifiedAndShiftTypingKeysButAllowsModifiedAndEscape() {
        val registry = DesktopShortcutRegistry()
        val token = Any()
        var clearedFocus = 0
        var playerHandled = 0
        var globalHandled = 0

        registry.registerHandler(ShortcutScope.PlayerOverlay) { event ->
            if (!event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed) {
                playerHandled += 1
                true
            } else {
                false
            }
        }
        registry.registerHandler(ShortcutScope.GlobalNavigation) { event ->
            if (event.isCtrlPressed && event.key == Key.K) {
                globalHandled += 1
                true
            } else {
                false
            }
        }

        registry.setTextInputFocused(token, focused = true, onClearFocus = { clearedFocus += 1 })
        assertTrue(registry.hasFocusedTextInput)

        // Unmodified single-key shortcuts and Shift+P/N must pass through to text field (not consumed).
        val typingEvents = listOf(
            ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyDown),
            ShortcutKeyEvent(key = Key.F, type = KeyEventType.KeyDown),
            ShortcutKeyEvent(key = Key.J, type = KeyEventType.KeyDown),
            ShortcutKeyEvent(key = Key.K, type = KeyEventType.KeyDown),
            ShortcutKeyEvent(key = Key.L, type = KeyEventType.KeyDown),
            ShortcutKeyEvent(key = Key.I, type = KeyEventType.KeyDown),
            ShortcutKeyEvent(key = Key.DirectionLeft, type = KeyEventType.KeyDown),
            ShortcutKeyEvent(key = Key.DirectionRight, type = KeyEventType.KeyDown),
            ShortcutKeyEvent(key = Key.P, type = KeyEventType.KeyDown, isShiftPressed = true),
            ShortcutKeyEvent(key = Key.N, type = KeyEventType.KeyDown, isShiftPressed = true),
        )
        for (event in typingEvents) {
            assertFalse(registry.dispatch(event), "Typing key ${event.key} must not be consumed while text input has focus")
            registry.dispatch(event.copy(type = KeyEventType.KeyUp))
        }
        assertEquals(0, playerHandled)

        // Ctrl+K still dispatches to GlobalNavigation.
        assertTrue(registry.dispatch(ShortcutKeyEvent(key = Key.K, type = KeyEventType.KeyDown, isCtrlPressed = true)))
        assertEquals(1, globalHandled)

        // Escape clears text focus when no player menu/sheet is open.
        assertTrue(registry.dispatch(ShortcutKeyEvent(key = Key.Escape, type = KeyEventType.KeyDown)))
        assertEquals(1, clearedFocus)
    }

    @Test
    fun escapeWithFocusedTextInputInsideOpenPlayerSheetDismissesSheetFirst() {
        val registry = DesktopShortcutRegistry()
        val token = Any()
        var clearedFocus = 0
        var sheetDismissed = 0

        registry.setTextInputFocused(token, focused = true, onClearFocus = { clearedFocus += 1 })
        registry.registerHandler(ShortcutScope.PlayerMenuOrSheet) { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                sheetDismissed += 1
                true
            } else {
                false
            }
        }

        assertTrue(registry.dispatch(ShortcutKeyEvent(key = Key.Escape, type = KeyEventType.KeyDown)))
        assertEquals(1, sheetDismissed)
        assertEquals(0, clearedFocus)
    }

    @Test
    fun lifoBackDispatcherExecutesTopmostEnabledHandlerAndSkipsDisabledOrUnregistered() {
        val dispatcher = DesktopBackDispatcher()
        val trace = mutableListOf<String>()

        val first = dispatcher.register(enabled = true) { trace += "first" }
        val second = dispatcher.register(enabled = true) { trace += "second" }
        val third = dispatcher.register(enabled = false) { trace += "third" }

        assertTrue(dispatcher.dispatchBack())
        assertEquals(listOf("second"), trace)

        second.unregister()
        assertTrue(dispatcher.dispatchBack())
        assertEquals(listOf("second", "first"), trace)

        third.enabled = true
        assertTrue(dispatcher.dispatchBack())
        assertEquals(listOf("second", "first", "third"), trace)

        first.enabled = false
        third.enabled = false
        assertFalse(dispatcher.dispatchBack())
    }

    @Test
    fun repeatTrackingMarksHeldKeyDownAndResetsOnKeyUpOrFocusLoss() {
        val registry = DesktopShortcutRegistry()
        val repeats = mutableListOf<Boolean>()

        registry.registerHandler(ShortcutScope.PlayerOverlay) { event ->
            if (event.type == KeyEventType.KeyDown) {
                repeats += event.isRepeat
                true
            } else {
                false
            }
        }

        registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyDown))
        registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyDown))
        registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyUp))
        registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyDown))
        registry.resetPressedKeys()
        registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyDown))

        assertEquals(listOf(false, true, false, false), repeats)
    }

    @Test
    fun pageLockSuppressesAllShortcutScopes() {
        val registry = DesktopShortcutRegistry()
        var handled = 0
        registry.registerHandler(ShortcutScope.PlayerOverlay) {
            handled += 1
            true
        }
        registry.registerHandler(ShortcutScope.BackStack) {
            handled += 1
            true
        }
        registry.registerHandler(ShortcutScope.GlobalNavigation) {
            handled += 1
            true
        }

        registry.isPageLocked = true
        assertFalse(registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyDown)))
        assertFalse(registry.dispatch(ShortcutKeyEvent(key = Key.Escape, type = KeyEventType.KeyDown)))
        assertFalse(registry.dispatch(ShortcutKeyEvent(key = Key.K, type = KeyEventType.KeyDown, isCtrlPressed = true)))
        assertEquals(0, handled)

        registry.isPageLocked = false
        registry.resetPressedKeys()
        assertTrue(registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyDown)))
        assertEquals(1, handled)
    }
}
