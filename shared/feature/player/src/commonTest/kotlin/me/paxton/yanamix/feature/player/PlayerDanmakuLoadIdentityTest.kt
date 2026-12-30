package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.player_danmaku_loaded_notice
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * R8（媒体身份与装载归属）：[PlayerDanmakuLoader] 把自动匹配 / 手动绑定 / 重新匹配 / 手动选集统一成单一
 * 「当前有效请求」，异步结果只归属其发起时的媒体与请求。
 *
 * 旧实现里三条装载路径各自 `rememberCoroutineScope.launch`，media 变化不会取消它们：一个媒体的迟到成功/失败
 * 会覆盖后来媒体的 Host、notice 与匹配信息（见 implementation-audit.md「编排层静态确认事项」1–3）。
 *
 * 驱动方式：真实生产协调器 [PlayerDanmakuLoader] + 真实 [DanmakuPanelState]（匹配信息）+ 可控挂起 fake
 * （[FakeDanmakuUseCase] 的 `CompletableDeferred` 门控，含 `withContext(NonCancellable)` 不合作返回）。
 * Host 侧用 [RecordingDanmakuLoadHost] 记录 `repopulate`/`showNotice` 调用（真实 `DanmakuHostState` 的可见集合
 * 与 notice 是 danmaku-ui internal，feature 层测试读不到；[DanmakuLoadHost] 是协调器唯一读取的渲染目标面）。
 * 控制一律用 `CompletableDeferred` + `advanceUntilIdle`，不用随机 sleep 或任意 timeout。
 *
 * 边界：本文件证明装载**归属**的离线状态行为（提交到 Host 的数据 / notice / 匹配信息 / fake 入口调用次数与
 * 目标）；**不**渲染 composition，也不直接证明 effect 接线与 remember 生命周期（见交付说明的静态接线证据）。
 */
class PlayerDanmakuLoadIdentityTest {
    private suspend fun resolveNoticeFormatter(): (Int) -> String {
        val template = getString(Res.string.player_danmaku_loaded_notice, DanmakuNoticeCountPlaceholder)
        return { count -> formatDanmakuLoadedNotice(template, count) }
    }

