package me.paxton.yanamix.feature.iconmanagement

import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.icon.IconPackId
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import kotlinx.coroutines.flow.distinctUntilChanged
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixCard
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenu
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageLogScope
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
    onUpdatePack: (IconPack) -> Unit,
    onUpdateAll: () -> Unit,
    onDeleteSelectedPack: (Boolean) -> Unit,
    onSelectPack: (IconPack) -> Unit,
    onReorderPacks: (List<IconPackId>) -> Unit,
    onQueryChange: (String) -> Unit,
    onPickIcon: (IconPackIcon) -> Unit,
    onVisibleIconsChanged: (IconPack, List<String>) -> Unit,
) {
    val strings = iconManagementStrings()
    when (state) {
        // 首次加载尚无内容，允许整页加载态；后续操作一律在内容区/标签内局部指示，不再全页覆盖。
        is IconManagementUiState.Loading -> LoadingState(message = strings.loading)
        is IconManagementUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is IconManagementUiState.Content -> IconManagementContent(
            mode = mode,
            state = state,
            strings = strings,
            onBack = onBack,
            onImportPack = onImportPack,
            onUpdatePack = onUpdatePack,
            onUpdateAll = onUpdateAll,
            onDeleteSelectedPack = onDeleteSelectedPack,
            onSelectPack = onSelectPack,
            onReorderPacks = onReorderPacks,
            onQueryChange = onQueryChange,
            onPickIcon = onPickIcon,
            onVisibleIconsChanged = onVisibleIconsChanged,
        )
    }
}

