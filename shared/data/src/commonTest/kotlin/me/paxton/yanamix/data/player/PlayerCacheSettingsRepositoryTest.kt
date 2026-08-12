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
            diskLimit = DiskCacheLimit.Gib8,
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
    fun sizesOutsideThePlatformChoicesAreRejected() = runTest {
        // 桌面档位不含 32 MiB；即便存储里有该值（例如从移动端配置迁移过来）也不该被接受，
        // 否则设置页会显示为"未选中任何项"。
        val store = FakeSettingsStore()
        store.values["player.cache.forward"] = MemoryCacheSize.Mib32.name
        val repository = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)

        assertEquals(PlayerCacheOptions.Desktop.defaults.forward, repository.getConfig().forward)
    }

    @Test
    fun diskLimitOffMeansNoDiskCache() = runTest {
        val store = FakeSettingsStore()
        val repository = RealPlayerCacheSettingsRepository(store, PlayerCacheOptions.Desktop)
        repository.setConfig(PlayerCacheOptions.Desktop.defaults.copy(diskLimit = DiskCacheLimit.Off))

        assertEquals(null, repository.getConfig().diskLimit.bytes, "Off must carry no byte budget")
    }
}
