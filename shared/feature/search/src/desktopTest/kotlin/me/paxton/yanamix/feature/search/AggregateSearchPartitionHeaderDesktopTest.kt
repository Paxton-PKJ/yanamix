package me.paxton.yanamix.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import org.junit.Rule
import org.junit.Test

class AggregateSearchPartitionHeaderDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun terminalRetryIconsAndLoadingIndicatorShareTheLeadingSlotInProductionScreen() {
        val loadingServer = server("search-loading", "Search loading server")
        val degradedServer = server("search-degraded", "Search degraded server")
        val successServer = server("search-success", "Search success server")
        val partitions: List<ServerPartition<SearchResult>> = listOf(
            ServerPartition(loadingServer, emptyList(), PartitionStatus.Loading),
            ServerPartition(
                degradedServer,
                emptyList(),
                PartitionStatus.Degraded(DomainError.ExternalFailure("offline")),
            ),
            ServerPartition(successServer, emptyList(), PartitionStatus.Success),
        )
        var retriedServer: ServerProfile? = null

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        AggregateSearchScreen(
                            state = AggregateSearchUiState.Content(
                                query = "movie",
                                options = SearchOptions(),
                                partitions = partitions,
                                singleServerFallback = false,
                            ),
                            onQueryChange = {},
                            onSearch = {},
                            onRetry = {},
                            onPartitionRetry = { retriedServer = it },
                            onOptionChange = { _, _ -> },
                            onMediaClick = {},
                            onPersonClick = {},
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

        assertPartitionLayout(
            loadingServer = loadingServer,
            degradedServer = degradedServer,
            successServer = successServer,
            retriedServer = { retriedServer },
        )
    }

    private fun assertPartitionLayout(
        loadingServer: ServerProfile,
        degradedServer: ServerProfile,
        successServer: ServerProfile,
        retriedServer: () -> ServerProfile?,
    ) {
        val retryLabel = localized("重试", "Retry")
        val errorLabel = localized("此服务器加载失败：网络或服务端异常", "Failed to load this server: Network or server error")
        val snackbarErrorText = "${degradedServer.name}: $errorLabel"

        composeRule.onNodeWithText(degradedServer.name).performScrollTo()
        composeRule.waitForIdle()
        val retryNodes = composeRule.onAllNodesWithContentDescription(retryLabel)
        retryNodes.assertCountEquals(3)
        retryNodes[0].assertIsNotEnabled()
        retryNodes[1].assertIsEnabled()
        retryNodes[2].assertIsEnabled()
        // Only the bottom AppSnackbar action button carries visible retry text; partition headers use icon buttons.
        composeRule.onAllNodesWithText(retryLabel).assertCountEquals(1)
        val loadingButtonBounds = retryNodes[0].getUnclippedBoundsInRoot()
        val degradedRetryBounds = retryNodes[1].getUnclippedBoundsInRoot()
        val successRetryBounds = retryNodes[2].getUnclippedBoundsInRoot()
        val degradedServerBounds = composeRule.onNodeWithText(degradedServer.name).getUnclippedBoundsInRoot()
        val errorNode = composeRule.onNodeWithText(snackbarErrorText).assertIsDisplayed()
        val errorBounds = errorNode.getUnclippedBoundsInRoot()
        assertTrue(degradedRetryBounds.right <= degradedServerBounds.left, "retry must lead server name: retry=$degradedRetryBounds server=$degradedServerBounds")
        val degradedGap = degradedServerBounds.left - degradedRetryBounds.right
        assertTrue(
            kotlin.math.abs((degradedGap - spacingXS).value) < 1f,
            "degraded action-title gap must be $spacingXS: actual=$degradedGap action=$degradedRetryBounds title=$degradedServerBounds",
        )
        assertTrue(errorBounds.top >= degradedServerBounds.bottom, "error must remain below header: server=$degradedServerBounds error=$errorBounds")
        assertScreenshotHasVisualContent()

        retryNodes[1].performClick()
        assertEquals(degradedServer.id, retriedServer()?.id)
        composeRule.onNodeWithText(successServer.name).performScrollTo()
        composeRule.waitForIdle()
        retryNodes[2].performClick()
        assertEquals(successServer.id, retriedServer()?.id)

        val progressMatcher = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
        composeRule.onAllNodes(progressMatcher).assertCountEquals(1)
        val progressBounds = composeRule.onNode(progressMatcher).getUnclippedBoundsInRoot()
        val loadingServerBounds = composeRule.onNodeWithText(loadingServer.name).getUnclippedBoundsInRoot()
        val successServerBounds = composeRule.onNodeWithText(successServer.name).getUnclippedBoundsInRoot()
        assertTrue(progressBounds.right <= loadingServerBounds.left, "loading indicator must lead server name: progress=$progressBounds server=$loadingServerBounds")
        val loadingGap = loadingServerBounds.left - loadingButtonBounds.right
        val successGap = successServerBounds.left - successRetryBounds.right
        assertTrue(
            kotlin.math.abs((loadingGap - spacingXS).value) < 1f,
            "loading action-title gap must be $spacingXS: actual=$loadingGap action=$loadingButtonBounds title=$loadingServerBounds",
        )
        assertTrue(
            kotlin.math.abs((successGap - spacingXS).value) < 1f,
            "success action-title gap must be $spacingXS: actual=$successGap action=$successRetryBounds title=$successServerBounds",
        )
        assertTrue(
            listOf(loadingServerBounds.left, degradedServerBounds.left, successServerBounds.left).let { it.max() - it.min() < 1.dp },
            "all partition titles must share the same fixed leading slot",
        )
        assertScreenshotHasVisualContent()
    }

