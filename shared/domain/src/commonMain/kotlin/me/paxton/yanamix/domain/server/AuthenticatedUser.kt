package me.paxton.yanamix.domain.server

data class AuthenticatedUser(
    val server: ServerProfile,
    val profile: UserProfile,
    /** 服务器会话引用；服务器未提供会话标识时为 null。不携带 access token。 */
    val session: AuthSessionRef?,
)
