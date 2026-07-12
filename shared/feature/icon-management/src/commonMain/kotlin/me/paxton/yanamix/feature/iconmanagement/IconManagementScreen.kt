package me.paxton.yanamix.feature.iconmanagement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.background
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import kotlinx.coroutines.flow.distinctUntilChanged
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixCard
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenu
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingS

@Composable
fun IconManagementScreen(
    mode: IconManagementMode,
    state: IconManagementUiState,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onImportPack: (String) -> Unit,
    onUpdateSelectedPack: () -> Unit,
    onUpdateAll: () -> Unit,
    onDeleteSelectedPack: (Boolean) -> Unit,
    onSelectPack: (IconPack) -> Unit,
    onQueryChange: (String) -> Unit,
    onPickIcon: (IconPackIcon) -> Unit,
    onVisibleIconsChanged: (IconPack, List<String>) -> Unit,
) {
    val strings = iconManagementStrings()
    when (state) {
        is IconManagementUiState.Loading -> LoadingState(message = strings.loading)
        is IconManagementUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is IconManagementUiState.Content -> {
            Box(modifier = Modifier.fillMaxSize()) {
                IconManagementContent(
                    mode = mode,
                    state = state,
                    strings = strings,
                    onBack = onBack,
                    onImportPack = onImportPack,
                    onUpdateSelectedPack = onUpdateSelectedPack,
                    onUpdateAll = onUpdateAll,
                    onDeleteSelectedPack = onDeleteSelectedPack,
                    onSelectPack = onSelectPack,
                    onQueryChange = onQueryChange,
                    onPickIcon = onPickIcon,
                    onVisibleIconsChanged = onVisibleIconsChanged,
                )
                if (state.operation != IconManagementOperation.Idle) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(spacingS),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = strings.operationMessage(state.operation),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IconManagementContent(
    mode: IconManagementMode,
    state: IconManagementUiState.Content,
    strings: IconManagementStrings,
    onBack: () -> Unit,
    onImportPack: (String) -> Unit,
    onUpdateSelectedPack: () -> Unit,
    onUpdateAll: () -> Unit,
    onDeleteSelectedPack: (Boolean) -> Unit,
    onSelectPack: (IconPack) -> Unit,
    onQueryChange: (String) -> Unit,
    onPickIcon: (IconPackIcon) -> Unit,
    onVisibleIconsChanged: (IconPack, List<String>) -> Unit,
) {
    var showImportDialog by remember { mutableStateOf(false) }
    var pendingDeletePack by remember { mutableStateOf<IconPack?>(null) }
    var pageMenuExpanded by remember { mutableStateOf(false) }
    val selectedPack = state.packs.firstOrNull { it.id.value == state.selectedPackId }
        ?: state.packs.firstOrNull()
    val visibleIcons = selectedPack?.icons?.filter { icon ->
        state.query.isBlank() || icon.name.contains(state.query, ignoreCase = true)
    }.orEmpty()

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = spacingL, vertical = spacingS)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = when (mode) {
                    IconManagementMode.ManageOnly -> strings.manageTitle
                    is IconManagementMode.PickForServer -> strings.pickTitle
                },
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f),
            )
            Box {
                YanamixIconButton(
                    onClick = { pageMenuExpanded = true },
                    contentDescription = strings.pageOptions,
                ) {
                    Icon(Icons.Filled.MoreVert, contentDescription = strings.pageOptions)
                }
                YanamixDropdownMenu(
                    expanded = pageMenuExpanded,
                    onDismissRequest = { pageMenuExpanded = false },
                ) {
                    YanamixDropdownMenuItem(
                        text = strings.addPack,
                        onClick = {
                            pageMenuExpanded = false
                            showImportDialog = true
                        },
                    )
                    YanamixDropdownMenuItem(
                        text = strings.updateAllPacks,
                        onClick = {
                            pageMenuExpanded = false
                            onUpdateAll()
                        },
                        enabled = state.packs.isNotEmpty(),
                    )
                }
            }
        }

        YanamixTextField(
            value = state.query,
            onValueChange = onQueryChange,
            label = strings.searchIcon,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        )

        if (state.packs.isNotEmpty()) {
            IconPackTabStrip(
                packs = state.packs,
                selectedPack = selectedPack ?: state.packs.first(),
                strings = strings,
                onSelectPack = onSelectPack,
                onUpdatePack = { pack ->
                    onSelectPack(pack)
                    onUpdateSelectedPack()
                },
                onDeletePack = { pack ->
                    onSelectPack(pack)
                    pendingDeletePack = pack
                },
                modifier = Modifier.padding(top = 12.dp),
            )
        }

        state.message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        if (selectedPack != null) {
            Text(
                text = selectedPack.description ?: "",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val gridState = rememberLazyGridState()
            LaunchedEffect(selectedPack.id, visibleIcons, gridState) {
                snapshotFlow {
                    gridState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                        visibleIcons.getOrNull(item.index)?.name
                    }
                }.distinctUntilChanged().collect { visibleNames ->
                    if (visibleNames.isNotEmpty()) {
                        onVisibleIconsChanged(selectedPack, visibleNames)
                    }
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 88.dp),
                state = gridState,
                contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(spacingS),
                horizontalArrangement = Arrangement.spacedBy(spacingS),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(visibleIcons, key = { index, icon -> icon.iconGridKey(index) }) { _, icon ->
                    val iconClick: (() -> Unit)? = when (mode) {
                        IconManagementMode.ManageOnly -> null
                        is IconManagementMode.PickForServer -> ({ onPickIcon(icon) })
                    }
                    YanamixCard(onClick = iconClick) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f),
                                contentAlignment = Alignment.Center,
                            ) {
                                AsyncMediaImage(
                                    url = icon.displayImageModel(),
                                    contentDescription = icon.name,
                                    contentScale = ContentScale.Fit,
                                    publicContentKey = icon.localFilePath.ifBlank { icon.remoteUrl },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(6.dp)),
                                )
                            }
                            Text(
                                text = icon.name,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showImportDialog) {
        ImportIconPackDialog(
            strings = strings,
            onDismiss = { showImportDialog = false },
            onConfirm = { sourceUrl ->
                showImportDialog = false
                onImportPack(sourceUrl)
            },
        )
    }

    pendingDeletePack?.let { pack ->
        YanamixDialog(
            title = strings.deletePackTitle,
            onDismissRequest = { pendingDeletePack = null },
            confirmButton = {
                YanamixDialogActions(
                    primaryText = strings.delete,
                    onPrimaryClick = {
                        pendingDeletePack = null
                        onDeleteSelectedPack(true)
                    },
                    dismissText = strings.cancel,
                    onDismissClick = { pendingDeletePack = null },
                )
            },
        ) {
            Text(text = strings.deletePackMessage(pack.name))
        }
    }
}

