package me.paxton.yanamix.feature.details

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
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
        composeRule.onAllNodesWithContentDescription("重试").assertCountEquals(0)

        val screenshot = composeRule.onRoot().captureToImage()
        assertTrue(screenshot.width > 0 && screenshot.height > 0)
    }

    @Test
    fun terminalCardsShareMessageAndBottomRetryLayoutInProductionDetailsScreen() {
        val currentServer = server("current", "Current server")
        val missingServer = server("missing", "Missing server")
        val degradedServer = server("degraded", "Degraded server")
        val notFoundServer = server("not-found", "Not found server")
        val currentRef = MediaRef(currentServer.id, MediaId("movie"))
        val currentMatch = match(currentServer, currentRef, current = true)
        val missingMatch = match(missingServer, MediaRef(missingServer.id, MediaId("same-series")))
        val state = DetailsUiState.Content(
            detail = MediaDetail(currentRef, "Movie", MediaType.Movie),
            crossServer = CrossServerMatchState.Ready(
                partitioned = ServerPartitioned(
                    listOf(
                        ServerPartition(currentServer, listOf(currentMatch), PartitionStatus.Success),
                        ServerPartition(missingServer, listOf(missingMatch), PartitionStatus.Success),
                        ServerPartition(
                            degradedServer,
                            emptyList(),
                            PartitionStatus.Degraded(
                                me.paxton.yanamix.domain.error.DomainError.ExternalFailure("offline"),
                            ),
                        ),
                        ServerPartition(notFoundServer, emptyList(), PartitionStatus.Success),
                    ),
                ),
                singleServerFallback = false,
                episodeEvaluation = CrossServerEpisodeEvaluationState.Ready(
                    CrossServerEpisodeEvaluation(
                        sourceEpisodeRef = currentRef,
                        candidates = listOf(
                            CrossServerEpisodeCandidate(
                                match = missingMatch,
                                episodeRef = null,
                                seasonNumber = 1,
                                episodeNumber = 1,
                                availability = CrossServerEpisodeAvailability.Unavailable(
                                    CrossServerEpisodeUnavailableReason.MissingEpisode,
                                ),
                            ),
                        ),
                    ),
                ),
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

        val degradedMessage = "此服务器加载失败：${
            presentDomainError(
                DomainError.ExternalFailure("offline"),
                AppDisplayLanguage.SimplifiedChinese,
            )
        }"
        listOf("缺少该集", degradedMessage, "服务器未收录该剧").forEach { message ->
            composeRule.onNodeWithText(message).performScrollTo()
        }
        composeRule.waitForIdle()

        val retryNodes = composeRule.onAllNodesWithContentDescription("重试")
        retryNodes.assertCountEquals(3)
        val retryTops = retryNodes.fetchSemanticsNodes().map { it.boundsInRoot.top }
        assertTrue(
            retryTops.max() - retryTops.min() < 1f,
            "terminal retry buttons must share the same bottom action row: $retryTops",
        )
        val retryTop = retryTops.min()
        listOf("缺少该集", degradedMessage, "服务器未收录该剧").forEach { message ->
            val messageBounds = composeRule.onAllNodesWithText(message).fetchSemanticsNodes().single().boundsInRoot
            assertTrue(
                messageBounds.bottom <= retryTop,
                "terminal message must render above the retry row: message=$messageBounds retryTop=$retryTop",
            )
        }

        val screenshot = composeRule.onRoot().captureToImage()
        assertTrue(screenshot.width > 0 && screenshot.height > 0)
    }

    @Test
    fun failedEpisodeEvaluationRendersADegradedCardInsteadOfCrashing() {
        val currentServer = server("current-failed", "Current server")
        val otherServer = server("other-failed", "Other server")
        val currentRef = MediaRef(currentServer.id, MediaId("movie"))
        val state = DetailsUiState.Content(
            detail = MediaDetail(currentRef, "Movie", MediaType.Movie),
            crossServer = CrossServerMatchState.Ready(
                partitioned = ServerPartitioned(
                    listOf(
                        ServerPartition(currentServer, listOf(match(currentServer, currentRef, current = true)), PartitionStatus.Success),
                        ServerPartition(
                            otherServer,
                            listOf(match(otherServer, MediaRef(otherServer.id, MediaId("same-movie")))),
                            PartitionStatus.Success,
                        ),
                    ),
                ),
                singleServerFallback = false,
                episodeEvaluation = CrossServerEpisodeEvaluationState.Failed(
                    sourceEpisodeRef = currentRef,
                    seasonNumber = null,
                    episodeNumber = null,
                    error = DomainError.NetworkFailure("evaluation unavailable"),
                ),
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

        val expectedError = presentDomainError(
            DomainError.NetworkFailure("evaluation unavailable"),
            AppDisplayLanguage.SimplifiedChinese,
        )
        composeRule.onNodeWithText("此服务器加载失败：$expectedError").performScrollTo()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithContentDescription("重试").assertCountEquals(1)
    }

    private fun server(id: String, name: String) = ServerProfile(
        id = me.paxton.yanamix.domain.id.ServerId(id),
        name = name,
        baseUrl = "https://$id.invalid",
    )

    private fun match(server: ServerProfile, ref: MediaRef, current: Boolean = false) = MediaMatch(
        ref = ref,
        server = server,
        item = MediaItem(ref, "Movie", MediaType.Movie),
        confidence = MatchConfidence.Strong,
        isCurrentServer = current,
    )
}
