package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.data.sync.SyncAttention
import me.paxton.yanamix.data.sync.SyncQueueSnapshot
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadge
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadgeSeverity
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationPlacement

/**
 * 壳层接线里**可自动化**的那部分（ADR-0072 决策 G / H 与决策 F 的去重口径）。
 *
 * 为什么只测纯函数：`App.kt` 是单个 3000+ 行的 Composable，本仓没有 App 级 Compose 测试基建，
 * 「点击后 activeTab/currentRoute 不变」「返回键关 sheet」「导航切换关 sheet」三条**不做自动化**，
 * 列入 .5 真机清单（见 `docs/fix-reports/sync-center.md` .4 节）。这里钉住的是同一次接线里能被
 * 纯函数断言覆盖的部分：导航项集合、动作 vs 目的地、角标档位映射、失败提示的去重口径。
 */
class SyncCenterShellWiringTest {

    @Test
    fun syncItemIsAnActionNotADestination() {
        val items = appNavigationItems(activeTab = null, aggregationEnabled = false, syncSnapshot = null)
        val syncIndex = items.indexOfFirst { it.id == NavId.Sync }
        val settingsIndex = items.indexOfFirst { it.id == NavId.Settings }

        assertTrue(syncIndex >= 0, "导航项列表应含「同步」项（ADR-0072 决策 G）")
        assertTrue(settingsIndex >= 0, "前提：设置项仍在列表里")
        assertEquals(
            YanamixNavigationPlacement.Bottom,
            items[syncIndex].placement,
            "「同步」项属 Bottom 区（与「设置」同区）",
        )
        assertTrue(syncIndex < settingsIndex, "「同步」项应排在「设置」之前（决策 G 第 2 条）")

        // 动作而不是目的地：navRouteFor 必须返回 null（与缓存项同形），否则点击会变成一次导航。
        assertNull(navRouteFor(NavId.Sync), "「同步」不是目的地：navRouteFor 必须返回 null")

        // 不进竖屏底部栏的高频子集（决策 G 第 4 条：席位有限，竖屏经 Drawer 两跳可达）。
        assertTrue(
            compactNavigationItems(items).none { it.id == NavId.Sync },
            "「同步」项不得进 compactItems（竖屏底部栏只放服务器 / 媒体库）",
        )
    }

    @Test
    fun cacheItemIsHiddenEverywhere() {
        listOf(false, true).forEach { aggregationEnabled ->
            val items = appNavigationItems(
                activeTab = null,
                aggregationEnabled = aggregationEnabled,
                syncSnapshot = null,
            )
            assertTrue(
                items.none { it.id == NavId.Cache },
                "缓存占位不得出现在导航项里（ADR-0072 决策 H，aggregationEnabled=$aggregationEnabled）",
            )
            assertTrue(
                compactNavigationItems(items).none { it.id == NavId.Cache },
                "缓存占位也不得出现在竖屏底部栏子集里（决策 H）",
            )
        }
        // 常量与 null 分支**保留**（决策 H：接入时只改渲染层，不重写路由映射）。
        assertNull(navRouteFor(NavId.Cache), "navRouteFor 的缓存 null 分支必须保留")
    }

    @Test
    fun badgeMapsAttentionToSeverityAndCount() {
        assertNull(syncNavigationBadge(null), "快照还没到（Loading）时不应先亮一个假角标")
        assertNull(
            syncNavigationBadge(snapshot(SyncAttention.None, attentionCount = 0)),
            "正常排队 / 在飞不亮角标（ADR-0072 决策 D 的 ④ 态）",
        )

        assertEquals(
            YanamixNavigationBadge(YanamixNavigationBadgeSeverity.Notice, 3),
            syncNavigationBadge(snapshot(SyncAttention.Backlog, attentionCount = 3)),
            "Backlog → Notice（档位映射由 ADR-0072 v1.2 写死）",
        )
        assertEquals(
            YanamixNavigationBadge(YanamixNavigationBadgeSeverity.Failure, 2),
            syncNavigationBadge(snapshot(SyncAttention.Failed, attentionCount = 2)),
            "Failed → Failure",
        )
        assertEquals(
            YanamixNavigationBadge(YanamixNavigationBadgeSeverity.Critical, 1),
            syncNavigationBadge(snapshot(SyncAttention.Blocked, attentionCount = 1)),
            "Blocked → Critical",
        )
    }

    @Test
    fun newlyFailedIdsAreAnnouncedOnce() {
        assertEquals(
            setOf(3L),
            newlyFailed(announced = setOf(1L, 2L), current = setOf(1L, 2L, 3L)),
            "新出现的失败行应进入一次性提示",
        )
        assertEquals(
            emptySet(),
            newlyFailed(announced = setOf(1L, 2L, 3L), current = setOf(1L, 2L, 3L)),
            "同一集合下反复重组不得重复提示（零时间窗、按 id 集合去重）",
        )
        assertEquals(
            emptySet(),
            newlyFailed(announced = setOf(1L, 2L, 3L), current = setOf(2L)),
            "行被丢弃 / 重试成功后集合变小，也不得再提示",
        )
    }

    private fun snapshot(attention: SyncAttention, attentionCount: Int): SyncQueueSnapshot = SyncQueueSnapshot(
        rows = emptyList(),
        pendingCount = 0,
        inFlightCount = 0,
        failedCount = 0,
        blockedServerIds = emptySet(),
        isOnline = true,
        attention = attention,
        attentionCount = attentionCount,
    )
}
