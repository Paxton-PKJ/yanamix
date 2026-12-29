package me.paxton.yanamix.feature.player

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * R8（弹幕总开关接线）：媒体进入时 `enabled=false` 不装载；`false→true` 为**当前媒体**触发装载；同一媒体已有
 * **成功数据**再关→开保留原数据与手动选择/绑定语义、不重拉（见 implementation-audit.md 编排层事项 2）。
 *
 * effect 侧接线是 `LaunchedEffect(mediaIdentity, config.enabled)`：key 含 enabled 使关闭后再开启能重新触发，
 * 且**只**含 identity 与 enabled（不含字体/透明度等其它 config 字段），故那些变更不触发重拉。loader 侧由
 * [PlayerDanmakuLoader] 的「已成功装载身份」标记实现「同身份不重拉」。本文件驱动真实 loader，fake use case
 * 记录入口调用次数与目标（`CompletableDeferred`/`advanceUntilIdle`，不用随机 sleep 或任意 timeout）。
 *
 * 边界：证明 loader 层「开关 × 装载」的离线状态行为；**不**渲染 composition，effect 的 key 接线由静态证据核对
 * （见交付说明）。
 */
class PlayerDanmakuEnableWiringTest {

    private fun identity() = testIdentity(testMedia("A", "ShowA"), testRef("srv", "A"))

    @Test
    fun mediaEnteredDisabled_doesNotLoad_thenEnablingLoadsForTheCurrentMedia() = runTest {
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))) },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(identity(), enabled = false)
        advanceUntilIdle()
        assertTrue(useCase.resolveQueries.isEmpty(), "媒体进入时关闭弹幕不装载")
        assertTrue(host.loadedIds.isEmpty(), "关闭时不注入任何数据")
        assertNull(panelState.currentSourceName, "关闭进入也清除旧匹配信息")

        loader.onMediaScopeChanged(identity(), enabled = true)
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size, "false→true 为当前媒体触发一次装载")
        assertEquals(listOf("a1"), host.loadedIds, "开启后按当前媒体装载")
        assertEquals("SrcA", panelState.currentSourceName)
    }

    @Test
    fun successfulLoad_survivesToggleOffOn_withoutRefetch() = runTest {
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))) },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(identity(), enabled = true)
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size)
        assertEquals(listOf("a1"), host.loadedIds)

        loader.onMediaScopeChanged(identity(), enabled = false)
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size, "关闭不触发新装载")
        assertEquals(listOf("a1"), host.loadedIds, "关闭保留已装载数据")
        assertEquals("SrcA", panelState.currentSourceName, "关闭保留匹配信息")

        loader.onMediaScopeChanged(identity(), enabled = true)
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size, "已有成功数据的同媒体关→开不重拉")
        assertEquals(listOf("a1"), host.loadedIds, "保留已装载数据")
        assertEquals("SrcA", panelState.currentSourceName, "保留匹配信息：手动选择/绑定语义不被重拉覆盖")
    }

    @Test
    fun equalIdentitySuppliedAgain_afterSuccess_isNotRefetched() = runTest {
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Success(testOutcome("SrcA", "AnimeA", listOf("a1"))) },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(identity(), enabled = true)
        advanceUntilIdle()

        // 相同身份的新实例（相等但不同引用）：普通重组下的重新触发，不应重载。
        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), testRef("srv", "A")), enabled = true)
        advanceUntilIdle()

        assertEquals(1, useCase.resolveQueries.size, "相同身份（相等新实例）不重载")
    }

    @Test
    fun failedLoad_isRetriedWhenReenabled() = runTest {
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Failure(DomainError.ExternalFailure("boom")) },
        )
        val host = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, panelState, logger = null)

        loader.onMediaScopeChanged(identity(), enabled = true)
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size)
        assertNull(panelState.currentSourceName, "失败清匹配信息")

        loader.onMediaScopeChanged(identity(), enabled = false)
        advanceUntilIdle()
        loader.onMediaScopeChanged(identity(), enabled = true)
        advanceUntilIdle()

        assertEquals(2, useCase.resolveQueries.size, "未成功装载的媒体在重新开启时重试")
    }
}
