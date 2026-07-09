package me.paxton.yanamix.domain.server

import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId

data class ServerProfile(
    val id: ServerId,
    val name: String,
    val baseUrl: String,
    val type: ServerType = ServerType.Unknown,
    val alternateLines: List<ServerConnectionLine> = emptyList(),
    val customIcon: ServerCustomIcon? = null,
    // 是否参与「服务器聚合模式」（ADR-0042）。默认 false = 显式选择加入，不默认拉全部服务器进聚合。
    // 与设置页的全局聚合开关（SettingsRepository.aggregationEnabled）是两个独立概念：
    // 全局开关决定聚合功能是否生效，本标记决定哪些服务器纳入聚合范围。
    val participatesInAggregation: Boolean = false,
)

data class ServerConnectionLine(
    val name: String,
    val baseUrl: String,
)
