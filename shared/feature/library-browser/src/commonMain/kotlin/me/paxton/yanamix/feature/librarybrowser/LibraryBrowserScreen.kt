package me.paxton.yanamix.feature.librarybrowser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreRef
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCardMinCellWidth
import me.paxton.yanamix.ui.foundation.component.YanamixMediaGrid
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.component.YanamixSegmentedControl
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingXXL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS

@Composable
fun LibraryBrowserScreen(
    state: LibraryBrowserUiState,
    onTabSelected: (LibraryBrowserTab) -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onGenreClick: (GenreRef) -> Unit,
    onFolderClick: (MediaRef, String) -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val strings = libraryBrowserStrings()
    when (state) {
        is LibraryBrowserUiState.Loading -> LoadingState(message = strings.loading)
        is LibraryBrowserUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is LibraryBrowserUiState.Content -> YanamixRefreshablePage(
            isRefreshing = state.content.isRefreshing,
            onRefresh = onRefresh,
        ) {
            LibraryBrowserBody(
                content = state.content,
                strings = strings,
                onTabSelected = onTabSelected,
                onMediaClick = onMediaClick,
                onGenreClick = onGenreClick,
                onFolderClick = onFolderClick,
                contentPadding = contentPadding,
            )
        }
    }
}

@Composable
fun MediaListScreen(
    state: MediaListUiState,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val strings = libraryBrowserStrings()
    when (state) {
        is MediaListUiState.Loading -> LoadingState(message = strings.loading)
        is MediaListUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is MediaListUiState.Content -> YanamixRefreshablePage(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
        ) {
            MediaListContent(
                title = state.title,
                items = state.items,
                strings = strings,
                onMediaClick = onMediaClick,
                contentPadding = contentPadding,
            )
        }
    }
}

@Composable
private fun LibraryBrowserBody(
    content: LibraryBrowserContent,
    strings: LibraryBrowserStrings,
    onTabSelected: (LibraryBrowserTab) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onGenreClick: (GenreRef) -> Unit,
    onFolderClick: (MediaRef, String) -> Unit,
    contentPadding: PaddingValues,
) {
    val layoutDirection = LocalLayoutDirection.current
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val topInset = contentPadding.calculateTopPadding()
    val bottomInset = contentPadding.calculateBottomPadding()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = startInset + spacingL,
                top = topInset + 12.dp,
                end = endInset + spacingL,
            ),
    ) {
        PageTitle(title = content.libraryName)
        YanamixSegmentedControl(
            options = LibraryBrowserTab.entries,
            selected = content.selectedTab,
            label = { tab -> strings.tabLabel(tab) },
            onSelected = onTabSelected,
            modifier = Modifier.padding(top = spacingM),
        )
        Spacer(modifier = Modifier.height(spacingM))

        if (content.loadingTab == content.selectedTab) {
            LoadingState(message = strings.loading)
            return@Column
        }

        when (content.selectedTab) {
            LibraryBrowserTab.All -> MediaGrid(
                items = content.allItems.orEmpty(),
                emptyMessage = strings.emptyAll,
                bottomInset = bottomInset,
                onMediaClick = onMediaClick,
            )
            LibraryBrowserTab.Genres -> GenreGrid(
                genres = content.genres.orEmpty(),
                emptyMessage = strings.emptyGenres,
                bottomInset = bottomInset,
                onGenreClick = onGenreClick,
            )
            LibraryBrowserTab.Folders -> FolderGrid(
                folders = content.folders.orEmpty(),
                emptyMessage = strings.emptyFolders,
                bottomInset = bottomInset,
                onFolderClick = onFolderClick,
            )
        }
    }
}

@Composable
private fun MediaListContent(
    title: String,
    items: List<MediaItem>,
    strings: LibraryBrowserStrings,
    onMediaClick: (MediaRef) -> Unit,
    contentPadding: PaddingValues,
) {
    val layoutDirection = LocalLayoutDirection.current
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val topInset = contentPadding.calculateTopPadding()
    val bottomInset = contentPadding.calculateBottomPadding()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = startInset + spacingL,
                top = topInset + 12.dp,
                end = endInset + spacingL,
            ),
    ) {
        PageTitle(title = title)
        Spacer(modifier = Modifier.height(spacingM))
        MediaGrid(
            items = items,
            emptyMessage = strings.emptyMediaList,
            bottomInset = bottomInset,
            onMediaClick = onMediaClick,
        )
    }
}

