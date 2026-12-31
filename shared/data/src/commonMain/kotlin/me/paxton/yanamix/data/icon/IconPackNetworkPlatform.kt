package me.paxton.yanamix.data.icon

import io.ktor.client.HttpClient

// Explicit timeouts for remote icon pack manifest and icon image requests to prevent hung sockets.
internal const val ICON_PACK_CONNECT_TIMEOUT_MS: Long = 15_000L
internal const val ICON_PACK_SOCKET_TIMEOUT_MS: Long = 30_000L
internal const val ICON_PACK_REQUEST_TIMEOUT_MS: Long = 60_000L

internal expect suspend fun resolveIconPackHostAddresses(host: String): List<ByteArray>

internal expect fun createDefaultIconPackHttpClient(): HttpClient
