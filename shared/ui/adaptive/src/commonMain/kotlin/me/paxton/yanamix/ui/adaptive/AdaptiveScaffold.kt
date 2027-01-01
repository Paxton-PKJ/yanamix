package me.paxton.yanamix.ui.adaptive

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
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
    // 上一次提交的宽度档位，供迟滞判定（WindowSizeClass.next）。普通字段而非快照状态：它只在组合提交后
    // 记录、在下一次测量时读取，读写都不应触发重组。
    val lastWindowSizeClass = remember { WindowSizeClassMemory() }
    BoxWithConstraints(modifier = modifier) {
        val windowSizeClass = WindowSizeClass.next(maxWidth, lastWindowSizeClass.value)
        SideEffect { lastWindowSizeClass.value = windowSizeClass }
        val layoutProfile = LayoutProfile.fromWindowSizeClass(windowSizeClass)
        val orientationUi = OrientationUi.fromWindowSizeClass(windowSizeClass)
        val isTv = uiFormFactor == UiFormFactor.Tv
        val layoutSpec = AdaptiveLayoutSpec.from(
            windowWidth = maxWidth,
            windowHeight = maxHeight,
            windowSizeClass = windowSizeClass,
            layoutProfile = layoutProfile,
            orientationUi = orientationUi,
            adaptiveLayoutSize = adaptiveLayoutSize,
            isTv = isTv,
        )

        CompositionLocalProvider(
            LocalWindowSizeClass provides windowSizeClass,
            LocalLayoutProfile provides layoutProfile,
            LocalInputMode provides inputMode,
            LocalAdaptiveLayoutSize provides adaptiveLayoutSize,
            LocalUiFormFactor provides uiFormFactor,
            LocalIsTv provides isTv,
            LocalOrientationUi provides orientationUi,
            LocalAdaptiveLayoutSpec provides layoutSpec,
        ) {
            content()
        }
    }
}

private class WindowSizeClassMemory {
    var value: WindowSizeClass? = null
}
