package me.paxton.yanamix.domain.server

import me.paxton.yanamix.domain.id.ServerId

data class ServerProfile(
    val id: ServerId,
    val name: String,
    val baseUrl: String,
    val type: ServerType = ServerType.Unknown,
    val alternateLines: List<ServerConnectionLine> = emptyList(),
)

data class ServerConnectionLine(
    val name: String,
    val baseUrl: String,
)
