package me.paxton.yanamix.appshell.diagnostics

import me.paxton.yanamix.ui.foundation.component.NavigationWorkObserver
import me.paxton.yanamix.ui.foundation.component.NavigationWorkStage

/** Adapter only: all navigation observations share the existing startup probe clock and sink. */
internal class LibraryNavigationStartupDiagnostics(private val probe: LibraryStartupProbe) : NavigationWorkObserver {
    override fun nowNanos(): Long = probe.nowNanos()

    override fun span(stage: NavigationWorkStage, operation: String, startNanos: Long, endNanos: Long) {
        val phase = when (stage) {
            NavigationWorkStage.Shell -> "navigation.shell"
            NavigationWorkStage.Entry -> "navigation.entry"
            NavigationWorkStage.Sidebar -> "navigation.sidebar"
            NavigationWorkStage.SidebarListState -> "navigation.sidebar.list-state"
            NavigationWorkStage.SidebarReorderItem -> "navigation.sidebar.reorder-item"
            NavigationWorkStage.SidebarActions -> "navigation.sidebar.accessibility-actions"
            NavigationWorkStage.SidebarServerContent -> "navigation.sidebar.server-content"
        }
        probe.recordSpan("$phase.$operation", startNanos, endNanos)
    }
}
