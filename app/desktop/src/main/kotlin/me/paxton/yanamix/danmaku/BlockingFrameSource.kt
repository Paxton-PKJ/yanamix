package me.paxton.yanamix.danmaku

import java.util.concurrent.CancellationException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import me.paxton.yanamix.danmaku.ui.DanmakuFrameSource
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal interface BlockingFramePulse : AutoCloseable {
    fun awaitPulse(): Long
}

/** Owns a blocking display wait on one daemon thread. Native waits need not be
 * interruptible: cancellation and close detach callers immediately, while the
 * driver is released on its owning thread after the wait returns.
 */
internal class BlockingFrameSource(
    private val createDriver: () -> BlockingFramePulse,
    private val onFailure: (Throwable) -> Unit,
) : DanmakuFrameSource, AutoCloseable {
    private val lock = Any()
    private val pending = ArrayList<CancellableContinuation<Unit>>()
    private var latestPulse = 0L
    private var closed = false
    private var failure: Throwable? = null
    private var worker: Thread? = null

    override suspend fun withFrameNanos(onFrame: (Long) -> Unit) {
        suspendCancellableCoroutine<Unit> { continuation ->
            synchronized(lock) {
                if (closed) {
                    continuation.cancel(CancellationException("Display frame source closed"))
                } else if (failure != null) {
                    continuation.resumeWithException(checkNotNull(failure))
                } else if (continuation.isActive) {
                    pending.add(continuation)
                    continuation.invokeOnCancellation { synchronized(lock) { pending.remove(continuation) } }
                    if (worker == null && pending.isNotEmpty()) {
                        worker = Thread(::work, "yanamix-danmaku-display-pulse").apply {
                            isDaemon = true
                            start()
                        }
                    }
                }
            }
        }
        val time = synchronized(lock) {
            if (closed) throw CancellationException("Display frame source closed")
            failure?.let { throw it }
            latestPulse
        }
        // The suspended Host coroutine restores its UI dispatcher before touching state.
        // Read the newest observed pulse now: a delayed UI must not replay an old pulse.
        onFrame(time)
    }

    private fun work() {
        var driver: BlockingFramePulse? = null
        try {
            while (!synchronized(lock) { closed }) {
                val activeDriver = driver ?: createDriver().also { driver = it }
                val time = activeDriver.awaitPulse()
                val deliver = synchronized(lock) {
                    latestPulse = time
                    if (closed) emptyList() else pending.toList().also { pending.clear() }
                }
                deliver.forEach { if (it.isActive) it.resume(Unit) }
            }
        } catch (cause: Throwable) {
            val (affected, report) = synchronized(lock) {
                val activeAtFailure = !closed
                if (activeAtFailure) failure = cause
                (pending.toList() to activeAtFailure).also { pending.clear() }
            }
            try {
                if (report) onFailure(cause)
            } finally {
                affected.forEach { if (it.isActive) it.resumeWithException(cause) }
            }
        } finally {
            try { driver?.close() } catch (cause: Throwable) { onFailure(cause) }
        }
    }

    override fun close() {
        val affected = synchronized(lock) {
            if (closed) return
            closed = true
            pending.toList().also { pending.clear() }
        }
        affected.forEach { it.cancel(CancellationException("Display frame source closed")) }
    }
}
