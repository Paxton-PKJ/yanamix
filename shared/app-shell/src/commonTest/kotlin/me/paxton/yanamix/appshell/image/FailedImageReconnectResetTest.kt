package me.paxton.yanamix.appshell.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.network.NetworkType
import me.paxton.yanamix.ui.foundation.image.FailedImageRegistry
import me.paxton.yanamix.ui.foundation.image.ImageDecodeClass
import me.paxton.yanamix.ui.foundation.image.ImageRequestIdentity

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FailedImageReconnectResetTest {
    private val failureKey = ImageRequestIdentity.authenticated(
        url = "https://emby.example.test/Items/movie-1/Images/Primary",
        serverId = "server-1",
        userId = "user-1",
        decodeClass = ImageDecodeClass.Constrained,
    ).failureKey

    @Test
    fun offlineToOnlineTransitionClearsFailedImageRegistry() = runTest {
        val networkStates = MutableStateFlow(NetworkState(isOnline = true, type = NetworkType.Wifi))
        val registry = FailedImageRegistry()
        markGivenUp(registry)

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            clearFailedImagesOnReconnect(networkStates, registry)
        }

        // 初始在线不清理
        assertTrue(registry.isGivenUp(failureKey))

        // 在线 -> 离线不清理
        networkStates.value = NetworkState(isOnline = false, type = NetworkType.Offline)
        assertTrue(registry.isGivenUp(failureKey))

        // 离线 -> 在线触发 clearAll()
        networkStates.value = NetworkState(isOnline = true, type = NetworkType.Wifi)
        assertEquals(0, registry.count(failureKey))
        assertFalse(registry.isGivenUp(failureKey))

        job.cancel()
    }

    @Test
    fun initialOnlineAndRepeatedOnlineEmissionsDoNotClearFailedImageRegistry() = runTest {
        val networkStates = MutableStateFlow(NetworkState(isOnline = true, type = NetworkType.Wifi))
        val registry = FailedImageRegistry()
        markGivenUp(registry)

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            clearFailedImagesOnReconnect(networkStates, registry)
        }

        val initialFailureCount = registry.count(failureKey)
        assertTrue(registry.isGivenUp(failureKey))
        networkStates.value = NetworkState(isOnline = true, type = NetworkType.Cellular)
        assertTrue(registry.isGivenUp(failureKey))
        networkStates.value = NetworkState(isOnline = true, type = NetworkType.Ethernet)
        assertTrue(registry.isGivenUp(failureKey))
        assertEquals(initialFailureCount, registry.count(failureKey))

        job.cancel()
    }

    @Test
    fun initialOfflineThenOnlineClearsFailedImageRegistry() = runTest {
        val networkStates = MutableStateFlow(NetworkState(isOnline = false, type = NetworkType.Offline))
        val registry = FailedImageRegistry()
        markGivenUp(registry)

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            clearFailedImagesOnReconnect(networkStates, registry)
        }

        assertTrue(registry.isGivenUp(failureKey))
        networkStates.value = NetworkState(isOnline = false, type = NetworkType.Unknown)
        assertTrue(registry.isGivenUp(failureKey))

        networkStates.value = NetworkState(isOnline = true, type = NetworkType.Wifi)
        assertEquals(0, registry.count(failureKey))
        assertFalse(registry.isGivenUp(failureKey))

        job.cancel()
    }

    @Test
    fun repeatedReconnectCyclesEachClearNewlyFailedImagesWithoutLoopingOnline() = runTest {
        val networkStates = MutableStateFlow(NetworkState(isOnline = true, type = NetworkType.Wifi))
        val registry = FailedImageRegistry()
        markGivenUp(registry)

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            clearFailedImagesOnReconnect(networkStates, registry)
        }

        networkStates.value = NetworkState(isOnline = false, type = NetworkType.Offline)
        networkStates.value = NetworkState(isOnline = true, type = NetworkType.Wifi)
        assertFalse(registry.isGivenUp(failureKey))

        // 在线期间永久失效链接再次耗尽重试，不应在在线态被反复清空
        markGivenUp(registry)
        networkStates.value = NetworkState(isOnline = true, type = NetworkType.Cellular)
        assertTrue(registry.isGivenUp(failureKey))

        // 下一次真正的断网重连再次清空
        networkStates.value = NetworkState(isOnline = false, type = NetworkType.Offline)
        networkStates.value = NetworkState(isOnline = true, type = NetworkType.Wifi)
        assertFalse(registry.isGivenUp(failureKey))

        job.cancel()
    }

    private fun markGivenUp(registry: FailedImageRegistry) {
        while (!registry.isGivenUp(failureKey)) {
            registry.increment(failureKey)
        }
    }
}
