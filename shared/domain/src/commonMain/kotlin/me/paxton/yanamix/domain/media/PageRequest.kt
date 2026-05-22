package me.paxton.yanamix.domain.media

data class PageRequest(
    val offset: Int = 0,
    val limit: Int? = null,
)
