package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.navigation.LocalAppNavigationEntry
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.feature.library.LibraryRoute
import me.paxton.yanamix.feature.library.LibraryStateHolder
import me.paxton.yanamix.feature.librarybrowser.LibraryBrowserRoute
import me.paxton.yanamix.feature.librarybrowser.LibraryBrowserStateHolder
import me.paxton.yanamix.feature.librarybrowser.LibraryBrowserUiState
import me.paxton.yanamix.feature.librarybrowser.MediaListRoute
import me.paxton.yanamix.feature.librarybrowser.MediaListStateHolder
import me.paxton.yanamix.feature.librarybrowser.MediaListUiState
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.PageBackAction
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import androidx.compose.runtime.MutableState

@Composable
internal fun LibraryEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    activeServerState: State<ServerProfile?>,
    libraryHolder: LibraryStateHolder?,
    libraryTopStartInset: Dp,
    libraryNavButtonTopAnchor: Dp,
    libraryDynamicThemeEnabled: Boolean,
    frostedPageBackgroundEnabled: Boolean,
    onSceneSeedChange: (Color?) -> Unit,
    onPageBackdropChange: (String?) -> Unit,
    requestServerLogin: (ServerId) -> Unit,
) {
    val activeServer by activeServerState
    // 活动服务器身份或登录态变化时以 holder 一并作为过渡目标：退出登录后旧页面淡出，
    // 新目标显示重新登录；同服务器重新认证后 holder 重建并淡入。取消钉选不改变 activeServer，
    // 因此不会触发此过渡（ADR-0044 v2.0）。
    ActiveServerContent(
        target = ActiveServerContentTarget(activeServer, libraryHolder),
        strings = strings,
        missingMessage = strings.missingServerForLibrary,
        contentPadding = padding,
        label = "libraryServerSwitch",
        onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
        onRelogin = requestServerLogin,
    ) { server, holder ->
        LibraryRoute(
            holder = holder,
            server = server,
            topStartInset = libraryTopStartInset,
            topAnchor = libraryNavButtonTopAnchor,
            onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
            onWatchHistoryClick = { detailsRef, playbackTargetRef ->
                nav.navigateTo(AppRoute.Details(detailsRef, playbackTargetRef))
            },
            onLibraryClick = { lib -> nav.navigateTo(AppRoute.LibraryBrowse(lib.id, lib.name)) },
            dynamicThemeEnabled = libraryDynamicThemeEnabled,
            frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
            onSceneSeedChange = onSceneSeedChange,
            onPageBackdropChange = onPageBackdropChange,
            contentPadding = padding,
        )
    }
}

@Composable
internal fun LibraryBrowseEntryContent(
    route: AppRoute.LibraryBrowse,
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    activeServerState: State<ServerProfile?>,
    requestServerLogin: (ServerId) -> Unit,
    mediaRepo: MediaRepository,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
) {
    val activeServer by activeServerState
    ActiveServerContent(
        target = ActiveServerContentTarget(activeServer, Unit),
        strings = strings,
        missingMessage = strings.missingServerForLibrary,
        contentPadding = padding,
        label = "libraryBrowseServerSession",
        onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
        onRelogin = requestServerLogin,
    ) { server, _ ->
        val holder = nav.entryHolder(LocalAppNavigationEntry.current) { scope ->
            LibraryBrowserStateHolder(
                mediaRepo, server.id, route.libraryId, route.libraryName, scope,
            )
        }
        // 库名作顶栏标题与返回同行；刷新与返回同行（指针/遥控）。
        val browseInputMode = LocalInputMode.current
        val browseState by holder.state.collectAsState()
        PageBackAction(
            backLabel = route.backLabel(strings) ?: strings.back,
            onBack = { nav.goBack() },
            layout = navigationLayout,
            contentPadding = padding,
            contentTopInset = windowContentTopPadding,
            title = route.libraryName,
            trailingAction = if (
                browseInputMode != InputMode.Touch &&
                browseState is LibraryBrowserUiState.Content
            ) {
                { buttonTint ->
                    val content = (browseState as LibraryBrowserUiState.Content).content
                    YanamixRefreshButton(
                        isRefreshing = content.isRefreshing,
                        onRefresh = { holder.forceRefresh() },
                        tint = buttonTint,
                    )
                }
            } else {
                null
            },
        ) { backAwarePadding ->
            LibraryBrowserRoute(
                holder = holder,
                onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                onWatchHistoryClick = { detailsRef, playbackTargetRef ->
                    nav.navigateTo(AppRoute.Details(detailsRef, playbackTargetRef))
                },
                onGenreClick = { genreRef ->
                    nav.navigateTo(
                        AppRoute.MediaList(
                            serverId = server.id,
                            libraryId = route.libraryId,
                            title = genreRef.name,
                            filter = MediaListFilter.Genre(genreRef),
                        ),
                    )
                },
                onTagClick = { tagRef ->
                    nav.navigateTo(
                        AppRoute.MediaList(
                            serverId = server.id,
                            libraryId = route.libraryId,
                            title = tagRef.name,
                            filter = MediaListFilter.Tag(tagRef),
                        ),
                    )
                },
                onFolderClick = { folderRef, folderTitle ->
                    nav.navigateTo(
                        AppRoute.MediaList(
                            serverId = server.id,
                            libraryId = route.libraryId,
                            title = folderTitle,
                            filter = MediaListFilter.Folder(folderRef),
                        ),
                    )
                },
                contentPadding = backAwarePadding,
            )
        }
    }
}

@Composable
internal fun MediaListEntryContent(
    route: AppRoute.MediaList,
    loggedOutServersState: MutableState<Map<ServerId, String>>,
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    activeServerState: State<ServerProfile?>,
    requestServerLogin: (ServerId) -> Unit,
    isServerLoggedIn: (ServerId) -> Boolean,
    mediaRepo: MediaRepository,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
) {
    val activeServer by activeServerState
    var loggedOutServers by loggedOutServersState
    val serverId = route.serverId
    val serverName = activeServer?.takeIf { it.id == serverId }?.name
        ?: loggedOutServers[serverId]
        ?: serverId.value
    ServerBoundContent(
        loggedIn = isServerLoggedIn(serverId),
        serverId = serverId,
        serverName = serverName,
        strings = strings,
        contentPadding = padding,
        label = "mediaListServerSession",
        onRelogin = requestServerLogin,
    ) {
        val holder = nav.entryHolder(LocalAppNavigationEntry.current) { scope ->
            MediaListStateHolder(
                mediaRepo,
                route.serverId,
                route.libraryId,
                route.title,
                route.filter,
                scope,
            )
        }
        // 列表标题（流派名/文件夹名）与返回同行；刷新与返回同行（指针/遥控）。
        val mediaListInputMode = LocalInputMode.current
        val mediaListState by holder.state.collectAsState()
        PageBackAction(
            backLabel = route.backLabel(strings) ?: strings.back,
            onBack = { nav.goBack() },
            layout = navigationLayout,
            contentPadding = padding,
            contentTopInset = windowContentTopPadding,
            title = route.title,
            trailingAction = if (
                mediaListInputMode != InputMode.Touch &&
                mediaListState is MediaListUiState.Content
            ) {
                { buttonTint ->
                    val content = mediaListState as MediaListUiState.Content
                    YanamixRefreshButton(
                        isRefreshing = content.isRefreshing,
                        onRefresh = { holder.forceRefresh() },
                        tint = buttonTint,
                    )
                }
            } else {
                null
            },
        ) { backAwarePadding ->
            MediaListRoute(
                holder = holder,
                onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                contentPadding = backAwarePadding,
            )
        }
    }
}
