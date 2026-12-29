package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.domain.error.DomainResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * R8-lifecycle-review（媒体身份变化时的 Host 清场）：[PlayerDanmakuLoader.onMediaScopeChanged] 身份变化时若
 * 只清面板/已装载标记而不清 Host，则 `Loading` 事件未到或未被订阅（切集顺序、后端事件缺失）时，上一个媒体的
 * 弹幕会**继续留在屏上**直到新集结果返回（或永久停留）。
 *
 * 本文件用**既有生产入口** `onMediaScopeChanged` 驱动真实协调器复现与守护：
 * - 身份变化必须**立即**清掉上一媒体的 Host 数据（不等新集取数返回）；
 * - 清掉之后，被取代媒体的迟到结果**不得复活**旧数据（令牌门禁）。
 *
 * 控制一律 `CompletableDeferred` + `advanceUntilIdle`，不用随机 sleep 或任意 timeout；**不**渲染 composition。
 */
class PlayerDanmakuMediaSwitchHostTest {

    @Test
    fun switchingMedia_clearsThePreviousHostImmediately_whileTheNewMediaIsStillLoading() = runTest {
        val gateNewMedia = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(
            onResolve = { query ->
                if (query.title == "ShowB") gateNewMedia.await() else DomainResult.Success(
                    testOutcome("SrcA", "AnimeA", listOf("a1")),
                )
            },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), null), enabled = true)
        advanceUntilIdle()
        assertEquals(listOf("a1"), host.loadedIds, "前置：A 已成功装载")

        // 切到 B，且 B 的取数仍在途（Loading 事件可能还没到/未被订阅）。
        loader.onMediaScopeChanged(testIdentity(testMedia("B", "ShowB"), null), enabled = true)
        advanceUntilIdle()
        assertTrue(
            host.loadedIds.isEmpty(),
            "身份变化应立即清掉上一个媒体的 Host 数据，不等 Loading 事件、也不等新集结果",
        )

        gateNewMedia.complete(DomainResult.Success(testOutcome("SrcB", "AnimeB", listOf("b1"))))
        advanceUntilIdle()
        assertEquals(listOf("b1"), host.loadedIds, "B 的结果照常装载")
        assertEquals("SrcB", panelState.currentSourceName)
    }

    @Test
    fun lateResultFromThePreviousMedia_neverRevivesTheClearedHost() = runTest {
        val gateA = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val gateB = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(
            onResolve = { query ->
                if (query.title == "ShowA") {
                    withContext(NonCancellable) { gateA.await() }
                } else {
                    gateB.await()
                }
            },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), null), enabled = true)
        advanceUntilIdle()
        loader.onMediaScopeChanged(testIdentity(testMedia("B", "ShowB"), null), enabled = true)
        advanceUntilIdle()
        assertTrue(host.loadedIds.isEmpty(), "B 仍在途时 Host 上不应有任何 A 的数据")

        gateA.complete(DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))))
        advanceUntilIdle()
        assertTrue(host.loadedIds.isEmpty(), "被取代媒体的迟到结果不得复活已清掉的 Host")

        gateB.complete(DomainResult.Success(testOutcome("SrcB", "AnimeB", listOf("b1"))))
        advanceUntilIdle()
        assertEquals(listOf("b1"), host.loadedIds, "只有当前有效请求（B）的数据落地")
    }
}
