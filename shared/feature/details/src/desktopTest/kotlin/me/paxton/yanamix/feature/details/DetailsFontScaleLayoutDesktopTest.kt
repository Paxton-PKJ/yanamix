package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.ExternalLink
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.posterHeight
import org.junit.Rule
import org.junit.Test

class DetailsFontScaleLayoutDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun externalLinkButtonsPreserve32dpAt1xAndExpandAt2xFontScale() {
        val links = listOf(
            ExternalLink(name = "IMDb", url = "https://www.imdb.com/title/tt0000001/"),
            ExternalLink(name = "TMDb", url = "https://www.themoviedb.org/movie/1"),
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.0f)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(360.dp).padding(12.dp)) {
                        Column {
                            ExternalLinksSection(links = links)
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        val imdbAt1x = composeRule.onNodeWithText("IMDb").getUnclippedBoundsInRoot()
        assertEquals(32.dp, imdbAt1x.bottom - imdbAt1x.top)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(420.dp).padding(12.dp)) {
                        Column {
                            ExternalLinksSection(links = links)
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        val imdbAt2x = composeRule.onNodeWithText("IMDb").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            imdbAt2x.bottom - imdbAt2x.top > 32.dp,
            "ExternalLinkButton must grow past 32dp at 200% font scale, got ${imdbAt2x.bottom - imdbAt2x.top}",
        )
        maybeSaveScreenshot("details-external-links-2x.png")
    }

    @Test
    fun crossServerTextStylesMeetAtLeast1Point5xLineHeightAndCardsExpandAt2xFontScale() {
        var titleMediumRatio = 0f
        var labelMediumRatio = 0f
        var labelSmallRatio = 0f
        var bodySmallRatio = 0f

        val serverA = ServerProfile(ServerId("srv-a"), "Primary Server", "https://a.invalid")
        val serverB = ServerProfile(ServerId("srv-b"), "Offline Server", "https://b.invalid")
        val refA = MediaRef(serverA.id, MediaId("m1"))
        val matchA = MediaMatch(
            ref = refA,
            server = serverA,
            item = MediaItem(refA, "Movie", MediaType.Movie),
            confidence = MatchConfidence.Weak,
            isCurrentServer = true,
        )
        val crossServerState = CrossServerMatchState.Ready(
            partitioned = ServerPartitioned(
                listOf(
                    ServerPartition(serverA, listOf(matchA), PartitionStatus.Success),
                    ServerPartition(
                        serverB,
                        emptyList(),
                        PartitionStatus.Degraded(DomainError.ExternalFailure("connection timeout")),
                    ),
                ),
            ),
            singleServerFallback = false,
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    val tm = MaterialTheme.typography.titleMedium.withScalableLineHeight()
                    val lm = MaterialTheme.typography.labelMedium.withScalableLineHeight()
                    val ls = MaterialTheme.typography.labelSmall.withScalableLineHeight()
                    val bs = MaterialTheme.typography.bodySmall.withScalableLineHeight()
                    titleMediumRatio = tm.lineHeight.value / tm.fontSize.value
                    labelMediumRatio = lm.lineHeight.value / lm.fontSize.value
                    labelSmallRatio = ls.lineHeight.value / ls.fontSize.value
                    bodySmallRatio = bs.lineHeight.value / bs.fontSize.value

                    Surface(modifier = Modifier.width(600.dp).padding(12.dp)) {
                        Column {
                            CrossServerSection(
                                state = crossServerState,
                                onMatchClick = {},
                                onPartitionRetry = {},
                                onFindSameMedia = {},
                                railContentPadding = PaddingValues(horizontal = 8.dp),
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertTrue(titleMediumRatio >= 1.5f, "titleMedium lineHeight ratio must be >= 1.5, got $titleMediumRatio")
        assertTrue(labelMediumRatio >= 1.5f, "labelMedium lineHeight ratio must be >= 1.5, got $labelMediumRatio")
        assertTrue(labelSmallRatio >= 1.5f, "labelSmall lineHeight ratio must be >= 1.5, got $labelSmallRatio")
        assertTrue(bodySmallRatio >= 1.5f, "bodySmall lineHeight ratio must be >= 1.5, got $bodySmallRatio")

        val serverTitleBounds = composeRule.onNodeWithText("Offline Server", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val retryBounds = composeRule.onNodeWithContentDescription("重试", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            retryBounds.top >= serverTitleBounds.bottom,
            "Retry button must remain below server name without overlap: title=$serverTitleBounds retry=$retryBounds",
        )
        assertTrue(
            retryBounds.bottom - serverTitleBounds.top >= posterHeight - 40.dp,
            "Degraded card must preserve at least posterHeight geometry without clipping retry button",
        )
        maybeSaveScreenshot("details-cross-server-2x.png")
    }

    @Test
    fun episodeJumpPickerScalesRowsAndPreservesHighlightAlignmentAt2xFontScale() {
        val serverId = ServerId("srv-ep")
        val episodes = (1..8).map { number ->
            EpisodeSummary(
                id = MediaId("e$number"),
                title = "Episode $number",
                seasonNumber = 1,
                episodeNumber = number,
            )
        }

        // Verify 1.0x baseline keeps exact 36dp row height.
        val selected1x = mutableStateOf(episodes[3])
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.0f)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Box(modifier = Modifier.size(width = 500.dp, height = 400.dp).padding(16.dp)) {
                        EpisodeJumpCapsule(
                            episodes = episodes,
                            selectedEpisodeRef = MediaRef(serverId, selected1x.value.id),
                            playbackTargetRef = MediaRef(serverId, selected1x.value.id),
                            onSelectEpisode = { selected1x.value = it },
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithTag(EpisodeJumpTags.Middle, useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        val row1x = composeRule.onNodeWithTag(EpisodeJumpTags.item(4), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(EpisodeJumpItemHeight, row1x.bottom - row1x.top)

        // Verify 2.0x scales row height, highlight height, and keeps centered item aligned with highlight bar.
        val selected2x = mutableStateOf(episodes[3])
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Box(modifier = Modifier.size(width = 540.dp, height = 460.dp).padding(16.dp)) {
                        EpisodeJumpCapsule(
                            episodes = episodes,
                            selectedEpisodeRef = MediaRef(serverId, selected2x.value.id),
                            playbackTargetRef = MediaRef(serverId, selected2x.value.id),
                            onSelectEpisode = { selected2x.value = it },
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithTag(EpisodeJumpTags.Middle, useUnmergedTree = true).performClick()
        composeRule.waitForIdle()

        val row2x = composeRule.onNodeWithTag(EpisodeJumpTags.item(4), useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val highlight2x = composeRule.onNodeWithTag(EpisodeJumpTags.Highlight, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val label2x = composeRule.onNodeWithText("S1E4. Episode 4", substring = true, useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue(
            row2x.bottom - row2x.top > EpisodeJumpItemHeight,
            "EpisodeJumpPicker rows must grow past 36dp at 200% font scale, got ${row2x.bottom - row2x.top}",
        )
        assertEquals(
            highlight2x.bottom - highlight2x.top,
            row2x.bottom - row2x.top,
            "Center highlight bar height must match scaled row height",
        )
        assertTrue(
            abs(row2x.top.value - highlight2x.top.value) <= 1.5f,
            "Centered episode row must align exactly with center highlight bar: row=$row2x highlight=$highlight2x",
        )
        assertTrue(
            label2x.top >= row2x.top && label2x.bottom <= row2x.bottom,
            "Episode title must fit vertically inside scaled picker row: row=$row2x label=$label2x",
        )
    }

    private fun maybeSaveScreenshot(fileName: String) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val image = composeRule.onRoot().captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}
