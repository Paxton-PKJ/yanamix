package me.paxton.yanamix.feature.synccenter

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode

@OptIn(ExperimentalTestApi::class)
class SyncCenterErrorBoundaryDesktopTest {

    @Test
    fun errorStateRendersSanitizedMessageAndTriggersRetryLoad() = runComposeUiTest {
        var retryClicks = 0
        val rawSecret = "SQLITE_CORRUPT: /Users/alice/secret.db https://token.example/x?api_key=secret"
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 360.dp, height = 520.dp)) {
                    SyncCenterContent(
                        state = SyncCenterUiState.Error(
                            error = DomainError.StorageFailure(
                                message = rawSecret,
                                code = DomainErrorCode.SyncQueueReadFailed,
                            ),
                        ),
                        onCancel = {},
                        onRetry = {},
                        onDiscard = {},
                        onClearAll = {},
                        onConfirmClear = {},
                        onDismissClear = {},
                        onReLogin = {},
                        onRetryLoad = { retryClicks += 1 },
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(SyncCenterErrorTestTag).assertExists()
        onNodeWithTag(SyncCenterLoadingTestTag).assertDoesNotExist()
        onNodeWithTag(SyncCenterEmptyTestTag).assertDoesNotExist()

        val rendered = textOf(SyncCenterErrorTestTag)
        assertTrue(rendered.isNotBlank())
        assertFalse(rendered.contains("SQLITE_CORRUPT"), "Raw SQLite error must not leak to UI")
        assertFalse(rendered.contains("/Users/alice"), "Raw filesystem path must not leak to UI")
        assertFalse(rendered.contains("api_key=secret"), "Raw URL/token must not leak to UI")

        onNodeWithTag(SyncCenterRetryLoadTestTag).performClick()
        waitForIdle()
        assertEquals(1, retryClicks)
    }

    @Test
    fun actionErrorBannerRendersSanitizedTextWhileKeepingGroupsVisible() = runComposeUiTest {
        val row = RowUi(
            id = 10L,
            kind = PendingOperationKind.SetFavorite,
            state = PendingOperationState.Pending,
            summary = RowSummary.Known(
                title = "Episode 1",
                type = null,
                seriesTitle = null,
                seasonNumber = null,
                episodeNumber = null,
            ),
            lastErrorKind = null,
            attemptCount = 0,
            backoffUntilEpochMs = null,
        )
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 360.dp, height = 520.dp)) {
                    SyncCenterContent(
                        state = SyncCenterUiState.Content(
                            groups = listOf(
                                ServerGroup(
                                    serverId = "server-1",
                                    serverName = "Home Emby",
                                    blocked = false,
                                    rows = listOf(row),
                                ),
                            ),
                            inFlightCount = 0,
                            isOnline = true,
                            clearConfirm = ClearConfirm.Hidden,
                            actionError = DomainError.StorageFailure(
                                message = "SQLITE_BUSY: /var/db/yanamix.sqlite",
                                code = DomainErrorCode.SyncQueueActionFailed,
                            ),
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

        onNodeWithTag(SyncCenterActionErrorTestTag).assertExists()
        onNodeWithTag(syncRowCancelTestTag(10L)).assertExists()

        val rendered = textOf(SyncCenterActionErrorTestTag)
        assertTrue(rendered.isNotBlank())
        assertFalse(rendered.contains("SQLITE_BUSY"), "Raw SQLite error must not leak to UI")
        assertFalse(rendered.contains("/var/db/yanamix.sqlite"), "Raw filesystem path must not leak to UI")
    }

    private fun ComposeUiTest.textOf(tag: String): String {
        val root = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val parts = mutableListOf<String>()
        fun collect(node: androidx.compose.ui.semantics.SemanticsNode) {
            if (SemanticsProperties.Text in node.config) {
                parts += node.config[SemanticsProperties.Text].map { it.text }
            }
            node.children.forEach(::collect)
        }
        collect(root)
        return parts.joinToString(" ")
    }
}
