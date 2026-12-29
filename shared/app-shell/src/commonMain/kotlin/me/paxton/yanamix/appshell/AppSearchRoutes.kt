package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.navigation.NavTab
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.feature.search.AggregateSearchRoute
import me.paxton.yanamix.feature.search.AggregateSearchStateHolder
import me.paxton.yanamix.feature.search.SearchRoute
import me.paxton.yanamix.feature.search.SearchStateHolder

@Composable
internal fun SearchEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    activeServerState: State<ServerProfile?>,
    searchHolder: SearchStateHolder?,
    aggregateSearchHolder: AggregateSearchStateHolder?,
    aggregationEnabled: Boolean,
    requestServerLogin: (ServerId) -> Unit,
) {
    val activeServer by activeServerState
    // 聚合搜索不绑定单一 activeServer；仅单服务器模式进入登录态门控。
    if (aggregationEnabled && aggregateSearchHolder != null) {
        Box(Modifier.fillMaxSize().padding(padding)) {
            AggregateSearchRoute(
                holder = aggregateSearchHolder,
                onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                onPersonClick = { personRef -> nav.navigateTo(AppRoute.PersonDetails(personRef)) },
            )
        }
    } else {
        ActiveServerContent(
            target = ActiveServerContentTarget(activeServer, searchHolder),
            strings = strings,
            missingMessage = strings.missingServerForSearch,
            contentPadding = padding,
            label = "searchServerSession",
            onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
            onRelogin = requestServerLogin,
        ) { _, holder ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                SearchRoute(
                    holder = holder,
                    // 单服务器搜索结果进入媒体库标签并保留 Search 栈。
                    onMediaClick = { ref ->
                        nav.navigateToInTab(NavTab.Library, AppRoute.Details(ref))
                    },
                    onPersonClick = { personRef ->
                        nav.navigateToInTab(NavTab.Library, AppRoute.PersonDetails(personRef))
                    },
                )
            }
        }
    }
}
