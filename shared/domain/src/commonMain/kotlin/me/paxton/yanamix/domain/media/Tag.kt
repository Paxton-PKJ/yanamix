package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId

@JvmInline
value class TagId(val value: String)

/**
 * 媒体库内标签实体（Emby `/Tags`），与 [Genre] 同构：Id + 显示名 + 可选图片。
 */
data class Tag(
    val id: TagId,
    val serverId: ServerId,
    val libraryId: LibraryId,
    val name: String,
    val images: List<MediaImage> = emptyList(),
)
