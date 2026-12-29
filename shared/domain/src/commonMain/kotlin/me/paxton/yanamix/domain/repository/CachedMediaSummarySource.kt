package me.paxton.yanamix.domain.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.PersonDetail

/**
 * 条目级本地缓存读（ADR-0053）。按 [MediaRef] 直取单条已缓存摘要，**零网络**：
 * 命中返回缓存里的 [MediaItem]；无缓存或该行损坏返回
 * [me.paxton.yanamix.domain.error.DomainError.NotFound]，不回源、不伪造。
 *
 * 与 [MediaRepository] 的列表端点不同，这里**不经查询快照键**，而是按
 * `(serverId, userId, mediaId)` 主键直取。因此它能服务「上一页刚看过这个条目、现在要进它的详情页」
 * 这一场景：条目行是列表快照写下的，命中率随用户已浏览过的内容而来。
 *
 * 行的生命周期仍由列表快照拥有（ADR-0045 §3 的 reference-safe cleanup 不变）——不再被任何查询快照
 * 引用的行会被清掉，此时本接口返回 NotFound，调用方照原样退回自己的加载态。**这不是兜底降级，
 * 而是「本地确实没有」的真实答复。**
 *
 * 单独成窄接口而不加进 [MediaRepository]：只有带 SQL 缓存的实现才有可返回的东西，
 * 逼非缓存实现各写一个 NotFound 只会制造噪音。
 */
interface CachedMediaSummarySource {
    suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem>

    fun observeCachedSummary(ref: MediaRef): Flow<Resource<MediaItem>> =
        flowOf(
            Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = false,
                lastFailure = DomainError.Unsupported("Reactive cached summaries are not supported by this source."),
            ),
        )

    /**
     * 条目级**完整详情**的本地缓存读（ADR-0056）。与 [cachedSummary] 同为零网络、同按主键直取，
     * 差别在于它还带着摘要里根本没有的那几块：季 / 集 / 演职人员 / 章节 / 外部链接 /
     * 外部 id / 入库时间。命中时详情页的下半页能在首帧就画出来，而不是等一次（剧集是三次）网络往返。
     *
     * 未命中 / payload 版本不匹 / 反序列化失败 ⇒
     * [me.paxton.yanamix.domain.error.DomainError.NotFound]，**不回源、不后台刷新**——
     * 刷新由调用方自己的 [MediaRepository.details] 承担，不需要第二条网络路径。
     *
     * 与 [cachedSummary] 的一处关键不同：本缓存的行由 [MediaRepository.details] 自己写入、
     * 不被任何查询快照引用，故**不参与** ADR-0045 §3 的 reference-safe cleanup——
     * 它只在“这个条目被打开过”时存在，也只因整库清理 / 退出服务器而消失。
     */
    suspend fun cachedDetail(ref: MediaRef): DomainResult<MediaDetail>

    /**
     * 人物级**完整详情**的本地缓存读（ADR-0059）。与 [cachedDetail] 同构：零网络、按主键
     * `(serverId, userId, personId)` 直取，命中时人物详情页的头像 / 姓名 / 简介 / 外链 /
     * 参演电影与剧集两条 rail 能在首帧就画出来，而不是等两次网络往返。
     *
     * 未命中 / payload 版本不匹 / 反序列化失败 ⇒
     * [me.paxton.yanamix.domain.error.DomainError.NotFound]，**不回源、不后台刷新**——
     * 刷新由调用方自己的 [MediaRepository.personDetails] 承担。
     *
     * 与 [cachedDetail] 一样，行由 [MediaRepository.personDetails] 自己写入、不被任何查询快照引用，
     * 故**不参与** ADR-0045 §3 的 reference-safe cleanup：只在「这个人物被打开过」时存在，
     * 也只因整库清理 / 退出服务器而消失。
     */
    suspend fun cachedPersonDetail(ref: PersonRef): DomainResult<PersonDetail>
}
