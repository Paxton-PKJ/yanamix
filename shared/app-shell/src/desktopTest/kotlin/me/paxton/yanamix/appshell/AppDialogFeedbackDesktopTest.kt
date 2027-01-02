package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.feature.servermanagement.ServerCardDetailsCache
import me.paxton.yanamix.feature.servermanagement.ServerCardDetailsCacheStore
import me.paxton.yanamix.feature.servermanagement.ServerIconPresentation
import me.paxton.yanamix.feature.servermanagement.ServerManagementStateHolder
import me.paxton.yanamix.feature.servermanagement.ServerManagementUiState
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportResult
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.ui.adaptive.LocalIsTv
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import me.paxton.yanamix.ui.strings.resolveAppString
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class AppDialogFeedbackDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun hasLiveRegion(mode: LiveRegionMode): SemanticsMatcher =
        SemanticsMatcher("liveRegion == $mode") { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == mode
        }

    @Test
    fun diagnosticExportSavedDialogCopySummaryDisplaysAndAnnouncesInsideOpenTvDialog() {
        val rootSnackbarManager = AppSnackbarManager()
        val dialogSnackbarManager = AppSnackbarManager()
        val copyLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.diagnostics_export_copy_summary)
        val copiedToast = resolveAppString(AppDisplayLanguage.English, AppStrings.diagnostics_export_summary_copied)
        val savedPath = "/storage/emulated/0/Documents/Yanamix/diag-tv.zip"
        val savedResult = DiagnosticExportResult.Saved(
            bundlePath = FileRef(savedPath),
            summaryText = "Yanamix diagnostic summary",
            revealedDirectory = false,
            showLocationDialog = true,
        )
        val dialogVisible = mutableStateOf(true)

        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                CompositionLocalProvider(
                    LocalIsTv provides true,
                    LocalAppSnackbarManager provides rootSnackbarManager,
                ) {
                    YanamixTheme(colorScheme = DarkColorScheme) {
                        val scope = rememberCoroutineScope()
                        val controller = DiagnosticExportController(
                            canExport = true,
                            exportInProgress = false,
                            export = {},
                            savedDialogResult = if (dialogVisible.value) savedResult else null,
                            dismissSavedDialog = { dialogVisible.value = false },
                            copySavedSummary = {
                                scope.launch {
                                    dialogSnackbarManager.show(
                                        AppSnackbarMessage(
                                            text = copiedToast,
                                            severity = AppSnackbarSeverity.Success,
                                            dedupeKey = "diagnostic-summary-copied",
                                        ),
                                    )
                                }
                            },
                            savedDialogSnackbarManager = dialogSnackbarManager,
                        )
                        Surface(
                            modifier = Modifier
                                .size(width = 960.dp, height = 540.dp)
                                .testTag("diag-root"),
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                AppSnackbarHost(manager = rootSnackbarManager)
                                DiagnosticExportSavedDialogHost(controller = controller)
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(savedPath).assertIsDisplayed()
        assertTrue(rootSnackbarManager.isPausedForModalDialog)

        // Clicking Copy Summary displays confirmation inside the open dialog without closing it.
        composeRule.onNodeWithText(copyLabel).performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(savedPath).assertIsDisplayed()
        composeRule.onNodeWithText(copiedToast)
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        System.getenv("YANAMIX_CAPTURE_SCREENSHOTS_DIR")?.takeIf { it.isNotBlank() }?.let { dir ->
            val dialogShot = composeRule.onNode(isDialog()).captureToImage().toAwtImage()
            ImageIO.write(dialogShot, "png", File(dir, "diagnostic-export-dialog-snackbar.png"))
        }
    }

    @Test
    fun blockedServerInlineReloginDisplaysReasonInDialogAndEmitsViewFallbackOnDismiss() {
        val application = createTestYanamixApplication()
        val serverId = ServerId("srv-blocked")
        val server = ServerProfile(
            id = serverId,
            name = "Home Emby",
            baseUrl = "https://emby.example.invalid",
            loggedIn = false,
        )
        val inlineLoginServerIdState = mutableStateOf<ServerId?>(serverId)
        val blockedReasonText = "Sync paused for Home Emby: sign in again"
        val inlineLoginBlockedReasonState = mutableStateOf<String?>(blockedReasonText)
        val loggedOutServersState = mutableStateOf(mapOf(serverId to server.name))
        val activeServerState = mutableStateOf<ServerProfile?>(server)
        val dismissedServerIds = mutableListOf<ServerId>()
        val cancelLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.common_cancel)

        try {
            val serverRepo = application.koin.get<ServerRepository>()
            val mediaRepo = application.koin.get<MediaRepository>()
            val categoryPreferenceRepo = application.koin.get<LibraryCategoryPreferenceRepository>()
            val cacheStore = object : ServerCardDetailsCacheStore {
                override suspend fun read(serverId: ServerId, expectedUserId: UserId): ServerCardDetailsCache? = null
                override suspend fun write(cache: ServerCardDetailsCache) = Unit
                override suspend fun delete(serverId: ServerId) = Unit
            }

            composeRule.setContent {
                ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                    YanamixTheme(colorScheme = DarkColorScheme) {
                        val scope = rememberCoroutineScope()
                        val holder = remember {
                            ServerManagementStateHolder(
                                serverRepo = serverRepo,
                                mediaRepo = mediaRepo,
                                categoryPreferenceRepo = categoryPreferenceRepo,
                                cacheStore = cacheStore,
                                scope = scope,
                                readIconPresentation = { ServerIconPresentation.Leading },
                                writeIconPresentation = {},
                                readUsernameVisibleServerIds = { emptySet() },
                                writeUsernameVisibleServerIds = {},
                            )
                        }
                        val nav = remember { AppNavigationState(holderScope = scope) }
                        val strings = appShellStrings()
                        AppInlineReloginDialog(
                            showDialog = true,
                            inlineLoginServerIdState = inlineLoginServerIdState,
                            inlineLoginBlockedReasonState = inlineLoginBlockedReasonState,
                            loggedOutServersState = loggedOutServersState,
                            activeServerState = activeServerState,
                            serverManagementHolder = holder,
                            serverManagementState = ServerManagementUiState.Content(servers = listOf(server)),
                            nav = nav,
                            strings = strings,
                            requestSidebarServersRefresh = {},
                            onBlockedReloginDismissed = { dismissedServerIds += it },
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // Blocked-server reason is shown immediately inside the open relogin dialog.
            composeRule.onNodeWithText(blockedReasonText).assertIsDisplayed()
            assertEquals(emptyList(), dismissedServerIds)

            // Dismissing the relogin dialog notifies onBlockedReloginDismissed so root View snackbar can show.
            composeRule.onNodeWithText(cancelLabel).performClick()
            composeRule.waitForIdle()

            assertNull(inlineLoginServerIdState.value)
            assertNull(inlineLoginBlockedReasonState.value)
            assertEquals(listOf(serverId), dismissedServerIds)
        } finally {
            application.close()
        }
    }
}
