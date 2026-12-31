package me.paxton.yanamix.data.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.SessionIdentity

internal class SessionIdentityTracker(
    private val storageContext: CoroutineContext,
    private val readSession: suspend (ServerId) -> DatasourceAuthSession?,
) {
    private data class ServerSessionIdentityState(
        var activeDigest: SessionDigest? = null,
        var activeIdentity: String? = null,
        var lastAppliedToken: Long = 0L,
    )

    private val sessionIdentityMutex = Mutex()
    private val sessionIdentityByServer = mutableMapOf<ServerId, ServerSessionIdentityState>()
    private var nextSessionIdentityGeneration: Long = 0L
    private var nextSessionReadToken: Long = 0L
    private val sessionGenerationsByServer = MutableStateFlow<Map<ServerId, Long>>(emptyMap())

    /**
     * 真实会话变更钩子（登录换号、登出、删除服务器、或恢复出不同用户/会话 ID）：
     * 立即撤销该服务器旧会话身份并释放摘要，推进单调令牌阻止迟到读取回写，并广播代际递增。
     */
    internal suspend fun onSessionChanged(serverId: ServerId) {
        sessionIdentityMutex.withLock {
            val token = ++nextSessionReadToken
            val state = sessionIdentityByServer.getOrPut(serverId) { ServerSessionIdentityState() }
            state.activeDigest = null
            state.activeIdentity = null
            state.lastAppliedToken = token
        }
        bumpSessionGeneration(serverId)
    }

    private fun bumpSessionGeneration(serverId: ServerId) {
        sessionGenerationsByServer.update { current ->
            current + (serverId to ((current[serverId] ?: 0L) + 1L))
        }
    }

    internal fun observeSessionGeneration(serverId: ServerId): Flow<Long> =
        sessionGenerationsByServer.map { it[serverId] ?: 0L }.distinctUntilChanged()

    internal suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<SessionIdentity> =
        withContext(storageContext) {
            try {
                val readToken = sessionIdentityMutex.withLock { ++nextSessionReadToken }
                val digest = readSession(serverId)?.fingerprint()?.toDigest()
                var generationChanged = false
                val resolved = sessionIdentityMutex.withLock {
                    val state = sessionIdentityByServer.getOrPut(serverId) { ServerSessionIdentityState() }
                    if (readToken < state.lastAppliedToken) {
                        return@withLock state.activeIdentity
                            ?.let(SessionIdentity::Active)
                            ?: SessionIdentity.LoggedOut
                    }
                    state.lastAppliedToken = readToken
                    if (digest == null) {
                        val hadActive = state.activeIdentity != null || state.activeDigest != null
                        state.activeDigest = null
                        state.activeIdentity = null
                        if (hadActive) generationChanged = true
                        SessionIdentity.LoggedOut
                    } else if (state.activeDigest == digest && state.activeIdentity != null) {
                        SessionIdentity.Active(state.activeIdentity!!)
                    } else {
                        val hadActive = state.activeIdentity != null
                        val generation = ++nextSessionIdentityGeneration
                        val identity = "session-$generation"
                        state.activeDigest = digest
                        state.activeIdentity = identity
                        if (hadActive) generationChanged = true
                        SessionIdentity.Active(identity)
                    }
                }
                if (generationChanged) {
                    bumpSessionGeneration(serverId)
                }
                DomainResult.Success(resolved)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                // 不透出 error.message：JsonDecodingException 等异常消息可能包含 emby.servers 原始配置。
                DomainResult.Failure(
                    DomainError.StorageFailure(
                        message = "Failed to read session identity.",
                        cause = error::class.simpleName,
                    ),
                )
            }
        }
}
