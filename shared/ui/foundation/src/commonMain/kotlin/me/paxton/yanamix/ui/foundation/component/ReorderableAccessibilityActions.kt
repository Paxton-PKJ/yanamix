package me.paxton.yanamix.ui.foundation.component

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics

/**
 * 为可排序条目附加单步移动的自定义无障碍动作（仅保留当前索引允许的方向，边界方向自动省略）。
 */
fun Modifier.reorderableAccessibilityActions(
    canMoveBackward: Boolean,
    canMoveForward: Boolean,
    moveBackwardLabel: String,
    moveForwardLabel: String,
    onMoveBackward: () -> Unit,
    onMoveForward: () -> Unit,
    additionalActions: List<CustomAccessibilityAction> = emptyList(),
): Modifier = semantics {
    val actions = buildList {
        if (canMoveBackward) {
            add(
                CustomAccessibilityAction(moveBackwardLabel) {
                    onMoveBackward()
                    true
                },
            )
        }
        if (canMoveForward) {
            add(
                CustomAccessibilityAction(moveForwardLabel) {
                    onMoveForward()
                    true
                },
            )
        }
        addAll(additionalActions)
    }
    if (actions.isNotEmpty()) {
        customActions = actions
    }
}
