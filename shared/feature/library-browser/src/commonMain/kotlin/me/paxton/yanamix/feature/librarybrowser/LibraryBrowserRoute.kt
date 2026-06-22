package me.paxton.yanamix.feature.librarybrowser

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.GenreRef
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.repository.MediaRepository

@Composable
fun LibraryBrowserRoute(
    serverId: ServerId,
    libraryId: LibraryId,
    libraryName: String,
    mediaRepo: MediaRepository,
    onMediaClick: (MediaRef) -> Unit,
    onGenreClick: (GenreRef) -> Unit,
    onFolderClick: (MediaRef, String) -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scope = rememberCoroutineScope()
    val holder = remember(serverId, libraryId, libraryName) {
        LibraryBrowserStateHolder(mediaRepo, serverId, libraryId, libraryName, scope)
    }
    val state by holder.state.collectAsState()

    LibraryBrowserScreen(
        state = state,
        onTabSelected = { holder.selectTab(it) },
        onRetry = { holder.retry() },
        onMediaClick = onMediaClick,
        onGenreClick = onGenreClick,
        onFolderClick = onFolderClick,
        contentPadding = contentPadding,
    )
}

@Composable
fun MediaListRoute(
    serverId: ServerId,
    libraryId: LibraryId,
    title: String,
    filter: MediaListFilter,
    mediaRepo: MediaRepository,
    onMediaClick: (MediaRef) -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scope = rememberCoroutineScope()
    val holder = remember(serverId, libraryId, title, filter) {
        MediaListStateHolder(mediaRepo, serverId, libraryId, title, filter, scope)
    }
    val state by holder.state.collectAsState()

    MediaListScreen(
        state = state,
        onRetry = { holder.retry() },
        onMediaClick = onMediaClick,
        contentPadding = contentPadding,
    )
}
