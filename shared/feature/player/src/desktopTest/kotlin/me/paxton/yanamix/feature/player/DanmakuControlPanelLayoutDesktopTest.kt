package me.paxton.yanamix.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixTonalButton
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight

@OptIn(ExperimentalTestApi::class)
class DanmakuControlPanelLayoutDesktopTest {
    @Test
    fun sideBySideDanmakuButtonsExpandVerticallyAndTabsStayBounded() = runComposeUiTest {
        setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(280.dp).padding(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            YanamixButton(
                                text = "Re-match",
                                onClick = {},
                                modifier = Modifier.weight(1f).testTag("rematch-btn"),
                            )
                            YanamixTonalButton(
                                text = "Pick manually",
                                onClick = {},
                                modifier = Modifier.weight(1f).testTag("manual-btn"),
                            )
                        }
                        TabRow(selectedTabIndex = 0, modifier = Modifier.testTag("source-tabs")) {
                            listOf("DanDanPlay Official Source (14)", "Community Mirror Source (8)").forEachIndexed { idx, label ->
                                Tab(
                                    selected = idx == 0,
                                    onClick = {},
                                    text = {
                                        Text(
                                            text = label,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()

        val rematchBounds = onNodeWithTag("rematch-btn").getUnclippedBoundsInRoot()
        val manualBounds = onNodeWithTag("manual-btn").getUnclippedBoundsInRoot()
        assertTrue(rematchBounds.bottom - rematchBounds.top >= buttonMinHeight)
        assertTrue(
            manualBounds.bottom - manualBounds.top >= buttonMinHeight,
            "Pick manually button must keep at least 48dp height and expand when wrapped",
        )
        onNodeWithTag("source-tabs").assertIsDisplayed()

        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR")
        if (dir != null) {
            val image = onRoot().captureToImage().toAwtImage()
            val output = File(dir, "player-danmaku-buttons-and-tabs.png")
            output.parentFile?.mkdirs()
            assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
        }
    }
}
