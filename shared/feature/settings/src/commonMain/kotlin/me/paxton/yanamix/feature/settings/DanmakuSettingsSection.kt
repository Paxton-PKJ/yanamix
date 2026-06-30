package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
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
import me.paxton.yanamix.ui.foundation.theme.spacingS

@Composable
internal fun DanmakuSettingsSection(
    sources: List<DanmakuSourceEntry>,
    blocklist: List<BlocklistEntry>,
    onToggleSource: (String, Boolean) -> Unit,
    onDeleteSource: (String) -> Unit,
    onAddSource: (name: String, address: String) -> Unit,
    onAddBlocklistEntry: (String, Boolean) -> Unit,
    onRemoveBlocklistEntry: (String) -> Unit,
    onToggleBlocklistEntry: (String, Boolean) -> Unit,
) {
    var showAddSourceDialog by remember { mutableStateOf(false) }
    var showAddBlocklistDialog by remember { mutableStateOf(false) }

    SectionHeader(
        title = localizedAppText(simplifiedChinese = "弹幕", english = "Danmaku"),
    )

    // 弹幕源列表
    Column(modifier = Modifier.fillMaxWidth()) {
        sources.forEach { source ->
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
    }

    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

    // 关键词黑名单
    Column(modifier = Modifier.fillMaxWidth()) {
        blocklist.forEach { entry ->
            BlocklistRow(
                entry = entry,
                onToggle = { onToggleBlocklistEntry(entry.pattern, it) },
                onRemove = { onRemoveBlocklistEntry(entry.pattern) },
            )
        }
        if (blocklist.isEmpty()) {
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
