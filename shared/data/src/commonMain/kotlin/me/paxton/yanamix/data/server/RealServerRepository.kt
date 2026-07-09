package me.paxton.yanamix.data.server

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
) : ServerRepository {
    override suspend fun servers(): DomainResult<List<ServerProfile>> = withStorageErrorMapping {
        DomainResult.Success(readRecords().map { it.toProfile() })
    }

    override suspend fun server(id: ServerId): DomainResult<ServerProfile> = withStorageErrorMapping {
        val record = readRecords().find { it.id == id.value }
            ?: return@withStorageErrorMapping DomainResult.Failure(DomainError.NotFound("Server not found: ${id.value}"))
        DomainResult.Success(record.toProfile())
    }

    override suspend fun activeServer(): DomainResult<ServerProfile?> = withStorageErrorMapping {
        val records = readRecords()
        val lastActiveServerId = settingsStore.readString(lastActiveServerKey)
        val record = records.find { it.id == lastActiveServerId } ?: records.firstOrNull()
        DomainResult.Success(record?.toProfile())
    }

    override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = withStorageErrorMapping {
        val exists = readRecords().any { it.id == serverId.value }
        if (!exists) {
            return@withStorageErrorMapping DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
        }
        settingsStore.writeString(lastActiveServerKey, serverId.value)
        DomainResult.Success(Unit)
    }

    override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> = withStorageErrorMapping {
        val record = readRecords().find { it.id == serverId.value }
            ?: return@withStorageErrorMapping DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
        val session = record.session
            ?: return@withStorageErrorMapping DomainResult.Success(null)
        val token = tokenStore.read(tokenKey(serverId))
            ?: return@withStorageErrorMapping DomainResult.Success(null)
        val restored = datasource.restoreSession(session.toDatasourceSession(serverId, record.baseUrl, token))
        when (restored) {
            is DatasourceResult.Success -> {
                val user = restored.value.user
                val nextRecord = record.copy(
                    session = session.copy(
                        sessionId = restored.value.sessionId,
                        userId = user.id.value,
                        userName = user.displayName,
                    ),
                )
                writeRecord(nextRecord)
                DomainResult.Success(nextRecord.toAuthenticatedUser())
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
                // 用户未填写服务器名称时，向数据源询问服务器自报名称：
                // 先尝试无鉴权公共信息端点，再用登录获得的 token 尝试鉴权端点；都没有名称则回退到用户名。
                val resolvedName = requestedName ?: resolveServerName(
                    serverUrl = normalizedUrl,
                    token = token,
                    userId = session.user.id,
                )
                val fallbackName = request.username.trim().ifBlank { normalizedUrl }
                val serverName = resolvedName ?: fallbackName
                val previousRecord = readRecords().find { it.id == serverId.value }
                val previousCustomIcon = previousRecord?.customIcon
                // 重新登录同一服务器时保留其「参与聚合」标记，避免重认证悄悄重置用户显式选择。
                val previousParticipatesInAggregation = previousRecord?.participatesInAggregation ?: false
                val profile = ServerProfile(
                    id = serverId,
                    name = serverName,
                    baseUrl = normalizedUrl,
                    type = ServerType.Emby,
                    alternateLines = alternateLines,
                )
                val record = ServerRecordDto(
                    id = profile.id.value,
                    name = serverName,
                    baseUrl = profile.baseUrl,
                    type = profile.type.name,
                    alternateLines = alternateLines.map { it.toRecord() },
                    customIcon = previousCustomIcon,
                    participatesInAggregation = previousParticipatesInAggregation,
                    session = SessionRecordDto(
                        sessionId = session.sessionId,
                        userId = session.user.id.value,
                        userName = session.user.displayName,
                    ),
                )
                persistLogin(serverId, record, token)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(auth.error.toDomainError())
        }
    }

    /**
     * 解析服务器自报名称。失败时返回 null，由调用方决定后备名称，不在此处吞错伪造成功名称。
     */
    private suspend fun resolveServerName(
        serverUrl: String,
        token: String,
        userId: UserId,
    ): String? {
        val result = datasource.resolveServerName(
            DatasourceServerNameRequest(
                serverUrl = serverUrl,
                accessToken = token,
                userId = userId,
            ),
        )
        return when (result) {
            is DatasourceResult.Success -> result.value?.trim()?.takeIf { it.isNotBlank() }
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
        val record = readRecords().find { it.id == serverId.value }
            ?: return@withStorageErrorMapping DomainResult.Success(Unit)
        val session = record.session
        val token = tokenStore.read(tokenKey(serverId))
        if (session != null && token != null) {
            val result = datasource.logout(session.toDatasourceSession(serverId, record.baseUrl, token))
            if (result is DatasourceResult.Failure && result.error !is DatasourceError.InvalidSession) {
                return@withStorageErrorMapping DomainResult.Failure(result.error.toDomainError())
            }
        }
        tokenStore.write(tokenKey(serverId), null)
        writeRecord(record.copy(session = null))
        DomainResult.Success(Unit)
    }

    override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> = withStorageErrorMapping {
        val records = readRecords()
        val record = records.find { it.id == serverId.value }
            ?: return@withStorageErrorMapping DomainResult.Success(Unit)

        // 先执行 logout 清理 token 和会话数据
        val session = record.session
        val token = tokenStore.read(tokenKey(serverId))
        if (session != null && token != null) {
            val result = datasource.logout(session.toDatasourceSession(serverId, record.baseUrl, token))
            // logout 失败（非 InvalidSession）不阻塞删除
            if (result is DatasourceResult.Failure && result.error !is DatasourceError.InvalidSession) {
                // 仍然继续删除本地记录
            }
        }
        tokenStore.write(tokenKey(serverId), null)

        val remaining = records.filterNot { it.id == serverId.value }
        writeRecords(remaining)

        // 如果删除的是当前活跃服务器，清除活跃服务器标记
        val lastActive = settingsStore.readString(lastActiveServerKey)
        if (lastActive == serverId.value && remaining.isNotEmpty()) {
            settingsStore.writeString(lastActiveServerKey, remaining.first().id)
        } else if (lastActive == serverId.value) {
            settingsStore.writeString(lastActiveServerKey, null)
        }

        DomainResult.Success(Unit)
    }

    override suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit> = withStorageErrorMapping {
        val records = readRecords()
        val orderedIds = serverIds.map { it.value }
        val existingIds = records.map { it.id }
        if (orderedIds.size != existingIds.size || orderedIds.toSet() != existingIds.toSet()) {
            return@withStorageErrorMapping DomainResult.Failure(
                DomainError.Validation("Server order does not match saved servers."),
            )
        }
        val recordsById = records.associateBy { it.id }
        writeRecords(orderedIds.map { id -> recordsById.getValue(id) })
        DomainResult.Success(Unit)
    }

    override suspend fun updateServerCustomIcon(serverId: ServerId, icon: ServerCustomIcon?): DomainResult<Unit> =
        withStorageErrorMapping {
            val records = readRecords()
            val record = records.find { it.id == serverId.value }
                ?: return@withStorageErrorMapping DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
            writeRecords(records.map { item ->
                if (item.id == record.id) item.copy(customIcon = icon?.toRecord()) else item
            })
            DomainResult.Success(Unit)
        }

    // 更新每服务器「参与聚合」标记（ADR-0042）：沿用 updateServerCustomIcon 的读-map-copy-写回范式。
    override suspend fun updateServerParticipatesInAggregation(
        serverId: ServerId,
        participates: Boolean,
    ): DomainResult<Unit> = withStorageErrorMapping {
        val records = readRecords()
        val record = records.find { it.id == serverId.value }
            ?: return@withStorageErrorMapping DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
        writeRecords(records.map { item ->
            if (item.id == record.id) item.copy(participatesInAggregation = participates) else item
        })
        DomainResult.Success(Unit)
    }

    private suspend fun readRecords(): List<ServerRecordDto> {
        val raw = settingsStore.readString(serversKey) ?: return emptyList()
        return json.decodeFromString(ServerRecordsDto.serializer(), raw).servers
    }

    private suspend fun writeRecord(record: ServerRecordDto) {
        val next = readRecords().filterNot { it.id == record.id } + record
        writeRecords(next)
    }

    private suspend fun writeRecords(records: List<ServerRecordDto>) {
        settingsStore.writeString(serversKey, json.encodeToString(ServerRecordsDto(records)))
    }

    private suspend fun persistLogin(
        serverId: ServerId,
        record: ServerRecordDto,
        token: String,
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

        return DomainResult.Success(record.toAuthenticatedUser()!!)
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

    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> = try {
        block()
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
private data class ServerRecordsDto(
    @SerialName("servers") val servers: List<ServerRecordDto> = emptyList(),
)

@Serializable
private data class ServerRecordDto(
    @SerialName("id") val id: String,
    @SerialName("name") val name: String,
    @SerialName("baseUrl") val baseUrl: String,
    @SerialName("type") val type: String,
    @SerialName("alternateLines") val alternateLines: List<ServerConnectionLineRecordDto> = emptyList(),
    @SerialName("customIcon") val customIcon: ServerCustomIconRecordDto? = null,
    @SerialName("session") val session: SessionRecordDto? = null,
    // 每服务器「参与聚合」标记（ADR-0042）。Json{encodeDefaults=false} + 默认值 false ⇒ 旧记录无此字段时
    // 反序列化自动为 false，零迁移向后兼容。
    @SerialName("participatesInAggregation") val participatesInAggregation: Boolean = false,
) {
    fun toProfile(): ServerProfile = ServerProfile(
        id = ServerId(id),
        name = name,
        baseUrl = baseUrl,
        type = ServerType.entries.find { it.name == type } ?: ServerType.Unknown,
        alternateLines = alternateLines.map { it.toDomain() },
        customIcon = customIcon?.toDomain(),
        participatesInAggregation = participatesInAggregation,
    )

    fun toAuthenticatedUser(): AuthenticatedUser? {
        val activeSession = session ?: return null
        return AuthenticatedUser(
            server = toProfile(),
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

