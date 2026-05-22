package me.paxton.yanamix.domain.server

import me.paxton.yanamix.domain.id.UserId

data class UserProfile(
    val id: UserId,
    val displayName: String,
    val avatarUrl: String? = null,
)
