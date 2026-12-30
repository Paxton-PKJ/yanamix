package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.clickable
import me.paxton.yanamix.ui.foundation.i18n.appPluralStringResource
import yanamix.shared.ui.foundation.generated.resources.Res
import yanamix.shared.ui.foundation.generated.resources.danmaku_sources_summary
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
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.text.rememberFontFilePicker
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS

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
        state.loadError?.let { errorMessage ->
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spacingM, vertical = spacingS),
            )
        }

        SettingsSectionHeader(title = localizedAppText(simplifiedChinese = "弹幕源", english = "Danmaku sources"))
        SettingsGroup {
            entry { pad ->
                YanamixSwitchRow(
                    title = localizedAppText(simplifiedChinese = "启用弹幕", english = "Enable danmaku"),
                    summary = localizedAppText(
                        simplifiedChinese = "控制播放器中的弹幕整体显示",
                        english = "Control danmaku visibility in the player",
                    ),
                    checked = state.enabled,
                    onCheckedChange = onToggleEnabled,
                    containerColor = Color.Transparent,
                    contentPadding = pad,
                )
            }
            entry { pad ->
                YanamixSettingsRow(
                    title = localizedAppText(simplifiedChinese = "管理弹幕源", english = "Manage danmaku sources"),
                    summary = sourceSummary(state.sources),
                    onClick = { showSourceManager = true },
                    containerColor = Color.Transparent,
                    contentPadding = pad,
                )
            }
        }

        SettingsSectionHeader(title = localizedAppText(simplifiedChinese = "弹幕过滤", english = "Danmaku filtering"))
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

        SettingsSectionHeader(title = localizedAppText(simplifiedChinese = "弹幕字体", english = "Danmaku font"))
        SettingsGroup {
            entry { pad ->
                YanamixSettingsRow(
                    title = localizedAppText(simplifiedChinese = "字体管理", english = "Font management"),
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
                text = localizedAppText(
                    simplifiedChinese = "弹幕过滤器管理",
                    english = "Danmaku filter management",
                ),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            YanamixIconButton(
                onClick = onAdd,
                contentDescription = localizedAppText(
                    simplifiedChinese = "添加弹幕过滤器",
                    english = "Add danmaku filter",
                ),
                icon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
            )
        }
        Text(
            text = localizedAppText(
                simplifiedChinese = "点击标签启用或停用，点击 × 删除",
                english = "Click a tag to enable or disable it; click × to delete it",
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        if (blocklist.isEmpty()) {
            Text(
                text = localizedAppText(
                    simplifiedChinese = "暂无弹幕过滤器",
                    english = "No danmaku filters yet",
                ),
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
                            localizedAppText(simplifiedChinese = "正则", english = "Regex")
                        } else {
                            localizedAppText(simplifiedChinese = "文本", english = "Text")
                        },
                        checked = entry.enabled,
                        accented = entry.isRegex,
                        onCheckedChange = { onToggle(entry, it) },
                        onDelete = { onDelete(entry) },
                        deleteContentDescription = localizedAppText(
                            simplifiedChinese = "删除过滤器 ${entry.pattern}",
                            english = "Delete filter ${entry.pattern}",
                        ),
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
    val title = localizedAppText(simplifiedChinese = "管理弹幕源", english = "Manage danmaku sources")
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        titleContent = {
            YanamixDialogTitle(
                title = title,
                actionContentDescription = localizedAppText(
                    simplifiedChinese = "添加弹幕源",
                    english = "Add source",
                ),
                onAction = onAdd,
                actionIcon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
            )
        },
        confirmButton = {
            YanamixDialogActions(
                primaryText = localizedAppText(simplifiedChinese = "关闭", english = "Close"),
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        Text(
            text = localizedAppText(
                simplifiedChinese = "使用开关启用或停用弹幕源，点击删除按钮移除自定义源。",
                english = "Use the switch to enable or disable a source; delete buttons remove custom sources.",
            ),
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
        localizedAppText(simplifiedChinese = "内置源", english = "Built-in source")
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
                contentDescription = localizedAppText(
                    simplifiedChinese = if (isBuiltIn) "内置弹幕源不可删除" else "删除弹幕源",
                    english = if (isBuiltIn) "The built-in source cannot be deleted" else "Delete source",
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
    fontError: String?,
    onAdd: () -> Unit,
    onSelect: (String?) -> Unit,
    onDelete: (String) -> Unit,
    onDismissFontError: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = localizedAppText(simplifiedChinese = "字体管理", english = "Font management")
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        titleContent = {
            YanamixDialogTitle(
                title = title,
                actionContentDescription = localizedAppText(
                    simplifiedChinese = "添加字体",
                    english = "Add font",
                ),
                onAction = onAdd,
                actionIcon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
            )
        },
        confirmButton = {
            YanamixDialogActions(
                primaryText = localizedAppText(simplifiedChinese = "关闭", english = "Close"),
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        Text(
            text = localizedAppText(
                simplifiedChinese = "点击字体条目进行选择，点击删除按钮移除已添加的字体。",
                english = "Select a font by clicking its row; delete buttons remove added fonts.",
            ),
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
                    title = localizedAppText(simplifiedChinese = "默认字体", english = "Default font"),
                    subtitle = localizedAppText(
                        simplifiedChinese = "使用应用内置默认字体",
                        english = "Use the built-in default font",
                    ),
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
                        text = fontError,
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
                contentDescription = localizedAppText(simplifiedChinese = "删除字体", english = "Delete font"),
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
    var error by remember { mutableStateOf<String?>(null) }

    YanamixDialog(
        title = localizedAppText(simplifiedChinese = "添加弹幕源", english = "Add danmaku source"),
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = localizedAppText(simplifiedChinese = "添加", english = "Add"),
                onPrimaryClick = {
                    when {
                        name.isBlank() -> error = localizedAppText(
                            simplifiedChinese = "名称不能为空",
                            english = "Name cannot be empty.",
                        )
                        address.isBlank() -> error = localizedAppText(
                            simplifiedChinese = "地址不能为空",
                            english = "Address cannot be empty.",
                        )
                        else -> onConfirm(name.trim(), address.trim())
                    }
                },
                dismissText = localizedAppText(simplifiedChinese = "取消", english = "Cancel"),
                onDismissClick = onDismiss,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = localizedAppText(
                    simplifiedChinese = "添加兼容弹弹play协议的自部署弹幕源（如 danmu_api）。",
                    english = "Add a self-hosted danmaku source compatible with dandanplay API (e.g. danmu_api).",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            YanamixTextField(
                value = name,
                onValueChange = { name = it; error = null },
                label = localizedAppText(simplifiedChinese = "显示名称", english = "Display name"),
                modifier = Modifier.fillMaxWidth(),
                isError = error != null,
                supportingText = error,
            )
            YanamixTextField(
                value = address,
                onValueChange = { address = it; error = null },
                label = localizedAppText(simplifiedChinese = "源地址", english = "Source address"),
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
        trimmed.isEmpty() -> localizedAppText(
            simplifiedChinese = "过滤内容不能为空",
            english = "Filter content cannot be empty.",
        )
        regexInvalid -> localizedAppText(
            simplifiedChinese = "正则表达式无效",
            english = "Invalid regular expression.",
        )
        duplicate -> localizedAppText(
            simplifiedChinese = "该过滤器已存在",
            english = "This filter already exists.",
        )
        else -> null
    }

    YanamixDialog(
        title = localizedAppText(simplifiedChinese = "添加弹幕过滤器", english = "Add danmaku filter"),
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = localizedAppText(simplifiedChinese = "添加", english = "Add"),
                onPrimaryClick = {
                    submitted = true
                    if (trimmed.isNotEmpty() && !regexInvalid && !duplicate) {
                        onConfirm(trimmed, isRegex)
                    }
                },
                dismissText = localizedAppText(simplifiedChinese = "取消", english = "Cancel"),
                onDismissClick = onDismiss,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            YanamixTextField(
                value = pattern,
                onValueChange = { pattern = it; submitted = false },
                label = localizedAppText(simplifiedChinese = "文本或正则表达式", english = "Text or regular expression"),
                modifier = Modifier.fillMaxWidth(),
                isError = error != null,
                supportingText = error,
            )
            YanamixSwitchRow(
                title = localizedAppText(simplifiedChinese = "作为正则表达式", english = "Treat as regex"),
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
    return appPluralStringResource(
        resource = Res.plurals.danmaku_sources_summary,
        quantity = sources.size,
        sources.size,
        enabledCount,
    )
}

@Composable
private fun selectedFontSummary(fonts: List<DanmakuFontEntry>, selectedFontId: String?): String {
    return fonts.firstOrNull { it.id == selectedFontId }?.displayName
        ?: localizedAppText(simplifiedChinese = "默认字体", english = "Default font")
}
