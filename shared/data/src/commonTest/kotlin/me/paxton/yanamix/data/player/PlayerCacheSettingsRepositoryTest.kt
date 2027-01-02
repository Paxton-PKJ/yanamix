package me.paxton.yanamix.data.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.SettingsStoreEntry

/**
 * 播放缓存设置的持久化与回退。
 *
 * 重点是**未知/损坏值必须回退到平台默认**而不是崩溃或写入非法值：这些数值会直接写进 mpv，
 * 非法值会让缓存行为不可预期。档位用枚举名持久化，因此旧版本残留的未知名必须被安全忽略。
 */
class PlayerCacheSettingsRepositoryTest {

    private class FakeSettingsStore : SettingsStore {
        val values = mutableMapOf<String, String>()
        override suspend fun readString(key: String): String? = values[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = values[key]?.toBooleanStrictOrNull()
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) values.remove(key) else values[key] = value.toString()
        }
    }

    @Test
    fun emptyStoreYieldsPlatformDefaults() = runTest {
        val desktop = RealPlayerCacheSettingsRepository(FakeSettingsStore(), PlayerCacheOptions.Desktop)
        assertEquals(PlayerCacheOptions.Desktop.defaults, desktop.getConfig())

        val mobile = RealPlayerCacheSettingsRepository(FakeSettingsStore(), PlayerCacheOptions.Mobile)
        assertEquals(PlayerCacheOptions.Mobile.defaults, mobile.getConfig())
    }

    @Test
    fun productDefaultsMatchTheAgreedCacheProfile() {
        // 产品明确要求的默认档位：前向 2 分钟 / 前向容量 128 MB / 回退 64 MB / 存内存。
        // 写死期望值，避免后续随手改默认值而无人察觉。
        val defaults = PlayerCacheOptions.Desktop.defaults
        assertEquals(2.minutes, defaults.forwardDuration.duration)
        assertEquals(128L * 1024 * 1024, defaults.forwardCapacity.bytes)
        assertEquals(64L * 1024 * 1024, defaults.backwardCapacity.bytes)
        assertEquals(PlayerCacheStorageChoice.Memory, defaults.storage)
        // 临时文件上限默认 4 GB（仅磁盘模式生效）。
        assertEquals(4L * 1024 * 1024 * 1024, defaults.tempFileLimit.bytes)
    }

    @Test
    fun mobileForwardCapacityIsSmallerThanDesktop() {
        // Android 应用堆有硬上限，桌面没有。前向**容量**是内存占用的实际约束，故移动端更保守；
        // 前向**时长**两端一致（时长本身不决定内存占用，占用由容量兜住）。
        assertEquals(
            true,
            PlayerCacheOptions.Mobile.defaults.forwardCapacity.bytes <
                PlayerCacheOptions.Desktop.defaults.forwardCapacity.bytes,
        )
        assertEquals(
            PlayerCacheOptions.Desktop.defaults.forwardDuration,
            PlayerCacheOptions.Mobile.defaults.forwardDuration,
        )
    }

    @Test
    fun roundTripsEachSetting() = runTest {
        val store = FakeSettingsStore()
        val repository = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)
        val config = PlayerCacheConfig(
            forwardDuration = ForwardCacheDuration.Min8,
            forwardCapacity = ForwardCacheCapacity.Mib1024,
            backwardCapacity = BackwardCacheCapacity.Mib512,
            storage = PlayerCacheStorageChoice.TempFile,
            tempFileLimit = TempFileCacheLimit.Gib8,
        )

        repository.setConfig(config)

        assertEquals(config, repository.getConfig())
    }

    @Test
    fun capacityChoicesSurviveARoundTripThroughDiskStorage() = runTest {
        // 各模式的档位在切走后**必须保留**：用户切去另一模式再切回来，此前选过的值应当还在，
        // 不能被清成默认值。内存容量与临时文件上限都适用。
        val store = FakeSettingsStore()
        val repository = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)
        val memory = PlayerCacheConfig(
            forwardDuration = ForwardCacheDuration.Min4,
            forwardCapacity = ForwardCacheCapacity.Mib512,
            backwardCapacity = BackwardCacheCapacity.Mib256,
            storage = PlayerCacheStorageChoice.Memory,
            tempFileLimit = TempFileCacheLimit.Gib8,
        )
        repository.setConfig(memory)

        repository.setConfig(memory.copy(storage = PlayerCacheStorageChoice.TempFile))
        repository.setConfig(memory.copy(storage = PlayerCacheStorageChoice.Memory))

        assertEquals(memory, repository.getConfig())
    }

    @Test
    fun unknownStoredValuesFallBackToDefaults() = runTest {
        val store = FakeSettingsStore()
        store.values["player.cache.forwardSecs"] = "Min99999"
        store.values["player.cache.forwardCapacity"] = ""
        store.values["player.cache.backwardCapacity"] = "Gib999"
        store.values["player.cache.storage"] = "Floppy"
        store.values["player.cache.tempFileLimit"] = "Tib1"
        val repository = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)

        assertEquals(PlayerCacheOptions.Desktop.defaults, repository.getConfig())
    }

    @Test
    fun legacyKeysFromTheOldCacheModelAreIgnored() = runTest {
        // v1.x 的键存的是"前向字节容量 / 磁盘容量档位"，与新语义不可换算（前向现在是时长，
        // 磁盘现在是存储介质选择）。沿用旧键会把旧值误读成新档位，故新键名独立、旧键一律不读。
        val store = FakeSettingsStore()
        store.values["player.cache.forward"] = "Mib1024"
        store.values["player.cache.backward"] = "Mib512"
        store.values["player.cache.diskLimit"] = "Gib4"
        // v2.0 的布尔开关键同样不再读取（v2.1 换成存储介质枚举）。
        store.values["player.cache.diskEnabled"] = "true"
        val repository = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)

        assertEquals(PlayerCacheOptions.Desktop.defaults, repository.getConfig())
    }

    @Test
    fun everyDeclaredChoiceIsAcceptedOnBothPlatforms() = runTest {
        // 可选档位两端一致（平台差异只落在默认值上），因此任一档位在任一平台都必须被接受——
        // 早期版本按平台收窄可选范围，导致移动端存的值在桌面被判为非法而回退默认，
        // 设置页会显示成"没选中任何项"。这条断言守住该口径不被重新收窄。
        listOf(PlayerCacheOptions.Desktop, PlayerCacheOptions.Mobile).forEach { options ->
            ForwardCacheDuration.entries.forEach { duration ->
                val store = FakeSettingsStore()
                store.values["player.cache.forwardSecs"] = duration.name
                val repository = RealPlayerCacheSettingsRepository(store, options)
                assertEquals(duration, repository.getConfig().forwardDuration, "forward duration $duration was rejected")
            }
            ForwardCacheCapacity.entries.forEach { capacity ->
                val store = FakeSettingsStore()
                store.values["player.cache.forwardCapacity"] = capacity.name
                val repository = RealPlayerCacheSettingsRepository(store, options)
                assertEquals(capacity, repository.getConfig().forwardCapacity, "forward capacity $capacity was rejected")
            }
            BackwardCacheCapacity.entries.forEach { capacity ->
                val store = FakeSettingsStore()
                store.values["player.cache.backwardCapacity"] = capacity.name
                val repository = RealPlayerCacheSettingsRepository(store, options)
                assertEquals(capacity, repository.getConfig().backwardCapacity, "backward capacity $capacity was rejected")
            }
            PlayerCacheStorageChoice.entries.forEach { storage ->
                val store = FakeSettingsStore()
                store.values["player.cache.storage"] = storage.name
                val repository = RealPlayerCacheSettingsRepository(store, options)
                assertEquals(storage, repository.getConfig().storage, "storage $storage was rejected")
            }
            TempFileCacheLimit.entries.forEach { limit ->
                val store = FakeSettingsStore()
                store.values["player.cache.tempFileLimit"] = limit.name
                val repository = RealPlayerCacheSettingsRepository(store, options)
                assertEquals(limit, repository.getConfig().tempFileLimit, "temp file limit $limit was rejected")
            }
        }
    }

    @Test
    fun tempFileLimitLaddersFrom1GibTo8Gib() {
        // 产品要求的档位（1 / 2 / 4 / 8 GB）；写死期望值以免后续随手增删。
        assertEquals(
            listOf(1L, 2L, 4L, 8L).map { it * 1024 * 1024 * 1024 },
            TempFileCacheLimit.entries.map { it.bytes },
        )
    }

    @Test
    fun forwardDurationLaddersFrom30SecondsTo8Minutes() {
        assertEquals(
            listOf(30.seconds, 1.minutes, 2.minutes, 4.minutes, 8.minutes),
            ForwardCacheDuration.entries.map { it.duration },
        )
    }

    @Test
    fun capacityChoicesDoubleFrom64Mib() {
        // 档位阶梯是产品要求（64 MB 起逐档翻倍）；写死期望值以免后续随手增删档位。
        assertEquals(
            listOf(64L, 128L, 256L, 512L, 1024L).map { it * 1024 * 1024 },
            ForwardCacheCapacity.entries.map { it.bytes },
        )
        // 回退方向到 512 MB 为止：它保留的是历史数据，再大的档位没有实际使用场景。
        assertEquals(
            listOf(64L, 128L, 256L, 512L).map { it * 1024 * 1024 },
            BackwardCacheCapacity.entries.map { it.bytes },
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun concurrentUpdateConfigCallsPreserveUntouchedFields() = runTest {
        val backing = mutableMapOf<String, String>()
        val firstReadEntered = CompletableDeferred<Unit>()
        val releaseFirstRead = CompletableDeferred<Unit>()
        var readCalls = 0
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                val n = ++readCalls
                if (n == 1) {
                    firstReadEntered.complete(Unit)
                    releaseFirstRead.await()
                }
                return backing[key]
            }
            override suspend fun writeString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)

        val first = async { repo.updateConfig { it.copy(forwardDuration = ForwardCacheDuration.Min8) } }
        firstReadEntered.await()
        val second = async { repo.updateConfig { it.copy(storage = PlayerCacheStorageChoice.TempFile) } }
        releaseFirstRead.complete(Unit)

        first.await()
        second.await()

        val finalConfig = repo.getConfig()
        assertEquals(ForwardCacheDuration.Min8, finalConfig.forwardDuration)
        assertEquals(PlayerCacheStorageChoice.TempFile, finalConfig.storage)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun observeConfigSerializesReadsSoSlowInitialReadNeverEmitsAfterNewerWrite() = runTest {
        val backing = mutableMapOf<String, String>()
        val firstReadEntered = CompletableDeferred<Unit>()
        val releaseFirstRead = CompletableDeferred<Unit>()
        var readCalls = 0
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                val n = ++readCalls
                val snapshot = backing[key]
                if (n == 1) {
                    firstReadEntered.complete(Unit)
                    releaseFirstRead.await()
                }
                return snapshot
            }
            override suspend fun writeString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)
        val emissions = mutableListOf<PlayerCacheConfig>()
        val collector = launch {
            repo.observeConfig().take(2).toList(emissions)
        }
        firstReadEntered.await()
        val writer = launch {
            repo.setConfig(PlayerCacheOptions.Desktop.defaults.copy(forwardDuration = ForwardCacheDuration.Min4))
        }
        runCurrent()
        releaseFirstRead.complete(Unit)
        writer.join()
        collector.join()
        advanceUntilIdle()

        assertEquals(2, emissions.size)
        assertEquals(PlayerCacheOptions.Desktop.defaults, emissions[0])
        assertEquals(ForwardCacheDuration.Min4, emissions[1].forwardDuration)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun getConfigNeverObservesTornSnapshotDuringConcurrentSetConfig() = runTest {
        val backing = mutableMapOf<String, String>()
        val midWriteEntered = CompletableDeferred<Unit>()
        val releaseMidWrite = CompletableDeferred<Unit>()
        var writeCalls = 0
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? = backing[key]
            override suspend fun writeString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
                if (++writeCalls == 2) {
                    midWriteEntered.complete(Unit)
                    releaseMidWrite.await()
                }
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)
        val updated = PlayerCacheConfig(
            forwardDuration = ForwardCacheDuration.Min8,
            forwardCapacity = ForwardCacheCapacity.Mib1024,
            backwardCapacity = BackwardCacheCapacity.Mib512,
            storage = PlayerCacheStorageChoice.TempFile,
            tempFileLimit = TempFileCacheLimit.Gib8,
        )

        val writer = launch { repo.setConfig(updated) }
        midWriteEntered.await()
        val reader = async { repo.getConfig() }
        runCurrent()
        releaseMidWrite.complete(Unit)

        writer.join()
        assertEquals(updated, reader.await())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun writeConfigUsesAtomicBatchAndLeavesStorageUnchangedOnFailure() = runTest {
        val backing = mutableMapOf<String, String>()
        var batchCalls = 0
        var singleWriteCalls = 0
        var failBatch = false
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? = backing[key]
            override suspend fun writeString(key: String, value: String?) {
                singleWriteCalls++
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) {
                singleWriteCalls++
            }
            override suspend fun writeBatch(entries: List<SettingsStoreEntry>) {
                batchCalls++
                if (failBatch) throw IllegalStateException("disk full")
                entries.forEach { entry ->
                    if (entry is SettingsStoreEntry.StringEntry) {
                        val value = entry.value
                        if (value == null) backing.remove(entry.key) else backing[entry.key] = value
                    }
                }
            }
        }
        val repo = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)
        val initial = PlayerCacheConfig(
            forwardDuration = ForwardCacheDuration.Min4,
            forwardCapacity = ForwardCacheCapacity.Mib256,
            backwardCapacity = BackwardCacheCapacity.Mib128,
            storage = PlayerCacheStorageChoice.Memory,
            tempFileLimit = TempFileCacheLimit.Gib2,
        )
        repo.setConfig(initial)
        assertEquals(1, batchCalls)
        assertEquals(0, singleWriteCalls)

        val snapshotBeforeFailure = backing.toMap()
        val emissions = mutableListOf<PlayerCacheConfig>()
        val collector = launch {
            repo.observeConfig().collect { emissions += it }
        }
        advanceUntilIdle()
        assertEquals(listOf(initial), emissions)

        failBatch = true
        val attempted = PlayerCacheConfig(
            forwardDuration = ForwardCacheDuration.Min8,
            forwardCapacity = ForwardCacheCapacity.Mib1024,
            backwardCapacity = BackwardCacheCapacity.Mib512,
            storage = PlayerCacheStorageChoice.TempFile,
            tempFileLimit = TempFileCacheLimit.Gib8,
        )
        assertFailsWith<IllegalStateException> {
            repo.setConfig(attempted)
        }
        advanceUntilIdle()

        assertEquals(2, batchCalls)
        assertEquals(0, singleWriteCalls)
        assertEquals(snapshotBeforeFailure, backing)
        assertEquals(initial, repo.getConfig())
        assertEquals(listOf(initial), emissions)
        collector.cancel()
    }
}
