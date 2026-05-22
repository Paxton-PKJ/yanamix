package me.paxton.yanamix.domain.download

enum class DownloadStatus {
    Queued,
    Downloading,
    Paused,
    Completed,
    Failed,
    Removed,
}
