package me.paxton.yanamix.feature.details

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.server.ServerProfile
import org.junit.Rule
import org.junit.Test

class CrossServerCardLayoutDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun loadingPromptRendersBelowServerNameInProductionDetailsScreen() {
        val currentServer = ServerProfile(
            id = me.paxton.yanamix.domain.id.ServerId("current"),
            name = "Current server",
            baseUrl = "https://current.invalid",
        )
        val loadingServer = ServerProfile(
            id = me.paxton.yanamix.domain.id.ServerId("loading"),
            name = "Loading server",
            baseUrl = "https://loading.invalid",
        )
        val currentRef = MediaRef(currentServer.id, MediaId("movie"))
        val currentMatch = MediaMatch(
            ref = currentRef,
            server = currentServer,
            item = MediaItem(currentRef, "Movie", MediaType.Movie),
            confidence = MatchConfidence.Strong,
            isCurrentServer = true,
        )
        val state = DetailsUiState.Content(
            detail = MediaDetail(currentRef, "Movie", MediaType.Movie),
            crossServer = CrossServerMatchState.Ready(
                partitioned = ServerPartitioned(
                    listOf(
                        ServerPartition(currentServer, listOf(currentMatch), PartitionStatus.Success),
                        ServerPartition(loadingServer, emptyList(), PartitionStatus.Loading),
                    ),
                ),
                singleServerFallback = false,
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                DetailsScreen(
                    state = state,
                    onRetry = {},
                    onRefresh = {},
                    onPlay = { _, _, _ -> },
                    onPersonClick = {},
                    onSelectSeason = {},
                    onSelectEpisode = {},
                    onSelectAudioTrack = {},
                    onSelectSubtitleTrack = {},
                    onSelectSource = {},
                    onToggleFavorite = {},
                    onClearFavoriteError = {},
                    onToggleWatched = {},
                    onClearWatchedError = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("正在加载此服务器…").performScrollTo()
        composeRule.waitForIdle()

        val serverBounds = composeRule.onNodeWithText("Loading server").getUnclippedBoundsInRoot()
        val promptBounds = composeRule.onNodeWithText("正在加载此服务器…").getUnclippedBoundsInRoot()
        assertTrue(
            promptBounds.top > serverBounds.bottom,
            "loading prompt must render below server name: server=$serverBounds prompt=$promptBounds",
        )

        val screenshot = composeRule.onRoot().captureToImage()
        assertTrue(screenshot.width > 0 && screenshot.height > 0)
    }
}
