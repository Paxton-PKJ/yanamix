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
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository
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
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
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
internal fun PlayerBackendSettingsEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
    uiFormFactor: UiFormFactor,
    settingsWriteErrors: SettingsWriteErrors,
    playerBackendSettingsRepository: PlayerBackendSettingsRepository,
    playerCacheSettingsRepository: PlayerCacheSettingsRepository,
    playerCacheOptions: PlayerCacheOptions,
    playerEngineSettingsRepository: PlayerEngineSettingsRepository,
) {
    PageBackAction(
        backLabel = AppRoute.PlayerBackendSettings.backLabel(strings) ?: strings.back,
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitlePlayerBackend(),
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            PlayerSettingsRoute(
                // 后端分组仅桌面：Android/TV 后端固定，传 null 则整组不渲染。
                backendRepository = playerBackendSettingsRepository
                    .takeIf { uiFormFactor == UiFormFactor.Desktop },
                // 播放缓存分组同理按「有无后端消费它」渲染：当前只有 MediaMP
                // 后端消费这套设置（ADR-0048 v2.0），而 MediaMP 仅装配在桌面；
                // Android/TV 走自构建 mpv 后端、沿用其内置缓存行为，此时渲染
                // 该分组等于给用户一组改了不生效的开关。待 MediaMP 提供全平台
                // mpv 内核、两端统一后端后，此处传非 null 即全端显示。
                cacheRepository = playerCacheSettingsRepository
                    .takeIf { uiFormFactor == UiFormFactor.Desktop },
                cacheOptions = playerCacheOptions,
                writeErrors = settingsWriteErrors,
                engineSettingsRepository = playerEngineSettingsRepository
                    .takeIf { uiFormFactor == UiFormFactor.Desktop },
                showVideoEnhancement = uiFormFactor == UiFormFactor.Desktop,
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
        title = localizedAppText("自定义 mpv 参数", "Custom mpv options"),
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
                androidx.compose.material3.Icon(Icons.Filled.Save, contentDescription = localizedAppText("保存", "Save"))
                Spacer(Modifier.width(6.dp))
                Text(localizedAppText("保存", "Save"))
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
            title = localizedAppText("放弃未保存的修改？", "Discard unsaved changes?"),
            confirmButton = {
                YanamixDialogActions(
                    primaryText = localizedAppText("放弃", "Discard"),
                    onPrimaryClick = { showDiscardDialog = false; nav.goBack() },
                    dismissText = localizedAppText("继续编辑", "Keep editing"),
                    onDismissClick = { showDiscardDialog = false },
                )
            },
        ) {
            Text(localizedAppText(
                "编辑器按纯文本保存，不校验参数格式；参数是否存在、值是否有效以及是否能在当前阶段设置，由播放器 backend 调用 mpv 时决定。",
                "The editor saves plain text without validating it. Whether an option exists, its value is valid, or it can be set at the current stage is decided when the backend calls mpv.",
            ))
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
