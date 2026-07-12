package me.paxton.yanamix.feature.iconmanagement

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

@Composable
fun IconManagementRoute(
    mode: IconManagementMode,
    holder: IconManagementStateHolder,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    val state by holder.state.collectAsState()

    IconManagementScreen(
        mode = mode,
        state = state,
        onRetry = holder::retry,
        onBack = onBack,
        onImportPack = holder::importPack,
        onUpdatePack = { pack -> holder.updatePack(pack.id.value) },
        onUpdateAll = holder::updateAll,
        onDeleteSelectedPack = holder::deleteSelectedPack,
        onSelectPack = holder::selectPack,
        onReorderPacks = holder::reorderPacks,
        onQueryChange = holder::updateQuery,
        onPickIcon = { icon -> holder.pickIcon(icon) { onDone() } },
        onVisibleIconsChanged = holder::cacheVisibleIcons,
    )
}
