package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

class ReorderableAccessibilityActionsDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun attachesOnlyValidBoundaryDirectionsAndInvokesCallbacks() {
        val events = mutableListOf<String>()
        composeRule.setContent {
            MaterialTheme {
                Column {
                    Text(
                        text = "First",
                        modifier = Modifier
                            .testTag("first")
                            .reorderableAccessibilityActions(
                                canMoveBackward = false,
                                canMoveForward = true,
                                moveBackwardLabel = "Move up",
                                moveForwardLabel = "Move down",
                                onMoveBackward = { events += "first-up" },
                                onMoveForward = { events += "first-down" },
                            ),
                    )
                    Text(
                        text = "Middle",
                        modifier = Modifier
                            .testTag("middle")
                            .reorderableAccessibilityActions(
                                canMoveBackward = true,
                                canMoveForward = true,
                                moveBackwardLabel = "Move up",
                                moveForwardLabel = "Move down",
                                onMoveBackward = { events += "middle-up" },
                                onMoveForward = { events += "middle-down" },
                            ),
                    )
                    Text(
                        text = "Last",
                        modifier = Modifier
                            .testTag("last")
                            .reorderableAccessibilityActions(
                                canMoveBackward = true,
                                canMoveForward = false,
                                moveBackwardLabel = "Move up",
                                moveForwardLabel = "Move down",
                                onMoveBackward = { events += "last-up" },
                                onMoveForward = { events += "last-down" },
                            ),
                    )
                    Text(
                        text = "Single",
                        modifier = Modifier
                            .testTag("single")
                            .reorderableAccessibilityActions(
                                canMoveBackward = false,
                                canMoveForward = false,
                                moveBackwardLabel = "Move up",
                                moveForwardLabel = "Move down",
                                onMoveBackward = { events += "single-up" },
                                onMoveForward = { events += "single-down" },
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val firstActions = composeRule.onNodeWithTag("first").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Move down"), firstActions.map { it.label })
        assertTrue(firstActions.single().action())

        val middleActions = composeRule.onNodeWithTag("middle").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Move up", "Move down"), middleActions.map { it.label })
        assertTrue(middleActions[0].action())
        assertTrue(middleActions[1].action())

        val lastActions = composeRule.onNodeWithTag("last").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Move up"), lastActions.map { it.label })
        assertTrue(lastActions.single().action())

        val singleConfig = composeRule.onNodeWithTag("single").fetchSemanticsNode().config
        assertNull(singleConfig.getOrNull(SemanticsActions.CustomActions))

        assertEquals(listOf("first-down", "middle-up", "middle-down", "last-up"), events)
    }

    private fun <T> androidx.compose.ui.semantics.SemanticsConfiguration.getOrNull(
        key: androidx.compose.ui.semantics.SemanticsPropertyKey<T>,
    ): T? = if (contains(key)) get(key) else null
}
