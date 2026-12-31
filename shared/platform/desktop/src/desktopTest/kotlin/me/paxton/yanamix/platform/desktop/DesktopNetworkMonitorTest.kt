package me.paxton.yanamix.platform.desktop

import java.net.InetAddress
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.network.NetworkType

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopNetworkMonitorTest {
    @Test
    fun returnsOfflineWhenInterfaceEnumerationReturnsNull() = runTest {
        val monitor = DesktopNetworkMonitor(
            logger = RecordingLogger(),
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            interfaceProvider = { null },
        )
        try {
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun returnsOfflineAndLogsWhenInterfaceEnumerationThrowsSocketException() = runTest {
        val logger = RecordingLogger()
        val monitor = DesktopNetworkMonitor(
            logger = logger,
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            interfaceProvider = { throw SocketException("adapter reset") },
        )
        try {
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)
            assertTrue(
                logger.entries.any { it.level == LogLevel.Warning && it.tag == "DesktopNetworkMonitor" && it.cause is SocketException },
                "SocketException during interface enumeration should be logged as a warning.",
            )
        } finally {
            monitor.close()
        }
    }

    @Test
    fun treatsVirtualLoopbackAddresslessAndLinkLocalInterfacesAsOffline() = runTest {
        val monitor = DesktopNetworkMonitor(
            logger = RecordingLogger(),
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            interfaceProvider = {
                sequenceOf(
                    FakeNetworkInterface(
                        isUp = true,
                        isLoopback = false,
                        isVirtual = true,
                        addresses = listOf(InetAddress.getByName("192.168.1.20")),
                    ),
                    FakeNetworkInterface(
                        isUp = true,
                        isLoopback = true,
                        isVirtual = false,
                        addresses = listOf(InetAddress.getByName("127.0.0.1")),
                    ),
                    FakeNetworkInterface(
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        addresses = emptyList(),
                    ),
                    FakeNetworkInterface(
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        addresses = listOf(
                            InetAddress.getByName("169.254.10.20"),
                            InetAddress.getByName("fe80::1"),
                            InetAddress.getByName("0.0.0.0"),
                        ),
                    ),
                )
            },
        )
        try {
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun skipsInterfaceThrowingSocketExceptionAndReportsOnlineForHealthySibling() = runTest {
        val logger = RecordingLogger()
        val failingInterface = object : NetworkInterfaceSnapshot {
            override val isUp: Boolean
                get() = throw SocketException("interface vanished")
            override val isLoopback: Boolean = false
            override val isVirtual: Boolean = false
            override val inetAddresses: Sequence<InetAddress> = emptySequence()
        }
        val healthyInterface = FakeNetworkInterface(
            isUp = true,
            isLoopback = false,
            isVirtual = false,
            addresses = listOf(InetAddress.getByName("192.168.1.42")),
        )
        val monitor = DesktopNetworkMonitor(
            logger = logger,
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            interfaceProvider = { sequenceOf(failingInterface, healthyInterface) },
        )
        try {
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Other), monitor.state.value)
            assertTrue(
                logger.entries.any { it.level == LogLevel.Warning && it.cause is SocketException },
                "Property read SocketException should be logged while continuing to inspect other interfaces.",
            )
        } finally {
            monitor.close()
        }
    }

    @Test
    fun continuesPollingAndRecoversAfterTransientSocketException() = runTest {
        val logger = RecordingLogger()
        var pollCount = 0
        val monitor = DesktopNetworkMonitor(
            logger = logger,
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            interfaceProvider = {
                pollCount++
                when (pollCount) {
                    1 -> throw SocketException("startup transient failure")
                    2 -> throw SocketException("second poll transient failure")
                    else -> sequenceOf(
                        FakeNetworkInterface(
                            isUp = true,
                            isLoopback = false,
                            isVirtual = false,
                            addresses = listOf(InetAddress.getByName("10.0.0.15")),
                        ),
                    )
                }
            },
        )
        try {
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)
            assertEquals(2, pollCount)

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Other), monitor.state.value)
            assertEquals(3, pollCount)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun monitorScopeLogsUncaughtFailureAndClosesCleanlyOnCancellation() = runTest {
        val logger = RecordingLogger()
        val monitor = DesktopNetworkMonitor(
            logger = logger,
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            interfaceProvider = { emptySequence() },
        )
        val siblingCancelled = CompletableDeferred<Unit>()
        val siblingStarted = CompletableDeferred<Unit>()
        try {
            monitor.monitorScope.launch {
                siblingStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    siblingCancelled.complete(Unit)
                }
            }
            monitor.monitorScope.launch {
                throw IllegalStateException("boom in monitorScope")
            }
            runCurrent()

            assertTrue(siblingStarted.isCompleted)
            assertFalse(siblingCancelled.isCompleted, "Sibling coroutine must stay active on SupervisorJob scope.")
            assertTrue(
                logger.entries.any {
                    it.level == LogLevel.Error &&
                        it.tag == "DesktopNetworkMonitor" &&
                        it.cause is IllegalStateException
                },
                "Uncaught failure on monitorScope must be logged via AppLogger.",
            )

            val errorsBeforeClose = logger.entries.count { it.level == LogLevel.Error }
            monitor.close()
            runCurrent()
            assertTrue(siblingCancelled.isCompleted, "close() must cancel active coroutines cleanly.")
            assertEquals(
                errorsBeforeClose,
                logger.entries.count { it.level == LogLevel.Error },
                "CancellationException from close() must not be logged as an error.",
            )
            assertFalse(logger.entries.any { it.cause is CancellationException })
        } finally {
            monitor.close()
        }
    }

    private class FakeNetworkInterface(
        override val isUp: Boolean,
        override val isLoopback: Boolean,
        override val isVirtual: Boolean,
        addresses: List<InetAddress>,
    ) : NetworkInterfaceSnapshot {
        override val inetAddresses: Sequence<InetAddress> = addresses.asSequence()
    }

    private data class RecordedLog(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    private class RecordingLogger : AppLogger {
        val entries = CopyOnWriteArrayList<RecordedLog>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries += RecordedLog(level, tag, message, cause, context)
        }
    }
}
