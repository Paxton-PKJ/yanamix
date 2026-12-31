package me.paxton.yanamix.data.icon

import io.ktor.client.HttpClient

internal expect suspend fun resolveIconPackHostAddresses(host: String): List<ByteArray>

internal expect fun createDefaultIconPackHttpClient(): HttpClient
