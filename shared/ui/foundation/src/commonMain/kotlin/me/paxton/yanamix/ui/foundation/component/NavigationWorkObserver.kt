package me.paxton.yanamix.ui.foundation.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned

/** Optional numerical observation; implementations must not write Compose state or perform IO. */
interface NavigationWorkObserver {
    fun nowNanos(): Long
    fun span(stage: NavigationWorkStage, operation: String, startNanos: Long, endNanos: Long)
}

enum class NavigationWorkStage { Shell, Entry, Sidebar, SidebarListState, SidebarReorderItem, SidebarActions, SidebarServerContent }

val LocalNavigationWorkObserver = staticCompositionLocalOf<NavigationWorkObserver?> { null }

/** Begin to successful composition commit is an elapsed range, not exclusive CPU time. */
@Composable
fun ObserveNavigationComposition(observer: NavigationWorkObserver?, stage: NavigationWorkStage) {
    if (observer != null) {
        val start = observer.nowNanos()
        SideEffect { observer.span(stage, "composition", start, observer.nowNanos()) }
    }
}

/** Times the actual operations. A positioned callback is deliberately only a zero-length marker. */
fun Modifier.observeNavigationWork(observer: NavigationWorkObserver?, stage: NavigationWorkStage): Modifier {
    if (observer == null) return this
    return layout { measurable, constraints ->
        val start = observer.nowNanos()
        val placeable = try {
            measurable.measure(constraints)
        } finally {
            observer.span(stage, "measure", start, observer.nowNanos())
        }
        layout(placeable.width, placeable.height) {
            val placementStart = observer.nowNanos()
            try {
                placeable.placeRelative(0, 0)
            } finally {
                observer.span(stage, "place", placementStart, observer.nowNanos())
            }
        }
    }.drawWithContent {
        val start = observer.nowNanos()
        try {
            drawContent()
        } finally {
            observer.span(stage, "draw", start, observer.nowNanos())
        }
    }.onGloballyPositioned {
        val now = observer.nowNanos()
        observer.span(stage, "positioned", now, now)
    }
}
