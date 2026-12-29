package me.paxton.yanamix.datasource.emby.http

import me.paxton.yanamix.domain.id.UserId

/**
 * 客户端身份。[deviceId] 在首次发请求时解析：生产值来自 [EmbyDeviceIdStore]（按安装生成并持久化，读写设置是
 * 挂起操作，Koin 构造期拿不到），测试可直接给定字符串。Emby 按 DeviceId 管理设备与 token，不能所有安装共用一个值。
 */
internal class EmbyClientProfile(
    val client: String = "Yanamix",
    val device: String = "Yanamix",
    val deviceId: suspend () -> String,
    val version: String,
) {
    constructor(
        client: String = "Yanamix",
        device: String = "Yanamix",
        deviceId: String,
        version: String,
    ) : this(client = client, device = device, deviceId = { deviceId }, version = version)
}

internal data class EmbyAuthContext(
    val userId: UserId? = null,
    val accessToken: String? = null,
)

internal object EmbyHeaders {
    const val authorization = "X-Emby-Authorization"
    const val token = "X-Emby-Token"

    /** 挂起：先解析 DeviceId。解析失败（设置读写异常）原样抛出，不以固定值或空串代替。 */
    suspend fun build(
        clientProfile: EmbyClientProfile,
        authContext: EmbyAuthContext = EmbyAuthContext(),
    ): Map<String, String> {
        val headers = linkedMapOf(
            authorization to authorizationValue(clientProfile, clientProfile.deviceId(), authContext.userId),
        )
        authContext.accessToken?.let { headers.putAll(accessTokenHeaders(it)) }
        return headers
    }

    fun accessTokenHeaders(accessToken: String): Map<String, String> = mapOf(token to accessToken)

    private fun authorizationValue(
        clientProfile: EmbyClientProfile,
        deviceId: String,
        userId: UserId?,
    ): String {
        val fields = listOfNotNull(
            "Client=${quote(clientProfile.client)}",
            "Device=${quote(clientProfile.device)}",
            "DeviceId=${quote(deviceId)}",
            "Version=${quote(clientProfile.version)}",
            userId?.let { "UserId=${quote(it.value)}" },
        )
        return "Emby ${fields.joinToString(", ")}"
    }

    private fun quote(value: String): String = "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
}
