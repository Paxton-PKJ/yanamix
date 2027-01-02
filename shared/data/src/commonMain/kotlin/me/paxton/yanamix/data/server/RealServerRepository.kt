package me.paxton.yanamix.data.server

import me.paxton.yanamix.data.mapStorageErrors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import me.paxton.yanamix.data.serialization.DataJson
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.DatasourceServerNameRequest
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.ServerStorageRollbackFailure
import me.paxton.yanamix.domain.error.ServerStorageRollbackTarget
import me.paxton.yanamix.domain.icon.IconPackId
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.AuthSessionRef
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.domain.server.UserProfile
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class RealServerRepository(
    private val datasource: MediaDatasource,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val invalidateServerCache: suspend (ServerId) -> Unit,
    private val invalidateInFlightCache: suspend (ServerId) -> Unit = {},
    private val discardPendingOperations: suspend (ServerId) -> Unit = {},
    private val cpuDispatcher: CoroutineDispatcher,
    private val onSessionCleared: suspend (ServerId) -> Unit = {},
    private val authSessionLifecycle: AuthSessionLifecycle = AuthSessionLifecycle(),
    private val onSessionUpdated: suspend (ServerId) -> Unit = {},
    private val onSessionIdentityChanged: suspend (ServerId) -> Unit = {},
    private val logger: AppLogger? = null,
    private val clearTrackSelections: suspend (ServerId) -> Unit = {},
) : ServerRepository {
    // Keep the original function-last signature for positional and trailing-lambda callers.
    constructor(
        datasource: MediaDatasource,
        settingsStore: SettingsStore,
        tokenStore: TokenStore,
        invalidateServerCache: suspend (ServerId) -> Unit,
        invalidateInFlightCache: suspend (ServerId) -> Unit = {},
        discardPendingOperations: suspend (ServerId) -> Unit = {},
        onSessionUpdated: suspend (ServerId) -> Unit = {},
    ) : this(
        datasource = datasource,
        settingsStore = settingsStore,
        tokenStore = tokenStore,
        invalidateServerCache = invalidateServerCache,
        invalidateInFlightCache = invalidateInFlightCache,
        discardPendingOperations = discardPendingOperations,
        cpuDispatcher = Dispatchers.Default,
        onSessionCleared = {},
        authSessionLifecycle = AuthSessionLifecycle(),
        onSessionUpdated = onSessionUpdated,
        onSessionIdentityChanged = {},
        logger = null,
        clearTrackSelections = {},
    )

    private val recordStore = ServerRecordStore(settingsStore, cpuDispatcher)
    private val consistencyGuard = serverSessionConsistencyGuardFor(settingsStore)
    // 与同一 SettingsStore 上的其他 RealServerRepository 实例共用本地存储锁，防止跨实例交错发布半套状态；
    // 所有网络请求（authenticate / resolveServerInfo / restoreSession / logout / testConnection）均保持在锁外。
    private val sidebarStorageMutex = consistencyGuard.storageMutex

    override suspend fun servers(): DomainResult<List<ServerProfile>> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val records = readRecords()
            val pinnedIds = readSidebarPinnedIds(records).toSet()
            DomainResult.Success(records.map { it.toProfile(pinnedToSidebar = it.id in pinnedIds) })
        }
    }

    override suspend fun server(id: ServerId): DomainResult<ServerProfile> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val records = readRecords()
            val record = records.find { it.id == id.value }
                ?: return@withLock DomainResult.Failure(DomainError.NotFound("Server not found: ${id.value}"))
            val pinnedIds = readSidebarPinnedIds(records)
            DomainResult.Success(record.toProfile(pinnedToSidebar = id.value in pinnedIds))
        }
    }

    override suspend fun activeServer(): DomainResult<ServerProfile?> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val records = readRecords()
            val pinnedIds = readSidebarPinnedIds(records).toSet()
            val lastActiveServerId = settingsStore.readString(lastActiveServerKey)
            val record = if (lastActiveServerId == null) {
                // 兼容旧安装尚无 active key 的行为：首次读取沿用服务器管理顺序第一项。
                records.firstOrNull()
            } else {
                // 空字符串是“用户删除了当前服务器”的显式无当前值，不得回退选择其他服务器。
                records.find { it.id == lastActiveServerId }
            }
            DomainResult.Success(record?.toProfile(pinnedToSidebar = record.id in pinnedIds))
        }
    }

    override suspend fun sidebarServers(): DomainResult<List<ServerProfile>> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val records = readRecords()
            val recordsById = records.associateBy { it.id }
            val pinnedIds = readSidebarPinnedIds(records)
            DomainResult.Success(
                pinnedIds.mapNotNull { id -> recordsById[id]?.toProfile(pinnedToSidebar = true) },
            )
        }
    }

    override suspend fun updateServerPinnedToSidebar(
        serverId: ServerId,
        pinned: Boolean,
    ): DomainResult<Unit> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val records = readRecords()
            val record = records.firstOrNull { it.id == serverId.value }
                ?: return@withLock DomainResult.Failure(
                    DomainError.NotFound("Server not found: ${serverId.value}"),
                )
            val previous = readSidebarPinnedIds(records)
            val updated = if (pinned) {
                if (serverId.value in previous) previous else previous + serverId.value
            } else {
                previous.filterNot { it == serverId.value }
            }
            if (updated != previous) {
                writeSidebarPinnedIds(updated)
                logServerEvent(
                    operation = "server_pinned_updated",
                    message = "Server sidebar pin updated: pinned=$pinned",
                    serverId = serverId,
                    serverUrl = record.baseUrl,
                    extras = mapOf(
                        LogContext.EXTRA_SETTING_KEY to "pinned_to_sidebar",
                        LogContext.EXTRA_SETTING_VALUE to pinned.toString(),
                    ),
                )
            }
            DomainResult.Success(Unit)
        }
    }

    override suspend fun reorderSidebarServers(serverIds: List<ServerId>): DomainResult<Unit> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val records = readRecords()
            val previous = readSidebarPinnedIds(records)
            val orderedIds = serverIds.map { it.value }
            if (orderedIds.size != previous.size || orderedIds.toSet() != previous.toSet()) {
                return@withLock DomainResult.Failure(
                    DomainError.Validation("Sidebar order does not match pinned servers."),
                )
            }
            writeSidebarPinnedIds(orderedIds)
            if (orderedIds != previous) {
                logServerEvent(
                    operation = "sidebar_servers_reordered",
                    message = "Sidebar servers reordered: count=${orderedIds.size}",
                    extras = mapOf("count" to orderedIds.size.toString()),
                )
            }
            DomainResult.Success(Unit)
        }
    }

    override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val record = readRecords().find { it.id == serverId.value }
                ?: return@withLock DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
            // 激活只更新当前服务器；钉选成员与手动顺序保持不变。
            settingsStore.writeString(lastActiveServerKey, serverId.value)
            logServerEvent(
                operation = "server_activated",
                message = "Active server switched",
                serverId = serverId,
                serverUrl = record.baseUrl,
            )
            DomainResult.Success(Unit)
        }
    }

    override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> = withStorageErrorMapping {
        val stored = readConsistentSessionSnapshot(serverId)
            ?: return@withStorageErrorMapping DomainResult.Failure(
                DomainError.NotFound("Server not found: ${serverId.value}"),
            )
        val (record, token) = stored
        val session = record.session ?: return@withStorageErrorMapping DomainResult.Success(null)
        token ?: return@withStorageErrorMapping DomainResult.Success(null)
        val restored = datasource.restoreSession(session.toDatasourceSession(serverId, record.baseUrl, token))
        when (restored) {
            is DatasourceResult.Success -> {
                val user = restored.value.user
                var persisted = false
                var sessionIdentityChanged = false
                val result = sidebarStorageMutex.withLock {
                    val currentRecords = readRecords()
                    val currentRecord = currentRecords.find { it.id == serverId.value }
                        ?: return@withLock DomainResult.Failure(
                            DomainError.NotFound("Server not found: ${serverId.value}"),
                        )
                    val currentSession = currentRecord.session
                        ?: return@withLock DomainResult.Success(null)
                    if (consistencyGuard.isSessionUnconfirmed(serverId)) {
                        return@withLock DomainResult.Success(null)
                    }
                    val pinnedIds = readSidebarPinnedIds(currentRecords)
                    // 网络等待期间可能已有另一次登录（同一把锁）写入了新的 token 与 session。恢复结果只属于
                    // 最初读到的那一份凭据：快照不一致就放弃写回，也不再触发会话钩子——新的登录已自行持久化并
                    // 通知过；返回当前记录表达的登录身份（与 logout 的快照比对同一做法）。
                    val currentToken = tokenStore.read(tokenKey(serverId))
                    if (currentSession != session || currentToken != token) {
                        return@withLock DomainResult.Success(
                            currentRecord.toAuthenticatedUser(
                                pinnedToSidebar = serverId.value in pinnedIds,
                                token = currentToken,
                            ),
                        )
                    }
                    val nextRecord = currentRecord.copy(
                        serverVersion = restored.value.serverInfo?.version
                            ?.trim()
                            ?.takeIf { it.isNotBlank() }
                            ?: currentRecord.serverVersion,
                        session = currentSession.copy(
                            sessionId = restored.value.sessionId,
                            userId = user.id.value,
                            userName = user.displayName,
                        ),
                    )
                    sessionIdentityChanged = currentSession.userId != user.id.value ||
                        currentSession.sessionIdExcluding(token) != restored.value.sessionId
                    consistencyGuard.withMutation {
                        writeRecords(currentRecords.map { item ->
                            if (item.id == serverId.value) nextRecord else item
                        })
                        if (nextRecord.session != currentSession) {
                            authSessionLifecycle.advance(serverId)
                        }
                    }
                    persisted = true
                    DomainResult.Success(
                        nextRecord.toAuthenticatedUser(pinnedToSidebar = serverId.value in pinnedIds, token = token),
                    )
                }
                if (persisted) {
                    // ── 最小不可取消区（ADR-0051 v1.2 §3.2 手段 2）──
                    // 会话已经持久化，这是不可逆的点；钩子负责「解除队列阻塞（数据库 + 内存 + 唤醒）」
                    // 与「启动成员同步」，是恢复本地一致性的必要后续。区间内没有网络请求，也不含登录
                    // 流程；唯一可能的等待是 PendingOperationStore.writeMutex，而它只包住本地语句
                    // （PendingOperationStore.drainBucket 的锁段），故等待不是无限期的。
                    runNonCancellableLocalTransaction {
                        if (sessionIdentityChanged) onSessionIdentityChanged(serverId)
                        onSessionUpdated(serverId)
                    }
                }
                result
            }
            is DatasourceResult.Failure -> when (restored.error) {
                is DatasourceError.InvalidSession,
                is DatasourceError.AuthenticationFailed -> {
                    tokenStore.invalidate(tokenKey(serverId))
                    DomainResult.Success(null)
                }
                else -> DomainResult.Failure(restored.error.toDomainError())
            }
        }
    }

    override suspend fun testConnection(serverUrl: String): DomainResult<Unit> {
        val normalizedUrl = normalizeServerUrl(serverUrl)
            ?: return DomainResult.Failure(DomainError.Validation("Server URL cannot be blank."))
        val result = datasource.testConnection(
            DatasourceConnectionRequest(
                serverId = serverIdFromUrl(normalizedUrl),
                serverUrl = normalizedUrl,
            ),
        )
        return result.toDomainUnit()
    }

    override suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser> = withStorageErrorMapping {
        val normalizedUrl = normalizeServerUrl(request.serverUrl)
            ?: return@withStorageErrorMapping DomainResult.Failure(DomainError.Validation("Server URL cannot be blank."))
        val alternateLines = when (val result = normalizeAlternateLines(request.alternateLines)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return@withStorageErrorMapping result
        }
        val requestedName = request.serverName?.trim()?.takeIf { it.isNotBlank() }
        // 认证请求只把 serverId 用作请求上下文；持久化前在存储锁内按当时的记录重新解析，以并发登录后的结果为准。
        val requestServerId = sidebarStorageMutex.withLock { resolveServerId(readRecords(), normalizedUrl) }
        val auth = datasource.authenticate(
            me.paxton.yanamix.datasource.api.DatasourceAuthRequest(
                serverId = requestServerId,
                serverUrl = normalizedUrl,
                username = request.username,
                password = request.password,
            ),
        )
        when (auth) {
            is DatasourceResult.Success -> {
                val session = auth.value
                val token = session.accessToken
                    ?: return@withStorageErrorMapping DomainResult.Failure(DomainError.Unauthorized("Emby login succeeded without an access token."))
                // 名称与后台版本来自同一次服务器信息解析；即使用户自定义名称，也仍需读取版本。
                val serverInfo = resolveServerInfo(
                    serverUrl = normalizedUrl,
                    token = token,
                    userId = session.user.id,
                )
                val fallbackName = request.username.trim().ifBlank { normalizedUrl }
                val serverName = requestedName ?: serverInfo?.serverName ?: fallbackName
                var serverId = requestServerId
                var wasNewServer = false
                val persisted = sidebarStorageMutex.withLock {
                    val existingRecords = readRecords()
                    serverId = resolveServerId(existingRecords, normalizedUrl)
                    // 在写入本次登录记录之前完成旧数据迁移；这样新安装首次登录的服务器保持“默认不钉选”。
                    val pinnedIds = readSidebarPinnedIds(existingRecords)
                    // previousRecord 必是同一地址的那台：resolveServerId 不会把别的地址的 ID 交给本次登录。
                    val previousRecord = existingRecords.find { it.id == serverId.value }
                    wasNewServer = previousRecord == null
                    val pendingCleanups = readPendingDeletedServerCleanupTokens()
                    val pendingCleanupToken = pendingCleanups[serverId.value]
                    if (previousRecord == null && pendingCleanupToken != null) {
                        val cleanupFailure = withContext(NonCancellable) {
                            withActiveCleanupToken(serverId.value, pendingCleanupToken) {
                                try {
                                    tokenStore.write(tokenKey(serverId), null)
                                    invalidateInFlightCache(serverId)
                                    invalidateServerCache(serverId)
                                    clearTrackSelections(serverId)
                                    discardPendingOperations(serverId)
                                    writePendingDeletedServerCleanups(pendingCleanups - serverId.value)
                                    null
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Throwable) {
                                    storageFailure<AuthenticatedUser>(
                                        "Failed to clean up residual state before re-adding Emby server.",
                                        error,
                                    )
                                }
                            }
                        }
                        if (cleanupFailure != null) {
                            return@withLock cleanupFailure
                        }
                    }
                    val previousCustomIcon = previousRecord?.customIcon
                    val previousCustomTags = previousRecord?.customTags.orEmpty()
                    // 重新登录同一服务器时保留其「参与聚合」标记，避免重认证悄悄重置用户显式选择。
                    val previousParticipatesInAggregation = previousRecord?.participatesInAggregation ?: false
                    val profile = ServerProfile(
                        id = serverId,
                        name = serverName,
                        baseUrl = normalizedUrl,
                        type = ServerType.Emby,
                        serverVersion = serverInfo?.version,
                        alternateLines = alternateLines,
                    )
                    val record = ServerRecordDto(
                        id = profile.id.value,
                        name = serverName,
                        baseUrl = profile.baseUrl,
                        type = profile.type.name,
                        serverVersion = profile.serverVersion,
                        alternateLines = alternateLines.map { it.toRecord() },
                        customIcon = previousCustomIcon,
                        customTags = previousCustomTags,
                        participatesInAggregation = previousParticipatesInAggregation,
                        session = SessionRecordDto(
                            sessionId = session.sessionId,
                            userId = session.user.id.value,
                            userName = session.user.displayName,
                        ),
                    )
                    persistLogin(
                        serverId = serverId,
                        record = record,
                        token = token,
                        pinnedToSidebar = serverId.value in pinnedIds,
                    )
                }
                if (persisted is DomainResult.Success) {
                    // ── 最小不可取消区（同 currentUser）──：登录结果已持久化，钩子是恢复本地一致性的
                    // 必要后续；区间内没有网络请求、也没有整个登录流程。
                    runNonCancellableLocalTransaction {
                        invalidateInFlightCache(serverId)
                        onSessionIdentityChanged(serverId)
                        onSessionUpdated(serverId)
                    }
                    logServerEvent(
                        operation = if (wasNewServer) "server_added" else "server_login",
                        message = if (wasNewServer) "Server added and logged in" else "Server logged in",
                        serverId = serverId,
                        serverUrl = normalizedUrl,
                    )
                } else {
                    currentCoroutineContext().ensureActive()
                }
                persisted
            }
            is DatasourceResult.Failure -> DomainResult.Failure(auth.error.toDomainError())
        }
    }

    /** 解析服务器自报名称与版本；缺失信息返回 null，由调用方决定名称后备值。 */
    private suspend fun resolveServerInfo(
        serverUrl: String,
        token: String,
        userId: UserId,
    ): DatasourceServerInfo? {
        val result = datasource.resolveServerInfo(
            DatasourceServerNameRequest(
                serverUrl = serverUrl,
                accessToken = token,
                userId = userId,
            ),
        )
        return when (result) {
            is DatasourceResult.Success -> result.value?.let { info ->
                DatasourceServerInfo(
                    serverName = info.serverName?.trim()?.takeIf { it.isNotBlank() },
                    version = info.version?.trim()?.takeIf { it.isNotBlank() },
                )
            }
            is DatasourceResult.Failure -> null
        }
    }

    override suspend fun logout(serverId: ServerId): DomainResult<Unit> = withStorageErrorMapping {
        val stored = readConsistentSessionSnapshot(serverId)
            ?: return@withStorageErrorMapping DomainResult.Success(Unit)
        val (record, token) = stored
        val session = record.session
        if (session != null && token != null) {
            // 远端登出尽力而为：服务器离线、不可达或返回错误时仍继续清除本地会话，
            // 保留在锁外执行以维持取消语义与并发快照校验。
            datasource.logout(session.toDatasourceSession(serverId, record.baseUrl, token))
        }

        // logout 保留磁盘缓存，但旧会话发起的在途请求不得在本地登录态清除后继续写入或广播。
        invalidateInFlightCache(serverId)

        var clearedLocalSession = false
        val logoutResult = sidebarStorageMutex.withLock {
            val currentRecords = readRecords()
            val currentRecord = currentRecords.find { it.id == serverId.value }
                ?: return@withLock DomainResult.Success(Unit)
            val storageTokenKey = tokenKey(serverId)
            val currentToken = if (consistencyGuard.isSessionUnconfirmed(serverId)) {
                null
            } else {
                tokenStore.read(storageTokenKey)
            }
            // 网络等待期间服务器可能已被删除或重新登录；只清除最初请求对应的同一会话，
            // 不得用旧快照复活已删除记录或覆盖更新后的认证信息。
            if (currentRecord.session != session || currentToken != token) {
                return@withLock DomainResult.Success(Unit)
            }
            // ── 最小不可取消区（同 deleteServer）──
            // token 与服务器记录中的 session 共同表示同一份本地登录状态；清空 token 后若被取消，
            // 必须让记录写回（或失败时的完整回滚）在 NonCancellable 中跑完，随后再在锁外完成
            // 会话失效通知并向调用方传播取消。
            runNonCancellableLocalTransaction(ensureActiveAfter = false) {
                consistencyGuard.withMutation {
                    var tokenWriteAttempted = false
                    var recordsWriteAttempted = false
                    try {
                        tokenWriteAttempted = true
                        tokenStore.write(storageTokenKey, null)
                        authSessionLifecycle.advance(serverId)
                        recordsWriteAttempted = true
                        writeRecords(currentRecords.map { item ->
                            if (item.id == serverId.value) currentRecord.copy(session = null) else item
                        })
                        authSessionLifecycle.advance(serverId)
                    } catch (error: Throwable) {
                        // token 与服务器记录中的 session 共同表示同一份本地登录状态；任一步写入失败（含存储层
                        // 主动抛出 CancellationException）都必须先完成完整回滚，否则会留下“记录仍显示已登录
                        // 但凭据已丢失”的半提交状态；若无法确认一致性则隔离该服务器会话。若主异常或回滚过程中
                        // 出现 CancellationException，则在所有回滚步骤执行完毕后重抛取消，避免取消被伪装成存储失败。
                        val rollback = rollbackLogoutStorage(
                            storageTokenKey = storageTokenKey,
                            previousToken = currentToken,
                            previousRecords = currentRecords,
                            tokenWriteAttempted = tokenWriteAttempted,
                            recordsWriteAttempted = recordsWriteAttempted,
                        )
                        if (rollback.sessionConsistencyUnconfirmed) {
                            consistencyGuard.markSessionUnconfirmed(serverId)
                        }
                        return@withMutation handleMutationFailure(
                            message = "Failed to clear local Emby session.",
                            primaryError = error,
                            rollback = rollback,
                            code = DomainErrorCode.ServerLogoutLocalClearFailed(
                                primaryErrorType = error.toSanitizedErrorType(),
                                rollbackFailures = rollback.structuredFailures,
                            ),
                        )
                    }
                    consistencyGuard.markSessionConfirmed(serverId)
                    clearedLocalSession = session != null || currentToken != null
                    DomainResult.Success(Unit)
                }
            }
        }
        if (clearedLocalSession) {
            // ── 最小不可取消区（同 login / currentUser）──：登出已在本地提交，及时撤销同步器中的
            // 活跃登录身份与旧停止确认等待资格，并通知缓存层会话身份变更，但不删除待同步队列、也不持锁等网络。
            runNonCancellableLocalTransaction {
                onSessionCleared(serverId)
                onSessionIdentityChanged(serverId)
            }
            logServerEvent(
                operation = "server_logout",
                message = "Server logged out",
                serverId = serverId,
                serverUrl = record.baseUrl,
            )
        } else {
            currentCoroutineContext().ensureActive()
        }
        logoutResult
    }

    override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> = withStorageErrorMapping {
        // 先撤销该服务器所有在途缓存提交权。即使后续本地删除失败，最多只是让调用方重新发起请求，
        // 不会丢失持久数据；反过来若延后，旧请求可能在 SQL 清空之后把已删除服务器的数据写回来。
        invalidateInFlightCache(serverId)
        var remoteLogoutSession: DatasourceAuthSession? = null
        var deletedLocalServer = false
        var deletedServerUrl: String? = null
        val localResult = sidebarStorageMutex.withLock {
            val initialRecords = readRecords()
            val initialPendingCleanups = readPendingDeletedServerCleanupTokens()
            if (initialRecords.none { it.id == serverId.value }) {
                val existingCleanupToken = initialPendingCleanups[serverId.value]
                    ?: return@withLock DomainResult.Success(Unit)
                return@withLock withContext(NonCancellable) {
                    withActiveCleanupToken(serverId.value, existingCleanupToken) {
                        try {
                            tokenStore.write(tokenKey(serverId), null)
                            invalidateInFlightCache(serverId)
                            invalidateServerCache(serverId)
                            clearTrackSelections(serverId)
                            discardPendingOperations(serverId)
                            writePendingDeletedServerCleanups(initialPendingCleanups - serverId.value)
                            DomainResult.Success(Unit)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            storageFailure("Failed to complete pending cleanup for deleted Emby server.", error)
                        }
                    }
                }
            }
            val previousPinnedIds = readSidebarPinnedIds(initialRecords)
            // 迁移读取可能刚清理旧统计字段；重新读取，避免后续删除用旧快照把字段写回。
            val records = readRecords()
            val record = records.first { it.id == serverId.value }
            deletedServerUrl = record.baseUrl
            val previousActiveServer = settingsStore.readString(lastActiveServerKey)
            // active key 缺失的旧安装以服务器列表首项作为兼容当前值；删除判断必须使用同一解析语义，
            // 否则删除首项后 activeServer() 会错误地自动落到下一台服务器。
            val effectiveActiveServerId = previousActiveServer ?: records.firstOrNull()?.id
            val storageTokenKey = tokenKey(serverId)
            val sessionConfirmedBeforeDelete = !consistencyGuard.isSessionUnconfirmed(serverId)
            // 本地回滚必须保留原始底层 token；对外远端登出只允许使用删除前已确认一致的凭据，
            // 隔离状态下可以完成本地删除，但绝不把未确认的记录/凭据组合交给网络。
            val previousTokenForRollback = tokenStore.read(storageTokenKey)
            val confirmedTokenForRemoteLogout = if (sessionConfirmedBeforeDelete) {
                previousTokenForRollback
            } else {
                null
            }

            // ── 最小不可取消区（ADR-0051 v1.2 §3.2 手段 2）──
            // 依据：pendingCleanupMarker → active → pins → records → token → 失效在途与 SQL 缓存 → 丢弃待同步队列 → 清除标记。
            // 1. 先落盘带唯一所有权令牌的待清理标记并登记为活跃清理，确保：
            //    - 删除仍在可回滚中间态时，启动恢复不会将其误判为孤儿并提前删队；
            //    - 跨存储故障（回滚失败或进程中断）后，重试、重启或同地址重新添加仍能识别并完成队列清理；
            // 2. 先移除服务器记录与 token，再失效在途/SQL 缓存并丢弃待同步队列（都在同一 try/catch 回滚边界内）：
            //    既保证移除后不再有并发写入通过 readSession(serverId) 校验，又避免「先丢队列、后删记录失败」造成待同步意图丢失；
            // 3. 若任一步失败（含存储实现主动抛出 CancellationException）：通过 RollbackRecorder 执行全部剩余回滚步骤，
            //    不因某步回滚抛出取消而跳过后续恢复；仅当 records 未被改写或已成功恢复时才撤回待清理标记，
            //    并在保留主异常与补偿诊断后传播取消或返回存储失败；
            // 4. 一旦 discardPendingOperations 成功，队列已不可逆丢弃：后续清除标记失败或取消不再回滚服务器记录，
            //    避免恢复出假完整的会话，而是保留标记让重试/重加幂等收尾。
            runNonCancellableLocalTransaction(ensureActiveAfter = false) {
                val session = record.session
                val cleanupToken = initialPendingCleanups[serverId.value] ?: nextCleanupToken()

                withActiveCleanupToken(serverId.value, cleanupToken) {
                    val remaining = records.filterNot { it.id == serverId.value }
                    val remainingPinnedIds = previousPinnedIds.filterNot { it == serverId.value }
                    var cleanupMarkerWriteAttempted = false
                    var activeWriteAttempted = false
                    var pinsWriteAttempted = false
                    var recordsWriteAttempted = false
                    var tokenWriteAttempted = false
                    suspend fun rollbackAndFail(error: Throwable): DomainResult<Unit> {
                        val rollback = rollbackDeletedServerStorage(
                            storageTokenKey = storageTokenKey,
                            previousToken = previousTokenForRollback,
                            previousRecords = records,
                            previousPinnedIds = previousPinnedIds,
                            previousActiveServer = previousActiveServer,
                            previousPendingCleanups = initialPendingCleanups,
                            tokenWriteAttempted = tokenWriteAttempted,
                            recordsWriteAttempted = recordsWriteAttempted,
                            pinsWriteAttempted = pinsWriteAttempted,
                            activeWriteAttempted = activeWriteAttempted,
                            cleanupMarkerWriteAttempted = cleanupMarkerWriteAttempted,
                        )
                        if (!sessionConfirmedBeforeDelete || rollback.sessionConsistencyUnconfirmed) {
                            consistencyGuard.markSessionUnconfirmed(serverId)
                        }
                        return handleMutationFailure(
                            message = "Failed to delete Emby server.",
                            primaryError = error,
                            rollback = rollback,
                            code = DomainErrorCode.ServerDeleteLocalFailed(
                                primaryErrorType = error.toSanitizedErrorType(),
                                rollbackFailures = rollback.structuredFailures,
                            ),
                        )
                    }
                    // 阶段 1：仅在多存储提交（pendingCleanupMarker/active/pins/records/token）期间持有 consistencyGuard.withMutation，
                    // 确保并发会话读取看不到「记录已删、token 未删」的撕裂态；若阶段 1 失败则在退出 withMutation 前完成回滚。
                    val storageMutationFailure = consistencyGuard.withMutation {
                        try {
                            if (initialPendingCleanups[serverId.value] != cleanupToken) {
                                cleanupMarkerWriteAttempted = true
                                writePendingDeletedServerCleanups(initialPendingCleanups + (serverId.value to cleanupToken))
                            }
                            // 先清 active，确保记录一旦删除便不会短暂指向不存在的当前服务器；失败时恢复整组本地状态。
                            if (effectiveActiveServerId == serverId.value) {
                                activeWriteAttempted = true
                                settingsStore.writeString(lastActiveServerKey, NoActiveServerValue)
                            }
                            pinsWriteAttempted = true
                            writeSidebarPinnedIds(remainingPinnedIds)
                            recordsWriteAttempted = true
                            writeRecords(remaining)
                            authSessionLifecycle.advance(serverId)
                            tokenWriteAttempted = true
                            tokenStore.write(storageTokenKey, null)
                            authSessionLifecycle.advance(serverId)
                            null
                        } catch (error: Throwable) {
                            rollbackAndFail(error)
                        }
                    }
                    if (storageMutationFailure != null) {
                        return@withActiveCleanupToken storageMutationFailure
                    }
                    // 阶段 2：记录与 token 均已一致移除，释放 consistencyGuard 读屏障避免阻塞其他服务器的并发同步/读取；
                    // 此时仍持有 withActiveCleanupToken 保护本服务器队列。若清理失败，再进入 consistencyGuard.withMutation 原子回滚。
                    val cleanupFailure = try {
                        // 记录与 token 已移除：readSession(serverId) 此后恒返回 null。再次撤销在途提交权并清空
                        // 该服务器所有 SQL 缓存表，彻底关闭「先清缓存、后删记录」窗口期的孤儿行复活。
                        invalidateInFlightCache(serverId)
                        invalidateServerCache(serverId)
                        clearTrackSelections(serverId)
                        // 删除服务器明确丢弃该服务器所有用户的待同步意图；登出路径不调用此回调，因此保留队列。
                        // 放在同一回滚边界内：若队列清理失败（含直接抛出取消），先完成补偿回滚再传播。
                        discardPendingOperations(serverId)
                        consistencyGuard.markSessionConfirmed(serverId)
                        null
                    } catch (error: Throwable) {
                        consistencyGuard.withMutation {
                            rollbackAndFail(error)
                        }
                    }
                    if (cleanupFailure != null) {
                        return@withActiveCleanupToken cleanupFailure
                    }
                    deletedLocalServer = true
                    // 队列已确认不可逆丢弃，不再回滚服务器记录（避免恢复出假完整会话）；
                    // 若清除待清理标记失败或被取消，保留标记让重试/重加幂等收尾。
                    try {
                        writePendingDeletedServerCleanups(initialPendingCleanups - serverId.value)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        return@withActiveCleanupToken storageFailure(
                            "Failed to clear pending server cleanup marker.",
                            error,
                        )
                    }
                    remoteLogoutSession = if (session != null && confirmedTokenForRemoteLogout != null) {
                        session.toDatasourceSession(serverId, record.baseUrl, confirmedTokenForRemoteLogout)
                    } else {
                        null
                    }
                    DomainResult.Success(Unit)
                }
            }
        }
        if (deletedLocalServer) {
            runNonCancellableLocalTransaction { onSessionIdentityChanged(serverId) }
            logServerEvent(
                operation = "server_deleted",
                message = "Server deleted",
                serverId = serverId,
                serverUrl = deletedServerUrl,
            )
        } else {
            currentCoroutineContext().ensureActive()
        }
        if (localResult is DomainResult.Failure) return@withStorageErrorMapping localResult

        // 本地事务成功并释放存储锁后再通知服务端退出，避免网络等待阻塞钉选、排序和本地读取；
        // 远端返回失败不撤销已经完成的本地删除。
        remoteLogoutSession?.let { datasource.logout(it) }
        DomainResult.Success(Unit)
    }

    override suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val records = readRecords()
            val orderedIds = serverIds.map { it.value }
            val existingIds = records.map { it.id }
            if (orderedIds.size != existingIds.size || orderedIds.toSet() != existingIds.toSet()) {
                return@withLock DomainResult.Failure(
                    DomainError.Validation("Server order does not match saved servers."),
                )
            }
            val recordsById = records.associateBy { it.id }
            writeRecords(orderedIds.map { id -> recordsById.getValue(id) })
            if (orderedIds != existingIds) {
                logServerEvent(
                    operation = "servers_reordered",
                    message = "Servers reordered: count=${orderedIds.size}",
                    extras = mapOf("count" to orderedIds.size.toString()),
                )
            }
            DomainResult.Success(Unit)
        }
    }

    override suspend fun updateServerCustomIcon(serverId: ServerId, icon: ServerCustomIcon?): DomainResult<Unit> =
        withStorageErrorMapping {
            sidebarStorageMutex.withLock {
                val records = readRecords()
                val record = records.find { it.id == serverId.value }
                    ?: return@withLock DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
                writeRecords(records.map { item ->
                    if (item.id == record.id) item.copy(customIcon = icon?.toRecord()) else item
                })
                logServerEvent(
                    operation = "server_icon_updated",
                    message = "Server custom icon updated",
                    serverId = serverId,
                    serverUrl = record.baseUrl,
                    extras = mapOf(
                        LogContext.EXTRA_SETTING_KEY to "custom_icon",
                        LogContext.EXTRA_SETTING_VALUE to if (icon == null) "default" else "custom",
                    ),
                )
                DomainResult.Success(Unit)
            }
        }

    override suspend fun updateServerCustomTags(
        serverId: ServerId,
        tags: List<String>,
    ): DomainResult<Unit> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val records = readRecords()
            val record = records.find { it.id == serverId.value }
                ?: return@withLock DomainResult.Failure(
                    DomainError.NotFound("Server not found: ${serverId.value}"),
                )
            writeRecords(records.map { item ->
                if (item.id == serverId.value) item.copy(customTags = tags) else item
            })
            logServerEvent(
                operation = "server_tags_updated",
                message = "Server custom tags updated: count=${tags.size}",
                serverId = serverId,
                serverUrl = record.baseUrl,
                extras = mapOf(
                    LogContext.EXTRA_SETTING_KEY to "custom_tags",
                    LogContext.EXTRA_SETTING_VALUE to "count=${tags.size}",
                ),
            )
            DomainResult.Success(Unit)
        }
    }

    // 更新每服务器「参与聚合」标记（ADR-0042）：沿用 updateServerCustomIcon 的读-map-copy-写回范式。
    override suspend fun updateServerParticipatesInAggregation(
        serverId: ServerId,
        participates: Boolean,
    ): DomainResult<Unit> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val records = readRecords()
            val record = records.find { it.id == serverId.value }
                ?: return@withLock DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
            writeRecords(records.map { item ->
                if (item.id == record.id) item.copy(participatesInAggregation = participates) else item
            })
            logServerEvent(
                operation = "server_aggregation_updated",
                message = "Server aggregation participation updated: participates=$participates",
                serverId = serverId,
                serverUrl = record.baseUrl,
                extras = mapOf(
                    LogContext.EXTRA_SETTING_KEY to "participates_in_aggregation",
                    LogContext.EXTRA_SETTING_VALUE to participates.toString(),
                ),
            )
            DomainResult.Success(Unit)
        }
    }

    private fun logServerEvent(
        operation: String,
        message: String,
        serverId: ServerId? = null,
        serverUrl: String? = null,
        extras: Map<String, String> = emptyMap(),
    ) {
        val sanitizedHost = serverUrl?.let { sanitizeServerHost(it) }?.takeIf { it.isNotEmpty() }
        val safeServerId = serverId?.let { id ->
            val hasSensitiveUrlParts = serverUrl != null &&
                (serverUrl.contains('@') || serverUrl.contains('?') || serverUrl.contains('#'))
            if (hasSensitiveUrlParts) {
                sanitizedHost?.let { serverIdFromUrl(it).value } ?: "redacted"
            } else {
                id.value
            }
        }
        val mergedExtras = buildMap {
            safeServerId?.let { put(LogContext.EXTRA_SERVER_ID, it) }
            sanitizedHost?.let { put(LogContext.EXTRA_SERVER_HOST, it) }
            putAll(extras)
        }
        logger?.log(
            level = LogLevel.Info,
            tag = "RealServerRepository",
            message = message,
            context = LogContext(
                domain = LogDomain.Server,
                operation = operation,
                extras = mergedExtras,
            ),
        )
    }

    private fun sanitizeServerHost(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        val schemeSep = trimmed.indexOf("://")
        val scheme = if (schemeSep > 0) trimmed.substring(0, schemeSep).lowercase() else null
        val afterScheme = if (schemeSep >= 0) trimmed.substring(schemeSep + 3) else trimmed
        val authorityEnd = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) afterScheme.length else it }
        val authority = afterScheme.substring(0, authorityEnd)
        val hostPort = authority.substringAfterLast('@')
        return if (scheme != null && hostPort.isNotEmpty()) "$scheme://$hostPort" else hostPort
    }

    /**
     * 登录地址对应的服务器 ID。已有同一地址的记录（按 [serverIdFromUrl] 既有的大小写不敏感口径比较）时沿用
     * 它的 ID；否则用 [serverIdFromUrl] 的结果，若该 ID 已被另一地址占用（只保留字母数字的旧规则会让
     * `192.168.1.10:8096` 与 `192.168.11.0:8096` 撞在一起），追加 `-2`、`-3`… 直到未被占用。
     * 已有 ID 不重算：它是缓存、待同步队列、选轨与 token 的键。
     */
    private fun resolveServerId(records: List<ServerRecordDto>, normalizedUrl: String): ServerId {
        records.firstOrNull { it.baseUrl.equals(normalizedUrl, ignoreCase = true) }
            ?.let { return ServerId(it.id) }
        val base = serverIdFromUrl(normalizedUrl).value
        val takenIds = records.mapTo(mutableSetOf()) { it.id }
        if (base !in takenIds) return ServerId(base)
        // 后缀序号只在已占用集合内递增，集合有限故必然终止；不是条数上限。
        var suffix = 2
        while ("$base-$suffix" in takenIds) suffix++
        return ServerId("$base-$suffix")
    }

    private suspend fun readConsistentSessionSnapshot(serverId: ServerId): Pair<ServerRecordDto, String?>? =
        sidebarStorageMutex.withLock {
            consistencyGuard.readConsistent {
                val record = readRecords().find { it.id == serverId.value }
                    ?: return@readConsistent null
                val token = if (consistencyGuard.isSessionUnconfirmed(serverId)) {
                    null
                } else {
                    tokenStore.read(tokenKey(serverId))
                }
                record to token
            }
        }

    private suspend fun readRecords(): List<ServerRecordDto> = recordStore.read()

    private suspend fun writeRecords(records: List<ServerRecordDto>) = recordStore.write(records)

    private suspend fun persistLogin(
        serverId: ServerId,
        record: ServerRecordDto,
        token: String,
        pinnedToSidebar: Boolean,
    ): DomainResult<AuthenticatedUser> {
        val storageTokenKey = tokenKey(serverId)
        val previousRecords = try {
            readRecords()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return storageFailure("Failed to read saved Emby servers before login.", error)
        }
        val previousToken = try {
            tokenStore.read(storageTokenKey)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return storageFailure("Failed to read saved Emby token before login.", error)
        }
        val previousLastActiveServer = try {
            settingsStore.readString(lastActiveServerKey)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return storageFailure("Failed to read active Emby server before login.", error)
        }

        // ── 最小不可取消区（同 deleteServer / logout）──
        // token、服务器记录与当前激活服务器构成同一份本地登录状态；写入期间不得因取消中断，
        // 失败时补偿回滚也必须在 NonCancellable 与 consistencyGuard.withMutation 中完成。
        // 若回滚自身失败导致无法确认记录与凭据一致，在释放读屏障前显式隔离该服务器会话。
        // ensureActive() 交由 login() 在释放存储锁并执行完 onSessionUpdated 钩子后统一检查。
        return runNonCancellableLocalTransaction(ensureActiveAfter = false) {
            consistencyGuard.withMutation {
                try {
                    tokenStore.write(storageTokenKey, token)
                    authSessionLifecycle.advance(serverId)
                } catch (error: Throwable) {
                    // TokenStore 契约不保证抛出存储异常或 CancellationException 前未落盘新凭据（例如底层先写入
                    // 再在提交/返回阶段失败），因此首次 token 写入失败也必须先补偿恢复原凭据，避免旧服务器记录配到新凭据；
                    // 若补偿失败则隔离该服务器会话。
                    val rollback = rollbackLoginStorage(
                        storageTokenKey = storageTokenKey,
                        previousToken = previousToken,
                        previousRecords = previousRecords,
                        previousLastActiveServer = previousLastActiveServer,
                        recordsWriteAttempted = false,
                        activeWriteAttempted = false,
                    )
                    if (rollback.sessionConsistencyUnconfirmed) {
                        consistencyGuard.markSessionUnconfirmed(serverId)
                    }
                    return@withMutation handleMutationFailure(
                        message = "Failed to store Emby login token.",
                        primaryError = error,
                        rollback = rollback,
                    )
                }

                try {
                    writeRecords(previousRecords.filterNot { it.id == record.id } + record)
                    authSessionLifecycle.advance(serverId)
                } catch (error: Throwable) {
                    val rollback = rollbackLoginStorage(
                        storageTokenKey = storageTokenKey,
                        previousToken = previousToken,
                        previousRecords = previousRecords,
                        previousLastActiveServer = previousLastActiveServer,
                        recordsWriteAttempted = true,
                        activeWriteAttempted = false,
                    )
                    if (rollback.sessionConsistencyUnconfirmed) {
                        consistencyGuard.markSessionUnconfirmed(serverId)
                    }
                    return@withMutation handleMutationFailure(
                        message = "Failed to store Emby server session.",
                        primaryError = error,
                        rollback = rollback,
                    )
                }

                try {
                    settingsStore.writeString(lastActiveServerKey, serverId.value)
                } catch (error: Throwable) {
                    val rollback = rollbackLoginStorage(
                        storageTokenKey = storageTokenKey,
                        previousToken = previousToken,
                        previousRecords = previousRecords,
                        previousLastActiveServer = previousLastActiveServer,
                        recordsWriteAttempted = true,
                        activeWriteAttempted = true,
                    )
                    if (rollback.sessionConsistencyUnconfirmed) {
                        consistencyGuard.markSessionUnconfirmed(serverId)
                    }
                    return@withMutation handleMutationFailure(
                        message = "Failed to store active Emby server.",
                        primaryError = error,
                        rollback = rollback,
                    )
                }

                consistencyGuard.markSessionConfirmed(serverId)
                DomainResult.Success(record.toAuthenticatedUser(pinnedToSidebar, token)!!)
            }
        }
    }

    private suspend fun rollbackLogoutStorage(
        storageTokenKey: String,
        previousToken: String?,
        previousRecords: List<ServerRecordDto>,
        tokenWriteAttempted: Boolean,
        recordsWriteAttempted: Boolean,
    ): RollbackOutcome {
        val recorder = RollbackRecorder()
        if (tokenWriteAttempted) {
            recorder.attempt(ServerStorageRollbackTarget.Token, "token", affectsSessionConsistency = true) {
                tokenStore.write(storageTokenKey, previousToken)
            }
        }
        if (recordsWriteAttempted) {
            recorder.attempt(ServerStorageRollbackTarget.ServerRecord, "server", affectsSessionConsistency = true) {
                writeRecords(previousRecords)
            }
        }
        return recorder.finish()
    }

    private suspend fun rollbackDeletedServerStorage(
        storageTokenKey: String,
        previousToken: String?,
        previousRecords: List<ServerRecordDto>,
        previousPinnedIds: List<String>,
        previousActiveServer: String?,
        previousPendingCleanups: Map<String, String>,
        tokenWriteAttempted: Boolean,
        recordsWriteAttempted: Boolean,
        pinsWriteAttempted: Boolean,
        activeWriteAttempted: Boolean,
        cleanupMarkerWriteAttempted: Boolean,
    ): RollbackOutcome {
        val recorder = RollbackRecorder()
        var recordsRestored = !recordsWriteAttempted
        if (tokenWriteAttempted) {
            recorder.attempt(ServerStorageRollbackTarget.Token, "token", affectsSessionConsistency = true) {
                tokenStore.write(storageTokenKey, previousToken)
            }
        }
        if (recordsWriteAttempted) {
            recorder.attempt(ServerStorageRollbackTarget.ServerRecord, "server", affectsSessionConsistency = true) {
                writeRecords(previousRecords)
                recordsRestored = true
            }
        }
        if (pinsWriteAttempted) {
            recorder.attempt(ServerStorageRollbackTarget.SidebarPin, "sidebar pin", affectsSessionConsistency = false) {
                writeSidebarPinnedIds(previousPinnedIds)
            }
        }
        if (activeWriteAttempted) {
            recorder.attempt(ServerStorageRollbackTarget.ActiveServer, "active server", affectsSessionConsistency = false) {
                settingsStore.writeString(lastActiveServerKey, previousActiveServer)
            }
        }
        // 仅当服务器记录未被删除或已成功恢复时，才撤回待清理标记；若记录回滚失败，必须保留标记以便重试/重启/重加完成清理。
        if (cleanupMarkerWriteAttempted && recordsRestored) {
            recorder.attempt(
                ServerStorageRollbackTarget.PendingCleanupMarker,
                "pending cleanup marker",
                affectsSessionConsistency = false,
            ) {
                writePendingDeletedServerCleanups(previousPendingCleanups)
            }
        }
        return recorder.finish()
    }

    private suspend fun rollbackLoginStorage(
        storageTokenKey: String,
        previousToken: String?,
        previousRecords: List<ServerRecordDto>,
        previousLastActiveServer: String?,
        recordsWriteAttempted: Boolean,
        activeWriteAttempted: Boolean,
    ): RollbackOutcome {
        val recorder = RollbackRecorder()
        recorder.attempt(ServerStorageRollbackTarget.Token, "token", affectsSessionConsistency = true) {
            tokenStore.write(storageTokenKey, previousToken)
        }
        if (recordsWriteAttempted) {
            recorder.attempt(ServerStorageRollbackTarget.ServerRecord, "server", affectsSessionConsistency = true) {
                writeRecords(previousRecords)
            }
        }
        if (activeWriteAttempted) {
            recorder.attempt(ServerStorageRollbackTarget.ActiveServer, "active server", affectsSessionConsistency = false) {
                settingsStore.writeString(lastActiveServerKey, previousLastActiveServer)
            }
        }
        return recorder.finish()
    }

    /**
     * 汇总本地事务失败与补偿回滚结果：
     * - 任何一步回滚都不会因存储层主动抛出 [CancellationException] 而提前中断；
     * - 若主写入或回滚期间出现 [CancellationException]，在所有回滚步骤完成后保留关联诊断异常并重抛取消；
     * - 否则返回包含完整回滚诊断的存储失败。
     */
    private fun <T> handleMutationFailure(
        message: String,
        primaryError: Throwable,
        rollback: RollbackOutcome,
        code: DomainErrorCode? = DomainErrorCode.ServerStorageFailure,
    ): DomainResult<T> {
        if (primaryError is CancellationException) {
            rollback.cancellation?.let { if (it !== primaryError) primaryError.addSuppressed(it) }
            rollback.suppressedErrors.forEach { if (it !== primaryError) primaryError.addSuppressed(it) }
            throw primaryError
        }
        rollback.cancellation?.let { cancellation ->
            if (primaryError !== cancellation) cancellation.addSuppressed(primaryError)
            rollback.suppressedErrors.forEach { if (it !== cancellation) cancellation.addSuppressed(it) }
            throw cancellation
        }
        return storageFailure(message, primaryError, rollback.failureSummary, code)
    }

    private data class RollbackOutcome(
        val failureSummary: String?,
        val structuredFailures: List<ServerStorageRollbackFailure>,
        val cancellation: CancellationException?,
        val suppressedErrors: List<Throwable>,
        val sessionConsistencyUnconfirmed: Boolean,
    )

    private class RollbackRecorder {
        private val failures = mutableListOf<String>()
        private val structuredFailures = mutableListOf<ServerStorageRollbackFailure>()
        private val errors = mutableListOf<Throwable>()
        private var cancellation: CancellationException? = null
        private var sessionConsistencyUnconfirmed = false

        suspend inline fun attempt(
            target: ServerStorageRollbackTarget,
            label: String,
            affectsSessionConsistency: Boolean,
            block: suspend () -> Unit,
        ) {
            try {
                block()
            } catch (error: CancellationException) {
                if (affectsSessionConsistency) sessionConsistencyUnconfirmed = true
                if (cancellation == null) {
                    cancellation = error
                } else if (cancellation !== error) {
                    cancellation?.addSuppressed(error)
                }
                structuredFailures += ServerStorageRollbackFailure(
                    target = target,
                    errorType = error.toSanitizedErrorType(),
                )
                failures += "$label rollback failed: ${error.toStorageCause()}"
            } catch (error: Throwable) {
                if (affectsSessionConsistency) sessionConsistencyUnconfirmed = true
                errors += error
                structuredFailures += ServerStorageRollbackFailure(
                    target = target,
                    errorType = error.toSanitizedErrorType(),
                )
                failures += "$label rollback failed: ${error.toStorageCause()}"
            }
        }

        fun finish(): RollbackOutcome = RollbackOutcome(
            failureSummary = failures.takeIf { it.isNotEmpty() }?.joinToString("; "),
            structuredFailures = structuredFailures.toList(),
            cancellation = cancellation,
            suppressedErrors = errors.toList(),
            sessionConsistencyUnconfirmed = sessionConsistencyUnconfirmed,
        )
    }

    /**
     * 读取显式钉选顺序。key 不存在表示尚未迁移；空 JSON 列表表示用户明确清空，二者不可混淆。
     * 首次迁移只复刻旧版实际可见的“最多 6 台已登录服务器”：该 6 是旧产品行为的兼容范围，
     * 不是新版运行时上限。迁移后立即清理旧统计字段，后续登录／激活不再维护算法数据。
     */
    private suspend fun readSidebarPinnedIds(records: List<ServerRecordDto>): List<String> {
        val stored = settingsStore.readString(sidebarPinnedServersKey)
        val pinnedIds = if (stored == null) {
            val migrated = records
                .filter { it.session != null }
                .sortedWith(
                    compareByDescending<ServerRecordDto> { it.usageCount }
                        .thenByDescending { it.lastUsedAt ?: Long.MIN_VALUE },
                )
                .take(LegacySidebarVisibleServerCount)
                .map { it.id }
            writeSidebarPinnedIds(migrated)
            migrated
        } else {
            json.decodeFromString<SidebarPinnedServersDto>(stored).serverIds
        }

        // 若首次迁移的列表已写入、旧字段清理却失败，下次读取仍会再次尝试清理并继续显式报错，
        // 不会假装迁移完整或回退到旧算法。
        if (records.any { it.usageCount != 0 || it.lastUsedAt != null }) {
            writeRecords(records.map { it.copy(usageCount = 0, lastUsedAt = null) })
        }
        return pinnedIds
    }

    private suspend fun writeSidebarPinnedIds(serverIds: List<String>) {
        settingsStore.writeString(
            sidebarPinnedServersKey,
            json.encodeToString(SidebarPinnedServersDto(serverIds)),
        )
    }

    private suspend fun readPendingDeletedServerCleanupTokens(): Map<String, String> =
        readPendingDeletedServerCleanupTokens(settingsStore)

    private suspend fun writePendingDeletedServerCleanups(cleanups: Map<String, String>) {
        settingsStore.writeString(
            pendingDeletedServerCleanupsKey,
            if (cleanups.isEmpty()) {
                null
            } else {
                json.encodeToString(
                    PendingDeletedServerCleanupsDto(
                        serverIds = cleanups.keys.toList(),
                        cleanupTokens = cleanups,
                    ),
                )
            },
        )
    }

    /**
     * 在 [NonCancellable] 上下文中执行多步本地持久化提交或回滚，并在退出后按需调用
     * [ensureActive] 向已被取消的调用方传播取消，避免半提交落盘或返回过期结果。
     */
    private suspend inline fun <T> runNonCancellableLocalTransaction(
        ensureActiveAfter: Boolean = true,
        crossinline block: suspend () -> T,
    ): T {
        val result = withContext(NonCancellable) { block() }
        if (ensureActiveAfter) {
            currentCoroutineContext().ensureActive()
        }
        return result
    }

    // ADR-0068 §12 的 P4d 先例：取消不得伪装成用户可见的存储失败（由 mapStorageErrors 重抛）。
    // 本类此前漏过这一条，任何取消都会被报成 ExternalFailure("Server repository storage failure.")。
    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> =
        mapStorageErrors({ error -> storageFailure<T>("Server repository storage failure.", error) }) { block() }

    private fun <T> storageFailure(
        message: String,
        error: Throwable,
        rollbackFailure: String? = null,
        code: DomainErrorCode? = DomainErrorCode.ServerStorageFailure,
    ): DomainResult<T> = DomainResult.Failure(
        DomainError.ExternalFailure(
            message = message,
            cause = buildString {
                append(error.toStorageCause())
                if (!rollbackFailure.isNullOrBlank()) {
                    append("; rollback: ")
                    append(rollbackFailure)
                }
            },
            code = code,
        ),
    )

    private fun normalizeAlternateLines(lines: List<ServerConnectionLine>): DomainResult<List<ServerConnectionLine>> {
        val normalized = mutableListOf<ServerConnectionLine>()
        lines.forEach { line ->
            val name = line.name.trim()
            if (name.isBlank()) {
                return DomainResult.Failure(DomainError.Validation("Alternative server line name cannot be blank."))
            }
            val baseUrl = normalizeServerUrl(line.baseUrl)
                ?: return DomainResult.Failure(DomainError.Validation("Alternative server line URL cannot be blank."))
            normalized += ServerConnectionLine(name = name, baseUrl = baseUrl)
        }
        return DomainResult.Success(normalized)
    }

    companion object {
        private const val lastActiveServerKey = "emby.lastActiveServer"
        private const val sidebarPinnedServersKey = "emby.sidebarPinnedServers"
        internal const val pendingDeletedServerCleanupsKey = "emby.pendingDeletedServerCleanups"
        private const val NoActiveServerValue = ""
        // 仅用于把旧版“最多显示 6 台”的既有可见结果迁入新列表；新版展示与排序没有条数上限。
        private const val LegacySidebarVisibleServerCount = 6

        private val json = DataJson.preferences
        private val cleanupTokenSequence = MutableStateFlow(0L)
        private val activeCleanupTokens = MutableStateFlow<Map<String, String>>(emptyMap())
        private val serverCleanupActivityEpochs = MutableStateFlow<Map<String, Long>>(emptyMap())
        private val _serverCleanupFinished = MutableSharedFlow<String>(extraBufferCapacity = 64)
        internal val serverCleanupFinishedEvents: SharedFlow<String> = _serverCleanupFinished.asSharedFlow()

        private fun nextCleanupToken(): String = "cleanup-${cleanupTokenSequence.updateAndGet { it + 1L }}"

        private suspend inline fun <T> withActiveCleanupToken(
            serverId: String,
            token: String,
            block: suspend () -> T,
        ): T {
            activeCleanupTokens.update { it + (token to serverId) }
            serverCleanupActivityEpochs.update { epochs ->
                epochs + (serverId to ((epochs[serverId] ?: 0L) + 1L))
            }
            return try {
                block()
            } finally {
                activeCleanupTokens.update { it - token }
                serverCleanupActivityEpochs.update { epochs ->
                    epochs + (serverId to ((epochs[serverId] ?: 0L) + 1L))
                }
                _serverCleanupFinished.tryEmit(serverId)
            }
        }

        internal fun isCleanupTokenActive(token: String): Boolean = token in activeCleanupTokens.value

        internal fun isServerCleanupActive(serverId: String): Boolean =
            activeCleanupTokens.value.values.any { it == serverId }

        internal fun serverCleanupActivityEpoch(serverId: String): Long =
            serverCleanupActivityEpochs.value[serverId] ?: 0L

        internal suspend fun readPendingDeletedServerCleanupTokens(settingsStore: SettingsStore): Map<String, String> {
            val stored = settingsStore.readString(pendingDeletedServerCleanupsKey) ?: return emptyMap()
            val dto = json.decodeFromString<PendingDeletedServerCleanupsDto>(stored)
            return buildMap {
                dto.cleanupTokens.forEach { (serverId, token) -> put(serverId, token) }
                dto.serverIds.forEach { serverId ->
                    if (serverId !in this) {
                        put(serverId, "legacy:$serverId")
                    }
                }
            }
        }

        internal suspend fun readPendingDeletedServerCleanups(settingsStore: SettingsStore): List<String> =
            readPendingDeletedServerCleanupTokens(settingsStore).keys.toList()

        fun tokenKey(serverId: ServerId): String = "emby.token.${serverId.value}"

        fun serverIdFromUrl(serverUrl: String): ServerId = ServerId(
            "emby-${serverUrl.lowercase().filter { it.isLetterOrDigit() }.ifBlank { "server" }}",
        )

        fun normalizeServerUrl(serverUrl: String): String? = serverUrl.trim().trimEnd('/').ifBlank { null }
    }
}