@Composable
private fun IconManagementContent(
    mode: IconManagementMode,
    state: IconManagementUiState.Content,
    strings: IconManagementStrings,
    onBack: () -> Unit,
    onImportPack: (String) -> Unit,
    onUpdatePack: (IconPack) -> Unit,
    onUpdateAll: () -> Unit,
    onDeleteSelectedPack: (Boolean) -> Unit,
    onSelectPack: (IconPack) -> Unit,
    onReorderPacks: (List<IconPackId>) -> Unit,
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
        // 页面标题已上移至 PageBackAction 顶栏与返回同行；页级菜单仍在正文顶行靠右。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
                // 更新不切换选中标签（焦点保持不变）；加载态由该标签的 updatingPackId 局部指示。
                onUpdatePack = onUpdatePack,
                onDeletePack = { pack ->
                    onSelectPack(pack)
                    pendingDeletePack = pack
                },
                onReorderPacks = onReorderPacks,
                updatingPackId = state.updatingPackId,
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

        // 内容区加载态判定（仅限本区域，不全页覆盖）：
        // - 页级操作（导入/更新全部/删除/选图）会改变整份列表，故在内容区显示加载；
        // - 单标签更新只有在「正在更新的正是当前选中标签」时才在内容区显示，否则由标签自身小圈指示。
        val showContentLoading = when (state.operation) {
            IconManagementOperation.Importing,
            IconManagementOperation.UpdatingAll,
            IconManagementOperation.Deleting,
            IconManagementOperation.Picking -> true
            IconManagementOperation.Updating ->
                state.updatingPackId != null && state.updatingPackId == selectedPack?.id?.value
            IconManagementOperation.Idle -> false
        }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (selectedPack != null) {
                Column(modifier = Modifier.fillMaxSize()) {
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
                                visibleIcons.getOrNull(item.index)?.remoteUrl
                            }
                        }.distinctUntilChanged().collect { visibleUrls ->
                            if (visibleUrls.isNotEmpty()) {
                                onVisibleIconsChanged(selectedPack, visibleUrls)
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
                        itemsIndexed(visibleIcons, key = { index, icon -> icon.iconGridKey(index) }) { index, icon ->
                            val iconClick: (() -> Unit)? = when (mode) {
                                IconManagementMode.ManageOnly -> null
                                is IconManagementMode.PickForServer -> ({
                                    println("DEBUG UI: 用户点击图标 [$index] name=${icon.name}, packId=${icon.packId.value}, remoteUrl=${icon.remoteUrl}, localFilePath=${icon.localFilePath}")
                                    onPickIcon(icon)
                                })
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
                                            // 稳定类型：图标文件名是内容哈希，否则整个网格会裂成一图一棵日志树。
                                            logKind = ImageLogScope.KindIconPack,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(6.dp)),
                                        )
                                    }
                                    Text(
                                        text = icon.name,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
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

            // 局部加载态：半透明遮罩 + 转圈，仅覆盖内容区（标签条/标题/搜索框保持可交互），
            // 满足「不允许整页覆盖的加载态」。
            if (showContentLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)),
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
    onReorderPacks: (List<IconPackId>) -> Unit,
    updatingPackId: String?,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    var orderedPacks by remember { mutableStateOf(packs) }
    val lazyListState = rememberLazyListState()
    // 库在拖拽跨越标签时回调 (from, to)：仅更新本地临时顺序保证视觉跟手，
    // 真正的持久化在拖拽结束（onDragStopped）时统一上报一次，避免拖拽途中反复写库。
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        orderedPacks = orderedPacks.moved(from.index, to.index)
    }
    // 非拖拽状态下以外部数据为准（更新/新增/删除包）；拖拽中不覆盖本地临时顺序，
    // 避免持久化回流打断正在进行的拖拽。isAnyItemDragging 由库维护。
    LaunchedEffect(packs) {
        if (!reorderableState.isAnyItemDragging) {
            orderedPacks = packs
        }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        LazyRow(
            modifier = Modifier.fillMaxWidth().height(58.dp),
            state = lazyListState,
            horizontalArrangement = Arrangement.spacedBy(0.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            items(orderedPacks, key = { it.id.value }) { pack ->
                val selected = pack.id == selectedPack.id
                ReorderableItem(reorderableState, key = pack.id.value) { isDragging ->
                    IconPackTab(
                        pack = pack,
                        selected = selected,
                        isDragging = isDragging,
                        updating = updatingPackId == pack.id.value,
                        strings = strings,
                        onSelectPack = { onSelectPack(pack) },
                        onUpdatePack = { onUpdatePack(pack) },
                        onDeletePack = { onDeletePack(pack) },
                        // longPressDraggableHandle 是 ReorderableItem 内容作用域的成员扩展，只能在此处构造：
                        // 长按整个标签即进入拖拽（R2），与父层手势冲突问题由库解决。
                        dragHandleModifier = Modifier.longPressDraggableHandle(
                            onDragStarted = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                            onDragStopped = { onReorderPacks(orderedPacks.map { it.id }) },
                        ),
                    )
                }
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

private fun <T> List<T>.moved(fromIndex: Int, toIndex: Int): List<T> =
    toMutableList().apply {
        val item = removeAt(fromIndex)
        add(toIndex, item)
    }

@Composable
private fun IconPackTab(
    pack: IconPack,
    selected: Boolean,
    isDragging: Boolean,
    updating: Boolean,
    strings: IconManagementStrings,
    onSelectPack: () -> Unit,
    onUpdatePack: () -> Unit,
    onDeletePack: () -> Unit,
    dragHandleModifier: Modifier,
) {
    val contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    // R3 + 阴影一致性：选中标签与悬停标签使用相同的圆角抬升阴影，避免两者视觉不一致；
    // 拖拽中的标签额外抬升给出「被拾起」反馈。
    val elevated = selected || hovered
    val tabShape = if (elevated) RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp) else RoundedCornerShape(0.dp)
    val shadowElevation by animateDpAsState(
        targetValue = when {
            isDragging -> 8.dp
            elevated -> 4.dp
            else -> 0.dp
        },
        label = "icon-pack-tab-elevation",
    )
    Column(modifier = dragHandleModifier.width(220.dp).height(58.dp)) {
        YanamixActionSurface(
            onClick = onSelectPack,
            modifier = Modifier.fillMaxWidth().weight(1f),
            shape = tabShape,
            color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
            contentColor = contentColor,
            shadowElevation = shadowElevation,
            interactionSource = interactionSource,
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
                if (updating) {
                    // 单标签更新：仅在该标签内以小圈指示（不全页覆盖，也不切换选中焦点）。
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = contentColor,
                    )
                } else {
                    PackActionsMenu(
                        strings = strings,
                        onUpdate = onUpdatePack,
                        onDelete = onDeletePack,
                        contentColor = contentColor,
                    )
                }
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





