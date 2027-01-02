package me.paxton.yanamix.feature.details

import kotlin.time.Duration
import kotlin.time.Instant
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.ExternalLink
import me.paxton.yanamix.domain.media.MediaChapter
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.ui.mediaselect.MediaVersionNameContext
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.videoplayer.api.CachedPlaybackSource
import me.paxton.yanamix.videoplayer.api.MediaSourceInfo
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.data.sync.PendingOperationRecord
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.ui.strings.AppStrings

sealed interface DetailsUiState {
    data object Loading : DetailsUiState

    data class Content(
        val detail: MediaDetail,
        val selectedSeasonNumber: Int? = null,
        val seasonEpisodes: List<EpisodeSummary> = emptyList(),
        val overview: String? = null,
        val playbackTargetRef: MediaRef? = null,
        val selectedEpisodeRef: MediaRef? = null,
        val playbackButton: PlaybackButtonState = PlaybackButtonState(),
        val tracks: PlayerTracks? = null,
        val sources: List<PlayerMediaSource> = emptyList(),
        /**
         * 本地缓存还原的**只可展示**版本（ADR-0057）。仅在真协商（[sources]）尚未返回时非空，
         * 让选轨胶囊与媒体信息栏首帧就有内容，而不是对着三段转圈等一个网络往返。
         *
         * **与 [sources] 分开两个字段，不合并**，两条硬理由：
         * ① 类型不同且不可互换——[PlayerMediaSource] 带非空 `uri` 与本次协商出的 delivery，
         *    缓存源两者都没有（见 [CachedPlaybackSource]）。合并就得给 uri 编一个空串。
         * ② [sources] 是跨服务器质量评估的输入（`EvaluateCrossServerEpisodeCopiesUseCase`
         *    要读 delivery 判直放/转码）。让缓存源混进去，会让评估拿缓存里根本不存在的
         *    delivery 去比较，得出假结论。
         */
        val cachedSources: List<CachedPlaybackSource> = emptyList(),
        val selectedTracks: UserTrackSelection = UserTrackSelection(),
        /** Persisted user intent, kept separate from resolver-effective language/default selection. */
        val persistedTrackSelection: UserTrackSelection? = null,
        val trackPreviewState: TrackPreviewState = TrackPreviewState.Idle,
        val tracksError: DomainError? = null,
        /** Durable Failed queue rows for this detail and its loaded seasons/episodes. */
        val failedOperations: List<PendingOperationRecord> = emptyList(),
        /** Sanitized storage error from reading or acting on failed operations for this detail. */
        val failedOperationsError: DomainError? = null,
        val favoriteError: DomainError? = null,
        val watchedError: DomainError? = null,
        /** Season watched 写入成功、但随后详情真值重读失败。与写入失败共用一个 UI 错误区域。 */
        val seasonWatchedRefreshError: DomainError? = null,
        /** 非空时表示一个 Season watched 写入 + 服务端真值重读正在进行。 */
        val seasonWatchedInFlightId: MediaId? = null,
        /**
         * 详情主体（[MediaDetail.ref]：剧集根 / 电影 / 单集条目自身）已看态的本地乐观覆盖（ADR-0047 §6）。
         * 标记已看/取消已看写回成功后即时反映主按钮态；不伪造
         * [me.paxton.yanamix.domain.playback.WatchedState]（其需要 userId，此处不可得）。
         * null=沿用 [MediaDetail.watchedState] 的服务器真值。
         *
         * 与 [episodeWatchedOverrides] 相互独立：集卡片按钮写该集 ref，主按钮写主体 ref，两者不互相覆盖。
         * 切集 / 切季（`selectEpisode` / `selectSeason`）不得清掉它——主体状态与播放目标无关。
         *
         * 生命周期（ADR-0047 §7）：它是「已写成功、尚未被详情资源确认」的短暂覆盖，不是永久锁。
         * 详情资源重投影在同一 `detail.ref` 下把它继续携带，旧资源回放不得把刚写成功的值打回；
         * 直到投影出的 [MediaDetail.watchedState] 非 null 且其布尔语义与该覆盖一致（资源自己确认了
         * 这个值）才释放，之后相反的主体状态必须正常显示。`watchedState == null` 不构成确认——
         * UI 显示 false 不等于资源确认了 Unwatched；[WatchStatus.InProgress] 按未看语义参与比较。
         */
        val localDetailWatchedOverride: Boolean? = null,
        /**
         * 集级已看的本地乐观覆盖：key 为集 [MediaId]，value 为写回成功后的已看态。
         * 与 [localDetailWatchedOverride] 同理——集卡片右上「已看」按钮切换成功后即时反映，
         * 且不伪造 [me.paxton.yanamix.domain.playback.WatchedState]（其需要 userId，此处不可得）。
         * 缺 key 时以该集自身 [me.paxton.yanamix.domain.media.EpisodeSummary.watchedState] 为准。
         */
        val episodeWatchedOverrides: Map<MediaId, Boolean> = emptyMap(),
        /** 季级已看本地覆盖；季的 unplayedItemCount 仍只来自服务端派生值。 */
        val seasonWatchedOverrides: Map<MediaId, Boolean> = emptyMap(),
        /**
         * 跨服务器「同一部」匹配状态（ADR-0042 聚合模式 surface 4）。
         * 聚合模式关闭或参与聚合服务器不足时为 [CrossServerMatchState.Hidden]，卡片块整体不渲染。
         */
        val crossServer: CrossServerMatchState = CrossServerMatchState.Hidden,
        /**
         * 手动刷新进行中（ADR-0043）。为 true 时页面在保留现有内容的同时展示刷新指示，
         * 刷新完成（成功替换内容或失败保留旧内容）后回落为 false。
         */
        val isRefreshing: Boolean = false,
        /** false 只表示当前载荷是摘要层，缺失的详情字段尚未可得。 */
        val hasFullDetailFields: Boolean = true,
    ) : DetailsUiState {
        val seasons: List<SeasonSummary> get() = detail.seasons

        /**
         * 展示用的版本列表（ADR-0057）。真协商到达后用 [sources]（可播、带真 delivery）；
         * 之前若有本地缓存的文件固有部分就用它，使选轨胶囊与媒体信息栏首帧就有内容。
         *
         * 类型是 [MediaSourceInfo] 而非 `PlayerMediaSource`：这两种来源共用同一套渲染，
         * 而**只有** [sources] 能参与「选轨」与跨服评估——那两处要 uri / delivery，缓存里没有，
         * 故它们仍直接读 [sources]，不经本属性。
         */
        val displaySources: List<MediaSourceInfo>
            get() = if (sources.isNotEmpty()) sources else cachedSources

        /**
         * 版本文件名清洗所用的结构化信息。剧集页用详情标题当作品名；
         * Episode 详情没有 SeriesName 字段，不拿集标题去猜作品名，避免误删版本信息。
         */
        fun versionNameContext(): MediaVersionNameContext {
            val targetMediaId = playbackTargetRef?.mediaId ?: detail.ref.mediaId
            val episode = detail.episodes.firstOrNull { it.id == targetMediaId }
            return when (detail.type) {
                MediaType.Series, MediaType.Season -> MediaVersionNameContext(
                    mediaTitle = detail.title,
                    seasonNumber = episode?.seasonNumber ?: selectedSeasonNumber,
                    episodeNumber = episode?.episodeNumber,
                    isEpisode = episode != null,
                )
                MediaType.Episode -> MediaVersionNameContext(
                    mediaTitle = null,
                    seasonNumber = episode?.seasonNumber,
                    episodeNumber = episode?.episodeNumber,
                    isEpisode = true,
                )
                else -> MediaVersionNameContext(
                    mediaTitle = detail.title,
                    isEpisode = false,
                )
            }
        }

        /**
         * 选轨胶囊此刻能不能点。缓存态只能**看**不能**选**：一次选择会写
         * `UserTrackSelection.preferredSourceId` 并影响真实播放，而缓存里的 source id 可能已经不在
         * 服务器上（换过文件 / 转码档变了）。让它可点等于允许用户对陈旧数据下决定。
         */
        val trackSelectionEnabled: Boolean get() = sources.isNotEmpty()

        /**
         * 详情主体（[MediaDetail.ref]：剧集根 / 电影 / 单集条目自身）是否已看（ADR-0047 §6）：
         * 优先取 [localDetailWatchedOverride]（写回成功后的乐观覆盖），否则以 [MediaDetail.watchedState] 为准。
         * 供「标记已看」主按钮态与 [me.paxton.yanamix.feature.details.DetailsStateHolder.toggleWatched] 共用同一判断。
         *
         * **不读播放目标（集 / 季）**：选择集 / 季改变的是播放目标，不得改变主按钮状态。
         */
        val detailWatched: Boolean
            get() = localDetailWatchedOverride
                ?: (detail.watchedState?.status == WatchStatus.Watched)

        /**
         * 某一集是否已看：优先取 [episodeWatchedOverrides]（集卡片按钮切换成功后的乐观覆盖），
         * 否则以该集自身 [EpisodeSummary.watchedState] 的状态为准。供集卡片右上「已看」按钮态使用。
         */
        fun episodeWatched(episode: EpisodeSummary): Boolean {
            episodeWatchedOverrides[episode.id]?.let { return it }
            return episode.watchedState?.status == WatchStatus.Watched
        }

        fun seasonWatched(season: SeasonSummary): Boolean {
            seasonWatchedOverrides[season.id]?.let { return it }
            return season.watchedState?.status == WatchStatus.Watched
        }

        /**
         * 当前播放目标（[playbackTargetRef]，回退到详情主对象）的入库时间：
         * 剧集取对应集的 [me.paxton.yanamix.domain.media.EpisodeSummary.dateCreated]，否则取详情主对象。
         * 供「媒体信息」栏展示当前选中集的添加日期，与 [currentTargetRuntime] 同构（播放目标轴）。
         */
        val currentTargetDateCreated: Instant?
            get() {
                val targetMediaId = playbackTargetRef?.mediaId ?: detail.ref.mediaId
                val episode = detail.episodes.firstOrNull { it.id == targetMediaId }
                return episode?.dateCreated ?: detail.dateCreated
            }

        /**
         * 当前播放目标的时长：剧集取对应集 runtime，否则取详情主对象 runtime。
         * 供「媒体信息」栏展示当前选中集时长。
         */
        val currentTargetRuntime: Duration?
            get() {
                val targetMediaId = playbackTargetRef?.mediaId ?: detail.ref.mediaId
                val episode = detail.episodes.firstOrNull { it.id == targetMediaId }
                return episode?.runtime ?: detail.runtime
            }

        /**
         * 当前播放目标的章节列表：剧集取对应集 chapters，否则取详情主对象 chapters。
         * 与 [currentTargetRuntime] 同构，供「章节」栏展示当前选中集的逐章节卡片；缺失时为空列表。
         */
        val currentTargetChapters: List<MediaChapter>
            get() {
                val targetMediaId = playbackTargetRef?.mediaId ?: detail.ref.mediaId
                val episode = detail.episodes.firstOrNull { it.id == targetMediaId }
                return episode?.chapters ?: detail.chapters
            }

        /**
         * 当前目标的外部链接，选择层级跟随「简介」：显式选中集时取该集，否则取选中季，
         * 均缺失（如电影）时取详情主对象。各层只返回自身链接，缺失不向上回退——
         * 集没有链接就展示空态，不借用季/剧集主体的链接。
         */
        val currentTargetExternalLinks: List<ExternalLink>
            get() {
                selectedEpisodeRef?.let { ref ->
                    return detail.episodes.firstOrNull { it.id == ref.mediaId }?.externalLinks.orEmpty()
                }
                selectedSeasonNumber?.let { seasonNumber ->
                    detail.seasons.firstOrNull { it.seasonNumber == seasonNumber }?.let { return it.externalLinks }
                }
                return detail.externalLinks
            }
    }

