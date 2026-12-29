package me.paxton.yanamix.data.server

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
import me.paxton.yanamix.domain.error.DomainResult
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
    private val onSessionUpdated: suspend (ServerId) -> Unit = {},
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
        onSessionUpdated = onSessionUpdated,
    )

    private val sidebarStorageMutex = Mutex()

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
            if (records.none { it.id == serverId.value }) {
                return@withLock DomainResult.Failure(
                    DomainError.NotFound("Server not found: ${serverId.value}"),
                )
            }
            val previous = readSidebarPinnedIds(records)
            val updated = if (pinned) {
                if (serverId.value in previous) previous else previous + serverId.value
            } else {
                previous.filterNot { it == serverId.value }
            }
            if (updated != previous) writeSidebarPinnedIds(updated)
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
            DomainResult.Success(Unit)
        }
    }

    override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val exists = readRecords().any { it.id == serverId.value }
            if (!exists) {
                return@withLock DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
            }
            // 激活只更新当前服务器；钉选成员与手动顺序保持不变。
            settingsStore.writeString(lastActiveServerKey, serverId.value)
            DomainResult.Success(Unit)
        }
    }

    override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> = withStorageErrorMapping {
        val stored = sidebarStorageMutex.withLock {
            val record = readRecords().find { it.id == serverId.value }
                ?: return@withLock null
            record to tokenStore.read(tokenKey(serverId))
        } ?: return@withStorageErrorMapping DomainResult.Failure(
            DomainError.NotFound("Server not found: ${serverId.value}"),
        )
        val (record, token) = stored
        val session = record.session ?: return@withStorageErrorMapping DomainResult.Success(null)
        token ?: return@withStorageErrorMapping DomainResult.Success(null)
        val restored = datasource.restoreSession(session.toDatasourceSession(serverId, record.baseUrl, token))
        when (restored) {
            is DatasourceResult.Success -> {
                val user = restored.value.user
                val result = sidebarStorageMutex.withLock {
                    val currentRecords = readRecords()
                    val currentRecord = currentRecords.find { it.id == serverId.value }
                        ?: return@withLock DomainResult.Failure(
                            DomainError.NotFound("Server not found: ${serverId.value}"),
                        )
                    val currentSession = currentRecord.session
                        ?: return@withLock DomainResult.Success(null)
                    val pinnedIds = readSidebarPinnedIds(currentRecords)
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
                    writeRecords(currentRecords.map { item ->
                        if (item.id == serverId.value) nextRecord else item
                    })
                    DomainResult.Success(
                        nextRecord.toAuthenticatedUser(pinnedToSidebar = serverId.value in pinnedIds),
                    )
                }
                if (result is DomainResult.Success && result.value != null) {
                    // ── 最小不可取消区（ADR-0051 v1.2 §3.2 手段 2）──
                    // 会话已经持久化，这是不可逆的点；钩子负责「解除队列阻塞（数据库 + 内存 + 唤醒）」
                    // 与「启动成员同步」，是恢复本地一致性的必要后续。区间内没有网络请求，也不含登录
                    // 流程；唯一可能的等待是 PendingOperationStore.writeMutex，而它只包住本地语句
                    // （PendingOperationStore.drainBucket 的锁段），故等待不是无限期的。
                    withContext(NonCancellable) { onSessionUpdated(serverId) }
                    // 已经被取消的旧恢复流程拿不到 Success，也就不会把旧结果写回 activeServerUserId、
                    // aggregateUserIds 这类共享状态。
                    currentCoroutineContext().ensureActive()
                }
                result
            }
            is DatasourceResult.Failure -> when (restored.error) {
                is DatasourceError.InvalidSession,
                is DatasourceError.AuthenticationFailed -> DomainResult.Success(null)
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
        val serverId = serverIdFromUrl(normalizedUrl)
        val auth = datasource.authenticate(
            me.paxton.yanamix.datasource.api.DatasourceAuthRequest(
                serverId = serverId,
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
                val persisted = sidebarStorageMutex.withLock {
                    val existingRecords = readRecords()
                    // 在写入本次登录记录之前完成旧数据迁移；这样新安装首次登录的服务器保持“默认不钉选”。
                    val pinnedIds = readSidebarPinnedIds(existingRecords)
                    val previousRecord = existingRecords.find { it.id == serverId.value }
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
                    withContext(NonCancellable) { onSessionUpdated(serverId) }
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

    private suspend fun verifyAlternateLineSessions(
        primarySession: DatasourceAuthSession,
        alternateLines: List<ServerConnectionLine>,
    ): DomainResult<Unit> {
        alternateLines.forEach { line ->
            val restore = datasource.restoreSession(
                primarySession.copy(
                    serverId = serverIdFromUrl(line.baseUrl),
                    serverUrl = line.baseUrl,
                ),
            )
            if (restore is DatasourceResult.Failure) {
                return DomainResult.Failure(restore.error.toAlternateLineDomainError(line.name))
            }
        }
        return DomainResult.Success(Unit)
    }

    override suspend fun logout(serverId: ServerId): DomainResult<Unit> = withStorageErrorMapping {
        val stored = sidebarStorageMutex.withLock {
            val record = readRecords().find { it.id == serverId.value }
                ?: return@withLock null
            record to tokenStore.read(tokenKey(serverId))
        } ?: return@withStorageErrorMapping DomainResult.Success(Unit)
        val (record, token) = stored
        val session = record.session
        if (session != null && token != null) {
            val result = datasource.logout(session.toDatasourceSession(serverId, record.baseUrl, token))
            if (result is DatasourceResult.Failure && result.error !is DatasourceError.InvalidSession) {
                return@withStorageErrorMapping DomainResult.Failure(result.error.toDomainError())
            }
        }

        // logout 保留磁盘缓存，但旧会话发起的在途请求不得在本地登录态清除后继续写入或广播。
        invalidateInFlightCache(serverId)

        sidebarStorageMutex.withLock {
            val currentRecords = readRecords()
            val currentRecord = currentRecords.find { it.id == serverId.value }
                ?: return@withLock DomainResult.Success(Unit)
            val storageTokenKey = tokenKey(serverId)
            val currentToken = tokenStore.read(storageTokenKey)
            // 网络等待期间服务器可能已被删除或重新登录；只清除最初请求对应的同一会话，
            // 不得用旧快照复活已删除记录或覆盖更新后的认证信息。
            if (currentRecord.session != session || currentToken != token) {
                return@withLock DomainResult.Success(Unit)
            }
            var tokenWriteAttempted = false
            var recordsWriteAttempted = false
            try {
                tokenWriteAttempted = true
                tokenStore.write(storageTokenKey, null)
                recordsWriteAttempted = true
                writeRecords(currentRecords.map { item ->
                    if (item.id == serverId.value) currentRecord.copy(session = null) else item
                })
            } catch (error: Throwable) {
                // token 与服务器记录中的 session 共同表示同一份本地登录状态；任一步写入失败都必须恢复二者，
                // 否则会留下“记录仍显示已登录但凭据已丢失”的半提交状态。该回滚只进入失败路径。
                val rollbackFailure = rollbackLogoutStorage(
                    storageTokenKey = storageTokenKey,
                    previousToken = currentToken,
                    previousRecords = currentRecords,
                    tokenWriteAttempted = tokenWriteAttempted,
                    recordsWriteAttempted = recordsWriteAttempted,
                )
                return@withLock storageFailure("Failed to clear local Emby session.", error, rollbackFailure)
            }
            DomainResult.Success(Unit)
        }
    }

    override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> = withStorageErrorMapping {
        // 先撤销该服务器所有在途缓存提交权。即使后续本地删除失败，最多只是让调用方重新发起请求，
        // 不会丢失持久数据；反过来若延后，旧请求可能在 SQL 清空之后把已删除服务器的数据写回来。
        invalidateInFlightCache(serverId)
        var remoteLogoutSession: DatasourceAuthSession? = null
        val localResult = sidebarStorageMutex.withLock {
            val initialRecords = readRecords()
            if (initialRecords.none { it.id == serverId.value }) {
                return@withLock DomainResult.Success(Unit)
            }
            val previousPinnedIds = readSidebarPinnedIds(initialRecords)
            // 迁移读取可能刚清理旧统计字段；重新读取，避免后续删除用旧快照把字段写回。
            val records = readRecords()
            val record = records.first { it.id == serverId.value }
            val previousActiveServer = settingsStore.readString(lastActiveServerKey)
            // active key 缺失的旧安装以服务器列表首项作为兼容当前值；删除判断必须使用同一解析语义，
            // 否则删除首项后 activeServer() 会错误地自动落到下一台服务器。
            val effectiveActiveServerId = previousActiveServer ?: records.firstOrNull()?.id
            val storageTokenKey = tokenKey(serverId)
            val previousToken = tokenStore.read(storageTokenKey)

            // ── 最小不可取消区（ADR-0051 v1.2 §3.2 手段 2）──
            // 依据：清缓存 → 丢弃队列是本地一致性的第一处不可逆修改；此后每一步（active → pins →
            // records → token）若被打断，都会留下半套本地状态——最典型的是「服务器还在，它的待同步
            // 意图却没了」，或「记录还在、token 已清」。区间内没有网络请求，也不含登录流程；唯一
            // 可能的等待是 PendingOperationStore.writeMutex，而它只包住本地语句，故等待不是无限期的。
            withContext(NonCancellable) {
                // Cache invalidation precedes account-storage mutation: if it fails, the server, token,
                // active selection, and sidebar pins remain untouched. Losing cache before a later storage
                // rollback is safe because cache data is disposable and can be fetched again.
                invalidateServerCache(serverId)
                // 删除服务器明确丢弃该服务器所有用户的待同步意图；登出路径不调用此回调，因此保留队列。
                discardPendingOperations(serverId)

                val session = record.session

                val remaining = records.filterNot { it.id == serverId.value }
                val remainingPinnedIds = previousPinnedIds.filterNot { it == serverId.value }
                var activeWriteAttempted = false
                var pinsWriteAttempted = false
                var recordsWriteAttempted = false
                var tokenWriteAttempted = false
                try {
                    // 先清 active，确保记录一旦删除便不会短暂指向不存在的当前服务器；失败时恢复整组本地状态。
                    if (effectiveActiveServerId == serverId.value) {
                        activeWriteAttempted = true
                        settingsStore.writeString(lastActiveServerKey, NoActiveServerValue)
                    }
                    pinsWriteAttempted = true
                    writeSidebarPinnedIds(remainingPinnedIds)
                    recordsWriteAttempted = true
                    writeRecords(remaining)
                    tokenWriteAttempted = true
                    tokenStore.write(storageTokenKey, null)
                } catch (error: Throwable) {
                    val rollbackFailure = rollbackDeletedServerStorage(
                        storageTokenKey = storageTokenKey,
                        previousToken = previousToken,
                        previousRecords = records,
                        previousPinnedIds = previousPinnedIds,
                        previousActiveServer = previousActiveServer,
                        tokenWriteAttempted = tokenWriteAttempted,
                        recordsWriteAttempted = recordsWriteAttempted,
                        pinsWriteAttempted = pinsWriteAttempted,
                        activeWriteAttempted = activeWriteAttempted,
                    )
                    return@withContext storageFailure("Failed to delete Emby server.", error, rollbackFailure)
                }
                remoteLogoutSession = if (session != null && previousToken != null) {
                    session.toDatasourceSession(serverId, record.baseUrl, previousToken)
                } else {
                    null
                }
                DomainResult.Success(Unit)
            }
        }
        // 本地段整段完成（或整段回滚）之后才让已被取消的调用方收到取消：它拿不到代表本地状态的返回值。
        // 远端登出仍在区间之外，可以被取消。
        currentCoroutineContext().ensureActive()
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
            DomainResult.Success(Unit)
        }
    }

    override suspend fun updateServerCustomIcon(serverId: ServerId, icon: ServerCustomIcon?): DomainResult<Unit> =
        withStorageErrorMapping {
            println("DEBUG updateServerCustomIcon: serverId=${serverId.value}, icon=${icon?.let { "packId=${it.packId.value}, iconName=${it.iconName}, localFilePath=${it.localFilePath}" } ?: "null"}")
            sidebarStorageMutex.withLock {
                val records = readRecords()
                val record = records.find { it.id == serverId.value }
                    ?: return@withLock DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
                println("DEBUG updateServerCustomIcon: 找到服务器记录，准备更新")
                writeRecords(records.map { item ->
                    if (item.id == record.id) item.copy(customIcon = icon?.toRecord()) else item
                })
                println("DEBUG updateServerCustomIcon: 更新成功")
                DomainResult.Success(Unit)
            }
        }

    override suspend fun updateServerCustomTags(
        serverId: ServerId,
        tags: List<String>,
    ): DomainResult<Unit> = withStorageErrorMapping {
        sidebarStorageMutex.withLock {
            val records = readRecords()
            if (records.none { it.id == serverId.value }) {
                return@withLock DomainResult.Failure(
                    DomainError.NotFound("Server not found: ${serverId.value}"),
                )
            }
            writeRecords(records.map { record ->
                if (record.id == serverId.value) record.copy(customTags = tags) else record
            })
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
            DomainResult.Success(Unit)
        }
    }

    private suspend fun readRecords(): List<ServerRecordDto> {
        val raw = settingsStore.readString(serversKey) ?: return emptyList()
        return withContext(cpuDispatcher) {
            json.decodeFromString(ServerRecordsDto.serializer(), raw).servers
        }
    }

    private suspend fun writeRecord(record: ServerRecordDto) {
        val next = readRecords().filterNot { it.id == record.id } + record
        writeRecords(next)
    }

    private suspend fun writeRecords(records: List<ServerRecordDto>) {
        val raw = withContext(cpuDispatcher) {
            json.encodeToString(ServerRecordsDto(records))
        }
        settingsStore.writeString(serversKey, raw)
    }

    private suspend fun persistLogin(
        serverId: ServerId,
        record: ServerRecordDto,
        token: String,
        pinnedToSidebar: Boolean,
    ): DomainResult<AuthenticatedUser> {
        val storageTokenKey = tokenKey(serverId)
        val previousRecords = try {
            readRecords()
        } catch (error: Throwable) {
            return storageFailure("Failed to read saved Emby servers before login.", error)
        }
        val previousToken = try {
            tokenStore.read(storageTokenKey)
        } catch (error: Throwable) {
            return storageFailure("Failed to read saved Emby token before login.", error)
        }
        val previousLastActiveServer = try {
            settingsStore.readString(lastActiveServerKey)
        } catch (error: Throwable) {
            return storageFailure("Failed to read active Emby server before login.", error)
        }

        try {
            tokenStore.write(storageTokenKey, token)
        } catch (error: Throwable) {
            return storageFailure("Failed to store Emby login token.", error)
        }

        try {
            writeRecords(previousRecords.filterNot { it.id == record.id } + record)
        } catch (error: Throwable) {
            val rollback = rollbackLoginStorage(storageTokenKey, previousToken, previousRecords, previousLastActiveServer)
            return storageFailure("Failed to store Emby server session.", error, rollback)
        }

        try {
            settingsStore.writeString(lastActiveServerKey, serverId.value)
        } catch (error: Throwable) {
            val rollback = rollbackLoginStorage(storageTokenKey, previousToken, previousRecords, previousLastActiveServer)
            return storageFailure("Failed to store active Emby server.", error, rollback)
        }

        return DomainResult.Success(record.toAuthenticatedUser(pinnedToSidebar)!!)
    }

    private suspend fun rollbackLogoutStorage(
        storageTokenKey: String,
        previousToken: String?,
        previousRecords: List<ServerRecordDto>,
        tokenWriteAttempted: Boolean,
        recordsWriteAttempted: Boolean,
    ): String? {
        val failures = mutableListOf<String>()
        if (tokenWriteAttempted) {
            try {
                tokenStore.write(storageTokenKey, previousToken)
            } catch (error: Throwable) {
                failures += "token rollback failed: ${error.toStorageCause()}"
            }
        }
        if (recordsWriteAttempted) {
            try {
                writeRecords(previousRecords)
            } catch (error: Throwable) {
                failures += "server rollback failed: ${error.toStorageCause()}"
            }
        }
        return failures.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    private suspend fun rollbackDeletedServerStorage(
        storageTokenKey: String,
        previousToken: String?,
        previousRecords: List<ServerRecordDto>,
        previousPinnedIds: List<String>,
        previousActiveServer: String?,
        tokenWriteAttempted: Boolean,
        recordsWriteAttempted: Boolean,
        pinsWriteAttempted: Boolean,
        activeWriteAttempted: Boolean,
    ): String? {
        val failures = mutableListOf<String>()
        if (tokenWriteAttempted) {
            try {
                tokenStore.write(storageTokenKey, previousToken)
            } catch (error: Throwable) {
                failures += "token rollback failed: ${error.toStorageCause()}"
            }
        }
        if (recordsWriteAttempted) {
            try {
                writeRecords(previousRecords)
            } catch (error: Throwable) {
                failures += "server rollback failed: ${error.toStorageCause()}"
            }
        }
        if (pinsWriteAttempted) {
            try {
                writeSidebarPinnedIds(previousPinnedIds)
            } catch (error: Throwable) {
                failures += "sidebar pin rollback failed: ${error.toStorageCause()}"
            }
        }
        if (activeWriteAttempted) {
            try {
                settingsStore.writeString(lastActiveServerKey, previousActiveServer)
            } catch (error: Throwable) {
                failures += "active server rollback failed: ${error.toStorageCause()}"
            }
        }
        return failures.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    private suspend fun rollbackLoginStorage(
        storageTokenKey: String,
        previousToken: String?,
        previousRecords: List<ServerRecordDto>,
        previousLastActiveServer: String?,
    ): String? {
        val failures = mutableListOf<String>()
        try {
            tokenStore.write(storageTokenKey, previousToken)
        } catch (error: Throwable) {
            failures += "token rollback failed: ${error.toStorageCause()}"
        }
        try {
            writeRecords(previousRecords)
        } catch (error: Throwable) {
            failures += "server rollback failed: ${error.toStorageCause()}"
        }
        try {
            settingsStore.writeString(lastActiveServerKey, previousLastActiveServer)
        } catch (error: Throwable) {
            failures += "active server rollback failed: ${error.toStorageCause()}"
        }
        return failures.takeIf { it.isNotEmpty() }?.joinToString("; ")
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

    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> = try {
        block()
    } catch (error: CancellationException) {
        // ADR-0068 §12 的 P4d 先例（同仓储层的另三处映射都已有这一条）：取消不得伪装成用户可见的
        // 存储失败。本类此前漏了它，于是任何取消都会被报成 ExternalFailure("Server repository
        // storage failure.")，界面上是一条并不存在的错误。
        throw error
    } catch (error: Throwable) {
        storageFailure<T>("Server repository storage failure.", error)
    }

    private fun <T> storageFailure(
        message: String,
        error: Throwable,
        rollbackFailure: String? = null,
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
        private const val serversKey = "emby.servers"
        private const val lastActiveServerKey = "emby.lastActiveServer"
        private const val sidebarPinnedServersKey = "emby.sidebarPinnedServers"
        private const val NoActiveServerValue = ""
        // 仅用于把旧版“最多显示 6 台”的既有可见结果迁入新列表；新版展示与排序没有条数上限。
        private const val LegacySidebarVisibleServerCount = 6

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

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
private data class ServerRecordsDto(
    @SerialName("servers") val servers: List<ServerRecordDto> = emptyList(),
)

@Serializable
private data class ServerRecordDto(
    @SerialName("id") val id: String,
    @SerialName("name") val name: String,
    @SerialName("baseUrl") val baseUrl: String,
    @SerialName("type") val type: String,
    @SerialName("serverVersion") val serverVersion: String? = null,
    @SerialName("alternateLines") val alternateLines: List<ServerConnectionLineRecordDto> = emptyList(),
    @SerialName("customIcon") val customIcon: ServerCustomIconRecordDto? = null,
    @SerialName("customTags") val customTags: List<String> = emptyList(),
    @SerialName("session") val session: SessionRecordDto? = null,
    // 每服务器「参与聚合」标记（ADR-0042）。Json{encodeDefaults=false} + 默认值 false ⇒ 旧记录无此字段时
    // 反序列化自动为 false，零迁移向后兼容。
    @SerialName("participatesInAggregation") val participatesInAggregation: Boolean = false,
    // v1.1 旧算法字段，仅供 v2.0 首次迁移还原旧版可见列表。迁移后写回默认值（encodeDefaults=false
    // 会从 JSON 清除），登录／激活不再维护；保留反序列化字段是为了兼容已发布旧数据。
    @SerialName("lastUsedAt") val lastUsedAt: Long? = null,
    @SerialName("usageCount") val usageCount: Int = 0,
) {
    fun toProfile(pinnedToSidebar: Boolean = false): ServerProfile = ServerProfile(
        id = ServerId(id),
        name = name,
        baseUrl = baseUrl,
        type = ServerType.entries.find { it.name == type } ?: ServerType.Unknown,
        serverVersion = serverVersion,
        alternateLines = alternateLines.map { it.toDomain() },
        customIcon = customIcon?.toDomain(),
        customTags = customTags,
        loggedIn = session != null,
        pinnedToSidebar = pinnedToSidebar,
        participatesInAggregation = participatesInAggregation,
    )

    fun toAuthenticatedUser(pinnedToSidebar: Boolean = false): AuthenticatedUser? {
        val activeSession = session ?: return null
        return AuthenticatedUser(
            server = toProfile(pinnedToSidebar = pinnedToSidebar),
            profile = UserProfile(
                id = UserId(activeSession.userId),
                displayName = activeSession.userName,
            ),
            session = AuthSessionRef(activeSession.sessionId),
        )
    }
}

@Serializable
private data class ServerCustomIconRecordDto(
    @SerialName("packId") val packId: String,
    @SerialName("iconName") val iconName: String,
    @SerialName("localFilePath") val localFilePath: String,
) {
    fun toDomain(): ServerCustomIcon = ServerCustomIcon(
        packId = IconPackId(packId),
        iconName = iconName,
        localFilePath = localFilePath,
    )
}

private fun ServerCustomIcon.toRecord(): ServerCustomIconRecordDto = ServerCustomIconRecordDto(
    packId = packId.value,
    iconName = iconName,
    localFilePath = localFilePath,
)

@Serializable
private data class ServerConnectionLineRecordDto(
    @SerialName("name") val name: String,
    @SerialName("baseUrl") val baseUrl: String,
) {
    fun toDomain(): ServerConnectionLine = ServerConnectionLine(
        name = name,
        baseUrl = baseUrl,
    )
}

private fun ServerConnectionLine.toRecord(): ServerConnectionLineRecordDto = ServerConnectionLineRecordDto(
    name = name,
    baseUrl = baseUrl,
)

@Serializable
private data class SessionRecordDto(
    @SerialName("sessionId") val sessionId: String,
    @SerialName("userId") val userId: String,
    @SerialName("userName") val userName: String,
) {
    fun toDatasourceSession(
        serverId: ServerId,
        serverUrl: String,
        token: String,
    ): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = sessionId,
        serverId = serverId,
        serverUrl = serverUrl,
        user = DatasourceUser(
            id = UserId(userId),
            displayName = userName,
        ),
        authState = DatasourceAuthState.Authenticated,
        accessToken = token,
    )
}

private fun DatasourceResult<Unit>.toDomainUnit(): DomainResult<Unit> = when (this) {
    is DatasourceResult.Success -> DomainResult.Success(Unit)
    is DatasourceResult.Failure -> DomainResult.Failure(error.toDomainError())
}

private fun DatasourceError.toAlternateLineDomainError(lineName: String): DomainError {
    val prefix = "备选线路“$lineName”登录校验失败："
    return when (val mapped = toDomainError()) {
        is DomainError.ExternalFailure -> DomainError.ExternalFailure(
            message = prefix + mapped.message,
            cause = mapped.cause,
        )
        is DomainError.NetworkFailure -> DomainError.NetworkFailure(
            message = prefix + mapped.message,
            cause = mapped.cause,
        )
        is DomainError.ResponseFailure -> DomainError.ResponseFailure(
            message = prefix + mapped.message,
            statusCode = mapped.statusCode,
        )
        is DomainError.StorageFailure -> DomainError.StorageFailure(
            message = prefix + mapped.message,
            cause = mapped.cause,
        )
        is DomainError.Unauthorized -> DomainError.Unauthorized(prefix + mapped.message)
        is DomainError.Unsupported -> DomainError.Unsupported(prefix + mapped.message)
        is DomainError.Validation -> DomainError.Validation(prefix + mapped.message)
        is DomainError.NotFound -> DomainError.NotFound(prefix + mapped.message)
        else -> DomainError.ExternalFailure(prefix + mapped.message)
    }
}

private fun Throwable.toStorageCause(): String {
    val type = this::class.simpleName ?: "Throwable"
    val detail = message?.takeIf { it.isNotBlank() }
    return if (detail == null) type else "$type: $detail"
}
