package me.paxton.yanamix.feature.persondetails

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.repository.MediaRepository

@Composable
fun PersonDetailsRoute(
    personRef: PersonRef,
    mediaRepo: MediaRepository,
    onMediaClick: (MediaRef) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scope = rememberCoroutineScope()
    val holder = remember(personRef) {
        PersonDetailsStateHolder(
            mediaRepo = mediaRepo,
            ref = personRef,
            scope = scope,
        )
    }
    val state by holder.state.collectAsState()

    PersonDetailsScreen(
        state = state,
        onRetry = { holder.retry() },
        onMediaClick = onMediaClick,
        onBack = onBack,
        contentPadding = contentPadding,
    )
}
