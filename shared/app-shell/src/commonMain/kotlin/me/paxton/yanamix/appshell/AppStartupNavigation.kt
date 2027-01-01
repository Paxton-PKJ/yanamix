package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.paxton.yanamix.appshell.diagnostics.LibraryNavigationStartupDiagnostics
import me.paxton.yanamix.appshell.image.prepareAppImageStartup
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.appshell.diagnostics.LibraryStartupProbe
import me.paxton.yanamix.platform.api.storage.SettingsStore
import androidx.compose.runtime.MutableState
import kotlinx.coroutines.CancellationException
import me.paxton.yanamix.appshell.image.AppImageRuntimeOwner
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.component.NavigationWorkObserver

internal class AppStartupNavigation(
    val sideNavigationExpandedPreferenceState: MutableState<Boolean?>,
    val sideNavigationExpandedPreferenceReady: Boolean,
    val navigationWorkObserver: NavigationWorkObserver?,
)

@Composable
internal fun rememberAppStartupNavigation(
    nav: AppNavigationState,
    settingsStore: SettingsStore,
    settingsRepository: SettingsRepository,
    serverRepo: ServerRepository,
    imageRuntimeOwner: AppImageRuntimeOwner,
    diagnosticScenario: DiagnosticPlaybackScenario?,
    startupProbe: LibraryStartupProbe?,
    logger: AppLogger? = null,
): AppStartupNavigation {
    // 原有偏好/服务器读取及最短展示计时与图片 runtime 并行；ready 只是导航的额外条件。
    val sideNavigationExpandedPreferenceState = remember { mutableStateOf<Boolean?>(null) }
    var sideNavigationExpandedPreference by sideNavigationExpandedPreferenceState
    var sideNavigationExpandedPreferenceReady by remember { mutableStateOf(false) }
    var startupServerResult by remember(nav) { mutableStateOf<DomainResult<ServerProfile?>?>(null) }
    var startupNavigationCompleted by remember(nav) { mutableStateOf(false) }
    // Startup reads and the original minimum belong to this navigation lifetime, independently
    // of image-runtime replacement. An unfinished navigation reuses this single prepared result.
    LaunchedEffect(nav) {
        startupServerResult = prepareAppImageStartup(SplashMinDisplayMs) {
            settingsRepository.awaitLoaded()
            sideNavigationExpandedPreference = readSideNavigationExpandedPreference(settingsStore, logger)
            sideNavigationExpandedPreferenceReady = true
            serverRepo.activeServer()
        }
    }
    val navigationWorkObserver = if (startupProbe == null) null else remember(startupProbe) {
        LibraryNavigationStartupDiagnostics(startupProbe)
    }
    LaunchedEffect(nav, startupServerResult, imageRuntimeOwner) {
        if (startupNavigationCompleted) return@LaunchedEffect
        val activeServerResult = startupServerResult ?: return@LaunchedEffect
        imageRuntimeOwner.await()
        when (activeServerResult) {
            is DomainResult.Success -> {
                val server = activeServerResult.value
                if (server == null) {
                    nav.navigateTo(AppRoute.ServerManagement)
                } else {
                    // 只恢复身份，不调用 activateServer 或写入侧栏成员。
                    nav.setActiveServer(server)
                    nav.navigateTo(AppRoute.Library)
                    diagnosticScenario?.let { scenario ->
                        scenario.mark("open_player:server=${server.id.value}", -1, true, null)
                        nav.navigateTo(AppRoute.Player(MediaRef(server.id, MediaId(scenario.mediaId)), startPosition = scenario.start))
                    }
                }
            }
            is DomainResult.Failure -> nav.navigateTo(AppRoute.ServerManagement)
        }
        startupNavigationCompleted = true
    }
    return AppStartupNavigation(
        sideNavigationExpandedPreferenceState,
        sideNavigationExpandedPreferenceReady,
        navigationWorkObserver,
    )
}

internal suspend fun readSideNavigationExpandedPreference(
    settingsStore: SettingsStore,
    logger: AppLogger? = null,
): Boolean? = try {
    settingsStore.readBoolean(SideNavigationExpandedKey)
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (error: Exception) {
    logger?.log(
        level = LogLevel.Warning,
        tag = "AppStartupNavigation",
        message = "Failed to read side navigation expanded preference; falling back to default.",
        cause = error,
    )
    null
}

internal const val SideNavigationExpandedKey = "navigation.sideNavigation.expanded"
// 临时：开屏最短展示 1s，避免本地设置/服务器判定过快导致 Splash 几乎不可见。非协议硬限制，后续可调。
private const val SplashMinDisplayMs = 1_000L
