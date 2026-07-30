package me.paxton.yanamix.ui.adaptive

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class AdaptiveProfileModelTest {
    @Test
    fun inputProfileRemainsCompatibleAliasForInputMode() {
        val inputProfile: InputProfile = InputMode.Touch

        assertEquals(InputMode.Touch, inputProfile)
        assertEquals(InputMode.Pointer, InputProfile.Pointer)
        assertEquals(InputMode.Remote, InputProfile.Remote)
    }

    @Test
    fun tvFormFactorUsesRemoteLayoutSizeByDefault() {
        val size = AdaptiveLayoutSize.from(
            inputMode = InputMode.Touch,
            uiFormFactor = UiFormFactor.Tv,
        )

        assertEquals(AdaptiveLayoutSize.Remote, size)
    }

    @Test
    fun desktopPointerUsesPointerLayoutSize() {
        val size = AdaptiveLayoutSize.from(
            inputMode = InputMode.Pointer,
            uiFormFactor = UiFormFactor.Desktop,
        )

        assertEquals(AdaptiveLayoutSize.Pointer, size)
    }

    @Test
    fun compactWindowUsesPortraitUiAndWiderWindowsUseLandscapeUi() {
        assertEquals(
            OrientationUi.PortraitUi,
            OrientationUi.fromWindowSizeClass(WindowSizeClass.Compact),
        )
        assertEquals(
            OrientationUi.LandscapeUi,
            OrientationUi.fromWindowSizeClass(WindowSizeClass.Medium),
        )
        assertEquals(
            OrientationUi.LandscapeUi,
            OrientationUi.fromWindowSizeClass(WindowSizeClass.Expanded),
        )
    }

    @Test
    fun formContentMaxWidthMatchesReadableSettingsColumnToken() {
        // 与 FormContentWidth.kt 注释中的桌面设置可读列宽上限保持一致，防止静默改数。
        assertEquals(720.dp, FormContentMaxWidth)
    }
}
