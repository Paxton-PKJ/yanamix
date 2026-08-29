package me.paxton.yanamix.domain.repository

import kotlinx.coroutines.flow.SharedFlow
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

/**
 * A change to server or local preference data made on one page that other, currently off-screen
 * pages must reflect the next time they become visible.
 *
 * Only the identity of what changed is carried, not the new full value: a subscriber that cares
 * about the change re-reads its own data through its own repository (the same "event notification +
 * re-read" model used by [TrackSelectionRepository.observe]). This keeps the bus free of any single
 * page's view model shape.
 */
sealed interface DataChangeEvent {
    val serverId: ServerId

    /** Favorite state of [ref] was toggled to [favorite]. */
    data class FavoriteChanged(val ref: MediaRef, val favorite: Boolean) : DataChangeEvent {
        override val serverId: ServerId get() = ref.serverId
    }

    /**
     * Watched state of [ref] was set to [watched] from a source that knows the concrete value:
     * an explicit mark-watched / mark-unwatched, or a playback that ran to completion (watched=true).
     * Never fabricated — a mid-playback stop, whose watched state the client cannot determine, uses
     * [PlaybackProgressChanged] instead.
     */
    data class WatchedChanged(val ref: MediaRef, val watched: Boolean) : DataChangeEvent {
        override val serverId: ServerId get() = ref.serverId
    }

    /**
     * Playback of [ref] ended without a determinable watched state (a mid-playback stop or close):
     * the resume position / continue-watching entry may have changed, but the client does not know
     * whether the item counts as watched — the server decides. Subscribers re-read rather than
     * inferring a boolean, so this event carries no watched flag (see ADR-0041 amendment).
     */
    data class PlaybackProgressChanged(val ref: MediaRef) : DataChangeEvent {
        override val serverId: ServerId get() = ref.serverId
    }

    /** [serverId] 的媒体库分类显隐或顺序偏好已成功保存。 */
    data class LibraryCategoryPreferenceChanged(override val serverId: ServerId) : DataChangeEvent

    /**
     * [serverId] 上某类缓存端点的后台 stale-while-revalidate 刷新已**成功写入新快照**。
     *
     * 为什么需要它：缓存仓储的后台刷新此前**没有任何回传通道**——结果只写进 SQLite，调用方拿到的
     * 仍是那份陈旧数据，直到下次重新加载才看得到新值。于是「先给陈旧数据、后台再刷新」这套
     * stale-while-revalidate 只做了前半句，后半句「刷新完成后更新页面」对用户是不可见的。
     *
     * 为什么只带粗粒度 [kind] 而不带 cacheKey：缓存键是 data 层内部概念（含端点语义版本、
     * `CacheScope` 与仓储接受的全部 query/filter/sort/pagination 参数），把它泄给 feature 层会让页面
     * 依赖仓储的键构造方式。沿用本总线既有模型——事件只说「什么变了」，订阅方按自己关心的身份
     * 重读自己那条查询（对缓存端点即 `CachePolicy.CacheOnly`，零网络）。
     *
     * 代价是同类不同参数的刷新会一并唤醒订阅方（例如媒体库页 N 条 `browse` 里任一条刷新完，
     * 该页都会重读）。订阅方以「已在重读中就不重复启动」收敛，不引入时间阈值或次数上限。
     */
    data class CachedContentRefreshed(
        override val serverId: ServerId,
        val kind: CachedContentKind,
        /** 生产缓存仓储始终提供；null 只用于不具备 session 的测试/兼容事件。 */
        val userId: UserId? = null,
    ) : DataChangeEvent
}

/** 走 SWR 的缓存端点分类（见 `.trellis/spec/backend/network-retry-cache-governance.md` §3）。 */
enum class CachedContentKind {
    Libraries,
    Latest,
    Browse,
    Genres,

    /**
     * 继续观看（ADR-0052）。与其余四类不同，它的新鲜窗口是 **0**（永远重新校验）——
     * 命中即返回本地快照、同时无条件后台刷新，故这一类事件在每次读取后都会到来一次。
     */
    WatchHistory,

    /**
     * 收藏列表（ADR-0054）。与 [WatchHistory] 同为「缓存 + 永远重新校验」（`maxAgeMs = 0`），
     * 理由相同：收藏集合的成员由用户在任意客户端增删，12h 新鲜窗口会让它最长半天不更正。
     *
     * 只覆盖**媒体**收藏（电影 / 剧集 / 集 / 季）。演员收藏是独立一类，见 [FavoritePeople]。
     */
    Favorites,

    /**
     * 演员收藏（ADR-0059）。同为「缓存 + 永远重新校验」（`maxAgeMs = 0`）。
     *
     * **刻意与 [Favorites] 分开而不复用它**：两者是不同的缓存身份——键不同
     * （`favoritesCacheKey` 把 `favoritePeople` 编进了键）、表也不同（`CachedPersonList`
     * vs `CachedMediaItem` + `CachedQueryResult`）。共用一个 kind 会让一次媒体收藏刷新
     * 去触发演员页签的静默重读，而它读的是另一张表 ⇒ 白读一次。
     */
    FavoritePeople,
}

/**
 * App-scoped notification channel for user-data mutations that cross page boundaries.
 *
 * The writer (details page, player, settings repository) calls [emit] right after a successful write;
 * readers (library / favorites / details holders) collect [events], mark themselves dirty for the
 * matching identity, and re-read only when they next become visible. The bus does not persist or
 * replay: a page that is not composed at emit time has its holder rebuilt on next entry and reads
 * fresh data anyway, so replay would be redundant.
 */
interface DataChangeBus {
    /**
     * Hot stream of mutation events. `replay = 0`; subscribers only see events emitted while
     * subscribed, which matches the "off-screen pages re-read on next visible" model.
     */
    val events: SharedFlow<DataChangeEvent>

    /**
     * Publishes [event] to current subscribers. Non-suspending so it can be called from a
     * write path without changing that path's success semantics; buffer overflow drops the oldest
     * queued event rather than blocking or failing the write.
     */
    fun emit(event: DataChangeEvent)
}
