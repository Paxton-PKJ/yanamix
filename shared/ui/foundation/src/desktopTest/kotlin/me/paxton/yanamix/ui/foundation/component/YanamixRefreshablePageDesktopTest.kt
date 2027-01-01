package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class YanamixRefreshablePageDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun remoteModeDoesNotStealChildFocusAndStillTriggersRefreshOnMenuKey() {
        var refreshCount = 0
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInputMode provides InputMode.Remote) {
                    Surface(Modifier.size(width = 640.dp, height = 360.dp)) {
                        val firstButtonFocus = remember { FocusRequester() }
                        YanamixRefreshablePage(
                            isRefreshing = false,
                            onRefresh = { refreshCount++ },
                            showOverlayButton = false,
                        ) {
                            Column {
                                Button(
                                    onClick = {},
                                    modifier = Modifier
                                        .focusRequester(firstButtonFocus)
                                        .testTag(ChildButtonTag),
                                ) {
                                    Text("Play")
                                }
                            }
                            LaunchedEffect(Unit) {
                                firstButtonFocus.requestFocus()
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Child retains focus without the root refreshable Box stealing it.
        composeRule.onNodeWithTag(ChildButtonTag).assertIsFocused()

        // Pressing Key.Menu while child is focused bubbles to ancestor onPreviewKeyEvent.
        composeRule.onNodeWithTag(ChildButtonTag).performKeyInput {
            pressKey(Key.Menu)
        }
        composeRule.runOnIdle {
            assertEquals(1, refreshCount)
        }
    }

    @Test
    fun pointerModeStillTriggersRefreshOnF5Key() {
        var refreshCount = 0
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInputMode provides InputMode.Pointer) {
                    Surface(Modifier.size(width = 640.dp, height = 360.dp)) {
                        YanamixRefreshablePage(
                            isRefreshing = false,
                            onRefresh = { refreshCount++ },
                            showOverlayButton = false,
                        ) {
                            Text("Static Content")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onRoot().performKeyInput {
            pressKey(Key.F5)
        }
        composeRule.runOnIdle {
            assertEquals(1, refreshCount)
        }
    }

    private companion object {
        const val ChildButtonTag = "refreshable-page-child-button"
    }
}
