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
        val sessionsPlaying: EmbyEndpoint = path("Sessions", "Playing")
        val sessionsPlayingProgress: EmbyEndpoint = path("Sessions", "Playing", "Progress")
        val sessionsPlayingStopped: EmbyEndpoint = path("Sessions", "Playing", "Stopped")
        val itemCounts: EmbyEndpoint = path("Items", "Counts")

        fun userViews(userId: String): EmbyEndpoint = path("Users", userId, "Views")

        fun userItems(userId: String): EmbyEndpoint = path("Users", userId, "Items")

        fun userLatestItems(userId: String): EmbyEndpoint = path("Users", userId, "Items", "Latest")

        fun userSuggestions(userId: String): EmbyEndpoint = path("Users", userId, "Suggestions")

        fun userResumeItems(userId: String): EmbyEndpoint = path("Users", userId, "Items", "Resume")

        fun genres(): EmbyEndpoint = path("Genres")

        fun userItem(userId: String, itemId: String): EmbyEndpoint = path("Users", userId, "Items", itemId)

        fun userPlayedItem(userId: String, itemId: String): EmbyEndpoint = path("Users", userId, "PlayedItems", itemId)

        fun userFavoriteItem(userId: String, itemId: String): EmbyEndpoint = path("Users", userId, "FavoriteItems", itemId)

        fun itemTypes(): EmbyEndpoint = path("ItemTypes")

        fun tags(): EmbyEndpoint = path("Tags")

        fun years(): EmbyEndpoint = path("Years")

        fun officialRatings(): EmbyEndpoint = path("OfficialRatings")

        fun seasons(seriesId: String): EmbyEndpoint = path("Shows", seriesId, "Seasons")

        fun episodes(seriesId: String): EmbyEndpoint = path("Shows", seriesId, "Episodes")

        // Emby 人物详情按人物名称寻址：GET /Persons/{Name}。
        fun person(name: String): EmbyEndpoint = path("Persons", name)

        fun persons(): EmbyEndpoint = path("Persons")

        fun searchHints(): EmbyEndpoint = path("Search", "Hints")

        fun itemImage(itemId: String, type: String): EmbyEndpoint = path("Items", itemId, "Images", type)

        // 章节缩略图按索引寻址：GET /Items/{Id}/Images/Chapter/{index}（不同于常规 /Images/{type}）。
        fun itemChapterImage(itemId: String, index: Int): EmbyEndpoint =
            path("Items", itemId, "Images", "Chapter", index.toString())

        fun itemPlaybackInfo(itemId: String): EmbyEndpoint = path("Items", itemId, "PlaybackInfo")

        fun itemAncestors(itemId: String): EmbyEndpoint = path("Items", itemId, "Ancestors")
    }
}
