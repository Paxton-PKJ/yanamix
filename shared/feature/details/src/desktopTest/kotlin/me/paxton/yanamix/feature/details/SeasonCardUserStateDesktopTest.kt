package me.paxton.yanamix.feature.details

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import org.junit.Rule
import org.junit.Test

class SeasonCardUserStateDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun productionSeasonCardsRenderServerStateAndKeepCornerClicksIndependent() {
        var selectedCount = 0
        var favoriteCount = 0
        var watchedCount = 0
        composeRule.setContent {
            MaterialTheme {
                DetailsScreen(
                    state = contentState(
                        seasons = listOf(
                            season("s1", 1, WatchStatus.Unwatched, 3, rating = 8.4),
                            season("s2", 2, WatchStatus.Watched, 0, favorite = true),
                            season("s3", 3, status = null, unplayed = 4),
                        ),
                    ),
                    onRetry = {},
                    onRefresh = {},
                    onPlay = { _, _, _ -> },
                    onPersonClick = {},
                    onSelectSeason = { selectedCount++ },
                    onSelectEpisode = {},
                    onSelectAudioTrack = {},
                    onSelectSubtitleTrack = {},
                    onSelectSource = {},
                    onToggleFavorite = {},
                    onClearFavoriteError = {},
                    onToggleWatched = {},
                    onClearWatchedError = {},
                    onToggleSeasonFavorite = { favoriteCount++ },
                    onToggleSeasonWatched = { watchedCount++ },
                    onBack = {},
                )
            }
        }

        val favorite = composeRule.onNodeWithContentDescription("收藏此季：Season 1", useUnmergedTree = true)
        favorite.performScrollTo()
        val markWatched = composeRule.onNodeWithContentDescription("标记此季已看：Season 1", useUnmergedTree = true)
        val unplayed = composeRule.onNodeWithContentDescription("剩余 3 集未观看", useUnmergedTree = true)
        val rating = composeRule.onNodeWithText("8.4", useUnmergedTree = true)
        composeRule.waitForIdle()

