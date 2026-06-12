package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onToggleTheme: () -> Unit,
    onPreferredAudioLanguageSelected: (String?) -> Unit,
    onPreferredSubtitleLanguageSelected: (String?) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
) {
    val content = state as? SettingsUiState.Content ?: return
    var languageDialog by remember { mutableStateOf<LanguageDialogTarget?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = "设置",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )

        Text(
            text = "当前为假数据",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Spacer(Modifier.height(16.dp))

        // Theme toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "深色主题", style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = "当前仅支持深色主题",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = content.isDarkTheme,
                onCheckedChange = { onToggleTheme() },
            )
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        LanguagePreferenceRow(
            title = "默认音轨语言",
            value = content.preferredAudioLanguage,
            onClick = { languageDialog = LanguageDialogTarget.Audio },
        )

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        LanguagePreferenceRow(
            title = "默认字幕语言",
            value = content.preferredSubtitleLanguage,
            onClick = { languageDialog = LanguageDialogTarget.Subtitle },
        )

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
    }

    languageDialog?.let { target ->
        LanguagePreferenceDialog(
            title = when (target) {
                LanguageDialogTarget.Audio -> "默认音轨语言"
                LanguageDialogTarget.Subtitle -> "默认字幕语言"
            },
            selectedCode = when (target) {
                LanguageDialogTarget.Audio -> content.preferredAudioLanguage
                LanguageDialogTarget.Subtitle -> content.preferredSubtitleLanguage
            },
            onDismiss = { languageDialog = null },
            onSelected = { code ->
                when (target) {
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
    value: String?,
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
                text = languageSummary(value),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LanguagePreferenceDialog(
    title: String,
    selectedCode: String?,
    onDismiss: () -> Unit,
    onSelected: (String?) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LanguageOptionRow(
                    label = "跟随系统语言",
                    selected = selectedCode == null,
                    onClick = { onSelected(null) },
                )
                PlaybackLanguageSettings.commonLanguageOptions.forEach { option ->
                    LanguageOptionRow(
                        label = option.label,
                        selected = selectedCode == option.code,
                        onClick = { onSelected(option.code) },
                    )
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
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun languageSummary(value: String?): String =
    value?.let { code ->
        PlaybackLanguageSettings.commonLanguageOptions.firstOrNull { it.code == code }?.label ?: code
    } ?: "跟随系统语言"

private enum class LanguageDialogTarget {
    Audio,
    Subtitle,
}
