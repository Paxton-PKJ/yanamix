package me.paxton.yanamix.feature.iconmanagement

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.repository.ServerRepository

@Composable
fun IconManagementRoute(
    mode: IconManagementMode,
    iconPackRepository: IconPackRepository,
    serverRepository: ServerRepository,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val holder = remember(iconPackRepository, serverRepository, mode, scope) {
        IconManagementStateHolder(iconPackRepository, mode, scope)
    }
    val state by holder.state.collectAsState()

    IconManagementScreen(
        mode = mode,
        state = state,
        onRetry = holder::retry,
        onBack = onBack,
        onImportPack = holder::importPack,
        onUpdateSelectedPack = holder::updateSelectedPack,
        onUpdateAll = holder::updateAll,
        onDeleteSelectedPack = holder::deleteSelectedPack,
        onSelectPack = holder::selectPack,
        onQueryChange = holder::updateQuery,
        onPickIcon = { icon -> holder.pickIcon(icon) { onDone() } },
        onVisibleIconsChanged = holder::cacheVisibleIcons,
    )
}



