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
import androidx.compose.runtime.LaunchedEffect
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
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.LocalUiFormFactor
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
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
import me.paxton.yanamix.ui.foundation.text.FontPickResult
import me.paxton.yanamix.ui.foundation.text.rememberFontFilePicker
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.appPluralStringResource
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.asString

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
    onDismissLoadError: () -> Unit = {},
    onFontPickResult: (FontPickResult) -> Unit = { result ->
        if (result is FontPickResult.Picked) {
            onImportFont(result.pick.fileName, result.pick.bytes)
        }
    },
    onReload: () -> Unit = {},
) {
    val snackbarManager = LocalAppSnackbarManager.current
    val loadErrorMessage = state.loadErrorText?.asString() ?: state.loadError
    val reloadLabel = appStringResource(AppStrings.danmaku_reload)
    LaunchedEffect(snackbarManager, loadErrorMessage) {
        if (loadErrorMessage != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = loadErrorMessage,
                    severity = AppSnackbarSeverity.Error,
                    actionLabel = reloadLabel,
                    dedupeKey = "danmaku-settings-load-error",
                    onAction = onReload,
                ),
            )
            onDismissLoadError()
        }
    }
    var showSourceManager by remember { mutableStateOf(false) }
    var showFontManager by remember { mutableStateOf(false) }
    var showAddSourceDialog by remember { mutableStateOf(false) }
    var showAddFilterDialog by remember { mutableStateOf(false) }
    val pickFont = rememberFontFilePicker(onFontPickResult)

    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    FormContentHost {
    Column(
        modifier = Modifier
            .formContentWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        // 页面标题已上移至 PageBackAction 顶栏与返回同行。
        SettingsSectionHeader(title = appStringResource(AppStrings.danmaku_sources_section))
        SettingsGroup {
            entry { pad ->
                YanamixSwitchRow(
                    title = appStringResource(AppStrings.danmaku_enable_title),
                    summary = appStringResource(AppStrings.danmaku_enable_summary),
                    checked = state.enabled,
                    onCheckedChange = onToggleEnabled,
                    containerColor = Color.Transparent,
                    contentPadding = pad,
                )
            }
            entry { pad ->
                YanamixSettingsRow(
                    title = appStringResource(AppStrings.danmaku_manage_sources),
                    summary = sourceSummary(state.sources),
                    onClick = { showSourceManager = true },
                    containerColor = Color.Transparent,
                    contentPadding = pad,
                )
            }
        }

        SettingsSectionHeader(title = appStringResource(AppStrings.danmaku_filtering_section))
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

        SettingsSectionHeader(title = appStringResource(AppStrings.danmaku_font_section))
        SettingsGroup {
            entry { pad ->
                YanamixSettingsRow(
                    title = appStringResource(AppStrings.danmaku_font_management),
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

    val isTv = LocalUiFormFactor.current == UiFormFactor.Tv
    if (showFontManager) {
        DanmakuFontManagerPanel(
            fonts = state.fonts,
            selectedFontId = state.fontId,
            fontError = state.fontError,
            onAdd = if (isTv) null else pickFont,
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
                text = appStringResource(AppStrings.danmaku_filter_management),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            YanamixIconButton(
                onClick = onAdd,
                contentDescription = appStringResource(AppStrings.danmaku_add_filter),
                icon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
            )
        }
        Text(
            text = appStringResource(AppStrings.danmaku_filter_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        if (blocklist.isEmpty()) {
            Text(
                text = appStringResource(AppStrings.danmaku_filter_empty),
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
                            appStringResource(AppStrings.danmaku_filter_regex_badge)
                        } else {
                            appStringResource(AppStrings.danmaku_filter_text_badge)
                        },
                        checked = entry.enabled,
                        accented = entry.isRegex,
                        onCheckedChange = { onToggle(entry, it) },
                        onDelete = { onDelete(entry) },
                        deleteContentDescription = appStringResource(AppStrings.danmaku_filter_delete_cd, entry.pattern),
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
    val title = appStringResource(AppStrings.danmaku_manage_sources)
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        titleContent = {
            YanamixDialogTitle(
                title = title,
                actionContentDescription = appStringResource(AppStrings.danmaku_add_source),
                onAction = onAdd,
                actionIcon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
            )
        },
        confirmButton = {
            YanamixDialogActions(
                primaryText = appStringResource(AppStrings.common_close),
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        Text(
            text = appStringResource(AppStrings.danmaku_source_manager_hint),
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
                    isBuiltIn = source.providerId == DanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID,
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
        appStringResource(AppStrings.danmaku_builtin_source)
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
                contentDescription = appStringResource(
                    if (isBuiltIn) AppStrings.danmaku_builtin_source_cannot_delete else AppStrings.danmaku_delete_source,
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
    onAdd: (() -> Unit)?,
    onSelect: (String?) -> Unit,
    onDelete: (String) -> Unit,
    onDismissFontError: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = appStringResource(AppStrings.danmaku_font_management)
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        titleContent = {
            YanamixDialogTitle(
                title = title,
                actionContentDescription = appStringResource(AppStrings.danmaku_add_font),
                onAction = onAdd,
                actionIcon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
            )
        },
        confirmButton = {
            YanamixDialogActions(
                primaryText = appStringResource(AppStrings.common_close),
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        val snackbarManager = LocalAppSnackbarManager.current
        val fontErrorMessage = fontError?.asString()
        LaunchedEffect(snackbarManager, fontErrorMessage) {
            if (fontErrorMessage != null && snackbarManager != null) {
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = fontErrorMessage,
                        severity = AppSnackbarSeverity.Error,
                        dedupeKey = "danmaku-font-error",
                    ),
                )
                onDismissFontError()
            }
        }
        Text(
            text = appStringResource(AppStrings.danmaku_font_manager_hint),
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
                    title = appStringResource(AppStrings.danmaku_default_font),
                    subtitle = appStringResource(AppStrings.danmaku_default_font_summary),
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
                contentDescription = appStringResource(AppStrings.danmaku_delete_font),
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
    var nameError by remember { mutableStateOf<UiText?>(null) }
    var addressError by remember { mutableStateOf<UiText?>(null) }

    YanamixDialog(
        title = appStringResource(AppStrings.danmaku_add_source),
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = appStringResource(AppStrings.common_add),
                onPrimaryClick = {
                    val nextNameError = if (name.isBlank()) {
                        UiText.Resource(AppStrings.danmaku_source_name_empty)
                    } else {
                        null
                    }
                    val nextAddressError = if (address.isBlank()) {
                        UiText.Resource(AppStrings.danmaku_source_address_empty)
                    } else {
                        null
                    }
                    nameError = nextNameError
                    addressError = nextAddressError
                    if (nextNameError == null && nextAddressError == null) {
                        onConfirm(name.trim(), address.trim())
                    }
                },
                dismissText = appStringResource(AppStrings.common_cancel),
                onDismissClick = onDismiss,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = appStringResource(AppStrings.danmaku_add_source_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            YanamixTextField(
                value = name,
                onValueChange = {
                    name = it
                    nameError = null
                },
                label = appStringResource(AppStrings.danmaku_source_display_name),
                modifier = Modifier.fillMaxWidth(),
                isError = nameError != null,
                supportingText = nameError?.asString(),
            )
            YanamixTextField(
                value = address,
                onValueChange = {
                    address = it
                    addressError = null
                },
                label = appStringResource(AppStrings.danmaku_source_address),
                modifier = Modifier.fillMaxWidth(),
                placeholder = "https://example.com/your-token",
                isError = addressError != null,
                supportingText = addressError?.asString(),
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
        trimmed.isEmpty() -> appStringResource(AppStrings.danmaku_filter_empty_error)
        regexInvalid -> appStringResource(AppStrings.danmaku_filter_regex_invalid)
        duplicate -> appStringResource(AppStrings.danmaku_filter_duplicate)
        else -> null
    }

    YanamixDialog(
        title = appStringResource(AppStrings.danmaku_add_filter),
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = appStringResource(AppStrings.common_add),
                onPrimaryClick = {
                    submitted = true
                    if (trimmed.isNotEmpty() && !regexInvalid && !duplicate) {
                        onConfirm(trimmed, isRegex)
                    }
                },
                dismissText = appStringResource(AppStrings.common_cancel),
                onDismissClick = onDismiss,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            YanamixTextField(
                value = pattern,
                onValueChange = { pattern = it; submitted = false },
                label = appStringResource(AppStrings.danmaku_filter_input_label),
                modifier = Modifier.fillMaxWidth(),
                isError = error != null,
                supportingText = error,
            )
            YanamixSwitchRow(
                title = appStringResource(AppStrings.danmaku_filter_treat_as_regex),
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
    return appPluralStringResource(AppPlurals.danmaku_sources_summary, sources.size, sources.size, enabledCount)
}

@Composable
private fun selectedFontSummary(fonts: List<DanmakuFontEntry>, selectedFontId: String?): String {
    return fonts.firstOrNull { it.id == selectedFontId }?.displayName
        ?: appStringResource(AppStrings.danmaku_default_font)
}
