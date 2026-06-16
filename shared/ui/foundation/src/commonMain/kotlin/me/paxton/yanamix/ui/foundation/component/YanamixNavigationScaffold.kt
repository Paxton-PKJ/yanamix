package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS

enum class YanamixNavigationLayout {
    Bottom,
    Rail,
    Side,
}

enum class YanamixNavigationPlacement {
    Top,
    Main,
    Bottom,
}

data class YanamixNavigationItem(
    val id: String,
    val label: String,
    val iconText: String,
    val selected: Boolean,
    val enabled: Boolean = true,
    val disabledLabel: String? = null,
    val placement: YanamixNavigationPlacement = YanamixNavigationPlacement.Main,
)

private val SideNavigationExpandedWidth = 220.dp
private val SideNavigationCollapsedWidth = 80.dp
private val SideNavigationItemHeight = 56.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YanamixNavigationScaffold(
    layout: YanamixNavigationLayout,
    items: List<YanamixNavigationItem>,
    compactItems: List<YanamixNavigationItem>,
    onItemSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    showNavigation: Boolean = true,
    title: String = "Yanamix",
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val canOpenDrawer = showNavigation && layout == YanamixNavigationLayout.Bottom
    var sideNavigationExpanded by remember(layout) {
        mutableStateOf(layout == YanamixNavigationLayout.Side)
    }

    val topBar: @Composable () -> Unit = {
        if (backLabel != null || canOpenDrawer) {
            TopAppBar(
                title = { Text(text = backLabel ?: title) },
                navigationIcon = {
                    when {
                        backLabel != null && onBack != null -> YanamixIconButton(
                            onClick = onBack,
                            contentDescription = backLabel,
                        ) {
                            Text(text = "<")
                        }
                        canOpenDrawer -> YanamixIconButton(
                            onClick = { scope.launch { drawerState.open() } },
                            contentDescription = "打开导航",
                        ) {
                            Text(text = "...")
                        }
                    }
                },
            )
        }
    }

    val scaffoldContent: @Composable () -> Unit = {
        when (layout) {
            YanamixNavigationLayout.Bottom -> Scaffold(
                modifier = modifier,
                topBar = topBar,
                bottomBar = {
                    if (showNavigation) {
                        BottomNavigation(
                            items = compactItems,
                            onItemSelected = onItemSelected,
                        )
                    }
                },
                content = content,
            )
            YanamixNavigationLayout.Rail,
            YanamixNavigationLayout.Side,
            -> Scaffold(
                modifier = modifier,
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (showNavigation) {
                        SideNavigation(
                            items = items,
                            expanded = sideNavigationExpanded,
                            backLabel = backLabel,
                            onBack = onBack,
                            onExpandedChange = { sideNavigationExpanded = it },
                            onItemSelected = onItemSelected,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        content(PaddingValues())
                    }
                }
            }
        }
    }

    if (canOpenDrawer) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet {
                    DrawerNavigation(
                        items = items,
                        onItemSelected = { id ->
                            onItemSelected(id)
                            scope.launch { drawerState.close() }
                        },
                    )
                }
            },
            content = scaffoldContent,
        )
    } else {
        scaffoldContent()
    }
}

@Composable
private fun BottomNavigation(
    items: List<YanamixNavigationItem>,
    onItemSelected: (String) -> Unit,
) {
    NavigationBar {
        items.forEach { item ->
            NavigationBarItem(
                selected = item.selected,
                enabled = item.enabled,
                onClick = { onItemSelected(item.id) },
                icon = { Text(text = item.iconText) },
                label = { NavigationItemLabel(item) },
                alwaysShowLabel = true,
            )
        }
    }
}

@Composable
private fun SideNavigation(
    items: List<YanamixNavigationItem>,
    expanded: Boolean,
    backLabel: String?,
    onBack: (() -> Unit)?,
    onExpandedChange: (Boolean) -> Unit,
    onItemSelected: (String) -> Unit,
) {
    Surface(
        modifier = Modifier
            .width(if (expanded) SideNavigationExpandedWidth else SideNavigationCollapsedWidth)
            .fillMaxHeight(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(vertical = spacingM),
        ) {
            if (backLabel != null && onBack != null) {
                SideNavigationBackItem(
                    expanded = expanded,
                    backLabel = backLabel,
                    onBack = onBack,
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS))
            }
            SideNavigationToggle(
                expanded = expanded,
                onExpandedChange = onExpandedChange,
            )
            HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS))
            PlacedNavigationItems(
                items = items,
                mainItem = { item ->
                    SideNavigationItem(
                        item = item,
                        expanded = expanded,
                        onClick = { onItemSelected(item.id) },
                    )
                },
            )
        }
    }
}

