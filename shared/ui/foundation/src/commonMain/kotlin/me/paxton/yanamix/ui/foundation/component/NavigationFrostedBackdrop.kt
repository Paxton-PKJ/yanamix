package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.Image
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRequest
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRole
import me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicy
import me.paxton.yanamix.ui.foundation.image.rememberImagePreloadExecutor
import me.paxton.yanamix.ui.foundation.image.rememberSettledImageSource
import me.paxton.yanamix.ui.foundation.theme.LocalFrostedPageBackground
import me.paxton.yanamix.ui.foundation.theme.SceneThemeTransitionMillis
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry

/**
 * 整页毛玻璃模式下发给侧边栏 / 底部栏的呈现上下文。[alpha] 为整片毛玻璃可视区的缓动不透明度
 * （0=完全非毛玻璃，1=完全毛玻璃；进出毛玻璃时在两者间过渡）：>0 时侧边栏走「透明 Surface + 更实遮罩」
 * 样式、选中项用半透明容器，且遮罩 / 容器颜色按 [alpha] 与非毛玻璃态插值，使整区随背景一起淡入淡出，
 * 避免遮住 app-shell 铺在全窗口的背景图（[YanamixNavigationScaffold] 提供）。
 * [sidebarScrimAlpha] 为用户可调的侧边栏遮罩不透明度（在内容区遮罩之上再叠一层，令侧边栏更「厚」）。
 * 用 CompositionLocal 下发，避免向侧边栏每一层组件透传参数。
 *
 * **动画量以 [State] 而非裸 `Float` 持有**，且本对象必须跨帧保持同一实例（调用方 `remember` 住）。
 * 原因：本上下文经 [staticCompositionLocalOf] 下发，静态语义在值变化时会**无条件重组整棵子树**、
 * 绕过一切 skip 判定——包括整个页面内容树。而 [alpha] 在进出毛玻璃的 220ms 内逐帧变化，
 * 裸值持有等于「整页每帧重组一次」，与页面切换滑动叠加即掉帧（与 [LocalFrostedPageBackground]
 * 的 ADR-0050 决策 4 同一结论）。改为 [State] 后只有真正读 [alpha] 的节点才逐帧失效。
 */
internal class NavigationFrostedContext(
    val alphaState: State<Float>,
    val sidebarScrimAlpha: Float,
) {
    /** 读取即订阅逐帧动画值：组合期读会让调用方每帧重组，能放到绘制期就放到绘制期（见类文档）。 */
    val alpha: Float get() = alphaState.value
}

internal val LocalNavigationFrosted = staticCompositionLocalOf {
    NavigationFrostedContext(
        alphaState = mutableStateOf(0f),
        sidebarScrimAlpha = DefaultNavigationFrostedSidebarExtraScrimAlpha,
    )
}

/**
 * 悬浮在导航内容区之上的浮层（如媒体库左上角服务器胶囊）跟随**侧边栏**的毛玻璃 / 纯色呈现：
 * 给 [Modifier] 叠加与侧边栏同一套「非毛玻璃不透明底 → 毛玻璃磨砂遮罩」背景，随进出毛玻璃
 * （[LocalNavigationFrosted] 的 `alpha`）缓动，与侧边栏同一驱动、同拍淡入淡出。
 *
 * - 非毛玻璃（frostedAlpha=0）：不透明 [baseColor]（默认 surfaceContainerHigh，较页面背景抬升一档、可区分）。
 * - 毛玻璃（frostedAlpha=1）：[baseColor] 淡出为透明 + 叠一层 background 半透明遮罩
 *   （alpha = 侧边栏可调的 `sidebarScrimAlpha`），与侧边栏磨砂玻璃同一遮罩强度，透出下方整窗模糊背景。
 *
 * 复用侧边栏的 frosted 上下文与 sidebarScrimAlpha，浮层与侧边栏因此始终保持同一玻璃质感、不会各自漂移。
 */
@Composable
fun Modifier.navigationOverlaySurface(
    shape: Shape,
    baseColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
): Modifier {
    val frosted = LocalNavigationFrosted.current
    val scrimColor = MaterialTheme.colorScheme.background
    return this
        .clip(shape)
        // 逐帧的毛玻璃 alpha 在**绘制期**读取：调用方的组合因此不订阅该动画值，进出毛玻璃的 220ms 内
        // 只重绘这一层，不把承载浮层的页面拖进逐帧重组（见 NavigationFrostedContext 类文档）。
        .drawBehind {
            val frostedAlpha = frosted.alpha
            drawRect(baseColor.copy(alpha = 1f - frostedAlpha))
            drawRect(scrimColor.copy(alpha = frosted.sidebarScrimAlpha * frostedAlpha))
        }
}

