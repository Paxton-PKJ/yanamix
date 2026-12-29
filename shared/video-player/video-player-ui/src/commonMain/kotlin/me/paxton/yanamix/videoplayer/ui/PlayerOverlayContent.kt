package me.paxton.yanamix.videoplayer.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueryStats
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.icon.MingCuteIcons
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.image.AsyncLogoImage
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusL
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusS
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.mediaselect.MediaVersionNameContext
import me.paxton.yanamix.ui.mediaselect.subtitleLanguageCodeSummary
import me.paxton.yanamix.ui.mediaselect.trackLanguageCodeSummary
import me.paxton.yanamix.ui.mediaselect.versionDisplayNames
import me.paxton.yanamix.ui.mediaselect.versionTags
import me.paxton.yanamix.ui.mediaselect.versionTitle
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerEpisode
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

// OverlayAutoHideDelay / OverlayFadeDuration 已上移到 PlayerSideActions.kt：锁定层的解除按钮需要复用
// 同一节奏，不能各拍一份时长。
private val PlayerIconButtonSize = 48.dp
private val PlayerMenuMinWidth = 220.dp
private val PlayerMenuVerticalPadding = 8.dp

// 缓冲段透明度：需低于 slider 的 active track（已播放）、高于其 inactive track（未缓冲），
// 形成「已播放 > 已缓冲 > 未缓冲」三段递减的观感。
private const val BufferedTrackAlpha = 0.38f

// 进度条轨道几何：取自 M3 SliderTokens 的实测值（material3 1.11.0-alpha07，反编译静态初始化段读出）。
// 为什么必须在此定义而不是复用 M3：这三个量在 androidx.compose.material3.SliderKt 中全部是 private
// —— ThumbTrackGapSize 来自 SliderTokens.ActiveHandleLeadingSpace(6dp)，TrackInsideCornerSize 是
// 字面量 2dp，TrackHeight 来自 SliderTokens.InactiveTrackHeight(16dp)，外部无法取得。
// 而缓冲段必须与 thumb 让开同样的间隙才不会从空隙中穿过（这正是自绘 track 的原因，见 TimelineTrack）。
// 这些值由 TimelineBufferedTrackRenderTest 的像素断言守住：M3 规格变化导致不符时测试失败。
private val TimelineTrackHeight = 16.dp
private val TimelineThumbTrackGap = 6.dp
private val TimelineTrackInsideCorner = 2.dp
// thumb 尺寸同样取自 SliderTokens（HandleWidth=4dp / HandleHeight=44dp）。thumb 由本文件自绘
// （见 TimelineControl 的 thumb 插槽说明），故需要显式声明这两个量。
private val TimelineThumbWidth = 4.dp
private val TimelineThumbHeight = 44.dp

// 进度条悬停预览卡：缩略图宽 160dp（16:9 下高约 90dp，够看清画面又不遮挡视频主体）。
// Lift 是元素底边与其下方参照物之间的间距：时间抬离轨道用一份，缩略图叠在时间之上再用一份。
// 取 10dp —— thumb 高 44dp、以轨道中线为基准向上伸出 22dp，故需大于 22dp 才不压住 thumb 顶端；
// 但悬停元素的 y 偏移基准是 Slider 容器顶边而非中线，容器顶边已在 thumb 顶端之上，10dp 即足够。
private val SeekPreviewCardWidth = 160.dp
private val SeekPreviewCardLift = 10.dp
private val SeekPreviewCornerRadius = 6.dp
private const val SeekPreviewAspectRatio = 16f / 9f
private const val SeekPreviewTimeBackgroundAlpha = 0.72f

// 缩略图取图的 debounce。依据：鼠标移动事件频率极高（实测 mpv 位置上报约 13ms 一次，
// 指针事件同量级），逐事件发请求会产生请求风暴——这是用户明确要求避免的。
// 只作用于**缩略图**：悬停时间提示是纯计算、立即更新，不经过这里。
// 取 120ms —— 低于人对「图跟手」的感知阈值，又足以让快速扫动途经的位置全部被取消。
private val SeekPreviewDebounce = 120.milliseconds

// 倍速调节范围与步进（grilling Q2/Q3/Q4 共识）：范围 0.25×–4.0×；收起态 +/- 按钮 0.1× 步进；
// 展开轮盘 0.25× 档位。全部以「百分之一倍」的整数存储，避免 Float 反复累加导致的档位漂移。
private const val PlaybackSpeedMinPercent = 25
private const val PlaybackSpeedMaxPercent = 400
private const val PlaybackSpeedButtonStepPercent = 10
private const val PlaybackSpeedTickStepPercent = 25
// 三个圆角矩形按钮的半透明深色底透明度（Q11 共识：具名常量，便于统一调节可见度）。
// internal（非 private）：右侧中部入口按钮（PlayerSideActions.kt）沿用同一档底衬透明度，避免出现第二份数值。
internal const val PlaybackSpeedButtonBackgroundAlpha = 0.35f
// 展开轮盘可见档位数（奇数，中心档与收起态数值按钮对齐）。上下各留 (n/2) 档空白供首/末档滚到中心。
private const val PlaybackSpeedWheelVisibleTicks = 5
// 展开轮盘中心高亮窗透明度（微弱高亮，标示当前选中档所在的中心行）。
private const val PlaybackSpeedWheelHighlightAlpha = 0.18f
// 单档行高 / 控件列宽度。行高统一用于收起态按钮与展开轮盘每档，保证中心档与按钮视觉对齐。
private val PlaybackSpeedTickHeight = 40.dp
// 控件列宽度：保方正感（收起态每分区 52×40dp 接近方正略扁），最宽档位文本「4.0×/400%」两侧各留约 6dp 不贴边。
private val PlaybackSpeedControlWidth = 52.dp
// 胶囊收起态总高（三分区等高：加速 / 数值 / 减速，各 PlaybackSpeedTickHeight）。
private val PlaybackSpeedCollapsedHeight = PlaybackSpeedTickHeight * 3
// 胶囊展开态总高（= 轮盘可见档数 × 单档行高）。比收起态更高，靠伸展制造动态感（grilling B-Q3）。
private val PlaybackSpeedExpandedHeight = PlaybackSpeedTickHeight * PlaybackSpeedWheelVisibleTicks
// 收起 ↔ 展开的高度伸展与内容 crossfade 共用时长（grilling B-Q5）。对齐同模块选集抽屉滑动节奏
// （EPISODE_DRAWER_SLIDE_MS=260，同属播放器 overlay 展开/收起类过渡），另立具名常量以免语义误导。
private const val PlaybackSpeedTransitionMillis = 260
// 收起态三分区之间的水平细分隔线透明度（grilling B-Q2：低透明度，仅示可点区边界，不破坏整体感）。
private const val PlaybackSpeedDividerAlpha = 0.12f

// 选集抽屉固定宽度（设计共识：右侧固定宽度抽屉，不随内容/视口伸缩）。360dp 容纳一行缩略图 + 集号/集名
// 两行文字 + 已看角标，且在手机横屏下不至于压掉过多视频画面。
private val EpisodeDrawerWidth = 360.dp
// 选集行缩略图宽度；16:9 由 aspectRatio 决定高度。行高随缩略图高度自适应。
private val EpisodeThumbnailWidth = 96.dp
// 抽屉横向滑入/滑出动画时长（毫秒）。整体抽屉仍以单块从右滑入交付透明悬浮分组，与弹幕面板同口径轻量过渡，
// 仅保证 Popup 存活到退场结束；卡片/行的弹性错峰由内部各自承担。
private const val EPISODE_DRAWER_SLIDE_MS = 260
// 选集季卡片背景不透明度：与弹幕面板 GroupCard 同口径（GROUP_CARD_ALPHA=0.72f），让半透卡片透出背后视频，
// 卡片间隙不压暗画面。原抽屉的 EPISODE_DRAWER_SURFACE_ALPHA（0.9f 整块不透明 Surface）已废弃。
private const val EPISODE_CARD_ALPHA = 0.72f

// 选集抽屉内部错峰动画：与弹幕面板 StaggeredPanelItem 完全同款——横向 spring 弹入、tween 弹出，
// 仅作用于绘制层（graphicsLayer translationX + alpha），不改变布局尺寸，避免 LazyColumn 逐项增高抖动。
// 因弹幕面板的 StaggeredPanelItem/GroupCard 为 feature/player 模块内 private，且该模块依赖本模块，
// 无法反向引用，故在此本地等价重实现，保证两处动画语义一致。
private const val EPISODE_ANIM_MS = 160
private const val EPISODE_ANIM_STAGGER_MS = 55L
// 卡内集行逐行错峰的上限：行级错峰基于「当前可视窗口内的相对位置」而非绝对列表下标，
// 故最大延迟恒被此值封顶，自动滚到第 200 集也不会出现 index×55ms 的超长延迟。
private const val EPISODE_ROW_STAGGER_CAP = 8

// 弹幕面板 Popup 退场保活时长（毫秒）。整体面板本身几乎不做视觉动画（进出交给内部各项的
// 横向弹性错峰），此值只保证 Popup 存活到最后一项退场结束再卸载，取值需 ≥ 最慢一项的
// 退场总时长（错峰延迟 + spring 稳定时间）。面板项现为 6 项（标题 + 5 张卡），收起时 index 0
// 的标题最后退场，错峰延迟 (6-1-0)×55=275ms，故此值随项数增加从 700 上调到 760 以覆盖。
private const val PANEL_HOLD_MS = 760

// 弹幕面板展开目标，供内部各分组卡片读取以决定横向弹入/弹出方向与错峰顺序。
// true=面板展开中（卡片弹入），false=面板收起中（卡片弹出）。默认 true 便于独立预览。
// public：面板内容由 feature:player 的 DanmakuControlPanel 提供，需跨模块读取该目标。
val LocalPanelExpandTarget = staticCompositionLocalOf { true }

// 选集抽屉「是否正在进出动画」信号：true 表示面板正处于打开/收起的过渡动画期（targetState 与
// currentState 不一致），false 表示已稳定。供 EpisodeStaggeredItem 区分「面板开合时入场/退场的项」
// 与「滚动被 LazyColumn 回收后重新带入视野的项」——后者不应再触发错峰动画，否则上下滚动会不断重播
// 过渡动画。默认 false（稳定），仅选集抽屉在 Popup 内提供真实值。弹幕面板用普通 Column 非懒加载、
// 项不会被回收，故不需要该信号。
val LocalPanelAnimating = staticCompositionLocalOf { false }

// overlay 可见视口尺寸，供弹幕面板内的居中弹窗（手动选集）在可见播放区正中定位。
// 桌面端 overlay HWND 可能大于真实视口，直接居中会偏移到被裁剪的预分配画布里，故下发实测视口。
// public：面板内容由 feature:player 提供，需跨模块读取。默认 Zero，取不到时由弹窗回退到窗口居中。
val LocalOverlayViewportSize = staticCompositionLocalOf { IntSize.Zero }

// overlay 根在其所属 Compose 窗口内的左上角坐标（像素）。Popup 的 PopupPositionProvider 以**窗口**坐标系
// 计算落点，而 overlay 视口未必与窗口原点重合：
// - mpv `--wid` 路径：overlay 是一个独立透明窗口、精确覆盖视频区，视口原点==窗口原点(0,0)，此值恒 Zero。
// - MediaMP Compose 画布路径：overlay 是主窗口合成树内的普通层，被侧边栏/标题栏/内边距推离窗口原点，
//   视口原点≠窗口原点。侧边抽屉与下拉菜单若仍按 (0,0)/纯视口尺寸定位，会整体偏到窗口左上（露出与
//   播放器边缘不齐的空隙、上溢下不达）。故下发 overlay 根的窗口内偏移，供 Popup 定位叠加还原到视口坐标。
// 默认 Zero 保持 mpv 路径既有行为不变（零回归）。用动态 compositionLocalOf（非 static）：原点随窗口
// resize 变化，动态 local 仅重组真正读取它的 Popup 定位器，不牵动整棵 overlay 子树（static 会全量重组，
// 徒增 resize 期开销）。
internal val LocalOverlayWindowOrigin = compositionLocalOf { IntOffset.Zero }

// Overlay top-left logo bounds. The logo keeps its aspect ratio via ContentScale.Fit inside a
// maxHeight × maxWidth allowance box: Fit maximizes the image within that box, so a WIDE logo hits the
// width cap (and stays short), a TALL logo hits the height cap (and stays narrow), a square one fits
// both. Height was previously capped at 40dp for exit-button alignment, but that squeezed a vertical
// logo into a thin sliver (40dp tall → proportionally tiny width). The height cap is raised to 96dp so
// a tall logo has real vertical room; wide logos are unaffected (still limited by the 200dp width).
private val PlayerLogoMaxHeight = 96.dp
private val PlayerLogoMaxWidth = 200.dp

private enum class PlayerOptionMenu {
    Source,
    Video,
    Audio,
    Subtitle,
    Danmaku,
    EpisodeSelection,
}

// 移动端触摸手势种类：水平=进度 seek，左半屏竖向=亮度，右半屏竖向=音量。见 ADR-0037。
private enum class PlayerGestureKind { Seek, Brightness, Volume }

// 长按滑动调速的实时可调区间。下限 1.0x：本手势语义为「加速」，实时微调不应把速度降到正常以下（设置页
// 倍率滑条下限本就 ≥1.5x，方向一致）；上限 5.0x：与设置页倍率滑条上限一致，避免滑过头落入音画严重失真的
// 极端倍速。二者是「沿用设置页既有上/下限约定」的同类约束（AGENTS.md 允许沿用现有约定），非无据新增。
private const val LONG_PRESS_SPEED_MIN = 1.0f
private const val LONG_PRESS_SPEED_MAX = 5.0f

// 长按加速的三段控制回调，由宿主 VideoPlayerUi 拥有：onStart 捕获加速前的速度与播放态并切到加速播放
// （暂停态也生效）、onAdjust 在长按滑动中实时改倍率、onEnd 松手复位到加速前状态。整体为 null 表示引擎
// 不支持变速（或未接线）→ 长按加速手势关闭（与 ADR-0037 亮度/音量能力缺席即禁用手势同口径）。
class PlayerSpeedBoostController(
    val onStart: (Float) -> Unit,
    val onAdjust: (Float) -> Unit,
    val onEnd: () -> Unit,
)

// 水平 seek 拖动的预览数据：目标绝对时间、总时长、相对起点的带符号增量（均毫秒）。供居中 HUD 显示。
private data class PlayerSeekPreview(
    val targetMillis: Long,
    val durationMillis: Long,
    val deltaMillis: Long,
)

/**
 * 控件叠加层可见性状态
 */
enum class OverlayVisibilityState {
    Visible,    // 完全可见
    FadingOut,  // 淡出动画中
    Hidden,     // 完全隐藏
}

/**
 * 播放器叠加控件内容（commonMain 共享）
 *
 * 设计为全屏 Box 布局：
 * - 顶部居中：PlaybackStateBanner
 * - 底部对齐：半透明渐变背景条 + TimelineControl + 图标控制条
 *
 * 自动隐藏逻辑：
 * - 初始状态：Visible
 * - 3秒无操作 → FadingOut → 动画完成 → Hidden
 * - 鼠标移动/点击 → Visible + 重置计时器
 *
 * 职责：
 * - 只依赖 commonMain 可用的 Local（LocalInputProfile 等）
 * - 不直接持有 MediaPlayer 实例（由调用者传递 state 与 positionProvider）
 * - 提供纯 UI 展示和回调接口
 *
 * 位置以 `positionProvider` 传入，组合期只在控件条可见时由 [PlayerPositionReadScope] 读取：位置事件不重跑本函数体，
 * 控件隐藏时也不重跑控件条；Touch 手势在事件回调中按需读取最新值。
 *
 * 使用场景：
 * - 桌面端：透明 overlay 窗口渲染此内容
 * - Android 端：Box 中 SurfaceView 之上渲染此内容
 */
