package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.ui.foundation.accessibility.DebouncedStatusRegion
import me.paxton.yanamix.ui.foundation.accessibility.GestureHudStatusDebounceMillis
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.component.ScrimPillSurface
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusS
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

// 移动端触摸手势种类：水平=进度 seek，左半屏竖向=亮度，右半屏竖向=音量。见 ADR-0037。
internal enum class PlayerGestureKind { Seek, Brightness, Volume }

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
internal data class PlayerSeekPreview(
    val targetMillis: Long,
    val durationMillis: Long,
    val deltaMillis: Long,
)

// 移动端（Touch）触摸手势识别：一次手势 = awaitFirstDown →（越过 touchSlop）→ drag → up。
// - 越过 slop 前抬指/取消：判为点按 → onTap()（唤醒控件）；拖动不走这里，故拖动不弹控件。
// - 越过 slop：按首段位移主轴锁方向——|dx|≥|dy| 记横向 seek，否则纵向；纵向再按落点左右半屏分亮度/音量。
// 亮度/音量在拖动中实时提交（所见即所得）；seek 仅在抬指时提交一次绝对目标（镜像进度条 onValueChangeFinished，
// mpv 原生取消在途 seek 直接跳转），拖动中只更新居中预览。全程消费事件，避免误触其它层。见 ADR-0037。
internal suspend fun PointerInputScope.detectPlayerTouchGestures(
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

// 长按后水平滑动 → 倍率：满屏宽 = [MIN, MAX] 全量程的相对增量（向右加速），以长按基准倍率为原点，
// 结果夹到 [LONG_PRESS_SPEED_MIN, LONG_PRESS_SPEED_MAX]。纯函数，供单测覆盖。widthPx 非法（≤0）时回退到基准。
internal fun longPressAdjustedMultiplier(base: Float, dxPx: Float, widthPx: Int): Float {
    if (widthPx <= 0) return base.coerceIn(LONG_PRESS_SPEED_MIN, LONG_PRESS_SPEED_MAX)
    val span = LONG_PRESS_SPEED_MAX - LONG_PRESS_SPEED_MIN
    return (base + (dxPx / widthPx) * span).coerceIn(LONG_PRESS_SPEED_MIN, LONG_PRESS_SPEED_MAX)
}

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

internal const val PlayerGestureHudLiveRegionTag = "player-gesture-hud-live-region"

internal fun quantizeGesturePercent(fraction: Float, stepPercent: Int = 10): Int {
    val percent = (fraction.coerceIn(0f, 1f) * 100f).roundToInt()
    return ((percent + stepPercent / 2) / stepPercent) * stepPercent
}

internal fun gestureHudAnnouncement(
    activeGesture: PlayerGestureKind?,
    seekPreview: PlayerSeekPreview?,
    brightnessFraction: Float?,
    volumeFraction: Float?,
    longPressSpeedLabel: Float?,
    strings: PlayerOverlayStrings,
): String? = when {
    activeGesture == PlayerGestureKind.Volume && volumeFraction != null ->
        "${strings.volume} ${quantizeGesturePercent(volumeFraction)}%"
    activeGesture == PlayerGestureKind.Brightness && brightnessFraction != null ->
        "${strings.brightness} ${quantizeGesturePercent(brightnessFraction)}%"
    activeGesture == PlayerGestureKind.Seek && seekPreview != null ->
        "${seekPreview.targetMillis.milliseconds.formatClock()} / ${seekPreview.durationMillis.milliseconds.formatClock()} (${formatSignedClock(seekPreview.deltaMillis)})"
    longPressSpeedLabel != null ->
        formatSpeedMultiplier(longPressSpeedLabel)
    else -> null
}

// 移动端手势 HUD 层：铺满 overlay，仅在拖动中按 activeGesture 渲染对应反馈。空布局节点无 pointer 修饰，
// 不参与命中测试，不会截走底层手势事件。
@Composable
internal fun BoxScope.PlayerGestureHudLayer(
    activeGesture: PlayerGestureKind?,
    seekPreview: PlayerSeekPreview?,
    brightnessFraction: Float?,
    volumeFraction: Float?,
    longPressSpeedLabel: Float?,
    strings: PlayerOverlayStrings,
) {
    DebouncedStatusRegion(
        message = gestureHudAnnouncement(
            activeGesture = activeGesture,
            seekPreview = seekPreview,
            brightnessFraction = brightnessFraction,
            volumeFraction = volumeFraction,
            longPressSpeedLabel = longPressSpeedLabel,
            strings = strings,
        ),
        role = StatusLiveRegionRole.Status,
        debounceMillis = GestureHudStatusDebounceMillis,
        clearImmediatelyOnNull = true,
        modifier = Modifier.testTag(PlayerGestureHudLiveRegionTag),
    )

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

    // 长按加速指示器：视口正中显示当前倍率 + 快进符号「»」，如「2.0× »」。使用共享半透明深色胶囊底保障亮画面可读。
    if (longPressSpeedLabel != null) {
        ScrimPillSurface(
            modifier = Modifier.align(Alignment.Center),
            shape = RoundedCornerShape(999.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = "${formatSpeedMultiplier(longPressSpeedLabel)} »",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
            )
        }
    }
}

// 图标 + 竖向轨（底部填充表示当前量）+ 百分比。使用共享半透明深色胶囊底保障亮画面可读。
@Composable
private fun GestureValueBar(
    icon: ImageVector,
    label: String,
    fraction: Float,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    ScrimPillSurface(
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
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
                    .background(Color.White.copy(alpha = 0.36f)),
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
}

@Composable
private fun SeekPreviewHud(
    preview: PlayerSeekPreview,
    modifier: Modifier = Modifier,
) {
    ScrimPillSurface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Column(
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
}
