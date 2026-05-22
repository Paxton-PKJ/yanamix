package me.paxton.yanamix.domain.download

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long? = null,
)
