package me.paxton.yanamix.data.image

import io.ktor.http.Url
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.network.HttpOrigin
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.server.ServerRecordDto
import me.paxton.yanamix.data.server.ServerRecordStore
import me.paxton.yanamix.data.server.serverSessionConsistencyGuardFor
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

data class ServerImageAuth(
    val serverId: ServerId,
    val userId: UserId,
    val baseUrl: String,
    val token: String,
    /**
     * 服务器显示名（含用户自定义名），仅供图片日志按服务器归组与展示（ADR-0048 决策 23）。
     *
     * 从本就要解析的服务器记录里顺带取出，**不引入任何新增读取**——`readRecords()` 已把整份
     * `emby.servers` JSON 解析过一遍，此前只是私有 DTO 没声明 `name` 字段、被 `ignoreUnknownKeys`
     * 静默丢掉。记录缺名（历史数据）时为 null，按既有规则不显示占位。
     */
    val serverName: String?,
)

sealed interface ServerImageRequestResolution {
    data class Authenticated(val auth: ServerImageAuth) : ServerImageRequestResolution

    data object Public : ServerImageRequestResolution

    data class Unavailable(
        val serverId: ServerId,
        val userId: UserId?,
    ) : ServerImageRequestResolution
}

class ServerTokenResolver internal constructor(
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val cpuDispatcher: CoroutineDispatcher,
    private val ownershipPrefix: (String) -> String?,
) {
    private data class IndexedServer(
        val ownerPrefix: String,
        val record: ServerRecordDto,
    )

    private data class IndexedSnapshot(
        val raw: String,
        val owners: List<IndexedServer>,
    )

    @Volatile
    private var indexedSnapshot: IndexedSnapshot? = null

    private val consistencyGuard = serverSessionConsistencyGuardFor(settingsStore)

    constructor(settingsStore: SettingsStore, tokenStore: TokenStore) : this(
        settingsStore, tokenStore, Dispatchers.Default, ::urlOwnershipPrefix,
    )

    suspend fun resolveAll(): List<ServerImageAuth> = consistencyGuard.readConsistent {
        while (true) {
            val raw = settingsStore.readString(ServerRecordStore.serversKey) ?: return@readConsistent emptyList()
            val records = withContext(cpuDispatcher) {
                decodeRecords(raw)
            }
            val resolved = records.mapNotNull { record ->
                if (consistencyGuard.isSessionUnconfirmed(record.id)) return@mapNotNull null
                val userId = record.session?.userId?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                val token = tokenStore.read(RealServerRepository.tokenKey(ServerId(record.id))) ?: return@mapNotNull null
                ServerImageAuth(
                    serverId = ServerId(record.id),
                    userId = UserId(userId),
                    baseUrl = record.normalizedBaseUrl(),
                    token = token,
                    serverName = record.displayName(),
                )
            }
            if (settingsStore.readString(ServerRecordStore.serversKey) == raw) {
                return@readConsistent resolved
            }
        }
        @Suppress("UNREACHABLE_CODE")
        emptyList()
    }

    suspend fun resolveRequest(url: String): ServerImageRequestResolution = consistencyGuard.readConsistent {
        while (true) {
            // Storage retains its caller context. JSON/URL work must also leave the UI when a store
            // returns immediately (for example after an in-memory read); suspend alone does not do that.
            val raw = settingsStore.readString(ServerRecordStore.serversKey)
            val record = withContext(cpuDispatcher) {
                selectOwner(url, raw)
            } ?: return@readConsistent ServerImageRequestResolution.Public
            val serverId = ServerId(record.id)
            if (consistencyGuard.isSessionUnconfirmed(serverId)) {
                return@readConsistent ServerImageRequestResolution.Unavailable(
                    serverId = serverId,
                    userId = null,
                )
            }
            val userId = record.session?.userId?.takeIf(String::isNotBlank)?.let(::UserId)
            val token = tokenStore.read(RealServerRepository.tokenKey(serverId))
            // 若读取 token 期间服务器记录已变更（换号、登出或删除），重读以避免旧记录与新 token 错配。
            if (settingsStore.readString(ServerRecordStore.serversKey) != raw) {
                continue
            }
            if (userId == null || token == null) {
                return@readConsistent ServerImageRequestResolution.Unavailable(
                    serverId = serverId,
                    userId = userId,
                )
            }
            return@readConsistent ServerImageRequestResolution.Authenticated(
                ServerImageAuth(
                    serverId = serverId,
                    userId = userId,
                    baseUrl = record.normalizedBaseUrl(),
                    token = token,
                    serverName = record.displayName(),
                ),
            )
        }
        @Suppress("UNREACHABLE_CODE")
        ServerImageRequestResolution.Public
    }

    suspend fun tokenForUrl(url: String): String? =
        (resolveRequest(url) as? ServerImageRequestResolution.Authenticated)?.auth?.token

    suspend fun serverIdForUrl(url: String): ServerId? = when (val resolution = resolveRequest(url)) {
        is ServerImageRequestResolution.Authenticated -> resolution.auth.serverId
        is ServerImageRequestResolution.Unavailable -> resolution.serverId
        ServerImageRequestResolution.Public -> null
    }

    // 与服务器仓储共用同一份记录契约（分支 2 第 9 项）：仓储判为损坏的记录，这里同样解码失败而不交出 token。
    private fun decodeRecords(raw: String?): List<ServerRecordDto> = ServerRecordStore.decode(raw)

    private fun resolveIndexedSnapshot(raw: String): IndexedSnapshot {
        val cached = indexedSnapshot
        if (cached != null && cached.raw == raw) {
            return cached
        }
        val records = decodeRecords(raw)
        val owners = records.mapNotNull { record ->
            val owner = ownershipPrefix(record.normalizedBaseUrl()) ?: return@mapNotNull null
            IndexedServer(ownerPrefix = owner, record = record)
        }
        return IndexedSnapshot(raw = raw, owners = owners).also {
            indexedSnapshot = it
        }
    }

    private fun selectOwner(url: String, raw: String?): ServerRecordDto? {
        if (raw == null) return null
        val snapshot = resolveIndexedSnapshot(raw)
        if (snapshot.owners.isEmpty()) return null
        val candidate = ownershipPrefix(url) ?: return null
        var selected: ServerRecordDto? = null
        var longestPrefix = -1
        for (entry in snapshot.owners) {
            val owner = entry.ownerPrefix
            if (owner.length > longestPrefix && (candidate == owner || candidate.startsWith("$owner/"))) {
                // Compare normalized lengths, retain the first equal-length match, and return the
                // original record: explicit default ports must neither win ties nor alter baseUrl.
                selected = entry.record
                longestPrefix = owner.length
            }
        }
        return selected
    }

    private fun ServerRecordDto.normalizedBaseUrl(): String = baseUrl.trimEnd('/')

    /** 显示名：空白视同缺失，避免图片日志挂上一个空白 chip。 */
    private fun ServerRecordDto.displayName(): String? = name.takeIf { it.isNotBlank() }
}

