package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationRecord
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class DetailsFailureTextTest {
    @Test
    fun failedOperationTextUsesDisplayLanguageBranch() {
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

        assertEquals("收藏同步失败: 404", failedOperationLabel(AppDisplayLanguage.SimplifiedChinese, operation))
        assertEquals("Favorite sync failed: 404", failedOperationLabel(AppDisplayLanguage.English, operation))
        val stopOperation = operation.copy(kind = PendingOperationKind.ReportStop)
        assertEquals("播放停止同步失败: 404", failedOperationLabel(AppDisplayLanguage.SimplifiedChinese, stopOperation))
        assertEquals("Playback stop sync failed: 404", failedOperationLabel(AppDisplayLanguage.English, stopOperation))
        assertNotEquals(
            failedRetryLabel(AppDisplayLanguage.SimplifiedChinese),
            failedRetryLabel(AppDisplayLanguage.English),
        )
        assertNotEquals(
            failedDiscardLabel(AppDisplayLanguage.SimplifiedChinese),
            failedDiscardLabel(AppDisplayLanguage.English),
        )
        assertEquals("重试", failedRetryLabel(AppDisplayLanguage.SimplifiedChinese))
        assertEquals("Retry", failedRetryLabel(AppDisplayLanguage.English))
        assertEquals("丢弃", failedDiscardLabel(AppDisplayLanguage.SimplifiedChinese))
        assertEquals("Discard", failedDiscardLabel(AppDisplayLanguage.English))
    }
}
