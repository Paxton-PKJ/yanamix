package me.paxton.yanamix.appshell.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.LogContext

/**
 * 图片日志树的分组身份（页面 + 服务器 + 类型 + 本次访问）与 extras 契约。批次时机见
 * [ImageLogBatchTrackerTest]。
 */
class ImageLogGroupingTest {
    private fun key(
        page: String = "Library",
        server: String? = "家庭影院",
        kind: String = "Images/Primary",
        visit: String? = "Library#1",
    ) = imageLogGroupKey(page, server, kind, visit)

    @Test
    fun sameIdentitySharesOneGroupKey() {
        assertEquals(key(), key())
    }

    @Test
    fun differentServersOnTheSamePageSplitIntoDifferentGroups() {
        // 聚合页上两台服务器的同类型海报此前塌进同一个节点，这是加服务器维度的直接目的。
        assertNotEquals(
            key(page = "AggregateHistory", server = "家庭影院"),
            key(page = "AggregateHistory", server = "影音仓库"),
        )
    }

    @Test
    fun differentVisitsToTheSamePageSplitIntoDifferentGroups() {
        // 硬边界：离开页面再进来即换访问令牌 → 新一批图片另开一棵树，而不是追加进上次那棵已下沉的节点。
        assertNotEquals(key(visit = "Library#1"), key(visit = "Library#2"))
    }

    @Test
    fun kindStillSeparatesGroups() {
        assertNotEquals(key(kind = "Images/Primary"), key(kind = "Images/Backdrop"))
    }

    @Test
    fun pageStillSeparatesGroups() {
        assertNotEquals(key(page = "Library"), key(page = "Details"))
    }

    @Test
    fun emptySegmentsDoNotCollideAcrossFields() {
        // 各段即便为空也必须保留分隔符，否则「无服务器 + 类型 X」会与「服务器名为 X + 空类型」塌到一起。
        assertNotEquals(
            key(server = null, kind = "logo.png"),
            key(server = "logo.png", kind = ""),
        )
    }

    @Test
    fun traceIdSeparatesBatchesOfTheSameGroup() {
        // 同一分组的不同批次必须是不同 traceId——否则「新建日志树」根本不成立。
        assertNotEquals(
            imageLogGroupTraceId(key(), batchId = 1L),
            imageLogGroupTraceId(key(), batchId = 2L),
        )
    }

    @Test
    fun groupingExtrasCarryServerNameUnderTheBusinessLogKey() {
        // 必须复用业务日志那个键：日志查看器的服务器名 chip 因而对图片节点直接生效、查看器零改动。
        val extras = imageLogGroupingExtras("Library", "家庭影院", "Images/Primary")

        assertEquals("家庭影院", extras[LogContext.EXTRA_SERVER_NAME])
        assertEquals("Library", extras[LogContext.EXTRA_IMAGE_PAGE])
        assertEquals("Images/Primary", extras[LogContext.EXTRA_IMAGE_KIND])
    }

    @Test
    fun groupingExtrasOmitServerKeyWhenUnknown() {
        // 拿不到服务器名时不写键，而非写空串占位：空串会在折叠态渲染出一个空白 chip。
        val extras = imageLogGroupingExtras("Library", null, "logo.png")

        assertNull(extras[LogContext.EXTRA_SERVER_NAME])
        assertEquals("Library", extras[LogContext.EXTRA_IMAGE_PAGE])
    }
}

/**
 * 图片日志树的**新建时机**（ADR-0048 决策 24）。
 *
 * 被修的缺陷：分组键原是纯身份函数、不含时间成分，故整个运行期内一个组合只有一个节点，后续所有同类图片
 * 请求都被追加进它；而该节点的排序时间被钉在首次出现的时刻（`entries.minOf { timestamp }`）、顶层又按
 * 时间倒序，于是它不断下沉，新请求进了一个沉到列表底部的旧节点——在实时追加视图里等于看不见。
 */
class ImageLogBatchTrackerTest {
    private val gap = 1_000L

    /** 可控时钟：批次判定完全依赖时间，用真实时钟测不出确定行为。 */
    private class FakeClock(var now: Long = 0L) {
        fun advance(ms: Long) {
            now += ms
        }
    }

    private fun tracker(clock: FakeClock) =
        ImageLogBatchTracker(idleGapMs = gap, nowMs = { clock.now })

    @Test
    fun concurrentRequestsInOneBurstShareOneBatch() = runTest {
        val clock = FakeClock()
        val tracker = tracker(clock)

        // 一波并发：20 张图先后进入、都还没完成。
        val ids = (1..20).map {
            clock.advance(5L)
            tracker.beginRequest("group")
        }

        assertEquals(1, ids.distinct().size, "同一波并发请求必须同批，实际得到 ${ids.distinct()}")
    }