    data class Error(val error: DomainError) : DetailsUiState
}

data class PlaybackButtonState(
    val text: UiText = UiText.Resource(AppStrings.details_play),
    val progressFraction: Float? = null,
    val enabled: Boolean = false,
    /**
     * 播放目标仍在解析中（ADR-0053）。摘要态的剧集页只有条目自身、还没有集列表，无从得知续播哪一集。
     * 此时按钮渲染进行中指示而**不渲染 [text]**——把它显示成「暂无可播放剧集」是一句假话，
     * 而借用「播放」又会让用户点到一个还没有目标的按钮。
     */
    val resolving: Boolean = false,
)

enum class TrackPreviewState {
    Idle,
    Loading,
    Ready,
    Unavailable,
}

/**
 * 详情页「其他服务器上的同一部」卡片块状态（ADR-0042 聚合模式 surface 4）。
 *
 * - [Hidden]：聚合模式关闭，卡片块整体不渲染（唯一的隐藏入口）。
 * - [Idle]：聚合模式开启但本次访问尚未发起查找，渲染显式的查找按钮（ADR-0055）。
 * - [Loading]：匹配请求进行中。
 * - [Ready]：服务器骨架已建立，分区各自继续 Loading / Success / Degraded；当前服务器分区始终成功命中。
 *   [singleServerFallback] 为 true 表示参与聚合的服务器不足 2 台，需展示回退提示。
 * - [Error]：匹配请求失败，暴露领域层原因，不伪造成功、不静默吞没。
 */
