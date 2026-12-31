package me.paxton.yanamix.feature.player

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.videoplayer.api.PlayerMedia

// [PlayerDanmakuLoader] 离线测试共用的夹具与替身（R8 两个正式测试文件共享）。
// 替身都以**真实生产接口**实现，故装载协调器的调用路径原样经过它们；行为由测试注入的挂起 lambda 决定。

internal fun testMedia(id: String, title: String): PlayerMedia = PlayerMedia(id = id, sources = emptyList(), title = title)

internal fun testRef(server: String, media: String): MediaRef = MediaRef(ServerId(server), MediaId(media))

internal fun testIdentity(media: PlayerMedia, mediaRef: MediaRef?) = DanmakuMediaIdentity(media, mediaRef)

internal fun testDanmaku(id: String) = Danmaku(
    id = id, providerId = "p", playTimeMs = 0L, color = 0xFFFFFF, text = id, location = DanmakuLocation.TOP,
)

internal fun testOutcome(source: String, title: String, ids: List<String>) = DanmakuResolveOutcome(
    danmaku = ids.map { testDanmaku(it) }, sourceName = source, animeTitle = title,
)

/**
 * 记录型 [DanmakuLoadHost]：**只**记录协调器的 `repopulate` / `showNotice` 调用，语义与真实 Host 一致
 * （后一次 repopulate 取代可见集合，后一次 showNotice 取代提示），并暴露最后一次结果供断言。
 */
internal class RecordingDanmakuLoadHost(private var positionMs: Long = 0L) : DanmakuLoadHost {
    private var loaded: List<String> = emptyList()
    private var notice: String? = null

    val loadedIds: List<String> get() = loaded
    val lastNotice: String? get() = notice
    val seeks = mutableListOf<Long>()

    override val currentPositionMs: Long get() = positionMs

    override fun repopulate(danmaku: List<Danmaku>, positionMs: Long, enterFromRightEdge: Boolean) {
        loaded = danmaku.map { it.id }
        this.positionMs = positionMs
    }

    override fun showNotice(text: String) {
        notice = text
    }

    override fun seek(positionMs: Long) {
        seeks += positionMs
        this.positionMs = positionMs
    }
}

/**
 * 可控 [DanmakuUseCase]：记录每次入口调用与目标，行为由可替换的挂起 lambda 决定（测试用 `CompletableDeferred`
 * 门控何时返回、返回什么）。
 */
internal class FakeDanmakuUseCase(
    var onResolve: suspend (DanmakuSearchQuery) -> DomainResult<DanmakuResolveOutcome> = {
        DomainResult.Success(DanmakuResolveOutcome.Empty)
    },
    var onManualFetch: suspend (String, String) -> DomainResult<DanmakuResolveOutcome> = { _, _ ->
        DomainResult.Success(DanmakuResolveOutcome.Empty)
    },
    var onSearch: suspend (DanmakuSearchQuery) -> DomainResult<List<DanmakuSourceSearchResult>> = {
        DomainResult.Success(emptyList())
    },
    var onCountDanmaku: suspend (String, String) -> DomainResult<Int> = { _, _ ->
        DomainResult.Success(0)
    },
) : DanmakuUseCase {
    val resolveQueries = mutableListOf<DanmakuSearchQuery>()
    val manualFetchIds = mutableListOf<Pair<String, String>>()
    val searchQueries = mutableListOf<DanmakuSearchQuery>()
    val countRequests = mutableListOf<Pair<String, String>>()

    override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome> {
        resolveQueries += query
        return onResolve(query)
    }

    override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome> {
        manualFetchIds += providerId to episodeId
        return onManualFetch(providerId, episodeId)
    }

    override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> {
        searchQueries += query
        return onSearch(query)
    }

    override suspend fun countDanmaku(providerId: String, episodeId: String): DomainResult<Int> {
        countRequests += providerId to episodeId
        return onCountDanmaku(providerId, episodeId)
    }
}

/**
 * 最小 [DanmakuSettingsRepository] 替身：只关心绑定读写；其余方法返回中性值（本批用例不触达）。
 *
 * [beforeBindingWrite] 可选：在写入绑定**之前**挂起（测试用 `CompletableDeferred` 门控模拟真实数据库写入这一
 * 可能耗时/不响应取消的挂起点）。为 null 时同步写入，与既有用例一致。
 */
internal class TestDanmakuSettings(
    private val bindings: MutableMap<String, String> = mutableMapOf(),
    private val beforeBindingWrite: (suspend () -> Unit)? = null,
) : DanmakuSettingsRepository by me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository() {
    val bindingWrites = mutableListOf<Triple<String, String, String>>()

    override suspend fun getConfig(): DanmakuConfig = DanmakuConfig()
    override suspend fun setConfig(config: DanmakuConfig) {}
    override fun observeConfig(): Flow<DanmakuConfig> = flowOf(DanmakuConfig())
    override suspend fun getSources(): List<DanmakuSourceEntry> = emptyList()
    override suspend fun setSources(sources: List<DanmakuSourceEntry>) {}
    override fun observeSources(): Flow<List<DanmakuSourceEntry>> = flowOf(emptyList())
    override suspend fun isProviderEnabled(providerId: String): Boolean = true
    override suspend fun getBlocklist(): List<BlocklistEntry> = emptyList()
    override suspend fun setBlocklist(blocklist: List<BlocklistEntry>) {}
    override fun observeBlocklist(): Flow<List<BlocklistEntry>> = flowOf(emptyList())
    override suspend fun getFonts(): List<DanmakuFontEntry> = emptyList()
    override suspend fun setFonts(fonts: List<DanmakuFontEntry>) {}
    override fun observeFonts(): Flow<List<DanmakuFontEntry>> = flowOf(emptyList())

    override suspend fun getBinding(serverId: String, mediaId: String): String? = bindings["$serverId.$mediaId"]

    override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
        beforeBindingWrite?.invoke()
        bindings["$serverId.$mediaId"] = episodeId
        bindingWrites += Triple(serverId, mediaId, episodeId)
    }
}
