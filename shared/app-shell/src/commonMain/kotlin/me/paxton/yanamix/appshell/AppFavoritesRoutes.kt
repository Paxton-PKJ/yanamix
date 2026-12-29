package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.feature.aggregatehistory.AggregateHistoryRoute
import me.paxton.yanamix.feature.aggregatehistory.AggregateHistoryStateHolder
import me.paxton.yanamix.feature.favorites.AggregateFavoritesRoute
import me.paxton.yanamix.feature.favorites.AggregateFavoritesStateHolder
import me.paxton.yanamix.feature.favorites.FavoritesRoute
import me.paxton.yanamix.feature.favorites.FavoritesStateHolder

@Composable
internal fun FavoritesEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    activeServerState: State<ServerProfile?>,
    favoritesHolder: FavoritesStateHolder?,
    aggregateFavoritesHolder: AggregateFavoritesStateHolder?,
    aggregationEnabled: Boolean,
    requestServerLogin: (ServerId) -> Unit,
) {
    val activeServer by activeServerState
    // 聚合收藏不绑定单一 activeServer；仅单服务器模式进入登录态门控。
    if (aggregationEnabled && aggregateFavoritesHolder != null) {
        Box(Modifier.fillMaxSize().padding(padding)) {
            AggregateFavoritesRoute(
                holder = aggregateFavoritesHolder,
                onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                onPersonClick = { personRef -> nav.navigateTo(AppRoute.PersonDetails(personRef)) },
                onEpisodeClick = { seriesRef, episodeRef ->
                    nav.navigateTo(AppRoute.Details(seriesRef, episodeRef))
                },
            )
        }
    } else {
        ActiveServerContent(
            target = ActiveServerContentTarget(activeServer, favoritesHolder),
            strings = strings,
            missingMessage = strings.missingServerForFavorites,
            contentPadding = padding,
            label = "favoritesServerSession",
            onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
            onRelogin = requestServerLogin,
        ) { _, holder ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                FavoritesRoute(
                    holder = holder,
                    onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                    onPersonClick = { personRef -> nav.navigateTo(AppRoute.PersonDetails(personRef)) },
                    onEpisodeClick = { seriesRef, episodeRef ->
                        nav.navigateTo(AppRoute.Details(seriesRef, episodeRef))
                    },
                )
            }
        }
    }
}

@Composable
internal fun AggregateHistoryEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    aggregateHistoryHolder: AggregateHistoryStateHolder?,
) {
    Box(Modifier.fillMaxSize().padding(padding)) {
        if (aggregateHistoryHolder != null) {
            AggregateHistoryRoute(
                holder = aggregateHistoryHolder,
                onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                onEpisodeClick = { seriesRef, episodeRef ->
                    nav.navigateTo(AppRoute.Details(seriesRef, episodeRef))
                },
            )
        } else {
            MissingServerContent(
                message = strings.aggregationDisabled,
                onOpenServerManagement = { nav.navigateTo(AppRoute.Settings) },
            )
        }
    }
}
