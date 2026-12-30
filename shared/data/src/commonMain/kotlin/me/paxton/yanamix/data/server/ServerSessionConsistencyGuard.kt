package me.paxton.yanamix.data.server

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * Shared consistency boundary between multi-store local session mutations in [RealServerRepository]
 * (`tokenStore` + `emby.servers` writes and rollbacks) and concurrent session readers
 * ([me.paxton.yanamix.data.media.readStoredSession], [me.paxton.yanamix.data.image.ServerTokenResolver]).
 *
 * - **Lock-free fast path after obtaining the guard**: once a caller holds the guard instance
 *   (e.g. cached as a field on [RealServerRepository] / [me.paxton.yanamix.data.image.ServerTokenResolver]),
 *   [readConsistent] and [isSessionUnconfirmed] perform only volatile reads when no mutation is active
 *   (zero mutex acquisitions, zero allocations, zero extra cancellation checkpoints). Note that
 *   top-level callers such as [me.paxton.yanamix.data.media.readStoredSession] still pay the
 *   platform registry's `synchronized` weak-identity lookup in [serverSessionConsistencyGuardFor]
 *   on each call.
 * - **No busy-waiting**: if a mutation is in progress (e.g. token B written, `emby.servers` not yet
 *   published or rolling back), readers suspend cleanly on [activeMutation] until the local commit
 *   or rollback completes.
 * - **No torn snapshots**: if a mutation starts or completes while a reader is mid-read, the epoch
 *   check detects it, awaits any active barrier, and retries so readers never pair record A with
 *   token B.
 * - **Unconfirmed rollback quarantine**: if a multi-store rollback fails to confirm that
 *   `emby.servers` and `tokenStore` are consistent for a server, [markSessionUnconfirmed] quarantines
 *   that server before [withMutation] releases waiting readers. Affected readers treat the session
 *   as explicitly unavailable until a subsequent clean login/logout/delete calls [markSessionConfirmed];
 *   other servers remain unaffected.
 * - **Re-entrant & never held across network**: [withMutation] tracks [activeDepth] and only wraps
 *   local storage commits/rollbacks inside [RealServerRepository].
 */
internal class ServerSessionConsistencyGuard {
    /**
     * Per-[SettingsStore] local storage serialization lock shared by all [RealServerRepository]
     * instances backed by the same [SettingsStore], preventing cross-instance interleaved mutations
     * while keeping all network calls outside the lock.
     */
    val storageMutex = Mutex()
    private val stateMutex = Mutex()
    private var activeDepth = 0

    @Volatile
    private var activeMutation: CompletableDeferred<Unit>? = null

    @Volatile
    private var completedEpoch = 0L

    @Volatile
    private var unconfirmedServerIds: Set<String> = emptySet()

    suspend fun <T> withMutation(block: suspend () -> T): T {
        withContext(NonCancellable) {
            stateMutex.withLock {
                activeDepth += 1
                if (activeMutation == null) {
                    activeMutation = CompletableDeferred()
                }
                completedEpoch += 1L
            }
        }
        try {
            return block()
        } finally {
            withContext(NonCancellable) {
                var toComplete: CompletableDeferred<Unit>? = null
                stateMutex.withLock {
                    activeDepth -= 1
                    completedEpoch += 1L
                    if (activeDepth == 0) {
                        toComplete = activeMutation
                        activeMutation = null
                    }
                }
                toComplete?.complete(Unit)
            }
        }
    }

    suspend fun markSessionUnconfirmed(serverId: ServerId) {
        withContext(NonCancellable) {
            stateMutex.withLock {
                unconfirmedServerIds = unconfirmedServerIds + serverId.value
                completedEpoch += 1L
            }
        }
    }

    suspend fun markSessionConfirmed(serverId: ServerId) {
        withContext(NonCancellable) {
            stateMutex.withLock {
                if (serverId.value in unconfirmedServerIds) {
                    unconfirmedServerIds = unconfirmedServerIds - serverId.value
                    completedEpoch += 1L
                }
            }
        }
    }

    fun isSessionUnconfirmed(serverId: ServerId): Boolean = serverId.value in unconfirmedServerIds

    fun isSessionUnconfirmed(serverId: String): Boolean = serverId in unconfirmedServerIds

    suspend inline fun <T> readConsistent(crossinline block: suspend () -> T): T {
        while (true) {
            currentActiveMutation()?.let { barrier ->
                barrier.await()
                continue
            }
            val epochBefore = currentEpoch()
            currentActiveMutation()?.let { barrier ->
                barrier.await()
                continue
            }
            val result = block()
            currentActiveMutation()?.let { barrier ->
                barrier.await()
                continue
            }
            if (currentEpoch() != epochBefore) {
                continue
            }
            return result
        }
    }

    @PublishedApi
    internal fun currentActiveMutation(): CompletableDeferred<Unit>? = activeMutation

    @PublishedApi
    internal fun currentEpoch(): Long = completedEpoch
}

internal expect fun serverSessionConsistencyGuardFor(settingsStore: SettingsStore): ServerSessionConsistencyGuard
