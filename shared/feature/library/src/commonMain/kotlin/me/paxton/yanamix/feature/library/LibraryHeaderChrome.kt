package me.paxton.yanamix.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.AppBannerSeverity
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManager
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManagerItem
import me.paxton.yanamix.ui.foundation.component.ServerLogo
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.component.navigationOverlaySurface
import me.paxton.yanamix.ui.foundation.component.resolveAppBannerColors
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource
import me.paxton.yanamix.ui.foundation.theme.readableOnOverlayBackground
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 胶囊上的部分失败提示文案（ADR-0062）：只说明「有内容没刷新成功」，
 * **刻意不列**哪个库、也不列错误原因——用户明确要求提示保持非侵入且不展开细节。
 * 具体失败分区由该分区自己的 [SectionStatus] 就地表达。
 */
@Composable
internal fun libraryPartialFailureNotice(): String =
    appStringResource(AppStrings.library_partial_failure_notice)

/**
 * 媒体库左上角服务器胶囊（ADR-0043 v1.1）：做成**分区胶囊**——
 * 左分区（logo + 服务器名）点击打开分类管理弹窗，与右分区之间以竖向分隔线划开，
 * 右分区为内嵌刷新按钮（[YanamixRefreshButton]，走与三端键位同一的 [onRefresh]）。
 * 胶囊整体单一背景 + 圆角裁剪，两分区各自持有点击响应，互不干扰。
 */
