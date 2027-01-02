package me.paxton.yanamix.ui.foundation.state

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.ui.strings.UiText

class ErrorStateToUiTextTest {

    @Test
    fun nullCodeDomainErrorsDelegateToPresentDomainErrorAndHideRawMessage() {
        val rawMarker = "RAW_INTERNAL_SQLITE_TOKEN_42"
        val errors: List<DomainError> = listOf(
            DomainError.NetworkFailure(rawMarker),
            DomainError.ResponseFailure(rawMarker),
            DomainError.Unauthorized(rawMarker),
            DomainError.PermissionDenied(rawMarker),
            DomainError.NotFound(rawMarker),
            DomainError.Validation(rawMarker),
            DomainError.StorageFailure(rawMarker),
            DomainError.ExternalFailure(rawMarker, cause = "RAW_CAUSE_STACK_99"),
            DomainError.Unsupported(rawMarker),
            PlaybackError.MissingSession(rawMarker),
            PlaybackError.ReporterUnsupported(rawMarker),
            PlaybackError.AuthenticationExpired(rawMarker),
            PlaybackError.NetworkFailure(rawMarker),
            PlaybackError.ResponseFailure(rawMarker),
            PlaybackError.ResolverFailure(rawMarker),
            PlaybackError.StorageFailure(rawMarker, cause = "RAW_STORAGE_CAUSE_99"),
        )

        for (language in listOf(AppDisplayLanguage.SimplifiedChinese, AppDisplayLanguage.English)) {
            for (error in errors) {
                val uiText = error.toUiText(language)
                val rendered = (uiText as UiText.Raw).value
                assertEquals(
                    expected = presentDomainError(error, language),
                    actual = rendered,
                    message = "Expected toUiText($language) to match presentDomainError for ${error::class.simpleName}",
                )
                assertFalse(
                    rendered.contains(rawMarker),
                    "Raw message leaked into toUiText($language) for ${error::class.simpleName}: $rendered",
                )
                assertFalse(
                    rendered.contains("RAW_CAUSE"),
                    "Raw cause leaked into toUiText($language) for ${error::class.simpleName}: $rendered",
                )
            }
        }
    }

    @Test
    fun codedDomainErrorFormatsAccordingToRequestedLanguage() {
        val error = DomainError.ExternalFailure(
            message = "RAW_DANMAKU_ERROR",
            code = DomainErrorCode.DanmakuNoEnabledSources,
        )
        val zh = (error.toUiText(AppDisplayLanguage.SimplifiedChinese) as UiText.Raw).value
        val en = (error.toUiText(AppDisplayLanguage.English) as UiText.Raw).value

        assertEquals(presentDomainError(error, AppDisplayLanguage.SimplifiedChinese), zh)
        assertEquals(presentDomainError(error, AppDisplayLanguage.English), en)
        assertFalse(zh.contains("RAW_DANMAKU_ERROR"))
        assertFalse(en.contains("RAW_DANMAKU_ERROR"))
    }
}
