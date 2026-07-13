package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.data.playback.PlaybackLanguageSettings
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.settings.appearance.appearanceStrings
import me.paxton.yanamix.feature.settings.appearance.entrySummary
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onNavigateToAppearance: () -> Unit,
    onPreferredAudioLanguageSelected: (String?) -> Unit,
    onPreferredSubtitleLanguageSelected: (String?) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onNavigateToInteraction: () -> Unit = {},
    onNavigateToDanmaku: () -> Unit = {},
    onClearCache: () -> Unit,
    onToggleAggregationEnabled: (Boolean) -> Unit = {},
) {
    val content = state as? SettingsUiState.Content ?: return
    var languageDialog by remember { mutableStateOf<LanguageDialogTarget?>(null) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    val appearanceStrings = remember(content.appDisplayLanguage) {
        appearanceStrings(content.appDisplayLanguage)
    }

    Column(modifier = Modifier.fillMaxSize()) {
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

        Text(
            text = "当前为假数据",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Spacer(Modifier.height(16.dp))

        // 外观入口：进入外观设置子页面（主题模式 / AMOLED / 色源 / 场景动态主题）。见 ADR-0031 §2.5。
        LanguagePreferenceRow(
            title = appearanceStrings.entryTitle,
            summary = appearanceStrings.entrySummary(
                content.themeMode,
                content.selectedPalette,
                content.amoledBlack,
                content.dynamicColorEnabled,
                content.libraryDynamicThemeEnabled,
                content.detailDynamicThemeEnabled,
            ),
            onClick = onNavigateToAppearance,
        )

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        LanguagePreferenceRow(
            title = "应用语言",
            summary = appDisplayLanguageSummary(content.appDisplayLanguage),
            onClick = { languageDialog = LanguageDialogTarget.AppDisplay },
        )

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        LanguagePreferenceRow(
            title = "默认音轨语言",
            summary = playbackLanguageSummary(content.preferredAudioLanguage),
            onClick = { languageDialog = LanguageDialogTarget.Audio },
        )

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        LanguagePreferenceRow(
            title = "默认字幕语言",
            summary = playbackLanguageSummary(content.preferredSubtitleLanguage),
            onClick = { languageDialog = LanguageDialogTarget.Subtitle },
        )

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        // Clear cache
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !content.isClearingCache) { showClearCacheDialog = true }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "清理缓存", style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = if (content.isClearingCache) "正在清理…"
                    else "当前缓存：${formatSizeBytes(content.cacheSizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                content.cacheClearError?.let { error ->
                    Text(
                        text = "${localizedAppText(simplifiedChinese = "缓存清理失败：", english = "Failed to clear cache: ")}$error",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        // 交互与界面选项入口（子页：滑动手势 / overlay 显示项 / 长按倍速）。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onNavigateToInteraction() }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = localizedAppText(simplifiedChinese = "交互与界面选项", english = "Interaction & interface"),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = localizedAppText(
                        simplifiedChinese = "滑动手势、overlay 显示项与长按倍速",
                        english = "Swipe gestures, overlay display, long-press speed",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        // 弹幕入口：进入弹幕设置子页面（弹幕源 / 弹幕过滤 / 弹幕字体）。见 ADR-0039 v1.1。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onNavigateToDanmaku() }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = localizedAppText(simplifiedChinese = "弹幕", english = "Danmaku"),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = localizedAppText(
                        simplifiedChinese = "弹幕源、弹幕过滤与弹幕字体",
                        english = "Sources, danmaku filters, and danmaku fonts",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        // Diagnostics entry
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onNavigateToDiagnostics() }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "诊断信息", style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = "查看当前运行状态与假数据来源",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        // 聚合模式总开关（ADR-0042）：app 级布尔。ON 时才启用聚合搜索 / 聚合收藏 / 聚合历史顶层项 /
        // 详情页「其他服务器同一部」区块；具体是否有内容还取决于每服务器「参与聚合」标记。
        AggregationToggleRow(
            enabled = content.aggregationEnabled,
            onToggle = onToggleAggregationEnabled,
        )
    }

    if (showClearCacheDialog) {
        AlertDialog(
            onDismissRequest = { showClearCacheDialog = false },
            title = { Text("清理缓存") },
            text = {
                Text("确定要清理所有服务器缓存吗？这将清除本地缓存的媒体库数据和图片缓存（${formatSizeBytes(content.cacheSizeBytes)}），不会影响服务器上的数据。")
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearCacheDialog = false
                    onClearCache()
                }) {
                    Text("确认清理")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCacheDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    languageDialog?.let { target ->
        LanguagePreferenceDialog(
            title = when (target) {
                LanguageDialogTarget.AppDisplay -> "应用语言"
                LanguageDialogTarget.Audio -> "默认音轨语言"
                LanguageDialogTarget.Subtitle -> "默认字幕语言"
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
private fun LanguagePreferenceRow(
    title: String,
    summary: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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

// 聚合模式总开关行（ADR-0042）：标题 + 副标题 + 右侧 Switch。文案走 AppDisplayLanguage 分支（i18n）。
@Composable
private fun AggregationToggleRow(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle(!enabled) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = localizedAppText(simplifiedChinese = "聚合模式", english = "Aggregation mode"),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = localizedAppText(
                    simplifiedChinese = "跨已标记的服务器聚合搜索、收藏、继续观看与详情判同",
                    english = "Aggregate search, favorites, continue watching and detail matching across marked servers",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = enabled, onCheckedChange = onToggle)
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (target == LanguageDialogTarget.AppDisplay) {
                    Text(
                        text = "当前锁定为简体中文",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AppLanguageSettings.commonDisplayLanguageOptions.forEach { option ->
                        LanguageOptionRow(
                            label = option.label,
                            selected = appDisplayLanguage == option.language,
                            enabled = false,
                            onClick = {},
                        )
                    }
                } else {
                    LanguageOptionRow(
                        label = "跟随系统语言",
                        selected = selectedPlaybackCode == null,
                        onClick = { onPlaybackSelected(null) },
                    )
                    PlaybackLanguageSettings.commonLanguageOptions.forEach { option ->
                        LanguageOptionRow(
                            label = option.label,
                            selected = selectedPlaybackCode == option.code,
                            onClick = { onPlaybackSelected(option.code) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        },
    )
}

@Composable
private fun LanguageOptionRow(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = when {
                selected -> MaterialTheme.colorScheme.primary
                enabled -> MaterialTheme.colorScheme.onSurface
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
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

private fun appDisplayLanguageSummary(value: AppDisplayLanguage): String =
    AppLanguageSettings.commonDisplayLanguageOptions.firstOrNull { it.language == value }?.label ?: value.tag

private enum class LanguageDialogTarget {
    AppDisplay,
    Audio,
    Subtitle,
}