sealed interface CrossServerMatchState {
    data object Hidden : CrossServerMatchState

    /**
     * 聚合模式开启、但本次页面访问还没有发起跨服查找（ADR-0055）。
     *
     * 这是**进详情页时的初始态**——本卡片区改为由用户点按钮显式触发，不再随 `load()` 自动扇出。
     * 与 [Hidden] 的区别：[Hidden] 是「聚合模式关了，这栏不存在」，[Idle] 是「这栏在，只是还没查」，
     * 故 UI 在 [Idle] 下渲染栏标题 + 查找按钮，而不是什么都不画。
     *
     * 不是「加载失败后的空态」：失败有 [Error]。一旦离开 [Idle] 就不会再回来（本次访问内），
     * 手动重查经 [Loading] 重新开始。
     */
    data object Idle : CrossServerMatchState

    data object Loading : CrossServerMatchState

    data class Ready(
        val partitioned: ServerPartitioned<MediaMatch>,
        val singleServerFallback: Boolean,
        val episodeEvaluation: CrossServerEpisodeEvaluationState = CrossServerEpisodeEvaluationState.NotApplicable,
    ) : CrossServerMatchState {
        /** 仅成功分区中的实际命中参与跨服单集质量评估；Loading/NotFound/Degraded 不伪造成匹配。 */
        val matches: List<MediaMatch>
            get() = partitioned.partitions.flatMap { partition ->
                if (partition.status == PartitionStatus.Success) partition.items else emptyList()
            }

        /** Match 在前，非匹配按 Loading → Missing → Degraded → NotFound 稳定分组；同组保持服务器管理顺序。 */
        val orderedPartitions: List<ServerPartition<MediaMatch>>
            get() = partitioned.partitions.stableOrderByCrossServerCardState(episodeEvaluation)
    }

