package me.paxton.yanamix.ui.foundation.component

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector

enum class YanamixNavigationLayout {
    Bottom,
    Rail,
    Side,
}

enum class YanamixNavigationPlacement {
    Top,
    Main,
    Bottom,
}

/**
 * 导航项 badge 的严重度档位。**声明顺序即优先级**（`Notice` < `Failure` < `Critical`），
 * 竖屏悬浮按钮的聚合角标直接取 `maxByOrNull { it.severity }`。
 *
 * 档位名是 foundation 的**通用命名**，本文件不知道「同步」这件事：`Backlog` / `Failed` / `Blocked`
 * 到三档的映射由调用方（app-shell 的同步中心接线）写死，见 ADR-0072 决策 D 与 G。
 */
enum class YanamixNavigationBadgeSeverity {
    Notice,
    Failure,
    Critical,
}

/**
 * 导航项角标：档位 + 数字。
 *
 * [count] <= 0 与 `badge == null` 同效——**不渲染角标**（数字 0 没有语义；渲染一个空角标只会
 * 让用户以为「有 0 项待处理」）。调用方本就不该传 0，这里不替它兜成一个别的档位。
 */
data class YanamixNavigationBadge(
    val severity: YanamixNavigationBadgeSeverity,
    val count: Int,
)

data class YanamixNavigationItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val selected: Boolean,
    val enabled: Boolean = true,
    val disabledLabel: String? = null,
    val placement: YanamixNavigationPlacement = YanamixNavigationPlacement.Main,
    /** 项角标；null = 无（默认，既有调用点零改动）。语义见 [YanamixNavigationBadge]。 */
    val badge: YanamixNavigationBadge? = null,
    /** 可选焦点请求器，供打开覆盖层的动作项在覆盖层关闭后恢复键盘焦点。 */
    val focusRequester: FocusRequester? = null,
)

/**
 * 侧边栏中部「常用服务器」快速切换栏的单项。与 [YanamixNavigationItem] 分开建模，因为服务器项用
 * [ServerCardIconSource] 渲染服务器徽标（而非 [ImageVector]）。列表成员与顺序由仓库中的显式钉选数据决定；
 * [selected] 标记当前活跃服务器，[loggedIn] 只控制未登录提示，不改变成员或位置。
 */
data class YanamixNavigationServerItem(
    val id: String,
    val name: String,
    val icon: ServerCardIconSource?,
    val selected: Boolean,
    val loggedIn: Boolean = true,
)
