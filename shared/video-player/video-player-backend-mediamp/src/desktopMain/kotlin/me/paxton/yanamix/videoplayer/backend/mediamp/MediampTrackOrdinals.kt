package me.paxton.yanamix.videoplayer.backend.mediamp

/**
 * mpv 轨道序数映射（与 backend-mpv `MpvMediaLoader.datasourceToMpvOrdinalMap` 同一规则的本模块副本；
 * 两个后端为互相独立的模块，规则以 ADR-0023 为共同依据）：
 *
 * datasource id -> mpv 1-based ordinal，按轨道类型独立编号。mpv 按容器内出现顺序编号；Emby 流 id 为
 * 数字流索引，按该索引排序即可复现 mpv 的编号。内嵌字幕共享 sid 命名空间；外挂字幕经 `sub-add` 添加、
 * 不占序数。当 id 并非全部为数字时返回空表——此时 datasource id 原样传给 mpv。
 */
internal fun List<String>.datasourceToMpvOrdinalMap(): Map<String, String> {
    val numericIds = mapNotNull { id -> id.toIntOrNull()?.let { id to it } }
    if (numericIds.size != size) return emptyMap()
    return numericIds
        .sortedBy { it.second }
        .mapIndexed { index, (id, _) -> id to (index + 1).toString() }
        .toMap()
}