private fun IconPackIcon.displayImageModel(): String = localFilePath.ifBlank { remoteUrl }.toImageModel()

internal fun IconPackIcon.iconGridKey(index: Int): IconPackIconGridKey = IconPackIconGridKey(
    packId = packId.value,
    name = name,
    remoteUrl = remoteUrl,
    index = index,
)

internal data class IconPackIconGridKey(
    val packId: String,
    val name: String,
    val remoteUrl: String,
    val index: Int,
)

private fun String.toImageModel(): String = when {
    startsWith("http://") || startsWith("https://") || startsWith("file://") -> this
    startsWith('/') -> "file://$this"
    else -> "file:///${replace('\\', '/')}"
}
@Composable
private fun IconPackTabStrip(
    packs: List<IconPack>,
    selectedPack: IconPack,
    strings: IconManagementStrings,
    onSelectPack: (IconPack) -> Unit,
    onUpdatePack: (IconPack) -> Unit,
    onDeletePack: (IconPack) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        LazyRow(
            modifier = Modifier.fillMaxWidth().height(58.dp),
            horizontalArrangement = Arrangement.spacedBy(0.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            items(packs, key = { it.id.value }) { pack ->
                val selected = pack.id == selectedPack.id
                IconPackTab(
                    pack = pack,
                    selected = selected,
                    strings = strings,
                    onSelectPack = { onSelectPack(pack) },
                    onUpdatePack = { onUpdatePack(pack) },
                    onDeletePack = { onDeletePack(pack) },
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}

@Composable
private fun IconPackTab(
    pack: IconPack,
    selected: Boolean,
    strings: IconManagementStrings,
    onSelectPack: () -> Unit,
    onUpdatePack: () -> Unit,
    onDeletePack: () -> Unit,
) {
    val contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier = Modifier.width(220.dp).height(58.dp)) {
        YanamixActionSurface(
            onClick = onSelectPack,
            modifier = Modifier.fillMaxWidth().weight(1f),
            shape = RoundedCornerShape(0.dp),
            color = MaterialTheme.colorScheme.surface,
            contentColor = contentColor,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = pack.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                PackActionsMenu(
                    strings = strings,
                    onUpdate = onUpdatePack,
                    onDelete = onDeletePack,
                    contentColor = contentColor,
                )
            }
        }
        Box(
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent),
        )
    }
}

@Composable
private fun PackActionsMenu(
    strings: IconManagementStrings,
    onUpdate: () -> Unit,
    onDelete: () -> Unit,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        YanamixIconButton(
            onClick = { expanded = true },
            contentDescription = strings.packOptions,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                Icons.Filled.MoreVert,
                contentDescription = strings.packOptions,
                tint = contentColor,
            )
        }
        YanamixDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            YanamixDropdownMenuItem(
                text = strings.update,
                onClick = {
                    expanded = false
                    onUpdate()
                },
            )
            YanamixDropdownMenuItem(
                text = strings.delete,
                onClick = {
                    expanded = false
                    onDelete()
                },
            )
        }
    }
}

