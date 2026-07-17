package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import org.junit.Rule
import org.junit.Test

class ServerListCountsAlignmentDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun listMovieAndSeriesColumnsStayAlignedAcrossDifferentCountLengths() {
        val strings = serverCardStatusStrings()
        composeRule.setContent {
            MaterialTheme {
                Column(Modifier.width(ServerListInformationColumnWidth)) {
                    ServerCollectionCountsRow(
                        state = ServerCardFieldState.Ready(
                            ServerCardCollectionCounts(movieCount = 1, seriesCount = 22),
                        ),
                        strings = strings,
                        layout = ServerCollectionCountsLayout.EqualColumns,
                    )
                    Spacer(Modifier.height(8.dp))
                    ServerCollectionCountsRow(
                        state = ServerCardFieldState.Ready(
                            ServerCardCollectionCounts(movieCount = 19491, seriesCount = 820),
                        ),
                        strings = strings,
                        layout = ServerCollectionCountsLayout.EqualColumns,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val movieNodes = composeRule.onAllNodesWithContentDescription(strings.movies)
        val seriesNodes = composeRule.onAllNodesWithContentDescription(strings.series)

        assertEquals(
            movieNodes[0].getUnclippedBoundsInRoot().left,
            movieNodes[1].getUnclippedBoundsInRoot().left,
        )
        assertEquals(
            seriesNodes[0].getUnclippedBoundsInRoot().left,
            seriesNodes[1].getUnclippedBoundsInRoot().left,
        )
        assertEquals(
            ServerListCollectionCountColumnWidth,
            seriesNodes[0].getUnclippedBoundsInRoot().left -
                movieNodes[0].getUnclippedBoundsInRoot().left,
        )
        assertEquals(70.dp, ServerListCollectionCountColumnWidth)
    }

    @Test
    fun listCountRowBottomGapDoesNotExceedTheGridCardGap() {
        val strings = serverCardStatusStrings()
        val narrowListGap = renderCardAndMeasureCountBottomGap(ServerDisplayMode.List, strings.movies, 436)
        val gridGap = renderCardAndMeasureCountBottomGap(ServerDisplayMode.Grid, strings.movies, 600)

        assertTrue(
            narrowListGap <= gridGap,
            "窄窗口列表数量行到底部的间距不应大于网格模式，列表=$narrowListGap，网格=$gridGap",
        )
    }

    @Test
    fun listTagColumnStartsFourDpAfterTheInformationColumn() {
        composeRule.setContent {
            MaterialTheme {
                ServerListCardColumns(
                    modifier = Modifier.width(600.dp).height(72.dp),
                    information = {
                        Box(Modifier.fillMaxWidth().height(20.dp).testTag("information"))
                    },
                    counts = { Spacer(Modifier.height(16.dp)) },
                    tags = { Box(Modifier.fillMaxSize().testTag("tags")) },
                )
            }
        }

        composeRule.waitForIdle()
        val informationBounds = composeRule.onNodeWithTag("information").getUnclippedBoundsInRoot()
        val tagBounds = composeRule.onNodeWithTag("tags").getUnclippedBoundsInRoot()

        assertEquals(4.dp, tagBounds.left - informationBounds.right)
    }

    private fun renderCardAndMeasureCountBottomGap(
        displayMode: ServerDisplayMode,
        movieContentDescription: String,
        widthDp: Int,
    ) = run {
        val server = ServerProfile(
            id = ServerId("server-a"),
            name = "nyamedia",
            baseUrl = "https://example.test",
            type = ServerType.Emby,
            serverVersion = "4.8.0.62",
            loggedIn = true,
            pinnedToSidebar = true,
            participatesInAggregation = true,
        )
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(widthDp.dp).height(400.dp)) {
                    ServerManagementScreen(
                        state = ServerManagementUiState.Content(
                            servers = listOf(server),
                            displayMode = displayMode,
                            iconPresentation = ServerIconPresentation.Background,
                            cardDetails = mapOf(
                                server.id to ServerCardDetails(
                                    username = ServerCardFieldState.Ready("noxtap"),
                                    collectionCounts = ServerCardFieldState.Ready(
                                        ServerCardCollectionCounts(movieCount = 680, seriesCount = 1603),
                                    ),
                                ),
                            ),
                            usernameVisibility = ServerUsernameVisibilityState.Ready(setOf(server.id)),
                            lastPlayedVisibility = ServerLastPlayedVisibilityState.Ready(emptySet()),
                        ),
                        activeServerId = server.id,
                        onRetry = {},
                        onDialogMessageCleared = {},
                        onTestConnection = {},
                        onLogin = { _, _, _, _, _ -> },
                        onLogout = {},
                        onServerActivated = {},
                        onDeleteServer = {},
                        onServerPinnedToSidebarChanged = { _, _ -> },
                        onUsernameVisibleChanged = { _, _ -> },
                        onLastPlayedVisibleChanged = { _, _ -> },
                        onDisplayModeChanged = {},
                        onIconPresentationChanged = {},
                        onServerOrderChanged = {},
                        onManageIcons = {},
                        onPickServerIcon = {},
                        onOpenCategoryManager = {},
                        onOpenTagEditor = {},
                        onCloseTagEditor = {},
                        onServerCustomTagsChanged = { _, _ -> },
                        onCloseCategoryManager = {},
                        onCategoryVisibleChange = { _, _ -> },
                        onCategoryReorder = {},
                        onOpenAggregationManager = {},
                        onCloseAggregationManager = {},
                        onServerParticipatesInAggregationChange = { _, _ -> },
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val cardBottom = composeRule.onNode(
            hasClickAction() and hasAnyDescendant(hasText(server.name)),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot().bottom
        val movieBottom = composeRule.onAllNodesWithContentDescription(movieContentDescription)[0]
            .getUnclippedBoundsInRoot().bottom
        cardBottom - movieBottom
    }
}