@Composable
private fun PageTitle(
    title: String,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun MediaGrid(
    items: List<MediaItem>,
    emptyMessage: String,
    bottomInset: androidx.compose.ui.unit.Dp,
    onMediaClick: (MediaRef) -> Unit,
) {
    if (items.isEmpty()) {
        EmptyState(message = emptyMessage)
        return
    }
    // 直接复用媒体库页 [LibraryMediaPosterCard]，网格列宽下限用同一外包尺寸常量。
    YanamixMediaGrid(
        minCellWidth = LibraryMediaPosterCardMinCellWidth,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
        verticalArrangement = Arrangement.spacedBy(spacingM),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        items(items, key = { item -> item.ref.mediaId.value }) { item ->
            BrowserPosterCardSlot {
                LibraryMediaPosterCard(
                    media = item,
                    onClick = { onMediaClick(item.ref) },
                )
            }
        }
    }
}

@Composable
private fun GenreGrid(
    genres: List<Genre>,
    emptyMessage: String,
    bottomInset: androidx.compose.ui.unit.Dp,
    onGenreClick: (GenreRef) -> Unit,
) {
    if (genres.isEmpty()) {
        EmptyState(message = emptyMessage)
        return
    }
    YanamixMediaGrid(
        minCellWidth = LibraryMediaPosterCardMinCellWidth,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
        verticalArrangement = Arrangement.spacedBy(spacingM),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        items(genres, key = { genre -> genre.id.value }) { genre ->
            // 类型卡：同一 [LibraryMediaPosterCard]，无副标题/角标数据则按需省略。
            BrowserPosterCardSlot {
                LibraryMediaPosterCard(
                    title = genre.name,
                    images = genre.images,
                    onClick = {
                        onGenreClick(
                            GenreRef(
                                serverId = genre.serverId,
                                genreId = genre.id,
                                name = genre.name,
                            ),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun FolderGrid(
    folders: List<MediaItem>,
    emptyMessage: String,
    bottomInset: androidx.compose.ui.unit.Dp,
    onFolderClick: (MediaRef, String) -> Unit,
) {
    if (folders.isEmpty()) {
        EmptyState(message = emptyMessage)
        return
    }
    YanamixMediaGrid(
        minCellWidth = LibraryMediaPosterCardMinCellWidth,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
        verticalArrangement = Arrangement.spacedBy(spacingM),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        items(folders, key = { folder -> folder.ref.mediaId.value }) { folder ->
            BrowserPosterCardSlot {
                LibraryMediaPosterCard(
                    media = folder,
                    onClick = { onFolderClick(folder.ref, folder.title) },
                )
            }
        }
    }
}

/** 网格单元格内居中放置与媒体库页完全相同的海报卡，不另套尺寸或样式。 */
@Composable
private fun BrowserPosterCardSlot(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
        content = { content() },
    )
}

@Composable
private fun libraryBrowserStrings(): LibraryBrowserStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> LibraryBrowserStrings(
            loading = "正在加载媒体…",
            all = "全部",
            genres = "类型",
            folders = "文件夹",
            emptyAll = "该媒体库暂无媒体",
            emptyGenres = "该媒体库暂无类型",
            emptyFolders = "暂无文件夹",
            emptyMediaList = "暂无媒体",
        )
        else -> LibraryBrowserStrings(
            loading = "Loading media...",
            all = "All",
            genres = "Genres",
            folders = "Folders",
            emptyAll = "No media in this library",
            emptyGenres = "No genres in this library",
            emptyFolders = "No folders",
            emptyMediaList = "No media",
        )
    }

private data class LibraryBrowserStrings(
    val loading: String,
    val all: String,
    val genres: String,
    val folders: String,
    val emptyAll: String,
    val emptyGenres: String,
    val emptyFolders: String,
    val emptyMediaList: String,
) {
    fun tabLabel(tab: LibraryBrowserTab): String = when (tab) {
        LibraryBrowserTab.All -> all
        LibraryBrowserTab.Genres -> genres
        LibraryBrowserTab.Folders -> folders
    }
}
