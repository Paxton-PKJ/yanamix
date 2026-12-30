package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.data.danmaku.RealDanmakuSettingsRepository
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixDialogTitle
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixListItem
import me.paxton.yanamix.ui.foundation.component.YanamixSettingsRow
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.component.YanamixToggleTag
import me.paxton.yanamix.ui.foundation.text.rememberFontFilePicker
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.asString
import me.paxton.yanamix.ui.strings.common_add
import me.paxton.yanamix.ui.strings.common_cancel
import me.paxton.yanamix.ui.strings.common_close
import me.paxton.yanamix.ui.strings.danmaku_add_filter
import me.paxton.yanamix.ui.strings.danmaku_add_font
import me.paxton.yanamix.ui.strings.danmaku_add_source
import me.paxton.yanamix.ui.strings.danmaku_add_source_hint
import me.paxton.yanamix.ui.strings.danmaku_builtin_source
import me.paxton.yanamix.ui.strings.danmaku_builtin_source_cannot_delete
import me.paxton.yanamix.ui.strings.danmaku_default_font
import me.paxton.yanamix.ui.strings.danmaku_default_font_summary
import me.paxton.yanamix.ui.strings.danmaku_delete_font
import me.paxton.yanamix.ui.strings.danmaku_delete_source
import me.paxton.yanamix.ui.strings.danmaku_enable_summary
import me.paxton.yanamix.ui.strings.danmaku_enable_title
import me.paxton.yanamix.ui.strings.danmaku_filter_delete_cd
import me.paxton.yanamix.ui.strings.danmaku_filter_duplicate
import me.paxton.yanamix.ui.strings.danmaku_filter_empty
import me.paxton.yanamix.ui.strings.danmaku_filter_empty_error
import me.paxton.yanamix.ui.strings.danmaku_filter_hint
import me.paxton.yanamix.ui.strings.danmaku_filter_input_label
import me.paxton.yanamix.ui.strings.danmaku_filter_management
import me.paxton.yanamix.ui.strings.danmaku_filter_regex_badge
import me.paxton.yanamix.ui.strings.danmaku_filter_regex_invalid
import me.paxton.yanamix.ui.strings.danmaku_filter_text_badge
import me.paxton.yanamix.ui.strings.danmaku_filter_treat_as_regex
import me.paxton.yanamix.ui.strings.danmaku_filtering_section
import me.paxton.yanamix.ui.strings.danmaku_font_management
import me.paxton.yanamix.ui.strings.danmaku_font_manager_hint
import me.paxton.yanamix.ui.strings.danmaku_font_section
import me.paxton.yanamix.ui.strings.danmaku_manage_sources
import me.paxton.yanamix.ui.strings.danmaku_source_address
import me.paxton.yanamix.ui.strings.danmaku_source_address_empty
import me.paxton.yanamix.ui.strings.danmaku_source_display_name
import me.paxton.yanamix.ui.strings.danmaku_source_manager_hint
import me.paxton.yanamix.ui.strings.danmaku_source_name_empty
import me.paxton.yanamix.ui.strings.danmaku_sources_section
import me.paxton.yanamix.ui.strings.danmaku_sources_summary
import org.jetbrains.compose.resources.stringResource

