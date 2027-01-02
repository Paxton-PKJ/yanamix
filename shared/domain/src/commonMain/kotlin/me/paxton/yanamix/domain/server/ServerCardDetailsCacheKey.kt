package me.paxton.yanamix.domain.server

import me.paxton.yanamix.domain.id.ServerId

/**
 * SettingsStore key for a server's card details cache entry.
 *
 * Shared between server-management cache storage and data-layer session invalidation hooks
 * while keeping a single per-server key so cache size measurement remains accurate.
 */
fun serverCardDetailsCacheKey(serverId: ServerId): String =
    "server_card_details_cache_${serverId.value}"