    data class Error(val error: DomainError) : CrossServerMatchState
}

internal enum class CrossServerCardState {
    Match,
    Loading,
    Missing,
    Degraded,
    NotFound,
}

/** UI 卡片的唯一状态投影；Degraded 即使保留旧 items 也不能伪装成成功匹配。 */
internal fun ServerPartition<MediaMatch>.crossServerCardState(
    evaluationState: CrossServerEpisodeEvaluationState = CrossServerEpisodeEvaluationState.NotApplicable,
): CrossServerCardState = when (status) {
    PartitionStatus.Loading -> CrossServerCardState.Loading
    PartitionStatus.Success -> {
        val match = items.firstOrNull() ?: return CrossServerCardState.NotFound
        if (match.isCurrentServer) return CrossServerCardState.Match
        when (evaluationState) {
            is CrossServerEpisodeEvaluationState.Checking -> {
                val candidate = evaluationState.evaluation
                    ?.candidates
                    ?.firstOrNull { it.match.ref == match.ref }
                when {
                    candidate != null -> candidate.availability.toCrossServerCardState()
                    evaluationState.checkingMatchRefs.isEmpty() || match.ref in evaluationState.checkingMatchRefs ->
                        CrossServerCardState.Loading
                    else -> CrossServerCardState.Match
                }
            }
            is CrossServerEpisodeEvaluationState.Failed -> CrossServerCardState.Degraded
            is CrossServerEpisodeEvaluationState.Ready -> evaluationState.evaluation.candidates
                .firstOrNull { it.match.ref == match.ref }
                ?.availability
                ?.toCrossServerCardState()
                ?: CrossServerCardState.Match
            CrossServerEpisodeEvaluationState.NotApplicable -> CrossServerCardState.Match
        }
    }
    is PartitionStatus.Degraded -> CrossServerCardState.Degraded
}

