package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.adaptive.WindowSizeClass
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout

class AppNavigationPresentationResponsiveTest {

    @Test
    fun portraitAlwaysUsesBottomNavigation() {
        assertEquals(
            YanamixNavigationLayout.Bottom,
            navigationLayoutFor(OrientationUi.PortraitUi, AdaptiveLayoutSize.Touch, WindowSizeClass.Compact),
        )
        assertEquals(
            YanamixNavigationLayout.Bottom,
            navigationLayoutFor(OrientationUi.PortraitUi, AdaptiveLayoutSize.Pointer, WindowSizeClass.Compact),
        )
    }

    @Test
    fun desktopPointerUsesRailAtMediumAndSideAtExpanded() {
        assertEquals(
            YanamixNavigationLayout.Rail,
            navigationLayoutFor(OrientationUi.LandscapeUi, AdaptiveLayoutSize.Pointer, WindowSizeClass.Medium),
        )
        assertEquals(
            YanamixNavigationLayout.Side,
            navigationLayoutFor(OrientationUi.LandscapeUi, AdaptiveLayoutSize.Pointer, WindowSizeClass.Expanded),
        )
    }

    @Test
    fun touchLandscapeUsesRailAndRemoteUsesSide() {
        assertEquals(
            YanamixNavigationLayout.Rail,
            navigationLayoutFor(OrientationUi.LandscapeUi, AdaptiveLayoutSize.Touch, WindowSizeClass.Medium),
        )
        assertEquals(
            YanamixNavigationLayout.Rail,
            navigationLayoutFor(OrientationUi.LandscapeUi, AdaptiveLayoutSize.Touch, WindowSizeClass.Expanded),
        )
        assertEquals(
            YanamixNavigationLayout.Side,
            navigationLayoutFor(OrientationUi.LandscapeUi, AdaptiveLayoutSize.Remote, WindowSizeClass.Medium),
        )
        assertEquals(
            YanamixNavigationLayout.Side,
            navigationLayoutFor(OrientationUi.LandscapeUi, AdaptiveLayoutSize.Remote, WindowSizeClass.Expanded),
        )
    }
}
