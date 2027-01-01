package me.paxton.yanamix.ui.foundation.shortcut

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.foundation.component.YanamixTextField

@OptIn(ExperimentalTestApi::class)
class DesktopTextInputShortcutGuardTest {

    @Test
    fun focusingYanamixTextFieldSuppressesSingleKeyShortcutsAndEscapeClearsFocus() = runComposeUiTest {
        val registry = DesktopShortcutRegistry()
        var text by mutableStateOf("")
        var playerShortcuts = 0

        registry.registerHandler(ShortcutScope.PlayerOverlay) { event ->
            if (event.type == KeyEventType.KeyDown) {
                playerShortcuts += 1
                true
            } else {
                false
            }
        }

        setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalInputMode provides InputMode.Pointer,
                    LocalDesktopShortcutRegistry provides registry,
                ) {
                    Column {
                        YanamixTextField(
                            value = text,
                            onValueChange = { text = it },
                            label = "Search",
                            modifier = Modifier.testTag("field"),
                        )
                    }
                }
            }
        }
        waitForIdle()

        // Before focus: shortcut fires.
        assertFalse(registry.hasFocusedTextInput)
        assertTrue(registry.dispatch(ShortcutKeyEvent(key = Key.F, type = KeyEventType.KeyDown)))
        registry.dispatch(ShortcutKeyEvent(key = Key.F, type = KeyEventType.KeyUp))
        assertEquals(1, playerShortcuts)

        // Focus YanamixTextField: single-key and Shift+P shortcuts are suppressed.
        onNodeWithTag("field").requestFocus()
        waitForIdle()
        onNodeWithTag("field").assertIsFocused()
        assertTrue(registry.hasFocusedTextInput)

        assertFalse(registry.dispatch(ShortcutKeyEvent(key = Key.Spacebar, type = KeyEventType.KeyDown)))
        assertFalse(registry.dispatch(ShortcutKeyEvent(key = Key.F, type = KeyEventType.KeyDown)))
        assertFalse(registry.dispatch(ShortcutKeyEvent(key = Key.J, type = KeyEventType.KeyDown)))
        assertFalse(registry.dispatch(ShortcutKeyEvent(key = Key.K, type = KeyEventType.KeyDown)))
        assertFalse(registry.dispatch(ShortcutKeyEvent(key = Key.L, type = KeyEventType.KeyDown)))
        assertFalse(registry.dispatch(ShortcutKeyEvent(key = Key.P, type = KeyEventType.KeyDown, isShiftPressed = true)))
        assertEquals(1, playerShortcuts)

        // Escape clears focus from the text field.
        assertTrue(registry.dispatch(ShortcutKeyEvent(key = Key.Escape, type = KeyEventType.KeyDown)))
        registry.dispatch(ShortcutKeyEvent(key = Key.Escape, type = KeyEventType.KeyUp))
        waitForIdle()
        onNodeWithTag("field").assertIsNotFocused()
        assertFalse(registry.hasFocusedTextInput)
    }
}
