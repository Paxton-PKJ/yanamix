package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.storage.SettingsStore
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * RealPlayerBackendSettingsRepository 的持久化往返单测。用内存 SettingsStore 模拟“进程重启后重新读取”，
 * 覆盖默认值（未设置 → MediaMP）、往返写读、未知值回退默认，以及写入驱动 observeBackend 重新发射。
 */
class RealPlayerBackendSettingsRepositoryTest {

    private fun createRepo(store: MemorySettingsStore = MemorySettingsStore()): RealPlayerBackendSettingsRepository =
        RealPlayerBackendSettingsRepository(settingsStore = store)

    @Test
    fun backend_defaultsToMediamp_whenUnset() = runTest {
        assertEquals(PlayerBackendChoice.Mediamp, createRepo().getBackend())
    }

    @Test
    fun backend_roundTrips_mpv() = runTest {
        val store = MemorySettingsStore()
        createRepo(store).setBackend(PlayerBackendChoice.Mpv)
        // 新实例模拟重启后重新读取，验证已持久化。
        assertEquals(PlayerBackendChoice.Mpv, createRepo(store).getBackend())
    }

    @Test
    fun backend_roundTrips_mediamp() = runTest {
        val store = MemorySettingsStore()
        val repo = createRepo(store)
        repo.setBackend(PlayerBackendChoice.Mpv)
        repo.setBackend(PlayerBackendChoice.Mediamp)
        assertEquals(PlayerBackendChoice.Mediamp, createRepo(store).getBackend())
    }

    @Test
    fun backend_fallsBackToMediamp_onUnknownStoredValue() = runTest {
        val store = MemorySettingsStore()
        store.writeString("player.backend", "garbage")
        // 未知值不伪造成功，取默认 MediaMP。
        assertEquals(PlayerBackendChoice.Mediamp, createRepo(store).getBackend())
    }

    @Test
    fun observeBackend_emitsCurrentThenUpdatesOnWrite() = runTest {
        val repo = createRepo()
        assertEquals(PlayerBackendChoice.Mediamp, repo.observeBackend().first())
        repo.setBackend(PlayerBackendChoice.Mpv)
        assertEquals(PlayerBackendChoice.Mpv, repo.observeBackend().first())
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }
}
