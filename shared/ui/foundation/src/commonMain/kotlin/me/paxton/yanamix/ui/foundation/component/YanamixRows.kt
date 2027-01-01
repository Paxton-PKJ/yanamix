package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.shortcut.desktopTextInputShortcutGuard
import me.paxton.yanamix.ui.foundation.theme.spacingS
import kotlin.math.roundToInt

@Composable
fun YanamixListItem(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    role: Role = Role.Button,
    stateDescription: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
) {
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacingM),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingContent != null) {
                leadingContent()
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.bodyLarge)
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (trailingContent != null) {
                trailingContent()
            }
        }
    }

    if (onClick != null) {
        YanamixActionSurface(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            enabled = enabled,
            role = role,
            contentDescription = title,
            stateDescription = stateDescription,
            color = containerColor,
            contentColor = contentColor,
            contentPadding = contentPadding,
            content = content,
        )
    } else {
        YanamixSurfaceContainer(
            modifier = modifier.fillMaxWidth(),
            color = containerColor,
            contentColor = contentColor,
            contentPadding = contentPadding,
            content = content,
        )
    }
}

@Composable
fun YanamixSettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    role: Role = Role.Button,
    stateDescription: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
) {
    YanamixListItem(
        title = title,
        subtitle = summary,
        enabled = enabled,
        onClick = onClick,
        trailingContent = trailingContent,
        role = role,
        stateDescription = stateDescription,
        containerColor = containerColor,
        contentColor = contentColor,
        contentPadding = contentPadding,
        modifier = modifier,
    )
}

@Composable
fun YanamixSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
) {
    YanamixActionSurface(
        onClick = { onCheckedChange(!checked) },
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        role = Role.Switch,
        contentDescription = title,
        toggleableState = ToggleableState(checked),
        color = containerColor,
        contentColor = contentColor,
        contentPadding = contentPadding,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacingM),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.bodyLarge)
                if (summary != null) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Switch(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.minimumInteractiveComponentSize(),
                enabled = enabled,
            )
        }
    }
}

