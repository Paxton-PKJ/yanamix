package me.paxton.yanamix.data.media

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class ServerRecordsDto(
    @SerialName("servers") val servers: List<ServerRecordDto> = emptyList(),
)

@Serializable
internal data class ServerRecordDto(
    @SerialName("id") val id: String,
    @SerialName("baseUrl") val baseUrl: String,
    // name/serverVersion 由 RealServerRepository 写入同一份 emby.servers JSON；此处补充反序列化，
    // 供 readSession 把本地服务器名（含用户自定义名）与版本填入 session.serverInfo。缺省 null 向后兼容旧数据。
    @SerialName("name") val name: String? = null,
    @SerialName("serverVersion") val serverVersion: String? = null,
    @SerialName("session") val session: SessionRecordDto? = null,
)

@Serializable
internal data class SessionRecordDto(
    @SerialName("sessionId") val sessionId: String,
    @SerialName("userId") val userId: String,
    @SerialName("userName") val userName: String,
)
