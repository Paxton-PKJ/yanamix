package me.paxton.yanamix.feature.iconmanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class IconManagementOccupiedErrorTest {

    @Test
    fun occupiedByServersErrorUsesPluralResourcesAcrossLocales() = runTest {
        val counts = listOf(0, 1, 2)
        val expectedEnglish = listOf(
            "This icon pack is used by 0 servers.",
            "This icon pack is used by 1 server.",
            "This icon pack is used by 2 servers.",
        )
        val expectedChinese = listOf(
            "该图标包正在被 0 个服务器使用。",
            "该图标包正在被 1 个服务器使用。",
            "该图标包正在被 2 个服务器使用。",
        )

        counts.forEachIndexed { index, count ->
            val error = DomainError.Validation(
                message = "fallback",
                detail = DomainError.ValidationDetail.IconPackOccupiedByServers(count),
            )
            assertEquals(expectedEnglish[index], error.toDisplayMessage(AppDisplayLanguage.English))
            assertEquals(expectedChinese[index], error.toDisplayMessage(AppDisplayLanguage.SimplifiedChinese))
        }
    }
}
