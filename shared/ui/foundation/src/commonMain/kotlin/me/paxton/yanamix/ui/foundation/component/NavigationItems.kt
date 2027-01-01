package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

// 竖屏左上角「打开导航」汉堡浮层。返回按钮已下沉到各 NavDisplay 条目内部（PageBackAction），
// 不再由本浮层承担；此处仅在根页（无返回、visible=true）显示汉堡，push 到子页时 fadeOut 交接。
//
// [badge] 是 Drawer 内 Bottom 区各项角标的**最高档聚合**（调用点算好传入，见 ADR-0072 决策 G-5）：
// 竖屏底部导航不含同步项，收起态下积压/失败的唯一可发现入口就是这个角标——收起态看按钮，
// 展开态看抽屉里的具体项。本函数只负责渲染，不自己挑档（它拿不到 items）。
@Composable
internal fun PortraitNavigationAction(
    visible: Boolean,
    onOpenNavigation: () -> Unit,
    badge: YanamixNavigationBadge?,
    modifier: Modifier = Modifier,
    buttonFocusRequester: FocusRequester? = null,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        YanamixIconButton(
            onClick = onOpenNavigation,
            contentDescription = appStringResource(AppStrings.navigation_open),
            modifier = buttonFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier,
        ) {
            BadgedNavigationIcon(badge = badge, tagPrefix = PortraitNavigationBadgeTagPrefix) {
                Icon(
                    imageVector = Icons.Filled.Menu,
                    contentDescription = null,
                )
            }
        }
    }
}

@Composable
internal fun BottomNavigation(
    items: List<YanamixNavigationItem>,
    onItemSelected: (String) -> Unit,
) {
    NavigationBar {
        items.forEach { item ->
            NavigationBarItem(
                selected = item.selected,
                enabled = item.enabled,
                onClick = { onItemSelected(item.id) },
                icon = {
                    BadgedNavigationIcon(badge = item.badge, tagPrefix = NavigationBadgeTagPrefix) {
                        Icon(imageVector = item.icon, contentDescription = item.label)
                    }
                },
                label = { NavigationItemLabel(item) },
                alwaysShowLabel = true,
            )
        }
    }
}

@Composable
internal fun NavigationItemLabel(
    item: YanamixNavigationItem,
    singleLine: Boolean = false,
) {
    Column {
        NavigationSingleLineText(
            text = item.label,
            color = if (item.enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
            enabled = singleLine,
        )
        if (!item.enabled && item.disabledLabel != null) {
            NavigationSingleLineText(
                text = item.disabledLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                enabled = singleLine,
            )
        }
    }
}

@Composable
internal fun NavigationSingleLineText(
    text: String,
    color: Color = Color.Unspecified,
    style: TextStyle? = null,
    enabled: Boolean = true,
) {
    if (enabled) {
        if (style != null) {
            Text(
                text = text,
                color = color,
                style = style,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Text(
                text = text,
                color = color,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        if (style != null) {
            Text(
                text = text,
                color = color,
                style = style,
            )
        } else {
            Text(
                text = text,
                color = color,
            )
        }
    }
}

// 角标 tag 前缀。导航项与竖屏悬浮按钮各一套，渲染断言据此把「项上的角标」与「按钮上的聚合角标」
// 分开定位（两者可能同时存在，如 Drawer 展开时的悬浮按钮）。
internal const val NavigationBadgeTagPrefix = "navigation-badge"
private const val PortraitNavigationBadgeTagPrefix = "portrait-navigation-badge"

/**
 * 把 [badge] 以 M3 [BadgedBox] 挂在 [icon] 右上角；`badge == null` 或 `count <= 0` 时**不渲染角标**
 * ——`BadgedBox` 的 badge 槽里什么都没有，而不是渲染一个空 badge（见 [YanamixNavigationBadge]）。
 *
 * 三档取主题里三组互不相同的配色（[colors]）：notice / failure 两档落在 container 对上（浅底深字），
 * critical 用饱和的 `error`（深底白字），使「最严重」在色相与明度上都与另外两档区分得开。
 *
 * 数字用阿拉伯数字、语言中立，故不经 i18n 分支；`testTag` 是 `$tagPrefix-${severity.name}`，
 * 档位名进 tag 使三档可分别定位（不是只断言「有一个角标」）。
 *
 * **不改变项几何**：M3 [BadgedBox] 把角标挂在图标右上角、不参与宿主的内容流；侧边栏项另有定尺图标槽
 * （`SideNavigationIconBoxSize = 24.dp`，见 `SideNavigationActionSurface`）把图标与角标一起框住，
 * 故角标既不推移标签、也不撑高项——这条由 `badgeDoesNotChangeItemBoundsOrSelection` 逐边断言。
 * （竖屏底部栏走 M3 `NavigationBarItem` 自己的图标槽布局，本单**未**对它的几何做断言。）
 */
@Composable
internal fun BadgedNavigationIcon(
    badge: YanamixNavigationBadge?,
    tagPrefix: String,
    icon: @Composable () -> Unit,
) {
    BadgedBox(
        badge = {
            if (badge != null && badge.count > 0) {
                val (containerColor, contentColor) = badge.severity.colors()
                Badge(
                    containerColor = containerColor,
                    contentColor = contentColor,
                    modifier = Modifier
                        .testTag("$tagPrefix-${badge.severity.name}")
                        .statusLiveRegion(StatusLiveRegionRole.Status),
                ) {
                    Text(text = badge.count.toString())
                }
            }
        },
    ) {
        icon()
    }
}

@Composable
private fun YanamixNavigationBadgeSeverity.colors(): Pair<Color, Color> = when (this) {
    YanamixNavigationBadgeSeverity.Notice ->
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer

    YanamixNavigationBadgeSeverity.Failure ->
        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer

    YanamixNavigationBadgeSeverity.Critical ->
        MaterialTheme.colorScheme.error to MaterialTheme.colorScheme.onError
}
