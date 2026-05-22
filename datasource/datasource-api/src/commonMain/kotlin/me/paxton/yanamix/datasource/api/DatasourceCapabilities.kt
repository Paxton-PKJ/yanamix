package me.paxton.yanamix.datasource.api

data class DatasourceCapabilities(
    val supportsConnectionTest: Boolean = true,
    val supportsSessionRestore: Boolean = false,
    val supportsSearch: Boolean = false,
    val supportsPlayback: PlaybackCapability = PlaybackCapability.None,
    val supportsPlaybackReporting: Boolean = false,
    val supportsDownload: DownloadCapability = DownloadCapability.None,
)

enum class PlaybackCapability {
    None,
    DirectStream,
    Transcoding,
    DirectStreamAndTranscoding,
}

enum class DownloadCapability {
    None,
    OriginalFile,
    TranscodedFile,
    OriginalAndTranscodedFile,
}