    @Test
    fun newBatchAfterIdleGapWithNothingInFlight() = runTest {
        val clock = FakeClock()
        val tracker = tracker(clock)

        val first = tracker.beginRequest("group")
        tracker.endRequest("group")
        clock.advance(gap + 1)
        val second = tracker.beginRequest("group")

        assertNotEquals(first, second, "全部完成并静默超过间隔后，下一个请求必须开新批")
    }

    @Test
    fun noNewBatchWhileStillWithinIdleGap() = runTest {
        val clock = FakeClock()
        val tracker = tracker(clock)

        val first = tracker.beginRequest("group")
        tracker.endRequest("group")
        clock.advance(gap - 1)
        val second = tracker.beginRequest("group")

        assertEquals(first, second, "静默未超过间隔时不应切批，否则一次加载会被切得七零八落")
    }

    /**
     * 长下载不得被误切：这正是「在途计数」相对「只看时间戳」的价值。
     *
     * 一张大图可能下载数秒（远超间隔）。若只按「距上次活动多久」判断，它完成后紧接着的下一个请求会被
     * 误判为新一波——同一次页面加载被拦腰切成两棵树。
     */
    @Test
    fun longRunningRequestDoesNotFalselySplitTheBatch() = runTest {
        val clock = FakeClock()
        val tracker = tracker(clock)

        val first = tracker.beginRequest("group")
        clock.advance(gap * 5) // 下载持续远超间隔，期间该组一直有请求在途
        val second = tracker.beginRequest("group")

        assertEquals(first, second, "有请求在途期间绝不开新批")
    }

    @Test
    fun differentGroupsGetIndependentBatches() = runTest {
        val clock = FakeClock()
        val tracker = tracker(clock)

        val a = tracker.beginRequest("group-a")
        val b = tracker.beginRequest("group-b")

        assertNotEquals(a, b, "不同分组不能共用批次号，否则两组会被合成一棵树")
    }

    /**
     * 批次号全局单调，故清理空闲组之后不会撞键。
     *
     * 若改成「每组各自从 0 计数」，清理后该组的下一批会重新从 0 开始、与它自己早先那个 0 号批次撞键，
     * 日志遂被合回同一棵树——正是本类要消除的缺陷。
     */
    @Test
    fun batchIdsAreNeverReusedAfterIdleGroupsArePruned() = runTest {
        val clock = FakeClock()
        val tracker = tracker(clock)
        val seen = mutableListOf<Long>()

        repeat(5) {
            seen += tracker.beginRequest("group")
            tracker.endRequest("group")
            clock.advance(gap + 1)
            // 另一个组的活动会触发清理，把已空闲的 "group" 清出去
            tracker.beginRequest("other")
            tracker.endRequest("other")
        }

        assertEquals(seen.size, seen.distinct().size, "批次号被复用了：$seen")
    }

    /**
     * 取消也必须释放在途计数。
     *
     * 图片链路上取消是高频的（滚动离屏、关选集抽屉、切集）。拦截器把 endRequest 放在 finally 里正是为此；
     * 本用例锁定跟踪器这一侧：只要 endRequest 被调用，计数就回到 0、后续静默即可开新批。若漏掉，该组
     * 计数永远回不到 0，此后再也不会开新批——退化成本决策要修的原始缺陷。
     */
    @Test
    fun releasingAfterCancellationLetsTheNextBurstOpenANewBatch() = runTest {
        val clock = FakeClock()
        val tracker = tracker(clock)

        val first = tracker.beginRequest("group")
        tracker.endRequest("group") // 模拟拦截器 finally 中的释放（本次是被取消的请求）
        clock.advance(gap + 1)
        val second = tracker.beginRequest("group")

        assertNotEquals(first, second)
    }

    @Test
    fun unbalancedReleaseDoesNotDriveInFlightNegative() = runTest {
        val clock = FakeClock()
        val tracker = tracker(clock)

        // 多余的 endRequest 不应把计数压成负数——否则之后 inFlight 永远不等于 0，再也开不了新批。
        tracker.beginRequest("group")
        tracker.endRequest("group")
        tracker.endRequest("group")
        tracker.endRequest("group")
        clock.advance(gap + 1)
        val next = tracker.beginRequest("group")
        tracker.endRequest("group")
        clock.advance(gap + 1)
        val afterThat = tracker.beginRequest("group")

        assertNotEquals(next, afterThat, "计数被压成负数后就再也开不了新批")
    }
}
