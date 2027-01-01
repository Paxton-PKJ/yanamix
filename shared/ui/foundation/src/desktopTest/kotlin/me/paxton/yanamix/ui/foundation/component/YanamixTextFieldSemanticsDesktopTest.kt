package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

class YanamixTextFieldSemanticsDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun errorSemanticsExposesSupportingTextWhenErrorAndNonBlank() {
        composeRule.setContent {
            MaterialTheme {
                Column {
                    YanamixTextField(
                        value = "",
                        onValueChange = {},
                        label = "Display name",
                        isError = true,
                        supportingText = "Name cannot be empty.",
                        modifier = Modifier.testTag("error-field"),
                    )
                    YanamixTextField(
                        value = "",
                        onValueChange = {},
                        label = "Server address",
                        isError = false,
                        supportingText = " ",
                        modifier = Modifier.testTag("reserved-space-field"),
                    )
                    YanamixTextField(
                        value = "",
                        onValueChange = {},
                        label = "Port",
                        isError = true,
                        supportingText = " ",
                        modifier = Modifier.testTag("blank-error-field"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val errorSemantics = composeRule.onNodeWithTag("error-field")
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Error)
        assertEquals("Name cannot be empty.", errorSemantics)

        val reservedSemantics = composeRule.onNodeWithTag("reserved-space-field")
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Error)
        assertNull(reservedSemantics, "Blank height-reservation placeholder must not expose error semantics when isError is false")

        val blankErrorSemantics = composeRule.onNodeWithTag("blank-error-field")
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Error)
        assertTrue(
            blankErrorSemantics == null || blankErrorSemantics.isNotBlank(),
            "Blank supportingText must not be passed as an empty error description: $blankErrorSemantics",
        )
    }
}
