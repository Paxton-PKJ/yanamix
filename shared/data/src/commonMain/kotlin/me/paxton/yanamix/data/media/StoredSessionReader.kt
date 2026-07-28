package me.paxton.yanamix.data.media

import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

// 本地已登录会话的统一读取器：此前 RealMediaRepository / CachingMediaRepository / RealPlaybackUseCase /
// RealMediaUserDataUseCase 各自复制了一份逐字段等价的 readSession（外加各自的精简 ServerRecordDto 副本），
// 导致「给 session 填充 serverInfo（服务器名）」这类改动必须四处同步、极易遗漏（本次日志服务器名功能
// 正是因此漏改多处）。抽成单一入口后，会话字段集与本地记录字段（含服务器名/版本）只在这里维护一次。
//
// serverInfo 来源：本地服务器记录（含用户自定义名），比服务器自报名更稳定、更早可得，供数据源层写入
// 业务日志的服务器名 extras（日志查看器操作节点折叠态展示）。
internal suspend fun readStoredSession(
    serverId: ServerId,
    settingsStore: SettingsStore,
    tokenStore: TokenStore,
): DatasourceAuthSession? {
    val raw = settingsStore.readString(storedServersKey) ?: return null
    val record = storedSessionJson
        .decodeFromString(ServerRecordsDto.serializer(), raw)
        .servers
        .find { it.id == serverId.value }
        ?: return null
    val session = record.session ?: return null
    val token = tokenStore.read(RealServerRepository.tokenKey(serverId)) ?: return null
    return DatasourceAuthSession(
        sessionId = session.sessionId,
        serverId = serverId,
        serverUrl = record.baseUrl,
        user = DatasourceUser(
            id = UserId(session.userId),
            displayName = session.userName,
        ),
        authState = DatasourceAuthState.Authenticated,
        accessToken = token,
        serverInfo = DatasourceServerInfo(
            serverName = record.name,
            version = record.serverVersion,
        ),
    )
}

private const val storedServersKey = "emby.servers"

private val storedSessionJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}
