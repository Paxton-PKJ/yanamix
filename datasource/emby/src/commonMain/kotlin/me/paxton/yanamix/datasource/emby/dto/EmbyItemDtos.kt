package me.paxton.yanamix.datasource.emby.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class EmbyBaseItemDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("OriginalTitle") val originalTitle: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("ParentId") val parentId: String? = null,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("SeasonId") val seasonId: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("PremiereDate") val premiereDate: String? = null,
    @SerialName("DateCreated") val dateCreated: String? = null,
    @SerialName("EndDate") val endDate: String? = null,
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("CommunityRating") val communityRating: Double? = null,
    // CriticRating：评论家聚合评分（Rotten Tomatoes 番茄计等），0-100 尺度（与 CommunityRating 的 0-10 不同）。
    // 同为 Emby Fields 门控字段，不请求即返回 null。作 CommunityRating 缺失时的 fallback，展示前需 /10 归一化。
    @SerialName("CriticRating") val criticRating: Double? = null,
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("Tags") val tags: List<String> = emptyList(),
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    // ChildCount = 直接子项数（Series 时为季数，Season 时为该季集数）；RecursiveItemCount = 递归后代总数
    // （Series 时为全季总集数）。两者均为 Emby Fields 门控字段，不在 Fields 请求即返回 null。
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("RecursiveItemCount") val recursiveItemCount: Int? = null,
    @SerialName("ProviderIds") val providerIds: Map<String, String> = emptyMap(),
    // Emby BaseItemDto.ExternalUrls：服务端预生成的外部链接列表（[{Name, Url}]，如 IMDb / TheMovieDb / Trakt）。
    // 原样透传，不自造 URL 模板。见 docs/external/emby-sdk Documentation: BaseItemDto.ExternalUrls: ExternalUrl[]。
    @SerialName("ExternalUrls") val externalUrls: List<EmbyExternalUrlDto> = emptyList(),
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    // Emby BaseItemDto 把 Backdrop 图片标签放在独立的 BackdropImageTags 数组字段，
    // 而不是 ImageTags 字典里，因为一个 item 可以有多张 Backdrop。
    // 见 docs/external/emby-sdk Documentation: BaseItemDto.BackdropImageTags: string[]。
    @SerialName("BackdropImageTags") val backdropImageTags: List<String> = emptyList(),
    // Emby populates these on child items (episodes) so a UI can show the series logo without a
    // second fetch. Used to surface the series logo on the player overlay during episode playback.
    @SerialName("ParentLogoItemId") val parentLogoItemId: String? = null,
    @SerialName("ParentLogoImageTag") val parentLogoImageTag: String? = null,
    @SerialName("People") val people: List<EmbyPersonDto> = emptyList(),
    // Emby BaseItemDto.Chapters：逐章节信息（章节标题 + 起始位置 ticks + 章节图 tag），
    // 仅在查询 Fields 包含 Chapters 时返回。见 docs/external/emby-sdk Documentation: BaseItemDto.Chapters: ChapterInfo[]。
    @SerialName("Chapters") val chapters: List<EmbyChapterInfoDto> = emptyList(),
    @SerialName("UserData") val userData: EmbyUserItemDataDto? = null,
)

@Serializable
internal data class EmbyChapterInfoDto(
    @SerialName("Name") val name: String? = null,
    @SerialName("StartPositionTicks") val startPositionTicks: Long? = null,
    @SerialName("ImageTag") val imageTag: String? = null,
)

@Serializable
internal data class EmbyExternalUrlDto(
    @SerialName("Name") val name: String? = null,
    @SerialName("Url") val url: String? = null,
)

@Serializable
internal data class EmbyPersonDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("Role") val role: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
)

@Serializable
internal data class EmbyUserItemDataDto(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long? = null,
    @SerialName("PlayCount") val playCount: Int? = null,
    @SerialName("IsFavorite") val isFavorite: Boolean? = null,
    @SerialName("Played") val played: Boolean? = null,
    @SerialName("UnplayedItemCount") val unplayedItemCount: Int? = null,
    @SerialName("PlayedPercentage") val playedPercentage: Double? = null,
    @SerialName("LastPlayedDate") val lastPlayedDate: String? = null,
)

@Serializable
internal data class EmbySearchHintResultDto(
    @SerialName("SearchHints") val searchHints: List<EmbySearchHintDto> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int? = null,
)

@Serializable
internal data class EmbySearchHintDto(
    @SerialName("Name") val name: String? = null,
    @SerialName("MatchedTerm") val matchedTerm: String? = null,
    // 归属 / 过滤：Search/Hints 常带 ItemId 与 ParentId，供搜索建议按可见分类剔除（ADR-0034）。
    @SerialName("ItemId") val itemId: String? = null,
    @SerialName("Id") val id: String? = null,
    @SerialName("ParentId") val parentId: String? = null,
)

@Serializable
internal data class EmbyFilterOptionDto(
    @SerialName("Name") val name: String? = null,
    @SerialName("Id") val id: String? = null,
)
