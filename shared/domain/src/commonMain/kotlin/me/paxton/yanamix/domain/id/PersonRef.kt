package me.paxton.yanamix.domain.id

// 跨服务器定位一个演职人员：personId 用于稳定寻址与作品查询，name 仅作为 Emby 人物详情接口所需参数，不作为唯一身份。
data class PersonRef(
    val serverId: ServerId,
    val personId: PersonId,
    val name: String,
)