@Serializable
private data class SidebarPinnedServersDto(
    @SerialName("serverIds") val serverIds: List<String> = emptyList(),
)

@Serializable
private data class PendingDeletedServerCleanupsDto(
    @SerialName("serverIds") val serverIds: List<String> = emptyList(),
    @SerialName("cleanupTokens") val cleanupTokens: Map<String, String> = emptyMap(),
)

private fun ServerRecordDto.toProfile(pinnedToSidebar: Boolean = false): ServerProfile = ServerProfile(
    id = ServerId(id),
    name = name,
    baseUrl = baseUrl,
    type = ServerType.entries.find { it.name == type } ?: ServerType.Unknown,
    serverVersion = serverVersion,
    alternateLines = alternateLines.map { it.toDomain() },
    customIcon = customIcon?.toDomain(),
    customTags = customTags,
    loggedIn = session != null,
    loggedInUserId = session?.userId?.let(::UserId),
    pinnedToSidebar = pinnedToSidebar,
    participatesInAggregation = participatesInAggregation,
)

private fun ServerRecordDto.toAuthenticatedUser(pinnedToSidebar: Boolean = false, token: String? = null): AuthenticatedUser? {
    val activeSession = session ?: return null
    return AuthenticatedUser(
        server = toProfile(pinnedToSidebar = pinnedToSidebar),
        profile = UserProfile(
            id = UserId(activeSession.userId),
            displayName = activeSession.userName,
        ),
        session = activeSession.sessionIdExcluding(token)?.let(::AuthSessionRef),
    )
}