private fun CrossServerEpisodeAvailability.toCrossServerCardState(): CrossServerCardState = when (this) {
    is CrossServerEpisodeAvailability.Unavailable -> when (reason) {
        CrossServerEpisodeUnavailableReason.MissingEpisode -> CrossServerCardState.Missing
        else -> CrossServerCardState.Degraded
    }
    else -> CrossServerCardState.Match
}

internal fun List<ServerPartition<MediaMatch>>.stableOrderByCrossServerCardState(
    evaluationState: CrossServerEpisodeEvaluationState = CrossServerEpisodeEvaluationState.NotApplicable,
): List<ServerPartition<MediaMatch>> =
    CrossServerCardState.entries.flatMap { targetState ->
        filter { partition -> partition.crossServerCardState(evaluationState) == targetState }
    }

/**
 * 当前比较单集的跨服展示评估状态。每个异步状态都携带 [sourceEpisodeRef]，使状态持有者和 UI
 * 能明确判定结果属于哪一集，避免快速切集时旧结果串入新卡片。
 */
sealed interface CrossServerEpisodeEvaluationState {
    /** 当前详情类型或数据 API 不支持单集级评估。 */
    data object NotApplicable : CrossServerEpisodeEvaluationState

    data class Checking(
        val sourceEpisodeRef: MediaRef,
        val seasonNumber: Int?,
        val episodeNumber: Int?,
        val checkingMatchRefs: Set<MediaRef> = emptySet(),
        val evaluation: CrossServerEpisodeEvaluation? = null,
    ) : CrossServerEpisodeEvaluationState

    data class Ready(val evaluation: CrossServerEpisodeEvaluation) : CrossServerEpisodeEvaluationState

    data class Failed(
        val sourceEpisodeRef: MediaRef,
        val seasonNumber: Int?,
        val episodeNumber: Int?,
        val error: DomainError,
    ) : CrossServerEpisodeEvaluationState
}

internal fun CrossServerEpisodeEvaluationState.evaluationOrNull(): CrossServerEpisodeEvaluation? = when (this) {
    is CrossServerEpisodeEvaluationState.Ready -> evaluation
    is CrossServerEpisodeEvaluationState.Checking -> evaluation
    CrossServerEpisodeEvaluationState.NotApplicable,
    is CrossServerEpisodeEvaluationState.Failed,
    -> null
}
