package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import org.junit.Rule
import org.junit.Test

class DetailsTracksErrorDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun tracksErrorEmitsSnackbarWithWorkingRetryTrigger() {
        var retryTracksClicks = 0
        val ref = MediaRef(ServerId("srv-1"), MediaId("movie-1"))
        val detail = MediaDetail(
            ref = ref,
            title = "Sample Movie",
            type = MediaType.Movie,
        )
        val content = DetailsUiState.Content(
            detail = detail,
            tracksError = "Unable to load media streams",
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                    MaterialTheme {
                        Box(modifier = Modifier.fillMaxSize()) {
                            DetailsScreen(
                                state = content,
                                onRetry = {},
                                onRefresh = {},
                                onPlay = { _, _, _ -> },
                                onPersonClick = {},
                                onSelectSeason = {},
                                onSelectEpisode = {},
                                onSelectAudioTrack = {},
                                onSelectSubtitleTrack = {},
                                onSelectSource = {},
                                onRetryTracks = { retryTracksClicks++ },
                                onToggleFavorite = {},
                                onToggleWatched = {},
                                onToggleEpisodeFavorite = {},
                                onToggleEpisodeWatched = {},
                                onToggleSeasonFavorite = {},
                                onToggleSeasonWatched = {},
                                onClearFavoriteError = {},
                                onClearWatchedError = {},
                                onBack = {},
                                frostedPageBackgroundEnabled = false,
                            )
                            AppSnackbarHost(
                                manager = snackbarManager,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Unable to load media streams").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        assertEquals(1, retryTracksClicks)
    }

    @Test
    fun oneShotFavoriteErrorConsumesAfterEmittingSnackbarAndDoesNotRefireOnRecomposition() {
        var clearFavoriteErrorCalls = 0
        val ref = MediaRef(ServerId("srv-1"), MediaId("movie-1"))
        val detail = MediaDetail(
            ref = ref,
            title = "Sample Movie",
            type = MediaType.Movie,
        )
        var content by mutableStateOf(
            DetailsUiState.Content(
                detail = detail,
                favoriteError = "Favorite update failed",
            ),
        )
        var recomposeTrigger by mutableIntStateOf(0)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            // Read trigger to force recomposition after error is cleared.
            recomposeTrigger
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                    MaterialTheme {
                        Box(modifier = Modifier.fillMaxSize()) {
                            DetailsScreen(
                                state = content,
                                onRetry = {},
                                onRefresh = {},
                                onPlay = { _, _, _ -> },
                                onPersonClick = {},
                                onSelectSeason = {},
                                onSelectEpisode = {},
                                onSelectAudioTrack = {},
                                onSelectSubtitleTrack = {},
                                onSelectSource = {},
                                onRetryTracks = {},
                                onToggleFavorite = {},
                                onToggleWatched = {},
                                onToggleEpisodeFavorite = {},
                                onToggleEpisodeWatched = {},
                                onToggleSeasonFavorite = {},
                                onToggleSeasonWatched = {},
                                onClearFavoriteError = {
                                    clearFavoriteErrorCalls++
                                    content = content.copy(favoriteError = null)
                                },
                                onClearWatchedError = {},
                                onBack = {},
                                frostedPageBackgroundEnabled = false,
                            )
                            AppSnackbarHost(
                                manager = snackbarManager,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Favorite update failed").assertIsDisplayed()
        assertEquals(1, clearFavoriteErrorCalls)
        assertEquals(null, content.favoriteError)

        // Advance past snackbar auto-dismiss and force recomposition; must not re-fire.
        composeRule.mainClock.advanceTimeBy(10_000)
        recomposeTrigger++
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        assertEquals(1, clearFavoriteErrorCalls)
        composeRule.onNodeWithText("Favorite update failed").assertDoesNotExist()
    }
}
