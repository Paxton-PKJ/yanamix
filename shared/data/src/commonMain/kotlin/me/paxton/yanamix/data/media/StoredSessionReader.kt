package me.paxton.yanamix.data.media

import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.server.ServerRecordStore
import me.paxton.yanamix.data.server.serverSessionConsistencyGuardFor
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
    val tokenKey = RealServerRepository.tokenKey(serverId)
    val consistencyGuard = serverSessionConsistencyGuardFor(settingsStore)
    return consistencyGuard.readConsistent {
        while (true) {
            if (consistencyGuard.isSessionUnconfirmed(serverId)) return@readConsistent null
            // 与服务器仓储共用同一份记录契约（分支 2 第 9 项）：同一条记录在两处的解码结论必须一致。
            val rawBefore = settingsStore.readString(ServerRecordStore.serversKey) ?: return@readConsistent null
            val record = ServerRecordStore.decode(rawBefore).find { it.id == serverId.value } ?: return@readConsistent null
            val session = record.session ?: return@readConsistent null
            val token = tokenStore.read(tokenKey) ?: return@readConsistent null
            // 若读取 token 期间服务器记录已变更（换号、登出或删除），重读以确保用户身份与凭据属于同一会话。
            if (settingsStore.readString(ServerRecordStore.serversKey) != rawBefore) {
                continue
            }
            return@readConsistent DatasourceAuthSession(
                // 旧版本在缺 SessionInfo 时把 token 存成 sessionId；读取时当作缺失，不让 token 进入会话指纹或日志上下文。
                sessionId = session.sessionId?.takeUnless { it == token },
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
        @Suppress("UNREACHABLE_CODE")
        null
    }
}
