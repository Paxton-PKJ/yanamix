package me.paxton.yanamix.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.resolveAppString

@OptIn(ExperimentalTestApi::class)
class DanmakuControlPanelLoadFailureDesktopTest {
    @Test
    fun displaysLoadFailureBannerWithWorkingRetryAndKeepsLoadFailureReadable() = runComposeUiTest {
        val failure = DomainError.ExternalFailure(
            message = "RAW_HTTP_503_TRACE",
            code = DomainErrorCode.DanmakuProviderHttpFailure(503),
        )
        val state = DanmakuPanelState().apply {
            recordLoadFailure(failure)
        }
        var rematchCount = 0
        val retryLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.common_retry)

        mainClock.autoAdvance = false
        setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(
                LocalAppDisplayLanguage provides AppDisplayLanguage.English,
                LocalAppSnackbarManager provides snackbarManager,
            ) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(360.dp)) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            DanmakuControlPanel(
                                state = state,
                                fonts = emptyList(),
                                blocklist = emptyList(),
                                onConfigChange = {},
                                onRematch = { rematchCount++ },
                                onManualSearch = {},
                                onManualSelect = {},
                                onLoadCounts = {},
                                onAddBlocklistEntry = { _, _ -> },
                                onRemoveBlocklistEntry = {},
                                onToggleBlocklistEntry = { _, _ -> },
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
        mainClock.advanceTimeBy(500)
        waitForIdle()

        assertEquals(failure, state.loadFailure)
        onNodeWithText(presentDomainError(failure, AppDisplayLanguage.English)).assertIsDisplayed()
        onNodeWithText(retryLabel).assertIsDisplayed().performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertEquals(1, rematchCount)

        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR")
        if (dir != null) {
            val image = onRoot().captureToImage().toAwtImage()
            val output = File(dir, "danmaku-control-panel-load-failure.png")
            output.parentFile?.mkdirs()
            assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
        }
    }

    @Test
    fun doesNotRenderFailureBannerWhenLoadFailureIsNull() = runComposeUiTest {
        val state = DanmakuPanelState()
        val retryLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.common_retry)

        mainClock.autoAdvance = false
        setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(
                LocalAppDisplayLanguage provides AppDisplayLanguage.English,
                LocalAppSnackbarManager provides snackbarManager,
            ) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(360.dp)) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            DanmakuControlPanel(
                                state = state,
                                fonts = emptyList(),
                                blocklist = emptyList(),
                                onConfigChange = {},
                                onRematch = {},
                                onManualSearch = {},
                                onManualSelect = {},
                                onLoadCounts = {},
                                onAddBlocklistEntry = { _, _ -> },
                                onRemoveBlocklistEntry = {},
                                onToggleBlocklistEntry = { _, _ -> },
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
        mainClock.advanceTimeBy(500)
        waitForIdle()

        onNodeWithText(retryLabel).assertDoesNotExist()
    }
}