private fun ServerCustomIconRecordDto.toDomain(): ServerCustomIcon = ServerCustomIcon(
    packId = IconPackId(packId),
    iconName = iconName,
    localFilePath = localFilePath,
)

private fun ServerCustomIcon.toRecord(): ServerCustomIconRecordDto = ServerCustomIconRecordDto(
    packId = packId.value,
    iconName = iconName,
    localFilePath = localFilePath,
)

private fun ServerConnectionLineRecordDto.toDomain(): ServerConnectionLine = ServerConnectionLine(
    name = name,
    baseUrl = baseUrl,
)

private fun ServerConnectionLine.toRecord(): ServerConnectionLineRecordDto = ServerConnectionLineRecordDto(
    name = name,
    baseUrl = baseUrl,
)

private fun SessionRecordDto.toDatasourceSession(
    serverId: ServerId,
    serverUrl: String,
    token: String,
): DatasourceAuthSession = DatasourceAuthSession(
    sessionId = sessionIdExcluding(token),
    serverId = serverId,
    serverUrl = serverUrl,
    user = DatasourceUser(
        id = UserId(userId),
        displayName = userName,
    ),
    authState = DatasourceAuthState.Authenticated,
    accessToken = token,
)

private fun DatasourceResult<Unit>.toDomainUnit(): DomainResult<Unit> = when (this) {
    is DatasourceResult.Success -> DomainResult.Success(Unit)
    is DatasourceResult.Failure -> DomainResult.Failure(error.toDomainError())
}

private fun Throwable.toSanitizedErrorType(): String = this::class.simpleName ?: "Throwable"

private fun Throwable.toStorageCause(): String {
    val type = toSanitizedErrorType()
    val detail = message?.takeIf { it.isNotBlank() }
    return if (detail == null) type else "$type: $detail"
}
