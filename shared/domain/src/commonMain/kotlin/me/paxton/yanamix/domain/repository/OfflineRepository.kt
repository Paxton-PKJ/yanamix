package me.paxton.yanamix.domain.repository

import me.paxton.yanamix.domain.download.DownloadTask
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.DownloadTaskId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId

interface OfflineRepository {
    suspend fun downloads(): DomainResult<List<DownloadTask>>

    suspend fun download(id: DownloadTaskId): DomainResult<DownloadTask>

    suspend fun requestDownload(serverId: ServerId, mediaId: MediaId): DomainResult<DownloadTask>

    suspend fun removeDownload(id: DownloadTaskId): DomainResult<Unit>
}
