package me.paxton.yanamix.data.playback

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.videoplayer.api.CachedPlaybackSource

/**
 * 播放信息中**文件固有部分**的本地缓存读（ADR-0057）。零网络，按 `(serverId, userId, mediaId)` 主键直取。
 *
 * 详情页的选轨胶囊与「媒体信息」栏此前必须等一次 `POST /Items/{id}/PlaybackInfo` 才能画出来。
 * 但它们渲染的东西——逐轨 codec / 语言 / 声道 / 分辨率 / HDR / 帧率 / 容器 / 文件大小——
 * **全是文件固有属性**，不随会话变化，因此可以缓存。
 *
 * ## 为什么不是缓存整个 PlaybackInfo
 *
 * 那个响应里混着两类字段，只有第一类进缓存：
 *
 * | 类别 | 字段 | 处置 |
 * |---|---|---|
 * | 文件固有 | 逐轨元数据、container、sizeBytes、path | **入缓存**（本接口返回） |
 * | 会话绑定 | `PlaySessionId`、`TranscodingUrl`、`DirectStreamUrl`、`RequiredHttpHeaders` | **不入缓存**：一次性播放凭据，缓存它等于缓存一张过期即废的票 |
 * | 设备档位绑定 | `SupportsDirectPlay`、`TranscodingReasons`（即 delivery 直放/转码） | **不入缓存**：取决于请求里带的 DeviceProfile，换播放器能力就是另一个答案 |
 *
 * 因此返回类型是 [CachedPlaybackSource] 而**不是** `PlayerMediaSource`：后者的 `uri` 非空，
 * 用缓存去构造它就必须编一个空字符串——那是一颗埋着的雷（把「没有地址」伪装成「地址是空的」）。
 * 前者干脆没有这个字段，也没有 `delivery`：**未知就是未知**，UI 据此显示未知而不是猜一个。
 *
 * 真实播放路径完全不碰本缓存：[PlaybackUseCase.prepare] 照旧每次都做一次真协商。
 * 本接口只服务详情页的**只读展示**。
 *
 * 未命中 / payload 版本不匹 / 反序列化失败 ⇒
 * [me.paxton.yanamix.domain.error.DomainError.NotFound]，**不回源**——回源是调用方
 * [PlaybackUseCase.resolvePlayback] 自己的事，不需要第二条网络路径。
 */
interface CachedPlaybackTracksSource {
    suspend fun cachedPlaybackTracks(ref: MediaRef): DomainResult<List<CachedPlaybackSource>>
}
