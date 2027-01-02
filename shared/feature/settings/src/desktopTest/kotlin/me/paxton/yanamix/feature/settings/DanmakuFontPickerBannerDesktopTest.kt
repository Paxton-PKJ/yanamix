package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.text.FontPick
import me.paxton.yanamix.ui.foundation.text.FontPickFailureReason
import me.paxton.yanamix.ui.foundation.text.FontPickResult
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.resolveAppString

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class DanmakuFontPickerBannerDesktopTest {
    @Test
    fun handleFontPickResultIgnoresCancelledLogsWarningOnFailedAndImportsPicked() = runTest {
        val logs = mutableListOf<Pair<LogLevel, String>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logs += level to message
            }
        }
        val savedFont = CompletableDeferred<String>()
        val fontStore = object : DanmakuFontStore {
            override suspend fun saveFont(fileName: String, bytes: ByteArray) {
                savedFont.complete(fileName)
            }

            override suspend fun deleteFont(fileName: String) = Unit
            override fun fontFile(fileName: String): FileRef = FileRef("/fonts/$fileName")
        }
        val tokenStore = object : TokenStore {
            override suspend fun read(key: String): String? = null
            override suspend fun write(key: String, value: String?) = Unit
        }
        val holder = DanmakuSettingsStateHolder(
            danmakuSettingsRepository = FakeDanmakuSettingsRepository(),
            danmakuFontStore = fontStore,
            tokenStore = tokenStore,
            scope = this,
            writeErrors = SettingsWriteErrors(logger),
        )
        advanceUntilIdle()

        holder.handleFontPickResult(FontPickResult.Cancelled)
        assertNull(holder.state.value.fontError)
        assertTrue(logs.isEmpty())

        holder.handleFontPickResult(
            FontPickResult.Failed(
                reason = FontPickFailureReason.ReadFailed,
                cause = IOException("/Users/secret/private.ttf unreadable"),
            ),
        )
        assertEquals(UiText.Resource(AppStrings.danmaku_font_read_failed), holder.state.value.fontError)
        assertEquals(1, logs.size)
        assertEquals(LogLevel.Warning, logs.single().first)
        assertTrue("/Users/secret" !in logs.single().second, "Warning log must not leak user file paths")

        holder.handleFontPickResult(
            FontPickResult.Picked(
                FontPick(
                    fileName = "demo.ttf",
                    bytes = byteArrayOf(0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
                ),
            ),
        )
        advanceUntilIdle()
        val storedName = withTimeout(5_000L) { savedFont.await() }
        assertTrue(storedName.endsWith(".ttf"))
        assertNull(holder.state.value.fontError)
    }

    @Test
    fun fontManagerDialogEmitsFontErrorViaSnackbarAndConsumesIt() = runComposeUiTest {
        val stateFlow = kotlinx.coroutines.flow.MutableStateFlow(
            DanmakuSettingsUiState(
                fontError = UiText.Resource(AppStrings.danmaku_font_read_failed),
            ),
        )
        val manageFontsLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.danmaku_font_management)
        val readFailedLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.danmaku_font_read_failed)
        val dismissLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.common_dismiss)

        val snackbarManager = AppSnackbarManager()
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(
                LocalAppDisplayLanguage provides AppDisplayLanguage.English,
                LocalAppSnackbarManager provides snackbarManager,
            ) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface {
                        Box(modifier = Modifier.fillMaxSize()) {
                            val uiState by stateFlow.collectAsState()
                            DanmakuSettingsScreen(
                                state = uiState,
                                onToggleEnabled = {},
                                onToggleSource = { _, _ -> },
                                onDeleteSource = {},
                                onAddSource = { _, _ -> },
                                onAddBlocklistEntry = { _, _ -> },
                                onRemoveBlocklistEntry = {},
                                onToggleBlocklistEntry = { _, _ -> },
                                onImportFont = { _, _ -> },
                                onDeleteFont = {},
                                onSelectFont = {},
                                onDismissFontError = { stateFlow.value = stateFlow.value.copy(fontError = null) },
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

        onNodeWithText(manageFontsLabel).performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()

        onNode(hasText(readFailedLabel) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        assertNull(stateFlow.value.fontError)

        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR")
        if (dir != null) {
            val image = onAllNodes(isRoot()).onLast().captureToImage().toAwtImage()
            val output = File(dir, "danmaku-font-manager-error-snackbar.png")
            output.parentFile?.mkdirs()
            assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
        }

        onNode(hasContentDescription(dismissLabel) and hasAnyAncestor(isDialog())).performClick()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        onNodeWithText(readFailedLabel).assertDoesNotExist()
    }
}
