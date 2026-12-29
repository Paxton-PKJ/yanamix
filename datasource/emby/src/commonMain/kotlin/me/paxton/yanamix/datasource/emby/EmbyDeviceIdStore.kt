package me.paxton.yanamix.datasource.emby

import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * 本安装的 Emby DeviceId：首次需要时生成随机 UUID 并写入 [SettingsStore]，之后沿用。
 *
 * Emby 按 DeviceId 管理设备与 token，所有安装共用一个固定值会让不同设备互相顶替会话记录。DeviceId 不是秘密，
 * 放普通设置即可。旧版本固定为 `yanamix-device`，升级后首次请求起改用新值：已有 token 是否因此失效依服务器而定，
 * 未经真实服务器验证；若失效，表现为既有 401/会话失效路径要求重新登录。
 *
 * 读写失败原样抛出：不回退为固定值或每次进程生成的临时值，否则重启后 DeviceId 漂移且无从察觉。
 * 互斥只保证同一进程内并发首次请求生成同一个值。
 */
internal class EmbyDeviceIdStore(
    private val settingsStore: SettingsStore,
    private val generate: () -> String = ::randomDeviceId,
) {
    private val mutex = Mutex()
    private var cached: String? = null

    suspend fun deviceId(): String {
        cached?.let { return it }
        return mutex.withLock {
            cached?.let { return@withLock it }
            val stored = settingsStore.readString(deviceIdKey)?.takeIf { it.isNotBlank() }
            val resolved = stored ?: generate().also { settingsStore.writeString(deviceIdKey, it) }
            cached = resolved
            resolved
        }
    }

    internal companion object {
        const val deviceIdKey = "emby.deviceId"
    }
}

@OptIn(ExperimentalUuidApi::class)
private fun randomDeviceId(): String = Uuid.random().toString()
