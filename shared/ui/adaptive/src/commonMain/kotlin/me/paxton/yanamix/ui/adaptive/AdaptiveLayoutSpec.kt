package me.paxton.yanamix.ui.adaptive

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 统一的响应式布局规格，由 [AdaptiveScaffold] 基于实时窗口尺寸、断点迟滞与输入/形态策略派生。
 *
 * 业务页面与 foundation 布局原语通过 [LocalAdaptiveLayoutSpec] 读取本规格，从而在桌面窗口自由缩放、
 * 折叠屏/分屏变化、移动端旋转与 Android TV 十英尺模式之间统一自适应，不再各处硬编码固定间距或卡片尺寸。
 */
@Immutable
data class AdaptiveLayoutSpec(
    val windowWidth: Dp,
    val windowHeight: Dp,
    val windowSizeClass: WindowSizeClass,
    val layoutProfile: LayoutProfile,
    val orientationUi: OrientationUi,
    val adaptiveLayoutSize: AdaptiveLayoutSize,
    val isTv: Boolean,
    val pageHorizontalPadding: Dp,
    val sectionSpacing: Dp,
    val itemSpacing: Dp,
    val gridSpacing: Dp,
    val posterCardWidth: Dp,
    val posterCardHeight: Dp,
    val continueWatchingCardWidth: Dp,
    val continueWatchingCardImageHeight: Dp,
    val backdropCardMinWidth: Dp,
    val bannerCardMinWidth: Dp,
    val episodeCardMinWidth: Dp,
    val serverGridMinCellWidth: Dp,
    val readableContentMaxWidth: Dp,
    val dialogMaxWidth: Dp,
    val modalSheetMaxWidth: Dp,
    val useTwoColumnDetailsHeader: Boolean,
) {
    val isCompact: Boolean
        get() = windowSizeClass == WindowSizeClass.Compact

    val isMedium: Boolean
        get() = windowSizeClass == WindowSizeClass.Medium

    val isExpanded: Boolean
        get() = windowSizeClass == WindowSizeClass.Expanded

    val isMultiColumn: Boolean
        get() = layoutProfile != LayoutProfile.SinglePane

    /**
     * 侧滑覆盖层宽度：常规及宽窗保持 360dp 契约（ADR-0072），极窄屏（< 420dp）留出至少 48dp
     * 遮罩可点击带以便单手关闭。
     */
    fun sideSheetWidth(availableWidth: Dp = windowWidth): Dp =
        resolveSideSheetWidth(availableWidth)

    /**
     * 详情 / 演职员页顶部 Hero 高度：随视口高度按比例缩放并按档位钳制上下限，
     * 避免横屏矮窗被压扁或超宽大屏过度拉长。
     */
    fun detailsHeroHeight(viewportHeight: Dp = windowHeight): Dp {
        val (ratio, minHeight, maxHeight) = when {
            isTv || adaptiveLayoutSize == AdaptiveLayoutSize.Remote -> Triple(0.58f, 320.dp, 580.dp)
            windowSizeClass == WindowSizeClass.Compact -> Triple(0.48f, 220.dp, 420.dp)
            windowSizeClass == WindowSizeClass.Medium -> Triple(0.52f, 260.dp, 480.dp)
            else -> Triple(0.55f, 300.dp, 540.dp)
        }
        if (viewportHeight <= 0.dp) return minHeight
        val scaled = viewportHeight * ratio
        val effectiveMin = minHeight.coerceAtMost(viewportHeight)
        return scaled.coerceIn(effectiveMin, maxHeight.coerceAtLeast(effectiveMin))
    }

    companion object {
        val DefaultSideSheetWidth: Dp = 360.dp
        private val NarrowSideSheetThreshold: Dp = 420.dp
        private val NarrowSideSheetMinScrimWidth: Dp = 48.dp
        private val NarrowSideSheetMinWidth: Dp = 280.dp

        fun resolveSideSheetWidth(availableWidth: Dp): Dp {
            if (availableWidth <= 0.dp || availableWidth >= NarrowSideSheetThreshold) {
                return DefaultSideSheetWidth
            }
            return (availableWidth - NarrowSideSheetMinScrimWidth)
                .coerceAtLeast(NarrowSideSheetMinWidth.coerceAtMost(availableWidth))
                .coerceAtMost(DefaultSideSheetWidth)
        }

        /**
         * 未包在 [AdaptiveScaffold] 内时的安全默认规格（如独立组件预览/单测），
         * 与既有经典基线尺寸保持一致，避免无上下文调用点发生意外漂移。
         */
        fun default(): AdaptiveLayoutSpec = AdaptiveLayoutSpec(
            windowWidth = 720.dp,
            windowHeight = 600.dp,
            windowSizeClass = WindowSizeClass.Medium,
            layoutProfile = LayoutProfile.DualPane,
            orientationUi = OrientationUi.LandscapeUi,
            adaptiveLayoutSize = AdaptiveLayoutSize.Touch,
            isTv = false,
            pageHorizontalPadding = 16.dp,
            sectionSpacing = 16.dp,
            itemSpacing = 8.dp,
            gridSpacing = 8.dp,
            posterCardWidth = 140.dp,
            posterCardHeight = 210.dp,
            continueWatchingCardWidth = 200.dp,
            continueWatchingCardImageHeight = 112.dp,
            backdropCardMinWidth = 280.dp,
            bannerCardMinWidth = 360.dp,
            episodeCardMinWidth = 238.dp,
            serverGridMinCellWidth = 220.dp,
            readableContentMaxWidth = 720.dp,
            dialogMaxWidth = 560.dp,
            modalSheetMaxWidth = 640.dp,
            useTwoColumnDetailsHeader = false,
        )

        fun from(
            windowWidth: Dp,
            windowHeight: Dp,
            windowSizeClass: WindowSizeClass,
            layoutProfile: LayoutProfile = LayoutProfile.fromWindowSizeClass(windowSizeClass),
            orientationUi: OrientationUi = OrientationUi.fromWindowSizeClass(windowSizeClass),
            adaptiveLayoutSize: AdaptiveLayoutSize = AdaptiveLayoutSize.Touch,
            isTv: Boolean = false,
        ): AdaptiveLayoutSpec {
            val isRemote = isTv || adaptiveLayoutSize == AdaptiveLayoutSize.Remote
            if (isRemote) {
                return AdaptiveLayoutSpec(
                    windowWidth = windowWidth,
                    windowHeight = windowHeight,
                    windowSizeClass = windowSizeClass,
                    layoutProfile = layoutProfile,
                    orientationUi = orientationUi,
                    adaptiveLayoutSize = AdaptiveLayoutSize.Remote,
                    isTv = isTv,
                    pageHorizontalPadding = 24.dp,
                    sectionSpacing = 28.dp,
                    itemSpacing = 16.dp,
                    gridSpacing = 16.dp,
                    posterCardWidth = 168.dp,
                    posterCardHeight = 252.dp,
                    continueWatchingCardWidth = 272.dp,
                    continueWatchingCardImageHeight = 153.dp,
                    backdropCardMinWidth = 320.dp,
                    bannerCardMinWidth = 400.dp,
                    episodeCardMinWidth = 280.dp,
                    serverGridMinCellWidth = 280.dp,
                    readableContentMaxWidth = 840.dp,
                    dialogMaxWidth = 600.dp,
                    modalSheetMaxWidth = 680.dp,
                    useTwoColumnDetailsHeader = windowSizeClass == WindowSizeClass.Expanded,
                )
            }

            return when (windowSizeClass) {
                WindowSizeClass.Compact -> {
                    val veryNarrow = windowWidth > 0.dp && windowWidth < 400.dp
                    AdaptiveLayoutSpec(
                        windowWidth = windowWidth,
                        windowHeight = windowHeight,
                        windowSizeClass = windowSizeClass,
                        layoutProfile = layoutProfile,
                        orientationUi = orientationUi,
                        adaptiveLayoutSize = adaptiveLayoutSize,
                        isTv = false,
                        pageHorizontalPadding = if (veryNarrow) 12.dp else 16.dp,
                        sectionSpacing = 16.dp,
                        itemSpacing = 8.dp,
                        gridSpacing = 8.dp,
                        posterCardWidth = if (veryNarrow) 116.dp else 128.dp,
                        posterCardHeight = if (veryNarrow) 174.dp else 192.dp,
                        continueWatchingCardWidth = if (veryNarrow) 184.dp else 200.dp,
                        continueWatchingCardImageHeight = if (veryNarrow) 104.dp else 112.dp,
                        backdropCardMinWidth = 160.dp,
                        bannerCardMinWidth = 260.dp,
                        episodeCardMinWidth = 164.dp,
                        serverGridMinCellWidth = 220.dp,
                        readableContentMaxWidth = Dp.Unspecified,
                        dialogMaxWidth = 360.dp,
                        modalSheetMaxWidth = Dp.Unspecified,
                        useTwoColumnDetailsHeader = false,
                    )
                }

                WindowSizeClass.Medium -> AdaptiveLayoutSpec(
                    windowWidth = windowWidth,
                    windowHeight = windowHeight,
                    windowSizeClass = windowSizeClass,
                    layoutProfile = layoutProfile,
                    orientationUi = orientationUi,
                    adaptiveLayoutSize = adaptiveLayoutSize,
                    isTv = false,
                    pageHorizontalPadding = 20.dp,
                    sectionSpacing = 20.dp,
                    itemSpacing = 10.dp,
                    gridSpacing = 12.dp,
                    posterCardWidth = 140.dp,
                    posterCardHeight = 210.dp,
                    continueWatchingCardWidth = 216.dp,
                    continueWatchingCardImageHeight = 122.dp,
                    backdropCardMinWidth = 240.dp,
                    bannerCardMinWidth = 320.dp,
                    episodeCardMinWidth = 220.dp,
                    serverGridMinCellWidth = 240.dp,
                    readableContentMaxWidth = 640.dp,
                    dialogMaxWidth = 480.dp,
                    modalSheetMaxWidth = 560.dp,
                    useTwoColumnDetailsHeader = false,
                )

                WindowSizeClass.Expanded -> AdaptiveLayoutSpec(
                    windowWidth = windowWidth,
                    windowHeight = windowHeight,
                    windowSizeClass = windowSizeClass,
                    layoutProfile = layoutProfile,
                    orientationUi = orientationUi,
                    adaptiveLayoutSize = adaptiveLayoutSize,
                    isTv = false,
                    pageHorizontalPadding = 24.dp,
                    sectionSpacing = 24.dp,
                    itemSpacing = 12.dp,
                    gridSpacing = 16.dp,
                    posterCardWidth = 152.dp,
                    posterCardHeight = 228.dp,
                    continueWatchingCardWidth = 240.dp,
                    continueWatchingCardImageHeight = 135.dp,
                    backdropCardMinWidth = 280.dp,
                    bannerCardMinWidth = 360.dp,
                    episodeCardMinWidth = 240.dp,
                    serverGridMinCellWidth = 260.dp,
                    readableContentMaxWidth = 720.dp,
                    dialogMaxWidth = 560.dp,
                    modalSheetMaxWidth = 640.dp,
                    useTwoColumnDetailsHeader = true,
                )
            }
        }
    }
}

val LocalAdaptiveLayoutSpec = compositionLocalOf { AdaptiveLayoutSpec.default() }
