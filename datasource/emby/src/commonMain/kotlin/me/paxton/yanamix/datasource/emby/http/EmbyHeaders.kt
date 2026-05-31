package me.paxton.yanamix.datasource.emby.http

import me.paxton.yanamix.domain.id.UserId

internal data class EmbyClientProfile(
    val client: String = "Yanamix",
    val device: String = "Yanamix",
    val deviceId: String,
    val version: String,
)

internal data class EmbyAuthContext(
    val userId: UserId? = null,
    val accessToken: String? = null,
)

internal object EmbyHeaders {
    const val authorization = "X-Emby-Authorization"
    const val token = "X-Emby-Token"

    fun build(
        clientProfile: EmbyClientProfile,
        authContext: EmbyAuthContext = EmbyAuthContext(),
    ): Map<String, String> {
        val headers = linkedMapOf(
            authorization to authorizationValue(clientProfile, authContext.userId),
        )
        authContext.accessToken?.let { headers[token] = it }
        return headers
    }

    private fun authorizationValue(
        clientProfile: EmbyClientProfile,
        userId: UserId?,
    ): String {
        val fields = listOfNotNull(
            "Client=${quote(clientProfile.client)}",
            "Device=${quote(clientProfile.device)}",
            "DeviceId=${quote(clientProfile.deviceId)}",
            "Version=${quote(clientProfile.version)}",
            userId?.let { "UserId=${quote(it.value)}" },
        )
        return "Emby ${fields.joinToString(", ")}"
    }

    private fun quote(value: String): String = "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
}