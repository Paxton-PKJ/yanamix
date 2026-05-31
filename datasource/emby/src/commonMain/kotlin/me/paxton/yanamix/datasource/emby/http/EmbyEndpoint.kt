package me.paxton.yanamix.datasource.emby.http

internal data class EmbyEndpoint(
    val pathSegments: List<String>,
) {
    companion object {
        fun path(vararg segments: String): EmbyEndpoint = EmbyEndpoint(segments.toList())

        val systemInfo: EmbyEndpoint = path("System", "Info")
        val publicSystemInfo: EmbyEndpoint = path("System", "Info", "Public")
        val authenticateByName: EmbyEndpoint = path("Users", "AuthenticateByName")
        val sessionsLogout: EmbyEndpoint = path("Sessions", "Logout")

        fun userViews(userId: String): EmbyEndpoint = path("Users", userId, "Views")

        fun userItems(userId: String): EmbyEndpoint = path("Users", userId, "Items")

        fun userItem(userId: String, itemId: String): EmbyEndpoint = path("Users", userId, "Items", itemId)

        fun seasons(seriesId: String): EmbyEndpoint = path("Shows", seriesId, "Seasons")

        fun episodes(seriesId: String): EmbyEndpoint = path("Shows", seriesId, "Episodes")

        fun itemImage(itemId: String, type: String): EmbyEndpoint = path("Items", itemId, "Images", type)

        fun itemPlaybackInfo(itemId: String): EmbyEndpoint = path("Items", itemId, "PlaybackInfo")
    }
}