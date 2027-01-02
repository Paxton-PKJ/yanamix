package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import me.paxton.yanamix.ui.foundation.shortcut.DesktopBackHandler
import me.paxton.yanamix.ui.foundation.shortcut.LocalDesktopShortcutRegistry
import me.paxton.yanamix.ui.foundation.shortcut.desktopTextInputShortcutGuard
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingS

@Composable
fun YanamixTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    placeholder: String? = null,
    supportingText: String? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val errorDescription = supportingText?.takeIf { isError && it.isNotBlank() }
    val fieldModifier = if (errorDescription != null) {
        modifier.semantics { error(errorDescription) }
    } else {
        modifier
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = fieldModifier.desktopTextInputShortcutGuard(),
        enabled = enabled,
        label = { Text(label) },
        placeholder = placeholder?.let { text ->
            { Text(text) }
        },
        singleLine = singleLine,
        supportingText = supportingText?.let { text ->
            { Text(text) }
        },
        isError = isError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
    )
}

@Composable
fun YanamixDialog(
    title: String,
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    titleContent: (@Composable () -> Unit)? = null,
    snackbarManager: AppSnackbarManager? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val parentSnackbarManager = LocalAppSnackbarManager.current
    val fallbackSnackbarManager = if (snackbarManager == null) remember { AppSnackbarManager() } else null
    val effectiveSnackbarManager = snackbarManager ?: fallbackSnackbarManager!!
    val dialogToken = remember { Any() }
    DisposableEffect(parentSnackbarManager, effectiveSnackbarManager, dialogToken) {
        val managerToPause = parentSnackbarManager?.takeIf { it !== effectiveSnackbarManager }
        managerToPause?.enterModalDialogScope(dialogToken)
        onDispose {
            managerToPause?.exitModalDialogScope(dialogToken)
        }
    }
    if (fallbackSnackbarManager != null) {
        DisposableEffect(fallbackSnackbarManager) {
            onDispose {
                fallbackSnackbarManager.tryDismissCurrent()
            }
        }
    }
    LocalDesktopShortcutRegistry.current?.let { registry ->
        DesktopBackHandler(
            dispatcher = registry.backDispatcher,
            enabled = true,
            onBack = onDismissRequest,
        )
    }
    CompositionLocalProvider(LocalAppSnackbarManager provides effectiveSnackbarManager) {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            title = titleContent ?: { Text(text = title, modifier = Modifier.semantics { heading() }) },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                        content = content,
                    )
                    CompositionLocalProvider(LocalModalOverlayRegistry provides null) {
                        AppSnackbarHost(
                            manager = effectiveSnackbarManager,
                            modifier = Modifier.fillMaxWidth(),
                            snackbarModifier = Modifier.padding(top = spacingS),
                        )
                    }
                }
            },
            confirmButton = confirmButton,
            dismissButton = dismissButton,
        )
    }
}

/**
 * 标准居中弹窗的标题行：标题文本 + 可选标题操作。
 *
 * 该组件应放在 [YanamixDialog] 的 `titleContent` 中，让带“添加”等标题操作的管理弹窗仍
 * 使用同一套 Material 3 `AlertDialog` 容器，而不是另起一套面板标题栏。
 */
