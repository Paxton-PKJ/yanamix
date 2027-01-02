package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import org.junit.Rule
import org.junit.Test

class LibraryPartialRefreshFeedbackDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun partialRefreshEmitsDeduplicatedWarningSnackbarWithRetryAction() {
        val snackbarManager = AppSnackbarManager()
        var refreshClicks = 0
        val server = ServerProfile(
            id = ServerId("srv-partial"),
            name = "Home Emby",
            baseUrl = "https://media.example.test",
            type = ServerType.Emby,
            loggedIn = true,
        )
        val partialState = LibraryUiState.Partial(
            latestItems = emptyList(),
            watchHistoryItems = emptyList(),
            sections = emptyList(),
            errors = listOf(
                LibraryLoadFailure(
                    source = LibraryLoadFailureSource.WatchHistory,
                    error = DomainError.NetworkFailure("Timeout"),
                ),
            ),
            isRefreshing = false,
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            LibraryScreen(
                                state = partialState,
                                server = server,
                                categories = emptyList(),
                                onRetry = {},
                                onRefresh = { refreshClicks++ },
                                onMediaClick = {},
                                onWatchHistoryClick = { _, _ -> },
                                onLibraryClick = {},
                                onCategoryVisibleChange = { _, _ -> },
                                onCategoryReorder = {},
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

        // Snackbar retry action is displayed and triggers onRefresh when clicked
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(200)
        assertEquals(1, refreshClicks)
    }
}
