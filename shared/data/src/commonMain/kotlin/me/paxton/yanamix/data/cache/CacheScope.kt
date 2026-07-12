package me.paxton.yanamix.data.cache

import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

internal data class CacheScope(
    val serverId: ServerId,
    val userId: UserId,
)
