package me.paxton.yanamix.ui.adaptive

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

val LocalWindowSizeClass = compositionLocalOf { WindowSizeClass.Compact }

val LocalLayoutProfile = compositionLocalOf { LayoutProfile.SinglePane }

val LocalInputMode = compositionLocalOf { InputMode.Touch }

val LocalInputProfile: ProvidableCompositionLocal<InputProfile>
    get() = LocalInputMode

val LocalAdaptiveLayoutSize = compositionLocalOf { AdaptiveLayoutSize.Touch }

val LocalUiFormFactor = compositionLocalOf { UiFormFactor.Handheld }

val LocalIsTv = compositionLocalOf { false }

val LocalOrientationUi = compositionLocalOf { OrientationUi.PortraitUi }

@Composable
fun AdaptiveScaffold(
    modifier: Modifier = Modifier,
    inputMode: InputMode = InputMode.Touch,
    uiFormFactor: UiFormFactor = UiFormFactor.Handheld,
    adaptiveLayoutSize: AdaptiveLayoutSize = AdaptiveLayoutSize.from(inputMode, uiFormFactor),
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = modifier) {
        val windowSizeClass = WindowSizeClass.fromWidth(maxWidth)
        val layoutProfile = LayoutProfile.fromWindowSizeClass(windowSizeClass)
        val orientationUi = OrientationUi.fromWindowSizeClass(windowSizeClass)

        CompositionLocalProvider(
            LocalWindowSizeClass provides windowSizeClass,
            LocalLayoutProfile provides layoutProfile,
            LocalInputMode provides inputMode,
            LocalAdaptiveLayoutSize provides adaptiveLayoutSize,
            LocalUiFormFactor provides uiFormFactor,
            LocalIsTv provides (uiFormFactor == UiFormFactor.Tv),
            LocalOrientationUi provides orientationUi,
        ) {
            content()
        }
    }
}
