package me.paxton.yanamix.ui.foundation.accessibility

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.BadgedNavigationIcon
import me.paxton.yanamix.ui.foundation.component.FallbackNotice
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterOptions
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterSheet
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.foundation.component.ServerPartitionSection
import me.paxton.yanamix.ui.foundation.component.SidebarServersSection
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadge
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadgeSeverity
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import org.junit.Rule
import org.junit.Test

class StatusLiveRegionDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun hasLiveRegion(mode: LiveRegionMode): SemanticsMatcher =
        SemanticsMatcher("liveRegion == $mode") { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == mode
        }

    @Test
    fun roleMappingMatchesWcag413Modes() {
        assertEquals(LiveRegionMode.Polite, StatusLiveRegionRole.Status.liveRegionMode)
        assertEquals(LiveRegionMode.Polite, StatusLiveRegionRole.Progress.liveRegionMode)
        assertEquals(LiveRegionMode.Polite, StatusLiveRegionRole.Log.liveRegionMode)
        assertEquals(LiveRegionMode.Assertive, StatusLiveRegionRole.Alert.liveRegionMode)
    }

    @Test
    fun statusLiveRegionModifierSetsPoliteAndAssertiveModes() {
        composeRule.setContent {
            MaterialTheme {
                Text(
                    text = "Status text",
                    modifier = Modifier
                        .testTag("polite-node")
                        .statusLiveRegion(StatusLiveRegionRole.Status),
                )
                Text(
                    text = "Blocking error",
                    modifier = Modifier
                        .testTag("assertive-node")
                        .statusLiveRegion(StatusLiveRegionRole.Alert),
                )
            }
        }

        composeRule.onNodeWithTag("polite-node").assert(hasLiveRegion(LiveRegionMode.Polite))
        composeRule.onNodeWithTag("assertive-node").assert(hasLiveRegion(LiveRegionMode.Assertive))
    }

    @Test
    fun debouncedStatusRegionSettlesRapidUpdatesAndClearsOnNull() {
        composeRule.mainClock.autoAdvance = false
        var message by mutableStateOf<String?>("10 results")

        composeRule.setContent {
            MaterialTheme {
                DebouncedStatusRegion(
                    message = message,
                    debounceMillis = 500L,
                    role = StatusLiveRegionRole.Status,
                    modifier = Modifier.testTag("debounced-region"),
                )
            }
        }

        composeRule.onNodeWithTag("debounced-region")
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assert(hasContentDescription(""))

        // Rapid keystroke updates within the 500 ms window must not settle early.
        composeRule.mainClock.advanceTimeBy(300L)
        message = "5 results"
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(300L)
        message = "2 results"
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.onNodeWithTag("debounced-region")
            .assert(hasContentDescription(""))

        // After 500 ms of stability, only the final settled count is exposed.
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("debounced-region")
            .assert(hasContentDescription("2 results"))

        // Clearing to null resets immediately so the next sustained status announces cleanly.
        message = null
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("debounced-region")
            .assert(hasContentDescription(""))
    }

    @Test
    fun loadingEmptyUsePoliteAndErrorStateUsesAssertiveLiveRegionAndExcludesDecorativeBang() {
        var mode by mutableStateOf("loading")

        composeRule.setContent {
            MaterialTheme {
                when (mode) {
                    "loading" -> LoadingState(message = "Loading library")
                    "empty" -> EmptyState(message = "Nothing here")
                    "error" -> ErrorState(message = "Network timeout")
                }
            }
        }

        composeRule.onNodeWithText("Loading library")
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        mode = "empty"
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Nothing here")
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        mode = "error"
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Network timeout")
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
        // Decorative "!" must be excluded from accessibility semantics.
        assertTrue(composeRule.onAllNodesWithText("!", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun sidebarServersSectionEmitsErrorSnackbarAndExposesPoliteLoadingLiveRegion() {
        var loading by mutableStateOf(true)
        var error by mutableStateOf<String?>("Server unreachable")

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        SidebarServersSection(
                            servers = emptyList(),
                            loading = loading,
                            error = error,
                            expanded = true,
                            sorting = false,
                            itemHeight = 48.dp,
                            labelAlpha = 1f,
                            currentWidth = 240.dp,
                            contentOverlap = 0.dp,
                            onRetry = {},
                            onServerSelected = {},
                            onServerRemoved = {},
                            onServerMoved = { _, _ -> },
                            onServerMoveCommitted = {},
                            onDragStarted = {},
                            onDragCancelled = {},
                            onDragStopped = {},
                        )
                        AppSnackbarHost(
                            manager = snackbarManager,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Server unreachable").assertExists()
        assertTrue(
            composeRule.onAllNodes(hasLiveRegion(LiveRegionMode.Assertive), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
        assertTrue(
            composeRule.onAllNodes(hasLiveRegion(LiveRegionMode.Polite), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    @Test
    fun badgedNavigationIconExposesPoliteLiveRegion() {
        composeRule.setContent {
            MaterialTheme {
                BadgedNavigationIcon(
                    badge = YanamixNavigationBadge(
                        severity = YanamixNavigationBadgeSeverity.Notice,
                        count = 4,
                    ),
                    tagPrefix = "test-badge",
                ) {
                    Icon(imageVector = Icons.Filled.Sync, contentDescription = null)
                }
            }
        }

        composeRule.onNodeWithTag("test-badge-Notice", useUnmergedTree = true)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
    }

    @Test
    fun aggregatePartitionComponentsExposeLiveRegionsForFallbackAndDegradedSnackbar() {
        val profile = ServerProfile(
            id = ServerId("srv-1"),
            name = "Home Server",
            type = ServerType.Emby,
            baseUrl = "https://example.invalid",
        )
        val degradedPartition = ServerPartition<String>(
            server = profile,
            items = emptyList(),
            status = PartitionStatus.Degraded(DomainError.NetworkFailure("Offline")),
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        FallbackNotice(message = "Single server fallback")
                        ServerPartitionSection(
                            partition = degradedPartition,
                            retryContentDescription = "Retry",
                            emptyMessage = "No items",
                            degradedMessage = { "Server degraded: ${it.message}" },
                            onRetry = {},
                        ) {}
                        AppSnackbarHost(
                            manager = snackbarManager,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Single server fallback")
            .assert(hasLiveRegion(LiveRegionMode.Polite))
        composeRule.onNodeWithText("Home Server: Server degraded: Offline").assertExists()
        assertTrue(
            composeRule.onAllNodes(hasLiveRegion(LiveRegionMode.Assertive), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    @Test
    fun mediaItemFilterSheetAsyncMessagesExposeLiveRegions() {
        var loadingMsg by mutableStateOf<String?>("Loading filter options")
        var errorMsg by mutableStateOf<String?>(null)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        MediaItemFilterSheet(
                            filter = MediaItemFilterState(),
                            options = MediaItemFilterOptions(),
                            onApply = {},
                            onConfirm = {},
                            optionsLoadingMessage = loadingMsg,
                            optionsErrorMessage = errorMsg,
                        )
                        AppSnackbarHost(
                            manager = snackbarManager,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Loading filter options")
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        loadingMsg = null
        errorMsg = "Failed to load filters"
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Failed to load filters").assertExists()
        assertTrue(
            composeRule.onAllNodes(hasLiveRegion(LiveRegionMode.Assertive), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    @Test
    fun errorSnackbarExposesAssertiveLiveRegionAndInvokesRetryAction() {
        var retryClicks = 0

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            LaunchedEffect(snackbarManager) {
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = "Cache measurement failed",
                        severity = AppSnackbarSeverity.Error,
                        actionLabel = "Retry now",
                        onAction = { retryClicks += 1 },
                    ),
                )
            }
            MaterialTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    AppSnackbarHost(
                        manager = snackbarManager,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Cache measurement failed").assertExists()
        assertTrue(
            composeRule.onAllNodes(hasLiveRegion(LiveRegionMode.Assertive), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
        composeRule.onNodeWithText("Retry now").performClick()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            assertEquals(1, retryClicks)
        }
    }
}