@Composable
private fun SideNavigationBackItem(
    expanded: Boolean,
    backLabel: String,
    onBack: () -> Unit,
) {
    if (expanded) {
        NavigationDrawerItem(
            selected = false,
            onClick = onBack,
            icon = { Text(text = "<") },
            label = { Text(text = backLabel) },
            modifier = Modifier.padding(horizontal = spacingS),
        )
    } else {
        CollapsedNavigationSurface(
            selected = false,
            enabled = true,
            contentDescription = backLabel,
            onClick = onBack,
        ) {
            Text(text = "<")
        }
    }
}

@Composable
private fun SideNavigationToggle(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
) {
    if (expanded) {
        NavigationDrawerItem(
            selected = false,
            onClick = { onExpandedChange(false) },
            icon = { Text(text = "<") },
            label = { Text(text = "收起") },
            modifier = Modifier.padding(horizontal = spacingS),
        )
    } else {
        CollapsedNavigationSurface(
            selected = false,
            enabled = true,
            contentDescription = "展开侧边栏",
            onClick = { onExpandedChange(true) },
        ) {
            Text(text = ">")
        }
    }
}

@Composable
private fun SideNavigationItem(
    item: YanamixNavigationItem,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    if (expanded) {
        NavigationDrawerItem(
            selected = item.selected,
            onClick = { if (item.enabled) onClick() },
            icon = { Text(text = item.iconText) },
            label = { NavigationItemLabel(item) },
            modifier = Modifier
                .padding(horizontal = spacingS)
                .navigationDisabledSemantics(item),
        )
    } else {
        CollapsedNavigationSurface(
            selected = item.selected,
            enabled = item.enabled,
            contentDescription = item.navigationContentDescription(),
            onClick = onClick,
            modifier = Modifier.navigationDisabledSemantics(item),
        ) {
            Text(text = item.iconText)
        }
    }
}

@Composable
private fun CollapsedNavigationSurface(
    selected: Boolean,
    enabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .padding(horizontal = spacingS)
            .fillMaxWidth()
            .height(SideNavigationItemHeight)
            .semantics {
                this.contentDescription = contentDescription
            },
        shape = MaterialTheme.shapes.large,
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            Color.Transparent
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

@Composable
private fun DrawerNavigation(
    items: List<YanamixNavigationItem>,
    onItemSelected: (String) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = spacingM)) {
        PlacedNavigationItems(
            items = items,
            mainItem = { item ->
                NavigationDrawerItem(
                    selected = item.selected,
                    onClick = { if (item.enabled) onItemSelected(item.id) },
                    icon = { Text(text = item.iconText) },
                    label = { NavigationItemLabel(item) },
                    modifier = Modifier
                        .padding(horizontal = spacingS)
                        .navigationDisabledSemantics(item),
                )
            },
        )
    }
}

@Composable
private fun ColumnScope.PlacedNavigationItems(
    items: List<YanamixNavigationItem>,
    mainItem: @Composable (YanamixNavigationItem) -> Unit,
) {
    val topItems = items.filter { it.placement == YanamixNavigationPlacement.Top }
    val mainItems = items.filter { it.placement == YanamixNavigationPlacement.Main }
    val bottomItems = items.filter { it.placement == YanamixNavigationPlacement.Bottom }

    topItems.forEach { item -> mainItem(item) }
    if (topItems.isNotEmpty()) {
        HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS))
    }
    Spacer(modifier = Modifier.weight(1f))
    mainItems.forEach { item -> mainItem(item) }
    Spacer(modifier = Modifier.weight(1f))
    if (bottomItems.isNotEmpty()) {
        HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS))
        bottomItems.forEach { item -> mainItem(item) }
    }
}

@Composable
private fun NavigationItemLabel(item: YanamixNavigationItem) {
    Column {
        Text(
            text = item.label,
            color = if (item.enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!item.enabled && item.disabledLabel != null) {
            Text(
                text = item.disabledLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun Modifier.navigationDisabledSemantics(item: YanamixNavigationItem): Modifier =
    if (item.enabled) this else semantics { disabled() }

private fun YanamixNavigationItem.navigationContentDescription(): String =
    if (!enabled && disabledLabel != null) {
        "$label $disabledLabel"
    } else {
        label
    }
