package me.paxton.yanamix.feature.servermanagement

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.ServerCardIconSource
import me.paxton.yanamix.ui.foundation.component.ServerDefaultIcon
import me.paxton.yanamix.ui.foundation.component.ServerLogo
import me.paxton.yanamix.ui.foundation.component.YanamixCard
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenu
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource
import me.paxton.yanamix.ui.foundation.component.toLocalImageModel
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageLogScope
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

internal val ServerGridCardHeight = 160.dp
private val ServerListCardHeight = 96.dp

internal fun serverGridCardHeight(fontScale: Float): Dp =
    ServerGridCardHeight * fontScale.coerceAtLeast(1f)

@Composable
internal fun ServerCardItem(
    server: ServerProfile,
    displayMode: ServerDisplayMode,
    isActive: Boolean,
    onEdit: () -> Unit,
    onClick: () -> Unit,
    onDeleteRequested: () -> Unit,
    onPickServerIcon: () -> Unit,
    onManageCategories: () -> Unit,
    onEditTags: () -> Unit,
    onRefresh: () -> Unit,
    canMoveBackward: Boolean = false,
    canMoveForward: Boolean = false,
    moveBackwardLabel: String = "",
    moveForwardLabel: String = "",
    onMoveBackward: () -> Unit = {},
    onMoveForward: () -> Unit = {},
    pinnedToSidebar: Boolean,
    pinUpdateInProgress: Boolean,
    onPinnedToSidebarChanged: (Boolean) -> Unit,
    details: ServerCardDetails,
    usernameVisible: Boolean,
    usernameVisibilityEnabled: Boolean,
    onUsernameVisibleChanged: (Boolean) -> Unit,
    lastPlayedVisible: Boolean,
    lastPlayedVisibilityEnabled: Boolean,
    onLastPlayedVisibleChanged: (Boolean) -> Unit,
    iconPresentation: ServerIconPresentation,
    iconStrings: ServerManagementIconStrings,
    sidebarPinStrings: ServerSidebarPinStrings,
    blocked: Boolean,
    modifier: Modifier = Modifier,
) {
    val iconSource = serverCardIconSource(server)
    val statusStrings = serverCardStatusStrings()
    val scaledGridCardHeight = serverGridCardHeight(LocalDensity.current.fontScale)
    val cardSizeModifier = if (displayMode == ServerDisplayMode.Grid) {
        // Product requirement: every Grid card shares a uniform height so rows stay aligned, while
        // scaling proportionally with system font scale (floor 160dp) to prevent vertical clipping.
        Modifier.fillMaxWidth().height(scaledGridCardHeight)
    } else {
        // Background icons are 96dp and participate in Box measurement. Keep List cards at least at the
        // established 96dp height while allowing vertical expansion under large font scales.
        Modifier.fillMaxWidth().heightIn(min = ServerListCardHeight)
    }
    YanamixCard(
        onClick = onClick,
        modifier = modifier,
        contentPadding = if (displayMode == ServerDisplayMode.Grid) {
            PaddingValues(spacingS)
        } else {
            PaddingValues(start = spacingS, top = spacingS, end = spacingS, bottom = 0.dp)
        },
    ) {
        Box(modifier = cardSizeModifier) {
            AnimatedVisibility(
                visible = iconPresentation == ServerIconPresentation.Background && iconSource != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .matchParentSize()
                    .testTag(
                        serverIconPresentationContentTestTag(
                            displayMode = displayMode,
                            iconPresentation = ServerIconPresentation.Background,
                        ),
                    ),
            ) {
                Box(Modifier.fillMaxSize()) {
                    iconSource?.let { icon -> ServerCardBackgroundIcon(icon = icon) }
                }
            }
            if (displayMode == ServerDisplayMode.Grid) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        ServerCardLeadingIconTransition(
                            icon = iconSource,
                            visible = iconPresentation == ServerIconPresentation.Leading,
                            displayMode = displayMode,
                        )
                        ServerCardIdentity(
                            server = server,
                            strings = statusStrings,
                            modifier = Modifier.weight(1f),
                        )
                        ServerCardOptionsButton(
                            displayMode = displayMode,
                            onEdit = onEdit,
                            onDeleteRequested = onDeleteRequested,
                            onPickServerIcon = onPickServerIcon,
                            onManageCategories = onManageCategories,
                            onEditTags = onEditTags,
                            onRefresh = onRefresh,
                            isRefreshing = details.isRefreshing,
                            canMoveBackward = canMoveBackward,
                            canMoveForward = canMoveForward,
                            moveBackwardLabel = moveBackwardLabel,
                            moveForwardLabel = moveForwardLabel,
                            onMoveBackward = onMoveBackward,
                            onMoveForward = onMoveForward,
                            pinnedToSidebar = pinnedToSidebar,
                            pinUpdateInProgress = pinUpdateInProgress,
                            onPinnedToSidebarChanged = onPinnedToSidebarChanged,
                            usernameVisible = usernameVisible,
                            usernameVisibilityEnabled = usernameVisibilityEnabled,
                            onUsernameVisibleChanged = onUsernameVisibleChanged,
                            lastPlayedVisible = lastPlayedVisible,
                            lastPlayedVisibilityEnabled = lastPlayedVisibilityEnabled,
                            onLastPlayedVisibleChanged = onLastPlayedVisibleChanged,
                            sidebarPinStrings = sidebarPinStrings,
                            showUsernameText = statusStrings.showUsername,
                            showLastPlayedText = statusStrings.showLastPlayed,
                            strings = iconStrings,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    ServerGridCardMetadataRow(
                        server = server,
                        details = details,
                        blocked = blocked,
                        usernameVisible = usernameVisible,
                        lastPlayedVisible = lastPlayedVisible,
                        strings = statusStrings,
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clipToBounds(),
                    ) {
                        ServerCardTagsPreview(
                            items = serverCardTagItems(server, statusStrings),
                            onOverflowClick = onEditTags,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = 6.dp)
                                .clipToBounds(),
                            compactLayout = true,
                            maxLines = Int.MAX_VALUE,
                        )
                    }
                    ServerCollectionCountsRow(details.collectionCounts, statusStrings)
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp)
                        .padding(start = 2.dp, top = 2.dp, end = 2.dp, bottom = 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ServerCardLeadingIconTransition(
                        icon = iconSource,
                        visible = iconPresentation == ServerIconPresentation.Leading,
                        displayMode = displayMode,
                    )
                    ServerListCardColumns(
                        modifier = Modifier.weight(1f).heightIn(min = 72.dp),
                        information = {
                            Column {
                                ServerCardIdentity(
                                    server = server,
                                    strings = statusStrings,
                                )
                                Spacer(Modifier.height(4.dp))
                                ServerGridCardMetadataRow(
                                    server = server,
                                    details = details,
                                    blocked = blocked,
                                    usernameVisible = usernameVisible,
                                    lastPlayedVisible = lastPlayedVisible,
                                    strings = statusStrings,
                                    modifier = Modifier,
                                )
                            }
                        },
                        counts = {
                            ServerCollectionCountsRow(
                                state = details.collectionCounts,
                                strings = statusStrings,
                                layout = ServerCollectionCountsLayout.EqualColumns,
                            )
                        },
                        tags = {
                            ServerCardTagsPreview(
                                items = serverCardTagItems(server, statusStrings),
                                onOverflowClick = onEditTags,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(vertical = 4.dp)
                                    .clipToBounds(),
                                compactLayout = true,
                                maxLines = Int.MAX_VALUE,
                            )
                        },
                    )
                    ServerCardOptionsButton(
                        displayMode = displayMode,
                        onEdit = onEdit,
                        onDeleteRequested = onDeleteRequested,
                        onPickServerIcon = onPickServerIcon,
                        onManageCategories = onManageCategories,
                        onEditTags = onEditTags,
                        onRefresh = onRefresh,
                        isRefreshing = details.isRefreshing,
                        canMoveBackward = canMoveBackward,
                        canMoveForward = canMoveForward,
                        moveBackwardLabel = moveBackwardLabel,
                        moveForwardLabel = moveForwardLabel,
                        onMoveBackward = onMoveBackward,
                        onMoveForward = onMoveForward,
                        pinnedToSidebar = pinnedToSidebar,
                        pinUpdateInProgress = pinUpdateInProgress,
                        onPinnedToSidebarChanged = onPinnedToSidebarChanged,
                        usernameVisible = usernameVisible,
                        usernameVisibilityEnabled = usernameVisibilityEnabled,
                        onUsernameVisibleChanged = onUsernameVisibleChanged,
                        lastPlayedVisible = lastPlayedVisible,
                        lastPlayedVisibilityEnabled = lastPlayedVisibilityEnabled,
                        onLastPlayedVisibleChanged = onLastPlayedVisibleChanged,
                        sidebarPinStrings = sidebarPinStrings,
                        showUsernameText = statusStrings.showUsername,
                        showLastPlayedText = statusStrings.showLastPlayed,
                        strings = iconStrings,
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerCardLeadingIconTransition(
    icon: ServerCardIconSource?,
    visible: Boolean,
    displayMode: ServerDisplayMode,
) {
    AnimatedVisibility(
        visible = visible && icon != null,
        enter = fadeIn() + expandHorizontally(expandFrom = Alignment.Start),
        exit = fadeOut() + shrinkHorizontally(shrinkTowards = Alignment.Start),
        modifier = Modifier.testTag(
            serverIconPresentationContentTestTag(
                displayMode = displayMode,
                iconPresentation = ServerIconPresentation.Leading,
            ),
        ),
    ) {
        icon?.let {
            Row {
                ServerCardLeadingIcon(icon = it)
                Spacer(modifier = Modifier.width(4.dp))
            }
        }
    }
}

@Composable
private fun ServerCardLeadingIcon(icon: ServerCardIconSource) {
    // Integral sizing avoids an extra raster resample when switching from background to leading mode.
    ServerLogo(icon = icon, modifier = Modifier.size(40.dp))
}

@Composable
private fun BoxScope.ServerCardBackgroundIcon(icon: ServerCardIconSource) {
    val modifier = Modifier
        .align(Alignment.BottomEnd)
        .offset(x = 18.dp, y = 18.dp)
        .size(96.dp)
        .graphicsLayer(alpha = 0.20f)
        .drawWithContent {
            drawContent()
            drawRect(
                color = Color.White.copy(alpha = 0.28f),
                blendMode = BlendMode.SrcAtop,
            )
        }
    when (icon) {
        is ServerCardIconSource.Custom -> AsyncMediaImage(
            url = icon.icon.localFilePath.toLocalImageModel(),
            contentDescription = icon.icon.iconName,
            contentScale = ContentScale.Crop,
            modifier = modifier,
            // 背景与前导模式共享同一本地 Logo；始终原图解码，避免较小调用点的缓存位图被放大。
            fullSize = true,
            publicContentKey = icon.icon.localFilePath,
            // 与 ServerLogo 同一稳定类型：本地图标文件名是内容哈希，否则一批图标会裂成一图一棵日志树。
            logKind = ImageLogScope.KindServerIcon,
        )
        is ServerCardIconSource.Default -> ServerDefaultIcon(
            kind = icon.kind,
            modifier = modifier,
            showContainer = false,
        )
    }
}

@Composable
private fun ServerCardOptionsButton(
    displayMode: ServerDisplayMode,
    onEdit: () -> Unit,
    onDeleteRequested: () -> Unit,
    onPickServerIcon: () -> Unit,
    onManageCategories: () -> Unit,
    onEditTags: () -> Unit,
    onRefresh: () -> Unit,
    isRefreshing: Boolean,
    canMoveBackward: Boolean,
    canMoveForward: Boolean,
    moveBackwardLabel: String,
    moveForwardLabel: String,
    onMoveBackward: () -> Unit,
    onMoveForward: () -> Unit,
    pinnedToSidebar: Boolean,
    pinUpdateInProgress: Boolean,
    onPinnedToSidebarChanged: (Boolean) -> Unit,
    usernameVisible: Boolean,
    usernameVisibilityEnabled: Boolean,
    onUsernameVisibleChanged: (Boolean) -> Unit,
    lastPlayedVisible: Boolean,
    lastPlayedVisibilityEnabled: Boolean,
    onLastPlayedVisibleChanged: (Boolean) -> Unit,
    sidebarPinStrings: ServerSidebarPinStrings,
    showUsernameText: String,
    showLastPlayedText: String,
    strings: ServerManagementIconStrings,
) {
    var expanded by remember { mutableStateOf(false) }
    val optionsDescription = appStringResource(AppStrings.server_card_options)

    Box {
        YanamixIconButton(
            onClick = { expanded = true },
            contentDescription = optionsDescription,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
        YanamixDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            YanamixDropdownMenuItem(
                text = appStringResource(AppStrings.common_refresh),
                onClick = {
                    expanded = false
                    onRefresh()
                },
                enabled = !isRefreshing,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = strings.customIcon,
                onClick = {
                    expanded = false
                    onPickServerIcon()
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Image,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = strings.editTags,
                onClick = {
                    expanded = false
                    onEditTags()
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Label,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = strings.manageLibraries,
                onClick = {
                    expanded = false
                    onManageCategories()
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.VideoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = sidebarPinStrings.pinToSidebar,
                onClick = {
                    onPinnedToSidebarChanged(!pinnedToSidebar)
                },
                enabled = !pinUpdateInProgress,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingContent = {
                    Checkbox(
                        checked = pinnedToSidebar,
                        onCheckedChange = null,
                        enabled = !pinUpdateInProgress,
                        modifier = Modifier.scale(0.85f),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = showUsernameText,
                onClick = {
                    onUsernameVisibleChanged(!usernameVisible)
                },
                enabled = usernameVisibilityEnabled,
                leadingIcon = {
                    Icon(
                        imageVector = if (usernameVisible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingContent = {
                    Checkbox(
                        checked = usernameVisible,
                        onCheckedChange = null,
                        enabled = usernameVisibilityEnabled,
                        modifier = Modifier.scale(0.85f),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = showLastPlayedText,
                onClick = {
                    onLastPlayedVisibleChanged(!lastPlayedVisible)
                },
                enabled = lastPlayedVisibilityEnabled,
                leadingIcon = {
                    Icon(
                        imageVector = if (lastPlayedVisible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingContent = {
                    Checkbox(
                        checked = lastPlayedVisible,
                        onCheckedChange = null,
                        enabled = lastPlayedVisibilityEnabled,
                        modifier = Modifier.scale(0.85f),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = moveBackwardLabel,
                onClick = onMoveBackward,
                enabled = canMoveBackward,
                leadingIcon = {
                    Icon(
                        imageVector = when (displayMode) {
                            ServerDisplayMode.List -> Icons.Filled.KeyboardArrowUp
                            ServerDisplayMode.Grid -> Icons.AutoMirrored.Filled.KeyboardArrowLeft
                        },
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = moveForwardLabel,
                onClick = onMoveForward,
                enabled = canMoveForward,
                leadingIcon = {
                    Icon(
                        imageVector = when (displayMode) {
                            ServerDisplayMode.List -> Icons.Filled.KeyboardArrowDown
                            ServerDisplayMode.Grid -> Icons.AutoMirrored.Filled.KeyboardArrowRight
                        },
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = appStringResource(AppStrings.common_edit),
                onClick = {
                    expanded = false
                    onEdit()
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = appStringResource(AppStrings.common_delete),
                onClick = {
                    expanded = false
                    onDeleteRequested()
                },
                textColor = MaterialTheme.colorScheme.error,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                },
            )
        }
    }
}

internal fun serverIconPresentationContentTestTag(
    displayMode: ServerDisplayMode,
    iconPresentation: ServerIconPresentation,
): String = "server-icon-presentation-${displayMode.name}-${iconPresentation.name}"
