package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Save
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.navigation.LocalAppNavigationEntry
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.feature.settings.launchSettingsWrite
import me.paxton.yanamix.feature.settings.PlayerInteractionSettingsRoute
import me.paxton.yanamix.feature.settings.PlayerSettingsRoute
import me.paxton.yanamix.feature.settings.MpvOptionsEditorScreen
import me.paxton.yanamix.feature.settings.DanmakuSettingsRoute
import me.paxton.yanamix.feature.settings.DanmakuSettingsStateHolder
import kotlinx.coroutines.CoroutineScope
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.PageBackAction
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.app_shell_custom_mpv_title
import me.paxton.yanamix.ui.strings.app_shell_discard_changes_title
import me.paxton.yanamix.ui.strings.app_shell_keep_editing
import me.paxton.yanamix.ui.strings.common_discard
import me.paxton.yanamix.ui.strings.common_save
import me.paxton.yanamix.ui.strings.mpv_options_editor_hint
import org.jetbrains.compose.resources.stringResource
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings

@Composable
internal fun PlayerInteractionSettingsEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
    settingsWriteErrors: SettingsWriteErrors,
    playerInteractionSettingsRepository: PlayerInteractionSettingsRepository,
) {
    PageBackAction(
        backLabel = AppRoute.PlayerInteractionSettings.backLabel(strings) ?: strings.back,
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitlePlayerInteraction(),
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            PlayerInteractionSettingsRoute(
                repository = playerInteractionSettingsRepository,
                writeErrors = settingsWriteErrors,
            )
        }
    }
}

@Composable
internal fun PlayerSettingsEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
    uiFormFactor: UiFormFactor,
    settingsWriteErrors: SettingsWriteErrors,
    playerCacheSettingsRepository: PlayerCacheSettingsRepository,
    playerCacheOptions: PlayerCacheOptions,
    playerEngineSettingsRepository: PlayerEngineSettingsRepository,
) {
    PageBackAction(
        backLabel = AppRoute.PlayerSettings.backLabel(strings) ?: strings.back,
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitlePlayer(),
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            PlayerSettingsRoute(
                // 这些选项由桌面 MediaMP mpv 消费；Android/TV 的 ExoPlayer 不消费它们。
                cacheRepository = playerCacheSettingsRepository
                    .takeIf { uiFormFactor == UiFormFactor.Desktop },
                cacheOptions = playerCacheOptions,
                writeErrors = settingsWriteErrors,
                engineSettingsRepository = playerEngineSettingsRepository
                    .takeIf { uiFormFactor == UiFormFactor.Desktop },
                onMpvOptionsClick = { nav.navigateTo(AppRoute.MpvOptionsSettings) },
            )
        }
    }
}

@Composable
internal fun MpvOptionsSettingsEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
    settingsWriteErrors: SettingsWriteErrors,
    playerEngineSettingsRepository: PlayerEngineSettingsRepository,
    appScope: CoroutineScope,
) {
    var engineState by remember { mutableStateOf(PlayerEngineSettings()) }
    LaunchedEffect(Unit) { engineState = playerEngineSettingsRepository.getSettings() }
    var draft by remember { mutableStateOf("") }
    var baseline by remember { mutableStateOf("") }
    LaunchedEffect(engineState) {
        val text = engineState.mpvOptionsText
        if (baseline.isEmpty() && text.isNotEmpty()) {
            baseline = text
            draft = text
        }
    }
    var showDiscardDialog by remember { mutableStateOf(false) }
    val dirty = draft != baseline
    fun requestBack() {
        if (dirty) showDiscardDialog = true else nav.goBack()
    }
    PageBackAction(
        backLabel = strings.backToSettings,
        onBack = ::requestBack,
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = stringResource(Res.string.app_shell_custom_mpv_title),
        trailingAction = { tint ->
            Button(
                onClick = {
                    // 写入失败时留在本页（草稿仍在）并经 Snackbar 提示，成功才返回。
                    appScope.launchSettingsWrite(settingsWriteErrors, "AppShell", "saveMpvOptions") {
                        playerEngineSettingsRepository.setSettings(engineState.copy(mpvOptionsText = draft))
                        nav.goBack()
                    }
                },
                enabled = dirty,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = Color.Gray,
                    disabledContentColor = Color.DarkGray,
                ),
            ) {
                androidx.compose.material3.Icon(Icons.Filled.Save, contentDescription = stringResource(Res.string.common_save))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(Res.string.common_save))
            }
        },
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            MpvOptionsEditorScreen(
                text = draft,
                onTextChanged = { draft = it },
            )
        }
    }
    if (showDiscardDialog) {
        YanamixDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = stringResource(Res.string.app_shell_discard_changes_title),
            confirmButton = {
                YanamixDialogActions(
                    primaryText = stringResource(Res.string.common_discard),
                    onPrimaryClick = { showDiscardDialog = false; nav.goBack() },
                    dismissText = stringResource(Res.string.app_shell_keep_editing),
                    onDismissClick = { showDiscardDialog = false },
                )
            },
        ) {
            Text(stringResource(Res.string.mpv_options_editor_hint))
        }
    }
}

@Composable
internal fun DanmakuSettingsEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
    settingsWriteErrors: SettingsWriteErrors,
    danmakuSettingsRepository: DanmakuSettingsRepository,
    danmakuFontStore: DanmakuFontStore,
    tokenStore: TokenStore,
) {
    val holder = nav.entryHolder(LocalAppNavigationEntry.current) { scope ->
        DanmakuSettingsStateHolder(
            danmakuSettingsRepository = danmakuSettingsRepository,
            danmakuFontStore = danmakuFontStore,
            tokenStore = tokenStore,
            scope = scope,
            writeErrors = settingsWriteErrors,
        )
    }
    PageBackAction(
        backLabel = AppRoute.DanmakuSettings.backLabel(strings) ?: strings.back,
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitleDanmaku(),
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            DanmakuSettingsRoute(holder = holder)
        }
    }
}
