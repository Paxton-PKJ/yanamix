package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.PersonRef

data class MediaCredit(
    val name: String,
    val role: String? = null,
    val category: String? = null,
    val image: MediaImage? = null,
    // 可寻址到人物详情页时携带；缺少 personId / name 的演职人员只展示不可跳转。
    val personRef: PersonRef? = null,
)