@Composable
fun PlayerOverlayContent(
    state: PlayerState,
    positionProvider: () -> PlayerPosition,
    buffering: PlayerBufferingState,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    commandError: PlayerError?,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    // Stop button removed from the overlay; the command chain is kept so callers (and a future
    // keyboard/remote Stop binding) still reach MediaPlayer.stop without re-threading every layer.
    @Suppress("UNUSED_PARAMETER") onStop: () -> Unit,
    onExit: () -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    onToggleStats: (() -> Unit)? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    logoUrl: String? = null,
    // Episode caption shown above the timeline (e.g. "S01E02 · Title"); null hides it.
    episodeLabel: String? = null,
    // Whether the prev/next episode button pair is shown at all. True only for a series episode with a
    // sibling list; a movie hides the pair. When shown, a null command greys the button out (the user
    // is at the first/last episode) rather than removing it.
    showEpisodeNavigation: Boolean = false,
    onPlayPrevious: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    // 选集抽屉的数据源与切集回调。episodeContext 非空（剧集且有同季/同剧集列表）时右侧控件组显示
    // 选集入口按钮，点开右侧抽屉列出全部集；点击某集经 onPlayEpisode(opaque id) 原地切集。movie 无此二者。
    episodeContext: PlayerEpisodeContext? = null,
    mediaTitle: String? = null,
    onPlayEpisode: ((String) -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    danmakuIconState: PlayerDanmakuIconState = PlayerDanmakuIconState.EnabledUnmatched,
    // 移动端手势注入的平台副作用（仅 Touch 档位、平台提供能力时非空）：brightnessFraction/volumeFraction
    // 为当前归一化值（0..1），onBrightnessChange/onVolumeChange 为拖动中的提交回调。desktop 及无能力平台
    // 保持 null → 不启用对应竖向亮度/音量手势。水平 seek 复用既有 onSeek。见 ADR-0037。
    brightnessFraction: Float? = null,
    onBrightnessChange: ((Float) -> Unit)? = null,
    volumeFraction: Float? = null,
    onVolumeChange: ((Float) -> Unit)? = null,
    // overlay 交互 / 显示配置（宿主 feature:player 下发）：门控滑动手势、顶栏显示项与长按加速。
    // 默认值镜像 PlayerInteractionConfig 默认，未接线时行为与历史保持一致。
    interactionOptions: PlayerOverlayInteractionOptions = PlayerOverlayInteractionOptions(),
    // 进度条悬停预览缩略图的取图入口（宿主 feature:player 下发）：给定悬停位置返回图片 URL，
    // 不可用时返回 null。null 表示宿主未提供该能力 → 悬停只显示时间。
    // 用函数类型而非具体类型：本模块不依赖 shared:data，也不理解 Emby 的预览帧协议细节。
    seekPreviewImageUrl: (suspend (Duration) -> String?)? = null,
    // 长按加速回调holder（仅 Touch 档位、引擎支持变速时非空）。null → 长按加速手势整体关闭。
    speedBoost: PlayerSpeedBoostController? = null,
    // 常驻倍速控件（overlay 左中部三段列）当前倍率与选择回调。onSpeedSelected 为 null 表示引擎不支持
    // 变速（VideoPlayerUi 据 capabilities.supportsPlaybackSpeedChange 门控）→ 整列隐藏（Q12 镜像能力门控）。
    currentSpeed: PlaybackSpeed = PlaybackSpeed.Normal,
    onSpeedSelected: ((Float) -> Unit)? = null,
    // 截图入口（宿主下发）：null = 不显示入口（后端无截图能力 / 平台无保存能力 / 当前媒体无视频轨）。
    onScreenshot: (() -> Unit)? = null,
    // 截图动作进行中 / 换集窗口内：入口可见但禁用。默认 true，未接线的装配保持既有按钮语义。
    screenshotEnabled: Boolean = true,
    // 页面会话锁态。宿主（app-shell → PlayerRoute）持有并下发，本层只读。锁定时整棵 overlay 不再组合。
    // 必填：锁态必须来自页面会话那一份共享实例，给默认值会退化成「每个 overlay 自带一份互不相干的锁」。
    pageLock: PlayerPageLockState,
    // 锁入口回调（宿主下发）：非空时工具栏显示锁定按钮。锁定的前置动作（取消在途截图、抑制 native 统计）
    // 由宿主在回调里完成后才真正置锁，overlay 不直接改锁态——否则会在前置失败时把用户困在锁定态。
    onRequestLock: (() -> Unit)? = null,
    // 顶栏信息簇「剩余电量」百分比（0..100）。仅 Android 提供（BatteryManager），桌面及无能力平台为 null →
    // 顶栏不显示电量项（镜像 ADR-0037：能力缺席即隐藏）。是否真正展示还叠加 interactionOptions.showBattery 开关。
    batteryPercent: Int? = null,
    modifier: Modifier = Modifier,
) {
    // 锁定保留视频、字幕与弹幕：整棵 overlay（顶栏、信息簇、控件条、倍速列、手势 HUD、缓冲/加载提示，
    // 以及其中全部 Popup/下拉菜单）在此不再组合；锁前展开的菜单随之卸载，解锁后以默认（收起）状态重建。
    // 视频 surface 与弹幕 composable 不在这棵子树内——前者由平台内容原样挂载（组合调用点不变），
    // 后者继续绘制。解除按钮由 PlayerRoute 在更外层提供，不依赖本 overlay 是否组合。
    if (pageLock.isLocked) return

    val strings = playerOverlayStrings()
    val inputProfile = LocalInputProfile.current

    // 控件可见性状态管理
    var visibilityState by remember { mutableStateOf(OverlayVisibilityState.Visible) }
    var interactionVersion by remember { mutableIntStateOf(0) }
    var menuExpanded by remember { mutableStateOf(false) }
    var overlayViewportSize by remember { mutableStateOf(IntSize.Zero) }
    // overlay 根在其所属 Compose 窗口内的左上角坐标（物理像素）。Popup 的定位以**所属窗口**坐标系为准，
    // 而本 overlay 在不同后端下相对窗口的位置不同：mpv 后端 overlay 独占一个正好覆盖视频区的窗口，原点即
    // 窗口 (0,0)；mediamp 后端 overlay 是主窗口 Compose 树内的普通层，被侧边栏/标题栏/内容区 padding 推离
    // 窗口原点。侧边弹窗（选集/弹幕抽屉、下拉菜单）此前按窗口 (0,0)==视口原点定位，故 mediamp 下整体偏移
    // （距侧边留空、y 轴上溢下不达底）。下发实测原点，供 Popup 定位补偿该偏移。
    var overlayWindowOrigin by remember { mutableStateOf(IntOffset.Zero) }
    // 常驻倍速控件展开态：点数值按钮拉伸为 0.25 档轮盘。展开时暂停自动隐藏并挂空 Touch 手势层
    // （与 menuExpanded 同口径），避免轮盘滑动与手势/淡出竞争。收起后恢复常规行为。
    var speedWheelExpanded by remember { mutableStateOf(false) }
    // 倍速胶囊收起↔展开过渡进行中标记（B-Q10）：由 PlayerSpeedColumn 经 onTransitioningChange 回传。
    // 过渡期间与 speedWheelExpanded 同口径暂停自动隐藏，避免伸展动画中途被淡出打断。
    var speedTransitioning by remember { mutableStateOf(false) }

    // 移动端（Touch）手势的瞬时 HUD 状态：activeGesture 标记当前拖动种类（决定显示哪个 HUD 及其对侧半屏
    // 位置）；seekPreview 承载水平拖动的目标/总时长/带符号增量预览。二者随拖动开始出现、抬指清空，不引入
    // 任何计时器或残留时长阈值（见 ADR-0037）。
    var activeGesture by remember { mutableStateOf<PlayerGestureKind?>(null) }
    var seekPreview by remember { mutableStateOf<PlayerSeekPreview?>(null) }

    // pointerInput(Unit) 仅在首次组合捕获一次 lambda；手势内读取的最新值/回调经 rememberUpdatedState 透传
    // （State 身份稳定，读 .value 恒为最新），避免换集/参数变化后手势仍用旧值。
    // 位置 provider 同样经 rememberUpdatedState 透传；这里只保存 provider，不在组合期读取位置值。
    val positionProviderState = rememberUpdatedState(positionProvider)
    val brightnessState = rememberUpdatedState(brightnessFraction)
    val volumeState = rememberUpdatedState(volumeFraction)
    val onSeekState = rememberUpdatedState(onSeek)
    val onBrightnessState = rememberUpdatedState(onBrightnessChange)
    val onVolumeState = rememberUpdatedState(onVolumeChange)
    val optionsState = rememberUpdatedState(interactionOptions)
    val speedBoostState = rememberUpdatedState(speedBoost)
    // 长按加速的「基准倍率」来源：pointerInput(Unit) 只捕获一次 lambda，故当前倍率经 rememberUpdatedState 取最新值，
    // 避免用到首帧的陈旧值。长按期间宿主忽略 SpeedChanged 回报，故这里读到的恒为加速前基准（Q9 相对加速的原点）。
    val currentSpeedState = rememberUpdatedState(currentSpeed)

    // 长按加速指示器当前显示倍率：非空即在 HUD 居中显示「x.x× »」；长按触发时出现、滑动调速刷新、松手清空。
    var longPressSpeedLabel by remember { mutableStateOf<Float?>(null) }
    val haptic = LocalHapticFeedback.current

    // 自动隐藏只影响控件可见性，不作为业务超时或失败判定；固定时长来自视频播放器控制层的交互预期。
    // 倍速轮盘展开（speedWheelExpanded）与菜单展开同口径：展开期间不自动隐藏，收起后恢复计时（Q6）。
    LaunchedEffect(interactionVersion, state, menuExpanded, speedWheelExpanded, speedTransitioning) {
        // 只有在播放中且没有弹出菜单 / 倍速轮盘 / 倍速过渡进行中时才自动隐藏控件（B-Q10）
        if (state == PlayerState.Playing && !menuExpanded && !speedWheelExpanded && !speedTransitioning) {
            visibilityState = OverlayVisibilityState.Visible
            delay(OverlayAutoHideDelay)
            visibilityState = OverlayVisibilityState.FadingOut
            delay(OverlayFadeDuration)
            if (visibilityState == OverlayVisibilityState.FadingOut) {
                visibilityState = OverlayVisibilityState.Hidden
            }
        } else {
            // 非播放状态或菜单展开时始终显示控件
            visibilityState = OverlayVisibilityState.Visible
        }
    }

    // 计算控件透明度
    val targetAlpha = when (visibilityState) {
        OverlayVisibilityState.Visible -> 1f
        OverlayVisibilityState.FadingOut -> 0f
        OverlayVisibilityState.Hidden -> 0f
    }
    val overlayAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = OverlayFadeDuration.inWholeMilliseconds.toInt()),
        label = "overlayAlpha",
    )

    // 用户交互处理
    fun onUserInteraction() {
        interactionVersion += 1
        if (visibilityState == OverlayVisibilityState.Hidden ||
            visibilityState == OverlayVisibilityState.FadingOut
        ) {
            visibilityState = OverlayVisibilityState.Visible
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { overlayViewportSize = it }
            // overlay 根在**宿主窗口**中的左上原点（像素）。Popup 的 PopupPositionProvider 收到的
            // windowSize/anchorBounds 均为窗口坐标系；MediaMP 路径下 overlay 处于主窗口 Compose 树内，
            // 被侧边栏 / 标题栏 / 内容内边距挤到窗口非零偏移处，故侧栏抽屉与下拉菜单须按此原点平移，才能
            // 贴合真实播放视口（mpv 路径 overlay 独占一个恰好覆盖视口的窗口，原点恒 (0,0)，平移为零、无回归）。
            .onGloballyPositioned { coordinates ->
                overlayWindowOrigin = coordinates.positionInWindow().let { position ->
                    IntOffset(position.x.toInt(), position.y.toInt())
                }
            }
            // 指针/遥控档位：移动或按下即唤醒控件（桌面移动鼠标显控件）。触摸档位不在此唤醒——触摸的
            // 「点按唤醒」与「拖动只显 HUD、不弹控件」由下方 Touch 专用手势层统一处理（见 ADR-0037 Q10）。
            .pointerInput(inputProfile) {
                if (inputProfile != InputProfile.Touch) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            when (event.type) {
                                PointerEventType.Move,
                                PointerEventType.Press,
                                -> onUserInteraction()
                            }
                        }
                    }
                }
            }
            // 双击切换全屏：仅指针环境（桌面）生效；触摸/遥控不绑定双击手势。
            .then(
                if (inputProfile == InputProfile.Pointer && onToggleFullscreen != null) {
                    Modifier.pointerInput(onToggleFullscreen) {
                        detectTapGestures(
                            onDoubleTap = {
                                onUserInteraction()
                                onToggleFullscreen()
                            },
                        )
                    }
                } else {
                    Modifier
                },
            )
            // 移动端（Touch）手势层：水平拖动比例 seek、左半屏竖向调亮度、右半屏竖向调音量、点按唤醒控件。
            // 菜单/面板展开（menuExpanded）时挂空 Modifier 暂停手势，避免与弹层交互冲突（见 ADR-0037 Q15）。
            .then(
                if (inputProfile == InputProfile.Touch && !menuExpanded && !speedWheelExpanded) {
                    Modifier.pointerInput(Unit) {
                        detectPlayerTouchGestures(
                            currentPositionMillis = { positionProviderState.value().position.inWholeMilliseconds },
                            currentDurationMillis = { positionProviderState.value().duration?.inWholeMilliseconds ?: 0L },
                            // 亮度/音量手势门控：开关关闭时把 fraction 视作 null，直接落入既有「惰性手势」路径
                            // （不预览、不提交、不显 HUD），无需改动手势识别与换算数学。
                            currentBrightness = {
                                if (optionsState.value.brightnessGestureEnabled) brightnessState.value else null
                            },
                            currentVolume = {
                                if (optionsState.value.volumeGestureEnabled) volumeState.value else null
                            },
                            // 横向进度手势门控：关闭时该手势惰性化（仅消费事件，不 seek）。
                            seekEnabled = { optionsState.value.seekGestureEnabled },
                            onSeekPreview = { seekPreview = it },
                            onSeekCommit = { millis -> onSeekState.value(millis.milliseconds) },
                            onBrightness = { fraction -> onBrightnessState.value?.invoke(fraction) },
                            onVolume = { fraction -> onVolumeState.value?.invoke(fraction) },
                            onGestureChange = { activeGesture = it },
                            onTap = { onUserInteraction() },
                            // 长按加速门控：总开关开 + 回调holder 就绪（引擎支持变速且已接线）才启用。
                            longPressSpeedEnabled = {
                                optionsState.value.longPressSpeedEnabled && speedBoostState.value != null
                            },
                            longPressMultiplier = { optionsState.value.longPressSpeedMultiplier },
                            longPressSlideAdjustEnabled = { optionsState.value.longPressSlideAdjustEnabled },
                            // Q9 相对加速：长按倍率不再作为绝对目标速度下发，而是乘到「加速前基准倍率」上，
                            // 再夹到播放器上限 4.0×（PlaybackSpeedMaxPercent）。基准为 1.0× 时行为与旧逻辑一致（零回归）；
                            // 基准为 1.5× 时 2× 长按得到 3.0×。HUD 显示的是最终绝对速度而非配置倍率。
                            onLongPressStart = { multiplier ->
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                val absolute = longPressBoostedSpeed(currentSpeedState.value.rate, multiplier)
                                longPressSpeedLabel = absolute
                                speedBoostState.value?.onStart?.invoke(absolute)
                            },
                            onLongPressAdjust = { multiplier ->
                                val absolute = longPressBoostedSpeed(currentSpeedState.value.rate, multiplier)
                                longPressSpeedLabel = absolute
                                speedBoostState.value?.onAdjust?.invoke(absolute)
                            },
                            onLongPressEnd = {
                                longPressSpeedLabel = null
                                speedBoostState.value?.onEnd?.invoke()
                            },
                        )
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        // 顶部居中：缓冲/加载转圈（仅缓冲或加载时显示，自身门控，不受控件自动隐藏影响）
        PlaybackStateBanner(
            state = state,
            buffering = buffering,
            strings = strings,
            contentColor = Color.White,
            modifier = Modifier.align(Alignment.Center),
        )

        // 顶部状态栏（可自动隐藏，跟随控件淡出）：全屏时左上角显示退出按钮，logo 任意状态/平台都显示。
        if (visibilityState != OverlayVisibilityState.Hidden) {
            PlayerOverlayTopBar(
                showExit = isFullscreen,
                logoUrl = logoUrl.takeIf { interactionOptions.showLogo },
                contentColor = Color.White,
                strings = strings,
                alpha = overlayAlpha,
                onExit = {
                    onUserInteraction()
                    onExit()
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.55f * overlayAlpha),
                                Color.Transparent,
                            ),
                        ),
                    )
                    .padding(horizontal = spacingL, vertical = spacingM),
            )
        }

        // 顶部右上角常驻信息簇：系统时间 / 缓冲速度 / 电量。各项按对应开关 + 数据非空分别显隐；
        // 常驻显示（不随控件自动隐藏），与左上角可隐藏顶栏相互独立。见 ADR-0038。
        PlayerOverlayInfoCluster(
            showSystemTime = interactionOptions.showSystemTime,
            showBufferSpeed = interactionOptions.showBufferSpeed,
            showBattery = interactionOptions.showBattery,
            downloadRateBytesPerSec = buffering.downloadRateBytesPerSec,
            batteryPercent = batteryPercent,
            contentColor = Color.White,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(horizontal = spacingL, vertical = spacingM),
        )

        // 底部对齐：控件条（可自动隐藏）。位置只在控件条可见时、于独立读取作用域内订阅。
        if (visibilityState != OverlayVisibilityState.Hidden) {
            CompositionLocalProvider(LocalOverlayWindowOrigin provides overlayWindowOrigin) {
                PlayerPositionReadScope(positionProvider) { position ->
                    PlayerOverlayControls(
                        state = state,
                        position = position,
                        cachedRanges = buffering.cachedRanges,
                        tracks = tracks,
                        selected = selected,
                        sources = sources,
                        commandError = commandError,
                        seekPreviewImageUrl = seekPreviewImageUrl,
                        showSeekPreviewThumbnails = interactionOptions.showSeekPreviewThumbnails,
                        onPlayPause = {
                            onUserInteraction()
                            onPlayPause()
                        },
                        onSeek = { seekPos ->
                            onUserInteraction()
                            onSeek(seekPos)
                        },
                        onVideoSelected = {
                            onUserInteraction()
                            onVideoSelected(it)
                        },
                        onAudioSelected = {
                            onUserInteraction()
                            onAudioSelected(it)
                        },
                        onSubtitleSelected = {
                            onUserInteraction()
                            onSubtitleSelected(it)
                        },
                        onSourceSelected = {
                            onUserInteraction()
                            onSourceSelected(it)
                        },
                        onToggleStats = onToggleStats?.let { toggle ->
                            {
                                onUserInteraction()
                                toggle()
                            }
                        },
                        isFullscreen = isFullscreen,
                        onToggleFullscreen = onToggleFullscreen?.let { toggle ->
                            {
                                onUserInteraction()
                                toggle()
                            }
                        },
                        onMenuExpandedChange = { expanded ->
                            menuExpanded = expanded
                            onUserInteraction()
                        },
                        episodeLabel = episodeLabel,
                        showEpisodeNavigation = showEpisodeNavigation,
                        onPlayPrevious = onPlayPrevious?.let { play ->
                            {
                                onUserInteraction()
                                play()
                            }
                        },
                        onPlayNext = onPlayNext?.let { play ->
                            {
                                onUserInteraction()
                                play()
                            }
                        },
                        episodeContext = episodeContext,
                        versionNameContext = overlayVersionNameContext(mediaTitle, episodeContext),
                        onPlayEpisode = onPlayEpisode?.let { play ->
                            { episodeId ->
                                onUserInteraction()
                                play(episodeId)
                            }
                        },
                        danmakuPanelContent = danmakuPanelContent,
                        danmakuIconState = danmakuIconState,
                        strings = strings,
                        contentColor = Color.White,
                        errorColor = MaterialTheme.colorScheme.error,
                        alpha = overlayAlpha,
                        overlayViewportSize = overlayViewportSize,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.72f * overlayAlpha),
                                    ),
                                ),
                            )
                            .padding(horizontal = spacingL, vertical = spacingM),
                    )
                }
            }
        }

        // 常驻倍速控件（overlay 左中部）：引擎支持变速（onSpeedSelected != null）时显示。收起态为三段圆角矩形
        // 列（加速 / 数值 / 减速），点数值展开为 0.25 档垂直轮盘。整列跟随控件自动隐藏；展开轮盘则由上方
        // speedWheelExpanded 暂停自动隐藏与 Touch 手势，直到收起。能力缺席（onSpeedSelected == null）时整列不渲染。
        if (onSpeedSelected != null && visibilityState != OverlayVisibilityState.Hidden) {
            // 展开态全屏透明 scrim：捕获轮盘之外的点击并折叠（Q7 折叠方式之二「点击外部」）。放在轮盘列之前，
            // 故 z 序在其之下——列上的点击照常命中，列外任意点击落到 scrim 被消费折叠。仅展开时存在。
            if (speedWheelExpanded) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures {
                                speedWheelExpanded = false
                                onUserInteraction()
                            }
                        },
                )
            }
            PlayerSpeedColumn(
                currentSpeed = currentSpeed,
                expanded = speedWheelExpanded,
                onExpandedChange = { expanded ->
                    speedWheelExpanded = expanded
                    onUserInteraction()
                },
                onSpeedSelected = { rate ->
                    onUserInteraction()
                    onSpeedSelected(rate)
                },
                onTransitioningChange = { speedTransitioning = it },
                strings = strings,
                contentColor = Color.White,
                alpha = overlayAlpha,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = spacingL),
            )
        }

        // 右侧中部：锁定 / 截图两个入口（纵向，锁定在上、截图在下）。走共享 PlayerSideActionColumn，
        // 使几何与锁定层（PlayerPageLockOverlay）的解除按钮**同源**——同一 48dp 槽 + 同一间距，
        // 锁定前后上槽落在同一矩形。与底栏同口径跟随 overlayAlpha 淡入淡出、Hidden 时不组合；
        // 锁定态整棵 overlay 已提前 return（整列不组合）。位置相对**播放器区域**（本 Box）垂直居中、右对齐：
        // 窗口态与全屏态一致，且避开底栏（已移出）与顶部右上的 Anime4K / 信息簇。
        if (visibilityState != OverlayVisibilityState.Hidden && (onRequestLock != null || onScreenshot != null)) {
            PlayerSideActionColumn(
                top = onRequestLock?.let { request ->
                    PlayerSideAction(
                        icon = Icons.Filled.Lock,
                        label = strings.lock,
                        onClick = {
                            onUserInteraction()
                            request()
                        },
                    )
                },
                bottom = onScreenshot?.let { take ->
                    // 能力已由宿主门控（onScreenshot 非空＝后端支持截图 + 平台有保存器 + 有视频轨）；
                    // 这里叠加忙态 / 换集窗口 / 锁定前置的可用性：这些时刻入口可见但禁用，不排队也不隐藏。
                    PlayerSideAction(
                        icon = Icons.Filled.PhotoCamera,
                        label = strings.screenshot,
                        enabled = screenshotEnabled && state != PlayerState.Released,
                        onClick = {
                            onUserInteraction()
                            take()
                        },
                    )
                },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = spacingL),
                alpha = overlayAlpha,
            )
        }

        // 移动端手势 HUD：拖动中显示、抬指即隐藏，独立于控件自动隐藏。亮度/音量条显示在「对侧」半屏
        // （左调亮度→右显条、右调音量→左显条）；水平 seek 预览居中显示目标/总时长与带符号增量。
        PlayerGestureHudLayer(
            activeGesture = activeGesture,
            seekPreview = seekPreview,
            brightnessFraction = brightnessFraction,
            volumeFraction = volumeFraction,
            longPressSpeedLabel = longPressSpeedLabel,
            strings = strings,
        )
    }
}

