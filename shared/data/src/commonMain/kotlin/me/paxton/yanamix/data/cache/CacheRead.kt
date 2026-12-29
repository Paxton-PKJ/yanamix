package me.paxton.yanamix.data.cache

/**
 * 一次缓存快照读的三态结果（落地 ADR-0045 §2）。
 *
 * 此前各 `readCached*` 返回裸 `T?`，`null` **同时**表示「根本没有快照」与「快照损坏」
 * （例如 `CachedQueryResult` 里有 id、`CachedMediaItem` 里却缺行）。两者的正确处置并不相同，
 * 却因为共用一个 `null` 而无法区分，也无法把损坏原因带进日志。
 *
 * P2 重新让 [Hit] 携带最近成功回源时间，**并且是非空的**（P2d 收口）：列表路径从内容与
 * `CacheMetadata` 的同一条 SQL 取得（`CacheMetadata.last_refresh_epoch_ms`，`INTEGER NOT NULL`）；
 * 详情、人物详情、条目摘要与人物列表直接使用各自行内 `cached_at_epoch_ms`（同为 `NOT NULL`）。
 *
 * 该字段在 P2a 引入时是可空的过渡形态，供当时尚未迁移的路径填 null、由 `cachedLoad` 回退到
 * 一次额外的 metadata 点查。P2 全部迁完后不再有这样的路径，故收紧为非空——这同时**删掉**了那次
 * 点查，而不是新增成本（ADR-0066 §5）。
 */
internal sealed interface CacheRead<out T> {
    /** 该 scope + cacheKey 下没有任何快照（含 metadata）。合法空快照走 [Hit]，不是 Miss。 */
    data object Miss : CacheRead<Nothing>

    /** 命中一份完整快照。[value] 可以是合法的空列表（metadata 存在但成员为空）。 */
    data class Hit<out T>(
        val value: T,
        /** 最近一次成功回源的时刻。命中必然读到过承载它的那一行，因此恒有真值。 */
        val lastLoadedAtEpochMs: Long,
    ) : CacheRead<T>

    /**
     * 快照存在但不完整/不自洽，不得返回部分成功
     * （`.trellis/spec/backend/network-retry-cache-governance.md` §3）。
     * [reason] 只进日志，不面向用户。
     */
    data class Corrupt(val reason: String) : CacheRead<Nothing>
}
