package me.paxton.yanamix.feature.synccenter

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/**
 * Business-level UI acceptance test for [SyncCenterContent]'s clear-confirmation dialog
 * retained-in-flight count across 0/1/2.
 */
@OptIn(ExperimentalTestApi::class)
class SyncCenterRetainedInFlightAcceptanceDesktopTest {

    @Test
    fun clearConfirmDialogCoversZeroOneTwoInFlightCounts() = runComposeUiTest {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)

        var inFlightCount by mutableStateOf(0)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 480.dp, height = 640.dp)) {
                    SyncCenterContent(
                        state = SyncCenterUiState.Content(
                            groups = emptyList(),
                            inFlightCount = inFlightCount,
                            isOnline = true,
                            clearConfirm = ClearConfirm.Visible(inFlightCount = inFlightCount),
                        ),
                        onCancel = {},
                        onRetry = {},
                        onDiscard = {},
                        onClearAll = {},
                        onConfirmClear = {},
                        onDismissClear = {},
                        onReLogin = {},
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("0 项正在发送，不会被清除").assertDoesNotExist()

        inFlightCount = 1
        waitForIdle()
        onNodeWithText("1 项正在发送，不会被清除").assertExists()

        inFlightCount = 2
        waitForIdle()
        onNodeWithText("2 项正在发送，不会被清除").assertExists()
    }
}
