package me.paxton.yanamix.data.playback

import kotlin.time.Duration
import me.paxton.yanamix.domain.id.MediaRef

/**
 * 进度条悬停预览缩略图的取图入口。
 *
 * 职责边界：把「位置 → 该位置对应的预览图 URL」这件事收敛到一处，UI 层不接触 ThumbnailSet /
 * ImageTag / MediaSourceId 等协议细节，也不需要知道帧是等距采样的。
 *
 * 返回 null 的三种情形对 UI 是同一种表现（只显示时间、不显示图），但内部语义不同：
 * 数据源不支持该能力、该媒体没有生成帧、当前无有效会话。三者都**不**抛错、不弹提示、不影响播放。
 */
interface SeekPreviewProvider {
    /**
     * 取 [position] 处应显示的预览图 URL；不可用时返回 null。
     *
     * 同一采样帧重复调用只会命中内存缓存，不会重复请求索引——索引每条媒体只拉一次。
     */
    suspend fun previewImageUrl(ref: MediaRef, position: Duration): String?

    /**
     * 释放某条媒体的预览状态（换集 / 退出播放器时调用），避免上一条媒体的帧索引泄漏到下一条。
     * 传 null 清空全部。
     */
    fun forget(ref: MediaRef? = null)
}

/** 无预览能力的实现：供假数据装配与不需要该能力的测试沿用。 */
object NoopSeekPreviewProvider : SeekPreviewProvider {
    override suspend fun previewImageUrl(ref: MediaRef, position: Duration): String? = null

    override fun forget(ref: MediaRef?) = Unit
}
