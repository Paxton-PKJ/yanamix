package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId

data class MediaQuery(
    val serverId: ServerId,
    val libraryId: LibraryId? = null,
    val genreId: GenreId? = null,
    val recursive: Boolean? = null,
    val mediaTypes: Set<MediaType> = emptySet(),
    val sort: MediaSort? = null,
    val page: PageRequest = PageRequest(),
    val cachePolicy: CachePolicy = CachePolicy.Default,
    // 收藏页演员标签使用（ADR-0037）：置 true 时收藏查询走 Emby Person 路径（IncludeItemTypes=Person），
    // 返回值经 toPersonSearchItem 映射为 SearchResult.Person。默认 false 保持既有所有调用者语义不变。
    val favoritePeople: Boolean = false,
)
