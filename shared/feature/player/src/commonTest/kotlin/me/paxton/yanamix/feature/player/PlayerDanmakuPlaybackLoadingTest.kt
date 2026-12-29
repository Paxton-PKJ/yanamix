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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * R8-lifecycle-review（`Loading` 清场与重装）：[PlayerDanmakuLoader.onPlaybackLoading] 是 Effect 在
 * `PlayerState.Loading`（切集/重载）时调用的显式生命周期入口。此前 Effect 直接 `state.repopulate(emptyList(), 0L)`
 * 清空画面却不通知协调器 → `loadedIdentity` 仍标成功，其后同一媒体的开关/配置变更会因「已装载」早退而不重拉，
 * 画面可能永久为空。
 *
 * 本文件驱动真实生产入口，逐条覆盖：
 * - 当前请求仍在途（fetch/绑定等待）→ 保留它，返回后照常提交，不另起一次取数；
 * - 当前请求已提交（没有未来结果）→ 为当前媒体补一次有效重载；
 * - 已有成功数据、同媒体手动重选在途 → 不误取消该手动请求；
 * - `enabled == false` → 不拉取，再开启为当前媒体装载；
 * - `dispose` 之后的过时提交不落地。
 *
 * 控制一律 `CompletableDeferred` + `advanceUntilIdle`，不用随机 sleep 或任意 timeout；**不**渲染 composition，
 * Effect 侧的接线（`setPaused` 暂停、首帧复位、调用本入口）由静态证据核对。
 */
class PlayerDanmakuPlaybackLoadingTest {

    private fun identityA() = testIdentity(testMedia("A", "ShowA"), null)

    @Test
    fun loadingWhileTheLoadIsStillInFlight_keepsItAndDoesNotRefetch() = runTest {
        val gate = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(onResolve = { gate.await() })
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(identityA(), enabled = true)
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size, "前置：自动匹配已发起且仍在途")
        assertTrue(host.loadedIds.isEmpty(), "前置：尚未提交任何数据")

        loader.onPlaybackLoading()
        advanceUntilIdle()
        assertEquals(
            1,
            useCase.resolveQueries.size,
            "当前请求尚未提交时 Loading 必须保留它、不得取消并另起一次取数",
        )

        gate.complete(DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))))
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size, "在途请求返回后不重复 fetch")
        assertEquals(listOf("a1"), host.loadedIds, "在途请求返回后仍按同一请求提交")
        assertEquals("SrcA", panelState.currentSourceName, "在途请求返回后匹配信息提交")
    }

    @Test
    fun loadingAfterACompletedLoad_clearsImmediatelyAndStartsAFreshLoad() = runTest {
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))) },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(identityA(), enabled = true)
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size)
        assertEquals(listOf("a1"), host.loadedIds)

        loader.onPlaybackLoading()
        assertTrue(host.loadedIds.isEmpty(), "Loading 立即清场，不等重载完成")

        advanceUntilIdle()
        assertEquals(
            2,
            useCase.resolveQueries.size,
            "已提交的请求没有未来结果能重装 → 必须为当前媒体补一次有效重载",
        )
        assertEquals(listOf("a1"), host.loadedIds, "重载结果照常装载")
        assertEquals("SrcA", panelState.currentSourceName, "重载匹配信息照常提交")
    }

    @Test
    fun loadingWithAPendingManualReselectForTheSameMedia_doesNotCancelIt() = runTest {
        val manualGate = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Success(testOutcome("SrcAuto", "AnimeAuto", listOf("auto1"))) },
            onManualFetch = { _, _ -> manualGate.await() },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        val identity = testIdentity(testMedia("A", "ShowA"), testRef("srv", "A"))
        loader.onMediaScopeChanged(identity, enabled = true)
        advanceUntilIdle()
        assertEquals(listOf("auto1"), host.loadedIds, "前置：自动匹配已成功装载")

        loader.manualSelect(ManualSelectItem("prov", "ep7", "Ep7"), testRef("srv", "A"))
        advanceUntilIdle()
        assertEquals(listOf("prov" to "ep7"), useCase.manualFetchIds, "前置：同媒体手动重选已发起且在途")

        loader.onPlaybackLoading()
        advanceUntilIdle()
        assertEquals(listOf("prov" to "ep7"), useCase.manualFetchIds, "Loading 不得取消在途的同媒体手动重选")
        assertEquals(1, useCase.resolveQueries.size, "不得因旧成功数据另起一次自动匹配取数")

        manualGate.complete(DomainResult.Success(testOutcome("SrcManual", "AnimeM", listOf("m1"))))
        advanceUntilIdle()
        assertEquals(listOf("m1"), host.loadedIds, "在途手动请求返回后仍装载")
        assertEquals("SrcManual", panelState.currentSourceName, "在途手动请求返回后匹配信息提交")
    }

    @Test
    fun loadingWhileDisabled_doesNotLoad_thenEnablingLoadsForTheCurrentMedia() = runTest {
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))) },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(identityA(), enabled = false)
        advanceUntilIdle()
        assertTrue(useCase.resolveQueries.isEmpty(), "关闭进入不装载")

        loader.onPlaybackLoading()
        advanceUntilIdle()
        assertTrue(useCase.resolveQueries.isEmpty(), "总开关关闭时 Loading 不拉取")
        assertTrue(host.loadedIds.isEmpty(), "关闭时 Loading 也不注入数据")

        loader.onMediaScopeChanged(identityA(), enabled = true)
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size, "再开启为当前媒体装载")
        assertEquals(listOf("a1"), host.loadedIds)
        assertEquals("SrcA", panelState.currentSourceName)
    }

    @Test
    fun dispose_discardsAPendingResultThatLoadingHadKept() = runTest {
        val gate = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(onResolve = { withContext(NonCancellable) { gate.await() } })
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(identityA(), enabled = true)
        advanceUntilIdle()
        loader.onPlaybackLoading()
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size, "前置：Loading 保留了仍在途的请求")

        loader.dispose()
        assertNull(panelState.currentSourceName, "dispose 清除匹配信息")

        gate.complete(DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))))
        advanceUntilIdle()
        assertTrue(host.loadedIds.isEmpty(), "dispose 后的过时提交不得写入 Host")
        assertNull(panelState.currentSourceName, "dispose 后的过时提交不得恢复匹配信息")
    }
}
