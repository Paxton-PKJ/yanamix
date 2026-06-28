package me.paxton.yanamix.appshell.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.server.ServerProfile

class AppNavigationState {

    private val _currentRoute = MutableStateFlow<AppRoute>(AppRoute.Splash)
    val currentRoute: StateFlow<AppRoute> = _currentRoute.asStateFlow()

    private val _activeServer = MutableStateFlow<ServerProfile?>(null)
    val activeServer: StateFlow<ServerProfile?> = _activeServer.asStateFlow()

    private val _canGoBack = MutableStateFlow(false)
    val canGoBack: StateFlow<Boolean> = _canGoBack.asStateFlow()

    private val backStack = mutableListOf<AppRoute>()

    fun navigateTo(route: AppRoute) {
        when (route) {
            is AppRoute.Splash -> backStack.clear()
            is AppRoute.ServerManagement,
            is AppRoute.Library,
            is AppRoute.Search,
            is AppRoute.Settings,
            -> backStack.clear()
            else -> backStack.add(_currentRoute.value)
        }
        _currentRoute.value = route
        syncCanGoBack()
    }

    /**
     * Swaps the current route in place without touching the back stack, so a subsequent goBack()
     * returns to whatever preceded the route being replaced. Used to switch the player to a sibling
     * episode: the back target stays the details page, not the previously-watched episode.
     */
    fun replaceCurrent(route: AppRoute) {
        _currentRoute.value = route
        syncCanGoBack()
    }

    fun goBack(): Boolean {
        if (backStack.isEmpty()) return false
        // Android runtime may not provide Java's list tail-removal API; keep removal on the
        // long-supported MutableList.removeAt path.
        _currentRoute.value = backStack.removeAt(backStack.lastIndex)
        syncCanGoBack()
        return true
    }

    fun setActiveServer(server: ServerProfile) {
        _activeServer.value = server
    }

    private fun syncCanGoBack() {
        _canGoBack.value = backStack.isNotEmpty()
    }
}