// 常驻倍速控件（overlay 左中部）。整体是一颗大圆角矩形胶囊（grilling B-Q1/B-Q7：cornerRadiusL 连续底衬），
// 收起态内分三等分区（加速 / 数值 / 减速，两条低透明度细分隔线示界，B-Q2），点数值展开为 0.25 档垂直轮盘。
// 收起 ↔ 展开：胶囊高度 animateDpAsState 伸展（120↔200dp）+ 内容 Crossfade（三分区 ↔ 轮盘），共用
// PlaybackSpeedTransitionMillis（B-Q4/B-Q5）；CenterStart 锚定使中点数值/中心档原地对齐（B-Q6）。
// 过渡进行中经 onTransitioningChange 回传给宿主暂停自动隐藏（B-Q10），并锁内容点击避免叠加期歧义（B-Q9）。
// 收起 +/- 按 0.1× 步进（Q3），展开轮盘按 0.25× 档（Q2/Q4）。整体透明度跟随 overlay 淡入淡出。
@Composable
private fun PlayerSpeedColumn(
    currentSpeed: PlaybackSpeed,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSpeedSelected: (Float) -> Unit,
    onTransitioningChange: (Boolean) -> Unit,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    alpha: Float,
    modifier: Modifier = Modifier,
) {
    // 收起态数值与 +/- 以「原始百分之一倍」为准（round(rate*100)，夹到 [25,400]）——不吸附 0.25 档，
    // 这样 0.1× 步进的中间档（如 1.1×、1.35×）能如实显示；轮盘中心定位另用 0.25 档对齐（见下）。
    val rawPercent = remember(currentSpeed) {
        (currentSpeed.rate * 100).roundToInt().coerceIn(PlaybackSpeedMinPercent, PlaybackSpeedMaxPercent)
    }
    val ticks = remember {
        (PlaybackSpeedMinPercent..PlaybackSpeedMaxPercent step PlaybackSpeedTickStepPercent).toList()
    }
    // 轮盘渲染方向反转（B2-Q2）：顶部 4.0× → 底部 0.25×（越往下越慢）。ticks 本身保持升序供 +/- 按值
    // 比较（firstOrNull{it>rawPercent} 需升序），轮盘另用降序列表——其内部一切基于传入列表的 index↔percent
    // 映射自洽，故轮盘零改动即随之反向。
    val wheelTicks = remember(ticks) { ticks.reversed() }

    // 胶囊高度伸展：收起 120dp ↔ 展开 200dp，tween + FastOutSlowIn（B-Q4/B-Q5）。
    val targetHeight = if (expanded) PlaybackSpeedExpandedHeight else PlaybackSpeedCollapsedHeight
    val capsuleHeight by animateDpAsState(
        targetValue = targetHeight,
        animationSpec = tween(durationMillis = PlaybackSpeedTransitionMillis, easing = FastOutSlowInEasing),
        label = "speedCapsuleHeight",
    )
    // 过渡进行中判定：高度尚未到达目标即为过渡态。animateDpAsState 结束时精确 snap 到 target，故相等即落定。
    // 过渡态用于（B-Q9）锁内容点击、（B-Q10）经回调暂停宿主自动隐藏。首帧 height==target → 非过渡，正确。
    val transitioning = capsuleHeight != targetHeight
    LaunchedEffect(transitioning) { onTransitioningChange(transitioning) }

    Box(
        modifier = modifier
            .alpha(alpha)
            .width(PlaybackSpeedControlWidth)
            .height(capsuleHeight)
            .clip(RoundedCornerShape(cornerRadiusL))
            .background(Color.Black.copy(alpha = PlaybackSpeedButtonBackgroundAlpha)),
    ) {
        // 内容交叉淡入淡出：收起三分区 ↔ 展开轮盘。与高度伸展共用时长同步启停（B-Q4）。
        Crossfade(
            targetState = expanded,
            animationSpec = tween(durationMillis = PlaybackSpeedTransitionMillis, easing = FastOutSlowInEasing),
            label = "speedCapsuleContent",
            modifier = Modifier.fillMaxSize(),
        ) { isExpanded ->
            if (isExpanded) {
                PlaybackSpeedWheel(
                    ticks = wheelTicks,
                    // 展开定位到当前倍率最近的 0.25 档（Q4 量化对齐）。
                    centerPercent = playbackSpeedToNearestTickPercent(currentSpeed.rate),
                    onTickCentered = { percent -> onSpeedSelected(percent / 100f) },
                    onCenterTickTapped = { onExpandedChange(false) },
                    // 过渡进行中锁点击（B-Q9）：淡入淡出叠加期两套内容重叠，点击语义歧义，落定后才响应。
                    interactive = !transitioning,
                    contentColor = contentColor,
                )
            } else {
                PlaybackSpeedCollapsedContent(
                    rawPercent = rawPercent,
                    onIncrease = {
                        // 对齐轮盘 0.25 档递增：跳到严格大于当前值的最近档（当前在档上则进一档；若因长按
                        // 加速落在档间则吸附到上方最近档）。已达最高档（4.0×）无更高档时按钮已 disabled。
                        val next = ticks.firstOrNull { it > rawPercent }
                        if (next != null) onSpeedSelected(next / 100f)
                    },
                    onDecrease = {
                        // 对齐轮盘 0.25 档递减：跳到严格小于当前值的最近档。已达最低档（0.25×）时按钮已 disabled。
                        val next = ticks.lastOrNull { it < rawPercent }
                        if (next != null) onSpeedSelected(next / 100f)
                    },
                    onValueTapped = { onExpandedChange(true) },
                    interactive = !transitioning,
                    strings = strings,
                    contentColor = contentColor,
                )
            }
        }
    }
}

// 收起态三等分内容（无自身底衬，底衬由外层胶囊统一提供）：加速（+0.1，触顶禁用）/ 数值（点击展开轮盘）/
// 减速（-0.1，触底禁用）。三区 weight(1f) 均分胶囊高度，之间夹两条低透明度细分隔线（B-Q2）；分隔线属本
// 内容层，展开时随 Crossfade 一起淡出（B-Q11）。interactive=false（过渡中）时整体不响应点击（B-Q9）。
@Composable
private fun PlaybackSpeedCollapsedContent(
    rawPercent: Int,
    onIncrease: () -> Unit,
    onDecrease: () -> Unit,
    onValueTapped: () -> Unit,
    interactive: Boolean,
    strings: PlayerOverlayStrings,
    contentColor: Color,
) {
    // 收起态三分区用 requiredHeight 恒定为收起态高度 + 顶部对齐锚定（B2-Q5）：与轮盘同理，Crossfade 期间
    // 胶囊高度在 120↔200dp 伸展，若三分区 fillMaxSize 会跟着每帧重新三等分、字体上下窜动。固定 120dp 令其
    // 尺寸恒定；展开动画期间超出/不足部分随 Crossfade 淡出，顶部锚定使其不窜动。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .requiredHeight(PlaybackSpeedCollapsedHeight),
    ) {
        SpeedCapsuleSegment(
            onClick = onIncrease,
            enabled = interactive && rawPercent < PlaybackSpeedMaxPercent,
            contentDescription = strings.increaseSpeed,
            modifier = Modifier.weight(1f),
        ) { enabled ->
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                tint = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
            )
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = contentColor.copy(alpha = PlaybackSpeedDividerAlpha),
        )
        SpeedCapsuleSegment(
            onClick = onValueTapped,
            enabled = interactive,
            contentDescription = strings.playbackSpeed,
            modifier = Modifier.weight(1f),
        ) { _ ->
            // 数值方向性滚动过渡（B3-Q1/Q2）：点 +（值增大）旧值上移出、新值从下进（向上滚）；点 −（值减小）
            // 反向。方向由 AnimatedContent 内比较 target 与上一次 initial 值判定（Q3：无需调用方传差值）。
            // 时长/曲线复用 PlaybackSpeedTransitionMillis + FastOutSlowIn，与胶囊/轮盘同节奏（Q5，零新增常量）。
            AnimatedContent(
                targetState = rawPercent,
                transitionSpec = {
                    val increasing = targetState > initialState
                    val spec = tween<IntOffset>(
                        durationMillis = PlaybackSpeedTransitionMillis,
                        easing = FastOutSlowInEasing,
                    )
                    val fadeSpec = tween<Float>(
                        durationMillis = PlaybackSpeedTransitionMillis,
                        easing = FastOutSlowInEasing,
                    )
                    if (increasing) {
                        // 值增大：新值从下方滑入、旧值向上滑出（视觉“往上滚”）。
                        (slideInVertically(spec) { it } + fadeIn(fadeSpec))
                            .togetherWith(slideOutVertically(spec) { -it } + fadeOut(fadeSpec))
                    } else {
                        // 值减小：新值从上方滑入、旧值向下滑出。
                        (slideInVertically(spec) { -it } + fadeIn(fadeSpec))
                            .togetherWith(slideOutVertically(spec) { it } + fadeOut(fadeSpec))
                    }
                },
                // 滑出的旧值裁到分区内，不溢出盖住分隔线（Q7）。
                modifier = Modifier.clipToBounds(),
                label = "speedValueRoll",
            ) { percent ->
                Text(
                    text = formatPlaybackSpeedPercent(percent),
                    color = contentColor,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = contentColor.copy(alpha = PlaybackSpeedDividerAlpha),
        )
        SpeedCapsuleSegment(
            onClick = onDecrease,
            enabled = interactive && rawPercent > PlaybackSpeedMinPercent,
            contentDescription = strings.decreaseSpeed,
            modifier = Modifier.weight(1f),
        ) { enabled ->
            Icon(
                imageVector = Icons.Filled.Remove,
                contentDescription = null,
                tint = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
            )
        }
    }
}

// 胶囊内单个分区：无底衬（底衬在外层胶囊），仅承载点击与居中内容。contentDescription 供无障碍。
@Composable
private fun SpeedCapsuleSegment(
    onClick: () -> Unit,
    enabled: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
    content: @Composable (enabled: Boolean) -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                enabled = enabled,
                onClickLabel = contentDescription,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content(enabled)
    }
}

// 展开态 0.25 档垂直轮盘：LazyColumn + 吸附 fling，中心行为选中档。上下各留 (visible/2) 档 contentPadding
// 使首/末档也能滚到中心。中心档变化即时下发（Q3）；点中心档收起（Q7），点非中心档滚到中心。
// 无自身底衬/固定高度（B-Q13）：fillMaxSize 填满外层胶囊，底衬由胶囊统一提供，故 Crossfade 期间背景连续不闪。
@Composable
private fun PlaybackSpeedWheel(
    ticks: List<Int>,
    centerPercent: Int,
    onTickCentered: (Int) -> Unit,
    onCenterTickTapped: () -> Unit,
    interactive: Boolean,
    contentColor: Color,
) {
    val initialIndex = remember(ticks, centerPercent) {
        ticks.indexOf(centerPercent).coerceAtLeast(0)
    }
    // 从创建即定位到当前档（B-Q13-C）：initialFirstVisibleItemIndex 让首帧就落在中心行，避免 scrollToItem
    // 先渲染 0.25× 顶部再跳到中心的跳帧。配合 contentPadding=edgePadding，该 index 对齐到 viewport 中心。
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val flingBehavior = rememberSnapFlingBehavior(listState)
    val scope = rememberCoroutineScope()

    // 中心档索引（B-Q2 修 off-by-one）：直接由 snap 锚定的 firstVisibleItemIndex + 其滚动偏移派生，而非
    // 用连续像素中点 (viewportStart+viewportEnd)/2 去扫最近 item。后者曾稳态偏一档——Compose 的
    // viewportStartOffset 含 beforeContentPadding 负偏移，中点被算偏，扫出的档比高亮框物理框住的那档小 1
    // （列表里“上面”一档 = 更慢的值），故开一下就关也会误选高亮上方一档。改法：吸附完成后 centered 档恒等于
    // firstVisibleItemIndex；滚动偏移越过半档则进位到下一档。高亮框与提交值同源于 firstVisibleItemIndex，
    // 构造上不可能再错位。
    val centeredIndex by remember {
        derivedStateOf {
            val first = listState.firstVisibleItemIndex
            val itemPx = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0
            val advance = if (itemPx > 0 && listState.firstVisibleItemScrollOffset > itemPx / 2) 1 else 0
            (first + advance).coerceIn(0, ticks.lastIndex)
        }
    }

    // 中心档变化即时下发（Q3），但过渡进行中冻结提交（B-Q1）：收起/展开动画期间视口几何会抖动，若此时仍
    // 提交 centeredIndex，会把动画中途的瞬态档误当作用户选择下发（正是“关闭时选中高亮上方一档”的触发面）。
    // 仅在 interactive（非过渡态）时提交，保证关闭时下发的恒是用户最后手动停住的高亮档。
    // interactive 是普通形参，snapshotFlow 只追踪快照 State 读取，故经 rememberUpdatedState 转成 State
    // 后在 flow 内读 .value，才能让 interactive 翻转触发重算。drop(1) 跳过初始定位产生的首个（与当前相同的）
    // 值，避免冗余回写。
    val interactiveState = rememberUpdatedState(interactive)
    LaunchedEffect(Unit) {
        snapshotFlow { if (interactiveState.value) centeredIndex else null }
            .filterNotNull()
            .distinctUntilChanged()
            .drop(1)
            .collect { index ->
                if (index in ticks.indices) onTickCentered(ticks[index])
            }
    }

    val edgePadding = PlaybackSpeedTickHeight * (PlaybackSpeedWheelVisibleTicks / 2)

    // 轮盘内容用 requiredHeight 恒定为展开态高度（B-Q1-A）：普通 height 会被外层收缩中的胶囊父约束 coerce
    // 回收起态高度（200→120dp），导致 LazyColumn 视口仍随动画收缩、firstVisibleItemScrollOffset 抖动。
    // requiredHeight 无视父 max 约束，视口几何恒定；超出胶囊的部分由胶囊 clip 裁剪，收起淡出交给 Crossfade。
    // 顶部对齐消抖（B3-Q4/Q5-C）：内容盒锚定胶囊顶部而非居中。居中对齐会让 200dp 内容相对收缩中的胶囊
    // （200→120dp）每帧重算居中偏移 → 内容整体上下窜动（“胶囊带字体抖动”根因）。TopStart 令内容顶边恒锚
    // 胶囊顶部、不随高度重算，底部溢出由 clip 裁剪 + 同步淡出，伸展动态感保留而抖动消除。展开稳态 200=200
    // 完全重合，高亮框仍在正中。
    Box(
        modifier = Modifier
            .width(PlaybackSpeedControlWidth)
            .requiredHeight(PlaybackSpeedExpandedHeight),
        contentAlignment = Alignment.TopStart,
    ) {
        // 中心高亮窗：标示选中档所在中心行。轮盘用 contentPadding=edgePadding（上下各 visible/2 档）
        // 把选中档吸附到视口正中，故高亮框必须落在视口垂直中心那一行——用 Alignment.Center 覆盖父
        // Box 的 TopStart 对齐（父用 TopStart 是为消除高度伸展期的居中重算抖动，见上方注释；那只针对
        // LazyColumn 内容盒，高亮框是独立兄弟节点，须各自对齐）。此前高亮框继承 TopStart 落在顶部第 0
        // 行，与实际居中的选中档错开 (visible/2) 行，表现为「高亮停在轮盘第一个而非中央」。
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .height(PlaybackSpeedTickHeight)
                .clip(RoundedCornerShape(cornerRadiusS))
                .background(contentColor.copy(alpha = PlaybackSpeedWheelHighlightAlpha)),
        )
        LazyColumn(
            state = listState,
            flingBehavior = flingBehavior,
            contentPadding = PaddingValues(vertical = edgePadding),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(ticks) { percent ->
                val isCentered = ticks.getOrNull(centeredIndex) == percent
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(PlaybackSpeedTickHeight)
                        .clickable(enabled = interactive) {
                            if (isCentered) {
                                onCenterTickTapped()
                            } else {
                                scope.launch { listState.animateScrollToItem(ticks.indexOf(percent)) }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = formatPlaybackSpeedPercent(percent),
                        color = if (isCentered) contentColor else contentColor.copy(alpha = 0.55f),
                        style = if (isCentered) {
                            MaterialTheme.typography.titleSmall
                        } else {
                            MaterialTheme.typography.bodyMedium
                        },
                    )
                }
            }
        }
    }
}

