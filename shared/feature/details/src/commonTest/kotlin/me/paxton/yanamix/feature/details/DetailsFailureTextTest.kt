package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationRecord
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.common_discard
import me.paxton.yanamix.ui.strings.common_retry
import me.paxton.yanamix.ui.strings.resolve

class DetailsFailureTextTest {
    @Test
    fun failedOperationTextUsesDisplayLanguageBranch() = runTest {
        val operation = PendingOperationRecord(
            id = 1L,
            serverId = "server-1",
            userId = "user-1",
            entityId = "media-1",
            kind = PendingOperationKind.SetFavorite,
            payload = "true",
            coalesceKey = "key",
            state = PendingOperationState.Failed,
            createdAtEpochMs = 1L,
            updatedAtEpochMs = 1L,
            attemptCount = 1L,
            nextAttemptAtEpochMs = null,
            responseReceivedAtEpochMs = 1L,
            lastErrorKind = "ResponseFailure",
            lastErrorDetail = "404",
        )

        try {
            assertEquals(
                "收藏同步失败: 404",
                resolveFailedOperationLabel(operation, AppDisplayLanguage.SimplifiedChinese),
            )
            assertEquals(
                "Favorite sync failed: 404",
                resolveFailedOperationLabel(operation, AppDisplayLanguage.English),
            )
            val stopOperation = operation.copy(kind = PendingOperationKind.ReportStop)
            assertEquals(
                "播放停止同步失败: 404",
                resolveFailedOperationLabel(stopOperation, AppDisplayLanguage.SimplifiedChinese),
            )
            assertEquals(
                "Playback stop sync failed: 404",
                resolveFailedOperationLabel(stopOperation, AppDisplayLanguage.English),
            )
            val retryZh = UiText.Resource(Res.string.common_retry).resolve(AppDisplayLanguage.SimplifiedChinese)
            val retryEn = UiText.Resource(Res.string.common_retry).resolve(AppDisplayLanguage.English)
            val discardZh = UiText.Resource(Res.string.common_discard).resolve(AppDisplayLanguage.SimplifiedChinese)
            val discardEn = UiText.Resource(Res.string.common_discard).resolve(AppDisplayLanguage.English)
            assertNotEquals(retryZh, retryEn)
            assertNotEquals(discardZh, discardEn)
            assertEquals("重试", retryZh)
            assertEquals("Retry", retryEn)
            assertEquals("丢弃", discardZh)
            assertEquals("Discard", discardEn)
        } finally {
            me.paxton.yanamix.ui.strings.applyPlatformLocale(AppDisplayLanguage.SimplifiedChinese)
        }
    }
}
