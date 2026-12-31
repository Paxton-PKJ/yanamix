package me.paxton.yanamix.data.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.data.media.readStoredSession
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.server.ServerRecordStore
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.SyncErrorKind
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

internal class AuthBlockCoordinator(
    private val store: PendingOperationStore,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val clock: () -> Long,
    private val onBlockedLogged: (PendingOperationRecord, String, String, String?) -> Unit,
    private val onRevokeStopConfirmations: (String, ServerAuthIdentity, DomainError) -> Unit,
    private val onFailStopWaitersForServer: (String, DomainError) -> Unit,
    private val activeAuthIdentity: (String) -> ServerAuthIdentity?,
) {
    /**
     * 阻塞状态的唯一临界区：会话代际判定 + 阻塞键写入（[block]）与代际推进 + 清除（[onSessionUpdated]、
     * [discardServer]）必须互斥，否则「判定代际未变 → 对方推进并清除 → 写入旧阻塞」的交错会让旧会话的
     * 迟到 401 重新阻塞新会话。锁内同时提交 SQL 标记，避免登录清除后排空循环又补写旧标记。
     * 只做内存与本地存储操作，按 blockStateMutex → store.writeMutex 获取，store 不反向取锁。
     */
    private val blockStateMutex = Mutex()
    private val _blockedScopes = MutableStateFlow<Set<BlockedScope>>(emptySet())
    private val _blockedServers = MutableStateFlow<Set<String>>(emptySet())
    private val sessionGenerations = MutableStateFlow<Map<String, Long>>(emptyMap())
    private var blockedServersRestored = false

    internal val blockedScopes: StateFlow<Set<BlockedScope>> = _blockedScopes.asStateFlow()

    /**
     * Servers whose **current** login (or missing login) is blocked by authentication, i.e. a blocked
     * scope whose user is the server's stored session user, or any blocked scope while no session is
     * stored. Residual rows of another user stay blocked in their own scope without blocking the
     * currently logged-in user's actions, badge, or sync-center group.
     */
    internal val blockedServers: StateFlow<Set<String>> = _blockedServers.asStateFlow()

    internal fun isBlocked(serverId: ServerId): Boolean = serverId.value in _blockedServers.value

    internal fun isScopeBlocked(serverId: String, userId: String): Boolean =
        BlockedScope(serverId, userId) in _blockedScopes.value

    internal fun hasBlockedScopes(): Boolean = _blockedScopes.value.isNotEmpty()

    internal fun currentSessionGeneration(serverId: String): Long =
        sessionGenerations.value[serverId] ?: 0L

    internal suspend fun ensureBlockedServersRestored() {
        if (!blockedServersRestored) {
            restoreBlockedServers()
        }
    }

    /**
     * Called only after login/session restoration has durably committed token and server records.
     * Returns true if the drain loop should be woken.
     */
    internal suspend fun onSessionUpdated(serverId: ServerId): Boolean {
        var retried = false
        var shouldWake = false
        while (true) {
            val observedGeneration = sessionGenerations.value[serverId.value] ?: 0L
            val activeUserId = readStoredSession(serverId, settingsStore, tokenStore)?.user?.id?.value
            val identity = activeUserId?.let { ServerAuthIdentity.Authenticated(it) }
                ?: ServerAuthIdentity.LoggedOut
            val committed = blockStateMutex.withLock {
                val currentGeneration = sessionGenerations.value[serverId.value] ?: 0L
                if (currentGeneration != observedGeneration) {
                    false
                } else if (retried && activeAuthIdentity(serverId.value) == identity) {
                    // A newer auth transition already published this exact current storage identity;
                    // do not spuriously advance generation or overwrite/revoke the newer account.
                    shouldWake = false
                    true
                } else {
                    // Advance inside the block critical section so an old-session 401 already in flight cannot
                    // re-block a newly authenticated server after this callback returns. Every user scope of the
                    // server is cleared: another user's residual rows re-block only their own scope on next drain.
                    advanceSessionGeneration(serverId.value)
                    // Revoke old-account stop confirmation waiters & awaited intents BEFORE acquiring
                    // store.writeMutex in clearBlockedByServer so an in-flight completeStop commit sees
                    // the auth switch immediately and never publishes a stale Confirmed outcome.
                    onRevokeStopConfirmations(
                        serverId.value,
                        identity,
                        DomainError.Unauthorized(
                            if (activeUserId == null) {
                                "Server session was cleared; old stop cannot confirm auto-next."
                            } else {
                                "Server session switched to a different account; old account stop cannot confirm auto-next."
                            },
                        ),
                    )
                    if (activeUserId != null) {
                        store.clearBlockedByServer(serverId.value)
                        _blockedScopes.update { scopes -> scopes.filterNot { it.serverId == serverId.value }.toSet() }
                        _blockedServers.update { it - serverId.value }
                        shouldWake = true
                    } else {
                        shouldWake = false
                    }
                    true
                }
            }
            if (committed) break
            retried = true
        }
        return shouldWake
    }

    /**
     * Called after ordinary logout has durably cleared local credentials for [serverId].
     * Preserves queued rows in SQLite (unlike [discardServer]), advances session generation,
     * marks the server as logged out, and immediately revokes active stop confirmation waiters
     * and awaited intents so late HTTP responses cannot confirm auto-next or emit reconciliation.
     */
    internal suspend fun onSessionCleared(serverId: ServerId) {
        var retried = false
        while (true) {
            val observedGeneration = sessionGenerations.value[serverId.value] ?: 0L
            val activeUserId = readStoredSession(serverId, settingsStore, tokenStore)?.user?.id?.value
            val identity = activeUserId?.let { ServerAuthIdentity.Authenticated(it) }
                ?: ServerAuthIdentity.LoggedOut
            val committed = blockStateMutex.withLock {
                val currentGeneration = sessionGenerations.value[serverId.value] ?: 0L
                if (currentGeneration != observedGeneration) {
                    false
                } else if (retried && activeAuthIdentity(serverId.value) == identity) {
                    true
                } else {
                    advanceSessionGeneration(serverId.value)
                    onRevokeStopConfirmations(
                        serverId.value,
                        identity,
                        DomainError.Unauthorized(
                            if (activeUserId == null) {
                                "Server session was logged out; old stop cannot confirm auto-next."
                            } else {
                                "Server session switched to a different account; old account stop cannot confirm auto-next."
                            },
                        ),
                    )
                    true
                }
            }
            if (committed) break
            retried = true
        }
    }

    /**
     * 删除服务器的唯一队列入口：丢弃该服务器所有用户的待同步行，并清除内存阻塞键与对外阻塞集。
     * 先推进会话代际：删除前已发出、删除后才返回的 401 或缺会话判定都会走「代际已变」分支，
     * 只对已不存在的行做无效 Retry，不能把已删除的服务器重新加入阻塞集。
     */
    internal suspend fun discardServer(serverId: ServerId) {
        blockStateMutex.withLock {
            advanceSessionGeneration(serverId.value)
            store.deleteByServer(serverId.value)
            _blockedScopes.update { scopes -> scopes.filterNot { it.serverId == serverId.value }.toSet() }
            _blockedServers.update { it - serverId.value }
        }
        onFailStopWaitersForServer(
            serverId.value,
            DomainError.ExternalFailure("Server ${serverId.value} was discarded."),
        )
    }

    internal suspend fun checkAndPersistExistingBlock(
        operation: PendingOperationRecord,
        deletionEpoch: Long,
    ): PendingOperationDisposition.Blocked? = blockStateMutex.withLock {
        if (!store.isDeletionEpochCurrent(operation.serverId, deletionEpoch)) {
            return@withLock null
        }
        if (!isScopeBlocked(operation.serverId, operation.userId)) return@withLock null
        persistBlock(
            operation,
            "Server authentication is blocked until its session is updated.",
            operation.responseReceivedAtEpochMs,
        )
    }

    /**
     * 阻塞本操作所属的 (serverId, userId)。[storedSessionUserId] 是本次判定读到的会话用户（缺会话为 null）：
     * 缺会话或用户相同即「当前登录受阻」，计入对外 [blockedServers]；用户不符说明受阻的是旧用户残留，
     * 只阻塞它自己的键，不让当前登录用户的操作、角标与同步中心分组受影响。
     */
    internal suspend fun block(
        operation: PendingOperationRecord,
        detail: String,
        storedSessionUserId: String?,
        expectedSessionGeneration: Long,
        responseReceivedAtEpochMs: Long? = clock(),
        status: String = LogContext.PENDING_OPERATION_STATUS_BLOCKED,
    ): PendingOperationDisposition {
        val blocked = blockStateMutex.withLock {
            if ((sessionGenerations.value[operation.serverId] ?: 0L) != expectedSessionGeneration) {
                return@withLock null
            }
            val disposition = persistBlock(operation, detail, responseReceivedAtEpochMs)
            _blockedScopes.update { it + BlockedScope(operation.serverId, operation.userId) }
            if (storedSessionUserId == null || storedSessionUserId == operation.userId) {
                _blockedServers.update { it + operation.serverId }
            }
            disposition
        }
        if (blocked == null) {
            // A successful session update (or server deletion) won the race with this old judgement. The
            // queue store commits the Pending transition before continuing this bucket, so the next pass
            // reads the new stored credentials without relying on a wakeup that could arrive too early.
            return PendingOperationDisposition.Retry(
                nextAttemptAtEpochMs = clock(),
                errorKind = SyncErrorKind.SupersededAuthenticationFailure.wireName,
                errorDetail = detail,
                responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                continueImmediately = true,
            )
        }
        if (storedSessionUserId != null) {
            tokenStore.invalidate(RealServerRepository.tokenKey(ServerId(operation.serverId)))
        }
        onBlockedLogged(operation, status, SYNC_BLOCKED_ERROR_KIND, detail)
        return blocked
    }

    /**
     * 按当前队列与持久会话重算阻塞键与对外 [blockedServers]：取消或清空队列后不再有 Pending 行的阻塞键
     * 会被即时剪除；登出、换用户登录或重启恢复后，阻塞键是否属于「当前登录」也可能已变。
     */
    internal suspend fun refreshBlockedServers() {
        val snapshot = _blockedScopes.value
        if (snapshot.isEmpty() && _blockedServers.value.isEmpty()) return
        val snapshotByServer = snapshot.groupBy { it.serverId }.mapValues { (_, scopes) -> scopes.toSet() }
        val sessionUsers = snapshotByServer.keys.associateWith { serverId ->
            readStoredSession(ServerId(serverId), settingsStore, tokenStore)?.user?.id?.value
        }
        blockStateMutex.withLock {
            // 锁外读会话期间，其它协程可能已为某服务器写入新阻塞键（block 已按它读到的会话正确投影）
            // 或清除了它（onSessionUpdated / discardServer）。先记录剪枝前的锁内快照以区分并发修改，
            // 再按当前 Pending 行剪除已清空的阻塞键（保持 blockStateMutex → store.writeMutex 锁序）。
            val prePruneByServer = _blockedScopes.value.groupBy { it.serverId }.mapValues { (_, scopes) -> scopes.toSet() }
            val remainingScopes = if (_blockedScopes.value.isEmpty()) {
                emptySet()
            } else {
                val activePendingScopes = store.pendingOperations()
                    .mapTo(mutableSetOf()) { BlockedScope(it.serverId, it.userId) }
                _blockedScopes.value.filterTo(mutableSetOf()) { it in activePendingScopes }
            }
            _blockedScopes.value = remainingScopes
            val currentByServer = remainingScopes.groupBy { it.serverId }.mapValues { (_, scopes) -> scopes.toSet() }
            _blockedServers.value = currentByServer.keys.filterTo(mutableSetOf()) { serverId ->
                val scopes = currentByServer.getValue(serverId)
                if (prePruneByServer[serverId] != snapshotByServer[serverId] || RealServerRepository.isServerCleanupActive(serverId)) {
                    serverId in _blockedServers.value
                } else {
                    val sessionUser = sessionUsers[serverId]
                    sessionUser == null || scopes.any { it.userId == sessionUser }
                }
            }
        }
    }

    internal suspend fun restoreBlockedServers() {
        // Capture per-server session generation and store deletion epoch BEFORE reading persisted
        // cleanup markers and server records so any concurrent login/delete/discard is detected.
        val generationSnapshot = sessionGenerations.value
        val deletionEpochSnapshot = store.deletionEpochsSnapshot()
        val pendingCleanups = RealServerRepository.readPendingDeletedServerCleanupTokens(settingsStore)
        val candidates = if (pendingCleanups.isEmpty()) {
            emptyList()
        } else {
            val existingServerIds = ServerRecordStore(settingsStore).read().mapTo(mutableSetOf()) { it.id }
            pendingCleanups.entries.mapNotNull { (serverId, cleanupToken) ->
                if (serverId in existingServerIds) {
                    null
                } else {
                    OrphanCleanupCandidate(
                        serverId = serverId,
                        cleanupToken = cleanupToken,
                        expectedSessionGeneration = generationSnapshot[serverId] ?: 0L,
                        expectedDeletionEpoch = deletionEpochSnapshot[serverId] ?: 0L,
                    )
                }
            }
        }
        // 从读取到发布必须与登录、删除互斥，避免把已清除的持久快照重新放回内存，
        // 并在实际删除点核对同一次清理的所有权与代际，避免误删重新登录后的新行或可回滚中间态。
        blockStateMutex.withLock {
            if (blockedServersRestored) return
            var deferredActiveCleanup = false
            if (candidates.isNotEmpty()) {
                val eligible = mutableListOf<OrphanCleanupCandidate>()
                candidates.forEach { candidate ->
                    val currentGeneration = sessionGenerations.value[candidate.serverId] ?: 0L
                    val currentDeletionEpoch = store.currentDeletionEpoch(candidate.serverId)
                    if (currentGeneration != candidate.expectedSessionGeneration ||
                        currentDeletionEpoch != candidate.expectedDeletionEpoch
                    ) {
                        return@forEach
                    }
                    if (RealServerRepository.isCleanupTokenActive(candidate.cleanupToken)) {
                        deferredActiveCleanup = true
                        return@forEach
                    }
                    eligible += candidate
                }
                if (eligible.isNotEmpty()) {
                    val currentCleanups = RealServerRepository.readPendingDeletedServerCleanupTokens(settingsStore)
                    val currentServerIds = ServerRecordStore(settingsStore).read().mapTo(mutableSetOf()) { it.id }
                    val cleanedServerIds = mutableSetOf<String>()
                    eligible.forEach { candidate ->
                        if (RealServerRepository.isCleanupTokenActive(candidate.cleanupToken)) {
                            deferredActiveCleanup = true
                            return@forEach
                        }
                        if (currentCleanups[candidate.serverId] != candidate.cleanupToken ||
                            candidate.serverId in currentServerIds
                        ) {
                            return@forEach
                        }
                        val deleted = store.deleteByServerIfEpochMatches(
                            serverId = candidate.serverId,
                            expectedDeletionEpoch = candidate.expectedDeletionEpoch,
                        )
                        if (deleted) {
                            advanceSessionGeneration(candidate.serverId)
                            cleanedServerIds += candidate.serverId
                        }
                    }
                    if (cleanedServerIds.isNotEmpty()) {
                        _blockedScopes.update { scopes -> scopes.filterNot { it.serverId in cleanedServerIds }.toSet() }
                        _blockedServers.update { it - cleanedServerIds }
                        cleanedServerIds.forEach { serverId ->
                            onFailStopWaitersForServer(
                                serverId,
                                DomainError.ExternalFailure("Server $serverId was discarded."),
                            )
                        }
                    }
                }
            }
            val persisted = store.pendingOperations()
                .asSequence()
                .filter { it.lastErrorKind == SYNC_BLOCKED_ERROR_KIND }
                .map { BlockedScope(it.serverId, it.userId) }
                .toSet()
            if (persisted.isNotEmpty()) {
                _blockedScopes.update { it + persisted }
                // 持久行不记录受阻时是否为当前登录用户，首次排空时再按实际会话收窄。
                _blockedServers.update { it + persisted.map { scope -> scope.serverId } }
            }
            if (!deferredActiveCleanup) {
                blockedServersRestored = true
            }
        }
    }

    private fun advanceSessionGeneration(serverId: String) {
        sessionGenerations.update { generations ->
            generations + (serverId to ((generations[serverId] ?: 0L) + 1L))
        }
    }

    /** 调用方持有 blockStateMutex。写入失败时由 drainBucket 保留 InFlight 并报告提交失败。 */
    private suspend fun persistBlock(
        operation: PendingOperationRecord,
        detail: String,
        responseReceivedAtEpochMs: Long?,
    ): PendingOperationDisposition.Blocked {
        store.markBlocked(operation.id, SYNC_BLOCKED_ERROR_KIND, detail, responseReceivedAtEpochMs)
        return PendingOperationDisposition.Blocked(
            errorKind = SYNC_BLOCKED_ERROR_KIND,
            errorDetail = detail,
            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
            alreadyCommitted = true,
        )
    }

    private data class OrphanCleanupCandidate(
        val serverId: String,
        val cleanupToken: String,
        val expectedSessionGeneration: Long,
        val expectedDeletionEpoch: Long,
    )
}