/**
 * 「弹幕」设置子页（ADR-0039 v1.1）。页面只保留三类低频管理入口：弹幕源、弹幕过滤、弹幕字体。
 * 源和字体的长列表收进居中管理面板；过滤规则按参考图在页面内以标签直接管理。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DanmakuSettingsScreen(
    state: DanmakuSettingsUiState,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleSource: (Int, Boolean) -> Unit,
    onDeleteSource: (Int) -> Unit,
    onAddSource: (name: String, address: String) -> Unit,
    onAddBlocklistEntry: (String, Boolean) -> Unit,
    onRemoveBlocklistEntry: (String) -> Unit,
    onToggleBlocklistEntry: (String, Boolean) -> Unit,
    onImportFont: (fileName: String, bytes: ByteArray) -> Unit,
    onDeleteFont: (String) -> Unit,
    onSelectFont: (String?) -> Unit,
    onDismissFontError: () -> Unit,
) {
    var showSourceManager by remember { mutableStateOf(false) }
    var showFontManager by remember { mutableStateOf(false) }
    var showAddSourceDialog by remember { mutableStateOf(false) }
    var showAddFilterDialog by remember { mutableStateOf(false) }
    val pickFont = rememberFontFilePicker { pick ->
        if (pick != null) onImportFont(pick.fileName, pick.bytes)
    }

    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    FormContentHost {
    Column(
        modifier = Modifier
            .formContentWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        // 页面标题已上移至 PageBackAction 顶栏与返回同行。
        (state.loadErrorText?.asString() ?: state.loadError)?.let { errorMessage ->
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spacingM, vertical = spacingS),
            )
        }

        SettingsSectionHeader(title = stringResource(Res.string.danmaku_sources_section))
        SettingsGroup {
            entry { pad ->
                YanamixSwitchRow(
                    title = stringResource(Res.string.danmaku_enable_title),
                    summary = stringResource(Res.string.danmaku_enable_summary),
                    checked = state.enabled,
                    onCheckedChange = onToggleEnabled,
                    containerColor = Color.Transparent,
                    contentPadding = pad,
                )
            }
            entry { pad ->
                YanamixSettingsRow(
                    title = stringResource(Res.string.danmaku_manage_sources),
                    summary = sourceSummary(state.sources),
                    onClick = { showSourceManager = true },
                    containerColor = Color.Transparent,
                    contentPadding = pad,
                )
            }
        }

        SettingsSectionHeader(title = stringResource(Res.string.danmaku_filtering_section))
        // 弹幕过滤器管理：原生内容模式，不调用 entry{}，内容自管布局与间距，
        // SettingsGroup 只提供统一的 surface 外观与外边距对齐。
        SettingsGroup {
            DanmakuFilterManager(
                blocklist = state.blocklist,
                onAdd = { showAddFilterDialog = true },
                onToggle = { entry, enabled -> onToggleBlocklistEntry(entry.pattern, enabled) },
                onDelete = { entry -> onRemoveBlocklistEntry(entry.pattern) },
                modifier = Modifier.padding(16.dp),
            )
        }

        SettingsSectionHeader(title = stringResource(Res.string.danmaku_font_section))
        SettingsGroup {
            entry { pad ->
                YanamixSettingsRow(
                    title = stringResource(Res.string.danmaku_font_management),
                    summary = selectedFontSummary(state.fonts, state.fontId),
                    onClick = { showFontManager = true },
                    containerColor = Color.Transparent,
                    contentPadding = pad,
                )
            }
        }
    }
    }

    if (showSourceManager) {
        DanmakuSourceManagerPanel(
            sources = state.sources,
            onAdd = { showAddSourceDialog = true },
            onToggle = onToggleSource,
            onDelete = onDeleteSource,
            onDismiss = { showSourceManager = false },
        )
    }

    if (showFontManager) {
        DanmakuFontManagerPanel(
            fonts = state.fonts,
            selectedFontId = state.fontId,
            fontError = state.fontError,
            onAdd = pickFont,
            onSelect = onSelectFont,
            onDelete = onDeleteFont,
            onDismissFontError = onDismissFontError,
            onDismiss = { showFontManager = false },
        )
    }

    if (showAddSourceDialog) {
        AddDanmakuSourceDialog(
            onDismiss = { showAddSourceDialog = false },
            onConfirm = { name, address ->
                onAddSource(name, address)
                showAddSourceDialog = false
            },
        )
    }

    if (showAddFilterDialog) {
        AddFilterDialog(
            existingPatterns = state.blocklist.mapTo(mutableSetOf()) { it.pattern },
            onDismiss = { showAddFilterDialog = false },
            onConfirm = { pattern, isRegex ->
                onAddBlocklistEntry(pattern, isRegex)
                showAddFilterDialog = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DanmakuFilterManager(
    blocklist: List<BlocklistEntry>,
    onAdd: () -> Unit,
    onToggle: (BlocklistEntry, Boolean) -> Unit,
    onDelete: (BlocklistEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.danmaku_filter_management),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            YanamixIconButton(
                onClick = onAdd,
                contentDescription = stringResource(Res.string.danmaku_add_filter),
                icon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
            )
        }
        Text(
            text = stringResource(Res.string.danmaku_filter_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        if (blocklist.isEmpty()) {
            Text(
                text = stringResource(Res.string.danmaku_filter_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                blocklist.forEach { entry ->
                    YanamixToggleTag(
                        text = entry.pattern,
                        badge = if (entry.isRegex) {
                            stringResource(Res.string.danmaku_filter_regex_badge)
                        } else {
                            stringResource(Res.string.danmaku_filter_text_badge)
                        },
                        checked = entry.enabled,
                        accented = entry.isRegex,
                        onCheckedChange = { onToggle(entry, it) },
                        onDelete = { onDelete(entry) },
                        deleteContentDescription = stringResource(Res.string.danmaku_filter_delete_cd, entry.pattern),
                    )
                }
            }
        }
    }
}

@Composable
private fun DanmakuSourceManagerPanel(
    sources: List<DanmakuSourceEntry>,
    onAdd: () -> Unit,
    onToggle: (Int, Boolean) -> Unit,
    onDelete: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val title = stringResource(Res.string.danmaku_manage_sources)
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        titleContent = {
            YanamixDialogTitle(
                title = title,
                actionContentDescription = stringResource(Res.string.danmaku_add_source),
                onAction = onAdd,
                actionIcon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
            )
        },
        confirmButton = {
            YanamixDialogActions(
                primaryText = stringResource(Res.string.common_close),
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        Text(
            text = stringResource(Res.string.danmaku_source_manager_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(sources) { index, source ->
                DanmakuSourceRow(
                    source = source,
                    isBuiltIn = source.providerId == RealDanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID,
                    onToggle = { onToggle(index, it) },
                    onDelete = { onDelete(index) },
                )
            }
        }
    }
}

@Composable
private fun DanmakuSourceRow(
    source: DanmakuSourceEntry,
    isBuiltIn: Boolean,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val subtitle = source.address ?: if (isBuiltIn) {
        stringResource(Res.string.danmaku_builtin_source)
    } else {
        source.providerId
    }
    YanamixListItem(
        title = source.name,
        subtitle = subtitle,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        trailingContent = {
            Switch(checked = source.enabled, onCheckedChange = onToggle)
            Spacer(modifier = Modifier.width(8.dp))
            YanamixIconButton(
                onClick = onDelete,
                enabled = !isBuiltIn,
                contentDescription = stringResource(
                    if (isBuiltIn) Res.string.danmaku_builtin_source_cannot_delete else Res.string.danmaku_delete_source,
                ),
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                            alpha = if (isBuiltIn) 0.38f else 1f,
                        ),
                    )
                },
            )
        },
    )
}

@Composable
private fun DanmakuFontManagerPanel(
    fonts: List<DanmakuFontEntry>,
    selectedFontId: String?,
    fontError: UiText?,
    onAdd: () -> Unit,
    onSelect: (String?) -> Unit,
    onDelete: (String) -> Unit,
    onDismissFontError: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = stringResource(Res.string.danmaku_font_management)
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        titleContent = {
            YanamixDialogTitle(
                title = title,
                actionContentDescription = stringResource(Res.string.danmaku_add_font),
                onAction = onAdd,
                actionIcon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
            )
        },
        confirmButton = {
            YanamixDialogActions(
                primaryText = stringResource(Res.string.common_close),
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        Text(
            text = stringResource(Res.string.danmaku_font_manager_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                FontOptionRow(
                    title = stringResource(Res.string.danmaku_default_font),
                    subtitle = stringResource(Res.string.danmaku_default_font_summary),
                    selected = selectedFontId == null,
                    onClick = { onSelect(null) },
                )
            }
            items(fonts) { font ->
                FontOptionRow(
                    title = font.displayName,
                    subtitle = font.fileName,
                    selected = font.id == selectedFontId,
                    onClick = { onSelect(font.id) },
                    onDelete = { onDelete(font.id) },
                )
            }
            if (fontError != null) {
                item {
                    Text(
                        text = fontError.asString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onDismissFontError() }
                            .padding(8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FontOptionRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    val trailing: (@Composable () -> Unit)? = onDelete?.let { delete ->
        @Composable {
            YanamixIconButton(
                onClick = delete,
                contentDescription = stringResource(Res.string.danmaku_delete_font),
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
        }
    }
    YanamixListItem(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        leadingContent = { RadioButton(selected = selected, onClick = null) },
        trailingContent = trailing,
    )
}

@Composable
private fun AddDanmakuSourceDialog(
    onDismiss: () -> Unit,
    onConfirm: (name: String, address: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<UiText?>(null) }

    YanamixDialog(
        title = stringResource(Res.string.danmaku_add_source),
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = stringResource(Res.string.common_add),
                onPrimaryClick = {
                    when {
                        name.isBlank() -> error = UiText.Resource(Res.string.danmaku_source_name_empty)
                        address.isBlank() -> error = UiText.Resource(Res.string.danmaku_source_address_empty)
                        else -> onConfirm(name.trim(), address.trim())
                    }
                },
                dismissText = stringResource(Res.string.common_cancel),
                onDismissClick = onDismiss,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(Res.string.danmaku_add_source_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            YanamixTextField(
                value = name,
                onValueChange = { name = it; error = null },
                label = stringResource(Res.string.danmaku_source_display_name),
                modifier = Modifier.fillMaxWidth(),
                isError = error != null,
                supportingText = error?.asString(),
            )
            YanamixTextField(
                value = address,
                onValueChange = { address = it; error = null },
                label = stringResource(Res.string.danmaku_source_address),
                modifier = Modifier.fillMaxWidth(),
                placeholder = "https://example.com/your-token",
            )
        }
    }
}

@Composable
private fun AddFilterDialog(
    existingPatterns: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (pattern: String, isRegex: Boolean) -> Unit,
) {
    var pattern by remember { mutableStateOf("") }
    var isRegex by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    val trimmed = pattern.trim()
    val regexInvalid = isRegex && trimmed.isNotEmpty() && runCatching { Regex(trimmed) }.isFailure
    val duplicate = trimmed in existingPatterns
    val error = when {
        !submitted -> null
        trimmed.isEmpty() -> stringResource(Res.string.danmaku_filter_empty_error)
        regexInvalid -> stringResource(Res.string.danmaku_filter_regex_invalid)
        duplicate -> stringResource(Res.string.danmaku_filter_duplicate)
        else -> null
    }

    YanamixDialog(
        title = stringResource(Res.string.danmaku_add_filter),
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = stringResource(Res.string.common_add),
                onPrimaryClick = {
                    submitted = true
                    if (trimmed.isNotEmpty() && !regexInvalid && !duplicate) {
                        onConfirm(trimmed, isRegex)
                    }
                },
                dismissText = stringResource(Res.string.common_cancel),
                onDismissClick = onDismiss,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            YanamixTextField(
                value = pattern,
                onValueChange = { pattern = it; submitted = false },
                label = stringResource(Res.string.danmaku_filter_input_label),
                modifier = Modifier.fillMaxWidth(),
                isError = error != null,
                supportingText = error,
            )
            YanamixSwitchRow(
                title = stringResource(Res.string.danmaku_filter_treat_as_regex),
                checked = isRegex,
                onCheckedChange = { isRegex = it; submitted = false },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        }
    }
}

@Composable
private fun sourceSummary(sources: List<DanmakuSourceEntry>): String {
    val enabledCount = sources.count { it.enabled }
    return stringResource(Res.string.danmaku_sources_summary, sources.size, enabledCount)
}

@Composable
private fun selectedFontSummary(fonts: List<DanmakuFontEntry>, selectedFontId: String?): String {
    return fonts.firstOrNull { it.id == selectedFontId }?.displayName
        ?: stringResource(Res.string.danmaku_default_font)
}
