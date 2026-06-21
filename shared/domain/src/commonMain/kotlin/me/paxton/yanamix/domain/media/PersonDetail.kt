package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.PersonRef

// 演职人员详情：简介、图片、外部 provider ID，以及该人物参与的电影与剧集。
// 参与作品使用 MediaItem 表达；externalIds 复用 ExternalIdSource，不建立人物专用 provider 词表。
data class PersonDetail(
    val ref: PersonRef,
    val name: String,
    val overview: String? = null,
    val images: List<MediaImage> = emptyList(),
    val externalIds: Map<ExternalIdSource, String> = emptyMap(),
    val movies: List<MediaItem> = emptyList(),
    val series: List<MediaItem> = emptyList(),
)