// 移动端（Touch）触摸手势识别：一次手势 = awaitFirstDown →（越过 touchSlop）→ drag → up。
// - 越过 slop 前抬指/取消：判为点按 → onTap()（唤醒控件）；拖动不走这里，故拖动不弹控件。
// - 越过 slop：按首段位移主轴锁方向——|dx|≥|dy| 记横向 seek，否则纵向；纵向再按落点左右半屏分亮度/音量。
// 亮度/音量在拖动中实时提交（所见即所得）；seek 仅在抬指时提交一次绝对目标（镜像进度条 onValueChangeFinished，
// mpv 原生取消在途 seek 直接跳转），拖动中只更新居中预览。全程消费事件，避免误触其它层。见 ADR-0037。
private suspend fun PointerInputScope.detectPlayerTouchGestures(
    currentPositionMillis: () -> Long,
    currentDurationMillis: () -> Long,
    seekEnabled: () -> Boolean,
    currentBrightness: () -> Float?,
    currentVolume: () -> Float?,
    onSeekPreview: (PlayerSeekPreview?) -> Unit,
    onSeekCommit: (Long) -> Unit,
    onBrightness: (Float) -> Unit,
    onVolume: (Float) -> Unit,
    onGestureChange: (PlayerGestureKind?) -> Unit,
    onTap: () -> Unit,
    // 长按加速：全程惰性读取，避免手势中途配置翻转。longPressSpeedEnabled 为总门控（含引擎支持判定）；
    // longPressMultiplier 提供基准倍率；longPressSlideAdjustEnabled 决定长按后水平滑动能否调速。
    // 三段回调对应 长按触发 / 滑动调速 / 松手还原。
    longPressSpeedEnabled: () -> Boolean,
    longPressMultiplier: () -> Float,
    longPressSlideAdjustEnabled: () -> Boolean,
    onLongPressStart: (Float) -> Unit,
    onLongPressAdjust: (Float) -> Unit,
    onLongPressEnd: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        val widthPx = size.width
        val heightPx = size.height

        // 拖动起点锁定的基准值：避免手势中途跟随实时事件漂移。
        val startXFraction = if (widthPx > 0) down.position.x / widthPx else 0.5f
        val startPositionMillis = currentPositionMillis()
        val startDurationMillis = currentDurationMillis()
        val startBrightness = currentBrightness()
        val startVolume = currentVolume()
        // 起点锁定横向手势开关，避免拖动中途配置翻转（与 start* 基准值同口径）。
        val startSeekEnabled = seekEnabled()

        var accumulated = Offset.Zero

        // 阶段一：在「越过 touchSlop 锁方向」与「长按超时触发加速」之间竞速，用 AwaitPointerEventScope 自带的
        // withTimeoutOrNull（对齐 Compose detectTapGestures 的长按实现；它与指针事件派发同一时基，返回 null 即超时）。
        // - 越过 slop：返回方向手势类型（seek/亮度/音量），走原有分支（快速滑动先于超时命中，故仍能秒 seek）。
        // - 超时前抬指：置 releasedBeforeSlop，判为点按 → onTap() 唤醒控件。
        // - 超时且未抬指、未越 slop：进入长按加速分支。
        // 长按关闭时用 Long.MAX_VALUE/2 作「永不超时」哨兵（对齐 Compose，避免超时调度内部 now+timeout 溢出），
        // 单一代码路径退化为纯 slop 循环。
        val touchSlop = viewConfiguration.touchSlop
        val longPressTimeoutMs = if (longPressSpeedEnabled()) {
            viewConfiguration.longPressTimeoutMillis
        } else {
            Long.MAX_VALUE / 2
        }
        var releasedBeforeSlop = false
        val phaseOneKind = withTimeoutOrNull(longPressTimeoutMs) {
            var directional: PlayerGestureKind? = null
            while (directional == null) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null || change.changedToUpIgnoreConsumed()) {
                    releasedBeforeSlop = true
                    return@withTimeoutOrNull null
                }
                accumulated += change.positionChange()
                if (accumulated.getDistance() >= touchSlop) {
                    // 首段位移主轴决定手势类型；纵向再按落点半屏分亮度（左）/音量（右），50/50 无死区。
                    directional = if (abs(accumulated.x) >= abs(accumulated.y)) {
                        PlayerGestureKind.Seek
                    } else if (startXFraction < 0.5f) {
                        PlayerGestureKind.Brightness
                    } else {
                        PlayerGestureKind.Volume
                    }
                    change.consume()
                }
            }
            directional
        }

        // 超时前抬指：点按 → 唤醒控件。
        if (releasedBeforeSlop) {
            onTap()
            return@awaitEachGesture
        }

        // 长按超时（未越 slop、未抬指）：进入长按加速，直到松手。滑动调速开则把长按后的水平位移映射为倍率。
        if (phaseOneKind == null) {
            val baseMultiplier = longPressMultiplier()
            onLongPressStart(baseMultiplier)
            var longPressDx = 0f
            var currentMultiplier = baseMultiplier
            drag(down.id) { change ->
                if (longPressSlideAdjustEnabled()) {
                    longPressDx += change.positionChange().x
                    val adjusted = longPressAdjustedMultiplier(baseMultiplier, longPressDx, widthPx)
                    if (adjusted != currentMultiplier) {
                        currentMultiplier = adjusted
                        onLongPressAdjust(adjusted)
                    }
                }
                change.consume()
            }
            onLongPressEnd()
            return@awaitEachGesture
        }

        // 竞速由 slop 胜出：得到方向手势类型，走原有 seek/亮度/音量逻辑。
        val gestureKind: PlayerGestureKind = phaseOneKind

        // 置惰判定：横向 seek 需已知总时长（未知＝直播/未就绪，与进度条 enabled=durationMillis>0 一致）；
        // 亮度/音量需对应控制器存在（fraction 非空）。惰性手势仅消费事件，不预览、不提交、不显 HUD。
        val inert = when (gestureKind) {
            PlayerGestureKind.Seek -> startDurationMillis <= 0L || !startSeekEnabled
            PlayerGestureKind.Brightness -> startBrightness == null
            PlayerGestureKind.Volume -> startVolume == null
        }

        onGestureChange(if (inert) null else gestureKind)
        if (!inert) {
            applyPlayerGesture(
                kind = gestureKind,
                accumulated = accumulated,
                widthPx = widthPx,
                heightPx = heightPx,
                startPositionMillis = startPositionMillis,
                startDurationMillis = startDurationMillis,
                startBrightness = startBrightness,
                startVolume = startVolume,
                onSeekPreview = onSeekPreview,
                onBrightness = onBrightness,
                onVolume = onVolume,
            )
        }

        val completed = drag(down.id) { change ->
            accumulated += change.positionChange()
            if (!inert) {
                applyPlayerGesture(
                    kind = gestureKind,
                    accumulated = accumulated,
                    widthPx = widthPx,
                    heightPx = heightPx,
                    startPositionMillis = startPositionMillis,
                    startDurationMillis = startDurationMillis,
                    startBrightness = startBrightness,
                    startVolume = startVolume,
                    onSeekPreview = onSeekPreview,
                    onBrightness = onBrightness,
                    onVolume = onVolume,
                )
            }
            change.consume()
        }

        // 抬指提交：seek 送出绝对目标（仅正常抬指、非取消）；亮度/音量已在拖动中实时提交。
        if (!inert && completed && gestureKind == PlayerGestureKind.Seek) {
            onSeekCommit(seekTargetMillis(startPositionMillis, accumulated.x, widthPx, startDurationMillis))
        }
        onGestureChange(null)
        onSeekPreview(null)
    }
}

// 依手势类型把累计位移换算成对应效果：seek 更新预览、亮度/音量实时提交。startBrightness/startVolume 为 null
// 时（控制器缺席）在此层再兜一次空判，纯保护，不改变已在 inert 判定过的正常路径。
private fun applyPlayerGesture(
    kind: PlayerGestureKind,
    accumulated: Offset,
    widthPx: Int,
    heightPx: Int,
    startPositionMillis: Long,
    startDurationMillis: Long,
    startBrightness: Float?,
    startVolume: Float?,
    onSeekPreview: (PlayerSeekPreview?) -> Unit,
    onBrightness: (Float) -> Unit,
    onVolume: (Float) -> Unit,
) {
    when (kind) {
        PlayerGestureKind.Seek -> {
            val target = seekTargetMillis(startPositionMillis, accumulated.x, widthPx, startDurationMillis)
            onSeekPreview(PlayerSeekPreview(target, startDurationMillis, target - startPositionMillis))
        }
        PlayerGestureKind.Brightness -> {
            val start = startBrightness ?: return
            onBrightness(verticalAdjustFraction(start, accumulated.y, heightPx))
        }
        PlayerGestureKind.Volume -> {
            val start = startVolume ?: return
            onVolume(verticalAdjustFraction(start, accumulated.y, heightPx))
        }
    }
}

// 水平拖动 → 绝对 seek 目标：满屏宽 = 整片时长的比例映射（向右为正）。结果夹到 [0, duration]。
// 纯函数，供单测覆盖。widthPx/duration 非法（≤0）时回退到起点，避免除零。
internal fun seekTargetMillis(startMillis: Long, dxPx: Float, widthPx: Int, durationMillis: Long): Long {
    if (widthPx <= 0 || durationMillis <= 0L) {
        return startMillis.coerceIn(0L, durationMillis.coerceAtLeast(0L))
    }
    val deltaMillis = (dxPx / widthPx) * durationMillis
    return (startMillis + deltaMillis).toLong().coerceIn(0L, durationMillis)
}

// 竖向拖动 → 归一化增量：满屏高 = 整段量程的相对增量。屏幕 y 向下，向上滑（dy<0）增大，故取负号。
// 结果夹到 [0,1]。纯函数，供单测覆盖。heightPx 非法（≤0）时回退到起点。
internal fun verticalAdjustFraction(startFraction: Float, dyPx: Float, heightPx: Int): Float {
    if (heightPx <= 0) return startFraction.coerceIn(0f, 1f)
    return (startFraction - dyPx / heightPx).coerceIn(0f, 1f)
}

// seek HUD 的带符号增量文案："+00:30" / "-01:05" / "00:00"。纯函数，供单测覆盖。
internal fun formatSignedClock(deltaMillis: Long): String {
    val absSeconds = abs(deltaMillis) / 1000
    val hours = absSeconds / 3600
    val minutes = (absSeconds % 3600) / 60
    val seconds = absSeconds % 60
    val body = if (hours > 0) {
        "$hours:${minutes.twoDigits()}:${seconds.twoDigits()}"
    } else {
        "${minutes.twoDigits()}:${seconds.twoDigits()}"
    }
    val sign = when {
        deltaMillis > 0 -> "+"
        deltaMillis < 0 -> "-"
        else -> ""
    }
    return "$sign$body"
}

// 长按后水平滑动 → 倍率：满屏宽 = [MIN, MAX] 全量程的相对增量（向右加速），以长按基准倍率为原点，
// 结果夹到 [LONG_PRESS_SPEED_MIN, LONG_PRESS_SPEED_MAX]。纯函数，供单测覆盖。widthPx 非法（≤0）时回退到基准。
internal fun longPressAdjustedMultiplier(base: Float, dxPx: Float, widthPx: Int): Float {
    if (widthPx <= 0) return base.coerceIn(LONG_PRESS_SPEED_MIN, LONG_PRESS_SPEED_MAX)
    val span = LONG_PRESS_SPEED_MAX - LONG_PRESS_SPEED_MIN
    return (base + (dxPx / widthPx) * span).coerceIn(LONG_PRESS_SPEED_MIN, LONG_PRESS_SPEED_MAX)
}

// Q9 相对长按加速：把配置的长按倍率乘到「加速前基准速度」上，得到最终绝对速度，再夹到播放器上限 4.0×
// （PlaybackSpeedMaxPercent / 100）。下限只做正数保护（base>0 由 PlaybackSpeed 保证，multiplier≥1）。
// 基准 1.0× 时结果 == multiplier（与旧绝对逻辑零回归）；基准 1.5×、倍率 2× → 3.0×；基准 3× 倍率 2× → 夹到 4.0×。
// 纯函数，供单测覆盖。
internal fun longPressBoostedSpeed(baseRate: Float, multiplier: Float): Float =
    (baseRate * multiplier).coerceAtMost(PlaybackSpeedMaxPercent / 100f)

// 长按加速 HUD 的倍率文案：统一补足两位小数 + "×"，如 "2.00×"、"2.25×"。长按加速值 = 基准档 × 配置倍率，
// 可能带百分位（如 1.5×1.5=2.25），故四舍五入到百分位并补两位，与档位文案 formatPlaybackSpeedPercent 对齐。
// 纯数字/符号指示，语言中立，无需本地化。纯函数，供单测覆盖。
internal fun formatSpeedMultiplier(multiplier: Float): String {
    val percent = (multiplier * 100).roundToInt()
    val whole = percent / 100
    val hundredths = percent % 100
    val fraction = if (hundredths < 10) "0$hundredths" else "$hundredths"
    return "$whole.$fraction×"
}

// 常驻倍速控件的档位文案：统一补足两位小数 + "×"。入参为「百分之一倍」整数：
// 100→"1.00×"、125→"1.25×"、150→"1.50×"、400→"4.00×"。0.25 步进最多两位小数，故百分位补零即可对齐两位。
// 纯数字/符号指示，语言中立，无需本地化。纯函数，供单测覆盖。
internal fun formatPlaybackSpeedPercent(percent: Int): String {
    val whole = percent / 100
    val hundredths = percent % 100
    val fraction = if (hundredths < 10) "0$hundredths" else "$hundredths"
    return "$whole.$fraction×"
}

// Float 倍率 → 最接近的「百分之一倍」整数，并吸附到 0.25 档（Q4 量化对齐）后夹到 [25, 400]。
// 引擎回报的 currentSpeed 可能是任意实数（如长按加速余量或外部设置），据此对齐到最近展开档。
internal fun playbackSpeedToNearestTickPercent(rate: Float): Int {
    val rawPercent = (rate * 100).roundToInt()
    val snapped = ((rawPercent + PlaybackSpeedTickStepPercent / 2) / PlaybackSpeedTickStepPercent) *
        PlaybackSpeedTickStepPercent
    return snapped.coerceIn(PlaybackSpeedMinPercent, PlaybackSpeedMaxPercent)
}

// 缓冲下载速率 → 自动单位文案：<1024 B/s 显示「B/s」，<1024 KB/s 显示「KB/s」，否则「MB/s」（按 1024 进制）。
// KB/s、MB/s 保留一位小数，B/s 取整。纯数字/符号指示，语言中立，无需本地化。纯函数，供单测覆盖。
// 负值（不应出现）按 0 处理。
internal fun formatDownloadRate(bytesPerSec: Long): String {
    val rate = bytesPerSec.coerceAtLeast(0L)
    return when {
        rate < 1024L -> "$rate B/s"
        rate < 1024L * 1024L -> {
            val tenths = (rate * 10 / 1024L)
            "${tenths / 10}.${tenths % 10} KB/s"
        }
        else -> {
            val tenths = (rate * 10 / (1024L * 1024L))
            "${tenths / 10}.${tenths % 10} MB/s"
        }
    }
}

