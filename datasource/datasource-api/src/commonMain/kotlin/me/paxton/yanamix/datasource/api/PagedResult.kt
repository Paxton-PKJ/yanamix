package me.paxton.yanamix.datasource.api

data class PagedResult<T>(
    val items: List<T>,
    val nextPage: PageCursor? = null,
)

@JvmInline
value class PageCursor(val value: String)
