package me.paxton.yanamix.data.sync

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.platform.api.network.NetworkState

/**
 * ADR-0072 决策 C/D 的判据表。三个输入（队列 SQL 订阅 / blockedServers / 网络）全部由测试直接驱动。
 *
 * **v1.5（.6-A）起观察者不再读时钟**：Backlog 的判据是「存在尚未成功的行，且该行离线攒着或
 * 至少失败过一次」，与「当前时刻」无关，故 [SyncQueueObserver] 不再收 `clock` 参数，本 harness
 * 也不再注入假时钟。下面仍有两个用例要表达「退避已到期 / 还在窗口内」——那只影响
 * `PendingOperationStore.drainBucket` 的取件门（`.kt:524` 的 `next_attempt_at > clock()`），
 * 与角标判据无关，故改用**相对真实当前时刻**的常量（±1 小时，远大于测试本身的耗时，
 * 不引入等待、也不引入 flaky 窗口），而不是注入时钟。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncQueueObserverTest {
    @Test
    fun offlinePendingRowRaisesBacklog() = runTest {
        val harness = harness(isOnline = false)
        harness.store.enqueue(input(entityId = "media-1"))

        val snapshot = harness.snapshot()

        assertEquals(SyncAttention.Backlog, snapshot.attention)
        assertEquals(1, snapshot.attentionCount)
        assertEquals(1, snapshot.pendingCount)
    }

    @Test
    fun offlineReportStopRowIsObservedCleanlyAsBacklog() = runTest {
        val harness = harness(isOnline = false)
        harness.store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = me.paxton.yanamix.domain.id.ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-stop"),
                position = kotlin.time.Duration.parse("45s"),
                duration = kotlin.time.Duration.parse("10m"),
                playSessionId = "ps-1",
                mediaSourceId = "ms-1",
            ),
            lastPlayedEpochMs = 2_000L,
        )

        val snapshot = harness.snapshot()

        assertEquals(SyncAttention.Backlog, snapshot.attention)
        assertEquals(1, snapshot.attentionCount)
        assertEquals(1, snapshot.pendingCount)
        assertEquals(PendingOperationKind.ReportStop, snapshot.rows.single().kind)
        assertEquals("media-stop", snapshot.rows.single().entityId)
    }

    @Test
    fun goingOfflineRaisesBacklogForAnAlreadyQueuedRow() = runTest {
        val harness = harness(isOnline = true)
        harness.store.enqueue(input(entityId = "media-1"))
        assertEquals(SyncAttention.None, harness.snapshot().attention)

        harness.network.value = NetworkState(isOnline = false)

        val snapshot = harness.snapshot()
        assertEquals(SyncAttention.Backlog, snapshot.attention)
        assertEquals(1, snapshot.attentionCount)
    }

    @Test
    fun blockedServerOutranksBacklogEvenWhileOnline() = runTest {
        val harness = harness(isOnline = true)
        harness.store.enqueue(input(entityId = "media-1"))

        harness.blocked.value = setOf("server-1")

        val snapshot = harness.snapshot()
        assertEquals(SyncAttention.Blocked, snapshot.attention)
        assertEquals(1, snapshot.attentionCount)
        assertEquals(setOf("server-1"), snapshot.blockedServerIds)
    }

    /**
     * 态 ③「退避窗口内」。
     *
     * **v1.5（.6-A）起这条的成立理由换了**：旧判据靠 `next_attempt_at > now` 命中，新判据靠该行
     * `last_error_kind` 非空（退避一定由一次失败产生，见 `PendingOperationStore.markRetry`）。
     * 断言与用例名不变——用户可见的结论仍是「重试中的那行算积压」；变的是判据来源，
     * 而这条用例本身对**两种判据都成立**，故它是「改判据不改行为」的守门用例。
     */
    @Test
    fun pendingRowInsideBackoffWindowRaisesBacklog() = runTest {
        val harness = harness(isOnline = true)
        val operation = harness.store.enqueue(input(entityId = "media-1"))
        harness.store.markInFlight(operation.id)
        harness.store.markRetry(
            id = operation.id,
            nextAttemptAtEpochMs = NOW + ONE_HOUR_MS,
            errorKind = "ResponseFailure",
            errorDetail = "503",
        )

        val snapshot = harness.snapshot()

        assertEquals(SyncAttention.Backlog, snapshot.attention)
        assertEquals(1, snapshot.attentionCount)
        assertEquals(1, snapshot.pendingCount)
    }

    /**
     * 主判据（真机缺陷 #1 的复现）：**角标在整个重试周期里不得熄灭，只有成功删行才熄灭。**
     *
     * 一行首次发送失败后走 `markRetry`（Pending + 退避）→ 到期被同步器取走 `markInFlight`
     * （重发中）→ 再失败 `markRetry` → …… → 成功 `markSucceeded`（删行）。
     * 旧判据只在「Pending + 退避窗口内」时命中：`markInFlight` 一落库 `next_attempt_at` 还在但
     * state 已是 InFlight（旧判据只看 Pending 行），角标当场熄灭；下次 `markRetry` 又亮——
     * 用户看到的就是**一次请求重试闪一次**。新判据把「失败过一次且尚未成功」整段算作积压。
     *
     * 末尾那条序列断言是**去闪烁的机械化表述**：从第一次亮起，到删行那次发射之间，
     * 不得出现任何一次 None。
     */
    @Test
    fun retryCycleKeepsBacklogLitUntilSuccessDeletesTheRow() = runTest {
        val harness = harness(isOnline = true)
        val operation = harness.store.enqueue(input(entityId = "media-1"))
        harness.store.markInFlight(operation.id)
        harness.store.markRetry(
            id = operation.id,
            nextAttemptAtEpochMs = NOW + ONE_HOUR_MS,
            errorKind = "ResponseFailure",
            errorDetail = "503",
        )
        assertEquals(SyncAttention.Backlog, harness.snapshot().attention)

        // 退避到期，同步器把它取走重发：state 变 InFlight，last_error_kind 仍在。
        // 旧判据在这一步熄灭（红侧就是这里）。
        harness.store.markInFlight(operation.id)
        assertEquals(SyncAttention.Backlog, harness.snapshot().attention)
        assertEquals(1, harness.snapshot().attentionCount)

        // 第二次失败：仍是同一条行、同一个重试周期，不得重新计数、更不得熄灭。
        harness.store.markRetry(
            id = operation.id,
            nextAttemptAtEpochMs = NOW + ONE_HOUR_MS,
            errorKind = "ResponseFailure",
            errorDetail = "503",
        )
        assertEquals(SyncAttention.Backlog, harness.snapshot().attention)
        assertEquals(1, harness.snapshot().attentionCount)

        harness.store.markSucceeded(operation.id)

        val afterSuccess = harness.snapshot()
        assertEquals(SyncAttention.None, afterSuccess.attention)
        assertEquals(0, afterSuccess.attentionCount)
        assertTrue(afterSuccess.rows.isEmpty(), "成功即删行，队列应为空")

        // 去闪烁：第一次亮起之后的每一次发射（除最后一次删行外）都必须是 Backlog。
        val sequence = harness.emissions().map { it.attention }
        val firstBacklog = sequence.indexOf(SyncAttention.Backlog)
        assertTrue(firstBacklog >= 0, "前提：本轮应至少亮起一次；实测序列 = $sequence")
        val litRun = sequence.subList(firstBacklog, sequence.size)
        assertTrue(
            litRun.dropLast(1).none { it == SyncAttention.None },
            "重试周期内角标不得熄灭（只有成功删行那次可以）；实测序列 = $litRun",
        )
        assertEquals(SyncAttention.None, litRun.last(), "最后一次发射是删行后的空队列")
    }

    /**
     * 退避**已到期但同步器还没取走**的行仍是积压。旧判据在这一步给出 None
     * （`next_attempt_at > now` 不再成立），于是「同步器慢了一拍」就会被读成「已经同步好了」。
     * `attentionCount` 断言同时守住另一头：新入队的正常行不得被算进积压数。
     */
    @Test
    fun expiredBackoffPendingRowStaysBacklogUntilPicked() = runTest {
        val harness = harness(isOnline = true)
        val operation = harness.store.enqueue(input(entityId = "media-1"))
        harness.store.markInFlight(operation.id)
        harness.store.markRetry(
            id = operation.id,
            nextAttemptAtEpochMs = NOW - ONE_HOUR_MS,
            errorKind = "ResponseFailure",
            errorDetail = "503",
        )
        // 另一条正常入队的行：它在线、没失败过，不该被算进积压数。
        harness.store.enqueue(input(entityId = "media-2"))

        val snapshot = harness.snapshot()

        assertEquals(SyncAttention.Backlog, snapshot.attention)
        assertEquals(1, snapshot.attentionCount, "只有失败过的那行算积压，新入队的正常行不算")
        assertEquals(2, snapshot.pendingCount)
    }

    /**
     * 手动重试一条 Failed 行 = 从头来过的**首次尝试**（`.sq:110-114` 的 `retryFailed` 清
     * `last_error_kind` 且把 `next_attempt_at` 置空），故在线发送期间角标为 None——
     * 「正常路径不亮」这条在手动重试路径上同样成立，不会因为「历史上失败过一次」就一直亮着。
     */
    @Test
    fun manualRetryFromFailedIsAFreshAttempt() = runTest {
        val harness = harness(isOnline = true)
        val operation = harness.store.enqueue(input(entityId = "media-1"))
        harness.store.markInFlight(operation.id)
        harness.store.markFailed(operation.id, errorKind = "ResponseFailure", errorDetail = "404")
        assertEquals(SyncAttention.Failed, harness.snapshot().attention)

        harness.store.retryFailed(operation.id)

        val snapshot = harness.snapshot()
        val row = snapshot.rows.single()
        assertEquals(PendingOperationState.Pending, row.state)
        assertNull(row.lastErrorKind, "手动重试是新的首次尝试：错误痕迹必须被清掉")
        assertNull(row.nextAttemptAtEpochMs)
        assertEquals(SyncAttention.None, snapshot.attention)
    }

    @Test
    fun onlineQueueWithoutBackoffShowsNoBadge() = runTest {
        val harness = harness(isOnline = true)
        harness.store.enqueue(input(entityId = "media-pending"))
        val inFlight = harness.store.enqueue(input(entityId = "media-in-flight"))
        harness.store.markInFlight(inFlight.id)

        val snapshot = harness.snapshot()

        assertEquals(SyncAttention.None, snapshot.attention)
        assertEquals(0, snapshot.attentionCount)
        assertEquals(1, snapshot.pendingCount)
        assertEquals(1, snapshot.inFlightCount)
    }

    @Test
    fun failedRowsOutrankBacklog() = runTest {
        val harness = harness(isOnline = false)
        harness.store.enqueue(input(entityId = "media-pending"))
        val failed = harness.store.enqueue(input(entityId = "media-failed"))
        harness.store.markInFlight(failed.id)
        harness.store.markFailed(failed.id, errorKind = "ResponseFailure", errorDetail = "404")

        val snapshot = harness.snapshot()

        assertEquals(SyncAttention.Failed, snapshot.attention)
        assertEquals(1, snapshot.attentionCount)
        assertEquals(1, snapshot.failedCount)
    }

    /**
     * 退避到期的推进者是**同步器的真实排空**，不是界面计时器：角标该在同步器把那次请求真的发成功
     * （删行）之后才熄灭。
     *
     * **v1.5（.6-A）语义修正**：本用例原名 `backoffExpiryClearsBacklogThroughTheDrainWrite`，
     * 原表述是「时钟推过 `next_attempt_at` 并排空一次，attention 随之自行熄灭」。该因果**已被本单
     * 推翻**——时钟不再是熄灭条件（观察者根本不读时钟），退避到期只说明「可以重发了」。故断言改为
     * 两段：到期未取走时**仍是积压**，只有排空成功（删行）才熄灭。用例名随之改为
     * `backoffExpiryKeepsBacklogUntilTheDrainSucceeds`。
     *
     * 注意 `next_attempt_at` 必须落在过去，`drainBucket` 的取件门才放行
     * （`PendingOperationStore.kt:524`）；那扇门属同步器排空逻辑，本单未动。
     */
    @Test
    fun backoffExpiryKeepsBacklogUntilTheDrainSucceeds() = runTest {
        val harness = harness(isOnline = true)
        val operation = harness.store.enqueue(input(entityId = "media-1"))
        harness.store.markInFlight(operation.id)
        harness.store.markRetry(
            id = operation.id,
            nextAttemptAtEpochMs = NOW - ONE_HOUR_MS,
            errorKind = "ResponseFailure",
            errorDetail = "503",
        )
        // 退避已到期、同步器尚未取走：积压仍在（旧判据在这一步已是 None）。
        assertEquals(SyncAttention.Backlog, harness.snapshot().attention)

        harness.store.drainBucket("server-1", "user-1", "media-1") { PendingOperationDisposition.Succeeded }

        val snapshot = harness.snapshot()
        assertEquals(SyncAttention.None, snapshot.attention)
        assertEquals(0, snapshot.pendingCount)
        assertEquals(0, snapshot.rows.size)
    }

    @Test
    fun leftJoinKeepsRowWhoseSummaryIsMissing() = runTest {
        val harness = harness(isOnline = true)
        harness.store.enqueue(input(entityId = "media-without-summary"))

        val snapshot = harness.snapshot()

        assertEquals(1, snapshot.rows.size)
        assertEquals("media-without-summary", snapshot.rows.single().entityId)
        assertNull(snapshot.rows.single().title)
        assertNull(snapshot.rows.single().type)
        assertNull(snapshot.rows.single().seriesTitle)
        assertNull(snapshot.rows.single().seasonNumber)
        assertNull(snapshot.rows.single().episodeNumber)
    }

    /**
     * 上一条只证明「摘要缺失时行仍在」。本条补 JOIN 的**命中侧**：ON 条件写错时
     * （例如漏掉 `media_id`），上一条仍会绿，本条会红。
     */
    @Test
    fun leftJoinReadsSummaryColumnsWhenTheRowExists() = runTest {
        val harness = harness(isOnline = true, seed = ::seedSummary)
        harness.store.enqueue(input(entityId = "media-with-summary"))

        val snapshot = harness.snapshot()

        assertEquals(1, snapshot.rows.size)
        assertEquals("Pilot", snapshot.rows.single().title)
        assertEquals("Episode", snapshot.rows.single().type)
        assertEquals("Season 1", snapshot.rows.single().seriesTitle)
        assertEquals(1L, snapshot.rows.single().seasonNumber)
        assertEquals(2L, snapshot.rows.single().episodeNumber)
    }

    @Test
    fun queueWritesReemitSnapshotWithoutAnyManualNotification() = runTest {
        val harness = harness(isOnline = true)
        val afterSubscribe = harness.emissions().size

        val operation = harness.store.enqueue(input(entityId = "media-1"))
        harness.settle()
        val afterEnqueue = harness.emissions().size
        assertTrue(afterEnqueue > afterSubscribe, "入队必须经 SQL 订阅自行重发射")
        assertEquals(1, harness.emissions().last().pendingCount)

        harness.store.cancelPending(operation.id)
        harness.settle()
        assertTrue(harness.emissions().size > afterEnqueue, "取消删行同样必须经 SQL 订阅自行重发射")
        assertEquals(0, harness.emissions().last().pendingCount)
        assertTrue(harness.emissions().last().rows.isEmpty())
    }

    @Test
    fun blockedAttentionClearsWhenNoUnsettledRowsRemainForBlockedServer() = runTest {
        val harness = harness(isOnline = true)
        val operation = harness.store.enqueue(input(entityId = "media-1", serverId = "server-1"))
        harness.blocked.value = setOf("server-1")

        val blockedSnapshot = harness.snapshot()
        assertEquals(SyncAttention.Blocked, blockedSnapshot.attention)
        assertEquals(1, blockedSnapshot.attentionCount)
        assertEquals(setOf("server-1"), blockedSnapshot.blockedServerIds)

        // Even before the synchronizer prunes blockedServers, cancelling the last Pending row clears Blocked.
        harness.store.cancelPending(operation.id)

        val clearedSnapshot = harness.snapshot()
        assertEquals(SyncAttention.None, clearedSnapshot.attention)
        assertEquals(0, clearedSnapshot.attentionCount)
        assertEquals(emptySet(), clearedSnapshot.blockedServerIds)
    }

    @Test
    fun blockedAttentionStaysActiveWhileInFlightRowRemainsAndClearsWhenSettled() = runTest {
        val harness = harness(isOnline = true)
        val inFlight = harness.store.enqueue(input(entityId = "media-in-flight", serverId = "server-1"))
        harness.store.markInFlight(inFlight.id)
        harness.store.enqueue(input(entityId = "media-pending", serverId = "server-1"))
        harness.blocked.value = setOf("server-1")

        harness.store.clearQueue(serverId = "server-1")

        val duringInFlight = harness.snapshot()
        assertEquals(1, duringInFlight.inFlightCount)
        assertEquals(0, duringInFlight.pendingCount)
        assertEquals(SyncAttention.Blocked, duringInFlight.attention)
        assertEquals(1, duringInFlight.attentionCount)
        assertEquals(setOf("server-1"), duringInFlight.blockedServerIds)

        harness.store.markSucceeded(inFlight.id)

        val afterSettled = harness.snapshot()
        assertEquals(SyncAttention.None, afterSettled.attention)
        assertEquals(0, afterSettled.attentionCount)
        assertEquals(emptySet(), afterSettled.blockedServerIds)
    }

    @Test
    fun blockedServerWithOnlyFailedRowsFallsThroughToFailedAttention() = runTest {
        val harness = harness(isOnline = true)
        val failed = harness.store.enqueue(input(entityId = "media-failed", serverId = "server-1"))
        harness.store.markInFlight(failed.id)
        harness.store.markFailed(failed.id, errorKind = "ResponseFailure", errorDetail = "404")
        harness.blocked.value = setOf("server-1")

        val snapshot = harness.snapshot()
        assertEquals(SyncAttention.Failed, snapshot.attention)
        assertEquals(1, snapshot.attentionCount)
        assertEquals(emptySet(), snapshot.blockedServerIds)
    }

    private class Harness(
        val store: PendingOperationStore,
        val blocked: MutableStateFlow<Set<String>>,
        val network: MutableStateFlow<NetworkState>,
        private val testScope: TestScope,
        private val emissions: MutableList<SyncQueueSnapshot>,
    ) {
        // 调度器已排空（本 harness 下发射实际是内联完成的，这一步是为「某处改成需要派发」留的收敛点）。
        fun settle() = testScope.advanceUntilIdle()

        fun snapshot(): SyncQueueSnapshot {
            settle()
            return emissions.last()
        }

        fun emissions(): MutableList<SyncQueueSnapshot> {
            settle()
            return emissions
        }
    }

    private fun TestScope.harness(
        isOnline: Boolean,
        blocked: Set<String> = emptySet(),
        seed: (JdbcSqliteDriver) -> Unit = {},
    ): Harness {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { YanamixCache.Schema.create(it) }
        val cache = YanamixCache(driver)
        val store = PendingOperationStore(cache)
        // 摘要在订阅建立之前写入：本类只验证读路径的 JOIN 与列映射，写入路径不在范围内，
        // 而裸 driver 写入不触发查询通知，订阅之后再写就读不到。
        seed(driver)
        val blockedFlow = MutableStateFlow(blocked)
        val networkFlow = MutableStateFlow(NetworkState(isOnline = isOnline))
        val emissions = mutableListOf<SyncQueueSnapshot>()
        // 观察者的 shareIn 作用域用 UnconfinedTestDispatcher：本仓既有订阅型测试（FavoritesSubscriptionCountTest、
        // CachingMediaRepositoryTest 的存活订阅）一律用 unconfined 收集器，因为 `backgroundScope.launch`
        // 排到 StandardTestDispatcher 上的任务在本 harness 里不会被 `advanceUntilIdle()` 执行（实测
        // plainLaunch=0 / unconfinedLaunch=1，见本单 fix report 的工单偏差登记），而 unconfined
        // 会让首次发射与每次查询通知都在调用线程内联完成。
        val observer = SyncQueueObserver(
            cache = cache,
            blockedServers = blockedFlow,
            networkState = networkFlow,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            context = EmptyCoroutineContext,
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            observer.state.collect { emissions += it }
        }
        advanceUntilIdle()
        return Harness(
            store = store,
            blocked = blockedFlow,
            network = networkFlow,
            testScope = this,
            emissions = emissions,
        )
    }

    private fun seedSummary(driver: JdbcSqliteDriver) {
        driver.execute(
            identifier = null,
            sql = """
                INSERT INTO CachedMediaItem (
                    server_id, user_id, media_id, title, type,
                    series_title, season_number, episode_number,
                    aggregate_version, projected_commit_id, cached_at_epoch_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, 1, ?)
            """.trimIndent(),
            parameters = 9,
        ) {
            bindString(0, "server-1")
            bindString(1, "user-1")
            bindString(2, "media-with-summary")
            bindString(3, "Pilot")
            bindString(4, "Episode")
            bindString(5, "Season 1")
            bindLong(6, 1L)
            bindLong(7, 2L)
            bindLong(8, 1_000L)
        }
    }

    private fun input(entityId: String, serverId: String = "server-1", userId: String = "user-1") =
        PendingOperationInput(serverId, userId, entityId, PendingOperationKind.SetFavorite, "true")

    private companion object {
        /**
         * 真实当前时刻。观察者已不读时钟，这个值只用于造出「明显在未来 / 明显在过去」的
         * `next_attempt_at`：一处喂给旧判据（红侧）与 `drainBucket` 的取件门，一处给新用例做前置。
         * 偏移取 ±1 小时——远大于任何一次测试运行的耗时，故不存在 flaky 窗口，也不需要等待。
         */
        val NOW = Clock.System.now().toEpochMilliseconds()
        const val ONE_HOUR_MS = 3_600_000L
    }
}
