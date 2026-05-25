package me.paxton.yanamix.ui.adaptive

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

val LocalWindowSizeClass = compositionLocalOf { WindowSizeClass.Compact }

val LocalLayoutProfile = compositionLocalOf { LayoutProfile.SinglePane }

val LocalInputProfile = compositionLocalOf { InputProfile.Touch }

@Composable
fun AdaptiveScaffold(
    modifier: Modifier = Modifier,
    inputProfile: InputProfile = InputProfile.Touch,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = modifier) {
        val windowSizeClass = WindowSizeClass.fromWidth(maxWidth)
        val layoutProfile = LayoutProfile.fromWindowSizeClass(windowSizeClass)

        CompositionLocalProvider(
            LocalWindowSizeClass provides windowSizeClass,
            LocalLayoutProfile provides layoutProfile,
            LocalInputProfile provides inputProfile,
        ) {
            content()
        }
    }
}
