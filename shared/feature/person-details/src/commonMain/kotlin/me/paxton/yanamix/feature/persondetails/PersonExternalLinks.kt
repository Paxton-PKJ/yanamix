package me.paxton.yanamix.feature.persondetails

import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.PersonDetail

// 外部链接由 externalIds 生成；缺失某个 provider ID 时该链接为 null，由 UI 隐藏对应按钮。
internal fun PersonDetail.tmdbUrl(): String? =
    externalIds[ExternalIdSource.TMDB]?.let { "https://www.themoviedb.org/person/$it" }

internal fun PersonDetail.imdbUrl(): String? =
    externalIds[ExternalIdSource.IMDB]?.let { "https://www.imdb.com/name/$it/" }
