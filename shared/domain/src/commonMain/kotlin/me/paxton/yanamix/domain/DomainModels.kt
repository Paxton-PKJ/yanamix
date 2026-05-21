package me.paxton.yanamix.domain

@JvmInline
value class ServerId(val value: String)

@JvmInline
value class MediaId(val value: String)

data class ServerProfile(
    val id: ServerId,
    val name: String,
    val baseUrl: String,
)

data class MediaItem(
    val id: MediaId,
    val title: String,
)
