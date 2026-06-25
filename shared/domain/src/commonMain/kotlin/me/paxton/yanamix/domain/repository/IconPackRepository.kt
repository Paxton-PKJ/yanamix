package me.paxton.yanamix.domain.repository

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackDeletePreview
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.icon.IconPackId
import me.paxton.yanamix.domain.id.ServerId

interface IconPackRepository {
    suspend fun iconPacks(): DomainResult<List<IconPack>>

    suspend fun importOrUpdate(sourceUrl: String): DomainResult<IconPack>

    suspend fun update(packId: IconPackId): DomainResult<IconPack>

    suspend fun updateAll(): DomainResult<List<IconPack>>

    suspend fun cacheIcons(packId: IconPackId, iconNames: List<String>): DomainResult<IconPack>

    suspend fun deletePreview(packId: IconPackId): DomainResult<IconPackDeletePreview>

    suspend fun delete(packId: IconPackId, clearServerIcons: Boolean): DomainResult<Unit>

    suspend fun setServerIcon(serverId: ServerId, icon: IconPackIcon): DomainResult<Unit>
}

