package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.data.playback.PlaybackLanguageSettings
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.settings.appearance.appearanceStrings
import me.paxton.yanamix.feature.settings.appearance.entrySummary
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.SettingsScrollShadowPadding
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixSelectionRow
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import me.paxton.yanamix.ui.foundation.icon.MingCuteIcons
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onNavigateToAppearance: () -> Unit,
    onPreferredAudioLanguageSelected: (String?) -> Unit,
    onPreferredSubtitleLanguageSelected: (String?) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onNavigateToInteraction: () -> Unit = {},
    onNavigateToDanmaku: () -> Unit = {},
    onNavigateToAggregation: () -> Unit = {},
    onNavigateToMediaLibrary: () -> Unit = {},
    // 桌面 MediaMP 配置入口。Android/TV 的 ExoPlayer 不消费这些选项，传 null 隐藏整行。
    onNavigateToPlayerSettings: (() -> Unit)? = null,
    onNavigateToAbout: () -> Unit = {},
    onNavigateToLogViewer: () -> Unit = {},
    onClearCache: () -> Unit,
    onRetryMeasureCache: () -> Unit = {},
    onDismissCacheMeasureError: () -> Unit = {},
    onDismissCacheClearError: () -> Unit = {},
) {
    val content = state as? SettingsUiState.Content ?: return
    val snackbarManager = LocalAppSnackbarManager.current
    val retryLabel = appStringResource(AppStrings.common_retry)
    val cacheMeasureErrorText = content.cacheMeasureError?.let { error ->
        appStringResource(AppStrings.settings_cache_measure_failed, error)
    }
    val cacheClearErrorText = content.cacheClearError?.let { error ->
        appStringResource(AppStrings.settings_cache_clear_failed, error)
    }
    LaunchedEffect(snackbarManager, cacheMeasureErrorText) {
        if (cacheMeasureErrorText != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = cacheMeasureErrorText,
                    severity = AppSnackbarSeverity.Error,
                    actionLabel = retryLabel,
                    dedupeKey = "settings-cache-measure-error",
                    onAction = onRetryMeasureCache,
                ),
            )
            onDismissCacheMeasureError()
        }
    }
    LaunchedEffect(snackbarManager, cacheClearErrorText) {
        if (cacheClearErrorText != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = cacheClearErrorText,
                    severity = AppSnackbarSeverity.Error,
                    actionLabel = retryLabel,
                    dedupeKey = "settings-cache-clear-error",
                    onAction = onClearCache,
                ),
            )
            onDismissCacheClearError()
        }
    }
    var languageDialog by remember { mutableStateOf<LanguageDialogTarget?>(null) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    val appearanceStrings = appearanceStrings()

    // 宽窗下设置项限宽居中，但标题不跟随居中：标题在 FormContentHost 外（全宽），
    // 内容列在 FormContentHost 内 + formContentWidth()（限宽居中）。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .testTag(SettingsScreenScrollTestTag)
            // 底部预留 softShadow 外溢空间，避免末尾卡片阴影被 verticalScroll 裁切（见 SettingsScrollShadowPadding）。
            .padding(bottom = SettingsScrollShadowPadding),
    ) {
        // 标题行与收藏 / 聚合历史等页保持一致的页面高度（本次需求⑤）：那些页标题包在
        // Column(padding v=12) 内的一行里，由同行 48dp 刷新按钮把内容行撑到 buttonMinHeight，
        // 总高 = 48 + 12*2 = 72dp。设置主页无刷新按钮，故须让 padding 在外、heightIn 在内：
        // Modifier 先声明者为外层，.padding(...).heightIn(...) 表示先加 12dp 外边距、再把内容区
        // 钳到 48dp，总高同样 72dp。若顺序写反（heightIn 在外），heightIn 会连 padding 一起量，
        // 文本 32 + padding 24 = 56 已 ≥ 48 使约束失效，总高退化为 56dp，与收藏页 72dp 不一致。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .heightIn(min = buttonMinHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = appStringResource(AppStrings.settings_title),
                style = MaterialTheme.typography.headlineMedium,
            )
        }

        Spacer(Modifier.height(16.dp))

        // 宽窗下限宽居中容器：仅包裹设置项列，标题在外（全宽）。见 FormContentWidth。
        FormContentHost {
            Column(modifier = Modifier.formContentWidth()) {

        SettingsGroup {
            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.Appearance,
                    title = appearanceStrings.entryTitle,
                    summary = appearanceStrings.entrySummary(
                        content.themeMode,
                        content.selectedPalette,
                        content.amoledBlack,
                        content.dynamicColorEnabled,
                        content.libraryDynamicThemeEnabled,
                        content.detailDynamicThemeEnabled,
                        content.frostedPageBackgroundEnabled,
                    ),
                    onClick = onNavigateToAppearance,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.AppLanguage,
                    title = appStringResource(AppStrings.settings_app_language),
                    summary = appDisplayLanguageSummary(content.appDisplayLanguage),
                    onClick = { languageDialog = LanguageDialogTarget.AppDisplay },
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.AudioLanguage,
                    title = appStringResource(AppStrings.settings_audio_language),
                    summary = playbackLanguageSummary(content.preferredAudioLanguage),
                    onClick = { languageDialog = LanguageDialogTarget.Audio },
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.SubtitleLanguage,
                    title = appStringResource(AppStrings.settings_subtitle_language),
                    summary = playbackLanguageSummary(content.preferredSubtitleLanguage),
                    onClick = { languageDialog = LanguageDialogTarget.Subtitle },
                    contentPadding = pad,
                )
            }

            // 播放器入口仅在当前平台消费这些配置时提供。
            if (onNavigateToPlayerSettings != null) {
                entry { pad ->
                    SettingsHomeEntryRow(
                        entry = SettingsHomeEntry.Player,
                        title = appStringResource(AppStrings.settings_player_title),
                        summary = appStringResource(AppStrings.settings_player_summary),
                        onClick = onNavigateToPlayerSettings,
                        contentPadding = pad,
                    )
                }
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.Interaction,
                    title = appStringResource(AppStrings.settings_interaction_title),
                    summary = appStringResource(AppStrings.settings_interaction_summary),
                    onClick = onNavigateToInteraction,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.Danmaku,
                    title = appStringResource(AppStrings.settings_danmaku_title),
                    summary = appStringResource(AppStrings.settings_danmaku_summary),
                    onClick = onNavigateToDanmaku,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.Aggregation,
                    title = appStringResource(AppStrings.settings_aggregation_title),
                    summary = aggregationSettingsSummary(content),
                    onClick = onNavigateToAggregation,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.MediaLibrary,
                    title = appStringResource(AppStrings.settings_media_library_title),
                    summary = appStringResource(AppStrings.settings_media_library_summary),
                    onClick = onNavigateToMediaLibrary,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(settingsHomeEntryRowTestTag(SettingsHomeEntry.Cache)),
                ) {
                    SettingsHomeEntryRow(
                        entry = SettingsHomeEntry.Cache,
                        title = appStringResource(AppStrings.settings_clear_cache_title),
                        summary = if (content.isClearingCache) appStringResource(AppStrings.settings_clearing_cache)
                        else appStringResource(AppStrings.settings_current_cache, formatSizeBytes(content.cacheSize.totalBytes)),
                        enabled = !content.isClearingCache,
                        onClick = { showClearCacheDialog = true },
                        contentPadding = pad,
                        applyRowTestTag = false,
                    )
                }
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.LogViewer,
                    title = appStringResource(AppStrings.settings_log_viewer_title),
                    summary = appStringResource(AppStrings.settings_log_viewer_summary),
                    onClick = onNavigateToLogViewer,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.Diagnostics,
                    title = appStringResource(AppStrings.settings_diagnostics_title),
                    summary = appStringResource(AppStrings.settings_diagnostics_summary),
                    onClick = onNavigateToDiagnostics,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.About,
                    title = appStringResource(AppStrings.settings_about_title),
                    summary = appStringResource(AppStrings.settings_about_summary),
                    onClick = onNavigateToAbout,
                    contentPadding = pad,
                )
            }
        }

            }  // Column (formContentWidth)
        }  // FormContentHost
    }  // Column (外层滚动列)

    if (showClearCacheDialog) {
        YanamixDialog(
            onDismissRequest = { showClearCacheDialog = false },
            title = appStringResource(AppStrings.settings_clear_cache_title),
            confirmButton = {
                YanamixDialogActions(
                    primaryText = appStringResource(AppStrings.settings_clear_cache_confirm),
                    onPrimaryClick = {
                        showClearCacheDialog = false
                        onClearCache()
                    },
                    dismissText = appStringResource(AppStrings.common_cancel),
                    onDismissClick = { showClearCacheDialog = false },
                )
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(spacingM)) {
                Text(
                    appStringResource(
                        AppStrings.settings_clear_cache_message,
                        formatSizeBytes(content.cacheSize.clearable.currentClearActionBytes),
                    ),
                )
                Text(
                    appStringResource(
                        AppStrings.settings_cache_clearable,
                        formatSizeBytes(content.cacheSize.clearable.totalBytes),
                    ),
                )
                Text(
                    appStringResource(
                        AppStrings.settings_cache_cleared_by_action,
                        formatSizeBytes(content.cacheSize.clearable.currentClearActionBytes),
                    ),
                )
                Text(
                    appStringResource(
                        AppStrings.settings_cache_user_content,
                        formatSizeBytes(content.cacheSize.userContent.totalBytes),
                    ),
                )
                Text(
                    text = appStringResource(AppStrings.settings_cache_user_content_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = appStringResource(AppStrings.settings_cache_excluded_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    languageDialog?.let { target ->
        LanguagePreferenceDialog(
            title = when (target) {
                LanguageDialogTarget.AppDisplay -> appStringResource(AppStrings.settings_app_language)
                LanguageDialogTarget.Audio -> appStringResource(AppStrings.settings_audio_language)
                LanguageDialogTarget.Subtitle -> appStringResource(AppStrings.settings_subtitle_language)
            },
            target = target,
            appDisplayLanguage = content.appDisplayLanguage,
            selectedPlaybackCode = when (target) {
                LanguageDialogTarget.AppDisplay -> null
                LanguageDialogTarget.Audio -> content.preferredAudioLanguage
                LanguageDialogTarget.Subtitle -> content.preferredSubtitleLanguage
            },
            onDismiss = { languageDialog = null },
            onPlaybackSelected = { code ->
                when (target) {
                    LanguageDialogTarget.AppDisplay -> Unit
                    LanguageDialogTarget.Audio -> onPreferredAudioLanguageSelected(code)
                    LanguageDialogTarget.Subtitle -> onPreferredSubtitleLanguageSelected(code)
                }
                languageDialog = null
            },
        )
    }
}

@Composable
private fun SettingsHomeEntryRow(
    entry: SettingsHomeEntry,
    title: String,
    summary: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
    applyRowTestTag: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (applyRowTestTag) Modifier.testTag(settingsHomeEntryRowTestTag(entry)) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = entry.icon,
            contentDescription = null,
            modifier = Modifier
                .size(24.dp)
                .testTag(settingsHomeEntryIconTestTag(entry)),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LanguagePreferenceDialog(
    title: String,
    target: LanguageDialogTarget,
    appDisplayLanguage: AppDisplayLanguage,
    selectedPlaybackCode: String?,
    onDismiss: () -> Unit,
    onPlaybackSelected: (String?) -> Unit,
) {
    YanamixDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmButton = {
            YanamixDialogActions(
                primaryText = appStringResource(AppStrings.common_close),
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (target == LanguageDialogTarget.AppDisplay) {
                Text(
                    text = appStringResource(AppStrings.settings_app_language_locked_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AppLanguageSettings.commonDisplayLanguageOptions.forEach { option ->
                    YanamixSelectionRow(
                        title = option.label,
                        selected = appDisplayLanguage == option.language,
                        enabled = false,
                        onClick = {},
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }
            } else {
                YanamixSelectionRow(
                    title = appStringResource(AppStrings.settings_follow_system_language),
                    selected = selectedPlaybackCode == null,
                    onClick = { onPlaybackSelected(null) },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
                PlaybackLanguageSettings.commonLanguageOptions.forEach { option ->
                    YanamixSelectionRow(
                        title = option.label,
                        selected = selectedPlaybackCode == option.code,
                        onClick = { onPlaybackSelected(option.code) },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }
            }
        }
    }
}

private fun formatSizeBytes(bytes: Long): String =
    LocaleFormatters.formatFileSize(bytes)

@Composable
private fun playbackLanguageSummary(value: String?): String =
    value?.let { code ->
        PlaybackLanguageSettings.commonLanguageOptions.firstOrNull { it.code == code }?.label ?: code
    } ?: appStringResource(AppStrings.settings_follow_system_language)

private fun appDisplayLanguageSummary(value: AppDisplayLanguage): String =
    AppLanguageSettings.commonDisplayLanguageOptions.firstOrNull { it.language == value }?.label ?: value.tag

internal const val SettingsScreenScrollTestTag = "settings-screen-scroll"

internal enum class SettingsHomeEntry {
    Appearance,
    AppLanguage,
    AudioLanguage,
    SubtitleLanguage,
    Cache,
    Player,
    Interaction,
    Danmaku,
    Aggregation,
    MediaLibrary,
    LogViewer,
    Diagnostics,
    About,
}

internal fun settingsHomeEntryRowTestTag(entry: SettingsHomeEntry): String =
    "settings-home-entry-row:${entry.name}"

internal fun settingsHomeEntryIconTestTag(entry: SettingsHomeEntry): String =
    "settings-home-entry-icon:${entry.name}"

internal val SettingsHomeEntry.icon: ImageVector
    get() = when (this) {
        SettingsHomeEntry.Appearance -> Icons.Filled.Palette
        SettingsHomeEntry.AppLanguage -> Icons.Filled.Language
        SettingsHomeEntry.AudioLanguage -> Icons.Filled.MusicNote
        SettingsHomeEntry.SubtitleLanguage -> Icons.Filled.ClosedCaption
        SettingsHomeEntry.Cache -> Icons.Filled.DeleteSweep
        SettingsHomeEntry.Player -> Icons.Filled.SmartDisplay
        SettingsHomeEntry.Interaction -> Icons.Filled.Tune
        SettingsHomeEntry.Danmaku -> MingCuteIcons.DanmakuLine
        SettingsHomeEntry.Aggregation -> Icons.AutoMirrored.Filled.MergeType
        SettingsHomeEntry.MediaLibrary -> Icons.Filled.Image
        SettingsHomeEntry.LogViewer -> MingCuteIcons.FileLine
        SettingsHomeEntry.Diagnostics -> Icons.Filled.BugReport
        SettingsHomeEntry.About -> Icons.Outlined.Info
    }

@Composable
private fun aggregationSettingsSummary(content: SettingsUiState.Content): String {
    val preferences = content.crossServerRecommendationPreferences
    val enabled = if (content.aggregationEnabled) {
        appStringResource(AppStrings.settings_aggregation_on)
    } else {
        appStringResource(AppStrings.settings_aggregation_off)
    }
    val recommendation = if (preferences.automaticServerRecommendationEnabled) {
        appStringResource(AppStrings.settings_auto_recommendation_on)
    } else {
        appStringResource(AppStrings.settings_auto_recommendation_off)
    }
    return "$enabled · $recommendation"
}

private enum class LanguageDialogTarget {
    AppDisplay,
    Audio,
    Subtitle,
}