@Composable
internal fun ServerBadge(
    server: ServerProfile,
    isRefreshing: Boolean,
    onManageClick: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 本轮加载有数据源失败（ADR-0062）。为 true 时在刷新按钮一侧显示一处非侵入提示，
     * **只说明有内容没刷新成功**，不列哪个库、不列错误原因（用户明确要求）。
     *
     * 放在胶囊里而不是页面顶部：顶部文本行会挤压布局、令失败瞬间整页上移；
     * 胶囊是浮层，加了提示也不改变内容区布局。
     */
    hasPartialFailure: Boolean = false,
) {
    val iconSource = serverCardIconSource(server)
    val strings = libraryCategoryEntryStrings()
    // 胶囊内容色：胶囊底在毛玻璃态会淡出为透明 + 叠磨砂遮罩，文字实际压在「内容区合成背景 + 胶囊底 +
    // 侧边栏遮罩」之上，故用浮层版判定（ADR-0050）；非毛玻璃态原样返回 onSurface（不透明胶囊底）。
    val pillContentColor = readableOnOverlayBackground(MaterialTheme.colorScheme.onSurface)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // 胶囊悬浮在推荐区 hero 封面大图 / 整窗毛玻璃背景之上，而非页面纯色背景之上。
        // 背景跟随侧边栏呈现（navigationOverlaySurface，与侧边栏共用同一 frosted 上下文与 sidebarScrimAlpha）：
        // - 非毛玻璃：不透明 surfaceContainerHigh（较页面背景抬升一档、可区分，守住「胶囊背景与页面背景不同」）。
        // - 毛玻璃：底色淡出为透明 + 叠 background 磨砂遮罩，与侧边栏同一玻璃质感、随进出毛玻璃同拍缓动。
        // 动态取色时基色随主题染色、随明暗自适应；四种开关组合下都与侧边栏保持一致，不各自漂移。
        modifier = modifier
            .widthIn(max = if (hasPartialFailure) 420.dp else 320.dp)
            .navigationOverlaySurface(shape = CircleShape),
    ) {
        // 左分区：logo + 服务器名，点击打开分类管理。weight(fill=false) 使其在触达胶囊上限时
        // 收缩并让服务器名省略，同时把右分区（分隔线 + 刷新按钮）留在固定宽度。
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(if (hasPartialFailure) 1.2f else 1f, fill = false)
                .clickable(
                    role = Role.Button,
                    onClick = onManageClick,
                    onClickLabel = strings.openManager,
                )
                .padding(start = spacingM, end = spacingS, top = spacingS, bottom = spacingS),
        ) {
            if (iconSource != null) {
                ServerLogo(
                    icon = iconSource,
                    modifier = Modifier.size(32.dp),
                )
                Spacer(modifier = Modifier.width(spacingS))
            }
            Text(
                text = server.name,
                style = MaterialTheme.typography.titleSmall,
                color = pillContentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        // 分区分隔线：区分「管理」与「刷新」两个可点区域。
        Box(
            modifier = Modifier
                .height(24.dp)
                .width(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
        // 部分失败提示（ADR-0062）：紧贴刷新按钮左侧，是全页唯一一处失败提示。
        // 放在胶囊内而非页面内容区，使「有几个分区失败」完全不影响页面布局——这正是取代
        // 原先内容区顶部错误文本行的理由（那行会挤压布局、令失败瞬间整页上移）。
        // 刻意不列库名与错误原因：具体失败分区由该分区自己的 SectionStatus 就地表达。
        if (hasPartialFailure) {
            val warningColors = resolveAppBannerColors(
                severity = AppBannerSeverity.Warning,
                colorScheme = MaterialTheme.colorScheme,
            )
            val notice = libraryPartialFailureNotice()
            Surface(
                shape = CircleShape,
                color = warningColors.containerColor,
                contentColor = warningColors.contentColor,
                border = BorderStroke(1.dp, warningColors.borderColor),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(start = spacingS)
                    .statusLiveRegion(StatusLiveRegionRole.Status, mergeDescendants = true),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = warningColors.iconColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.labelSmall,
                        color = warningColors.contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        // 右分区：刷新按钮（与 F5 / 菜单键位、下拉刷新共用 onRefresh）。
        // 图标默认取 LocalContentColor（本胶囊未被 Surface 设置，会固定为黑色，不随动态主题明暗切换）；
        // 显式将内容色设为与胶囊文字一致的色值，使刷新图标随主题明暗切换（与服务器名同步）。
        CompositionLocalProvider(
            LocalContentColor provides pillContentColor,
        ) {
            YanamixRefreshButton(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
            )
        }
    }
}

/**
 * 媒体库分类管理弹窗（ADR-0034）：使用应用标准居中对话框列出本服务器全部分类，
 * 复选框控制显隐、长按拖动 / 上下移动按钮调整顺序，改动经回调即时上报由状态持有方持久化。

 *
 * 标准对话框没有底部 sheet 的下拉关闭手势，不会与列表内的长按拖拽排序争抢手势；因此外层
 * 统一使用 [YanamixDialog]，拖拽与自动滚动仍由 [LibraryCategoryManager] 自身处理。
 */
@Composable
internal fun LibraryCategorySheet(
    categories: List<LibraryCategoryUi>,
    onVisibleChange: (LibraryId, Boolean) -> Unit,
    onReorder: (List<LibraryId>) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = libraryCategoryEntryStrings()
    YanamixDialog(
        title = strings.managerTitle,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = strings.close,
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        if (categories.isEmpty()) {
            Text(
                text = strings.emptyCategories,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = spacingM),
            )
        } else {
            LibraryCategoryManager(
                items = categories.map {
                    LibraryCategoryManagerItem(library = it.library, visible = it.visible)
                },
                onVisibilityChanged = onVisibleChange,
                onOrderChanged = onReorder,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(
                    top = spacingS,
                    bottom = spacingS,
                ),
            )
        }
    }
}

private data class LibraryCategoryEntryStrings(
    val openManager: String,
    val managerTitle: String,
    val emptyCategories: String,
    val close: String,
)

@Composable
private fun libraryCategoryEntryStrings(): LibraryCategoryEntryStrings =
    LibraryCategoryEntryStrings(
        openManager = appStringResource(AppStrings.library_category_open_manager),
        managerTitle = appStringResource(AppStrings.server_category_manager_title),
        emptyCategories = appStringResource(AppStrings.server_category_manager_empty),
        close = appStringResource(AppStrings.common_close),
    )
