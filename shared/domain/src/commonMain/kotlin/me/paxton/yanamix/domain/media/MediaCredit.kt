package me.paxton.yanamix.domain.media

data class MediaCredit(
    val name: String,
    val role: String? = null,
    val category: String? = null,
    val image: MediaImage? = null,
)
