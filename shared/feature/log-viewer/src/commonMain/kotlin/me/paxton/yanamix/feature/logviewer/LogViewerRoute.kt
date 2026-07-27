package me.paxton.yanamix.feature.logviewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

@Composable
fun LogViewerRoute(
    holder: LogViewerStateHolder,
) {
    val state by holder.state.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        holder.load()
    }

    LogViewerScreen(
        state = state,
        onFilterLevelSelected = { level ->
            scope.launch {
                holder.filterByLevel(level)
            }
        },
        onClearLogs = {
            scope.launch {
                holder.clearLogs()
            }
        },
    )
}
