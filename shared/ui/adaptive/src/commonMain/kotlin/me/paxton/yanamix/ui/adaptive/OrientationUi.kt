package me.paxton.yanamix.ui.adaptive

enum class OrientationUi {

    PortraitUi,

    LandscapeUi;

    companion object {
        fun fromWindowSizeClass(windowSizeClass: WindowSizeClass): OrientationUi = when (windowSizeClass) {
            WindowSizeClass.Compact -> PortraitUi
            WindowSizeClass.Medium,
            WindowSizeClass.Expanded,
            -> LandscapeUi
        }
    }
}
