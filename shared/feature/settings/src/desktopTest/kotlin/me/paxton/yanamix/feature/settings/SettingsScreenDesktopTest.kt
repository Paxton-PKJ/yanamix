package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.data.cache.CacheSizeMeasurement
import me.paxton.yanamix.data.cache.ClearableCacheSizeMeasurement
import me.paxton.yanamix.data.cache.UserContentSizeMeasurement
import me.paxton.yanamix.ui.foundation.icon.MingCuteIcons
import org.junit.Rule
import org.junit.Test

class SettingsScreenDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun compactViewportScrollsToDiagnosticsAndKeepsTheRowClickable() {
        var diagnosticsClicks = 0
        setSettingsContent(onNavigateToDiagnostics = { diagnosticsClicks += 1 })

        val diagnosticsRow = composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.Diagnostics),
            useUnmergedTree = true,
        )
        diagnosticsRow.assertIsNotDisplayed()
        diagnosticsRow.performScrollTo()
        diagnosticsRow.assertIsDisplayed().performClick()

        composeRule.runOnIdle {
            assertEquals(1, diagnosticsClicks)
        }
    }

    @Test
    fun everySettingsHomeEntryDisplaysAUniformLeadingIcon() {
        setSettingsContent()

        val iconBounds = SettingsHomeEntry.entries.map { entry ->
            composeRule.onNodeWithTag(
                settingsHomeEntryIconTestTag(entry),
                useUnmergedTree = true,
            ).getUnclippedBoundsInRoot()
        }

        // 13：SettingsHomeEntry 全部入口数（含本次新增的 MediaLibrary，见 ADR-0030 v1.10 图片质量档位）。
        assertEquals(SettingsHomeEntry.entries.size, iconBounds.size)
        iconBounds.forEach { bounds ->
            assertEquals(24.dp, bounds.right - bounds.left)
            assertEquals(24.dp, bounds.bottom - bounds.top)
        }
    }

    @Test
    fun audioAndDanmakuEntriesUseTheRequestedIcons() {
        assertSame(Icons.Filled.MusicNote, SettingsHomeEntry.AudioLanguage.icon)
        assertSame(MingCuteIcons.DanmakuLine, SettingsHomeEntry.Danmaku.icon)
    }

    @Test
    fun playerSettingsEntryIsAbsentWhenPlatformDoesNotConsumeMpvOptions() {
        setSettingsContent(onNavigateToPlayerSettings = null)

        composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.Player),
            useUnmergedTree = true,
        ).assertDoesNotExist()
    }

    @Test
    fun cacheEntryIsImmediatelyAboveDiagnostics() {
        setSettingsContent()

        composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.Diagnostics),
            useUnmergedTree = true,
        ).performScrollTo()
        val aggregationBounds = composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.Aggregation),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot()
        val cacheBounds = composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.Cache),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot()
        val diagnosticsBounds = composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.Diagnostics),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot()

        assertTrue(aggregationBounds.top < cacheBounds.top)
        assertTrue(cacheBounds.top < diagnosticsBounds.top)
        assertTrue(cacheBounds.bottom <= diagnosticsBounds.top)
    }

    @Test
    fun cacheDialogSeparatesClearableAndUserContent() {
        setSettingsContent()

        composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.Cache),
            useUnmergedTree = true,
        ).performScrollTo().performClick()

        composeRule.onNodeWithText("可清除：32.0 MB").assertIsDisplayed()
        composeRule.onNodeWithText("本次清理：24.0 MB").assertIsDisplayed()
        composeRule.onNodeWithText("用户内容：3.0 MB").assertIsDisplayed()
        composeRule.onNodeWithText("用户内容不会随清理缓存删除").assertIsDisplayed()
        composeRule.onNodeWithText("播放器临时缓存和服务器卡片缓存暂不由此按钮清除").assertIsDisplayed()
    }

    @Test
    fun aboutEntryIsLastAndNavigatesOnClick() {
        var aboutClicks = 0
        setSettingsContent(onNavigateToAbout = { aboutClicks += 1 })

        val aboutRow = composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.About),
            useUnmergedTree = true,
        )
        aboutRow.performScrollTo()
        val diagnosticsBounds = composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.Diagnostics),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot()
        val aboutBounds = aboutRow.getUnclippedBoundsInRoot()

        // 关于是设置主页最末一项：位于诊断信息之下且不重叠。
        assertTrue(diagnosticsBounds.bottom <= aboutBounds.top)

        aboutRow.assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals(1, aboutClicks)
        }
    }

    @Test
    fun settingsHomeScreenshotsContainRenderedContent() {
        setSettingsContent()

        saveSettingsScreenshot("settings-home-top.png")
        composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.Diagnostics),
            useUnmergedTree = true,
        ).performScrollTo()
        composeRule.waitForIdle()
        saveSettingsScreenshot("settings-home-bottom.png")
    }

    private fun setSettingsContent(
        onNavigateToDiagnostics: () -> Unit = {},
        onNavigateToAbout: () -> Unit = {},
        onNavigateToPlayerSettings: (() -> Unit)? = {},
    ) {
        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 360.dp, height = 320.dp)) {
                    SettingsScreen(
                        state = settingsContent(),
                        onNavigateToAppearance = {},
                        onPreferredAudioLanguageSelected = {},
                        onPreferredSubtitleLanguageSelected = {},
                        onNavigateToDiagnostics = onNavigateToDiagnostics,
                        onNavigateToInteraction = {},
                        onNavigateToDanmaku = {},
                        onNavigateToAggregation = {},
                        // 桌面测试环境：提供播放器子页入口，使全入口图标断言覆盖 Player 行。
                        onNavigateToPlayerSettings = onNavigateToPlayerSettings,
                        onNavigateToAbout = onNavigateToAbout,
                        onClearCache = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun saveSettingsScreenshot(fileName: String) {
        val image = composeRule.onNodeWithTag(
            SettingsScreenScrollTestTag,
            useUnmergedTree = true,
        ).captureToImage().toAwtImage()
        val colors = buildSet {
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    add(image.getRGB(x, y))
                }
            }
        }
        assertTrue(colors.size > 1, "settings screenshot is monochrome")

        val output = File("build/reports/settings-home-scroll-icons/$fileName").absoluteFile
        output.parentFile.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}

private fun settingsContent(): SettingsUiState.Content = SettingsUiState.Content(
    themeMode = ThemeMode.Auto,
    selectedPalette = ThemePalette.Default,
    amoledBlack = false,
    dynamicColorEnabled = false,
    libraryDynamicThemeEnabled = false,
    detailDynamicThemeEnabled = false,
    diagnosticsAvailable = true,
    aggregationEnabled = true,
    crossServerRecommendationPreferences = CrossServerRecommendationPreferences(),
    appDisplayLanguage = AppDisplayLanguage.SimplifiedChinese,
    preferredAudioLanguage = null,
    preferredSubtitleLanguage = null,
    cacheSize = CacheSizeMeasurement(
        clearable = ClearableCacheSizeMeasurement(
            sqlDatabaseBytes = 8L * 1024L * 1024L,
            imageDiskBytes = 16L * 1024L * 1024L,
            playerDiskBytes = 4L * 1024L * 1024L,
            serverCardDetailsBytes = 4L * 1024L * 1024L,
        ),
        userContent = UserContentSizeMeasurement(
            danmakuFontBytes = 2L * 1024L * 1024L,
            iconPackBytes = 1L * 1024L * 1024L,
        ),
    ),
)
