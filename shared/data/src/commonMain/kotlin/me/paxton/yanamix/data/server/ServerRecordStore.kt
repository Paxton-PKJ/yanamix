package me.paxton.yanamix.data.server

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import me.paxton.yanamix.data.serialization.DataJson
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * `emby.servers` 的唯一读写入口：键名与 DTO 在这里定义，Json 配置复用 [DataJson.preferences]。
 *
 * 此前服务器仓储、会话读取、图片 token 解析与选轨各有一套 DTO，必填项各不相同：缺 `session.userName`
 * 的记录在前两处解码失败，在后两处照常解析——同一份数据一处报错、另一处继续把 token 交出去（分支 2 第 9 项）。
 * 现在所有读取方共用写入方 [RealServerRepository] 的字段契约，解码失败一律以同一个 SerializationException
 * 抛给调用方，各自按既有错误边界处理。
 *
 * 并发写的串行化与多存储回滚仍由 [RealServerRepository] 的存储锁负责；解码结果按精确的原始 JSON 字符串
 * 缓存快照，原始字符串未变时直接复用解码列表，变化时立即重解，且绝不缓存解码失败异常。
 */
internal class ServerRecordStore(
    private val settingsStore: SettingsStore,
    /**
     * JSON 编解码所在的上下文。服务器仓储传它的 CPU 调度器（与迁移前一致）。会话读取与选轨此前在调用方
     * 上下文内联解码，传 null 保持原样：连 `withContext(EmptyCoroutineContext)` 也不用——它会新增一个取消检查点，
     * 让本来在会话读取之后才生效的取消提前落在会话读取里（缓存提交计时测试据此区分取消落在哪个阶段）。
     */
    private val codecContext: CoroutineContext? = null,
) {
    /** 键不存在为空列表；存在但无法解码时抛 SerializationException（不当作「没有服务器」）。 */
    suspend fun read(): List<ServerRecordDto> {
        val raw = settingsStore.readString(serversKey) ?: return emptyList()
        return codecContext?.let { withContext(it) { decode(raw) } } ?: decode(raw)
    }

    suspend fun write(records: List<ServerRecordDto>) {
        val encode = { json.encodeToString(ServerRecordsDto.serializer(), ServerRecordsDto(records)) }
        val raw = codecContext?.let { withContext(it) { encode() } } ?: encode()
        settingsStore.writeString(serversKey, raw)
        cacheDecoded(raw, records.toList())
    }

    @OptIn(ExperimentalAtomicApi::class)
    internal companion object {
        const val serversKey = "emby.servers"

        private data class DecodedSnapshot(
            val raw: String,
            val records: List<ServerRecordDto>,
        )

        @Volatile
        private var cachedDecode: DecodedSnapshot? = null

        private val decodeCount = AtomicInt(0)

        /** 供已在自己的 CPU 上下文里解析的调用方（图片 token 解析）使用；规则与 [read] 相同。 */
        fun decode(raw: String?): List<ServerRecordDto> {
            if (raw == null) return emptyList()
            val cached = cachedDecode
            if (cached != null && cached.raw == raw) {
                return cached.records
            }
            decodeCount.addAndFetch(1)
            val decoded = json.decodeFromString(ServerRecordsDto.serializer(), raw).servers
            cachedDecode = DecodedSnapshot(raw, decoded)
            return decoded
        }

        private fun cacheDecoded(raw: String, records: List<ServerRecordDto>) {
            cachedDecode = DecodedSnapshot(raw, records)
        }

        internal fun jsonDecodeCountForTest(): Int = decodeCount.load()

        internal fun resetDecodeCacheForTest() {
            cachedDecode = null
            decodeCount.store(0)
        }

        // 与此前 RealServerRepository 的配置一致：忽略未知键以兼容新旧版本互读；不写默认值，使旧算法字段
        // 在迁移写回时从 JSON 中清除（见 [ServerRecordDto.usageCount]）。
        val json = DataJson.preferences
    }
}

@Serializable
internal data class ServerRecordsDto(
    @SerialName("servers") val servers: List<ServerRecordDto> = emptyList(),
)

@Serializable
internal data class ServerRecordDto(
    @SerialName("id") val id: String,
    @SerialName("name") val name: String,
    @SerialName("baseUrl") val baseUrl: String,
    @SerialName("type") val type: String,
    @SerialName("serverVersion") val serverVersion: String? = null,
    @SerialName("alternateLines") val alternateLines: List<ServerConnectionLineRecordDto> = emptyList(),
    @SerialName("customIcon") val customIcon: ServerCustomIconRecordDto? = null,
    @SerialName("customTags") val customTags: List<String> = emptyList(),
    @SerialName("session") val session: SessionRecordDto? = null,
    // 每服务器「参与聚合」标记（ADR-0042）。Json{encodeDefaults=false} + 默认值 false ⇒ 旧记录无此字段时
    // 反序列化自动为 false，零迁移向后兼容。
    @SerialName("participatesInAggregation") val participatesInAggregation: Boolean = false,
    // v1.1 旧算法字段，仅供 v2.0 首次迁移还原旧版可见列表。迁移后写回默认值（encodeDefaults=false
    // 会从 JSON 清除），登录／激活不再维护；保留反序列化字段是为了兼容已发布旧数据。
    @SerialName("lastUsedAt") val lastUsedAt: Long? = null,
    @SerialName("usageCount") val usageCount: Int = 0,
)

@Serializable
internal data class ServerCustomIconRecordDto(
    @SerialName("packId") val packId: String,
    @SerialName("iconName") val iconName: String,
    @SerialName("localFilePath") val localFilePath: String,
)

@Serializable
internal data class ServerConnectionLineRecordDto(
    @SerialName("name") val name: String,
    @SerialName("baseUrl") val baseUrl: String,
)

@Serializable
internal data class SessionRecordDto(
    // 可缺：服务器未返回会话标识时不写入。旧版本曾在缺失时存入 access token，见 [sessionIdExcluding]。
    @SerialName("sessionId") val sessionId: String? = null,
    @SerialName("userId") val userId: String,
    @SerialName("userName") val userName: String,
) {
    /**
     * 旧版本在认证响应缺 SessionInfo 时把 access token 存成 sessionId（写进了普通设置）。与当前 token 相同即视为缺失：
     * 不交给 datasource、领域会话引用或恢复写回，恢复成功时随记录写回而清除。
     */
    fun sessionIdExcluding(token: String?): String? = sessionId?.takeUnless { token != null && it == token }
}
