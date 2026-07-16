package me.paxton.yanamix.domain.repository

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.domain.server.ServerProfile

data class ServerLoginRequest(
    val serverUrl: String,
    val username: String,
    val password: String,
    val serverName: String? = null,
    val alternateLines: List<ServerConnectionLine> = emptyList(),
)

interface ServerRepository {
    suspend fun servers(): DomainResult<List<ServerProfile>>

    suspend fun server(id: ServerId): DomainResult<ServerProfile>

    suspend fun activeServer(): DomainResult<ServerProfile?>

    /** 返回用户显式钉在侧边栏的服务器；列表顺序就是展示顺序，登录状态不影响成员。 */
    suspend fun sidebarServers(): DomainResult<List<ServerProfile>>

    /** 立即更新单台服务器的侧边栏钉选状态；重新钉选时追加到末尾。 */
    suspend fun updateServerPinnedToSidebar(serverId: ServerId, pinned: Boolean): DomainResult<Unit>

    /** 保存完整侧边栏顺序；[serverIds] 必须恰好覆盖当前全部已钉服务器。 */
    suspend fun reorderSidebarServers(serverIds: List<ServerId>): DomainResult<Unit>

    suspend fun activateServer(serverId: ServerId): DomainResult<Unit>

    suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?>

    suspend fun testConnection(serverUrl: String): DomainResult<Unit>

    suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser>

    suspend fun logout(serverId: ServerId): DomainResult<Unit>

    suspend fun deleteServer(serverId: ServerId): DomainResult<Unit>

    suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit>

    suspend fun updateServerCustomIcon(serverId: ServerId, icon: ServerCustomIcon?): DomainResult<Unit>

    /** 按用户指定顺序完整保存服务器自定义标签。 */
    suspend fun updateServerCustomTags(serverId: ServerId, tags: List<String>): DomainResult<Unit>

    /**
     * 更新某服务器「是否参与聚合」标记（ADR-0042）。聚合模式下，搜索 / 收藏 / 聚合历史 / 详情「同一部」
     * 只覆盖标记为参与聚合的服务器。默认不参与，须用户在「聚合服务器管理」中显式勾选。
     */
    suspend fun updateServerParticipatesInAggregation(serverId: ServerId, participates: Boolean): DomainResult<Unit>
}
