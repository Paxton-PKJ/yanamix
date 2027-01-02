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
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportErrorCode
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerErrorCode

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
                primaryErrorType = "IOException",
                rollbackFailures = listOf(
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.Token, "IOException"),
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.ServerRecord, "IOException"),
                ),
            ),
            DomainErrorCode.ServerDeleteLocalFailed(
                primaryErrorType = "IOException",
                rollbackFailures = listOf(
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.SidebarPin, "IOException"),
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.ActiveServer, "IOException"),
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.PendingCleanupMarker, "IOException"),
                ),
            ),
            DomainErrorCode.ServerStorageFailure,
            DomainErrorCode.IconPackBlankSourceUrl,
            DomainErrorCode.IconPackInvalidSourceUrl,
            DomainErrorCode.IconPackNotFound("pack-1"),
            DomainErrorCode.IconPackIconNotFound("pack-1", iconFingerprint = "a1b2c3d4"),
            DomainErrorCode.IconPackOccupiedByServers(3),
            DomainErrorCode.IconPackJsonParseFailed,
            DomainErrorCode.IconPackBlankName,
            DomainErrorCode.IconPackBlankIconName,
            DomainErrorCode.IconPackMissingIconUrl("emby"),
            DomainErrorCode.IconPackInvalidIconUrl("emby"),
            DomainErrorCode.IconPackInvalidIconUrl(null),
            DomainErrorCode.IconPackPayloadTooLarge(1024 * 1024),
            DomainErrorCode.IconPackRequestFailed(httpStatusCode = 404),
            DomainErrorCode.IconPackRequestFailed(httpStatusCode = null),
            DomainErrorCode.IconPackIconDownloadFailed(httpStatusCode = 500),
            DomainErrorCode.IconPackIconDownloadFailed(httpStatusCode = null),
            DomainErrorCode.IconPackLocalStorageFailed,
            DomainErrorCode.IconPackChangedDuringCaching,
            DomainErrorCode.IconPackChangedDuringUpdate,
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
            DomainErrorCode.SyncQueueReadFailed,
            DomainErrorCode.SyncQueueActionFailed,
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
        assertEquals(
            "退出登录失败：无法清除本地 Emby 会话。回滚失败：令牌回滚失败；服务器记录回滚失败",
            logoutZh,
        )

        val logoutEn = presentDomainError(
            DomainError.ExternalFailure("Failed to clear local Emby session.", code = logoutCode),
            AppDisplayLanguage.English,
        )
        assertEquals(
            "Failed to sign out: unable to clear local Emby session. Rollback failed: token rollback failed; server rollback failed",
            logoutEn,
        )

        val deleteCode = codes[1]
        val deleteZh = presentDomainError(
            DomainError.ExternalFailure("Failed to delete Emby server.", code = deleteCode),
            AppDisplayLanguage.SimplifiedChinese,
        )
        assertEquals(
            "删除服务器失败：无法清理本地 Emby 数据。回滚失败：侧边栏钉选回滚失败；当前服务器回滚失败；待清理标记回滚失败",
            deleteZh,
        )

        val deleteEn = presentDomainError(
            DomainError.ExternalFailure("Failed to delete Emby server.", code = deleteCode),
            AppDisplayLanguage.English,
        )
        assertEquals(
            "Failed to delete server: unable to clear local Emby data. Rollback failed: sidebar pin rollback failed; active server rollback failed; pending cleanup marker rollback failed",
            deleteEn,
        )

        assertTrue(
            presentDomainErrorCode(DomainErrorCode.IconPackNotFound("pack-1"), AppDisplayLanguage.SimplifiedChinese) !=
                presentDomainErrorCode(DomainErrorCode.IconPackIconNotFound("pack-1", "hash"), AppDisplayLanguage.SimplifiedChinese),
        )
        assertTrue(
            presentDomainErrorCode(DomainErrorCode.IconPackNotFound("pack-1"), AppDisplayLanguage.English) !=
                presentDomainErrorCode(DomainErrorCode.IconPackIconNotFound("pack-1", "hash"), AppDisplayLanguage.English),
        )
    }

    @Test
    fun typedErrorsNeverLeakSignedParamsQueryStringsOrLocalPathsWhilePreservingFailureStages() {
        val signedUrl = "https://cdn.example.test/private/icon.png?api_key=synth-key-123&X-Amz-Signature=deadbeef999&token=synth-token"
        val windowsPath = "C:\\Users\\alice\\AppData\\Local\\Yanamix\\tokens.db"
        val unixPath = "/home/alice/.local/share/yanamix/icon-cache.png"
        val sensitiveTokens = listOf(
            "cdn.example.test",
            "api_key=synth-key-123",
            "X-Amz-Signature=deadbeef999",
            "token=synth-token",
            windowsPath,
            unixPath,
            "AppData",
            "tokens.db",
            "icon-cache.png",
        )

        val logoutError = DomainError.ExternalFailure(
            message = "Failed to clear local Emby session at $windowsPath",
            cause = "IOException: $windowsPath $signedUrl",
            code = DomainErrorCode.ServerLogoutLocalClearFailed(
                primaryErrorType = "IOException: $windowsPath $signedUrl",
                rollbackFailures = listOf(
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.Token, "IOException: $unixPath?$signedUrl"),
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.ServerRecord, "IOException: $windowsPath"),
                ),
            ),
        )
        val deleteError = DomainError.ExternalFailure(
            message = "Failed to delete Emby server at $unixPath",
            cause = "IOException: $unixPath $signedUrl",
            code = DomainErrorCode.ServerDeleteLocalFailed(
                primaryErrorType = "IOException: $unixPath",
                rollbackFailures = listOf(
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.SidebarPin, "IOException: $signedUrl"),
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.ActiveServer, "IOException: $windowsPath"),
                    ServerStorageRollbackFailure(ServerStorageRollbackTarget.PendingCleanupMarker, "IOException: $unixPath?$signedUrl"),
                ),
            ),
        )
        val packNotFoundError = DomainError.NotFound(
            message = "Icon pack not found: $signedUrl",
            code = DomainErrorCode.IconPackNotFound(packId = "$signedUrl|$windowsPath"),
        )
        val iconNotFoundError = DomainError.NotFound(
            message = "Icon not found in icon pack: $signedUrl $unixPath",
            code = DomainErrorCode.IconPackIconNotFound(
                packId = windowsPath,
                iconFingerprint = signedUrl,
            ),
        )

        val cases = listOf(
            logoutError to (listOf("退出登录失败", "回滚失败", "令牌回滚失败", "服务器记录回滚失败") to listOf("Failed to sign out", "Rollback failed", "token rollback failed", "server rollback failed")),
            deleteError to (listOf("删除服务器失败", "回滚失败", "侧边栏钉选回滚失败", "当前服务器回滚失败", "待清理标记回滚失败") to listOf("Failed to delete server", "Rollback failed", "sidebar pin rollback failed", "active server rollback failed", "pending cleanup marker rollback failed")),
            packNotFoundError to (listOf("未找到指定的图标包") to listOf("Icon pack not found")),
            iconNotFoundError to (listOf("所选图标已不在当前图标包中") to listOf("selected icon is no longer in this icon pack")),
        )

        cases.forEach { (error, expectedStages) ->
            val zh = presentDomainError(error, AppDisplayLanguage.SimplifiedChinese)
            val en = presentDomainError(error, AppDisplayLanguage.English)
            expectedStages.first.forEach { stage ->
                assertTrue(zh.contains(stage), "Chinese output should preserve stage '$stage': $zh")
            }
            expectedStages.second.forEach { stage ->
                assertTrue(en.contains(stage), "English output should preserve stage '$stage': $en")
            }
            sensitiveTokens.forEach { token ->
                assertFalse(zh.contains(token), "Chinese output must not leak '$token': $zh")
                assertFalse(en.contains(token), "English output must not leak '$token': $en")
            }
        }
    }

    @Test
    fun presentSyncErrorKindCoversAllTwelveWireValuesAndUnknownFallbackInChineseAndEnglish() {
        assertEquals(12, SyncErrorKind.knownWireNames.size)
        assertEquals(13, SyncErrorKind.entries.size)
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
        assertNull(SyncErrorKind.fromWireName(""))
        assertNull(SyncErrorKind.fromWireName("   "))

        val legacyCodes = listOf(
            "http_500",
            "LegacySyncTimeout",
            "UnknownWireKind?sig=synth-sig-123&path=/home/alice/sync.db",
        )
        legacyCodes.forEach { rawCode ->
            val mapped = SyncErrorKind.fromWireName(rawCode)
            assertEquals(SyncErrorKind.Unknown, mapped, "Unrecognized non-blank wire code should map to Unknown: $rawCode")
            val zh = presentSyncFailure(mapped!!, AppDisplayLanguage.SimplifiedChinese)
            val en = presentSyncFailure(mapped, AppDisplayLanguage.English)
            assertEquals("同步失败：未知错误", zh)
            assertEquals("Sync failed: Unknown error", en)
            assertFalse(zh.contains(rawCode), "Chinese output must not expose raw wire code: $zh")
            assertFalse(en.contains(rawCode), "English output must not expose raw wire code: $en")
        }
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

    @Test
    fun presentPlayerErrorCoversAllSixCodesInChineseAndEnglishWithoutLeakingRawCauses() {
        assertEquals(6, PlayerErrorCode.entries.size)
        val rawMessage = "FFmpeg avformat_open_input failed /private/stream?token=secret_tok_42"
        val rawCause = "MediaMP native errno=-104 ECONNRESET https://cdn.example.invalid/video.mkv?sig=abc"
        val errors: List<PlayerError> = listOf(
            PlayerError.MediaLoadFailed(message = rawMessage, cause = rawCause),
            PlayerError.PlaybackFailed(message = rawMessage, cause = rawCause),
            PlayerError.SurfaceBindingFailed(message = rawMessage, cause = rawCause),
            PlayerError.UnsupportedOperation(message = rawMessage),
            PlayerError.InvalidState(message = rawMessage),
            PlayerError.BackendFailure(message = rawMessage, cause = rawCause),
        )
        assertEquals(
            PlayerErrorCode.entries.toSet(),
            errors.map { it.code }.toSet(),
            "Test must cover every PlayerErrorCode variant",
        )

        val sensitiveFragments = listOf(
            "FFmpeg",
            "avformat_open_input",
            "/private/stream",
            "secret_tok_42",
            "MediaMP",
            "ECONNRESET",
            "cdn.example.invalid",
            "sig=abc",
        )
        val zhSet = mutableSetOf<String>()
        val enSet = mutableSetOf<String>()
        errors.forEach { error ->
            val zh = presentPlayerError(error, AppDisplayLanguage.SimplifiedChinese)
            val en = presentPlayerError(error, AppDisplayLanguage.English)
            assertEquals(presentPlayerErrorCode(error.code, AppDisplayLanguage.SimplifiedChinese), zh)
            assertEquals(presentPlayerErrorCode(error.code, AppDisplayLanguage.English), en)
            assertTrue(zh.isNotBlank(), "Chinese text must not be blank for ${error.code}")
            assertTrue(en.isNotBlank(), "English text must not be blank for ${error.code}")
            assertTrue(zh != en, "Chinese and English text should differ for ${error.code}: zh=$zh en=$en")
            sensitiveFragments.forEach { fragment ->
                assertFalse(zh.contains(fragment), "Chinese output leaked '$fragment' for ${error.code}: $zh")
                assertFalse(en.contains(fragment), "English output leaked '$fragment' for ${error.code}: $en")
            }
            zhSet += zh
            enSet += en
        }
        assertEquals(PlayerErrorCode.entries.size, zhSet.size, "Each PlayerErrorCode should have distinct Chinese copy")
        assertEquals(PlayerErrorCode.entries.size, enSet.size, "Each PlayerErrorCode should have distinct English copy")
    }

    @Test
    fun presentOperationalErrorCoversAllCodesInChineseAndEnglish() {
        assertTrue(OperationalErrorCode.entries.isNotEmpty())
        OperationalErrorCode.entries.forEach { code ->
            val zh = presentOperationalError(code, AppDisplayLanguage.SimplifiedChinese)
            val en = presentOperationalError(code, AppDisplayLanguage.English)
            assertTrue(zh.isNotBlank(), "Chinese text must not be blank for $code")
            assertTrue(en.isNotBlank(), "English text must not be blank for $code")
            assertTrue(zh != en, "Chinese and English text should differ for $code: zh=$zh en=$en")
            assertFalse(zh.contains("Exception"), "Chinese text must not expose exception class name for $code: $zh")
            assertFalse(en.contains("Exception"), "English text must not expose exception class name for $code: $en")
        }
    }

    @Test
    fun presentDiagnosticExportErrorCoversAllCodesInChineseAndEnglish() {
        assertEquals(4, DiagnosticExportErrorCode.entries.size)
        val zhSet = mutableSetOf<String>()
        val enSet = mutableSetOf<String>()
        DiagnosticExportErrorCode.entries.forEach { code ->
            val zh = presentDiagnosticExportError(code, AppDisplayLanguage.SimplifiedChinese)
            val en = presentDiagnosticExportError(code, AppDisplayLanguage.English)
            assertTrue(zh.isNotBlank(), "Chinese text must not be blank for $code")
            assertTrue(en.isNotBlank(), "English text must not be blank for $code")
            assertTrue(zh != en, "Chinese and English text should differ for $code: zh=$zh en=$en")
            assertFalse(zh.contains(code.name), "Chinese text must not expose raw enum name ${code.name}: $zh")
            assertFalse(en.contains(code.name), "English text must not expose raw enum name ${code.name}: $en")
            zhSet += zh
            enSet += en
        }
        assertEquals(DiagnosticExportErrorCode.entries.size, zhSet.size, "Each DiagnosticExportErrorCode should have distinct Chinese copy")
        assertEquals(DiagnosticExportErrorCode.entries.size, enSet.size, "Each DiagnosticExportErrorCode should have distinct English copy")
    }
}