// 移动端手势 HUD 层：铺满 overlay，仅在拖动中按 activeGesture 渲染对应反馈。空布局节点无 pointer 修饰，
// 不参与命中测试，不会截走底层手势事件。
@Composable
private fun BoxScope.PlayerGestureHudLayer(
    activeGesture: PlayerGestureKind?,
    seekPreview: PlayerSeekPreview?,
    brightnessFraction: Float?,
    volumeFraction: Float?,
    longPressSpeedLabel: Float?,
    strings: PlayerOverlayStrings,
) {
    // 竖向亮度/音量条：各自居中于「对侧」半屏。左半屏调亮度→亮度条落右半屏；右半屏调音量→音量条落左半屏。
    if (activeGesture == PlayerGestureKind.Brightness || activeGesture == PlayerGestureKind.Volume) {
        Row(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                if (activeGesture == PlayerGestureKind.Volume && volumeFraction != null) {
                    GestureValueBar(
                        icon = Icons.AutoMirrored.Filled.VolumeUp,
                        label = strings.volume,
                        fraction = volumeFraction,
                    )
                }
            }
            Box(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                if (activeGesture == PlayerGestureKind.Brightness && brightnessFraction != null) {
                    GestureValueBar(
                        icon = Icons.Filled.BrightnessHigh,
                        label = strings.brightness,
                        fraction = brightnessFraction,
                    )
                }
            }
        }
    }

    // 水平 seek 预览：视口正中显示「目标 / 总时长」与带符号增量。
    if (activeGesture == PlayerGestureKind.Seek && seekPreview != null) {
        SeekPreviewHud(
            preview = seekPreview,
            modifier = Modifier.align(Alignment.Center),
        )
    }

    // 长按加速指示器：视口正中显示当前倍率 + 快进符号「»」，如「2.0× »」。非空即长按加速进行中；
    // 数字/符号语言中立，无需本地化。纯样式无胶囊底（对齐 ADR-0037 Q12），白色前景叠在视频上。
    if (longPressSpeedLabel != null) {
        Text(
            text = "${formatSpeedMultiplier(longPressSpeedLabel)} »",
            style = MaterialTheme.typography.headlineSmall,
            color = Color.White,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

// 图标 + 竖向轨（底部填充表示当前量）+ 百分比。纯样式无胶囊底（见 ADR-0037 Q12）。白色前景叠在视频上。
@Composable
private fun GestureValueBar(
    icon: ImageVector,
    label: String,
    fraction: Float,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color.White,
            modifier = Modifier.size(28.dp),
        )
        Box(
            modifier = Modifier
                .width(6.dp)
                .height(160.dp)
                .clip(RoundedCornerShape(cornerRadiusS))
                .background(Color.White.copy(alpha = 0.24f)),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(clamped)
                    .clip(RoundedCornerShape(cornerRadiusS))
                    .background(Color.White),
            )
        }
        Text(
            text = "${(clamped * 100).roundToInt()}%",
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
        )
    }
}

@Composable
private fun SeekPreviewHud(
    preview: PlayerSeekPreview,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        Text(
            text = "${preview.targetMillis.milliseconds.formatClock()} / ${preview.durationMillis.milliseconds.formatClock()}",
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
        )
        Text(
            text = formatSignedClock(preview.deltaMillis),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
        )
    }
}

@Composable
internal fun PlayerOverlayControls(
    state: PlayerState,
    position: PlayerPosition,
    // 本地可直接 Seek 的缓存区间（进度条缓存段）。来自后端的 BufferingChanged 事件，与 position
    // 是两条独立的事件流——位置事件不携带缓存信息，两者不可互相替代。
    cachedRanges: List<CachedRange>?,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    commandError: PlayerError?,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    modifier: Modifier = Modifier,
    strings: PlayerOverlayStrings = playerOverlayStrings(),
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    errorColor: Color = MaterialTheme.colorScheme.error,
    alpha: Float = 1f,
    overlayViewportSize: IntSize = IntSize.Zero,
    onToggleStats: (() -> Unit)? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    onMenuExpandedChange: (Boolean) -> Unit = {},
    episodeLabel: String? = null,
    showEpisodeNavigation: Boolean = false,
    onPlayPrevious: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    episodeContext: PlayerEpisodeContext? = null,
    versionNameContext: MediaVersionNameContext = MediaVersionNameContext(),
    onPlayEpisode: ((String) -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    danmakuIconState: PlayerDanmakuIconState = PlayerDanmakuIconState.EnabledUnmatched,
    // 进度条悬停预览：取图入口 + 缩略图开关。时间提示不受该开关控制、恒显示。
    seekPreviewImageUrl: (suspend (Duration) -> String?)? = null,
    showSeekPreviewThumbnails: Boolean = false,
) {
    val inputProfile = LocalInputProfile.current

    Column(
        modifier = modifier.alpha(alpha),
    ) {
        if (episodeLabel != null) {
            Text(
                text = episodeLabel,
                style = MaterialTheme.typography.titleSmall,
                color = contentColor,
                modifier = Modifier.padding(start = spacingS, bottom = spacingS),
            )
        }
        TimelineControl(
            position = position,
            cachedRanges = cachedRanges,
            onSeek = onSeek,
            contentColor = contentColor,
            seekPreviewImageUrl = seekPreviewImageUrl,
            showSeekPreviewThumbnails = showSeekPreviewThumbnails,
        )
        if (commandError != null) {
            Spacer(modifier = Modifier.height(spacingS))
            Text(
                text = commandError.message,
                style = MaterialTheme.typography.bodySmall,
                color = errorColor,
            )
        }
        Spacer(modifier = Modifier.height(spacingM))
        PlayerControlRow(
            state = state,
            inputProfile = inputProfile,
            tracks = tracks,
            selected = selected,
            sources = sources,
            strings = strings,
            contentColor = contentColor,
            onPlayPause = onPlayPause,
            onVideoSelected = onVideoSelected,
            onAudioSelected = onAudioSelected,
            onSubtitleSelected = onSubtitleSelected,
            onSourceSelected = onSourceSelected,
            onToggleStats = onToggleStats,
            isFullscreen = isFullscreen,
            onToggleFullscreen = onToggleFullscreen,
            onMenuExpandedChange = onMenuExpandedChange,
            overlayViewportSize = overlayViewportSize,
            showEpisodeNavigation = showEpisodeNavigation,
            onPlayPrevious = onPlayPrevious,
            onPlayNext = onPlayNext,
            episodeContext = episodeContext,
            versionNameContext = versionNameContext,
            onPlayEpisode = onPlayEpisode,
            danmakuPanelContent = danmakuPanelContent,
            danmakuIconState = danmakuIconState,
        )
    }
}

/**
 * 顶部状态栏（跟随控件自动隐藏淡出）。
 *
 * - 退出按钮：仅全屏时显示（窗口化时主窗口导航骨架已提供返回入口）。
 * - logo：任意平台、任意 overlay 状态都显示（窗口/全屏均显示），但跟控件一起淡出；尺寸限高 + 限宽保比例。
 */
@Composable
internal fun PlayerOverlayTopBar(
    showExit: Boolean,
    logoUrl: String?,
    contentColor: Color,
    strings: PlayerOverlayStrings,
    alpha: Float,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.alpha(alpha),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        if (showExit) {
            PlayerIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                label = strings.exit,
                contentColor = contentColor,
                onClick = onExit,
            )
        }
        if (logoUrl != null) {
            AsyncLogoImage(
                url = logoUrl,
                contentDescription = strings.logo,
                alignment = Alignment.CenterStart,
                modifier = Modifier
                    .heightIn(max = PlayerLogoMaxHeight)
                    .widthIn(max = PlayerLogoMaxWidth),
            )
        }
    }
}

// 顶部右上角常驻信息簇：系统时间 / 缓冲速度 / 电量，横向排列。各项独立门控：
// - 系统时间：showSystemTime 开时每秒刷新「HH:mm」；关时 ticker 不运行（rememberSystemTimeLabel 返回 null）。
// - 缓冲速度：showBufferSpeed 开且 downloadRateBytesPerSec 非空时显示自动单位速率；数据为 null（该端未上报）即隐藏。
// - 电量：showBattery 开且 batteryPercent 非空时显示「NN%」；桌面无电量能力时 batteryPercent 为 null 即隐藏（ADR-0037 口径）。
// 三项全隐时 Row 为空布局节点，无背景、不占位。纯样式无胶囊底，白色前景叠在视频上（对齐 ADR-0037 Q12）。见 ADR-0038。
@Composable
private fun PlayerOverlayInfoCluster(
    showSystemTime: Boolean,
    showBufferSpeed: Boolean,
    showBattery: Boolean,
    downloadRateBytesPerSec: Long?,
    batteryPercent: Int?,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    val timeLabel = rememberSystemTimeLabel(enabled = showSystemTime)
    val speedLabel = if (showBufferSpeed && downloadRateBytesPerSec != null) {
        formatDownloadRate(downloadRateBytesPerSec)
    } else {
        null
    }
    val batteryLabel = if (showBattery && batteryPercent != null) "$batteryPercent%" else null

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        if (speedLabel != null) {
            Text(
                text = speedLabel,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
            )
        }
        if (batteryLabel != null) {
            Text(
                text = batteryLabel,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
            )
        }
        if (timeLabel != null) {
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
            )
        }
    }
}

@Composable
internal fun PlaybackStateBanner(
    state: PlayerState,
    buffering: PlayerBufferingState,
    modifier: Modifier = Modifier,
    strings: PlayerOverlayStrings = playerOverlayStrings(),
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    // Only the buffering spinner remains centered; play/pause/stop/ready/completed text states were
    // removed so the center stays clear during normal playback (their meaning is conveyed by the
    // overlay controls and timeline instead). Loading is treated as buffering so the spinner covers
    // the surface-mounted-but-not-yet-playing window (VideoPlayerUi no longer shows a full-screen
    // loading page).
    val isLoadingOrBuffering = buffering.isBuffering ||
        state == PlayerState.Buffering ||
        state == PlayerState.Loading
    if (!isLoadingOrBuffering) return
    Column(
        modifier = modifier.padding(spacingL),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = contentColor)
        Spacer(modifier = Modifier.height(spacingM))
        Text(strings.buffering, color = contentColor)
    }
}

/**
 * 仅供测试使用的入口：离屏渲染进度条，验证缓冲段真实可见（见 desktopTest 的
 * TimelineBufferedTrackRenderTest）。产品代码不应调用。
 *
 * @param dragFraction 非 null 时模拟「正在拖动到该比例」，用于验证拖动期间的实时遮盖行为
 * （真实拖动依赖手势，离屏渲染无法产生）。
 */
@Composable
internal fun TimelineControlForTest(
    position: PlayerPosition,
    cachedRanges: List<CachedRange>?,
    contentColor: Color,
    dragFraction: Float? = null,
) {
    TimelineControl(
        position = position,
        cachedRanges = cachedRanges,
        onSeek = {},
        contentColor = contentColor,
        overrideBoundaryFraction = dragFraction,
    )
}

@Composable
private fun TimelineControl(
    position: PlayerPosition,
    cachedRanges: List<CachedRange>?,
    onSeek: (Duration) -> Unit,
    contentColor: Color,
    overrideBoundaryFraction: Float? = null,
    // 悬停预览缩略图取图入口：给定悬停位置返回图片 URL，不可用时返回 null。
    // 用函数类型而非具体类型：video-player-ui 不依赖 shared:data，也不理解 ThumbnailSet / ImageTag。
    seekPreviewImageUrl: (suspend (Duration) -> String?)? = null,
    showSeekPreviewThumbnails: Boolean = false,
) {
    val duration = position.duration
    val positionMillis = position.position.inWholeMilliseconds
    val durationMillis = duration?.inWholeMilliseconds ?: 0L

    // 已缓存区间归一化为 [0,1] 比例。数据来自后端上报的 PlayerBufferingState.cachedRanges
    // （BufferingChanged 事件），不是 PlayerPosition——位置事件不携带缓存信息。
    // 后端未上报（本地文件 / 该端无此指标）即不画，不臆造空列表——「没有缓存」与「不知道有没有
    // 缓存」是两回事（与缓冲速度同一「能力缺席即隐藏」口径）。
    val cachedFractions = cachedRanges
        ?.takeIf { durationMillis > 0 }
        ?.mapNotNull { range ->
            val start = range.start.inWholeMilliseconds.coerceIn(0L, durationMillis)
            val end = range.end.inWholeMilliseconds.coerceIn(0L, durationMillis)
            if (end > start) {
                (start.toFloat() / durationMillis)..(end.toFloat() / durationMillis)
            } else {
                null
            }
        }

    // SliderState 的 valueRange 是构造期固定的，时长确定后需重建一次；用 key 让它随时长变化重建。
    val sliderState = remember(durationMillis) {
        SliderState(value = positionMillis.toFloat(), valueRange = 0f..durationMillis.coerceAtLeast(1L).toFloat())
    }
    // 拖拽期间进来的位置事件不得把滑块拉回（拖动手感），松手后恢复跟随。
    // 直接赋值而非在 LaunchedEffect 里赋值：LaunchedEffect 的 body 在 composition 之后才执行，
    // 会让 thumb 比同一帧算出的分界慢一帧——表现为竖线先动、间隙隔一帧才跟上。
    if (!sliderState.isDragging && sliderState.value != positionMillis.toFloat()) {
        sliderState.value = positionMillis.toFloat()
    }
    // 松手即发一次绝对精确 seek（mpv 会取消在途 seek 并跳到该点）。
    sliderState.onValueChangeFinished = { onSeek(sliderState.value.toLong().milliseconds) }

    // 已播放 / 未播放的分界。**必须与 thumb 取自同一个源**（sliderState.coercedValueAsFraction），
    // 否则两者相差一帧：竖线先动、间隙随后跟上。拖动期间该值即手指位置，因此拖动会实时遮盖
    // 缓存段；非拖动期间它等于上面刚同步进去的播放位置。
    val boundaryFraction = overrideBoundaryFraction ?: sliderState.coercedValueAsFraction

    // —— 悬停预览状态 ——
    // hoverFraction 非 null 即「指针正悬停在进度条上」。仅指针环境有意义：触摸端没有悬停态
    // （按下即拖动），下面的 onPointerEvent 也只在指针环境挂载。
    var hoverFraction by remember { mutableStateOf<Float?>(null) }
    var trackWidthPx by remember { mutableStateOf(0f) }
    val inputProfile = LocalInputProfile.current
    val hoverEnabled = inputProfile == InputProfile.Pointer && durationMillis > 0
    // 时间提示立即跟随，不做任何 debounce：它只是一次纯计算，没有 IO。
    val hoverPosition = hoverFraction
        ?.takeIf { durationMillis > 0 }
        ?.let { fraction -> (durationMillis * fraction.toDouble()).toLong().milliseconds }

    Column {
        Box {
            Slider(
                state = sliderState,
                enabled = durationMillis > 0,
                modifier = Modifier
                    .onSizeChanged { trackWidthPx = it.width.toFloat() }
                    .then(
                        if (hoverEnabled) {
                            Modifier.timelineHoverTracking(
                                thumbWidthPx = with(LocalDensity.current) { TimelineThumbWidth.toPx() },
                                trackWidthPx = { trackWidthPx },
                                onHoverFractionChange = { hoverFraction = it },
                            )
                        } else {
                            Modifier
                        },
                    ),
                // thumb 交给 track 插槽内的 Canvas 一起画，这里给一个空 thumb。
                //
                // 为什么不能用 M3 的默认 thumb：它是 Slider 布局的一个子组件，落位经整数像素取整——
                // 实测其重心恒为 299.5 / 300.5 / 301.5，delta 只会是 0 或 1。25 分钟的片长配约 1500px
                // 宽的进度条时，播放 1 秒 thumb 才移动约 1px，取整后就是「每秒跳一格」；而同一时刻自绘
                // 轨道的抗锯齿已在做亚像素过渡（同样条件下 +200ms 就有 36 个像素在变）。
                // 把 thumb 画进 Canvas 后，它与轨道共用一套浮点坐标，亚像素精度一致。
                //
                // 仍保留 Slider 的 thumb 插槽（给一个不可见的占位）：thumb 的尺寸参与 Slider 的布局与
                // 手势命中区域计算，直接传空会让可拖动区域塌陷。
                thumb = { Spacer(Modifier.size(TimelineThumbWidth, TimelineThumbHeight)) },
                track = {
                    TimelineTrack(
                        boundaryFraction = boundaryFraction,
                        cachedFractions = cachedFractions,
                    )
                },
            )
            if (hoverPosition != null) {
                SeekPreviewHoverCard(
                    position = hoverPosition,
                    hoverFraction = hoverFraction ?: 0f,
                    trackWidthPx = trackWidthPx,
                    seekPreviewImageUrl = seekPreviewImageUrl.takeIf { showSeekPreviewThumbnails },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = position.position.formatClock(),
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
            )
            Text(
                text = duration?.formatClock() ?: "--:--",
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
            )
        }
    }
}

/**
 * 悬停跟踪：指针在进度条上移动即上报归一化位置，离开即上报 null。
 *
 * 不消费任何事件——Slider 的拖动手势、以及 overlay 根层「移动即唤醒控件」的监听都必须继续收到
 * 同一批指针事件，因此这里只读不吞。
 *
 * 为什么不用 `Modifier.onPointerEvent`：那是 desktop-only API，本文件在 commonMain。
 * `pointerInput` + `awaitPointerEventScope` 是同等能力的跨端写法（与 overlay 根层唤醒逻辑同一范式）。
 *
 * 按下期间继续跟随：用户按住拖动时预览卡应跟着走（与拖动 seek 的目标位置一致），
 * 因此 Move 与 Press 都更新，只在 Exit / 取消时清空。
 */
private fun Modifier.timelineHoverTracking(
    thumbWidthPx: Float,
    trackWidthPx: () -> Float,
    onHoverFractionChange: (Float?) -> Unit,
): Modifier = pointerInput(thumbWidthPx) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            when (event.type) {
                PointerEventType.Move,
                PointerEventType.Enter,
                PointerEventType.Press,
                -> {
                    val x = event.changes.lastOrNull()?.position?.x
                    val width = trackWidthPx()
                    if (x != null && width > 0f) {
                        onHoverFractionChange(trackFractionAtX(x, width, thumbWidthPx))
                    }
                }
                // 指针离开进度条：时间与缩略图一起隐藏。
                PointerEventType.Exit -> onHoverFractionChange(null)
                else -> Unit
            }
        }
    }
}