/**
 * 整页毛玻璃背景（媒体库 / 详情，全窗口）：由 app-shell 传入的背景图源在侧边栏与内容区之下铺一张
 * 横跨整窗（含侧边栏区域）的模糊图，形成连续的整窗毛玻璃底。图源随场景切换时用
 * [Crossfade] 平滑过渡（时长对齐 [SceneThemeTransitionMillis]，与页面动态主题色同拍）；略放大再模糊
 * 减轻裁边发硬（与 Library/Details 页内毛玻璃同思路）。
 *
 * 本层**只铺模糊图，不再画遮罩**：遮罩已按区域拆分——内容区遮罩由内容区自身底色承担
 * （见 [YanamixNavigationScaffold] 的 frostedContentPanelColor），侧边栏遮罩由侧边栏自身承担
 * （见 [SideNavigation] 的 sidebarScrimAlpha）。这样侧边栏区域不再被「整窗内容遮罩 + 侧边栏遮罩」双重
 * 覆盖，毛玻璃态侧边栏选中高亮不被压暗。
 */
@Composable
internal fun NavigationFrostedBackdrop(
    imageUrl: String?,
    blurDp: Float,
    pageTransitions: PageTransitionRegistry?,
    onBackdropSampled: (String, Image) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrimColor = MaterialTheme.colorScheme.background
    // 换图前先把新图源热到内存缓存，且等页面过渡动画结束，再推进 Crossfade 目标（见 rememberSettledImageSource）。
    // 不预热时：Crossfade 按时间推进，旧图立即开始淡出，而新层还没有像素、画的是不透明占位，
    // 于是媒体库↔详情、跨服务器媒体库互切时中段退化成纯色，等图到了才跳成新背景——即用户报的
    // 「先变实色背景再换成对应页面的毛玻璃背景」。热好再切，两个槽位都能立刻出像素，是真正的图对图过渡。
    // 不等过渡结束时：这段两张全窗模糊图的 crossfade 会与页面滑动 / 淡入淡出同时跑，掉帧。
    // 只在本层读 pageTransitions.running：读它就会重组，放在导航壳顶部会让整棵壳每次过渡起止各重组一次。
    // fullSize = true 与下方显示层同口径，故预热命中的正是显示层要用的那条内存缓存键。
    val preloadExecutor = rememberImagePreloadExecutor()
    val settledImageUrl = rememberSettledImageSource(
        url = imageUrl,
        deferAdvance = pageTransitions?.running == true,
    ) { url ->
        preloadExecutor.execute(
            ImagePreloadRequest(
                url = url,
                fullSize = true,
                role = ImagePreloadRole.SceneBackdropHandoff,
            ),
        )
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scrimColor)
            .clip(RectangleShape),
    ) {
        Crossfade(
            targetState = settledImageUrl,
            animationSpec = tween(durationMillis = SceneThemeTransitionMillis),
            label = "navigationFrostedBackdrop",
            modifier = Modifier.fillMaxSize(),
        ) { url ->
            if (url != null) {
                AsyncMediaImage(
                    url = url,
                    contentDescription = "",
                    modifier = Modifier
                        .fillMaxSize()
                        // 略放大再模糊，减轻裁边发硬（与 Library/Details 页毛玻璃背景同思路）。
                        .graphicsLayer {
                            scaleX = 1.08f
                            scaleY = 1.08f
                        }
                        // 离屏 layer #1（整窗）：BlurEffect ⇒ 每次合成都要重跑卷积。
                        .blur(blurDp.dp),
                    contentScale = ContentScale.Crop,
                    placeholderLabel = null,
                    // 换图由外层 Crossfade 负责过渡；层内命中缓存时不额外播一遍加载动画。
                    transitionPolicy = ImageTransitionPolicy.Preload,
                    fullSize = true,
                    // 上报本层捕获的 url + 原图，供导航壳采样平均色判文本可读性（ADR-0050）。
                    // 采样用原图而非模糊后画面：平均色与模糊无关，且模糊只发生在渲染层、取不到位图。
                    onImageLoaded = { image -> onBackdropSampled(url, image) },
                )
            } else {
                Box(Modifier.fillMaxSize().background(scrimColor))
            }
        }
    }
}
