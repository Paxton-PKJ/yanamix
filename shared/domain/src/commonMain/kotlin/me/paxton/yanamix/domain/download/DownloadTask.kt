package me.paxton.yanamix.domain.download

import me.paxton.yanamix.domain.id.DownloadTaskId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId

data class DownloadTask(
    val id: DownloadTaskId,
    val serverId: ServerId,
    val mediaId: MediaId,
    val title: String,
    val status: DownloadStatus,
    val progress: DownloadProgress = DownloadProgress(downloadedBytes = 0L),
)
