package me.paxton.yanamix.platform.android

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.network.NetworkType

class AndroidNetworkMonitorTest {
    @Test
    fun seedsInitialStateFromActiveNetworkAndTransitionsOfflineOnLossThenOnlineOnReconnect() {
        val registrar = FakeRegistrar(
            initialNetwork = "wifi-1" to AndroidNetworkCapabilitiesSnapshot(
                hasInternet = true,
                type = NetworkType.Wifi,
            ),
        )
        val monitor = AndroidNetworkMonitor(registrar)
        try {
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)

            val receiver = assertNotNull(registrar.receiver)
            // Callback confirms initial network, then drops it.
            receiver.onAvailable("wifi-1")
            receiver.onCapabilitiesChanged(
                "wifi-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Wifi),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)

            receiver.onLost("wifi-1")
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)

            // Reconnect on cellular: onAvailable alone does not claim internet until capabilities arrive.
            receiver.onAvailable("cell-1")
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)

            receiver.onCapabilitiesChanged(
                "cell-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Cellular),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Cellular), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun seedsOfflineWhenNoInitialActiveNetworkOrNoInternetCapability() {
        val offlineMonitor = AndroidNetworkMonitor(FakeRegistrar(initialNetwork = null))
        try {
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), offlineMonitor.state.value)
        } finally {
            offlineMonitor.close()
        }

        val noInternetMonitor = AndroidNetworkMonitor(
            FakeRegistrar(
                initialNetwork = "wifi-local" to AndroidNetworkCapabilitiesSnapshot(
                    hasInternet = false,
                    type = NetworkType.Wifi,
                ),
            ),
        )
        try {
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), noInternetMonitor.state.value)
        } finally {
            noInternetMonitor.close()
        }
    }

    @Test
    fun handoverSequenceKeepsOnlineWhenReplacementArrivesBeforeOldNetworkIsLost() {
        val registrar = FakeRegistrar(
            initialNetwork = "wifi-1" to AndroidNetworkCapabilitiesSnapshot(
                hasInternet = true,
                type = NetworkType.Wifi,
            ),
        )
        val monitor = AndroidNetworkMonitor(registrar)
        try {
            val receiver = assertNotNull(registrar.receiver)
            receiver.onAvailable("wifi-1")
            receiver.onCapabilitiesChanged(
                "wifi-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Wifi),
            )

            // Cellular arrives before Wi-Fi is lost.
            receiver.onAvailable("cell-1")
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)

            receiver.onCapabilitiesChanged(
                "cell-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Cellular),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Cellular), monitor.state.value)

            // Losing Wi-Fi must not emit a false offline state while cellular is active.
            receiver.onLost("wifi-1")
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Cellular), monitor.state.value)

            // Losing cellular drops the last active network and transitions offline.
            receiver.onLost("cell-1")
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun defaultNetworkSwitchEvictsSupersededNetworkWithoutOldOnLostAndAllowsReconnectEdge() {
        val registrar = FakeRegistrar(initialNetwork = null)
        val monitor = AndroidNetworkMonitor(registrar)
        try {
            val receiver = assertNotNull(registrar.receiver)
            // Wi-Fi becomes the initial default network with internet.
            receiver.onAvailable("wifi-1")
            receiver.onCapabilitiesChanged(
                "wifi-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Wifi),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)

            // Default network switches to cellular; per registerDefaultNetworkCallback semantics,
            // Android does not send onLost("wifi-1").
            receiver.onAvailable("cell-1")
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)

            receiver.onCapabilitiesChanged(
                "cell-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Cellular),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Cellular), monitor.state.value)

            // Only the last default network receives onLost; state must transition offline
            // instead of remaining falsely online from the superseded Wi-Fi entry.
            receiver.onLost("cell-1")
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)

            // Subsequent reconnect must emit a real false -> true edge so sync backoff resets.
            receiver.onAvailable("wifi-2")
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)
            receiver.onCapabilitiesChanged(
                "wifi-2",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Wifi),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun defaultNetworkSwitchToNoInternetOrLostBeforeCapabilitiesDoesNotFallBackToOldNetwork() {
        val registrar = FakeRegistrar(initialNetwork = null)
        val monitor = AndroidNetworkMonitor(registrar)
        try {
            val receiver = assertNotNull(registrar.receiver)
            receiver.onAvailable("wifi-1")
            receiver.onCapabilitiesChanged(
                "wifi-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Wifi),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)

            // New default network takes over with hasInternet = false (no onLost for wifi-1).
            receiver.onAvailable("cell-1")
            receiver.onCapabilitiesChanged(
                "cell-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = false, type = NetworkType.Cellular),
            )
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)

            // Recover to online on cell-1, then switch to wifi-2 which is lost before capabilities arrive.
            receiver.onCapabilitiesChanged(
                "cell-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Cellular),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Cellular), monitor.state.value)

            receiver.onAvailable("wifi-2")
            receiver.onLost("wifi-2")
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun outOfOrderCapabilitiesBeforeOnAvailableIsPreserved() {
        val registrar = FakeRegistrar(initialNetwork = null)
        val monitor = AndroidNetworkMonitor(registrar)
        try {
            val receiver = assertNotNull(registrar.receiver)
            receiver.onCapabilitiesChanged(
                "eth-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Ethernet),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Ethernet), monitor.state.value)

            // Late onAvailable for the same handle must not clobber already-observed capabilities.
            receiver.onAvailable("eth-1")
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Ethernet), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun outOfOrderOldLostBeforeNewCapabilitiesEmitsOfflineThenOnlineEdge() {
        val registrar = FakeRegistrar(
            initialNetwork = "wifi-1" to AndroidNetworkCapabilitiesSnapshot(
                hasInternet = true,
                type = NetworkType.Wifi,
            ),
        )
        val monitor = AndroidNetworkMonitor(registrar)
        try {
            val receiver = assertNotNull(registrar.receiver)
            receiver.onAvailable("wifi-1")
            receiver.onAvailable("cell-1")
            receiver.onLost("wifi-1")

            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)

            receiver.onCapabilitiesChanged(
                "cell-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Cellular),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Cellular), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun staleInitialSeedIsEvictedWhenFirstCallbackReportsDifferentNetwork() {
        val registrar = FakeRegistrar(
            initialNetwork = "stale-wifi" to AndroidNetworkCapabilitiesSnapshot(
                hasInternet = true,
                type = NetworkType.Wifi,
            ),
        )
        val monitor = AndroidNetworkMonitor(registrar)
        try {
            val receiver = assertNotNull(registrar.receiver)
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)

            // First callback reports a different network than the pre-registration seed.
            receiver.onAvailable("cell-2")
            receiver.onCapabilitiesChanged(
                "cell-2",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Cellular),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Cellular), monitor.state.value)

            // Dropping cell-2 must transition offline instead of falling back to the stale seed.
            receiver.onLost("cell-2")
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun capabilityDropAndRecoveryWithoutOnLostTransitionsOfflineThenOnline() {
        val registrar = FakeRegistrar(initialNetwork = null)
        val monitor = AndroidNetworkMonitor(registrar)
        try {
            val receiver = assertNotNull(registrar.receiver)
            receiver.onAvailable("wifi-1")
            receiver.onCapabilitiesChanged(
                "wifi-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Wifi),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)

            receiver.onCapabilitiesChanged(
                "wifi-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = false, type = NetworkType.Wifi),
            )
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)

            receiver.onCapabilitiesChanged(
                "wifi-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Wifi),
            )
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun onLostForUnknownHandleDoesNotDisturbActiveNetwork() {
        val registrar = FakeRegistrar(initialNetwork = null)
        val monitor = AndroidNetworkMonitor(registrar)
        try {
            val receiver = assertNotNull(registrar.receiver)
            receiver.onAvailable("wifi-1")
            receiver.onCapabilitiesChanged(
                "wifi-1",
                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Wifi),
            )

            receiver.onLost("stale-unknown")
            assertEquals(NetworkState(isOnline = true, type = NetworkType.Wifi), monitor.state.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun closeIsIdempotentAndIgnoresLateCallbacks() {
        val registrar = FakeRegistrar(initialNetwork = null)
        val monitor = AndroidNetworkMonitor(registrar)
        val receiver = assertNotNull(registrar.receiver)

        monitor.close()
        monitor.close()
        assertEquals(1, registrar.unregisterCount)

        receiver.onAvailable("wifi-late")
        receiver.onCapabilitiesChanged(
            "wifi-late",
            AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Wifi),
        )
        assertFalse(monitor.state.value.isOnline)
    }

    @Test
    fun concurrentCallbacksMaintainConsistentState() {
        val registrar = FakeRegistrar(initialNetwork = null)
        val monitor = AndroidNetworkMonitor(registrar)
        val receiver = assertNotNull(registrar.receiver)
        val executor = Executors.newFixedThreadPool(4)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(4)
        try {
            repeat(4) { worker ->
                executor.submit {
                    try {
                        startLatch.await()
                        repeat(200) { i ->
                            val handle = "net-$worker-$i"
                            receiver.onAvailable(handle)
                            receiver.onCapabilitiesChanged(
                                handle,
                                AndroidNetworkCapabilitiesSnapshot(hasInternet = true, type = NetworkType.Wifi),
                            )
                            receiver.onLost(handle)
                        }
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            startLatch.countDown()
            assertTrue(doneLatch.await(10, TimeUnit.SECONDS))
            assertEquals(NetworkState(isOnline = false, type = NetworkType.Offline), monitor.state.value)
        } finally {
            executor.shutdownNow()
            monitor.close()
        }
    }

    private class FakeRegistrar(
        private val initialNetwork: Pair<Any, AndroidNetworkCapabilitiesSnapshot>?,
    ) : AndroidNetworkCallbackRegistrar {
        var receiver: AndroidNetworkCallbackReceiver? = null
        var unregisterCount: Int = 0

        override fun readInitialNetwork(): Pair<Any, AndroidNetworkCapabilitiesSnapshot>? = initialNetwork

        override fun register(receiver: AndroidNetworkCallbackReceiver): () -> Unit {
            this.receiver = receiver
            return { unregisterCount++ }
        }
    }
}
