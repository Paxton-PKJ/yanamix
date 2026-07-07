package me.paxton.yanamix.domain.repository

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

/**
 * 每服务器的媒体库分类显隐 + 排序偏好持久化入口（见 ADR-0034）。
 *
 * 偏好按 [ServerId] 独立存储。读取返回用户已保存的原始偏好（未与真实分类列表对齐），
 * 对齐由 [me.paxton.yanamix.domain.settings.reconcile] 在调用方完成。
 */
interface LibraryCategoryPreferenceRepository {
    suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference>

    suspend fun set(serverId: ServerId, preference: LibraryCategoryPreference): DomainResult<Unit>
}
