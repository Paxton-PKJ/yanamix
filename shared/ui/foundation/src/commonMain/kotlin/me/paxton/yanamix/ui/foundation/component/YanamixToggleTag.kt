package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

/**
 * 可启停、可删除的紧凑标签。组件只接收展示值和回调，不依赖任何业务数据类型。
 *
 * 完整标签容器使用 [toggleable] 切换 [checked]，让启停状态层覆盖删除按钮背后的区域；删除按钮
 * 仍是独立子交互目标，点击删除由按钮消费，不会触发主体切换。
 * [accented] 提供第二种视觉变体，调用方可用它区分两类规则；[badge] 同时给出文字标记，避免只靠颜色区分。
 */
@Composable
fun YanamixToggleTag(
    text: String,
    badge: String,
    checked: Boolean,
    accented: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onDelete: () -> Unit,
    deleteContentDescription: String,
    modifier: Modifier = Modifier,
) {
    val containerColor = if (accented) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (accented) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        modifier = modifier.alpha(if (checked) 1f else 0.45f),
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier
                .toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                )
                .padding(end = spacingXS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(start = spacingS, top = spacingXS, bottom = spacingXS),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacingS),
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor.copy(alpha = 0.8f),
                )
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            YanamixIconButton(
                onClick = onDelete,
                contentDescription = deleteContentDescription,
                modifier = Modifier.size(32.dp),
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
            )
        }
    }
}
