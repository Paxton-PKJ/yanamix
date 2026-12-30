package me.paxton.yanamix.data.server

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * Shared consistency boundary between multi-store local session mutations in [RealServerRepository]
 * (`tokenStore` + `emby.servers` writes and rollbacks) and concurrent session readers
 * ([me.paxton.yanamix.data.media.readStoredSession], [me.paxton.yanamix.data.image.ServerTokenResolver]).
 *
 * - **Steady-state reads are lock-free**: when no mutation is active, [readConsistent] only performs
 *   volatile reads (zero mutex acquisitions, zero allocations, zero extra cancellation checkpoints).
 * - **No busy-waiting**: if a mutation is in progress (e.g. token B written, `emby.servers` not yet
 *   published or rolling back), readers suspend cleanly on [activeMutation] until the local commit
 *   or rollback completes.
 * - **No torn snapshots**: if a mutation starts or completes while a reader is mid-read, the epoch
 *   check detects it, awaits any active barrier, and retries so readers never pair record A with
 *   token B.
 * - **Re-entrant & never held across network**: [withMutation] tracks [activeDepth] and only wraps
 *   local storage commits/rollbacks inside [RealServerRepository].
 */
internal class ServerSessionConsistencyGuard {
    private val stateMutex = Mutex()
    private var activeDepth = 0

    @Volatile
    private var activeMutation: CompletableDeferred<Unit>? = null

    @Volatile
    private var completedEpoch = 0L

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
