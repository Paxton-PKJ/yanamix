package me.paxton.yanamix.domain.server

import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

data class ServerProfile(
    val id: ServerId,
    val name: String,
    val baseUrl: String,
    val type: ServerType = ServerType.Unknown,
    val alternateLines: List<ServerConnectionLine> = emptyList(),
    val customIcon: ServerCustomIcon? = null,
    // 用户自定义标签按其编辑顺序完整保存；卡片预览的两行约束不得反向截断领域数据。
    val customTags: List<String> = emptyList(),
    val serverVersion: String? = null,
    // 本地是否仍保存可恢复的登录会话；侧边栏用它表达“未登录”，但不得据此改变钉选成员或顺序。
    val loggedIn: Boolean = false,
    val loggedInUserId: UserId? = null,
    // 是否由用户显式钉在侧边栏。该状态与登录、当前服务器身份相互独立。
    val pinnedToSidebar: Boolean = false,
    // 是否参与「服务器聚合模式」（ADR-0042）。默认 false = 显式选择加入，不默认拉全部服务器进聚合。
    // 与设置页的全局聚合开关（SettingsRepository.aggregationEnabled）是两个独立概念：
    // 全局开关决定聚合功能是否生效，本标记决定哪些服务器纳入聚合范围。
    val participatesInAggregation: Boolean = false,
)

data class ServerConnectionLine(
    val name: String,
    val baseUrl: String,
)
