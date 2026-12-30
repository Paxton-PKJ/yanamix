package me.paxton.yanamix.datasource.emby

internal object EmbyFields {
    const val libraryImages = "ImageTags"
    const val lastPlayedDate = "UserDataLastPlayedDate"
    const val detail = "Overview,ProviderIds,ImageTags,People,DateCreated,ExternalUrls,Chapters,ParentLogoImageTag,CommunityRating,CriticRating,OfficialRating,PremiereDate,EndDate,Genres"
    const val person = "Overview,ProviderIds,ImageTags"
    const val personSearch = "Overview,ImageTags"
    const val personWorks = "ImageTags"
    const val browseAndFavorites = "ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,ChildCount,RecursiveItemCount"
    const val recommendations = "Overview,ImageTags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,Genres"
    const val batchDetails = "Overview,ProviderIds,ImageTags,DateCreated,ExternalUrls,Chapters,CommunityRating,CriticRating,OfficialRating,Genres,PremiereDate,EndDate"
    const val resume = "ImageTags,Genres,Tags"
    const val searchAndExternalIds = "ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,ChildCount,RecursiveItemCount"
    const val seriesSeasons = "Overview,ImageTags,ExternalUrls,CommunityRating,CriticRating,ChildCount"
    const val seriesEpisodes = "Overview,ImageTags,DateCreated,ExternalUrls,Chapters"
    const val playbackSeriesHeader = "PremiereDate"
    const val playbackSeriesEpisodes = "ImageTags"
}
