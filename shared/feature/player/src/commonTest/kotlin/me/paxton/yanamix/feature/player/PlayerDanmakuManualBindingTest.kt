package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * R8-binding-review（手动选集的绑定持久化挂起点）：[PlayerDanmakuLoader.manualSelect] 在取数成功后要先
 * **持久化手动绑定**（[me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository.setBinding]，真实实现写数据库，
 * 是挂起点且可能不响应取消）。若成功提交（repopulate / notice / 匹配信息 / 面板成功态 / 搜索态复位）排在它
 * **之前**，则 A 在此挂起、B 已开始搜索/加载后再放行 A，A 会用已被取代的结果清掉 B 的面板。
 *
 * 本文件驱动真实生产入口 [PlayerDanmakuLoader.manualSelect]（同一 media 上 A→B 两次手动选集），用可控挂起的
 * fake `DanmakuSettingsRepository`（`beforeBindingWrite` 在 `withContext(NonCancellable)` 内 await 门控，模拟
 * 不可取消的真实写入）复现；控制一律 `CompletableDeferred` + `advanceUntilIdle`，不用随机 sleep 或任意 timeout。
 *
 * 边界：证明协调器层「跨绑定持久化挂起点」的提交归属；**不**渲染 composition，effect 接线由静态证据核对。
 */
class PlayerDanmakuManualBindingTest {

    @Test
    fun manualSelectSupersededWhilePersistingItsBinding_doesNotClearTheNewerManualPanel() = runTest {
        val bindingGate = CompletableDeferred<Unit>()
        val newerFetchGate = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(
            // 自动匹配直接失败（无数据、不占 Host、匹配信息保持 null）：把「提交了什么」的判定集中到手动路径。
            onResolve = { DomainResult.Failure(DomainError.ExternalFailure("auto failed")) },
            onManualFetch = { providerId, _ ->
                if (providerId == "provA") {
                    // A 的取数立即成功；它真正的挂起点是随后的绑定持久化（见 settings.beforeBindingWrite）。
                    DomainResult.Success(testOutcome("SrcManualA", "AnimeA", listOf("m1")))
                } else {
                    // B 的取数尚在途（挂起），故 B 的手动面板处于加载态。
                    newerFetchGate.await()
                }
            },
        )
        val settings = TestDanmakuSettings(
            beforeBindingWrite = { withContext(NonCancellable) { bindingGate.await() } },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, settings, host, panelState, logger = null)

        val identity = testIdentity(testMedia("A", "ShowA"), testRef("srv", "A"))
        loader.onMediaScopeChanged(identity, enabled = true)
        advanceUntilIdle()

        // A：手动选集取数立即成功，但绑定持久化挂起（真实 DB 写入点）。
        loader.manualSelect(ManualSelectItem("provA", "epA", "EpA"), testRef("srv", "A"))
        advanceUntilIdle()
        assertTrue(
            settings.bindingWrites.isEmpty(),
            "前置：A 的绑定写入仍挂在持久化挂起点上，尚未落地",
        )

        // B：A 仍挂在持久化上时，用户已经重新搜索（新的手动搜索结果）并新建了一次手动选集（取数在途）。
        panelState.beginManualSearch()
        panelState.manualSearchSuccess(
            listOf(
                DanmakuSourceSearchResult(
                    providerId = "provB",
                    sourceName = "SrcB",
                    matches = emptyList(),
                    error = null,
                ),
            ),
        )
        loader.manualSelect(ManualSelectItem("provB", "epB", "EpB"), testRef("srv", "A"))
        advanceUntilIdle()
        assertTrue(panelState.manualFetchLoading, "前置：B 的手动取数在途，面板处于加载态")

        // 放行 A 的绑定持久化：A 已被 B 取代，恢复后不得再改动手动面板（搜索态与加载态都属 B）。
        bindingGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            listOf("provB"),
            panelState.manualSearchResults.map { it.providerId },
            "被取代的手动请求恢复后不得清掉后来者（B）的手动搜索结果",
        )
        assertTrue(panelState.manualFetchLoading, "B 的手动取数仍未返回，其加载态不得被旧请求清掉")
        assertNull(panelState.currentSourceName, "被取代的请求不得提交匹配信息")
        assertTrue(host.loadedIds.isEmpty(), "被取代的请求不得把取数结果注入 Host")
        assertEquals(
            listOf(Triple("srv", "A", "provA|epA")),
            settings.bindingWrites,
            "绑定只写发起请求时捕获的 mediaRef（原目标），不因请求被取代而写错目标",
        )

        // B 的取数返回后，B 才是当前有效请求，其提交照常落地。
        newerFetchGate.complete(DomainResult.Success(testOutcome("SrcManualB", "AnimeB", listOf("m2"))))
        advanceUntilIdle()
        assertEquals(listOf("m2"), host.loadedIds, "B 的结果照常提交")
        assertEquals("SrcManualB", panelState.currentSourceName, "B 的匹配信息照常提交")
    }
}
