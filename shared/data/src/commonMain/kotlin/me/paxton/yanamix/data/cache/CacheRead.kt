package me.paxton.yanamix.data.cache

/**
 * 一次缓存快照读的三态结果（落地 ADR-0045 §2）。
 *
 * 此前各 `readCached*` 返回裸 `T?`，`null` **同时**表示「根本没有快照」与「快照损坏」
 * （例如 `CachedQueryResult` 里有 id、`CachedMediaItem` 里却缺行）。两者的正确处置并不相同，
 * 却因为共用一个 `null` 而无法区分，也无法把损坏原因带进日志。
 *
 * 注意与 ADR-0045 §2 原文的一处偏离：那里写的是 `Hit(value, freshness)`，本实现的 [Hit] **不带**
 * freshness。理由是 freshness 要再查一次 `CacheMetadata`，而调用点 `cachedLoad` 本来就按
 * `CachePolicy` 决定要不要查（`CacheOnly` 从不判陈旧、也从不触发后台刷新）。把它塞进 [Hit] 会让
 * 读取方无条件多查一次 metadata，改变既有查询次数。故 freshness 仍在 `cachedLoad` 的决策点计算。
 */
internal sealed interface CacheRead<out T> {
    /** 该 scope + cacheKey 下没有任何快照（含 metadata）。合法空快照走 [Hit]，不是 Miss。 */
    data object Miss : CacheRead<Nothing>

    /** 命中一份完整快照。[value] 可以是合法的空列表（metadata 存在但成员为空）。 */
    data class Hit<out T>(val value: T) : CacheRead<T>

    /**
     * 快照存在但不完整/不自洽，不得返回部分成功
     * （`.trellis/spec/backend/network-retry-cache-governance.md` §3）。
     * [reason] 只进日志，不面向用户。
     */
    data class Corrupt(val reason: String) : CacheRead<Nothing>
}
