package me.paxton.yanamix.ui.adaptive

enum class LayoutProfile {

    SinglePane,

    DualPane,

    Grid;

    companion object {
        fun fromWindowSizeClass(windowSizeClass: WindowSizeClass): LayoutProfile = when (windowSizeClass) {
            WindowSizeClass.Compact -> SinglePane
            WindowSizeClass.Medium -> DualPane
            WindowSizeClass.Expanded -> Grid
        }
    }
}
