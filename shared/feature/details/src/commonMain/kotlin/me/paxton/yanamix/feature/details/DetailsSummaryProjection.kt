package me.paxton.yanamix.feature.details

import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType

/**
 * 详情来源（ADR-0053）。详情页首屏可以先由**本地缓存的条目摘要**画出，随后服务器详情到达后原子替换。
 * UI 用它区分「这个字段是真的空」与「这个字段还没到」——后者不得渲染成「暂无 XX」。
 *
 * 公开是因为它是 [DetailsUiState.Content] 的字段（该状态跨模块被 app-shell 读取）。
 */
enum class DetailProvenance {
    /**
     * 由 [MediaItem] 投影而来（[toSummaryDetail]）。摘要**没有**季 / 集 / 演职人员 / 章节 /
     * 外部链接 / 外部 id / 入库时间，这些字段为空**只表示尚未可得**。
     */
    CachedSummary,

    /**
     * 由**本地详情缓存**还原的完整详情（ADR-0056）。字段完整度与 [Server] 一致——它就是上一次
     * `details` 响应的原样存档——故空字段**就是真的空**，UI 可以照 [Server] 一样渲染空态。
     *
     * 与 [Server] 的唯一差别是**时效**：观看进度 / 收藏态 / 集列表可能陈旧，随后被本次回源整份替换。
     * 之所以仍要与 [Server] 区分开，是为了让「这一页是本地画的」这件事在日志与测试里看得见，
     * 而不是把两种来源混成一个值之后再也分不出来。
     */
    CachedDetail,

    /** 服务器 `details` 端点返回的完整详情。空字段就是真的空。 */
    Server,
    ;

    /**
     * 是否来自本地缓存。用于「回源失败时保留已画出的内容」这一判定（ADR-0041 §4.5）：
     * 两种缓存态都算「已有内容」，都不该被换成整页错误。
     */
    val isFromCache: Boolean get() = this == CachedSummary || this == CachedDetail

    /**
     * 字段完整度是否等同于服务器详情。[CachedSummary] 为 false——它缺季 / 集 / 演职人员 / 章节 /
     * 外部链接，UI 不得把这些字段的空值渲染成「暂无 XX」（那是一句假话）。
     */
    val hasFullDetailFields: Boolean get() = this != CachedSummary
}

/**
 * 把列表摘要投影成一份「摘要态详情」。缺的字段留空，**不猜、不造**：
 *
 * | 字段 | 来源 |
 * |---|---|
 * | title / type / images / overview / runtime / 年份 / 分级 / 评分 / genres | 摘要同名字段，逐字对应 |
 * | watchedState / isFavorite | 摘要同名字段（观看态 ADR-0052、收藏态 ADR-0053 均已入缓存） |
 * | seriesId | 摘要的 `seriesRef.mediaId`（集才有） |
 * | libraryId | 摘要同名字段；为 null 时由 holder 的 `withResolvedLibraryId` 走既有解析 |
 * | seasons / episodes / credits / chapters / externalIds / externalLinks / dateCreated | **空**——摘要里没有，等服务器详情 |
 *
 * hero 主视觉之所以能在这一步就画对：`images` 在列表与详情两条路径上由**同一个** `toMediaImages`
 * 映射（`EmbyMediaMapper`），6 种图同条件同顺序，而 `fullSizeUrl` 不带尺寸参数 ⇒
 * `detailsPageBackdropUrl` 算出的 Backdrop/Thumbnail/Primary 与真详情逐字节相同，
 * 不会二次换图、不重跑整窗毛玻璃、不二次取色。
 *
 * 已知例外：集（[MediaType.Episode]）的父级 logo 只在详情请求里带（列表请求不带
 * `ParentLogoImageTag`），故摘要态 hero 显示标题文字、详情到达后换成 logo 图。见 ADR-0053 已知未覆盖。
 */
internal fun MediaItem.toSummaryDetail(): MediaDetail = MediaDetail(
    ref = ref,
    title = title,
    type = type,
    seriesId = seriesRef?.mediaId,
    libraryId = libraryId,
    overview = overview,
    runtime = runtime,
    productionYear = productionYear,
    productionEndYear = productionEndYear,
    contentRating = contentRating,
    communityRating = communityRating,
    genres = genres,
    images = images,
    watchedState = watchedState,
    isFavorite = isFavorite,
)

/**
 * 摘要态的播放按钮态。
 *
 * - 影片 / 单集：播放目标就是条目自身，而按钮文案与进度只需要 `watchedState`（已入缓存）
 *   ⇒ 直接给**真值**，首屏即可点播。
 * - 剧集：续播目标要从 `episodes` 里挑，摘要没有集列表 ⇒ 置
 *   [PlaybackButtonState.resolving]。**不能复用 `playbackButtonState(null)`**——那会返回
 *   「暂无可播放剧集」，对一部有集的剧集是一句假话。
 * - 其余类型（季 / 合集 / 文件夹 / 未知）：沿用既有判定，本来就不可播。
 */
internal fun MediaDetail.summaryPlaybackButtonState(): PlaybackButtonState = when (type) {
    MediaType.Movie, MediaType.Episode -> playbackButtonState(ref)
    MediaType.Series -> PlaybackButtonState(resolving = true, enabled = false)
    else -> playbackButtonState(null)
}
