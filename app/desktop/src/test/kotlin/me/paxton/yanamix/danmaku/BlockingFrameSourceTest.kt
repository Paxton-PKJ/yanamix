package me.paxton.yanamix.danmaku

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.LinkedBlockingQueue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlockingFrameSourceTest {
    @Test
    fun callbackReturnsToCallerThreadAndDriverClosesOnWorker() = runBlocking {
        val caller = Thread.currentThread()
        val owner = AtomicReference<Thread>()
        val released = CountDownLatch(1)
        val nextPulse = CountDownLatch(1)
        val source = BlockingFrameSource({
            owner.set(Thread.currentThread())
            object : BlockingFramePulse {
                private var first = true
                override fun awaitPulse(): Long {
                    if (!first) nextPulse.await()
                    first = false
                    return 123456789L
                }
                override fun close() {
                    assertEquals(owner.get(), Thread.currentThread())
                    released.countDown()
                }
            }
        }, { throw AssertionError(it) })
        try {
            source.withFrameNanos { time ->
                assertEquals(123456789L, time)
                assertEquals(caller, Thread.currentThread())
                assertTrue(owner.get().isDaemon)
            }
        } finally { source.close(); nextPulse.countDown() }
        released.await()
    }

    @Test
    fun delayedCallerConsumesLatestObservedPulseInsteadOfQueuedOldTime() = runBlocking {
        val pulses = LinkedBlockingQueue<Long>()
        val secondWait = CountDownLatch(1)
        val thirdWait = CountDownLatch(1)
        val released = CountDownLatch(1)
        val source = BlockingFrameSource({ object : BlockingFramePulse {
            private var waits = 0
            override fun awaitPulse(): Long {
                waits++
                if (waits == 2) secondWait.countDown()
                if (waits == 3) thirdWait.countDown()
                return pulses.take()
            }
            override fun close() { released.countDown() }
        } }, { throw AssertionError(it) })
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            var observed = 0L
            source.withFrameNanos { observed = it }
            observed
        }
        try {
            pulses.put(8_333_333L); secondWait.await()
            // Keep the caller's event loop blocked until two native pulses were observed.
            pulses.put(16_666_666L); thirdWait.await()
            assertEquals(16_666_666L, result.await())
        } finally { source.close(); pulses.put(25_000_000L) }
        released.await()
    }

    @Test
    fun closeCancelsUiWaitWithoutWaitingForBlockedDriver() = runBlocking {
        val entered = CountDownLatch(1)
        val releaseNative = CountDownLatch(1)
        val closedDriver = CountDownLatch(1)
        val called = AtomicBoolean()
        val source = BlockingFrameSource({ object : BlockingFramePulse {
            override fun awaitPulse(): Long { entered.countDown(); releaseNative.await(); return 1L }
            override fun close() { closedDriver.countDown() }
        } }, { throw AssertionError(it) })
        val job = async(start = CoroutineStart.UNDISPATCHED) { source.withFrameNanos { called.set(true) } }
        entered.await()
        try {
            source.close()
            job.cancelAndJoin()
            assertFalse(called.get())
            // The native gate is still closed here; source.close cannot have joined it.
            assertEquals(1L, releaseNative.count)
        } finally { releaseNative.countDown(); source.close() }
        closedDriver.await()
        assertFalse(called.get())
    }

    @Test
    fun nativeFailureIsReportedAndNeverSilentlyReplaced() = runBlocking {
        val error = IllegalStateException("synthetic DXGI failure")
        val observed = AtomicReference<Throwable>()
        val source = BlockingFrameSource({ object : BlockingFramePulse {
            override fun awaitPulse(): Long = throw error
            override fun close() = Unit
        } }, { observed.set(it) })
        try {
            supervisorScope {
                val first = async(start = CoroutineStart.UNDISPATCHED) { source.withFrameNanos { error("No callback") } }
                assertEquals(error.message, assertFailsWith<IllegalStateException> { first.await() }.message)
            }
            assertEquals(error, observed.get())
            assertEquals(error.message, assertFailsWith<IllegalStateException> { source.withFrameNanos { error("No fallback") } }.message)
        } finally { source.close() }
    }
}
