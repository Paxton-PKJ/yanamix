package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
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
        val strings = runBlocking { resolveServerCardStatusStrings() }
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
        val narrowListGap = renderCardAndMeasureCountBottomGap(ServerDisplayMode.List, 436)
        val gridGap = renderCardAndMeasureCountBottomGap(ServerDisplayMode.Grid, 600)

        assertTrue(
            narrowListGap <= gridGap,
            "窄窗口列表数量行到底部的间距不应大于网格模式，列表=$narrowListGap，网格=$gridGap",
        )
    }

    @Test
    fun listCardHeightAndCountBoundsStayStableAcrossIconPresentations() {
        val background = renderCardMeasurements(
            displayMode = ServerDisplayMode.List,
            iconPresentation = ServerIconPresentation.Background,
            widthDp = 600,
        )
        saveScreenshot("list-card-background-icon.png")
        val leading = renderCardMeasurements(
            displayMode = ServerDisplayMode.List,
            iconPresentation = ServerIconPresentation.Leading,
            widthDp = 600,
        )
        saveScreenshot("list-card-leading-icon.png")

        assertEquals(
            background.cardHeight,
            leading.cardHeight,
            "列表卡片高度不得因背景/左侧图标 presentation 改变",
        )
        listOf(
            ServerIconPresentation.Background to background,
            ServerIconPresentation.Leading to leading,
        ).forEach { (presentation, measurements) ->
            assertTrue(
                measurements.movieBottom <= measurements.cardBottom,
                "$presentation 的电影数量行不得越过卡片底部：$measurements",
            )
            assertTrue(
                measurements.seriesBottom <= measurements.cardBottom,
                "$presentation 的剧集数量行不得越过卡片底部：$measurements",
            )
        }
    }

    @Test
    fun fourPresentationStatesAnimateAcrossEverySingleDimensionSwitch() {
        val server = transitionServer("server-transition", "transition server")
        val displayMode = mutableStateOf(ServerDisplayMode.List)
        val iconPresentation = mutableStateOf(ServerIconPresentation.Leading)
        setTransitionScreen(listOf(server), displayMode, iconPresentation)
        composeRule.waitForIdle()

        val transitions = listOf(
            ServerCardPresentationTransition(
                fromDisplayMode = ServerDisplayMode.List,
                fromIconPresentation = ServerIconPresentation.Leading,
                toDisplayMode = ServerDisplayMode.List,
                toIconPresentation = ServerIconPresentation.Background,
            ),
            ServerCardPresentationTransition(
                fromDisplayMode = ServerDisplayMode.List,
                fromIconPresentation = ServerIconPresentation.Background,
                toDisplayMode = ServerDisplayMode.List,
                toIconPresentation = ServerIconPresentation.Leading,
            ),
            ServerCardPresentationTransition(
                fromDisplayMode = ServerDisplayMode.Grid,
                fromIconPresentation = ServerIconPresentation.Leading,
                toDisplayMode = ServerDisplayMode.Grid,
                toIconPresentation = ServerIconPresentation.Background,
            ),
            ServerCardPresentationTransition(
                fromDisplayMode = ServerDisplayMode.Grid,
                fromIconPresentation = ServerIconPresentation.Background,
                toDisplayMode = ServerDisplayMode.Grid,
                toIconPresentation = ServerIconPresentation.Leading,
            ),
            ServerCardPresentationTransition(
                fromDisplayMode = ServerDisplayMode.List,
                fromIconPresentation = ServerIconPresentation.Leading,
                toDisplayMode = ServerDisplayMode.Grid,
                toIconPresentation = ServerIconPresentation.Leading,
            ),
            ServerCardPresentationTransition(
                fromDisplayMode = ServerDisplayMode.Grid,
                fromIconPresentation = ServerIconPresentation.Leading,
                toDisplayMode = ServerDisplayMode.List,
                toIconPresentation = ServerIconPresentation.Leading,
            ),
            ServerCardPresentationTransition(
                fromDisplayMode = ServerDisplayMode.List,
                fromIconPresentation = ServerIconPresentation.Background,
                toDisplayMode = ServerDisplayMode.Grid,
                toIconPresentation = ServerIconPresentation.Background,
            ),
            ServerCardPresentationTransition(
                fromDisplayMode = ServerDisplayMode.Grid,
                fromIconPresentation = ServerIconPresentation.Background,
                toDisplayMode = ServerDisplayMode.List,
                toIconPresentation = ServerIconPresentation.Background,
            ),
        )

        transitions.forEachIndexed { index, transition ->
            composeRule.mainClock.autoAdvance = true
            composeRule.runOnIdle {
                displayMode.value = transition.fromDisplayMode
                iconPresentation.value = transition.fromIconPresentation
            }
            composeRule.waitForIdle()

            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle {
                displayMode.value = transition.toDisplayMode
                iconPresentation.value = transition.toIconPresentation
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()

            val fromCardTag = serverIconPresentationContentTestTag(
                transition.fromDisplayMode,
                transition.fromIconPresentation,
            )
            val toCardTag = serverIconPresentationContentTestTag(
                transition.toDisplayMode,
                transition.toIconPresentation,
            )
            composeRule.onAllNodesWithTag(fromCardTag, useUnmergedTree = true).assertCountEquals(1)
            composeRule.onAllNodesWithTag(toCardTag, useUnmergedTree = true).assertCountEquals(1)
            if (transition.fromDisplayMode != transition.toDisplayMode) {
                composeRule.onAllNodesWithTag(
                    serverDisplayModeContentTestTag(transition.fromDisplayMode),
                    useUnmergedTree = true,
                ).assertCountEquals(1)
                composeRule.onAllNodesWithTag(
                    serverDisplayModeContentTestTag(transition.toDisplayMode),
                    useUnmergedTree = true,
                ).assertCountEquals(1)
            }

            val transitionScreenshot = when (index) {
                0 -> "server-card-presentation-transition.png" to 75L
                else -> null
            }
            transitionScreenshot?.let { (fileName, advanceMillis) ->
                composeRule.mainClock.advanceTimeBy(advanceMillis)
                composeRule.waitForIdle()
                saveScreenshot(fileName)
            }

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            composeRule.onAllNodesWithTag(fromCardTag, useUnmergedTree = true).assertCountEquals(0)
            composeRule.onAllNodesWithTag(toCardTag, useUnmergedTree = true).assertCountEquals(1)
            composeRule.onAllNodesWithTag(
                serverDisplayModeContentTestTag(transition.toDisplayMode),
                useUnmergedTree = true,
            ).assertCountEquals(1)

            val displayBounds = composeRule.onNodeWithTag(
                serverDisplayModeContentTestTag(transition.toDisplayMode),
                useUnmergedTree = true,
            ).getUnclippedBoundsInRoot()
            val cardContentBounds = composeRule.onNodeWithTag(
                toCardTag,
                useUnmergedTree = true,
            ).getUnclippedBoundsInRoot()
            assertTrue(
                cardContentBounds.left >= displayBounds.left &&
                    cardContentBounds.top >= displayBounds.top &&
                    cardContentBounds.right <= displayBounds.right &&
                    cardContentBounds.bottom <= displayBounds.bottom,
                "目标卡片内容不得越过 ${transition.toDisplayMode} 容器：card=$cardContentBounds display=$displayBounds",
            )
        }
    }

    @Test
    fun listAndGridSharedBoundsMoveAndResizeTheSameServerCards() {
        val servers = listOf(
            transitionServer("server-a", "alpha server"),
            transitionServer("server-b", "beta server"),
            transitionServer("server-c", "gamma server"),
        )
        val movingServer = servers[1]
        val displayMode = mutableStateOf(ServerDisplayMode.List)
        val iconPresentation = mutableStateOf(ServerIconPresentation.Leading)
        setTransitionScreen(servers, displayMode, iconPresentation)
        composeRule.waitForIdle()

        fun cardBounds(mode: ServerDisplayMode) = composeRule.onNodeWithTag(
            serverCardSharedBoundsTestTag(movingServer.id, mode),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot()

        listOf(
            ServerDisplayMode.List to ServerDisplayMode.Grid,
            ServerDisplayMode.Grid to ServerDisplayMode.List,
        ).forEachIndexed { index, (fromMode, toMode) ->
            composeRule.mainClock.autoAdvance = true
            composeRule.runOnIdle { displayMode.value = fromMode }
            composeRule.waitForIdle()
            val startBounds = cardBounds(fromMode)

            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle { displayMode.value = toMode }
            composeRule.mainClock.advanceTimeBy(160)
            composeRule.waitForIdle()
            val transitionBounds = cardBounds(toMode)
            if (index == 0) {
                saveScreenshot("server-card-layout-transition.png")
            }

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            val endBounds = cardBounds(toMode)

            assertStrictlyBetween(startBounds.left, transitionBounds.left, endBounds.left, "left")
            assertStrictlyBetween(startBounds.top, transitionBounds.top, endBounds.top, "top")
            assertStrictlyBetween(
                startBounds.right - startBounds.left,
                transitionBounds.right - transitionBounds.left,
                endBounds.right - endBounds.left,
                "width",
            )
            assertStrictlyBetween(
                startBounds.bottom - startBounds.top,
                transitionBounds.bottom - transitionBounds.top,
                endBounds.bottom - endBounds.top,
                "height",
            )
            composeRule.onAllNodesWithTag(
                serverCardSharedBoundsTestTag(movingServer.id, fromMode),
                useUnmergedTree = true,
            ).assertCountEquals(0)
            composeRule.onAllNodesWithTag(
                serverCardSharedBoundsTestTag(movingServer.id, toMode),
                useUnmergedTree = true,
            ).assertCountEquals(1)
        }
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
        widthDp: Int,
    ): Dp {
        val measurements = renderCardMeasurements(
            displayMode = displayMode,
            iconPresentation = ServerIconPresentation.Background,
            widthDp = widthDp,
        )
        return measurements.cardBottom - measurements.movieBottom
    }

    private fun setTransitionScreen(
        servers: List<ServerProfile>,
        displayMode: State<ServerDisplayMode>,
        iconPresentation: State<ServerIconPresentation>,
    ) {
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(600.dp).height(480.dp)) {
                    ServerManagementScreen(
                        state = ServerManagementUiState.Content(
                            servers = servers,
                            displayMode = displayMode.value,
                            iconPresentation = iconPresentation.value,
                            cardDetails = servers.associate { server ->
                                server.id to ServerCardDetails(
                                    username = ServerCardFieldState.Ready("noxtap"),
                                    collectionCounts = ServerCardFieldState.Ready(
                                        ServerCardCollectionCounts(movieCount = 680, seriesCount = 1603),
                                    ),
                                )
                            },
                            usernameVisibility = ServerUsernameVisibilityState.Ready(
                                servers.mapTo(mutableSetOf()) { it.id },
                            ),
                            lastPlayedVisibility = ServerLastPlayedVisibilityState.Ready(emptySet()),
                        ),
                        activeServerId = servers.first().id,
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
                        onRefreshServer = {},
                        onRefreshAllServers = {},
                    )
                }
            }
        }
    }

    private fun assertStrictlyBetween(start: Dp, middle: Dp, end: Dp, dimension: String) {
        val minimum = minOf(start, end)
        val maximum = maxOf(start, end)
        assertTrue(
            middle > minimum && middle < maximum,
            "$dimension 必须位于动画起止值之间：start=$start middle=$middle end=$end",
        )
    }

    private fun renderCardMeasurements(
        displayMode: ServerDisplayMode,
        iconPresentation: ServerIconPresentation,
        widthDp: Int,
    ): ServerListCardMeasurements {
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
                            iconPresentation = iconPresentation,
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
                        onRefreshServer = {},
                        onRefreshAllServers = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val cardBounds = composeRule.onNode(
            hasClickAction() and hasAnyDescendant(hasText(server.name)),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot()
        val strings = runBlocking { resolveServerCardStatusStrings() }
        val movieBottom = composeRule.onAllNodesWithContentDescription(strings.movies)[0]
            .getUnclippedBoundsInRoot()
            .bottom
        val seriesBottom = composeRule.onAllNodesWithContentDescription(strings.series)[0]
            .getUnclippedBoundsInRoot()
            .bottom
        return ServerListCardMeasurements(
            cardHeight = cardBounds.bottom - cardBounds.top,
            cardBottom = cardBounds.bottom,
            movieBottom = movieBottom,
            seriesBottom = seriesBottom,
        )
    }

    private fun saveScreenshot(fileName: String) {
        val image = composeRule.onRoot().captureToImage().toAwtImage()
        val colors = buildSet {
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    add(image.getRGB(x, y))
                }
            }
        }
        assertTrue(colors.size > 1, "server list screenshot is monochrome")

        val output = File("build/reports/server-management-list-card-layout/$fileName").absoluteFile
        output.parentFile.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }

    private data class ServerListCardMeasurements(
        val cardHeight: Dp,
        val cardBottom: Dp,
        val movieBottom: Dp,
        val seriesBottom: Dp,
    )

    private data class ServerCardPresentationTransition(
        val fromDisplayMode: ServerDisplayMode,
        val fromIconPresentation: ServerIconPresentation,
        val toDisplayMode: ServerDisplayMode,
        val toIconPresentation: ServerIconPresentation,
    )

    private fun transitionServer(id: String, name: String) = ServerProfile(
        id = ServerId(id),
        name = name,
        baseUrl = "https://$id.example.test",
        type = ServerType.Emby,
        serverVersion = "4.8.0.62",
        loggedIn = true,
        pinnedToSidebar = true,
        participatesInAggregation = true,
    )
}
