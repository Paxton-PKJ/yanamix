package me.paxton.yanamix.appshell.navigation

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import me.paxton.yanamix.appshell.route.AppRoute

/**
 * One visit in a tab stack. Route equality describes a destination, not a visit's lifetime.
 * [contentKey] is a String so Nav3's default SaveableStateHolder decorator can save entry UI
 * state on Android as well as desktop. Back stacks themselves remain in memory; this does not
 * introduce process-death route restoration (see AppRoute's contract).
 */
class AppNavigationEntry internal constructor(
    val route: AppRoute,
    val contentKey: String,
) : NavKey

internal val LocalAppNavigationEntry = staticCompositionLocalOf<AppNavigationEntry> {
    error("A stack page must be rendered through appNavigationEntry")
}

/** Shared by the real App NavDisplay and integration tests; keep Nav3's default decorators. */
internal fun appNavigationEntry(
    entry: AppNavigationEntry,
    routeProvider: (AppRoute) -> NavEntry<AppRoute>,
): NavEntry<AppNavigationEntry> {
    val delegate = routeProvider(entry.route)
    return NavEntry(
        key = entry,
        contentKey = entry.contentKey,
        metadata = delegate.metadata,
    ) {
        CompositionLocalProvider(LocalAppNavigationEntry provides entry) {
            delegate.Content()
        }
    }
}
