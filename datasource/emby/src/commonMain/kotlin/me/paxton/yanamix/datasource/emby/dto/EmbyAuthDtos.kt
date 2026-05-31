package me.paxton.yanamix.datasource.emby.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class EmbyAuthenticateByNameRequestDto(
    @SerialName("Username") val username: String,
    @SerialName("Pw") val password: String,
)

@Serializable
internal data class EmbyAuthenticationResultDto(
    @SerialName("User") val user: EmbyUserDto? = null,
    @SerialName("SessionInfo") val sessionInfo: EmbySessionInfoDto? = null,
    @SerialName("AccessToken") val accessToken: String? = null,
    @SerialName("ServerId") val serverId: String? = null,
)

@Serializable
internal data class EmbyUserDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
)

@Serializable
internal data class EmbySessionInfoDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("UserId") val userId: String? = null,
    @SerialName("DeviceId") val deviceId: String? = null,
)