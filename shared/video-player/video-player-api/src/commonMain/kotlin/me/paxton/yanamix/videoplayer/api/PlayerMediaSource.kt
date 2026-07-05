package me.paxton.yanamix.videoplayer.api

data class PlayerMediaSource(
    val id: String,
    val uri: String,
    val delivery: PlayerMediaDelivery? = null,
    val container: String? = null,
    val mimeType: String? = null,
    val path: String? = null,
    val sizeBytes: Long? = null,
    val tracks: PlayerTracks = PlayerTracks(),
    val requiredHttpHeaders: Map<String, String> = emptyMap(),
    val selectedTracks: SelectedTrackState = SelectedTrackState(sourceId = id),
)

enum class PlayerMediaDelivery {
    Direct,
    Transcoded,
}