/**
 * 悬停预览卡：缩略图在上、时间在下，整体位于进度条**上方**，以指针横向位置为锚点。
 *
 * 三条布局约束，以及为什么两个元素**各自独立落位**而不是塞进一个 Column：
 *
 * 1. **贴边 clamp 必须按各自宽度算**。时间胶囊只有几十 dp，缩略图有 160dp。若把两者当成一个
 *    160dp 宽的整体去 clamp，时间就会在距轨道两端约半个卡片宽（80dp）处提前"卡住"不再跟随指针
 *    ——实测表现为 21:38 的片子在约 1:10 / 20:30 处时间停止移动（80dp / 轨道宽 × 总时长）。
 *    因此这里让时间按自身宽度 clamp，缩略图按自身宽度 clamp：时间能一路走到轨道最左最右，
 *    缩略图仍不出界。两者都用 [alignmentLineOffset] 式的自测宽逻辑（onSizeChanged）。
 *
 * 2. **必须真正位于进度条之上**。Column 是向下生长的，`TopStart` + 负 y 偏移只会把顶边抬起、
 *    内容仍压在轨道上。故改为按**底边**对齐：每个元素测得自身高度后再上移
 *    `自身高度 + 间距`，使其底边落在轨道上沿之上。
 *
 * 3. **时间立即显示、不等图，且图到达后时间不位移**。时间的纵向落位只与轨道有关、与图无关，
 *    因此缩略图异步出现时时间纹丝不动；缩略图叠在时间之上（再上移一个时间行的高度），
 *    表现为卡片向上生长。加载中 / 失败都不占位、不显示空白框。
 */
@Composable
private fun BoxScope.SeekPreviewHoverCard(
    position: Duration,
    hoverFraction: Float,
    trackWidthPx: Float,
    seekPreviewImageUrl: (suspend (Duration) -> String?)?,
) {
    val density = LocalDensity.current
    val thumbWidthPx = with(density) { TimelineThumbWidth.toPx() }
    val liftPx = with(density) { SeekPreviewCardLift.toPx() }

    // 指针在轨道上的实际像素位置（与 thumb 落位同一套映射）。
    val anchorPx = thumbWidthPx / 2f + hoverFraction * (trackWidthPx - thumbWidthPx)

    // 各元素自测尺寸：clamp 与上移量都依赖自身宽高，测到之后才能算。
    var timeSize by remember { mutableStateOf(IntSize.Zero) }
    var imageHeightPx by remember { mutableStateOf(0) }

    val imageUrl = rememberSeekPreviewImageUrl(position, seekPreviewImageUrl)

    // 缩略图：宽度固定，按自身宽度 clamp；上移到时间行之上。
    if (imageUrl != null) {
        val imageWidthPx = with(density) { SeekPreviewCardWidth.toPx() }
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset {
                    IntOffset(
                        x = centeredOffsetX(anchorPx, imageWidthPx, trackWidthPx).roundToInt(),
                        // 上移：自身高度 + 时间行高度 + 两段间距，使其落在时间之上、轨道之外。
                        y = -(imageHeightPx + timeSize.height + liftPx * 2f).roundToInt(),
                    )
                }
                .width(SeekPreviewCardWidth)
                .onSizeChanged { imageHeightPx = it.height },
        ) {
            AsyncMediaImage(
                url = imageUrl,
                contentDescription = localizedAppText(
                    simplifiedChinese = "进度预览画面",
                    english = "Seek preview frame",
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(SeekPreviewAspectRatio)
                    .clip(RoundedCornerShape(SeekPreviewCornerRadius)),
                // 预览帧是「该位置的画面」，加载中 / 失败都不占位、不显示空白框（按需求）。
                loadingContent = {},
                errorContent = {},
            )
        }
    }

    // 时间：按自身（较窄的）宽度 clamp，故可一路跟随指针到轨道最左 / 最右端。
    Text(
        text = position.formatClock(),
        style = MaterialTheme.typography.labelLarge,
        color = Color.White,
        modifier = Modifier
            .align(Alignment.TopStart)
            .offset {
                IntOffset(
                    x = centeredOffsetX(anchorPx, timeSize.width.toFloat(), trackWidthPx).roundToInt(),
                    // 上移自身高度 + 间距：底边落在轨道上沿之上，不与进度条重叠。
                    y = -(timeSize.height + liftPx).roundToInt(),
                )
            }
            .onSizeChanged { timeSize = it }
            .background(
                color = Color.Black.copy(alpha = SeekPreviewTimeBackgroundAlpha),
                shape = RoundedCornerShape(SeekPreviewCornerRadius),
            )
            .padding(horizontal = spacingS, vertical = spacingXS),
    )
}

/**
 * 按悬停位置异步取预览图 URL，并保证**只显示最新目标的结果**。
 *
 * 乱序与风暴的处理都落在这一个 [LaunchedEffect] 上：
 * - `key = position` 让位置一变就取消上一个协程，因此在途的旧请求不会再写回状态——
 *   这就是乱序保护（旧响应即便先到也已被取消，不存在覆盖新目标的可能）。
 * - 进入 body 先 `delay` 再取图，即 debounce：快速扫动时每个中间位置的协程都会在 delay 期间被
 *   下一次位置变更取消，只有指针停下（或明显放慢）的那个位置真正发出请求。
 * - 时间提示不经过本函数，故不受 debounce 影响。
 *
 * 保留上一张图直到新图 URL 就绪（`url` 不在位置变化时立刻清空），避免扫动过程中卡片反复闪空。
 */
@Composable
private fun rememberSeekPreviewImageUrl(
    position: Duration,
    seekPreviewImageUrl: (suspend (Duration) -> String?)?,
): String? {
    if (seekPreviewImageUrl == null) return null
    var url by remember(seekPreviewImageUrl) { mutableStateOf<String?>(null) }
    LaunchedEffect(position, seekPreviewImageUrl) {
        delay(SeekPreviewDebounce)
        // 同一采样帧会返回同一个 URL，图片层据此命中缓存、不重复下载。
        url = seekPreviewImageUrl(position)
    }
    return url
}

/**
 * 进度条轨道与 thumb：已播放 / 未播放已缓存 / 未播放三段，thumb 两侧留出与 M3 一致的间隙。
 *
 * 为什么完全自绘而不复用 [SliderDefaults.Track] 与默认 thumb，有两个各自独立的原因：
 *
 * 1. **间隙对齐**：M3 的 default track 在 thumb 两侧留 6dp 间隙并给内侧端点加 2dp 圆角，但这两个
 *    量在 SliderKt 中均为 private，外部无法对齐——把缓冲段叠加在 default track 之上时，缓冲段
 *    必然从 thumb 两侧的空隙中穿过。
 * 2. **亚像素精度**：M3 的默认 thumb 是 Slider 布局的子组件，落位经整数像素取整（实测其重心恒为
 *    299.5/300.5/301.5，delta 只有 0 或 1）。长片配窄进度条时，播放 1 秒 thumb 才移动约 1px，
 *    取整后表现为「每秒跳一格」。把 thumb 画进本 Canvas 后，它与轨道共用同一套浮点坐标，
 *    与轨道的抗锯齿亚像素过渡一致。
 *
 * 交互仍由 [Slider] + [SliderState] 负责，这里只画像素，不自造手势。
 *
 * 分段方式是一次区间差集而非逐段特判（见 [subtractGap]）：无论未来缓存是一段还是多段不连续区间，
 * 落在间隙内的部分统一被减掉，跨越间隙的段自然裂开。
 */
@Composable
private fun TimelineTrack(
    boundaryFraction: Float,
    cachedFractions: List<ClosedFloatingPointRange<Float>>?,
) {
    // 三段配色直接取自 M3 SliderColors，不自定义色值：这是「与 Material 3 保持一致」的落点，
    // 主题换色时三段一起跟随。已缓存段介于两者之间——用 active 色降透明度，从而在
    // active（实心）与 inactive（暗）之间形成「已播放 > 已缓存 > 未缓存」的递减层次。
    val sliderColors = SliderDefaults.colors()
    val activeColor = sliderColors.activeTrackColor
    val inactiveColor = sliderColors.inactiveTrackColor
    val cachedColor = activeColor.copy(alpha = BufferedTrackAlpha)
    val thumbColor = sliderColors.thumbColor

    Canvas(
        // 高度取 thumb 高（44dp）而非轨道高（16dp）：thumb 与轨道画在同一个 Canvas 里，
        // 画布必须容得下更高的那个，否则 thumb 会被裁切。轨道在其中垂直居中。
        modifier = Modifier
            .fillMaxWidth()
            .height(TimelineThumbHeight),
    ) {
        val trackHeight = TimelineTrackHeight.toPx()
        val trackTop = (size.height - trackHeight) / 2f
        val outerRadius = trackHeight / 2f
        val innerRadius = TimelineTrackInsideCorner.toPx()
        val thumbWidth = TimelineThumbWidth.toPx()
        // 分界的**像素**位置：与 thumb 同一套映射（内缩半个 thumb 宽），否则两者在轨道两端会分离。
        val boundary = boundaryFraction.coerceIn(0f, 1f)
        val boundaryPx = thumbWidth / 2f + boundary * (size.width - thumbWidth)
        // 间隙与分界均换算成归一化坐标供区间差集使用；间隙是固定物理尺寸（dp），不随时长缩放。
        val boundaryFractionPx = if (size.width > 0f) boundaryPx / size.width else 0f
        val gapHalf = if (size.width > 0f) TimelineThumbTrackGap.toPx() / size.width else 0f
        val gapStart = (boundaryFractionPx - gapHalf).coerceIn(0f, 1f)
        val gapEnd = (boundaryFractionPx + gapHalf).coerceIn(0f, 1f)

        fun drawSegments(segments: List<TrackSegment>, color: Color) {
            segments.forEach { segment ->
                val left = segment.start * size.width
                val right = segment.end * size.width
                // 极短段撑到 1px：缓存了却因不足 1px 而看不见，会造成「没缓存」的错觉。
                val width = maxOf(right - left, 1f)
                drawTrackSegment(
                    color = color,
                    left = left,
                    top = trackTop,
                    width = width,
                    height = trackHeight,
                    startRadius = if (segment.startIsInner) innerRadius else outerRadius,
                    endRadius = if (segment.endIsInner) innerRadius else outerRadius,
                )
            }
        }

        // 底层：整条未缓冲轨道，被上面两层逐段覆盖。
        drawSegments(
            listOf(TrackSegment(0f, 1f, startIsInner = false, endIsInner = false))
                .subtractGap(gapStart, gapEnd),
            inactiveColor,
        )
        // 中层：播放头右侧的缓存段。可有多段不连续（跳着看留下的缓存孤岛），
        // 每段各自被 thumb 间隙切割——这一步无需按段特判，见 subtractGap。
        if (cachedFractions != null) {
            drawSegments(
                cachedSegmentsAheadOfPlayhead(cachedFractions, boundaryFractionPx)
                    .subtractGap(gapStart, gapEnd),
                cachedColor,
            )
        }
        // 顶层：已播放段。
        if (boundaryFractionPx > 0f) {
            drawSegments(
                listOf(TrackSegment(0f, boundaryFractionPx, startIsInner = false, endIsInner = true))
                    .subtractGap(gapStart, gapEnd),
                activeColor,
            )
        }

        // thumb：与轨道同一套浮点坐标，落位不取整（这是「逐秒跳格」的修复点，见本函数 KDoc）。
        val thumbHeight = TimelineThumbHeight.toPx()
        val thumbRadius = thumbWidth / 2f
        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(boundaryPx - thumbRadius, (size.height - thumbHeight) / 2f),
            size = Size(thumbWidth, thumbHeight),
            cornerRadius = CornerRadius(thumbRadius, thumbRadius),
        )
    }
}

/** 画一段轨道，左右端可分别使用不同圆角（外端全圆、内端小圆角，与 M3 default track 一致）。 */
private fun DrawScope.drawTrackSegment(
    color: Color,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    startRadius: Float,
    endRadius: Float,
) {
    val path = Path().apply {
        addRoundRect(
            RoundRect(
                rect = Rect(offset = Offset(left, top), size = Size(width, height)),
                topLeft = CornerRadius(startRadius, startRadius),
                bottomLeft = CornerRadius(startRadius, startRadius),
                topRight = CornerRadius(endRadius, endRadius),
                bottomRight = CornerRadius(endRadius, endRadius),
            ),
        )
    }
    drawPath(path, color)
}

@Composable
private fun PlayerControlRow(
    state: PlayerState,
    inputProfile: InputProfile,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    onPlayPause: () -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    onMenuExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
    onToggleStats: (() -> Unit)? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    showEpisodeNavigation: Boolean = false,
    onPlayPrevious: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    episodeContext: PlayerEpisodeContext? = null,
    versionNameContext: MediaVersionNameContext = MediaVersionNameContext(),
    onPlayEpisode: ((String) -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    danmakuIconState: PlayerDanmakuIconState = PlayerDanmakuIconState.EnabledUnmatched,
) {
    val arrangement = when (inputProfile) {
        InputProfile.Touch -> Arrangement.spacedBy(spacingS)
        InputProfile.Pointer -> Arrangement.spacedBy(spacingM)
        InputProfile.Remote -> Arrangement.spacedBy(spacingL)
    }
    var expandedMenu by remember { mutableStateOf<PlayerOptionMenu?>(null) }
    fun setExpandedMenu(menu: PlayerOptionMenu, expanded: Boolean) {
        expandedMenu = if (expanded) menu else null
        onMenuExpandedChange(expandedMenu != null)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = arrangement,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showEpisodeNavigation) {
                PlayerIconButton(
                    icon = Icons.Filled.SkipPrevious,
                    label = strings.previousEpisode,
                    contentColor = contentColor,
                    enabled = onPlayPrevious != null,
                    onClick = { onPlayPrevious?.invoke() },
                )
            }
            val showsPauseAction = playerShowsPauseAction(state)
            PlayerIconButton(
                icon = if (showsPauseAction) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                label = if (showsPauseAction) strings.pause else strings.play,
                contentColor = contentColor,
                enabled = state != PlayerState.Released,
                onClick = onPlayPause,
            )
            if (showEpisodeNavigation) {
                PlayerIconButton(
                    icon = Icons.Filled.SkipNext,
                    label = strings.nextEpisode,
                    contentColor = contentColor,
                    enabled = onPlayNext != null,
                    onClick = { onPlayNext?.invoke() },
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (sources.size > 1) {
                SourceMenu(
                    sources = sources,
                    selected = selected,
                    versionNameContext = versionNameContext,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Source,
                    onSourceSelected = onSourceSelected,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Source, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            // 视频轨入口仅在**单个文件真的含多条视频轨**时出现。Emby 的一个「版本」（MediaSource）
            // 通常只有一条视频轨，此时该菜单是只有一个选项的死入口——版本之间的画质差异由上面的
            // 「版本」菜单表达，两者职责不同：版本＝换文件，视频轨＝同一文件内换流。
            if (tracks.video.size > 1) {
                VideoTrackMenu(
                    tracks = tracks.video,
                    selected = selected,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Video,
                    onVideoSelected = onVideoSelected,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Video, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            if (tracks.audio.isNotEmpty()) {
                AudioTrackMenu(
                    tracks = tracks.audio,
                    selected = selected,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Audio,
                    onAudioSelected = onAudioSelected,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Audio, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            if (tracks.subtitles.isNotEmpty()) {
                SubtitleTrackMenu(
                    tracks = tracks.subtitles,
                    selected = selected,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Subtitle,
                    onSubtitleSelected = onSubtitleSelected,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Subtitle, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            if (danmakuPanelContent != null) {
                DanmakuPanelButton(
                    iconState = danmakuIconState,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Danmaku,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Danmaku, expanded) },
                    overlayViewportSize = overlayViewportSize,
                    panelContent = danmakuPanelContent,
                )
            }
            // 选集入口：仅剧集（episodeContext 非空）显示；点开右侧抽屉。与其余菜单/面板共用 expandedMenu
            // 互斥，一次只开一个。切集回调缺失（onPlayEpisode==null）时无法切集，不显示入口。
            if (episodeContext != null && onPlayEpisode != null) {
                EpisodeSelectionButton(
                    episodeContext = episodeContext,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.EpisodeSelection,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.EpisodeSelection, expanded) },
                    overlayViewportSize = overlayViewportSize,
                    onPlayEpisode = onPlayEpisode,
                )
            }
            // 截图入口与锁入口已移到播放器**右侧中部**的两个独立圆角矩形按钮（见 PlayerOverlayContent 顶层
            // Box 的 CenterEnd 列）；底栏不再重复呈现。
            if (onToggleStats != null) {
                PlayerIconButton(
                    icon = Icons.Filled.QueryStats,
                    label = strings.statsOverlay,
                    contentColor = contentColor,
                    onClick = onToggleStats,
                )
            }
            if (onToggleFullscreen != null) {
                PlayerIconButton(
                    icon = if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                    label = if (isFullscreen) strings.exitFullscreen else strings.fullscreen,
                    contentColor = contentColor,
                    onClick = onToggleFullscreen,
                )
            }
        }
    }
}

@Composable
private fun SourceMenu(
    sources: List<PlayerMediaSource>,
    selected: SelectedTrackState,
    versionNameContext: MediaVersionNameContext,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.Filled.HighQuality,
        label = strings.source,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        val displayNames = versionDisplayNames(sources, versionNameContext)
        sources.forEach { source ->
            SourceMenuItem(
                source = source,
                displayName = source.versionTitle(displayNames),
                selected = selected.sourceId == source.id,
                onClick = {
                    closeMenu()
                    onSourceSelected(source)
                },
            )
        }
    }
}

/**
 * 版本条目：标题一行 + 规格标签一行（分辨率 / 容器 / 码率 / 编码 / HDR），与详情页版本选择器
 * 同一展示口径（[versionTitle] / [versionTags] 共享于 shared:ui:mediaselect）。
 * 版本之间的差异正体现在这些标签上，只显示容器名（原「清晰度」的做法）无法区分。
 */
@Composable
private fun SourceMenuItem(
    source: PlayerMediaSource,
    displayName: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tags = source.versionTags()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = spacingM, vertical = spacingS),
    ) {
        Text(
            text = displayName,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (tags.isNotEmpty()) {
            Spacer(modifier = Modifier.height(spacingXS))
            Row(horizontalArrangement = Arrangement.spacedBy(spacingXS)) {
                tags.forEach { tag -> SourceSpecTag(tag) }
            }
        }
    }
}

internal fun overlayVersionNameContext(
    mediaTitle: String?,
    episodeContext: PlayerEpisodeContext?,
): MediaVersionNameContext {
    val current = episodeContext?.current
    return MediaVersionNameContext(
        mediaTitle = if (episodeContext != null) episodeContext.seriesTitle else mediaTitle,
        seasonNumber = current?.seasonNumber,
        episodeNumber = current?.episodeNumber,
        isEpisode = episodeContext != null,
    )
}

/** 版本规格标签：与详情页 SourceTag 同一视觉（surface 实心底 + outlineVariant 描边）。 */
@Composable
private fun SourceSpecTag(text: String) {
    val shape = RoundedCornerShape(spacingXS)
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .background(color = MaterialTheme.colorScheme.surface, shape = shape)
            .border(width = 1.dp, color = MaterialTheme.colorScheme.outlineVariant, shape = shape)
            .padding(horizontal = spacingS, vertical = 2.dp),
    )
}

@Composable
private fun VideoTrackMenu(
    tracks: List<PlayerVideoTrack>,
    selected: SelectedTrackState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.Filled.Movie,
        label = strings.videoTrack,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        tracks.forEach { track ->
            PlayerMenuItem(
                text = videoTrackDisplayLabel(track),
                selected = selected.videoTrackId == track.id ||
                    (selected.videoTrackId == null && tracks.size == 1),
                onClick = {
                    closeMenu()
                    onVideoSelected(track)
                },
            )
        }
    }
}

internal val PlayerAudioTrackIcon: ImageVector
    get() = Icons.Filled.MusicNote

enum class PlayerDanmakuIconState {
    Disabled,
    EnabledUnmatched,
    EnabledMatched,
}

internal fun playerDanmakuIcon(state: PlayerDanmakuIconState): ImageVector = when (state) {
    PlayerDanmakuIconState.Disabled -> MingCuteIcons.DanmakuOffFill
    PlayerDanmakuIconState.EnabledUnmatched -> MingCuteIcons.DanmakuFill
    PlayerDanmakuIconState.EnabledMatched -> MingCuteIcons.DanmakuOnFill
}

@Composable
private fun AudioTrackMenu(
    tracks: List<PlayerAudioTrack>,
    selected: SelectedTrackState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = PlayerAudioTrackIcon,
        label = strings.audioTrack,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        tracks.forEach { track ->
            PlayerMenuItem(
                text = audioTrackDisplayLabel(track),
                subtitle = trackLanguageCodeSummary(track.language, track.displayName),
                selected = selected.audioTrackId == track.id,
                onClick = {
                    closeMenu()
                    onAudioSelected(track)
                },
            )
        }
    }
}

