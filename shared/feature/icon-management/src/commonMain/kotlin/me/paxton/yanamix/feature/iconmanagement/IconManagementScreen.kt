package me.paxton.yanamix.feature.iconmanagement

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.icon.IconPackId
import kotlinx.coroutines.flow.distinctUntilChanged
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixCard
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenu
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.component.rememberReorderableDraft
import me.paxton.yanamix.ui.foundation.component.reorderableAccessibilityActions
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageLogScope
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

// 「添加图标包 / 更新所有图标包」这两项页级操作已移到顶栏（IconManagementTopBarActions），
// 故本组件不再接收 onImportPack / onUpdateAll。
@Composable
fun IconManagementScreen(
    mode: IconManagementMode,
    state: IconManagementUiState,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onUpdatePack: (IconPack) -> Unit,
    onDeleteSelectedPack: (Boolean) -> Unit,
    onSelectPack: (IconPack) -> Unit,
    onReorderPacks: (List<IconPackId>) -> Unit,
    onQueryChange: (String) -> Unit,
    onPickIcon: (IconPackIcon) -> Unit,
    onVisibleIconsChanged: (IconPack, List<String>) -> Unit,
    onClearMessage: () -> Unit = {},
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
            onUpdatePack = onUpdatePack,
            onDeleteSelectedPack = onDeleteSelectedPack,
            onSelectPack = onSelectPack,
            onReorderPacks = onReorderPacks,
            onQueryChange = onQueryChange,
            onPickIcon = onPickIcon,
            onVisibleIconsChanged = onVisibleIconsChanged,
            onClearMessage = onClearMessage,
        )
    }
}

/**
 * 图标管理页级菜单（添加图标包 / 更新所有图标包）。
 *
 * 由 app-shell 经 PageBackAction.trailingAction 摆放到返回按钮与页面标题同一行，
 * 因此菜单展开态与「导入图标包」弹窗都由本组件自持，正文顶部不再单独占一行放这颗按钮。
 */
