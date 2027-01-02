package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError

class AppShellMessagesTest {

    @Test
    fun toDisplayMessageDelegatesToPresentDomainErrorAndHidesRawMessageAndCause() {
        val rawMessage = "RAW_HTTP_500_INTERNAL_TRACE"
        val rawCause = "java.io.IOException: secret-host.internal:8096"
        val errors = listOf(
            DomainError.NetworkFailure(rawMessage),
            DomainError.ResponseFailure(rawMessage),
            DomainError.Unauthorized(rawMessage),
            DomainError.PermissionDenied(rawMessage),
            DomainError.NotFound(rawMessage),
            DomainError.Validation(rawMessage),
            DomainError.StorageFailure(rawMessage),
            DomainError.ExternalFailure(rawMessage, cause = rawCause),
            DomainError.Unsupported(rawMessage),
        )

        for (language in listOf(AppDisplayLanguage.SimplifiedChinese, AppDisplayLanguage.English)) {
            for (error in errors) {
                val display = error.toDisplayMessage(language)
                assertEquals(presentDomainError(error, language), display)
                assertFalse(
                    display.contains(rawMessage),
                    "Raw message leaked into toDisplayMessage($language): $display",
                )
                assertFalse(
                    display.contains(rawCause),
                    "Raw cause leaked into toDisplayMessage($language): $display",
                )
            }
        }
    }
}