@Composable
fun YanamixDialogTitle(
    title: String,
    modifier: Modifier = Modifier,
    actionContentDescription: String? = null,
    onAction: (() -> Unit)? = null,
    actionIcon: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (actionContentDescription != null && onAction != null && actionIcon != null) {
            YanamixIconButton(
                onClick = onAction,
                contentDescription = actionContentDescription,
                icon = actionIcon,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YanamixModalSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        content = content,
    )
}

/**
 * 屏幕中部的固定尺寸弹窗面板。
 *
 * 与 [YanamixModalSheet]（底部滑出）的区别：面板固定居中、不随内容高度伸缩，也不带
 * 底部 sheet 的下拉手势层。用于「面板内含长按拖拽 / 上下移动等自身手势」的场景——底部
 * sheet 的拖拽关闭手势会与面板内手势争抢，故此类场景改用居中固定面板承载。
 *
 * @param widthFraction 面板宽度占屏幕宽度比例（0f~1f）。
 * @param maxWidth 面板宽度上限。小屏按 [widthFraction] 取比例宽度，大屏（如桌面）被此上限收住，
 *   避免面板在宽屏上被拉得过宽。为 `null` 时不设上限，仅按比例。
 * @param heightFraction 面板高度比例（0f~1f）。[YanamixPanelHeight.Fixed] 下为占屏幕高度的固定比例；
 *   [YanamixPanelHeight.WrapContent] 下作为「占窗口高度的最大高度上限」。
 * @param heightMode 高度模式。[YanamixPanelHeight.Fixed]（默认）固定高度，用于承载自身拖拽手势的面板；
 *   [YanamixPanelHeight.WrapContent] 随内容高度伸缩，仅以 [heightFraction]×窗口高度为上限。
 * @param shape 面板形状。默认保持既有 `large`；需要与标准 [YanamixDialog] 同族时，调用方可传
 *   `MaterialTheme.shapes.extraLarge`，且不会影响仍沿用默认值的页面。
 * @param containerColor 面板容器色。默认保持既有 `surface`；标准弹窗同族面板可传
 *   `MaterialTheme.colorScheme.surfaceContainerHigh`。
 */
@Composable
fun YanamixCenteredPanel(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    widthFraction: Float = 0.9f,
    maxWidth: Dp? = null,
    heightFraction: Float = 0.7f,
    heightMode: YanamixPanelHeight = YanamixPanelHeight.Fixed,
    shape: Shape = MaterialTheme.shapes.large,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    // WrapContent 模式需按窗口高度的百分比换算出最大高度上限（R6 明确产品需求：
    // 弹窗随内容伸缩但不得超过窗口高度的固定比例）。窗口高度取自 LocalWindowInfo。
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val maxHeight = with(LocalDensity.current) { (windowHeightPx * heightFraction).toDp() }
    val heightModifier = when (heightMode) {
        YanamixPanelHeight.Fixed -> Modifier.fillMaxHeight(heightFraction)
        // 仅设上限、不设下限：内容少时贴合内容自然高度，超上限时由内部可滚动内容承接。
        YanamixPanelHeight.WrapContent -> Modifier.heightIn(max = maxHeight)
    }
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = modifier
                // 宽度约束顺序至关重要：widthIn 必须在外层先把「可用宽度上限」压到 maxWidth，
                // 内层 fillMaxWidth() 再填满这段被压过的可用宽度。若反过来先 fillMaxWidth(fraction)，
                // 会把宽度锁成 fraction×窗口宽（min=max 固定），外层 widthIn 便无法再收窄——上限形同虚设。
                // maxWidth 为 null 时退回按 widthFraction 取比例宽。
                .then(
                    if (maxWidth != null) {
                        Modifier.widthIn(max = maxWidth).fillMaxWidth()
                    } else {
                        Modifier.fillMaxWidth(widthFraction)
                    },
                )
                .then(heightModifier),
            shape = shape,
            color = containerColor,
            tonalElevation = 6.dp,
        ) {
            Column(content = content)
        }
    }
}

/** 居中面板的高度模式。 */
enum class YanamixPanelHeight {
    /** 固定高度（占窗口高度 heightFraction），用于承载自身拖拽手势的面板。 */
    Fixed,

    /** 随内容伸缩，仅以 heightFraction×窗口高度为最大高度上限。 */
    WrapContent,
}

/**
 * 弹窗面板的统一标题栏：左侧标题 + 右侧关闭按钮 + 底部细分隔线。
 *
 * 用于 [YanamixCenteredPanel] 内容顶部，替代「标题裸贴列表」的排版，给出清晰的头部/内容分区。
 * 关闭按钮的无障碍描述由调用方传入（遵循应用语言设置），组件本身不硬编码文案。
 *
 * @param title 标题文本。
 * @param onClose 点击关闭按钮的回调。
 * @param closeContentDescription 关闭按钮的无障碍描述（须由调用方按当前展示语言提供）。
 */
@Composable
fun YanamixPanelHeader(
    title: String,
    onClose: () -> Unit,
    closeContentDescription: String,
    modifier: Modifier = Modifier,
    actionContentDescription: String? = null,
    onAction: (() -> Unit)? = null,
    actionIcon: (@Composable () -> Unit)? = null,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = spacingL, end = spacingS, top = spacingS, bottom = spacingS),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            if (actionContentDescription != null && onAction != null && actionIcon != null) {
                YanamixIconButton(
                    onClick = onAction,
                    contentDescription = actionContentDescription,
                    icon = actionIcon,
                )
            }
            YanamixIconButton(
                onClick = onClose,
                contentDescription = closeContentDescription,
            ) {
                Icon(imageVector = Icons.Filled.Close, contentDescription = null)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
fun YanamixDialogActions(
    primaryText: String,
    onPrimaryClick: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryText: String? = null,
    onSecondaryClick: (() -> Unit)? = null,
    dismissText: String? = null,
    onDismissClick: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    Row(modifier = modifier) {
        if (dismissText != null && onDismissClick != null) {
            YanamixTextButton(text = dismissText, onClick = onDismissClick)
            androidx.compose.foundation.layout.Spacer(modifier = Modifier.width(8.dp))
        }
        if (secondaryText != null && onSecondaryClick != null) {
            YanamixTextButton(text = secondaryText, onClick = onSecondaryClick, enabled = enabled)
            androidx.compose.foundation.layout.Spacer(modifier = Modifier.width(8.dp))
        }
        YanamixButton(
            text = primaryText,
            onClick = onPrimaryClick,
            enabled = enabled,
        )
    }
}
