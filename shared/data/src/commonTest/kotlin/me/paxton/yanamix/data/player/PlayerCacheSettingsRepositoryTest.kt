package me.paxton.yanamix.data.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.storage.SettingsStore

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
    fun mobileDefaultsAreSmallerThanDesktop() {
        // Android 应用堆有硬上限，桌面没有——同一个 512 MiB 在桌面无感、在移动端可能直接 OOM。
        // 这条断言守住该平台差异不被后续改动抹平。
        assertEquals(true, PlayerCacheOptions.Mobile.defaults.forward.bytes < PlayerCacheOptions.Desktop.defaults.forward.bytes)
        assertEquals(true, PlayerCacheOptions.Mobile.defaults.backward.bytes < PlayerCacheOptions.Desktop.defaults.backward.bytes)
    }

    @Test
    fun roundTripsEachSetting() = runTest {
        val store = FakeSettingsStore()
        val repository = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)
        val config = PlayerCacheConfig(
            forward = MemoryCacheSize.Mib1024,
            backward = MemoryCacheSize.Mib512,
            diskLimit = DiskCacheLimit.Mib256,
        )

        repository.setConfig(config)

        assertEquals(config, repository.getConfig())
    }

    @Test
    fun unknownStoredValuesFallBackToDefaults() = runTest {
        val store = FakeSettingsStore()
        store.values["player.cache.forward"] = "Mib99999"
        store.values["player.cache.backward"] = ""
        store.values["player.cache.diskLimit"] = "Gib999"
        val repository = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)

        assertEquals(PlayerCacheOptions.Desktop.defaults, repository.getConfig())
    }

    @Test
    fun everyDeclaredChoiceIsAcceptedOnBothPlatforms() = runTest {
        // 可选档位两端一致（平台差异只落在默认值上），因此任一档位在任一平台都必须被接受——
        // 早期版本按平台收窄可选范围，导致移动端存的 64 MiB 在桌面被判为非法而回退默认，
        // 设置页会显示成"没选中任何项"。这条断言守住该口径不被重新收窄。
        listOf(PlayerCacheOptions.Desktop, PlayerCacheOptions.Mobile).forEach { options ->
            MemoryCacheSize.entries.forEach { size ->
                val store = FakeSettingsStore()
                store.values["player.cache.forward"] = size.name
                store.values["player.cache.backward"] = size.name
                val repository = RealPlayerCacheSettingsRepository(store, options)

                val config = repository.getConfig()
                assertEquals(size, config.forward, "forward $size was rejected")
                assertEquals(size, config.backward, "backward $size was rejected")
            }
            DiskCacheLimit.entries.forEach { limit ->
                val store = FakeSettingsStore()
                store.values["player.cache.diskLimit"] = limit.name
                val repository = RealPlayerCacheSettingsRepository(store, options)

                assertEquals(limit, repository.getConfig().diskLimit, "disk limit $limit was rejected")
            }
        }
    }

    @Test
    fun memoryChoicesDoubleFrom64MibTo1Gib() {
        // 档位阶梯是产品明确要求（64 MB 起逐档翻倍至 1 GB）；写死期望值以免后续随手增删档位。
        assertEquals(
            listOf(64L, 128L, 256L, 512L, 1024L).map { it * 1024 * 1024 },
            MemoryCacheSize.entries.map { it.bytes },
        )
    }

    @Test
    fun diskChoicesDoubleFrom256MibTo4Gib() {
        // Off 不参与阶梯（无字节预算），其余档位 256 MB 起逐档翻倍至 4 GB。
        assertEquals(
            listOf(256L, 512L, 1024L, 2048L, 4096L).map { it * 1024 * 1024 },
            DiskCacheLimit.entries.mapNotNull { it.bytes },
        )
    }

    @Test
    fun diskLimitOffMeansNoDiskCache() = runTest {
        val store = FakeSettingsStore()
        val repository = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)
        repository.setConfig(PlayerCacheOptions.Desktop.defaults.copy(diskLimit = DiskCacheLimit.Off))

        assertEquals(null, repository.getConfig().diskLimit.bytes, "Off must carry no byte budget")
    }
}
