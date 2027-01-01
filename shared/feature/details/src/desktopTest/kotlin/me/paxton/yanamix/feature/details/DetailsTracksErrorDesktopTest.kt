package me.paxton.yanamix.feature.details

import androidx.compose.material3.MaterialTheme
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
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import org.junit.Rule
import org.junit.Test

class DetailsTracksErrorDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun tracksErrorRendersAppBannerWithWorkingRetryTrigger() {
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

        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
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
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Unable to load media streams").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        assertEquals(1, retryTracksClicks)
    }
}