@Composable
private fun ImportIconPackDialog(
    strings: IconManagementStrings,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var sourceUrl by remember { mutableStateOf("") }
    YanamixDialog(
        title = strings.importPack,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = strings.importAction,
                onPrimaryClick = { onConfirm(sourceUrl) },
                dismissText = strings.cancel,
                onDismissClick = onDismiss,
            )
        },
    ) {
        YanamixTextField(
            value = sourceUrl,
            onValueChange = { sourceUrl = it },
            label = strings.packUrl,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun iconManagementStrings(): IconManagementStrings = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> IconManagementStrings(
        loading = "正在加载图标包…",
        manageTitle = "图标管理",
        pickTitle = "选择服务器图标",
        pageOptions = "图标管理选项",
        addPack = "添加图标包",
        updateAllPacks = "更新所有图标包",
        searchIcon = "搜索图标名称",
        importPack = "导入图标包",
        deletePackTitle = "删除图标包",
        delete = "删除",
        cancel = "取消",
        packOptions = "图标包选项",
        update = "更新",
        importAction = "导入",
        importing = "正在导入图标包…",
        updatingPack = "正在更新图标包…",
        updatingAll = "正在更新所有图标包…",
        deleting = "正在删除图标包…",
        picking = "正在设置服务器图标…",
        packUrl = "图标包链接",
        deletePackMessage = { packName -> "确定要删除图标包「$packName」吗？" },
    )
    else -> IconManagementStrings(
        loading = "Loading icon packs...",
        manageTitle = "Icon Management",
        pickTitle = "Choose Server Icon",
        pageOptions = "Icon management options",
        addPack = "Add icon pack",
        updateAllPacks = "Update all icon packs",
        searchIcon = "Search icons",
        importPack = "Import icon pack",
        deletePackTitle = "Delete icon pack",
        delete = "Delete",
        cancel = "Cancel",
        packOptions = "Icon pack options",
        update = "Update",
        importAction = "Import",
        importing = "Importing icon pack...",
        updatingPack = "Updating icon pack...",
        updatingAll = "Updating all icon packs...",
        deleting = "Deleting icon pack...",
        picking = "Setting server icon...",
        packUrl = "Icon pack URL",
        deletePackMessage = { packName -> "Delete icon pack \"$packName\"?" },
    )
}

private fun IconManagementStrings.operationMessage(operation: IconManagementOperation): String = when (operation) {
    IconManagementOperation.Idle -> ""
    IconManagementOperation.Importing -> importing
    IconManagementOperation.Updating -> updatingPack
    IconManagementOperation.UpdatingAll -> updatingAll
    IconManagementOperation.Deleting -> deleting
    IconManagementOperation.Picking -> picking
}

private data class IconManagementStrings(
    val loading: String,
    val manageTitle: String,
    val pickTitle: String,
    val pageOptions: String,
    val addPack: String,
    val updateAllPacks: String,
    val searchIcon: String,
    val importPack: String,
    val deletePackTitle: String,
    val delete: String,
    val cancel: String,
    val packOptions: String,
    val update: String,
    val importAction: String,
    val packUrl: String,
    val deletePackMessage: (String) -> String,
    val importing: String,
    val updatingPack: String,
    val updatingAll: String,
    val deleting: String,
    val picking: String,
)





