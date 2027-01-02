package me.paxton.yanamix.feature.synccenter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * `SyncCenterContent` 的渲染与回调接线。
 *
 * 钉的是**只有真渲染才能成立**的四件事：
 *
 * 1. 「未读到」与「队列为空」渲染**不同**文案（两个 tag 互斥出现，且取到的文本不相等）。
 * 2. 行的可用动作**只由行状态决定**：`Pending` 只有取消、`Failed` 只有重试 / 丢弃、`InFlight` 三者皆无；
 *    每个按钮点击触发对应回调**恰好一次**，其余回调零次（次数是接线最容易被忽略的断言维度）。
 * 3. 清空确认框只在有在途行时写「N 项正在发送，不会被清除」；N = 0 时那句不存在。
 * 4. 摘要缺失的行不拿 entityId 冒充标题——用「先让某行标题等于该串、确认能命中，再换成 Missing 行断言
 *    命中不到」的对照写法，避免断言空转。
 */
@OptIn(ExperimentalTestApi::class)
class SyncCenterContentDesktopTest {

    @Test
    fun loadingAndEmptyStatesRenderDifferentText() = runComposeUiTest {
        var state by mutableStateOf<SyncCenterUiState>(SyncCenterUiState.Loading)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 360.dp, height = 520.dp)) {
                    SyncCenterContent(state = state, onCancel = {}, onRetry = {}, onDiscard = {}, onClearAll = {}, onConfirmClear = {}, onDismissClear = {}, onReLogin = {})
                }
            }
        }
        waitForIdle()

        onNodeWithTag(SyncCenterLoadingTestTag).assertExists()
        onNodeWithTag(SyncCenterEmptyTestTag).assertDoesNotExist()
        // 两个空态都没有可清空的行（未读到 / 确实为空），清空按钮不可用。
        onNodeWithTag(SyncClearTestTag).assertIsNotEnabled()
        val loadingText = textOf(SyncCenterLoadingTestTag)

        state = content(groups = emptyList())
        waitForIdle()

        onNodeWithTag(SyncCenterEmptyTestTag).assertExists()
        onNodeWithTag(SyncCenterLoadingTestTag).assertDoesNotExist()
        onNodeWithTag(SyncClearTestTag).assertIsNotEnabled()
        val emptyText = textOf(SyncCenterEmptyTestTag)

        assertNotEquals(loadingText, emptyText, "「未读到」与「队列为空」必须渲染不同文案")
    }

    @Test
    fun rowActionsMatchStateAndCallOnce() = runComposeUiTest {
        val cancelled = mutableListOf<Long>()
        val retried = mutableListOf<Long>()
        val discarded = mutableListOf<Long>()
        var clearAllCalls = 0
        var clearConfirmCalls = 0
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 360.dp, height = 520.dp)) {
                    SyncCenterContent(
                        state = content(
                            groups = listOf(
                                group(
                                    rows = listOf(
                                        row(id = 1, state = PendingOperationState.Pending),
                                        row(
                                            id = 2,
                                            state = PendingOperationState.Failed,
                                            lastErrorKind = SyncErrorKind.StorageFailure,
                                        ),
                                        row(id = 3, state = PendingOperationState.InFlight),
                                    ),
                                ),
                            ),
                        ),
                        onCancel = { cancelled += it },
                        onRetry = { retried += it },
                        onDiscard = { discarded += it },
                        onClearAll = { clearAllCalls += 1 },
                        onConfirmClear = { clearConfirmCalls += 1 },
                        onDismissClear = {},
                        onReLogin = {},
                    )
                }
            }
        }
        waitForIdle()

        // Pending：只有取消
        onNodeWithTag(syncRowCancelTestTag(1)).assertExists()
        onNodeWithTag(syncRowRetryTestTag(1)).assertDoesNotExist()
        onNodeWithTag(syncRowDiscardTestTag(1)).assertDoesNotExist()
        // Failed：重试 + 丢弃；失败分类随之显示。
        onNodeWithTag(syncRowCancelTestTag(2)).assertDoesNotExist()
        onNodeWithTag(syncRowRetryTestTag(2)).assertExists()
        onNodeWithTag(syncRowDiscardTestTag(2)).assertExists()
        onNodeWithText("同步失败：本地存储失败").assertExists()
        // InFlight：只读——三个动作都不存在，但「正在发送」状态词必须渲染，
        // 以证明这行确实在屏幕上（否则「无按钮」可能只是整行没渲染出来）。
        onNodeWithTag(syncRowCancelTestTag(3)).assertDoesNotExist()
        onNodeWithTag(syncRowRetryTestTag(3)).assertDoesNotExist()
        onNodeWithTag(syncRowDiscardTestTag(3)).assertDoesNotExist()
        onNodeWithText("正在发送").assertExists()

        // 有 Pending / Failed 行 ⇒ 清空可用。
        onNodeWithTag(SyncClearTestTag).assertIsEnabled()

        onNodeWithTag(syncRowCancelTestTag(1)).performClick()
        onNodeWithTag(syncRowRetryTestTag(2)).performClick()
        onNodeWithTag(syncRowDiscardTestTag(2)).performClick()
        waitForIdle()

        runOnIdle {
            assertEquals(listOf(1L), cancelled, "取消应恰好触发一次，且带上该行 id")
            assertEquals(listOf(2L), retried, "重试应恰好触发一次，且带上该行 id")
            assertEquals(listOf(2L), discarded, "丢弃应恰好触发一次，且带上该行 id")
            assertEquals(0, clearAllCalls, "行内动作不得触发清空")
            assertEquals(0, clearConfirmCalls, "行内动作不得触发清空确认")
        }
    }

    @Test
    fun clearConfirmMentionsInFlightCountOnlyWhenPositive() = runComposeUiTest {
        var clearConfirmCalls = 0
        var dismissCalls = 0
        var state by mutableStateOf(
            content(
                groups = listOf(group(rows = listOf(row(id = 1, state = PendingOperationState.InFlight)))),
                inFlightCount = 2,
                clearConfirm = ClearConfirm.Visible(inFlightCount = 2),
            ),
        )
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 360.dp, height = 520.dp)) {
                    SyncCenterContent(
                        state = state,
                        onCancel = {},
                        onRetry = {},
                        onDiscard = {},
                        onClearAll = {},
                        onConfirmClear = { clearConfirmCalls += 1 },
                        onDismissClear = { dismissCalls += 1 },
                        onReLogin = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText("2 项正在发送，不会被清除").assertExists()

        state = content(
            groups = listOf(group(rows = listOf(row(id = 1, state = PendingOperationState.Pending)))),
            inFlightCount = 0,
            clearConfirm = ClearConfirm.Visible(inFlightCount = 0),
        )
        waitForIdle()

        // 没有在途行时这句不显示（0 项是噪音）；确认框本身仍在。
        onAllNodesWithText("不会被清除", substring = true).assertCountEquals(0)
        onNodeWithTag(SyncClearConfirmTestTag).assertExists()

        onNodeWithTag(SyncClearConfirmTestTag).performClick()
        waitForIdle()

        runOnIdle {
            assertEquals(1, clearConfirmCalls, "确认应恰好触发一次 onConfirmClear")
            assertEquals(0, dismissCalls, "确认不得触发取消回调")
        }
    }

    @Test
    fun blockedGroupShowsReLoginAndForwardsServerId() = runComposeUiTest {
        val reLoginServerIds = mutableListOf<String>()
        mainClock.autoAdvance = false
        setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    Surface(modifier = Modifier.size(width = 360.dp, height = 520.dp)) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            SyncCenterContent(
                                state = content(
                                    groups = listOf(
                                        group(
                                            serverId = "server-1",
                                            serverName = "客厅服务器",
                                            blocked = true,
                                            rows = listOf(row(id = 1)),
                                        ),
                                        group(
                                            serverId = "server-2",
                                            serverName = "卧室服务器",
                                            blocked = false,
                                            rows = listOf(row(id = 2, serverId = "server-2")),
                                        ),
                                    ),
                                ),
                                onCancel = {},
                                onRetry = {},
                                onDiscard = {},
                                onClearAll = {},
                                onConfirmClear = {},
                                onDismissClear = {},
                                onReLogin = { reLoginServerIds += it },
                            )
                            AppSnackbarHost(
                                manager = snackbarManager,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }
        }
        mainClock.advanceTimeBy(500)
        waitForIdle()

        onNodeWithText("登录失效", substring = true).assertExists()
        // 未被暂停的服务器不显示重新登录入口（对照组：说明上面那个按钮来自 blocked 分支）。
        onNodeWithTag(syncGroupReLoginTestTag("server-2")).assertDoesNotExist()

        onNodeWithTag(syncGroupReLoginTestTag("server-1")).performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()

        runOnIdle {
            assertEquals(listOf("server-1"), reLoginServerIds, "重新登录应带上该分组的 serverId，且恰好一次")
        }
    }

    @Test
    fun missingSummaryRowDoesNotShowEntityId() = runComposeUiTest {
        // 数据层里这一串是 entityId；这里先让某行的**标题**恰好等于它，
        // 用来证明下面的 assertDoesNotExist 不是「匹配器在本组合里根本命不中文本」的空转。
        val entityIdProbe = "media-2"
        var state by mutableStateOf(content(groups = listOf(group(rows = listOf(row(id = 1, title = entityIdProbe))))))
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 360.dp, height = 520.dp)) {
                    SyncCenterContent(
                        state = state,
                        onCancel = {},
                        onRetry = {},
                        onDiscard = {},
                        onClearAll = {},
                        onConfirmClear = {},
                        onDismissClear = {},
                        onReLogin = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText(entityIdProbe).assertExists()

        state = content(groups = listOf(group(rows = listOf(row(id = 2, summary = RowSummary.Missing)))))
        waitForIdle()

        onNodeWithText("摘要不可用").assertExists()
        onNodeWithText(entityIdProbe).assertDoesNotExist()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun legacyOrUnknownPersistedErrorKindMapsAndRendersLocalizedFailureWithoutRawText() = runComposeUiTest {
        val rawLegacyError = "LegacySyncTimeout?sig=synth-sig-123"
        val retried = mutableListOf<Long>()
        val discarded = mutableListOf<Long>()
        val emissions = MutableSharedFlow<SyncQueueSnapshot>(replay = 1)
        val scope = TestScope(UnconfinedTestDispatcher())
        val holder = SyncCenterStateHolder(
            queue = emissions,
            actions = object : SyncQueueActions {
                override suspend fun cancel(id: Long): DomainResult<Unit> = DomainResult.Success(Unit)
                override suspend fun retry(id: Long): DomainResult<Unit> {
                    retried += id
                    return DomainResult.Success(Unit)
                }
                override suspend fun discard(id: Long): DomainResult<Unit> {
                    discarded += id
                    return DomainResult.Success(Unit)
                }
                override suspend fun clearQueue(): DomainResult<Unit> = DomainResult.Success(Unit)
            },
            serverRepository = stubServerRepository("server-1", "客厅服务器"),
            scope = scope,
        )
        emissions.tryEmit(
            SyncQueueSnapshot(
                rows = listOf(
                    SyncQueueRow(
                        id = 42L,
                        serverId = "server-1",
                        userId = "user-1",
                        entityId = "media-42",
                        kind = PendingOperationKind.SetFavorite,
                        state = PendingOperationState.Failed,
                        attemptCount = 2,
                        nextAttemptAtEpochMs = null,
                        lastErrorKind = rawLegacyError,
                        createdAtEpochMs = 1_000L,
                        title = "旧版同步失败条目",
                        type = MediaType.Movie.name,
                        seriesTitle = null,
                        seasonNumber = null,
                        episodeNumber = null,
                    ),
                ),
                pendingCount = 0,
                inFlightCount = 0,
                failedCount = 1,
                blockedServerIds = emptySet(),
                isOnline = true,
                attention = SyncAttention.None,
                attentionCount = 0,
            ),
        )

        val mappedState = holder.state.value as SyncCenterUiState.Content
        assertEquals(SyncErrorKind.Unknown, mappedState.groups.single().rows.single().lastErrorKind)

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 360.dp, height = 520.dp)) {
                    SyncCenterContent(
                        state = mappedState,
                        onCancel = {},
                        onRetry = { holder.retry(it) },
                        onDiscard = { holder.discard(it) },
                        onClearAll = {},
                        onConfirmClear = {},
                        onDismissClear = {},
                        onReLogin = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText("同步失败：未知错误").assertExists()
        onAllNodesWithText("LegacySyncTimeout", substring = true).assertCountEquals(0)
        onAllNodesWithText("synth-sig-123", substring = true).assertCountEquals(0)
        onNodeWithTag(syncRowRetryTestTag(42L)).assertExists().performClick()
        onNodeWithTag(syncRowDiscardTestTag(42L)).assertExists().performClick()
        waitForIdle()

        runOnIdle {
            assertEquals(listOf(42L), retried, "未知错误码失败行仍须保留重试行为")
            assertEquals(listOf(42L), discarded, "未知错误码失败行仍须保留丢弃行为")
        }
    }

    private fun stubServerRepository(serverId: String, serverName: String): ServerRepository =
        object : ServerRepository {
            override suspend fun servers(): DomainResult<List<ServerProfile>> = DomainResult.Success(
                listOf(ServerProfile(id = ServerId(serverId), name = serverName, baseUrl = "http://localhost")),
            )
            override suspend fun server(id: ServerId): DomainResult<ServerProfile> = unsupported()
            override suspend fun activeServer(): DomainResult<ServerProfile?> = unsupported()
            override suspend fun sidebarServers(): DomainResult<List<ServerProfile>> = unsupported()
            override suspend fun updateServerPinnedToSidebar(serverId: ServerId, pinned: Boolean): DomainResult<Unit> = unsupported()
            override suspend fun reorderSidebarServers(serverIds: List<ServerId>): DomainResult<Unit> = unsupported()
            override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = unsupported()
            override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> = unsupported()
            override suspend fun testConnection(serverUrl: String): DomainResult<Unit> = unsupported()
            override suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser> = unsupported()
            override suspend fun logout(serverId: ServerId): DomainResult<Unit> = unsupported()
            override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> = unsupported()
            override suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit> = unsupported()
            override suspend fun updateServerCustomIcon(serverId: ServerId, icon: ServerCustomIcon?): DomainResult<Unit> = unsupported()
            override suspend fun updateServerCustomTags(serverId: ServerId, tags: List<String>): DomainResult<Unit> = unsupported()
            override suspend fun updateServerParticipatesInAggregation(serverId: ServerId, participates: Boolean): DomainResult<Unit> = unsupported()
            private fun <T> unsupported(): DomainResult<T> = DomainResult.Failure(DomainError.Unsupported("unused"))
        }

    // ── 夹具 ──

    private fun ComposeUiTest.textOf(tag: String): String =
        onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }

    private fun content(
        groups: List<ServerGroup>,
        inFlightCount: Int = 0,
        clearConfirm: ClearConfirm = ClearConfirm.Hidden,
    ): SyncCenterUiState.Content = SyncCenterUiState.Content(
        groups = groups,
        inFlightCount = inFlightCount,
        isOnline = true,
        clearConfirm = clearConfirm,
    )

    private fun group(
        serverId: String = "server-1",
        serverName: String = "客厅服务器",
        blocked: Boolean = false,
        rows: List<RowUi>,
    ): ServerGroup = ServerGroup(
        serverId = serverId,
        serverName = serverName,
        blocked = blocked,
        rows = rows,
    )

    private fun row(
        id: Long,
        serverId: String = "server-1",
        state: PendingOperationState = PendingOperationState.Pending,
        title: String = "标题 $id",
        summary: RowSummary? = null,
        lastErrorKind: SyncErrorKind? = null,
    ): RowUi = RowUi(
        id = id,
        kind = PendingOperationKind.SetFavorite,
        state = state,
        summary = summary ?: RowSummary.Known(
            title = title,
            type = MediaType.Movie.name,
            seriesTitle = null,
            seasonNumber = null,
            episodeNumber = null,
        ),
        lastErrorKind = lastErrorKind,
        attemptCount = 0,
        backoffUntilEpochMs = null,
    )
}
