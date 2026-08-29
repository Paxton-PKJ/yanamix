package me.paxton.yanamix.data.playback

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaDetail

/**
 * Given a series [MediaRef], computes the episode the user should continue with (the PlaybackTarget,
 * see CONTEXT.md). Shared by the details page and the future "continue watching" entry point so the
 * resume-target rule has a single owner (see ADR-0023). Movies return their own ref.
 */
interface ResolvePlaybackTargetUseCase {
    /** 调用方手上没有详情时用这个：内部拉一次 [MediaDetail] 再套用同一规则。 */
    suspend fun resolve(ref: MediaRef): DomainResult<MediaRef>

    /**
     * 同一条规则的纯函数入口，供**已经持有** [seriesRef] 对应 [detail] 的调用方使用。
     *
     * 存在理由：`MediaRepository.details` 是实时端点、无缓存（ADR-0041），剧集一次要串行 3 个 HTTP
     * （条目本体 / Seasons / Episodes）。详情页原先在已拿到 `detail` 后仍调 [resolve]，等于为了算一个
     * 续播 ref 把整份详情重拉一遍，首屏延迟翻倍。规则的 owner 仍是本用例（ADR-0023），
     * 判定不复制到 feature 层。
     */
    fun resolve(detail: MediaDetail, seriesRef: MediaRef): MediaRef
}
