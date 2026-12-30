package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerDanmakuBindingSaveFailureTest {

    private val sensitiveBindingErrorMessage =
        "SQLITE_READONLY at C:\\Users\\alice\\AppData\\Local\\yanamix\\settings.db " +
            "and /home/alice/.config/yanamix/bindings.json " +
            "for https://cdn.example.invalid/danmaku?X-Amz-Signature=deadbeef&token=secret_tok_99"

    private val sensitiveFragments = listOf(
        "C:\\Users\\alice",
        "settings.db",
        "/home/alice",
        "bindings.json",
        "X-Amz-Signature",
        "deadbeef",
        "secret_tok_99",
        "SQLITE_READONLY",
    )

    @Test
    fun manualSelectBindingWriteFailureShowsLocalizedSafeTextPreservesDiagnosticsAndClearsOnRetry() = runTest {
        val failure = IllegalStateException(sensitiveBindingErrorMessage)
        var shouldFail = true
        val delegate = FakeDanmakuSettingsRepository()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
                if (shouldFail) throw failure
                delegate.setBinding(serverId, mediaId, episodeId)
            }
        }
        val useCase = FakeDanmakuUseCase(
            onManualFetch = { _, _ ->
                DomainResult.Success(testOutcome("SrcManual", "ShowTitle", listOf("d1", "d2")))
            },
        )
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val reported = mutableListOf<Pair<String, Throwable>>()
        val loader = PlayerDanmakuLoader(
            scope = this,
            useCase = useCase,
            settingsRepository = repository,
            host = target,
            panelState = panel,
            logger = null,
            onSettingsWriteFailure = { operation, error -> reported += operation to error },
        )

        val item = ManualSelectItem("provider-a", "ep-1", "Episode 1")
        val mediaRef = testRef("server-1", "media-1")
        loader.manualSelect(item, mediaRef)
        advanceUntilIdle()

        // 1. 原始异常保留并传播至现有诊断回调。
        assertEquals(1, reported.size)
        assertEquals(DanmakuBindingSaveOperation, reported.single().first)
        assertSame(failure, reported.single().second)

        // 2. 面板状态携带类型化错误码，中英文展示均安全本地化且不泄漏敏感片段。
        assertEquals(DomainErrorCode.DanmakuBindingSaveFailed, panel.manualFetchDomainError?.code)
        assertEquals(sensitiveBindingErrorMessage, panel.manualFetchError)
        assertFalse(panel.manualFetchLoading)

        val zhText = resolveManualFetchErrorText(panel, AppDisplayLanguage.SimplifiedChinese)
        val enText = resolveManualFetchErrorText(panel, AppDisplayLanguage.English)
        assertEquals("弹幕选集绑定保存失败。", zhText)
        assertEquals("Failed to save danmaku episode binding.", enText)
        sensitiveFragments.forEach { fragment ->
            assertFalse(zhText!!.contains(fragment), "ZH panel text leaked $fragment: $zhText")
            assertFalse(enText!!.contains(fragment), "EN panel text leaked $fragment: $enText")
        }

        // 3. 绑定写入失败不得提交弹幕或匹配信息。
        assertTrue(target.loadedIds.isEmpty())
        assertNull(panel.currentSourceName)

        // 4. 重试成功后清除旧错误并正常提交弹幕与绑定。
        shouldFail = false
        loader.manualSelect(item, mediaRef)
        advanceUntilIdle()

        assertNull(panel.manualFetchDomainError)
        assertNull(panel.manualFetchError)
        assertNull(resolveManualFetchErrorText(panel, AppDisplayLanguage.SimplifiedChinese))
        assertFalse(panel.manualFetchLoading)
        assertEquals(listOf("d1", "d2"), target.loadedIds)
        assertEquals("SrcManual", panel.currentSourceName)
        assertEquals("provider-a|ep-1", delegate.getBinding("server-1", "media-1"))
    }

    @Test
    fun manualSelectBindingWriteCancellationRethrowsWithoutReportingOrSettingError() = runTest {
        val repository = object : DanmakuSettingsRepository by FakeDanmakuSettingsRepository() {
            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
                throw CancellationException("binding write cancelled")
            }
        }
        val useCase = FakeDanmakuUseCase(
            onManualFetch = { _, _ ->
                DomainResult.Success(testOutcome("SrcManual", "ShowTitle", listOf("d1")))
            },
        )
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val reported = mutableListOf<Throwable>()
        val loader = PlayerDanmakuLoader(
            scope = this,
            useCase = useCase,
            settingsRepository = repository,
            host = target,
            panelState = panel,
            logger = null,
            onSettingsWriteFailure = { _, error -> reported += error },
        )

        loader.manualSelect(ManualSelectItem("provider-a", "ep-1", "Episode 1"), testRef("server-1", "media-1"))
        advanceUntilIdle()

        assertTrue(reported.isEmpty(), "Cancellation must not be reported as a write failure")
        assertNull(panel.manualFetchDomainError)
        assertNull(panel.manualFetchError)
        assertTrue(target.loadedIds.isEmpty(), "Cancelled binding write must not commit danmaku")
    }
}