@Composable
private fun SubtitleTrackMenu(
    tracks: List<PlayerSubtitleTrack>,
    selected: SelectedTrackState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.Filled.Subtitles,
        label = strings.subtitleTrack,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        PlayerMenuItem(
            text = strings.subtitlesOff,
            selected = selected.subtitleTrackId == null,
            onClick = {
                closeMenu()
                onSubtitleSelected(null)
            },
        )
        tracks.forEach { track ->
            PlayerMenuItem(
                text = subtitleTrackDisplayLabel(track),
                subtitle = subtitleLanguageCodeSummary(track.language, track.title ?: track.displayName),
                selected = selected.subtitleTrackId == track.id,
                onClick = {
                    closeMenu()
                    onSubtitleSelected(track)
                },
            )
        }
    }
}

@Composable
private fun DanmakuPanelButton(
    iconState: PlayerDanmakuIconState,
    contentColor: Color,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
    panelContent: @Composable () -> Unit,
) {
    Box {
        PlayerIconButton(
            icon = playerDanmakuIcon(iconState),
            label = localizedAppText(simplifiedChinese = "弹幕", english = "Danmaku"),
            contentColor = contentColor,
            onClick = { onExpandedChange(!expanded) },
        )
        PlayerOverlayDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            overlayViewportSize = overlayViewportSize,
            modifier = Modifier.widthIn(min = PlayerMenuMinWidth, max = 360.dp),
            useIntrinsicWidth = false,
            // 弹幕面板自带分组半透卡片，宿主容器透明让视频从卡片间隙透出（悬浮分组观感）。
            transparentContainer = true,
        ) {
            panelContent()
        }
    }
}

// 选集入口按钮 + 右侧抽屉。抽屉不走 PlayerOverlayDropdownMenu（那是锚定在按钮上方的下拉），而是
// 独占一个覆盖整个视口的 Popup：左侧透明遮罩点击关闭 + 右侧定宽容器横向滑入交付。抽屉内部按弹幕设置
// 面板同款：透明悬浮分组，每个季一张半透 GroupCard，卡片间隙透出视频；标题作 index0、季卡各自、卡内
// 集行各自横向 spring 错峰弹入/弹出，错峰目标经 LocalPanelExpandTarget 下发。集号采用 S01E02 格式。
// 高亮当前集、打开时自动滚到当前集；点击某集经 onPlayEpisode(opaque id) 原地切集并关抽屉；点当前集
// 只关抽屉不重载。
//
// 必须用 Box 包住按钮 + 抽屉（与 DanmakuPanelButton / PlayerOptionIconMenu 同款）：控件条 Row 是
// horizontalScroll 可滚动，会按子项实际宽度累加定位。若不包 Box，抽屉展开渲染 Popup 时 EpisodeSelectionButton
// 在 RowScope 里会作为独立子项贡献非零宽度，把其右侧按钮（Stats/Fullscreen）整体向右挤位移；Box 让
// Popup 浮层不进入 Row 的水平排布，按钮宽度恒等于 PlayerIconButton 宽度。
@Composable
private fun EpisodeSelectionButton(
    episodeContext: PlayerEpisodeContext,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
    onPlayEpisode: (String) -> Unit,
) {
    Box {
        PlayerIconButton(
            icon = Icons.AutoMirrored.Filled.PlaylistPlay,
            label = strings.episodeList,
            contentColor = contentColor,
            onClick = { onExpandedChange(!expanded) },
        )
        EpisodeSelectionDrawer(
            episodeContext = episodeContext,
            strings = strings,
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            overlayViewportSize = overlayViewportSize,
            onPlayEpisode = { episodeId ->
                onExpandedChange(false)
                onPlayEpisode(episodeId)
            },
        )
    }
}

@Composable
private fun EpisodeSelectionDrawer(
    episodeContext: PlayerEpisodeContext,
    strings: PlayerOverlayStrings,
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    overlayViewportSize: IntSize,
    onPlayEpisode: (String) -> Unit,
) {
    // 用 MutableTransitionState 保活 Popup 至退场滑出结束再卸载，与弹幕面板同口径。
    val transitionState = remember { MutableTransitionState(false) }
    transitionState.targetState = expanded
    if (!transitionState.targetState && !transitionState.currentState) return

    // 抽屉铺满整个视口：左侧透明遮罩吞掉抽屉外点击→关闭，右侧定宽容器横向滑入。Popup 覆盖全窗，焦点化以吃返回键。
    val windowOrigin = LocalOverlayWindowOrigin.current
    val effectiveOrigin = playerOverlayViewportOrigin(windowOrigin, overlayViewportSize)
    val positionProvider = remember(effectiveOrigin) { FillViewportPositionProvider(effectiveOrigin) }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        val viewportSize = overlayViewportSize.takeIf { it.width > 0 && it.height > 0 }
        val density = LocalDensity.current
        // 整体抽屉仍以单块从右滑入「交付」透明悬浮分组；卡片/行再各自横向 spring 错峰弹入/弹出。
        // cardsExpandTarget 跟随整体展开目标——打开时随整块滑入同步逐卡弹入，收起时先弹收回再整块滑出。
        val cardsExpandTarget = transitionState.targetState
        // 面板是否正处于开合过渡动画期：targetState 与 currentState 不一致即为动画中。供内部
        // EpisodeStaggeredItem 判定「滚动带入视野的项不应再重播错峰」（详见 LocalPanelAnimating 注释）。
        val panelAnimating by remember(transitionState) {
            derivedStateOf { transitionState.targetState != transitionState.currentState }
        }
        CompositionLocalProvider(
            LocalPanelExpandTarget provides cardsExpandTarget,
            LocalPanelAnimating provides panelAnimating,
        ) {
            Box(
                modifier = Modifier
                    .then(
                        if (viewportSize != null) {
                            with(density) {
                                Modifier.size(viewportSize.width.toDp(), viewportSize.height.toDp())
                            }
                        } else {
                            Modifier.fillMaxSize()
                        },
                    ),
            ) {
                // 抽屉外遮罩：不压暗视频（透明），仅承接点击关闭。无涟漪。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismissRequest,
                        ),
                )
                AnimatedVisibility(
                    visibleState = transitionState,
                    modifier = Modifier.align(Alignment.CenterEnd),
                    enter = slideInHorizontally(
                        animationSpec = tween(EPISODE_DRAWER_SLIDE_MS),
                        initialOffsetX = { it },
                    ),
                    exit = slideOutHorizontally(
                        animationSpec = tween(EPISODE_DRAWER_SLIDE_MS),
                        targetOffsetX = { it },
                    ),
                ) {
                    EpisodeDrawerPanel(
                        episodeContext = episodeContext,
                        strings = strings,
                        onPlayEpisode = onPlayEpisode,
                    )
                }
            }
        }
    }
}

@Composable
private fun EpisodeDrawerPanel(
    episodeContext: PlayerEpisodeContext,
    strings: PlayerOverlayStrings,
    onPlayEpisode: (String) -> Unit,
) {
    val episodes = episodeContext.episodes
    val currentIndex = episodeContext.currentIndex
    // 按季分组成卡片：每个季一个 EpisodeSeason，季内含其各集。打开时定位到当前集所在卡片内的那一条。
    val seasons = remember(episodes) { buildEpisodeSeasons(episodes) }
    val scrollTarget = remember(episodes, currentIndex) { episodeDrawerScrollTarget(episodes, currentIndex) }
    val listState = rememberLazyListState()
    // 每次打开（seasons/currentIndex 稳定）定位到当前季卡片，让高亮项进入视野顶部附近。
    LaunchedEffect(seasons, scrollTarget) {
        if (scrollTarget != null) listState.scrollToItem(scrollTarget)
    }

    // 透明悬浮分组：不再画整块不透明 Surface。容器仅定宽 + 右贴边，背景完全透明，让半透季卡直接悬浮、
    // 视频从卡片间隙透出。与弹幕面板 transparentContainer 同口径。
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .width(EpisodeDrawerWidth),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(),
            contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingM),
            verticalArrangement = Arrangement.spacedBy(spacingM),
        ) {
            // 标题项（index 0）：白色 headlineLarge，作第一个错峰项，与弹幕面板总标题同款。
            item {
                EpisodeStaggeredItem(index = 0, totalCount = seasons.size + 1) {
                    Text(
                        text = episodeContext.seriesTitle ?: strings.episodeList,
                        style = MaterialTheme.typography.headlineLarge,
                        color = Color.White,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, bottom = 2.dp),
                    )
                }
            }
            items(seasons.size) { seasonIndex ->
                val season = seasons[seasonIndex]
                // 每个季一张错峰卡：index 自 title 之后从 1 起计，反向收起时按 (count-1-index) 收回。
                EpisodeSeasonCard(
                    index = seasonIndex + 1,
                    seasonCount = seasons.size + 1,
                    title = season.title,
                    episodes = season.episodes,
                    currentIndex = currentIndex,
                    strings = strings,
                    onPlayEpisode = onPlayEpisode,
                )
            }
        }
    }
}