@Composable
fun YanamixCheckboxRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    summary: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
) {
    YanamixActionSurface(
        onClick = { onCheckedChange(!checked) },
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        role = Role.Checkbox,
        contentDescription = title,
        toggleableState = ToggleableState(checked),
        color = containerColor,
        contentColor = contentColor,
        contentPadding = contentPadding,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.minimumInteractiveComponentSize(),
                enabled = enabled,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                if (summary != null) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun YanamixSelectionRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    summary: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
) {
    YanamixActionSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        role = Role.RadioButton,
        contentDescription = title,
        selected = selected,
        color = containerColor,
        contentColor = contentColor,
        contentPadding = contentPadding,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = selected,
                onClick = null,
                modifier = Modifier.minimumInteractiveComponentSize(),
                enabled = enabled,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                if (summary != null) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * 设置项滑块行：标题 + 可选摘要 + 右侧「可编辑整数值 + 后缀」，其下一条 [Slider]。
 * 用于连续数值偏好（如毛玻璃遮罩强度 / 模糊度）。[value] 归一化到 [valueRange]。
 *
 * 右侧数值以整数形式展示与编辑：[displayValue] 把 [value] 映射为展示整数（如百分比 0~100），
 * [displayToValue] 反向把用户输入整数映射回 [valueRange] 内的 value。两者同时非空时右侧渲染
 * 可输入数值框（[displaySuffix] 为其后缀，如 "%"）；否则退回 [valueLabel] 纯文案（为 null 则不显示）。
 *
 * 交互回调：
 * - [onValueChange] 拖动 / 输入时实时回调（拖动时若 [halvePropagationRate] 为 true 则隔帧传播，预览刷新减半）。
 * - [onValueChangeFinished] 松手 / 结束编辑时回调（供调用方持久化，避免拖动过程高频写盘）。
 * - [onDragStateChange] / [onEditFocusChange] 分别上报拖动态与输入框焦点态（供上层驱动预览显隐）。
 *
 * 内部持有 [sliderPosition] 平滑拖拽位置：Slider 为受控组件，若隔帧节流外部 value 会导致 thumb 抖动，
 * 故拖动 / 编辑期间由内部位置驱动 thumb（每帧平滑），仅按节流频率向外传播；非拖动非编辑时跟随外部 [value]。
 */
@Composable
fun YanamixSliderRow(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    valueLabel: String? = null,
    displayValue: ((Float) -> Int)? = null,
    displayToValue: ((Int) -> Float)? = null,
    displaySuffix: String = "",
    onDragStateChange: (Boolean) -> Unit = {},
    onEditFocusChange: (Boolean) -> Unit = {},
    // 拖动时隔帧传播 onValueChange（预览刷新速率减半，降低高开销的模糊/遮罩重绘频率）；thumb 仍每帧平滑。
    halvePropagationRate: Boolean = false,
    // 无边框模式：隐藏标题 / 摘要 / 数值框与容器底色（透明），仅保留拖拽条可见，用于「拖动时仅显示被拖拽项
    // 拖拽条」的实时预览态。关键：组合树结构（含标题 Row）在两种模式下保持一致，仅用 alpha 隐藏文案——
    // 这样切换到本模式不改变 Slider 的组合位置与身份，进行中的拖拽手势不会因结构变化而中断。
    chromeless: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
) {
    val editable = displayValue != null && displayToValue != null
    var dragging by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var sliderPosition by remember { mutableStateOf(value) }
    // 非拖动非编辑时，内部 thumb 位置跟随外部 value（外部持久化后回流）。
    LaunchedEffect(value, dragging, editing) {
        if (!dragging && !editing) sliderPosition = value
    }
    // 隔帧节流：拖动过程中每两次 onValueChange 只向外传播一次（末值由 onValueChangeFinished 兜底必传）。
    var propagateParity by remember { mutableStateOf(false) }

    // 输入框文本：仅在非编辑态跟随外部 value，编辑态由用户输入驱动，避免边输入边被回流覆盖。
    var editText by remember { mutableStateOf(displayValue?.invoke(value)?.toString() ?: "") }
    LaunchedEffect(value, editing) {
        if (!editing && displayValue != null) editText = displayValue(value).toString()
    }
    val focusManager = LocalFocusManager.current

    fun commitEdit() {
        if (displayToValue == null) return
        val parsed = editText.toIntOrNull()
        if (parsed != null) {
            val committed = displayToValue(parsed).coerceIn(valueRange.start, valueRange.endInclusive)
            sliderPosition = committed
            onValueChange(committed)
        }
        onValueChangeFinished?.invoke()
    }

    // chromeless 切换用 alpha 过渡（进入 / 退出预览时标题 / 摘要与容器底淡入淡出），避免瞬切。
    // 220ms 与 AppearanceScreen 正文淡出、app-shell 顶栏淡出、非交互滑块淡出同拍。
    val chromeAlpha by animateFloatAsState(
        targetValue = if (chromeless) 0f else 1f,
        animationSpec = tween(durationMillis = 220),
        label = "sliderRowChromeAlpha",
    )
    YanamixSurfaceContainer(
        modifier = modifier.fillMaxWidth(),
        // 容器底随 chromeAlpha 在原色与透明间过渡，与标题淡入淡出同拍，避免进入 / 退出预览时瞬切。
        color = containerColor.copy(alpha = containerColor.alpha * chromeAlpha),
        contentColor = contentColor,
        contentPadding = contentPadding,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacingM),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // chromeless（预览态）仅隐藏标题 / 摘要，右侧数值（百分比）仍可见——
                // 需求：拖拽条预览与输入预览时百分比部分要显示。标题 / 摘要与容器底共用 chromeAlpha 缓动淡入淡出。
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .alpha(chromeAlpha),
                ) {
                    Text(text = title, style = MaterialTheme.typography.bodyLarge)
                    if (summary != null) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (editable && displayValue != null && displayToValue != null) {
                    SliderValueField(
                        label = title,
                        text = editText,
                        suffix = displaySuffix,
                        enabled = enabled,
                        onTextChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(5)
                            editText = digits
                            // 边输入边预览：合法整数即时映射并传播（输入频率低，无需节流）。
                            digits.toIntOrNull()?.let { n ->
                                val v = displayToValue(n).coerceIn(valueRange.start, valueRange.endInclusive)
                                sliderPosition = v
                                onValueChange(v)
                            }
                        },
                        onFocusChange = { focused ->
                            editing = focused
                            onEditFocusChange(focused)
                            if (!focused) commitEdit()
                        },
                        onImeDone = {
                            commitEdit()
                            focusManager.clearFocus()
                        },
                    )
                } else if (valueLabel != null) {
                    Text(
                        text = valueLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val sliderValueDescription = if (editable && displayValue != null) {
                "${displayValue(sliderPosition)}$displaySuffix"
            } else {
                valueLabel
            }
            Slider(
                value = sliderPosition,
                onValueChange = { newPos ->
                    if (!dragging) {
                        dragging = true
                        onDragStateChange(true)
                    }
                    sliderPosition = newPos
                    if (halvePropagationRate) {
                        propagateParity = !propagateParity
                        if (propagateParity) onValueChange(newPos)
                    } else {
                        onValueChange(newPos)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacingS)
                    .semantics {
                        contentDescription = title
                        if (sliderValueDescription != null) {
                            stateDescription = sliderValueDescription
                        }
                    },
                enabled = enabled,
                valueRange = valueRange,
                steps = steps,
                onValueChangeFinished = {
                    // 末值必传，抵消隔帧节流可能丢弃的最后一次拖动值。
                    onValueChange(sliderPosition)
                    onValueChangeFinished?.invoke()
                    dragging = false
                    onDragStateChange(false)
                },
            )
        }
    }
}

// 滑块右侧可编辑整数值框（数字键盘 + 后缀）。焦点变化经 [onFocusChange] 上报，Done 经 [onImeDone]。
// 用 TextFieldValue 承载文本 + 选区：获得焦点时默认全选，使点击输入直接覆盖旧值（需求）。
@Composable
private fun SliderValueField(
    label: String,
    text: String,
    suffix: String,
    enabled: Boolean,
    onTextChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onImeDone: () -> Unit,
) {
    val fieldDescription = if (suffix.isNotEmpty()) "$label ($suffix)" else label
    // 本地 TextFieldValue 持有选区；文本本身仍以外部 [text] 为准（外部变化时同步，光标置于末尾）。
    var fieldValue by remember { mutableStateOf(TextFieldValue(text)) }
    if (fieldValue.text != text) {
        fieldValue = fieldValue.copy(text = text, selection = TextRange(text.length))
    }
    // 刚获得焦点标记：用于抵消「获焦全选后，触发焦点的那次点击又把选区塌成光标」造成的全选闪一下。
    // 置位期间，若 onValueChange 只改选区不改文本（即点击定位光标），忽略该塌陷、维持全选；用户一旦真正输入
    // （文本变化）即清标记、恢复正常光标行为。数值框为「覆盖式输入」，维持全选到首次输入符合预期。
    var justFocused by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value = fieldValue,
            onValueChange = { newValue ->
                if (justFocused && newValue.text == fieldValue.text) {
                    // 点击定位光标导致的选区塌陷：维持全选，不视为用户操作。
                    fieldValue = fieldValue.copy(selection = TextRange(0, fieldValue.text.length))
                    return@BasicTextField
                }
                justFocused = false
                fieldValue = newValue
                if (newValue.text != text) onTextChange(newValue.text)
            },
            enabled = enabled,
            singleLine = true,
            textStyle = MaterialTheme.typography.labelLarge.copy(
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onImeDone() }),
            modifier = Modifier
                .widthIn(min = 40.dp, max = 72.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = spacingS, vertical = 4.dp)
                .desktopTextInputShortcutGuard()
                .onFocusChanged { focusState ->
                    if (focusState.isFocused) {
                        // 获得焦点即全选，点击输入直接覆盖旧值；justFocused 抵消触发点击的选区塌陷闪烁。
                        fieldValue = fieldValue.copy(selection = TextRange(0, fieldValue.text.length))
                        justFocused = true
                    } else {
                        justFocused = false
                    }
                    onFocusChange(focusState.isFocused)
                }
                .semantics { contentDescription = fieldDescription },
        )
        if (suffix.isNotEmpty()) {
            Text(
                text = suffix,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 2.dp),
            )
        }
    }
}
