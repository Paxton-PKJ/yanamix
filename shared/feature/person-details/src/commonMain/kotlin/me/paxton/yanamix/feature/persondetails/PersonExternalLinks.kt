package me.paxton.yanamix.feature.persondetails

import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.PersonDetail

private val TMDB_PERSON_ID_REGEX = Regex("^[0-9]+$")
private val IMDB_PERSON_ID_REGEX = Regex("^nm[0-9]+$")

// 外部链接由 externalIds 生成；缺失或格式不合法的 provider ID 返回 null，由 UI 隐藏对应按钮。
internal fun PersonDetail.tmdbUrl(): String? =
    externalIds[ExternalIdSource.TMDB]
        ?.trim()
        ?.takeIf { TMDB_PERSON_ID_REGEX.matches(it) }
        ?.let { "https://www.themoviedb.org/person/$it" }

internal fun PersonDetail.imdbUrl(): String? =
    externalIds[ExternalIdSource.IMDB]
        ?.trim()
        ?.takeIf { IMDB_PERSON_ID_REGEX.matches(it) }
        ?.let { "https://www.imdb.com/name/$it/" }
