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
import me.paxton.yanamix.domain.settings.AppDisplayLanguageSelection
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.settings.appearance.appearanceStrings
import me.paxton.yanamix.feature.settings.appearance.entrySummary
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.SettingsScrollShadowPadding
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixSelectionRow
import me.paxton.yanamix.ui.foundation.i18n.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.icon.MingCuteIcons
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onNavigateToAppearance: () -> Unit,
    onAppDisplayLanguageSelected: (AppDisplayLanguageSelection) -> Unit = {},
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
) {
    val content = state as? SettingsUiState.Content ?: return
    val displayLanguage = LocalAppDisplayLanguage.current
    var languageDialog by remember { mutableStateOf<LanguageDialogTarget?>(null) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    val appearanceStrings = remember(displayLanguage) {
        appearanceStrings(displayLanguage)
    }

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
                text = "设置",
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
                    title = localizedAppText(simplifiedChinese = "应用语言", english = "App language"),
                    summary = appDisplayLanguageSummary(
                        selection = content.appDisplayLanguageSelection,
                        resolvedLanguage = content.appDisplayLanguage,
                    ),
                    onClick = { languageDialog = LanguageDialogTarget.AppDisplay },
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.AudioLanguage,
                    title = "默认音轨语言",
                    summary = playbackLanguageSummary(content.preferredAudioLanguage),
                    onClick = { languageDialog = LanguageDialogTarget.Audio },
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.SubtitleLanguage,
                    title = "默认字幕语言",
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
                        title = localizedAppText(simplifiedChinese = "播放器", english = "Player"),
                        summary = when (displayLanguage) {
                            AppDisplayLanguage.SimplifiedChinese -> "播放缓冲、画质与 mpv 参数"
                            AppDisplayLanguage.TraditionalChinese -> "播放緩衝、畫質與 mpv 參數"
                            else -> "Playback buffer, video quality, and mpv options"
                        },
                        onClick = onNavigateToPlayerSettings,
                        contentPadding = pad,
                    )
                }
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.Interaction,
                    title = localizedAppText(simplifiedChinese = "交互与界面选项", english = "Interaction & interface"),
                    summary = localizedAppText(
                        simplifiedChinese = "滑动手势、overlay 显示项与长按倍速",
                        english = "Swipe gestures, overlay display, long-press speed",
                    ),
                    onClick = onNavigateToInteraction,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.Danmaku,
                    title = localizedAppText(simplifiedChinese = "弹幕", english = "Danmaku"),
                    summary = localizedAppText(
                        simplifiedChinese = "弹幕源、弹幕过滤与弹幕字体",
                        english = "Sources, danmaku filters, and danmaku fonts",
                    ),
                    onClick = onNavigateToDanmaku,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.Aggregation,
                    title = localizedAppText(simplifiedChinese = "聚合与优选", english = "Aggregation & recommendation"),
                    summary = aggregationSettingsSummary(content),
                    onClick = onNavigateToAggregation,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.MediaLibrary,
                    title = localizedAppText(simplifiedChinese = "媒体库", english = "Media library"),
                    summary = localizedAppText(
                        simplifiedChinese = "媒体图片质量",
                        english = "Media image quality",
                    ),
                    onClick = onNavigateToMediaLibrary,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.Cache,
                    title = "清理缓存",
                    summary = if (content.isClearingCache) "正在清理…"
                    else "当前缓存：${formatSizeBytes(content.cacheSize.totalBytes)}",
                    enabled = !content.isClearingCache,
                    error = content.cacheClearError?.let { error ->
                        "${localizedAppText(simplifiedChinese = "缓存清理失败：", english = "Failed to clear cache: ")}$error"
                    },
                    onClick = { showClearCacheDialog = true },
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.LogViewer,
                    title = "日志查看器",
                    summary = "查看应用日志历史记录",
                    onClick = onNavigateToLogViewer,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.Diagnostics,
                    title = "诊断信息",
                    summary = "查看当前运行状态与假数据来源",
                    onClick = onNavigateToDiagnostics,
                    contentPadding = pad,
                )
            }

            entry { pad ->
                SettingsHomeEntryRow(
                    entry = SettingsHomeEntry.About,
                    title = localizedAppText(simplifiedChinese = "关于", english = "About"),
                    summary = localizedAppText(
                        simplifiedChinese = "版本信息、技术构成与开源许可",
                        english = "Version, technologies, and open source licenses",
                    ),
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
            title = "清理缓存",
            confirmButton = {
                YanamixDialogActions(
                    primaryText = "确认清理",
                    onPrimaryClick = {
                        showClearCacheDialog = false
                        onClearCache()
                    },
                    dismissText = "取消",
                    onDismissClick = { showClearCacheDialog = false },
                )
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(spacingM)) {
                Text("确定要清理所有服务器缓存吗？这将清除本地缓存的媒体库数据和图片缓存（${formatSizeBytes(content.cacheSize.clearable.currentClearActionBytes)}），不会影响服务器上的数据。")
                Text(
                    localizedAppText(
                        simplifiedChinese = "可清除：${formatSizeBytes(content.cacheSize.clearable.totalBytes)}",
                        english = "Clearable: ${formatSizeBytes(content.cacheSize.clearable.totalBytes)}",
                    ),
                )
                Text(
                    localizedAppText(
                        simplifiedChinese = "本次清理：${formatSizeBytes(content.cacheSize.clearable.currentClearActionBytes)}",
                        english = "Cleared by this action: ${formatSizeBytes(content.cacheSize.clearable.currentClearActionBytes)}",
                    ),
                )
                Text(
                    localizedAppText(
                        simplifiedChinese = "用户内容：${formatSizeBytes(content.cacheSize.userContent.totalBytes)}",
                        english = "User content: ${formatSizeBytes(content.cacheSize.userContent.totalBytes)}",
                    ),
                )
                Text(
                    text = localizedAppText(
                        simplifiedChinese = "用户内容不会随清理缓存删除",
                        english = "User content is not deleted when clearing cache",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = localizedAppText(
                        simplifiedChinese = "播放器临时缓存和服务器卡片缓存暂不由此按钮清除",
                        english = "Player temporary cache and server card cache are not cleared by this action yet",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    languageDialog?.let { target ->
        LanguagePreferenceDialog(
            title = when (target) {
                LanguageDialogTarget.AppDisplay -> localizedAppText(simplifiedChinese = "应用语言", english = "App language")
                LanguageDialogTarget.Audio -> "默认音轨语言"
                LanguageDialogTarget.Subtitle -> "默认字幕语言"
            },
            target = target,
            appDisplayLanguageSelection = content.appDisplayLanguageSelection,
            selectedPlaybackCode = when (target) {
                LanguageDialogTarget.AppDisplay -> null
                LanguageDialogTarget.Audio -> content.preferredAudioLanguage
                LanguageDialogTarget.Subtitle -> content.preferredSubtitleLanguage
            },
            onDismiss = { languageDialog = null },
            onAppDisplayLanguageSelected = { selection ->
                onAppDisplayLanguageSelected(selection)
                languageDialog = null
            },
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
    error: String? = null,
    onClick: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(settingsHomeEntryRowTestTag(entry))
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
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun LanguagePreferenceDialog(
    title: String,
    target: LanguageDialogTarget,
    appDisplayLanguageSelection: AppDisplayLanguageSelection,
    selectedPlaybackCode: String?,
    onDismiss: () -> Unit,
    onAppDisplayLanguageSelected: (AppDisplayLanguageSelection) -> Unit,
    onPlaybackSelected: (String?) -> Unit,
) {
    YanamixDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmButton = {
            YanamixDialogActions(
                primaryText = localizedAppText(simplifiedChinese = "关闭", english = "Close"),
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (target == LanguageDialogTarget.AppDisplay) {
                YanamixSelectionRow(
                    title = localizedAppText(simplifiedChinese = "跟随系统语言", english = "System default"),
                    selected = appDisplayLanguageSelection == AppDisplayLanguageSelection.SystemDefault,
                    onClick = { onAppDisplayLanguageSelected(AppDisplayLanguageSelection.SystemDefault) },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
                AppLanguageSettings.commonDisplayLanguageOptions.forEach { option ->
                    YanamixSelectionRow(
                        title = option.label,
                        selected = appDisplayLanguageSelection == AppDisplayLanguageSelection.Explicit(option.language),
                        onClick = {
                            onAppDisplayLanguageSelected(AppDisplayLanguageSelection.Explicit(option.language))
                        },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }
            } else {
                YanamixSelectionRow(
                    title = "跟随系统语言",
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

private fun formatSizeBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${"%.1f".format(bytes / 1024.0)} KB"
    bytes < 1024L * 1024L * 1024L -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
    else -> "${"%.2f".format(bytes / (1024.0 * 1024.0 * 1024.0))} GB"
}

private fun playbackLanguageSummary(value: String?): String =
    value?.let { code ->
        PlaybackLanguageSettings.commonLanguageOptions.firstOrNull { it.code == code }?.label ?: code
    } ?: "跟随系统语言"

@Composable
private fun appDisplayLanguageSummary(
    selection: AppDisplayLanguageSelection,
    resolvedLanguage: AppDisplayLanguage,
): String {
    val resolvedLabel = AppLanguageSettings.commonDisplayLanguageOptions
        .firstOrNull { it.language == resolvedLanguage }?.label ?: resolvedLanguage.tag
    return when (selection) {
        AppDisplayLanguageSelection.SystemDefault -> localizedAppText(
            simplifiedChinese = "跟随系统语言（$resolvedLabel）",
            english = "System default ($resolvedLabel)",
        )
        is AppDisplayLanguageSelection.Explicit -> resolvedLabel
    }
}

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
        localizedAppText(simplifiedChinese = "聚合已开启", english = "Aggregation on")
    } else {
        localizedAppText(simplifiedChinese = "聚合已关闭", english = "Aggregation off")
    }
    val recommendation = if (preferences.automaticServerRecommendationEnabled) {
        localizedAppText(simplifiedChinese = "自动优选已开启", english = "Auto recommendation on")
    } else {
        localizedAppText(simplifiedChinese = "自动优选已关闭", english = "Auto recommendation off")
    }
    return "$enabled · $recommendation"
}

private enum class LanguageDialogTarget {
    AppDisplay,
    Audio,
    Subtitle,
}
