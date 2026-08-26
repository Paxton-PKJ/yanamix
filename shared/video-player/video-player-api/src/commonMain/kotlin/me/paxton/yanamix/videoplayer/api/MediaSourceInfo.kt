package me.paxton.yanamix.videoplayer.api

/**
 * 一个媒体版本的**文件固有**信息（ADR-0057）。详情页的「选轨胶囊」与「媒体信息栏」只需要这些字段：
 * 容器 / 文件大小 / 路径 + 逐轨元数据。
 *
 * 存在的理由是「可播的源」与「只可展示的源」必须能被区分开：
 * - [PlayerMediaSource] 是**可播**的源，带非空 `uri`、会话 headers 与本次协商出的 delivery。
 * - [CachedPlaybackSource] 是从本地缓存还原的**只可展示**的源，没有 uri——因为流地址是会话产物，
 *   缓存里存的只是文件属性。
 *
 * 若不做这层区分，缓存还原就只能塞回 [PlayerMediaSource]，而它的 `uri` 非空 ⇒ 必须编一个空串，
 * 于是造出一个「看着能播、一播就错」的对象。那是埋雷，不是复用。
 *
 * 展示侧（`versionTitle()` / `versionTags()` / 媒体信息栏）一律面向本接口，故两种来源共用同一套渲染，
 * 不产生第二条 UI 代码路径。
 */
interface MediaSourceInfo {
    val id: String
    val container: String?
    val mimeType: String?
    val path: String?
    val sizeBytes: Long?
    val tracks: PlayerTracks
}

/**
 * 从本地缓存还原的、**只可展示**的媒体源（ADR-0057）。
 *
 * 与 [PlayerMediaSource] 的差别就是缺席的那几项：`uri`、`requiredHttpHeaders`、`delivery`、
 * `selectedTracks`。它们都不是文件属性——前两个是本次会话签发的，delivery 是服务器拿本机
 * DeviceProfile 协商出的结论，selectedTracks 是本地 resolver 依用户偏好算出的。
 * 缺席是**如实表达「本地确实不知道」**，而不是待填的空位。
 *
 * `tracks` 里的 [PlayerSubtitleTrack.url] 同理恒为 null：那是字幕的会话下发地址。
 */
data class CachedPlaybackSource(
    override val id: String,
    override val container: String? = null,
    override val mimeType: String? = null,
    override val path: String? = null,
    override val sizeBytes: Long? = null,
    override val tracks: PlayerTracks = PlayerTracks(),
) : MediaSourceInfo