    @Test
    fun lateNonCooperativeResultFromThePreviousMedia_isDiscarded() = runTest {
        val gateA = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val gateB = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        var aReturnedAfterCancel = false
        val useCase = FakeDanmakuUseCase(onResolve = { query ->
            if (query.title == "ShowA") {
                // 不合作：在 NonCancellable 里 await，取消后仍会返回一个迟到结果。
                val r = withContext(NonCancellable) { gateA.await() }
                aReturnedAfterCancel = true
                r
            } else {
                gateB.await()
            }
        })
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val formatLoadedNotice = resolveNoticeFormatter()
        val loader = PlayerDanmakuLoader(
            this,
            useCase,
            TestDanmakuSettings(),
            host,
            panelState,
            logger = null,
            formatLoadedNotice = formatLoadedNotice,
        )

        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), testRef("srv", "A")), enabled = true)
        advanceUntilIdle()
        loader.onMediaScopeChanged(testIdentity(testMedia("B", "ShowB"), testRef("srv", "B")), enabled = true)
        advanceUntilIdle()

        gateB.complete(DomainResult.Success(testOutcome("SrcB", "AnimeB", listOf("b1"))))
        advanceUntilIdle()
        assertEquals(listOf("b1"), host.loadedIds, "B 应先装载")
        assertEquals("SrcB", panelState.currentSourceName)

        gateA.complete(DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))))
        advanceUntilIdle()

        assertTrue(aReturnedAfterCancel, "用例前提：非合作装载在取消后仍返回了结果")
        assertEquals(listOf("b1"), host.loadedIds, "A 的迟到结果不得覆盖 B 的 Host 数据")
        assertEquals("SrcB", panelState.currentSourceName, "A 的迟到结果不得覆盖 B 的匹配信息")
        assertEquals("已装载 1 条弹幕", host.lastNotice, "notice 只属 B")
    }

    @Test
    fun lateFailureFromPreviousMedia_doesNotClearTheNewMediaMatchInfo() = runTest {
        val gateA = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val gateB = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(onResolve = { query ->
            if (query.title == "ShowA") withContext(NonCancellable) { gateA.await() } else gateB.await()
        })
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val formatLoadedNotice = resolveNoticeFormatter()
        val loader = PlayerDanmakuLoader(
            this,
            useCase,
            TestDanmakuSettings(),
            host,
            panelState,
            logger = null,
            formatLoadedNotice = formatLoadedNotice,
        )

        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), null), enabled = true)
        advanceUntilIdle()
        loader.onMediaScopeChanged(testIdentity(testMedia("B", "ShowB"), null), enabled = true)
        advanceUntilIdle()
        gateB.complete(DomainResult.Success(testOutcome("SrcB", "AnimeB", listOf("b1"))))
        advanceUntilIdle()

        gateA.complete(DomainResult.Failure(DomainError.ExternalFailure("A failed")))
        advanceUntilIdle()

        assertEquals("SrcB", panelState.currentSourceName, "旧的失败不得清掉 B 的匹配信息")
        assertEquals(listOf("b1"), host.loadedIds, "旧的失败不得清空 B 的 Host 数据")
        assertEquals("已装载 1 条弹幕", host.lastNotice)
    }

    @Test
    fun sameMedia_autoThenManual_manualWins_regardlessOfArrivalOrder() = runTest {
        val gateAuto = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val gateManual = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(
            onResolve = { withContext(NonCancellable) { gateAuto.await() } },
            onManualFetch = { _, _ -> withContext(NonCancellable) { gateManual.await() } },
        )
        val settings = TestDanmakuSettings()
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, settings, host, panelState, logger = null)

        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), testRef("srv", "A")), enabled = true)
        advanceUntilIdle()
        loader.manualSelect(ManualSelectItem("prov", "ep7", "Ep7"), testRef("srv", "A"))
        advanceUntilIdle()

        gateManual.complete(DomainResult.Success(testOutcome("SrcManual", "AnimeM", listOf("m1"))))
        advanceUntilIdle()
        assertEquals(listOf("m1"), host.loadedIds)
        assertEquals("SrcManual", panelState.currentSourceName)

        gateAuto.complete(DomainResult.Success(testOutcome("SrcAuto", "AnimeAuto", listOf("auto1"))))
        advanceUntilIdle()

        assertEquals(listOf("m1"), host.loadedIds, "旧 auto 迟到不得覆盖新 manual 结果")
        assertEquals("SrcManual", panelState.currentSourceName, "旧 auto 迟到不得覆盖 manual 匹配信息")
        assertEquals("Ep7", panelState.currentAnimeTitle, "手动选集的番名用所选条目 title")
        assertEquals(listOf("prov" to "ep7"), useCase.manualFetchIds, "手动选集只按所选 providerId/episodeId fetch")
        assertEquals(1, useCase.resolveQueries.size, "手动覆盖后自动匹配只发起过一次")
        assertEquals(
            listOf(Triple("srv", "A", "prov|ep7")),
            settings.bindingWrites,
            "手动绑定用发起请求时捕获的 mediaRef 持久化",
        )
    }

    @Test
    fun boundFetchFailure_fallsBackToAutoMatchWithinTheSameRequest() = runTest {
        val gateBound = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Success(testOutcome("SrcAuto", "AnimeAuto", listOf("auto1"))) },
            onManualFetch = { _, _ -> gateBound.await() },
        )
        val settings = TestDanmakuSettings(mutableMapOf("srv.A" to "prov|ep7"))
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, settings, host, panelState, logger = null)

        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), testRef("srv", "A")), enabled = true)
        advanceUntilIdle()
        assertEquals(listOf("prov" to "ep7"), useCase.manualFetchIds, "优先走已绑定集")

        gateBound.complete(DomainResult.Failure(DomainError.ExternalFailure("bound failed")))
        advanceUntilIdle()

        assertEquals(1, useCase.resolveQueries.size, "绑定失败后在同一请求内回退自动匹配")
        assertEquals(listOf("auto1"), host.loadedIds, "回退结果照常装载")
        assertEquals("SrcAuto", panelState.currentSourceName)
    }

    @Test
    fun boundFetchFailure_afterMediaChange_doesNotRunTheStaleFallback() = runTest {
        val gateBound = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val gateB = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(
            onResolve = { query ->
                if (query.title == "ShowB") {
                    gateB.await()
                } else {
                    DomainResult.Success(testOutcome("SrcAuto", "AnimeAuto", listOf("autoA")))
                }
            },
            onManualFetch = { _, _ -> withContext(NonCancellable) { gateBound.await() } },
        )
        val settings = TestDanmakuSettings(mutableMapOf("srv.A" to "prov|ep7"))
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, settings, host, panelState, logger = null)

        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), testRef("srv", "A")), enabled = true)
        advanceUntilIdle()
        loader.onMediaScopeChanged(testIdentity(testMedia("B", "ShowB"), null), enabled = true)
        advanceUntilIdle()
        gateB.complete(DomainResult.Success(testOutcome("SrcB", "AnimeB", listOf("b1"))))
        advanceUntilIdle()
        assertEquals(listOf("b1"), host.loadedIds)

        gateBound.complete(DomainResult.Failure(DomainError.ExternalFailure("bound failed")))
        advanceUntilIdle()

        assertTrue(useCase.resolveQueries.none { it.title == "ShowA" }, "陈旧请求的绑定失败不得另起自动回退")
        assertEquals(listOf("b1"), host.loadedIds, "陈旧回退不得写入 Host")
        assertEquals("SrcB", panelState.currentSourceName, "陈旧回退不得覆盖 B 的匹配信息")
    }

    @Test
    fun dispose_releasesTheInFlightRequest_soItsLateResultIsDiscarded() = runTest {
        val gateA = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(onResolve = { withContext(NonCancellable) { gateA.await() } })
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), null), enabled = true)
        advanceUntilIdle()
        loader.dispose()
        assertNull(panelState.currentSourceName, "dispose 清除匹配信息")

        gateA.complete(DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))))
        advanceUntilIdle()

        assertTrue(host.loadedIds.isEmpty(), "dispose 后迟到的成功结果也不得写入 Host")
        assertNull(panelState.currentSourceName, "dispose 后迟到的成功结果不得恢复匹配信息")
    }

    @Test
    fun nullMedia_clearsLoadedDataAndMatchInfo() = runTest {
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))) },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), null), enabled = true)
        advanceUntilIdle()
        assertEquals(listOf("a1"), host.loadedIds)
        assertEquals("SrcA", panelState.currentSourceName)

        loader.onMediaScopeChanged(null, enabled = true)

        assertTrue(host.loadedIds.isEmpty(), "切到 null 媒体清空画面")
        assertNull(panelState.currentSourceName, "切到 null 媒体清除匹配信息")
    }
}