/**
 * 把 URL 归一为「归属判定用前缀」：`scheme://host[:非默认端口][/path]`，小写 scheme 与 host、去掉默认端口、
 * 去掉 query 与 fragment、去掉尾部斜杠。
 *
 * 为什么必须归一而不能直接比字符串前缀（这是一个实机抓到的真实缺陷）：服务器记录里的 baseUrl 是用户
 * **输入的原样**（`normalizeServerUrl` 只做 trim + 去尾斜杠），而请求 URL 经 Ktor 的 `URLBuilder` 序列化时会
 * **省略默认端口**。于是用户填了 `https://emby.example.test:443` 的服务器，其图片 URL 是
 * `https://emby.example.test/Items/...`，纯前缀匹配一律失败 → 所有图片被判为「公开内容」。
 *
 * 实机后果（三处同时静默失效，均由本函数修复）：
 * 1. 图片请求从不携带 `X-Emby-Token`（`tokenForUrl` 走同一匹配）——只因这些 Emby 的图片端点不要求认证才没暴露；
 * 2. 图片缓存身份退化为公开形态（`ImageSourceIdentity.Authenticated` 从未产生），ADR-0045 的「按服务器 +
 *    用户隔离图片缓存」实际未生效；
 * 3. 图片日志拿不到服务器名（ADR-0048 决策 23 的服务器 chip 因而永不出现）。
 *
 * 用 Ktor 的 [Url] 而非手写字符串处理：默认端口表、大小写、IPv6 字面量这些都由它负责，手写一版只会再引入
 * 一批同类的边界错误。解析失败返回 null（调用方按「不属于任何服务器」处理），不猜、不做部分匹配。
 */
internal fun urlOwnershipPrefix(raw: String): String? {
    val trimmed = raw.trim().ifBlank { return null }
    val parsed = runCatching { Url(trimmed) }.getOrNull() ?: return null
    // 无 scheme 时不猜（不默认成 http）：猜错会把请求判给错误的服务器、连 token 一起交出去。
    val protocol = parsed.protocolOrNull ?: return null
    // Url.port 的语义是「显式端口，未写则取协议默认端口」，故 `https://h:443` 与 `https://h` 在此都得 443，
    // 与 defaultPort 相等即省略——这正是本函数要消除的那处不一致。非默认端口保留，仍参与区分。
    val origin = HttpOrigin.from(
        scheme = protocol.name,
        host = parsed.host,
        port = parsed.port,
        defaultPort = protocol.defaultPort,
    ) ?: return null
    val path = parsed.encodedPath.trimEnd('/')
    return "${origin.normalized}$path"
}