// 单个季卡片：与弹幕面板 GroupCard 同款——Surface(shapes.large, surface alpha 0.72)，
// 外包一个 EpisodeStaggeredItem，按季序错峰弹入。卡内集行再各自按「可视位置」错峰弹入。
@Composable
private fun EpisodeSeasonCard(
    index: Int,
    seasonCount: Int,
    title: String,
    episodes: List<IndexedEpisode>,
    currentIndex: Int,
    strings: PlayerOverlayStrings,
    onPlayEpisode: (String) -> Unit,
) {
    EpisodeStaggeredItem(
        index = index,
        totalCount = seasonCount,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = EPISODE_CARD_ALPHA),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spacingL, vertical = spacingM),
                verticalArrangement = Arrangement.spacedBy(spacingS),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                episodes.forEachIndexed { rowInSeason, indexed ->
                    // 行级错峰基于「本卡内行号从 0 重计」而非绝对集号：延迟恒 ≤ 本季集数×55ms，
                    // 自动滚到第 200 集也不会出现 index×55ms 的超长延迟。封顶 EPISODE_ROW_STAGGER_CAP
                    // 让长季（>8 集）也能在一屏内顺序入完，不无限拉长。
                    val rowStaggerIndex = rowInSeason.coerceAtMost(EPISODE_ROW_STAGGER_CAP - 1)
                    EpisodeStaggeredItem(
                        index = rowStaggerIndex,
                        totalCount = episodes.size.coerceAtMost(EPISODE_ROW_STAGGER_CAP),
                    ) {
                        EpisodeListItem(
                            episode = indexed.episode,
                            strings = strings,
                            isCurrent = indexed.index == currentIndex,
                            onClick = { onPlayEpisode(indexed.episode.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeListItem(
    episode: PlayerEpisode,
    strings: PlayerOverlayStrings,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    val rowBackground = if (isCurrent) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    } else {
        Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(rowBackground)
            .padding(horizontal = spacingS, vertical = spacingS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        Box(
            modifier = Modifier
                .width(EpisodeThumbnailWidth)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(cornerRadiusS)),
        ) {
            val thumbnailUrl = episode.thumbnailUrl
            if (thumbnailUrl != null) {
                AsyncMediaImage(
                    url = thumbnailUrl,
                    contentDescription = episode.title,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
            }
            // 观看进度条贴缩略图底边；null（无进度或缺 duration）时不画。已看整片由角标单独表达。
            val progress = episode.progress
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.dp),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            Text(
                text = episodeRowTitle(episode),
                style = MaterialTheme.typography.bodyMedium,
                color = if (isCurrent) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (episode.watched) {
                Text(
                    text = strings.watchedBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (isCurrent) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// 选集行标题：S01E02 · 标题。季/集号各补零两位；缺季号退化为 E02 · 标题；缺集号退化为纯标题。
// 季信息虽已在卡片标题承载，但需求明确要求集号内仍带 SxEx。补零两位置参考常见番剧 SxxExx 列对齐习惯。
private fun episodeRowTitle(episode: PlayerEpisode): String {
    val number = episode.episodeNumber
    if (number == null) return episode.title
    val episodePart = number.twoDigit()
    val seasonNumber = episode.seasonNumber
    return if (seasonNumber != null) {
        "S${seasonNumber.twoDigit()}E$episodePart · ${episode.title}"
    } else {
        "E$episodePart · ${episode.title}"
    }
}

private fun Int.twoDigit(): String = if (this in 0..9) "0$this" else this.toString()

// 按季分组：遍历 episodes，季号变化处（含首项）开一个新季段。始终显示季标题（单季也显示），与设计一致。
// 季标题文案优先用 seasonName，缺失时用季号退化格式；季号也缺失时用通用「选集」占位（复用 strings.seasonFallback）。
private data class EpisodeSeason(val title: String, val episodes: List<IndexedEpisode>)
private data class IndexedEpisode(val episode: PlayerEpisode, val index: Int)

/**
 * 选集抽屉打开时滚动到的 LazyColumn 项索引：当前集所在季卡片。抽屉的第 0 项是剧名标题，季卡片从第 1 项起，
 * 因此是「季序号 + 1」（原实现直接用季序号，定位差一项）。当前集不在列表中时为 null（不滚动）。
 */
internal fun episodeDrawerScrollTarget(episodes: List<PlayerEpisode>, currentIndex: Int): Int? {
    val seasonIndex = buildEpisodeSeasons(episodes)
        .indexOfFirst { season -> season.episodes.any { it.index == currentIndex } }
    return if (seasonIndex >= 0) seasonIndex + EPISODE_DRAWER_HEADER_ITEM_COUNT else null
}

/** 抽屉 LazyColumn 中位于季卡片之前的项数（剧名标题一项）。 */
private const val EPISODE_DRAWER_HEADER_ITEM_COUNT = 1

private fun buildEpisodeSeasons(episodes: List<PlayerEpisode>): List<EpisodeSeason> {
    if (episodes.isEmpty()) return emptyList()
    val seasons = mutableListOf<EpisodeSeason>()
    var current = mutableListOf<IndexedEpisode>()
    var lastSeason: Int? = null
    var title = seasonHeaderTitle(episodes.first())
    episodes.forEachIndexed { index, episode ->
        if (index == 0 || episode.seasonNumber != lastSeason) {
            if (current.isNotEmpty()) {
                seasons += EpisodeSeason(title, current)
            }
            current = mutableListOf()
            title = seasonHeaderTitle(episode)
            lastSeason = episode.seasonNumber
        }
        current += IndexedEpisode(episode, index)
    }
    if (current.isNotEmpty()) seasons += EpisodeSeason(title, current)
    return seasons
}

private fun seasonHeaderTitle(episode: PlayerEpisode): String {
    episode.seasonName?.let { return it }
    val number = episode.seasonNumber
    return if (number != null) {
        localizedAppText(simplifiedChinese = "第 $number 季", english = "Season $number")
    } else {
        localizedAppText(simplifiedChinese = "选集", english = "Episodes")
    }
}

// 错峰弹入/弹出动画包装：与弹幕面板 StaggeredPanelItem 同款——按 index 错峰、进出顺序相反、横向 spring 弹入、
// tween 弹出，仅作用于绘制层（graphicsLayer translationX + alpha），不改布局尺寸。totalCount 用于反向收起时
// 计算 (totalCount-1-index) 的错峰顺序；动态季数场景由调用方传入实际总数。
//
// 关键：错峰动画只在面板出现/消失时播放，滚动时不重播。LazyColumn 回收复用会让重新带入视野的项重新组合，
// 若 itemTarget 总是从 false 起步，滚动就会不断重播弹入动画。故读取 LocalPanelAnimating：初次组合时若面板
// 已稳定（panelAnimating=false，即滚动带入的项），itemTarget 直接初始化为当前 expandTarget（可见）并跳过延迟；
// 仅当面板正处于开合过渡（panelAnimating=true）时才从隐藏起步、按 index 错峰弹入/弹出。
@Composable
private fun EpisodeStaggeredItem(
    index: Int,
    totalCount: Int,
    content: @Composable () -> Unit,
) {
    val expandTarget = LocalPanelExpandTarget.current
    val panelAnimating = LocalPanelAnimating.current
    // 初次组合：面板动画中→从「未展开」起步参与错峰；面板已稳定→直接落到当前目标（滚动带入视野即立即可见）。
    var itemTarget by remember { mutableStateOf(if (panelAnimating) !expandTarget else expandTarget) }

    LaunchedEffect(expandTarget) {
        if (panelAnimating) {
            // 面板开合过渡：按 index 错峰。展开自上而下（index 小先入），收起自下而上（(count-1-index) 先出）。
            val staggerDelay = if (expandTarget) {
                index.toLong() * EPISODE_ANIM_STAGGER_MS
            } else {
                (totalCount - 1 - index).coerceAtLeast(0).toLong() * EPISODE_ANIM_STAGGER_MS
            }
            delay(staggerDelay)
            itemTarget = expandTarget
        } else {
            // 面板已稳定（滚动带入视野的项）：无延迟直接跟随，不触发过渡动画。
            itemTarget = expandTarget
        }
    }

    val transition = updateTransition(itemTarget, label = "episodeStaggerItem")
    val offsetFraction by transition.animateFloat(
        label = "offsetFraction",
        transitionSpec = {
            if (targetState) {
                spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow)
            } else {
                tween(EPISODE_ANIM_MS)
            }
        },
    ) { visible -> if (visible) 0f else 1f }
    val itemAlpha by transition.animateFloat(
        label = "itemAlpha",
        transitionSpec = { tween(EPISODE_ANIM_MS) },
    ) { visible -> if (visible) 1f else 0f }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationX = size.width * offsetFraction
                alpha = itemAlpha
            },
    ) {
        content()
    }
}

// 抽屉铺满整个 overlay 视口，从视口在宿主窗口内的原点起绘。抽屉本体靠内部 Box 的 CenterEnd 对齐贴右。
private class FillViewportPositionProvider(
    private val windowOrigin: IntOffset,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = windowOrigin
}

@Composable
private fun PlayerOptionIconMenu(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    expanded: Boolean,
    overlayViewportSize: IntSize,
    onExpandedChange: (Boolean) -> Unit,
    menuContent: @Composable ColumnScope.(closeMenu: () -> Unit) -> Unit,
) {
    fun setExpanded(value: Boolean) {
        onExpandedChange(value)
    }
    Box {
        PlayerIconButton(
            icon = icon,
            label = label,
            contentColor = contentColor,
            onClick = { setExpanded(!expanded) },
        )
        PlayerOverlayDropdownMenu(
            expanded = expanded,
            onDismissRequest = { setExpanded(false) },
            overlayViewportSize = overlayViewportSize,
            modifier = Modifier.widthIn(min = PlayerMenuMinWidth),
        ) {
            menuContent { setExpanded(false) }
        }
    }
}

@Composable
private fun PlayerOverlayDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    overlayViewportSize: IntSize,
    modifier: Modifier = Modifier,
    // 短菜单用 IntrinsicSize.Max 让列宽贴合最宽项；弹幕面板含 TabRow 等 SubcomposeLayout
    // （不支持 intrinsic 测量），必须传 false 改用固定宽度，否则 IntrinsicSize.Max 查询子内容
    // intrinsic 时崩溃。
    useIntrinsicWidth: Boolean = true,
    // 内容自带分组半透卡片时置 true：宿主容器不再画不透明背景/阴影/内边距，让内容分组直接悬浮，
    // 视频从卡片间隙透出。默认 false 保持普通下拉菜单的单块不透明容器。
    transparentContainer: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 透明容器（弹幕面板）需要退场动画：用 MutableTransitionState 让 Popup 存活到退场结束，
    // expanded 变 false 后先播退场再卸载；普通菜单仍走硬切换 `!expanded return`，不引入动画开销。
    // 面板整体动画只负责"保活 Popup + 极轻淡入淡出"，真正的横向弹性错峰交给内部各分组卡片
    // （见 DanmakuControlPanel.GroupCard）：卡片经 LocalPanelExpandTarget 读到展开目标，各自做
    // 横向 spring 滑入/滑出，进出用相反的错峰顺序。整体 exit 时长（PANEL_HOLD_MS）取够大以覆盖
    // 最后一张卡的退场，避免 Popup 在卡片动画播完前被卸载。
    if (transparentContainer) {
        val transitionState = remember { MutableTransitionState(false) }
        transitionState.targetState = expanded
        // 目标与当前都为 false 时（退场动画已结束）才真正卸载 Popup。
        if (!transitionState.targetState && !transitionState.currentState) return

        PlayerOverlayMenuPopup(
            onDismissRequest = onDismissRequest,
            overlayViewportSize = overlayViewportSize,
        ) {
            val widthModifier = if (useIntrinsicWidth) Modifier.width(IntrinsicSize.Max) else Modifier.fillMaxWidth()
            AnimatedVisibility(
                visibleState = transitionState,
                enter = fadeIn(tween(1)),
                exit = fadeOut(tween(PANEL_HOLD_MS)),
            ) {
                CompositionLocalProvider(
                    LocalPanelExpandTarget provides transitionState.targetState,
                    LocalOverlayViewportSize provides overlayViewportSize,
                ) {
                    Box(modifier = modifier) {
                        DropdownScrollColumn(
                            widthModifier = widthModifier,
                            viewportHeightLimit = viewportHeightLimit(overlayViewportSize),
                            applyVerticalPadding = false,
                            content = content,
                        )
                    }
                }
            }
        }
        return
    }

    if (!expanded) return

    PlayerOverlayMenuPopup(
        onDismissRequest = onDismissRequest,
        overlayViewportSize = overlayViewportSize,
    ) {
        val widthModifier = if (useIntrinsicWidth) Modifier.width(IntrinsicSize.Max) else Modifier.fillMaxWidth()
        Surface(
            modifier = modifier,
            shape = MenuDefaults.shape,
            color = MenuDefaults.containerColor,
            tonalElevation = MenuDefaults.TonalElevation,
            shadowElevation = MenuDefaults.ShadowElevation,
        ) {
            DropdownScrollColumn(
                widthModifier = widthModifier,
                viewportHeightLimit = viewportHeightLimit(overlayViewportSize),
                applyVerticalPadding = true,
                content = content,
            )
        }
    }
}

@Composable
private fun viewportHeightLimit(overlayViewportSize: IntSize): androidx.compose.ui.unit.Dp? {
    val density = LocalDensity.current
    // The Windows overlay HWND can be larger than the real viewport; once measured, cap only the
    // popup container to the viewport so menu items scroll inside the visible player area instead
    // of being placed into the clipped preallocated canvas.
    return overlayViewportSize.height
        .takeIf { it > 0 }
        ?.let { heightPx -> with(density) { heightPx.toDp() } }
}

@Composable
private fun PlayerOverlayMenuPopup(
    onDismissRequest: () -> Unit,
    overlayViewportSize: IntSize,
    content: @Composable () -> Unit,
) {
    val windowOrigin = LocalOverlayWindowOrigin.current
    val effectiveOrigin = playerOverlayViewportOrigin(windowOrigin, overlayViewportSize)
    val positionProvider = remember(overlayViewportSize, effectiveOrigin) {
        PlayerOverlayMenuPositionProvider(overlayViewportSize, effectiveOrigin)
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
        content = content,
    )
}

@Composable
private fun DropdownScrollColumn(
    widthModifier: Modifier,
    viewportHeightLimit: androidx.compose.ui.unit.Dp?,
    applyVerticalPadding: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = widthModifier
            .then(
                if (viewportHeightLimit != null) Modifier.heightIn(max = viewportHeightLimit) else Modifier,
            )
            .verticalScroll(rememberScrollState())
            .then(
                if (applyVerticalPadding) Modifier.padding(vertical = PlayerMenuVerticalPadding) else Modifier,
            ),
        content = content,
    )
}

private class PlayerOverlayMenuPositionProvider(
    private val overlayViewportSize: IntSize,
    private val windowOrigin: IntOffset,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val visibleWindowSize = overlayViewportSize.takeIf { it.width > 0 && it.height > 0 } ?: windowSize
        val x = playerOverlayMenuHorizontalPosition(
            anchorBounds = anchorBounds,
            visibleWindowWidth = visibleWindowSize.width,
            menuWidth = popupContentSize.width,
            layoutDirection = layoutDirection,
            visibleWindowLeft = windowOrigin.x,
        )
        val y = playerOverlayMenuVerticalPosition(
            anchorBounds = anchorBounds,
            visibleWindowHeight = visibleWindowSize.height,
            menuHeight = popupContentSize.height,
            visibleWindowTop = windowOrigin.y,
        )
        return IntOffset(x, y)
    }
}

internal fun playerOverlayViewportOrigin(
    windowOrigin: IntOffset,
    overlayViewportSize: IntSize,
): IntOffset = if (overlayViewportSize.width > 0 && overlayViewportSize.height > 0) {
    windowOrigin
} else {
    IntOffset.Zero
}

internal fun playerOverlayMenuHorizontalPosition(
    anchorBounds: IntRect,
    visibleWindowWidth: Int,
    menuWidth: Int,
    layoutDirection: LayoutDirection,
    visibleWindowLeft: Int = 0,
): Int {
    if (visibleWindowWidth <= 0) return anchorBounds.left
    val preferred = if (layoutDirection == LayoutDirection.Ltr) {
        anchorBounds.left
    } else {
        anchorBounds.right - menuWidth
    }
    val maxLeft = visibleWindowLeft + (visibleWindowWidth - menuWidth).coerceAtLeast(0)
    return preferred.coerceIn(visibleWindowLeft, maxLeft)
}

internal fun playerOverlayMenuVerticalPosition(
    anchorBounds: IntRect,
    visibleWindowHeight: Int,
    menuHeight: Int,
    visibleWindowTop: Int = 0,
): Int {
    if (visibleWindowHeight <= 0) return anchorBounds.top - menuHeight
    val above = anchorBounds.top - menuHeight
    val below = anchorBounds.bottom
    val maxTop = visibleWindowTop + (visibleWindowHeight - menuHeight).coerceAtLeast(0)
    return if (above >= visibleWindowTop) {
        above
    } else {
        below.coerceIn(visibleWindowTop, maxTop)
    }
}

internal fun playerShowsPauseAction(state: PlayerState): Boolean = state == PlayerState.Playing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerIconButton(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = {
            PlainTooltip {
                Text(label)
            }
        },
        state = rememberTooltipState(),
    ) {
        YanamixIconButton(
            onClick = onClick,
            contentDescription = label,
            enabled = enabled,
            modifier = Modifier.size(PlayerIconButtonSize),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
            )
        }
    }
}

@Composable
private fun PlayerMenuItem(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
) {
    YanamixDropdownMenuItem(
        text = text,
        subtitle = subtitle,
        onClick = onClick,
        textColor = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
    )
}

// internal 而非 private：选轨日志的文案必须与菜单上用户实际点到的那一行**逐字一致**，故 PlayerUiPlaceholder
// 的上报处复用同一函数，而不是另写一份「displayName ?: id」的等价推导（双份推导改一边另一边静默漂移）。
internal fun videoTrackDisplayLabel(track: PlayerVideoTrack): String =
    track.displayName ?: track.title ?: track.resolutionLabel() ?: track.language ?: track.id

internal fun audioTrackDisplayLabel(track: PlayerAudioTrack): String =
    track.displayName ?: track.id

internal fun subtitleTrackDisplayLabel(track: PlayerSubtitleTrack): String =
    track.displayName ?: track.title ?: track.language ?: track.id

private fun PlayerVideoTrack.resolutionLabel(): String? = when {
    width != null && height != null -> "${width}x${height}"
    height != null -> "${height}p"
    else -> null
}

internal data class PlayerOverlayStrings(
    val play: String,
    val pause: String,
    val stop: String,
    val exit: String,
    val logo: String,
    val videoTrack: String,
    val audioTrack: String,
    val subtitleTrack: String,
    val source: String,
    val subtitlesOff: String,
    val statsOverlay: String,
    // 截图按钮的提示与无障碍标签。
    val screenshot: String,
    // 锁定入口按钮的提示与无障碍标签（解除按钮的文字由 PlayerPageLockOverlay 自带）。
    val lock: String,
    val fullscreen: String,
    val exitFullscreen: String,
    val buffering: String,
    val previousEpisode: String,
    val nextEpisode: String,
    val episodeList: String,
    val watchedBadge: String,
    // 移动端手势 HUD：亮度/音量条的图标语义标签（无障碍 contentDescription）。
    val brightness: String,
    val volume: String,
    // 常驻倍速控件的无障碍标签：整列语义名 / 加速按钮 / 减速按钮。倍率数字本身语言中立（formatPlaybackSpeedPercent）。
    val playbackSpeed: String,
    val increaseSpeed: String,
    val decreaseSpeed: String,
    // 季分隔标题在无季名时的退化格式化：传入季号得到「第 N 季」/「Season N」。
    val seasonFallback: (Int) -> String,
)

private fun playerOverlayStrings(): PlayerOverlayStrings = PlayerOverlayStrings(
    play = localizedAppText(simplifiedChinese = "播放", english = "Play"),
    pause = localizedAppText(simplifiedChinese = "暂停", english = "Pause"),
    stop = localizedAppText(simplifiedChinese = "停止", english = "Stop"),
    exit = localizedAppText(simplifiedChinese = "退出播放", english = "Exit player"),
    logo = localizedAppText(simplifiedChinese = "节目标志", english = "Title logo"),
    videoTrack = localizedAppText(simplifiedChinese = "视频轨", english = "Video track"),
    audioTrack = localizedAppText(simplifiedChinese = "音轨", english = "Audio track"),
    subtitleTrack = localizedAppText(simplifiedChinese = "字幕", english = "Subtitles"),
    source = localizedAppText(simplifiedChinese = "版本", english = "Version"),
    subtitlesOff = localizedAppText(simplifiedChinese = "关闭字幕", english = "Subtitles off"),
    statsOverlay = localizedAppText(simplifiedChinese = "播放统计数据", english = "Playback stats"),
    screenshot = localizedAppText(simplifiedChinese = "截图", english = "Screenshot"),
    lock = localizedAppText(simplifiedChinese = "锁定页面", english = "Lock page"),
    fullscreen = localizedAppText(simplifiedChinese = "全屏", english = "Fullscreen"),
    exitFullscreen = localizedAppText(simplifiedChinese = "退出全屏", english = "Exit fullscreen"),
    buffering = localizedAppText(simplifiedChinese = "正在缓冲", english = "Buffering"),
    previousEpisode = localizedAppText(simplifiedChinese = "上一集", english = "Previous episode"),
    nextEpisode = localizedAppText(simplifiedChinese = "下一集", english = "Next episode"),
    episodeList = localizedAppText(simplifiedChinese = "选集", english = "Episodes"),
    watchedBadge = localizedAppText(simplifiedChinese = "已看", english = "Watched"),
    brightness = localizedAppText(simplifiedChinese = "亮度", english = "Brightness"),
    volume = localizedAppText(simplifiedChinese = "音量", english = "Volume"),
    playbackSpeed = localizedAppText(simplifiedChinese = "播放倍速", english = "Playback speed"),
    increaseSpeed = localizedAppText(simplifiedChinese = "加快倍速", english = "Increase speed"),
    decreaseSpeed = localizedAppText(simplifiedChinese = "减慢倍速", english = "Decrease speed"),
    seasonFallback = { number ->
        localizedAppText(simplifiedChinese = "第 $number 季", english = "Season $number")
    },
)

private fun Duration.formatClock(): String {
    val totalSeconds = inWholeSeconds
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "$hours:${minutes.twoDigits()}:${seconds.twoDigits()}"
    } else {
        "${minutes.twoDigits()}:${seconds.twoDigits()}"
    }
}

private fun Long.twoDigits(): String = if (this < 10) "0$this" else toString()
