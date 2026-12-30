package me.paxton.yanamix.ui.foundation.i18n

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.error.ServerStorageRollbackFailure
import me.paxton.yanamix.domain.error.ServerStorageRollbackTarget
import me.paxton.yanamix.domain.error.SyncErrorKind
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class UiErrorPresenterTest {

    @Test
    fun presentDomainErrorHandlesAllSubtypesInChineseAndEnglishWithoutLeakingRawMessage() {
        val rawMarker = "RAW_DIAGNOSTIC_MARKER_XYZ"
        val errors: List<DomainError> = listOf(
            DomainError.NotFound(rawMarker),
            DomainError.Unauthorized(rawMarker),
            DomainError.PermissionDenied(rawMarker),
            DomainError.Unsupported(rawMarker),
            DomainError.Validation(rawMarker),
            DomainError.ExternalFailure(rawMarker, cause = rawMarker),
            DomainError.NetworkFailure(rawMarker, cause = rawMarker),
            DomainError.ResponseFailure(rawMarker, statusCode = 502),
            DomainError.ResponseFailure(rawMarker, statusCode = null),
            DomainError.StorageFailure(rawMarker, cause = rawMarker),
            PlaybackError.MissingSession(rawMarker),
            PlaybackError.ReporterUnsupported(rawMarker),
            PlaybackError.AuthenticationExpired(rawMarker),
            PlaybackError.NetworkFailure(rawMarker, cause = rawMarker),
            PlaybackError.ResponseFailure(rawMarker),
            PlaybackError.ResolverFailure(rawMarker),
            PlaybackError.StorageFailure(rawMarker, cause = rawMarker),
        )

        errors.forEach { error ->
            val zh = presentDomainError(error, AppDisplayLanguage.SimplifiedChinese)
            val en = presentDomainError(error, AppDisplayLanguage.English)
            assertTrue(zh.isNotBlank(), "Chinese text must not be blank for $error")
            assertTrue(en.isNotBlank(), "English text must not be blank for $error")
            assertFalse(zh.contains(rawMarker), "Chinese text must not leak raw diagnostic message for $error: $zh")
            assertFalse(en.contains(rawMarker), "English text must not leak raw diagnostic message for $error: $en")
        }

        assertEquals(
            "服务器响应异常（HTTP 502）",
            presentDomainError(DomainError.ResponseFailure("bad gateway", statusCode = 502), AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "Server returned an unexpected response (HTTP 502)",
            presentDomainError(DomainError.ResponseFailure("bad gateway", statusCode = 502), AppDisplayLanguage.English),
        )
    }

    @Test
    fun presentDomainErrorCodeCoversAllTypedCodesInChineseAndEnglish() {
        val codes: List<DomainErrorCode> = listOf(
            DomainErrorCode.ServerLogoutLocalClearFailed(
                primaryCause = "IOException: disk unavailable",
                rollbackFailures = listOf(
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.Token, "IOException: token restore denied"),
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.ServerRecord, "IOException: records restore denied"),
                ),
            ),
            DomainErrorCode.ServerDeleteLocalFailed(
                primaryCause = "IOException: delete failed",
                rollbackFailures = listOf(
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.SidebarPin, "IOException: pin restore denied"),
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.ActiveServer, "IOException: active restore denied"),
                ),
            ),
            DomainErrorCode.ServerStorageFailure,
            DomainErrorCode.IconPackBlankSourceUrl,
            DomainErrorCode.IconPackNotFound("pack-1"),
            DomainErrorCode.IconPackOccupiedByServers(3),
            DomainErrorCode.IconPackJsonParseFailed,
            DomainErrorCode.IconPackBlankName,
            DomainErrorCode.IconPackBlankIconName,
            DomainErrorCode.IconPackMissingIconUrl("emby"),
            DomainErrorCode.IconPackRequestFailed(httpStatusCode = 404),
            DomainErrorCode.IconPackRequestFailed(httpStatusCode = null),
            DomainErrorCode.IconPackIconDownloadFailed(httpStatusCode = 500),
            DomainErrorCode.IconPackIconDownloadFailed(httpStatusCode = null),
            DomainErrorCode.IconPackLocalStorageFailed,
            DomainErrorCode.MembershipNonMediaItem,
            DomainErrorCode.MembershipForeignMediaRef,
            DomainErrorCode.MembershipIncompleteDetails,
            DomainErrorCode.MembershipMissingSeriesContext,
            DomainErrorCode.MembershipMissingHttpDate,
            DomainErrorCode.MembershipIncompletePage,
            DomainErrorCode.DanmakuNoEnabledSources,
            DomainErrorCode.DanmakuAllSourcesSearchFailed,
            DomainErrorCode.DanmakuProviderNotFound("dandanplay"),
            DomainErrorCode.DanmakuMissingProviderAddress,
            DomainErrorCode.DanmakuInvalidEpisodeId,
            DomainErrorCode.DanmakuProviderHttpFailure(statusCode = 503),
            DomainErrorCode.DanmakuProviderHttpFailure(statusCode = null),
            DomainErrorCode.DanmakuProviderBusinessFailure,
            DomainErrorCode.DanmakuProviderRequestFailure,
            DomainErrorCode.DanmakuBindingSaveFailed,
        )

        codes.forEach { code ->
            val zh = presentDomainErrorCode(code, AppDisplayLanguage.SimplifiedChinese)
            val en = presentDomainErrorCode(code, AppDisplayLanguage.English)
            assertTrue(zh.isNotBlank(), "Chinese text must not be blank for $code")
            assertTrue(en.isNotBlank(), "English text must not be blank for $code")
            assertTrue(zh != en, "Chinese and English text should differ for $code: zh=$zh en=$en")
        }

        val logoutCode = codes.first()
        val logoutZh = presentDomainError(
            DomainError.ExternalFailure("Failed to clear local Emby session.", code = logoutCode),
            AppDisplayLanguage.SimplifiedChinese,
        )
        assertTrue(logoutZh.contains("退出登录失败：无法清除本地 Emby 会话。"))
        assertTrue(logoutZh.contains("IOException: disk unavailable"))
        assertTrue(logoutZh.contains("回滚失败："))
        assertTrue(logoutZh.contains("令牌回滚失败：IOException: token restore denied"))
        assertTrue(logoutZh.contains("服务器记录回滚失败：IOException: records restore denied"))

        val logoutEn = presentDomainError(
            DomainError.ExternalFailure("Failed to clear local Emby session.", code = logoutCode),
            AppDisplayLanguage.English,
        )
        assertTrue(logoutEn.contains("Failed to sign out: unable to clear local Emby session."))
        assertTrue(logoutEn.contains("token rollback failed: IOException: token restore denied"))
        assertTrue(logoutEn.contains("server rollback failed: IOException: records restore denied"))
    }

    @Test
    fun presentSyncErrorKindCoversAllTwelveWireValuesInChineseAndEnglish() {
        assertEquals(12, SyncErrorKind.entries.size)
        SyncErrorKind.entries.forEach { kind ->
            assertEquals(kind, SyncErrorKind.fromWireName(kind.wireName))
            val zh = presentSyncFailure(kind, AppDisplayLanguage.SimplifiedChinese)
            val en = presentSyncFailure(kind, AppDisplayLanguage.English)
            assertTrue(zh.startsWith("同步失败："), "Expected Chinese prefix for $kind: $zh")
            assertTrue(en.startsWith("Sync failed: "), "Expected English prefix for $kind: $en")
            assertFalse(zh.contains(kind.wireName), "Chinese sync failure must not expose raw wire name ${kind.wireName}: $zh")
        }
        assertEquals("同步失败：本地存储失败", presentSyncFailure(SyncErrorKind.StorageFailure, AppDisplayLanguage.SimplifiedChinese))
        assertEquals("Sync failed: Local storage error", presentSyncFailure(SyncErrorKind.StorageFailure, AppDisplayLanguage.English))
        assertNull(SyncErrorKind.fromWireName(null))
        assertNull(SyncErrorKind.fromWireName("UnknownWireKind"))
    }

    @Test
    fun presentAggregatePartitionErrorLocalizesPreviouslyUncoveredErrorSubtypes() {
        val networkError = DomainError.NetworkFailure("Connection refused")
        val responseError = DomainError.ResponseFailure("HTTP 500", statusCode = 500)
        val storageError = DomainError.StorageFailure("SQLiteException: database is locked")

        assertEquals(
            "此服务器加载失败：无法连接到服务器",
            presentAggregatePartitionError(networkError, AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "Failed to load this server: Unable to reach server",
            presentAggregatePartitionError(networkError, AppDisplayLanguage.English),
        )
        assertEquals(
            "此服务器加载失败：服务器响应异常（HTTP 500）",
            presentAggregatePartitionError(responseError, AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "此服务器加载失败：本地存储读写失败",
            presentAggregatePartitionError(storageError, AppDisplayLanguage.SimplifiedChinese),
        )
    }
}