@Composable
fun IconManagementTopBarActions(
    state: IconManagementUiState,
    onImportPack: (String) -> Unit,
    onUpdateAll: () -> Unit,
    tint: Color,
) {
    val strings = iconManagementStrings()
    var expanded by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    val hasPacks = (state as? IconManagementUiState.Content)?.packs?.isNotEmpty() == true

    Box {
        YanamixIconButton(
            onClick = { expanded = true },
            contentDescription = strings.pageOptions,
            tint = tint,
        ) {
            Icon(Icons.Filled.MoreVert, contentDescription = strings.pageOptions)
        }
        YanamixDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            YanamixDropdownMenuItem(
                text = strings.addPack,
                onClick = {
                    expanded = false
                    showImportDialog = true
                },
            )
            YanamixDropdownMenuItem(
                text = strings.updateAllPacks,
                onClick = {
                    expanded = false
                    onUpdateAll()
                },
                enabled = hasPacks,
            )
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
}

@Composable
private fun IconManagementContent(
    mode: IconManagementMode,
    state: IconManagementUiState.Content,
    strings: IconManagementStrings,
    onBack: () -> Unit,
    onUpdatePack: (IconPack) -> Unit,
    onDeleteSelectedPack: (Boolean) -> Unit,
    onSelectPack: (IconPack) -> Unit,
    onReorderPacks: (List<IconPackId>) -> Unit,
    onQueryChange: (String) -> Unit,
    onPickIcon: (IconPackIcon) -> Unit,
    onVisibleIconsChanged: (IconPack, List<String>) -> Unit,
    onClearMessage: () -> Unit,
) {
    val snackbarManager = LocalAppSnackbarManager.current
    LaunchedEffect(snackbarManager, state.message, state.messageSeverity) {
        val message = state.message
        if (message != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = message,
                    severity = when (state.messageSeverity) {
                        IconManagementMessageSeverity.Info -> AppSnackbarSeverity.Info
                        IconManagementMessageSeverity.Success -> AppSnackbarSeverity.Success
                        IconManagementMessageSeverity.Error -> AppSnackbarSeverity.Error
                    },
                    dedupeKey = "icon-management-message:${state.messageSeverity.name}:$message",
                ),
            )
            onClearMessage()
        }
    }
    var pendingDeletePack by remember { mutableStateOf<IconPack?>(null) }
    val selectedPack = state.packs.firstOrNull { it.id.value == state.selectedPackId }
        ?: state.packs.firstOrNull()
    val visibleIcons = selectedPack?.icons?.filter { icon ->
        state.query.isBlank() || icon.name.contains(state.query, ignoreCase = true)
    }.orEmpty()

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = spacingL, vertical = spacingS)) {
        // 页面标题与页级选项菜单都在 PageBackAction 顶栏与返回同行（见 IconManagementTopBarActions），
        // 故正文直接从搜索框开始，不再为那颗按钮单独占一行。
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
                        itemsIndexed(visibleIcons, key = { index, icon -> icon.iconGridKey(index) }) { _, icon ->
                            val iconClick: (() -> Unit)? = when (mode) {
                                IconManagementMode.ManageOnly -> null
                                is IconManagementMode.PickForServer -> ({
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
                                        // 图标包网格单元是 YanamixCard 内唯一的条目名称，按卡片主标题同口径加重
                                        // （见 cardTitleFontWeight）。此处无副标题，加重仅为与其余卡片一致。
                                        fontWeight = cardTitleFontWeight,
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

// 图标包标签的测试标签：标签底色与「当前包」指示条都是纯绘制结果，只能按节点区域取像素校验，
// 故给标签本身一个可定位的 tag。
internal fun iconPackTabTestTag(packId: String): String = "icon-pack-tab-$packId"

internal const val IconPackTabStripTestTag = "icon-pack-tab-strip"

internal val IconPackTabHeight = 58.dp
internal val IconPackTabMinWidth = 220.dp
private val IconPackTabHorizontalPadding = 12.dp

// 抬升阴影在标签条内部需要的绘制余量。取 8dp 的依据是实测：离光源最远的最左标签阴影最宽，
// 距标签边缘 1px 处与白底差 41/255，到 8px 处已衰减到 1/255，8dp 足以容纳可见部分；
// 拖拽中的 8dp 抬升属瞬时状态，其阴影仍可能擦到边界，不为此长期占用 16dp 高度。
private val IconPackTabShadowRoom = 8.dp

// 指示条伸缩的速度曲线：匀速伸缩读起来发死，这里用 Material 3 的 emphasized 缓动，
// 让「消失」与「出现」两段各自有明显的加减速。
// - 出现：emphasized decelerate（cubic-bezier(0.05, 0.7, 0.1, 1.0)，400ms）—— 起步极快、末段滑入到位；
// - 消失：emphasized accelerate（cubic-bezier(0.3, 0.0, 0.8, 0.15)，200ms）—— 起步慢、后段被抽走。
// 两条曲线一进一出叠在一起，横条读作被牵引着弹过去，而不是等速拉长/缩短。
// 曲线取值与时长取自 M3 motion 规范的 emphasized 组，不是随手调的数。
private val IconPackIndicatorEnterSpec = tween<Float>(
    durationMillis = 400,
    easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f),
)
private val IconPackIndicatorExitSpec = tween<Float>(
    durationMillis = 200,
    easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f),
)

/**
 * 底部指示条伸缩的锚点（0f = 左端不动，1f = 右端不动）。
 *
 * 向左切换时：旧标签的横条锚住左端向左压缩消失（右端往左走），新标签的横条锚住右端向左伸长出现
 * （左端往左走），两段合起来读作一次向左的连续位移。向右切换镜像。
 */
internal fun iconPackIndicatorPivotX(selected: Boolean, switchingLeft: Boolean): Float =
    if (selected == switchingLeft) 1f else 0f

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
    // 拖拽草稿：拖拽中只改本地顺序；正常结束且顺序变化才上报一次，取消恢复（见 ReorderableDraft）。
    // 非拖拽时以外部数据为准（更新/新增/删除包），拖拽中不覆盖，避免持久化回流打断拖拽。
    val draft = rememberReorderableDraft(packs, orderKey = { it.id })
    val orderedPacks = draft.items
    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        draft.move(from.index, to.index)
    }
    val dragGestureDetector = remember(draft) { draft.wrapDetector(DragGestureDetector.LongPress) }

    fun movePack(packId: IconPackId, delta: Int) {
        val fromIndex = draft.items.indexOfFirst { it.id == packId }
        if (fromIndex < 0) return
        val toIndex = fromIndex + delta
        if (!draft.moveStep(fromIndex, delta) { committed -> onReorderPacks(committed.map { it.id }) }) {
            return
        }
        // LazyRow 按视口首项 key 锚定滚动位置；触及 index 0 时在本次布局前显式请求归位，避免新首项被挤出视口。
        if (fromIndex == 0 || toIndex == 0) {
            lazyListState.requestScrollToItem(0)
        }
    }
    // 切换方向决定底部指示条从哪一端伸缩（见 iconPackIndicatorPivotX）。方向在效应里更新即可：
    // 动画起止两端（scaleX = 1 与 0）的几何与锚点无关，故方向晚一帧生效也看不出差别。
    val selectedIndex = orderedPacks.indexOfFirst { it.id == selectedPack.id }
    var lastSelectedIndex by remember { mutableStateOf(selectedIndex) }
    var switchingLeft by remember { mutableStateOf(false) }
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0 && selectedIndex != lastSelectedIndex) {
            switchingLeft = selectedIndex < lastSelectedIndex
            lastSelectedIndex = selectedIndex
        }
    }
    // 标签条自身不铺底色：未选中标签与标签条一起透出页面背景（毛玻璃 / 动态主题都不再被盖一层 surface），
    // 只保留底部 1dp 分隔线作为标签条与内容区的边界。
    Column(modifier = modifier.fillMaxWidth().testTag(IconPackTabStripTestTag)) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = IconPackTabHeight + IconPackTabShadowRoom)
                .selectableGroup(),
            state = lazyListState,
            // LazyRow 会裁掉超出自身边界的绘制。标签若紧贴标签条边界，首/末标签的抬升阴影就会被裁掉，
            // 故左右与上方各留出阴影余量；底部不留：标签本就贴着标签条底边与内容区相接，不应向下投影。
            contentPadding = PaddingValues(
                start = IconPackTabShadowRoom,
                end = IconPackTabShadowRoom,
                top = IconPackTabShadowRoom,
            ),
            horizontalArrangement = Arrangement.spacedBy(0.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            itemsIndexed(orderedPacks, key = { _, it -> it.id.value }) { index, pack ->
                val selected = pack.id == selectedPack.id
                val canMoveLeft = index > 0
                val canMoveRight = index < orderedPacks.lastIndex
                ReorderableItem(reorderableState, key = pack.id.value) { isDragging ->
                    IconPackTab(
                        pack = pack,
                        selected = selected,
                        switchingLeft = switchingLeft,
                        isDragging = isDragging,
                        updating = updatingPackId == pack.id.value,
                        canMoveLeft = canMoveLeft,
                        canMoveRight = canMoveRight,
                        strings = strings,
                        onSelectPack = { onSelectPack(pack) },
                        onUpdatePack = { onUpdatePack(pack) },
                        onDeletePack = { onDeletePack(pack) },
                        onMoveLeft = { movePack(pack.id, -1) },
                        onMoveRight = { movePack(pack.id, +1) },
                        // draggableHandle 是 ReorderableItem 内容作用域的成员扩展，只能在此处构造：
                        // 长按整个标签即进入拖拽（R2），与父层手势冲突问题由库解决。传入经草稿包装的
                        // LongPress 检测器以区分取消；longPressDraggableHandle 在库内就是 draggableHandle +
                        // 同一检测器，两者手势等价。
                        dragHandleModifier = Modifier.draggableHandle(
                            onDragStarted = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                draft.onDragStarted()
                            },
                            onDragStopped = {
                                draft.onDragStopped { committed -> onReorderPacks(committed.map { it.id }) }
                            },
                            dragGestureDetector = dragGestureDetector,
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

@Composable
private fun IconPackTab(
    pack: IconPack,
    selected: Boolean,
    switchingLeft: Boolean,
    isDragging: Boolean,
    updating: Boolean,
    canMoveLeft: Boolean,
    canMoveRight: Boolean,
    strings: IconManagementStrings,
    onSelectPack: () -> Unit,
    onUpdatePack: () -> Unit,
    onDeletePack: () -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    dragHandleModifier: Modifier,
) {
    val contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    // R3 + 阴影一致性：选中标签与悬停标签使用相同的圆角抬升阴影，避免两者视觉不一致；
    // 拖拽中的标签额外抬升给出「被拾起」反馈。
    val elevated = selected || hovered
    val tabShape = if (elevated) RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp) else RoundedCornerShape(0.dp)
    // 未选中且未悬停时完全不铺底色，直接透出页面背景；抬升态才铺不透明底色 ——
    // 阴影必须落在不透明底色上，否则会透过标签在标签内部显出一团灰影。
    val tabColor = if (elevated) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent
    // 抬升高度不做补间：形状是瞬时切换（抬升态才有上圆角）的，阴影若继续淡出，
    // 淡出的就是一个与标签形状不符的矩形阴影。故与形状同步瞬时变化。
    //
    // 已实测确认、不要再当 bug 修：Compose 的 elevation 阴影是点光源模型，光源在窗口中央上方，
    // 阴影朝背离光源方向偏移，所以靠边的标签阴影明显偏一侧 —— 距标签边缘 1px 处与白底的差值实测为
    // 最左标签 左41/右11、中间标签 左31/右18、最右标签 左21/右26（偏向随位置翻转）。
    // 这与应用内卡片、弹窗共用同一套光照，已确认保留；若要左右对称就只能不用 shadowElevation。
    val shadowElevation = when {
        isDragging -> 8.dp
        elevated -> 4.dp
        else -> 0.dp
    }
    val indicatorScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = if (selected) IconPackIndicatorEnterSpec else IconPackIndicatorExitSpec,
        label = "icon-pack-tab-indicator",
    )
    val tabMaxWidth = IconPackTabMinWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val contentMinWidth = IconPackTabMinWidth - IconPackTabHorizontalPadding * 2
    val contentMaxWidth = tabMaxWidth - IconPackTabHorizontalPadding * 2
    Box(
        modifier = dragHandleModifier
            .testTag(iconPackTabTestTag(pack.id.value))
            .widthIn(min = IconPackTabMinWidth, max = tabMaxWidth)
            .heightIn(min = IconPackTabHeight),
    ) {
        val updatingStateDescription = if (updating) {
            appStringResource(AppStrings.a11y_state_loading)
        } else {
            null
        }
        YanamixActionSurface(
            onClick = onSelectPack,
            modifier = Modifier
                .widthIn(min = IconPackTabMinWidth, max = tabMaxWidth)
                .heightIn(min = IconPackTabHeight)
                .reorderableAccessibilityActions(
                    canMoveBackward = canMoveLeft,
                    canMoveForward = canMoveRight,
                    moveBackwardLabel = strings.moveLeft,
                    moveForwardLabel = strings.moveRight,
                    onMoveBackward = onMoveLeft,
                    onMoveForward = onMoveRight,
                ),
            role = Role.Tab,
            selected = selected,
            stateDescription = updatingStateDescription,
            shape = tabShape,
            color = tabColor,
            contentColor = contentColor,
            shadowElevation = shadowElevation,
            interactionSource = interactionSource,
            contentPadding = PaddingValues(horizontal = IconPackTabHorizontalPadding, vertical = 0.dp),
        ) {
            Box(
                modifier = Modifier
                    .widthIn(min = contentMinWidth, max = contentMaxWidth)
                    .heightIn(min = IconPackTabHeight),
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .widthIn(min = contentMinWidth)
                        .padding(top = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = pack.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(end = 4.dp),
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
                            canMoveLeft = canMoveLeft,
                            canMoveRight = canMoveRight,
                            onMoveLeft = onMoveLeft,
                            onMoveRight = onMoveRight,
                            onUpdate = onUpdatePack,
                            onDelete = onDeletePack,
                            contentColor = contentColor,
                        )
                    }
                }
                if (indicatorScale > 0f) {
                    // 当前图标包指示条画在标签内部的底部：左右由标签内容内边距（12dp）留出空隙，
                    // 底部再留 6dp，因此它是标签的一部分，而不是贴在标签条底边的一条独立横线。
                    // 切换时按方向做 scaleX 伸缩（只影响绘制、不逐帧重排），锚点见 iconPackIndicatorPivotX。
                    Box(modifier = Modifier.matchParentSize()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                                .height(3.dp)
                                .graphicsLayer {
                                    scaleX = indicatorScale
                                    transformOrigin = TransformOrigin(
                                        pivotFractionX = iconPackIndicatorPivotX(selected, switchingLeft),
                                        pivotFractionY = 0.5f,
                                    )
                                }
                                .clip(RoundedCornerShape(percent = 50))
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PackActionsMenu(
    strings: IconManagementStrings,
    canMoveLeft: Boolean,
    canMoveRight: Boolean,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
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
                text = strings.moveLeft,
                onClick = onMoveLeft,
                enabled = canMoveLeft,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = strings.moveRight,
                onClick = onMoveRight,
                enabled = canMoveRight,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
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

@Composable
private fun iconManagementStrings(): IconManagementStrings {
    val deletePackMessageTemplate = appStringResource(AppStrings.icon_management_delete_pack_message, "__NAME__")
    return IconManagementStrings(
        loading = appStringResource(AppStrings.icon_management_loading),
        manageTitle = appStringResource(AppStrings.icon_management_title),
        pickTitle = appStringResource(AppStrings.icon_management_pick_title),
        pageOptions = appStringResource(AppStrings.icon_management_page_options),
        addPack = appStringResource(AppStrings.icon_management_add_pack),
        updateAllPacks = appStringResource(AppStrings.icon_management_update_all_packs),
        searchIcon = appStringResource(AppStrings.icon_management_search_icon),
        importPack = appStringResource(AppStrings.icon_management_import_pack),
        deletePackTitle = appStringResource(AppStrings.icon_management_delete_pack_title),
        delete = appStringResource(AppStrings.common_delete),
        cancel = appStringResource(AppStrings.common_cancel),
        packOptions = appStringResource(AppStrings.icon_management_pack_options),
        moveLeft = appStringResource(AppStrings.common_move_left),
        moveRight = appStringResource(AppStrings.common_move_right),
        update = appStringResource(AppStrings.icon_management_update),
        importAction = appStringResource(AppStrings.icon_management_import_action),
        importing = appStringResource(AppStrings.icon_management_importing),
        updatingPack = appStringResource(AppStrings.icon_management_updating_pack),
        updatingAll = appStringResource(AppStrings.icon_management_updating_all),
        deleting = appStringResource(AppStrings.icon_management_deleting),
        picking = appStringResource(AppStrings.icon_management_picking),
        packUrl = appStringResource(AppStrings.icon_management_pack_url),
        deletePackMessage = { packName -> deletePackMessageTemplate.replace("__NAME__", packName) },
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
    val moveLeft: String,
    val moveRight: String,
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





