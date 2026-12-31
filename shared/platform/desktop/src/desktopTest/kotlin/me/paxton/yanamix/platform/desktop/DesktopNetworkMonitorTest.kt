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
            override val name: String = "eth0"
            override val displayName: String = "Ethernet"
            override val isUp: Boolean
                get() = throw SocketException("interface vanished")
            override val isLoopback: Boolean = false
            override val isVirtual: Boolean = false
            override val isPointToPoint: Boolean = false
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

    @Test
    fun excludesDockerWslVmHostOnlyAndVirtualTunnelAdaptersWhenNoPhysicalAdapterIsUp() = runTest {
        val monitor = DesktopNetworkMonitor(
            logger = RecordingLogger(),
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            interfaceProvider = {
                sequenceOf(
                    FakeNetworkInterface(
                        name = "docker0",
                        displayName = "docker0",
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        addresses = listOf(InetAddress.getByName("172.17.0.1")),
                    ),
                    FakeNetworkInterface(
                        name = "br-9f8e7d6c5b4a",
                        displayName = "br-9f8e7d6c5b4a",
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        addresses = listOf(InetAddress.getByName("172.18.0.1")),
                    ),
                    FakeNetworkInterface(
                        name = "veth1a2b3c4",
                        displayName = "veth1a2b3c4",
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        addresses = listOf(InetAddress.getByName("172.18.0.2")),
                    ),
                    FakeNetworkInterface(
                        name = "eth3",
                        displayName = "vEthernet (WSL (Hyper-V firewall))",
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        addresses = listOf(InetAddress.getByName("172.24.16.1")),
                    ),
                    FakeNetworkInterface(
                        name = "vboxnet0",
                        displayName = "VirtualBox Host-Only Ethernet Adapter",
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        addresses = listOf(InetAddress.getByName("192.168.56.1")),
                    ),
                    FakeNetworkInterface(
                        name = "vmnet8",
                        displayName = "VMware Virtual Ethernet Adapter for VMnet8",
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        addresses = listOf(InetAddress.getByName("192.168.184.1")),
                    ),
                    FakeNetworkInterface(
                        name = "virbr0",
                        displayName = "virbr0",
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        addresses = listOf(InetAddress.getByName("192.168.122.1")),
                    ),
                    FakeNetworkInterface(
                        name = "utun0",
                        displayName = "utun0",
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        isPointToPoint = true,
                        addresses = listOf(InetAddress.getByName("10.8.0.2")),
                    ),
                    FakeNetworkInterface(
                        name = "wg0",
                        displayName = "WireGuard Tunnel",
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        isPointToPoint = true,
                        addresses = listOf(InetAddress.getByName("10.66.66.2")),
                    ),
                    FakeNetworkInterface(
                        name = "tun0",
                        displayName = "tun0",
                        isUp = false,
                        isLoopback = false,
                        isVirtual = false,
                        isPointToPoint = true,
                        addresses = listOf(InetAddress.getByName("10.9.0.2")),
                    ),
                    FakeNetworkInterface(
                        name = "net4",
                        displayName = "Teredo Tunneling Pseudo-Interface",
                        isUp = true,
                        isLoopback = false,
                        isVirtual = false,
                        isPointToPoint = true,
                        addresses = listOf(InetAddress.getByName("2001:0:9d38:6abd:1::1")),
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
    fun emitsOfflineToOnlineTransitionWhenPhysicalAdapterDropsAndReturnsAlongsideVirtualAdapters() = runTest {
        val dockerAdapter = FakeNetworkInterface(
            name = "docker0",
            displayName = "docker0",
            isUp = true,
            isLoopback = false,
            isVirtual = false,
            addresses = listOf(InetAddress.getByName("172.17.0.1")),
        )
        val wslAdapter = FakeNetworkInterface(
            name = "eth2",
            displayName = "Hyper-V Virtual Ethernet Adapter",
            isUp = true,
            isLoopback = false,
            isVirtual = false,
            addresses = listOf(InetAddress.getByName("172.25.0.1")),
        )
        val physicalWifi = FakeNetworkInterface(
            name = "wlan0",
            displayName = "Intel(R) Wi-Fi 6E AX211 160MHz",
            isUp = true,
            isLoopback = false,
            isVirtual = false,
            addresses = listOf(InetAddress.getByName("192.168.1.50")),
        )
        var physicalConnected = true
        val monitor = DesktopNetworkMonitor(
            logger = RecordingLogger(),
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            interfaceProvider = {
                if (physicalConnected) {
                    sequenceOf(dockerAdapter, wslAdapter, physicalWifi)
                } else {
                    sequenceOf(dockerAdapter, wslAdapter)
                }
            },
        )
        try {
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Other), monitor.state.value)

            physicalConnected = false
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)

            physicalConnected = true
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Other), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun keepsRealEthernetWifiAndActiveRoutedPointToPointInterfacesOnline() = runTest {
        val candidates = listOf(
            FakeNetworkInterface(
                name = "enp3s0",
                displayName = "Intel(R) Ethernet Connection (14) I219-V",
                isUp = true,
                isLoopback = false,
                isVirtual = false,
                addresses = listOf(InetAddress.getByName("192.168.10.25")),
            ),
            FakeNetworkInterface(
                name = "wlo1",
                displayName = "Wi-Fi",
                isUp = true,
                isLoopback = false,
                isVirtual = false,
                addresses = listOf(InetAddress.getByName("10.0.1.12")),
            ),
            FakeNetworkInterface(
                name = "ppp0",
                displayName = "PPPoE Uplink",
                isUp = true,
                isLoopback = false,
                isVirtual = false,
                isPointToPoint = true,
                addresses = listOf(InetAddress.getByName("203.0.113.10")),
            ),
        )
        candidates.forEach { adapter ->
            val monitor = DesktopNetworkMonitor(
                logger = RecordingLogger(),
                pollIntervalMs = 1_000L,
                dispatcher = StandardTestDispatcher(testScheduler),
                interfaceProvider = { sequenceOf(adapter) },
            )
            try {
                assertEquals(
                    NetworkState(isOnline = true, type = NetworkType.Other),
                    monitor.state.value,
                    "Expected real adapter ${adapter.name} (${adapter.displayName}) to report online.",
                )
            } finally {
                monitor.close()
            }
        }
    }

    private class FakeNetworkInterface(
        override val isUp: Boolean,
        override val isLoopback: Boolean,
        override val isVirtual: Boolean,
        addresses: List<InetAddress>,
        override val name: String? = "eth0",
        override val displayName: String? = "Ethernet",
        override val isPointToPoint: Boolean = false,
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
