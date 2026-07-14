package me.paxton.yanamix.datasource.emby.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import me.paxton.yanamix.domain.media.MediaCollectionCounts

@Serializable
internal data class EmbyItemCountsDto(
    @SerialName("MovieCount") val movieCount: Int? = null,
    @SerialName("SeriesCount") val seriesCount: Int? = null,
    @SerialName("EpisodeCount") val episodeCount: Int? = null,
    @SerialName("ArtistCount") val artistCount: Int? = null,
    @SerialName("ProgramCount") val programCount: Int? = null,
    @SerialName("TrailerCount") val trailerCount: Int? = null,
    @SerialName("SongCount") val songCount: Int? = null,
    @SerialName("AlbumCount") val albumCount: Int? = null,
    @SerialName("MusicVideoCount") val musicVideoCount: Int? = null,
    @SerialName("BoxSetCount") val boxSetCount: Int? = null,
    @SerialName("BookCount") val bookCount: Int? = null,
    @SerialName("ItemCount") val itemCount: Int? = null,
) {
    fun toDomain(): MediaCollectionCounts = MediaCollectionCounts(
        movieCount = movieCount,
        seriesCount = seriesCount,
        episodeCount = episodeCount,
        artistCount = artistCount,
        programCount = programCount,
        trailerCount = trailerCount,
        songCount = songCount,
        albumCount = albumCount,
        musicVideoCount = musicVideoCount,
        boxSetCount = boxSetCount,
        bookCount = bookCount,
        itemCount = itemCount,
    )
}
