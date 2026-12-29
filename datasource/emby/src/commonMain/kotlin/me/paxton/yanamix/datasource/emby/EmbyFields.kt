package me.paxton.yanamix.datasource.emby

internal object EmbyFields {
    const val libraryImages = "PrimaryImageAspectRatio,ImageTags"
    const val lastPlayedDate = "UserDataLastPlayedDate"
    const val detail = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,People,DateCreated,ExternalUrls,Chapters,ParentLogoImageTag,CommunityRating,CriticRating,OfficialRating,PremiereDate,EndDate,Genres"
    const val person = "Overview,ProviderIds,ImageTags"
    const val mediaOverview = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags"
    const val browseAndFavorites = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,ChildCount,RecursiveItemCount"
    const val recommendations = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,Genres"
    const val batchDetails = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,DateCreated,ExternalUrls,Chapters,CommunityRating,CriticRating,OfficialRating,Genres,Tags,PremiereDate,EndDate,ChildCount,RecursiveItemCount"
    const val resume = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags"
    const val searchAndExternalIds = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,ChildCount,RecursiveItemCount"
    const val seriesChildren = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,DateCreated,ExternalUrls,Chapters,CommunityRating,CriticRating,OfficialRating,Genres"
}
