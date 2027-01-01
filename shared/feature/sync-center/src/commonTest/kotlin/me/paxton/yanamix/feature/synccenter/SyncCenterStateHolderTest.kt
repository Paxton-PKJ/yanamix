package me.paxton.yanamix.feature.synccenter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.data.sync.SyncAttention
import me.paxton.yanamix.data.sync.SyncQueueRow
import me.paxton.yanamix.data.sync.SyncQueueSnapshot
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.SyncErrorKind
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * [SyncCenterStateHolder] 的投影、订阅次数与动作转发。
 *
 * 三条结构性风险各自钉住：
 *
 * 1. **订阅建立次数失控**（本仓有前科，见 `FavoritesSubscriptionCountTest`）：holder 在 `init` 收集一次，
 *    sheet 开合（.4 的 `syncSheetOpen`）也不得重订——故上游反复发射时订阅数必须恒为 1。
 * 2. **动作路径上做本地修改**：ADR-0072 决策 A 禁止「删行 + 手动通知」那套第二失效传播路径，
 *    故动作只转发、列表只由上游重发射改变。
 * 3. **拿 entityId 冒充标题**：LEFT JOIN 未命中的行必须显示「无摘要」，不得伪造条目名。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncCenterStateHolderTest {

    @Test
    fun subscribesToQueueExactlyOnceAcrossManyEmissions() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        var subscriptions = 0
        // replay = 1 与生产源 `SyncQueueObserver.state`（shareIn(Eagerly, replay = 1)）同形。
        val emissions = MutableSharedFlow<SyncQueueSnapshot>(replay = 1)
        val queue: Flow<SyncQueueSnapshot> = emissions.onSubscription { subscriptions += 1 }

        val holder = holder(queue = queue, scope = scope)
        scope.advanceUntilIdle()
        assertEquals(1, subscriptions, "构造后应恰好建立 1 次队列订阅")

        repeat(50) { index ->
            emissions.emit(snapshot(listOf(row(id = index + 1L))))
            scope.advanceUntilIdle()
        }

        assertEquals(1, subscriptions, "上游反复发射不得重建订阅")
        assertTrue(holder.state.value is SyncCenterUiState.Content, "前提：本用例确实驱动了状态更新")
    }

    @Test
    fun loadingUntilFirstEmissionThenContent() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val emissions = MutableSharedFlow<SyncQueueSnapshot>(replay = 1)
        val holder = holder(queue = emissions, scope = scope)

        assertEquals(
            SyncCenterUiState.Loading,
            holder.state.value,
            "构造后、上游发射前必须是 Loading——「未读到」不等于「队列为空」",
        )

        scope.advanceUntilIdle()
        assertEquals(SyncCenterUiState.Loading, holder.state.value, "订阅已建立但上游还没发射时仍是 Loading")

        emissions.emit(snapshot(rows = emptyList()))
        scope.advanceUntilIdle()
        assertEquals(
            SyncCenterUiState.Content(
                groups = emptyList(),
                inFlightCount = 0,
                isOnline = true,
                clearConfirm = ClearConfirm.Hidden,
            ),
            holder.state.value,
            "上游发射空队列后是「读到且确实为空」，与 Loading 是两个不同的状态",
        )
    }

    @Test
    fun groupsRowsByServerInFirstAppearanceOrderAndResolvesNames() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val emissions = MutableSharedFlow<SyncQueueSnapshot>(replay = 1)
        val repository = RecordingServerRepository(listOf(ServerAProfile, ServerBProfile))
        val holder = holder(queue = emissions, scope = scope, repository = repository)
        scope.advanceUntilIdle()

        emissions.emit(snapshot(rows = emptyList()))
        scope.advanceUntilIdle()
        assertEquals(0, repository.serversCalls, "队列为空时没有名字要显示，不查服务器列表")

        emissions.emit(
            snapshot(
                rows = listOf(
                    row(id = 1, serverId = ServerB),
                    row(id = 2, serverId = ServerA),
                    row(id = 3, serverId = ServerB),
                    row(id = 4, serverId = DeletedServer),
                ),
            ),
        )
        scope.advanceUntilIdle()

        val groups = (holder.state.value as SyncCenterUiState.Content).groups
        assertEquals(
            listOf(ServerB, ServerA, DeletedServer),
            groups.map { it.serverId },
            "组顺序 = 该服务器在队列中首次出现的行序（不是 id 排序、不是服务器列表顺序）",
        )
        assertEquals(
            listOf(ServerBName, ServerAName, DeletedServer),
            groups.map { it.serverName },
            "名字来自 ServerRepository；查不到的 id（服务器已删）显示 id 原文，不编占位名",
        )
        assertEquals(listOf(1L, 3L), groups[0].rows.map { it.id }, "同一服务器的行按队列序归组")
        assertEquals(1, repository.serversCalls, "该 serverId 集合首次出现时查一次名字")

        // 同一 id 集合再发射一次（行内容变了、集合没变）：不得重查——无轮询。
        emissions.emit(
            snapshot(
                rows = listOf(
                    row(id = 1, serverId = ServerB, state = PendingOperationState.InFlight),
                    row(id = 2, serverId = ServerA),
                    row(id = 3, serverId = ServerB, state = PendingOperationState.InFlight),
                    row(id = 4, serverId = DeletedServer),
                ),
            ),
        )
        scope.advanceUntilIdle()
        assertEquals(1, repository.serversCalls, "serverId 集合不变时不得重查服务器名")

        emissions.emit(snapshot(rows = listOf(row(id = 9, serverId = ServerC))))
        scope.advanceUntilIdle()
        assertEquals(2, repository.serversCalls, "serverId 集合变化时重查一次")
    }

    @Test
    fun missingSummaryRowIsMarkedMissingNotFabricated() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val emissions = MutableSharedFlow<SyncQueueSnapshot>(replay = 1)
        val holder = holder(queue = emissions, scope = scope)
        scope.advanceUntilIdle()

        emissions.emit(
            snapshot(
                rows = listOf(
                    row(
                        id = 1,
                        title = "已知标题",
                        type = MediaType.Episode.name,
                        seriesTitle = "已知剧名",
                        seasonNumber = 2,
                        episodeNumber = 3,
                    ),
                    // LEFT JOIN 未命中：title / type 全为 null（CachedMediaItem 的这两列 NOT NULL，
                    // 未命中即整行缺席）。
                    row(id = 2, title = null, type = null, attemptCount = 3, nextAttemptAtEpochMs = 2_000L),
                ),
            ),
        )
        scope.advanceUntilIdle()

        val rows = (holder.state.value as SyncCenterUiState.Content).groups.single().rows
        assertEquals(
            RowUi(
                id = 1,
                kind = PendingOperationKind.SetFavorite,
                state = PendingOperationState.Pending,
                summary = RowSummary.Known(
                    title = "已知标题",
                    type = MediaType.Episode.name,
                    seriesTitle = "已知剧名",
                    seasonNumber = 2,
                    episodeNumber = 3,
                ),
                lastErrorKind = null,
                attemptCount = 0,
                backoffUntilEpochMs = null,
            ),
            rows[0],
            "有摘要的行整条投影（含 kind / attemptCount / 退避截止）应与快照逐字一致",
        )
        assertEquals(
            RowUi(
                id = 2,
                kind = PendingOperationKind.SetFavorite,
                state = PendingOperationState.Pending,
                summary = RowSummary.Missing,
                lastErrorKind = null,
                attemptCount = 3,
                backoffUntilEpochMs = 2_000L,
            ),
            rows[1],
            "摘要缺失的行必须标成 Missing——不得拿 entityId（media-2）冒充标题",
        )
    }

    @Test
    fun eachActionForwardsExactlyOnceAndMutatesNothingLocally() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val emissions = MutableSharedFlow<SyncQueueSnapshot>(replay = 1)
        val actions = RecordingSyncQueueActions()
        val holder = holder(queue = emissions, scope = scope, actions = actions)
        scope.advanceUntilIdle()

        emissions.emit(
            snapshot(
                rows = listOf(
                    row(id = 1),
                    row(id = 2, state = PendingOperationState.Failed, lastErrorKind = "StorageFailure"),
                    row(id = 3, state = PendingOperationState.InFlight),
                ),
            ),
        )
        scope.advanceUntilIdle()
        val before = holder.state.value
        assertTrue(before is SyncCenterUiState.Content, "前提：动作应在读到队列之后转发")

        holder.cancel(1)
        holder.retry(2)
        holder.discard(3)
        scope.advanceUntilIdle()

        assertEquals(listOf(1L), actions.cancelled, "取消应恰好转发 1 次")
        assertEquals(listOf(2L), actions.retried, "重试应恰好转发 1 次")
        assertEquals(listOf(3L), actions.discarded, "丢弃应恰好转发 1 次")
        assertEquals(0, actions.clearQueueCalls, "单条动作不得顺带清空队列")
        assertEquals(
            before,
            holder.state.value,
            "动作不得本地改列表：列表（含行数与各行状态）只能由上游重发射改变",
        )
    }

    @Test
    fun legacyOrUnknownNonBlankErrorKindMapsToUnknownWithoutDroppingFailureClassification() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val emissions = MutableSharedFlow<SyncQueueSnapshot>(replay = 1)
        val actions = RecordingSyncQueueActions()
        val holder = holder(queue = emissions, scope = scope, actions = actions)
        scope.advanceUntilIdle()

        val legacyRow = row(id = 10, state = PendingOperationState.Failed, lastErrorKind = "http_500")
        val sensitiveUnknownRow = row(
            id = 11,
            state = PendingOperationState.Failed,
            lastErrorKind = "LegacySyncTimeout?sig=synth-sig-123&path=/home/alice/sync.db",
        )
        val knownRow = row(id = 12, state = PendingOperationState.Failed, lastErrorKind = "StorageFailure")

        emissions.emit(snapshot(rows = listOf(legacyRow, sensitiveUnknownRow, knownRow)))
        scope.advanceUntilIdle()

        // 原始诊断字符串保留在数据层 SyncQueueRow 边界，UI 投影仅携带类型化枚举。
        assertEquals("http_500", legacyRow.lastErrorKind)
        val rows = (holder.state.value as SyncCenterUiState.Content).groups.single().rows
        assertEquals(SyncErrorKind.Unknown, rows[0].lastErrorKind)
        assertEquals(SyncErrorKind.Unknown, rows[1].lastErrorKind)
        assertEquals(SyncErrorKind.StorageFailure, rows[2].lastErrorKind)

        holder.retry(10)
        holder.discard(11)
        scope.advanceUntilIdle()
        assertEquals(listOf(10L), actions.retried)
        assertEquals(listOf(11L), actions.discarded)
    }

    @Test
    fun clearAllShowsConfirmWithCurrentInFlightCountAndConfirmCallsStore() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val emissions = MutableSharedFlow<SyncQueueSnapshot>(replay = 1)
        val actions = RecordingSyncQueueActions()
        val holder = holder(queue = emissions, scope = scope, actions = actions)
        scope.advanceUntilIdle()

        emissions.emit(
            snapshot(
                rows = listOf(
                    row(id = 1, state = PendingOperationState.InFlight),
                    row(id = 2, state = PendingOperationState.InFlight),
                    row(id = 3),
                ),
            ),
        )
        scope.advanceUntilIdle()
        assertEquals(
            ClearConfirm.Hidden,
            (holder.state.value as SyncCenterUiState.Content).clearConfirm,
            "未点击清空前不应有确认框",
        )

        val beforeClearAll = holder.state.value
        holder.clearAll()
        assertEquals(
            ClearConfirm.Visible(inFlightCount = 2),
            (holder.state.value as SyncCenterUiState.Content).clearConfirm,
            "清空只弹确认框，并锁定此刻的在途计数（确认框正文要如实报数）",
        )
        scope.advanceUntilIdle()
        assertEquals(0, actions.clearQueueCalls, "确认之前不得清空队列")

        // 取消：关确认框、不碰队列，且回到打开确认框之前的状态。
        holder.dismissClear()
        scope.advanceUntilIdle()
        assertEquals(0, actions.clearQueueCalls, "取消清空不得触碰队列")
        assertEquals(beforeClearAll, holder.state.value, "取消清空应回到打开确认框之前的状态")

        holder.clearAll()
        holder.confirmClear()
        scope.advanceUntilIdle()
        assertEquals(1, actions.clearQueueCalls, "确认后应恰好清空 1 次")
        assertEquals(
            ClearConfirm.Hidden,
            (holder.state.value as SyncCenterUiState.Content).clearConfirm,
            "确认后确认框关闭",
        )

        holder.confirmClear()
        scope.advanceUntilIdle()
        assertEquals(1, actions.clearQueueCalls, "确认框已关闭后再调 confirmClear 不得重复清空")
    }

    // ── 测试替身 ──

    private fun holder(
        queue: Flow<SyncQueueSnapshot>,
        scope: TestScope,
        actions: RecordingSyncQueueActions = RecordingSyncQueueActions(),
        repository: RecordingServerRepository = RecordingServerRepository(listOf(ServerAProfile, ServerBProfile)),
    ): SyncCenterStateHolder = SyncCenterStateHolder(
        queue = queue,
        actions = actions,
        serverRepository = repository,
        scope = scope,
    )

    /** 只记录调用，不产生任何状态——动作的结果只能经队列订阅回来。 */
    private class RecordingSyncQueueActions : SyncQueueActions {
        val cancelled = mutableListOf<Long>()
        val retried = mutableListOf<Long>()
        val discarded = mutableListOf<Long>()
        var clearQueueCalls = 0
            private set

        override suspend fun cancel(id: Long): DomainResult<Unit> {
            cancelled += id
            return DomainResult.Success(Unit)
        }

        override suspend fun retry(id: Long): DomainResult<Unit> {
            retried += id
            return DomainResult.Success(Unit)
        }

        override suspend fun discard(id: Long): DomainResult<Unit> {
            discarded += id
            return DomainResult.Success(Unit)
        }

        override suspend fun clearQueue(): DomainResult<Unit> {
            clearQueueCalls += 1
            return DomainResult.Success(Unit)
        }
    }

    /** 只实现 [servers]（holder 只用它换显示名）；其余成员在本用例中不可达。 */
    private class RecordingServerRepository(
        private val profiles: List<ServerProfile>,
    ) : ServerRepository {
        var serversCalls = 0
            private set

        override suspend fun servers(): DomainResult<List<ServerProfile>> {
            serversCalls += 1
            return DomainResult.Success(profiles)
        }

        override suspend fun server(id: ServerId): DomainResult<ServerProfile> = unsupported()

        override suspend fun activeServer(): DomainResult<ServerProfile?> = unsupported()

        override suspend fun sidebarServers(): DomainResult<List<ServerProfile>> = unsupported()

        override suspend fun updateServerPinnedToSidebar(
            serverId: ServerId,
            pinned: Boolean,
        ): DomainResult<Unit> = unsupported()

        override suspend fun reorderSidebarServers(serverIds: List<ServerId>): DomainResult<Unit> = unsupported()

        override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = unsupported()

        override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> = unsupported()

        override suspend fun testConnection(serverUrl: String): DomainResult<Unit> = unsupported()

        override suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser> = unsupported()

        override suspend fun logout(serverId: ServerId): DomainResult<Unit> = unsupported()

        override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> = unsupported()

        override suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit> = unsupported()

        override suspend fun updateServerCustomIcon(
            serverId: ServerId,
            icon: ServerCustomIcon?,
        ): DomainResult<Unit> = unsupported()

        override suspend fun updateServerCustomTags(
            serverId: ServerId,
            tags: List<String>,
        ): DomainResult<Unit> = unsupported()

        override suspend fun updateServerParticipatesInAggregation(
            serverId: ServerId,
            participates: Boolean,
        ): DomainResult<Unit> = unsupported()

        private fun <T> unsupported(): DomainResult<T> =
            DomainResult.Failure(DomainError.Unsupported("Not used by this test"))
    }

    private companion object {
        const val ServerA = "server-1"
        const val ServerB = "server-2"
        const val ServerC = "server-3"
        const val DeletedServer = "server-deleted"
        const val ServerAName = "客厅服务器"
        const val ServerBName = "卧室服务器"

        val ServerAProfile = ServerProfile(id = ServerId(ServerA), name = ServerAName, baseUrl = "http://a")
        val ServerBProfile = ServerProfile(id = ServerId(ServerB), name = ServerBName, baseUrl = "http://b")

        fun row(
            id: Long,
            serverId: String = ServerA,
            state: PendingOperationState = PendingOperationState.Pending,
            title: String? = "标题 $id",
            type: String? = MediaType.Movie.name,
            seriesTitle: String? = null,
            seasonNumber: Long? = null,
            episodeNumber: Long? = null,
            lastErrorKind: String? = null,
            attemptCount: Long = 0,
            nextAttemptAtEpochMs: Long? = null,
        ): SyncQueueRow = SyncQueueRow(
            id = id,
            serverId = serverId,
            userId = "user-1",
            entityId = "media-$id",
            kind = PendingOperationKind.SetFavorite,
            state = state,
            attemptCount = attemptCount,
            nextAttemptAtEpochMs = nextAttemptAtEpochMs,
            lastErrorKind = lastErrorKind,
            createdAtEpochMs = 1_000L + id,
            title = title,
            type = type,
            seriesTitle = seriesTitle,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )

        fun snapshot(
            rows: List<SyncQueueRow>,
            blockedServerIds: Set<String> = emptySet(),
            isOnline: Boolean = true,
        ): SyncQueueSnapshot = SyncQueueSnapshot(
            rows = rows,
            pendingCount = rows.count { it.state == PendingOperationState.Pending },
            inFlightCount = rows.count { it.state == PendingOperationState.InFlight },
            failedCount = rows.count { it.state == PendingOperationState.Failed },
            blockedServerIds = blockedServerIds,
            isOnline = isOnline,
            // attention / attentionCount 由 .1 的 SyncQueueObserver 计算、由 .2/.4 的 badge 消费，
            // 本 holder 不读它们，故填最低档（None/0）。
            attention = SyncAttention.None,
            attentionCount = 0,
        )
    }
}
