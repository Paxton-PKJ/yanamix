package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.data.danmaku.RealDanmakuSettingsRepository
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixListItem
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.text.rememberFontFilePicker

/**
 * 「弹幕」设置子页（ADR-0039）。从主设置页内联段落抽出为独立路由子页，与外观 / 交互子页同构。
 * 三个小节（弹幕源 / 屏蔽关键词 / 字体）以共享的 [SectionHeader] 分隔，整页可滚动。
 * 行为与拆分前完全等价，仅重排布局。
 */
@Composable
fun DanmakuSettingsScreen(
    state: DanmakuSettingsUiState,
    onToggleSource: (String, Boolean) -> Unit,
    onDeleteSource: (String) -> Unit,
    onAddSource: (name: String, address: String) -> Unit,
    onAddBlocklistEntry: (String, Boolean) -> Unit,
    onRemoveBlocklistEntry: (String) -> Unit,
    onToggleBlocklistEntry: (String, Boolean) -> Unit,
    onImportFont: (fileName: String, bytes: ByteArray) -> Unit,
    onDeleteFont: (String) -> Unit,
    onSelectFont: (String?) -> Unit,
    onToggleBold: (Boolean) -> Unit,
    onDismissFontError: () -> Unit,
) {
    var showAddSourceDialog by remember { mutableStateOf(false) }
    var showAddBlocklistDialog by remember { mutableStateOf(false) }
    // 字体文件选择器：用户选中文件后回调携带文件名+字节，交给 holder 导入编排（ADR-0035）。
    val pickFont = rememberFontFilePicker { pick ->
        if (pick != null) onImportFont(pick.fileName, pick.bytes)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        // 标题与返回按钮之间的间隙缩小一半（本次需求④）：标题竖直内边距 12dp 减半为 6dp。
        // 仅改子页自身标题内边距，不动共享的 pageBackAvoidanceTop（其影响所有 PageBackAction 页面）。
        Text(
            text = localizedAppText(simplifiedChinese = "弹幕", english = "Danmaku"),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        // —— 弹幕源 ——
        SectionHeader(
            title = localizedAppText(simplifiedChinese = "弹幕源", english = "Sources"),
        )
        state.sources.forEach { source ->
            DanmakuSourceRow(
                source = source,
                isBuiltIn = source.providerId == RealDanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID,
                onToggle = { onToggleSource(source.providerId, it) },
                onDelete = { onDeleteSource(source.providerId) },
            )
        }
        YanamixButton(
            text = localizedAppText(simplifiedChinese = "添加弹幕源", english = "Add source"),
            onClick = { showAddSourceDialog = true },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        // —— 屏蔽关键词 ——
        SectionHeader(
            title = localizedAppText(simplifiedChinese = "屏蔽关键词", english = "Blocked keywords"),
        )
        state.blocklist.forEach { entry ->
            BlocklistRow(
                entry = entry,
                onToggle = { onToggleBlocklistEntry(entry.pattern, it) },
                onRemove = { onRemoveBlocklistEntry(entry.pattern) },
            )
        }
        if (state.blocklist.isEmpty()) {
            Text(
                text = localizedAppText(
                    simplifiedChinese = "暂无屏蔽关键词",
                    english = "No blocked keywords.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        YanamixButton(
            text = localizedAppText(simplifiedChinese = "添加屏蔽关键词", english = "Add keyword"),
            onClick = { showAddBlocklistDialog = true },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        // —— 字体（导入 / 切换 / 粗体）—— ADR-0035
        SectionHeader(
            title = localizedAppText(simplifiedChinese = "字体", english = "Font"),
        )
        FontSelectorRow(
            fonts = state.fonts,
            selectedFontId = state.fontId,
            onSelect = onSelectFont,
        )
        if (state.fonts.isEmpty()) {
            Text(
                text = localizedAppText(
                    simplifiedChinese = "暂无导入字体，使用默认字体",
                    english = "No imported fonts; using the default font.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        } else {
            state.fonts.forEach { font ->
                ImportedFontRow(
                    font = font,
                    isSelected = font.id == state.fontId,
                    onDelete = { onDeleteFont(font.id) },
                )
            }
        }
        if (state.fontError != null) {
            Text(
                text = state.fontError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clickable { onDismissFontError() },
            )
        }
        YanamixButton(
            text = localizedAppText(simplifiedChinese = "导入字体", english = "Import font"),
            onClick = pickFont,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        YanamixSwitchRow(
            title = localizedAppText(simplifiedChinese = "粗体", english = "Bold"),
            checked = state.bold,
            onCheckedChange = onToggleBold,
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

    if (showAddBlocklistDialog) {
        AddBlocklistDialog(
            onDismiss = { showAddBlocklistDialog = false },
            onConfirm = { pattern, isRegex ->
                onAddBlocklistEntry(pattern, isRegex)
                showAddBlocklistDialog = false
            },
        )
    }
}

@Composable
private fun DanmakuSourceRow(
    source: DanmakuSourceEntry,
    isBuiltIn: Boolean,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = source.name, style = MaterialTheme.typography.bodyLarge)
            val subtitle = source.address ?: if (isBuiltIn) {
                localizedAppText(simplifiedChinese = "内置源", english = "Built-in source")
            } else {
                source.providerId
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = source.enabled, onCheckedChange = onToggle)
        if (!isBuiltIn) {
            Spacer(modifier = Modifier.width(8.dp))
            YanamixIconButton(
                onClick = onDelete,
                contentDescription = localizedAppText(simplifiedChinese = "删除弹幕源", english = "Delete source"),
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
}

@Composable
private fun BlocklistRow(
    entry: BlocklistEntry,
    onToggle: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    YanamixListItem(
        title = entry.pattern,
        subtitle = if (entry.isRegex) {
            localizedAppText(simplifiedChinese = "正则表达式", english = "Regex")
        } else {
            localizedAppText(simplifiedChinese = "关键词", english = "Keyword")
        },
        onClick = null,
        trailingContent = {
            Switch(checked = entry.enabled, onCheckedChange = onToggle)
            Spacer(modifier = Modifier.width(8.dp))
            YanamixIconButton(
                onClick = onRemove,
                contentDescription = localizedAppText(simplifiedChinese = "删除屏蔽词", english = "Remove keyword"),
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
        },
    )
}

@Composable
private fun FontSelectorRow(
    fonts: List<DanmakuFontEntry>,
    selectedFontId: String?,
    onSelect: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedName = fonts.firstOrNull { it.id == selectedFontId }?.displayName
        ?: localizedAppText(simplifiedChinese = "默认", english = "Default")
    // Box 包裹行 + DropdownMenu，使菜单锚点对齐到整行（与播放器 overlay 面板的字体选择交互一致，ADR-0035）。
    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = true }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = localizedAppText(simplifiedChinese = "字体", english = "Font"),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = selectedName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(localizedAppText(simplifiedChinese = "默认", english = "Default")) },
                onClick = { onSelect(null); expanded = false },
            )
            fonts.forEach { font ->
                DropdownMenuItem(
                    text = { Text(font.displayName) },
                    onClick = { onSelect(font.id); expanded = false },
                )
            }
        }
    }
}

@Composable
private fun ImportedFontRow(
    font: DanmakuFontEntry,
    isSelected: Boolean,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = font.displayName, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = if (isSelected) {
                    localizedAppText(simplifiedChinese = "当前选中", english = "Selected")
                } else {
                    font.fileName
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        YanamixIconButton(
            onClick = onDelete,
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
                isError = error != null,
                supportingText = error,
            )
            YanamixTextField(
                value = address,
                onValueChange = { address = it; error = null },
                label = localizedAppText(simplifiedChinese = "源地址", english = "Source address"),
                placeholder = "https://example.com/your-token",
            )
        }
    }
}

@Composable
private fun AddBlocklistDialog(
    onDismiss: () -> Unit,
    onConfirm: (pattern: String, isRegex: Boolean) -> Unit,
) {
    var pattern by remember { mutableStateOf("") }
    var isRegex by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    YanamixDialog(
        title = localizedAppText(simplifiedChinese = "添加屏蔽关键词", english = "Add blocked keyword"),
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = localizedAppText(simplifiedChinese = "添加", english = "Add"),
                onPrimaryClick = {
                    if (pattern.isBlank()) {
                        error = localizedAppText(
                            simplifiedChinese = "关键词不能为空",
                            english = "Keyword cannot be empty.",
                        )
                    } else {
                        onConfirm(pattern.trim(), isRegex)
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
                onValueChange = { pattern = it; error = null },
                label = localizedAppText(simplifiedChinese = "关键词或正则", english = "Keyword or regex"),
                isError = error != null,
                supportingText = error,
            )
            YanamixSwitchRow(
                title = localizedAppText(simplifiedChinese = "作为正则表达式", english = "Treat as regex"),
                checked = isRegex,
                onCheckedChange = { isRegex = it },
            )
        }
    }
}