        composeRule.onAllNodesWithContentDescription("剩余 0 集未观看", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("剩余 4 集未观看", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription(
            "此季已看，点击取消标记：Season 2",
            useUnmergedTree = true,
        ).assertCountEquals(1)

        val favoriteBounds = favorite.getUnclippedBoundsInRoot()
        val watchedBounds = markWatched.getUnclippedBoundsInRoot()
        val countBounds = unplayed.getUnclippedBoundsInRoot()
        val ratingBounds = rating.getUnclippedBoundsInRoot()
        assertTrue(kotlin.math.abs((favoriteBounds.top - watchedBounds.top).value) < 1f)
        assertTrue(countBounds.top > favoriteBounds.top, "unplayed badge must be lower than the top controls")
        assertTrue(countBounds.left > favoriteBounds.left, "unplayed badge must be on the card's right side")
        assertTrue(ratingBounds.left < countBounds.left, "rating and unplayed count must occupy opposite bottom corners")

        favorite.performClick()
        markWatched.performClick()
        assertEquals(1, favoriteCount)
        assertEquals(1, watchedCount)
        assertEquals(0, selectedCount, "corner actions must not trigger the Season card click")

        val screenshot = composeRule.onRoot().captureToImage().toAwtImage()
        val pixels = screenshot.getRGB(0, 0, screenshot.width, screenshot.height, null, 0, screenshot.width)
        assertTrue(pixels.toSet().size > 1, "production DetailsScreen screenshot must contain real rendered content")
        val output = File("build/reports/season-card-user-state.png")
        output.parentFile.mkdirs()
        ImageIO.write(screenshot, "png", output)
        assertTrue(output.isFile && output.length() > 0, "production screenshot must be persisted for visual review")
    }

    @Test
    fun seasonWatchedOperationDisablesEverySeasonWatchedButton() {
        composeRule.setContent {
            MaterialTheme {
                DetailsScreen(
                    state = contentState(
                        seasons = listOf(
                            season("s1", 1, WatchStatus.Unwatched, 2),
                            season("s2", 2, WatchStatus.Watched, 0),
                        ),
                        inFlight = MediaId("s1"),
                    ),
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

        composeRule.onNodeWithContentDescription(
            "标记此季已看：Season 1",
            useUnmergedTree = true,
        ).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(
            "此季已看，点击取消标记：Season 2",
            useUnmergedTree = true,
        ).assertIsNotEnabled()
    }

    @Test
    fun clickingSeasonCornerActionsReturnsFocusToCardAcrossStateChanges() {
        var favorite by mutableStateOf(false)
        var favoriteRequested = false
        var inFlight by mutableStateOf<MediaId?>(null)
        composeRule.setContent {
            MaterialTheme {
                DetailsScreen(
                    state = contentState(
                        seasons = listOf(season("s1", 1, WatchStatus.Unwatched, 2, favorite = favorite)),
                        inFlight = inFlight,
                    ),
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
                    onToggleSeasonFavorite = { favoriteRequested = true },
                    onToggleSeasonWatched = { inFlight = it },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("收藏此季：Season 1", useUnmergedTree = true)
            .performScrollTo()
            .performMouseInput { click(center) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Season 1", useUnmergedTree = true).assertIsFocused()

        composeRule.runOnIdle {
            assertTrue(favoriteRequested)
            favorite = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("已收藏此季：Season 1", useUnmergedTree = true)
            .assertIsNotFocused()
        composeRule.onNodeWithContentDescription("Season 1", useUnmergedTree = true).assertIsFocused()

        composeRule.onNodeWithContentDescription(
            "标记此季已看：Season 1",
            useUnmergedTree = true,
        ).performScrollTo().performMouseInput { click(center) }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(
            "标记此季已看：Season 1",
            useUnmergedTree = true,
        ).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Season 1", useUnmergedTree = true).assertIsFocused()
    }

    @Test
    fun clickingEpisodeCornerActionsReturnsFocusToCardAcrossDelayedStateChanges() {
        var favorite by mutableStateOf(false)
        var watched by mutableStateOf(false)
        var favoriteRequested = false
        var watchedRequested = false
        composeRule.setContent {
            MaterialTheme {
                DetailsScreen(
                    state = contentState(
                        seasons = emptyList(),
                        episodes = listOf(episode("e1", favorite)),
                        episodeWatchedOverrides = if (watched) {
                            mapOf(MediaId("e1") to true)
                        } else {
                            emptyMap()
                        },
                    ),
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
                    onToggleEpisodeFavorite = { favoriteRequested = true },
                    onToggleEpisodeWatched = { watchedRequested = true },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("收藏本集", useUnmergedTree = true)
            .performScrollTo()
            .performMouseInput { click(center) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Episode 1", useUnmergedTree = true).assertIsFocused()

        composeRule.runOnIdle {
            assertTrue(favoriteRequested)
            favorite = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("已收藏本集，点击取消", useUnmergedTree = true)
            .assertIsNotFocused()
        composeRule.onNodeWithContentDescription("Episode 1", useUnmergedTree = true).assertIsFocused()

        composeRule.onNodeWithContentDescription("标记本集已看", useUnmergedTree = true)
            .performMouseInput { click(center) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Episode 1", useUnmergedTree = true).assertIsFocused()

        composeRule.runOnIdle {
            assertTrue(watchedRequested)
            watched = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("本集已看，点击取消", useUnmergedTree = true)
            .assertIsNotFocused()
        composeRule.onNodeWithContentDescription("Episode 1", useUnmergedTree = true).assertIsFocused()
    }

    private fun contentState(
        seasons: List<SeasonSummary>,
        inFlight: MediaId? = null,
        episodes: List<EpisodeSummary> = emptyList(),
        episodeWatchedOverrides: Map<MediaId, Boolean> = emptyMap(),
    ) = DetailsUiState.Content(
        detail = MediaDetail(
            ref = SeriesRef,
            title = "Series",
            type = MediaType.Series,
            seasons = seasons,
            episodes = episodes,
        ),
        selectedSeasonNumber = seasons.firstOrNull()?.seasonNumber,
        seasonEpisodes = episodes,
        selectedEpisodeRef = episodes.firstOrNull()?.let { MediaRef(ServerIdValue, it.id) },
        seasonWatchedInFlightId = inFlight,
        episodeWatchedOverrides = episodeWatchedOverrides,
    )

    private fun episode(id: String, favorite: Boolean) = EpisodeSummary(
        id = MediaId(id),
        title = "Episode 1",
        seasonNumber = 1,
        episodeNumber = 1,
        isFavorite = favorite,
    )

    private fun season(
        id: String,
        number: Int,
        status: WatchStatus?,
        unplayed: Int?,
        favorite: Boolean = false,
        rating: Double? = null,
    ) = SeasonSummary(
        id = MediaId(id),
        title = "Season $number",
        seasonNumber = number,
        watchedState = status?.let {
            WatchedState(ServerIdValue, UserId("user"), MediaId(id), it)
        },
        isFavorite = favorite,
        unplayedItemCount = unplayed,
        communityRating = rating,
    )

    private companion object {
        val ServerIdValue = ServerId("server")
        val SeriesRef = MediaRef(ServerIdValue, MediaId("series"))
    }
}
