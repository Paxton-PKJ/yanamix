package me.paxton.yanamix.feature.persondetails

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef

@Composable
fun PersonDetailsRoute(
    holder: PersonDetailsStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val state by holder.state.collectAsState()

    PersonDetailsScreen(
        state = state,
        onRetry = { holder.retry() },
        onRefresh = { holder.forceRefresh() },
        onMediaClick = onMediaClick,
        onBack = onBack,
        contentPadding = contentPadding,
    )
}
