package me.paxton.yanamix.domain.server

data class AuthenticatedUser(
    val server: ServerProfile,
    val profile: UserProfile,
    val session: AuthSessionRef,
)
