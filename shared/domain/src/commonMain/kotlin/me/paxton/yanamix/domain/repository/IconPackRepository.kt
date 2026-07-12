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

    /**
     * 按给定顺序重排图标包并持久化，返回重排后的完整列表（R2 标签拖拽排序）。
     * 未包含在 [orderedIds] 中的包（例如并发导入的新包）保持相对顺序追加到末尾，避免丢失。
     */
    suspend fun reorder(orderedIds: List<IconPackId>): DomainResult<List<IconPack>>

    suspend fun cacheIcons(packId: IconPackId, iconNames: List<String>): DomainResult<IconPack>

    suspend fun deletePreview(packId: IconPackId): DomainResult<IconPackDeletePreview>

    suspend fun delete(packId: IconPackId, clearServerIcons: Boolean): DomainResult<Unit>

    suspend fun setServerIcon(serverId: ServerId, icon: IconPackIcon): DomainResult<Unit>
}

