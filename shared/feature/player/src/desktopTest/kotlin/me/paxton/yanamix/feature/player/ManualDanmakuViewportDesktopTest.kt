package me.paxton.yanamix.feature.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ManualDanmakuViewportDesktopTest {

    @Test
    fun openingProviderTabWith60MatchesRequestsOnlyVisiblePlusLookaheadRows() = runComposeUiTest {
        val matches = (1..60).map { index ->
            DanmakuMatch(
                episodeId = "ep-$index",
                title = "葬送的芙莉莲 - 第${index}集",
                score = 0.95,
                providerId = "dandanplay-compatible",
                animeTitle = "葬送的芙莉莲",
                episodeNumber = index,
            )
        }
        val panelState = DanmakuPanelState()
        panelState.manualSearchSuccess(
            listOf(
                DanmakuSourceSearchResult(
                    providerId = "dandanplay-compatible",
                    sourceName = "自部署弹幕源",
                    matches = matches,
                    error = null,
                ),
            ),
        )

        val requestedEpisodeIds = linkedSetOf<String>()
        setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(420.dp).height(460.dp).padding(16.dp)) {
                    Column {
                        ManualSelectionSection(
                            state = panelState,
                            onManualSearch = {},
                            onManualSelect = {},
                            onLoadCounts = { request ->
                                val newKeys = request.matches
                                    .map { it.episodeId }
                                    .filter { requestedEpisodeIds.add(it) }
                                if (newKeys.isNotEmpty()) {
                                    panelState.applyCountUpdates(
                                        newKeys.associate { epId ->
                                            DanmakuPanelState.countKey(request.providerId, epId) to
                                                DanmakuCountState.Loaded(1200 + epId.substringAfter("-").toInt() * 15)
                                        },
                                        expectedGeneration = panelState.manualSearchGeneration,
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
        waitForIdle()

        assertTrue(requestedEpisodeIds.isNotEmpty(), "visible rows must trigger count requests")
        assertTrue(
            requestedEpisodeIds.size < 20,
            "viewport-driven loading must request only visible + lookahead rows, not all 60 (requested=${requestedEpisodeIds.size})",
        )

        val screenshotDir = System.getenv("YANAMIX_SCREENSHOT_DIR")
        if (screenshotDir != null) {
            val image = onRoot().captureToImage().toAwtImage()
            val output = File(screenshotDir, "manual-danmaku-viewport.png")
            output.parentFile?.mkdirs()
            assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
        }
    }
}
