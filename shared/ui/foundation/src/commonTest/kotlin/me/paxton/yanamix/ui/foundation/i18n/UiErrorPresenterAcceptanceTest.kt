package me.paxton.yanamix.ui.foundation.i18n

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

/**
 * Reusable business acceptance tests for count-dependent and parameterized [DomainErrorCode]
 * formatting via the public [presentDomainError] / [presentDomainErrorCode] entry points.
 */
class UiErrorPresenterAcceptanceTest {

    @Test
    fun iconPackOccupiedByServersCoversZeroOneTwoCounts() {
        assertEquals(
            "该图标包正在被 0 个服务器使用。",
            presentDomainError(
                DomainError.Validation("raw %s", code = DomainErrorCode.IconPackOccupiedByServers(0)),
                AppDisplayLanguage.SimplifiedChinese,
            ),
        )
        assertEquals(
            "该图标包正在被 1 个服务器使用。",
            presentDomainError(
                DomainError.Validation("raw %s", code = DomainErrorCode.IconPackOccupiedByServers(1)),
                AppDisplayLanguage.SimplifiedChinese,
            ),
        )
        assertEquals(
            "该图标包正在被 2 个服务器使用。",
            presentDomainError(
                DomainError.Validation("raw %s", code = DomainErrorCode.IconPackOccupiedByServers(2)),
                AppDisplayLanguage.SimplifiedChinese,
            ),
        )

        assertEquals(
            "This icon pack is used by 1 server.",
            presentDomainErrorCode(DomainErrorCode.IconPackOccupiedByServers(1), AppDisplayLanguage.English),
        )
        assertEquals(
            "This icon pack is used by 0 servers.",
            presentDomainErrorCode(DomainErrorCode.IconPackOccupiedByServers(0), AppDisplayLanguage.English),
        )
        assertEquals(
            "This icon pack is used by 2 servers.",
            presentDomainErrorCode(DomainErrorCode.IconPackOccupiedByServers(2), AppDisplayLanguage.English),
        )
    }

    @Test
    fun parameterizedErrorCodesPlaceArgumentsAndPreservePercentSigns() {
        val iconNameWithPercent = "100% 图标 (%s / %d / %1\$s)"
        val providerIdWithPercent = "provider%20%s%d%1\$s"

        assertEquals(
            "图标「$iconNameWithPercent」缺少图片链接。",
            presentDomainErrorCode(
                DomainErrorCode.IconPackMissingIconUrl(iconNameWithPercent),
                AppDisplayLanguage.SimplifiedChinese,
            ),
        )
        assertEquals(
            "Icon \"$iconNameWithPercent\" is missing an image URL.",
            presentDomainErrorCode(
                DomainErrorCode.IconPackMissingIconUrl(iconNameWithPercent),
                AppDisplayLanguage.English,
            ),
        )

        assertEquals(
            "未找到弹幕源：$providerIdWithPercent",
            presentDomainErrorCode(
                DomainErrorCode.DanmakuProviderNotFound(providerIdWithPercent),
                AppDisplayLanguage.SimplifiedChinese,
            ),
        )
        assertEquals(
            "Danmaku provider not found: $providerIdWithPercent",
            presentDomainErrorCode(
                DomainErrorCode.DanmakuProviderNotFound(providerIdWithPercent),
                AppDisplayLanguage.English,
            ),
        )

        val formatted = presentDomainError(
            DomainError.Validation(
                message = "RAW_DIAGNOSTIC %1\$s",
                code = DomainErrorCode.IconPackOccupiedByServers(2),
            ),
            AppDisplayLanguage.SimplifiedChinese,
        )
        assertFalse(formatted.contains("RAW_DIAGNOSTIC"))
    }
}