    @Test
    fun loadingToSuccessCrossfadesWithoutMovingTheServerTitle() {
        val server = server("search-transition", "Search transition server")
        val status = mutableStateOf<PartitionStatus>(PartitionStatus.Loading)
        val retryLabel = localized("重试", "Retry")

        composeRule.setContent {
            MaterialTheme {
                AggregateSearchScreen(
                    state = AggregateSearchUiState.Content(
                        query = "movie",
                        options = SearchOptions(),
                        partitions = listOf(ServerPartition(server, emptyList(), status.value)),
                        singleServerFallback = false,
                    ),
                    onQueryChange = {},
                    onSearch = {},
                    onRetry = {},
                    onPartitionRetry = {},
                    onOptionChange = { _, _ -> },
                    onMediaClick = {},
                    onPersonClick = {},
                )
            }
        }

        val progressMatcher = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
        val initialTitleLeft = composeRule.onNodeWithText(server.name).getUnclippedBoundsInRoot().left
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { status.value = PartitionStatus.Success }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        composeRule.onAllNodes(progressMatcher).assertCountEquals(1)
        composeRule.onAllNodesWithContentDescription(retryLabel)[0].assertIsEnabled()
        val transitionTitleLeft = composeRule.onNodeWithText(server.name).getUnclippedBoundsInRoot().left
        assertTrue(kotlin.math.abs((transitionTitleLeft - initialTitleLeft).value) < 1f)

        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onAllNodes(progressMatcher).assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription(retryLabel).assertCountEquals(1)
        val finalTitleLeft = composeRule.onNodeWithText(server.name).getUnclippedBoundsInRoot().left
        assertTrue(kotlin.math.abs((finalTitleLeft - initialTitleLeft).value) < 1f)
    }

    private fun assertScreenshotHasVisualContent() {
        val screenshot = composeRule.onRoot().captureToImage()
        val pixels = screenshot.toPixelMap()
        val first = pixels[0, 0]
        var hasDifferentPixel = false
        for (y in 0 until screenshot.height) {
            for (x in 0 until screenshot.width) {
                if (pixels[x, y] != first) {
                    hasDifferentPixel = true
                    break
                }
            }
            if (hasDifferentPixel) break
        }
        assertTrue(hasDifferentPixel, "production screen screenshot must contain non-uniform visual content")
    }

    // 分支 2 第 8 项：403 分区显示本地化的「没有访问权限」，不再落到「未授权，请重新登录」（重新登录解决不了权限）。
    @Test
    fun permissionDeniedPartitionShowsLocalizedPermissionReason() {
        val deniedServer = server("search-denied", "Search denied server")
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        AggregateSearchScreen(
                            state = AggregateSearchUiState.Content(
                                query = "movie",
                                options = SearchOptions(),
                                partitions = listOf(
                                    ServerPartition(
                                        deniedServer,
                                        emptyList(),
                                        PartitionStatus.Degraded(DomainError.PermissionDenied("Emby denied access with HTTP 403.")),
                                    ),
                                ),
                                singleServerFallback = false,
                            ),
                            onQueryChange = {},
                            onSearch = {},
                            onRetry = {},
                            onPartitionRetry = {},
                            onOptionChange = { _, _ -> },
                            onMediaClick = {},
                            onPersonClick = {},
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

        composeRule.onNodeWithText(
            "${deniedServer.name}: ${localized("此服务器加载失败：没有访问权限", "Failed to load this server: Permission denied")}",
        ).assertIsDisplayed()
        composeRule.onAllNodesWithText(
            localized("此服务器加载失败：未授权，请重新登录", "Failed to load this server: Unauthorized"),
            substring = true,
        ).assertCountEquals(0)
    }

    private fun server(id: String, name: String) = ServerProfile(
        id = ServerId(id),
        name = name,
        baseUrl = "https://$id.invalid",
    )

    private fun localized(chinese: String, english: String): String =
        if (AppLanguageSettings.lockedDisplayLanguage == AppDisplayLanguage.SimplifiedChinese) chinese else english

}
